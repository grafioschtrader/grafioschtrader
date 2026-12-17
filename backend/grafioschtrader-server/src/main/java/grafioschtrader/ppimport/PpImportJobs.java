package grafioschtrader.ppimport;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import grafiosch.entities.User;
import grafioschtrader.dto.PpImportJobStatus;
import grafioschtrader.dto.PpImportReport;
import grafioschtrader.types.PpImportJobState;
import jakarta.annotation.PreDestroy;

/**
 * Runs checks and imports of portfolio exports in the background, so that a large file does not outlast the read
 * timeout of a reverse proxy. The jobs live in this JVM only: a restart loses them, and polling must reach the process
 * that accepted the job.
 *
 * <p>
 * Between upload and worker only the decrypted payload, the choices and the identity of the submitter are kept in
 * memory, never the password, the original file or a security context. The payload is overwritten as soon as the job
 * ends, is rejected or the application stops. Finished jobs and their request identifiers expire after the retention
 * period. The queue is bounded by the number of open jobs and by the bytes they retain, and each tenant has at most one
 * open job.
 * </p>
 */
@Service
public class PpImportJobs {
  private static final Logger log = LoggerFactory.getLogger(PpImportJobs.class);
  private static final SecureRandom RANDOM = new SecureRandom();

  /**
   * Identity of the submitter, enough to load and authorize the user again in the worker.
   *
   * @param idUser      submitting user
   * @param username    login name, checked again on reload
   * @param idTenant    tenant the user acted for, which can differ from the home tenant
   * @param authVersion credentials version; a change in between revokes the job
   */
  public record Owner(int idUser, String username, int idTenant, int authVersion) {
    public static Owner of(User user) {
      return new Owner(user.getIdUser(), user.getUsername(), user.getIdTenant(), user.getAuthVersion());
    }
  }

  /**
   * What an accepted submission hands to the worker.
   *
   * @param payload retained content, overwritten when the job ends
   * @param locale  language of the failure messages
   * @param work    the check or import, receiving its progress sink
   */
  public record Ticket(ImportFileReader.Payload payload, Locale locale,
      Function<PpImportProgress, PpImportReport> work) {
  }

  /** A submission the queue cannot accept, answered with an HTTP status and a localized text. */
  public static final class Rejected extends RuntimeException {
    private static final long serialVersionUID = 1L;
    public final HttpStatus status;
    public final String messageKey;

    Rejected(HttpStatus status, String messageKey) {
      super(messageKey);
      this.status = status;
      this.messageKey = messageKey;
    }
  }

  private static final class Job implements PpImportProgress {
    private final String id;
    private final Owner owner;
    private final String requestKey;
    private final boolean dryRun;
    private Locale locale = Locale.ENGLISH;
    /** Bytes counted against the queue limit for this job. */
    private long reserved;
    private volatile PpImportJobState state = PpImportJobState.QUEUED;
    private final AtomicInteger completed = new AtomicInteger();
    private volatile int total;
    private volatile PpImportReport report;
    private volatile String message;
    private volatile Instant finished;
    private ImportFileReader.Payload payload;
    private Function<PpImportProgress, PpImportReport> work;

    private Job(String id, Owner owner, String requestKey, boolean dryRun, long reserved) {
      this.id = id;
      this.owner = owner;
      this.requestKey = requestKey;
      this.dryRun = dryRun;
      this.reserved = reserved;
    }

    private boolean open() {
      return state == PpImportJobState.QUEUED || state == PpImportJobState.RUNNING;
    }

    @Override
    public void total(int operations) {
      total = operations;
    }

    @Override
    public void completed(int operations) {
      completed.set(operations);
    }

    private PpImportJobStatus status() {
      return new PpImportJobStatus(id, state, dryRun, completed.get(), total, report, message);
    }
  }

  private final Map<String, Job> jobs = new ConcurrentHashMap<>();
  private final Map<String, Job> requests = new ConcurrentHashMap<>();
  private final ReentrantLock admission = new ReentrantLock();
  private final AtomicLong retained = new AtomicLong();
  private final ExecutorService executor;
  private final MessageSource messages;
  private final int maxJobs;
  private final long maxBytes;
  private final Duration retention;
  private final Clock clock;

  /**
   * @param messages  texts of failures without report
   * @param threads   number of workers; jobs of different tenants run in parallel up to this number
   * @param maxJobs   open jobs, queued or running, across all tenants
   * @param maxBytes  payload bytes retained by open jobs
   * @param retention minutes a finished job and its request identifier stay readable
   */
  @Autowired
  public PpImportJobs(MessageSource messages, @Value("${gt.ppimport.job.threads:2}") int threads,
      @Value("${gt.ppimport.job.max:8}") int maxJobs, @Value("${gt.ppimport.job.max.bytes:268435456}") long maxBytes,
      @Value("${gt.ppimport.job.retention.minutes:30}") int retention) {
    this(messages, threads, maxJobs, maxBytes, Duration.ofMinutes(retention), Clock.systemUTC());
  }

  PpImportJobs(MessageSource messages, int threads, int maxJobs, long maxBytes, Duration retention, Clock clock) {
    this.messages = messages;
    this.maxJobs = maxJobs;
    this.maxBytes = maxBytes;
    this.retention = retention;
    this.clock = clock;
    var number = new AtomicInteger();
    this.executor = Executors.newFixedThreadPool(threads, r -> {
      var thread = new Thread(r, "pp-import-" + number.incrementAndGet());
      thread.setDaemon(true);
      return thread;
    });
  }

