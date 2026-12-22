package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.algo.strategy.model.AlgoStrategyImplementationType;
import grafioschtrader.algo.strategy.model.exposure.ExposureRegime;
import grafioschtrader.entities.AlgoAlertState;
import grafioschtrader.entities.AlgoAssetclass;
import grafioschtrader.entities.AlgoMessageAlert;
import grafioschtrader.entities.AlgoRecommendation;
import grafioschtrader.entities.AlgoSecurity;
import grafioschtrader.entities.AlgoStrategy;
import grafioschtrader.entities.AlgoTop;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.HoldSecurityaccountSecurity;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.TradingPlatformPlan;
import grafioschtrader.entities.Transaction;
import grafioschtrader.entities.Watchlist;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.AlgoRecommendationAction;
import grafioschtrader.types.AlgoSignalKind;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * The regime of an exposure signal in portfolio monitoring against the test database: it is stored with the sample it
 * was decided on, a second evaluation of the same sample decides nothing, and a changed configuration makes the stored
 * regime invalid. Only the real {@code algo_alert_state} table with its unique key can prove that the row is found
 * again; the plan arithmetic that uses the regime is the subject of {@link AlgoRebalancingServiceTest}.
 */
@GTIntegrationTestContext
class AlgoExposureMonitoringServiceIntegrationTest {

  @PersistenceContext
  EntityManager em;
  @Autowired
  AlgoExposureMonitoringService monitoring;
  @Autowired
  AlgoRebalancingMonitoringService rebalancing;
  @Autowired
  AlgoAlertEvaluationCoordinator alertCoordinator;
  @Autowired
  AlgoAlertScopeLifecycle scopeLifecycle;

  @Test
  @Transactional
  @DisplayName("A monitored REDUCED signal stores a sell line to the lower limit and notifies once")
  void reducedSignalRecommendsTheSaleToTheLowerLimitAndNotifiesOnce() {
    Security held = heldInstrument();
    LocalDate bought = LocalDate.now().minusDays(40);
    double buyClose = closeOnOrBefore(held, bought);
    double lastClose = closeOnOrBefore(held, LocalDate.now().minusDays(1));
    AlgoTop top = hierarchy(held);
    AlgoSecurity leaf = em.createQuery("SELECT s FROM AlgoSecurity s WHERE s.idTenant = ?1", AlgoSecurity.class)
        .setParameter(1, top.getIdTenant()).getSingleResult();
    leaf.setLowerPercentage(20.0);
    rebalancingStrategy(top);
    AlgoStrategy signal = signal(top, "PRICE < 0", "PRICE > 0");
    position(top.getIdTenant(), held, 100, buyClose, bought);

    rebalancing.evaluateForTenant(top.getIdTenant());
    em.flush();
    // Equity is the position itself; the lower limit 20 % keeps 20 units, the other 80 are to be sold.
    assertThat(signalRecommendations(top)).singleElement().satisfies(r -> {
      assertThat(r.getIdSecuritycurrency()).isEqualTo(held.getIdSecuritycurrency());
      assertThat(r.getRecommendedAction()).isEqualTo(AlgoRecommendationAction.REBALANCE_SELL);
      assertThat(r.getRecommendedUnits()).isCloseTo(80, within(1e-6));
      assertThat(r.getRecommendedAmount()).isCloseTo(80 * lastClose, within(1e-4));
    });
    assertThat(exposureAlarms(top)).singleElement()
        .satisfies(alarm -> assertThat(alarm.getSignalDirection()).isEqualTo((byte) -1));
    assertThat(rows(signal)).singleElement().satisfies(row -> assertThat(row.getLastSide()).isEqualTo((byte) -1));

    // The same day again: no new sample, so no second notification, but the open sale is still recommended.
    rebalancing.evaluateForTenant(top.getIdTenant());
    em.flush();
    assertThat(signalRecommendations(top)).hasSize(1);
    assertThat(exposureAlarms(top)).hasSize(1);

    // Muting the signal makes its scope inactive; neither the switch nor the alert scan may discard its regime.
    var before = scopeLifecycle.snapshot(top.getIdTenant());
    em.find(AlgoStrategy.class, signal.getIdAlgoRuleStrategy()).setAlertEnabled(false);
    em.flush();
    scopeLifecycle.changed(top.getIdTenant(), before);
    alertCoordinator.hasDueAlerts();
    em.flush();
    em.clear();
    assertThat(rows(signal)).singleElement().satisfies(row -> assertThat(row.getLastSide()).isEqualTo((byte) -1));
  }

