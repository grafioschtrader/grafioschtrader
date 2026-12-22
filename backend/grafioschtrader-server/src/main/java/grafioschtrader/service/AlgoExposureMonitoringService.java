package grafioschtrader.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.algo.strategy.model.alerts.AlertConfigAdapter;
import grafioschtrader.algo.strategy.model.exposure.ExposureRegime;
import grafioschtrader.algo.strategy.model.exposure.ExposureSignalBinding;
import grafioschtrader.algo.strategy.model.exposure.ExposureSignalConfig;
import grafioschtrader.entities.AlgoAlertState;
import grafioschtrader.entities.AlgoStrategy;
import grafioschtrader.entities.AlgoTop;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.repository.AlgoAlertStateJpaRepository;
import grafioschtrader.repository.AlgoTradingRepository;
import grafioschtrader.repository.SecurityJpaRepository;

/**
 * Decides the regime of every activatable exposure signal of the hierarchy assigned to monitoring, with the sampling
 * and the evaluator of the replay, and keeps it in {@code algo_alert_state} under the bound key {@link #BOUND_KEY}.
 *
 * <p>
 * Deciding and storing are separate steps: {@link #evaluate} only reads, so the caller can build and persist the plan
 * first and store the regimes with {@link #store} afterwards. A regime is stored per observed series (the controlled
 * instrument itself, or the reference instrument shared by all controlled leaves) together with the sample it was
 * decided on, and a series is decided again only for a newer sample. The leaf limits are not part of the stored state:
 * editing a limit changes the amount a regime asks for, not the regime.
 * </p>
 */
@Service
public class AlgoExposureMonitoringService {
  /** Bound key of an exposure regime in {@code algo_alert_state}. */
  public static final String BOUND_KEY = "EXPOSURE";
  /**
   * Rows read by {@link #hasNewSample}. They reach back further than the last session of the newest complete month, so
   * the cheap check sees the quote of every sample frequency.
   */
  private static final int RECENT_ROWS = 31;

  private final AlgoExposureScopeResolver scopes;
  private final SecurityJpaRepository securities;
  private final AlgoReplayCalendar calendar;
  private final AlgoTradingRepository trading;
  private final AlgoAlertStateJpaRepository states;

  public AlgoExposureMonitoringService(AlgoExposureScopeResolver scopes, SecurityJpaRepository securities,
      AlgoReplayCalendar calendar, AlgoTradingRepository trading, AlgoAlertStateJpaRepository states) {
    this.scopes = scopes;
    this.securities = securities;
    this.calendar = calendar;
    this.trading = trading;
    this.states = states;
  }

  /**
   * The regime of one observed series on one evaluation.
   *
   * @param strategy    the exposure signal
   * @param observed    the observed instrument, null when the configuration cannot be executed
   * @param leaves      security ids of the controlled leaves
   * @param fingerprint fingerprint of the signal configuration
   * @param previous    the stored regime, null when none was stored under this configuration
   * @param regime      the regime after this evaluation
   * @param sampleDate  the sample decided on now, null when no new sample was evaluated
   * @param price       closing price of the sample, null without a new sample
   * @param indicators  indicator values of the decision, by indicator call
   */
  public record Decision(AlgoStrategy strategy, Security observed, Set<Integer> leaves, String fingerprint,
      ExposureRegime previous, ExposureRegime regime, LocalDate sampleDate, Double price,
      Map<String, Double> indicators) {

    /** A determined regime that differs from the stored one, decided on a new sample. */
    public boolean changed() {
      return sampleDate != null && regime != ExposureRegime.UNKNOWN && previous != regime;
    }

    /** The first determination: nothing determined was stored before under this configuration. */
    public boolean first() {
      return previous == null || previous == ExposureRegime.UNKNOWN;
    }
  }

  /** All series of the hierarchy on one evaluation. */
  public record Evaluation(List<Decision> decisions) {

    /** The regime of every controlled leaf, for the plan. */
    public ExposureScales scales() {
      Map<Integer, ExposureRegime> regimes = new HashMap<>();
      decisions.forEach(d -> d.leaves().forEach(id -> regimes.put(id, d.regime())));
      return ExposureScales.live(regimes);
    }
  }

  private record Series(AlgoStrategy strategy, Security observed, Set<Integer> leaves, ExposureSignalConfig config,
      String fingerprint) {
  }

