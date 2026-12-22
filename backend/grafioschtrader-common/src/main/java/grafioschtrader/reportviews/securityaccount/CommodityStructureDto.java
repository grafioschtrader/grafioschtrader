package grafioschtrader.reportviews.securityaccount;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

import grafioschtrader.reportviews.securityaccount.LookThroughDto.SourceDto;
import grafioschtrader.types.CommodityGroup;
import grafioschtrader.types.CommodityType;
import grafioschtrader.types.ReportRowType;
import io.swagger.v3.oas.annotations.media.Schema;

/** Commodity exposure breakdown of the held {@code COMMODITIES} positions in the reporting currency. */
@Schema(description = """
    Signed commodity exposures grouped by commodity group and, unless groupOnly is true, by individual commodity type.
    Closing rows reconcile the sum of rows with the signed denominator of the commodity positions.""")
public record CommodityStructureDto(@Schema(description = "Reporting currency of every amount") String currency,
    @Schema(description = "True when individual commodities are aggregated to their economic commodity group") boolean groupOnly,
    @Schema(description = "Economic commodity rows in group order followed by closing rows") List<CommodityStructureRowDto> rows,
    @Schema(description = "Signed totals per occurring economic commodity group, filled in both modes") List<CommodityGroupTotalDto> groupTotals,
    @Schema(description = "Signed sum of the commodity position account values in the reporting currency") double denominator,
    @Schema(description = """
        Sum of the positive rows without the leverage residual, the area of the positive side of treemap and
        sunburst""") double positiveTotal, @Schema(description = """
        Signed sum of the negative rows without the leverage residual, the area of the negative side of treemap and
        sunburst; positiveTotal, negativeTotal and leverageResidual sum to the denominator""") double negativeTotal,
    @Schema(description = """
        Signed sum of the leverage residual rows, which treemap and sunburst name in a note instead of drawing""") double leverageResidual,
    @Schema(description = """
        Gross share (in percentage points) of classified commodity exposure assigned to an economic commodity group;
        null when gross classified exposure is zero""") Double groupCoverage, @Schema(description = """
        Gross share (in percentage points) of classified commodity exposure assigned to a concrete commodity type;
        null when gross classified exposure is zero""") Double typeCoverage, @Schema(description = """
        Gross share (in percentage points) of classified commodity exposure in NON_COMMODITY (cash/collateral);
        null when gross classified exposure is zero""") Double nonCommodityShare,
    @Schema(description = "Publication dates and warnings, written at the top level") @JsonUnwrapped SectorReportInfoDto sectorInfo) {

  @Schema(description = "One commodity group row, individual commodity row or closing row")
  public record CommodityStructureRowDto(
      @Schema(description = "Stable key such as COMMODITIES/COMMODITY_TYPE/PRECIOUS_METALS/GOLD") String rowId,
      @Schema(description = "COMMODITY_GROUP, COMMODITY_TYPE or one of the closing row types") ReportRowType rowType,
      @Schema(description = "Economic commodity group on economic rows, null on closing rows") CommodityGroup commodityGroup,
      @Schema(description = "Concrete type or OTHER on COMMODITY_TYPE rows, null on COMMODITY_GROUP and closing rows") CommodityType commodityType,
      @Schema(description = "Signed sum of the contributions in the reporting currency") double amount,
      @Schema(description = "Share of the denominator in percentage points, null when it is not positive") Double percentage,
      @Schema(description = """
          Share of the owning group total in percentage points on COMMODITY_TYPE rows; null when groupOnly is true,
          on closing rows or when the group total is not positive""") Double percentageOfGroup,
      @Schema(description = "Positions contributing to this row") List<SourceDto> sources) {
  }

  @Schema(description = "Signed total and chart side sums of one economic commodity group")
  public record CommodityGroupTotalDto(@Schema(description = "Economic commodity group") CommodityGroup commodityGroup,
      @Schema(description = "Signed net amount of the group in the reporting currency") double amount,
      @Schema(description = "Share of the denominator in percentage points, null when it is not positive") Double percentage,
      @Schema(description = "Sum of positive leaves belonging to this group") double positiveAmount,
      @Schema(description = "Signed sum of negative leaves belonging to this group") double negativeAmount) {
  }
}
