package grafioschtrader.sector;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import grafioschtrader.reportviews.securityaccount.CountryAllocationDto;
import grafioschtrader.reportviews.securityaccount.CountryAllocationDto.CountryRowDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.ClosingRowDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.SourceDto;
import grafioschtrader.reportviews.securityaccount.SectorReportInfoDto;
import grafioschtrader.sector.LookThroughCalculator.Holding;
import grafioschtrader.sector.LookThroughCalculator.Issue;
import grafioschtrader.sector.LookThroughCalculator.Position;
import grafioschtrader.sector.LookThroughCalculator.PositionKind;
import grafioschtrader.types.ReportRowType;

/**
 * Splits the account values of the positions into the countries of the equity issues they hold directly or through
 * funds. It uses the positions and issues of the look-through, so both views agree on what a fund holds.
 *
 * <p>
 * For a position with account value V, leverage L and exposure B = V × L, the leverage residual V − B, a margin
 * instrument and cash close the countries on the denominator as in the look-through. A direct equity takes the country
 * of its issue, or the issuer country of the security when no source names one; a private equity and a direct bond
 * take the issuer country of the security. A fund contributes B × w to the country of each identified holding and the
 * rest of B to the unknown country, because its own country is only its domicile. The parts sum to V.
 * </p>
 */
public final class CountryAllocationCalculator {

  private static final List<ReportRowType> CLOSING_ORDER = List.of(ReportRowType.UNKNOWN_COUNTRY,
      ReportRowType.LEVERAGE_RESIDUAL, ReportRowType.OUTSIDE_CLASSIFICATION, ReportRowType.CASH);

  private CountryAllocationCalculator() {
  }

  /**
   * @param currency    reporting currency
   * @param positions   positions of the look-through, possibly several per security
   * @param issues      issues of the holdings and direct equities by id
   * @param includeCash the cash accounts are part of the denominator
   * @param info        publication dates and warnings
   * @return the country allocation whose summed rows equal the denominator before rounding
   */
  public static CountryAllocationDto calculate(String currency, List<Position> positions, Map<Integer, Issue> issues,
      boolean includeCash, SectorReportInfoDto info) {
    var run = new Run(issues);
    var combined = LookThroughCalculator.combine(positions, includeCash);
    combined.forEach(p -> run.denominator += p.value());
    combined.forEach(run::add);
    List<CountryRowDto> countries = run.countryRows();
    double attributed = countries.stream().mapToDouble(CountryRowDto::amount).sum();
    double locationOfRisk = countries.stream().mapToDouble(CountryRowDto::locationOfRiskAmount).sum();
    return new CountryAllocationDto(currency, run.denominator, includeCash, countries, run.closingRows(),
        LookThroughCalculator.percentage(attributed, run.denominator),
        LookThroughCalculator.percentage(locationOfRisk, run.denominator), info);
  }

  /**
   * Sums the country rows and closing rows, which together must equal the denominator.
   *
   * @param allocation calculated country allocation
   * @return unrounded sum of every row
   */
  public static double summedRows(CountryAllocationDto allocation) {
    return allocation.countries().stream().mapToDouble(CountryRowDto::amount).sum()
        + allocation.closingRows().stream().mapToDouble(ClosingRowDto::amount).sum();
  }

  /** Accumulators of one calculation. */
  private static final class Run {
    private final Map<Integer, Issue> issues;
    private final Map<String, CountryAccumulator> countries = new TreeMap<>();
    private final Map<ReportRowType, List<SourceDto>> closing = new LinkedHashMap<>();
    private double denominator;

    private Run(Map<Integer, Issue> issues) {
      this.issues = issues;
    }

    private void add(Position position) {
      double value = position.value();
      switch (position.kind()) {
      case CASH -> addRow(ReportRowType.CASH, position, null, value);
      case MARGIN -> addRow(ReportRowType.OUTSIDE_CLASSIFICATION, position, null, value);
      default -> {
        double exposure = value * position.leverage();
        addRow(ReportRowType.LEVERAGE_RESIDUAL, position, null, value - exposure);
        addExposure(position, exposure);
      }
      }
    }

