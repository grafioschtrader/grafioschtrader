package grafioschtrader.sector;

import static grafioschtrader.sector.LookThroughCalculator.percentage;
import static grafioschtrader.types.ReportRowType.CASH;
import static grafioschtrader.types.ReportRowType.COUNTRY;
import static grafioschtrader.types.ReportRowType.LEVERAGE_RESIDUAL;
import static grafioschtrader.types.ReportRowType.OUTSIDE_CLASSIFICATION;
import static grafioschtrader.types.ReportRowType.UNKNOWN_COUNTRY;

import java.util.Comparator;
import java.util.DoubleSummaryStatistics;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import grafioschtrader.reportviews.securityaccount.CountryAllocationDto;
import grafioschtrader.reportviews.securityaccount.CountryAllocationDto.CountryRowDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.SourceDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.AssetclassTotalDto;
import grafioschtrader.reportviews.securityaccount.SectorReportInfoDto;
import grafioschtrader.sector.LookThroughCalculator.Issue;
import grafioschtrader.sector.LookThroughCalculator.Position;
import grafioschtrader.sector.LookThroughCalculator.PositionKind;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.MarketClass;
import grafioschtrader.types.ReportRowType;
import grafioschtrader.types.SectorSleeve;

/**
 * Attributes signed exposures to issuer countries within each reporting asset class. Known sleeves of a mixed fund
 * contribute to their respective classes. Any unattributed fraction stays with the held instrument, as does the
 * leverage residual. Coverage uses the original gross weights so offsetting holdings still count.
 */
public final class CountryAllocationCalculator {
  private static final List<ReportRowType> ORDER = List.of(COUNTRY, UNKNOWN_COUNTRY, LEVERAGE_RESIDUAL,
      OUTSIDE_CLASSIFICATION, CASH);
  private final Map<Integer, Issue> issues;
  private final Map<String, MarketClass> marketClasses;
  private final Map<Key, Row> rows = new HashMap<>();
  private double denominator;
  private double gross;
  private double attributedGross;
  private double riskGross;

  private CountryAllocationCalculator(Map<Integer, Issue> issues, Map<String, MarketClass> marketClasses) {
    this.marketClasses = marketClasses;
    this.issues = issues;
  }

  /**
   * @param currency      reporting currency
   * @param positions     positions of the look-through, possibly several per security
   * @param issues        issues of the holdings and direct equities by id
   * @param marketClasses current classifications by issuer country
   * @param includeCash   whether the cash accounts enter the denominator
   * @param info          publication dates and warnings
   * @return the countries and closing rows by class, with class totals in the same order
   */
  public static CountryAllocationDto calculate(String currency, List<Position> positions, Map<Integer, Issue> issues,
      Map<String, MarketClass> marketClasses, boolean includeCash, SectorReportInfoDto info) {
    var run = new CountryAllocationCalculator(issues, marketClasses);
    LookThroughCalculator.combine(positions, includeCash).forEach(run::add);
    return run.report(currency, includeCash, info);
  }

  /** Unrounded sum of every country and closing row. */
  public static double summedRows(CountryAllocationDto allocation) {
    return allocation.rows().stream().mapToDouble(CountryRowDto::amount).sum();
  }

  private void add(Position position) {
    double value = position.value();
    denominator += value;
    if (position.kind() == PositionKind.CASH || position.outsideClassification()) {
      gross += Math.abs(value);
      close(position.kind() == PositionKind.CASH ? CASH : OUTSIDE_CLASSIFICATION, position, null, value);
      return;
    }
    double exposure = position.exposure();
    close(LEVERAGE_RESIDUAL, position, null, value - exposure);
    if (position.kind() == PositionKind.FUND || position.kind() == PositionKind.CFD) {
      addFund(position, exposure);
    } else {
      addDirect(position, exposure);
    }
  }

  /** An issue or issuer country takes precedence over the country entered on a direct security. */
  private void addDirect(Position position, double exposure) {
    gross += Math.abs(exposure);
    var issue = position.idEquityIssue() == null ? null : issues.get(position.idEquityIssue());
    var issuer = position.bondIssuer();
    String code = position.issuerCountry();
    boolean risk = false;
    if (issue != null && issue.countryCode() != null) {
      code = issue.countryCode();
      risk = issue.locationOfRisk();
    } else if (issuer != null && issuer.countryCode() != null) {
      code = issuer.countryCode();
      risk = issuer.locationOfRisk();
    }
    if (code == null) {
      close(UNKNOWN_COUNTRY, position, null, exposure);
    } else {
      country(position, SectorSleeve.HELD, code, risk, null, exposure, Math.abs(exposure));
    }
  }

