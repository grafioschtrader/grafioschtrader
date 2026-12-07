package grafioschtrader.reports;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.Supplier;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;

import org.apache.commons.collections4.map.PassiveExpiringMap;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import grafiosch.BaseConstants;
import grafiosch.common.ClientClock;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.common.ReturnSeries;
import grafioschtrader.common.ReturnSeries.Convention;
import grafioschtrader.common.ReturnSeries.ValuationPoint;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.TradingDaysPlus;
import grafioschtrader.entities.Transaction;
import grafioschtrader.reports.BenchmarkSeriesLoader.LoadedBenchmark;
import grafioschtrader.reportviews.DateTransactionCurrencypairMap;
import grafioschtrader.reportviews.dashboard.LastSessionsPerformancePayload.LastSessions;
import grafioschtrader.reportviews.dashboard.LastSessionsPerformancePayload.Session;
import grafioschtrader.reportviews.performance.BenchmarkSeries;
import grafioschtrader.reportviews.performance.FirstAndMissingTradingDays;
import grafioschtrader.reportviews.performance.IDailyExternalFlow;
import grafioschtrader.reportviews.performance.IPeriodHolding;
import grafioschtrader.reportviews.performance.PerformancePeriod;
import grafioschtrader.reportviews.performance.PerformancePeriodMetrics;
import grafioschtrader.reportviews.performance.PeriodHoldingAndDiff;
import grafioschtrader.reportviews.performance.ValuationPoints;
import grafioschtrader.reportviews.performance.WeekYear;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.HoldCashaccountDepositJpaRepository;
import grafioschtrader.repository.HoldSecurityaccountSecurityJpaRepository;
import grafioschtrader.repository.PortfolioJpaRepository;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.repository.TradingDaysPlusJpaRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.service.PerformanceBenchmarkService;
import grafioschtrader.service.PerformanceBenchmarkService.ResolvedBenchmark;
import grafioschtrader.service.RiskFreeRateService;

/**
 * Service component responsible for generating period performance reports for portfolios and tenants.
 *
 * <p>
 * This class provides comprehensive performance analysis by calculating trading day availability, missing quote
 * detection, and period-based performance metrics. It supports both tenant-level (across all portfolios) and individual
 * portfolio performance reporting.
 * </p>
 *
 * <p>
 * <strong>Key Features:</strong>
 * </p>
 * <ul>
 * <li>Trading day validation and missing quote detection</li>
 * <li>Period performance calculation with weekly or yearly aggregation</li>
 * <li>Holiday and non-trading day handling</li>
 * <li>Multi-currency support with automatic conversion</li>
 * <li>Caching of trading day metadata for improved performance</li>
 * </ul>
 *
 * *
 * <p>
 * Missing quote days are particularly important for performance calculations as they represent gaps in the price
 * history of held securities. These days are identified by analyzing the quote availability for all securities held
 * across portfolios within a tenant or specific portfolio.
 * </p>
 *
 * <p>
 * <strong>Performance Optimization:</strong>
 * </p>
 * <p>
 * The class employs a passive expiring cache with a 2-minute TTL to store FirstAndMissingTradingDays objects, reducing
 * database queries for frequently accessed trading day information.
 * </p>
 *
 */
@Component
public class PerformanceReport {
  private static final String DATE_FROM_FIELD_MSG = "date.from";
  private static final String DATE_TO_FIELD_MSG = "date.to";
  private static final String PERIOD_SPLIT = "period.split";

  /** Not two sessions with complete prices exist, so no change can be formed at all. */
  private static final String REASON_NO_USABLE_SESSION = "DASHBOARD_LAST_SESSIONS_NO_SESSION";

  /** The sessions exist, but the client held nothing over them; an account that has not started yet. */
  private static final String REASON_NO_HOLDINGS = "DASHBOARD_LAST_SESSIONS_NO_HOLDINGS";

  /**
   * Trading days the card searches for usable sessions beyond the number it asks for, counted back from the latest
   * possible trading day. With a position still open after the end of its security every later day is blocked; an
   * unbounded search would walk back months and present those sessions as the last ones.
   */
  static final int LAST_SESSIONS_SEARCH_TRADING_DAYS = 20;

  /**
   * Blocked trading days in a row up to the latest possible trading day from which the card names the gap. A single
   * blocked yesterday is the usual state before the morning price load and must not raise it.
   */
  static final int LAST_SESSIONS_UNVALUED_NOTICE_DAYS = 3;

  @Autowired
  private HoldSecurityaccountSecurityJpaRepository holdSecurityaccountSecurityRepository;

  @Autowired
  private TradingDaysPlusJpaRepository tradingDaysPlusJpaRepository;

  @Autowired
  private PortfolioJpaRepository portfolioJpaRepository;

  @Autowired
  private TenantJpaRepository tenantJpaRepository;

  @Autowired
  private HoldCashaccountDepositJpaRepository holdCashaccountDepositJpaRepository;

  @Autowired
  private TransactionJpaRepository transactionJpaRepository;

  @Autowired
  private HistoryquoteJpaRepository historyquoteJpaRepository;

  @Autowired
  private CurrencypairJpaRepository currencypairJpaRepository;

  @Autowired
  private PerformanceBenchmarkService performanceBenchmarkService;

  @Autowired
  private BenchmarkSeriesLoader benchmarkSeriesLoader;

  @Autowired
  private RiskFreeRateService riskFreeRateService;

  @Autowired
  private PeriodHoldingsLoader periodHoldingsLoader;

  /**
   * Cache for trading day metadata with 2-minute expiration to improve performance. Maps portfolio/tenant keys to their
   * corresponding trading day information.
   */
  PassiveExpiringMap<PortfolioOrTenantKey, FirstAndMissingTradingDays> firstAndMissingTradingDaysMap = new PassiveExpiringMap<>(
      120_000);

  /**
   * Retrieves trading day metadata for the current user's tenant.
   *
   * <p>
   * This convenience method extracts the tenant ID from the current security context and delegates to the parameterized
   * version. It's commonly used in web controllers where the tenant context is implicit.
   * </p>
   *
   * @return trading day metadata for the current tenant
   */
  public FirstAndMissingTradingDays getFirstAndMissingTradingDaysByTenant()
      throws InterruptedException, ExecutionException {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return getFirstAndMissingTradingDaysByTenant(user.getIdTenant(), ClientClock.today());
  }

  /**
   * Retrieves trading day metadata for a specific tenant with caching and concurrent data loading.
   *
   * <p>
   * Aggregates trading day information across all portfolios within the tenant, including the earliest trading day,
   * missing quote days, and holiday information. Uses CompletableFuture for concurrent data loading from multiple
   * sources.
   * </p>
   *
   * @param idTenant the tenant identifier
   * @return comprehensive trading day metadata for the tenant
   */
  public FirstAndMissingTradingDays getFirstAndMissingTradingDaysByTenant(Integer idTenant, LocalDate today)
      throws InterruptedException, ExecutionException {

    PortfolioOrTenantKey portfolioOrTenantKey = new PortfolioOrTenantKey(idTenant, PortfolioTentant.Tenant, today);
    FirstAndMissingTradingDays firstAndMissingTradingDays = firstAndMissingTradingDaysMap.get(portfolioOrTenantKey);
    if (firstAndMissingTradingDays == null) {
      final CompletableFuture<LocalDate> firstEverHoldDayCF = CompletableFuture
          .supplyAsync(() -> holdSecurityaccountSecurityRepository.findByIdTenantMinFromHoldDate(idTenant));
      final CompletableFuture<LocalDate> zeroBaseDayCF = CompletableFuture
          .supplyAsync(() -> holdSecurityaccountSecurityRepository.getZeroBaseDateByTenant(idTenant));
      final CompletableFuture<Set<LocalDate>> combinedHolidayOfHoldingsCF = CompletableFuture
          .supplyAsync(() -> holdSecurityaccountSecurityRepository.getCombinedHolidayOfHoldingsByTenant(idTenant));
      return getFirstAndMissingTradingDays(portfolioOrTenantKey, idTenant, null, firstEverHoldDayCF, zeroBaseDayCF,
          () -> holdSecurityaccountSecurityRepository.getMissingsQuoteDaysByTenant(idTenant),
          combinedHolidayOfHoldingsCF);
    } else {
      return firstAndMissingTradingDays;
    }
  }

