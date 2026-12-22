package grafioschtrader.sector;

import java.util.Map;
import java.util.Objects;

import grafioschtrader.connector.sector.RawPosition;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.HoldingType;

/**
 * Snapshot for one source and composition. The identity resolver supplies only unambiguous issues and observes the
 * stricter ISIN rule of a private file. No repository or provider is called while calculating weights.
 *
 * @param assetClasses   provider's assetClass keys and their position types
 * @param sectors        provider's sector keys by dataset
 * @param issues         identified equities, including those that still lack a canonical sector
 * @param privateFile    whether the name and fallback sector belong exclusively to this fund
 * @param countries      provider-specific country spellings mapped to ISO alpha-2 codes
 * @param maxBondIssuers maximum number of distinct issuers kept from a single fund
 */
public record SectorMappings(Map<String, HoldingType> assetClasses, Map<SectorKey, EconomicSector> sectors,
    Map<RawPosition, Issue> issues, boolean privateFile, Map<String, String> countries, int maxBondIssuers) {

  /** Provider spellings of countries shared by equities and bonds. */
  public static final String COUNTRY = "country";

  public SectorMappings(Map<String, HoldingType> assetClasses, Map<SectorKey, EconomicSector> sectors,
      Map<RawPosition, Issue> issues, boolean privateFile) {
    this(assetClasses, sectors, issues, privateFile, Map.of(), Integer.MAX_VALUE);
  }

  public SectorMappings {
    assetClasses = Map.copyOf(assetClasses);
    sectors = Map.copyOf(sectors);
    issues = Map.copyOf(issues);
    countries = Map.copyOf(countries);
  }

  /** Key within the provider's mappings, e.g. Yahoo's sectorWeightings and assetProfile use different spellings. */
  public record SectorKey(String dataset, String providerKey) {
  }

  /**
   * Identity and current classification of one issue. The smallest listing is the lexicographically first MIC and full
   * symbol of the issue, independent of which listing the current file used.
   */
  public record Issue(Integer idEquityIssue, String isin, String smallestListing, EconomicSector sector) {

    /** Stable across installations with different generated database IDs. */
    public String key() {
      return isin != null ? isin : Objects.requireNonNull(smallestListing);
    }
  }
}