  @Test
  @Transactional
  void regimeIsStoredOncePerSampleAndConfiguration() {
    Security observed = em
        .createQuery("SELECT h.idSecuritycurrency FROM Historyquote h, Security s "
            + "WHERE s.idSecuritycurrency = h.idSecuritycurrency AND s.currency = 'CHF' AND s.idTenantPrivate IS NULL "
            + "AND h.createType NOT IN (1, 6) GROUP BY h.idSecuritycurrency ORDER BY COUNT(h) DESC", Integer.class)
        .setMaxResults(1).getResultList().stream().map(id -> em.find(Security.class, id)).findFirst().orElseThrow();
    LocalDate through = em
        .createQuery("SELECT MAX(h.date) FROM Historyquote h WHERE h.idSecuritycurrency = ?1", LocalDate.class)
        .setParameter(1, observed.getIdSecuritycurrency()).getSingleResult();
    AlgoTop top = hierarchy(observed);
    AlgoStrategy signal = signal(top, "PRICE > 0", "PRICE < 0");

    assertThat(monitoring.hasNewSample(top, through)).isTrue();
    var first = monitoring.evaluate(top, through);
    assertThat(first.decisions()).singleElement().satisfies(d -> {
      assertThat(d.regime()).isEqualTo(ExposureRegime.INVESTED);
      assertThat(d.previous()).isNull();
      assertThat(d.changed()).isTrue();
      assertThat(d.first()).isTrue();
      assertThat(d.sampleDate()).isNotNull().isBeforeOrEqualTo(through);
    });
    assertThat(monitoring.storedScales(top).live()).as("nothing stored before store()")
        .containsEntry(observed.getIdSecuritycurrency(), ExposureRegime.UNKNOWN);

    monitoring.store(top.getIdTenant(), first);
    em.flush();
    em.clear();
    assertThat(rows(signal)).singleElement().satisfies(row -> {
      assertThat(row.getLastSide()).isEqualTo((byte) 1);
      assertThat(row.getSampleDate()).isEqualTo(first.decisions().getFirst().sampleDate());
    });
    assertThat(monitoring.hasNewSample(top, through)).isFalse();
    assertThat(monitoring.evaluate(top, through).decisions()).singleElement().satisfies(d -> {
      assertThat(d.sampleDate()).as("the same sample is not decided twice").isNull();
      assertThat(d.regime()).isEqualTo(ExposureRegime.INVESTED);
      assertThat(d.changed()).isFalse();
    });
    assertThat(monitoring.storedScales(top).live()).containsEntry(observed.getIdSecuritycurrency(),
        ExposureRegime.INVESTED);

    // Another configuration invalidates the stored regime: it is decided again on the same sample, as a first one.
    signal = em.find(AlgoStrategy.class, signal.getIdAlgoRuleStrategy());
    signal.setStrategyConfig(config("PRICE < 0", "PRICE > 0"));
    em.flush();
    assertThat(monitoring.hasNewSample(top, through)).isTrue();
    var changed = monitoring.evaluate(top, through);
    assertThat(changed.decisions()).singleElement().satisfies(d -> {
      assertThat(d.regime()).isEqualTo(ExposureRegime.REDUCED);
      assertThat(d.first()).isTrue();
    });
    monitoring.store(top.getIdTenant(), changed);
    em.flush();
    em.clear();
    assertThat(rows(signal)).as("the row is updated, not duplicated").singleElement()
        .satisfies(row -> assertThat(row.getLastSide()).isEqualTo((byte) -1));
  }

