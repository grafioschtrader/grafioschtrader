package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.entities.TaskDataChange;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.HoldDailyTotalState;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.Transaction;
import grafioschtrader.repository.HoldDailyTotalStateJpaRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.task.exec.CurrencyChangedTenantOrPortfolioTask;
import grafioschtrader.types.TaskTypeExtended;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * A booking that waits for the update of {@code hold_daily_total} must be saved and must lower the marker the update
 * has just written. MariaDB 11.6 and later refuse the statement under REPEATABLE READ with "Record has changed since
 * last read", so the test proves something only on such a server. The same applies to the rebuild of the hold tables
 * that follows a new portfolio and meets a booking of the tenant.
 */
@GTIntegrationTestContext
class BookingDuringDailyTotalIntegrationTest {

  private static final LocalDate BOOKING_DATE = LocalDate.of(2020, 1, 6);
  /** How long the update keeps the marker after the booking has started, enough for the booking to wait for it. */
  private static final int HOLD_MILLIS = 1500;

  @PersistenceContext
  private EntityManager em;
  @Autowired
  private TransactionTemplate transactionTemplate;
  @Autowired
  private JdbcTemplate jdbcTemplate;
  @Autowired
  private HoldDailyTotalStateJpaRepository states;
  @Autowired
  private TransactionJpaRepository transactions;
  @Autowired
  private CurrencyChangedTenantOrPortfolioTask currencyChangedTask;

  private Integer idTenant;
  private Cashaccount cash;

  @BeforeEach
  void createTenant() {
    transactionTemplate.executeWithoutResult(_ -> {
      Tenant tenant = new Tenant("Marker test", "CHF", 0, TenantKindType.MAIN, false);
      em.persist(tenant);
      idTenant = tenant.getId();
      Portfolio portfolio = new Portfolio(idTenant, "Marker test", "CHF");
      em.persist(portfolio);
      cash = new Cashaccount("Marker CHF", 0.0, "CHF", portfolio);
      cash.setIdTenant(idTenant);
      em.persist(cash);
      em.persist(new HoldDailyTotalState(idTenant, LocalDate.of(2021, 1, 1)));
    });
  }

  @AfterEach
  void removeTenant() {
    for (String table : new String[] { "hold_daily_total", "hold_daily_total_state", "hold_cashaccount_balance",
        "hold_cashaccount_deposit", "transaction" }) {
      jdbcTemplate.update("DELETE FROM " + table + " WHERE id_tenant = ?", idTenant);
    }
    jdbcTemplate.update("DELETE FROM task_data_change WHERE id_entity = ? AND entity = 'Tenant'", idTenant);
    jdbcTemplate.update("DELETE c FROM cashaccount c JOIN securitycashaccount s USING (id_securitycash_account) "
        + "WHERE s.id_tenant = ?", idTenant);
    jdbcTemplate.update("DELETE FROM securitycashaccount WHERE id_tenant = ?", idTenant);
    jdbcTemplate.update("DELETE FROM portfolio WHERE id_tenant = ?", idTenant);
    jdbcTemplate.update("DELETE FROM tenant WHERE id_tenant = ?", idTenant);
  }

  @Test
  @DisplayName("Saving and deleting a booking succeed although the marker changes while they wait for it")
  void bookingWaitsForTheMarker() throws Throwable {
    Transaction deposit = new Transaction(cash, 1000.0, TransactionType.DEPOSIT, BOOKING_DATE.atTime(12, 0));
    deposit.setIdTenant(idTenant);

    whileMarkerIsWritten(LocalDate.of(2022, 1, 1), () -> transactions.saveOnlyAttributes(deposit, null, Set.of()));
    assertThat(marker()).isEqualTo(BOOKING_DATE);

    Integer idTransaction = jdbcTemplate.queryForObject("SELECT id_transaction FROM transaction WHERE id_tenant = ?",
        Integer.class, idTenant);
    whileMarkerIsWritten(LocalDate.of(2023, 1, 1),
        () -> transactions.deleteSingleDoubleTransactionOfTenant(idTenant, idTransaction));
    assertThat(marker()).isEqualTo(BOOKING_DATE);
    assertThat(transactions.countByIdTenant(idTenant)).isZero();
  }

  @Test
  @DisplayName("The rebuild after a new portfolio waits for a booking that is being deleted, and then succeeds")
  void rebuildWaitsForTheBooking() throws Exception {
    Transaction deposit = new Transaction(cash, 1000.0, TransactionType.DEPOSIT, BOOKING_DATE.atTime(12, 0));
    deposit.setIdTenant(idTenant);
    transactions.saveOnlyAttributes(deposit, null, Set.of());
    assertThat(holdRows()).isEqualTo(2);

    CountDownLatch deleted = new CountDownLatch(1);
    CompletableFuture<Void> deletion = CompletableFuture.runAsync(() -> transactionTemplate.executeWithoutResult(_ -> {
      transactions.deleteSingleDoubleTransactionOfTenant(idTenant, deposit.getIdTransaction());
      deleted.countDown();
      sleep();
    }));
    assertThat(deleted.await(10, TimeUnit.SECONDS)).isTrue();
    currencyChangedTask.doWork(portfolioTask(cash.getPortfolio().getIdPortfolio()));
    deletion.get(10, TimeUnit.SECONDS);
    assertThat(holdRows()).isZero();
  }

  @Test
  @DisplayName("The rebuild after a new portfolio has nothing to do when the portfolio is already deleted")
  void rebuildOfDeletedPortfolio() {
    currencyChangedTask.doWork(portfolioTask(Integer.MAX_VALUE));
  }

  private static TaskDataChange portfolioTask(Integer idPortfolio) {
    return new TaskDataChange(TaskTypeExtended.CURRENCY_CHANGED_ON_TENANT_OR_PORTFOLIO,
        TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now(), idPortfolio, Portfolio.class.getSimpleName());
  }

  /** Rows of the tenant in the two hold tables a deposit writes. */
  private int holdRows() {
    return jdbcTemplate.queryForObject("""
        SELECT (SELECT COUNT(*) FROM hold_cashaccount_balance WHERE id_tenant = ?)
             + (SELECT COUNT(*) FROM hold_cashaccount_deposit WHERE id_tenant = ?)""", Integer.class, idTenant,
        idTenant);
  }

  /** Runs a booking while another transaction holds the marker, moves it and commits, as the update does per year. */
  private void whileMarkerIsWritten(LocalDate newMarker, Executable booking) throws Throwable {
    CountDownLatch locked = new CountDownLatch(1);
    CompletableFuture<Void> update = CompletableFuture
        .runAsync(() -> transactionTemplate.executeWithoutResult(_ -> {
          HoldDailyTotalState state = states.lockByIdTenant(idTenant).orElseThrow();
          locked.countDown();
          sleep();
          state.setRecalcFromDate(newMarker);
        }));
    assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
    long started = System.currentTimeMillis();
    booking.execute();
    assertThat(System.currentTimeMillis() - started).as("the booking has waited").isGreaterThan(HOLD_MILLIS / 2);
    update.get(10, TimeUnit.SECONDS);
  }

  private LocalDate marker() {
    return states.findById(idTenant).orElseThrow().getRecalcFromDate();
  }

  private static void sleep() {
    try {
      Thread.sleep(HOLD_MILLIS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
