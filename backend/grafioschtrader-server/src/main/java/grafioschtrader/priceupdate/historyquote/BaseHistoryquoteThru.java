package grafioschtrader.priceupdate.historyquote;

import java.text.ParseException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import org.hibernate.Hibernate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import grafioschtrader.GlobalConstants;
import grafioschtrader.common.ThreadHelper;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.priceupdate.BaseQuoteThru;
import grafioschtrader.reportviews.SecuritycurrencyPositionSummary;
import grafioschtrader.repository.SecurityServiceAsyncExectuion;
import grafioschtrader.repository.SecuritycurrencyService;
import grafioschtrader.service.GlobalparametersService;

/*-
 * This is the base class for loading or calculating historical price data.
 *
 * @param <S>
 */
public abstract class BaseHistoryquoteThru<S extends Securitycurrency<S>> extends BaseQuoteThru
    implements IHistoryquoteLoad<S> {
  protected final String LINK_DOWNLOAD_LAZY = "lazy";

  protected final GlobalparametersService globalparametersService;
  private final IHistoryqouteEntityBaseAccess<S> historyqouteEntityBaseAccess;

  private final Logger log = LoggerFactory.getLogger(this.getClass());

  /**
   * Loads the instruments that have no price yet.
   *
   * @param idsStockexchange list of stock exchange IDs to filter by, or null/empty for all instruments
   */
  protected abstract List<S> fillEmptyHistoryquote(List<Integer> idsStockexchange);

  public BaseHistoryquoteThru(GlobalparametersService globalparametersService,
      IHistoryqouteEntityBaseAccess<S> historyqouteEntityBaseAccess) {
    this.globalparametersService = globalparametersService;
    this.historyqouteEntityBaseAccess = historyqouteEntityBaseAccess;
  }

  @Override
  public List<S> catchAllUpSecuritycurrencyHistoryquote(List<Integer> idsStockexchange) {
    final List<S> catchUp = fillEmptyHistoryquote(idsStockexchange);
    catchUp.addAll(particialFillHistoryquote(idsStockexchange));
    return catchUp;
  }

  @Override
  public <U extends SecuritycurrencyPositionSummary<S>> void reloadAsyncFullHistoryquote(
      final SecurityServiceAsyncExectuion<S, U> securityServiceAsyncExectuion,
      final SecuritycurrencyService<S, U> securitycurrencyService, final S securitycurrency) {

    Hibernate.initialize(securitycurrency.getHistoryquoteList());
    securityServiceAsyncExectuion.asyncLoadHistoryIntraData(securitycurrencyService, securitycurrency, true,
        globalparametersService.getMaxIntraRetry(), globalparametersService.getSecurityCurrencyIntradayUpdateTimeout());
  }

  /**
   * For all securities and currencies it fills their history quote from the youngest entry date until now.
   *
   * @param idsStockexchange list of stock exchange IDs, or null/empty for global update
   * @return list of updated securities or currency pairs
   */
  private List<S> particialFillHistoryquote(List<Integer> idsStockexchange) {
    final boolean isExchangeSpecificUpdate = idsStockexchange != null && !idsStockexchange.isEmpty();
    final LocalDate currentDate = correctToDateForDayAfterUpdate(!isExchangeSpecificUpdate);
    final List<SecurityCurrencyMaxHistoryquoteData<S>> historySecurityCurrencyList = historyqouteEntityBaseAccess
        .getMaxHistoryquoteResult(globalparametersService.getMaxHistoryRetry(), this, idsStockexchange);

    return fillHistoryquoteForSecuritiesCurrencies(historySecurityCurrencyList, currentDate, isExchangeSpecificUpdate);
  }

  /**
   * For current Sunday or Monday only determine EOD until previous Friday.
   *
   * @param adjustForDayAfterUpd If the dates are determined according to the closing times of the trading exchange, the
   *                             to-date is determined differently.
   * @return
   */
  private LocalDate correctToDateForDayAfterUpdate(boolean adjustForDayAfterUpd) {
    LocalDate currentDate = LocalDate.now();
    if (adjustForDayAfterUpd) {
      DayOfWeek dow = currentDate.getDayOfWeek();
      if (dow == DayOfWeek.SUNDAY) {
        currentDate = currentDate.minusDays(2);
      } else if (dow == DayOfWeek.MONDAY) {
        currentDate = currentDate.minusDays(3);
      }
    }
    return currentDate;
  }

  @Override
  public List<S> fillHistoryquoteForSecuritiesCurrencies(
      List<SecurityCurrencyMaxHistoryquoteData<S>> historySecurityCurrencyList, final LocalDate currentDate) {
    return fillHistoryquoteForSecuritiesCurrencies(historySecurityCurrencyList, currentDate, false);
  }

  @Override
  public List<S> fillHistoryquoteForSecuritiesCurrencies(
      List<SecurityCurrencyMaxHistoryquoteData<S>> historySecurityCurrencyList, final LocalDate currentDate,
      boolean isExchangeSpecificUpdate) {
    final List<S> catchUp = new ArrayList<>();
    ThreadHelper.executeForkJoinPool(
        () -> historySecurityCurrencyList.parallelStream()
            .forEach(queryObject -> catchUpHistoryquote(queryObject, currentDate, catchUp, isExchangeSpecificUpdate)),
        GlobalConstants.FORK_JOIN_POOL_CORE_MULTIPLIER);
    return catchUp;
  }

  protected List<S> catchUpEmptyHistoryquote(List<S> historySecurityCurrencyList) {
    final List<S> catchUp = new ArrayList<>();
    ThreadHelper.executeForkJoinPool(() -> historySecurityCurrencyList.parallelStream().forEach(securitycurrency -> {
      log.info("Create history quote for securitycurrency={}", securitycurrency);
      final S execSecuritycurrency = historyqouteEntityBaseAccess.catchUpSecurityCurrencypairHisotry(securitycurrency,
          null, null);
      if (execSecuritycurrency.getRetryHistoryLoad() == 0) {
        catchUp.add(execSecuritycurrency);
      }
    }), GlobalConstants.FORK_JOIN_POOL_CORE_MULTIPLIER);
    return catchUp;
  }

  protected void addHistoryquotesToSecurity(S securitycurrency, List<Historyquote> historyquotes, LocalDate fromDate,
      LocalDate toDate) {
    if (securitycurrency.getHistoryquoteList() == null || securitycurrency.getHistoryquoteList().isEmpty()) {
      securitycurrency.setHistoryquoteList(historyquotes);
    } else {
      for (final Historyquote historyquote : historyquotes) {
        securitycurrency.getHistoryquoteList().add(historyquote);
      }
    }
    if (fromDate == null && toDate == null) {
      securitycurrency.setFullLoadTimestamp(LocalDateTime.now());
    }
  }

  /**
   * Returns the first date whose prices are kept. Without a requested start date this is the active-from date of a
   * security, or for a currency pair the feed start date of the global parameters - raised to
   * {@link GlobalConstants#OLDEST_TRADING_DAY}, because a price before that day fails the validation of the history
   * quote. The default feed start date 2000-01-01 lies before it, and onvista delivers a currency rate for Sunday
   * 2000-01-02, which made the whole first load of the pair fail.
   */
  protected LocalDate getCorrectedFromDate(final S securitycurrency, final LocalDate fromDate) throws ParseException {
    if (fromDate == null) {
      if (securitycurrency instanceof Security security) {
        return security.getActiveFromDate();
      }
      LocalDate oldestTradingDay = LocalDate.parse(GlobalConstants.OLDEST_TRADING_DAY);
      LocalDate startFeedDate = this.globalparametersService.getStartFeedDate();
      return startFeedDate.isBefore(oldestTradingDay) ? oldestTradingDay : startFeedDate;
    } else {
      return fromDate;
    }
  }

  /**
   * Gets the current date in the exchange's local timezone for a security or currency pair. For securities, uses the
   * stockexchange's configured timezone. For currency pairs, falls back to system default timezone.
   *
   * @param securitycurrency the security or currency pair
   * @param adjustForWeekend if true, adjusts Sunday/Monday back to the previous Saturday
   * @return the current date in the appropriate timezone
   */
  private LocalDate getCurrentLocalDateForSecurityCurrency(S securitycurrency, boolean adjustForWeekend) {
    ZoneId zoneId = ZoneId.systemDefault();

    if (securitycurrency instanceof Security security) {
      Stockexchange stockexchange = security.getStockexchange();
      if (stockexchange != null && stockexchange.getTimeZone() != null) {
        try {
          zoneId = ZoneId.of(stockexchange.getTimeZone());
        } catch (Exception e) {
          log.warn("Invalid timezone '{}' for stockexchange, using system default", stockexchange.getTimeZone());
        }
      }
    }

    LocalDate currentDate = LocalDate.now(zoneId);
    return adjustForWeekend ? moveSundayMondayBackToSaturday(currentDate) : currentDate;
  }

  /**
   * Returns the target date of the global daily update for a local day. A Sunday or Monday goes back to Saturday and
   * deliberately not to Friday: the global update loads only from a difference of two days, so against Saturday a
   * missing Friday quote is still fetched when the Saturday run did not take place, while an existing Friday quote
   * leaves a difference of one day and causes no request.
   *
   * @param date the current day in the time zone of the exchange
   * @return the previous Saturday for a Sunday or Monday, otherwise the given day
   */
  static LocalDate moveSundayMondayBackToSaturday(LocalDate date) {
    return switch (date.getDayOfWeek()) {
    case SUNDAY -> date.minusDays(1);
    case MONDAY -> date.minusDays(2);
    default -> date;
    };
  }

  /**
   * Updates historical quotes for a single security or currency pair if there are missing days. Uses the exchange's
   * local timezone for date calculations to correctly determine if updates are needed.
   *
   * @param queryObject              the security/currency with its maximum historical quote date
   * @param untilCalendar            the fallback target date (used for logging compatibility, actual date is
   *                                 timezone-aware)
   * @param catchUp                  list to add successfully updated securities to
   * @param isExchangeSpecificUpdate true if this is an exchange-specific update. For exchange-specific updates,
   *                                 securities are updated if diffInDays >= 1 (allows same-day updates after exchange
   *                                 closes). For global daily updates, diffInDays must be > 1.
   */
  private void catchUpHistoryquote(final SecurityCurrencyMaxHistoryquoteData<S> queryObject, final LocalDate untilDate,
      final List<S> catchUp, boolean isExchangeSpecificUpdate) {
    final S securitycurrency = queryObject.getSecurityCurrency();

    // Get current date in the exchange's local timezone
    final LocalDate currentDateInExchangeZone = getCurrentLocalDateForSecurityCurrency(securitycurrency,
        !isExchangeSpecificUpdate);
    final LocalDate lastQuoteDate = queryObject.getDate();

    final long diffInDays = ChronoUnit.DAYS.between(lastQuoteDate, currentDateInExchangeZone);

    // For exchange-specific updates: update if at least 1 day difference (allows today's data after close)
    // For global daily updates: update only if more than 1 day difference
    final int minDaysRequired = isExchangeSpecificUpdate ? 1 : 2;
    if (diffInDays >= minDaysRequired) {
      log.debug("Catchup historyquote, missing Days: diffInDays={} for Security/Currency securitycurrency={}",
          diffInDays, securitycurrency);
      final LocalDate fromDate = lastQuoteDate.plusDays(1);
      final S execSecuritycurrency = historyqouteEntityBaseAccess.catchUpSecurityCurrencypairHisotry(securitycurrency,
          fromDate, currentDateInExchangeZone);
      if (execSecuritycurrency.getRetryHistoryLoad() == 0) {
        catchUp.add(execSecuritycurrency);
      }
    }
  }

}