  /**
   * Retrieves trading day metadata for a specific portfolio with security validation.
   *
   * <p>
   * Provides detailed trading day analysis for an individual portfolio. Enforces tenant-based access control to ensure
   * users can only access portfolios within their tenant scope.
   * </p>
   *
   * @param idPortfolio the portfolio identifier
   * @return trading day metadata specific to the portfolio
   * @throws SecurityException if the portfolio doesn't belong to the current user's tenant
   */
  public FirstAndMissingTradingDays getFirstAndMissingTradingDaysByPortfolio(Integer idPortfolio)
      throws InterruptedException, ExecutionException {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return getFirstAndMissingTradingDaysByPortfolio(user.getIdTenant(), idPortfolio);
  }

  /**
   * Same as {@link #getFirstAndMissingTradingDaysByPortfolio(Integer)} with the tenant passed in rather than read from
   * the security context, for a caller that already holds the user.
   *
   * @param idTenant    tenant the portfolio has to belong to
   * @param idPortfolio the portfolio identifier
   * @return trading day metadata specific to the portfolio
   * @throws SecurityException if the portfolio does not belong to that tenant
   */
  public FirstAndMissingTradingDays getFirstAndMissingTradingDaysByPortfolio(Integer idTenant, Integer idPortfolio)
      throws InterruptedException, ExecutionException {
    return getFirstAndMissingTradingDaysByPortfolio(idTenant, idPortfolio, ClientClock.today());
  }

  /** Trading calendar for a caller with an explicit tenant and calendar day. */
  public FirstAndMissingTradingDays getFirstAndMissingTradingDaysByPortfolio(Integer idTenant, Integer idPortfolio,
      LocalDate today) throws InterruptedException, ExecutionException {
    Portfolio portfolio = portfolioJpaRepository.findByIdTenantAndIdPortfolio(idTenant, idPortfolio);
    if (portfolio != null) {
      PortfolioOrTenantKey portfolioOrTenantKey = new PortfolioOrTenantKey(idPortfolio, PortfolioTentant.Portfolio,
          today);
      FirstAndMissingTradingDays firstAndMissingTradingDays = firstAndMissingTradingDaysMap.get(portfolioOrTenantKey);
      if (firstAndMissingTradingDays == null) {
        final CompletableFuture<LocalDate> firstEverHoldDayCF = CompletableFuture
            .supplyAsync(() -> holdSecurityaccountSecurityRepository.findByIdPortfolioMinFromHoldDate(idPortfolio));
        final CompletableFuture<LocalDate> zeroBaseDayCF = CompletableFuture
            .supplyAsync(() -> holdSecurityaccountSecurityRepository.getZeroBaseDateByPortfolio(idPortfolio));
        final CompletableFuture<Set<LocalDate>> combinedHolidayOfHoldingsCF = CompletableFuture.supplyAsync(
            () -> holdSecurityaccountSecurityRepository.getCombinedHolidayOfHoldingsByPortfolio(idPortfolio));
        return getFirstAndMissingTradingDays(portfolioOrTenantKey, idTenant, idPortfolio, firstEverHoldDayCF,
            zeroBaseDayCF, () -> holdSecurityaccountSecurityRepository.getMissingsQuoteDaysByPortfolio(idPortfolio),
            combinedHolidayOfHoldingsCF);
      } else {
        return firstAndMissingTradingDays;
      }
    } else {
      throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
    }
  }

  /**
   * Orchestrates concurrent loading and combination of trading day metadata from multiple sources.
   *
   * <p>
   * Combines data from holdings history, global holidays, security-specific holidays, the days the report cannot value
   * and trading calendar information. Results are automatically cached for future use.
   * </p>
   *
   * <p>
   * The days the report cannot value are the gaps of the stored daily totals in {@code hold_daily_total}, which are
   * copies of the report's own period holdings, see {@link PeriodHoldingsLoader#loadUnvaluedTradingDays}. They need
   * the holidays, which are therefore awaited first. A scope the task has never computed falls back to the query of
   * missing quote days.
   * </p>
   *
   * @param portfolioOrTenantKey        cache key for portfolio or tenant-level data
   * @param idTenant                    the tenant, also the owner of the portfolio
   * @param idPortfolio                 the portfolio, or null for the tenant
   * @param firstEverHoldDayCF          CompletableFuture providing the day the first security position was opened
   * @param zeroBaseDayCF               CompletableFuture providing the last trading day before that first holding
   * @param missingQuoteDaysFallback    supplies the days with missing quotes for a scope without stored daily totals
   * @param combinedHolidayOfHoldingsCF CompletableFuture providing holidays affecting holdings
   * @return comprehensive trading day metadata
   * @throws InterruptedException if concurrent operations are interrupted
   * @throws ExecutionException   if data retrieval operations fail
   */
  private FirstAndMissingTradingDays getFirstAndMissingTradingDays(PortfolioOrTenantKey portfolioOrTenantKey,
      Integer idTenant, Integer idPortfolio, final CompletableFuture<LocalDate> firstEverHoldDayCF,
      final CompletableFuture<LocalDate> zeroBaseDayCF, Supplier<Set<LocalDate>> missingQuoteDaysFallback,
      final CompletableFuture<Set<LocalDate>> combinedHolidayOfHoldingsCF)
      throws InterruptedException, ExecutionException {
    int actYear = portfolioOrTenantKey.today.getYear();
    LocalDate fromDate = LocalDate.of(actYear - 1, 1, 1);
    LocalDate toDate = LocalDate.of(actYear - 1, 12, 31);
    final CompletableFuture<Set<LocalDate>> globalHolidaysCF = CompletableFuture
        .supplyAsync(() -> tradingDaysPlusJpaRepository.getGlobalHolidays());
    final CompletableFuture<List<TradingDaysPlus>> tradingDaysOfLastYearCF = CompletableFuture.supplyAsync(
        () -> tradingDaysPlusJpaRepository.findByTradingDateBetweenOrderByTradingDateDesc(fromDate, toDate));
    LocalDate firstEverHoldDay = firstEverHoldDayCF.get();
    LocalDate zeroBaseDay = zeroBaseDayCF.get();
    Set<LocalDate> globalHolidays = globalHolidaysCF.get();
    Set<LocalDate> combinedHolidayOfHoldings = combinedHolidayOfHoldingsCF.get();
    Set<LocalDate> holidays = new HashSet<>(combinedHolidayOfHoldings);
    holidays.addAll(globalHolidays);
    Set<LocalDate> missingQuoteDays = periodHoldingsLoader.loadUnvaluedTradingDays(idTenant, idPortfolio,
        zeroBaseDay != null ? zeroBaseDay : firstEverHoldDay, portfolioOrTenantKey.today, holidays);
    if (missingQuoteDays == null) {
      missingQuoteDays = missingQuoteDaysFallback.get();
    }
    FirstAndMissingTradingDays firstAndMissingTradingDays = combineFirstAndMissingTradingDays(firstEverHoldDay,
        zeroBaseDay, globalHolidays, missingQuoteDays, combinedHolidayOfHoldings, tradingDaysOfLastYearCF.get(),
        actYear - 1, portfolioOrTenantKey.today);
    firstAndMissingTradingDaysMap.put(portfolioOrTenantKey, firstAndMissingTradingDays);
    return firstAndMissingTradingDays;
  }

