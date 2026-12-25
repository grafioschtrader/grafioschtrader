package grafioschtrader.service;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.data.domain.Limit;

import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.repository.AlgoTradingRepository;
import grafioschtrader.service.AlgoHistoricalValuationService.ClosingPrices;
import grafioschtrader.service.AlgoMeanReversionDecisionService.MarketData;
import grafioschtrader.types.CreateType;

/**
 * The only window a historical replay has on the market, and the place where "no look-ahead" is enforced rather than
 * merely intended.
 *
 * <p>
 * Every observation of the run is read once, ascending, up to the run's end date; a request for a day returns the
 * prefix of that list which ends at the requested day. A quote of a later day is therefore not filtered out somewhere
 * downstream - it is not reachable at all, whatever a decision module asks for. The live intraday quote of an
 * instrument is never read here, because this class talks to the historical repository only.
 * </p>
 *
 * <p>
 * The same instance answers both the indicator window of a decision and the closing price a valuation needs, so a day
 * cannot be decided against one set of prices and valued against another. Warm-up is what makes the two differ in
 * length: an indicator may read the observations before the opening date, while the valuation only ever looks at the
 * last one.
 * </p>
 *
 * <p>
 * A stored quote is adjusted for every later split. {@link #close}, {@link #exactClose} and {@link #volume} return the
 * stored value, which the valuation multiplies with the price factor of the holding. {@link #tradedClose},
 * {@link #history} and {@link #signalHistory} answer in the share basis of the requested day, so that a decision and a
 * booking see the price as it was traded on that day.
 * </p>
 */
public class AlgoReplayMarketData implements MarketData, ClosingPrices {

  /**
   * How many observations a decision may see. The live evaluation bounds its own reads to the same number, so an
   * indicator that needs a longer history is unavailable in a replay for exactly the same reason it is unavailable
   * live.
   */
  public static final int OBSERVATION_WINDOW = 1200;
  public static final int SIGNAL_WINDOW = 2600;

  private final AlgoTradingRepository data;
  private final LocalDate horizonEnd;
  private final int loadLimit;
  private final Map<Integer, List<Historyquote>> cache = new HashMap<>();
  private final Map<Integer, List<Historyquote>> signalCache = new HashMap<>();
  /** Series in a share basis other than the stored one, built once per instrument and basis. */
  private final Map<ShareBasis, List<Historyquote>> convertedCache = new HashMap<>();
  private java.util.function.Function<LocalDate, Map<String, Double>> receivables = _ -> Map.of();
  private java.util.function.Function<LocalDate, Map<String, Double>> custodyLiabilities = _ -> Map.of();

  public void setCustodyLiabilities(java.util.function.Function<LocalDate, Map<String, Double>> liabilities) {
    this.custodyLiabilities = liabilities;
  }

  private AlgoReplayInputs.Snapshot inputs;
  private final Map<Integer, Map<Integer, List<Securitysplit>>> splitMaps = new HashMap<>();
  /** Splits of instruments the captured inputs do not know, for example the reference of an exposure signal. */
  private final Map<Integer, List<Securitysplit>> uncapturedSplits = new HashMap<>();

  private record ShareBasis(Integer idSecuritycurrency, boolean signal, double factor) {
  }

  /** Installs the immutable allocation and exclusion policy captured before this worker started. */
  public void setInputs(AlgoReplayInputs.Snapshot inputs) {
    this.inputs = inputs;
  }

  @Override
  public AlgoReplayAllocation allocation() {
    return inputs == null ? null : inputs.allocation();
  }

  /**
   * The splits captured with the run, built once per instrument for the whole replay. An instrument the snapshot does
   * not know is left to the database.
   */
  @Override
  public Map<Integer, List<Securitysplit>> splitMap(Integer idSecuritycurrency) {
    if (inputs == null || !inputs.instruments().containsKey(idSecuritycurrency)) {
      return null;
    }
    return splitMaps.computeIfAbsent(idSecuritycurrency, id -> {
      List<Securitysplit> list = inputs.instruments().get(id).splits().stream()
          .map(split -> new Securitysplit(id, split.date(), split.from(), split.to(), CreateType.ADD_MODIFIED_USER))
          .toList();
      return list.isEmpty() ? Map.of() : Map.of(id, list);
    });
  }

