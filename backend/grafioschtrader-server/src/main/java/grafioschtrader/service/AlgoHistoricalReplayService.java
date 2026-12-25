package grafioschtrader.service;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.data.domain.Page;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.BaseConstants;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.security.UserAuthentication;
import grafioschtrader.algo.SimulationRunRequestDTO;
import grafioschtrader.config.AlgoReplayConfig;
import grafioschtrader.entities.AlgoEventLog;
import grafioschtrader.entities.AlgoSimulationResult;
import grafioschtrader.entities.AlgoTop;
import grafioschtrader.entities.Tenant;
import grafioschtrader.repository.AlgoSimulationResultJpaRepository;
import grafioschtrader.repository.AlgoTopJpaRepository;
import grafioschtrader.repository.AlgoTradingRepository;
import grafioschtrader.repository.SimulationLedgerCache;
import grafioschtrader.repository.SimulationSourceRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.service.AlgoReplayTiming.Step;
import grafioschtrader.types.AlgoEventType;
import grafioschtrader.types.AlgoSimulationRunStatus;

/**
 * Replays a simulation environment through history: the mean reversion modules decide at every closing day after the
 * opening date, the rebalancing decides at its configured interval, and the orders they produce are booked as ordinary
 * portfolio transactions.
 *
 * <p>
 * How the environment opened decides how it starts trading. One that holds nothing - manual cash, or a liquidated copy
 * of the portfolio - first performs an initial purchase, sized by the rebalancing rules but recorded as a purchase of
 * its own, and the checkpoint interval starts counting at the day that purchase completed. One that opens holding
 * positions has no purchase phase: its first checkpoint is due immediately and brings the existing holdings to their
 * targets.
 * </p>
 *
 * <p>
 * Two properties are what make the result mean anything. The run reads its observations exclusively through
 * {@link AlgoReplayMarketData}, which cannot return a quote later than the day being decided, so no decision can see
 * its own future. And it restores the recorded opening state before it starts, so a second run of the same
 * configuration produces the same fills instead of trading on top of the previous run's positions.
 * </p>
 *
 * <p>
 * This service owns the public run lifecycle and the timeline orchestration. Preparation and opening-state reset live
 * in {@link AlgoReplayPreparationService}, daily trading executors in {@link AlgoReplayRebalancingExecutor},
 * {@link AlgoReplayMeanReversionExecutor}, {@link AlgoExposureSignalService} and
 * {@link AlgoReplayTerminalEventService}, and result persistence and queries in {@link AlgoReplayResultService}.
 * </p>
 */
@Service
public class AlgoHistoricalReplayService {

  private static final Logger log = LoggerFactory.getLogger(AlgoHistoricalReplayService.class);

  /**
   * Entries an audit trail window holds on each side of its anchor day. Twice this is what one response carries at
   * most; a run may write up to the MAX_ALGO_EVENT_LOG limit, which is far more.
   */
  public static final int EVENT_WINDOW_HALF = 5000;

  /** The assumptions that hold for every run, whatever the environment it replays is configured with. */
  public static final String CONVENTIONS = "NEXT_CLOSE_FILL NO_SLIPPAGE"
      + " TRADE_PL_IN_INSTRUMENT_CURRENCY SHARPE_RF_ZERO ANNUALIZE_365 SHARPE_ANNUALIZE_252"
      + " INITIAL_PURCHASE_THEN_CHECKPOINT_REBALANCE FUND_BY_INTERNAL_TRANSFER"
      + " REPLAY_GROSS_DIVIDENDS REPLAY_DIVIDENDS_AFTER_OPENING REPLAY_TRADE_PL_EXCLUDES_DIVIDENDS"
      + " REPLAY_DIVIDEND_DATA_COVERAGE REPLAY_BOND_REDEEM_AT_PAR REPLAY_EXTERNAL_CASH_FLOWS"
      + " REPLAY_TRADED_PRICES REPLAY_SECURITY_ACTIONS_BOOKED";

