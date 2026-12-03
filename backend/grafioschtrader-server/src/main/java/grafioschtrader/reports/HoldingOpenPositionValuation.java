package grafioschtrader.reports;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import grafiosch.common.ClientClock;
import grafiosch.exceptions.DataViolationException;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.Transaction;
import grafioschtrader.instrument.CostBasisMethods;
import grafioschtrader.instrument.SecurityCalcService;
import grafioschtrader.instrument.SpinOffContext;
import grafioschtrader.reportviews.DateTransactionCurrencypairMap;
import grafioschtrader.reportviews.performance.SecurityPositionSeries;
import grafioschtrader.reportviews.performance.SecurityPositionSeries.MarginPosition;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.SecurityaccountJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.repository.TradingDaysPlusJpaRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.service.CostBasisMethodService;
import grafioschtrader.types.TransactionType;

/**
 * Values the open position behind the rows of a dashboard movers card: the gain or loss since entry of the units held
 * at a date, at the price the row shows.
 *
 * <p>
 * Only the rows a card actually shows are valued, so the work follows the length of the card and not the size of the
 * tenant. All transactions of the shown instruments are read with one statement. A position is then recalculated per
 * row from its transactions up to the date of the row, because the hypothetical sale that values a direct investment
 * changes the summary it is applied to; a row that appears in both orderings of a branch is valued once.
 * </p>
 *
 * <p>
 * A row stands for an instrument across all portfolios of the tenant or in one portfolio. All security accounts of that
 * scope go into one {@link SecurityPositionSummary}, walked together in calculation order as the watchlist does, so the
 * average cost pool of several accounts and the remaining cost of the hypothetical sale are those of the watchlist and
 * the holdings report. A direct investment is valued with the hypothetical sale without estimated disposal costs; a CFD
 * or forex position by its open contracts, as the position chart does, so opening costs and financing stay out.
 * </p>
 */
@Component
public class HoldingOpenPositionValuation {

  private static final Logger log = LoggerFactory.getLogger(HoldingOpenPositionValuation.class);

  /** Relative difference between recalculated and held units that is still taken as the same position. */
  private static final double UNITS_TOLERANCE = 1e-6;

  /**
   * The position a row stands for.
   *
   * @param idSecuritycurrency the instrument
   * @param idPortfolio        the portfolio, null for all portfolios of the tenant
   */
  public record Group(Integer idSecuritycurrency, Integer idPortfolio) {
  }

  /**
   * One valuation: a position at a date and a price. Equal requests are valued once.
   *
   * @param group        the position
   * @param date         the last transaction date included, compared with the business date {@code tt_date}
   * @param price        the price of the row, on the split basis of the price history
   * @param rate         the rate from the instrument currency into the tenant currency the row already uses
   * @param heldUnits    the net units the holding periods report for the position, which the recalculation must meet
   * @param margin       whether the instrument is a CFD or forex instrument
   */
  public record Request(Group group, LocalDate date, double price, double rate, double heldUnits, boolean margin) {
  }

  /**
   * The open result of one request, unrounded. Either value is null when it cannot be determined.
   *
   * @param gainLossMC gain or loss of the open position in the tenant currency
   * @param baseMC     the base of the percentage in the tenant currency
   */
  public record OpenValue(Double gainLossMC, Double baseMC) {

    static final OpenValue UNKNOWN = new OpenValue(null, null);

    /** Gain or loss in percent of the base, null when either is unknown or the base is zero. */
    public Double percentage() {
      return gainLossMC == null || baseMC == null || baseMC == 0 ? null : gainLossMC / baseMC * 100;
    }
  }

  /** What every valuation of one call shares. */
  private record Shared(Tenant tenant, List<Transaction> transactions, Map<Integer, Integer> portfolioOfAccount,
      Map<Integer, List<Securitysplit>> splits, DateTransactionCurrencypairMap currencyMap,
      CostBasisMethods costBasisMethods) {
  }

  private final SecurityCalcService securityCalcService;
  private final TransactionJpaRepository transactionJpaRepository;
  private final SecurityaccountJpaRepository securityaccountJpaRepository;
  private final SecuritysplitJpaRepository securitysplitJpaRepository;
  private final HistoryquoteJpaRepository historyquoteJpaRepository;
  private final CurrencypairJpaRepository currencypairJpaRepository;
  private final TradingDaysPlusJpaRepository tradingDaysPlusJpaRepository;
  private final CostBasisMethodService costBasisMethodService;

