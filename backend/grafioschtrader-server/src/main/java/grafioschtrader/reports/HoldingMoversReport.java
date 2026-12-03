package grafioschtrader.reports;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.ToDoubleFunction;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;

import grafiosch.common.ClientClock;
import grafiosch.common.DataHelper;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.dto.IHeldInstrumentIntraday;
import grafioschtrader.dto.ISecuritycurrencyIdDateClose;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.TradingDaysPlus;
import grafioschtrader.reports.HoldingOpenPositionValuation.Group;
import grafioschtrader.reports.HoldingOpenPositionValuation.OpenValue;
import grafioschtrader.reports.HoldingOpenPositionValuation.Request;
import grafioschtrader.reportviews.dashboard.HoldingMoversPayload.Branch;
import grafioschtrader.reportviews.dashboard.HoldingMoversPayload.BranchType;
import grafioschtrader.reportviews.dashboard.HoldingMoversPayload.Movers;
import grafioschtrader.reportviews.dashboard.HoldingMoversPayload.PositionDirection;
import grafioschtrader.reportviews.dashboard.HoldingMoversPayload.Row;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.HoldSecurityaccountSecurityJpaRepository;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.repository.TradingDaysMinusJpaRepository;
import grafioschtrader.repository.TradingDaysPlusJpaRepository;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.SpecialInvestmentInstruments;

/**
 * Ranks the positions a tenant holds by how far they moved over a single session, and adds to every shown row the gain
 * or loss of the open position since entry.
 *
 * <p>
 * The ranking is read from {@code hold_securityaccount_security}, so no transaction is replayed for it: what the move of
 * a position needs is its size, and that is what the holding periods record, for CFD and forex positions including the
 * value per point. A row stands for an instrument across all portfolios, where long and short holdings net out, or for
 * an instrument in one portfolio. The move is shown from the side of the net position, so a falling price is a gain of
 * a short position. Prices come from the closing history and, for the intraday branch, from the last snapshot a
 * connector delivered. The report never fetches a price - a dashboard read has no business reaching out to a quote
 * provider - so the intraday branch states how old its snapshot is instead of presenting it as current.
 * </p>
 *
 * <p>
 * Where a market was shut or a quote had not arrived, the closing lookup yields the newest price at or before the date.
 * That keeps the instrument in the ranking, but its move then spans more than the branch does, so the row carries the
 * dates actually used and is marked as a substitute rather than counted as a one-session move.
 * </p>
 *
 * <p>
 * Only once both rankings of every branch are cut to their length are the open positions of the remaining rows valued,
 * by {@link HoldingOpenPositionValuation}, which replays the transactions of exactly those positions.
 * </p>
 */
@Component
public class HoldingMoversReport {

  /** Which end of the ranking a card shows. A move of exactly zero belongs to neither end. */
  public enum Direction {
    WINNERS, LOSERS
  }

  /** No market holds a session on the current day - an ordinary weekend or holiday, not a fault. */
  private static final String REASON_NO_SESSION_TODAY = "DASHBOARD_MOVERS_NO_SESSION_TODAY";

  /** The trading calendar does not reach back far enough to name the two sessions a closing branch compares. */
  private static final String REASON_NO_CALENDAR = "DASHBOARD_MOVERS_NO_SESSION";

  private final HoldSecurityaccountSecurityJpaRepository holdRepository;
  private final HistoryquoteJpaRepository historyquoteJpaRepository;
  private final TradingDaysPlusJpaRepository tradingDaysPlusJpaRepository;
  private final TradingDaysMinusJpaRepository tradingDaysMinusJpaRepository;
  private final TenantJpaRepository tenantJpaRepository;
  private final HoldingOpenPositionValuation openPositionValuation;
  private final GlobalparametersService globalparametersService;

  public HoldingMoversReport(HoldSecurityaccountSecurityJpaRepository holdRepository,
      HistoryquoteJpaRepository historyquoteJpaRepository, TradingDaysPlusJpaRepository tradingDaysPlusJpaRepository,
      TradingDaysMinusJpaRepository tradingDaysMinusJpaRepository, TenantJpaRepository tenantJpaRepository,
      HoldingOpenPositionValuation openPositionValuation, GlobalparametersService globalparametersService) {
    this.holdRepository = holdRepository;
    this.historyquoteJpaRepository = historyquoteJpaRepository;
    this.tradingDaysPlusJpaRepository = tradingDaysPlusJpaRepository;
    this.tradingDaysMinusJpaRepository = tradingDaysMinusJpaRepository;
    this.tenantJpaRepository = tenantJpaRepository;
    this.openPositionValuation = openPositionValuation;
    this.globalparametersService = globalparametersService;
  }

