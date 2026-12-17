package grafioschtrader.ppimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.HttpStatus;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.dto.PpImportJobStatus;
import grafioschtrader.dto.PpImportReport;
import grafioschtrader.types.PpImportJobState;

/**
 * Checks the admission rules, ownership and cleanup of the background import registry with real worker threads. The
 * import itself is replaced by a function, since the transaction workflow is covered by the resource tests.
 */
class PpImportJobsTest {
  private static final PpImportJobs.Owner ALICE = new PpImportJobs.Owner(1, "alice", 10, 0);
  private static final PpImportJobs.Owner ALICE_OTHER_TENANT = new PpImportJobs.Owner(1, "alice", 11, 0);
  private static final PpImportJobs.Owner BOB = new PpImportJobs.Owner(2, "bob", 20, 0);
  private static final PpImportReport REPORT = new PpImportReport(true, true, List.of(), List.of(), List.of(),
      List.of(), 0, "receipt", List.of());

  private final MutableClock clock = new MutableClock();
  private PpImportJobs jobs;

  @AfterEach
  void stop() {
    if (jobs != null) {
      jobs.shutdown();
    }
  }

  @Test
  @DisplayName("A repeated request identifier returns the existing job and admits only once")
  void duplicateSubmissionReturnsTheSameJob() throws Exception {
    jobs = registry(4, 1_000);
    var admitted = new AtomicInteger();
    var block = new CountDownLatch(1);
    var first = jobs.submit(ALICE, "r1", true, 3, () -> {
      admitted.incrementAndGet();
      return ticket(new byte[] { 1, 2, 3 }, _ -> await(block));
    });
    var second = jobs.submit(ALICE, "r1", true, 3, () -> {
      admitted.incrementAndGet();
      return ticket(new byte[] { 4 }, _ -> REPORT);
    });
    assertThat(second.id()).isEqualTo(first.id());
    assertThat(admitted).hasValue(1);
    block.countDown();
    assertThat(finish(first.id(), ALICE).report()).isSameAs(REPORT);
  }

