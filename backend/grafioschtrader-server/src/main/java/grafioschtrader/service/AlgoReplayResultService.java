package grafioschtrader.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.dto.TaxIncomeSummaryDto;
import grafioschtrader.entities.AlgoEventLog;
import grafioschtrader.entities.AlgoSimulationResult;
import grafioschtrader.exceptions.TransactionLimitExceededException;
import grafioschtrader.repository.AlgoEventLogJpaRepository;
import grafioschtrader.repository.AlgoSimulationResultJpaRepository;
import grafioschtrader.service.AlgoReplayTiming.Step;
import grafioschtrader.types.AlgoEventType;
import grafioschtrader.types.AlgoSimulationRunStatus;
import tools.jackson.databind.json.JsonMapper;

/**
 * Persists and queries historical replay results: throttled progress updates, final valuation and metric calculation,
 * failure recording, worker reconciliation and read views for status, settings, equity curve and audit trail windows.
 */
@Service
public class AlgoReplayResultService {

  private static final Logger log = LoggerFactory.getLogger(AlgoReplayResultService.class);

  /** Shortest wall-clock distance between two progress writes of a running replay. */
  private static final long PROGRESS_INTERVAL_NANOS = 1_000_000_000L;

  /**
   * Rationale of the one row that records a day the run could not value completely. It is a key of its own rather than
   * the message of the valuation, because the trail translates a rationale on the client and a server side message
   * carries arguments the client cannot fill; the names go into the details instead.
   */
  private static final String RATIONALE_DAY_NOT_PRICED = "REPLAY_DAY_NOT_PRICED";

  private final AlgoSimulationResultJpaRepository results;
  private final AlgoEventLogJpaRepository events;
  private final AlgoHistoricalValuationService valuation;
  private final AlgoExposureSignalService exposureSignals;
  private final AlgoReplayRunRegistry registry;
  private final TransactionTemplate transactionTemplate;
  private final JsonMapper jsonMapper;

  public AlgoReplayResultService(AlgoSimulationResultJpaRepository results, AlgoEventLogJpaRepository events,
      AlgoHistoricalValuationService valuation, AlgoExposureSignalService exposureSignals,
      AlgoReplayRunRegistry registry, TransactionTemplate transactionTemplate, JsonMapper jsonMapper) {
    this.results = results;
    this.events = events;
    this.valuation = valuation;
    this.exposureSignals = exposureSignals;
    this.registry = registry;
    this.transactionTemplate = transactionTemplate;
    this.jsonMapper = jsonMapper;
  }

  // -----------------------------------------------------------------------------------------------------------------
  // Queries & reconciliation
  // -----------------------------------------------------------------------------------------------------------------

  Optional<AlgoSimulationResult> status(Integer idSimTenant) {
    return results.findByIdTenant(idSimTenant).map(this::reconcile);
  }

  Optional<SimulationRunSettingsDto> settings(Integer idSimTenant) {
    return results.findByIdTenant(idSimTenant)
        .map(run -> new SimulationRunSettingsDto(
            run.getHierarchySnapshot() == null ? null : jsonMapper.readTree(run.getHierarchySnapshot()),
            run.getInputAssumptionsJson() == null ? null
                : AlgoReplayInputs.read(run.getInputAssumptionsJson()).allocation(),
            run.getStartedAt()));
  }

  List<SimulationRunEquityPoint> equitySeries(Integer idSimTenant) {
    return results.findByIdTenant(idSimTenant).map(run -> AlgoReplayInputs.readEquitySeries(run.getEquitySeriesJson()))
        .orElse(List.of());
  }

  Page<AlgoEventLog> events(Integer idSimTenant, int page, int size) {
    AlgoSimulationResult run = results.findByIdTenant(idSimTenant).orElseThrow(() -> invalid("gt.simulation.run.none"));
    return events.findByIdSimulationResultOrderByEventDateDescIdAlgoEventDesc(run.getIdSimulationResult(),
        PageRequest.of(page, size));
  }

  SimulationRunEventWindow eventWindow(Integer idSimTenant, LocalDate anchorDate) {
    AlgoSimulationResult run = results.findByIdTenant(idSimTenant).orElseThrow(() -> invalid("gt.simulation.run.none"));
    int windowHalf = AlgoHistoricalReplayService.EVENT_WINDOW_HALF;
    long total = events.countByIdSimulationResult(run.getIdSimulationResult());
    if (total <= 2L * windowHalf) {
      return new SimulationRunEventWindow(events.findByIdSimulationResultOrderByEventDateDescIdAlgoEventDesc(
          run.getIdSimulationResult(), PageRequest.of(0, 2 * windowHalf)).getContent(), total);
    }
    LocalDate anchor = anchorDate == null ? run.getEndDate() : anchorDate;
    List<AlgoEventLog> window = new ArrayList<>(
        events.findByIdSimulationResultAndEventDateGreaterThanEqualOrderByEventDateAscIdAlgoEventAsc(
            run.getIdSimulationResult(), anchor, Limit.of(windowHalf)).reversed());
    window.addAll(events.findByIdSimulationResultAndEventDateLessThanOrderByEventDateDescIdAlgoEventDesc(
        run.getIdSimulationResult(), anchor, Limit.of(windowHalf)));
    return new SimulationRunEventWindow(window, total);
  }