  /**
   * A position of the ranking: an instrument across all portfolios or in one portfolio, read once per date.
   *
   * @param idPortfolio   the portfolio, null when the rows of all portfolios were netted
   * @param portfolioName its name, null when netted
   * @param units         split adjusted net units, with the value per point for a margin instrument
   */
  private record Position(Integer idSecuritycurrency, Integer idPortfolio, String portfolioName, String name,
      String currency, Integer idStockexchange, boolean margin, double units, Integer idCurrencypairTenant,
      Double sLast, Double sChangePercentage, LocalDateTime sTimestamp) {

    Position withUnits(double addedUnits) {
      return new Position(idSecuritycurrency, idPortfolio, portfolioName, name, currency, idStockexchange, margin,
          units + addedUnits, idCurrencypairTenant, sLast, sChangePercentage, sTimestamp);
    }
  }

  /**
   * A position with its move, before rounding. Ranking, filtering and the cut to length work on these values.
   *
   * @param holdingDate the date whose holdings and transactions the row stands for
   */
  private record Candidate(Position position, double price, double previousPrice, double rate, LocalDate usedDate,
      LocalDate usedPreviousDate, boolean substitute, LocalDate holdingDate, double changePercentage,
      double amountMC) {

    Request request() {
      return new Request(new Group(position.idSecuritycurrency(), position.idPortfolio()), holdingDate, price, rate,
          position.units(), position.margin());
    }
  }

  /** A branch whose rankings are cut to length but whose rows are not valued yet. */
  private record RankedBranch(BranchType type, LocalDate date, LocalDate previousDate, LocalDateTime asOf,
      int rankedCount, int substituteCount, int omittedCount, String reasonKey, List<Candidate> byPercentage,
      List<Candidate> byAmount) {
  }

  /** Everything one call needs to look up twice, so three branches over overlapping holdings cost one read each. */
  private final class Context {
    private final Integer idTenant;
    private final boolean groupByPortfolio;
    private final Map<LocalDate, List<Position>> holdings = new HashMap<>();
    private final Map<LocalDate, Map<Integer, ISecuritycurrencyIdDateClose>> closes = new HashMap<>();
    private final Set<Integer> ids = new LinkedHashSet<>();

    private Context(Integer idTenant, boolean groupByPortfolio) {
      this.idTenant = idTenant;
      this.groupByPortfolio = groupByPortfolio;
    }

    /** Held positions at a date, read once per date because the three branches largely overlap. */
    private List<Position> held(LocalDate date) {
      return holdings.computeIfAbsent(date, key -> {
        List<Position> read = positions(holdRepository.getHeldInstrumentsWithIntradayByTenant(idTenant, key),
            groupByPortfolio);
        read.forEach(position -> {
          ids.add(position.idSecuritycurrency());
          if (position.idCurrencypairTenant() != null) {
            ids.add(position.idCurrencypairTenant());
          }
        });
        return read;
      });
    }

    /**
     * Closing prices of every instrument and currency pair the whole call may need, in one statement per date. The
     * query takes the newest price at or before the date, so a shut market yields an older price rather than no row.
     */
    private Map<Integer, ISecuritycurrencyIdDateClose> closes(LocalDate date) {
      if (date == null || ids.isEmpty()) {
        return Map.of();
      }
      return closes.computeIfAbsent(date, key -> {
        Map<Integer, ISecuritycurrencyIdDateClose> byId = new HashMap<>();
        historyquoteJpaRepository.getIdDateCloseByIdsAndDate(new ArrayList<>(ids), key)
            .forEach(close -> byId.put(close.getIdSecuritycurrency(), close));
        return byId;
      });
    }
  }

