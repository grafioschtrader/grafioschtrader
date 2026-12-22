package grafioschtrader.report.pdf;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;

import grafioschtrader.reportviews.securityaccount.SecurityPositionGrandSummary;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import grafioschtrader.types.AssetclassType;

/** One valuation shared by holdings and allocation. Missing prices propagate into totals rather than becoming zero. */
public record HoldingsData(List<SecurityPositionSummary> positions, Map<String, Double> exchangeRates) {
  public HoldingsData(SecurityPositionGrandSummary summary) {
    this(summary.securityPositionGroupSummaryList.stream().flatMap(g -> g.securityPositionSummaryList.stream())
        .sorted(Comparator.comparing((SecurityPositionSummary p) -> p.getSecurity().getAssetClass().getCategoryType())
            .thenComparing(p -> p.getSecurity().getName(), String.CASE_INSENSITIVE_ORDER))
        .toList(), summary.exchangeRates);
  }

  /** One security of the largest positions, its value summed over every account that holds it. */
  public record RankedPosition(String name, double value) {
  }

  /**
   * The largest positions and the securities that could not be ranked.
   *
   * @param ranked   at most the requested number of priced securities, value descending
   * @param unranked names of the securities without a price; any of them may belong among the largest
   */
  public record TopPositions(List<RankedPosition> ranked, List<String> unranked) {
  }

  public HoldingsData {
    positions = List.copyOf(positions);
    exchangeRates = Map.copyOf(exchangeRates);
  }

  public static boolean cash(SecurityPositionSummary p) {
    return p.getSecurity().getIdSecuritycurrency() < 0;
  }

  public static double value(SecurityPositionSummary p) {
    return p.priceMissing ? Double.NaN : p.accountValueSecurityMC;
  }

  public double total() {
    return positions.stream().mapToDouble(HoldingsData::value).sum();
  }

  public Double weight(double value) {
    return total() > 0 && Double.isFinite(value) ? value / total() * 100 : null;
  }

  public Map<AssetclassType, Double> assetClasses() {
    return group(p -> p.getSecurity().getAssetClass().getCategoryType());
  }

  public Map<String, Double> currencies() {
    return group(p -> p.getSecurity().getCurrency());
  }

  private <T extends Comparable<T>> Map<T, Double> group(Function<SecurityPositionSummary, T> key) {
    Map<T, Double> result = new TreeMap<>();
    positions.forEach(p -> result.merge(key.apply(p), value(p), Double::sum));
    return result;
  }

  /**
   * Largest non-cash positions by value in main currency. A security held in several accounts counts once with its
   * summed value; a margin position enters with its signed account value, as in the allocation blocks. Ties are ordered
   * by name, case-insensitively, so the same holdings always give the same table.
   *
   * @param limit the most positions to return
   * @return the ranked positions and the names of the securities that lack a price
   */
  public TopPositions topPositions(int limit) {
    Map<Integer, RankedPosition> bySecurity = new LinkedHashMap<>();
    for (SecurityPositionSummary p : positions) {
      if (!cash(p)) {
        bySecurity.merge(p.getSecurity().getIdSecuritycurrency(),
            new RankedPosition(p.getSecurity().getName(), value(p)),
            (a, b) -> new RankedPosition(a.name(), a.value() + b.value()));
      }
    }
    List<RankedPosition> priced = new ArrayList<>();
    List<String> unranked = new ArrayList<>();
    for (RankedPosition candidate : bySecurity.values()) {
      if (Double.isFinite(candidate.value())) {
        priced.add(candidate);
      } else {
        unranked.add(candidate.name());
      }
    }
    priced.sort(Comparator.comparingDouble(RankedPosition::value).reversed().thenComparing(RankedPosition::name,
        String.CASE_INSENSITIVE_ORDER));
    unranked.sort(String.CASE_INSENSITIVE_ORDER);
    return new TopPositions(List.copyOf(priced.subList(0, Math.min(limit, priced.size()))), List.copyOf(unranked));
  }

  public double cell(String currency, AssetclassType type) {
    return positions.stream().filter(p -> p.getSecurity().getCurrency().equals(currency)
        && p.getSecurity().getAssetClass().getCategoryType() == type).mapToDouble(HoldingsData::value).sum();
  }

  static String money(double value, ReportData data, ReportFormatter f) {
    return Double.isFinite(value) ? f.money(value, data.currency()) : "n/a";
  }

  static String weight(double value, ReportData data, ReportFormatter f) {
    return Double.isFinite(data.holdings().total()) && Double.isFinite(value) ? f.percent(data.holdings().weight(value))
        : "n/a";
  }
}
