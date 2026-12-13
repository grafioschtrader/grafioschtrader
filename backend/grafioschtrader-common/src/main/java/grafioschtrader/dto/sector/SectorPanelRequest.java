package grafioschtrader.dto.sector;

import java.util.Map;

import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorSource;
import io.swagger.v3.oas.annotations.media.Schema;

/** Request bodies of the actions of the sector panel. */
public final class SectorPanelRequest {

  private SectorPanelRequest() {
  }

  @Schema(description = "Issuer reference; both values null clear it")
  public record IssuerReference(@Schema(description = "ISHARES, XTRACKERS, SPDR, INVESCO, VANECK or AMUNDI") SectorSource issuerSource,
      @Schema(description = "iShares product number, Xtrackers ISIN, SPDR ticker, Invesco UCITS ISIN, VanEck fund ticker or Amundi ISIN") String issuerRef) {
  }

  @Schema(description = "Replication method confirmed by an administrator")
  public record ReplicationDecision(@Schema(description = "Replication method") Replication replication,
      @Schema(description = "EULERPOOL or YAHOO when its aggregate is the exposure of a synthetic fund")
      SectorSource aggregateSource) {
  }

  @Schema(description = "Explicit proxy; null withdraws it")
  public record Proxy(@Schema(description = "Confirmed physical security") Integer idProxySecuritycurrency) {
  }

  @Schema(description = "Manual sector distribution")
  public record Distribution(@Schema(description = "Signed fractions per sector that sum to one")
  Map<EconomicSector, Double> weights, @Schema(description = "Required reason") String reason) {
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