  /**
   * Decides every series from the newest sample available through {@code through}, without writing anything. A series
   * whose configuration cannot be executed, whose sample has no stored quote yet or which has no sample newer than the
   * stored one keeps its stored regime.
   *
   * @param top     the hierarchy assigned to monitoring
   * @param through the newest day that may be sampled, the last completed day
   * @return the decisions, one per observed series
   */
  @Transactional(readOnly = true)
  public Evaluation evaluate(AlgoTop top, LocalDate through) {
    List<Decision> decisions = new ArrayList<>();
    for (Series series : series(top)) {
      AlgoAlertState stored = stored(top.getIdTenant(), series);
      ExposureRegime previous = stored == null ? null : regime(stored.getLastSide());
      ExposureRegime known = previous == null ? ExposureRegime.UNKNOWN : previous;
      Decision unchanged = new Decision(series.strategy(), series.observed(), series.leaves(), series.fingerprint(),
          previous, known, null, null, Map.of());
      if (series.config() == null) {
        decisions.add(unchanged);
        continue;
      }
      List<Historyquote> history = history(series.observed(), through, AlgoReplayMarketData.SIGNAL_WINDOW);
      Optional<LocalDate> sample = ExposureSignalSampling.sampleDate(series.observed(), history,
          series.config().getSampleFrequency(), through, calendar);
      var samples = sample.map(date -> ExposureSignalSampling.through(history, date)).orElse(List.of());
      if (!isNew(sample, stored) || samples.isEmpty() || !samples.getLast().getDate().equals(sample.get())) {
        decisions.add(unchanged);
        continue;
      }
      var decision = ExposureSignalEvaluator.decide(samples, series.config(), known);
      decisions.add(new Decision(series.strategy(), series.observed(), series.leaves(), series.fingerprint(), previous,
          decision.regime(), sample.get(), samples.getLast().getClose(), decision.indicators()));
    }
    return new Evaluation(List.copyOf(decisions));
  }

  /**
   * Whether a series of the hierarchy has a sample with a stored quote that is newer than the sample of its stored
   * regime. Cheap enough for the five minute scan: it reads a few rows per series and values nothing. It lets a quote
   * loaded after the first daily evaluation still be evaluated the same day.
   *
   * @param top     the hierarchy assigned to monitoring
   * @param through the newest day that may be sampled
   * @return true when {@link #evaluate} would decide a series on a new sample
   */
  @Transactional(readOnly = true)
  public boolean hasNewSample(AlgoTop top, LocalDate through) {
    for (Series series : series(top)) {
      if (series.config() == null)
        continue;
      List<Historyquote> recent = history(series.observed(), through, RECENT_ROWS);
      Optional<LocalDate> sample = ExposureSignalSampling.sampleDate(series.observed(), recent,
          series.config().getSampleFrequency(), through, calendar);
      if (sample.isPresent() && recent.stream().anyMatch(q -> q.getDate().equals(sample.get()))
          && isNew(sample, stored(top.getIdTenant(), series)))
        return true;
    }
    return false;
  }

  /**
   * The stored regimes as the plan of the report sees them, without deciding anything. A leaf without a stored regime
   * is frozen, as on the evaluation that has not determined it yet.
   *
   * @param top the hierarchy assigned to monitoring
   * @return the regime of every controlled leaf
   */
  @Transactional(readOnly = true)
  public ExposureScales storedScales(AlgoTop top) {
    Map<Integer, ExposureRegime> regimes = new HashMap<>();
    for (Series series : series(top)) {
      AlgoAlertState stored = series.config() == null ? null : stored(top.getIdTenant(), series);
      ExposureRegime regime = stored == null ? ExposureRegime.UNKNOWN : regime(stored.getLastSide());
      series.leaves().forEach(id -> regimes.put(id, regime));
    }
    return ExposureScales.live(regimes);
  }

