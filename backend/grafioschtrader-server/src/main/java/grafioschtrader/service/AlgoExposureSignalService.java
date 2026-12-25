package grafioschtrader.service;

import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.algo.strategy.model.alerts.AlertConfigAdapter;
import grafioschtrader.algo.strategy.model.exposure.*;
import grafioschtrader.entities.*;
import grafioschtrader.exceptions.TransactionLimitExceededException;
import grafioschtrader.repository.*;
import grafioschtrader.types.*;

/** Run-local signal decisions and target completion, using the ordinary replay booking path. */
@Service
public class AlgoExposureSignalService {
  private static final int MAX_FOLLOW_UP_DAYS = 5;
  private final AlgoExposureScopeResolver scopes;
  private final SecurityJpaRepository securities;
  private final AlgoReplayCalendar calendar;
  private final AlgoRebalancingService rebalancing;
  private final AlgoReplayBooking booking;
  private final SimulationSourceRepository source;
  private final TransactionTemplate reads;

  public AlgoExposureSignalService(AlgoExposureScopeResolver scopes, SecurityJpaRepository securities,
      AlgoReplayCalendar calendar, AlgoRebalancingService rebalancing, AlgoReplayBooking booking,
      SimulationSourceRepository source, PlatformTransactionManager transactions) {
    this.scopes = scopes;
    this.securities = securities;
    this.calendar = calendar;
    this.rebalancing = rebalancing;
    this.booking = booking;
    this.source = source;
    this.reads = new TransactionTemplate(transactions);
  }

  /**
   * Signal range of an instrument as fractions of its weight: what share of its strategic target it holds when reduced
   * and when invested. With derived limits these are exactly 0 and 1.
   */
  record LeafLimits(double lower, double upper) {
    static final LeafLimits DERIVED = new LeafLimits(0, 1);

    double of(ExposureRegime regime) {
      return regime == ExposureRegime.INVESTED ? upper : lower;
    }
  }

  static final class SeriesState {
    final Integer strategy;
    /** The observed and the controlled securities as they are valid on the day, see {@link #follow}. */
    Security observed;
    Set<Integer> leaves;
    final ExposureSignalConfig config;
    /** Signal range per instrument, captured once while the hierarchy is locked. */
    Map<Integer, LeafLimits> limits;
    final Map<Integer, Pending> pending = new LinkedHashMap<>();
    ExposureRegime regime = ExposureRegime.UNKNOWN;
    LocalDate lastSample;
    LocalDate changedOn;
    LocalDate firstRunDate;
    boolean historyReported;
    boolean evaluable;
    boolean ambiguous;

    SeriesState(Integer strategy, Security observed, Set<Integer> leaves, ExposureSignalConfig config,
        Map<Integer, LeafLimits> limits) {
      this.strategy = strategy;
      this.observed = observed;
      this.leaves = Set.copyOf(leaves);
      this.config = config;
      this.limits = Map.copyOf(limits);
    }

    LeafLimits limits(int security) {
      return limits.getOrDefault(security, LeafLimits.DERIVED);
    }

    /** Continues the series on the securities valid on a day; regime, last sample and open targets stay. */
    void follow(AlgoReplayMarketData market, LocalDate date) {
      observed = market.current(observed, date);
      leaves = leaves.stream().map(id -> market.line().current(id, date)).collect(Collectors.toUnmodifiableSet());
      Map<Integer, LeafLimits> followed = new HashMap<>();
      limits.forEach((id, range) -> followed.put(market.line().current(id, date), range));
      limits = Map.copyOf(followed);
      List<Pending> targets = List.copyOf(pending.values());
      pending.clear();
      for (Pending target : targets) {
        target.security = market.line().current(target.security, date);
        pending.put(target.security, target);
      }
    }
  }

  static final class Pending {
    int security;
    final double target;
    final String signalId;
    final LocalDate decisionDate;
    final ExposureRegime regime;
    int attempts;
    double remaining;

