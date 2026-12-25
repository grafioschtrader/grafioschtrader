package grafioschtrader.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.service.EntityLimitService;
import grafioschtrader.algo.SimulationRunRequestDTO;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.dto.AlgoHierarchyDto;
import grafioschtrader.entities.AlgoSimulationResult;
import grafioschtrader.entities.AlgoTop;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.StandingOrderSecurity;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.Transaction;
import grafioschtrader.repository.AlgoAssetclassJpaRepository;
import grafioschtrader.repository.AlgoEventLogJpaRepository;
import grafioschtrader.repository.AlgoExecutionStateJpaRepository;
import grafioschtrader.repository.AlgoReplayRepository;
import grafioschtrader.repository.AlgoSecurityJpaRepository;
import grafioschtrader.repository.AlgoSimulationResultJpaRepository;
import grafioschtrader.repository.AlgoStrategyJpaRepository;
import grafioschtrader.repository.AlgoTopJpaRepository;
import grafioschtrader.repository.AlgoTradingRepository;
import grafioschtrader.repository.HoldCashaccountBalanceJpaRepository;
import grafioschtrader.repository.HoldCashaccountDepositJpaRepository;
import grafioschtrader.repository.HoldSecurityaccountSecurityJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.repository.SimulationSourceRepository;
import grafioschtrader.repository.StandingOrderJpaRepository;
import grafioschtrader.types.AlgoSimulationRunStatus;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import tools.jackson.databind.json.JsonMapper;

/**
 * Validates and prepares a historical replay before execution: checks ownership and readiness, captures the immutable
 * hierarchy and input assumptions, resets a simulation environment to its opening ledger and opens the per-run
 * {@link AlgoReplayState}.
 */
@Service
public class AlgoReplayPreparationService {

  private final AlgoSimulationResultJpaRepository results;
  private final AlgoEventLogJpaRepository events;
  private final AlgoReplayRepository replayRepository;
  private final AlgoExecutionStateJpaRepository executionStates;
  private final AlgoTopJpaRepository algoTops;
  private final AlgoTopReadinessService readinessService;
  private final AlgoAssetclassJpaRepository algoBuckets;
  private final AlgoSecurityJpaRepository algoMembers;
  private final AlgoStrategyJpaRepository algoStrategies;
  private final AlgoTradingRepository data;
  private final AlgoRebalancingService rebalancing;
  private final AlgoExposureSignalService exposureSignals;
  private final AlgoReplayCalendar calendar;
  private final AlgoReplayBooking booking;
  private final AlgoReplayIncomeService incomeService;
  private final AlgoReplayInputs replayInputs;
  private final AlgoReplayActionInputs actionInputs;
  private final AlgoReplayResultService resultService;
  private final SimulationSourceRepository source;
  private final SecuritysplitJpaRepository securitySplits;
  private final SecurityJpaRepository securityJpaRepository;
  private final StandingOrderJpaRepository standingOrders;
  private final HoldSecurityaccountSecurityJpaRepository securityHoldings;
  private final HoldCashaccountBalanceJpaRepository cashHoldings;
  private final HoldCashaccountDepositJpaRepository deposits;
  private final TransactionCostEvalExEstimator costEstimator;
  private final TaxEvalExEstimator taxEstimator;
  private final EntityLimitService entityLimitService;
  private final GlobalparametersService globalparametersService;
  private final AlgoHierarchyViewService hierarchyView;
  private final TransactionTemplate transactionTemplate;
  private final JsonMapper jsonMapper;

  @PersistenceContext
  private EntityManager entityManager;