  /** Stated by a run no security account of which resolves a fee model; that run trades for nothing. */
  public static final String NO_TRANSACTION_COST = "NO_TRANSACTION_COST";

  /** Stated by a run that charges what the fee model of the settling security account charges. */
  public static final String FEE_MODEL_TRANSACTION_COST = "FEE_MODEL_TRANSACTION_COST";

  /**
   * What the result view lists as the assumptions the figures were produced under. Whether trades cost anything is the
   * one assumption that differs between two environments, so it is stated per run instead of being part of the
   * constant.
   *
   * @param feeModelActive whether any security account of the environment resolves a fee model
   * @return the conventions of that run, as space separated NLS keys
   */
  public static String conventions(boolean feeModelActive) {
    return CONVENTIONS + " " + (feeModelActive ? FEE_MODEL_TRANSACTION_COST : NO_TRANSACTION_COST);
  }

  /**
   * Rationale of the one row that says the hierarchy names no instrument at all. Such a run walks every day and
   * completes without a single order, which is indistinguishable from a run that was never started unless it says so:
   * the rebalancing only ever executes security level lines, so a hierarchy of empty buckets can refuse nothing and
   * would otherwise leave a trail of two markers and nothing between them.
   */
  private static final String RATIONALE_NO_INSTRUMENTS = "REPLAY_NO_INSTRUMENTS";

  private final AlgoSimulationResultJpaRepository results;
  private final AlgoTopJpaRepository algoTops;
  private final AlgoTradingRepository data;
  private final SimulationSourceRepository source;
  private final TransactionJpaRepository transactionJpaRepository;
  private final AlgoHistoricalValuationService valuation;
  private final AlgoReplayCalendar calendar;
  private final AlgoReplayRunRegistry registry;
  private final AlgoReplayPreparationService preparation;
  private final AlgoReplayResultService resultService;
  private final AlgoReplayRebalancingExecutor rebalancingExecutor;
  private final AlgoReplayMeanReversionExecutor meanReversionExecutor;
  private final AlgoReplayTerminalEventService terminalEvents;
  private final AlgoReplaySecurityActionService securityActions;
  private final AlgoExposureSignalService exposureSignals;
  private final AlgoReplayLiquidation liquidation;
  private final AlgoReplayCustodyService custodyService;
  private final AlgoReplayStandingOrderService replayStandingOrders;
  private final AlgoReplayOverdraftInterest overdraftInterest;
  private final AlgoSimulationRunLogService runLog;
  private final TransactionTemplate transactionTemplate;
  private final TaskExecutor executor;

  public AlgoHistoricalReplayService(AlgoSimulationResultJpaRepository results, AlgoTopJpaRepository algoTops,
      AlgoTradingRepository data, SimulationSourceRepository source, TransactionJpaRepository transactionJpaRepository,
      AlgoHistoricalValuationService valuation, AlgoReplayCalendar calendar, AlgoReplayRunRegistry registry,
      AlgoReplayPreparationService preparation, AlgoReplayResultService resultService,
      AlgoReplayRebalancingExecutor rebalancingExecutor, AlgoReplayMeanReversionExecutor meanReversionExecutor,
      AlgoReplayTerminalEventService terminalEvents, AlgoReplaySecurityActionService securityActions,
      AlgoExposureSignalService exposureSignals,
      AlgoReplayLiquidation liquidation, AlgoReplayCustodyService custodyService,
      AlgoReplayStandingOrderService replayStandingOrders, AlgoReplayOverdraftInterest overdraftInterest,
      AlgoSimulationRunLogService runLog, TransactionTemplate transactionTemplate,
      @Qualifier(AlgoReplayConfig.EXECUTOR) TaskExecutor executor) {
    this.results = results;
    this.algoTops = algoTops;
    this.data = data;
    this.source = source;
    this.transactionJpaRepository = transactionJpaRepository;
    this.valuation = valuation;
    this.calendar = calendar;
    this.registry = registry;
    this.preparation = preparation;
    this.resultService = resultService;
    this.rebalancingExecutor = rebalancingExecutor;
    this.meanReversionExecutor = meanReversionExecutor;
    this.terminalEvents = terminalEvents;
    this.securityActions = securityActions;
    this.exposureSignals = exposureSignals;
    this.liquidation = liquidation;
    this.custodyService = custodyService;
    this.replayStandingOrders = replayStandingOrders;
    this.overdraftInterest = overdraftInterest;
    this.runLog = runLog;
    this.transactionTemplate = transactionTemplate;
    this.executor = executor;
  }

