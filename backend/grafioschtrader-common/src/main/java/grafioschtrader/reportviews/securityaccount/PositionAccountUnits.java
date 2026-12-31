package grafioschtrader.reportviews.securityaccount;

import io.swagger.v3.oas.annotations.media.Schema;

/** The part of a position over several portfolios that lies in one security account. */
@Schema(description = "Units of one instrument in one security account")
public record PositionAccountUnits(
    @Schema(description = "Portfolio the security account belongs to") Integer idPortfolio,
    @Schema(description = "Name of the portfolio") String portfolioName,
    @Schema(description = "The security account") Integer idSecurityaccount,
    @Schema(description = "Name of the security account") String securityaccountName,
    @Schema(description = "Split adjusted units on the report date, 0 for a former holder") double units) {
}
