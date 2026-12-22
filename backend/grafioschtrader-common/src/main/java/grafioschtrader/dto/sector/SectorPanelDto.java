package grafioschtrader.dto.sector;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CommodityGroup;
import grafioschtrader.types.CommodityType;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.DecisionOrigin;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorAssignment;
import grafioschtrader.types.SectorCheck;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorQuality;
import grafioschtrader.types.SectorSleeve;
import grafioschtrader.types.SectorSource;
import io.swagger.v3.oas.annotations.media.Schema;

/** Everything the sector panel of one security shows, together with the actions the caller may perform. */
@Schema(description = """
    Published sector profile, decisions, last attempts and composition of one security that the active tenant can
    read. The permissions say which panel actions the caller may perform; the backend checks them again.""")
public record SectorPanelDto(@Schema(description = "The security") Integer idSecuritycurrency,
    @Schema(description = "Name of the security") String name,
    @Schema(description = "ISIN of the security, if any") String isin,
    @Schema(description = "The security belongs to one tenant only") boolean privateSecurity,
    @Schema(description = "Leverage factor of the instrument; negative for a short product") float leverageFactor,
    @Schema(description = "A share held directly, classified through its equity issue") boolean directEquity,
    @Schema(description = "A fixed-income or convertible bond held directly, classified by a single issuer sector") boolean directBond,
    @Schema(description = "Asset class of the security") AssetclassType assetclassType,
    @Schema(description = "The price is derived from other instruments") boolean derived,
    @Schema(description = "Decisions on replication, proxy and issuer; null before the first load") ConfigDto config,
    @Schema(description = "Published profile; null while the security has none") ProfileDto profile,
    @Schema(description = "Published sector distribution, largest weight first") List<WeightDto> weights,
    @Schema(description = "Published commodity distribution for commodity instruments, empty otherwise") List<CommodityWeightDto> commodityWeights,
    @Schema(description = "Largest constituents of the published holdings by absolute weight") List<ConstituentDto> topConstituents,
    @Schema(description = "Number of all holdings rows of the published composition") int constituentCount,
    @Schema(description = "Last attempt per source and dataset, newest first") List<AttemptDto> attempts,
    @Schema(description = "Equity issue of a public direct equity, otherwise null") IssueDto issue,
    @Schema(description = "Issuer of a direct bond, if known") BondIssuerDto bondIssuer,
    @Schema(description = "Holdings are published while the replication method is not confirmed") boolean replicationUnconfirmed,
    @Schema(description = """
        A short product whose stored leverage factor is 1 would appear long in the reports""") boolean shortWarning,
    @Schema(description = "Actions the caller may perform") PermissionsDto permissions,
    @Schema(description = "Import limits of a private security; null for a public one") LimitsDto limits) {

  @Schema(description = "Decisions per security that govern which composition is loaded")
  public record ConfigDto(@Schema(description = "Replication method") Replication replication,
      @Schema(description = "Who decided the replication method") DecisionOrigin replicationOrigin,
      @Schema(description = "Provider confirmed for the economic exposure of a synthetic fund") SectorSource aggregateSource,
      @Schema(description = "Security supplying the composition, if any") Integer idProxySecuritycurrency,
      @Schema(description = "Name of that security") String proxyName,
      @Schema(description = "Who chose the proxy") DecisionOrigin proxyOrigin,
      @Schema(description = "Issuer whose holdings file is read with the issuer reference") SectorSource issuerSource,
      @Schema(description = """
          iShares product number, SPDR ticker, VanEck fund ticker or the ISIN of an Xtrackers, Invesco UCITS,
          Amundi or L&G fund""") String issuerRef,
      @Schema(description = "A manual decision waits for confirmation after an identity change") boolean needsConfirmation,
      @Schema(description = "UTC time of a pending refresh request, otherwise null") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_TIME_FORMAT) LocalDateTime refreshRequestedTime) {
  }

  @Schema(description = "The published state of the security")
  public record ProfileDto(@Schema(description = "Source of the published composition") SectorSource source,
      @Schema(description = "Kind of the composition") CompositionKind compositionKind,
      @Schema(description = "How the sectors were assigned") SectorAssignment sectorAssignment,
      @Schema(description = "Proxy target whose composition was copied") Integer idCompositionSecuritycurrency,
      @Schema(description = "Name of the proxy target") String compositionName,
      @Schema(description = "Original source of the proxy target's profile") SectorSource compositionSource,
      @Schema(description = "Quality of the composition") SectorQuality quality,
      @Schema(description = "Date the source states for the composition") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate asOfDate,
      @Schema(description = "Date of the last successful publication") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate publishedDate,
      @Schema(description = "UTC time the composition was fetched or entered") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_TIME_FORMAT) LocalDateTime fetchedTime,
      @Schema(description = "UTC time of the last calculation") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_TIME_FORMAT) LocalDateTime computedTime,
      @Schema(description = "Gross weight of all rows") Double grossWeight,
      @Schema(description = "Net weight of equity rows") Double equityWeight,
      @Schema(description = "Net weight of equity rows with an identified issue") Double identifiedWeight,
      @Schema(description = "Net weight of non-equity rows") Double nonEquityWeight,
      @Schema(description = "Gross weight of rows whose provider key is not mapped") Double unresolvedGrossWeight,
      @Schema(description = "Gross weight of equity rows without an identified issue") Double unidentifiedGrossWeight,
      @Schema(description = "The distribution is about to be recalculated") boolean recomputePending,
      @Schema(description = "Reason of a manual distribution or imported file") String manualReason,
      @Schema(description = "Nickname of the user who entered it") String manualUser,
      @Schema(description = """
          Source of the composition at the GTNet peer that supplied it; null for a local source and for an origin this
          version does not know""") SectorSource originSource,
      @Schema(description = """
          Domain of the GTNet peer that supplied the composition; null for a local source and after the deletion of the
          peer""") String peerDomain) {
  }

  @Schema(description = "Share of one economic sector within one asset class sleeve")
  public record WeightDto(@Schema(description = "Asset class sleeve") SectorSleeve sleeve,
      @Schema(description = "Economic sector") EconomicSector sector,
      @Schema(description = "Signed fraction of the whole instrument") double weight) {
  }

  @Schema(description = "Share of one commodity group and concrete type or group remainder")
  public record CommodityWeightDto(@Schema(description = "Commodity group") CommodityGroup commodityGroup,
      @Schema(description = "Commodity type within the group, or OTHER for a group remainder") CommodityType commodityType,
      @Schema(description = "Signed net fraction of the whole instrument") double weight,
      @Schema(description = "Sum of absolute source weights before netting") double grossWeight) {
  }

  @Schema(description = "One constituent of the published holdings")
  public record ConstituentDto(@Schema(description = "Equity issue of the row") Integer idEquityIssue,
      @Schema(description = "ISIN of the issue") String isin,
      @Schema(description = "Name of the issue, or the name in a private file") String name,
      @Schema(description = "Canonical sector, or the sector named in a private file") EconomicSector sector,
      @Schema(description = "Signed net weight") double weight,
      @Schema(description = "Original gross weight") double grossWeight) {
  }

  @Schema(description = "Last attempt of one source and dataset")
  public record AttemptDto(@Schema(description = "Source asked") SectorSource source,
      @Schema(description = "Dataset of the source") String dataset,
      @Schema(description = "UTC time of the attempt") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_TIME_FORMAT) LocalDateTime attemptTime,
      @Schema(description = "Outcome of the attempt") SectorOutcome outcome,
      @Schema(description = "HTTP status of a failed request") Short httpStatus,
      @Schema(description = "Reason given for the outcome") String reason,
      @Schema(description = "Date the answer states for its content") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate asOfDate,
      @Schema(description = "Number of provider keys without a mapping") int unmappedCount,
      @Schema(description = "Number of equity rows without a unique issue") int unresolvedCount,
      @Schema(description = "Consecutive failed attempts") int retryCount,
      @Schema(description = "Earliest date of the next automatic attempt") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate nextDue) {
  }

  @Schema(description = "Canonical classification of the equity issue of a direct share")
  public record IssueDto(@Schema(description = "Equity issue") Integer idEquityIssue,
      @Schema(description = "Canonical sector") EconomicSector sector,
      @Schema(description = "Source of the canonical sector") SectorSource sectorSource,
      @Schema(description = "Agreement of the sources") SectorCheck sectorCheck,
      @Schema(description = "Date the source states for the sector") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate sectorAsOf,
      @Schema(description = "Reason of a manual sector") String manualReason,
      @Schema(description = """
          Source of the sector at the GTNet peer that supplied it; null for a sector of a local source and for an
          origin this version does not know""") SectorSource originSource,
      @Schema(description = """
          Domain of the GTNet peer that supplied the sector; null for a sector of a local source and after the
          deletion of the peer""") String peerDomain) {
  }

  @Schema(description = "Issuer of a direct bond. A private name has no shared identifier.")
  public record BondIssuerDto(@Schema(description = "Shared issuer id") Integer idBondIssuer,
      @Schema(description = "Issuer key, null for a private name") String issuerKey,
      @Schema(description = "Issuer name, if available") String name) {
  }

  @Schema(description = "Panel actions the caller may perform")
  public record PermissionsDto(@Schema(description = "Set the issuer reference") boolean issuerReference,
      @Schema(description = "Confirm the replication method") boolean replication,
      @Schema(description = "Request an immediate refresh") boolean refresh,
      @Schema(description = "Choose or withdraw a proxy") boolean proxy,
      @Schema(description = "Enter a manual distribution") boolean distribution,
      @Schema(description = "Import a holdings file") boolean holdingsFile,
      @Schema(description = "Remove the manual distribution or imported file") boolean removeManual,
      @Schema(description = "Confirm a manual decision after an identity change") boolean confirm,
      @Schema(description = "Set the canonical sector of the equity issue") boolean issueSector,
      @Schema(description = "Choose the issuer of a direct bond") boolean bondIssuer,
      @Schema(description = "Enter a manual commodity distribution") boolean editCommodityDistribution) {
  }

  @Schema(description = "Configured limits for the import of a private security")
  public record LimitsDto(@Schema(description = "Maximum rows of one holdings file") int fileMaxRows,
      @Schema(description = "Maximum new equity issues one file may create") int fileMaxNewIssues,
      @Schema(description = "Maximum holdings rows of all private funds of the tenant") int tenantMaxRows,
      @Schema(description = "Daily allowance of holdings rows; null when unlimited") Integer holdingsRowsPerDay,
      @Schema(description = "Holdings rows already imported today") int holdingsRowsToday,
      @Schema(description = "Daily allowance of manual distributions; null when unlimited") Integer distributionsPerDay,
      @Schema(description = "Manual distributions already saved today") int distributionsToday) {
  }
}