  /**
   * Stores the regime of every series that was decided on a new sample, and removes the rows of a signal whose observed
   * series changed, for instance after another reference instrument was chosen.
   *
   * @param idTenant   the tenant owning the hierarchy
   * @param evaluation the decisions of {@link #evaluate}
   */
  @Transactional
  public void store(Integer idTenant, Evaluation evaluation) {
    Map<Integer, Set<Integer>> observedByStrategy = new HashMap<>();
    for (Decision decision : evaluation.decisions()) {
      if (decision.observed() == null)
        continue;
      Integer idStrategy = decision.strategy().getIdAlgoRuleStrategy();
      Integer idObserved = decision.observed().getIdSecuritycurrency();
      observedByStrategy.computeIfAbsent(idStrategy, _ -> new HashSet<>()).add(idObserved);
      if (decision.sampleDate() == null)
        continue;
      AlgoAlertState row = states
          .findByIdTenantAndIdAlgoStrategyAndIdSecuritycurrencyAndBoundKey(idTenant, idStrategy, idObserved, BOUND_KEY)
          .orElseGet(
              () -> new AlgoAlertState(idTenant, idStrategy, idObserved, BOUND_KEY, decision.fingerprint(), (byte) 0));
      row.setConfigFingerprint(decision.fingerprint());
      row.setLastSide(side(decision.regime()));
      row.setSampleDate(decision.sampleDate());
      states.save(row);
    }
    observedByStrategy.forEach((idStrategy, observed) -> states.findByIdAlgoStrategyAndBoundKey(idStrategy, BOUND_KEY)
        .stream().filter(row -> !observed.contains(row.getIdSecuritycurrency())).forEach(states::delete));
  }

  /**
   * The observed series of every activatable exposure signal of the hierarchy. An own-series signal observes each
   * controlled instrument; a reference signal observes its reference for all of them. A configuration that cannot be
   * executed yields one series without an observed instrument, so its leaves stay frozen.
   */
  private List<Series> series(AlgoTop top) {
    List<Series> result = new ArrayList<>();
    for (var scope : scopes.resolve(top, null)) {
      AlgoStrategy strategy = scope.strategy();
      String fingerprint = AlertConfigAdapter.fingerprint(strategy);
      Map<Integer, Security> leaves = new TreeMap<>();
      scope.leaves().forEach(leaf -> leaves.put(leaf.getSecurity().getIdSecuritycurrency(), leaf.getSecurity()));
      ExposureSignalConfig config = executableConfig(strategy);
      if (config == null) {
        result.add(new Series(strategy, null, leaves.keySet(), null, fingerprint));
      } else if (config.getSignalBinding() == ExposureSignalBinding.SIGNAL_REFERENCE) {
        Security reference = securities.findByIdTenantPrivateIsNullOrIdTenantPrivateAndIdSecuritycurrency(
            config.getIdReferenceSecurity(), top.getIdTenant());
        if (!leaves.isEmpty())
          result.add(new Series(strategy, reference, Set.copyOf(leaves.keySet()), reference == null ? null : config,
              fingerprint));
      } else {
        leaves.forEach((id, security) -> result.add(new Series(strategy, security, Set.of(id), config, fingerprint)));
      }
    }
    return result;
  }

  private static ExposureSignalConfig executableConfig(AlgoStrategy strategy) {
    try {
      ExposureSignalConfig config = AlertConfigAdapter.read(strategy, ExposureSignalConfig.class);
      ExposureSignalConfigValidator.executable(config);
      return config;
    } catch (RuntimeException e) {
      return null;
    }
  }

  /** The stored row of a series, when it was written under the current configuration. */
  private AlgoAlertState stored(Integer idTenant, Series series) {
    if (series.observed() == null)
      return null;
    return states
        .findByIdTenantAndIdAlgoStrategyAndIdSecuritycurrencyAndBoundKey(idTenant,
            series.strategy().getIdAlgoRuleStrategy(), series.observed().getIdSecuritycurrency(), BOUND_KEY)
        .filter(row -> series.fingerprint().equals(row.getConfigFingerprint())).orElse(null);
  }

  private static boolean isNew(Optional<LocalDate> sample, AlgoAlertState stored) {
    return sample.isPresent()
        && (stored == null || stored.getSampleDate() == null || sample.get().isAfter(stored.getSampleDate()));
  }

  /** Genuine daily rows through the day in ascending order, at most {@code rows} of them. */
  private List<Historyquote> history(Security observed, LocalDate through, int rows) {
    List<Historyquote> history = new ArrayList<>(
        trading.signalHistory(observed.getIdSecuritycurrency(), through, Limit.of(rows)));
    Collections.reverse(history);
    return history;
  }

  static byte side(ExposureRegime regime) {
    return switch (regime) {
    case INVESTED -> 1;
    case REDUCED -> -1;
    case UNKNOWN -> 0;
    };
  }

  static ExposureRegime regime(byte side) {
    return side > 0 ? ExposureRegime.INVESTED : side < 0 ? ExposureRegime.REDUCED : ExposureRegime.UNKNOWN;
  }
}
