package grafioschtrader.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.AlgoMessageAlert;
import grafioschtrader.entities.AlgoStrategy;
import grafioschtrader.repository.AlgoMessageAlertJpaRepository;
import grafioschtrader.types.AlgoSignalKind;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;

/**
 * Records signals in the evaluation transaction. Delivery is independent of observing another crossing.
 *
 * <p>
 * For the alert types ({@link AlgoAlertEvaluationCoordinator#isAlertType}) the recorder also spends an alert with
 * {@code notifyOnce}: the strategy is locked and read afresh, a signal is recorded only while the alert is still on,
 * and only a newly inserted notification switches it off. A signal that hits the daily identity of a notification that
 * already exists leaves the alert armed. Because every signal of one strategy passes the same row lock, two bounds of
 * one evaluation and two concurrent evaluations produce a single notification.
 * </p>
 *
 * <p>
 * A recording that starts its own transaction runs under READ COMMITTED, and so does the evaluation transaction
 * ({@link AlgoAlertEvaluationStateService#finish}) it normally joins: the locking read of the strategy must see the
 * state another transaction committed meanwhile instead of failing on it.
 * </p>
 */
@Service
public class AlgoAlarmRecorder {
  private final AlgoMessageAlertJpaRepository repository;

  @org.springframework.beans.factory.annotation.Autowired
  private AlgoMonitoringService monitoring;

  @PersistenceContext
  private EntityManager entityManager;

  public AlgoAlarmRecorder(AlgoMessageAlertJpaRepository repository) {
    this.repository = repository;
  }

  /** Every signal that is not one profit taking tranche, and therefore carries no tranche in its identity. */
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void record(AlgoAlertScope scope, AlgoSignalKind kind, byte direction, String details, LocalDate day) {
    record(scope, kind, direction, AlgoMessageAlert.NO_TRANCHE, details, day);
  }

  /**
   * Daily uniqueness is enforced by an upsert, without poisoning the surrounding transaction on duplicates.
   *
   * @param scope      the strategy and instrument the signal was produced for
   * @param kind       what kind of signal it is; one component of the daily identity
   * @param direction  1 for a long-side signal, -1 for a short-side one, 0 where direction has no meaning
   * @param trancheKey the profit taking tranche, or {@link AlgoMessageAlert#NO_TRANCHE} for every other signal
   * @param details    the human readable explanation stored with the alarm
   * @param day        the day the signal belongs to; the same identity on the same day is one alarm
   */
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void record(AlgoAlertScope scope, AlgoSignalKind kind, byte direction, String trancheKey, String details,
      LocalDate day) {
    Integer idStrategy = scope.strategy().getIdAlgoRuleStrategy();
    AlgoStrategy strategy = AlgoAlertEvaluationCoordinator.isAlertType(scope.strategy().getAlgoStrategyImplementations())
        ? lockFresh(idStrategy)
        : null;
    if (!monitoring.permitsAlert(scope.idTenant(), idStrategy))
      return;
    boolean notifyOnce = strategy != null && strategy.isNotifyOnce();
    Integer idSecuritycurrency = scope.security().getIdSecuritycurrency();
    // DATETIME keeps no fraction of a second; notifiedOnceAt and alert_time must name the same instant.
    LocalDateTime alertTime = LocalDateTime.now(ZoneOffset.UTC).withNano(0);
    // Under the row lock of the strategy no other signal of it can be recorded concurrently, so the lookup decides
    // whether the upsert below inserts. The affected row count of an upsert depends on driver settings and is not used.
    boolean trigger = notifyOnce && repository.findBySignalIdentity(scope.idTenant(), idStrategy, idSecuritycurrency,
        kind.getValue(), direction, trancheKey, day).isEmpty();
    repository.recordSignal(scope.idTenant(), idStrategy, idSecuritycurrency, kind.getValue(), direction, trancheKey,
        details, day, alertTime, scope.contextName(), scope.security().getName(), trigger);
    if (trigger) {
      strategy.setAlertEnabled(false);
      strategy.setNotifiedOnceAt(alertTime);
      // A further signal of the same evaluation refreshes the strategy from the database, which would discard an
      // unwritten switch-off and let it record a second notification.
      entityManager.flush();
    }
  }

  /**
   * Locks the strategy row and reads its current state. A strategy already managed by this persistence context would
   * otherwise keep the state it was loaded with, and a switch made meanwhile by the user or by a concurrent evaluation
   * would go unnoticed.
   */
  private AlgoStrategy lockFresh(Integer idStrategy) {
    AlgoStrategy strategy = entityManager.find(AlgoStrategy.class, idStrategy);
    if (strategy != null) {
      entityManager.refresh(strategy, LockModeType.PESSIMISTIC_WRITE);
    }
    return strategy;
  }

  /**
   * Records a signal about one line of a rebalancing plan, which may be a class or the AlgoTop itself rather than an
   * instrument. The line key takes the place of the tranche in the daily identity, so two classes breaching on the same
   * day are two alarms. Rebalancing does not know {@code notifyOnce}.
   *
   * @param idTenant           owning tenant
   * @param strategy           the rebalancing strategy whose alert switch governs the signal
   * @param contextName        name of the AlgoTop, the subject of the notification
   * @param idSecuritycurrency the instrument of a security line, 0 for a class or the AlgoTop
   * @param lineName           what the notification names: the instrument, the class or the AlgoTop
   * @param kind               what kind of signal it is
   * @param direction          1 above the band, -1 below it
   * @param lineKey            identifies the plan line, at most 32 characters
   * @param details            JSON details of the signal
   * @param day                the day the signal belongs to
   */
  @Transactional
  public void recordPlanLine(Integer idTenant, AlgoStrategy strategy, String contextName, Integer idSecuritycurrency,
      String lineName, AlgoSignalKind kind, byte direction, String lineKey, String details, LocalDate day) {
    if (!monitoring.permitsAlert(idTenant, strategy.getId()))
      return;
    repository.recordSignal(idTenant, strategy.getIdAlgoRuleStrategy(), idSecuritycurrency, kind.getValue(), direction,
        lineKey, details, day, LocalDateTime.now(ZoneOffset.UTC), contextName, lineName, false);
  }
}
