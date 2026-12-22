package grafioschtrader.sector;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Currency;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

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

  void collect(RawPosition row, SectorSleeve sleeve, EconomicSector sector, double weight, String countryCode) {
    String key = CompanyKeys.bondIssuerKey(row.isin(), row.name());
    if (key != null && weight != 0.0) {
      issuers.computeIfAbsent(key, _ -> new Issuer()).add(row, sleeve, sector, weight, countryCode);
    }
  }

  /** Rank by gross exposure across sleeves so offsetting positions are counted. Equal sizes retain key order. */
  List<BondHolding> positions(SectorMappings mappings) {
    List<BondHolding> result = new ArrayList<>();
    issuers.entrySet().stream().sorted(Comparator.comparingDouble(e -> -e.getValue().gross))
        .limit(Math.max(0, mappings.maxBondIssuers())).forEach(e -> e.getValue().append(result, e.getKey()));
    return result;
  }

  /**
   * Resolves the local ISO 4217 currency code of an ISO 3166-1 alpha-2 country code using the JDK alone. Returns
   * {@code null} when the code is absent, unrecognised, or belongs to a territory without a currency.
   */
  static String countryCurrency(String countryCode) {
    if (countryCode == null) {
      return null;
    }
    try {
      return Currency.getInstance(Locale.of("", countryCode)).getCurrencyCode();
    } catch (RuntimeException _) {
      return null;
    }
  }

  private record Entry(double weight, String currency) {
  }

  private static final class Totals {
    double net;
    double gross;
    final List<Entry> entries = new ArrayList<>();
  }

  private static final class Issuer {
    private final Map<SectorSleeve, Totals> bySleeve = new EnumMap<>(SectorSleeve.class);
    private double gross;
    private RawPosition largest;
    private EconomicSector sector;
    private String country;

    void add(RawPosition row, SectorSleeve sleeve, EconomicSector mappedSector, double weight, String countryCode) {
      Totals totals = bySleeve.computeIfAbsent(sleeve, _ -> new Totals());
      totals.net += weight;
      totals.gross += Math.abs(weight);
      String currency = row.currency() == null || row.currency().isBlank() ? null
          : row.currency().strip().toUpperCase(Locale.ROOT);
      totals.entries.add(new Entry(weight, currency));
      gross += Math.abs(weight);
      if (largest == null || BY_SIZE.compare(row, largest) < 0) {
        largest = row;
        country = countryCode;
        sector = mappedSector == EconomicSector.NON_EQUITY ? null : mappedSector;
      }
    }

    void append(List<BondHolding> result, String key) {
      String name = largest.displayName(BondIssuer.NAME_LENGTH);
      String localCcy = countryCurrency(country);
      for (var entry : bySleeve.entrySet()) {
        Totals totals = entry.getValue();
        Double localWeight = null;
        Double knownWeight = null;
        if (localCcy != null) {
          double local = 0.0;
          double known = 0.0;
          boolean decidable = false;
          for (Entry item : totals.entries) {
            if (item.currency() != null) {
              decidable = true;
              known += item.weight();
              if (localCcy.equals(item.currency())) {
                local += item.weight();
              }
            }
          }
          if (decidable) {
            localWeight = local;
            knownWeight = known;
          }
        }
        result.add(new BondHolding(null, key, entry.getKey(), totals.net, totals.gross, name, sector, country,
            localWeight, knownWeight));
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