  // -----------------------------------------------------------------------------------------------------------------
  // Run contract
  // -----------------------------------------------------------------------------------------------------------------

  /**
   * Accepts a replay and hands it to a worker. The run row is committed before the worker starts, so a client that
   * polls immediately already sees a running job rather than nothing.
   *
   * @param idSimTenant the simulation environment to replay
   * @param endDate     last day to evaluate
   * @return the recorded run, in state {@link AlgoSimulationRunStatus#RUNNING}
   */
  public AlgoSimulationResult submit(Integer idSimTenant, LocalDate endDate) {
    var request = new SimulationRunRequestDTO();
    request.setEndDate(endDate);
    return submit(idSimTenant, request);
  }

  public AlgoSimulationResult submit(Integer idSimTenant, SimulationRunRequestDTO request) {
    User user = currentUser();
    // The environment is claimed before the run is recorded. Recording it first would publish a run that is not yet
    // reserved, and a reader arriving in that window cannot tell it from a run whose worker has died - it would
    // reconcile a replay that is about to start into INTERRUPTED, which the worker then silently overwrites.
    if (!registry.reserve(idSimTenant)) {
      throw invalid("gt.simulation.run.already.running");
    }
    var measurement = new AlgoReplayRunMeasurement();
    AlgoSimulationResult run;
    long prepareStart = System.nanoTime();
    try {
      run = transactionTemplate.execute(_ -> preparation.prepare(idSimTenant, request, user, measurement));
    } catch (RuntimeException e) {
      measurement.prepareNanos = System.nanoTime() - prepareStart;
      registry.release(idSimTenant);
      // Only a refusal by the day limit is demand the run log has to show; any other refusal is an invalid request.
      if (measurement.rejectedByLimit) {
        runLog.record(measurement, AlgoSimulationRunLogService.OUTCOME_REJECTED_LIMIT);
      }
      throw e;
    }
    measurement.prepareNanos = System.nanoTime() - prepareStart;
    try {
      executor.execute(() -> execute(idSimTenant, run.getIdSimulationResult(), user, measurement));
    } catch (RuntimeException e) {
      // The row has to leave RUNNING before the reservation drops: a reader in between would see a running replay
      // with no worker and reconcile it, competing with the failure that is being recorded here.
      transactionTemplate
          .executeWithoutResult(_ -> resultService.fail(run.getIdSimulationResult(), "gt.simulation.run.busy"));
      registry.release(idSimTenant);
      runLog.record(measurement, AlgoSimulationRunLogService.OUTCOME_REJECTED_BUSY);
      throw invalid("gt.simulation.run.busy");
    }
    return run;
  }

  /**
   * @param idSimTenant the simulation environment
   * @return its run, or empty when it has never been replayed
   */
  public Optional<AlgoSimulationResult> status(Integer idSimTenant) {
    preparation.requireOwnedSimulation(idSimTenant, currentUser());
    return resultService.status(idSimTenant);
  }

  /**
   * @param idSimTenant the simulation environment
   * @return what its latest run was based on, or empty when it has never been replayed
   */
  public Optional<SimulationRunSettingsDto> settings(Integer idSimTenant) {
    preparation.requireOwnedSimulation(idSimTenant, currentUser());
    return resultService.settings(idSimTenant);
  }