  /**
   * Combines raw trading day data from multiple sources into unified metadata.
   *
   * <p>
   * Merges global holidays, security-specific holidays, and missing quote data. Calculates latest valid trading days
   * using sophisticated algorithms that account for missing data and holiday schedules.
   * </p>
   *
   * <p>
   * The oldest selectable day is the zero base day, that is the last trading day before the first security position was
   * opened. Only on such a day nothing is invested yet, so that a report starting there begins with amounts of zero.
   * When there is no such day, because the cash accounts only start on or after the first hold date, the first hold day
   * is used as before.
   * </p>
   *
   * @param firstEverHoldDay             the day the first security position was opened
   * @param zeroBaseDay                  the last trading day before the first holding, may be null
   * @param globalHolidays               universal holidays affecting all markets
   * @param missingQuoteDays             days the report cannot value, because a price or a rate is missing
   * @param combinedHolidayOfHoldings    holidays specific to currently held securities
   * @param tradingDaysOfLastYearReverse trading days from previous year in descending order
   * @param lastYear                     reference year for calculations
   * @return comprehensive trading day metadata
   */
  private FirstAndMissingTradingDays combineFirstAndMissingTradingDays(LocalDate firstEverHoldDay,
      LocalDate zeroBaseDay, Set<LocalDate> globalHolidays, Set<LocalDate> missingQuoteDays,
      Set<LocalDate> combinedHolidayOfHoldings, List<TradingDaysPlus> tradingDaysOfLastYearReverse, int lastYear,
      LocalDate today) {
    LocalDate firstEverTradingDay = zeroBaseDay != null ? zeroBaseDay : firstEverHoldDay;
    LocalDate fromDate = LocalDate.of(lastYear - 1, 12, 31);
    LocalDate toDate = LocalDate.of(lastYear + 1, 1, 1);
    combinedHolidayOfHoldings.addAll(globalHolidays);
    Set<LocalDate> combinedMissingQuoteDaysAndHolidays = new HashSet<>(missingQuoteDays);
    combinedMissingQuoteDaysAndHolidays.addAll(combinedHolidayOfHoldings);
    List<LocalDate> lastYearMissingDays = combinedMissingQuoteDaysAndHolidays.stream()
        .filter(missingDate -> missingDate.isAfter(fromDate) && missingDate.isBefore(toDate))
        .sorted(Comparator.reverseOrder()).collect(Collectors.toList());
    Optional<TradingDaysPlus> lastTradingDayOfLastYearOpt = tradingDaysOfLastYearReverse.stream()
        .filter(tradingDaysPlus -> !lastYearMissingDays.contains(tradingDaysPlus.getTradingDate())).findFirst();
    LocalDate latestTradingDay = getLatestTradingDayBeforeDate(combinedMissingQuoteDaysAndHolidays, today,
        firstEverTradingDay);
    LocalDate secondLatestTradingDay = getLatestTradingDayBeforeDate(combinedMissingQuoteDaysAndHolidays,
        latestTradingDay, firstEverTradingDay);
    LocalDate secondEverTradingDay = getFirstTradingDayAfterDate(combinedMissingQuoteDaysAndHolidays,
        firstEverTradingDay, latestTradingDay);

    LocalDate leatestPossibleTradingDay = getLatestTradingDayBeforeDate(combinedHolidayOfHoldings, today,
        firstEverTradingDay);

    return new FirstAndMissingTradingDays(firstEverTradingDay, firstEverHoldDay, secondEverTradingDay,
        lastTradingDayOfLastYearOpt.isEmpty() ? null : lastTradingDayOfLastYearOpt.get().getTradingDate(),
        leatestPossibleTradingDay, latestTradingDay, secondLatestTradingDay, combinedHolidayOfHoldings,
        missingQuoteDays);
  }

  /**
   * Finds the latest valid trading day before a specified date.
   *
   * <p>
   * Implements backward-scanning algorithm to identify the most recent trading day that excludes weekends, holidays,
   * and days with missing price quotes.
   * </p>
   *
   * @param missingQuoteDays    set of dates to exclude (holidays and missing quotes)
   * @param beforeDate          the date before which to search (exclusive)
   * @param firstEverTradingDay lower boundary to prevent infinite scanning
   * @return latest valid trading day before the specified date, or null if none found
   */
  private LocalDate getLatestTradingDayBeforeDate(Set<LocalDate> missingQuoteDays, LocalDate beforeDate,
      LocalDate firstEverTradingDay) {
    LocalDate latestTradingDay = null;
    if (firstEverTradingDay != null) {
      LocalDate stepBackLocalDate = beforeDate;
      do {
        stepBackLocalDate = stepBackLocalDate.minusDays(1);
        if (stepBackLocalDate.getDayOfWeek() != DayOfWeek.SATURDAY
            && stepBackLocalDate.getDayOfWeek() != DayOfWeek.SUNDAY && !missingQuoteDays.contains(stepBackLocalDate)) {
          latestTradingDay = stepBackLocalDate;
        }
      } while (stepBackLocalDate.isAfter(firstEverTradingDay) && latestTradingDay == null);
    }
    return latestTradingDay;
  }

  /**
   * Finds the earliest valid trading day after a specified date.
   *
   * <p>
   * Implements forward-scanning algorithm to identify the first trading day after a given date that excludes weekends,
   * holidays, and days with missing quotes.
   * </p>
   *
   * @param missingQuoteDays set of dates to exclude (holidays and missing quotes)
   * @param afterDate        the date after which to search (exclusive)
   * @param latestTradingDay upper boundary to prevent scanning beyond available data
   * @return earliest valid trading day after the specified date, or null if none found
   */
  private LocalDate getFirstTradingDayAfterDate(Set<LocalDate> missingQuoteDays, LocalDate afterDate,
      LocalDate latestTradingDay) {
    LocalDate afterTradingDay = null;
    if (latestTradingDay != null) {
      LocalDate stepLocalDate = afterDate;
      do {
        stepLocalDate = stepLocalDate.plusDays(1);
        if (stepLocalDate.getDayOfWeek() != DayOfWeek.SATURDAY && stepLocalDate.getDayOfWeek() != DayOfWeek.SUNDAY
            && !missingQuoteDays.contains(stepLocalDate)) {
          afterTradingDay = stepLocalDate;
        }
      } while (stepLocalDate.isBefore(latestTradingDay) && afterTradingDay == null);
    }
    return afterTradingDay;
  }

  /**
   * Generates a period performance report for all portfolios within the current tenant.
   *
   * <p>
   * This method aggregates performance data across all portfolios belonging to the current user's tenant. It provides a
   * tenant-wide view of investment performance over the specified period.
   * </p>
   *
   * <p>
   * <strong>Performance Metrics Include:</strong>
   * </p>
   * <ul>
   * <li>Total portfolio values in tenant currency</li>
   * <li>Cash balance changes and external transfers</li>
   * <li>Security position changes and market valuations</li>
   * <li>Dividend, interest, and fee aggregations</li>
   * <li>Net gain/loss calculations</li>
   * <li>Time-weighted return of the period, of every window and of every step, and p.a. from 360 days on</li>
   * <li>Money-weighted return (internal rate of return) with the status of its search</li>
   * <li>Maximum and current drawdown with high, low and recovery date, annualized volatility, best and worst complete
   * step</li>
   * <li>Average invested capital, account and custody fees of the period and their ratio to that capital</li>
   * <li>Data basis: calendar days, expected and valued trading days, returns across gaps, daily returns used</li>
   * </ul>
   *
   * @param dateFrom    the start date of the performance period (inclusive)
   * @param dateTo      the end date of the performance period (inclusive)
   * @param periodSplit whether to aggregate by week or year
   * @return comprehensive performance analysis for the tenant
   * @throws Exception if date validation fails or data retrieval encounters errors
   */
  public PerformancePeriod getPeriodPerformanceByTenant(LocalDate dateFrom, LocalDate dateTo, WeekYear periodSplit)
      throws Exception {
    return getPeriodPerformanceByTenant(dateFrom, dateTo, periodSplit, null);
  }

