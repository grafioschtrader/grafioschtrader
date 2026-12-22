package grafioschtrader.reportviews.securityaccount;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

import grafioschtrader.dto.InstrumentLogoRefDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.ProfileDto;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.ReportRowType;
import io.swagger.v3.oas.annotations.media.Schema;

/** Company look-through of the positions in the reporting currency. Percentages are percentage points. */
@Schema(description = """
    Exposure of the positions to equity issues and bond issuers, held directly or through funds, grouped by reporting
    asset class and additionally summed per company across all classes. In both groupings the company rows and closing
    rows together sum to the denominator before rounding. All amounts are in the reporting currency.""")
public record LookThroughDto(@Schema(description = "Reporting currency of every amount") String currency,
    @Schema(description = "Account value of the securities, with the cash accounts when requested") double denominator,
    @Schema(description = """
        Grouping by asset class: sum of the positive company and closing rows without the leverage residual, the area
        of the positive side of treemap and sunburst""") double positiveTotal, @Schema(description = """
        Grouping by asset class: signed sum of the negative company and closing rows without the leverage residual;
        positiveTotal, negativeTotal and leverageResidual sum to the denominator""") double negativeTotal,
    @Schema(description = """
        Grouping per company: sum of the positive class amounts of the companies and of the positive total closing rows
        without the leverage residual. It differs from positiveTotal because a total closing row nets its classes""") double companyTotalsPositive,
    @Schema(description = """
        Grouping per company: signed sum of the negative class amounts of the companies and of the negative total
        closing rows without the leverage residual""") double companyTotalsNegative, @Schema(description = """
        Signed sum of the leverage residual rows, the same in both groupings; treemap and sunburst name it in a note
        instead of drawing it""") double leverageResidual,
    @Schema(description = "The cash accounts are part of the denominator and of the closing rows") boolean includeCash,
    @Schema(description = """
        Companies grouped by reporting asset class: within each class positive net totals by descending amount,
        followed by the net short block""") List<CompanyRowDto> companies,
    @Schema(description = "Signed class totals with per-class concentration in the order of the rows") List<AssetclassTotalDto> assetclassTotals,
    @Schema(description = """
        Total exposure per company across all asset classes: positive net totals by descending amount, followed by the
        net short block""") List<CompanyTotalDto> companyTotals, @Schema(description = """
        Held instruments that are looked through, as non-summed header rows splitting each into its identified part,
        its remainder, its other-assets part and its leverage offset""") List<FundDto> funds, @Schema(description = """
        Closing rows per asset class: private positions, unidentified direct equities and bonds, fund remainders,
        NON_EQUITY, LEVERAGE_RESIDUAL, OUTSIDE_CLASSIFICATION and CASH""") List<ClosingRowDto> closingRows,
    @Schema(description = """
        Closing rows summed across all asset classes per row type, closing companyTotals on the denominator""") List<ClosingRowDto> totalClosingRows,
    @Schema(description = "Concentration figures across all asset classes, computed over companyTotals") ConcentrationDto concentration,
    @Schema(description = "Corporate and unclassified bond issuers without a company key, whose amounts stay separate from shares") UnreviewedIssuersDto unreviewedIssuers,
    @Schema(description = """
        At least one fund is held but no held fund publishes single equity or bond holdings, typically on a new
        installation whose sources supply sector distributions only""") boolean singleHoldingsMissing,
    @Schema(description = "Publication dates and warnings, written at the top level") @JsonUnwrapped SectorReportInfoDto sectorInfo) {

  @Schema(description = "Signed exposure of a company within one reporting asset class")
  public record ClassAmountDto(@Schema(description = "Reporting asset class") AssetclassType assetclassType,
      @Schema(description = "Signed amount in the reporting currency") double amount,
      @Schema(description = "Amount in percentage points of the denominator") Double percentage) {
  }

  @Schema(description = "Signed total and concentration of one reporting asset class")
  public record AssetclassTotalDto(@Schema(description = "Reporting asset class") AssetclassType assetclassType,
      @Schema(description = "Signed sum of the company and closing rows of this class") double amount,
      @Schema(description = "Amount in percentage points of the denominator") Double percentage,
      @Schema(description = "Sum of the positive company and closing rows of this class without the leverage residual") double positiveAmount,
      @Schema(description = """
          Signed sum of the negative company and closing rows of this class without the leverage residual""") double negativeAmount,
      @Schema(description = "Signed sum of the leverage residual row of this class") double leverageResidual,
      @Schema(description = "Concentration figures within this asset class, on the class total as denominator") ConcentrationDto concentration) {
  }

  @Schema(description = """
      A company, single equity listing or single bond issuer within one reporting asset class. Direct and through-fund
      amounts sum to the amount. Rank is null in the net short block.""")
  public record CompanyRowDto(@Schema(description = "Stable key unique within one look-through") String rowId,
      @Schema(description = "Reporting asset class of this row") AssetclassType assetclassType,
      @Schema(description = "COMPANY for a company group, LISTING for a single equity issue, BOND_ISSUER for a single bond issuer") ReportRowType rowType,
      @Schema(description = "Rank among the companies with a positive net total in this class") Integer rank,
      @Schema(description = "The net total is negative") boolean netShort,
      @Schema(description = "Common key of the grouped issues and issuers, null for a single listing or bond issuer") String companyKey,
      @Schema(description = "Lead equity issue when an equity leads this row, otherwise null") Integer idEquityIssue,
      @Schema(description = "Lead bond issuer when a bond issuer leads this row, otherwise null") Integer idBondIssuer,
      @Schema(description = "ISIN of the lead equity issue, null for a listing without ISIN or a bond issuer") String isin,
      @Schema(description = "Name of the lead issue or issuer; null when no readable source names it") String name,
      @Schema(description = "Sector of the lead issue or issuer, null when unclassified") EconomicSector sector,
      @Schema(description = "The grouped issues or issuers carry different sectors") boolean mixedSectors,
      @Schema(description = "Issuer country of the lead issue or issuer as ISO 3166 alpha-2 code") String countryCode,
      @Schema(description = "Global security of the lead equity issue for navigation, null without one") Integer idSecuritycurrency,
      @Schema(description = "Logo of the company's equity ISIN") InstrumentLogoRefDto logo,
      @Schema(description = "Exposure through direct holdings in this class") double direct,
      @Schema(description = "Exposure through funds in this class") double throughFunds,
      @Schema(description = "Net total exposure in this class") double amount,
      @Schema(description = "Amount in percentage points of the denominator") Double percentage,
      @Schema(description = "Amount in percentage points of the total of its asset class") Double percentageOfAssetclass,
      @Schema(description = "Positions contributing to the company in this class") List<SourceDto> sources,
      @Schema(description = "Every equity issue or bond issuer of the group in this class") List<IssueDto> issues,
      @Schema(description = "Amounts of the same company in the other reporting asset classes") List<ClassAmountDto> otherClasses) {
  }

  @Schema(description = """
      Total exposure of one company across all reporting asset classes, showing each class's part in classAmounts.""")
  public record CompanyTotalDto(@Schema(description = "Stable key unique within companyTotals") String rowId,
      @Schema(description = "COMPANY for a company group, LISTING for a single equity issue, BOND_ISSUER for a single bond issuer") ReportRowType rowType,
      @Schema(description = "Rank among the companies with a positive net total across all classes") Integer rank,
      @Schema(description = "The net total is negative") boolean netShort,
      @Schema(description = "Common key of the grouped issues and issuers, null for a single listing or bond issuer") String companyKey,
      @Schema(description = "Lead equity issue when an equity leads this row, otherwise null") Integer idEquityIssue,
      @Schema(description = "Lead bond issuer when a bond issuer leads this row, otherwise null") Integer idBondIssuer,
      @Schema(description = "ISIN of the lead equity issue, null for a listing without ISIN or a bond issuer") String isin,
      @Schema(description = "Name of the lead issue or issuer; null when no readable source names it") String name,
      @Schema(description = "Sector of the lead issue or issuer, null when unclassified") EconomicSector sector,
      @Schema(description = "The grouped issues or issuers carry different sectors") boolean mixedSectors,
      @Schema(description = "Issuer country of the lead issue or issuer as ISO 3166 alpha-2 code") String countryCode,
      @Schema(description = "Global security of the lead equity issue for navigation, null without one") Integer idSecuritycurrency,
      @Schema(description = "Logo of the company's equity ISIN") InstrumentLogoRefDto logo,
      @Schema(description = "Exposure through direct holdings across all classes") double direct,
      @Schema(description = "Exposure through funds across all classes") double throughFunds,
      @Schema(description = "Net total exposure across all classes") double amount,
      @Schema(description = "Amount in percentage points of the denominator") Double percentage,
      @Schema(description = """
          Sum of the positive class amounts, the company node on the positive side of treemap and sunburst""") double positiveAmount,
      @Schema(description = """
          Signed sum of the negative class amounts, the company node on the negative side of treemap and sunburst""") double negativeAmount,
      @Schema(description = "Breakdown of this company's exposure by reporting asset class") List<ClassAmountDto> classAmounts,
      @Schema(description = "Positions contributing to the company across all classes") List<SourceDto> sources,
      @Schema(description = "Every equity issue and bond issuer of the group across all classes") List<IssueDto> issues) {
  }

  @Schema(description = "One equity issue or bond issuer of a company row")
  public record IssueDto(@Schema(description = "Unique key across equity issues and bond issuers") String rowId,
      @Schema(description = "LISTING for an equity issue, BOND_ISSUER for a bond issuer") ReportRowType rowType,
      @Schema(description = "Equity issue, null for a bond issuer") Integer idEquityIssue,
      @Schema(description = "Bond issuer, null for an equity issue") Integer idBondIssuer,
      @Schema(description = "ISIN, null for a listing without ISIN or a bond issuer") String isin,
      @Schema(description = "Name of the issue or issuer") String name,
      @Schema(description = "Canonical sector, null when unclassified") EconomicSector sector,
      @Schema(description = "Issuer country") String countryCode,
      @Schema(description = "Global security of this equity ISIN for navigation") Integer idSecuritycurrency,
      @Schema(description = "Exposure through direct holdings") double direct,
      @Schema(description = "Exposure through funds") double throughFunds,
      @Schema(description = "Net exposure to this issue or issuer") double amount,
      @Schema(description = "Exposure in the issuer country's local currency; non-null on BOND_ISSUER items, null on LISTING items") Double localCurrencyAmount,
      @Schema(description = "Exposure in a currency other than the issuer country's currency; non-null on BOND_ISSUER items, null on LISTING items") Double hardCurrencyAmount,
      @Schema(description = "Exposure whose currency or country currency is unknown; non-null on BOND_ISSUER items, null on LISTING items") Double unknownCurrencyAmount,
      @JsonIgnore List<SourceDto> sources) {
    public IssueDto {
      sources = sources == null ? List.of() : List.copyOf(sources);
    }
  }

  @Schema(description = """
      Contribution of one held position to a row. The weight is the signed fraction of the instrument in the row and
      is null for a direct holding, a leverage offset, a position outside the classification and cash. Exposure is the
      whole position and is repeated on every slice.""")
  public record SourceDto(
      @Schema(description = "Held security; negative for a cash account") Integer idSecuritycurrency,
      @Schema(description = "Name of the security or cash account") String name,
      @Schema(description = "Unrounded account value of the position in the reporting currency") double accountValueSecurityMC,
      @Schema(description = "Leverage factor of the held instrument; 1 for cash and positions outside the classification") double leverageFactor,
      @Schema(description = """
          Signed exposure of the whole position in the reporting currency. For a CFD this is the notional; for every
          other classified position it is the account value times the leverage factor. Cash and positions outside the
          classification repeat their account value""") double exposure,
      @Schema(description = "Signed fraction of the instrument attributed to the row") Double weight,
      @Schema(description = "Attributed amount in the reporting currency") double amount) {
  }

  @Schema(description = """
      Header of a looked-through instrument. Identified part, remainder, other-assets part and leverage offset sum to
      the account value.""")
  public record FundDto(@Schema(description = "Held security") Integer idSecuritycurrency,
      @Schema(description = "Name of the security") String name,
      @Schema(description = "Unrounded account value in the reporting currency") double accountValueSecurityMC,
      @Schema(description = "Leverage factor of the held instrument") double leverageFactor, @Schema(description = """
          Signed exposure distributed across the composition. For a CFD this is the notional; otherwise the account
          value times the leverage factor""") double exposure,
      @Schema(description = "Exposure attributed to identified equity issues and bond issuers") double identified,
      @Schema(description = "Exposure that the published composition does not break down") double remainder,
      @Schema(description = "Exposure to other assets such as fund cash, money market, commodities and derivatives") double nonEquity,
      @Schema(description = "Account value minus exposure") double leverageResidual,
      @Schema(description = "Sum of the signed weights of the identified equity and bond holdings; null without a profile") Double identifiedWeight,
      @Schema(description = "Other-assets weight of the published profile; null without a profile") Double nonEquityWeight,
      @Schema(description = "Number of identified equity issues and bond issuer sleeve holdings") int holdingCount,
      @Schema(description = "Origin and state of the published profile") ProfileDto profile) {
  }

  @Schema(description = """
      A row closing the company rows on the class total or denominator. A PRIVATE_POSITION or NOT_IDENTIFIED row belongs
      to one held security; the other kinds collect the contributions of all positions.""")
  public record ClosingRowDto(@Schema(description = "Stable key unique within the grouping") String rowId,
      @Schema(description = "Reporting asset class, null for pooled rows of totalClosingRows") AssetclassType assetclassType,
      @Schema(description = "Kind of the row") ReportRowType rowType,
      @Schema(description = "Held security of a single-position row, otherwise null") Integer idSecuritycurrency,
      @Schema(description = "Name of that security or private bond issuer, otherwise null") String name,
      @Schema(description = "Signed sum of the contributions") double amount,
      @Schema(description = "Amount in percentage points of the denominator") Double percentage,
      @Schema(description = "Amount in percentage points of the total of its asset class, null for totalClosingRows") Double percentageOfAssetclass,
      @Schema(description = "Positions contributing to the row") List<SourceDto> sources) {
  }

  @Schema(description = "Summary of the largest company in a concentration block")
  public record LargestCompanyDto(
      @Schema(description = "Company key, null for a single listing or bond issuer") String companyKey,
      @Schema(description = "ISIN of the lead equity issue, null without one") String isin,
      @Schema(description = "Name of the lead issue or issuer") String name,
      @Schema(description = "Net exposure in the reporting currency") double amount,
      @Schema(description = "Share in percentage points of the concentration denominator") Double percentage,
      @Schema(description = "Number of held positions contributing to this company") int sourceCount) {
  }

  @Schema(description = """
      Concentration on the denominator of the rows (portfolio denominator across classes, class total within a class),
      never scaled up to the identified part. Percentages are null when the denominator is not positive.""")
  public record ConcentrationDto(
      @Schema(description = "Number of companies with a positive net total") int companyCount,
      @Schema(description = "Sum of the ten largest positive company totals") double topTenAmount,
      @Schema(description = "Share of the ten largest companies") Double topTenPercentage,
      @Schema(description = "The company of rank one, null without one") LargestCompanyDto largestCompany,
      @Schema(description = "Economic sector with the largest positive exposure, null without one") EconomicSector largestSector,
      @Schema(description = "Exposure to the largest sector") double largestSectorAmount,
      @Schema(description = "Share of the largest sector") Double largestSectorPercentage,
      @Schema(description = "Share of gross exposure attributed to an economic sector, including aggregated profiles") Double sectorCoverage,
      @Schema(description = "Share of gross exposure attributed to identified equity issues and bond issuers") Double companyCoverage) {
  }

  @Schema(description = "Corporate and unclassified bond issuers without a company key, which cannot yet join a company's shares")
  public record UnreviewedIssuersDto(
      @Schema(description = "Number of distinct bond issuers without company key") int count,
      @Schema(description = "Summed signed exposure of those bond issuers in the reporting currency") double amount) {
  }
}
