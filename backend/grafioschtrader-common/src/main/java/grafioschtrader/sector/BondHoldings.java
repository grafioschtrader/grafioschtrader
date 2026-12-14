package grafioschtrader.sector;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import grafioschtrader.connector.sector.EquityIdentifiers;
import grafioschtrader.connector.sector.RawPosition;
import grafioschtrader.entities.BondIssuer;
import grafioschtrader.sector.SectorCalculation.BondHolding;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.SectorSleeve;

/**
 * Nets debt by issuer within each sleeve, independently of the sector weights. Unidentified or excess issuers stay in
 * those weights. The difference between a sleeve and its identified holdings gives its uncovered amount.
 */
final class BondHoldings {
  private final Map<String, Issuer> issuers = new TreeMap<>();

  void collect(RawPosition row, SectorSleeve sleeve, EconomicSector sector, double weight) {
    String key = CompanyKeys.bondIssuerKey(row.isin(), row.name());
    if (key != null && weight != 0.0) {
      issuers.computeIfAbsent(key, _ -> new Issuer()).add(row, sleeve, sector, weight);
    }
  }

  /** Rank by gross exposure across sleeves so offsetting positions are counted. Equal sizes retain key order. */
  List<BondHolding> positions(SectorMappings mappings) {
    List<BondHolding> result = new ArrayList<>();
    issuers.entrySet().stream().sorted(Comparator.comparingDouble(e -> -e.getValue().gross))
        .limit(Math.max(0, mappings.maxBondIssuers()))
        .forEach(e -> e.getValue().append(result, e.getKey(), mappings.countries()));
    return result;
  }

  private static final class Totals {
    double net;
    double gross;
  }

  private static final class Issuer {
    private final Map<SectorSleeve, Totals> bySleeve = new EnumMap<>(SectorSleeve.class);
    private double gross;
    private RawPosition largest;
    private EconomicSector sector;

    void add(RawPosition row, SectorSleeve sleeve, EconomicSector mappedSector, double weight) {
      Totals totals = bySleeve.computeIfAbsent(sleeve, _ -> new Totals());
      totals.net += weight;
      totals.gross += Math.abs(weight);
      gross += Math.abs(weight);
      if (largest == null || BY_SIZE.compare(row, largest) < 0) {
        largest = row;
        sector = mappedSector == EconomicSector.NON_EQUITY ? null : mappedSector;
      }
    }

    void append(List<BondHolding> result, String key, Map<String, String> countries) {
      String country = EquityIdentifiers.countryCode(largest.country());
      if (country == null && largest.country() != null) {
        country = countries.get(largest.country().strip());
      }
      String name = largest.displayName(BondIssuer.NAME_LENGTH);
      for (var entry : bySleeve.entrySet()) {
        Totals totals = entry.getValue();
        result.add(new BondHolding(null, key, entry.getKey(), totals.net, totals.gross, name, sector, country));
      }
    }
  }

  /** Break ties independently of the file order, preferring a named row. */
  private static final Comparator<RawPosition> BY_SIZE = Comparator
      .comparingDouble((RawPosition row) -> -Math.abs(row.weight()))
      .thenComparing(RawPosition::name, Comparator.nullsLast(Comparator.naturalOrder()))
      .thenComparing(RawPosition::country, Comparator.nullsLast(Comparator.naturalOrder()))
      .thenComparing(RawPosition::sectorKey, Comparator.nullsLast(Comparator.naturalOrder()));
}