  public AlgoReplayPreparationService(AlgoSimulationResultJpaRepository results, AlgoEventLogJpaRepository events,
      AlgoReplayRepository replayRepository, AlgoExecutionStateJpaRepository executionStates,
      AlgoTopJpaRepository algoTops, AlgoTopReadinessService readinessService, AlgoAssetclassJpaRepository algoBuckets,
      AlgoSecurityJpaRepository algoMembers, AlgoStrategyJpaRepository algoStrategies, AlgoTradingRepository data,
      AlgoRebalancingService rebalancing, AlgoExposureSignalService exposureSignals, AlgoReplayCalendar calendar,
      AlgoReplayBooking booking, AlgoReplayIncomeService incomeService, AlgoReplayInputs replayInputs,
      AlgoReplayActionInputs actionInputs, AlgoReplayResultService resultService, SimulationSourceRepository source,
      SecuritysplitJpaRepository securitySplits, SecurityJpaRepository securityJpaRepository,
      StandingOrderJpaRepository standingOrders, HoldSecurityaccountSecurityJpaRepository securityHoldings,
      HoldCashaccountBalanceJpaRepository cashHoldings, HoldCashaccountDepositJpaRepository deposits,
      TransactionCostEvalExEstimator costEstimator, TaxEvalExEstimator taxEstimator,
      EntityLimitService entityLimitService, GlobalparametersService globalparametersService,
      AlgoHierarchyViewService hierarchyView, TransactionTemplate transactionTemplate, JsonMapper jsonMapper) {
    this.results = results;
    this.events = events;
    this.replayRepository = replayRepository;
    this.executionStates = executionStates;
    this.algoTops = algoTops;
    this.readinessService = readinessService;
    this.algoBuckets = algoBuckets;
    this.algoMembers = algoMembers;
    this.algoStrategies = algoStrategies;
    this.data = data;
    this.rebalancing = rebalancing;
    this.exposureSignals = exposureSignals;
    this.calendar = calendar;
    this.booking = booking;
    this.incomeService = incomeService;
    this.replayInputs = replayInputs;
    this.actionInputs = actionInputs;
    this.resultService = resultService;
    this.source = source;
    this.securitySplits = securitySplits;
    this.securityJpaRepository = securityJpaRepository;
    this.standingOrders = standingOrders;
    this.securityHoldings = securityHoldings;
    this.cashHoldings = cashHoldings;
    this.deposits = deposits;
    this.costEstimator = costEstimator;
    this.taxEstimator = taxEstimator;
    this.entityLimitService = entityLimitService;
    this.globalparametersService = globalparametersService;
    this.hierarchyView = hierarchyView;
    this.transactionTemplate = transactionTemplate;
    this.jsonMapper = jsonMapper;
  }

  /**
   * Validates the request, records the run and fills the start profile of the run log. A refusal by the day limit
   * leaves the horizon and the strategy types in the profile and marks it, so that the caller can log the refusal.
   */
  AlgoSimulationResult prepare(Integer idSimTenant, SimulationRunRequestDTO request, User user,
      AlgoReplayRunMeasurement measurement) {
    LocalDate endDate = request.getEndDate();
    Tenant tenant = requireOwnedSimulation(idSimTenant, user);
    // Home before environment, the order every lifecycle operation uses, so that creating, replaying and deleting an
    // environment can never wait on each other in a cycle. The write path of a transaction and the replay itself take
    // the environment lock alone and never ask for home, so they cannot close one either.
    data.lockTenant(user.getActualIdTenant());
    data.lockTenant(idSimTenant);
    // Ownership was read unlocked a moment ago; re-read it now that nothing else can change it.
    tenant = requireOwnedSimulation(idSimTenant, user);
    LocalDate openingDate = tenant.getSimulationStartDate();
    if (openingDate == null || tenant.getSimulationInitializationMode() == null) {
      throw new DataViolationException(AlgoHistoricalValuationService.FIELD_SIMULATION_START_DATE,
          "gt.simulation.run.no.opening", null);
    }
    AlgoHistoricalValuationService.validateDate(endDate, "end.date");
    if (!endDate.isAfter(openingDate)) {
      throw new DataViolationException("end.date", "gt.simulation.run.date.invalid", new Object[] { openingDate });
    }
    AlgoTop algoTop = algoTops.findById(tenant.getIdAlgoTop())
        .orElseThrow(() -> new DataViolationException("id.algo.top", "simulation.algotop.not.found", null));
    // The strategy is shared with the main tenant and may have been edited since the environment was created.
    readinessService.requireReadyForReplay(algoTop, localeOf(user));
    List<LocalDate> runDates = calendar.runDates(openingDate, endDate);
    measurement.openingDate = openingDate;
    measurement.endDate = endDate;
    measurement.tradingDaysPlanned = runDates.size();
    measurement.strategyImpls = strategyImpls(algoTop);
    int maxRunTradingDays = globalparametersService.getSimulationMaxRunTradingDays();
    if (runDates.size() > maxRunTradingDays) {
      measurement.rejectedByLimit = true;
      throw new DataViolationException("end.date", "gt.simulation.run.too.long", new Object[] { maxRunTradingDays });
    }
    List<StandingOrderSecurity> securityOrders = standingOrders.findByIdTenant(idSimTenant).stream()
        .filter(StandingOrderSecurity.class::isInstance).map(StandingOrderSecurity.class::cast).toList();
    Map<Integer, Security> securities = replaySecurities(tenant, algoTop, securityOrders);
    requireCouponRates(tenant, algoTop, securities.values(), openingDate, securityOrders);
    AlgoSimulationResult run = results.findByIdTenant(idSimTenant).map(resultService::reconcile)
        .orElseGet(AlgoSimulationResult::new);
    if (run.getStatus() == AlgoSimulationRunStatus.RUNNING) {
      throw new DataViolationException("id.tenant", "gt.simulation.run.already.running", null);
    }
    initializeRun(run, request, tenant, algoTop, openingDate, endDate, runDates.size(), securities.values(),
        securityOrders, measurement);
    return results.save(run);
  }

