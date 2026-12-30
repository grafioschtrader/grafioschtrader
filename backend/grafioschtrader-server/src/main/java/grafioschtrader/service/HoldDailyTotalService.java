package grafioschtrader.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafioschtrader.entities.HoldDailyTotalState;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.TradingDaysPlus;
import grafioschtrader.reportviews.performance.IPeriodHolding;
import grafioschtrader.repository.HoldDailyTotalJpaRepository;
import grafioschtrader.repository.HoldDailyTotalStateJpaRepository;
import grafioschtrader.repository.HoldSecurityaccountSecurityJpaRepository;
import grafioschtrader.repository.PortfolioJpaRepository;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.repository.TradingDaysPlusJpaRepository;
import grafioschtrader.types.TenantKindType;

/**
 * Brings the daily total value of a tenant and of each of its portfolios in {@code hold_daily_total} up to date.
 *
 * <p>
 * The rows are copies of the period holdings queries of the performance report, so they match that report by
 * construction. Per tenant:
 * </p>
 * <ol>
 * <li>The marker {@code hold_daily_total_state.recalc_from_date} is lowered to the earliest day on which a price the
 * tenant depends on was created or changed since the previous run. This catches back-filled gaps, corrected and
 * reloaded histories and the gap filler.</li>
 * <li>When the marker lies after the latest trading day, nothing is left to do.</li>
 * <li>The rows from the marker up to the latest trading day are deleted on both levels and computed again, with the
 * zero base row added exactly like the performance report adds it.</li>
 * <li>The new marker is the earliest day of that range within the retry window that got no tenant row, so that a price
 * arriving late is picked up on the next run, or else the day after the range. A holiday of the holdings is never
 * retried. A day outside the window stays a gap until its price arrives, which the scan of step 1 then notices.</li>
 * </ol>
 *
 * <p>
 * A tenant without a marker has never been computed: its rows are deleted and its history is computed from the zero
 * base day, the last trading day before its first security position, or else from that first hold day. This covers new
 * tenants, tenants restored from an export and tenants whose hold tables were rebuilt.
 * </p>
 *
 * <p>
 * Each calendar year is computed in a transaction of its own that moves the marker behind the year. The marker is
 * locked meanwhile, and a booking of the tenant waits for it; over a long history one transaction would hold up a
 * booking for the better part of a minute. Between two years the marker tells the readers how far the rows are current,
 * so an interrupted run leaves nothing wrong behind and the next one continues.
 * </p>
 *
 * <p>
 * Such a full computation writes tens of thousands of rows, for example for every demo tenant after its daily copy. The
 * rows are therefore inserted as a JDBC batch, see {@code HoldDailyTotalJpaRepositoryCustom.insertRows}.
 * </p>
 */
@Service
public class HoldDailyTotalService {

  /**
   * Overlap of two quote scans. A price written by a transaction that was still open when a scan started carries a
   * timestamp before the scan without being visible to it; looking back this far finds it on the next run.
   */
  private static final int QUOTE_SCAN_OVERLAP_MINUTES = 10;

  private static final Logger log = LoggerFactory.getLogger(HoldDailyTotalService.class);

  /** Days back from today within which a missing quote day is computed again on every run. */
  @Value("${gt.hold.daily.total.retry.days:10}")
  private int retryDays;

  @Autowired
  private HoldDailyTotalJpaRepository holdDailyTotalJpaRepository;

  @Autowired
  private HoldDailyTotalStateJpaRepository holdDailyTotalStateJpaRepository;

  @Autowired
  private HoldSecurityaccountSecurityJpaRepository holdSecurityaccountSecurityJpaRepository;

  @Autowired
  private PortfolioJpaRepository portfolioJpaRepository;

  @Autowired
  private TenantJpaRepository tenantJpaRepository;

  @Autowired
  private TradingDaysPlusJpaRepository tradingDaysPlusJpaRepository;

  @Autowired
  private PlatformTransactionManager transactionManager;

  /**
   * What one transaction of a run has done.
   *
   * @param days        the number of days written on the tenant level
   * @param runFromDate the earliest day the run has computed so far, null when nothing was to do
   * @param more        true when a later year is still to be computed
   */
  private record YearResult(int days, LocalDate runFromDate, boolean more) {
  }

  /**
   * The tenants a run without a given tenant covers: every main tenant. Simulation copies are excluded.
   *
   * @return the ids of the main tenants
   */
  public List<Integer> getIdTenantsToUpdate() {
    return tenantJpaRepository.findByTenantKindType(TenantKindType.MAIN.getValue()).stream().map(Tenant::getIdTenant)
        .toList();
  }

