package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.within;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.assertj.core.api.ThrowableAssert;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.BaseConstants;
import grafiosch.common.DataHelper;
import grafiosch.entities.EntityLimit;
import grafiosch.entities.Globalparameters;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.repository.EntityLimitJpaRepository;
import grafiosch.service.EntityLimitService;
import grafioschtrader.GlobalParamKeyDefault;
import grafioschtrader.algo.SimulationTenantCreateDTO;
import grafioschtrader.algo.strategy.model.AlgoStrategyImplementationType;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.entities.AlgoAssetclass;
import grafioschtrader.entities.AlgoEventLog;
import grafioschtrader.entities.AlgoSecurity;
import grafioschtrader.entities.AlgoSimulationResult;
import grafioschtrader.entities.AlgoSimulationRunLog;
import grafioschtrader.entities.AlgoStrategy;
import grafioschtrader.entities.AlgoTop;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionApplication;
import grafioschtrader.entities.SecurityBondTerms;
import grafioschtrader.entities.SecuritySimulationMetadata;
import grafioschtrader.entities.SecurityTransfer;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.StandingOrderCashaccount;
import grafioschtrader.entities.StandingOrderSecurity;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.TradingDaysPlus;
import grafioschtrader.entities.TradingPlatformPlan;
import grafioschtrader.entities.Transaction;
import grafioschtrader.entities.Watchlist;
import grafioschtrader.repository.AlgoEventLogJpaRepository;
import grafioschtrader.repository.AlgoSimulationResultJpaRepository;
import grafioschtrader.repository.AlgoSimulationRunLogJpaRepository;
import grafioschtrader.repository.HoldCashaccountBalanceJpaRepository;
import grafioschtrader.repository.SimulationSourceRepository;
import grafioschtrader.repository.SimulationTenantService;
import grafioschtrader.repository.StandingOrderJpaRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.AlgoEventType;
import grafioschtrader.types.AlgoSimulationRunStatus;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.PeriodDayPosition;
import grafioschtrader.types.RepeatUnit;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.SimulationInitializationMode;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;
import grafioschtrader.types.WeekendAdjustType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * The run contract of a historical replay, against an environment that holds nothing but cash.
 *
 * <p>
 * A cash-only environment is deliberate rather than a shortcut: it is the one case where the expected result of the
 * whole date loop is known without a single price. Equity cannot move, so the run must complete with a total return of
 * zero, no drawdown, no trades and no Sharpe ratio - and if the loop, the valuation or the restore step were wrong,
 * none of those would hold. What a replay does with prices is fixed by the pure tests of the decision engine and by the
 * browser test; what is fixed here is that a run starts from the recorded opening state, ends, and can be repeated.
 * </p>
 *
 * <p>
 * The fixture is isolated and rolled back after each test; this class never starts the numbered resource suites.
 * </p>
 */
@GTIntegrationTestContext
@Transactional
class AlgoHistoricalReplayIntegrationTest {

  @Test
  void exposureEntersFromCashThenReducedCheckpointKeepsCashAndRerunMatches() throws Exception {
    Security security = allocation();
    setRebalancingFrequency(53);
    exposurePrices(security, 100);
    exposureQuote(security, opening.plusDays(1), 110);
    exposureQuote(security, opening.plusDays(2), 110);
    exposureQuote(security, opening.plusDays(3), 90);
    AlgoStrategy signal = exposureStrategy(topId, null, "SAMPLE_DAILY", "PRICE > 100", "PRICE < 100");
    Tenant environment = environment();
    var first = run(environment);
    assertThat(first.getStatus()).as(first.getFailureMessage()).isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    assertThat(first.getConventions()).contains("REPLAY_EXPOSURE_SIGNAL");
    var trades = generatedTrades(first);
    assertThat(trades).extracting(Transaction::getTransactionType).containsExactly(TransactionType.ACCUMULATE,
        TransactionType.REDUCE);
    assertThat(trades).allSatisfy(t -> assertThat(t.getIdAlgoStrategy()).isEqualTo(signal.getId()));
    assertThat(trades.getFirst().getTransactionDate()).isEqualTo(opening.plusDays(2));
    assertThat(trades.getLast().getTransactionDate()).isEqualTo(opening.plusDays(4));
    assertThat(netUnits(source.transactions(environment.getId(), end.plusDays(1)), security)).isZero();
    var signature = trades.stream()
        .map(t -> List.of(t.getTransactionType(), t.getUnits(), t.getQuotation(), t.getTransactionDate())).toList();
    var second = run(environment);
    assertThat(second.getStatus()).as(second.getFailureMessage()).isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    assertThat(generatedTrades(second).stream()
        .map(t -> List.of(t.getTransactionType(), t.getUnits(), t.getQuotation(), t.getTransactionDate())))
            .containsExactlyElementsOf(signature);
    assertThat(eventsOf(second).stream()
        .filter(e -> e.getEventType() == AlgoEventType.DECISION && e.getRationale().startsWith("EXPOSURE_")))
            .hasSize(2);
  }

  @Test
  void exposureReferenceClosesTwoSecuritiesWithOneSignalIdentity() throws Exception {
    Security first = allocation();
    Security second = exposureOtherSecurity(first.getId());
    Security reference = exposureOtherSecurity(first.getId(), second.getId());
    exposurePrices(first, 120);
    exposurePrices(second, 130);
    exposurePrices(reference, 90);
    AlgoSecurity member = em.createQuery("SELECT m FROM AlgoSecurity m WHERE m.idTenant = ?1", AlgoSecurity.class)
        .setParameter(1, tenantId).getSingleResult();
    member.setPercentage(50f);
    AlgoSecurity other = new AlgoSecurity();
    other.setIdTenant(tenantId);
    other.setIdAlgoSecurityParent(member.getIdAlgoSecurityParent());
    other.setPercentage(50f);
    other.setSecurity(second);
    em.persist(other);
    exposureStrategy(topId, reference.getId(), "SAMPLE_DAILY", "PRICE > 100", "PRICE < 100");
    holdInMainTenant(first, 10);
    holdInMainTenant(second, 20);
    var result = run(copiedEnvironment());
    assertThat(result.getStatus()).as(result.getFailureMessage()).isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    assertThat(generatedTrades(result)).hasSize(2).allSatisfy(t -> {
      assertThat(t.getTransactionType()).isEqualTo(TransactionType.REDUCE);
      assertThat(t.getTransactionDate()).isAfter(opening.plusDays(1));
    });
    assertThat(generatedTrades(result).stream().map(Transaction::getAlgoSignalId).distinct()).hasSize(1);
    assertThat(eventsOf(result).stream().filter(e -> e.getEventType() == AlgoEventType.DECISION)).singleElement()
        .satisfies(e -> assertThat(e.getIdSecuritycurrency()).isEqualTo(reference.getId()));
    assertThat(AlgoReplayInputs.read(result.getInputAssumptionsJson()).instruments()).containsKey(reference.getId());
  }

  @Test
  void exposureClosesFractionalOpeningHoldingsOnBothCustodyAccountsWithoutStrategyAssignment() throws Exception {
    Security security = allocation();
    exposurePrices(security, 90);
    exposureStrategy(topId, null, "SAMPLE_DAILY", "PRICE > 100", "PRICE < 100");
    Securityaccount account = securityaccount();
    Securityaccount other = new Securityaccount("Replay second custody", account.getPortfolio());
    other.setIdTenant(tenantId);
    other.setTradingPlatformPlan(account.getTradingPlatformPlan());
    em.persist(other);
    Transaction trade = new Transaction(other.getId(), em.find(Cashaccount.class, cashId), security, -275d, 2.75, 100d,
        TransactionType.ACCUMULATE, 0d, 0d, null, opening.atTime(16, 0), null, null, null, false);
    trade.setIdTenant(tenantId);
    em.persist(trade);
    holdInMainTenant(security, 3.25);
    var environment = copiedEnvironment();
    var result = run(environment);
    assertThat(result.getStatus()).as(result.getFailureMessage()).isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    assertThat(generatedTrades(result)).hasSize(2).extracting(Transaction::getUnits).containsExactlyInAnyOrder(2.75,
        3.25);
    assertThat(generatedTrades(result).stream().map(Transaction::getIdSecurityaccount).distinct()).hasSize(2);
    assertThat(netUnits(source.transactions(environment.getId(), end.plusDays(1)), security)).isZero();
  }

  @Test
  void exposureMonthlySamplingIgnoresIntramonthDropAndReportsMissingFinalQuote() throws Exception {
    Security security = allocation();
    exposurePrices(security, 100);
    exposureQuote(security, opening.plusDays(1), 90);
    exposureStrategy(topId, null, "SAMPLE_MONTH_END", "PRICE > 100", "PRICE < 100");
    var environment = environment();
    var recovered = run(environment);
    assertThat(recovered.getStatus()).as(recovered.getFailureMessage()).isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    assertThat(generatedTrades(recovered)).isEmpty();
    assertThat(eventsOf(recovered)).noneMatch(e -> e.getEventType() == AlgoEventType.DECISION);
    assertThat(eventsOf(recovered)).anyMatch(e -> "EXPOSURE_NEVER_DETERMINED".equals(e.getRationale()));
    em.createQuery("DELETE FROM Historyquote h WHERE h.idSecuritycurrency = ?1 AND h.date = ?2")
        .setParameter(1, security.getId()).setParameter(2, end).executeUpdate();
    em.flush();
    var missing = run(environment);
    assertThat(eventsOf(missing)).anyMatch(e -> "EXPOSURE_QUOTE_MISSING".equals(e.getRationale()));
    var prepared = replay.prepare(environment.getId(), end.minusDays(1), user);
    replay.execute(environment.getId(), prepared.getId(), user);
    login();
    assertThat(eventsOf(prepared)).noneMatch(e -> "EXPOSURE_QUOTE_MISSING".equals(e.getRationale()));
  }

  @Test
  void exposureAmbiguityIsReportedOnceAndStandaloneMaAlertNeverTrades() throws Exception {
    Security security = allocation();
    exposurePrices(security, 100);
    var signal = exposureStrategy(topId, null, "SAMPLE_DAILY", "PRICE > 90", "PRICE < 110");
    var environment = environment();
    var ambiguous = run(environment);
    assertThat(eventsOf(ambiguous).stream().filter(e -> "EXPOSURE_SIGNAL_AMBIGUOUS".equals(e.getRationale())))
        .hasSize(1);
    assertThat(generatedTrades(ambiguous)).isEmpty();
    em.find(AlgoStrategy.class, signal.getId()).setActivatable(false);
    em.createQuery("DELETE FROM AlgoStrategy s WHERE s.idTenant = ?1 AND s.algoStrategyImplementations = 1")
        .setParameter(1, tenantId).executeUpdate();
    AlgoSecurity leaf = em.createQuery("SELECT m FROM AlgoSecurity m WHERE m.idTenant = ?1", AlgoSecurity.class)
        .setParameter(1, tenantId).getSingleResult();
    AlgoStrategy alert = new AlgoStrategy();
    alert.setIdTenant(tenantId);
    alert.setIdAlgoAssetclassSecurity(leaf.getId());
    alert.setAlgoStrategyImplementations(AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_MA_CROSSING);
    alert.setStrategyConfig("{\"indicatorType\":\"SMA\",\"period\":3,\"crossDirection\":\"ABOVE\"}");
    em.persist(alert);
    em.flush();
    assertThat(generatedTrades(run(environment))).isEmpty();
  }

  @Test
  void exposureOverlappingStrategiesAndStandingOrderAreRefusedBeforeReplay() throws Exception {
    Security security = allocation();
    exposurePrices(security, 100);
    exposureStrategy(topId, null, "SAMPLE_DAILY", "PRICE > 100", "PRICE < 100");
    var environment = environment();
    AlgoSecurity leaf = em.createQuery("SELECT m FROM AlgoSecurity m WHERE m.idTenant = ?1", AlgoSecurity.class)
        .setParameter(1, tenantId).getSingleResult();
    var duplicate = exposureStrategy(leaf.getId(), null, "SAMPLE_DAILY", "PRICE > 100", "PRICE < 100");
    assertViolation(() -> replay.prepare(environment.getId(), end, user), "id.algo.top",
        "algo.readiness.exposure.overlap");
    em.find(AlgoStrategy.class, duplicate.getId()).setActivatable(false);
    StandingOrderSecurity order = new StandingOrderSecurity();
    order.setIdTenant(environment.getId());
    order.setSecurity(security);
    order.setIdSecurityaccount(source.securityaccounts(environment.getId()).getFirst().getId());
    order.setCashaccount(source.cashaccounts(environment.getId()).getFirst());
    order.setUnits(1d);
    order.setTransactionType(TransactionType.ACCUMULATE);
    order.setRepeatUnit(RepeatUnit.DAYS);
    order.setRepeatInterval((short) 1);
    order.setPeriodDayPosition(PeriodDayPosition.SPECIFIC_DAY);
    order.setWeekendAdjust(WeekendAdjustType.AFTER);
    order.setQuoteToleranceDays((byte) -3);
    order.setValidFrom(opening.plusDays(1));
    order.setValidTo(end);
    order.setNextExecutionDate(opening.plusDays(1));
    em.persist(order);
    em.flush();
    assertViolation(() -> replay.prepare(environment.getId(), end, user), "id.algo.top",
        "gt.simulation.exposure.standing.order");
  }

  private AlgoStrategy exposureStrategy(Integer node, Integer reference, String frequency, String enter, String exit) {
    AlgoStrategy strategy = new AlgoStrategy();
    strategy.setIdTenant(tenantId);
    strategy.setIdAlgoAssetclassSecurity(node);
    strategy.setAlgoStrategyImplementations(AlgoStrategyImplementationType.AS_EXPOSURE_SIGNAL);
    strategy.setAlertEnabled(false);
    strategy.setStrategyConfig("{\"signalBinding\":\"" + (reference == null ? "SIGNAL_OWN" : "SIGNAL_REFERENCE")
        + "\",\"idReferenceSecurity\":" + reference + ",\"sampleFrequency\":\"" + frequency
        + "\",\"enterExpression\":\"" + enter + "\",\"exitExpression\":\"" + exit + "\"}");
    em.persist(strategy);
    em.flush();
    return strategy;
  }

  @Test
  void exposureOnOneLeafDoesNotMakeItsUncontrolledSiblingTactical() throws Exception {
    Security controlled = allocation();
    Security sibling = exposureOtherSecurity(controlled.getId());
    exposurePrices(controlled, 100);
    exposurePrices(sibling, 100);
    AlgoSecurity first = em.createQuery("SELECT m FROM AlgoSecurity m WHERE m.idTenant = ?1", AlgoSecurity.class)
        .setParameter(1, tenantId).getSingleResult();
    first.setPercentage(50f);
    AlgoSecurity second = new AlgoSecurity();
    second.setIdTenant(tenantId);
    second.setIdAlgoSecurityParent(first.getIdAlgoSecurityParent());
    second.setPercentage(50f);
    second.setSecurity(sibling);
    em.persist(second);
    exposureStrategy(first.getId(), null, "SAMPLE_DAILY", "PRICE > 200", "PRICE < 0");
    var result = run(environment());
    assertThat(result.getStatus()).as(result.getFailureMessage()).isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    assertThat(generatedTrades(result)).singleElement().satisfies(t -> {
      assertThat(t.getSecurity().getId()).isEqualTo(sibling.getId());
      assertThat(t.getUnits()).isEqualTo(500);
      assertThat(t.getIdAlgoStrategy()).isNull();
    });
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = { false, true })
  void exposurePurchaseWaitsForSaleCashAndOppositeSignalDiscardsRemainder(boolean opposite) throws Exception {
    Security seller = allocation();
    Security buyer = exposureOtherSecurity(seller.getId());
    // Only the seller's exchange is closed while the buyer can receive its opposite daily signal.
    buyer.setStockexchange(em
        .createQuery("SELECT e FROM Stockexchange e WHERE e.idStockexchange <> ?1 ORDER BY e.idStockexchange",
            grafioschtrader.entities.Stockexchange.class)
        .setParameter(1, seller.getStockexchange().getId()).setMaxResults(1).getSingleResult());
    exposurePrices(seller, 100);
    exposurePrices(buyer, 110);
    if (opposite) {
      for (LocalDate date = opening.plusDays(2); !date.isAfter(end); date = date.plusDays(1))
        exposureQuote(buyer, date, 90);
    }
    AlgoSecurity first = em.createQuery("SELECT m FROM AlgoSecurity m WHERE m.idTenant = ?1", AlgoSecurity.class)
        .setParameter(1, tenantId).getSingleResult();
    first.setPercentage(50f);
    AlgoSecurity second = new AlgoSecurity();
    second.setIdTenant(tenantId);
    second.setIdAlgoSecurityParent(first.getIdAlgoSecurityParent());
    second.setPercentage(50f);
    second.setSecurity(em.find(Security.class, buyer.getId()));
    em.persist(second);
    em.createQuery("DELETE FROM AlgoStrategy s WHERE s.idTenant = ?1").setParameter(1, tenantId).executeUpdate();
    exposureStrategy(first.getId(), null, "SAMPLE_DAILY", "PRICE > 101", "PRICE < 101");
    exposureStrategy(second.getId(), null, "SAMPLE_DAILY", "PRICE > 100", "PRICE < 100");
    em.persist(new grafioschtrader.entities.TradingDaysMinus(seller.getStockexchange().getId(), opening.plusDays(2),
        grafioschtrader.types.CreateType.ADD_MODIFIED_USER));
    holdInMainTenant(seller, 1000);
    var result = run(copiedEnvironment());
    assertThat(result.getStatus()).as(result.getFailureMessage()).isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    var sales = generatedTrades(result).stream().filter(t -> t.getTransactionType() == TransactionType.REDUCE).toList();
    assertThat(sales).singleElement().satisfies(t -> assertThat(t.getTransactionDate()).isEqualTo(opening.plusDays(3)));
    var purchases = generatedTrades(result).stream().filter(t -> t.getTransactionType() == TransactionType.ACCUMULATE)
        .toList();
    if (opposite)
      assertThat(purchases).isEmpty();
    else
      assertThat(purchases).singleElement().satisfies(t -> {
        assertThat(t.getSecurity().getId()).isEqualTo(buyer.getId());
        assertThat(t.getTransactionDate()).isEqualTo(opening.plusDays(4));
        assertThat(t.getUnits()).isEqualTo(454);
      });
  }

  private Security exposureOtherSecurity(Integer... excluded) {
    return em
        .createQuery(
            "SELECT s FROM Security s WHERE s.currency = 'CHF' AND s.stockexchange IS NOT NULL"
                + " AND s.idLinkSecuritycurrency IS NULL AND s.activeToDate >= ?1 ORDER BY s.idSecuritycurrency",
            Security.class)
        .setParameter(1, end).setMaxResults(100).getResultList().stream()
        .filter(s -> !java.util.Set.of(excluded).contains(s.getId()) && !s.isMarginInstrument()
            && !s.isSimulationTradingExcluded())
        .findFirst().orElseThrow();
  }

  private void exposurePrices(Security security, double price) {
    usdChfPair();
    security = em.find(Security.class, security.getId());
    security.setActiveFromDate(opening.minusYears(2));
    security.setActiveToDate(end.plusYears(2));
    clearDividendHistory(security);
    em.createQuery("DELETE FROM Securitysplit s WHERE s.idSecuritycurrency = ?1").setParameter(1, security.getId())
        .executeUpdate();
    em.createQuery("DELETE FROM TradingDaysMinus d WHERE d.tradingDaysMinusKey.idStockexchange = ?1")
        .setParameter(1, security.getStockexchange().getId()).executeUpdate();
    priceEveryDay(security.getId(), price);
    em.createQuery("UPDATE Historyquote h SET h.createType = 0 WHERE h.idSecuritycurrency = ?1 AND h.date >= ?2")
        .setParameter(1, security.getId()).setParameter(2, opening).executeUpdate();
    em.flush();
  }