  /** A tradeable CHF instrument with genuine quotes up to the last days, so yesterday has a sample. */
  private Security heldInstrument() {
    List<Security> candidates = em
        .createQuery("SELECT s FROM Security s WHERE s.currency = 'CHF'"
            + " AND s.idLinkSecuritycurrency IS NULL AND s.idTenantPrivate IS NULL AND s.assetClass IS NOT NULL"
            + " AND s.stockexchange IS NOT NULL AND s.activeToDate >= ?1 AND EXISTS (SELECT h FROM Historyquote h"
            + " WHERE h.idSecuritycurrency = s.idSecuritycurrency AND h.date >= ?2 AND h.createType NOT IN (1, 6))"
            + " AND (SELECT COUNT(h) FROM Historyquote h WHERE h.idSecuritycurrency = s.idSecuritycurrency"
            + " AND h.date BETWEEN ?3 AND ?2) > 20 ORDER BY s.idSecuritycurrency", Security.class)
        .setParameter(1, LocalDate.now()).setParameter(2, LocalDate.now().minusDays(7))
        .setParameter(3, LocalDate.now().minusDays(60)).setMaxResults(50).getResultList();
    return candidates.stream().filter(s -> !s.isMarginInstrument()).findFirst().orElseThrow();
  }

  private double closeOnOrBefore(Security security, LocalDate date) {
    return em
        .createQuery("SELECT h.close FROM Historyquote h WHERE h.idSecuritycurrency = ?1 AND h.date <= ?2"
            + " ORDER BY h.date DESC", Double.class)
        .setParameter(1, security.getIdSecuritycurrency()).setParameter(2, date).setMaxResults(1).getSingleResult();
  }

  /**
   * A deposit of exactly the purchase price, then the purchase: the position is the whole equity. Booked directly
   * together with the holding period the transaction path would write, because the live valuation reads the position
   * from {@code hold_securityaccount_security}; the opening state is not a trade under test.
   */
  private void position(Integer idTenant, Security security, double units, double price, LocalDate day) {
    Portfolio portfolio = new Portfolio(idTenant, "Exposure monitoring", "CHF");
    em.persist(portfolio);
    Cashaccount cash = new Cashaccount("Exposure monitoring CHF", 0.0, "CHF", portfolio);
    cash.setIdTenant(idTenant);
    em.persist(cash);
    Securityaccount account = new Securityaccount("Exposure custody", portfolio);
    account.setIdTenant(idTenant);
    account.setTradingPlatformPlan(em.createQuery("SELECT p FROM TradingPlatformPlan p", TradingPlatformPlan.class)
        .setMaxResults(1).getSingleResult());
    em.persist(account);
    Transaction deposit = new Transaction(cash, units * price, TransactionType.DEPOSIT, day.atTime(10, 0));
    deposit.setIdTenant(idTenant);
    em.persist(deposit);
    Transaction trade = new Transaction(account.getId(), cash, security, -units * price, units, price,
        TransactionType.ACCUMULATE, 0.0, 0.0, null, day.atTime(16, 0), null, null, null, false);
    trade.setIdTenant(idTenant);
    em.persist(trade);
    em.persist(new HoldSecurityaccountSecurity(idTenant, portfolio.getId(), account.getId(),
        security.getIdSecuritycurrency(), day, units, null, null, 1.0, null, null));
    em.flush();
  }