  /**
   * @param idSimTenant the simulation environment
   * @return the equity curve of its latest run, empty when it has never been replayed or the run did not complete
   */
  public List<SimulationRunEquityPoint> equitySeries(Integer idSimTenant) {
    preparation.requireOwnedSimulation(idSimTenant, currentUser());
    return resultService.equitySeries(idSimTenant);
  }

  /**
   * @param idSimTenant the simulation environment
   * @param page        zero based page index
   * @param size        page size
   * @return one page of the audit trail, newest day first
   */
  public Page<AlgoEventLog> events(Integer idSimTenant, int page, int size) {
    preparation.requireOwnedSimulation(idSimTenant, currentUser());
    return resultService.events(idSimTenant, page, size);
  }

  /**
   * A window of the audit trail around one day, for a reader who wants to look at a particular period of a run whose
   * trail is too long to be sent whole. Each side is filled independently, so near the start or the end of the run the
   * window is simply shorter rather than shifted.
   *
   * <p>
   * A trail that fits into one window is always returned whole, whatever the anchor. Only then does a window hold fewer
   * entries than the run wrote exactly when the trail is too long for one, so the reader can rely on that to decide
   * whether a choice of the period is needed at all - otherwise a window centred on the middle of a short trail would
   * take away the means of moving it again.
   *
   * @param idSimTenant the simulation environment
   * @param anchorDate  the day the window is centred on; null takes the end date of the run, which yields its newest
   *                    entries
   * @return the whole trail when it holds at most twice {@link #EVENT_WINDOW_HALF} entries, otherwise up to
   *         {@link #EVENT_WINDOW_HALF} entries before the anchor day and as many from it on; newest day first
   */
  public SimulationRunEventWindow eventWindow(Integer idSimTenant, LocalDate anchorDate) {
    preparation.requireOwnedSimulation(idSimTenant, currentUser());
    return resultService.eventWindow(idSimTenant, anchorDate);
  }

  /**
   * Asks a running replay to stop after the day it is evaluating. The fills booked so far stay in the environment and
   * the run is labelled cancelled, without metrics.
   *
   * @param idSimTenant the simulation environment
   */
  public void cancel(Integer idSimTenant) {
    preparation.requireOwnedSimulation(idSimTenant, currentUser());
    AlgoSimulationResult run = results.findByIdTenant(idSimTenant).orElseThrow(() -> invalid("gt.simulation.run.none"));
    if (!registry.cancel(run.getIdTenant())) {
      throw invalid("gt.simulation.run.none");
    }
  }

  // -----------------------------------------------------------------------------------------------------------------
  // Package-visible synchronous hooks for tests
  // -----------------------------------------------------------------------------------------------------------------

  /**
   * Validates the request and records the run. Package visible so that a test can create and execute a run
   * synchronously; an asynchronous submit cannot be asserted on from inside a rolled back test transaction.
   */
  AlgoSimulationResult prepare(Integer idSimTenant, LocalDate endDate, User user) {
    var request = new SimulationRunRequestDTO();
    request.setEndDate(endDate);
    return prepare(idSimTenant, request, user);
  }

  AlgoSimulationResult prepare(Integer idSimTenant, SimulationRunRequestDTO request, User user) {
    return prepare(idSimTenant, request, user, new AlgoReplayRunMeasurement());
  }

  AlgoSimulationResult prepare(Integer idSimTenant, SimulationRunRequestDTO request, User user,
      AlgoReplayRunMeasurement measurement) {
    return preparation.prepare(idSimTenant, request, user, measurement);
  }

  /**
   * Executes one replay on a worker thread. Package visible so that a test can run it synchronously, which is the only
   * way to assert on the fills a run produced.
   */
  void execute(Integer idSimTenant, Integer idRun, User user) {
    execute(idSimTenant, idRun, user, null);
  }