  /**
   * Accept a check or import. A repeated submission with the same request identifier returns the existing job, so a
   * lost response never creates a second portfolio. The slot is reserved first; the admission, which charges the daily
   * allowance or claims the receipt and unpacks the upload, runs outside the queue lock so that one large upload does
   * not hold up the submissions of other users.
   *
   * @param owner     submitter
   * @param requestId identifier the client generated for this submission
   * @param dryRun    whether the job is a check
   * @param size      upload size, the first estimate of the retained bytes
   * @param admit     charges, validates and unpacks the submission
   * @return status of the new or the existing job
   * @throws Rejected                                    if the tenant has an open job or the queue is full
   * @throws grafiosch.exceptions.DataViolationException if the request identifier or the upload is invalid
   */
  public PpImportJobStatus submit(Owner owner, String requestId, boolean dryRun, long size, Supplier<Ticket> admit) {
    if (requestId == null || requestId.isBlank() || requestId.length() > 64) {
      throw PpFileReader.invalid("job.request");
    }
    String requestKey = owner.idUser() + ":" + owner.idTenant() + ":" + requestId;
    Job job;
    admission.lock();
    try {
      purge();
      var existing = requests.get(requestKey);
      if (existing != null) {
        return existing.status();
      }
      if (jobs.values().stream().anyMatch(j -> j.open() && j.owner.idTenant() == owner.idTenant())) {
        throw new Rejected(HttpStatus.CONFLICT, "gt.ppimport.job.tenant.busy");
      }
      requireRoom(size);
      job = new Job(newId(), owner, requestKey, dryRun, size);
      retained.addAndGet(size);
      jobs.put(job.id, job);
      requests.put(requestKey, job);
    } finally {
      admission.unlock();
    }
    return start(job, admit);
  }

  private PpImportJobStatus start(Job job, Supplier<Ticket> admit) {
    Ticket ticket;
    try {
      ticket = admit.get();
    } catch (RuntimeException ex) {
      withdraw(job);
      throw ex;
    }
    admission.lock();
    try {
      long actual = ticket.payload().size();
      if (retained.get() - job.reserved + actual > maxBytes) {
        ticket.payload().erase();
        withdraw(job);
        throw new Rejected(HttpStatus.TOO_MANY_REQUESTS, "gt.ppimport.job.queue.full");
      }
      retained.addAndGet(actual - job.reserved);
      synchronized (job) {
        job.reserved = actual;
        job.locale = ticket.locale();
        job.payload = ticket.payload();
        job.work = ticket.work();
      }
      try {
        executor.execute(() -> work(job));
      } catch (RejectedExecutionException ex) {
        // Only during shutdown: the payload must not outlive the executor.
        release(job);
        withdraw(job);
        throw new Rejected(HttpStatus.TOO_MANY_REQUESTS, "gt.ppimport.job.queue.full");
      }
      return job.status();
    } finally {
      admission.unlock();
    }
  }

  /** Forget a job whose admission failed, so that the same request identifier can be submitted again. */
  private void withdraw(Job job) {
    admission.lock();
    try {
      retained.addAndGet(-job.reserved);
      job.reserved = 0;
      jobs.remove(job.id);
      requests.remove(job.requestKey);
    } finally {
      admission.unlock();
    }
  }

  /**
   * Read a job of the caller. Another user, or the same user acting for another tenant, sees no job at all.
   *
   * @param id    job identifier
   * @param owner caller
   * @return the status, or empty for an unknown, expired or foreign job
   */
  public Optional<PpImportJobStatus> status(String id, Owner owner) {
    purge();
    var job = id == null ? null : jobs.get(id);
    if (job == null || job.owner.idUser() != owner.idUser() || job.owner.idTenant() != owner.idTenant()) {
      return Optional.empty();
    }
    return Optional.of(job.status());
  }

  /** Stop the workers and overwrite every retained payload. */
  @PreDestroy
  public void shutdown() {
    executor.shutdownNow();
    jobs.values().forEach(this::release);
    jobs.clear();
    requests.clear();
  }

  private void requireRoom(long size) {
    long open = jobs.values().stream().filter(Job::open).count();
    if (open >= maxJobs || retained.get() + size > maxBytes) {
      throw new Rejected(HttpStatus.TOO_MANY_REQUESTS, "gt.ppimport.job.queue.full");
    }
  }

  private void work(Job job) {
    Function<PpImportProgress, PpImportReport> work;
    synchronized (job) {
      work = job.work;
    }
    if (work == null) {
      return;
    }
    job.state = PpImportJobState.RUNNING;
    try {
      job.report = work.apply(job);
      job.state = PpImportJobState.DONE;
    } catch (SecurityException ex) {
      fail(job, "gt.ppimport.job.access");
    } catch (RuntimeException ex) {
      // Only the job id is logged; neither the payload nor booking details reach the log.
      log.error("Background portfolio import {} failed", job.id, ex);
      fail(job, "gt.ppimport.job.failed");
    } finally {
      release(job);
      job.finished = clock.instant();
      SecurityContextHolder.clearContext();
    }
  }

  private void fail(Job job, String key) {
    job.message = messages.getMessage(key, null, key, job.locale);
    job.state = PpImportJobState.FAILED;
  }

  private void release(Job job) {
    synchronized (job) {
      if (job.payload != null) {
        job.payload.erase();
        job.payload = null;
      }
      retained.addAndGet(-job.reserved);
      job.reserved = 0;
      job.work = null;
    }
  }

  private void purge() {
    Instant limit = clock.instant().minus(retention);
    jobs.values().removeIf(job -> {
      boolean expired = !job.open() && job.finished != null && job.finished.isBefore(limit);
      if (expired) {
        requests.remove(job.requestKey);
      }
      return expired;
    });
  }

  /** Expose the retained bytes to tests of the cleanup. */
  long retainedBytes() {
    return retained.get();
  }

  private static String newId() {
    byte[] bytes = new byte[18];
    RANDOM.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }
}