  @Override
  public double splitFactorAfter(Integer idSecuritycurrency, LocalDate asOf) {
    Map<Integer, List<Securitysplit>> captured = splitMap(idSecuritycurrency);
    List<Securitysplit> splits = captured != null ? captured.get(idSecuritycurrency)
        : uncapturedSplits.computeIfAbsent(idSecuritycurrency, data::splits);
    return Securitysplit.calcSplitFatorForFromDate(splits, asOf);
  }

  @Override
  public boolean tradingExcluded(grafioschtrader.entities.Security security) {
    return inputs != null && inputs.instruments().containsKey(security.getId()) ? inputs.excluded(security.getId())
        : security.isSimulationTradingExcluded();
  }

  /**
   * The stored close of the day itself. A forced liquidation must have an observation on its execution date, not a
   * carried earlier close.
   */
  public Double exactClose(Integer security, LocalDate date) {
    Historyquote last = lastObservation(security, date);
    return last == null || !last.getDate().equals(date) ? null : last.getClose();
  }

  /** Attaches this run's income ledger, without exposing unpaid income as available cash. */
  public void setReceivables(java.util.function.Function<LocalDate, Map<String, Double>> receivables) {
    this.receivables = receivables;
  }

  @Override
  public Map<String, Double> receivables(LocalDate asOf) {
    Map<String, Double> combined = new HashMap<>(receivables.apply(asOf));
    custodyLiabilities.apply(asOf).forEach((currency, amount) -> combined.merge(currency, amount, Double::sum));
    return combined;
  }

  /**
   * @param data        the historical repository, which is the only price source of a replay
   * @param openingDate the immutable opening date of the simulation environment, which is the first day that has to be
   *                    valued and therefore the oldest day the window must still reach
   * @param horizonEnd  the last day of the run; nothing after it is ever loaded
   */
  public AlgoReplayMarketData(AlgoTradingRepository data, LocalDate openingDate, LocalDate horizonEnd) {
    this.data = data;
    this.horizonEnd = horizonEnd;
    this.loadLimit = OBSERVATION_WINDOW + spanOf(openingDate, horizonEnd);
  }

  /**
   * How many observations the run itself can consume, counted in calendar days rather than in trading days.
   *
   * <p>
   * The number of days a run evaluates is not the number of rows its instruments hold over the same period: a run walks
   * the trading calendar of the application, roughly 252 days a year, while a currency pair carries a row on every
   * calendar day - the weekend rows being carried forward - and so does a crypto currency. Sizing the window by trading
   * days therefore falls about 113 rows short for every year of run length, which on a long run silently pushes the
   * opening years out of the window: the valuation of those days finds no exchange rate at or before them and drops
   * every position and every cash balance in a foreign currency, and the days are reported as not priced. Calendar days
   * are the upper bound for any instrument, because none of them holds more than one row per day.
   * </p>
   *
   * @param openingDate the opening date of the environment
   * @param horizonEnd  the last day of the run
   * @return the number of days the run spans, both ends included, and never negative
   */
  private static int spanOf(LocalDate openingDate, LocalDate horizonEnd) {
    return (int) Math.max(0, ChronoUnit.DAYS.between(openingDate, horizonEnd)) + 1;
  }

  /**
   * The observations through a day in the share basis of that day: prices times the splits after it, volumes divided by
   * them. The last close is therefore the price traded on the decision day.
   */
  @Override
  public List<Historyquote> history(Integer security, LocalDate through) {
    requireWithinHorizon(through);
    return window(security, false, cache.computeIfAbsent(security, this::load), through, OBSERVATION_WINDOW);
  }

