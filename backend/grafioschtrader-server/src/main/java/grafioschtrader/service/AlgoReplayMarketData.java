package grafioschtrader.service;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

import org.springframework.data.domain.Limit;

import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.repository.AlgoTradingRepository;
import grafioschtrader.service.AlgoHistoricalValuationService.ClosingPrices;
import grafioschtrader.service.AlgoHistoricalValuationService.Predecessor;
import grafioschtrader.service.AlgoMeanReversionDecisionService.MarketData;
import grafioschtrader.service.AlgoReplayInputs.ReplayAction;
import grafioschtrader.service.AlgoReplayInputs.ReplayAllotment;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.SecurityActionType;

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
 *
 * <p>
 * A spin-off lowers the price of the parent without a loss for the holder. {@link #history} and {@link #signalHistory}
 * therefore multiply the parent quotes before a spin-off with {@link #actionPriceFactor}, but only for a requested day
 * from the action date on: before it a decision sees the prices as they were.
 * </p>
 *
 * <p>
 * An ISIN change replaces the security of an instrument. {@link #history} and {@link #signalHistory} answer with one
 * series per instrument, whichever of its securities is asked for, and {@link #current} names the one valid on a day.
 * </p>
 *
 * <p>
 * A merger converts nothing, because its successor is another company. The series of the old security ends the day
 * before, also when quotes of later days are stored.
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
  private final LocalDate openingDate;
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

  /** Which security of an instrument is valid on a day when the run contains ISIN changes. */
  private AlgoReplayInstrumentLine line = AlgoReplayInstrumentLine.NONE;
  private java.util.function.Function<Integer, Security> securities = _ -> null;
  /** Prices of securities a booked action delivered, for the valuation until they have a close of their own. */
  private final Map<Integer, List<Delivery>> deliveries = new HashMap<>();
  private final Map<Integer, List<SpinOffStep>> spinOffs = new HashMap<>();
  /** The days on which the booked mergers of the run end their old securities. */
  private final Map<Integer, LocalDate> mergedOn = new HashMap<>();
  /** Spin-offs with an undetermined history basis whose earlier parent quotes a signal has read unconverted. */
  private final Set<ReplayAction> unconvertedReads = new LinkedHashSet<>();

  private record ShareBasis(Integer idSecuritycurrency, boolean signal, double factor, int passedActions) {
  }

  /**
   * The frozen price of a delivered security from the action date until the day before its first close, to the end of
   * the run when {@code firstClose} is null.
   */
  private record Delivery(LocalDate from, LocalDate firstClose, double storedPrice) {
  }

  /** A spin-off of a parent with the factor its earlier quotes are converted with, 1 when they cannot be converted. */
  private record SpinOffStep(ReplayAction action, double factor) {
  }

  /** Installs the immutable allocation and exclusion policy captured before this worker started. */
  public void setInputs(AlgoReplayInputs.Snapshot inputs) {
    this.inputs = inputs;
    mergedOn.clear();
    inputs.actionsOrEmpty().stream()
        .filter(action -> action.type() == SecurityActionType.MERGER && action.carriedOut()
            && action.date().isAfter(openingDate))
        .forEach(action -> mergedOn.merge(action.idOld(), action.date(), (a, b) -> a.isBefore(b) ? a : b));
  }

  /**
   * Installs the line of the instruments. The successor of an ISIN change has the price of the conversion until its
   * first close, whether or not the run holds it.
   *
   * @param instrumentLine which security is valid on a day
   * @param loader         supplies the entity of a security of the line
   */
  void setInstrumentLine(AlgoReplayInstrumentLine instrumentLine,
      java.util.function.Function<Integer, Security> loader) {
    this.line = instrumentLine;
    this.securities = loader;
    inputs.actionsOrEmpty().stream().filter(action -> action.type() == SecurityActionType.ISIN_CHANGE
        && action.newPrice() != null && action.equals(line.deliveredBy(action.idNew())))
        .forEach(action -> deliver(action.idNew(), action.date(), action.newPriceDate(), action.newPrice()));
  }

  AlgoReplayInstrumentLine line() {
    return line;
  }

  @Override
  public Security current(Security security, LocalDate date) {
    Integer current = line.current(security.getId(), date);
    return current.equals(security.getId()) ? security
        : Objects.requireNonNull(securities.apply(current), () -> "Security " + current + " of an ISIN change");
  }

  @Override
  public List<Predecessor> predecessors(Integer idSecuritycurrency, LocalDate date) {
    return line.predecessors(idSecuritycurrency, date);
  }

  /** The day a security ends by a booked action, an ISIN change or a merger; null when there is none. */
  LocalDate endedOn(Integer idSecuritycurrency) {
    LocalDate replaced = line.replacedOn(idSecuritycurrency);
    LocalDate merged = mergedOn.get(idSecuritycurrency);
    return replaced == null || merged != null && merged.isBefore(replaced) ? merged : replaced;
  }

  @Override
  public boolean hasEnded(Integer idSecuritycurrency, LocalDate date) {
    LocalDate ended = endedOn(idSecuritycurrency);
    return ended != null && !date.isBefore(ended);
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

  /** The captured spin-offs of a parent in the order of their dates, also those before the opening of the run. */
  private List<SpinOffStep> spinOffsOf(Integer idSecuritycurrency) {
    return inputs == null ? List.of()
        : spinOffs.computeIfAbsent(idSecuritycurrency, id -> inputs.actionsOrEmpty().stream()
            .filter(action -> action.type() == SecurityActionType.SPIN_OFF && action.carriedOut()
                && action.idOld().equals(id))
            .map(action -> new SpinOffStep(action, historyFactor(action))).toList());
  }

  /** The parent close on the ex-date divided by what one unit was worth including the delivered units. */
  private double historyFactor(ReplayAction action) {
    if (!action.historyConvertible()) {
      return 1;
    }
    double close = action.oldPrice();
    return close / (close + action.deliveredValue(inputs.instruments().get(action.idOld()).currency()));
  }

  @Override
  public double actionPriceFactor(Integer idSecuritycurrency, LocalDate day, LocalDate asOf) {
    double factor = 1;
    for (SpinOffStep step : spinOffsOf(idSecuritycurrency)) {
      if (day.isBefore(step.action().date()) && !step.action().date().isAfter(asOf)) {
        factor *= step.factor();
      }
    }
    return factor;
  }

  /**
   * Whether converted quotes of a parent would contain the price of a later day, because a target of its spin-off has
   * no close yet. A signal on the parent waits until then, also in a run that does not hold it.
   */
  boolean conversionPending(Integer idSecuritycurrency, LocalDate date) {
    return passedSpinOffs(line.current(idSecuritycurrency, date), date).stream().map(SpinOffStep::action)
        .anyMatch(action -> action.historyConvertible() && date.isBefore(action.lastPriceDate()));
  }

  /** The spin-offs up to a day that the series of a security contains, those of its replaced securities included. */
  private List<SpinOffStep> passedSpinOffs(Integer current, LocalDate through) {
    List<SpinOffStep> passed = new ArrayList<>();
    spinOffsOf(current).stream().filter(step -> !step.action().date().isAfter(through)).forEach(passed::add);
    for (Predecessor replaced : line.predecessors(current, through)) {
      spinOffsOf(replaced.idSecuritycurrency()).stream()
          .filter(step -> !step.action().date().isAfter(replaced.until())).forEach(passed::add);
    }
    return passed;
  }

  /** Returns the spin-offs whose earlier quotes a signal read unconverted since the last call. */
  List<ReplayAction> takeUnconvertedReads() {
    List<ReplayAction> taken = List.copyOf(unconvertedReads);
    unconvertedReads.clear();
    return taken;
  }

  /**
   * Values a security from the day a booked action delivers it until its first close. Quotes from before that day do
   * not count, they can stem from trading before the issue.
   *
   * @param idSecuritycurrency the delivered security
   * @param from               the action date
   * @param firstClose         the day of its first close, null when it has none up to the end of the run
   * @param tradedPrice        the price of the booking, in the share basis of the action date
   */
  void deliver(Integer idSecuritycurrency, LocalDate from, LocalDate firstClose, double tradedPrice) {
    if (firstClose == null || from.isBefore(firstClose)) {
      deliveries.computeIfAbsent(idSecuritycurrency, _ -> new ArrayList<>())
          .add(new Delivery(from, firstClose, tradedPrice / splitFactorAfter(idSecuritycurrency, from)));
    }
  }

  private Delivery awaitedDelivery(Integer idSecuritycurrency, LocalDate asOf) {
    return deliveries.getOrDefault(idSecuritycurrency, List.of()).stream()
        .filter(delivery -> !asOf.isBefore(delivery.from())
            && (delivery.firstClose() == null || asOf.isBefore(delivery.firstClose())))
        .findFirst()
        .orElse(null);
  }

  /**
   * The day an instrument can be traded again when a captured action delivers it but it has no close yet.
   *
   * @return the day of the first close, {@link LocalDate#MAX} when the run ends without one, null when the instrument
   *         is not waiting for it on this day
   */
  LocalDate awaitedFirstClose(Integer idSecuritycurrency, LocalDate date) {
    ReplayAction isinChange = line.deliveredBy(idSecuritycurrency);
    if (isinChange != null && !date.isBefore(isinChange.date())
        && (isinChange.newPriceDate() == null || date.isBefore(isinChange.newPriceDate()))) {
      return isinChange.newPriceDate() == null ? LocalDate.MAX : isinChange.newPriceDate();
    }
    return inputs == null ? null
        : inputs.actionsOrEmpty().stream().filter(action -> action.carriedOut() && !date.isBefore(action.date()))
            .flatMap(action -> firstCloses(action, idSecuritycurrency)).filter(date::isBefore).findFirst().orElse(null);
  }

  /** The day a spin-off or merger waits for when it delivers the security, empty when it does not. */
  private static Stream<LocalDate> firstCloses(ReplayAction action, Integer idSecuritycurrency) {
    if (action.type() == SecurityActionType.MERGER) {
      return idSecuritycurrency.equals(action.idNew()) ? Stream.of(action.newPriceDate()) : Stream.empty();
    }
    return action.allotments().stream().filter(target -> target.idSecurity().equals(idSecuritycurrency))
        .map(ReplayAllotment::priceDate);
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
    this.openingDate = openingDate;
    this.horizonEnd = horizonEnd;
    this.loadLimit = OBSERVATION_WINDOW + spanOf(openingDate, horizonEnd);
  }

  /**
   * Every day of the run is completed. The end date was checked against the client's calendar when the run was
   * submitted. The worker has no request and would compare with the UTC day, which can still be the end date itself for
   * a user east of Greenwich.
   */
  @Override
  public boolean completed(LocalDate date) {
    return !date.isAfter(horizonEnd);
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
   * The observations of an instrument through a day in the share basis of that day: prices times the splits after it,
   * volumes divided by them. The last close is therefore the price traded on the decision day. The quotes from before
   * an ISIN change are those of the replaced security in units of its successor.
   */
  @Override
  public List<Historyquote> history(Integer security, LocalDate through) {
    requireWithinHorizon(through);
    return window(security, false, through, OBSERVATION_WINDOW);
  }

  /**
   * The stored close, adjusted for all later splits; {@link #tradedClose} is the price of the day. A security that a
   * booked spin-off or merger delivered has the price of its booking until its first close. That price serves the
   * valuation only.
   */
  @Override
  public Double close(Integer idSecuritycurrency, LocalDate asOf) {
    Delivery awaited = awaitedDelivery(idSecuritycurrency, asOf);
    if (awaited != null) {
      return awaited.storedPrice();
    }
    Historyquote last = lastObservation(idSecuritycurrency, asOf);
    return last == null ? null : last.getClose();
  }

  /** No price for a delivered security before its first close: nobody could trade at the price of its booking. */
  @Override
  public Double tradedClose(Integer idSecuritycurrency, LocalDate asOf) {
    return awaitedDelivery(idSecuritycurrency, asOf) != null ? null
        : MarketData.super.tradedClose(idSecuritycurrency, asOf);
  }

  /** The day of the latest observation up to a day, null when there is none. */
  LocalDate lastQuoteDate(Integer idSecuritycurrency, LocalDate through) {
    Historyquote last = lastObservation(idSecuritycurrency, through);
    return last == null ? null : last.getDate();
  }

  /**
   * Bounded, unfilled observations visible through this decision day, independently of the alert window and like
   * {@link #history} in the share basis of that day.
   */
  public List<Historyquote> signalHistory(Integer security, LocalDate through) {
    if (through == null || through.isAfter(horizonEnd))
      throw new IllegalArgumentException("Signal observation beyond replay horizon: " + through);
    return window(security, true, through, SIGNAL_WINDOW);
  }

  private List<Historyquote> stored(Integer security, boolean signal) {
    return signal ? signalCache.computeIfAbsent(security, id -> {
      var rows = new ArrayList<>(
          data.signalHistory(id, horizonEnd, Limit.of(loadLimit - OBSERVATION_WINDOW + SIGNAL_WINDOW)));
      Collections.reverse(rows);
      return rows;
    }) : cache.computeIfAbsent(security, this::load);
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
   * Cuts the visible part out of the series of the security valid on the requested day. The stored series serves as
   * long as no split follows that day and no action precedes it; otherwise the whole series is converted once per share
   * basis and number of passed actions, so a day between two events costs one map access. Quotes from the date of a
   * merger on are left out.
   */
  private List<Historyquote> window(Integer security, boolean signal, LocalDate through, int size) {
    Integer current = line.current(security, through);
    double factor = splitFactorAfter(current, through);
    List<SpinOffStep> passed = passedSpinOffs(current, through);
    List<Predecessor> replaced = line.predecessors(current, through);
    ShareBasis basis = new ShareBasis(current, signal, factor, passed.size() + replaced.size());
    List<Historyquote> series = factor == 1.0 && basis.passedActions() == 0 ? stored(current, signal)
        : convertedCache.get(basis);
    if (series == null) {
      series = assembled(current, through, replaced, factor, factor, signal);
      convertedCache.put(basis, series);
    }
    LocalDate merged = mergedOn.get(current);
    int end = upperBound(series, merged == null || through.isBefore(merged) ? through : merged.minusDays(1));
    List<Historyquote> visible = series.subList(Math.max(0, end - size), end);
    LocalDate first = visible.isEmpty() ? null : visible.getFirst().getDate();
    passed.stream().map(SpinOffStep::action)
        .filter(action -> !action.historyConvertible() && first != null && first.isBefore(action.date()))
        .forEach(unconvertedReads::add);
    return visible;
  }

  /**
   * Puts one series together from the quotes of a security and those of the securities it replaced: the replaced
   * security until the action date, before its first quote the own earlier ones, if there are any.
   *
   * @param id          the security
   * @param asOf        the day up to which its spin-offs are converted
   * @param replaced    the securities it replaced, the latest first
   * @param priceFactor what a stored price of the security is multiplied with, without its own spin-offs
   * @param unitFactor  what a stored volume is divided by, the part of the price factor that changes units
   */
  private List<Historyquote> assembled(Integer id, LocalDate asOf, List<Predecessor> replaced, double priceFactor,
      double unitFactor, boolean signal) {
    List<Historyquote> own = stored(id, signal).stream()
        .map(quote -> converted(quote, priceFactor * actionPriceFactor(id, quote.getDate(), asOf), unitFactor))
        .toList();
    if (replaced.isEmpty()) {
      return own;
    }
    Predecessor old = replaced.getFirst();
    LocalDate until = old.until();
    double conversion = splitFactorAfter(old.idSecuritycurrency(), until) / old.unitsPerUnit()
        / splitFactorAfter(id, until);
    List<Historyquote> earlier = assembled(old.idSecuritycurrency(), until, replaced.subList(1, replaced.size()),
        priceFactor * actionPriceFactor(id, until, asOf) * conversion, unitFactor * conversion, signal).stream()
            .filter(quote -> quote.getDate().isBefore(until)).toList();
    LocalDate firstEarlier = earlier.isEmpty() ? until : earlier.getFirst().getDate();
    List<Historyquote> series = new ArrayList<>();
    own.stream().filter(quote -> quote.getDate().isBefore(firstEarlier)).forEach(series::add);
    series.addAll(earlier);
    own.stream().filter(quote -> !quote.getDate().isBefore(until)).forEach(series::add);
    return series;
  }

  /** A new instance, because the stored quote stays in use for the valuation and for other days. */
  private static Historyquote converted(Historyquote stored, double priceFactor, double unitFactor) {
    Historyquote quote = new Historyquote(stored.getIdSecuritycurrency(), stored.getCreateType(), stored.getDate(),
        stored.getClose() * priceFactor);
    quote.setIdHistoryQuote(stored.getIdHistoryQuote());
    quote.setOpen(times(stored.getOpen(), priceFactor));
    quote.setHigh(times(stored.getHigh(), priceFactor));
    quote.setLow(times(stored.getLow(), priceFactor));
    quote.setVolume(stored.getVolume() == null ? null : Math.round(stored.getVolume() / unitFactor));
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