    Pending(int security, double target, String signalId, LocalDate date, ExposureRegime regime) {
      this.security = security;
      this.target = target;
      this.signalId = signalId;
      this.decisionDate = date;
      this.regime = regime;
    }
  }

  /** Captures executable configurations once, while the replay's hierarchy is locked against edits. */
  void initialize(AlgoReplayState state) {
    reads.executeWithoutResult(_ -> {
      for (var scope : scopes.resolve(state.algoTop, state.market.allocation())) {
        var config = AlertConfigAdapter.read(scope.strategy(), ExposureSignalConfig.class);
        ExposureSignalConfigValidator.executable(config);
        if (state.market.allocation() != null)
          // The leaves are copies of the allocation; two of one instrument combine their weights and limits.
          scope.leaves().forEach(
              leaf -> leaf.setSecurity(state.market.current(leaf.getSecurity(), state.run.getOpeningDate())));
        Map<Integer, Security> leaves = new TreeMap<>();
        scope.leaves().forEach(leaf -> leaves.put(leaf.getSecurity().getId(), leaf.getSecurity()));
        Map<Integer, LeafLimits> limits = leafLimits(scope.leaves());
        if (config.getSignalBinding() == ExposureSignalBinding.SIGNAL_REFERENCE) {
          Security reference = securities.findByIdTenantPrivateIsNullOrIdTenantPrivateAndIdSecuritycurrency(
              config.getIdReferenceSecurity(), state.algoTop.getIdTenant());
          if (reference == null)
            throw new IllegalArgumentException("Reference security unavailable");
          if (!leaves.isEmpty())
            state.exposure.add(new SeriesState(scope.strategy().getId(), reference, leaves.keySet(), config, limits));
        } else
          leaves.forEach((id, security) -> state.exposure
              .add(new SeriesState(scope.strategy().getId(), security, Set.of(id), config, limits)));
      }
    });
    followInstrumentLine(state, state.run.getOpeningDate());
    state.exposureConfigured = !state.exposure.isEmpty();
    if (state.exposureConfigured)
      state.run.setConventions(state.run.getConventions() + " REPLAY_EXPOSURE_SIGNAL");
  }

  /**
   * Switches the series, their open targets and their dated fills to the securities valid on a day. Without an ISIN
   * change since the last call nothing changes.
   *
   * @param state the run
   * @param date  the day about to be processed
   */
  static void followInstrumentLine(AlgoReplayState state, LocalDate date) {
    state.exposure.forEach(series -> series.follow(state.market, date));
    Map<Integer, LocalDate> fills = new HashMap<>();
    state.exposureFills.forEach((id, filled) -> fills.merge(state.market.line().current(id, date), filled,
        (a, b) -> a.isAfter(b) ? a : b));
    state.exposureFills.clear();
    state.exposureFills.putAll(fills);
  }

  /**
   * Drops the open targets and the dated fills of a security a merger ended. Its shares of the successor are another
   * company, so no target continues on them.
   *
   * @param state the run
   * @param idOld the old security
   */
  static void drop(AlgoReplayState state, Integer idOld) {
    state.exposure.forEach(series -> series.pending.remove(idOld));
    state.exposureFills.remove(idOld);
  }

  /**
   * The reference securities the exposure signals of a hierarchy observe. They are frozen with a run like its own
   * instruments, although the run may never trade them.
   *
   * @param top the strategy hierarchy
   * @return the references of all signals bound to one, each once
   */
  Collection<Security> referenceSecurities(AlgoTop top) {
    Map<Integer, Security> references = new TreeMap<>();
    for (var scope : scopes.resolve(top, null)) {
      var config = AlertConfigAdapter.read(scope.strategy(), ExposureSignalConfig.class);
      if (config.getSignalBinding() == ExposureSignalBinding.SIGNAL_REFERENCE) {
        Security reference = securities.findByIdTenantPrivateIsNullOrIdTenantPrivateAndIdSecuritycurrency(
            config.getIdReferenceSecurity(), top.getIdTenant());
        if (reference != null)
          references.put(reference.getId(), reference);
      }
    }
    return references.values();
  }

