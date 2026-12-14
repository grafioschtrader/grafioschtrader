package grafioschtrader.sector;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Function;

import grafioschtrader.dto.InstrumentLogoRefDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.ClosingRowDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.CompanyRowDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.ConcentrationDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.FundDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.IssueDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.SourceDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.ProfileDto;
import grafioschtrader.reportviews.securityaccount.SectorReportInfoDto;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.ReportRowType;
import grafioschtrader.types.SectorSleeve;

/**
 * Splits the account values of the positions into the equity issues they hold directly or through funds, and into the
 * rows that close these exposures on the denominator. The calculation reads no clock, database or network, so the same
 * positions always give the same rows, whatever the order in which they or their compositions arrive.
 *
 * <p>
 * For a looked-through position with account value V, leverage L and exposure B = V × L, the identified issues receive
 * B × w each, the fund remainder B × (1 − I − N), the non-equity row B × N and the leverage residual V − B, where I is
 * the sum of the signed holding weights and N the non-equity weight of the published profile. These parts sum to V.
 * </p>
 */
public final class LookThroughCalculator {

  private static final int TOP = 10;
  private static final List<ReportRowType> CLOSING_ORDER = List.of(ReportRowType.PRIVATE_POSITION,
      ReportRowType.NOT_IDENTIFIED, ReportRowType.FUND_REMAINDER, ReportRowType.NON_EQUITY,
      ReportRowType.LEVERAGE_RESIDUAL, ReportRowType.OUTSIDE_CLASSIFICATION, ReportRowType.CASH);

  private LookThroughCalculator() {
  }

  /** How a held position enters the look-through. */
  public enum PositionKind {
    /** A cash account, included only when cash is part of the denominator. */
    CASH,
    /** A CFD or Forex position, valued once without leverage outside the classification. */
    MARGIN,
    /** A public direct equity, linked to its issue when one is known. */
    DIRECT_EQUITY,
    /** A direct equity private to the tenant, shown as a position of its own. */
    PRIVATE_EQUITY,
    /** A direct investment other than an equity, such as a direct bond; closes as non-equity without fund breakdown. */
    DIRECT_NON_EQUITY,
    /** Any other instrument, looked through by its published composition. */
    FUND
  }

  /**
   * An identified holding of a fund.
   *
   * @param idEquityIssue identified issue
   * @param weight        signed net fraction of the whole fund
   * @param grossWeight   sum of absolute weights before netting
   * @param fileName      constituent name from a readable private holdings file, otherwise null
   * @param fileSector    sector from a readable private holdings file, otherwise null
   */
  public record Holding(int idEquityIssue, double weight, double grossWeight, String fileName,
      EconomicSector fileSector) {
    public Holding(int idEquityIssue, double weight, String fileName, EconomicSector fileSector) {
      this(idEquityIssue, weight, Math.abs(weight), fileName, fileSector);
    }
  }

  /** Public issuer data for a direct bond or a debt holding. An issuer may have no known country. */
  public record Issuer(int idBondIssuer, String countryCode, boolean locationOfRisk) {
  }

  /** Signed net fraction of the whole fund in one debt sleeve. */
  public record BondHolding(Issuer issuer, SectorSleeve sleeve, double weight, double grossWeight) {
  }

  /**
   * Published composition of a looked-through instrument. The holdings are kept in issue order so that sums do not
   * depend on the order in which a provider listed them.
   *
   * @param holdings        identified equities
   * @param bonds           identified bond issuers by sleeve
   * @param nonEquityWeight non-equity fraction of the whole fund
   * @param grossWeight     gross weight of all original positions, including the unidentified remainder
   */
  public record Composition(List<Holding> holdings, List<BondHolding> bonds, double nonEquityWeight,
      double grossWeight) {
    /** Composition for equity-only calculations, including the overlap of funds. */
    public Composition(List<Holding> holdings, double nonEquityWeight) {
      this(holdings, List.of(), nonEquityWeight, 1.0);
    }

    public Composition {
      holdings = holdings.stream().sorted(Comparator.comparingInt(Holding::idEquityIssue)).toList();
      bonds = bonds.stream()
          .sorted(
              Comparator.comparingInt((BondHolding h) -> h.issuer().idBondIssuer()).thenComparing(BondHolding::sleeve))
          .toList();
    }

    /** Sum of the signed weights of the identified holdings. */
    public double identifiedWeight() {
      return holdings.stream().mapToDouble(Holding::weight).sum();
    }

    /** A negative holding weight makes the composition incomparable in the overlap. */
    public boolean shortPosition() {
      return holdings.stream().anyMatch(h -> h.weight() < 0);
    }
  }

