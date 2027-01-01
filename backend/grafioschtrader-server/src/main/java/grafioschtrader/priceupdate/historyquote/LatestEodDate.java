package grafioschtrader.priceupdate.historyquote;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;

/**
 * The newest day for which a closing price can be expected. GTNet needs it on both sides: a request that is answered up
 * to an older day is not complete, and a price of a later day is not final and must not be passed on.
 */
public final class LatestEodDate {

  private LatestEodDate() {
  }

  /**
   * Determines the day for an instrument. For a security it follows from the closing time of its stock exchange. A
   * currency pair has no closing time, its rate counts as final on the following day (UTC).
   *
   * @param securitycurrency the security or currency pair
   * @param now              the point in time to look back from
   * @return a day from Monday to Friday; it can be a holiday, for which no price exists
   */
  public static LocalDate expectedFor(Securitycurrency<?> securitycurrency, Instant now) {
    if (securitycurrency instanceof Security security && security.getStockexchange() != null) {
      return security.getStockexchange().getLastSettledClose(now).toLocalDate();
    }
    LocalDate yesterday = now.atZone(ZoneOffset.UTC).toLocalDate().minusDays(1);
    return switch (yesterday.getDayOfWeek()) {
    case DayOfWeek.SATURDAY -> yesterday.minusDays(1);
    case DayOfWeek.SUNDAY -> yesterday.minusDays(2);
    default -> yesterday;
    };
  }

  /**
   * Tells whether an instrument already has the price of the newest day, so that nobody can supply anything newer.
   *
   * @param data the instrument with the date of its last price, null when it has none
   * @param now  the point in time of the check
   */
  public static <S extends Securitycurrency<S>> boolean isReached(SecurityCurrencyMaxHistoryquoteData<S> data,
      Instant now) {
    return data.getDate() != null && !data.getDate().isBefore(expectedFor(data.getSecurityCurrency(), now));
  }
}
