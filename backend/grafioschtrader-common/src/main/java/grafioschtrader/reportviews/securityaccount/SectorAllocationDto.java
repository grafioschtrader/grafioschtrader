package grafioschtrader.reportviews.securityaccount;

import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

import grafiosch.BaseConstants;
import grafioschtrader.sector.ReportSides;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.ReportRowType;
import grafioschtrader.types.SectorAssignment;
import grafioschtrader.types.SectorMacroGroup;
import grafioschtrader.types.SectorQuality;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.SectorTaxonomy;
import io.swagger.v3.oas.annotations.media.Schema;

/** Split allocation in the reporting currency. Percentages are percentage points, weights are signed fractions. */
@Schema(description = """
    Signed account values attributed first to asset classes, then to economic sectors or macro groups. The
    denominator includes cash accounts only when requested. All amounts are in the reporting currency.""")
public record SectorAllocationDto(@Schema(description = "Reporting currency of every amount") String currency,
    @Schema(description = """
        Leaves ordered by asset class; within a class the sector or macro rows first, then NON_EQUITY, UNCLASSIFIED
        and the reconciliation rows. Together they sum to the denominator before rounding""") List<RowDto> rows,
    @Schema(description = """
        One entry per asset class that has a leaf, in the order of the leaves; the class totals sum to the
        denominator before rounding""") List<AssetclassTotalDto> assetclassTotals,
    @Schema(description = "Account value of the securities, with the cash accounts when requested") double denominator,
    @Schema(description = """
        Sum of the positive leaves without the leverage residual, the area of the positive side of treemap and
        sunburst""") double positiveTotal, @Schema(description = """
        Signed sum of the negative leaves without the leverage residual, the area of the negative side of treemap and
        sunburst; positiveTotal, negativeTotal and leverageResidual sum to the denominator""") double negativeTotal,
    @Schema(description = """
        Signed sum of the leverage residual rows, which treemap and sunburst name in a note instead of drawing""") double leverageResidual,
    @Schema(description = "Coverage of the gross contributions") CoverageDto coverage,
    @Schema(description = "Publication dates and warnings, written at the top level") @JsonUnwrapped SectorReportInfoDto sectorInfo) {

  @Schema(description = """
      A sector, macro group or reconciliation row of one asset class. Percentages are in percentage points; the share
      of the report is null when the denominator is not positive, the share of the class when the class total is not
      positive. A macro row retains the contributing sectors in its drill-down.""")
  public record RowDto(@Schema(description = """
      Stable key of the leaf built from enum names, such as EQUITIES/SECTOR/TECHNOLOGY or CURRENCY_CASH/CASH; also
      the node id of the chart""") String rowId,
      @Schema(description = """
          Reporting asset class: the class of the held instrument, or the known sleeve of a multi-asset fund""") AssetclassType assetclassType,
      @Schema(description = "Kind of the row") ReportRowType rowType,
      @Schema(description = "Sector of a SECTOR, NON_EQUITY or UNCLASSIFIED row, otherwise null") EconomicSector sector,
      @Schema(description = "Macro group of a MACRO_GROUP row, otherwise null") SectorMacroGroup macroGroup,
      @Schema(description = "Signed sum of the contributions in the reporting currency") double amount,
      @Schema(description = "Amount in percentage points of the denominator") Double percentage,
      @Schema(description = "Amount in percentage points of the total of its asset class") Double percentageOfAssetclass,
      @Schema(description = "Positions contributing to this row") List<ContributionDto> contributions) {
  }

  @Schema(description = """
      Signed total of the leaves of one asset class. Percentage is in percentage points of the denominator and is
      null when the denominator is not positive. The amount splits into the positive side, the negative side and the
      leverage residual.""")
  public record AssetclassTotalDto(@Schema(description = "Reporting asset class") AssetclassType assetclassType,
      @Schema(description = "Signed sum of the leaves of this class in the reporting currency") double amount,
      @Schema(description = "Amount in percentage points of the denominator") Double percentage,
      @Schema(description = "Sum of the positive leaves of this class without the leverage residual") double positiveAmount,
      @Schema(description = "Signed sum of the negative leaves of this class without the leverage residual") double negativeAmount,
      @Schema(description = "Signed sum of the leverage residual rows of this class") double leverageResidual) {

    /**
     * Creates the total of one class.
     *
     * @param assetclassType reporting asset class
     * @param amount         signed sum of the leaves of the class
     * @param sides          the same leaves split by sign
     * @param denominator    denominator of the report for the percentage
     * @return the class total
     */
    public static AssetclassTotalDto of(AssetclassType assetclassType, double amount, ReportSides sides,
        double denominator) {
      return new AssetclassTotalDto(assetclassType, amount, denominator > 0 ? amount * 100.0 / denominator : null,
          sides.positive(), sides.negative(), sides.leverageResidual());
    }
  }

  @Schema(description = """
      Contribution of one holding. The weight is a signed fraction and is absent for cash, positions outside the
      classification and the computed leverage difference. Exposure is the whole position and is repeated on every
      slice, including the leverage residual.""")
  public record ContributionDto(
      @Schema(description = "Held security; negative for a cash account") Integer idSecuritycurrency,
      @Schema(description = "Name of the security or cash account") String name,
      @Schema(description = "Unrounded account value of the whole position in the reporting currency") double accountValueSecurityMC,
      @Schema(description = "Leverage factor of the instrument; 1 for cash and positions outside the classification") double leverageFactor,
      @Schema(description = """
          Signed exposure of the whole position in the reporting currency. For a CFD this is the notional; for every
          other classified position it is the account value times the leverage factor. Cash and positions outside the
          classification repeat their account value""") double exposure,
      @Schema(description = "Sector of this share of the position, null for a balance row") EconomicSector sector,
      @Schema(description = "Signed fraction of the whole instrument in this asset class and sector") Double weight,
      @Schema(description = "Attributed amount: exposure times weight") double amount, @Schema(description = """
          Origin of the distribution with the assignment of the contributing sleeve; null for cash and positions
          outside the classification""") ProfileDto profile) {
  }

  @Schema(description = """
      Source and quality of the distribution. For a proxy, the target supplies the composition and taxonomy.
      A position awaiting its first publication can already require confirmation.""")
  public record ProfileDto(
      @Schema(description = "Kind of the published composition; null without a profile") CompositionKind compositionKind,
      @Schema(description = "How the sectors were assigned") SectorAssignment sectorAssignment,
      @Schema(description = "Source of the published profile of the held security") SectorSource source,
      @Schema(description = "Taxonomy family of the provider, only for a PROVIDER assignment") SectorTaxonomy taxonomy,
      @Schema(description = "Proxy security that supplies the composition, otherwise null") Integer idCompositionSecuritycurrency,
      @Schema(description = "Name of the proxy security") String proxyName,
      @Schema(description = "Quality of the published profile") SectorQuality quality,
      @Schema(description = "Date the source states for the composition") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate asOfDate,
      @Schema(description = "Holdings are published while the replication method is not confirmed") boolean replicationUnconfirmed,
      @Schema(description = "A sector decision waits for the confirmation of an administrator") boolean needsConfirmation,
      @Schema(description = "The published distribution is about to be recalculated") boolean recomputePending,
      @Schema(description = "Gross weight of holdings without an identified equity issue") Double unidentifiedGrossWeight,
      @Schema(description = "Gross weight of holdings whose provider value is not mapped") Double unresolvedGrossWeight) {

    /**
     * Returns this profile with the assignment of one sleeve. A mixed fund can carry canonical equity sectors and
     * provider bond sectors in the same publication, and each contribution names the origin of its own sleeve.
     *
     * @param assignment origin of the sleeve's sectors
     * @param taxonomy   vocabulary of the provider, only for a PROVIDER assignment
     * @return a copy with the given assignment and taxonomy
     */
    public ProfileDto withAssignment(SectorAssignment assignment, SectorTaxonomy taxonomy) {
      return new ProfileDto(compositionKind, assignment, source, taxonomy, idCompositionSecuritycurrency, proxyName,
          quality, asOfDate, replicationUnconfirmed, needsConfirmation, recomputePending, unidentifiedGrossWeight,
          unresolvedGrossWeight);
    }
  }

  @Schema(description = """
      Coverage in percentage points of the gross exposure, the sum of the absolute exposures times the gross weights
      before netting. Canonical and estimated shares refer to the business sectors only. Cash accounts,
      positions outside the classification and leverage differences do not enter the calculation.""")
  public record CoverageDto(@Schema(description = "Share with a business sector") Double economic,
      @Schema(description = "Within the business sector share, the part assigned canonically") Double canonical,
      @Schema(description = "Within the business sector share, the part estimated from the asset class") Double categoryEstimate,
      @Schema(description = "Share of SOVEREIGN") Double sovereign,
      @Schema(description = "Share of government-related debt") Double governmentRelated,
      @Schema(description = "Share of corporate debt without a business sector") Double corporateUnspecified,
      @Schema(description = "Share of NON_EQUITY") Double nonEquity,
      @Schema(description = "Share of UNCLASSIFIED") Double unclassified) {
  }
}
