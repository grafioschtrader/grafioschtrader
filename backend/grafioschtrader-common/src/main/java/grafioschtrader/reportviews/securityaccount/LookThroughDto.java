package grafioschtrader.reportviews.securityaccount;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

import grafioschtrader.dto.InstrumentLogoRefDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.ProfileDto;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.ReportRowType;
import io.swagger.v3.oas.annotations.media.Schema;

/** Company look-through of the positions in the reporting currency. Percentages are percentage points. */
@Schema(description = """
    Exposure of the positions to individual equity issues, held directly or through funds, and the rows that close it
    on the denominator: fund remainders, non-equity parts, leverage offsets, margin instruments and cash. The company
    rows and the closing rows together sum to the denominator before rounding. All amounts are in the reporting
    currency.""")
public record LookThroughDto(@Schema(description = "Reporting currency of every amount") String currency,
    @Schema(description = "Account value of the securities, with the cash accounts when requested") double denominator,
    @Schema(description = "The cash accounts are part of the denominator and of the closing rows") boolean includeCash,
    @Schema(description = """
        Companies with a positive net total by descending total, followed by the net short block of companies with a
        negative or zero net total""") List<CompanyRowDto> companies,
    @Schema(description = """
        Held instruments that are looked through, as non-summed header rows splitting each into its identified part,
        its remainder, its non-equity part and its leverage offset""") List<FundDto> funds,
    @Schema(description = """
        Private positions, unidentified direct equities, fund remainders, NON_EQUITY, LEVERAGE_RESIDUAL,
        OUTSIDE_CLASSIFICATION and CASH, in this order""") List<ClosingRowDto> closingRows,
    @Schema(description = "Concentration figures on the same denominator as the rows") ConcentrationDto concentration,
    @Schema(description = """
        At least one fund is held but no held fund publishes single holdings, typically on a new installation whose
        sources supply sector distributions only""") boolean singleHoldingsMissing,
    @Schema(description = "Publication dates and warnings, written at the top level")
    @JsonUnwrapped SectorReportInfoDto sectorInfo) {

  @Schema(description = """
      A company, or a single listing when the issue belongs to no company group. Direct and through-fund amounts sum
      to the amount. Rank is null in the net short block.""")
  public record CompanyRowDto(@Schema(description = "COMPANY for a company group, LISTING for a single issue")
  ReportRowType rowType, @Schema(description = "Rank among the companies with a positive net total") Integer rank,
      @Schema(description = "The net total is negative") boolean netShort,
      @Schema(description = "Common key of the grouped share classes, null for a listing") String companyKey,
      @Schema(description = "Issue with the largest absolute amount, which supplies ISIN and name")
      Integer idEquityIssue,
      @Schema(description = "ISIN of that issue, null for an issue known only by its listing") String isin,
      @Schema(description = "Name of that issue; null when no readable source names it") String name,
      @Schema(description = "Canonical sector of that issue, null when no source classified it")
      EconomicSector sector,
      @Schema(description = "The grouped issues carry different sectors") boolean mixedSectors,
      @Schema(description = "Issuer country of that issue as ISO 3166 alpha-2 code") String countryCode,
      @Schema(description = "Global security of that issue for navigation, null without one")
      Integer idSecuritycurrency, @Schema(description = "Logo of that issue's ISIN") InstrumentLogoRefDto logo,
      @Schema(description = "Exposure through direct holdings of every security of the grouped issues") double direct,
      @Schema(description = "Exposure through funds") double throughFunds,
      @Schema(description = "Net total exposure") double amount,
      @Schema(description = "Amount in percentage points of the denominator") Double percentage,
      @Schema(description = "Positions contributing to the company") List<SourceDto> sources,
      @Schema(description = "Every issue of the group with its own sector and amount") List<IssueDto> issues) {
  }

  @Schema(description = "One issue of a company row")
  public record IssueDto(@Schema(description = "Equity issue") Integer idEquityIssue,
      @Schema(description = "ISIN, null for an issue known only by its listing") String isin,
      @Schema(description = "Name of the issue") String name,
      @Schema(description = "Canonical sector, null when no source classified it") EconomicSector sector,
      @Schema(description = "Issuer country") String countryCode,
      @Schema(description = "Global security of this ISIN for navigation") Integer idSecuritycurrency,
      @Schema(description = "Exposure through direct holdings") double direct,
      @Schema(description = "Exposure through funds") double throughFunds,
      @Schema(description = "Net exposure to this issue") double amount) {
  }

  @Schema(description = """
      Contribution of one held position to a row. The weight is the signed fraction of the instrument in the row and
      is null for a direct holding, a leverage offset, a margin instrument and cash.""")
  public record SourceDto(@Schema(description = "Held security; negative for a cash account")
  Integer idSecuritycurrency,
      @Schema(description = "Name of the security or cash account") String name,
      @Schema(description = "Unrounded account value of the position in the reporting currency")
      double accountValueSecurityMC,
      @Schema(description = "Leverage factor of the held instrument") double leverageFactor,
      @Schema(description = "Signed fraction of the instrument attributed to the row") Double weight,
      @Schema(description = "Attributed amount in the reporting currency") double amount) {
  }

  @Schema(description = """
      Header of a looked-through instrument. Identified part, remainder, non-equity part and leverage offset sum to
      the account value.""")
  public record FundDto(@Schema(description = "Held security") Integer idSecuritycurrency,
      @Schema(description = "Name of the security") String name,
      @Schema(description = "Unrounded account value in the reporting currency") double accountValueSecurityMC,
      @Schema(description = "Leverage factor of the held instrument") double leverageFactor,
      @Schema(description = "Account value times leverage factor") double exposure,
      @Schema(description = "Exposure attributed to identified issues") double identified,
      @Schema(description = "Exposure that the published composition does not break down") double remainder,
      @Schema(description = "Exposure to bonds, cash held by the fund and other non-equity holdings") double nonEquity,
      @Schema(description = "Account value minus exposure") double leverageResidual,
      @Schema(description = "Sum of the signed weights of the identified issues; null without a profile")
      Double identifiedWeight,
      @Schema(description = "Non-equity weight of the published profile; null without a profile")
      Double nonEquityWeight, @Schema(description = "Number of identified issues") int holdingCount,
      @Schema(description = "Origin and state of the published profile") ProfileDto profile) {
  }

  @Schema(description = """
      A row closing the company rows on the denominator. A PRIVATE_POSITION or NOT_IDENTIFIED row belongs to one held
      security; the other kinds collect the contributions of all positions.""")
  public record ClosingRowDto(@Schema(description = "Kind of the row") ReportRowType rowType,
      @Schema(description = "Held security of a single-position row, otherwise null") Integer idSecuritycurrency,
      @Schema(description = "Name of that security, otherwise null") String name,
      @Schema(description = "Signed sum of the contributions") double amount,
      @Schema(description = "Amount in percentage points of the denominator") Double percentage,
      @Schema(description = "Positions contributing to the row") List<SourceDto> sources) {
  }

  @Schema(description = """
      Concentration on the denominator of the rows, never scaled up to the identified part. Percentages are null when
      the denominator is not positive.""")
  public record ConcentrationDto(@Schema(description = "Number of companies with a positive net total")
  int companyCount, @Schema(description = "Sum of the ten largest positive company totals") double topTenAmount,
      @Schema(description = "Share of the ten largest companies") Double topTenPercentage,
      @Schema(description = "The company of rank one, null without one") CompanyRowDto largestCompany,
      @Schema(description = "Economic sector with the largest positive exposure, null without one")
      EconomicSector largestSector, @Schema(description = "Exposure to the largest sector") double largestSectorAmount,
      @Schema(description = "Share of the largest sector") Double largestSectorPercentage,
      @Schema(description = "Share attributed to an economic sector, including aggregated sector profiles")
      Double sectorCoverage,
      @Schema(description = "Share attributed to identified issues; aggregated profiles never raise it")
      Double companyCoverage) {
  }
}