  private void addFund(Position position, double exposure) {
    var composition = position.composition();
    gross += Math.abs(exposure) * (composition == null ? 1.0 : composition.grossWeight());
    var attributed = new DoubleSummaryStatistics();
    if (composition != null) {
      for (var holding : composition.holdings()) {
        var issue = issues.get(holding.idEquityIssue());
        if (issue != null && issue.countryCode() != null) {
          country(position, SectorSleeve.EQUITIES, issue.countryCode(), issue.locationOfRisk(), holding.weight(),
              exposure * holding.weight(), Math.abs(exposure) * holding.grossWeight());
          attributed.accept(holding.weight());
        }
      }
      for (var bond : composition.bonds()) {
        var issuer = bond.issuer();
        if (issuer.countryCode() != null) {
          country(position, bond.sleeve(), issuer.countryCode(), issuer.locationOfRisk(), bond.weight(),
              exposure * bond.weight(), Math.abs(exposure) * bond.grossWeight());
          attributed.accept(bond.weight());
        }
      }
    }
    // A few ulps of summation error must not create a negative leaf and disable the hierarchy.
    double remainder = 1.0 - attributed.getSum();
    if (Math.abs(remainder) > 1e-14) {
      close(UNKNOWN_COUNTRY, position, remainder, exposure * remainder);
    }
  }

  private void country(Position position, SectorSleeve sleeve, String code, boolean risk, Double weight, double amount,
      double grossAmount) {
    attributedGross += grossAmount;
    if (risk) {
      riskGross += grossAmount;
    }
    var key = new Key(sleeve.reportingClass(position.assetclassType()), COUNTRY, code, marketClasses.get(code));
    rows.computeIfAbsent(key, Row::new).add(position, weight, amount, risk);
  }

  private void close(ReportRowType type, Position position, Double weight, double amount) {
    if (amount != 0) {
      rows.computeIfAbsent(new Key(position.assetclassType(), type, null, null), Row::new).add(position, weight, amount,
          false);
    }
  }

  private CountryAllocationDto report(String currency, boolean includeCash, SectorReportInfoDto info) {
    List<Row> ordered = rows.values().stream().sorted(Row.ORDERING).toList();
    Map<AssetclassType, Double> totals = new LinkedHashMap<>();
    Map<AssetclassType, ReportSides> classSides = new HashMap<>();
    var sides = new ReportSides();
    ordered.forEach(row -> {
      totals.merge(row.key.assetclassType(), row.amount, Double::sum);
      classSides.computeIfAbsent(row.key.assetclassType(), _ -> new ReportSides()).add(row.key.type(), row.amount);
      sides.add(row.key.type(), row.amount);
    });
    var classes = totals.entrySet().stream()
        .map(e -> AssetclassTotalDto.of(e.getKey(), e.getValue(), classSides.get(e.getKey()), denominator)).toList();
    var leaves = ordered.stream().map(row -> row.dto(denominator, totals.get(row.key.assetclassType()))).toList();
    long countries = rows.keySet().stream().map(Key::code).filter(Objects::nonNull).distinct().count();
    return new CountryAllocationDto(currency, leaves, classes, denominator, sides.positive(), sides.negative(),
        sides.leverageResidual(), includeCash, countries, percentage(attributedGross, gross),
        percentage(riskGross, gross), info);
  }

  private record Key(AssetclassType assetclassType, ReportRowType type, String code, MarketClass marketClass) {
    String rowId() {
      return (assetclassType == null ? "NONE" : assetclassType.name()) + "/" + type + (code == null ? "" : "/" + code);
    }
  }

  /** One source per held position within this class and country, even for multiple holdings of the same fund. */
  private static final class Row {
    private static final Comparator<Row> ORDERING = Comparator
        .comparing((Row row) -> row.key.assetclassType(), Comparator.nullsLast(Comparator.naturalOrder()))
        .thenComparingInt(row -> ORDER.indexOf(row.key.type()))
        .thenComparingInt(row -> row.key.marketClass() == null ? Integer.MAX_VALUE : row.key.marketClass().getValue())
        .thenComparingDouble(row -> -row.amount)
        .thenComparing(row -> row.key.code(), Comparator.nullsLast(Comparator.naturalOrder()));
    private final Key key;
    private final Map<Integer, SourceDto> sources = new TreeMap<>();
    private double amount;
    private double locationOfRisk;

    private Row(Key key) {
      this.key = key;
    }

    private void add(Position position, Double weight, double contribution, boolean risk) {
      amount += contribution;
      if (risk) {
        locationOfRisk += contribution;
      }
      sources.merge(position.idSecuritycurrency(), LookThroughCalculator.source(position, weight, contribution),
          (a, b) -> LookThroughCalculator.source(position, a.weight() + b.weight(), a.amount() + b.amount()));
    }

    private CountryRowDto dto(double denominator, double classTotal) {
      var sorted = sources.values().stream();
      if (key.type() == COUNTRY) {
        sorted = sorted.sorted(Comparator.comparingDouble((SourceDto s) -> -Math.abs(s.amount()))
            .thenComparing(SourceDto::idSecuritycurrency));
      }
      return new CountryRowDto(key.rowId(), key.assetclassType(), key.type(), key.code(), key.marketClass(), amount,
          percentage(amount, denominator), percentage(amount, classTotal), locationOfRisk, sorted.toList());
    }
  }
}