  /**
   * Signal range of every controlled instrument as fractions of its weight. The leaves come from the replay allocation,
   * so weights and limits are the ones the run uses. An instrument listed twice combines its rows, as the strategic
   * target does; one weighted 0 holds nothing in either regime.
   *
   * @param leaves the leaves a signal controls
   * @return lower and upper fraction per security id
   */
  static Map<Integer, LeafLimits> leafLimits(List<AlgoSecurity> leaves) {
    Map<Integer, double[]> sums = new HashMap<>();
    for (AlgoSecurity leaf : leaves) {
      var range = AlgoAllocationRange.signalLeafRange(leaf);
      double[] sum = sums.computeIfAbsent(leaf.getSecurity().getId(), _ -> new double[3]);
      sum[0] += range.target();
      sum[1] += range.lower();
      sum[2] += range.upper();
    }
    Map<Integer, LeafLimits> result = new HashMap<>();
    sums.forEach((id, sum) -> result.put(id,
        sum[0] > 0 ? new LeafLimits(sum[1] / sum[0], sum[2] / sum[0]) : new LeafLimits(0, 0)));
    return result;
  }

  /**
   * Counts the series {@link #initialize} built per sample frequency, for the start profile of the simulation run log.
   * A reference signal steering several instruments is one series; a binding per instrument is one per instrument.
   */
  void profile(AlgoReplayState state, AlgoReplayRunMeasurement measurement) {
    int daily = 0, weekly = 0, monthly = 0;
    for (var series : state.exposure) {
      switch (series.config.getSampleFrequency()) {
      case SAMPLE_DAILY -> daily++;
      case SAMPLE_WEEK_END -> weekly++;
      case SAMPLE_MONTH_END -> monthly++;
      }
    }
    measurement.exposureSeriesDaily = daily;
    measurement.exposureSeriesWeekly = weekly;
    measurement.exposureSeriesMonthly = monthly;
  }

  /**
   * A security standing order would compete for the same target, independently of strategy identity and of which
   * security of an instrument with an ISIN change either of them names.
   */
  void requireNoStandingOrders(AlgoTop top, AlgoReplayAllocation allocation, LocalDate opening,
      List<StandingOrderSecurity> orders, AlgoReplayInstrumentLine line) {
    Set<Integer> controlled = scopes.resolve(top, allocation).stream().flatMap(scope -> scope.leaves().stream())
        .map(leaf -> line.key(leaf.getSecurity().getId())).collect(Collectors.toSet());
    for (var order : orders) {
      if (controlled.contains(line.key(order.getSecurity().getId()))
          && (order.getValidTo() == null || order.getValidTo().isAfter(opening)))
        throw new DataViolationException("id.algo.top", "gt.simulation.exposure.standing.order",
            new Object[] { order.getSecurity().getName() });
    }
  }

  void applyExposureSignals(AlgoReplayState state, LocalDate date) {
    if (!state.exposureConfigured)
      return;
    complete(state, date, true);
    reads.executeWithoutResult(_ -> {
      for (var series : state.exposure)
        evaluate(state, series, date);
    });
    complete(state, date, false);
    state.exposureScales = scales(state, date);
  }

