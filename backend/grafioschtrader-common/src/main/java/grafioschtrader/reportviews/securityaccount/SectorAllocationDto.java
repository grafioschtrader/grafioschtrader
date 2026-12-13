package grafioschtrader.reportviews.securityaccount;

import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

import grafiosch.BaseConstants;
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
    Signed account values attributed to economic sectors or macro groups. The denominator includes cash accounts
    only when requested. All amounts are in the reporting currency.""")
public record SectorAllocationDto(@Schema(description = "Reporting currency of every amount") String currency,
    @Schema(description = """
        Sector or macro rows first, then NON_EQUITY, UNCLASSIFIED and the reconciliation rows; together they sum to
        the denominator before rounding""") List<RowDto> rows,
    @Schema(description = "Account value of the securities, with the cash accounts when requested") double denominator,
    @Schema(description = "Coverage of the gross contributions") CoverageDto coverage,
    @Schema(description = "Publication dates and warnings, written at the top level")
    @JsonUnwrapped SectorReportInfoDto sectorInfo) {

  @Schema(description = """
      A sector, macro group or reconciliation row. Percentage is in percentage points and is null when the
      denominator is not positive. A macro row retains the contributing sectors in its drill-down.""")
  public record RowDto(@Schema(description = "Kind of the row") ReportRowType rowType,
      @Schema(description = "Sector of a SECTOR, NON_EQUITY or UNCLASSIFIED row, otherwise null") EconomicSector sector,
      @Schema(description = "Macro group of a MACRO_GROUP row, otherwise null") SectorMacroGroup macroGroup,
      @Schema(description = "Signed sum of the contributions in the reporting currency") double amount,
      @Schema(description = "Amount in percentage points of the denominator") Double percentage,
      @Schema(description = "Positions contributing to this row") List<ContributionDto> contributions) {
  }

  @Schema(description = """
      Contribution of one holding at its unrounded account value. The weight is a signed fraction and is absent
      for cash, margin instruments and the computed leverage difference.""")
  public record ContributionDto(
      @Schema(description = "Held security; negative for a cash account")
      Integer idSecuritycurrency,
      @Schema(description = "Name of the security or cash account") String name,
      @Schema(description = "Unrounded account value of the position in the reporting currency")
      double accountValueSecurityMC,
      @Schema(description = "Leverage factor of the instrument; 1 for cash and margin instruments")
      double leverageFactor,
      @Schema(description = "Sector of this share of the position, null for a balance row") EconomicSector sector,
      @Schema(description = "Signed fraction of the instrument in this sector") Double weight,
      @Schema(description = "Attributed amount: account value times leverage factor times weight") double amount,
      @Schema(description = "Origin of the distribution; null for cash and margin instruments") ProfileDto profile) {
  }

  @Schema(description = """
      Source and quality of the distribution. For a proxy, the target supplies the composition and taxonomy.
      A position awaiting its first publication can already require confirmation.""")
  public record ProfileDto(
      @Schema(description = "Kind of the published composition; null without a profile")
      CompositionKind compositionKind,
      @Schema(description = "How the sectors were assigned") SectorAssignment sectorAssignment,
      @Schema(description = "Source of the published profile of the held security") SectorSource source,
      @Schema(description = "Taxonomy family of the provider, only for a PROVIDER assignment") SectorTaxonomy taxonomy,
      @Schema(description = "Proxy security that supplies the composition, otherwise null")
      Integer idCompositionSecuritycurrency,
      @Schema(description = "Name of the proxy security") String proxyName,
      @Schema(description = "Quality of the published profile") SectorQuality quality,
      @Schema(description = "Date the source states for the composition")
      @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate asOfDate,
      @Schema(description = "Holdings are published while the replication method is not confirmed")
      boolean replicationUnconfirmed,
      @Schema(description = "A sector decision waits for the confirmation of an administrator")
      boolean needsConfirmation,
      @Schema(description = "The published distribution is about to be recalculated") boolean recomputePending,
      @Schema(description = "Gross weight of holdings without an identified equity issue")
      Double unidentifiedGrossWeight,
      @Schema(description = "Gross weight of holdings whose provider value is not mapped")
      Double unresolvedGrossWeight) {
  }

  @Schema(description = """
      Coverage in percentage points of gross contributions. Canonical and estimated shares refer to economic
      exposure only. Cash accounts, margin instruments and leverage differences do not enter the calculation.""")
  public record CoverageDto(@Schema(description = "Share with an economic sector") Double economic,
      @Schema(description = "Within the economic share, the part assigned canonically") Double canonical,
      @Schema(description = "Within the economic share, the part estimated from the asset class")
      Double categoryEstimate,
      @Schema(description = "Share of NON_EQUITY") Double nonEquity,
      @Schema(description = "Share of UNCLASSIFIED") Double unclassified) {
  }
}