  private void initializeRun(AlgoSimulationResult run, SimulationRunRequestDTO request, Tenant tenant, AlgoTop algoTop,
      LocalDate openingDate, LocalDate endDate, int tradingDaysTotal, Collection<Security> securities,
      List<StandingOrderSecurity> securityOrders, AlgoReplayRunMeasurement measurement) {
    Integer idSimTenant = tenant.getId();
    run.setIdTenant(idSimTenant);
    run.setIdAlgoTop(algoTop.getId());
    run.setOpeningDate(openingDate);
    run.setEndDate(endDate);
    run.setStatus(AlgoSimulationRunStatus.RUNNING);
    run.setStartedAt(LocalDateTime.now());
    run.setFinishedAt(null);
    run.setTradingDaysTotal(tradingDaysTotal);
    run.setTradingDaysDone(0);
    run.setHierarchySnapshot(snapshotHierarchy(algoTop));
    run.setConventions(
        AlgoHistoricalReplayService.conventions(AlgoReplayFees.anyModelActive(source.securityaccounts(idSimTenant))));
    run.setDividendPaymentDelayDays(globalparametersService.getSimulationDividendPaymentDelayDays());
    run.setApplyTaxModels(request.isApplyTaxModels());
    run.setGenerateBondCoupons(request.isGenerateBondCoupons());
    if (request.isApplyTaxModels()) {
      run.setConventions(run.getConventions().replace("REPLAY_GROSS_DIVIDENDS", "REPLAY_NET_INCOME"));
    }
    if (request.isGenerateBondCoupons()) {
      run.setConventions(run.getConventions() + " REPLAY_GENERATED_COUPONS");
    }
    var capturedInputs = captureInputs(run, algoTop, securities);
    var effectiveAllocation = AlgoReplayAllocation.capture(algoTop,
        algoBuckets.findByIdTenantAndIdAlgoAssetclassParent(algoTop.getIdTenant(), algoTop.getId()),
        bucket -> algoMembers.findByIdAlgoSecurityParentAndIdTenant(bucket.getId(), algoTop.getIdTenant()),
        security -> capturedInputs.excluded(security.getId()));
    var line = AlgoReplayInstrumentLine.of(capturedInputs,
        source.transactions(idSimTenant, openingDate.plusDays(1)), openingDate);
    readinessService.requireInstrumentsDistinct(algoTop, line::key, AlgoTopReadinessService.currentLocale());
    exposureSignals.requireNoStandingOrders(algoTop, effectiveAllocation, openingDate, securityOrders, line);
    AlgoReplayInputs.Snapshot withFees;
    try {
      withFees = AlgoReplayCustodyService.capture(capturedInputs.withAllocation(effectiveAllocation),
          source.securityaccounts(idSimTenant), source.cashaccounts(idSimTenant), request.getCustodyOpeningYaml(),
          openingDate, endDate);
    } catch (IllegalArgumentException e) {
      throw new DataViolationException("custody.opening.yaml", "gt.simulation.custody.invalid",
          new Object[] { e.getMessage() });
    }
    run.setInputAssumptionsJson(AlgoReplayInputs.write(withFees));
    run.setConventions(run.getConventions() + " " + AlgoReplayFx.convention(withFees));
    run.setConventions(run.getConventions()
        + (withFees.custodyOpening().isEmpty() ? " REPLAY_CUSTODY_UNMODELLED" : " REPLAY_CUSTODY_MODELLED"));
    if (!withFees.borrowingRatesOrEmpty().isEmpty()) {
      run.setConventions(run.getConventions() + " " + AlgoReplayOverdraftInterest.CONVENTION);
    }
    captureProfile(measurement, run, tenant, algoTop, securities, withFees);
    clearPreviousOutcome(run);
  }