  private void evaluate(AlgoReplayState state, SeriesState series, LocalDate date) {
    if (series.firstRunDate == null)
      series.firstRunDate = date;
    if (state.market.conversionPending(series.observed.getId(), date))
      return;
    var frequency = series.config.getSampleFrequency();
    var history = state.market.signalHistory(series.observed.getId(), date);
    Optional<LocalDate> sample = ExposureSignalSampling.sampleDate(series.observed, history, frequency, date, calendar);
    // A replayed day samples only its own session: a daily session without a quote stays silent instead of catching up
    // on an earlier one, as monitoring does after missed days.
    if (sample.isEmpty() || frequency == ExposureSampleFrequency.SAMPLE_DAILY && !sample.get().equals(date))
      return;
    LocalDate sampleDate = sample.get();
    if (sampleDate.isBefore(series.firstRunDate) || series.lastSample != null && !sampleDate.isAfter(series.lastSample))
      return;
    series.lastSample = sampleDate;
    state.measurement.exposureChecks++;
    var samples = ExposureSignalSampling.through(history, sampleDate);
    if (samples.isEmpty() || !samples.getLast().getDate().equals(sampleDate)) {
      unavailable(state, series, date, series.observed.getId(), "EXPOSURE_QUOTE_MISSING", null, sampleDate.toString());
      return;
    }
    var decision = ExposureSignalEvaluator.decide(samples, series.config, series.regime);
    if ("EXPOSURE_HISTORY_SHORT".equals(decision.rationale())) {
      if (!series.historyReported && !series.evaluable) {
        series.historyReported = true;
        unavailable(state, series, date, series.observed.getId(), decision.rationale(), null, null);
      }
      return;
    }
    if ("EXPOSURE_INVALID_DATA".equals(decision.rationale())) {
      unavailable(state, series, date, series.observed.getId(), decision.rationale(), null, null);
      return;
    }
    series.evaluable = true;
    boolean ambiguous = "EXPOSURE_SIGNAL_AMBIGUOUS".equals(decision.rationale());
    if (ambiguous && !series.ambiguous)
      unavailable(state, series, date, series.observed.getId(), decision.rationale(), null, null);
    series.ambiguous = ambiguous;
    if (decision.regime() == series.regime)
      return;
    series.regime = decision.regime();
    series.changedOn = date;
    series.pending.clear();
    String detail = String.format(Locale.ROOT, "%s sample=%s PRICE=%.4f %s enter=%s exit=%s leaves=%d", frequency,
        sampleDate, samples.getLast().getClose(),
        decision.indicators().entrySet().stream()
            .map(e -> String.format(Locale.ROOT, "%s=%.4f", e.getKey(), e.getValue())).collect(Collectors.joining(" ")),
        series.config.getEnterExpression(), series.config.getExitExpression(), series.leaves.size());
    state.write(AlgoEventType.DECISION, date, series.strategy, series.observed.getId(), null,
        samples.getLast().getClose(), null, null, rationale(series.regime), detail);
    var targets = rebalancing.exposureTargets(state.idTenant(), state.algoTop, date, state.market, series.leaves);
    String signal = state.run.getIdSimulationResult() + ":E:" + series.strategy + ":" + series.observed.getId() + ":"
        + sampleDate + ":" + series.regime;
    for (var target : targets.securities().values()) {
      double desired = desired(target, series.regime);
      if (series.regime == ExposureRegime.INVESTED ? target.exposure() < desired - 1e-8
          : target.exposure() > desired + 1e-8)
        series.pending.put(target.security().getId(),
            new Pending(target.security().getId(), desired, signal, date, series.regime));
    }
  }

  /**
   * The amount a regime moves a controlled instrument to: the upper limit of its signal range when invested, the lower
   * limit when reduced. The signal books this amount itself; it is the only writer for the instrument.
   *
   * @param target the instrument's strategic target and limit amounts
   * @param regime the regime just decided
   * @return the desired exposure in tenant currency
   */
  static double desired(AlgoRebalancingService.ExposureTarget target, ExposureRegime regime) {
    return regime == ExposureRegime.INVESTED ? target.upperAmount() : target.lowerAmount();
  }

  private record Order(SeriesState series, Pending pending, AlgoRebalancingService.ExposureTarget value) {
  }