  /**
   * Period performance of the tenant of the current user, compared with a benchmark.
   *
   * @param requestedBenchmark null for the stored benchmark, 0 for none, otherwise the id of the instrument
   */
  public PerformancePeriod getPeriodPerformanceByTenant(LocalDate dateFrom, LocalDate dateTo, WeekYear periodSplit,
      Integer requestedBenchmark) throws Exception {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return getPeriodPerformanceByTenant(user.getIdTenant(), user.getLocaleStr(), ClientClock.today(), dateFrom, dateTo,
        periodSplit, true, requestedBenchmark);
  }

  /** Same period calculation for background callers, without a request or security context. */
  public PerformancePeriod getPeriodPerformanceByTenant(Integer idTenant, String localeStr, LocalDate today,
      LocalDate dateFrom, LocalDate dateTo, WeekYear periodSplit) throws Exception {
    return getPeriodPerformanceByTenant(idTenant, localeStr, today, dateFrom, dateTo, periodSplit, true);
  }

  /** Calendar-year strips may include a short first year; date and ownership validation always apply. */
  public PerformancePeriod getPeriodPerformanceByTenant(Integer idTenant, String localeStr, LocalDate today,
      LocalDate dateFrom, LocalDate dateTo, WeekYear periodSplit, boolean validateSplit) throws Exception {
    return getPeriodPerformanceByTenant(idTenant, localeStr, today, dateFrom, dateTo, periodSplit, validateSplit, null);
  }

  /**
   * Period performance of a tenant, compared with a benchmark. The benchmark is resolved before any history is loaded,
   * so an unreadable requested instrument is refused before the expensive queries run.
   *
   * @param requestedBenchmark null for the stored benchmark, 0 for none, otherwise the id of the instrument
   */
  public PerformancePeriod getPeriodPerformanceByTenant(Integer idTenant, String localeStr, LocalDate today,
      LocalDate dateFrom, LocalDate dateTo, WeekYear periodSplit, boolean validateSplit, Integer requestedBenchmark)
      throws Exception {
    FirstAndMissingTradingDays firstAndMissingTradingDays = this.getFirstAndMissingTradingDaysByTenant(idTenant, today);
    checkInputParam(firstAndMissingTradingDays, localeStr, dateFrom, dateTo, validateSplit ? periodSplit : null,
        () -> holdSecurityaccountSecurityRepository.getCurrencypairsWithoutAnyQuoteByTenant(idTenant));
    final Tenant tenant = tenantJpaRepository.getReferenceById(idTenant);
    final BenchmarkRequest benchmarkRequest = new BenchmarkRequest(
        performanceBenchmarkService.resolve(tenant, null, requestedBenchmark), tenant.getCurrency());
    FlowsAndFees flowsAndFees = loadFlowsAndFees(idTenant, tenant.getCurrency(), tenant.isFeeInterestFxAtCutOffDate(),
        dateTo, today,
        () -> holdCashaccountDepositJpaRepository.getDailyExternalFlowsByTenant(idTenant, dateFrom, dateTo),
        () -> transactionJpaRepository.findFeesByIdTenantBetween(idTenant, dateFrom, dateTo),
        () -> historyquoteJpaRepository.getHistoryquotesForAllForeignTransactionsByIdTenant(idTenant),
        () -> currencypairJpaRepository.getAllCurrencypairsForTenantByTenant(idTenant));
    List<IPeriodHolding> periodHoldings = prependZeroBaseHolding(
        periodHoldingsLoader.load(idTenant, null, dateFrom, dateTo), dateFrom, firstAndMissingTradingDays,
        () -> holdSecurityaccountSecurityRepository.getPeriodHoldingZeroBaseByTenant(idTenant, dateFrom));
    return getPeriodPerformance(firstAndMissingTradingDays, periodHoldings, periodSplit, flowsAndFees,
        benchmarkRequest);
  }

  /**
   * Generates a period performance report for a specific portfolio.
   *
   * <p>
   * This method provides detailed performance analysis for an individual portfolio, including all security positions
   * and cash accounts within that portfolio.
   * </p>
   *
   * <p>
   * The analysis includes currency conversion to the portfolio's base currency and comprehensive breakdown of
   * performance drivers.
   * </p>
   *
   * @param idPortfolio the portfolio identifier
   * @param dateFrom    the start date of the performance period (inclusive)
   * @param dateTo      the end date of the performance period (inclusive)
   * @param periodSplit whether to aggregate by week or year
   * @return detailed performance analysis for the portfolio
   * @throws Exception if portfolio validation fails, date validation fails, or data retrieval encounters errors
   */
  public PerformancePeriod getPeriodPerformanceByPortfolio(Integer idPortfolio, LocalDate dateFrom, LocalDate dateTo,
      WeekYear periodSplit) throws Exception {
    return getPeriodPerformanceByPortfolio(idPortfolio, dateFrom, dateTo, periodSplit, null);
  }

  /**
   * Period performance of a portfolio of the current user, compared with a benchmark.
   *
   * @param requestedBenchmark null for the stored benchmark, 0 for none, otherwise the id of the instrument
   */
  public PerformancePeriod getPeriodPerformanceByPortfolio(Integer idPortfolio, LocalDate dateFrom, LocalDate dateTo,
      WeekYear periodSplit, Integer requestedBenchmark) throws Exception {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return getPeriodPerformanceByPortfolio(user.getIdTenant(), user.getLocaleStr(), ClientClock.today(), idPortfolio,
        dateFrom, dateTo, periodSplit, true, requestedBenchmark);
  }

  /** Portfolio-scoped calculation with explicit authorization scope and calendar day. */
  public PerformancePeriod getPeriodPerformanceByPortfolio(Integer idTenant, String localeStr, LocalDate today,
      Integer idPortfolio, LocalDate dateFrom, LocalDate dateTo, WeekYear periodSplit) throws Exception {
    return getPeriodPerformanceByPortfolio(idTenant, localeStr, today, idPortfolio, dateFrom, dateTo, periodSplit,
        true);
  }

  /** Calendar-year strips may include a short first year; date and ownership validation always apply. */
  public PerformancePeriod getPeriodPerformanceByPortfolio(Integer idTenant, String localeStr, LocalDate today,
      Integer idPortfolio, LocalDate dateFrom, LocalDate dateTo, WeekYear periodSplit, boolean validateSplit)
      throws Exception {
    return getPeriodPerformanceByPortfolio(idTenant, localeStr, today, idPortfolio, dateFrom, dateTo, periodSplit,
        validateSplit, null);
  }