  /**
   * Brings one tenant up to date, one calendar year per transaction. The marker stays locked until the transaction of a
   * year ends, so a booking lowering it meanwhile waits and then lowers the marker written here instead of being
   * overwritten by it. The next year starts at the marker it finds, which includes the days of such a booking.
   *
   * @param idTenant the tenant
   * @param today    the current day in UTC; the rows reach up to the latest trading day on or before it
   * @return the number of days computed on the tenant level, 0 when there was nothing to do
   */
  public int updateTenant(Integer idTenant, LocalDate today) {
    long started = System.currentTimeMillis();
    TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
    LocalDate runFromDate = null;
    int days = 0;
    YearResult result;
    do {
      final LocalDate runFrom = runFromDate;
      result = transactionTemplate.execute(_ -> updateNextYear(idTenant, runFrom, today));
      days += result.days();
      runFromDate = result.runFromDate();
    } while (result.more());
    if (runFromDate != null) {
      log.debug("hold_daily_total of tenant {} from {}: {} days in {} ms", idTenant, runFromDate, days,
          System.currentTimeMillis() - started);
    }
    return days;
  }

  /**
   * Computes the days from the marker to the end of its calendar year and moves the marker behind them. Runs in the
   * transaction of its own that {@link #updateTenant} opens.
   *
   * @param idTenant    the tenant
   * @param runFromDate the earliest day this run has computed so far, null for its first year
   * @param today       the current day in UTC
   * @return what was computed and whether a further year follows
   */
  private YearResult updateNextYear(Integer idTenant, LocalDate runFromDate, LocalDate today) {
    HoldDailyTotalState state = lockState(idTenant, runFromDate == null);
    if (state == null) {
      return new YearResult(0, runFromDate, false);
    }
    LocalDate fromDate = state.getRecalcFromDate();
    TradingDaysPlus latestTradingDay = tradingDaysPlusJpaRepository
        .findTopByTradingDateLessThanOrderByTradingDateDesc(today.plusDays(1));
    if (latestTradingDay == null || fromDate.isAfter(latestTradingDay.getTradingDate())) {
      return new YearResult(0, runFromDate, false);
    }
    LocalDate lastDate = latestTradingDay.getTradingDate();
    LocalDate endOfYear = fromDate.withDayOfYear(fromDate.lengthOfYear());
    boolean more = endOfYear.isBefore(lastDate);
    LocalDate toDate = more ? endOfYear : lastDate;
    LocalDate earliestDate = runFromDate == null || fromDate.isBefore(runFromDate) ? fromDate : runFromDate;
    int days = recompute(idTenant, fromDate, toDate);
    state.setRecalcFromDate(
        more ? toDate.plusDays(1) : getNextRecalcFromDate(idTenant, earliestDate, lastDate, today));
    return new YearResult(days, earliestDate, more);
  }

  /**
   * Locks the marker of a tenant. The first year of a run also lowers it to the earliest day whose price has changed
   * since the previous run. A tenant without a marker gets one; that also happens in the middle of a run when its hold
   * tables were rebuilt meanwhile.
   *
   * @param idTenant  the tenant
   * @param firstYear true for the first year of a run
   * @return the locked marker, or null when the tenant has not held any security yet
   */
  private HoldDailyTotalState lockState(Integer idTenant, boolean firstYear) {
    LocalDateTime scanTime = holdDailyTotalStateJpaRepository.getDatabaseNow().minusMinutes(QUOTE_SCAN_OVERLAP_MINUTES);
    HoldDailyTotalState state = holdDailyTotalStateJpaRepository.lockByIdTenant(idTenant).orElse(null);
    if (state == null) {
      state = createState(idTenant);
      if (state != null) {
        state.setQuoteCheckedTime(scanTime);
      }
    } else if (firstYear) {
      if (state.getQuoteCheckedTime() != null) {
        LocalDate changedQuoteDate = holdDailyTotalJpaRepository.getEarliestChangedQuoteDateByTenant(idTenant,
            state.getQuoteCheckedTime());
        if (changedQuoteDate != null && changedQuoteDate.isBefore(state.getRecalcFromDate())) {
          state.setRecalcFromDate(changedQuoteDate);
        }
      }
      state.setQuoteCheckedTime(scanTime);
    }
    return state;
  }

  /**
   * Starts a tenant that has never been computed: removes whatever rows it still has and inserts its marker at its
   * first day. The inserted row is locked by this transaction like the one {@code lockByIdTenant} would have returned.
   *
   * @param idTenant the tenant
   * @return the new marker, or null when the tenant has not held any security yet
   */
  private HoldDailyTotalState createState(Integer idTenant) {
    LocalDate startDate = holdSecurityaccountSecurityJpaRepository.getZeroBaseDateByTenant(idTenant);
    if (startDate == null) {
      startDate = holdSecurityaccountSecurityJpaRepository.findByIdTenantMinFromHoldDate(idTenant);
    }
    if (startDate == null) {
      return null;
    }
    holdDailyTotalJpaRepository.removeByIdTenant(idTenant);
    return holdDailyTotalStateJpaRepository.saveAndFlush(new HoldDailyTotalState(idTenant, startDate));
  }