  private void rebalancingStrategy(AlgoTop top) {
    AlgoStrategy strategy = new AlgoStrategy();
    strategy.setIdTenant(top.getIdTenant());
    strategy.setIdAlgoAssetclassSecurity(top.getId());
    strategy.setAlgoStrategyImplementations(AlgoStrategyImplementationType.AS_HOLDING_TOP_REBALANCING);
    strategy.setStrategyConfig("{\"timePeriodPerYear\":4,\"thresholdPercentage\":2}");
    strategy.setActivatable(true);
    em.persist(strategy);
    em.flush();
  }

  private List<AlgoRecommendation> signalRecommendations(AlgoTop top) {
    return em
        .createQuery("SELECT r FROM AlgoRecommendation r WHERE r.idTenant = ?1 AND r.rationale = ?2",
            AlgoRecommendation.class)
        .setParameter(1, top.getIdTenant()).setParameter(2, AlgoRebalancingService.REASON_EXPOSURE_REDUCED)
        .getResultList();
  }

  private List<AlgoMessageAlert> exposureAlarms(AlgoTop top) {
    return em.createQuery("SELECT a FROM AlgoMessageAlert a WHERE a.idTenant = ?1", AlgoMessageAlert.class)
        .setParameter(1, top.getIdTenant()).getResultList().stream()
        .filter(a -> a.getAlarmType() == AlgoSignalKind.EXPOSURE_SIGNAL).toList();
  }

  /** A main tenant with one class holding the observed instrument at 100 % of a 100 % AlgoTop. */
  private AlgoTop hierarchy(Security observed) {
    Tenant tenant = new Tenant("Exposure monitoring", "CHF", 0, TenantKindType.MAIN, false);
    em.persist(tenant);
    Watchlist watchlist = new Watchlist(tenant.getId(), "Exposure monitoring");
    watchlist.setSecuritycurrencyList(new java.util.ArrayList<>(List.of(observed)));
    em.persist(watchlist);
    AlgoTop top = new AlgoTop();
    top.setIdTenant(tenant.getId());
    top.setName("Exposure monitoring");
    top.setPercentage(100f);
    top.setIdWatchlist(watchlist.getId());
    em.persist(top);
    tenant.setIdAlgoTop(top.getId());
    AlgoAssetclass bucket = new AlgoAssetclass();
    bucket.setIdTenant(tenant.getId());
    bucket.setIdAlgoAssetclassParent(top.getId());
    bucket.setPercentage(100f);
    bucket.setName("Monitored equities");
    em.persist(bucket);
    em.flush();
    AlgoSecurity leaf = new AlgoSecurity();
    leaf.setIdTenant(tenant.getId());
    leaf.setIdAlgoSecurityParent(bucket.getId());
    leaf.setPercentage(100f);
    leaf.setSecurity(observed);
    em.persist(leaf);
    em.flush();
    return top;
  }

  private AlgoStrategy signal(AlgoTop top, String enter, String exit) {
    AlgoStrategy strategy = new AlgoStrategy();
    strategy.setIdTenant(top.getIdTenant());
    strategy.setIdAlgoAssetclassSecurity(top.getId());
    strategy.setAlgoStrategyImplementations(AlgoStrategyImplementationType.AS_EXPOSURE_SIGNAL);
    strategy.setActivatable(true);
    strategy.setStrategyConfig(config(enter, exit));
    em.persist(strategy);
    em.flush();
    return strategy;
  }

  private static String config(String enter, String exit) {
    return "{\"signalBinding\":\"SIGNAL_OWN\",\"sampleFrequency\":\"SAMPLE_DAILY\",\"enterExpression\":\"" + enter
        + "\",\"exitExpression\":\"" + exit + "\"}";
  }

  private List<AlgoAlertState> rows(AlgoStrategy strategy) {
    return em
        .createQuery("SELECT s FROM AlgoAlertState s WHERE s.idAlgoStrategy = ?1 AND s.boundKey = ?2",
            AlgoAlertState.class)
        .setParameter(1, strategy.getIdAlgoRuleStrategy()).setParameter(2, AlgoExposureMonitoringService.BOUND_KEY)
        .getResultList();
  }
}