  private void exposureQuote(Security security, LocalDate date, double price) {
    em.createQuery("UPDATE Historyquote h SET h.close = ?3 WHERE h.idSecuritycurrency = ?1 AND h.date = ?2")
        .setParameter(1, security.getId()).setParameter(2, date).setParameter(3, price).executeUpdate();
    em.flush();
    em.clear();
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(value = grafioschtrader.types.SpecialInvestmentInstruments.class, names = {
      "CFD", "FOREX" })
  void importedMarginLotsCloseThroughRealPortfolioPath(grafioschtrader.types.SpecialInvestmentInstruments type)
      throws Exception {
    Security permitted = allocation();
    Security margin = em
        .createQuery("SELECT s FROM Security s WHERE s.assetClass.specialInvestmentInstrument = ?1"
            + " AND s.stockexchange IS NOT NULL ORDER BY s.idSecuritycurrency", Security.class)
        .setParameter(1, type.getValue()).setMaxResults(1).getSingleResult();
    int marginId = margin.getId();
    margin.setCurrency("CHF");
    margin.setLeverageFactor(1);
    margin.setActiveFromDate(opening.minusYears(1));
    margin.setActiveToDate(end.plusYears(1));
    em.createQuery("DELETE FROM Securitysplit s WHERE s.idSecuritycurrency = ?1").setParameter(1, marginId)
        .executeUpdate();
    clearDividendHistory(margin);
    priceEveryDay(marginId, 110);
    em.createQuery("UPDATE Historyquote h SET h.close = 100 WHERE h.idSecuritycurrency = ?1 AND h.date = ?2")
        .setParameter(1, marginId).setParameter(2, opening).executeUpdate();
    Securityaccount account = securityaccount();
    Cashaccount cash = em.find(Cashaccount.class, cashId);
    for (TransactionType direction : List.of(TransactionType.ACCUMULATE, TransactionType.REDUCE)) {
      double units = direction == TransactionType.ACCUMULATE ? 300 : 200;
      Transaction lot = new Transaction(account.getId(), cash, margin, 0d, units, 100d, direction, 0d, 0d, null,
          opening.atTime(16, 0), null, null, null, false);
      lot.setIdTenant(tenantId);
      lot.setAssetInvestmentValue2(2d);
      em.persist(lot);
    }
    em.flush();
    em.clear();
    var environment = copiedEnvironment();
    var result = run(environment);
    assertThat(result.getStatus()).as("%s", result.getFailureMessage()).isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    var closes = generatedTrades(result).stream().filter(t -> t.getSecurity().getId().equals(marginId)).toList();
    assertThat(closes).hasSize(2).allSatisfy(t -> {
      assertThat(t.getConnectedIdTransaction()).isNotNull();
      assertThat(t.getAssetInvestmentValue2()).isEqualTo(2d);
      assertThat(t.getTransactionDate()).isEqualTo(opening.plusDays(1));
    });
    assertThat(closes).extracting(Transaction::getCashaccountAmount).containsExactlyInAnyOrder(6000d, -4000d);
    assertThat(closes).extracting(Transaction::getTransactionType).containsExactlyInAnyOrder(TransactionType.REDUCE,
        TransactionType.ACCUMULATE);
    assertThat(generatedTrades(result).stream().filter(t -> t.getSecurity().getId().equals(permitted.getId())))
        .isNotEmpty().allSatisfy(t -> assertThat(t.getTransactionDate()).isAfter(opening.plusDays(1)));
    assertThat(em
        .createQuery(
            "SELECT h FROM HoldSecurityaccountSecurity h WHERE h.idTenant = ?1"
                + " AND h.hssk.idSecuritycurrency = ?2 AND h.toHoldDate IS NULL",
            grafioschtrader.entities.HoldSecurityaccountSecurity.class)
        .setParameter(1, environment.getId()).setParameter(2, marginId).getResultList()).isEmpty();
    assertThat(result.getTotalReturn()).isCloseTo(0.02, within(1e-8));
  }

  @Test
  void importedInverseFundIsFullySoldThenOnlyPermittedAllocationIsPurchased() throws Exception {
    Security permitted = allocation();
    Security inverse = em
        .createQuery("SELECT s FROM Security s WHERE s.currency = 'CHF' AND s.idSecuritycurrency <> ?1"
            + " AND s.idLinkSecuritycurrency IS NULL AND s.leverageFactor = 1 AND s.activeToDate >= ?2"
            + " AND s.stockexchange IS NOT NULL ORDER BY s.idSecuritycurrency", Security.class)
        .setParameter(1, permitted.getId()).setParameter(2, end).setMaxResults(50).getResultList().stream()
        .filter(s -> !s.isMarginInstrument()).findFirst().orElseThrow();
    inverse.setLeverageFactor(-1);
    inverse.setActiveFromDate(opening.minusYears(1));
    clearDividendHistory(inverse);
    priceEveryDay(inverse);
    int inverseId = inverse.getId();
    var originalMember = em.createQuery("SELECT m FROM AlgoSecurity m WHERE m.idTenant = ?1", AlgoSecurity.class)
        .setParameter(1, tenantId).getSingleResult();
    originalMember.setPercentage(50f);
    var inverseMember = new AlgoSecurity();
    inverseMember.setIdTenant(tenantId);
    inverseMember.setIdAlgoSecurityParent(originalMember.getIdAlgoSecurityParent());
    inverseMember.setSecurity(inverse);
    inverseMember.setPercentage(50f);
    em.persist(inverseMember);
    holdInMainTenant(inverse, 2.75);
    Tenant environment = copiedEnvironment();
    AlgoSimulationResult result = run(environment);
    assertThat(result.getStatus()).as("%s", result.getFailureMessage()).isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    var generated = generatedTrades(result);
    var sale = generated.stream().filter(t -> t.getSecurity().getId().equals(inverseId)).toList();
    assertThat(sale).singleElement().satisfies(t -> {
      assertThat(t.getTransactionType()).isEqualTo(TransactionType.REDUCE);
      assertThat(t.getUnits()).isEqualTo(2.75);
      assertThat(t.getCashaccountAmount()).isCloseTo(275, within(0.01));
      assertThat(t.getTransactionDate()).isEqualTo(opening.plusDays(1));
    });
    assertThat(generated.stream().filter(t -> t.getTransactionType() == TransactionType.ACCUMULATE)).allSatisfy(t -> {
      assertThat(t.getSecurity().getId()).isEqualTo(permitted.getId());
      assertThat(t.getTransactionDate()).isAfter(sale.getFirst().getTransactionDate());
    });
    assertThat(trailOf(result)).contains(AlgoEventType.OPENING_EXCLUDED_CLOSE, AlgoEventType.ALLOCATION_FILL);
    assertThat(netUnits(source.transactions(environment.getId(), end.plusDays(1)), em.find(Security.class, inverseId)))
        .isZero();
    assertThat(em.createQuery("SELECT m.percentage FROM AlgoSecurity m WHERE m.idTenant = ?1", Float.class)
        .setParameter(1, tenantId).getResultList()).containsExactlyInAnyOrder(50f, 50f);
    var first = generated.stream().map(t -> List.of(t.getSecurity().getId(), t.getTransactionType(), t.getUnits(),
        t.getQuotation(), t.getCashaccountAmount(), t.getTransactionDate())).toList();
    var rerun = run(environment);
    assertThat(rerun.getStatus()).as("%s", rerun.getFailureMessage()).isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    assertThat(generatedTrades(rerun).stream().map(t -> List.of(t.getSecurity().getId(), t.getTransactionType(),
        t.getUnits(), t.getQuotation(), t.getCashaccountAmount(), t.getTransactionDate())).toList()).isEqualTo(first);
  }

  @Test
  void generatedCouponsWithoutTaxesBookAccruedPurchaseAndRedeemAtPar() throws Exception {
    Security security = asDirectBond(allocation());
    security.setDenomination(5_000);
    setBondTerms(security, 12d, grafioschtrader.types.CouponDayCount.ACT_ACT_ICMA);
    security.setActiveFromDate(opening.minusDays(1));
    security.setActiveToDate(end);
    em.createQuery("DELETE FROM Securitysplit s WHERE s.idSecuritycurrency = ?1").setParameter(1, security.getId())
        .executeUpdate();
    priceEveryDay(security.getId(), 95);
    em.flush();
    Tenant environment = environment();
    var request = new grafioschtrader.algo.SimulationRunRequestDTO();
    request.setEndDate(end);
    request.setGenerateBondCoupons(true);
    var prepared = replay.prepare(environment.getId(), request, user);
    replay.execute(prepared.getIdTenant(), prepared.getIdSimulationResult(), user);
    login();
    var result = results.findById(prepared.getIdSimulationResult()).orElseThrow();
    assertThat(result.getStatus()).as("failure: %s", result.getFailureMessage())
        .isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    var ledger = source.transactions(environment.getId(), end.plusDays(1));
    var buy = ledger.stream().filter(t -> t.getTransactionType() == TransactionType.ACCUMULATE).findFirst()
        .orElseThrow();
    assertThat(buy.getAssetInvestmentValue1()).isGreaterThan(0.0);
    assertThat(buy.getQuotation()).isCloseTo(95, within(0.01));
    assertThat(buy.getUnits() % 50).isCloseTo(0, within(1e-8));
    assertThat(ledger.stream().filter(t -> t.getTransactionType() == TransactionType.DIVIDEND).toList()).singleElement()
        .satisfies(payment -> {
          assertThat(payment.getCashaccountAmount()).isCloseTo(buy.getUnits(), within(0.011));
          assertThat(payment.getTaxCost()).isZero();
        });
    var redeem = ledger.stream().filter(t -> t.getTransactionType() == TransactionType.REDUCE).findFirst()
        .orElseThrow();
    assertThat(redeem.getQuotation()).isCloseTo(100d, within(0.01));
    assertThat(redeem.getUnits()).isCloseTo(buy.getUnits(), within(1e-8));
    assertThat(redeem.getTransactionCost()).isNull();
    assertThat(redeem.getTaxCost()).isZero();
    assertThat(redeem.getAssetInvestmentValue1()).isNull();
    assertThat(redeem.getCashaccountAmount()).isCloseTo(buy.getUnits() * 100, within(0.01));
    assertThat(redeem.getTransactionDate()).isEqualTo(end);
    assertThat(netUnits(ledger, security)).isZero();
    assertThat(result.getPaidDividends()).isZero();
    assertThat(result.getTaxIncomeSummaryJson()).contains("SECURITY_INTEREST")
        .doesNotContain("COUPON_PRINCIPAL_NOT_MODELED");
    assertThat(result.getConventions()).contains("REPLAY_BOND_REDEEM_AT_PAR");
    assertThat(trailOf(result)).contains(AlgoEventType.MATURITY_REDEMPTION);
    assertThat(em.createQuery("SELECT COUNT(d) FROM Dividend d WHERE d.idSecuritycurrency = ?1", Long.class)
        .setParameter(1, security.getId()).getSingleResult()).isZero();
  }

  @Test
  void maturityAnchorsTheFinalCouponAndRedemptionDoesNotInventAccruedInterest() throws Exception {
    Security security = asDirectBond(allocation());
    setBondTerms(security, 12d, grafioschtrader.types.CouponDayCount.ACT_ACT_ICMA);
    security.setActiveFromDate(opening.minusDays(1));
    security.setActiveToDate(LocalDate.of(2020, 6, 20));
    em.flush();
    Tenant environment = environment();
    var request = new grafioschtrader.algo.SimulationRunRequestDTO();
    request.setEndDate(end);
    request.setGenerateBondCoupons(true);
    var prepared = replay.prepare(environment.getId(), request, user);

    replay.execute(prepared.getIdTenant(), prepared.getIdSimulationResult(), user);
    login();

    var result = results.findById(prepared.getIdSimulationResult()).orElseThrow();
    var ledger = source.transactions(environment.getId(), end.plusDays(1));
    assertThat(result.getStatus()).as("failure: %s", result.getFailureMessage())
        .isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    assertThat(ledger.stream().filter(t -> t.getTransactionType() == TransactionType.DIVIDEND).toList()).singleElement()
        .satisfies(payment -> assertThat(payment.getTransactionDate()).isEqualTo(LocalDate.of(2020, 6, 22)));
    var redeem = ledger.stream().filter(t -> t.getTransactionType() == TransactionType.REDUCE).findFirst()
        .orElseThrow();
    assertThat(redeem.getTransactionDate()).isEqualTo(LocalDate.of(2020, 6, 22));
    assertThat(redeem.getAssetInvestmentValue1()).isNull();
    assertThat(redeem.getCashaccountAmount()).isCloseTo(redeem.getUnits() * redeem.getQuotation(), within(0.01));
    assertThat(netUnits(ledger, security)).isZero();
    assertThat(eventsOf(result).stream().filter(e -> e.getEventType() == AlgoEventType.MATURITY_REDEMPTION)
        .map(AlgoEventLog::getRationale)).contains("REPLAY_REDEMPTION_CATCH_UP");
  }

  @Test
  void maturedBondCopiedIntoTheEnvironmentIsRedeemedOnTheFirstRunDate() throws Exception {
    Security security = asDirectBond(allocation());
    // A replay refuses a direct bond without a coupon rate; the bond has matured, so no coupon falls into the run.
    setBondTerms(security, 12d, grafioschtrader.types.CouponDayCount.ACT_ACT_ICMA);
    security.setActiveFromDate(opening.minusYears(1));
    security.setActiveToDate(opening);
    em.flush();
    holdInMainTenant(security, 10);
    Tenant environment = copiedEnvironment();
    var result = run(environment);
    assertThat(result.getStatus()).as("failure: %s", result.getFailureMessage())
        .isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    var redeem = source.transactions(environment.getId(), end.plusDays(1)).stream()
        .filter(t -> t.getTransactionType() == TransactionType.REDUCE && !t.isSimulationOpening()).findFirst()
        .orElseThrow();
    assertThat(redeem.getQuotation()).isEqualTo(100d);
    assertThat(redeem.getUnits()).isEqualTo(10);
    assertThat(trailOf(result)).contains(AlgoEventType.MATURITY_REDEMPTION);
    assertThat(eventsOf(result).stream().filter(e -> e.getEventType() == AlgoEventType.MATURITY_REDEMPTION)
        .map(AlgoEventLog::getRationale)).contains("REPLAY_REDEMPTION_CATCH_UP");
    assertThat(generatedTrades(result)).noneMatch(t -> t.getTransactionType() == TransactionType.ACCUMULATE);
  }

  @Test
  void maturityRedemptionFailsTheRunWhenTheTransactionLimitIsReached() throws Exception {
    Security security = asDirectBond(allocation());
    // A replay refuses a direct bond without a coupon rate; the bond has matured, so no coupon falls into the run.
    setBondTerms(security, 12d, grafioschtrader.types.CouponDayCount.ACT_ACT_ICMA);
    security.setActiveFromDate(opening.minusYears(1));
    security.setActiveToDate(opening);
    em.flush();
    holdInMainTenant(security, 10);
    Tenant environment = copiedEnvironment();
    int openingTransactions = source.transactions(environment.getId(), end.plusDays(1)).size();
    EntityLimit transactionLimit = entityLimits
        .findByLimitTypeAndEntityName(LimitKeyConfig.KEY_TRANSACTION.limitType().getValue(),
            LimitKeyConfig.KEY_TRANSACTION.entityName())
        .stream().filter(limit -> LimitKeyConfig.KEY_TRANSACTION.equals(limit.getLimitKey()))
        .filter(limit -> limit.getIdRole() == null && limit.getIdUser() == null).findFirst().orElseThrow();
    transactionLimit.setLimitValue(openingTransactions);
    em.flush();
    limitService.evictUser(user.getIdUser());

    var result = run(environment);

    assertThat(result.getStatus()).isEqualTo(AlgoSimulationRunStatus.RUN_FAILED);
    assertThat(result.getFailureMessage()).isEqualTo("gt.transaction.limit.exceeded");
    assertThat(source.transactions(environment.getId(), end.plusDays(1))).hasSize(openingTransactions)
        .noneMatch(t -> t.getTransactionType() == TransactionType.REDUCE && !t.isSimulationOpening());
  }

  @Test
  @DisplayName("Rebalancing stops at the limit and retains the funding pair already booked")
  void rebalancingLimitRetainsEarlierFunding() throws Exception {
    foreignAllocation();
    Tenant environment = environment(Map.of(cashId, 100000.0, usdCashId, 100000.0));
    transactionLimit(4);
    var result = run(environment);
    assertLimitFailure(result, 4);
    assertThat(generatedCashMovements(result)).hasSize(2);
    assertThat(generatedTrades(result)).isEmpty();
    assertThat(trailOf(result)).containsOnlyOnce(AlgoEventType.FUNDING_TRANSFER);
  }

  @Test
  @DisplayName("A funding transfer requiring two rows cannot consume the one remaining row")
  void fundingLimitStopsTheRunBeforeEitherSideIsWritten() throws Exception {
    foreignAllocation();
    Tenant environment = environment(Map.of(cashId, 100000.0, usdCashId, 100000.0));
    transactionLimit(3);
    var result = run(environment);
    assertLimitFailure(result, 2);
    assertThat(generatedCashMovements(result)).isEmpty();
    assertThat(generatedTrades(result)).isEmpty();
  }

  @Test
  @DisplayName("The second standing order stops the replay and retains the first booking")
  void standingOrderLimitRetainsEarlierOccurrence() throws Exception {
    Tenant environment = environment();
    standingOrder(environment);
    transactionLimit(2);
    var result = run(environment);
    assertLimitFailure(result, 2);
    assertThat(trailOf(result)).containsOnlyOnce(AlgoEventType.CASH_STANDING_ORDER);
  }

  @Test
  @DisplayName("A strategy fill hitting the limit ends the run after retaining an earlier standing order")
  void strategyLimitStopsTheRun() throws Exception {
    Security security = allocation();
    AlgoStrategy strategy = em.createQuery("SELECT s FROM AlgoStrategy s WHERE s.idTenant = ?1", AlgoStrategy.class)
        .setParameter(1, tenantId).getSingleResult();
    strategy.setAlgoStrategyImplementations(AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_MEAN_REVERSION_DIP);
    strategy.setStrategyConfig(tools.jackson.databind.json.JsonMapper.builder().build()
        .writeValueAsString(AlgoMeanReversionDecisionServiceTest.config()));
    em.createQuery(
        "UPDATE Historyquote h SET h.close = 80 WHERE h.idSecuritycurrency = ?1 AND h.date >= ?2 AND h.date <= ?3")
        .setParameter(1, security.getId()).setParameter(2, opening.plusDays(2)).setParameter(3, end).executeUpdate();
    em.flush();
    em.clear();
    Tenant environment = environment();
    standingOrder(environment);
    transactionLimit(2);
    var result = run(environment);
    assertLimitFailure(result, 2);
    assertThat(trailOf(result)).contains(AlgoEventType.DECISION).containsOnlyOnce(AlgoEventType.CASH_STANDING_ORDER);
    assertThat(generatedTrades(result)).isEmpty();
  }

  @Test
  @DisplayName("A missing fill price remains UNAVAILABLE and later standing orders are still booked")
  void ordinaryOrderRefusalDoesNotStopTheRun() throws Exception {
    Security security = allocation();
    em.createQuery("UPDATE Historyquote h SET h.close = 0 WHERE h.idSecuritycurrency = ?1 AND h.date = ?2")
        .setParameter(1, security.getId()).setParameter(2, opening.plusDays(2)).executeUpdate();
    em.flush();
    em.clear();
    Tenant environment = environment();
    standingOrder(environment);
    var result = run(environment);
    assertThat(result.getStatus()).as("%s", result.getFailureMessage()).isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    assertThat(eventsOf(result)).anySatisfy(event -> {
      assertThat(event.getEventType()).isEqualTo(AlgoEventType.UNAVAILABLE);
      assertThat(event.getRationale()).isEqualTo("REPLAY_NO_FILL_PRICE");
    });
    assertThat(generatedCashMovements(result))
        .anySatisfy(transaction -> assertThat(transaction.getTransactionDate()).isAfter(opening.plusDays(2)));
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(ints = { 2, 3 })
  @DisplayName("A REST cash transfer fits exactly at the limit or is rejected before either side is saved")
  void cashTransferUsesBothRows(int maximum) throws Exception {
    Cashaccount original = em.find(Cashaccount.class, cashId);
    Cashaccount target = new Cashaccount("Transfer CHF", 0.0, "CHF", original.getPortfolio());
    target.setIdTenant(tenantId);
    em.persist(target);
    em.flush();
    var withdrawal = new Transaction(original, -100d, TransactionType.WITHDRAWAL, opening.plusDays(1).atTime(12, 0));
    var deposit = new Transaction(target, 100d, TransactionType.DEPOSIT, withdrawal.getTransactionTime());
    var transfer = new grafioschtrader.dto.CashAccountTransfer(withdrawal, deposit);
    transactionLimit(maximum);
    if (maximum == 3) {
      transactionResource.createDoubleTransaction(transfer);
      assertThat(transactions.countByIdTenant(tenantId)).isEqualTo(3);
    } else {
      org.assertj.core.api.Assertions.assertThatThrownBy(() -> transactionResource.createDoubleTransaction(transfer))
          .isInstanceOf(grafioschtrader.exceptions.TransactionLimitExceededException.class);
      assertThat(transactions.countByIdTenant(tenantId)).isEqualTo(1);
    }
  }

  private SecurityActionApplication applyIsinChange(Integer idAction) {
    return securityActions.applyIsinChange(idAction,
        new grafioschtrader.dto.IsinChangeApplyRequestDto(securityActions.previewIsinChange(idAction).planVersion()));
  }

  private void transactionLimit(int maximum) {
    limit(LimitKeyConfig.KEY_TRANSACTION, maximum);
  }

  private void limit(grafiosch.dto.LimitKey key, int maximum) {
    EntityLimit limit = entityLimits.findByLimitTypeAndEntityName(key.limitType().getValue(), key.entityName()).stream()
        .filter(candidate -> key.equals(candidate.getLimitKey()))
        .filter(candidate -> candidate.getIdRole() == null && candidate.getIdUser() == null).findFirst().orElseThrow();
    limit.setLimitValue(maximum);
    em.flush();
    limitService.evictUser(user.getIdUser());
  }

  private void assertLimitFailure(AlgoSimulationResult result, int rows) {
    assertThat(result.getStatus()).as("%s", result.getFailureMessage()).isEqualTo(AlgoSimulationRunStatus.RUN_FAILED);
    assertThat(result.getFailureMessage()).isEqualTo("gt.transaction.limit.exceeded");
    assertThat(source.transactions(result.getIdTenant(), end.plusDays(1))).hasSize(rows);
    assertThat(result.getTotalReturn()).isNull();
  }

  private void standingOrder(Tenant environment) {
    StandingOrderCashaccount order = new StandingOrderCashaccount();
    order.setIdTenant(environment.getId());
    order.setCashaccount(source.cashaccounts(environment.getId()).getFirst());
    order.setCashaccountAmount(100.0);
    order.setTransactionType(TransactionType.DEPOSIT);
    order.setRepeatUnit(RepeatUnit.DAYS);
    order.setRepeatInterval((short) 5);
    order.setPeriodDayPosition(PeriodDayPosition.SPECIFIC_DAY);
    order.setWeekendAdjust(WeekendAdjustType.AFTER);
    order.setQuoteToleranceDays((byte) -3);
    order.setValidFrom(opening.plusDays(1));
    order.setValidTo(end);
    order.setNextExecutionDate(order.getValidFrom());
    em.persist(order);
    em.flush();
  }

  @Test
  void notYetActiveInstrumentDoesNotFailTheInitialPurchase() throws Exception {
    Security security = allocation();
    LocalDate activeFrom = opening.plusDays(2);
    security.setActiveFromDate(activeFrom);
    security.setActiveToDate(end.plusYears(1));
    setRebalancingFrequency(53);
    em.flush();
    var result = run(environment());
    assertThat(result.getStatus()).as("failure: %s", result.getFailureMessage())
        .isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    assertThat(eventsOf(result)).noneMatch(e -> "REPLAY_PURCHASE_INCOMPLETE".equals(e.getRationale()));
    assertThat(generatedTrades(result)).filteredOn(t -> t.getTransactionType() == TransactionType.ACCUMULATE)
        .isNotEmpty().allSatisfy(t -> assertThat(t.getTransactionDate()).isAfterOrEqualTo(activeFrom));
  }

  @Test
  void leftoverStockIsClosedAtLastPriceOnActiveToDate() throws Exception {
    Security security = allocation();
    LocalDate last = opening.plusDays(2);
    security.setActiveToDate(last);
    securityaccount().setFeeModelYaml("""
        rules:
          - name: "Flat"
            condition: "true"
            expression: "7.0"
        """);
    em.flush();
    var result = run(environment());
    assertThat(result.getStatus()).as("failure: %s", result.getFailureMessage())
        .isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    List<Transaction> trades = generatedTrades(result);
    var buy = trades.stream().filter(t -> t.getTransactionType() == TransactionType.ACCUMULATE).findFirst()
        .orElseThrow();
    var close = trades.stream().filter(t -> t.getTransactionType() == TransactionType.REDUCE).findFirst().orElseThrow();
    assertThat(buy.getTransactionDate()).isEqualTo(last);
    assertThat(close.getQuotation()).isEqualTo(PRICE);
    assertThat(close.getTransactionDate()).isEqualTo(last);
    assertThat(close.getTransactionCost()).isEqualTo(7.0);
    assertThat(netUnits(trades, security)).isZero();
    assertThat(trailOf(result)).contains(AlgoEventType.TERMINAL_CLOSE);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource({ "1,4", "5,1" })
  @DisplayName("A purchase before a split is booked at the price of its day and neither day shows a jump")
  void purchaseBeforeASplitIsBookedAtTheTradedPrice(int from, int to) throws Exception {
    Security security = allocation();
    LocalDate splitDate = opening.plusDays(9);
    split(security, splitDate, from, to);
    double factor = (double) to / from;
    Tenant environment = environment();

    var result = completed(run(environment));

    var buy = generatedTrades(result).stream().filter(t -> t.getTransactionType() == TransactionType.ACCUMULATE)
        .findFirst().orElseThrow();
    assertThat(buy.getTransactionDate()).isBefore(splitDate);
    assertThat(buy.getQuotation()).isCloseTo(PRICE * factor, within(1e-9));
    assertThat(-buy.getCashaccountAmount()).isCloseTo(buy.getUnits() * PRICE * factor, within(0.01));
    assertThat(buy.getUnits() * buy.getQuotation()).as("the amount is fully invested").isGreaterThan(99_000);
    assertConstantEquity(environment);
    assertHoldingRows(environment, security, splitDate, factor);
  }

  @Test
  @DisplayName("A purchase on the split date already counts in the new units")
  void purchaseOnTheSplitDateIsNotSplitAgain() throws Exception {
    Security security = allocation();
    LocalDate fillDate = generatedTrades(completed(run(environment()))).getFirst().getTransactionDate();
    split(security, fillDate, 1, 4);
    Tenant environment = environment();

    var result = completed(run(environment));

    assertThat(generatedTrades(result).getFirst()).satisfies(t -> {
      assertThat(t.getTransactionDate()).isEqualTo(fillDate);
      assertThat(t.getQuotation()).isEqualTo(PRICE);
    });
    assertConstantEquity(environment);
  }

  @Test
  @DisplayName("An opening position is valued and enlarged in the units of its day when a split follows")
  void openingPositionBeforeASplitKeepsItsValue() throws Exception {
    Security security = allocation();
    LocalDate splitDate = opening.plusDays(9);
    split(security, splitDate, 1, 4);
    holdInMainTenant(security, 100, 4 * PRICE);
    Tenant environment = copiedEnvironment();

    var result = completed(run(environment));

    assertThat(generatedTrades(result)).isNotEmpty().filteredOn(t -> t.getTransactionDate().isBefore(splitDate))
        .isNotEmpty().allSatisfy(t -> assertThat(t.getQuotation()).isEqualTo(4 * PRICE));
    assertConstantEquity(environment);
    assertHoldingRows(environment, security, splitDate, 4);
  }

  @Test
  @DisplayName("A terminal close after a split converts the last price to the units of the closing day")
  void terminalCloseAfterASplitUsesTheUnitsOfTheClosingDay() throws Exception {
    Security security = allocation();
    LocalDate saturday = opening.plusDays(5);
    LocalDate monday = opening.plusDays(7);
    security.setActiveToDate(saturday);
    split(security, monday, 1, 4);
    holdInMainTenant(security, 100, 4 * PRICE);
    Tenant environment = copiedEnvironment();

    var result = completed(run(environment));

    var trades = source.transactions(environment.getId(), end.plusDays(1)).stream()
        .filter(t -> t.getSecurity() != null && t.getSecurity().getId().equals(security.getId())).toList();
    double heldAfterSplit = 4 * trades.stream().filter(t -> t.getTransactionType() == TransactionType.ACCUMULATE)
        .mapToDouble(Transaction::getUnits).sum();
    assertThat(generatedTrades(result)).filteredOn(t -> t.getTransactionType() == TransactionType.REDUCE)
        .singleElement().satisfies(t -> {
          assertThat(t.getTransactionDate()).isEqualTo(monday);
          assertThat(t.getUnits()).isCloseTo(heldAfterSplit, within(1e-6));
          assertThat(t.getQuotation()).isEqualTo(PRICE);
        });
    assertConstantEquity(environment);
  }

  @Test
  @DisplayName("A terminal close before a later split is booked at the price of its day")
  void terminalCloseBeforeASplitIsBookedAtTheTradedPrice() throws Exception {
    Security security = allocation();
    LocalDate last = opening.plusDays(2);
    security.setActiveToDate(last);
    split(security, opening.plusDays(9), 1, 4);
    Tenant environment = environment();

    var result = completed(run(environment));

    assertThat(generatedTrades(result)).filteredOn(t -> t.getTransactionType() == TransactionType.REDUCE)
        .singleElement().satisfies(t -> {
          assertThat(t.getTransactionDate()).isEqualTo(last);
          assertThat(t.getQuotation()).isEqualTo(4 * PRICE);
        });
    assertConstantEquity(environment);
  }

  /** Replaces the splits of an instrument, whose stored closes of the window are adjusted for it already. */
  private void split(Security security, LocalDate date, int from, int to) {
    em.createQuery("DELETE FROM Securitysplit s WHERE s.idSecuritycurrency = ?1").setParameter(1, security.getId())
        .executeUpdate();
    var split = new grafioschtrader.entities.Securitysplit(security.getId(), date, from, to,
        grafioschtrader.types.CreateType.ADD_MODIFIED_USER);
    split.setCreateModifyTime(opening.atStartOfDay());
    em.persist(split);
    em.flush();
  }

  private AlgoSimulationResult completed(AlgoSimulationResult result) {
    assertThat(result.getStatus()).as("failure: %s", result.getFailureMessage())
        .isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    return result;
  }

  /** The adjusted price never moves in these runs, so any equity but the opening one is an error of the basis. */
  private void assertConstantEquity(Tenant environment) {
    assertThat(replay.equitySeries(environment.getId())).hasSizeGreaterThan(5)
        .allSatisfy(point -> assertThat(point.equity()).as("%s", point.date()).isCloseTo(100_000, within(0.05)));
  }

  /** Units and price factor change on the split date in opposite directions, so that the market value stays. */
  private void assertHoldingRows(Tenant environment, Security security, LocalDate splitDate, double factor) {
    em.flush();
    em.clear();
    var rows = em
        .createQuery(
            "SELECT h FROM HoldSecurityaccountSecurity h WHERE h.idTenant = ?1"
                + " AND h.hssk.idSecuritycurrency = ?2 ORDER BY h.hssk.fromHoldDate",
            grafioschtrader.entities.HoldSecurityaccountSecurity.class)
        .setParameter(1, environment.getId()).setParameter(2, security.getId()).getResultList();
    var before = rows.stream().filter(r -> r.getHssk().getFromHoldDate().isBefore(splitDate)).toList().getLast();
    var after = rows.stream().filter(r -> !r.getHssk().getFromHoldDate().isBefore(splitDate)).findFirst().orElseThrow();
    assertThat(after.getHssk().getFromHoldDate()).isEqualTo(splitDate);
    assertThat(before.getSplitPriceFactor()).isCloseTo(factor, within(1e-9));
    assertThat(after.getSplitPriceFactor()).isCloseTo(1, within(1e-9));
    assertThat(after.getHodlings()).isCloseTo(before.getHodlings() * factor, within(1e-6));
  }

  @Test
  void enabledTaxesUseCapturedModelsAndStoredIncomeWhileQueued() throws Exception {
    Security security = allocation();
    var dividend = new grafioschtrader.entities.Dividend(security.getId(), opening.plusDays(3), opening.plusDays(6),
        2.0, 2.0, "CHF", grafioschtrader.types.CreateType.ADD_MODIFIED_USER);
    dividend.setCreateModifyTime(opening.atStartOfDay());
    em.persist(dividend);
    var countries = em.createQuery("SELECT c FROM TaxCountry c", grafioschtrader.entities.TaxCountry.class)
        .getResultList();
    countries.forEach(country -> country.setTaxModelYaml(null));
    var country = countries.getFirst();
    country.setTaxModelYaml("""
        version: 1
        transactionTaxes:
          rules:
            - name: synthetic trade
              expression: cleanValue * 0.01
        incomeWithholding:
          rules:
            - name: synthetic withholding
              expression: grossIncome * 0.25
        """);
    em.flush();
    Tenant environment = environment();
    var request = new grafioschtrader.algo.SimulationRunRequestDTO();
    request.setEndDate(end);
    request.setApplyTaxModels(true);
    var prepared = replay.prepare(environment.getId(), request, user);
    String captured = prepared.getInputAssumptionsJson();
    em.find(grafioschtrader.entities.TaxCountry.class, country.getIdTaxCountry())
        .setTaxModelYaml("invalid model after submission");
    em.find(grafioschtrader.entities.Dividend.class, dividend.getId()).setAmount(100.0);
    em.flush();
    replay.execute(prepared.getIdTenant(), prepared.getIdSimulationResult(), user);
    login();
    var result = results.findById(prepared.getIdSimulationResult()).orElseThrow();
    assertThat(result.getStatus()).as("failure: %s", result.getFailureMessage())
        .isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    assertThat(result.getInputAssumptionsJson()).isEqualTo(captured);
    assertThat(result.getConventions()).contains("REPLAY_NET_INCOME").doesNotContain("REPLAY_GROSS_DIVIDENDS");
    var ledger = source.transactions(environment.getId(), end.plusDays(1));
    var buy = ledger.stream().filter(t -> t.getTransactionType() == TransactionType.ACCUMULATE).findFirst()
        .orElseThrow();
    assertThat(buy.getTaxCost()).isGreaterThan(0.0);
    var payment = ledger.stream().filter(t -> t.getTransactionType() == TransactionType.DIVIDEND).findFirst()
        .orElseThrow();
    assertThat(payment.getCashaccountAmount()).isCloseTo(buy.getUnits() * 1.5, within(0.011));
    assertThat(payment.getTaxCost()).isCloseTo(buy.getUnits() * 0.5, within(0.011));
    assertThat(result.getTaxIncomeSummaryJson()).contains("withholdingPaid", "netPaid");
    var income = new com.fasterxml.jackson.databind.ObjectMapper().readTree(result.getTaxIncomeSummaryJson())
        .get("income");
    income.forEach(row -> {
      for (String field : List.of("grossPaid", "withholdingPaid", "netPaid", "grossReceivables", "estimatedWithholding",
          "netReceivables", "reconciliation")) {
        double value = row.get(field).asDouble();
        assertThat(value).isEqualTo(DataHelper.round(value, BaseConstants.FID_STANDARD_FRACTION_DIGITS));
      }
      assertThat(row.get("estimatedWithholding").asDouble()).isCloseTo(
          row.get("grossReceivables").asDouble() - row.get("netReceivables").asDouble(), within(0.000000001));
      assertThat(row.get("reconciliation").asDouble()).isCloseTo(
          row.get("netPaid").asDouble() - (row.get("grossPaid").asDouble() - row.get("withholdingPaid").asDouble()),
          within(0.000000001));
    });
  }

  @Test
  void enabledTaxesWithoutModelsCompleteWithOnePersistentRunWarning() throws Exception {
    em.createQuery("SELECT c FROM TaxCountry c", grafioschtrader.entities.TaxCountry.class).getResultList()
        .forEach(country -> country.setTaxModelYaml(null));
    em.flush();
    Tenant environment = environment();
    var request = new grafioschtrader.algo.SimulationRunRequestDTO();
    request.setEndDate(end);
    request.setApplyTaxModels(true);
    var prepared = replay.prepare(environment.getId(), request, user);
    replay.execute(prepared.getIdTenant(), prepared.getIdSimulationResult(), user);
    login();
    var result = results.findById(prepared.getIdSimulationResult()).orElseThrow();
    assertThat(result.getStatus()).isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    var summary = new com.fasterxml.jackson.databind.ObjectMapper().readTree(result.getTaxIncomeSummaryJson());
    assertThat(summary.get("warnings")).hasSize(1);
    assertThat(summary.get("warnings").get(0).get("code").asText()).isEqualTo("TAX_NO_MODELS");
    assertThat(summary.get("warnings").get(0).get("count").asInt()).isEqualTo(1);
  }

  @Test
  @DisplayName("Non-trading dividend payment dates book on the next trading day and repeat runs replace the payments")
  void dividendPaymentsAreCashAndRepeatable() throws Exception {
    Security security = allocation();
    var dividend = new grafioschtrader.entities.Dividend(security.getId(), opening.plusDays(3),
        LocalDate.of(2020, 6, 21), 2.0, 2.0, "CHF", grafioschtrader.types.CreateType.ADD_MODIFIED_USER);
    dividend.setCreateModifyTime(opening.atStartOfDay());
    em.persist(dividend);
    em.flush();
    Tenant environment = environment();
    for (int iteration = 0; iteration < 2; iteration++) {
      AlgoSimulationResult result = run(environment);
      assertThat(result.getStatus()).as("failure: %s", result.getFailureMessage())
          .isEqualTo(AlgoSimulationRunStatus.COMPLETED);
      List<Transaction> ledger = source.transactions(environment.getId(), end.plusDays(1));
      Transaction buy = ledger.stream().filter(t -> t.getTransactionType() == TransactionType.ACCUMULATE).findFirst()
          .orElseThrow();
      List<Transaction> payments = ledger.stream().filter(t -> t.getTransactionType() == TransactionType.DIVIDEND)
          .toList();
      assertThat(payments).singleElement().satisfies(payment -> {
        assertThat(payment.getTransactionDate()).isEqualTo(LocalDate.of(2020, 6, 22));
        assertThat(payment.getCashaccountAmount()).isEqualTo(buy.getUnits() * 2);
        assertThat(payment.isSimulationOpening()).isFalse();
        assertThat(payment.getExDate()).isEqualTo(opening.plusDays(3));
      });
      assertThat(result.getPaidDividends()).isEqualTo(buy.getUnits() * 2);
      assertThat(result.getDividendReceivables()).isZero();
      assertThat(result.getTotalReturn()).isCloseTo(0.02, within(1e-8));
      assertThat(trailOf(result)).containsOnlyOnce(AlgoEventType.DIVIDEND_ENTITLEMENT, AlgoEventType.DIVIDEND_PAYMENT);
    }
  }

  @Test
  @DisplayName("The captured fallback leaves unpaid income in equity without creating spendable cash")
  void missingPaymentDateCreatesTerminalReceivable() throws Exception {
    Security security = allocation();
    var dividend = new grafioschtrader.entities.Dividend(security.getId(), opening.plusDays(3), null, 2.0, 2.0, "CHF",
        grafioschtrader.types.CreateType.ADD_MODIFIED_USER);
    dividend.setCreateModifyTime(opening.atStartOfDay());
    em.persist(dividend);
    em.flush();
    Tenant environment = environment();
    var prepared = replay.prepare(environment.getId(), end, user);
    prepared.setDividendPaymentDelayDays(16);
    replay.execute(prepared.getIdTenant(), prepared.getIdSimulationResult(), user);
    login();
    AlgoSimulationResult result = results.findById(prepared.getIdSimulationResult()).orElseThrow();
    assertThat(result.getStatus()).as("failure: %s", result.getFailureMessage())
        .isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    List<Transaction> ledger = source.transactions(environment.getId(), end.plusDays(1));
    Transaction buy = ledger.stream().filter(t -> t.getTransactionType() == TransactionType.ACCUMULATE).findFirst()
        .orElseThrow();
    assertThat(ledger).noneMatch(t -> t.getTransactionType() == TransactionType.DIVIDEND);
    assertThat(result.getPaidDividends()).isZero();
    assertThat(result.getDividendReceivables()).isEqualTo(buy.getUnits() * 2);
    assertThat(result.getTotalReturn()).isCloseTo(0.02, within(1e-8));
  }

  @Test
  @DisplayName("Foreign dividend payments use historical settlement and reporting exchange rates")
  void foreignDividendPayment() throws Exception {
    Security security = foreignAllocation();
    var dividend = new grafioschtrader.entities.Dividend(security.getId(), opening.plusDays(3), opening.plusDays(7),
        2.0, 2.0, "USD", grafioschtrader.types.CreateType.ADD_MODIFIED_USER);
    dividend.setCreateModifyTime(opening.atStartOfDay());
    em.persist(dividend);
    em.flush();
    AlgoSimulationResult result = run(environment());
    assertThat(result.getStatus()).as("failure: %s", result.getFailureMessage())
        .isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    List<Transaction> ledger = source.transactions(result.getIdTenant(), end.plusDays(1));
    Transaction buy = ledger.stream().filter(t -> t.getTransactionType() == TransactionType.ACCUMULATE).findFirst()
        .orElseThrow();
    Transaction payment = ledger.stream().filter(t -> t.getTransactionType() == TransactionType.DIVIDEND).findFirst()
        .orElseThrow();
    assertThat(payment.getCashaccount().getCurrency()).isEqualTo("CHF");
    assertThat(payment.getCurrencyExRate()).isCloseTo(USD_CHF, within(1e-8));
    assertThat(result.getPaidDividends()).isCloseTo(buy.getUnits() * 2 * USD_CHF, within(0.01));
    assertThat(result.getDividendReceivables()).isZero();
  }

  // -----------------------------------------------------------------------------------------------------------------
  // Simulation run log
  // -----------------------------------------------------------------------------------------------------------------

  @Test
  @DisplayName("The run log tells a monthly from a daily signal by its start profile and counts the signal checks")
  void runLogRecordsStartProfileAndCountersOfExposureRuns() throws Exception {
    Security security = allocation();
    exposurePrices(security, 100);
    AlgoStrategy signal = exposureStrategy(topId, null, "SAMPLE_MONTH_END", "PRICE > 100", "PRICE < 100");
    Tenant environment = environment();

    var monthlyResult = runMeasured(environment);
    // The environment has one result row, which the second run reuses, so the figures of the first are kept now.
    int monthlyTotal = monthlyResult.getTradingDaysTotal();
    int monthlyDone = monthlyResult.getTradingDaysDone();
    // The replay clears the persistence context, so the strategy is read again before it is changed.
    AlgoStrategy reloaded = em.find(AlgoStrategy.class, signal.getId());
    reloaded.setStrategyConfig(reloaded.getStrategyConfig().replace("SAMPLE_MONTH_END", "SAMPLE_DAILY"));
    em.flush();
    var dailyResult = runMeasured(environment);

    List<AlgoSimulationRunLog> logs = newRunLogs();
    assertThat(logs).hasSize(2).allSatisfy(log -> {
      assertThat(log.getOutcome()).isEqualTo(AlgoSimulationRunLogService.OUTCOME_COMPLETED);
      assertThat(log.getStrategyImpls())
          .contains(String.valueOf(AlgoStrategyImplementationType.AS_EXPOSURE_SIGNAL.getValue()));
      assertThat(log.getInstruments()).isPositive();
      assertThat(log.getMeanReversionScopes()).isZero();
      assertThat(log.getOpeningWithPositions()).isFalse();
      assertThat(log.getFailedStep()).isNull();
      int steps = log.getMsInit() + log.getMsValuation() + log.getMsRebalancing() + log.getMsExposure()
          + log.getMsMeanReversion() + log.getMsIncome() + log.getMsFinish();
      assertThat((long) steps).isLessThanOrEqualTo(log.getDurationMs());
      assertThat(log.getTimelineDates()).isGreaterThanOrEqualTo(log.getTradingDaysDone());
    });
    AlgoSimulationRunLog monthly = logs.getFirst();
    AlgoSimulationRunLog daily = logs.getLast();
    assertThat(monthly.getTradingDaysPlanned()).isEqualTo(monthlyTotal);
    assertThat(monthly.getTradingDaysDone()).isEqualTo(monthlyDone);
    assertThat(List.of(monthly.getExposureSeriesDaily(), monthly.getExposureSeriesWeekly(),
        monthly.getExposureSeriesMonthly())).containsExactly(0, 0, 1);
    assertThat(
        List.of(daily.getExposureSeriesDaily(), daily.getExposureSeriesWeekly(), daily.getExposureSeriesMonthly()))
            .containsExactly(1, 0, 0);
    assertThat(daily.getExposureChecks()).isEqualTo(dailyResult.getTradingDaysDone())
        .isGreaterThan(monthly.getExposureChecks());
    assertThat(daily.getTransactionsBooked()).isEqualTo(generatedTrades(dailyResult).size());
  }

  @Test
  @DisplayName("A failed run is logged with the step it failed in and without metrics of later steps")
  void runLogRecordsAFailedRun() throws Exception {
    Security security = asDirectBond(allocation());
    setBondTerms(security, 12d, grafioschtrader.types.CouponDayCount.ACT_ACT_ICMA);
    security.setActiveFromDate(opening.minusYears(1));
    security.setActiveToDate(opening);
    em.flush();
    holdInMainTenant(security, 10);
    Tenant environment = copiedEnvironment();
    int openingTransactions = source.transactions(environment.getId(), end.plusDays(1)).size();
    EntityLimit transactionLimit = entityLimits
        .findByLimitTypeAndEntityName(LimitKeyConfig.KEY_TRANSACTION.limitType().getValue(),
            LimitKeyConfig.KEY_TRANSACTION.entityName())
        .stream().filter(limit -> LimitKeyConfig.KEY_TRANSACTION.equals(limit.getLimitKey()))
        .filter(limit -> limit.getIdRole() == null && limit.getIdUser() == null).findFirst().orElseThrow();
    transactionLimit.setLimitValue(openingTransactions);
    em.flush();
    limitService.evictUser(user.getIdUser());

    assertThat(runMeasured(environment).getStatus()).isEqualTo(AlgoSimulationRunStatus.RUN_FAILED);

    assertThat(newRunLogs()).singleElement().satisfies(log -> {
      assertThat(log.getOutcome()).isEqualTo(AlgoSimulationRunLogService.OUTCOME_RUN_FAILED);
      assertThat(log.getFailedStep()).isNotNull();
      assertThat(log.getDurationMs()).isNotNull();
      assertThat(log.getOpeningWithPositions()).isTrue();
      assertThat(log.getTransactionsBooked()).isZero();
    });
  }

  @Test
  @DisplayName("A run cancelled before its first trading day is logged with no evaluated day")
  void runLogRecordsACancellationBeforeTheFirstDay() throws Exception {
    Tenant environment = environment();
    var measurement = new AlgoReplayRunMeasurement();
    var prepared = replay.prepare(environment.getId(), requestUntil(end), user, measurement);
    assertThat(registry.reserve(environment.getId())).isTrue();
    assertThat(registry.cancel(environment.getId())).isTrue();

    replay.execute(prepared.getIdTenant(), prepared.getIdSimulationResult(), user, measurement);
    login();

    assertThat(results.findById(prepared.getIdSimulationResult()).orElseThrow().getStatus())
        .isEqualTo(AlgoSimulationRunStatus.CANCELLED);
    assertThat(newRunLogs()).singleElement().satisfies(log -> {
      assertThat(log.getOutcome()).isEqualTo(AlgoSimulationRunLogService.OUTCOME_CANCELLED);
      assertThat(log.getTradingDaysDone()).isZero();
      assertThat(log.getFailedStep()).isNull();
      assertThat(log.getMsInit()).isNotNull();
    });
  }

  @Test
  @DisplayName("A request above the day limit is refused and logged with its horizon but without a worker time")
  void runLogRecordsARefusalByTheDayLimit() throws Exception {
    Tenant environment = environment();
    Globalparameters limit = em.find(Globalparameters.class,
        GlobalParamKeyDefault.GLOB_KEY_SIMULATION_MAX_RUN_TRADING_DAYS);
    if (limit == null) {
      limit = new Globalparameters(GlobalParamKeyDefault.GLOB_KEY_SIMULATION_MAX_RUN_TRADING_DAYS);
      em.persist(limit);
    }
    limit.setPropertyInt(GlobalParamKeyDefault.MIN_SIMULATION_MAX_RUN_TRADING_DAYS);
    em.flush();

    assertViolation(() -> replay.submit(environment.getId(), opening.plusYears(2)), "end.date",
        "gt.simulation.run.too.long");

    assertThat(newRunLogs()).singleElement().satisfies(log -> {
      assertThat(log.getOutcome()).isEqualTo(AlgoSimulationRunLogService.OUTCOME_REJECTED_LIMIT);
      assertThat(log.getTradingDaysPlanned()).isGreaterThan(GlobalParamKeyDefault.MIN_SIMULATION_MAX_RUN_TRADING_DAYS);
      assertThat(log.getDurationMs()).isNull();
      assertThat(log.getInstruments()).isNull();
    });
    assertThat(registry.isReserved(environment.getId())).isFalse();
  }

  /** Runs a replay the way submit does, with the measurement carried from prepare to the worker. */
  private AlgoSimulationResult runMeasured(Tenant environment) {
    var measurement = new AlgoReplayRunMeasurement();
    var prepared = replay.prepare(environment.getId(), requestUntil(end), user, measurement);
    replay.execute(prepared.getIdTenant(), prepared.getIdSimulationResult(), user, measurement);
    login();
    return results.findById(prepared.getIdSimulationResult()).orElseThrow();
  }

  private static grafioschtrader.algo.SimulationRunRequestDTO requestUntil(LocalDate endDate) {
    var request = new grafioschtrader.algo.SimulationRunRequestDTO();
    request.setEndDate(endDate);
    return request;
  }

  /**
   * The run log is written in a transaction of its own, which this rolled back test transaction cannot see and does not
   * undo; it is read and cleaned in transactions of their own as well.
   */
  private List<AlgoSimulationRunLog> newRunLogs() {
    return inOwnTransaction(() -> runLogs.findAll().stream().filter(log -> log.getIdRunLog() > lastRunLogId)
        .sorted(Comparator.comparing(AlgoSimulationRunLog::getIdRunLog)).toList());
  }

  private <T> T inOwnTransaction(java.util.function.Supplier<T> work) {
    var template = new TransactionTemplate(transactionManager);
    template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    return template.execute(_ -> work.get());
  }

  @BeforeEach
  void rememberRunLog() {
    lastRunLogId = inOwnTransaction(
        () -> runLogs.findAll().stream().mapToInt(AlgoSimulationRunLog::getIdRunLog).max().orElse(0));
  }

  @AfterEach
  void removeRunLogs() {
    inOwnTransaction(() -> {
      runLogs.deleteAll(runLogs.findAll().stream().filter(log -> log.getIdRunLog() > lastRunLogId).toList());
      return null;
    });
  }

  @Autowired
  private AlgoReplayRunRegistry registry;
  @Autowired
  private AlgoSimulationRunLogJpaRepository runLogs;
  @Autowired
  private PlatformTransactionManager transactionManager;
  private int lastRunLogId;

  @PersistenceContext
  private EntityManager em;
  @Autowired
  private SimulationTenantService simulations;
  @Autowired
  private AlgoHistoricalReplayService replay;
  @Autowired
  private AlgoSimulationResultJpaRepository results;
  @Autowired
  private AlgoEventLogJpaRepository events;
  @Autowired
  private SimulationSourceRepository source;
  @Autowired
  private HoldCashaccountBalanceJpaRepository balances;
  @Autowired
  private grafioschtrader.repository.HoldSecurityaccountSecurityJpaRepository securityHoldings;
  @Autowired
  private EntityLimitJpaRepository entityLimits;
  @Autowired
  private EntityLimitService limitService;
  @Autowired
  private StandingOrderJpaRepository standingOrders;
  @Autowired
  private SecurityActionService securityActions;
  @Autowired
  private MergerActionService mergerActions;
  @Autowired
  private TransactionJpaRepository transactions;
  @Autowired
  private grafioschtrader.rest.TransactionResource transactionResource;

  /** One closing price for the whole window, so a checkpoint can only be reached by the interval, not by a move. */
  private static final double PRICE = 100.0;

  /** One exchange rate for the whole window, for the same reason and so that an amount can be asserted exactly. */
  private static final double USD_CHF = 0.9;

  private final LocalDate opening = LocalDate.of(2020, 6, 15);
  private final LocalDate end = LocalDate.of(2020, 6, 30);
  private Integer tenantId;
  private Integer topId;
  private Integer cashId;
  private Integer usdCashId;
  private User user;

  @BeforeEach
  void fixture() {
    Tenant tenant = new Tenant("Replay integration", "CHF", 0, TenantKindType.MAIN, false);
    em.persist(tenant);
    tenantId = tenant.getId();
    user = new User(tenantId);
    user.setIdUser(0);
    login();
    Portfolio portfolio = new Portfolio(tenantId, "Replay portfolio", "CHF");
    em.persist(portfolio);
    Cashaccount cash = new Cashaccount("Replay CHF", 0.0, "CHF", portfolio);
    cash.setIdTenant(tenantId);
    em.persist(cash);
    cashId = cash.getId();
    // A second account, in another currency and left empty unless a test funds it. Neither may be overdrawn - the
    // constructor takes an opening balance, not a borrowing rate - which is what makes the funding rules observable.
    Cashaccount usdCash = new Cashaccount("Replay USD", 0.0, "USD", portfolio);
    usdCash.setIdTenant(tenantId);
    em.persist(usdCash);
    usdCashId = usdCash.getId();
    Transaction deposit = new Transaction(cash, 100000.0, TransactionType.DEPOSIT, opening.atTime(23, 59));
    deposit.setIdTenant(tenantId);
    em.persist(deposit);
    Watchlist watchlist = new Watchlist(tenantId, "Replay universe");
    watchlist.setSecuritycurrencyList(new ArrayList<>());
    em.persist(watchlist);
    AlgoTop top = new AlgoTop();
    top.setIdTenant(tenantId);
    top.setName("Replay shared");
    top.setPercentage(100f);
    top.setIdWatchlist(watchlist.getId());
    em.persist(top);
    topId = top.getId();
    em.flush();
    em.clear();
    seedTradingDays();
    balances.createCashaccountBalanceEntireByTenant(tenantId);
  }

  /**
   * The application wide trading calendar is written by a scheduled task rather than seeded with the test data, so
   * without this the date loop of a run visits no day and every assertion about it would hold vacuously.
   */
  private void seedTradingDays() {
    for (LocalDate date = opening; !date.isAfter(end); date = date.plusDays(1)) {
      if (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY
          || em.find(TradingDaysPlus.class, date) != null) {
        continue;
      }
      em.persist(new TradingDaysPlus(date));
    }
    em.flush();
  }

  @AfterEach
  void clearAuthentication() {
    if (user != null) {
      limitService.evictUser(user.getIdUser());
    }
    SecurityContextHolder.clearContext();
  }

  /** The worker clears the security context when it finishes, so the assertions afterwards restore it. */
  private void login() {
    var authentication = new UsernamePasswordAuthenticationToken("replay", "", List.of());
    authentication.setDetails(user);
    SecurityContextHolder.getContext().setAuthentication(authentication);
  }

  private Tenant environment() throws Exception {
    return environment(Map.of(cashId, 100000.0));
  }

  private Tenant environment(Map<Integer, Double> cashBalances) throws Exception {
    // A cash-only replay still needs a complete top-level weighting for the readiness gate. An empty bucket is
    // allowed to stay uninvested, and leaves the ledger expectations of these tests unchanged.
    if (em.createQuery("SELECT COUNT(a) FROM AlgoAssetclass a WHERE a.idAlgoAssetclassParent = ?1", Long.class)
        .setParameter(1, topId).getSingleResult() == 0) {
      AlgoAssetclass bucket = new AlgoAssetclass();
      bucket.setIdTenant(tenantId);
      bucket.setIdAlgoAssetclassParent(topId);
      bucket.setPercentage(100f);
      bucket.setName("Replay cash only");
      em.persist(bucket);
    }
    SimulationTenantCreateDTO dto = new SimulationTenantCreateDTO();
    dto.setIdAlgoTop(topId);
    dto.setTenantName("Replay environment");
    dto.setInitializationMode(SimulationInitializationMode.MANUAL_CASH);
    dto.setSimulationStartDate(opening);
    dto.setCashBalances(cashBalances);
    return simulations.createSimulationTenant(dto);
  }

  private AlgoSimulationResult run(Tenant environment) {
    var prepared = replay.prepare(environment.getId(), end, user);
    replay.execute(prepared.getIdTenant(), prepared.getIdSimulationResult(), user);
    login();
    return results.findById(prepared.getIdSimulationResult()).orElseThrow();
  }

  @Test
  @DisplayName("Replay removes all four transfer bookings, preserves the opening ledger and isolates other tenants")
  void replayRemovesUserSecurityTransfers() throws Exception {
    Security security = tradeableChfInstrument();
    priceEveryDay(security);
    securityaccount();
    Tenant environment = environment();
    Tenant sibling = environment();
    var openingLedger = ledgerSnapshot(environment.getId());
    SecurityTransfer mainTransfer = userTransfer(tenantId, security);
    SecurityTransfer siblingTransfer = userTransfer(sibling.getId(), security);
    SecurityTransfer transfer = userTransfer(environment.getId(), security);
    var transferBookings = transactions.findByIdSecurityTransfer(transfer.getId()).stream().map(Transaction::getId)
        .toList();
    assertThat(transferBookings).hasSize(4);
    var mainLedger = ledgerSnapshot(tenantId);
    var siblingLedger = ledgerSnapshot(sibling.getId());

    var result = run(environment);

    assertThat(result.getStatus()).as("%s", result.getFailureMessage()).isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    assertThat(em.find(SecurityTransfer.class, transfer.getId())).isNull();
    assertThat(transactions.findAllById(transferBookings)).isEmpty();
    assertThat(ledgerSnapshot(environment.getId())).isEqualTo(openingLedger);
    assertThat(ledgerSnapshot(tenantId)).isEqualTo(mainLedger);
    assertThat(ledgerSnapshot(sibling.getId())).isEqualTo(siblingLedger);
    assertThat(em.find(SecurityTransfer.class, mainTransfer.getId())).isNotNull();
    assertThat(em.find(SecurityTransfer.class, siblingTransfer.getId())).isNotNull();
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = { false, true })
  @DisplayName("Replay removes action applications with or without SELL/BUY pairs and allows applying the action again")
  void replayRemovesUserSecurityActionApplications(boolean withPair) throws Exception {
    Security security = tradeableChfInstrument();
    priceEveryDay(security);
    Security successor = em
        .createQuery("SELECT s FROM Security s WHERE s.idSecuritycurrency <> ?1"
            + " AND s.isin IS NOT NULL AND s.currency = 'CHF' ORDER BY s.idSecuritycurrency", Security.class)
        .setParameter(1, security.getId()).setMaxResults(1).getSingleResult();
    SecurityAction action = new SecurityAction();
    action.setSecurityOld(security);
    action.setSecurityNew(successor);
    action.setIsinOld(security.getIsin());
    action.setIsinNew(successor.getIsin());
    action.setActionDate(opening.plusDays(withPair ? 3 : 1));
    action.setCreatedBy(0);
    // The column is a DATETIME since V0.37.2: an explicit NULL is refused rather than replaced by the default.
    action.setCreationTime(LocalDateTime.now());
    em.persist(action);
    securityaccount();
    Tenant environment = environment();
    var openingLedger = ledgerSnapshot(environment.getId());
    userPurchase(tenantId, security);
    SecurityActionApplication mainApplication = applyIsinChange(action.getId());
    var mainLedger = ledgerSnapshot(tenantId);
    Transaction purchase = userPurchase(environment.getId(), security);
    SecurityActionApplication application = applyIsinChange(action.getId());
    em.flush();
    em.clear();
    int appliedCount = em.find(SecurityAction.class, action.getId()).getAppliedCount();
    if (withPair) {
      assertThat(application.getIdTransactionSell()).isNotNull();
      assertThat(application.getIdTransactionBuy()).isNotNull();
    } else {
      assertThat(application.getIdTransactionSell()).isNull();
      assertThat(application.getIdTransactionBuy()).isNull();
      assertThat(em.find(Transaction.class, purchase.getId()).getSecurity().getId()).isEqualTo(successor.getId());
      assertThat(em.find(Transaction.class, purchase.getId()).getIdSecurityActionApp()).isEqualTo(application.getId());
    }
    login();

    var result = run(environment);

    assertThat(result.getStatus()).as("%s", result.getFailureMessage()).isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    assertThat(em.find(SecurityActionApplication.class, application.getId())).isNull();
    assertThat(em.find(SecurityAction.class, action.getId()).getAppliedCount()).isEqualTo(appliedCount);
    assertThat(ledgerSnapshot(environment.getId())).isEqualTo(openingLedger);
    assertThat(ledgerSnapshot(tenantId)).isEqualTo(mainLedger);
    assertThat(em.find(SecurityActionApplication.class, mainApplication.getId())).isNotNull();
    userPurchase(environment.getId(), security);
    assertThat(applyIsinChange(action.getId()).getId()).isNotEqualTo(application.getId());
  }

  @Test
  @DisplayName("A merger is booked at the prices traded on its date, also when both securities are split later")
  void mergerUsesThePricesTradedOnItsDate() throws Exception {
    Security security = allocation();
    Security delivered = deliveredSecurity(security, 200);
    split(security, opening.plusDays(9), 1, 4);
    split(delivered, opening.plusDays(9), 1, 4);
    Tenant environment = environment();
    LocalDate actionDate = opening.plusDays(3);
    em.createQuery("DELETE FROM Historyquote h WHERE h.idSecuritycurrency = ?1 AND h.date = ?2")
        .setParameter(1, delivered.getId()).setParameter(2, actionDate).executeUpdate();
    SecurityAction action = action(SecurityActionType.MERGER, security, delivered, actionDate);

    var result = completed(run(environment));

    assertThat(result.getConventions()).contains("REPLAY_SECURITY_ACTIONS_BOOKED")
        .doesNotContain("REPLAY_SECURITY_ACTIONS_INCOMPLETE");
    assertThat(result.getConventions().length()).isLessThan(1000);
    // Frozen as traded: the stored closes of 200 are adjusted for the later split 1:4 of the delivered one
    var inputs = AlgoReplayInputs.read(result.getInputAssumptionsJson());
    assertThat(inputs.instruments()).containsKey(delivered.getId());
    assertThat(inputs.actionsOrEmpty()).singleElement().satisfies(frozen -> {
      assertThat(frozen.id()).isEqualTo(action.getId());
      assertThat(frozen.unavailable()).isNull();
      assertThat(frozen.newPrice()).isEqualTo(800);
      assertThat(frozen.newPriceDate()).isEqualTo(actionDate.plusDays(1));
    });
    var legs = applicationLegs(result);
    assertThat(legs).hasSize(2);
    double units = legs.getFirst().getUnits();
    assertThat(units).as("bought at 400").isEqualTo(250);
    assertThat(legs.getLast().getQuotation()).isEqualTo(800);
    assertThat(legs.getLast().getUnits()).isCloseTo(units / 3, within(1e-9));
    assertThat(replay.equitySeries(environment.getId())).filteredOn(point -> !point.date().isBefore(actionDate))
        .as("the split changes no value").hasSizeGreaterThan(5)
        .allSatisfy(point -> assertThat(point.equity()).isCloseTo(units / 3 * 800, within(0.01)));
    assertHoldingsMatchTheLedger(environment);
  }

  /**
   * A merger that pays 10.00 in cash and one successor share at 180.00 for two old units, so that one old unit at 100
   * keeps its value. The successor was already traded at 500 and has its next close {@code daysToFirstClose} later.
   */
  private Security mergerOf(Security old, LocalDate date, int daysToFirstClose, Double fractionPrice) {
    Security successor = deliveredSecurity(old, 180);
    em.createQuery("UPDATE Historyquote h SET h.close = 500 WHERE h.idSecuritycurrency = ?1 AND h.date < ?2")
        .setParameter(1, successor.getId()).setParameter(2, date).executeUpdate();
    em.createQuery("DELETE FROM Historyquote h WHERE h.idSecuritycurrency = ?1 AND h.date >= ?2 AND h.date < ?3")
        .setParameter(1, successor.getId()).setParameter(2, date).setParameter(3, date.plusDays(daysToFirstClose))
        .executeUpdate();
    em.createQuery("DELETE FROM Historyquote h WHERE h.idSecuritycurrency = ?1 AND h.date < ?2")
        .setParameter(1, old.getId()).setParameter(2, opening).executeUpdate();
    SecurityAction action = action(SecurityActionType.MERGER, old, successor, date);
    action.setFromFactor(2);
    action.setToFactor(1);
    action.setCashAmount(10.0);
    action.setFractionPrice(fractionPrice);
    em.flush();
    em.clear();
    return em.find(Security.class, successor.getId());
  }

  private SecurityAction actionOn(Security old) {
    return em
        .createQuery("SELECT a FROM SecurityAction a WHERE a.securityOld.idSecuritycurrency = ?1", SecurityAction.class)
        .setParameter(1, old.getId()).getSingleResult();
  }

  private enum MergerForm {
    CONTINUES, ENDS_ON_THE_DATE, ENDS_EARLIER, CASH_ONLY
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(MergerForm.class)
  @DisplayName("A merger settles the position at the value received, and nothing trades the old security afterwards")
  void mergerSettlesThePosition(MergerForm form) throws Exception {
    Security security = allocation();
    setRebalancingFrequency(53);
    LocalDate date = opening.plusDays(8);
    Security successor = mergerOf(security, date, 2, null);
    boolean cashOnly = form == MergerForm.CASH_ONLY;
    if (form == MergerForm.ENDS_ON_THE_DATE || form == MergerForm.ENDS_EARLIER) {
      em.find(Security.class, security.getId())
          .setActiveToDate(form == MergerForm.ENDS_EARLIER ? date.minusDays(4) : date);
    } else if (cashOnly) {
      SecurityAction action = actionOn(security);
      action.setSecurityNew(null);
      action.setIsinNew(null);
      action.setFromFactor(null);
      action.setToFactor(null);
      action.setCashAmount(100.0);
    }
    em.flush();
    em.clear();
    Tenant environment = environment();

    var result = completed(run(environment));

    assertConstantEquity(environment);
    var sale = org.assertj.core.groups.Tuple.tuple(security.getId(), TransactionType.REDUCE, 1000.0, 100.0, 100_000.0);
    var purchase = org.assertj.core.groups.Tuple.tuple(successor.getId(), TransactionType.ACCUMULATE, 500.0, 180.0,
        -90_000.0);
    var legs = applicationLegs(result);
    assertThat(legs)
        .extracting(t -> t.getSecurity().getId(), Transaction::getTransactionType, Transaction::getUnits,
            Transaction::getQuotation, Transaction::getCashaccountAmount)
        .containsExactlyElementsOf(cashOnly ? List.of(sale) : List.of(sale, purchase));
    assertThat(legs).allSatisfy(leg -> {
      assertThat(leg.getTransactionTime()).isEqualTo(date.atStartOfDay());
      assertThat(leg.getSecurityActionRole()).isNull();
      assertThat(leg.getIdAlgoStrategy()).isNull();
      assertThat(leg.isSimulationOpening()).isFalse();
    });
    assertThat(legs.getFirst().getConnectedIdTransaction()).isEqualTo(cashOnly ? null : legs.getLast().getId());
    assertThat(generatedTrades(result)).filteredOn(t -> t.getIdSecurityActionApp() == null)
        .as("only the purchase at the beginning").singleElement()
        .satisfies(t -> assertThat(t.getTransactionDate()).isBefore(date));
    assertThat(trailOf(result)).doesNotContain(AlgoEventType.TERMINAL_CLOSE);
    assertThat(eventsOf(result)).filteredOn(e -> e.getEventType() == AlgoEventType.SECURITY_ACTION).singleElement()
        .satisfies(row -> {
          assertThat(row.getRationale()).isEqualTo("REPLAY_ACTION_MERGER");
          assertThat(row.getIdSecuritycurrency()).isEqualTo(security.getId());
          assertThat(row.getUnits()).isEqualTo(1000);
          assertThat(row.getPrice()).isEqualTo(100);
          assertThat(row.getAmount()).isEqualTo(cashOnly ? 100_000 : 10_000);
          if (cashOnly) {
            assertThat(row.getDetails()).contains("100.00 CHF").doesNotContain(successor.getName());
          } else {
            assertThat(row.getDetails()).startsWith("500 " + successor.getName() + " (2:1)").contains("10.00 CHF",
                date.plusDays(2).toString());
          }
        });
    assertThat(result.getTotalTrades()).as("the merger closes the trade").isEqualTo(1);
    assertThat(result.getConventions()).doesNotContain("REPLAY_SECURITY_ACTIONS_INCOMPLETE");
    assertHoldingsMatchTheLedger(environment);
  }

  @Test
  @DisplayName("Every securities account settles its own part of a merger, and a second run gives the same result")
  void mergerSettlesFractionsPerAccount() throws Exception {
    Security security = allocation();
    LocalDate date = opening.plusDays(3);
    Security successor = mergerOf(security, date, 0, 200.0);
    holdInMainTenant(security, 695);
    secondCustodyHolds(security, 305);
    var clientLedger = ledgerSnapshot(tenantId);
    Tenant environment = copiedEnvironment();
    var shared = sharedRows(environment);

    var first = completed(run(environment));

    assertThat(sharedRows(environment)).as("splits, tasks, quotes and the data of other clients").isEqualTo(shared);
    assertThat(applicationLegs(first)).hasSize(6);
    assertThat(applicationLegs(first).stream().filter(t -> t.getQuotation() == 200)).hasSize(2).allSatisfy(t -> {
      assertThat(t.getUnits()).isEqualTo(0.5);
      assertThat(t.getCashaccountAmount()).isEqualTo(100);
      assertThat(t.getSecurity().getId()).isEqualTo(successor.getId());
      assertThat(t.getTransactionType()).isEqualTo(TransactionType.REDUCE);
    });
    assertThat(netUnits(source.transactions(environment.getId(), end.plusDays(1)), successor)).isEqualTo(499);
    assertThat(netUnits(source.transactions(environment.getId(), end.plusDays(1)), security)).isZero();
    var rows = eventsOf(first).stream().filter(e -> e.getEventType() == AlgoEventType.SECURITY_ACTION).toList();
    assertThat(rows).extracting(AlgoEventLog::getUnits, AlgoEventLog::getAmount).containsExactlyInAnyOrder(
        org.assertj.core.groups.Tuple.tuple(695.0, 7050.0), org.assertj.core.groups.Tuple.tuple(305.0, 3150.0));
    assertThat(rows).anySatisfy(row -> assertThat(row.getDetails())
        .startsWith("347.5 " + successor.getName() + " (2:1)").contains("0.5", "200.00", "10.00 CHF"));
    assertHoldingsMatchTheLedger(environment);

    var figures = tradeFigures(first);
    var equity = replay.equitySeries(environment.getId());
    assertThat(first.getTotalTrades()).as("one position over both accounts").isEqualTo(1);
    var second = completed(run(environment));
    assertThat(tradeFigures(second)).isEqualTo(figures);
    assertThat(replay.equitySeries(environment.getId())).isEqualTo(equity);
    assertThat(second.getTotalTrades()).isEqualTo(1);
    assertThat(applicationLegs(second)).filteredOn(t -> t.getConnectedIdTransaction() != null).hasSize(4);
    assertThat(ledgerSnapshot(tenantId)).as("the client is untouched").isEqualTo(clientLedger);
  }

  @Test
  @DisplayName("Runs of two environments do not count as applied, only the client that applies the action does")
  void runsDoNotChangeTheAppliedCount() throws Exception {
    Security security = allocation();
    isinChangeOf(security, opening.plusDays(3), null);
    Integer idAction = actionOn(security).getId();
    for (Tenant environment : List.of(environment(), environment())) {
      assertThat(applicationLegs(completed(run(environment)))).hasSize(2);
    }
    assertAppliedCount(idAction, 0);
    assertViolation(() -> securityActions.deleteSecurityAction(idAction), "id.security.action",
        "gt.security.action.has.simulations");
    securityaccount();
    userPurchase(tenantId, security);
    applyIsinChange(idAction);
    assertAppliedCount(idAction, 1);
    login();
    assertThat(applicationLegs(completed(run(environment())))).hasSize(2);
    assertAppliedCount(idAction, 1);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = { "DELETED", "RATIO", "CASH" })
  @DisplayName("A merger deleted or changed after the start of a run ends it before the booking")
  void changedMergerEndsTheRun(String change) throws Exception {
    Security security = allocation();
    LocalDate date = opening.plusDays(3);
    mergerOf(security, date, 0, null);
    Tenant environment = environment();
    var prepared = replay.prepare(environment.getId(), end, user);
    em.flush();
    SecurityAction action = actionOn(security);
    if ("DELETED".equals(change)) {
      em.remove(action);
    } else if ("RATIO".equals(change)) {
      action.setFromFactor(3);
    } else {
      action.setCashAmount(11.0);
    }
    em.flush();
    em.clear();

    replay.execute(environment.getId(), prepared.getId(), user);
    login();

    var result = results.findById(prepared.getId()).orElseThrow();
    assertThat(result.getStatus()).isEqualTo(AlgoSimulationRunStatus.RUN_FAILED);
    assertThat(result.getFailureMessage()).startsWith("gt.simulation.run.action.changed: " + date)
        .contains(security.getName());
    assertThat(applicationLegs(result)).isEmpty();
  }

  @Test
  @DisplayName("No order before the first close of a merger successor depends on that close")
  void ordersBeforeTheFirstCloseOfTheSuccessorDoNotDependOnIt() throws Exception {
    Security security = allocation();
    LocalDate date = opening.plusDays(7);
    LocalDate firstClose = date.plusDays(3);
    Security successor = mergerOf(security, date, 3, null);
    // The strategy names the successor as well, so it trades it before the merger and after its first close
    AlgoSecurity first = em.createQuery("SELECT m FROM AlgoSecurity m WHERE m.idTenant = ?1", AlgoSecurity.class)
        .setParameter(1, tenantId).getSingleResult();
    first.setPercentage(50f);
    AlgoSecurity second = new AlgoSecurity();
    second.setIdTenant(tenantId);
    second.setIdAlgoSecurityParent(first.getIdAlgoSecurityParent());
    second.setPercentage(50f);
    second.setSecurity(successor);
    em.persist(second);
    em.find(AlgoTop.class, topId).setPercentage(60f);
    setRebalancingFrequency(53);
    Tenant environment = environment();
    List<List<List<Object>>> orders = new ArrayList<>();
    for (double price : new double[] { 180, 900 }) {
      closesFrom(successor, firstClose, price);
      var result = completed(run(environment));
      assertThat(applicationLegs(result)).hasSize(2);
      assertThat(eventsOf(result))
          .filteredOn(e -> !e.getEventDate().isBefore(date) && e.getEventType() != AlgoEventType.SECURITY_ACTION)
          .as("the checkpoint of the second week waits for the first close").extracting(AlgoEventLog::getEventDate)
          .contains(firstClose).noneMatch(day -> day.isBefore(firstClose));
      assertThat(generatedTrades(result)).filteredOn(t -> t.getTransactionDate().isAfter(date))
          .as("only the higher price asks for a sale").hasSize(price == 900 ? 1 : 0)
          .allSatisfy(t -> assertThat(t.getSecurity().getId()).isEqualTo(successor.getId()));
      orders.add(eventsOf(result).stream()
          .filter(e -> e.getEventDate().isBefore(firstClose) && e.getEventType() != AlgoEventType.SECURITY_ACTION)
          .map(e -> java.util.Arrays.<Object>asList(e.getEventDate(), e.getEventType(), e.getUnits(), e.getPrice(),
              e.getAmount(), e.getRationale()))
          .toList());
    }
    assertThat(orders.get(0)).isNotEmpty().isEqualTo(orders.get(1));

    var shorter = replay.prepare(environment.getId(), firstClose.minusDays(1), user);
    replay.execute(environment.getId(), shorter.getId(), user);
    login();
    assertThat(applicationLegs(shorter)).isEmpty();
    assertThat(eventsOf(shorter)).anySatisfy(e -> {
      assertThat(e.getRationale()).isEqualTo("REPLAY_ACTION_NOT_BOOKED");
      assertThat(e.getDetails()).contains(successor.getName(), firstClose.toString());
    });
  }

  @Test
  @DisplayName("A sale decided before a merger and filled after it is refused, the complete position is settled")
  void orderAcrossAMergerIsRefused() throws Exception {
    Security security = allocation();
    mergerOf(security, opening.plusDays(2), 0, null);
    em.find(AlgoTop.class, topId).setPercentage(50f);
    em.flush();
    holdInMainTenant(security, 1000);

    var result = completed(run(copiedEnvironment()));

    assertThat(eventsOf(result)).filteredOn(e -> "REPLAY_ACTION_PENDING".equals(e.getRationale())).singleElement()
        .satisfies(e -> assertThat(e.getEventDate()).isEqualTo(opening.plusDays(1)));
    assertThat(generatedTrades(result)).as("the successor is no part of the strategy").hasSize(2)
        .isEqualTo(applicationLegs(result)).first().satisfies(sale -> assertThat(sale.getUnits()).isEqualTo(1000));
  }

  @Test
  @DisplayName("A signal target refused before a merger on a weekend ends with the old security")
  void pendingTargetEndsWithAMerger() throws Exception {
    Security security = allocation();
    exposurePrices(security, PRICE);
    LocalDate saturday = opening.plusDays(5);
    mergerOf(security, saturday, 2, null);
    exposureQuote(security, saturday.minusDays(1), 110);
    exposureStrategy(topId, null, "SAMPLE_DAILY", "PRICE > 105", "PRICE < 50");

    var result = completed(run(environment()));

    assertThat(eventsOf(result)).filteredOn(e -> "REPLAY_ACTION_PENDING".equals(e.getRationale())).singleElement()
        .satisfies(e -> assertThat(e.getEventDate()).isEqualTo(saturday.minusDays(1)));
    assertThat(eventsOf(result)).filteredOn(e -> e.getEventType() == AlgoEventType.UNAVAILABLE)
        .as("nothing is tried again on the ended security").hasSize(1);
    assertThat(generatedTrades(result)).isEmpty();
  }

  @Test
  @DisplayName("A merger closes a mean reversion position, and the strategy does not follow the quotes that go on")
  void mergerEndsAMeanReversionPosition() throws Exception {
    Security security = allocation();
    exposurePrices(security, PRICE);
    AlgoStrategy strategy = em.createQuery("SELECT s FROM AlgoStrategy s WHERE s.idTenant = ?1", AlgoStrategy.class)
        .setParameter(1, tenantId).getSingleResult();
    strategy.setAlgoStrategyImplementations(AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_MEAN_REVERSION_DIP);
    strategy.setStrategyConfig(tools.jackson.databind.json.JsonMapper.builder().build()
        .writeValueAsString(AlgoMeanReversionDecisionServiceTest.config("/testdata/average-down-strategy.json")));
    LocalDate date = opening.plusDays(7);
    Security successor = mergerOf(security, date, 0, null);
    closesFrom(security, opening.plusDays(2), 89);
    closesFrom(security, opening.plusDays(8), 79);
    closesFrom(security, opening.plusDays(10), 120);
    Tenant environment = environment();

    var result = completed(run(environment));

    assertThat(generatedTrades(result)).extracting(t -> t.getSecurity().getId(), Transaction::getTransactionType,
        Transaction::getUnits, Transaction::getQuotation)
        .containsExactly(org.assertj.core.groups.Tuple.tuple(security.getId(), TransactionType.ACCUMULATE, 33.0, 89.0),
            org.assertj.core.groups.Tuple.tuple(security.getId(), TransactionType.REDUCE, 33.0, 100.0),
            org.assertj.core.groups.Tuple.tuple(successor.getId(), TransactionType.ACCUMULATE, 16.5, 180.0));
    assertThat(result.getTotalTrades()).isEqualTo(1);
    assertThat(result.getWinningTrades()).isEqualTo(1);
    assertThat(eventsOf(result)).filteredOn(e -> e.getIdAlgoStrategy() != null)
        .allSatisfy(e -> assertThat(e.getEventDate()).isBefore(date));
    assertHoldingsMatchTheLedger(environment);
  }

  @Test
  @DisplayName("A savings plan on the old security of a merger ends with the action date")
  void securityStandingOrderEndsWithAMerger() throws Exception {
    securityaccount();
    Security security = tradeableChfInstrument();
    clearDividendHistory(security);
    priceEveryDay(security);
    LocalDate date = opening.plusDays(8);
    Security successor = mergerOf(security, date, 0, null);
    Tenant environment = environment();
    weeklyPurchase(environment, security, 25.0);

    var result = completed(run(environment));

    assertThat(generatedTrades(result)).filteredOn(t -> t.getIdSecurityActionApp() == null).singleElement()
        .satisfies(purchase -> assertThat(purchase.getTransactionDate()).isEqualTo(opening.plusDays(1)));
    assertThat(eventsOf(result)).filteredOn(e -> e.getEventType() == AlgoEventType.UNAVAILABLE)
        .extracting(AlgoEventLog::getEventDate).containsExactlyInAnyOrder(date, opening.plusDays(15));
    assertThat(netUnits(source.transactions(environment.getId(), end.plusDays(1)), successor)).isEqualTo(12.5);
    assertConstantEquity(environment);
    assertHoldingsMatchTheLedger(environment);
  }

  /**
   * An ISIN change 10 : 1 whose successor costs ten times as much and has quotes from the action date on. With both,
   * one old unit is worth 100 throughout.
   */
  private Security isinChangeOf(Security old, LocalDate date, Double fractionPrice) {
    Security successor = deliveredSecurity(old, 10 * PRICE);
    em.createQuery("DELETE FROM Historyquote h WHERE h.idSecuritycurrency = ?1 AND h.date < ?2")
        .setParameter(1, successor.getId()).setParameter(2, date).executeUpdate();
    em.createQuery("DELETE FROM Historyquote h WHERE h.idSecuritycurrency = ?1 AND h.date < ?2")
        .setParameter(1, old.getId()).setParameter(2, opening).executeUpdate();
    SecurityAction action = action(SecurityActionType.ISIN_CHANGE, old, successor, date);
    action.setFromFactor(10);
    action.setToFactor(1);
    action.setFractionPrice(fractionPrice);
    em.flush();
    em.clear();
    return em.find(Security.class, successor.getId());
  }

  private void closesFrom(Security security, LocalDate date, double price) {
    em.createQuery("UPDATE Historyquote h SET h.close = ?3 WHERE h.idSecuritycurrency = ?1 AND h.date >= ?2")
        .setParameter(1, security.getId()).setParameter(2, date).setParameter(3, price).executeUpdate();
    em.flush();
    em.clear();
  }

  /** The number of rows a run could change outside its environment. */
  private List<Long> sharedRows(Tenant environment) {
    em.flush();
    List<Long> counts = new ArrayList<>();
    for (String entity : List.of("Securitysplit", "TaskDataChange", "Historyquote", "SecurityAction")) {
      counts.add(em.createQuery("SELECT COUNT(e) FROM " + entity + " e", Long.class).getSingleResult());
    }
    for (String entity : List.of("Transaction", "HoldSecurityaccountSecurity", "HoldCashaccountBalance",
        "SecurityActionApplication")) {
      counts.add(em.createQuery("SELECT COUNT(e) FROM " + entity + " e WHERE e.idTenant <> ?1", Long.class)
          .setParameter(1, environment.getId()).getSingleResult());
    }
    return counts;
  }

  private List<Transaction> applicationLegs(AlgoSimulationResult result) {
    return generatedTrades(result).stream().filter(t -> t.getIdSecurityActionApp() != null).toList();
  }

  private enum OldSecurity {
    CONTINUES, ENDS_ON_THE_DATE, ENDS_EARLIER, SPLIT_ON_THE_DATE, SUCCESSOR_WITHOUT_CLOSE
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(OldSecurity.class)
  @DisplayName("An ISIN change converts the position and keeps the equity, however the old security ends")
  void isinChangeConvertsThePosition(OldSecurity form) throws Exception {
    Security security = allocation();
    LocalDate date = opening.plusDays(9);
    Security successor = isinChangeOf(security, date, null);
    if (form == OldSecurity.ENDS_ON_THE_DATE || form == OldSecurity.ENDS_EARLIER) {
      em.find(Security.class, security.getId())
          .setActiveToDate(form == OldSecurity.ENDS_EARLIER ? date.minusDays(5) : date);
    } else if (form == OldSecurity.SPLIT_ON_THE_DATE) {
      split(security, date, 10, 1);
      closesFrom(security, opening, 10 * PRICE);
    } else if (form == OldSecurity.SUCCESSOR_WITHOUT_CLOSE) {
      em.createQuery("DELETE FROM Historyquote h WHERE h.idSecuritycurrency = ?1").setParameter(1, successor.getId())
          .executeUpdate();
    }
    em.flush();
    em.clear();
    Tenant environment = environment();

    var result = completed(run(environment));

    assertConstantEquity(environment);
    var legs = applicationLegs(result);
    double soldUnits = form == OldSecurity.SPLIT_ON_THE_DATE ? 100 : 1000;
    assertThat(legs)
        .extracting(Transaction::getTransactionType, Transaction::getUnits, Transaction::getQuotation,
            Transaction::getCashaccountAmount, Transaction::getTransactionTime)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(TransactionType.REDUCE, soldUnits, 100_000 / soldUnits, 100_000.0,
                date.atTime(12, 0)),
            org.assertj.core.groups.Tuple.tuple(TransactionType.ACCUMULATE, 100.0, 1000.0, -100_000.0,
                date.atTime(12, 0)));
    assertThat(legs.getFirst().getConnectedIdTransaction()).isEqualTo(legs.getLast().getId());
    assertThat(legs.getLast().getConnectedIdTransaction()).isEqualTo(legs.getFirst().getId());
    assertThat(netUnits(source.transactions(environment.getId(), end.plusDays(1)), successor)).isEqualTo(100);
    assertThat(trailOf(result)).doesNotContain(AlgoEventType.TERMINAL_CLOSE);
    assertThat(eventsOf(result)).filteredOn(e -> e.getEventType() == AlgoEventType.SECURITY_ACTION).singleElement()
        .satisfies(row -> {
          assertThat(row.getRationale()).isEqualTo("REPLAY_ACTION_ISIN_CHANGE");
          assertThat(row.getIdSecuritycurrency()).isEqualTo(security.getId());
          assertThat(row.getUnits()).isEqualTo(soldUnits);
          assertThat(row.getAmount()).isZero();
          assertThat(row.getDetails()).isEqualTo("100 " + successor.getName() + " (10:1)");
        });
    assertThat(result.getConventions()).doesNotContain("REPLAY_SECURITY_ACTIONS_INCOMPLETE");
    assertHoldingsMatchTheLedger(environment);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = { "DELETED", "RATIO", "SUCCESSOR" })
  @DisplayName("An ISIN change deleted or converted differently after the start of a run ends it before the booking")
  void changedIsinChangeEndsTheRun(String change) throws Exception {
    Security security = allocation();
    LocalDate date = opening.plusDays(3);
    isinChangeOf(security, date, null);
    Tenant environment = environment();
    var prepared = replay.prepare(environment.getId(), end, user);
    em.flush();
    SecurityAction action = em
        .createQuery("SELECT a FROM SecurityAction a WHERE a.securityOld.idSecuritycurrency = ?1", SecurityAction.class)
        .setParameter(1, security.getId()).getSingleResult();
    if ("DELETED".equals(change)) {
      em.remove(action);
    } else if ("RATIO".equals(change)) {
      action.setFromFactor(20);
    } else {
      action.setSecurityNew(
          em.find(Security.class, exposureOtherSecurity(security.getId(), action.getSecurityNew().getId()).getId()));
    }
    em.flush();
    em.clear();

    replay.execute(environment.getId(), prepared.getId(), user);
    login();

    var result = results.findById(prepared.getId()).orElseThrow();
    assertThat(result.getStatus()).isEqualTo(AlgoSimulationRunStatus.RUN_FAILED);
    assertThat(result.getFailureMessage()).startsWith("gt.simulation.run.action.changed: " + date)
        .contains(security.getName());
    assertThat(applicationLegs(result)).isEmpty();
  }

  @Test
  @DisplayName("Every securities account settles its own fraction, and a second run gives the same result")
  void isinChangeSettlesFractionsPerAccount() throws Exception {
    Security security = allocation();
    LocalDate date = opening.plusDays(3);
    Security successor = isinChangeOf(security, date, 1100.0);
    holdInMainTenant(security, 695);
    secondCustodyHolds(security, 305);
    var clientLedger = ledgerSnapshot(tenantId);
    Tenant environment = copiedEnvironment();
    var shared = sharedRows(environment);

    var first = completed(run(environment));

    assertThat(sharedRows(environment)).as("splits, tasks, quotes and the data of other clients").isEqualTo(shared);
    assertThat(applicationLegs(first)).hasSize(6);
    assertThat(applicationLegs(first).stream().filter(t -> t.getQuotation() == 1100)).hasSize(2).allSatisfy(t -> {
      assertThat(t.getUnits()).isEqualTo(0.5);
      assertThat(t.getCashaccountAmount()).isEqualTo(550);
      assertThat(t.getSecurity().getId()).isEqualTo(successor.getId());
    });
    assertThat(netUnits(source.transactions(environment.getId(), end.plusDays(1)), successor)).isEqualTo(99);
    var rows = eventsOf(first).stream().filter(e -> e.getEventType() == AlgoEventType.SECURITY_ACTION).toList();
    assertThat(rows).extracting(AlgoEventLog::getUnits, AlgoEventLog::getAmount).containsExactlyInAnyOrder(
        org.assertj.core.groups.Tuple.tuple(695.0, 550.0), org.assertj.core.groups.Tuple.tuple(305.0, 550.0));
    assertThat(rows).anySatisfy(row -> assertThat(row.getDetails()).startsWith("69.5 " + successor.getName())
        .contains("(10:1)", "0.5", "1100.00"));
    assertHoldingsMatchTheLedger(environment);

    var figures = tradeFigures(first);
    var equity = replay.equitySeries(environment.getId());
    var second = completed(run(environment));
    assertThat(tradeFigures(second)).isEqualTo(figures);
    assertThat(replay.equitySeries(environment.getId())).isEqualTo(equity);
    assertThat(applicationLegs(second)).filteredOn(t -> t.getConnectedIdTransaction() != null).hasSize(4);
    assertThat(ledgerSnapshot(tenantId)).as("the client is untouched").isEqualTo(clientLedger);
    assertAppliedCount(
        em.createQuery("SELECT a.idSecurityAction FROM SecurityAction a WHERE a.securityOld.idSecuritycurrency = ?1",
            Integer.class).setParameter(1, security.getId()).getSingleResult(),
        0);
  }

  @Test
  @DisplayName("A strategy that names only the successor buys the old security and trades the successor afterwards")
  void strategyNamingTheSuccessorTradesTheLine() throws Exception {
    Security security = allocation();
    LocalDate date = opening.plusDays(3);
    Security successor = isinChangeOf(security, date, null);
    em.createQuery("SELECT m FROM AlgoSecurity m WHERE m.idTenant = ?1", AlgoSecurity.class).setParameter(1, tenantId)
        .getSingleResult().setSecurity(successor);
    em.find(AlgoTop.class, topId).setPercentage(50f);
    setRebalancingFrequency(53);
    closesFrom(successor, opening.plusDays(5), 20 * PRICE);

    var result = completed(run(environment()));

    var orders = generatedTrades(result).stream().filter(t -> t.getIdSecurityActionApp() == null).toList();
    assertThat(orders.getFirst()).satisfies(purchase -> {
      assertThat(purchase.getSecurity().getId()).isEqualTo(security.getId());
      assertThat(purchase.getTransactionType()).isEqualTo(TransactionType.ACCUMULATE);
      assertThat(purchase.getUnits()).isEqualTo(500);
      assertThat(purchase.getTransactionDate()).isBefore(date);
    });
    assertThat(orders.stream().skip(1)).isNotEmpty().allSatisfy(sale -> {
      assertThat(sale.getSecurity().getId()).isEqualTo(successor.getId());
      assertThat(sale.getTransactionType()).isEqualTo(TransactionType.REDUCE);
      assertThat(sale.getQuotation()).isEqualTo(20 * PRICE);
    });
  }

  @Test
  @DisplayName("Without a holding an ISIN change books nothing, and the signal buys the successor afterwards")
  void isinChangeWithoutAHoldingSwitchesTheStrategy() throws Exception {
    Security security = allocation();
    exposurePrices(security, PRICE);
    LocalDate date = opening.plusDays(3);
    Security successor = isinChangeOf(security, date, null);
    closesFrom(successor, date.plusDays(4), 11 * PRICE);
    exposureStrategy(topId, null, "SAMPLE_DAILY", "PRICE > 1.05 * SMA(3)", "PRICE < 0.5 * SMA(3)");

    var result = completed(run(environment()));

    assertThat(applicationLegs(result)).isEmpty();
    assertThat(trailOf(result)).doesNotContain(AlgoEventType.SECURITY_ACTION);
    assertThat(generatedTrades(result)).singleElement().satisfies(purchase -> {
      assertThat(purchase.getSecurity().getId()).isEqualTo(successor.getId());
      assertThat(purchase.getTransactionDate()).as("decided on the first close of 1100, a Monday")
          .isEqualTo(date.plusDays(5));
    });
  }

  @Test
  @DisplayName("A signal target refused before an ISIN change on a weekend is carried out once on the successor")
  void pendingTargetIsCarriedOverAnIsinChange() throws Exception {
    Security security = allocation();
    exposurePrices(security, PRICE);
    LocalDate saturday = opening.plusDays(5);
    Security successor = isinChangeOf(security, saturday, null);
    exposureQuote(security, saturday.minusDays(1), 110);
    var signal = exposureStrategy(topId, null, "SAMPLE_DAILY", "PRICE > 105", "PRICE < 50");

    var result = completed(run(environment()));

    assertThat(eventsOf(result)).filteredOn(e -> "REPLAY_ACTION_PENDING".equals(e.getRationale())).singleElement()
        .satisfies(e -> assertThat(e.getEventDate()).isEqualTo(saturday.minusDays(1)));
    assertThat(eventsOf(result)).filteredOn(e -> e.getEventType() == AlgoEventType.DECISION).hasSize(1);
    assertThat(generatedTrades(result)).singleElement().satisfies(purchase -> {
      assertThat(purchase.getSecurity().getId()).isEqualTo(successor.getId());
      assertThat(purchase.getIdAlgoStrategy()).isEqualTo(signal.getId());
      assertThat(purchase.getTransactionDate()).isEqualTo(saturday.plusDays(3));
    });
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = { false, true })
  @DisplayName("A spin-off of the successor is booked on a later day, but not on the day of the ISIN change")
  void spinOffOfTheSuccessor(boolean sameDay) throws Exception {
    Security security = allocation();
    LocalDate date = opening.plusDays(3);
    LocalDate exDate = sameDay ? date : opening.plusDays(7);
    Security successor = isinChangeOf(security, date, null);
    Security child = exposureOtherSecurity(security.getId(), successor.getId());
    exposurePrices(child, 750);
    em.createQuery("DELETE FROM Historyquote h WHERE h.idSecuritycurrency = ?1 AND h.date < ?2")
        .setParameter(1, child.getId()).setParameter(2, exDate).executeUpdate();
    closesFrom(successor, exDate, 750);
    action(SecurityActionType.SPIN_OFF, successor, child, exDate)
        .setHistoryBasis(grafioschtrader.types.SpinOffHistoryBasis.UNADJUSTED);
    em.flush();
    em.clear();
    Tenant environment = environment();

    var result = completed(run(environment));

    assertThat(applicationLegs(result)).hasSize(sameDay ? 2 : 5);
    assertThat(eventsOf(result).stream().filter(e -> "REPLAY_ACTION_NOT_BOOKED".equals(e.getRationale())))
        .hasSize(sameDay ? 1 : 0);
    if (!sameDay) {
      assertConstantEquity(environment);
      assertThat(netUnits(source.transactions(environment.getId(), end.plusDays(1)), child)).isCloseTo(100.0 / 3,
          within(1e-6));
    }
    assertHoldingsMatchTheLedger(environment);
  }

  @Test
  @DisplayName("After a second ISIN change the fraction is still sold for the strategy that bought the first security")
  void fractionOfAChainBelongsToTheStrategy() throws Exception {
    Security first = allocation();
    exposurePrices(first, PRICE);
    AlgoStrategy strategy = em.createQuery("SELECT s FROM AlgoStrategy s WHERE s.idTenant = ?1", AlgoStrategy.class)
        .setParameter(1, tenantId).getSingleResult();
    strategy.setAlgoStrategyImplementations(AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_MEAN_REVERSION_DIP);
    strategy.setStrategyConfig(tools.jackson.databind.json.JsonMapper.builder().build()
        .writeValueAsString(AlgoMeanReversionDecisionServiceTest.config()));
    Integer idStrategy = strategy.getId();
    Security second = isinChangeOf(first, opening.plusDays(7), null);
    Security third = exposureOtherSecurity(first.getId(), second.getId());
    exposurePrices(third, 1780);
    LocalDate date = opening.plusDays(9);
    em.createQuery("DELETE FROM Historyquote h WHERE h.idSecuritycurrency = ?1 AND h.date < ?2")
        .setParameter(1, third.getId()).setParameter(2, date).executeUpdate();
    SecurityAction action = action(SecurityActionType.ISIN_CHANGE, second, third, date);
    action.setFromFactor(2);
    action.setToFactor(1);
    action.setFractionPrice(1780.0);
    closesFrom(first, opening.plusDays(2), 89);
    closesFrom(second, opening.plusDays(7), 890);
    Tenant environment = environment();

    var result = completed(run(environment));

    // 33 units became 3.3 of the second and 1.65 of the third security
    assertThat(applicationLegs(result)).hasSize(5).last().satisfies(fraction -> {
      assertThat(fraction.getSecurity().getId()).isEqualTo(third.getId());
      assertThat(fraction.getTransactionType()).isEqualTo(TransactionType.REDUCE);
      assertThat(fraction.getUnits()).isCloseTo(0.65, within(1e-9));
      assertThat(fraction.getIdAlgoStrategy()).isEqualTo(idStrategy);
    });
    assertHoldingsMatchTheLedger(environment);
  }

  @Test
  @DisplayName("A mean reversion position is increased and closed on the successor within one lifecycle")
  void meanReversionLifecycleContinuesOnTheSuccessor() throws Exception {
    Security security = allocation();
    exposurePrices(security, PRICE);
    AlgoStrategy strategy = em.createQuery("SELECT s FROM AlgoStrategy s WHERE s.idTenant = ?1", AlgoStrategy.class)
        .setParameter(1, tenantId).getSingleResult();
    strategy.setAlgoStrategyImplementations(AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_MEAN_REVERSION_DIP);
    strategy.setStrategyConfig(tools.jackson.databind.json.JsonMapper.builder().build()
        .writeValueAsString(AlgoMeanReversionDecisionServiceTest.config("/testdata/average-down-strategy.json")));
    Integer idStrategy = strategy.getId();
    LocalDate date = opening.plusDays(7);
    Security successor = isinChangeOf(security, date, null);
    closesFrom(security, opening.plusDays(2), 89);
    closesFrom(successor, date, 890);
    closesFrom(successor, opening.plusDays(8), 790);
    closesFrom(successor, opening.plusDays(10), 1000);
    Tenant environment = environment();

    var result = completed(run(environment));

    var orders = generatedTrades(result).stream().filter(t -> t.getIdSecurityActionApp() == null).toList();
    assertThat(orders).allSatisfy(t -> assertThat(t.getIdAlgoStrategy()).isEqualTo(idStrategy));
    assertThat(orders).extracting(t -> t.getSecurity().getId(), Transaction::getTransactionType, Transaction::getUnits,
        Transaction::getQuotation)
        .containsExactly(org.assertj.core.groups.Tuple.tuple(security.getId(), TransactionType.ACCUMULATE, 33.0, 89.0),
            org.assertj.core.groups.Tuple.tuple(successor.getId(), TransactionType.ACCUMULATE, 1.0, 790.0),
            org.assertj.core.groups.Tuple.tuple(successor.getId(), TransactionType.REDUCE, 4.3, 1000.0));
    assertThat(result.getTotalTrades()).isEqualTo(1);
    assertThat(result.getWinningTrades()).isEqualTo(1);
    var states = em.createQuery("SELECT s FROM AlgoExecutionState s WHERE s.idTenant = ?1",
        grafioschtrader.entities.AlgoExecutionState.class).setParameter(1, environment.getId()).getResultList();
    assertThat(states).singleElement().satisfies(state -> {
      assertThat(state.getIdSecuritycurrency()).isEqualTo(successor.getId());
      assertThat(state.getLifecycle()).isEqualTo(orders.getFirst().getId().longValue());
      assertThat(state.getSignedUnits()).isZero();
      assertThat(state.getInitialPrice()).isCloseTo(890, within(1e-6));
      assertThat(state.getAveragePrice()).isCloseTo((3.3 * 890 + 790) / 4.3, within(1e-6));
    });
  }

  @Test
  @DisplayName("A savings plan on the old security continues on the successor with converted units")
  void securityStandingOrderFollowsAnIsinChange() throws Exception {
    securityaccount();
    Security security = tradeableChfInstrument();
    clearDividendHistory(security);
    priceEveryDay(security);
    LocalDate date = opening.plusDays(8);
    Security successor = isinChangeOf(security, date, null);
    Tenant environment = environment();
    weeklyPurchase(environment, security, 25.0);

    var result = completed(run(environment));

    var purchases = generatedTrades(result).stream().filter(t -> t.getIdSecurityActionApp() == null).toList();
    assertThat(purchases).extracting(t -> t.getSecurity().getId(), Transaction::getTransactionTime,
        Transaction::getUnits, Transaction::getQuotation).containsExactly(
            org.assertj.core.groups.Tuple.tuple(security.getId(), opening.plusDays(1).atStartOfDay(), 25.0, 100.0),
            org.assertj.core.groups.Tuple.tuple(successor.getId(), date.atTime(12, 0), 2.0, 1000.0),
            org.assertj.core.groups.Tuple.tuple(successor.getId(), opening.plusDays(15).atStartOfDay(), 2.0, 1000.0));
    assertThat(netUnits(source.transactions(environment.getId(), end.plusDays(1)), successor)).isEqualTo(6.5);
    assertConstantEquity(environment);
    assertHoldingsMatchTheLedger(environment);
  }

  /** A standing order that buys whole units on opening + 1, + 8 and + 15. */
  private void weeklyPurchase(Tenant environment, Security security, double units) {
    StandingOrderSecurity order = new StandingOrderSecurity();
    order.setIdTenant(environment.getId());
    order.setCashaccount(source.cashaccounts(environment.getId()).stream()
        .filter(account -> "CHF".equals(account.getCurrency())).findFirst().orElseThrow());
    order.setIdSecurityaccount(source.securityaccounts(environment.getId()).getFirst().getId());
    order.setSecurity(em.find(Security.class, security.getId()));
    order.setTransactionType(TransactionType.ACCUMULATE);
    order.setUnits(units);
    order.setFractionalUnits(false);
    order.setRepeatUnit(RepeatUnit.DAYS);
    order.setRepeatInterval((short) 7);
    order.setPeriodDayPosition(PeriodDayPosition.SPECIFIC_DAY);
    order.setWeekendAdjust(WeekendAdjustType.AFTER);
    order.setQuoteToleranceDays((byte) 0);
    order.setValidFrom(opening.plusDays(1));
    order.setValidTo(end);
    order.setNextExecutionDate(order.getValidFrom());
    order.setNote("Replay weekly purchase");
    em.persist(order);
    em.flush();
  }

  @Test
  @DisplayName("Two members that an ISIN change connects count as one instrument for a mean reversion strategy")
  void oneInstrumentInTwoMembersIsRefused() throws Exception {
    Security security = allocation();
    exposurePrices(security, PRICE);
    Security successor = isinChangeOf(security, opening.plusDays(3), null);
    AlgoSecurity first = em.createQuery("SELECT m FROM AlgoSecurity m WHERE m.idTenant = ?1", AlgoSecurity.class)
        .setParameter(1, tenantId).getSingleResult();
    first.setPercentage(50f);
    AlgoSecurity second = new AlgoSecurity();
    second.setIdTenant(tenantId);
    second.setIdAlgoSecurityParent(first.getIdAlgoSecurityParent());
    second.setPercentage(50f);
    second.setSecurity(successor);
    em.persist(second);
    Watchlist watchlist = em.find(Watchlist.class, em.find(AlgoTop.class, topId).getIdWatchlist());
    watchlist.getSecuritycurrencyList().add(successor);
    AlgoStrategy strategy = new AlgoStrategy();
    strategy.setIdTenant(tenantId);
    strategy.setIdAlgoAssetclassSecurity(first.getId());
    strategy.setAlgoStrategyImplementations(AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_MEAN_REVERSION_DIP);
    strategy.setStrategyConfig(tools.jackson.databind.json.JsonMapper.builder().build()
        .writeValueAsString(AlgoMeanReversionDecisionServiceTest.config()));
    strategy.setActivatable(true);
    em.persist(strategy);
    em.flush();
    em.clear();
    Tenant environment = environment();

    assertViolation(() -> replay.prepare(environment.getId(), end, user), "id.algo.top",
        "algo.readiness.security.ambiguous");
  }

  /**
   * A parent at 100 that costs 75 from the ex-date on, and a child for every third unit whose first close of 75 comes
   * {@code daysToFirstClose} later: with the child, one unit is worth 100 throughout.
   */
  private Security spinOffOf(Security parent, LocalDate exDate, int daysToFirstClose) {
    Security child = deliveredSecurity(parent, 75);
    em.createQuery("DELETE FROM Historyquote h WHERE h.idSecuritycurrency = ?1 AND h.date < ?2")
        .setParameter(1, child.getId()).setParameter(2, exDate.plusDays(daysToFirstClose)).executeUpdate();
    em.createQuery("DELETE FROM Historyquote h WHERE h.idSecuritycurrency = ?1 AND h.date < ?2")
        .setParameter(1, parent.getId()).setParameter(2, opening).executeUpdate();
    em.createQuery("UPDATE Historyquote h SET h.close = 75 WHERE h.idSecuritycurrency = ?1 AND h.date >= ?2")
        .setParameter(1, parent.getId()).setParameter(2, exDate).executeUpdate();
    action(SecurityActionType.SPIN_OFF, parent, child, exDate)
        .setHistoryBasis(grafioschtrader.types.SpinOffHistoryBasis.UNADJUSTED);
    em.flush();
    em.clear();
    return em.find(Security.class, child.getId());
  }

  private List<Transaction> actionLegs(AlgoSimulationResult result) {
    return generatedTrades(result).stream().filter(t -> t.getSecurityActionRole() != null).toList();
  }

  @Test
  @DisplayName("A spin-off is booked for every securities account, keeps the equity and can be repeated")
  void spinOffIsBookedForEverySecuritiesAccount() throws Exception {
    Security security = allocation();
    LocalDate exDate = opening.plusDays(3);
    Security child = spinOffOf(security, exDate, 1);
    holdInMainTenant(security, 700);
    secondCustodyHolds(security, 300);
    var clientLedger = ledgerSnapshot(tenantId);
    Tenant environment = copiedEnvironment();

    var first = completed(run(environment));

    assertConstantEquity(environment);
    assertThat(actionLegs(first)).hasSize(6).allSatisfy(leg -> {
      assertThat(leg.getTransactionDate()).isEqualTo(exDate);
      assertThat(leg.isSimulationOpening()).isFalse();
      assertThat(leg.getIdAlgoStrategy()).isNull();
      assertThat(leg.getAlgoFillId()).startsWith(first.getIdSimulationResult() + ":A:");
    });
    var ledger = source.transactions(environment.getId(), end.plusDays(1));
    assertThat(netUnits(ledger, security)).isEqualTo(1000);
    assertThat(netUnits(ledger, child)).isCloseTo(1000.0 / 3, within(1e-6));
    assertThat(actionLegs(first).stream().mapToDouble(Transaction::getCashaccountAmount).sum()).isCloseTo(0,
        within(1e-6));
    var rows = eventsOf(first).stream().filter(e -> e.getEventType() == AlgoEventType.SECURITY_ACTION).toList();
    assertThat(rows).hasSize(2).allSatisfy(row -> {
      assertThat(row.getRationale()).isEqualTo("REPLAY_ACTION_SPIN_OFF");
      assertThat(row.getPrice()).isEqualTo(75);
      assertThat(row.getAmount()).isZero();
      assertThat(row.getDetails()).contains(child.getName(), "(3:1)", exDate.plusDays(1).toString());
    });
    assertThat(rows).extracting(AlgoEventLog::getUnits).containsExactlyInAnyOrder(700.0, 300.0);
    assertThat(first.getConventions()).contains("REPLAY_SECURITY_ACTIONS_BOOKED")
        .doesNotContain("REPLAY_SECURITY_ACTIONS_INCOMPLETE");
    assertThat(first.getConventions().length()).isLessThan(1000);
    assertHoldingsMatchTheLedger(environment);

    var figures = tradeFigures(first);
    var equity = replay.equitySeries(environment.getId());
    var second = completed(run(environment));
    assertThat(tradeFigures(second)).isEqualTo(figures);
    assertThat(replay.equitySeries(environment.getId())).isEqualTo(equity);
    assertThat(ledgerSnapshot(tenantId)).as("the client is untouched").isEqualTo(clientLedger);
    assertThat(em.createQuery("SELECT a.appliedCount FROM SecurityAction a WHERE a.securityOld.idSecuritycurrency = ?1")
        .setParameter(1, security.getId()).getSingleResult()).isEqualTo(0);
  }

  private void secondCustodyHolds(Security security, double units) {
    Securityaccount account = securityaccount();
    Securityaccount other = new Securityaccount("Replay second custody", account.getPortfolio());
    other.setIdTenant(tenantId);
    other.setTradingPlatformPlan(account.getTradingPlatformPlan());
    em.persist(other);
    Transaction trade = new Transaction(other.getId(), em.find(Cashaccount.class, cashId),
        em.find(Security.class, security.getId()), -units * PRICE, units, PRICE, TransactionType.ACCUMULATE, 0d, 0d,
        null, opening.atTime(16, 0), null, null, null, false);
    trade.setIdTenant(tenantId);
    em.persist(trade);
    em.flush();
    em.clear();
    balances.createCashaccountBalanceEntireByTenant(tenantId);
  }

  private void assertHoldingsMatchTheLedger(Tenant environment) {
    em.flush();
    assertThat(securityHoldings.countConsistencyDefects(1e-6))
        .filteredOn(d -> environment.getId().equals(d.getIdTenant())).isEmpty();
    assertThat(balances.countConsistencyDefects(1e-6)).filteredOn(d -> environment.getId().equals(d.getIdTenant()))
        .isEmpty();
  }

  @Test
  @DisplayName("A signal keeps its regime over a spin-off, and the delivered shares receive their dividend")
  void spinOffChangesNoSignalAndItsSharesReceiveDividends() throws Exception {
    Security security = allocation();
    exposurePrices(security, PRICE);
    LocalDate exDate = opening.plusDays(4);
    Security child = spinOffOf(security, exDate, 0);
    var dividend = new grafioschtrader.entities.Dividend(child.getId(), exDate.plusDays(3), exDate.plusDays(4), 3.0,
        3.0, "CHF", grafioschtrader.types.CreateType.ADD_MODIFIED_USER);
    dividend.setCreateModifyTime(opening.atStartOfDay());
    em.persist(dividend);
    exposureStrategy(topId, null, "SAMPLE_DAILY", "PRICE > SMA(2) * 0.95", "PRICE < SMA(2) * 0.95");
    Tenant environment = environment();

    var result = completed(run(environment));

    double units = netUnits(source.transactions(environment.getId(), end.plusDays(1)), child);
    assertThat(units).isCloseTo(1000.0 / 3, within(1e-6));
    assertThat(eventsOf(result)).filteredOn(e -> e.getEventType() == AlgoEventType.DECISION)
        .as("invested once and never reduced").hasSize(1);
    assertThat(result.getPaidDividends()).isCloseTo(3 * units, within(0.01));
    assertThat(generatedTrades(result))
        .filteredOn(
            t -> t.getSecurity().getId().equals(child.getId()) && t.getTransactionType() == TransactionType.REDUCE)
        .isEmpty();
  }

  @Test
  @DisplayName("A spin-off with an undetermined history basis is booked, and a signal across it marks the result")
  void undeterminedHistoryBasisMarksTheResult() throws Exception {
    Security security = allocation();
    exposurePrices(security, PRICE);
    spinOffOf(security, opening.plusDays(4), 0);
    em.createQuery("UPDATE SecurityAction a SET a.historyBasis = ?2 WHERE a.securityOld.idSecuritycurrency = ?1")
        .setParameter(1, security.getId())
        .setParameter(2, grafioschtrader.types.SpinOffHistoryBasis.UNDETERMINED.getValue()).executeUpdate();
    exposureStrategy(topId, null, "SAMPLE_DAILY", "PRICE > SMA(2) * 0.5", "PRICE < SMA(2) * 0.5");

    var result = completed(run(environment()));

    assertThat(actionLegs(result)).hasSize(3);
    assertThat(eventsOf(result)).filteredOn(e -> "REPLAY_ACTION_HISTORY_BASIS".equals(e.getRationale())).singleElement()
        .satisfies(e -> assertThat(e.getEventDate()).isEqualTo(opening.plusDays(4)));
    assertThat(result.getConventions()).contains("REPLAY_SECURITY_ACTIONS_INCOMPLETE");
  }

  @Test
  @DisplayName("No order before the first close of the new share depends on that close")
  void ordersBeforeTheFirstCloseDoNotDependOnIt() throws Exception {
    Security security = allocation();
    LocalDate exDate = opening.plusDays(7);
    LocalDate firstClose = exDate.plusDays(3);
    Security child = spinOffOf(security, exDate, 3);
    setRebalancingFrequency(53);
    holdInMainTenant(security, 500);
    Tenant environment = copiedEnvironment();
    List<List<List<Object>>> orders = new ArrayList<>();
    for (double price : new double[] { 75, 600 }) {
      em.createQuery("UPDATE Historyquote h SET h.close = ?2 WHERE h.idSecuritycurrency = ?1 AND h.date >= ?3")
          .setParameter(1, child.getId()).setParameter(2, price).setParameter(3, firstClose).executeUpdate();
      em.flush();
      em.clear();
      var result = completed(run(environment));
      assertThat(actionLegs(result)).hasSize(3);
      assertThat(replay.equitySeries(environment.getId())).extracting(point -> point.date()).contains(exDate,
          exDate.plusDays(1), exDate.plusDays(2));
      assertThat(eventsOf(result)).filteredOn(e -> e.getEventType() == AlgoEventType.REBALANCE_PLAN)
          .as("the checkpoint of the second week waits for the first close").extracting(AlgoEventLog::getEventDate)
          .contains(firstClose).noneMatch(date -> !date.isBefore(exDate) && date.isBefore(firstClose));
      orders.add(eventsOf(result).stream()
          .filter(e -> e.getEventDate().isBefore(firstClose) && e.getEventType() != AlgoEventType.SECURITY_ACTION)
          .map(e -> java.util.Arrays.<Object>asList(e.getEventDate(), e.getEventType(), e.getUnits(), e.getPrice(),
              e.getAmount(), e.getRationale()))
          .toList());
    }
    assertThat(orders.get(0)).isNotEmpty().isEqualTo(orders.get(1));

    var shorter = replay.prepare(environment.getId(), firstClose.minusDays(1), user);
    replay.execute(environment.getId(), shorter.getId(), user);
    login();
    assertThat(actionLegs(shorter)).isEmpty();
    assertThat(eventsOf(shorter)).anySatisfy(e -> {
      assertThat(e.getRationale()).isEqualTo("REPLAY_ACTION_NOT_BOOKED");
      assertThat(e.getDetails()).contains(child.getName(), firstClose.toString());
    });
  }

  @Test
  @DisplayName("A sale decided before a spin-off and filled after it is refused and decided again the next day")
  void orderAcrossASpinOffIsDecidedAgain() throws Exception {
    Security security = allocation();
    spinOffOf(security, opening.plusDays(2), 0);
    em.find(AlgoTop.class, topId).setPercentage(50f);
    em.flush();
    holdInMainTenant(security, 1000);

    var result = completed(run(copiedEnvironment()));

    assertThat(eventsOf(result)).filteredOn(e -> "REPLAY_ACTION_PENDING".equals(e.getRationale())).singleElement()
        .satisfies(e -> assertThat(e.getEventDate()).isEqualTo(opening.plusDays(1)));
    assertThat(actionLegs(result)).extracting(Transaction::getUnits).first().isEqualTo(1000.0);
    assertThat(generatedTrades(result)).filteredOn(t -> t.getSecurityActionRole() == null).first().satisfies(sale -> {
      assertThat(sale.getTransactionType()).isEqualTo(TransactionType.REDUCE);
      assertThat(sale.getTransactionDate()).isEqualTo(opening.plusDays(3));
      assertThat(sale.getQuotation()).isEqualTo(75);
    });
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = { false, true })
  @DisplayName("A spin-off changed or deleted after the start of a run ends the run before it is booked")
  void changedSpinOffEndsTheRun(boolean deleted) throws Exception {
    Security security = allocation();
    LocalDate exDate = opening.plusDays(3);
    spinOffOf(security, exDate, 0);
    Tenant environment = environment();
    var prepared = replay.prepare(environment.getId(), end, user);
    em.flush();
    SecurityAction action = em
        .createQuery("SELECT a FROM SecurityAction a WHERE a.securityOld.idSecuritycurrency = ?1", SecurityAction.class)
        .setParameter(1, security.getId()).getSingleResult();
    if (deleted) {
      em.remove(action);
    } else {
      action.getAllotments().getFirst().setFromFactor(4);
    }
    em.flush();
    em.clear();

    replay.execute(environment.getId(), prepared.getId(), user);
    login();

    var result = results.findById(prepared.getId()).orElseThrow();
    assertThat(result.getStatus()).isEqualTo(AlgoSimulationRunStatus.RUN_FAILED);
    assertThat(result.getFailureMessage()).startsWith("gt.simulation.run.action.changed: " + exDate)
        .contains(security.getName());
    assertThat(actionLegs(result)).isEmpty();
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = { false, true })
  @DisplayName("A merger without a price of the successor names its reason, and an exhausted event log hides no gap")
  void mergerWithoutPriceIsNotBooked(boolean eventLimitReached) throws Exception {
    Security security = allocation();
    Security successor = deliveredSecurity(security, 200);
    em.createQuery("DELETE FROM Historyquote h WHERE h.idSecuritycurrency = ?1").setParameter(1, successor.getId())
        .executeUpdate();
    action(SecurityActionType.MERGER, security, successor, opening.plusDays(7));
    em.find(Security.class, security.getId()).setActiveToDate(opening.plusDays(7));
    em.flush();
    em.clear();
    Tenant environment = environment();
    if (eventLimitReached) {
      limit(LimitKeyConfig.KEY_ALGO_EVENT_LOG, 1);
    }

    var result = completed(run(environment));

    assertThat(result.getConventions()).contains("REPLAY_SECURITY_ACTIONS_INCOMPLETE");
    assertThat(netUnits(source.transactions(environment.getId(), end.plusDays(1)), security)).isZero();
    var reported = eventsOf(result).stream().filter(e -> "REPLAY_ACTION_NOT_BOOKED".equals(e.getRationale())).toList();
    if (eventLimitReached) {
      assertThat(reported).isEmpty();
    } else {
      assertThat(reported).singleElement()
          .satisfies(e -> assertThat(e.getDetails()).contains(successor.getName(), opening.plusDays(7).toString()));
      assertThat(trailOf(result)).as("sold at the last close as without the action")
          .contains(AlgoEventType.TERMINAL_CLOSE);
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource({ "ISIN_CHANGE,false,true", "SPIN_OFF,false,true",
      "SPIN_OFF,true,false" })
  @DisplayName("An action the opening ledger lacks is reported, a spin-off recorded by hand is not")
  void actionMissingInTheOpeningLedgerIsReported(SecurityActionType type, boolean recorded, boolean reported)
      throws Exception {
    Security security = allocation();
    Security delivered = deliveredSecurity(security, 200);
    LocalDate actionDate = opening.minusDays(3);
    holdInMainTenant(security, 100, PRICE, actionDate.minusDays(3));
    if (recorded) {
      holdInMainTenant(delivered, 33, 0.01, actionDate.plusDays(1));
    }
    action(type, security, delivered, actionDate);

    var result = completed(run(copiedEnvironment()));

    assertThat(eventsOf(result)).filteredOn(e -> "REPLAY_ACTION_BEFORE_OPENING".equals(e.getRationale()))
        .hasSize(reported ? 1 : 0).allSatisfy(e -> {
          assertThat(e.getEventDate()).isEqualTo(opening);
          assertThat(e.getUnits()).isEqualTo(100);
        });
    assertThat(result.getConventions().contains("REPLAY_SECURITY_ACTIONS_INCOMPLETE")).isEqualTo(reported);
  }

  @Test
  @DisplayName("Only main clients count as applied, but an application of an environment protects the action as well")
  void appliedCountIgnoresEnvironmentsAndTheirApplicationsProtectTheAction() throws Exception {
    Security security = tradeableChfInstrument();
    priceEveryDay(security);
    Security successor = deliveredSecurity(security, PRICE);
    SecurityAction action = action(SecurityActionType.ISIN_CHANGE, security, successor, opening.plusDays(3));
    Integer idAction = action.getId();
    securityaccount();
    Tenant first = environment();
    Tenant second = environment();
    for (Integer idTenant : List.of(tenantId, first.getId(), second.getId())) {
      userPurchase(idTenant, security);
      applyIsinChange(idAction);
      assertAppliedCount(idAction, 1);
    }
    assertViolation(() -> securityActions.deleteSecurityAction(idAction), "id.security.action",
        "gt.security.action.has.applications");

    selectTenant(tenantId);
    securityActions.reverseSecurityAction(idAction);
    assertAppliedCount(idAction, 0);
    selectTenant(first.getId());
    securityActions.reverseSecurityAction(idAction);
    assertAppliedCount(idAction, 0);
    assertViolation(() -> securityActions.deleteSecurityAction(idAction), "id.security.action",
        "gt.security.action.has.simulations");

    login();
    completed(run(second));
    securityActions.deleteSecurityAction(idAction);
    em.flush();
    em.clear();
    assertThat(em.find(SecurityAction.class, idAction)).isNull();
  }

  @Test
  @DisplayName("The terms of a merger applied only in an environment cannot be corrected, its note can")
  void mergerAppliedInAnEnvironmentKeepsItsTerms() throws Exception {
    Security security = tradeableChfInstrument();
    Security successor = deliveredSecurity(security, 200);
    SecurityAction stored = action(SecurityActionType.MERGER, security, successor, opening.plusDays(3));
    SecurityActionApplication application = new SecurityActionApplication();
    application.setSecurityAction(stored);
    application.setIdTenant(environment().getId());
    application.setAppliedTime(LocalDateTime.now());
    em.persist(application);
    em.flush();
    SecurityAction request = mergerRequest(stored, 5);

    assertViolation(() -> mergerActions.correct(stored.getId(), request, null), "id.security.action",
        "gt.security.action.has.simulations");
    SecurityAction noted = mergerRequest(stored, stored.getToFactor());
    noted.setNote("Corrected");
    assertThat(mergerActions.correct(stored.getId(), noted, null).getNote()).isEqualTo("Corrected");
  }

  private static SecurityAction mergerRequest(SecurityAction stored, int toFactor) {
    SecurityAction request = new SecurityAction();
    request.setActionType(SecurityActionType.MERGER);
    request.setSecurityOld(stored.getSecurityOld());
    request.setSecurityNew(stored.getSecurityNew());
    request.setActionDate(stored.getActionDate());
    request.setFromFactor(stored.getFromFactor());
    request.setToFactor(toFactor);
    return request;
  }

  private void assertAppliedCount(Integer idAction, int expected) {
    em.flush();
    em.clear();
    assertThat(em.find(SecurityAction.class, idAction).getAppliedCount()).isEqualTo(expected);
  }

  /** Another CHF instrument without income and splits that has one closing price on every day of the window. */
  private Security deliveredSecurity(Security old, double price) {
    Security delivered = exposureOtherSecurity(old.getId());
    exposurePrices(delivered, price);
    return em.find(Security.class, delivered.getId());
  }

  /** Records an action directly: a pure ISIN change, a spin-off of one target for 3 units or a merger 3 : 1. */
  private SecurityAction action(SecurityActionType type, Security old, Security delivered, LocalDate date) {
    SecurityAction action = new SecurityAction();
    action.setActionType(type);
    action.setSecurityOld(em.find(Security.class, old.getId()));
    action.setIsinOld(old.getIsin());
    action.setActionDate(date);
    action.setCreatedBy(0);
    action.setCreationTime(LocalDateTime.now());
    if (type == SecurityActionType.SPIN_OFF) {
      var allotment = new grafioschtrader.entities.SecurityActionAllotment();
      allotment.setSecurityNew(em.find(Security.class, delivered.getId()));
      allotment.setIsinNew(delivered.getIsin());
      allotment.setFromFactor(3);
      allotment.setToFactor(1);
      allotment.setCostAllocation(0.2);
      allotment.setTaxTreatmentDe(grafioschtrader.types.SpinOffTaxTreatmentDe.UNDETERMINED);
      action.addAllotment(allotment);
    } else {
      action.setSecurityNew(em.find(Security.class, delivered.getId()));
      action.setIsinNew(delivered.getIsin());
    }
    if (type == SecurityActionType.MERGER) {
      action.setFromFactor(3);
      action.setToFactor(1);
    }
    em.persist(action);
    em.flush();
    return action;
  }

  /** What the trades of a run come to, without the ids that every run assigns anew. */
  private List<List<Object>> tradeFigures(AlgoSimulationResult result) {
    return generatedTrades(result).stream().map(t -> List.<Object>of(t.getTransactionTime(), t.getSecurity().getId(),
        t.getTransactionType(), t.getUnits(), t.getQuotation(), t.getCashaccountAmount())).toList();
  }

  /** Books through the ordinary write path under the selected tenant, just as an idle environment request does. */
  private Transaction userPurchase(Integer idTenant, Security security) throws Exception {
    selectTenant(idTenant);
    Securityaccount account = em
        .createQuery("SELECT a FROM Securityaccount a WHERE a.idTenant = ?1" + " ORDER BY a.idSecuritycashAccount",
            Securityaccount.class)
        .setParameter(1, idTenant).setMaxResults(1).getSingleResult();
    Cashaccount cash = em
        .createQuery("SELECT c FROM Cashaccount c WHERE c.idTenant = ?1 AND c.currency = 'CHF'"
            + " ORDER BY c.idSecuritycashAccount", Cashaccount.class)
        .setParameter(1, idTenant).setMaxResults(1).getSingleResult();
    Transaction buy = new Transaction(account.getId(), cash, em.find(Security.class, security.getId()), -1000d, 10d,
        PRICE, TransactionType.ACCUMULATE, 0d, 0d, null, opening.plusDays(2).atTime(12, 0), null, null, null, false);
    buy.setIdTenant(idTenant);
    return transactions.saveOnlyAttributes(buy, null, null);
  }

  private void selectTenant(Integer idTenant) {
    User selected = new User(idTenant);
    selected.setIdUser(0);
    var authentication = new UsernamePasswordAuthenticationToken("replay", "", List.of());
    authentication.setDetails(selected);
    SecurityContextHolder.getContext().setAuthentication(authentication);
  }

  private SecurityTransfer userTransfer(Integer idTenant, Security security) throws Exception {
    Transaction purchase = userPurchase(idTenant, security);
    Portfolio portfolio = new Portfolio(idTenant, "Transfer target", "CHF");
    em.persist(portfolio);
    Cashaccount cash = new Cashaccount("Transfer CHF", 0d, "CHF", portfolio);
    cash.setIdTenant(idTenant);
    em.persist(cash);
    Transaction funding = new Transaction(cash, 1000d, TransactionType.DEPOSIT, opening.plusDays(1).atTime(12, 0));
    funding.setIdTenant(idTenant);
    transactions.saveOnlyAttributes(funding, null, null);
    Securityaccount target = new Securityaccount("Transfer custody", portfolio);
    target.setIdTenant(idTenant);
    target.setTradingPlatformPlan(
        em.find(Securityaccount.class, purchase.getIdSecurityaccount()).getTradingPlatformPlan());
    em.persist(target);
    SecurityTransfer transfer = new SecurityTransfer();
    transfer.setSecurity(em.find(Security.class, security.getId()));
    transfer.setIdSecurityaccountSource(purchase.getIdSecurityaccount());
    transfer.setIdSecurityaccountTarget(target.getId());
    transfer.setTransferDate(opening.plusDays(3));
    transfer.setUnits(5d);
    SecurityTransfer saved = securityActions.createTransfer(transfer);
    login();
    return saved;
  }

  /** Reads every persisted field so that opening preservation includes internal replay metadata and links. */
  private List<List<Object>> ledgerSnapshot(Integer idTenant) {
    em.flush();
    // Jakarta's createNativeQuery returns the raw Query type; binding the result to List<?> keeps the stream generic
    List<?> rows = em
        .createNativeQuery("SELECT * FROM transaction WHERE id_tenant = ?1 ORDER BY id_transaction", Object[].class)
        .setParameter(1, idTenant).getResultList();
    return rows.stream().map(row -> java.util.Arrays.asList((Object[]) row)).toList();
  }

  /**
   * A rejected request carries its field and its message key in the violation list rather than in the exception
   * message, which stays null; asserting on the message would pass whatever the service actually refused.
   */
  private void assertViolation(ThrowableAssert.ThrowingCallable request, String field, String messageKey) {
    DataViolationException thrown = catchThrowableOfType(DataViolationException.class, request);
    assertThat(thrown).isNotNull();
    assertThat(thrown.getDataViolation()).singleElement().satisfies(violation -> {
      assertThat(violation.getField()).isEqualTo(field);
      assertThat(violation.getMessageKey()).isEqualTo(messageKey);
    });
  }

  @Test
  @DisplayName("A cash-only environment replays to completion without moving, trading or losing its opening ledger")
  void completeRunOfAnUnmovedEnvironment() throws Exception {
    Tenant environment = environment();

    AlgoSimulationResult run = run(environment);

    assertThat(run.getStatus()).as("failure was: %s", run.getFailureMessage())
        .isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    assertThat(run.getFailureMessage()).isNull();
    assertThat(run.getFinishedAt()).isNotNull();
    assertThat(run.getOpeningDate()).isEqualTo(opening);
    assertThat(run.getEndDate()).isEqualTo(end);
    assertThat(run.getTradingDaysDone()).isEqualTo(run.getTradingDaysTotal());
    assertThat(run.getConventions()).startsWith(AlgoHistoricalReplayService.CONVENTIONS)
        .contains(AlgoHistoricalReplayService.NO_TRANSACTION_COST);
    assertThat(run.getTotalTrades()).isZero();
    assertThat(run.getWinningTrades()).isZero();
    assertThat(run.getLosingTrades()).isZero();
    assertThat(run.getMaxDrawdown()).as("cash alone cannot fall below its own peak").isEqualTo(0.0);
    assertThat(run.getMaxDrawdownDurationDays()).as("and so never spends a day below it").isZero();
    assertThat(run.getSharpeRatio()).as("an equity that never moved has no deviation to divide by").isNull();

    var ledger = source.transactions(environment.getId(), end.plusDays(1));
    assertThat(ledger).as("only the opening deposit, and it stays marked as opening").hasSize(1)
        .allMatch(Transaction::isSimulationOpening);
    assertThat(source.transactions(tenantId, end.plusDays(1))).as("the main tenant is untouched").hasSize(1);

    var trail = events.findByIdSimulationResultOrderByEventDateDescIdAlgoEventDesc(run.getIdSimulationResult(),
        PageRequest.of(0, 200)).getContent();
    assertThat(trail).extracting(entry -> entry.getEventType()).contains(AlgoEventType.RUN_START,
        AlgoEventType.RUN_END);
    assertThat(trail).allMatch(entry -> environment.getId().equals(entry.getIdTenant()));
  }

  @Test
  @DisplayName("A repeat run replaces the previous one instead of appending a second replay to it")
  void repeatRunStartsFromTheRecordedOpeningState() throws Exception {
    Tenant environment = environment();

    AlgoSimulationResult first = run(environment);
    AlgoSimulationResult second = run(environment);

    assertThat(second.getIdSimulationResult()).as("one run record per environment")
        .isEqualTo(first.getIdSimulationResult());
    assertThat(results.findByIdTenant(environment.getId())).isPresent();
    assertThat(second.getStatus()).isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    assertThat(source.transactions(environment.getId(), end.plusDays(1))).as("no second copy of the opening ledger")
        .hasSize(1);
    assertThat(events.countByIdTenant(environment.getId()))
        .as("the trail of the previous run is removed rather than continued")
        .isEqualTo(events.findByIdSimulationResultOrderByEventDateDescIdAlgoEventDesc(second.getIdSimulationResult(),
            PageRequest.of(0, 500)).getTotalElements());
  }

  @Test
  @DisplayName("Simulation cash standing orders are replayed, cash-flow neutral, repeatable and hidden from the live scheduler")
  void replayCashStandingOrders() throws Exception {
    Tenant environment = environment(Map.of(cashId, 1_000.0));
    Cashaccount simulationCash = source.cashaccounts(environment.getId()).getFirst();
    StandingOrderCashaccount order = new StandingOrderCashaccount();
    order.setIdTenant(environment.getId());
    order.setCashaccount(simulationCash);
    order.setCashaccountAmount(100.0);
    order.setTransactionType(TransactionType.DEPOSIT);
    order.setRepeatUnit(RepeatUnit.DAYS);
    order.setRepeatInterval((short) 5);
    order.setPeriodDayPosition(PeriodDayPosition.SPECIFIC_DAY);
    order.setWeekendAdjust(WeekendAdjustType.AFTER);
    order.setQuoteToleranceDays((byte) -3);
    order.setValidFrom(opening.plusDays(1));
    order.setValidTo(opening.plusDays(11));
    order.setNextExecutionDate(order.getValidFrom());
    order.setNote("Replay savings plan");
    em.persist(order);
    em.flush();

    assertThat(standingOrders.findDueForLiveTenants(end))
        .noneMatch(candidate -> candidate.getIdTenant().equals(environment.getId()));

    AlgoSimulationResult first = run(environment);
    List<Transaction> firstLedger = source.transactions(environment.getId(), end.plusDays(1));

    assertThat(first.getStatus()).as("failure: %s", first.getFailureMessage())
        .isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    assertThat(first.getTotalReturn()).as("deposits are external capital flows, not investment returns").isCloseTo(0.0,
        within(1e-8));
    assertThat(firstLedger).filteredOn(transaction -> order.getId().equals(transaction.getIdStandingOrder())).hasSize(3)
        .allSatisfy(transaction -> {
          assertThat(transaction.getTransactionType()).isEqualTo(TransactionType.DEPOSIT);
          assertThat(transaction.getCashaccountAmount()).isEqualTo(100.0);
          assertThat(transaction.isSimulationOpening()).isFalse();
        });
    assertThat(firstLedger.stream().filter(transaction -> order.getId().equals(transaction.getIdStandingOrder()))
        .map(Transaction::getTransactionDate).toList()).containsExactly(opening.plusDays(1), opening.plusDays(7),
            opening.plusDays(11));
    assertThat(events.findByIdSimulationResultOrderByEventDateDescIdAlgoEventDesc(first.getIdSimulationResult(),
        PageRequest.of(0, 200)).getContent())
            .filteredOn(event -> event.getEventType() == AlgoEventType.CASH_STANDING_ORDER).hasSize(3);
    // The environment holds only cash, so every point of its curve has earned nothing: the deposits raise the equity
    // and the invested capital alike.
    List<SimulationRunEquityPoint> curve = replay.equitySeries(environment.getId());
    assertThat(curve).hasSizeGreaterThanOrEqualTo(2);
    assertThat(curve.getFirst().date()).isEqualTo(opening);
    assertThat(curve.getFirst().investedCapital()).isEqualTo(curve.getFirst().equity());
    assertThat(curve).allSatisfy(point -> assertThat(point.investedCapital()).isCloseTo(point.equity(), within(1e-6)));
    assertThat(curve.getLast().investedCapital()).isCloseTo(1_300.0, within(1e-6));

    AlgoSimulationResult second = run(environment);
    assertThat(second.getIdSimulationResult()).isEqualTo(first.getIdSimulationResult());
    assertThat(source.transactions(environment.getId(), end.plusDays(1)))
        .filteredOn(transaction -> order.getId().equals(transaction.getIdStandingOrder())).hasSize(3);
  }

  @Test
  @DisplayName("An overdrawn account with a borrowing rate is charged ACT/360 interest at the month end")
  void overdraftInterestIsChargedAtMonthEnd() throws Exception {
    Tenant environment = environment(Map.of(cashId, 1_000.0));
    Cashaccount simulationCash = source.cashaccounts(environment.getId()).stream()
        .filter(account -> "CHF".equals(account.getCurrency())).findFirst().orElseThrow();
    em.find(Cashaccount.class, simulationCash.getId()).setBorrowingRate(3.6);
    // Withdrawing 11 000 on Tuesday 16 June leaves -10 000, which at 3.6 % costs 1.00 a day.
    StandingOrderCashaccount order = new StandingOrderCashaccount();
    order.setIdTenant(environment.getId());
    order.setCashaccount(simulationCash);
    order.setCashaccountAmount(11_000.0);
    order.setTransactionType(TransactionType.WITHDRAWAL);
    order.setRepeatUnit(RepeatUnit.MONTHS);
    order.setRepeatInterval((short) 1);
    order.setDayOfExecution((byte) 16);
    order.setPeriodDayPosition(PeriodDayPosition.SPECIFIC_DAY);
    order.setWeekendAdjust(WeekendAdjustType.AFTER);
    order.setQuoteToleranceDays((byte) 0);
    order.setValidFrom(opening.plusDays(1));
    order.setValidTo(opening.plusDays(1));
    order.setNextExecutionDate(order.getValidFrom());
    em.persist(order);
    em.flush();

    for (int iteration = 0; iteration < 2; iteration++) {
      AlgoSimulationResult result = run(environment);
      assertThat(result.getStatus()).as("failure: %s", result.getFailureMessage())
          .isEqualTo(AlgoSimulationRunStatus.COMPLETED);
      assertThat(result.getConventions()).contains(AlgoReplayOverdraftInterest.CONVENTION);
      // 16 to 30 June are 15 days at 1.00; the month end is the end date of the run.
      assertThat(source.transactions(environment.getId(), end.plusDays(1)))
          .filteredOn(transaction -> transaction.getTransactionType() == TransactionType.INTEREST_CASHACCOUNT)
          .singleElement().satisfies(interest -> {
            assertThat(interest.getTransactionDate()).isEqualTo(end);
            assertThat(interest.getCashaccountAmount()).isEqualTo(-15.0);
            assertThat(interest.isSimulationOpening()).isFalse();
          });
      assertThat(trailOf(result)).containsOnlyOnce(AlgoEventType.OVERDRAFT_INTEREST);
      // Interest is an expense: the curve ends 15 below the invested capital.
      List<SimulationRunEquityPoint> curve = replay.equitySeries(environment.getId());
      assertThat(curve.getLast().investedCapital() - curve.getLast().equity()).isCloseTo(15.0, within(1e-6));
    }
  }

  @Test
  @DisplayName("A security savings plan buys an instrument outside the hierarchy, which then receives its dividends")
  void replaySecurityStandingOrders() throws Exception {
    securityaccount();
    Security security = tradeableChfInstrument();
    clearDividendHistory(security);
    priceEveryDay(security);
    // Ex-date Thursday 25 June, after the purchases of 16 and 23 June; paid on Friday 26 June.
    var dividend = new grafioschtrader.entities.Dividend(security.getId(), opening.plusDays(10), opening.plusDays(11),
        2.0, 2.0, "CHF", grafioschtrader.types.CreateType.ADD_MODIFIED_USER);
    dividend.setCreateModifyTime(opening.atStartOfDay());
    em.persist(dividend);
    em.flush();
    em.clear();
    Tenant environment = environment(Map.of(cashId, 10_000.0));
    StandingOrderSecurity order = new StandingOrderSecurity();
    order.setIdTenant(environment.getId());
    order.setCashaccount(source.cashaccounts(environment.getId()).stream()
        .filter(account -> "CHF".equals(account.getCurrency())).findFirst().orElseThrow());
    order.setIdSecurityaccount(source.securityaccounts(environment.getId()).getFirst().getId());
    order.setSecurity(em.find(Security.class, security.getId()));
    order.setTransactionType(TransactionType.ACCUMULATE);
    order.setInvestAmount(1_000.0);
    order.setAmountIncludesCosts(true);
    order.setFractionalUnits(false);
    order.setTransactionCost(10.0);
    order.setRepeatUnit(RepeatUnit.DAYS);
    order.setRepeatInterval((short) 7);
    order.setPeriodDayPosition(PeriodDayPosition.SPECIFIC_DAY);
    order.setWeekendAdjust(WeekendAdjustType.AFTER);
    order.setQuoteToleranceDays((byte) 0);
    order.setValidFrom(opening.plusDays(1));
    order.setValidTo(end);
    order.setNextExecutionDate(order.getValidFrom());
    order.setNote("Replay security savings plan");
    em.persist(order);
    em.flush();

    for (int iteration = 0; iteration < 2; iteration++) {
      AlgoSimulationResult result = run(environment);
      assertThat(result.getStatus()).as("failure: %s", result.getFailureMessage())
          .isEqualTo(AlgoSimulationRunStatus.COMPLETED);
      List<Transaction> ledger = source.transactions(environment.getId(), end.plusDays(1));
      // (1000 - 10) / 100 = 9.9, rounded down to 9 whole units; 9 * 100 + 10 debited each time.
      List<Transaction> purchases = ledger.stream()
          .filter(transaction -> order.getId().equals(transaction.getIdStandingOrder())).toList();
      assertThat(purchases).hasSize(3).allSatisfy(transaction -> {
        assertThat(transaction.getTransactionType()).isEqualTo(TransactionType.ACCUMULATE);
        assertThat(transaction.getSecurity().getId()).isEqualTo(security.getId());
        assertThat(transaction.getUnits()).isEqualTo(9.0);
        assertThat(transaction.getQuotation()).isEqualTo(PRICE);
        assertThat(transaction.getTransactionCost()).isEqualTo(10.0);
        assertThat(transaction.getCashaccountAmount()).isEqualTo(-910.0);
        assertThat(transaction.isSimulationOpening()).isFalse();
      });
      assertThat(purchases.stream().map(Transaction::getTransactionDate).toList()).containsExactly(opening.plusDays(1),
          opening.plusDays(8), opening.plusDays(15));
      assertThat(ledger).filteredOn(transaction -> transaction.getTransactionType() == TransactionType.DIVIDEND)
          .singleElement().satisfies(payment -> {
            assertThat(payment.getTransactionDate()).isEqualTo(opening.plusDays(11));
            assertThat(payment.getCashaccountAmount()).isEqualTo(18 * 2.0);
          });
      assertThat(trailOf(result)).filteredOn(type -> type == AlgoEventType.SECURITY_STANDING_ORDER).hasSize(3);
      assertThat(trailOf(result)).doesNotContain(AlgoEventType.UNAVAILABLE);
    }
  }

  @Test
  @DisplayName("A security savings plan divides its amount by the price of the day, before and after a split")
  void securityStandingOrderAcrossASplit() throws Exception {
    securityaccount();
    Security security = tradeableChfInstrument();
    clearDividendHistory(security);
    priceEveryDay(security);
    split(security, opening.plusDays(4), 1, 4);
    Tenant environment = environment(Map.of(cashId, 100_000.0));
    StandingOrderSecurity order = new StandingOrderSecurity();
    order.setIdTenant(environment.getId());
    order.setCashaccount(source.cashaccounts(environment.getId()).stream()
        .filter(account -> "CHF".equals(account.getCurrency())).findFirst().orElseThrow());
    order.setIdSecurityaccount(source.securityaccounts(environment.getId()).getFirst().getId());
    order.setSecurity(em.find(Security.class, security.getId()));
    order.setTransactionType(TransactionType.ACCUMULATE);
    order.setInvestAmount(1_200.0);
    order.setAmountIncludesCosts(true);
    order.setFractionalUnits(false);
    order.setRepeatUnit(RepeatUnit.DAYS);
    order.setRepeatInterval((short) 7);
    order.setPeriodDayPosition(PeriodDayPosition.SPECIFIC_DAY);
    order.setWeekendAdjust(WeekendAdjustType.AFTER);
    order.setQuoteToleranceDays((byte) 0);
    order.setValidFrom(opening.plusDays(1));
    order.setValidTo(end);
    order.setNextExecutionDate(order.getValidFrom());
    order.setNote("Replay security savings plan");
    em.persist(order);
    em.flush();

    var purchases = generatedTrades(completed(run(environment)));

    assertThat(purchases).extracting(Transaction::getTransactionDate).containsExactly(opening.plusDays(1),
        opening.plusDays(8), opening.plusDays(15));
    assertThat(purchases).extracting(Transaction::getQuotation).containsExactly(4 * PRICE, PRICE, PRICE);
    assertThat(purchases).extracting(Transaction::getUnits).containsExactly(3.0, 12.0, 12.0);
    assertThat(purchases).extracting(Transaction::getCashaccountAmount).containsOnly(-1_200.0);
    assertConstantEquity(environment);
  }

  @Test
  @DisplayName("A cash-only environment buys its instruments once and does not rebalance inside the interval")
  void cashOnlyEnvironmentPurchasesBeforeItRebalances() throws Exception {
    Security security = allocation();

    AlgoSimulationResult run = run(environment());

    assertThat(run.getStatus()).as("failure was: %s", run.getFailureMessage())
        .isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    List<AlgoEventType> trail = trailOf(run);
    assertThat(trail).as("the buy-in is a purchase of its own, raised exactly once")
        .containsOnlyOnce(AlgoEventType.ALLOCATION_PLAN).contains(AlgoEventType.ALLOCATION_FILL);
    assertThat(trail).as("four redeployments per year reach no checkpoint within a fortnight")
        .doesNotContain(AlgoEventType.REBALANCE_PLAN, AlgoEventType.REBALANCE_FILL);
    assertThat(generatedTrades(run)).as("the instrument of the allocation was actually bought").anySatisfy(trade -> {
      assertThat(trade.getTransactionType()).isEqualTo(TransactionType.ACCUMULATE);
      assertThat(trade.getSecurity().getId()).isEqualTo(security.getId());
    });
  }

  @Test
  @DisplayName("An environment that opens holding securities is rebalanced instead of bought in")
  void investedEnvironmentRebalancesWithoutAPurchase() throws Exception {
    Security security = allocation();
    holdInMainTenant(security, 400);

    AlgoSimulationResult run = run(copiedEnvironment());

    assertThat(run.getStatus()).as("failure was: %s", run.getFailureMessage())
        .isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    List<AlgoEventType> trail = trailOf(run);
    assertThat(trail).as("it already holds positions, so there is nothing to buy in")
        .doesNotContain(AlgoEventType.ALLOCATION_PLAN, AlgoEventType.ALLOCATION_FILL);
    assertThat(trail).as("the first checkpoint is due at once and is the only one of the run")
        .containsOnlyOnce(AlgoEventType.REBALANCE_PLAN);
  }

  @Test
  @DisplayName("An order no single account can pay is funded out of the other cash account of the environment")
  void aShortfallIsFundedFromTheOtherCashAccountOfTheEnvironment() throws Exception {
    Security security = foreignAllocation();

    AlgoSimulationResult run = run(environment(Map.of(cashId, 100000.0, usdCashId, 100000.0)));

    assertThat(run.getStatus()).as("failure was: %s", run.getFailureMessage())
        .isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    assertThat(generatedTrades(run)).as("neither account holds the whole order, yet it was bought")
        .anySatisfy(trade -> {
          assertThat(trade.getTransactionType()).isEqualTo(TransactionType.ACCUMULATE);
          assertThat(trade.getSecurity().getId()).isEqualTo(security.getId());
        });
    assertThat(eventsOf(run)).as("the money that was moved is on the record, against the instrument it paid for")
        .anySatisfy(entry -> {
          assertThat(entry.getEventType()).isEqualTo(AlgoEventType.FUNDING_TRANSFER);
          assertThat(entry.getIdSecuritycurrency()).isEqualTo(security.getId());
          assertThat(entry.getCurrency()).isEqualTo("CHF");
          assertThat(entry.getAmount()).isPositive();
          assertThat(entry.getRationale()).isEqualTo("REPLAY_FUNDING_TRANSFER");
          assertThat(entry.getDetails()).contains("Replay USD");
        });
    assertThat(eventsOf(run)).filteredOn(entry -> entry.getUnits() != null)
        .allSatisfy(entry -> assertThat(entry.getUnits()).isEqualTo(Math.floor(entry.getUnits())));
    assertThat(eventsOf(run)).filteredOn(entry -> entry.getPrice() != null)
        .allSatisfy(entry -> assertThat(entry.getPrice())
            .isEqualTo(DataHelper.round(entry.getPrice(), BaseConstants.FID_MAX_FRACTION_DIGITS)));
    assertThat(eventsOf(run)).filteredOn(entry -> entry.getAmount() != null && "CHF".equals(entry.getCurrency()))
        .allSatisfy(entry -> assertThat(entry.getAmount())
            .isEqualTo(DataHelper.round(entry.getAmount(), BaseConstants.FID_STANDARD_FRACTION_DIGITS)));

    List<Transaction> movements = generatedCashMovements(run);
    Transaction withdrawal = oneOfType(movements, TransactionType.WITHDRAWAL);
    Transaction deposit = oneOfType(movements, TransactionType.DEPOSIT);
    assertThat(withdrawal.getCashaccount().getId()).as("the money leaves the account that cannot pay in its own right")
        .isEqualTo(source.cashaccounts(run.getIdTenant()).stream().filter(a -> a.getCurrency().equals("USD"))
            .findFirst().orElseThrow().getId());
    assertThat(deposit.getCashaccount().getId())
        .as("and arrives on the account of the environment currency, which is"
            + " the only direction the exchange rate of a tenant exists in")
        .isEqualTo(source.cashaccounts(run.getIdTenant()).stream().filter(a -> a.getCurrency().equals("CHF"))
            .findFirst().orElseThrow().getId());
    assertThat(withdrawal.getConnectedIdTransaction()).isEqualTo(deposit.getIdTransaction());
    assertThat(deposit.getConnectedIdTransaction()).isEqualTo(withdrawal.getIdTransaction());
    assertThat(withdrawal.getCashaccountAmount()).isNegative();
    assertThat(deposit.getCashaccountAmount()).isEqualTo(-withdrawal.getCashaccountAmount() * USD_CHF, within(0.01));
    assertThat(withdrawal.getCurrencyExRate()).isCloseTo(USD_CHF, within(1e-4));
    assertThat(withdrawal.getAlgoFillId()).as("a transfer has no fill identity, and the unique key permits many nulls")
        .isNull();

    Transaction purchase = generatedTrades(run).getFirst();
    assertThat(withdrawal.getTransactionTime().toLocalDate())
        .as("money that arrives on the day of the order does not pay for it: the overdraft guard takes the balance"
            + " before the day, so the transfer has to be dated earlier than the fill")
        .isBefore(purchase.getTransactionTime().toLocalDate());
  }

  @Test
  @DisplayName("Nothing is moved while one cash account can pay the order outright")
  void nothingIsMovedWhileOneAccountCanPayTheOrder() throws Exception {
    allocation();

    AlgoSimulationResult run = run(environment());

    assertThat(run.getStatus()).as("failure was: %s", run.getFailureMessage())
        .isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    assertThat(trailOf(run)).as("the environment settles from one account, so its cash stays where it was put")
        .doesNotContain(AlgoEventType.FUNDING_TRANSFER);
    assertThat(generatedCashMovements(run)).isEmpty();
  }

  @Test
  @DisplayName("A repeat run removes the funding transfers of the previous one")
  void aRepeatRunRemovesTheFundingTransfersOfThePreviousOne() throws Exception {
    foreignAllocation();
    Tenant environment = environment(Map.of(cashId, 100000.0, usdCashId, 100000.0));

    AlgoSimulationResult first = run(environment);
    int afterFirst = source.transactions(environment.getId(), end.plusDays(1)).size();
    AlgoSimulationResult second = run(environment);

    assertThat(first.getIdSimulationResult()).isEqualTo(second.getIdSimulationResult());
    assertThat(second.getStatus()).as("failure was: %s", second.getFailureMessage())
        .isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    assertThat(source.transactions(environment.getId(), end.plusDays(1))).as("both sides of a transfer are generated,"
        + " so both are deleted again and the second run neither doubles nor orphans them").hasSize(afterFirst);
    assertThat(
        source.transactions(environment.getId(), end.plusDays(1)).stream().filter(Transaction::isSimulationOpening))
            .as("the opening ledger is the two deposits and nothing else").hasSize(2);
  }

  @Test
  @DisplayName("An environment without a recoverable opening definition is refused rather than replayed")
  void openingDefinitionIsRequired() throws Exception {
    Tenant environment = environment();
    em.createQuery("UPDATE Tenant t SET t.simulationStartDate = NULL WHERE t.idTenant = ?1")
        .setParameter(1, environment.getId()).executeUpdate();
    em.clear();

    assertViolation(() -> replay.prepare(environment.getId(), end, user), "simulation.start.date",
        "gt.simulation.run.no.opening");
  }

  @Test
  @DisplayName("An end date that does not lie after the opening date is refused")
  void endDateMustFollowTheOpeningDate() throws Exception {
    Tenant environment = environment();

    assertViolation(() -> replay.prepare(environment.getId(), opening, user), "end.date",
        "gt.simulation.run.date.invalid");
  }

  // -----------------------------------------------------------------------------------------------------------------
  // Allocation fixture: one bucket, one instrument, one constant price
  // -----------------------------------------------------------------------------------------------------------------

  /**
   * Completes the hierarchy of the fixture into a full allocation: one strategic bucket holding one instrument at 100%
   * of a 100% ceiling, with a rebalancing strategy of four redeployments per year and a two point tolerance.
   *
   * <p>
   * The instrument keeps the same closing price on every day of the window. A constant price is what makes the
   * assertions about the number of checkpoints mean something: the allocation reaches its target exactly and stays
   * there, so anything that still rebalances does so because the interval was ignored and not because prices moved.
   * </p>
   *
   * @return the instrument of the allocation
   */
  private Security asDirectBond(Security security) {
    var bondClass = em.createQuery("SELECT a FROM Assetclass a", grafioschtrader.entities.Assetclass.class)
        .getResultList().stream()
        .filter(a -> a.getCategoryType() == grafioschtrader.types.AssetclassType.FIXED_INCOME && a
            .getSpecialInvestmentInstrument() == grafioschtrader.types.SpecialInvestmentInstruments.DIRECT_INVESTMENT)
        .findFirst().orElseThrow();
    security.setAssetClass(bondClass);
    security.setDistributionFrequency(grafioschtrader.types.DistributionFrequency.DF_MONTHLY);
    return security;
  }

  private void setBondTerms(Security security, double rate, grafioschtrader.types.CouponDayCount dayCount) {
    SecurityBondTerms bondTerms = new SecurityBondTerms();
    bondTerms.setCouponRate(rate);
    bondTerms.setCouponDayCount(dayCount);
    SecuritySimulationMetadata metadata = new SecuritySimulationMetadata();
    metadata.setBondTerms(bondTerms);
    security.setSimulationMetadata(metadata);
  }

  private Security allocation() {
    securityaccount();
    Security security = tradeableChfInstrument();
    clearDividendHistory(security);
    priceEveryDay(security);
    em.find(Watchlist.class, em.find(AlgoTop.class, topId).getIdWatchlist())
        .setSecuritycurrencyList(new ArrayList<>(List.of(security)));
    bucketWith(security);
    em.flush();
    em.clear();
    return em.find(Security.class, security.getId());
  }

  /** One strategic bucket holding one instrument at 100% of a 100% ceiling, with the rebalancing strategy on top. */
  private void bucketWith(Security security) {
    AlgoAssetclass bucket = new AlgoAssetclass();
    bucket.setIdTenant(tenantId);
    bucket.setIdAlgoAssetclassParent(topId);
    bucket.setPercentage(100f);
    bucket.setName("Replay equities");
    em.persist(bucket);
    em.flush();
    AlgoSecurity member = new AlgoSecurity();
    member.setIdTenant(tenantId);
    member.setIdAlgoSecurityParent(bucket.getId());
    member.setPercentage(100f);
    member.setSecurity(security);
    em.persist(member);
    AlgoStrategy strategy = new AlgoStrategy();
    strategy.setIdTenant(tenantId);
    strategy.setIdAlgoAssetclassSecurity(topId);
    strategy.setAlgoStrategyImplementations(AlgoStrategyImplementationType.AS_HOLDING_TOP_REBALANCING);
    strategy.setStrategyConfig("{\"timePeriodPerYear\":4,\"thresholdPercentage\":2}");
    strategy.setActivatable(true);
    em.persist(strategy);
  }

  private void setRebalancingFrequency(int timePeriodPerYear) {
    AlgoStrategy strategy = em
        .createQuery("SELECT s FROM AlgoStrategy s WHERE s.idTenant = ?1 AND s.idAlgoAssetclassSecurity = ?2",
            AlgoStrategy.class)
        .setParameter(1, tenantId).setParameter(2, topId).getSingleResult();
    strategy.setStrategyConfig("{\"timePeriodPerYear\":" + timePeriodPerYear + ",\"thresholdPercentage\":2}");
  }

  /**
   * The same allocation, but around an instrument in a foreign currency and with the pair the environment needs to
   * value and to settle it. Two accounts funded with 100 000 each and a rate of 0.9 make an equity of 190 000 CHF,
   * which the single line of the hierarchy wants to deploy whole - more than either account holds on its own.
   *
   * @return the instrument of the allocation
   */
  private Security foreignAllocation() {
    usdChfPair();
    securityaccount();
    Security security = tradeableInstrument("USD");
    clearDividendHistory(security);
    priceEveryDay(security);
    em.find(Watchlist.class, em.find(AlgoTop.class, topId).getIdWatchlist())
        .setSecuritycurrencyList(new ArrayList<>(List.of(security)));
    bucketWith(security);
    em.flush();
    em.clear();
    return em.find(Security.class, security.getId());
  }

  /**
   * One instrument of the test database that can carry the whole window: priced in the tenant currency, not derived,
   * not a margin product, attached to an exchange and active on every day of the run.
   */
  private Security tradeableChfInstrument() {
    return tradeableInstrument("CHF");
  }

  /** Reference instruments are shared fixtures; rolled back with the test, so income is explicit in each scenario. */
  private void clearDividendHistory(Security security) {
    em.createQuery("DELETE FROM Dividend d WHERE d.idSecuritycurrency = ?1").setParameter(1, security.getId())
        .executeUpdate();
  }

  private Security tradeableInstrument(String currency) {
    List<Security> candidates = em
        .createQuery("SELECT s FROM Security s WHERE s.currency = ?3 AND s.idLinkSecuritycurrency IS NULL"
            + " AND s.assetClass IS NOT NULL AND s.stockexchange IS NOT NULL"
            + " AND (s.activeFromDate IS NULL OR s.activeFromDate <= ?1) AND s.activeToDate >= ?2"
            + " ORDER BY s.idSecuritycurrency", Security.class)
        .setParameter(1, opening).setParameter(2, end).setParameter(3, currency).setMaxResults(50).getResultList();
    return candidates.stream().filter(candidate -> !candidate.isMarginInstrument()).findFirst()
        .orElseThrow(() -> new IllegalStateException("no tradeable " + currency + " instrument in the test database"));
  }

  private void priceEveryDay(Security security) {
    priceEveryDay(security.getId(), PRICE);
  }

  /**
   * Gives one instrument or one currency pair the same closing price on every day of the window. A pair is priced the
   * same way an instrument is, because both are a securitycurrency, and both need a quote on every day: a funding
   * transfer is dated on the day the order was decided and the order itself on the next one.
   *
   * @param idSecuritycurrency the instrument or currency pair to price
   * @param price              the close every day of the window carries
   */
  private void priceEveryDay(Integer idSecuritycurrency, double price) {
    for (LocalDate date = opening; !date.isAfter(end); date = date.plusDays(1)) {
      List<Historyquote> existing = em
          .createQuery("SELECT h FROM Historyquote h WHERE h.idSecuritycurrency = ?1 AND h.date = ?2",
              Historyquote.class)
          .setParameter(1, idSecuritycurrency).setParameter(2, date).getResultList();
      if (existing.isEmpty()) {
        em.persist(new Historyquote(idSecuritycurrency, HistoryquoteCreateType.CONNECTOR_CREATED, date, price));
      } else {
        existing.getFirst().setClose(price);
      }
    }
    em.flush();
  }

  /** The pair the environment needs to value its USD account and to price a transfer out of it. */
  private Currencypair usdChfPair() {
    Currencypair pair = em
        .createQuery("SELECT c FROM Currencypair c WHERE c.fromCurrency = 'USD' AND c.toCurrency = 'CHF'",
            Currencypair.class)
        .setMaxResults(1).getResultList().stream().findFirst().orElse(null);
    if (pair == null) {
      pair = new Currencypair("USD", "CHF");
      em.persist(pair);
      em.flush();
    }
    priceEveryDay(pair.getIdSecuritycurrency(), USD_CHF);
    return pair;
  }

  /** The custody account a replayed order is booked into; without one a run has nowhere to put a position. */
  private Securityaccount securityaccount() {
    List<Securityaccount> existing = em
        .createQuery("SELECT a FROM Securityaccount a WHERE a.idTenant = ?1", Securityaccount.class)
        .setParameter(1, tenantId).getResultList();
    if (!existing.isEmpty()) {
      return existing.getFirst();
    }
    Securityaccount account = new Securityaccount("Replay custody", em.find(Cashaccount.class, cashId).getPortfolio());
    account.setIdTenant(tenantId);
    var plans = em.createQuery("SELECT p FROM TradingPlatformPlan p", TradingPlatformPlan.class).setMaxResults(1)
        .getResultList();
    TradingPlatformPlan plan;
    if (plans.isEmpty()) {
      plan = new TradingPlatformPlan();
      plan.setPlatformPlanNameByLanguage("Replay fixture", grafiosch.types.Language.ENGLISH);
      plan.setPlatformPlanNameByLanguage("Replay Test", grafiosch.types.Language.GERMAN);
      em.persist(plan);
    } else
      plan = plans.getFirst();
    account.setTradingPlatformPlan(plan);
    em.persist(account);
    em.flush();
    return account;
  }

  /**
   * Puts a position into the main tenant on the opening day, so that a copied environment starts invested. Booked
   * directly rather than through the transaction repository: this is the opening state of a fixture and not a trade
   * under test.
   *
   * @param security the instrument to hold
   * @param units    how many are held
   */
  private void holdInMainTenant(Security security, double units) {
    holdInMainTenant(security, units, PRICE);
  }

  private void holdInMainTenant(Security security, double units, double price) {
    holdInMainTenant(security, units, price, opening);
  }

  private void holdInMainTenant(Security security, double units, double price, LocalDate date) {
    Securityaccount account = securityaccount();
    Transaction trade = new Transaction(account.getId(), em.find(Cashaccount.class, cashId),
        em.find(Security.class, security.getId()), -units * price, units, price, TransactionType.ACCUMULATE, 0.0, 0.0,
        null, date.atTime(16, 0), null, null, null, false);
    trade.setIdTenant(tenantId);
    em.persist(trade);
    em.flush();
    em.clear();
    balances.createCashaccountBalanceEntireByTenant(tenantId);
  }

  private Tenant copiedEnvironment() throws Exception {
    SimulationTenantCreateDTO dto = new SimulationTenantCreateDTO();
    dto.setIdAlgoTop(topId);
    dto.setTenantName("Replay copied environment");
    dto.setInitializationMode(SimulationInitializationMode.COPY_PORTFOLIO);
    dto.setSimulationStartDate(opening);
    return simulations.createSimulationTenant(dto);
  }

  private List<AlgoEventType> trailOf(AlgoSimulationResult run) {
    return events.findByIdSimulationResultOrderByEventDateDescIdAlgoEventDesc(run.getIdSimulationResult(),
        PageRequest.of(0, 500)).getContent().stream().map(entry -> entry.getEventType()).toList();
  }

  private List<Transaction> generatedTrades(AlgoSimulationResult run) {
    return source.transactions(run.getIdTenant(), end.plusDays(1)).stream()
        .filter(transaction -> !transaction.isSimulationOpening() && transaction.getSecurity() != null).toList();
  }

  private double netUnits(List<Transaction> transactions, Security security) {
    return transactions.stream()
        .filter(t -> t.getSecurity() != null && t.getSecurity().getId().equals(security.getId()))
        .filter(t -> t.getTransactionType() == TransactionType.ACCUMULATE
            || t.getTransactionType() == TransactionType.REDUCE)
        .mapToDouble(t -> t.getUnits() * (t.getTransactionType() == TransactionType.ACCUMULATE ? 1 : -1)).sum();
  }

  /** The cash movements a run generated: everything it wrote that carries no instrument. */
  private List<Transaction> generatedCashMovements(AlgoSimulationResult run) {
    return source.transactions(run.getIdTenant(), end.plusDays(1)).stream()
        .filter(transaction -> !transaction.isSimulationOpening() && transaction.getSecurity() == null).toList();
  }

  private List<AlgoEventLog> eventsOf(AlgoSimulationResult run) {
    return events.findByIdSimulationResultOrderByEventDateDescIdAlgoEventDesc(run.getIdSimulationResult(),
        PageRequest.of(0, 500)).getContent();
  }

  private Transaction oneOfType(List<Transaction> transactions, TransactionType type) {
    return transactions.stream().filter(transaction -> transaction.getTransactionType() == type).findFirst()
        .orElseThrow(() -> new AssertionError("no " + type + " among " + transactions.size() + " cash movements"));
  }
}