  /**
   * Period performance of a portfolio, compared with a benchmark. The benchmark is resolved before any history is
   * loaded, so an unreadable requested instrument is refused before the expensive queries run.
   *
   * @param requestedBenchmark null for the stored benchmark, 0 for none, otherwise the id of the instrument
   */
  public PerformancePeriod getPeriodPerformanceByPortfolio(Integer idTenant, String localeStr, LocalDate today,
      Integer idPortfolio, LocalDate dateFrom, LocalDate dateTo, WeekYear periodSplit, boolean validateSplit,
      Integer requestedBenchmark) throws Exception {
    FirstAndMissingTradingDays firstAndMissingTradingDays = this.getFirstAndMissingTradingDaysByPortfolio(idTenant,
        idPortfolio, today);
    checkInputParam(firstAndMissingTradingDays, localeStr, dateFrom, dateTo, validateSplit ? periodSplit : null,
        () -> holdSecurityaccountSecurityRepository.getCurrencypairsWithoutAnyQuoteByPortfolio(idPortfolio));
    final Portfolio portfolio = portfolioJpaRepository.findByIdTenantAndIdPortfolio(idTenant, idPortfolio);
    final Tenant tenant = tenantJpaRepository.getReferenceById(idTenant);
    final BenchmarkRequest benchmarkRequest = new BenchmarkRequest(
        performanceBenchmarkService.resolve(tenant, portfolio, requestedBenchmark), portfolio.getCurrency());
    FlowsAndFees flowsAndFees = loadFlowsAndFees(idTenant, portfolio.getCurrency(),
        tenant.isFeeInterestFxAtCutOffDate(), dateTo, today,
        () -> holdCashaccountDepositJpaRepository.getDailyExternalFlowsByPortfolio(idPortfolio, dateFrom, dateTo),
        () -> transactionJpaRepository.findFeesByIdPortfolioBetween(idPortfolio, dateFrom, dateTo),
        () -> historyquoteJpaRepository.getHistoryquotesForAllForeignTransactionsByIdPortfolio(idPortfolio),
        () -> currencypairJpaRepository.getAllCurrencypairsForPortfolioByPortfolio(idPortfolio));
    List<IPeriodHolding> periodHoldings = prependZeroBaseHolding(
        periodHoldingsLoader.load(idTenant, idPortfolio, dateFrom, dateTo), dateFrom, firstAndMissingTradingDays,
        () -> holdSecurityaccountSecurityRepository.getPeriodHoldingZeroBaseByPortfolio(idPortfolio, dateFrom));
    return getPeriodPerformance(firstAndMissingTradingDays, periodHoldings, periodSplit, flowsAndFees,
        benchmarkRequest);
  }

  /**
   * Validates a period exactly as the period performance does, without a period split, for reports that share its date
   * range such as the period performance per security. Both dates must be valuation days of the scope and the end date
   * must lie after the start date.
   *
   * @param idTenant    tenant of the request
   * @param idPortfolio the portfolio, or null for the whole tenant
   * @param localeStr   user's locale for error message formatting
   * @param today       the client's calendar day
   * @param dateFrom    excluded base date of the period
   * @param dateTo      last date of the period
   * @throws SecurityException      if the portfolio does not belong to the tenant
   * @throws DataViolationException if a date is not a valuation day or the period is empty
   */
  public void validatePeriod(Integer idTenant, Integer idPortfolio, String localeStr, LocalDate today,
      LocalDate dateFrom, LocalDate dateTo) throws InterruptedException, ExecutionException {
    if (idPortfolio == null) {
      checkInputParam(getFirstAndMissingTradingDaysByTenant(idTenant, today), localeStr, dateFrom, dateTo, null,
          () -> holdSecurityaccountSecurityRepository.getCurrencypairsWithoutAnyQuoteByTenant(idTenant));
    } else {
      checkInputParam(getFirstAndMissingTradingDaysByPortfolio(idTenant, idPortfolio, today), localeStr, dateFrom,
          dateTo, null,
          () -> holdSecurityaccountSecurityRepository.getCurrencypairsWithoutAnyQuoteByPortfolio(idPortfolio));
    }
  }

  //@formatter:off
  /**
   * Loads what the relative figures of the report need beyond the daily holdings: the dated external flows and the fee
   * bookings of the period, the latter converted into the main currency.
   *
   * <p>
   * The fees are converted exactly like the fee column of the cash account summary, including the tenant setting that
   * converts fees and interest at the rate of the cut-off date. The difference of the cumulative fee column of two
   * holdings would not do: it is revalued at the rate of each reporting day and so moves with the exchange rate even
   * when nothing was booked. A fee whose rate is unavailable is left out rather than aborting the report, as in the
   * cash account summary.
   * </p>
   *
   * <p>
   * The client's calendar day and the trading day check are resolved here on the request thread, because
   * {@code ClientClock} is not propagated to the workers of {@code CompletableFuture}.
   * </p>
   *
   * @param idTenant                 tenant of the request, used to load the exchange rates of the cut-off date
   * @param mainCurrency             currency of the tenant or of the portfolio
   * @param feeInterestFxAtCutOffDate tenant setting for the conversion rate of fees
   * @param dateTo                   last date of the period, the cut-off date of the conversion
   * @param flowsSupplier            loads the dated external flows of the scope
   * @param feesSupplier             loads the fee bookings of the period
   * @param quotesSupplier           loads the exchange rates of every foreign-currency booking date
   * @param currencypairsSupplier    loads the currency pairs of the scope
   * @return the flows and the fee sum of the period
   */
  //@formatter:on
  private FlowsAndFees loadFlowsAndFees(Integer idTenant, String mainCurrency, boolean feeInterestFxAtCutOffDate,
      LocalDate dateTo, LocalDate today, Supplier<List<IDailyExternalFlow>> flowsSupplier,
      Supplier<List<Transaction>> feesSupplier, Supplier<List<Object[]>> quotesSupplier,
      Supplier<List<Currencypair>> currencypairsSupplier) {
    final boolean hasTradingDay = tradingDaysPlusJpaRepository.hasTradingDayBetweenUntilYesterday(dateTo, today);
    final CompletableFuture<List<IDailyExternalFlow>> flowsCF = CompletableFuture.supplyAsync(flowsSupplier);
    final CompletableFuture<List<Transaction>> feesCF = CompletableFuture.supplyAsync(feesSupplier);
    final CompletableFuture<List<Object[]>> quotesCF = CompletableFuture.supplyAsync(quotesSupplier);
    final CompletableFuture<List<Currencypair>> currencypairsCF = CompletableFuture.supplyAsync(currencypairsSupplier);

    DateTransactionCurrencypairMap dateCurrencyMap = new DateTransactionCurrencypairMap(mainCurrency, dateTo,
        quotesCF.join(), currencypairsCF.join(), hasTradingDay, feeInterestFxAtCutOffDate, today);
    ReportHelper.loadUntilDateHistoryquotes(idTenant, historyquoteJpaRepository, dateCurrencyMap);
    double feesMC = 0;
    int skippedFees = 0;
    for (Transaction fee : feesCF.join()) {
      if (fee.getExchangeRateOnCurrencyOrNull(mainCurrency, dateCurrencyMap) != null) {
        feesMC += fee.getFeeMC(dateCurrencyMap);
      } else {
        skippedFees++;
      }
    }
    return new FlowsAndFees(flowsCF.join(), feesMC, skippedFees);
  }

  //@formatter:off
  /**
   * Puts the zero baseline row in front of the daily holdings when the report starts before the first security position
   * was opened.
   *
   * <p>
   * The daily holdings query normally returns cash-only days as well. This fallback covers a missing start-date row
   * without duplicating the baseline when the regular query already returned it. Without the baseline the first returned
   * row could be the day of the opening purchase, whose cost and result are already contained in it. Since the start date
   * of the report is an excluded baseline, that day would be lost from the analysis and the amounts would not start at
   * zero.
   * </p>
   *
   * <p>
   * The decision is made on the first hold day rather than on the date of the first returned row. A row may also be
   * missing because the query drops days on which a quote of a held security is unavailable, and such a day must not be
   * replaced by a baseline that claims no securities were held.
   * </p>
   *
   * @param periodHoldings   the daily holdings as delivered by the report query
   * @param dateFrom         the requested start date of the report
   * @param fmtd             trading day metadata holding the first hold day
   * @param zeroBaseSupplier supplies the baseline row, only called when one is actually needed
   * @return the holdings with the baseline row in front, or the unchanged list when no baseline applies or none exists
   */
  //@formatter:on
  private List<IPeriodHolding> prependZeroBaseHolding(List<IPeriodHolding> periodHoldings, LocalDate dateFrom,
      FirstAndMissingTradingDays fmtd, Supplier<List<IPeriodHolding>> zeroBaseSupplier) {
    if (fmtd.firstEverHoldDay == null || !dateFrom.isBefore(fmtd.firstEverHoldDay)
        || (!periodHoldings.isEmpty() && periodHoldings.getFirst().getDate().isEqual(dateFrom))) {
      return periodHoldings;
    }
    List<IPeriodHolding> zeroBaseHolding = zeroBaseSupplier.get();
    if (zeroBaseHolding.isEmpty()) {
      return periodHoldings;
    }
    List<IPeriodHolding> combinedHoldings = new ArrayList<>(periodHoldings.size() + zeroBaseHolding.size());
    combinedHoldings.addAll(zeroBaseHolding);
    combinedHoldings.addAll(periodHoldings);
    return combinedHoldings;
  }

