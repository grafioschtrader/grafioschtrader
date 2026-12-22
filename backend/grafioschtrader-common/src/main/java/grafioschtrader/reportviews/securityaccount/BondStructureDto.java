package grafioschtrader.reportviews.securityaccount;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

import grafioschtrader.reportviews.securityaccount.LookThroughDto.SourceDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.AssetclassTotalDto;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.BondIssuerType;
import grafioschtrader.types.MarketClass;
import grafioschtrader.types.ReportRowType;
import io.swagger.v3.oas.annotations.media.Schema;

/** Debt structure of the positions in the reporting currency. Percentages are percentage points. */
@Schema(description = """
    Signed debt positions grouped by reporting asset class, bond issuer type and market class of the issuer's country.
    Closing rows reconcile each class with the look-through class total. All amounts are in the reporting currency.""")
public record BondStructureDto(@Schema(description = "Reporting currency of every amount") String currency,
    @Schema(description = "Issuer-type and market-class rows followed by the closing rows of each bond class") List<BondStructureRowDto> rows,
    @Schema(description = "Signed totals of the bond reporting classes in the order of the rows") List<AssetclassTotalDto> assetclassTotals,
    @Schema(description = "Signed sum of the bond reporting class totals in the reporting currency") double denominator,
    @Schema(description = """
        Sum of the positive rows without the leverage residual, the area of the positive side of treemap and
        sunburst""") double positiveTotal, @Schema(description = """
        Signed sum of the negative rows without the leverage residual, the area of the negative side of treemap and
        sunburst; positiveTotal, negativeTotal and leverageResidual sum to the denominator""") double negativeTotal,
    @Schema(description = """
        Signed sum of the leverage residual rows, which treemap and sunburst name in a note instead of drawing""") double leverageResidual,
    @Schema(description = """
        Percentage of gross BOND_GROUP exposure with a known issuer type (excluding UNKNOWN); null when there is no
        BOND_GROUP exposure""") Double issuerTypeCoverage, @Schema(description = """
        Percentage of gross BOND_GROUP exposure with a known market class; null when there is no BOND_GROUP
        exposure""") Double marketClassCoverage,
    @Schema(description = "Publication dates and warnings, written at the top level") @JsonUnwrapped SectorReportInfoDto sectorInfo) {

  @Schema(description = "One issuer-type/market-class group or closing row within a bond reporting asset class")
  public record BondStructureRowDto(
      @Schema(description = "Stable key such as FIXED_INCOME/BOND_GROUP/SOVEREIGN/DEVELOPED") String rowId,
      @Schema(description = "Reporting asset class of this row") AssetclassType assetclassType,
      @Schema(description = "BOND_GROUP for issuer-type rows, or the kind of closing row") ReportRowType rowType,
      @Schema(description = "Bond issuer type on BOND_GROUP rows, null on closing rows") BondIssuerType issuerType,
      @Schema(description = "Market class of the issuer country on BOND_GROUP rows, null when unclassified or on closing rows") MarketClass marketClass,
      @Schema(description = "Signed sum of the contributions in the reporting currency") double amount,
      @Schema(description = "Share of the denominator in percentage points, null when it is not positive") Double percentage,
      @Schema(description = "Share of the class total in percentage points, null when it is not positive") Double percentageOfAssetclass,
      @Schema(description = "Positions contributing to this row") List<SourceDto> sources,
      @Schema(description = "Exposure in the issuer country's local currency; non-null on BOND_GROUP rows, null on closing rows") Double localCurrencyAmount,
      @Schema(description = "Exposure in a currency other than the issuer country's currency; non-null on BOND_GROUP rows, null on closing rows") Double hardCurrencyAmount,
      @Schema(description = "Exposure whose currency or country currency is unknown; non-null on BOND_GROUP rows, null on closing rows") Double unknownCurrencyAmount) {
  }
}
