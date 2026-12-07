package grafioschtrader.dto;

import java.time.LocalDateTime;

/**
 * One transaction outside the active range of a security, or one position still open after its end, of a main tenant.
 * Row of the named query {@code Security.getOutsideActiveRangeDetail}.
 */
public interface IOutsideActiveRangeDetail {

  /** {@code T} for a transaction, {@code O} for an open position. */
  String getRowKind();

  /** Null for an open position. */
  Integer getIdTransaction();

  Integer getIdTenant();

  String getTenantName();

  /** Wall-clock time of the transaction, or the first day of the open holding period at midnight. */
  LocalDateTime getRowTime();

  /** Value of {@code TransactionType}; null for an open position. */
  Integer getTransactionType();

  /** Units of the transaction, or the holdings of the open position. */
  Double getUnits();

  /** Price of the transaction; null for an open position. */
  Double getQuotation();

  /** Null for a transaction without a securities account, such as some dividends or fees. */
  String getPortfolioName();

  /** Null for a transaction without a securities account, such as some dividends or fees. */
  String getSecurityaccountName();
}