  /**
   * Creates a performance period analysis from holding data and trading day metadata.
   *
   * <p>
   * This method processes the raw holding data and converts it into a structured performance analysis with period
   * windows, daily changes, and summary statistics.
   * </p>
   *
   * @param firstAndMissingTradingDays trading day metadata for validation and processing
   * @param periodHoldings             list of daily holding snapshots for the period
   * @param periodSplit                aggregation level (weekly or yearly)
   * @param flowsAndFees               dated external flows and fees of the period for the relative figures
   * @param benchmarkRequest           the resolved benchmark and the main currency it is converted into
   * @return structured performance analysis
   * @throws Exception if data processing encounters errors
   */
  private PerformancePeriod getPeriodPerformance(FirstAndMissingTradingDays firstAndMissingTradingDays,
      List<IPeriodHolding> periodHoldings, WeekYear periodSplit, FlowsAndFees flowsAndFees,
      BenchmarkRequest benchmarkRequest) throws Exception {
    PeriodHoldingAndDiff firstDayTotals = new PeriodHoldingAndDiff();
    PeriodHoldingAndDiff lastDayTotals = new PeriodHoldingAndDiff();
    if (!periodHoldings.isEmpty()) {
      BeanUtils.copyProperties(periodHoldings.getFirst(), firstDayTotals);
      BeanUtils.copyProperties(periodHoldings.getLast(), lastDayTotals);
    }
    PerformancePeriod periodPerformance = new PerformancePeriod(periodSplit, firstDayTotals, lastDayTotals,
        lastDayTotals.calculateDiff(firstDayTotals));
    if (!periodHoldings.isEmpty()) {
      periodPerformance.createPeriodWindows(firstAndMissingTradingDays, periodHoldings, flowsAndFees.dailyFlows(),
          flowsAndFees.feesMC(), flowsAndFees.skippedFees());
      benchmarkRequest.resolved()
          .ifPresent(resolved -> attachBenchmark(periodPerformance, resolved, benchmarkRequest.mainCurrency()));
    }
    return periodPerformance;
  }

  //@formatter:off
  /**
   * Builds the card that reports the last completed sessions of a client or of one of its portfolios.
   *
   * <p>
   * Unlike the period performance report this picks its own dates. A card carries no date fields the reader could
   * correct, so refusing a range because one of its ends happens to be a day without complete prices would only produce
   * an error nobody asked for. The sessions are therefore taken from the same set of blocked days the date picker of
   * the report offers, walking back from the newest usable one, and the card reports how far it actually got. The walk
   * stays within {@link #LAST_SESSIONS_SEARCH_TRADING_DAYS} trading days beyond the requested count; when the recent
   * days cannot be valued, the card names the first of them rather than presenting old sessions as the last ones.
   * </p>
   *
   * <p>
   * Two movements are reported per session because they answer different questions. The change of the total value is
   * what the client is worth more or less than the day before; the result is the same change with deposits and
   * withdrawals removed. Their difference is exactly the external cash transfer of that session, which is why that
   * figure is on the card as well. The separately booked fees and the cash account interest are part of the result
   * rather than an addition to it - both have already moved the cash account - and they are shown because they move a
   * day without any market having moved.
   * </p>
   *
   * @param idTenant    the client whose value is reported
   * @param idPortfolio a single portfolio of that client, or null for all of them together
   * @param sessions    how many sessions the card asks for; one more is read, because a change needs the session before
   *                    the first one it reports
   * @return the card, with a reason key and no rows when fewer than two usable sessions exist
   */
  //@formatter:on
  public LastSessions getLastSessionsPerformance(Integer idTenant, Integer idPortfolio, int sessions)
      throws InterruptedException, ExecutionException {
    FirstAndMissingTradingDays firstAndMissingTradingDays = idPortfolio == null
        ? getFirstAndMissingTradingDaysByTenant(idTenant, ClientClock.today())
        : getFirstAndMissingTradingDaysByPortfolio(idTenant, idPortfolio);
    Tenant tenant = tenantJpaRepository.getReferenceById(idTenant);
    Portfolio portfolio = idPortfolio == null ? null
        : portfolioJpaRepository.findByIdTenantAndIdPortfolio(idTenant, idPortfolio);
    String currency = portfolio == null ? tenant.getCurrency() : portfolio.getCurrency();

    LocalDate searchFrom = lastSessionsSearchFrom(firstAndMissingTradingDays,
        sessions + 1 + LAST_SESSIONS_SEARCH_TRADING_DAYS);
    List<LocalDate> usableSessions = lastUsableSessions(firstAndMissingTradingDays, sessions + 1, searchFrom);
    LocalDate unvaluedSince = unvaluedSince(firstAndMissingTradingDays,
        usableSessions.isEmpty() ? null : usableSessions.getLast(), searchFrom);
    if (usableSessions.size() < 2) {
      return emptyLastSessions(currency, idPortfolio, REASON_NO_USABLE_SESSION, unvaluedSince);
    }
    LocalDate dateFrom = usableSessions.getFirst();
    LocalDate dateTo = usableSessions.getLast();
    List<IPeriodHolding> periodHoldings = periodHoldingsLoader.load(idTenant, idPortfolio, dateFrom, dateTo);
    if (periodHoldings.size() < 2) {
      return emptyLastSessions(currency, idPortfolio, REASON_NO_HOLDINGS, unvaluedSince);
    }
    Set<LocalDate> filledQuoteDays = idPortfolio == null
        ? holdSecurityaccountSecurityRepository.getFilledQuoteDaysByTenant(idTenant, dateFrom, dateTo)
        : holdSecurityaccountSecurityRepository.getFilledQuoteDaysByPortfolio(idPortfolio, dateFrom, dateTo);

    List<IDailyExternalFlow> dailyFlows = idPortfolio == null
        ? holdCashaccountDepositJpaRepository.getDailyExternalFlowsByTenant(idTenant, dateFrom, dateTo)
        : holdCashaccountDepositJpaRepository.getDailyExternalFlowsByPortfolio(idPortfolio, dateFrom, dateTo);
    // The same valuation points as the period performance report; regularity only steers volatility
    List<ValuationPoint> points = ValuationPoints.of(periodHoldings, dailyFlows, (_, _) -> true);
    ReturnSeries series = ReturnSeries.of(points, Convention.REPORT);
    LoadedBenchmark benchmark = performanceBenchmarkService.resolve(tenant, portfolio, null)
        .map(r -> benchmarkSeriesLoader.load(r, currency, points.stream().map(ValuationPoint::date).toList()))
        .orElse(null);

    List<Session> rows = new ArrayList<>();
    for (int i = 1; i < periodHoldings.size(); i++) {
      rows.add(session(periodHoldings.get(i - 1), periodHoldings.get(i), filledQuoteDays,
          PerformancePeriodMetrics.percent(series.intervalReturn(i)),
          PerformancePeriodMetrics.percent(sessionBenchmarkReturn(benchmark, i))));
    }
    // A shorter history than asked for is normal rather than an error, so the surplus is dropped instead of refused.
    if (rows.size() > sessions) {
      rows = new ArrayList<>(rows.subList(rows.size() - sessions, rows.size()));
    }
    int baseIndex = periodHoldings.size() - rows.size() - 1;
    int lastIndex = periodHoldings.size() - 1;
    LocalDate baseDate = periodHoldings.get(baseIndex).getDate();
    return new LastSessions(currency, idPortfolio, baseDate, sumOf(rows, Session::totalGainMC),
        sumOf(rows, Session::totalBalanceChangeMC), sumOf(rows, Session::externalCashTransferMC),
        sumOf(rows, Session::feeRealMC), sumOf(rows, Session::interestCashaccountRealMC), null, rows,
        PerformancePeriodMetrics.percent(series.linked(baseIndex, lastIndex)),
        benchmark == null ? null : benchmark.descriptor().name(),
        PerformancePeriodMetrics.percent(levelReturn(benchmark, baseIndex, lastIndex)),
        benchmark == null ? List.of() : benchmark.allNotices(), unvaluedSince);
  }