  @Test
  @DisplayName("A tenant has one open job; another tenant and a full queue are refused with their status")
  void tenantAndQueueLimits() throws Exception {
    jobs = registry(2, 10);
    var block = new CountDownLatch(1);
    jobs.submit(ALICE, "a", true, 4, () -> ticket(new byte[4], _ -> await(block)));
    assertThatThrownBy(() -> jobs.submit(ALICE, "b", true, 1, () -> ticket(new byte[1], _ -> REPORT)))
        .isInstanceOfSatisfying(PpImportJobs.Rejected.class,
            ex -> assertThat(ex.status).isEqualTo(HttpStatus.CONFLICT));
    assertThatThrownBy(() -> jobs.submit(BOB, "c", true, 7, () -> ticket(new byte[7], _ -> REPORT)))
        .isInstanceOfSatisfying(PpImportJobs.Rejected.class,
            ex -> assertThat(ex.status).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
    var unpackedTooLarge = new byte[7];
    assertThatThrownBy(() -> jobs.submit(BOB, "d", true, 1, () -> ticket(unpackedTooLarge, _ -> REPORT)))
        .isInstanceOf(PpImportJobs.Rejected.class);
    assertThat(unpackedTooLarge).containsOnly(0);
    jobs.submit(ALICE_OTHER_TENANT, "e", true, 2, () -> ticket(new byte[2], _ -> await(block)));
    assertThatThrownBy(() -> jobs.submit(BOB, "f", true, 1, () -> ticket(new byte[1], _ -> REPORT)))
        .isInstanceOfSatisfying(PpImportJobs.Rejected.class,
            ex -> assertThat(ex.status).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
    block.countDown();
  }

  @Test
  @DisplayName("Only the submitting user in the submitting tenant sees a job, until the retention expires")
  void ownershipAndExpiry() throws Exception {
    jobs = registry(4, 1_000);
    var job = jobs.submit(ALICE, "r", false, 1, () -> ticket(new byte[] { 9 }, _ -> REPORT));
    finish(job.id(), ALICE);
    assertThat(jobs.status(job.id(), BOB)).isEmpty();
    assertThat(jobs.status(job.id(), ALICE_OTHER_TENANT)).isEmpty();
    assertThat(jobs.status("unknown", ALICE)).isEmpty();
    clock.advance(Duration.ofMinutes(31));
    assertThat(jobs.status(job.id(), ALICE)).isEmpty();
    var again = jobs.submit(ALICE, "r", false, 1, () -> ticket(new byte[] { 9 }, _ -> REPORT));
    assertThat(again.id()).isNotEqualTo(job.id());
  }

  @Test
  @DisplayName("The payload is overwritten after success, failure and lost access, and on shutdown")
  void payloadIsErased() throws Exception {
    jobs = registry(4, 1_000);
    byte[] done = { 1, 2 };
    finish(jobs.submit(ALICE, "ok", true, 2, () -> ticket(done, _ -> REPORT)).id(), ALICE);
    assertThat(done).containsOnly(0);

    byte[] broken = { 3 };
    var failed = finish(jobs.submit(ALICE, "x", true, 1, () -> ticket(broken, _ -> {
      throw new IllegalStateException("bug");
    })).id(), ALICE);
    assertThat(failed.state()).isEqualTo(PpImportJobState.FAILED);
    assertThat(failed.message()).isEqualTo("failed");
    assertThat(broken).containsOnly(0);

    var revoked = finish(jobs.submit(ALICE, "s", false, 1, () -> ticket(new byte[1], _ -> {
      throw new SecurityException("revoked");
    })).id(), ALICE);
    assertThat(revoked.message()).isEqualTo("access");
    assertThat(jobs.retainedBytes()).isZero();

    var block = new CountDownLatch(1);
    byte[] running = { 5 };
    byte[] queued = { 6 };
    jobs.submit(BOB, "1", true, 1, () -> ticket(running, _ -> await(block)));
    jobs.submit(ALICE, "2", true, 1, () -> ticket(queued, _ -> await(block)));
    jobs.shutdown();
    assertThat(queued).containsOnly(0);
    assertThat(running).containsOnly(0);
  }

  @Test
  @DisplayName("A failed admission frees its slot and its request identifier")
  void failedAdmissionIsWithdrawn() throws Exception {
    jobs = registry(1, 1_000);
    assertThatThrownBy(() -> jobs.submit(ALICE, "r", true, 5, () -> {
      throw PpFileReader.invalid("unknown.format");
    })).isInstanceOf(DataViolationException.class);
    assertThat(jobs.retainedBytes()).isZero();
    var job = jobs.submit(ALICE, "r", true, 5, () -> ticket(new byte[5], _ -> REPORT));
    assertThat(finish(job.id(), ALICE).state()).isEqualTo(PpImportJobState.DONE);
    assertThatThrownBy(() -> jobs.submit(ALICE, " ", true, 1, () -> ticket(new byte[1], _ -> REPORT)))
        .isInstanceOf(DataViolationException.class);
  }

  private PpImportJobs registry(int maxJobs, long maxBytes) {
    var messages = new StaticMessageSource();
    messages.addMessage("gt.ppimport.job.failed", Locale.ENGLISH, "failed");
    messages.addMessage("gt.ppimport.job.access", Locale.ENGLISH, "access");
    return new PpImportJobs(messages, 1, maxJobs, maxBytes, Duration.ofMinutes(30), clock);
  }

  private static PpImportJobs.Ticket ticket(byte[] text, Function<PpImportProgress, PpImportReport> work) {
    return new PpImportJobs.Ticket(new ImportFileReader.Payload(null, text), Locale.ENGLISH, work);
  }

  private static PpImportReport await(CountDownLatch latch) {
    try {
      latch.await(10, TimeUnit.SECONDS);
    } catch (InterruptedException _) {
      Thread.currentThread().interrupt();
    }
    return REPORT;
  }

  private PpImportJobStatus finish(String id, PpImportJobs.Owner owner) throws InterruptedException {
    for (int i = 0; i < 500; i++) {
      var status = jobs.status(id, owner).orElseThrow();
      if (status.state() == PpImportJobState.DONE || status.state() == PpImportJobState.FAILED) {
        return status;
      }
      Thread.sleep(10);
    }
    throw new AssertionError("job did not finish");
  }

  private static final class MutableClock extends Clock {
    private Instant now = Instant.parse("2026-12-17T10:00:00Z");

    void advance(Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