  /**
   * Executes one replay and writes its row of the simulation run log once its final status is committed.
   *
   * @param measurement what the request collected so far, or null for a run prepared without one, in which case the
   *                    profile starts from the recorded run
   */
  void execute(Integer idSimTenant, Integer idRun, User user, AlgoReplayRunMeasurement measurement) {
    AlgoReplayRunMeasurement m = measurement == null ? resultService.measurementOf(idRun) : measurement;
    m.workerStartNanos = System.nanoTime();
    m.timing.begin(Step.INIT);
    SecurityContextHolder.getContext().setAuthentication(new UserAuthentication(user));
    registry.beginWorker(idSimTenant, m);
    try {
      String outcome;
      // Every replay day reads the environment's ledger several times; the cache serves them from memory and fetches
      // only the fills booked since the previous read.
      try (SimulationLedgerCache.Scope _ = SimulationLedgerCache.open(idSimTenant)) {
        outcome = replay(idRun, user, m) == AlgoSimulationRunStatus.COMPLETED
            ? AlgoSimulationRunLogService.OUTCOME_COMPLETED
            : AlgoSimulationRunLogService.OUTCOME_CANCELLED;
      } catch (Exception e) {
        m.timing.markFailed();
        log.error("Historical replay {} failed", idRun, e);
        transactionTemplate
            .executeWithoutResult(_ -> resultService.fail(idRun, AlgoReplayResultService.failureMessage(e)));
        outcome = AlgoSimulationRunLogService.OUTCOME_RUN_FAILED;
      }
      m.stopWorker();
      countBookedTransactions(m, idSimTenant);
      runLog.record(m, outcome);
    } finally {
      registry.endWorker(m);
      SecurityContextHolder.clearContext();
      // Last, and only now: the final state of the run is committed by replay() or by the failure above, so the
      // environment becomes available again exactly when no worker can write to it any more.
      registry.release(idSimTenant);
    }
  }

  // -----------------------------------------------------------------------------------------------------------------
  // Timeline orchestration
  // -----------------------------------------------------------------------------------------------------------------

  /**
   * @return {@link AlgoSimulationRunStatus#COMPLETED} or {@link AlgoSimulationRunStatus#CANCELLED}; a failure is thrown
   */
  private AlgoSimulationRunStatus replay(Integer idRun, User user, AlgoReplayRunMeasurement measurement) {
    AlgoSimulationResult run = results.findById(idRun).orElseThrow();
    Integer idTenant = run.getIdTenant();
    Tenant tenant = transactionTemplate.execute(_ -> preparation.restoreOpeningState(idTenant));
    measurement.openingTransactions = transactionJpaRepository.countByIdTenant(idTenant);
    AlgoTop algoTop = algoTops.findById(run.getIdAlgoTop()).orElseThrow();
    List<LocalDate> runDates = calendar.runDates(run.getOpeningDate(), run.getEndDate());
    AlgoReplayMarketData market = new AlgoReplayMarketData(data, run.getOpeningDate(), run.getEndDate());
    // The opening valuation answers which of the two openings this is, so it is taken before the state exists.
    AlgoHistoricalValuationService.Snapshot opening = valuation.value(idTenant, run.getOpeningDate(), market);
    measurement.openingWithPositions = !opening.positions().isEmpty();
    AlgoReplayState state = preparation.openState(run, tenant, algoTop, market, opening.positions().isEmpty(), user);
    state.measurement = measurement;
    measurement.stateOpened = true;
    wireSubsystems(state, idTenant, tenant, algoTop, market, measurement);
    TimelineSchedules schedules = buildSchedules(state, run, runDates);
    try {
      return runTimeline(state, run, tenant, market, runDates, schedules, measurement);
    } catch (RuntimeException failure) {
      measurement.tradingDaysDone = state.done;
      measurement.securitiesEnd = state.securities.size();
      LocalDate lastDate = state.lastValuationDate();
      try {
        transactionTemplate.executeWithoutResult(_ -> resultService.progress(state, lastDate));
      } catch (RuntimeException diagnosticFailure) {
        failure.addSuppressed(diagnosticFailure);
      }
      throw failure;
    }
  }

