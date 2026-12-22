package grafioschtrader.dto.sector;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.types.CommodityGroup;
import grafioschtrader.types.CommodityType;
import grafioschtrader.types.CompanyKeyOrigin;
import grafioschtrader.types.DecisionOrigin;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.HoldingType;
import grafioschtrader.types.MarketClass;
import grafioschtrader.types.SectorCheck;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.SectorTaxonomy;
import io.swagger.v3.oas.annotations.media.Schema;

/** Rows of the administration views of the sector classification. */
public final class SectorAdminDto {

  private SectorAdminDto() {
  }

  @Schema(description = """
      A provider key observed without a mapping, aggregated over the last attempts of public securities and the
      observations of equity issues. Private holdings files never contribute.""")
  public record UnmappedKeyDto(@Schema(description = "Source of the key") SectorSource source,
      @Schema(description = "Provider dataset such as sector, bondSector, country, assetClass or exchange") String dataset,
      @Schema(description = "Key exactly as the provider spells it") String providerKey,
      @Schema(description = "Number of funds whose last attempt listed the key") int securityCount,
      @Schema(description = "Number of equity issues whose observation carries the key") int issueCount,
      @Schema(description = "Summed gross weight of the key over the affected funds") double weight,
      @Schema(description = "Names of up to five affected funds or issues") List<String> examples) {
  }

  @Schema(description = "Configured and observed countries, with unclassified countries first")
  public record MarketClassOverviewDto(@Schema(description = "Countries and exposure") List<MarketClassRowDto> rows,
      @Schema(description = "Available classifications in reporting order") List<MarketClass> marketClasses) {
  }

  @Schema(description = "Market classification and usage of a country across the installation")
  public record MarketClassRowDto(@Schema(description = "ISO 3166 alpha-2 code") String countryCode,
      @Schema(description = "Current classification, null if absent") MarketClass marketClass,
      @Schema(description = "Gross bond weight summed across funds, as a fraction") double bondWeight,
      @Schema(description = "Distinct bond issuers") int bondIssuerCount,
      @Schema(description = "Equity issues") int equityIssueCount) {
  }

  @Schema(description = "Mapped and unmapped provider keys")
  public record MappingOverviewDto(@Schema(description = "Existing mappings") List<MappingDto> mappings,
      @Schema(description = "Keys still without a mapping, largest weight first") List<UnmappedKeyDto> unmapped,
      @Schema(description = "Targets of a key of the dataset assetClass") List<HoldingType> assetClassTargets,
      @Schema(description = "Targets of a sector key") List<EconomicSector> sectorTargets,
      @Schema(description = "Taxonomy families a sector key may belong to") List<SectorTaxonomy> taxonomies,
      @Schema(description = "Targets of a key of the dataset commodityGroup") List<CommodityGroup> commodityGroups,
      @Schema(description = "Concrete targets of a key of the dataset commodityType") List<CommodityType> commodityTypes) {
  }

  @Schema(description = "One row of provider_value_map")
  public record MappingDto(@Schema(description = "Source of the key") SectorSource source,
      @Schema(description = "Dataset of the key") String dataset,
      @Schema(description = "Key exactly as the provider spells it") String providerKey,
      @Schema(description = "EconomicSector, HoldingType or MIC, depending on the dataset") String target,
      @Schema(description = "Taxonomy family of a sector key") SectorTaxonomy taxonomy) {
  }

  @Schema(description = "An equity issue whose sources disagree, whose merge is blocked or that has blocked listings")
  public record ConflictDto(@Schema(description = "Equity issue") Integer idEquityIssue,
      @Schema(description = "ISIN of the issue") String isin, @Schema(description = "Name of the issue") String name,
      @Schema(description = "Canonical sector") EconomicSector sector,
      @Schema(description = "Source of the canonical sector") SectorSource sectorSource,
      @Schema(description = "Agreement of the sources") SectorCheck sectorCheck,
      @Schema(description = "Reason of a manual sector") String manualReason,
      @Schema(description = "A merge with another issue waits for conflicting decisions to be withdrawn") boolean mergeBlocked,
      @Schema(description = "Key grouping share classes into a company, null for a single listing") String companyKey,
      @Schema(description = "Whether the key was proposed or decided by an administrator") CompanyKeyOrigin companyKeyOrigin,
      @Schema(description = """
          Other issue of a blocked merge, as far as the local FinanceDatabase index still links the two; both issues
          appear in the list""") List<Integer> mergePartners,
      @Schema(description = "Observations of every source") List<ObservationDto> observations,
      @Schema(description = "Listings blocked until the identity is checked") List<ListingDto> blockedListings) {
  }