  /**
   * A run marked as running whose worker no longer exists describes progress that will never advance again - the server
   * was stopped, or the worker died. Nothing resumes such a run: the environment has to be replayed once more, which
   * restores its opening state first.
   *
   * <p>
   * This is checked whenever the run is looked at rather than once at startup. A startup sweep would query the table
   * before anything has asked for it, and it would not notice a worker that disappeared later, which is the same
   * situation from the reader's point of view.
   * </p>
   */
  AlgoSimulationResult reconcile(AlgoSimulationResult run) {
    if (run == null || run.getStatus() != AlgoSimulationRunStatus.RUNNING || registry.isReserved(run.getIdTenant())) {
      return run;
    }
    run.setStatus(AlgoSimulationRunStatus.INTERRUPTED);
    run.setFinishedAt(LocalDateTime.now());
    return transactionTemplate.execute(_ -> results.save(run));
  }

  /** The profile a run prepared without a measurement still has: its horizon and its options, from the run row. */
  AlgoReplayRunMeasurement measurementOf(Integer idRun) {
    AlgoReplayRunMeasurement m = new AlgoReplayRunMeasurement();
    results.findById(idRun).ifPresent(run -> {
      m.openingDate = run.getOpeningDate();
      m.endDate = run.getEndDate();
      m.tradingDaysPlanned = run.getTradingDaysTotal();
      m.applyTaxModels = run.isApplyTaxModels();
      m.generateBondCoupons = run.isGenerateBondCoupons();
    });
    return m;
  }

  // -----------------------------------------------------------------------------------------------------------------
  // Completion, progress & failure writes
  // -----------------------------------------------------------------------------------------------------------------

  void finish(AlgoReplayState state, AlgoSimulationRunStatus status, String failure) {
    state.measurement.timing.begin(Step.FINISH);
    state.measurement.tradingDaysDone = state.done;
    state.measurement.securitiesEnd = state.securities.size();
    if (status == AlgoSimulationRunStatus.COMPLETED) {
      exposureSignals.finish(state);
    }
    if (state.securityActionsIncomplete) {
      state.run.setConventions(state.run.getConventions() + " " + AlgoReplaySecurityActionService.INCOMPLETE);
    }
    var terminal = status == AlgoSimulationRunStatus.COMPLETED ? finishValuations(state) : null;
    boolean terminalPriced = terminal != null && terminal.errors().isEmpty();
    double terminalExternalFlow = terminalPriced ? state.consumeExternalCashFlow(state.run.getEndDate(), terminal.fx())
        : 0;
    transactionTemplate.executeWithoutResult(_ -> {
      AlgoSimulationResult run = results.findById(state.run.getIdSimulationResult()).orElseThrow();
      run.setConventions(state.run.getConventions());
      run.setStatus(status);
      run.setFinishedAt(LocalDateTime.now());
      run.setTradingDaysDone(state.done);
      run.setFailureMessage(failure);
      if (status == AlgoSimulationRunStatus.COMPLETED) {
        var terminalPoint = new AlgoReplayMetrics.EquityPoint(state.run.getEndDate(), terminal.equity(), terminalPriced,
            terminalExternalFlow);
        var metrics = AlgoReplayMetrics.of(state.equity, state.roundTrips.closedTrades(), terminalPoint);
        run.setEquitySeriesJson(
            AlgoReplayInputs.write(equityCurve(AlgoReplayMetrics.valuationSeries(state.equity, terminalPoint))));
        run.setPaidDividends(state.dividends.paidTotal());
        run.setFxMarkupPaid(state.fx.paid());
        run.setFxUncoveredConversions(state.fx.uncovered());
        Map<String, Double> unpaid = state.dividends.dividendReceivables(state.run.getEndDate());
        run.setDividendReceivables(unpaid.keySet().stream().allMatch(terminal.fx()::containsKey)
            ? unpaid.entrySet().stream().mapToDouble(e -> e.getValue() * terminal.fx().get(e.getKey())).sum()
            : null);
        run.setTotalReturn(metrics.totalReturn());
        run.setAnnualizedReturn(metrics.annualizedReturn());
        run.setMaxDrawdown(metrics.maxDrawdown());
        run.setMaxDrawdownDurationDays(metrics.maxDrawdownDurationDays());
        run.setSharpeRatio(metrics.sharpeRatio());
        run.setTotalTrades(metrics.totalTrades());
        run.setWinningTrades(metrics.winningTrades());
        run.setLosingTrades(metrics.losingTrades());
      }
      run.setTaxIncomeSummaryJson(
          AlgoReplayInputs.write(new TaxIncomeSummaryDto(1, state.taxes.warnings(), state.dividends.summary(
              status == AlgoSimulationRunStatus.COMPLETED ? state.run.getEndDate() : state.lastValuationDate()))));
      results.save(run);
    });
    state.measurement.timing.end();
    state.writeMarker(AlgoEventType.RUN_END,
        status == AlgoSimulationRunStatus.COMPLETED ? state.run.getEndDate() : state.lastValuationDate(),
        status.name());
  }

