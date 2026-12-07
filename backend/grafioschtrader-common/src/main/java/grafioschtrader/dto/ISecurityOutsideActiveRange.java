package grafioschtrader.dto;

import java.time.LocalDate;

/**
 * One security traded or still held outside its active range by at least one main tenant. Row of the named query
 * {@code Security.getSecuritiesOutsideActiveRange}.
 */
public interface ISecurityOutsideActiveRange {

  Integer getIdSecuritycurrency();

  /** Earliest date of a transaction outside the range; null when the security has only open positions after the end. */
  LocalDate getFirstOutsideDate();

  /** Latest date of a transaction outside the range; null when the security has only open positions after the end. */
  LocalDate getLastOutsideDate();

  Integer getCountTransactionBefore();

  Integer getCountTransactionAfter();

  Integer getCountOpenPosition();

  Integer getCountTenant();

  /**
   * Largest number of days a transaction lies before the first or after the last day of the active range; null when
   * the security has only open positions after the end.
   */
  Integer getMaxDaysOutside();
}
