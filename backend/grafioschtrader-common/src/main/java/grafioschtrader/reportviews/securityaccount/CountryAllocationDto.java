package grafioschtrader.reportviews.securityaccount;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

import grafioschtrader.reportviews.securityaccount.LookThroughDto.SourceDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.AssetclassTotalDto;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.MarketClass;
import grafioschtrader.types.ReportRowType;
import io.swagger.v3.oas.annotations.media.Schema;

/** Country allocation of the positions in the reporting currency. Percentages are percentage points. */
@Schema(description = """
    Signed positions attributed to the countries of equity issues and bond issuers by reporting asset class.
    The rows include unknown countries, leverage offsets, instruments outside the classification and optional cash.
    Their amounts sum to the denominator before rounding.""")
public record CountryAllocationDto(@Schema(description = "Reporting currency of every amount") String currency,
    @Schema(description = "Country rows followed by the closing rows of each asset class") List<CountryRowDto> rows,
    @Schema(description = "Signed class totals in the order of the rows") List<AssetclassTotalDto> assetclassTotals,
    @Schema(description = "Account value of the securities, with the cash accounts when requested") double denominator,
    @Schema(description = """
        Sum of the positive rows without the leverage residual, the area of the positive side of treemap and
        sunburst""") double positiveTotal, @Schema(description = """
        Signed sum of the negative rows without the leverage residual, the area of the negative side of treemap and
        sunburst; positiveTotal, negativeTotal and leverageResidual sum to the denominator""") double negativeTotal,
    @Schema(description = """
        Signed sum of the leverage residual rows, which treemap and sunburst name in a note instead of drawing""") double leverageResidual,
    @Schema(description = "Whether cash accounts enter the allocation") boolean includeCash,
    @Schema(description = "Distinct known countries across all classes") long countryCount,
    @Schema(description = "Percentage of gross exposure attributed to a country") Double countryCoverage,
    @Schema(description = "Gross percentage known only by location of risk") Double locationOfRiskPercentage,
    @Schema(description = "Publication dates and warnings") @JsonUnwrapped SectorReportInfoDto sectorInfo) {

  @Schema(description = "One country or closing row within a reporting asset class")
  public record CountryRowDto(@Schema(description = "Stable key such as FIXED_INCOME/COUNTRY/CH") String rowId,
      @Schema(description = "Reporting asset class of this row") AssetclassType assetclassType,
      @Schema(description = "COUNTRY or the kind of closing row") ReportRowType rowType,
      @Schema(description = "ISO 3166 alpha-2 code, null for closing rows") String countryCode,
      @Schema(description = "Market class, null for closing rows and unclassified countries") MarketClass marketClass,
      @Schema(description = "Signed sum of the contributions") double amount,
      @Schema(description = "Share of the denominator, null when it is not positive") Double percentage,
      @Schema(description = "Share of the class total, null when it is not positive") Double percentageOfAssetclass,
      @Schema(description = "Signed part whose country is only a location of risk") double locationOfRiskAmount,
      @Schema(description = """
          Positions contributing to this row. The weight is the summed fraction of a fund in this class and country
          and null for a position attributed as a whole.""") List<SourceDto> sources) {
  }
}