  /** Revalues frozen targets before booking; all reads finish before the first write to the transaction ledger. */
  private void complete(AlgoReplayState state, LocalDate date, boolean followUp) {
    Set<Integer> ids = state.exposure.stream().flatMap(s -> s.pending.values().stream())
        .filter(p -> followUp != p.decisionDate.equals(date)).map(p -> p.security).collect(Collectors.toSet());
    if (ids.isEmpty())
      return;
    var targets = reads
        .execute(_ -> rebalancing.exposureTargets(state.idTenant(), state.algoTop, date, state.market, ids));
    List<Order> orders = new ArrayList<>();
    for (var series : state.exposure)
      for (var pending : List.copyOf(series.pending.values())) {
        if (followUp == pending.decisionDate.equals(date))
          continue;
        var value = targets.securities().get(pending.security);
        if (value == null)
          continue;
        pending.remaining = Math.max(0, pending.regime == ExposureRegime.INVESTED ? pending.target - value.exposure()
            : value.exposure() - pending.target);
        if (pending.remaining < 1e-8) {
          series.pending.remove(pending.security);
          continue;
        }
        if (followUp)
          pending.attempts++;
        LocalDate futureFill = state.exposureFills.get(pending.security);
        if (futureFill == null || !futureFill.isAfter(date))
          orders.add(new Order(series, pending, value));
      }
    double deficits = orders.stream().filter(o -> o.pending.regime == ExposureRegime.INVESTED)
        .mapToDouble(o -> o.pending.remaining).sum();
    // Purchases share what may be spent: the cash, capped by the upper limit of the AlgoTop. Without that cap the
    // signal would invest the cash reserve of a top level below 100 %, and a later custody fee could not be paid.
    double share = deficits > 0 ? Math.min(1, targets.buyable() / deficits) : 1;
    orders.sort(Comparator.comparing((Order o) -> o.pending.regime == ExposureRegime.INVESTED)
        .thenComparing(o -> o.pending.security));
    for (var order : orders)
      execute(state, date, order, share);
    if (followUp)
      for (var series : state.exposure)
        for (var pending : List.copyOf(series.pending.values())) {
          if (pending.attempts >= MAX_FOLLOW_UP_DAYS) {
            unavailable(state, series, date, pending.security, "EXPOSURE_TARGET_INCOMPLETE", pending.remaining, null);
            series.pending.remove(pending.security);
          }
        }
  }

  private void execute(AlgoReplayState state, LocalDate date, Order order, double share) {
    var pending = order.pending;
    Security security = order.value.security();
    boolean buy = pending.regime == ExposureRegime.INVESTED;
    try {
      if (!calendar.isTradableOn(state, security, date))
        throw new IllegalArgumentException("REPLAY_NO_FILL_DATE");
      Double unitValue = order.value.unitValue();
      if (unitValue == null || !Double.isFinite(unitValue) || unitValue <= 0)
        throw new IllegalArgumentException("REPLAY_NO_FILL_PRICE");
      double units = pending.remaining / unitValue;
      if (buy) {
        if (share <= 0)
          return;
        var fill = booking.bookExposure(state, security, order.series.strategy, pending.signalId, null, units * share,
            TransactionType.ACCUMULATE, date);
        filled(state, order, fill, unitValue);
        if (share >= 1 && !state.lastFillWasReduced)
          order.series.pending.remove(pending.security);
      } else {
        var captured = state.inputs.instruments().get(security.getId());
        LocalDate fillDate = calendar
            .nextEligibleClose(security, date, state.run.getEndDate(),
                captured == null ? null : captured.activeFromDate(), captured == null ? null : captured.activeToDate(),
                captured == null ? null : captured.directBond())
            .orElseThrow(() -> new IllegalArgumentException("REPLAY_NO_FILL_DATE"));
        var splits = captured == null ? List.<Securitysplit>of()
            : captured.splits().stream()
                .map(s -> new Securitysplit(security.getId(), s.date(), s.from(), s.to(), CreateType.ADD_MODIFIED_USER))
                .toList();
        var ledger = source.transactions(state.idTenant(), state.run.getEndDate().plusDays(1));
        var holdings = AlgoReplayTerminalEventService.terminalHoldings(ledger, security, fillDate, splits);
        boolean complete = true;
        for (var holding : holdings) {
          double amount = pending.target == 0 ? holding.units() : Math.min(units, holding.units());
          if (amount <= 1e-8)
            continue;
          try {
            var fill = booking.bookExposure(state, security, order.series.strategy, pending.signalId, holding, amount,
                TransactionType.REDUCE, date);
            filled(state, order, fill, unitValue);
            units -= fill.getUnits();
            complete &= !state.lastFillWasReduced;
          } catch (TransactionLimitExceededException | AlgoReplayFx.Failure e) {
            throw e;
          } catch (Exception e) {
            if (e.getMessage() != null && e.getMessage().contains("REPLAY_CUSTODY_FAILED"))
              throw new IllegalArgumentException(e.getMessage(), e);
            complete = false;
            unavailable(state, order.series, date, security.getId(), AlgoReplayBooking.rationaleOf(e), null,
                booking.detailsOf(e, state.locale));
          }
        }
        if (complete && (pending.target == 0 || units <= 1e-8))
          order.series.pending.remove(pending.security);
      }
    } catch (TransactionLimitExceededException | AlgoReplayFx.Failure e) {
      throw e;
    } catch (Exception e) {
      if (e.getMessage() != null && e.getMessage().contains("REPLAY_CUSTODY_FAILED"))
        throw new IllegalArgumentException(e.getMessage(), e);
      unavailable(state, order.series, date, security.getId(), AlgoReplayBooking.rationaleOf(e), null,
          booking.detailsOf(e, state.locale));
    }
  }