  /**
   * Return of the benchmark over one session. A level carried from an earlier session is no return of this one, so the
   * figure is empty unless the price or the exchange rate was observed on the session, or the level moved, which only a
   * newer observation can cause.
   */
  private static Double sessionBenchmarkReturn(LoadedBenchmark benchmark, int i) {
    Double ratio = levelReturn(benchmark, i - 1, i);
    if (ratio == null) {
      return null;
    }
    BenchmarkSeries.Result aligned = benchmark.aligned();
    boolean converted = benchmark.descriptor().fxPair() != null;
    boolean observed = aligned.instrumentObserved()[i] || converted && aligned.rateObserved()[i];
    return observed || ratio != 0 ? ratio : null;
  }

  /** Ratio of two benchmark levels minus one, null when either lies outside the comparison span. */
  private static Double levelReturn(LoadedBenchmark benchmark, int from, int to) {
    if (benchmark == null || !benchmark.hasSpan()) {
      return null;
    }
    BenchmarkSeries.Result aligned = benchmark.aligned();
    if (from < aligned.k() || to > aligned.e()) {
      return null;
    }
    return aligned.levels()[to] / aligned.levels()[from] - 1;
  }

  /**
   * Turns two consecutive daily holdings into one session of the card.
   *
   * <p>
   * The result includes the result of closed margin positions, so that the change of the total value and the result
   * differ by the external cash transfer and by nothing else. Taking the plain gain instead would leave the margin
   * result in the difference, where a reader would read it as a deposit.
   * </p>
   */
  private Session session(IPeriodHolding before, IPeriodHolding current, Set<LocalDate> filledQuoteDays,
      Double twrPercent, Double benchmarkReturnPercent) {
    double totalBalanceMC = totalBalanceMC(current);
    return new Session(current.getDate(), totalBalanceMC,
        DataBusinessHelper.roundStandard(totalBalanceMC - totalBalanceMC(before)),
        DataBusinessHelper.roundStandard(totalGainMC(current) - totalGainMC(before)),
        DataBusinessHelper.roundStandard(current.getExternalCashTransferMC() - before.getExternalCashTransferMC()),
        DataBusinessHelper.roundStandard(current.getFeeRealMC() - before.getFeeRealMC()),
        DataBusinessHelper
            .roundStandard(current.getInterestCashaccountRealMC() - before.getInterestCashaccountRealMC()),
        filledQuoteDays.contains(current.getDate()), twrPercent, benchmarkReturnPercent);
  }

  private static double totalBalanceMC(IPeriodHolding periodHolding) {
    return DataBusinessHelper.roundStandard(
        periodHolding.getCashBalanceMC() + periodHolding.getSecuritiesMC() + periodHolding.getMarginCloseGainMC());
  }

  private static double totalGainMC(IPeriodHolding periodHolding) {
    return periodHolding.getGainMC() + periodHolding.getMarginCloseGainMC();
  }

  private static double sumOf(List<Session> sessions, ToDoubleFunction<Session> value) {
    return DataBusinessHelper.roundStandard(sessions.stream().mapToDouble(value).sum());
  }

  private static LastSessions emptyLastSessions(String currency, Integer idPortfolio, String reasonKey,
      LocalDate unvaluedSince) {
    return new LastSessions(currency, idPortfolio, null, 0d, 0d, 0d, 0d, 0d, reasonKey, List.of(), null, null, null,
        List.of(), unvaluedSince);
  }

  /**
   * The newest sessions that carry complete prices, oldest first.
   *
   * <p>
   * It walks back from the newest usable session over the same set of holidays and days with missing quotes that the
   * date picker of the period performance report blocks, so the card and that report always agree about which days can
   * be valued at all. Fewer days than asked for are returned when the history does not reach that far, or when the
   * older sessions lie before the search window.
   * </p>
   *
   * @param firstAndMissingTradingDays trading day metadata of the client or portfolio
   * @param count                      how many sessions are wanted
   * @param searchFrom                 the oldest day a session may have, null for no bound
   * @return the sessions in ascending order, empty when not a single one is usable
   */
  private List<LocalDate> lastUsableSessions(FirstAndMissingTradingDays firstAndMissingTradingDays, int count,
      LocalDate searchFrom) {
    Set<LocalDate> blocked = new HashSet<>(firstAndMissingTradingDays.allHolydays);
    blocked.addAll(firstAndMissingTradingDays.missingQuoteDays);
    List<LocalDate> sessions = new ArrayList<>();
    LocalDate session = firstAndMissingTradingDays.latestTradingDay;
    while (session != null && sessions.size() < count && (searchFrom == null || !session.isBefore(searchFrom))) {
      sessions.add(session);
      session = getLatestTradingDayBeforeDate(blocked, session, firstAndMissingTradingDays.firstEverTradingDay);
    }
    Collections.reverse(sessions);
    return sessions;
  }

  /**
   * The oldest day of the window in which the card searches for usable sessions: the given number of trading days that
   * are no holiday of the holdings, counted back from the latest possible trading day.
   *
   * @param firstAndMissingTradingDays trading day metadata of the client or portfolio
   * @param tradingDays                the size of the window in trading days
   * @return the first day of the window, null when there is no latest possible trading day
   */
  private LocalDate lastSessionsSearchFrom(FirstAndMissingTradingDays firstAndMissingTradingDays, int tradingDays) {
    LocalDate day = firstAndMissingTradingDays.leatestPossibleTradingDay;
    for (int i = 1; i < tradingDays && day != null; i++) {
      LocalDate before = getLatestTradingDayBeforeDate(firstAndMissingTradingDays.allHolydays, day,
          firstAndMissingTradingDays.firstEverTradingDay);
      if (before == null) {
        break;
      }
      day = before;
    }
    return day;
  }

  /**
   * The first of the blocked trading days that run without interruption up to the latest possible trading day, when
   * there are at least {@link #LAST_SESSIONS_UNVALUED_NOTICE_DAYS} of them. The card then tells the reader that no
   * recent day can be valued instead of silently listing older sessions.
   *
   * @param firstAndMissingTradingDays trading day metadata of the client or portfolio
   * @param newestSession              the newest usable session, null when there is none in the window
   * @param searchFrom                 the first day of the search window, used when there is no usable session
   * @return the first blocked day of that run, or null when the run is shorter
   */
  private LocalDate unvaluedSince(FirstAndMissingTradingDays firstAndMissingTradingDays, LocalDate newestSession,
      LocalDate searchFrom) {
    LocalDate latestPossible = firstAndMissingTradingDays.leatestPossibleTradingDay;
    LocalDate from = newestSession != null ? newestSession.plusDays(1) : searchFrom;
    if (latestPossible == null || from == null) {
      return null;
    }
    LocalDate first = null;
    int count = 0;
    for (LocalDate day = from; !day.isAfter(latestPossible); day = day.plusDays(1)) {
      if (day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY
          || firstAndMissingTradingDays.allHolydays.contains(day)) {
        continue;
      }
      if (firstAndMissingTradingDays.missingQuoteDays.contains(day)) {
        first = first == null ? day : first;
        count++;
      } else {
        first = null;
        count = 0;
      }
    }
    return count >= LAST_SESSIONS_UNVALUED_NOTICE_DAYS ? first : null;
  }

