package grafioschtrader.dto.sector;

import java.util.List;
import java.util.Map;

import grafioschtrader.types.CommodityGroup;
import grafioschtrader.types.CommodityType;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorSleeve;
import grafioschtrader.types.SectorSource;
import io.swagger.v3.oas.annotations.media.Schema;

/** Request bodies of the actions of the sector panel. */
public final class SectorPanelRequest {

  private SectorPanelRequest() {
  }

  @Schema(description = "Choose an existing issuer or enter a new name. Leave both empty to withdraw the choice.")
  public record BondIssuerChoice(@Schema(description = "Existing issuer") Integer idBondIssuer,
      @Schema(description = "New issuer name, private for a private bond") String name) {
  }

  @Schema(description = "Issuer reference; both values null clear it")
  public record IssuerReference(
      @Schema(description = "ISHARES, XTRACKERS, SPDR, INVESCO, VANECK, AMUNDI or LANDG") SectorSource issuerSource,
      @Schema(description = """
          iShares product number, SPDR ticker, VanEck fund ticker or the ISIN of an Xtrackers, Invesco UCITS,
          Amundi or L&G fund""") String issuerRef) {
  }

  @Schema(description = "Replication method confirmed by an administrator")
  public record ReplicationDecision(@Schema(description = "Replication method") Replication replication,
      @Schema(description = "EULERPOOL or YAHOO when its aggregate is the exposure of a synthetic fund") SectorSource aggregateSource) {
  }

  @Schema(description = "Explicit proxy; null withdraws it")
  public record Proxy(@Schema(description = "Confirmed physical security") Integer idProxySecuritycurrency) {
  }

  @Schema(description = "One signed sector weight within a sleeve")
  public record WeightEntry(
      @Schema(description = "Asset class sleeve; defaults to HELD when omitted") SectorSleeve sleeve,
      @Schema(description = "Economic sector") EconomicSector sector,
      @Schema(description = "Signed fraction of the whole instrument") Double weight) {
  }

  @Schema(description = "Manual sector distribution")
  public record Distribution(
      @Schema(description = "Signed fractions per sector in HELD for unsplit distributions") Map<EconomicSector, Double> weights,
      @Schema(description = "Signed fractions keyed by sleeve and sector; alternative to weights") List<WeightEntry> entries,
      @Schema(description = "Required reason") String reason) {
  }

  @Schema(description = "One signed commodity weight within a commodity group")
  public record CommodityWeightEntry(@Schema(description = "Commodity group") CommodityGroup commodityGroup,
      @Schema(description = "Commodity type within the group, or OTHER for a group remainder") CommodityType commodityType,
      @Schema(description = "Signed fraction of the whole instrument") Double weight) {
  }

  @Schema(description = "Manual commodity distribution")
  public record CommodityDistribution(
      @Schema(description = "Signed fractions keyed by commodity group and type") List<CommodityWeightEntry> entries,
      @Schema(description = "Required reason") String reason) {
  }

  @Schema(description = "Canonical sector of the equity issue of a public direct share")
  public record EquitySector(@Schema(description = "Sector, or null to return to the sources") EconomicSector sector,
      @Schema(description = "Required reason") String reason) {
  }

  @Schema(description = "A security that may supply the composition of another")
  public record ProxyCandidate(@Schema(description = "The security") Integer idSecuritycurrency,
      @Schema(description = "Name") String name, @Schema(description = "ISIN") String isin,
      @Schema(description = "Trading currency") String currency) {
  }
}
