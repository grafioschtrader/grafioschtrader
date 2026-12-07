package grafioschtrader.dto;

import grafioschtrader.entities.Security;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    A holding of the tenant that is still open although the active range of its security ended before today. The
    period performance report cannot value any day after the end of the security while the holding is open, and the
    calendar of missing prices marks none of these days, so the tenant has to book the redemption or the sale.""")
public class OpenPositionAfterActiveTo {

  @Schema(description = "The security of the holding, complete, so that a client can offer its links and price views")
  public final Security security;

  @Schema(description = "Portfolio that holds the securities account")
  public final Integer idPortfolio;

  @Schema(description = "Name of that portfolio")
  public final String portfolioName;

  @Schema(description = "Securities account of the holding")
  public final Integer idSecuritycashAccount;

  @Schema(description = "Name of that securities account")
  public final String securityaccountName;

  @Schema(description = "Units still held; negative for a short position")
  public final double holdings;

  @Schema(description = """
      Key of the row: securities account and security joined by a hyphen. A securities account has at most one open
      holding period per security, so the key is unique.""")
  public final String rowKey;

  public OpenPositionAfterActiveTo(Security security, Integer idPortfolio, String portfolioName,
      Integer idSecuritycashAccount, String securityaccountName, double holdings) {
    this.security = security;
    this.idPortfolio = idPortfolio;
    this.portfolioName = portfolioName;
    this.idSecuritycashAccount = idSecuritycashAccount;
    this.securityaccountName = securityaccountName;
    this.holdings = holdings;
    this.rowKey = idSecuritycashAccount + "-" + security.getIdSecuritycurrency();
  }
}