    private void addExposure(Position position, double exposure) {
      if (position.kind() == PositionKind.DIRECT_EQUITY) {
        Issue issue = position.idEquityIssue() == null ? null : issues.get(position.idEquityIssue());
        if (issue != null && issue.countryCode() != null) {
          country(issue.countryCode()).addWhole(position, exposure, issue.locationOfRisk());
          return;
        }
      }
      if (position.issuerCountry() != null) {
        country(position.issuerCountry()).addWhole(position, exposure, false);
      } else if (position.kind() == PositionKind.FUND) {
        addFund(position, exposure);
      } else {
        addRow(ReportRowType.UNKNOWN_COUNTRY, position, null, exposure);
      }
    }

    private void addFund(Position position, double exposure) {
      double attributedWeight = 0;
      if (position.composition() != null) {
        Map<String, Double> weights = new TreeMap<>();
        Map<String, Double> riskWeights = new TreeMap<>();
        for (Holding holding : position.composition().holdings()) {
          Issue issue = issues.get(holding.idEquityIssue());
          if (issue != null && issue.countryCode() != null) {
            weights.merge(issue.countryCode(), holding.weight(), Double::sum);
            if (issue.locationOfRisk()) {
              riskWeights.merge(issue.countryCode(), holding.weight(), Double::sum);
            }
            attributedWeight += holding.weight();
          }
        }
        weights.forEach((code, weight) -> country(code).add(position, weight, exposure * weight,
            exposure * riskWeights.getOrDefault(code, 0.0)));
      }
      double unknownWeight = 1.0 - attributedWeight;
      addRow(ReportRowType.UNKNOWN_COUNTRY, position, unknownWeight, exposure * unknownWeight);
    }

    private CountryAccumulator country(String code) {
      return countries.computeIfAbsent(code, _ -> new CountryAccumulator());
    }

    private void addRow(ReportRowType type, Position position, Double weight, double amount) {
      if (amount != 0) {
        closing.computeIfAbsent(type, _ -> new ArrayList<>())
            .add(LookThroughCalculator.source(position, weight, amount));
      }
    }

    private List<CountryRowDto> countryRows() {
      return countries.entrySet().stream()
          .map(e -> new CountryRowDto(e.getKey(), e.getValue().amount,
              LookThroughCalculator.percentage(e.getValue().amount, denominator), e.getValue().locationOfRisk,
              e.getValue().sources()))
          .sorted(Comparator.comparingDouble(CountryRowDto::amount).reversed()
              .thenComparing(CountryRowDto::countryCode))
          .toList();
    }

    private List<ClosingRowDto> closingRows() {
      List<ClosingRowDto> result = new ArrayList<>();
      for (ReportRowType type : CLOSING_ORDER) {
        List<SourceDto> sources = closing.get(type);
        if (sources != null) {
          double amount = sources.stream().mapToDouble(SourceDto::amount).sum();
          result.add(new ClosingRowDto(type, null, null, amount, LookThroughCalculator.percentage(amount, denominator),
              sources));
        }
      }
      return result;
    }
  }

  /** Contributions to one country, one source per position with the weights of its holdings summed. */
  private static final class CountryAccumulator {
    private final Map<Integer, SourceDto> sources = new TreeMap<>();
    private double amount;
    private double locationOfRisk;

    /** A position attributed as a whole, whose country may be only a location of risk. */
    private void addWhole(Position position, double contribution, boolean locationOfRiskOnly) {
      add(position, null, contribution, locationOfRiskOnly ? contribution : 0);
    }

    private void add(Position position, Double weight, double contribution, double riskContribution) {
      amount += contribution;
      locationOfRisk += riskContribution;
      sources.merge(position.idSecuritycurrency(), LookThroughCalculator.source(position, weight, contribution),
          (a, b) -> LookThroughCalculator.source(position,
              a.weight() == null || b.weight() == null ? null : a.weight() + b.weight(), a.amount() + b.amount()));
    }

    private List<SourceDto> sources() {
      return sources.values().stream().sorted(Comparator.comparingDouble((SourceDto s) -> -Math.abs(s.amount()))
          .thenComparing(SourceDto::idSecuritycurrency)).toList();
    }
  }
}