  public HoldingOpenPositionValuation(SecurityCalcService securityCalcService,
      TransactionJpaRepository transactionJpaRepository, SecurityaccountJpaRepository securityaccountJpaRepository,
      SecuritysplitJpaRepository securitysplitJpaRepository, HistoryquoteJpaRepository historyquoteJpaRepository,
      CurrencypairJpaRepository currencypairJpaRepository, TradingDaysPlusJpaRepository tradingDaysPlusJpaRepository,
      CostBasisMethodService costBasisMethodService) {
    this.securityCalcService = securityCalcService;
    this.transactionJpaRepository = transactionJpaRepository;
    this.securityaccountJpaRepository = securityaccountJpaRepository;
    this.securitysplitJpaRepository = securitysplitJpaRepository;
    this.historyquoteJpaRepository = historyquoteJpaRepository;
    this.currencypairJpaRepository = currencypairJpaRepository;
    this.tradingDaysPlusJpaRepository = tradingDaysPlusJpaRepository;
    this.costBasisMethodService = costBasisMethodService;
  }

  /**
   * Values every distinct request.
   *
   * @param tenant   the tenant owning the positions
   * @param requests the valuations a card needs, duplicates allowed
   * @return the open result of each distinct request
   */
  public Map<Request, OpenValue> value(Tenant tenant, Collection<Request> requests) {
    Map<Request, OpenValue> values = new HashMap<>();
    if (requests.isEmpty()) {
      return values;
    }
    Shared shared = load(tenant, requests);
    Map<Group, List<Request>> byGroup = requests.stream().distinct()
        .collect(Collectors.groupingBy(Request::group, LinkedHashMap::new, Collectors.toList()));
    byGroup.forEach((group, groupRequests) -> {
      List<Transaction> transactions = transactionsOf(shared, group);
      SpinOffContext spinOff = securityCalcService.spinOffContext(tenant.getIdTenant(), accountsOf(shared, group));
      groupRequests.forEach(request -> values.put(request, valueOne(shared, transactions, spinOff, request)));
    });
    return values;
  }

  private Shared load(Tenant tenant, Collection<Request> requests) {
    Set<Integer> securities = requests.stream().map(r -> r.group().idSecuritycurrency()).collect(Collectors.toSet());
    List<Transaction> transactions = transactionJpaRepository.findByIdTenantAndSecurities(tenant.getIdTenant(),
        securities);
    Map<Integer, Integer> portfolioOfAccount = new HashMap<>();
    if (requests.stream().anyMatch(r -> r.group().idPortfolio() != null)) {
      securityaccountJpaRepository.getIdSecurityaccountAndIdPortfolioByIdTenant(tenant.getIdTenant())
          .forEach(row -> portfolioOfAccount.put((Integer) row[0], (Integer) row[1]));
    }
    return new Shared(tenant, transactions, portfolioOfAccount,
        securitysplitJpaRepository.getSecuritysplitMapByIdTenant(tenant.getIdTenant()),
        currencyMap(tenant, transactions), costBasisMethodService.forTenant(tenant.getIdTenant()));
  }

  /**
   * The exchange rates of the transaction days, built as the watchlist builds them. The split basis stays the current
   * day, on which the price history lies, also for a valuation at an earlier date.
   */
  private DateTransactionCurrencypairMap currencyMap(Tenant tenant, List<Transaction> transactions) {
    LocalDate today = ClientClock.today();
    boolean foreign = transactions.stream()
        .anyMatch(t -> !tenant.getCurrency().equals(t.getSecurity().getCurrency())
            || t.getCashaccount() != null && !tenant.getCurrency().equals(t.getCashaccount().getCurrency()));
    return foreign
        ? new DateTransactionCurrencypairMap(tenant.getCurrency(), today,
            historyquoteJpaRepository.getHistoryquotesForAllForeignTransactionsByIdTenant(tenant.getIdTenant()),
            currencypairJpaRepository.getAllCurrencypairsByTenantInPortfolioAndAccounts(tenant.getIdTenant()),
            tradingDaysPlusJpaRepository.hasTradingDayBetweenUntilYesterday(today, today), true, today)
        : new DateTransactionCurrencypairMap(tenant.getCurrency(), today, new ArrayList<>(), new ArrayList<>(), false,
            true, today);
  }

  private List<Transaction> transactionsOf(Shared shared, Group group) {
    return shared.transactions().stream()
        .filter(t -> group.idSecuritycurrency().equals(t.getSecurity().getIdSecuritycurrency()))
        .filter(t -> group.idPortfolio() == null
            || group.idPortfolio().equals(shared.portfolioOfAccount().get(t.getIdSecurityaccount())))
        .toList();
  }

  /** The security accounts of the scope for the spin-off allocation; null selects the whole tenant. */
  private Set<Integer> accountsOf(Shared shared, Group group) {
    return group.idPortfolio() == null ? null
        : shared.portfolioOfAccount().entrySet().stream().filter(e -> group.idPortfolio().equals(e.getValue()))
            .map(Map.Entry::getKey).collect(Collectors.toSet());
  }