  /**
   * Builds one card: three branches, each ranked twice, over the positions held at the branch date.
   *
   * @param idTenant         the tenant whose holdings are ranked; all of its portfolios are included
   * @param topN             rows per ordering per branch, across all portfolios when they are separated
   * @param chosenDate       session of the third branch. A date that is not a trading day, or one after the last
   *                         completed session, is moved back to the nearest session at or before it; null selects the
   *                         session before the last one
   * @param direction        whether the card shows the top or the bottom of the ranking
   * @param groupByPortfolio true for one row per instrument and portfolio, false to net an instrument across all
   *                         portfolios
   * @return the card payload, with every amount in the tenant currency
   */
  public Movers getMovers(Integer idTenant, int topN, LocalDate chosenDate, Direction direction,
      boolean groupByPortfolio) {
    Tenant tenant = tenantJpaRepository.getReferenceById(idTenant);
    LocalDate today = ClientClock.today();
    LocalDate lastSession = sessionBefore(today);
    LocalDate chosen = chosenDate == null ? sessionBefore(lastSession) : sessionAtOrBefore(chosenDate);
    if (chosen != null && lastSession != null && chosen.isAfter(lastSession)) {
      chosen = lastSession;
    }

    Context context = new Context(idTenant, groupByPortfolio);
    // Read every population first, so the closing lookups below cover all three branches with one query per date.
    Stream.of(today, lastSession, chosen).filter(Objects::nonNull).distinct().forEach(context::held);

    List<RankedBranch> ranked = new ArrayList<>();
    ranked.add(intradayBranch(context, topN, direction, today, lastSession));
    ranked.add(
        closingBranch(context, topN, direction, BranchType.LAST_TRADING_DAY, lastSession, sessionBefore(lastSession)));
    ranked.add(closingBranch(context, topN, direction, BranchType.CHOSEN_DATE, chosen, sessionBefore(chosen)));

    Map<Request, OpenValue> openValues = openPositionValuation.value(tenant, ranked.stream()
        .flatMap(b -> Stream.concat(b.byPercentage().stream(), b.byAmount().stream())).map(Candidate::request)
        .toList());
    int precision = globalparametersService.getPrecisionForCurrency(tenant.getCurrency());
    List<Branch> branches = ranked.stream().map(b -> new Branch(b.type(), b.date(), b.previousDate(), b.asOf(),
        b.rankedCount(), b.substituteCount(), b.omittedCount(), b.reasonKey(),
        output(b.byPercentage(), openValues, precision), output(b.byAmount(), openValues, precision))).toList();
    return new Movers(tenant.getCurrency(), topN, groupByPortfolio, branches);
  }

  /**
   * Copies the rows of the holdings query into positions. Without separation the rows of an instrument are netted
   * across its portfolios, and an instrument whose long and short holdings cancel out is dropped rather than ranked as
   * an unchanged position.
   */
  private static List<Position> positions(List<IHeldInstrumentIntraday> rows, boolean groupByPortfolio) {
    Map<Integer, Position> netted = new LinkedHashMap<>();
    List<Position> positions = new ArrayList<>();
    for (IHeldInstrumentIntraday row : rows) {
      Position position = new Position(row.getIdSecuritycurrency(), groupByPortfolio ? row.getIdPortfolio() : null,
          groupByPortfolio ? row.getPortfolioName() : null, row.getName(), row.getCurrency(), row.getIdStockexchange(),
          isMargin(row.getSpecInvestInstrument()), row.getUnits(), row.getIdCurrencypairTenant(), row.getSLast(),
          row.getSChangePercentage(), row.getSTimestamp());
      if (groupByPortfolio) {
        positions.add(position);
      } else {
        netted.merge(position.idSecuritycurrency(), position, (a, b) -> a.withUnits(b.units()));
      }
    }
    if (!groupByPortfolio) {
      netted.values().stream().filter(p -> DataBusinessHelper.round(p.units()) != 0d).forEach(positions::add);
    }
    return positions;
  }

  private static boolean isMargin(Integer specInvestInstrument) {
    return specInvestInstrument != null
        && (specInvestInstrument == SpecialInvestmentInstruments.CFD.getValue().intValue()
            || specInvestInstrument == SpecialInvestmentInstruments.FOREX.getValue().intValue());
  }

  /** Latest session at or before a date, or null when the calendar does not reach back that far. */
  private LocalDate sessionAtOrBefore(LocalDate date) {
    return date == null ? null : sessionBefore(date.plusDays(1));
  }

  /** Latest session strictly before a date, the closing boundary the end-of-day reports already use. */
  private LocalDate sessionBefore(LocalDate date) {
    if (date == null) {
      return null;
    }
    TradingDaysPlus session = tradingDaysPlusJpaRepository.findTopByTradingDateLessThanOrderByTradingDateDesc(date);
    return session == null ? null : session.getTradingDate();
  }