  private void wireSubsystems(AlgoReplayState state, Integer idTenant, Tenant tenant, AlgoTop algoTop,
      AlgoReplayMarketData market, AlgoReplayRunMeasurement measurement) {
    measurement.meanReversionScopes = meanReversionExecutor.countActiveScopes(tenant.getIdParentTenant(),
        algoTop.getId(), market);
    state.meanReversionConfigured = measurement.meanReversionScopes > 0;
    exposureSignals.initialize(state);
    exposureSignals.profile(state, measurement);
    state.custody = custodyService.open(state, source.securityaccounts(idTenant), source.cashaccounts(idTenant));
    state.costs.setCustody(state.custody);
    state.costs.setTotals(new AlgoReplayCosts.Totals() {
      @Override
      public Double portfolio(Integer idSecurityaccount) {
        return state.portfolioTotal(idSecurityaccount);
      }

      @Override
      public Double tenant() {
        return state.tenantTotal();
      }
    });
    market.setCustodyLiabilities(state.custody::liabilities);
    state.overdraftInterest = overdraftInterest.open(state, source.cashaccounts(idTenant));
  }

  private TimelineSchedules buildSchedules(AlgoReplayState state, AlgoSimulationResult run, List<LocalDate> runDates) {
    AlgoReplayMarketData market = state.market;
    Map<LocalDate, List<AlgoReplayInputs.CashStandingOrder>> cashOrderSchedule = replayStandingOrders
        .schedule(state.inputs, run.getOpeningDate(), run.getEndDate());
    Map<LocalDate, List<AlgoReplayStandingOrderService.ScheduledSecurityOrder>> securityOrderSchedule = replayStandingOrders
        .scheduleSecurities(state.inputs, run.getOpeningDate(), run.getEndDate(),
            (order, date) -> state.securities.containsKey(order.idSecurity())
                && calendar.isSessionDate(market.current(state.securities.get(order.idSecurity()), date), date),
            (order, date) -> calendar.isTradableOn(state,
                market.current(state.securities.get(order.idSecurity()), date), date));
    Set<LocalDate> evaluationDates = Set.copyOf(runDates);
    TreeSet<LocalDate> timeline = new TreeSet<>(runDates);
    timeline.addAll(cashOrderSchedule.keySet());
    timeline.addAll(securityOrderSchedule.keySet());
    timeline.addAll(state.custody.dates());
    timeline.addAll(state.overdraftInterest.dates());
    state.openActions.stream().filter(AlgoReplayInputs.ReplayAction::carriedOut)
        .forEach(action -> timeline.add(action.date()));
    return new TimelineSchedules(timeline, cashOrderSchedule, securityOrderSchedule, Map.of(), null, evaluationDates);
  }