  private void filled(AlgoReplayState state, Order order, Transaction fill, double unitValue) {
    state.exposureFills.merge(order.pending.security, fill.getTransactionDate(), (a, b) -> a.isAfter(b) ? a : b);
    order.pending.remaining = Math.max(0, order.pending.remaining - fill.getUnits() * unitValue);
    state.write(AlgoEventType.FILL, fill.getTransactionDate(), order.series.strategy, order.pending.security,
        fill.getUnits(), fill.getQuotation(), fill.getCashaccountAmount(), fill.getCashaccount().getCurrency(),
        rationale(order.pending.regime), state.fx.details(fill.getAlgoFillId(), null));
  }

  /**
   * Effective fraction of every controlled leaf's strategic weight for the rebalancing: the limit of its current regime
   * divided by its weight, so after a fill the rebalancing's target equals what the signal booked. A leaf is frozen in
   * regime UNKNOWN, on the day its regime changed, while an order is pending and while a fill lies after the day.
   */
  static ExposureScales scales(AlgoReplayState state, LocalDate date) {
    Map<Integer, Double> scale = new HashMap<>();
    Set<Integer> frozen = new HashSet<>();
    for (var series : state.exposure)
      for (int id : series.leaves) {
        if (series.regime == ExposureRegime.UNKNOWN || date.equals(series.changedOn) || series.pending.containsKey(id)
            || state.exposureFills.containsKey(id) && state.exposureFills.get(id).isAfter(date))
          frozen.add(id);
        else
          scale.put(id, series.limits(id).of(series.regime));
      }
    return new ExposureScales(scale, frozen);
  }

  /** Initial construction waits for an invested signal; a later checkpoint may target a nonzero reduced share. */
  static ExposureScales initialScales(AlgoReplayState state) {
    Set<Integer> frozen = new HashSet<>(state.exposureScales.frozen());
    state.exposure.stream().filter(series -> series.regime == ExposureRegime.REDUCED)
        .forEach(series -> frozen.addAll(series.leaves));
    return new ExposureScales(state.exposureScales.scale(), frozen);
  }

  void finish(AlgoReplayState state) {
    for (var series : state.exposure) {
      if (series.regime == ExposureRegime.UNKNOWN)
        unavailable(state, series, state.run.getEndDate(), series.observed.getId(), "EXPOSURE_NEVER_DETERMINED", null,
            null);
      for (var pending : series.pending.values())
        unavailable(state, series, state.run.getEndDate(), pending.security, "EXPOSURE_TARGET_INCOMPLETE",
            pending.remaining, null);
    }
  }

  private static String rationale(ExposureRegime regime) {
    return "EXPOSURE_SIGNAL_" + regime;
  }

  private static void unavailable(AlgoReplayState state, SeriesState series, LocalDate date, Integer security,
      String rationale, Double remaining, String details) {
    state.write(AlgoEventType.UNAVAILABLE, date, series.strategy, security, null, null, remaining,
        remaining == null ? null : state.tenant.getCurrency(), rationale, details);
  }
}