  /** Recalculates the position up to the date of the request and values it at its price. */
  private OpenValue valueOne(Shared shared, List<Transaction> transactions, SpinOffContext spinOff, Request request) {
    Map<Security, SecurityPositionSummary> summaries = new HashMap<>();
    Map<Integer, Double> openedUnits = new HashMap<>();
    List<MarginPosition> marginPositions = List.of();
    boolean rateMissing = false;
    try {
      for (Transaction transaction : SecurityCalcService.sortForCalculation(transactions)) {
        if (transaction.getTransactionDate().isAfter(request.date())) {
          continue;
        }
        securityCalcService.calcSingleSecurityTransaction(transaction, summaries, shared.splits(),
            shared.tenant().isExcludeDivTax(), shared.currencyMap(), shared.costBasisMethods(), spinOff, false);
        SecurityPositionSummary summary = summaries.get(transaction.getSecurity());
        if (request.margin()) {
          marginPositions = SecurityPositionSeries.marginPositions(
              new ArrayList<>(summary.getTransactionsMarginOpenUnitsMap().values()), openedUnits);
        } else {
          rateMissing |= bookedRateMissing(shared, transaction, summary);
        }
      }
    } catch (DataViolationException dve) {
      log.warn("Open position of security {} in tenant {} is not valued at {}: {}",
          request.group().idSecuritycurrency(), shared.tenant().getIdTenant(), request.date(), dve.getMessage());
      return OpenValue.UNKNOWN;
    }
    SecurityPositionSummary summary = summaries.values().stream()
        .filter(s -> request.group().idSecuritycurrency().equals(s.getSecurity().getIdSecuritycurrency())).findFirst()
        .orElse(null);
    if (summary == null) {
      return unmatched(request, 0);
    }
    return request.margin() ? valueMargin(request, marginPositions)
        : rateMissing ? OpenValue.UNKNOWN : valueDirect(shared, request, summary);
  }

  /**
   * A purchase or sale of a foreign security whose flow carries currency exposure but found no rate for its day. The
   * position calculation then leaves the flow out of the invested capital without failing, so the currency share of
   * the open result would be wrong.
   */
  private boolean bookedRateMissing(Shared shared, Transaction transaction, SecurityPositionSummary summary) {
    return (transaction.getTransactionType() == TransactionType.ACCUMULATE
        || transaction.getTransactionType() == TransactionType.REDUCE)
        && !shared.tenant().getCurrency().equals(transaction.getSecurity().getCurrency())
        && summary.transactionExchangeRate == null;
  }

  private OpenValue valueDirect(Shared shared, Request request, SecurityPositionSummary summary) {
    if (!sameUnits(summary.getUnits(), request.heldUnits())) {
      return unmatched(request, summary.getUnits());
    }
    String currency = summary.getSecurity().getCurrency();
    if (!shared.tenant().getCurrency().equals(currency)
        && shared.currencyMap().getCurrencypairByFromCurrency(currency) == null) {
      // The hypothetical sale reads the current rate of this pair and cannot run without it
      return OpenValue.UNKNOWN;
    }
    securityCalcService.createHypotheticalSellTransaction(summary, request.price(), shared.splits(),
        shared.currencyMap(), null);
    summary.calcMainCurrency(request.rate());
    return new OpenValue(summary.positionGainLossMCUnrounded(), summary.positionCostBaseMC());
  }

  private OpenValue valueMargin(Request request, List<MarginPosition> positions) {
    double units = positions.stream()
        .mapToDouble(p -> (p.shortPosition() ? -1 : 1) * p.openUnits() * p.valuePerPoint()).sum();
    if (!sameUnits(units, request.heldUnits())) {
      return unmatched(request, units);
    }
    double result = positions.stream().mapToDouble(p -> p.openResult(request.price())).sum();
    double entry = positions.stream().mapToDouble(MarginPosition::entry).sum();
    return new OpenValue(result * request.rate(), entry * request.rate());
  }

  private boolean sameUnits(double recalculated, double held) {
    return Math.abs(recalculated - held) <= UNITS_TOLERANCE * Math.max(1, Math.abs(held));
  }

  /** The transactions do not lead to the units the holding periods report, so no open result is shown. */
  private OpenValue unmatched(Request request, double recalculated) {
    log.warn("Open position of security {} (portfolio {}) at {}: transactions give {} units, holdings report {}",
        request.group().idSecuritycurrency(), Objects.toString(request.group().idPortfolio(), "all"), request.date(),
        recalculated, request.heldUnits());
    return OpenValue.UNKNOWN;
  }
}