  /**
   * Validates input parameters for performance analysis requests.
   *
   * <p>
   * Performs comprehensive validation including date range validity, trading day validation, data boundary validation,
   * and period split appropriateness. Ensures that:
   * </p>
   * <ul>
   * <li>Start and end dates are valid trading days</li>
   * <li>Date range is within available data bounds</li>
   * <li>End date is after start date</li>
   * <li>Period split is appropriate for the date range</li>
   * </ul>
   *
   * @param firstAndMissingTradingDays trading day metadata for validation
   * @param localeStr                  user's locale for error message formatting
   * @param dateFrom                   requested start date
   * @param dateTo                     requested end date
   * @param periodSplit                requested aggregation level
   * @param deadCurrencypairsSupplier  supplies the currency pairs without any price at all, only consulted when not a
   *                                   single valid trading day is left
   * @throws DataViolationException if any validation rule is violated
   */
  private void checkInputParam(FirstAndMissingTradingDays firstAndMissingTradingDays, String localeStr,
      LocalDate dateFrom, LocalDate dateTo, WeekYear periodSplit, Supplier<List<String>> deadCurrencypairsSupplier) {

    checkNoTradingDayLeft(firstAndMissingTradingDays, localeStr, deadCurrencypairsSupplier);
    checkInputDateNotHolidayOrMissingQuotes(localeStr, dateFrom, DATE_FROM_FIELD_MSG, firstAndMissingTradingDays);
    checkInputDateNotHolidayOrMissingQuotes(localeStr, dateTo, DATE_TO_FIELD_MSG, firstAndMissingTradingDays);
    if (dateFrom.isBefore(firstAndMissingTradingDays.firstEverTradingDay)) {
      throw new DataViolationException(DATE_FROM_FIELD_MSG, "gt.not.valid.trading.day", dateFrom, localeStr);
    }
    if (dateTo.isAfter(firstAndMissingTradingDays.latestTradingDay)) {
      throw new DataViolationException(DATE_TO_FIELD_MSG, "gt.not.valid.trading.day", dateTo, localeStr);
    }
    if (!dateTo.isAfter(dateFrom)) {
      throw new DataViolationException("date.from.to", "not.date.period", null, localeStr);
    }
    long weeks = ChronoUnit.WEEKS.between(dateFrom, dateTo);
    long months = ChronoUnit.MONTHS.between(dateFrom, dateTo);
    if (periodSplit == WeekYear.WM_WEEK && weeks > firstAndMissingTradingDays.maxWeekLimit
        || periodSplit == WeekYear.WM_YEAR && months < firstAndMissingTradingDays.minIncludeMonthLimit) {
      throw new DataViolationException(PERIOD_SPLIT, "gt.not.valid.period.choosed", null, localeStr);
    }
  }

  //@formatter:off
  /**
   * Rejects the request when the holdings contain a currency pair that has no price data whatsoever.
   *
   * <p>
   * Every day of such a hold period counts as a day with missing quotes, so the backward scan for the latest usable
   * trading day runs all the way to the start of the history and finds nothing. Without this check the subsequent
   * boundary comparisons would dereference that null. The message names the offending currency pairs, because the
   * generic "not a valid trading day" would leave the user without any clue what to fix.
   * </p>
   *
   * @param firstAndMissingTradingDays trading day metadata for validation
   * @param localeStr                  user's locale for error message formatting
   * @param deadCurrencypairsSupplier  supplies the currency pairs without any price, queried only in this error case
   * @throws DataViolationException if no usable trading day is left
   */
  //@formatter:on
  private void checkNoTradingDayLeft(FirstAndMissingTradingDays firstAndMissingTradingDays, String localeStr,
      Supplier<List<String>> deadCurrencypairsSupplier) {
    if (firstAndMissingTradingDays.latestTradingDay != null) {
      return;
    }
    List<String> deadCurrencypairs = deadCurrencypairsSupplier.get();
    if (deadCurrencypairs.isEmpty()) {
      throw new DataViolationException(DATE_TO_FIELD_MSG, "gt.not.valid.trading.day",
          firstAndMissingTradingDays.firstEverTradingDay, localeStr);
    }
    throw new DataViolationException("currencypair", "gt.missing.currencypair.all",
        String.join(", ", deadCurrencypairs), localeStr);
  }

  /**
   * Validates that a specific date is a valid trading day.
   *
   * <p>
   * A valid trading day must be a weekday (not Saturday or Sunday), not a holiday, and not a day with missing quote
   * data.
   * </p>
   *
   * @param localeStr                  user's locale for error message formatting
   * @param localDate                  the date to validate
   * @param fieldName                  the field name for error reporting
   * @param firstAndMissingTradingDays trading day metadata containing holidays and missing data
   * @throws DataViolationException if the date is not a valid trading day
   */
  private void checkInputDateNotHolidayOrMissingQuotes(String localeStr, LocalDate localDate, String fieldName,
      FirstAndMissingTradingDays firstAndMissingTradingDays) {
    if (localDate.getDayOfWeek() != DayOfWeek.SATURDAY && localDate.getDayOfWeek() != DayOfWeek.SUNDAY) {
      if (!firstAndMissingTradingDays.isMissingQuoteDayOrHoliday(localDate)) {
        return;
      }
    }
    throw new DataViolationException(fieldName, "gt.not.valid.trading.day", localDate, localeStr);
  }

  /**
   * Internal cache key for distinguishing between portfolio and tenant-level metadata.
   *
   * <p>
   * This class serves as a compound key for the {@code firstAndMissingTradingDaysMap} cache, allowing separate caching
   * of trading day metadata for portfolios and tenants.
   * </p>
   */
  private record PortfolioOrTenantKey(Integer id, PortfolioTentant portfolioTenant, LocalDate today) {
  }

  /**
   * Dated external flows and fees of the period, the inputs of the relative figures beyond the daily holdings.
   *
   * @param dailyFlows net external flow per calendar day of the scope, ascending by date
   * @param feesMC     separately booked fees of the period in main currency, a charge is positive
   */
  /**
   * Loads the benchmark on the valuation dates of the report and attaches the comparison.
   *
   * @param periodPerformance the report, whose windows already exist
   * @param resolved          the resolved benchmark
   * @param mainCurrency      currency of the report
   */
  private void attachBenchmark(PerformancePeriod periodPerformance, ResolvedBenchmark resolved, String mainCurrency) {
    ReturnSeries series = periodPerformance.getReturnSeries();
    List<LocalDate> dates = new ArrayList<>(series.size());
    for (int i = 0; i < series.size(); i++) {
      dates.add(series.date(i));
    }
    LoadedBenchmark loaded = benchmarkSeriesLoader.load(resolved, mainCurrency, dates);
    periodPerformance.attachBenchmark(loaded.descriptor(), loaded.aligned(),
        loaded.hasSpan() ? riskFreeRateService.rateLookup(mainCurrency, dates.getFirst(), dates.getLast()) : null);
  }

  /**
   * The benchmark of a report, resolved before the history is loaded.
   *
   * @param resolved     the benchmark, empty when none resolves
   * @param mainCurrency currency of the report
   */
  private record BenchmarkRequest(Optional<ResolvedBenchmark> resolved, String mainCurrency) {
  }

  private record FlowsAndFees(List<IDailyExternalFlow> dailyFlows, double feesMC, int skippedFees) {
  }

  /**
   * Enumeration for distinguishing between portfolio and tenant-level operations.
   *
   * <p>
   * Used in cache keys and internal processing to ensure correct data scope and prevent cross-contamination between
   * portfolio and tenant-level metadata.
   * </p>
   */
  enum PortfolioTentant {
    /** Indicates portfolio-level scope. */
    Portfolio,
    /** Indicates tenant-level scope. */
    Tenant;
  }
}
