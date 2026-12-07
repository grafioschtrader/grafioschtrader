package grafioschtrader.dto;

/**
 * One open holding of a tenant in a security whose active range ended before today. Row of the named query
 * {@code HoldSecurityaccountSecurity.getOpenPositionsAfterActiveToByTenant}.
 *
 * <p>
 * The period performance report needs a price for every held instrument on every day, so such a holding removes every
 * day after the end of the security from the report, while the calendar of missing prices marks none of them.
 * </p>
 */
public interface IOpenPositionAfterActiveTo {

  Integer getIdSecuritycurrency();

  Integer getIdPortfolio();

  String getPortfolioName();

  Integer getIdSecuritycashAccount();

  String getSecurityaccountName();

  /** Units still held; negative for a short position. */
  Double getHoldings();
}