  private AlgoSimulationRunStatus runTimeline(AlgoReplayState state, AlgoSimulationResult run, Tenant tenant,
      AlgoReplayMarketData market, List<LocalDate> runDates, TimelineSchedules baseSchedules,
      AlgoReplayRunMeasurement measurement) {
    AlgoHistoricalValuationService.Snapshot opening = valuation.value(run.getIdTenant(), run.getOpeningDate(), market);
    state.writeMarker(AlgoEventType.RUN_START, run.getOpeningDate(), run.getOpeningDate() + " .. " + run.getEndDate());
    securityActions.checkOpening(state);
    var liquidations = liquidation.schedule(state);
    TreeSet<LocalDate> timeline = new TreeSet<>(baseSchedules.timeline());
    timeline.addAll(liquidations.keySet());
    LocalDate liquidationComplete = liquidations.isEmpty() ? null : liquidations.lastKey();
    TimelineSchedules schedules = new TimelineSchedules(timeline, baseSchedules.cashOrders(),
        baseSchedules.securityOrders(), liquidations, liquidationComplete, baseSchedules.evaluationDates());
    if (state.inputs.allocation() != null
        && !state.inputs.allocation().originalMembers().equals(state.inputs.allocation().members())) {
      state.write(AlgoEventType.ALLOCATION_PLAN, run.getOpeningDate(), null, null, null, null, null,
          tenant.getCurrency(), "REPLAY_ALLOCATION_REDISTRIBUTED");
    }
    if (state.securities.isEmpty()) {
      state.write(AlgoEventType.UNAVAILABLE, run.getOpeningDate(), null, null, null, null, null, null,
          RATIONALE_NO_INSTRUMENTS);
    }
    state.observeEquity(run.getOpeningDate(), () -> opening);
    state.decisionEquity.put(run.getOpeningDate(), opening);
    AlgoReplayTiming timing = measurement.timing;
    timing.end();
    for (LocalDate date : schedules.timeline()) {
      if (registry.isCancelled(run.getIdTenant())) {
        resultService.finish(state, AlgoSimulationRunStatus.CANCELLED, "gt.simulation.run.cancelled");
        return AlgoSimulationRunStatus.CANCELLED;
      }
      measurement.timelineDates++;
      processTimelineDate(state, date, schedules);
      // The end date is closed only after its terminal events below, which still book on it.
      if (!date.equals(run.getEndDate())) {
        timing.measure(Step.INCOME, () -> state.overdraftInterest.close(date));
      }
    }
    timing.measure(Step.INCOME, () -> {
      securityActions.process(state, run.getEndDate());
      state.dividends.processThrough(run.getEndDate());
      LocalDate lastRunDate = runDates.isEmpty() ? null : runDates.getLast();
      if (lastRunDate == null || run.getEndDate().isAfter(lastRunDate)) {
        terminalEvents.processTerminalEvents(state, run.getEndDate());
      }
      state.overdraftInterest.close(run.getEndDate());
    });
    resultService.finish(state, AlgoSimulationRunStatus.COMPLETED, null);
    return AlgoSimulationRunStatus.COMPLETED;
  }

  /** What a run has scheduled for its timeline days besides the trading days themselves. */
  private record TimelineSchedules(TreeSet<LocalDate> timeline,
      Map<LocalDate, List<AlgoReplayInputs.CashStandingOrder>> cashOrders,
      Map<LocalDate, List<AlgoReplayStandingOrderService.ScheduledSecurityOrder>> securityOrders,
      Map<LocalDate, List<AlgoReplayLiquidation.Close>> liquidations, LocalDate liquidationComplete,
      Set<LocalDate> evaluationDates) {
  }