  @Schema(description = "The last observation of one source and dataset for an issue")
  public record ObservationDto(@Schema(description = "Source") SectorSource source,
      @Schema(description = "Dataset") String dataset,
      @Schema(description = "Original key of the provider") String rawKey,
      @Schema(description = "Mapped sector, null without a mapping") EconomicSector sector,
      @Schema(description = "Date the source states") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate asOfDate,
      @Schema(description = "UTC time of the observation") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_TIME_FORMAT) LocalDateTime attemptTime) {
  }

  @Schema(description = "A listing that could not be assigned to an issue without doubt")
  public record ListingDto(@Schema(description = "Market identifier code") String mic,
      @Schema(description = "Normalised ticker") String symbol,
      @Schema(description = "Symbol as the provider spelled it") String rawSymbol,
      @Schema(description = "Source that reported the listing") SectorSource source) {
  }

  @Schema(description = "A public fund with published holdings whose replication method is unconfirmed")
  public record ReplicationCandidateDto(@Schema(description = "The fund") Integer idSecuritycurrency,
      @Schema(description = "Name of the fund") String name, @Schema(description = "ISIN of the fund") String isin,
      @Schema(description = "Trading currency of the fund") String currency,
      @Schema(description = "Who set the current replication method") DecisionOrigin replicationOrigin,
      @Schema(description = """
          Verdict of the name rule: SYNTHETIC when the name mentions swap or synthetic, otherwise null""") String nameRule,
      @Schema(description = "Date the source states for the holdings") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate asOfDate,
      @Schema(description = """
          Value held over all tenants in the currency of the administrator's tenant; null without an exchange rate""") Double heldValue,
      @Schema(description = "Currency of the held value, the one of the administrator's tenant") String heldCurrency) {
  }

  @Schema(description = """
      Company grouping decided by an administrator. A key groups the issue with every issue of the same key, split
      keeps it apart from a proposed group, and neither withdraws the decision so that the automatic proposal applies
      again.""")
  public record CompanyKeyRequest(
      @Schema(description = "Key of letters, digits, dot, underscore or hyphen, at most 20 characters") String companyKey,
      @Schema(description = "Keep the issue apart from any group; companyKey must then be empty") boolean split,
      @Schema(description = "Reason, required when a key is set or the issue is split") String reason) {
  }

  @Schema(description = "An equity issue or bond issuer with its company grouping")
  public record CompanyIssueDto(@Schema(description = "Equity issue, null for an issuer") Integer idEquityIssue,
      @Schema(description = "Bond issuer, null for an equity") Integer idBondIssuer,
      @Schema(description = "CUSIP or normalised name key of the bond issuer") String issuerKey,
      @Schema(description = "ISIN of the equity") String isin,
      @Schema(description = "Issue or issuer name") String name,
      @Schema(description = "Key grouping issues and issuers into a company") String companyKey,
      @Schema(description = "Whether the key was proposed or decided by an administrator") CompanyKeyOrigin companyKeyOrigin,
      @Schema(description = "Canonical sector") EconomicSector sector,
      @Schema(description = "Issuer country") String countryCode,
      @Schema(description = "Reason of the manual sector or company decision") String manualReason,
      @Schema(description = "A merge with another issue waits for conflicting decisions to be withdrawn") boolean mergeBlocked) {

    @Schema(description = "Selection key unique across the two independent id sequences")
    public String getRowId() {
      return idBondIssuer == null ? "E:" + idEquityIssue : "B:" + idBondIssuer;
    }
  }

  @Schema(description = "Canonical sector set by an administrator for an equity issue")
  public record IssueSectorRequest(
      @Schema(description = "Sector, or null to return to the sources") EconomicSector sector,
      @Schema(description = "Reason, required when a sector is set") String reason) {
  }
}