  /**
   * Replaces the rows of a tenant from one day on, on the tenant level and for every portfolio. The rows after the
   * range are deleted as well, they are outdated and follow with the next years. Every day is computed on its own by
   * the queries, so the result does not depend on the division into years.
   *
   * @param idTenant the tenant
   * @param fromDate the first day to compute, inclusive
   * @param toDate   the last day to compute, inclusive
   * @return the number of rows written on the tenant level
   */
  private int recompute(Integer idTenant, LocalDate fromDate, LocalDate toDate) {
    holdDailyTotalJpaRepository.removeByIdTenantFromDate(idTenant, fromDate);
    LocalDate zeroBaseTenant = holdSecurityaccountSecurityJpaRepository.getZeroBaseDateByTenant(idTenant);
    int tenantRows = save(idTenant, null, withZeroBase(
        holdSecurityaccountSecurityJpaRepository.getPeriodHoldingsByTenant(idTenant, fromDate, toDate), zeroBaseTenant,
        fromDate, toDate,
        () -> holdSecurityaccountSecurityJpaRepository.getPeriodHoldingZeroBaseByTenant(idTenant, zeroBaseTenant)));
    for (Portfolio portfolio : portfolioJpaRepository.findByIdTenantOrderByName(idTenant)) {
      Integer idPortfolio = portfolio.getIdPortfolio();
      LocalDate zeroBase = holdSecurityaccountSecurityJpaRepository.getZeroBaseDateByPortfolio(idPortfolio);
      save(idTenant, idPortfolio, withZeroBase(
          holdSecurityaccountSecurityJpaRepository.getPeriodHoldingsByPortfolio(idPortfolio, fromDate, toDate),
          zeroBase, fromDate, toDate,
          () -> holdSecurityaccountSecurityJpaRepository.getPeriodHoldingZeroBaseByPortfolio(idPortfolio, zeroBase)));
    }
    return tenantRows;
  }

  //@formatter:off
  /**
   * Adds the zero base row to the holdings of a range when the zero base day lies within it and the regular query did
   * not return that day, as {@code PerformanceReport.prependZeroBaseHolding} does for a report starting on that day.
   * The regular query normally returns cash-only days as well, so this is only a fallback.
   *
   * @param holdings         the holdings of the range as delivered by the period holdings query
   * @param zeroBaseDate     the last trading day before the first security position, may be null
   * @param fromDate         the first day of the range
   * @param toDate           the last day of the range
   * @param zeroBaseSupplier supplies the zero base row, only called when it is needed
   * @return the holdings in ascending order of the day, including the zero base row when it applies
   */
  //@formatter:on
  private List<IPeriodHolding> withZeroBase(List<IPeriodHolding> holdings, LocalDate zeroBaseDate, LocalDate fromDate,
      LocalDate toDate, Supplier<List<IPeriodHolding>> zeroBaseSupplier) {
    if (zeroBaseDate == null || zeroBaseDate.isBefore(fromDate) || zeroBaseDate.isAfter(toDate)
        || holdings.stream().anyMatch(h -> h.getDate().isEqual(zeroBaseDate))) {
      return holdings;
    }
    List<IPeriodHolding> zeroBaseHolding = zeroBaseSupplier.get();
    if (zeroBaseHolding.isEmpty()) {
      return holdings;
    }
    List<IPeriodHolding> combined = new ArrayList<>(holdings.size() + zeroBaseHolding.size());
    combined.addAll(zeroBaseHolding);
    combined.addAll(holdings);
    combined.sort(Comparator.comparing(IPeriodHolding::getDate));
    return combined;
  }

  private int save(Integer idTenant, Integer idPortfolio, List<IPeriodHolding> holdings) {
    holdDailyTotalJpaRepository.insertRows(idTenant, idPortfolio, holdings);
    return holdings.size();
  }

  /**
   * Determines where the next run has to start. That is the earliest day of the computed range within the retry window
   * that the rows just written leave out, otherwise the day after the range. A trading day without a tenant row that is
   * no holiday of the holdings is a day the report cannot value; its price may still arrive. Reading the rows just
   * written is what the report itself does, so the retry agrees with the days the report refuses, and it avoids a scan
   * of the missing quotes over the whole holding history on every run.
   *
   * @param idTenant the tenant
   * @param fromDate the first computed day
   * @param toDate   the last computed day
   * @param today    the current day, the end of the retry window
   * @return the new marker
   */
  private LocalDate getNextRecalcFromDate(Integer idTenant, LocalDate fromDate, LocalDate toDate, LocalDate today) {
    LocalDate retryFromDate = today.minusDays(retryDays);
    LocalDate windowFrom = fromDate.isAfter(retryFromDate) ? fromDate : retryFromDate;
    if (windowFrom.isAfter(toDate)) {
      return toDate.plusDays(1);
    }
    Set<LocalDate> holidays = holdSecurityaccountSecurityJpaRepository.getCombinedHolidayOfHoldingsByTenant(idTenant);
    Set<LocalDate> storedDays = new HashSet<>(
        holdDailyTotalJpaRepository.getHoldDatesByTenant(idTenant, windowFrom, toDate));
    return tradingDaysPlusJpaRepository.findByTradingDateBetweenOrderByTradingDate(windowFrom, toDate).stream()
        .map(TradingDaysPlus::getTradingDate).filter(d -> !holidays.contains(d) && !storedDays.contains(d)).findFirst()
        .orElse(toDate.plusDays(1));
  }
}
