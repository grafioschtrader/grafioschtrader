package grafioschtrader.sector;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import grafioschtrader.reportviews.securityaccount.LookThroughOverlapDto;
import grafioschtrader.reportviews.securityaccount.LookThroughOverlapDto.CommonCompanyDto;
import grafioschtrader.reportviews.securityaccount.LookThroughOverlapDto.OverlapCellDto;
import grafioschtrader.reportviews.securityaccount.LookThroughOverlapDto.OverlapFundDto;
import grafioschtrader.sector.LookThroughCalculator.Composition;
import grafioschtrader.sector.LookThroughCalculator.Holding;
import grafioschtrader.sector.LookThroughCalculator.Issue;
import grafioschtrader.types.OverlapStatus;

/**
 * Compares the published compositions of held funds pairwise. The weights of a fund are first added up per company,
 * so a fund holding one share class and another fund holding a second share class of the same grouped company
 * overlap fully at company level and not at all at issue level. The leverage of the held product plays no part.
 */
public final class FundOverlapCalculator {

  private static final int COMMON = 5;

  private FundOverlapCalculator() {
  }

  /**
   * A held fund with its published composition.
   *
   * @param idSecuritycurrency held security
   * @param name               name of the security
   * @param composition        published composition
   */
  public record OverlapFund(int idSecuritycurrency, String name, Composition composition) {
  }

  /**
   * Calculates the overlap of every unordered pair of funds with identified holdings. A fund without them, such as one
   * with only an aggregated sector distribution, cannot be compared with any other fund; it is listed once instead of
   * in a pair with every other fund.
   *
   * @param funds  held funds with a published profile, each once
   * @param issues issues of the holdings keyed by id; a holding of an unknown issue is ignored
   * @return the comparable funds ordered by name with one cell per pair in that order, and the other funds by name
   */
  public static LookThroughOverlapDto calculate(List<OverlapFund> funds, Map<Integer, Issue> issues) {
    List<Weights> all = funds.stream()
        .sorted(Comparator.comparing(OverlapFund::name, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparingInt(OverlapFund::idSecuritycurrency))
        .map(f -> Weights.of(f, issues)).toList();
    List<Weights> ordered = all.stream().filter(Weights::comparable).toList();
    List<OverlapCellDto> cells = new ArrayList<>();
    for (int a = 0; a < ordered.size(); a++) {
      for (int b = a + 1; b < ordered.size(); b++) {
        cells.add(cell(ordered.get(a), ordered.get(b), issues));
      }
    }
    return new LookThroughOverlapDto(ordered.stream().map(Weights::fundDto).toList(), cells,
        all.stream().filter(w -> !w.comparable()).map(Weights::fundDto).toList(), Map.of());
  }

  private static OverlapCellDto cell(Weights a, Weights b, Map<Integer, Issue> issues) {
    Integer idA = a.fund.idSecuritycurrency();
    Integer idB = b.fund.idSecuritycurrency();
    if (a.shortPosition || b.shortPosition) {
      return new OverlapCellDto(idA, idB, OverlapStatus.NOT_COMPARABLE, null, null, null, List.of());
    }
    double company = 0;
    List<CommonCompanyDto> common = new ArrayList<>();
    for (var entry : a.byCompany.entrySet()) {
      Map<Integer, Double> other = b.byCompany.get(entry.getKey());
      if (other != null) {
        double weightA = sum(entry.getValue());
        double weightB = sum(other);
        company += Math.min(weightA, weightB);
        common.add(common(entry.getValue(), other, weightA, weightB, issues));
      }
    }
    double issue = 0;
    for (var entry : a.byIssue.entrySet()) {
      Double other = b.byIssue.get(entry.getKey());
      if (other != null) {
        issue += Math.min(entry.getValue(), other);
      }
    }
    List<CommonCompanyDto> largest = common.stream()
        .sorted(Comparator.comparingDouble((CommonCompanyDto c) -> -Math.min(c.percentageA(), c.percentageB()))
            .thenComparing(CommonCompanyDto::idEquityIssue))
        .limit(COMMON).toList();
    return new OverlapCellDto(idA, idB, OverlapStatus.COMPARABLE, company * 100.0, issue * 100.0,
        Math.min(a.identified, b.identified) * 100.0, largest);
  }

  /** The issue with the largest combined weight names the common company. */
  private static CommonCompanyDto common(Map<Integer, Double> a, Map<Integer, Double> b, double weightA,
      double weightB, Map<Integer, Issue> issues) {
    Map<Integer, Double> combined = new TreeMap<>(a);
    b.forEach((id, weight) -> combined.merge(id, weight, Double::sum));
    int lead = combined.entrySet().stream()
        .max(Comparator.comparingDouble((Map.Entry<Integer, Double> e) -> e.getValue())
            .thenComparing(Map.Entry::getKey, Comparator.reverseOrder()))
        .orElseThrow().getKey();
    Issue issue = issues.get(lead);
    return new CommonCompanyDto(issue.companyKey(), lead, issue.isin(), issue.name(), weightA * 100.0,
        weightB * 100.0);
  }

  private static double sum(Map<Integer, Double> weights) {
    return weights.values().stream().mapToDouble(Double::doubleValue).sum();
  }

  /** Weights of one fund per company group and per issue, in a fixed order. */
  private static final class Weights {
    private final OverlapFund fund;
    private final Map<String, Map<Integer, Double>> byCompany = new TreeMap<>();
    private final Map<Integer, Double> byIssue = new TreeMap<>();
    private double identified;
    private int count;
    private boolean shortPosition;

    private Weights(OverlapFund fund) {
      this.fund = fund;
    }

    /** At least one identified holding with a positive sum of weights. */
    private boolean comparable() {
      return count > 0 && identified > 0;
    }

    private OverlapFundDto fundDto() {
      return new OverlapFundDto(fund.idSecuritycurrency(), fund.name(), identified * 100.0, count, shortPosition);
    }

    private static Weights of(OverlapFund fund, Map<Integer, Issue> issues) {
      Weights weights = new Weights(fund);
      for (Holding holding : fund.composition().holdings()) {
        Issue issue = issues.get(holding.idEquityIssue());
        if (issue != null) {
          weights.byCompany.computeIfAbsent(issue.groupKey(), _ -> new TreeMap<>()).merge(issue.idEquityIssue(),
              holding.weight(), Double::sum);
          weights.byIssue.merge(issue.idEquityIssue(), holding.weight(), Double::sum);
          weights.identified += holding.weight();
          weights.count++;
          weights.shortPosition |= holding.weight() < 0;
        }
      }
      return weights;
    }
  }
}
