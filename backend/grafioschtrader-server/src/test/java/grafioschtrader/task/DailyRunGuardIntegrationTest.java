package grafioschtrader.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import grafiosch.entities.TaskDataChange;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.ITaskType;
import grafiosch.types.ProgressStateType;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.entities.Tenant;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Proves against the test database that a scheduled instant of a daily job is enqueued at most once, whoever enqueues
 * it. The test job borrows the task type of the price data monitor, which no daily trigger uses, and the cron
 * expression of the price update, which always has an instant in the last 24 hours. Its rows start a year from now, so
 * no background worker takes them; they and the claim row are removed before and after every test.
 */
@GTIntegrationTestContext
class DailyRunGuardIntegrationTest {

  private static final ITaskType TEST_TASK_TYPE = TaskTypeExtended.MONITOR_HISTORICAL_PRICE_DATA;

  private static final String COUNT_UNTARGETED = """
      SELECT COUNT(*) FROM task_data_change WHERE id_task = ? AND id_entity IS NULL AND earliest_start_time > ?""";

  @Autowired
  private DailyRunGuard dailyRunGuard;

  @Autowired
  private TaskDataChangeJpaRepository taskDataChangeJpaRepository;

  @Autowired
  private JdbcTemplate jdbc;

  private final DailyScheduledTrigger trigger = new TestTrigger();

  private LocalDateTime farFuture;

  @BeforeEach
  void setUp() {
    farFuture = LocalDateTime.now().plusYears(1);
    removeTestRows();
  }

  @AfterEach
  void removeTestRows() {
    jdbc.update("DELETE FROM task_data_change WHERE id_task = ? AND earliest_start_time > ?", TEST_TASK_TYPE.getValue(),
        farFuture.minusDays(30));
    jdbc.update("DELETE FROM task_daily_claim WHERE id_task = ?", TEST_TASK_TYPE.getValue());
  }

  @Test
  @DisplayName("Concurrent enqueuing of the same instant in separate transactions saves one task")
  void concurrentEnqueueSavesOneTask() throws Exception {
    int callers = 4;
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(callers);
    try {
      List<Future<Boolean>> results = new ArrayList<>();
      for (int i = 0; i < callers; i++) {
        results.add(executor.submit(() -> {
          start.await();
          return dailyRunGuard.enqueueOnce(trigger, farFuture);
        }));
      }
      start.countDown();
      int enqueued = 0;
      for (Future<Boolean> result : results) {
        enqueued += result.get(30, TimeUnit.SECONDS) ? 1 : 0;
      }
      assertThat(enqueued).isEqualTo(1);
      assertThat(countUntargeted()).isEqualTo(1);
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  @DisplayName("A tenant-specific task of the same type does not keep the daily run from being enqueued")
  void tenantRowDoesNotBlock() {
    taskDataChangeJpaRepository.save(
        new TaskDataChange(TEST_TASK_TYPE, TaskDataExecPriority.PRIO_LOW, farFuture, 1, Tenant.class.getSimpleName()));
    assertThat(dailyRunGuard.enqueueOnce(trigger, farFuture)).isTrue();
    assertThat(countUntargeted()).isEqualTo(1);
  }

  @Test
  @DisplayName("A daily task deleted in the task monitor is not enqueued again for the same instant")
  void deletedRowIsNotEnqueuedAgain() {
    assertThat(dailyRunGuard.enqueueOnce(trigger, farFuture)).isTrue();
    jdbc.update("DELETE FROM task_data_change WHERE id_task = ? AND earliest_start_time > ?", TEST_TASK_TYPE.getValue(),
        farFuture.minusDays(30));
    assertThat(dailyRunGuard.enqueueOnce(trigger, farFuture)).isFalse();
    assertThat(countUntargeted()).isZero();
  }

  @Test
  @DisplayName("The claim of the start-up task keeps the cron and the catch-up from adding the same instant")
  void startupClaimPreventsDuplicate() {
    dailyRunGuard.saveClaimingLatestDue(trigger,
        new TaskDataChange(TEST_TASK_TYPE, TaskDataExecPriority.PRIO_HIGH, farFuture, null, null));
    assertThat(dailyRunGuard.enqueueOnce(trigger, farFuture)).isFalse();
    assertThat(countUntargeted()).isEqualTo(1);
    assertThat(
        dailyRunGuard.isClaimed(trigger, dailyRunGuard.latestDueInstant(trigger, DailyRunGuard.nowUtc()).orElseThrow()))
            .isTrue();
  }

  @Test
  @DisplayName("The anchor of the morning chain is the earliest start of the waiting task without entity")
  void anchorIgnoresTenantRows() {
    LocalDateTime untargetedStart = farFuture.plusMinutes(5).withNano(0);
    taskDataChangeJpaRepository
        .save(new TaskDataChange(TEST_TASK_TYPE, TaskDataExecPriority.PRIO_HIGH, untargetedStart, null, null));
    taskDataChangeJpaRepository.save(new TaskDataChange(TEST_TASK_TYPE, TaskDataExecPriority.PRIO_HIGH,
        untargetedStart.plusHours(1), 1, Tenant.class.getSimpleName()));
    assertThat(taskDataChangeJpaRepository.findLatestEarliestStartOfUntargeted(TEST_TASK_TYPE.getValue(),
        ProgressStateType.PROG_WAITING.getValue())).isEqualTo(untargetedStart);
  }

  private long countUntargeted() {
    return jdbc.queryForObject(COUNT_UNTARGETED, Long.class, TEST_TASK_TYPE.getValue(), farFuture.minusDays(30));
  }

  private static class TestTrigger implements DailyScheduledTrigger {
    @Override
    public String getCronProperty() {
      return "gt.eod.cron.quotation";
    }

    @Override
    public ITaskType getTaskType() {
      return TEST_TASK_TYPE;
    }

    @Override
    public TaskDataChange createTaskDataChange() {
      return new TaskDataChange(TEST_TASK_TYPE, TaskDataExecPriority.PRIO_LOW);
    }
  }
}
