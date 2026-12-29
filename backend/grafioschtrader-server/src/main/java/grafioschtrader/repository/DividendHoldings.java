package grafioschtrader.repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/**
 * Derives the entitlement of a dividend from the holdings before its value date. Used for documents that name neither
 * quantity nor ex-date.
 */
final class DividendHoldings {

  /** Days between the ex-date and the payment that are taken into account. */
  static final int ENTITLEMENT_DAYS = 45;

  /** Most days between the value date of the document and the payment date of a known dividend. */
  static final int PAY_DATE_TOLERANCE_DAYS = 5;

  private DividendHoldings() {
  }

  /**
   * Unchanged holding of one listing.
   *
   * @param idSecuritycurrency listing of the ISIN
   * @param currency           trading currency of the listing
   * @param units              units held, greater than zero
   * @param from               first day
   * @param to                 last day, null for a holding without end
   */
  record Period(Integer idSecuritycurrency, String currency, double units, LocalDate from, LocalDate to) {
    static Period of(ImportTransactionPosJpaRepository.HoldingPeriod period) {
      return new Period(period.getIdSecuritycurrency(), period.getCurrency(), period.getHoldings(),
          period.getFromHoldDate(), period.getToHoldDate());
    }
  }

  static LocalDate firstDay(LocalDate valueDate) {
    return valueDate.minusDays(ENTITLEMENT_DAYS);
  }

  static LocalDate lastDay(LocalDate valueDate) {
    return valueDate.minusDays(1);
  }

  /**
   * Selects the listing that paid the dividend.
   *
   * @param periods  holdings of all listings of the ISIN before the payment
   * @param currency currency of the credit
   * @return the only listing held, or the only one of several which trades in the currency of the credit; else null
   */
  static Integer selectSecurity(List<Period> periods, String currency) {
    List<Integer> held = periods.stream().map(Period::idSecuritycurrency).distinct().toList();
    if (held.size() > 1) {
      held = periods.stream().filter(p -> Objects.equals(p.currency(), currency)).map(Period::idSecuritycurrency)
          .distinct().toList();
    }
    return held.size() == 1 ? held.getFirst() : null;
  }

  /**
   * Determines the units when it does not matter on which day of the entitlement period the ex-date was.
   *
   * @param periods            holdings ordered by listing and first day
   * @param idSecuritycurrency listing that paid the dividend
   * @param valueDate          value date of the credit
   * @return the units held without change over the whole entitlement period, else null
   */
  static Double constantUnits(List<Period> periods, Integer idSecuritycurrency, LocalDate valueDate) {
    LocalDate uncoveredFrom = firstDay(valueDate);
    Double units = null;
    for (Period period : periods) {
      if (!period.idSecuritycurrency().equals(idSecuritycurrency)) {
        continue;
      }
      if (period.from().isAfter(uncoveredFrom) || units != null && units != period.units()) {
        return null;
      }
      units = period.units();
      if (period.to() == null || !period.to().isBefore(lastDay(valueDate))) {
        return units;
      }
      uncoveredFrom = period.to().plusDays(1);
    }
    return null;
  }
}