  /**
   * Builds the branch covering the current day, from whatever intraday snapshot the application holds.
   *
   * <p>
   * A position only belongs here when its market actually holds a session today. Outside a session the connectors keep
   * reporting the last completed one - the intraday update runs every calendar day and knows nothing about the trading
   * calendar - so without this gate a Sunday would show the previous Friday twice, once labelled Intraday and once as
   * the last trading day. {@code trading_days_plus} contains weekdays only, so its single lookup settles every weekend
   * and global holiday before any exchange is consulted.
   * </p>
   *
   * <p>
   * A snapshot older than today is kept but marked: dropping it would shorten the list on exactly those instruments
   * whose data is worst, and say nothing about why.
   * </p>
   */
  private RankedBranch intradayBranch(Context context, int topN, Direction direction, LocalDate today,
      LocalDate lastSession) {
    List<Position> held = context.held(today);
    if (!tradingDaysPlusJpaRepository.existsById(today)) {
      return new RankedBranch(BranchType.INTRADAY, null, null, null, 0, 0, held.size(), REASON_NO_SESSION_TODAY,
          List.of(), List.of());
    }
    Set<Integer> shut = exchangesWithoutSession(held, today);
    Map<Integer, ISecuritycurrencyIdDateClose> rates = context.closes(today);
    Map<Integer, ISecuritycurrencyIdDateClose> previousCloses = context.closes(lastSession);

    List<Candidate> rows = new ArrayList<>();
    int omitted = 0;
    for (Position position : held) {
      Double rate = rateFor(position, rates);
      Double previous = position.idStockexchange() == null || shut.contains(position.idStockexchange()) ? null
          : previousPrice(position, previousCloses);
      if (position.sLast() == null || previous == null || previous == 0d || rate == null) {
        omitted++;
        continue;
      }
      LocalDateTime snapshot = position.sTimestamp();
      boolean stale = snapshot == null || !snapshot.toLocalDate().isEqual(today);
      rows.add(candidate(position, position.sLast(), previous, rate,
          snapshot == null ? null : snapshot.toLocalDate(), null, stale, today));
    }
    LocalDateTime asOf = held.stream().map(Position::sTimestamp).filter(Objects::nonNull)
        .min(LocalDateTime::compareTo).orElse(null);
    return branch(BranchType.INTRADAY, null, null, asOf, rows, omitted, topN, direction);
  }

  /** Builds a branch comparing two closing prices. A null date means the calendar does not reach that session. */
  private RankedBranch closingBranch(Context context, int topN, Direction direction, BranchType type, LocalDate date,
      LocalDate previousDate) {
    if (date == null || previousDate == null) {
      return new RankedBranch(type, date, previousDate, null, 0, 0, 0, REASON_NO_CALENDAR, List.of(), List.of());
    }
    List<Position> held = context.held(date);
    Map<Integer, ISecuritycurrencyIdDateClose> closes = context.closes(date);
    Map<Integer, ISecuritycurrencyIdDateClose> previousCloses = context.closes(previousDate);

    List<Candidate> rows = new ArrayList<>();
    int omitted = 0;
    for (Position position : held) {
      ISecuritycurrencyIdDateClose close = closes.get(position.idSecuritycurrency());
      ISecuritycurrencyIdDateClose previous = previousCloses.get(position.idSecuritycurrency());
      Double rate = rateFor(position, closes);
      if (close == null || previous == null || previous.getClose() == 0d || rate == null
          || close.getDate().equals(previous.getDate())) {
        omitted++;
        continue;
      }
      boolean substitute = !close.getDate().equals(date) || !previous.getDate().equals(previousDate);
      rows.add(candidate(position, close.getClose(), previous.getClose(), rate, close.getDate(), previous.getDate(),
          substitute, date));
    }
    return branch(type, date, previousDate, null, rows, omitted, topN, direction);
  }

  /** Of the exchanges behind a population, the ones holding no session on a date. Empty when they all trade. */
  private Set<Integer> exchangesWithoutSession(List<Position> held, LocalDate date) {
    List<Integer> exchanges = held.stream().map(Position::idStockexchange).filter(Objects::nonNull).distinct()
        .toList();
    return exchanges.isEmpty() ? Set.of()
        : new HashSet<>(tradingDaysMinusJpaRepository.getIdStockexchangeWithoutSessionOnDate(exchanges, date));
  }