  /**
   * Everything one day of the timeline books, in order: security actions, standing orders, custody fees due before the
   * orders, the liquidation phase or the ordinary replay of a trading day, and the custody fees due after it. A day
   * that is no trading day only processes income and custody.
   */
  private void processTimelineDate(AlgoReplayState state, LocalDate date, TimelineSchedules schedules) {
    AlgoReplayTiming timing = state.measurement.timing;
    timing.measure(Step.INCOME, () -> {
      securityActions.process(state, date);
      replayStandingOrders.execute(state, date, schedules.cashOrders().getOrDefault(date, List.of()));
      replayStandingOrders.executeSecurities(state, date, schedules.securityOrders().getOrDefault(date, List.of()));
      state.custody.process(date, true);
    });
    LocalDate liquidationComplete = schedules.liquidationComplete();
    boolean evaluated = schedules.evaluationDates().contains(date);
    if (liquidationComplete != null && !date.isAfter(liquidationComplete)) {
      timing.measure(Step.INCOME, () -> {
        state.dividends.processThrough(date);
        if (evaluated) {
          terminalEvents.processTerminalEvents(state, date);
        }
      });
      state.observeEquity(date,
          () -> timing.measure(Step.VALUATION, () -> valuation.value(state.idTenant(), date, state.market)));
      liquidation.execute(state, date, schedules.liquidations().getOrDefault(date, List.of()));
      if (date.equals(liquidationComplete)) {
        var afterLiquidation = timing.measure(Step.VALUATION,
            () -> valuation.value(state.idTenant(), date, state.market));
        afterLiquidation.requireAvailable();
        state.decisionEquity.put(date, afterLiquidation);
        state.initialPurchaseRequired = afterLiquidation.positions().isEmpty();
      }
      if (date.isBefore(liquidationComplete)) {
        timing.measure(Step.INCOME, () -> state.custody.process(date, false));
        if (evaluated) {
          state.done++;
          resultService.reportProgress(state, date);
        }
        return;
      }
    }
    if (!evaluated) {
      // Income moves its own booking to a trading day, a redemption or terminal close does not and would be refused
      // as transaction.time.notrading. The terminal schedule keeps such an expiry pending for the next trading day.
      timing.measure(Step.INCOME, () -> {
        state.dividends.processThrough(date);
        state.custody.process(date, false);
      });
      // Keep the existing trading-day sampling convention of the performance metrics.
      return;
    }
    replayDay(state, date);
    timing.measure(Step.INCOME, () -> state.custody.process(date, false));
    state.done++;
    resultService.reportProgress(state, date);
  }

  /**
   * One day of the replay, as a sequence of independent units of work rather than as one transaction.
   *
   * <p>
   * Every step the day is made of already carries {@code @Transactional} - the valuation and the rebalancing plan read
   * only, the write path of the portfolio and the fill adapter write - so each opens the transaction it needs and ends
   * it, exactly as it does for one request of a user. Holding one enclosing transaction around the whole day would turn
   * ordinary refused orders into {@code UnexpectedRollbackException} and cause lock-wait timeouts against the strategy
   * fill adapter.
   * </p>
   *
   * <p>
   * The strategies pause while a security delivered by a spin-off or merger has no close yet. The day is valued all
   * the same.
   * </p>
   */
  private void replayDay(AlgoReplayState state, LocalDate date) {
    AlgoReplayTiming timing = state.measurement.timing;
    timing.measure(Step.INCOME, () -> {
      state.dividends.processThrough(date);
      terminalEvents.processTerminalEvents(state, date);
    });
    state.observeEquity(date,
        () -> timing.measure(Step.VALUATION, () -> valuation.value(state.idTenant(), date, state.market)));
    if (state.decisionsPaused(date)) {
      return;
    }
    timing.measure(Step.EXPOSURE, () -> exposureSignals.applyExposureSignals(state, date));
    timing.measure(Step.REBALANCING, () -> rebalancingExecutor.executeDay(state, date));
    timing.measure(Step.MEAN_REVERSION, () -> meanReversionExecutor.applyProposals(state, date));
    securityActions.reportUnconvertedReads(state, date);
  }

  /**
   * Transactions the run added to the ledger of the environment: the count now minus the opening ledger. A funding
   * transfer counts twice, as it books two transactions. A failure only leaves the figure out of the run log.
   */
  private void countBookedTransactions(AlgoReplayRunMeasurement m, Integer idSimTenant) {
    if (!m.stateOpened || m.openingTransactions == null) {
      return;
    }
    try {
      m.transactionsBooked = transactionJpaRepository.countByIdTenant(idSimTenant) - m.openingTransactions;
    } catch (RuntimeException e) {
      log.warn("Cannot count the transactions of replay environment {}", idSimTenant, e);
    }
  }

  private User currentUser() {
    var authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication == null || !(authentication.getDetails() instanceof User user)) {
      throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
    }
    return user;
  }

  private static DataViolationException invalid(String messageKey) {
    return new DataViolationException("id.tenant", messageKey, null);
  }
}