  /** The stored close, adjusted for all later splits; {@link #tradedClose} is the price of the day. */
  @Override
  public Double close(Integer idSecuritycurrency, LocalDate asOf) {
    Historyquote last = lastObservation(idSecuritycurrency, asOf);
    return last == null ? null : last.getClose();
  }

  /**
   * Bounded, unfilled observations visible through this decision day, independently of the alert window and like
   * {@link #history} in the share basis of that day.
   */
  public List<Historyquote> signalHistory(Integer security, LocalDate through) {
    if (through == null || through.isAfter(horizonEnd))
      throw new IllegalArgumentException("Signal observation beyond replay horizon: " + through);
    List<Historyquote> all = signalCache.computeIfAbsent(security, id -> {
      var rows = new ArrayList<>(
          data.signalHistory(id, horizonEnd, Limit.of(loadLimit - OBSERVATION_WINDOW + SIGNAL_WINDOW)));
      Collections.reverse(rows);
      return rows;
    });
    return window(security, true, all, through, SIGNAL_WINDOW);
  }

  /** The stored volume of the latest observation. */
  @Override
  public Long volume(Integer idSecuritycurrency, LocalDate asOf) {
    Historyquote last = lastObservation(idSecuritycurrency, asOf);
    return last == null ? null : last.getVolume();
  }

  private void requireWithinHorizon(LocalDate through) {
    if (through == null || through.isAfter(horizonEnd)) {
      // Not a data problem but a programming error: something asked the replay for a day outside its own horizon.
      throw new IllegalArgumentException("A replay cannot observe " + through + " beyond its horizon " + horizonEnd);
    }
  }

  /** The stored observation on or before a day, null when there is none. */
  private Historyquote lastObservation(Integer security, LocalDate through) {
    requireWithinHorizon(through);
    List<Historyquote> all = cache.computeIfAbsent(security, this::load);
    int end = upperBound(all, through);
    return end == 0 ? null : all.get(end - 1);
  }

  /**
   * Cuts the visible part out of a series. The stored series serves as long as no split follows the requested day;
   * otherwise the whole series is converted once per share basis, so a day between two splits costs one map access.
   */
  private List<Historyquote> window(Integer security, boolean signal, List<Historyquote> stored, LocalDate through,
      int size) {
    double factor = splitFactorAfter(security, through);
    List<Historyquote> series = factor == 1.0 ? stored
        : convertedCache.computeIfAbsent(new ShareBasis(security, signal, factor),
            _ -> stored.stream().map(quote -> inShareBasis(quote, factor)).toList());
    int end = upperBound(series, through);
    return series.subList(Math.max(0, end - size), end);
  }

  /** A new instance, because the stored quote stays in use for the valuation and for other days. */
  private static Historyquote inShareBasis(Historyquote stored, double factor) {
    Historyquote quote = new Historyquote(stored.getIdSecuritycurrency(), stored.getCreateType(), stored.getDate(),
        stored.getClose() * factor);
    quote.setIdHistoryQuote(stored.getIdHistoryQuote());
    quote.setOpen(times(stored.getOpen(), factor));
    quote.setHigh(times(stored.getHigh(), factor));
    quote.setLow(times(stored.getLow(), factor));
    quote.setVolume(stored.getVolume() == null ? null : Math.round(stored.getVolume() / factor));
    return quote;
  }

  private static Double times(Double price, double factor) {
    return price == null ? null : price * factor;
  }

  private List<Historyquote> load(Integer idSecuritycurrency) {
    List<Historyquote> descending = new ArrayList<>(data.history(idSecuritycurrency, horizonEnd, Limit.of(loadLimit)));
    Collections.reverse(descending);
    return descending;
  }

  /** Index of the first observation after the given day, so the prefix before it is everything that may be seen. */
  private int upperBound(List<Historyquote> ascending, LocalDate through) {
    int low = 0;
    int high = ascending.size();
    while (low < high) {
      int middle = (low + high) >>> 1;
      if (ascending.get(middle).getDate().isAfter(through)) {
        high = middle;
      } else {
        low = middle + 1;
      }
    }
    return low;
  }
}