  /**
   * The price an intraday snapshot moved away from.
   *
   * <p>
   * It is derived from the change the connector reports, never read from {@code s_prev_close}: a third of the
   * connectors never write that column, and nothing clears a field a connector omits, so it drifts further from the
   * last price with every tick. Deriving it here also keeps the price move of a long position the connector's own
   * figure, the one the watchlist already shows. When a connector reports no change at all, the last completed
   * session's close stands in - the same fallback the watchlist uses.
   * </p>
   */
  private Double previousPrice(Position position, Map<Integer, ISecuritycurrencyIdDateClose> previousCloses) {
    Double last = position.sLast();
    Double changePercentage = position.sChangePercentage();
    if (last != null && changePercentage != null && changePercentage != -100d) {
      return last / (1 + changePercentage / 100);
    }
    ISecuritycurrencyIdDateClose close = previousCloses.get(position.idSecuritycurrency());
    return close == null ? null : close.getClose();
  }

  /** Rate from the instrument currency to the tenant currency; one when the instrument already is in that currency. */
  private Double rateFor(Position position, Map<Integer, ISecuritycurrencyIdDateClose> closes) {
    if (position.idCurrencypairTenant() == null) {
      return 1d;
    }
    ISecuritycurrencyIdDateClose rate = closes.get(position.idCurrencypairTenant());
    return rate == null ? null : rate.getClose();
  }

  /**
   * Turns one held position and its two prices into a ranked row. The percentage is seen from the net position, so
   * both figures of the move always carry the same sign.
   */
  private Candidate candidate(Position position, double price, double previousPrice, double rate,
      LocalDate usedDate, LocalDate usedPreviousDate, boolean substitute, LocalDate holdingDate) {
    double changePercentage = Math.signum(position.units()) * (price / previousPrice - 1) * 100;
    double amountMC = position.units() * (price - previousPrice) * rate;
    return new Candidate(position, price, previousPrice, rate, usedDate, usedPreviousDate, substitute, holdingDate,
        changePercentage, amountMC);
  }

  /** Orders the rows of a branch twice and cuts both orderings to the requested length. */
  private RankedBranch branch(BranchType type, LocalDate date, LocalDate previousDate, LocalDateTime asOf,
      List<Candidate> rows, int omitted, int topN, Direction direction) {
    int substitutes = (int) rows.stream().filter(Candidate::substitute).count();
    return new RankedBranch(type, date, previousDate, asOf, rows.size(), substitutes, omitted, null,
        rank(rows, Candidate::changePercentage, topN, direction), rank(rows, Candidate::amountMC, topN, direction));
  }

  /**
   * Keeps the rows that moved in the direction of the card and returns the most extreme of them. Ties break by
   * instrument and then by portfolio, so the same data always produces the same list.
   */
  private List<Candidate> rank(List<Candidate> rows, ToDoubleFunction<Candidate> key, int topN,
      Direction direction) {
    boolean winners = direction == Direction.WINNERS;
    Comparator<Candidate> byKey = Comparator.comparingDouble(key);
    return rows.stream().filter(row -> winners ? key.applyAsDouble(row) > 0 : key.applyAsDouble(row) < 0)
        .sorted((winners ? byKey.reversed() : byKey)
            .thenComparing(row -> row.position().idSecuritycurrency(),
                Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(row -> row.position().idPortfolio(), Comparator.nullsLast(Comparator.naturalOrder())))
        .limit(topN).toList();
  }

  private List<Row> output(List<Candidate> candidates, Map<Request, OpenValue> openValues, int precision) {
    return candidates.stream().map(c -> roundedOutput(c, openValues.get(c.request()), precision)).toList();
  }

  /** Rounds only after filtering and ranking, preserving the order of moves that display the same figure. */
  private Row roundedOutput(Candidate candidate, OpenValue open, int precision) {
    Position position = candidate.position();
    Double openGainLossMC = open == null || open.gainLossMC() == null ? null
        : DataHelper.round(open.gainLossMC(), precision);
    Double openPercentage = open == null ? null : open.percentage();
    return new Row(position.idSecuritycurrency(), position.idPortfolio(), position.portfolioName(), position.name(),
        position.currency(), position.units(),
        position.units() < 0 ? PositionDirection.SHORT : PositionDirection.LONG, position.margin(),
        candidate.price(), candidate.previousPrice(), DataBusinessHelper.roundPercentage(candidate.changePercentage()),
        DataHelper.round(candidate.amountMC(), precision), openGainLossMC,
        openPercentage == null ? null : DataBusinessHelper.roundPercentage(openPercentage), candidate.usedDate(),
        candidate.usedPreviousDate(), candidate.substitute());
  }
}