  /**
   * The equity curve of a completed run: its fully valued days with the capital invested up to each of them. The
   * invested capital starts at the equity of the first point and grows by the deposits and withdrawals of every later
   * point, each of which carries the flows booked since the preceding fully valued day, in tenant currency.
   *
   * @param series the valuation series the metrics were calculated from
   * @return one point per fully valued day, in order
   */
  static List<SimulationRunEquityPoint> equityCurve(List<AlgoReplayMetrics.EquityPoint> series) {
    List<SimulationRunEquityPoint> curve = new ArrayList<>();
    double investedCapital = 0;
    for (AlgoReplayMetrics.EquityPoint point : series) {
      if (!point.priced()) {
        continue;
      }
      investedCapital = curve.isEmpty() ? point.equity() : investedCapital + point.externalCashFlow();
      curve.add(new SimulationRunEquityPoint(point.date(), point.equity(), investedCapital));
    }
    return curve;
  }

  private AlgoHistoricalValuationService.Snapshot finishValuations(AlgoReplayState state) {
    // No more bookings follow. Income accrual can now safely reuse one immutable historical ledger.
    state.dividends.freezeForReporting(state.run.getEndDate());
    var dates = new TreeSet<>(state.valuationDates);
    dates.add(state.run.getEndDate());
    var snapshots = valuation.valueSeries(state.idTenant(), dates, state.market, state.securities);
    for (LocalDate date : state.valuationDates) {
      recordEquity(state, date, state.decisionEquity.getOrDefault(date, snapshots.get(date)));
    }
    return snapshots.get(state.run.getEndDate());
  }

  /**
   * At completion, keeps the closing equity of one day and says so when it is incomplete. A position or a currency
   * without a usable closing price is dropped from the valuation rather than failing it, so the equity of such a day is
   * missing whatever could not be valued. The point is kept for the record but marked as no observation, and the day is
   * named once in the trail: one row for the day and not one per instrument, because a stretch without prices would
   * otherwise consume the event budget of the tenant and truncate the rest of the trail without saying so.
   */
  private void recordEquity(AlgoReplayState state, LocalDate date, AlgoHistoricalValuationService.Snapshot snapshot) {
    boolean priced = snapshot.errors().isEmpty();
    double externalFlow = priced ? state.consumeExternalCashFlow(date, snapshot.fx()) : 0;
    state.equity.add(new AlgoReplayMetrics.EquityPoint(date, snapshot.equity(), priced, externalFlow));
    if (!priced) {
      state.write(AlgoEventType.UNAVAILABLE, date, null, null, null, null, null, null, RATIONALE_DAY_NOT_PRICED,
          String.join(", ", snapshot.errors()));
    }
  }

  /**
   * Writes the progress of a running replay at most once per {@link #PROGRESS_INTERVAL_NANOS}. Every write reloads and
   * rewrites the whole result row with its large JSON columns and values the income diagnostics, which done for every
   * replayed day cost more database time than any other single statement of the run. The final state is written by
   * {@code finish} and by the failure path regardless.
   */
  void reportProgress(AlgoReplayState state, LocalDate date) {
    long now = System.nanoTime();
    if (state.progressWrittenAt != 0 && now - state.progressWrittenAt < PROGRESS_INTERVAL_NANOS) {
      return;
    }
    state.progressWrittenAt = now;
    transactionTemplate.executeWithoutResult(_ -> progress(state, date));
  }

  void progress(AlgoReplayState state, LocalDate date) {
    results.findById(state.run.getIdSimulationResult()).ifPresent(run -> {
      run.setTradingDaysDone(state.done);
      List<TaxIncomeSummaryDto.IncomeTotals> income;
      try {
        income = state.dividends.summary(date);
      } catch (RuntimeException failure) {
        log.warn("Cannot value income diagnostics for replay {} on {}", run.getIdSimulationResult(), date, failure);
        income = List.of();
      }
      run.setTaxIncomeSummaryJson(AlgoReplayInputs.write(new TaxIncomeSummaryDto(1, state.taxes.warnings(), income)));
      results.save(run);
    });
  }

  void fail(Integer idRun, String failure) {
    results.findById(idRun).ifPresent(run -> {
      if (run.getStatus() == AlgoSimulationRunStatus.RUNNING) {
        run.setStatus(AlgoSimulationRunStatus.RUN_FAILED);
        run.setFinishedAt(LocalDateTime.now());
        run.setFailureMessage(failure);
        results.save(run);
      }
    });
  }

  static String failureMessage(Exception e) {
    String text = e instanceof TransactionLimitExceededException limit ? limit.getMessageKey()
        : e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    return text.length() <= 500 ? text : text.substring(0, 500);
  }

  private static DataViolationException invalid(String messageKey) {
    return new DataViolationException("id.tenant", messageKey, null);
  }
}