  /**
   * Freezes the instruments of the run together with those its recorded security actions and its signal references lead
   * to, and the actions themselves with their prices and exchange rates.
   */
  private AlgoReplayInputs.Snapshot captureInputs(AlgoSimulationResult run, AlgoTop algoTop,
      Collection<Security> securities) {
    Integer idSimTenant = run.getIdTenant();
    List<Securityaccount> accounts = source.securityaccounts(idSimTenant);
    var scope = actionInputs.scope(securities, exposureSignals.referenceSecurities(algoTop), run.getOpeningDate(),
        run.getEndDate());
    var inputs = replayInputs.capture(run.isApplyTaxModels(), run.isGenerateBondCoupons(),
        run.getDividendPaymentDelayDays(), idSimTenant, scope.securities().values(), accounts,
        source.cashaccounts(idSimTenant), run.getOpeningDate(), run.getEndDate());
    return inputs.withActions(actionInputs.capture(inputs, scope, accounts, run.getOpeningDate(), run.getEndDate()));
  }

  private static void clearPreviousOutcome(AlgoSimulationResult run) {
    run.setTaxIncomeSummaryJson(null);
    run.setPaidDividends(null);
    run.setFxMarkupPaid(null);
    run.setFxUncoveredConversions(null);
    run.setDividendReceivables(null);
    run.setTotalReturn(null);
    run.setAnnualizedReturn(null);
    run.setMaxDrawdown(null);
    run.setMaxDrawdownDurationDays(null);
    run.setEquitySeriesJson(null);
    run.setSharpeRatio(null);
    run.setTotalTrades(null);
    run.setWinningTrades(null);
    run.setLosingTrades(null);
    run.setFailureMessage(null);
  }

  /**
   * Puts the environment back into the state its opening definition describes: replay-generated and user-entered
   * transactions are removed and the holdings are rebuilt from the remaining opening ledger, exactly as the creation of
   * the environment builds them.
   */
  Tenant restoreOpeningState(Integer idTenant) {
    // A synchronous caller may still manage holdings from the previous run. The native rebuild must not merge into
    // those deleted instances. Flush the recorded run first, then load the opening ledger in a fresh context.
    entityManager.flush();
    entityManager.clear();
    replayRepository.clearGeneratedTransactionReferences(idTenant);
    replayRepository.deleteSecurityTransfers(idTenant);
    replayRepository.deleteSecurityActionApplications(idTenant);
    replayRepository.deleteGeneratedTransactions(idTenant);
    replayRepository.deleteEvents(idTenant);
    executionStates.deleteByIdTenant(idTenant);
    securityHoldings.createSecurityHoldingsEntireByTenant(idTenant);
    cashHoldings.createCashaccountBalanceEntireByTenant(idTenant);
    deposits.createCashaccountDepositTimeFrameByTenant(idTenant);
    return data.lockTenant(idTenant);
  }

  AlgoReplayState openState(AlgoSimulationResult run, Tenant tenant, AlgoTop algoTop, AlgoReplayMarketData market,
      boolean initialPurchaseRequired, User user) {
    return new AlgoReplayState(run, tenant, algoTop, market, initialPurchaseRequired, localeOf(user),
        rebalancing.hasRebalancingStrategy(algoTop),
        entityLimitService.resolve(user, LimitKeyConfig.KEY_ALGO_EVENT_LOG).orElse(null), source, algoBuckets,
        algoMembers, costEstimator, taxEstimator, incomeService, events, transactionTemplate,
        globalparametersService.getCurrencyPrecision(), booking.fxRates(market), securityJpaRepository::findAllById);
  }