  /**
   * Public data of an equity issue.
   *
   * @param idEquityIssue      issue
   * @param isin               ISIN, null for an issue known only by a listing
   * @param name               public name, null when unknown
   * @param sector             canonical sector, null when no source classified the issue
   * @param companyKey         key grouping share classes into a company, null for a single listing
   * @param countryCode        country of the issue, null when no source names a known country
   * @param locationOfRisk     the country is only a fund's location of risk, no source names the issuer's country
   * @param idSecuritycurrency global security for navigation, null without one
   */
  public record Issue(int idEquityIssue, String isin, String name, EconomicSector sector, String companyKey,
      String countryCode, boolean locationOfRisk, Integer idSecuritycurrency) {

    /** Company groups and single listings never share a key. */
    String groupKey() {
      return companyKey != null ? "K" + companyKey : "I" + idEquityIssue;
    }
  }

  /**
   * One held position after valuation.
   *
   * @param idSecuritycurrency    held security, negative for a cash account
   * @param name                  name of the security or cash account
   * @param value                 unrounded account value in the reporting currency
   * @param leverage              leverage factor of the held instrument
   * @param kind                  how the position is looked through
   * @param idEquityIssue         issue of a public direct equity, null when unknown or not applicable
   * @param composition           published composition of a FUND, null without a profile
   * @param sectorWeights         published sector weights, empty for cash and margin instruments
   * @param profile               origin of the published profile, null for cash and margin instruments
   * @param issuerCountry         issuer country of the held security where it decides the country of the whole
   *                              position: a direct equity without a known issue country, a private equity and a direct
   *                              bond; null for a fund, whose own country is its domicile
   * @param assetclassType        category of the held instrument or cash account
   * @param outsideClassification whether to use the account value without a leverage or composition breakdown
   * @param bondIssuer            issuer linked to a direct bond, if known
   */
  public record Position(int idSecuritycurrency, String name, double value, double leverage, PositionKind kind,
      Integer idEquityIssue, Composition composition, Map<EconomicSector, Double> sectorWeights, ProfileDto profile,
      String issuerCountry, AssetclassType assetclassType, boolean outsideClassification, Issuer bondIssuer) {

    /** Position for calculations that use neither reporting classes nor bond issuers. */
    public Position(int idSecuritycurrency, String name, double value, double leverage, PositionKind kind,
        Integer idEquityIssue, Composition composition, Map<EconomicSector, Double> sectorWeights, ProfileDto profile,
        String issuerCountry) {
      this(idSecuritycurrency, name, value, leverage, kind, idEquityIssue, composition, sectorWeights, profile,
          issuerCountry, null, kind == PositionKind.MARGIN, null);
    }

    Position withValue(double newValue) {
      return new Position(idSecuritycurrency, name, newValue, leverage, kind, idEquityIssue, composition, sectorWeights,
          profile, issuerCountry, assetclassType, outsideClassification, bondIssuer);
    }
  }

  /**
   * Calculates the company rows, the fund headers, the closing rows and the concentration figures.
   *
   * @param currency    reporting currency
   * @param positions   positions of the scope; several positions of one security are combined
   * @param issues      every issue that a direct equity or a holding refers to, keyed by id
   * @param includeCash include cash accounts in the rows and the denominator
   * @param logos       logo for an ISIN, may answer null
   * @param info        publication dates and warnings of the profiles used
   * @return the look-through whose summed rows equal the denominator before rounding
   */
  public static LookThroughDto calculate(String currency, List<Position> positions, Map<Integer, Issue> issues,
      boolean includeCash, Function<String, InstrumentLogoRefDto> logos, SectorReportInfoDto info) {
    var run = new Run(issues);
    var combined = combine(positions, includeCash);
    combined.forEach(p -> run.denominator += p.value());
    combined.forEach(run::add);
    List<CompanyRowDto> companies = run.companyRows(logos);
    return new LookThroughDto(currency, run.denominator, includeCash, companies, run.funds, run.closingRows(),
        run.concentration(companies), run.fundHeld && !run.holdingsPublished, info);
  }