  /**
   * Establishes that the environment exists and belongs to the calling user. The read takes no lock: the question is
   * answered by three columns that never change during a run, and most callers - the status, the trail and the
   * cancellation - are read paths with no transaction of their own, where a pessimistic lock would raise
   * {@code No active transaction} rather than an answer. The one caller that has to serialize against a concurrent
   * writer, {@link #prepare}, locks the tenant itself inside its transaction.
   */
  Tenant requireOwnedSimulation(Integer idSimTenant, User user) {
    Tenant tenant = data.findTenant(idSimTenant);
    if (tenant == null || tenant.getTenantKindType() != TenantKindType.SIMULATION_COPY
        || !user.getActualIdTenant().equals(tenant.getIdParentTenant())) {
      throw new DataViolationException("id.tenant", "simulation.algotop.not.found", null);
    }
    return tenant;
  }

  /**
   * The language of the user a run is executed for, falling back to the root language when the account carries none.
   *
   * @param user the owner of the run
   * @return the locale the details of the trail are resolved in
   */
  static Locale localeOf(User user) {
    return user.getLocaleStr() == null || user.getLocaleStr().isBlank() ? Locale.ROOT : user.createAndGetJavaLocale();
  }

  /**
   * Refuses a replay that contains a direct bond without a coupon rate, as long as that bond can still earn interest
   * after the opening day. The readiness check already covers the instruments of the strategy; this also covers a bond
   * that the environment only holds from its opening transactions. The environment carries the whole transaction
   * history of its owner, so a bond that was sold long before the opening, or that matured on or before it, is ignored:
   * the replay never pays it a coupon. A bond a security standing order buys after the opening day counts as well.
   */
  private void requireCouponRates(Tenant tenant, AlgoTop algoTop, Collection<Security> securities,
      LocalDate openingDate, List<StandingOrderSecurity> securityOrders) {
    List<Security> candidates = securities.stream().filter(Security::isSimulationCouponRateMissing)
        .filter(security -> security.getActiveToDate() == null || security.getActiveToDate().isAfter(openingDate))
        .toList();
    if (candidates.isEmpty()) {
      return;
    }
    Set<Integer> members = strategyMembers(tenant, algoTop, openingDate);
    securityOrders.stream().filter(
        order -> order.getTransactionType() == TransactionType.ACCUMULATE && order.getValidTo().isAfter(openingDate))
        .forEach(order -> members.add(order.getSecurity().getId()));
    List<Transaction> ledger = source.transactions(tenant.getId(), openingDate.plusDays(1));
    candidates.stream()
        .filter(security -> members.contains(security.getId())
            || !AlgoReplayTerminalEventService.terminalHoldings(ledger, security, openingDate,
                securitySplits.findByIdSecuritycurrencyOrderBySplitDateAsc(security.getId())).isEmpty())
        .findFirst().ifPresent(security -> {
          throw new DataViolationException("id.algo.top", AlgoTopReadinessService.BOND_COUPON_MISSING,
              new Object[] { security.getName(), "" });
        });
  }

  /** @return the strategy instruments a replay opening on the given day may still trade */
  private Set<Integer> strategyMembers(Tenant tenant, AlgoTop algoTop, LocalDate openingDate) {
    Integer owner = tenant.getIdParentTenant();
    Set<Integer> members = new HashSet<>();
    algoBuckets.findByIdTenantAndIdAlgoAssetclassParent(owner, algoTop.getId())
        .forEach(bucket -> algoMembers.findByIdAlgoSecurityParentAndIdTenant(bucket.getId(), owner).forEach(member -> {
          if (AlgoSecurityEligibility.isEligibleInstrument(member.getSecurity(), openingDate.plusDays(1))) {
            members.add(member.getSecurity().getId());
          }
        }));
    return members;
  }

  /**
   * The instruments a replay captures inputs for: everything the opening ledger touched, every instrument of the
   * hierarchy and every instrument a security standing order of the environment trades. Only a captured instrument has
   * its life dates, splits and income frozen with the run.
   */
  private Map<Integer, Security> replaySecurities(Tenant tenant, AlgoTop algoTop,
      List<StandingOrderSecurity> securityOrders) {
    Map<Integer, Security> securities = new TreeMap<>();
    source.transactions(tenant.getId(), tenant.getSimulationStartDate().plusDays(1)).forEach(transaction -> {
      if (transaction.getSecurity() != null) {
        securities.put(transaction.getSecurity().getId(), transaction.getSecurity());
      }
    });
    Integer owner = tenant.getIdParentTenant();
    algoBuckets.findByIdTenantAndIdAlgoAssetclassParent(owner, algoTop.getId())
        .forEach(bucket -> algoMembers.findByIdAlgoSecurityParentAndIdTenant(bucket.getId(), owner).forEach(member -> {
          if (member.getSecurity() != null) {
            securities.put(member.getSecurity().getId(), member.getSecurity());
          }
        }));
    securityOrders.forEach(order -> securities.putIfAbsent(order.getSecurity().getId(), order.getSecurity()));
    return securities;
  }