  /**
   * Sums the company rows and closing rows, which together must equal the denominator.
   *
   * @param lookThrough calculated look-through
   * @return unrounded sum of every summed row
   */
  public static double summedRows(LookThroughDto lookThrough) {
    return lookThrough.companies().stream().mapToDouble(CompanyRowDto::amount).sum()
        + lookThrough.closingRows().stream().mapToDouble(ClosingRowDto::amount).sum();
  }

  /** Several positions of one security become one, ordered by id and without zero values. */
  static List<Position> combine(List<Position> positions, boolean includeCash) {
    Map<Integer, Position> byId = new TreeMap<>();
    for (Position position : positions) {
      byId.merge(position.idSecuritycurrency(), position, (a, b) -> a.withValue(a.value() + b.value()));
    }
    return byId.values().stream().filter(p -> p.value() != 0 && (p.kind() != PositionKind.CASH || includeCash))
        .toList();
  }

  static Double percentage(double amount, double denominator) {
    return denominator > 0 ? amount * 100.0 / denominator : null;
  }

  private record PendingRow(ReportRowType type, Position position, SourceDto source) {
  }

  /** Accumulators of one calculation. */
  private static final class Run {
    private final Map<Integer, Issue> issues;
    private final Map<String, CompanyAccumulator> companies = new TreeMap<>();
    private final List<FundDto> funds = new ArrayList<>();
    private final List<PendingRow> rows = new ArrayList<>();
    private final Map<EconomicSector, Double> sectors = new EnumMap<>(EconomicSector.class);
    private double denominator;
    private boolean fundHeld;
    private boolean holdingsPublished;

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
        addSectors(position, exposure);
        addRow(ReportRowType.LEVERAGE_RESIDUAL, position, null, value - exposure);
        addExposure(position, exposure);
      }
      }
    }

    private void addExposure(Position position, double exposure) {
      switch (position.kind()) {
      case DIRECT_EQUITY -> {
        Issue issue = position.idEquityIssue() == null ? null : issues.get(position.idEquityIssue());
        if (issue == null) {
          addRow(ReportRowType.NOT_IDENTIFIED, position, null, exposure);
        } else {
          company(issue).add(issue, position, null, exposure, null);
        }
      }
      case PRIVATE_EQUITY -> addRow(ReportRowType.PRIVATE_POSITION, position, null, exposure);
      case DIRECT_NON_EQUITY -> addRow(ReportRowType.NON_EQUITY, position, null, exposure);
      default -> addFund(position, exposure);
      }
    }

    private void addSectors(Position position, double exposure) {
      position.sectorWeights().forEach((sector, weight) -> {
        if (sector.macroGroup() != null) {
          sectors.merge(sector, exposure * weight, Double::sum);
        }
      });
    }

    private void addFund(Position position, double exposure) {
      fundHeld = true;
      Composition composition = position.composition();
      if (composition == null) {
        addRow(ReportRowType.FUND_REMAINDER, position, 1.0, exposure);
        funds.add(new FundDto(position.idSecuritycurrency(), position.name(), position.value(), position.leverage(),
            exposure, 0, exposure, 0, position.value() - exposure, null, null, 0, position.profile()));
        return;
      }
      holdingsPublished |= !composition.holdings().isEmpty();
      double identifiedWeight = 0;
      double identified = 0;
      int count = 0;
      for (Holding holding : composition.holdings()) {
        Issue issue = issues.get(holding.idEquityIssue());
        if (issue != null) {
          double amount = exposure * holding.weight();
          company(issue).add(issue, position, holding.weight(), amount, holding);
          identifiedWeight += holding.weight();
          identified += amount;
          count++;
        }
      }
      double nonEquityWeight = composition.nonEquityWeight();
      double remainderWeight = 1.0 - identifiedWeight - nonEquityWeight;
      addRow(ReportRowType.FUND_REMAINDER, position, remainderWeight, exposure * remainderWeight);
      addRow(ReportRowType.NON_EQUITY, position, nonEquityWeight, exposure * nonEquityWeight);
      funds.add(new FundDto(position.idSecuritycurrency(), position.name(), position.value(), position.leverage(),
          exposure, identified, exposure * remainderWeight, exposure * nonEquityWeight, position.value() - exposure,
          identifiedWeight, nonEquityWeight, count, position.profile()));
    }

    private CompanyAccumulator company(Issue issue) {
      return companies.computeIfAbsent(issue.groupKey(), _ -> new CompanyAccumulator(issue.companyKey()));
    }

    private void addRow(ReportRowType type, Position position, Double weight, double amount) {
      if (amount != 0) {
        rows.add(new PendingRow(type, position, source(position, weight, amount)));
      }
    }

    private List<CompanyRowDto> companyRows(Function<String, InstrumentLogoRefDto> logos) {
      List<CompanyAccumulator> ordered = companies.entrySet().stream()
          .sorted(Comparator.comparing((Map.Entry<String, CompanyAccumulator> e) -> e.getValue().amount() > 0 ? 0 : 1)
              .thenComparingDouble(e -> e.getValue().amount() > 0 ? -e.getValue().amount() : e.getValue().amount())
              .thenComparing(Map.Entry::getKey))
          .map(Map.Entry::getValue).toList();
      List<CompanyRowDto> result = new ArrayList<>(ordered.size());
      int rank = 0;
      for (CompanyAccumulator company : ordered) {
        Integer position = company.amount() > 0 ? ++rank : null;
        result.add(company.row(position, denominator, logos));
      }
      return result;
    }

    private List<ClosingRowDto> closingRows() {
      List<ClosingRowDto> result = new ArrayList<>();
      for (ReportRowType type : CLOSING_ORDER) {
        List<PendingRow> ofType = rows.stream().filter(r -> r.type() == type).toList();
        if (type == ReportRowType.PRIVATE_POSITION || type == ReportRowType.NOT_IDENTIFIED) {
          for (PendingRow row : ofType) {
            double amount = row.source().amount();
            result.add(new ClosingRowDto(type, row.position().idSecuritycurrency(), row.position().name(), amount,
                percentage(amount, denominator), List.of(row.source())));
          }
        } else if (!ofType.isEmpty()) {
          List<SourceDto> sources = ofType.stream().map(PendingRow::source).toList();
          double amount = sources.stream().mapToDouble(SourceDto::amount).sum();
          result.add(new ClosingRowDto(type, null, null, amount, percentage(amount, denominator), sources));
        }
      }
      return result;
    }

    private ConcentrationDto concentration(List<CompanyRowDto> companyRows) {
      List<CompanyRowDto> ranked = companyRows.stream().filter(c -> c.rank() != null).toList();
      double topTen = ranked.stream().limit(TOP).mapToDouble(CompanyRowDto::amount).sum();
      var largestSector = sectors.entrySet().stream().filter(e -> e.getValue() > 0)
          .max(Comparator.comparingDouble((Map.Entry<EconomicSector, Double> e) -> e.getValue())
              .thenComparing(Map.Entry::getKey, Comparator.reverseOrder()))
          .orElse(null);
      double sectorAmount = largestSector == null ? 0 : largestSector.getValue();
      double economic = sectors.values().stream().mapToDouble(Double::doubleValue).sum();
      double identified = companyRows.stream().mapToDouble(CompanyRowDto::amount).sum();
      return new ConcentrationDto(ranked.size(), topTen, percentage(topTen, denominator),
          ranked.isEmpty() ? null : ranked.getFirst(), largestSector == null ? null : largestSector.getKey(),
          sectorAmount, largestSector == null ? null : percentage(sectorAmount, denominator),
          percentage(economic, denominator), percentage(identified, denominator));
    }
  }

  static SourceDto source(Position position, Double weight, double amount) {
    return new SourceDto(position.idSecuritycurrency(), position.name(), position.value(),
        position.kind() == PositionKind.CASH ? 1.0 : position.leverage(), weight, amount);
  }

  /** Exposure of one issue in a company group, with the texts of a readable private holdings file as fallback. */
  private static final class IssueAccumulator {
    private final Issue issue;
    private double direct;
    private double throughFunds;
    private String fileName;
    private EconomicSector fileSector;

    private IssueAccumulator(Issue issue) {
      this.issue = issue;
    }

    private double amount() {
      return direct + throughFunds;
    }

    private String name() {
      return issue.name() != null ? issue.name() : fileName;
    }

    /** The public sector of the issue wins over the sector of a private holdings file. */
    private EconomicSector sector() {
      return issue.sector() != null ? issue.sector() : fileSector;
    }

    private IssueDto dto() {
      return new IssueDto(issue.idEquityIssue(), issue.isin(), name(), sector(), issue.countryCode(),
          issue.idSecuritycurrency(), direct, throughFunds, amount());
    }
  }

  /** Contribution of one held position to a company, its fund weights summed over the issues of the group. */
  private static final class SourceAccumulator {
    private final Position position;
    private Double weight;
    private double amount;

    private SourceAccumulator(Position position) {
      this.position = position;
    }
  }

  private static final class CompanyAccumulator {
    private final String companyKey;
    private final Map<Integer, IssueAccumulator> issues = new TreeMap<>();
    private final Map<Integer, SourceAccumulator> sources = new TreeMap<>();

    private CompanyAccumulator(String companyKey) {
      this.companyKey = companyKey;
    }

    /** A null weight marks a direct holding. */
    private void add(Issue issue, Position position, Double weight, double amount, Holding holding) {
      var target = issues.computeIfAbsent(issue.idEquityIssue(), _ -> new IssueAccumulator(issue));
      if (weight == null) {
        target.direct += amount;
      } else {
        target.throughFunds += amount;
      }
      if (holding != null) {
        target.fileName = target.fileName == null ? holding.fileName() : target.fileName;
        target.fileSector = target.fileSector == null ? holding.fileSector() : target.fileSector;
      }
      var source = sources.computeIfAbsent(position.idSecuritycurrency(), _ -> new SourceAccumulator(position));
      source.amount += amount;
      if (weight != null) {
        source.weight = source.weight == null ? weight : source.weight + weight;
      }
    }

    private double direct() {
      return issues.values().stream().mapToDouble(i -> i.direct).sum();
    }

    private double throughFunds() {
      return issues.values().stream().mapToDouble(i -> i.throughFunds).sum();
    }

    private double amount() {
      return direct() + throughFunds();
    }

    private CompanyRowDto row(Integer rank, double denominator, Function<String, InstrumentLogoRefDto> logos) {
      List<IssueAccumulator> ordered = issues.values().stream()
          .sorted(Comparator.comparingDouble((IssueAccumulator i) -> -Math.abs(i.amount()))
              .thenComparingInt(i -> i.issue.idEquityIssue()))
          .toList();
      IssueAccumulator lead = ordered.getFirst();
      boolean mixed = ordered.stream().map(IssueAccumulator::sector).filter(Objects::nonNull).distinct().count() > 1;
      List<SourceDto> sourceRows = sources.values().stream().map(s -> source(s.position, s.weight, s.amount)).toList();
      double amount = amount();
      return new CompanyRowDto(companyKey == null ? ReportRowType.LISTING : ReportRowType.COMPANY, rank, amount < 0,
          companyKey, lead.issue.idEquityIssue(), lead.issue.isin(), lead.name(), lead.sector(), mixed,
          lead.issue.countryCode(), lead.issue.idSecuritycurrency(),
          lead.issue.isin() == null ? null : logos.apply(lead.issue.isin()), direct(), throughFunds(), amount,
          percentage(amount, denominator), sourceRows, ordered.stream().map(IssueAccumulator::dto).toList());
    }
  }
}