  /**
   * The part of the start profile that the prepared inputs answer: the size of the environment and what it is
   * configured to do. Everything here is known before the worker starts, so a later admission check can use it.
   */
  private void captureProfile(AlgoReplayRunMeasurement measurement, AlgoSimulationResult run, Tenant tenant,
      AlgoTop algoTop, Collection<Security> securities, AlgoReplayInputs.Snapshot inputs) {
    Set<String> currencies = new HashSet<>();
    securities.forEach(security -> currencies.add(security.getCurrency()));
    currencies.add(tenant.getCurrency());
    List<String> conventions = List.of(run.getConventions().split(" "));
    measurement.instruments = inputs.instruments().size();
    measurement.currencies = currencies.size();
    measurement.securityAccounts = source.securityaccounts(run.getIdTenant()).size();
    measurement.cashAccounts = source.cashaccounts(run.getIdTenant()).size();
    measurement.algoClasses = algoBuckets
        .findByIdTenantAndIdAlgoAssetclassParent(algoTop.getIdTenant(), algoTop.getId()).size();
    measurement.rebalancingPerYear = rebalancing.checkpointsPerYear(algoTop);
    measurement.cashStandingOrders = inputs.cashStandingOrders() == null ? 0 : inputs.cashStandingOrders().size();
    measurement.securityStandingOrders = inputs.securityStandingOrders() == null ? 0
        : inputs.securityStandingOrders().size();
    measurement.applyTaxModels = run.isApplyTaxModels();
    measurement.generateBondCoupons = run.isGenerateBondCoupons();
    measurement.custodyModelled = conventions.contains("REPLAY_CUSTODY_MODELLED");
    measurement.feeModelActive = conventions.contains(AlgoHistoricalReplayService.FEE_MODEL_TRANSACTION_COST);
  }

  /**
   * The strategy implementation types configured anywhere in a hierarchy - on the AlgoTop, its asset classes and their
   * securities - as the run log stores them.
   *
   * @return the distinct type values ascending and comma separated, or null when the hierarchy has no strategy
   */
  private String strategyImpls(AlgoTop algoTop) {
    Integer owner = algoTop.getIdTenant();
    List<Integer> nodes = new ArrayList<>();
    nodes.add(algoTop.getId());
    algoBuckets.findByIdTenantAndIdAlgoAssetclassParent(owner, algoTop.getId()).forEach(bucket -> {
      nodes.add(bucket.getId());
      algoMembers.findByIdAlgoSecurityParentAndIdTenant(bucket.getId(), owner).forEach(m -> nodes.add(m.getId()));
    });
    TreeSet<Integer> impls = new TreeSet<>();
    nodes.forEach(node -> algoStrategies.findByIdAlgoAssetclassSecurityAndIdTenant(node, owner)
        .forEach(strategy -> impls.add(strategy.getAlgoStrategyImplementations().getValue().intValue())));
    return impls.isEmpty() ? null : impls.stream().map(String::valueOf).collect(Collectors.joining(","));
  }

  /**
   * Freezes the hierarchy in the shape the hierarchy view serves, serialized by the same mapper as a REST response, so
   * the run's settings tab can build the identical tree from it. The strategies stay editable while the result exists,
   * so without this copy a later edit would silently redefine what a recorded run was calculated from. It carries
   * names, weights, class overrides and every strategy with its parameters on every level.
   */
  private String snapshotHierarchy(AlgoTop algoTop) {
    AlgoHierarchyDto hierarchy = hierarchyView.getHierarchy(algoTop.getIdTenant(), algoTop.getId());
    Map<String, Object> frozen = new LinkedHashMap<>();
    frozen.put("algoTop", hierarchy.algoTop());
    frozen.put("algoAssetclassList", hierarchy.algoAssetclassList());
    return jsonMapper.writeValueAsString(frozen);
  }
}
