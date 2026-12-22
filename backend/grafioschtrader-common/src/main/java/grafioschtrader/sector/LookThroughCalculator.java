package grafioschtrader.sector;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;

import grafioschtrader.dto.InstrumentLogoRefDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.AssetclassTotalDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.ClassAmountDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.ClosingRowDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.CompanyRowDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.CompanyTotalDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.ConcentrationDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.FundDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.IssueDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.LargestCompanyDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.SourceDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.UnreviewedIssuersDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.ProfileDto;
import grafioschtrader.reportviews.securityaccount.SectorReportInfoDto;
import grafioschtrader.sector.SectorCalculation.Weight;
import grafioschtrader.sector.SectorCalculation.WeightKey;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.ReportRowType;
import grafioschtrader.types.SectorSleeve;

/**
 * Splits the account values of the positions into the equity issues and bond issuers they hold directly or through
 * funds, grouped by reporting asset class and additionally totalled per company across all classes. The calculation
 * reads no clock, database or network, so the same positions always produce the same rows, regardless of input order.
 *
 * <p>
 * For a looked-through position with account value V, leverage L and exposure B = V × L, each identified equity issue
 * or bond issuer receives B × w in the reporting class of its sleeve, other assets ({@link EconomicSector#NON_EQUITY})
 * close as {@link ReportRowType#NON_EQUITY}, the remaining investable weight of each class closes as
 * {@link ReportRowType#FUND_REMAINDER}, and V − B closes as {@link ReportRowType#LEVERAGE_RESIDUAL}. All rows of a
 * class sum to the class total, and all rows of either grouping sum to the denominator.
 * </p>
 */
public final class LookThroughCalculator {

  private static final int TOP = 10;
  private static final double EPS_ZERO = 1e-14;
  private static final Comparator<AssetclassType> CLASS_ORDER = Comparator.nullsLast(Comparator.naturalOrder());
  static final List<ReportRowType> CLOSING_ORDER = List.of(ReportRowType.PRIVATE_POSITION, ReportRowType.NOT_IDENTIFIED,
      ReportRowType.FUND_REMAINDER, ReportRowType.NON_EQUITY, ReportRowType.LEVERAGE_RESIDUAL,
      ReportRowType.OUTSIDE_CLASSIFICATION, ReportRowType.CASH);

  private LookThroughCalculator() {
  }

  /** How a held position enters the look-through. */
  public enum PositionKind {
    /** A cash account, included only when cash is part of the denominator. */
    CASH,
    /** A Forex position or a currency CFD, valued once without leverage outside the classification. */
    MARGIN,
    /** A CFD on a share, fund or commodity, looked through by its proxy at the signed notional. */
    CFD,
    /** A public direct equity, linked to its issue when one is known. */
    DIRECT_EQUITY,
    /** A direct equity private to the tenant, shown as a position of its own. */
    PRIVATE_EQUITY,
    /** A direct investment other than an equity, such as a direct bond or commodity. */
    DIRECT_NON_EQUITY,
    /** Any other instrument, looked through by its published composition. */
    FUND
  }

  /**
   * An identified equity holding of a fund.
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

  /** Public issuer data for a direct bond or a debt holding. An issuer may lack a sector, country or company key. */
  public record Issuer(int idBondIssuer, String name, EconomicSector sector, String companyKey, String countryCode,
      boolean locationOfRisk) {

    /** Country-only issuer view for tests that do not check company grouping. */
    public Issuer(int idBondIssuer, String countryCode, boolean locationOfRisk) {
      this(idBondIssuer, null, null, null, countryCode, locationOfRisk);
    }

    /** Company groups and standalone bond issuers never share a key. */
    String groupKey() {
      return companyKey != null ? "K:" + companyKey : "B:" + idBondIssuer;
    }
  }

  /** Signed net fraction of the whole fund in one debt sleeve, with optional local/known currency weights. */
  public record BondHolding(Issuer issuer, SectorSleeve sleeve, double weight, double grossWeight, Double localWeight,
      Double knownWeight) {
    public BondHolding(Issuer issuer, SectorSleeve sleeve, double weight, double grossWeight) {
      this(issuer, sleeve, weight, grossWeight, null, null);
    }
  }

  /**
   * Published composition of a looked-through instrument. The holdings are kept in stable order so that sums do not
   * depend on the order in which a provider listed them.
   *
   * @param holdings        identified equities
   * @param bonds           identified bond issuers by sleeve
   * @param nonEquityWeight non-equity fraction of the whole fund when sleeve weights are absent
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

    /** Sum of the signed weights of the identified equity holdings. */
    public double identifiedWeight() {
      return holdings.stream().mapToDouble(Holding::weight).sum();
    }

    /** A negative equity holding weight makes the composition incomparable in the overlap. */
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
   * @param companyKey         key grouping share classes and bond issuers into a company, null for a single listing
   * @param countryCode        country of the issue, null when no source names a known country
   * @param locationOfRisk     the country is only a fund's location of risk, no source names the issuer's country
   * @param idSecuritycurrency global security for navigation, null without one
   */
  public record Issue(int idEquityIssue, String isin, String name, EconomicSector sector, String companyKey,
      String countryCode, boolean locationOfRisk, Integer idSecuritycurrency) {

    /** Company groups and single listings never share a key. */
    String groupKey() {
      return companyKey != null ? "K:" + companyKey : "E:" + idEquityIssue;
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
   * @param composition           published composition of a fund or a CFD, null without a profile
   * @param weights               published sleeve and sector weights, empty for cash, margin or synthetic fixtures
   * @param profile               origin of the published profile, null for cash and margin instruments
   * @param issuerCountry         issuer country of the held security for direct positions; null for a fund or a CFD
   * @param assetclassType        category of the held instrument or cash account
   * @param outsideClassification whether to use the account value without a leverage or composition breakdown
   * @param bondIssuer            issuer linked to a direct bond, if known
   * @param privatePosition       whether the security is private to the active tenant
   * @param privateBondIssuerName free-text issuer name of a private direct bond, visible only to its owning tenant
   * @param exposure              signed exposure in the reporting currency: the notional of a CFD, otherwise the
   *                              account value times the leverage factor
   * @param currency              denomination currency of a direct non-equity security
   *                              ({@link PositionKind#DIRECT_NON_EQUITY}); null for funds, CFDs and equities
   */
  public record Position(int idSecuritycurrency, String name, double value, double leverage, PositionKind kind,
      Integer idEquityIssue, Composition composition, Map<WeightKey, Weight> weights, ProfileDto profile,
      String issuerCountry, AssetclassType assetclassType, boolean outsideClassification, Issuer bondIssuer,
      boolean privatePosition, String privateBondIssuerName, double exposure, String currency) {

    /** Position without direct-bond currency metadata. */
    public Position(int idSecuritycurrency, String name, double value, double leverage, PositionKind kind,
        Integer idEquityIssue, Composition composition, Map<WeightKey, Weight> weights, ProfileDto profile,
        String issuerCountry, AssetclassType assetclassType, boolean outsideClassification, Issuer bondIssuer,
        boolean privatePosition, String privateBondIssuerName, double exposure) {
      this(idSecuritycurrency, name, value, leverage, kind, idEquityIssue, composition, weights, profile, issuerCountry,
          assetclassType, outsideClassification, bondIssuer, privatePosition, privateBondIssuerName, exposure, null);
    }

    /**
     * Position whose exposure is the account value times the leverage factor. A CFD notional is passed on the canonical
     * constructor instead.
     */
    public Position(int idSecuritycurrency, String name, double value, double leverage, PositionKind kind,
        Integer idEquityIssue, Composition composition, Map<WeightKey, Weight> weights, ProfileDto profile,
        String issuerCountry, AssetclassType assetclassType, boolean outsideClassification, Issuer bondIssuer,
        boolean privatePosition, String privateBondIssuerName) {
      this(idSecuritycurrency, name, value, leverage, kind, idEquityIssue, composition, weights, profile, issuerCountry,
          assetclassType, outsideClassification, bondIssuer, privatePosition, privateBondIssuerName, value * leverage,
          null);
    }

    /** Position with unsplit sector weights in {@link SectorSleeve#HELD}, for country tests and fixtures. */
    public Position(int idSecuritycurrency, String name, double value, double leverage, PositionKind kind,
        Integer idEquityIssue, Composition composition, Map<EconomicSector, Double> sectorWeights, ProfileDto profile,
        String issuerCountry, AssetclassType assetclassType, boolean outsideClassification, Issuer bondIssuer) {
      this(idSecuritycurrency, name, value, leverage, kind, idEquityIssue, composition, heldWeights(sectorWeights),
          profile, issuerCountry, assetclassType, outsideClassification, bondIssuer,
          kind == PositionKind.PRIVATE_EQUITY, null);
    }

    /** Position for calculations that use neither reporting classes nor bond issuers. */
    public Position(int idSecuritycurrency, String name, double value, double leverage, PositionKind kind,
        Integer idEquityIssue, Composition composition, Map<EconomicSector, Double> sectorWeights, ProfileDto profile,
        String issuerCountry) {
      this(idSecuritycurrency, name, value, leverage, kind, idEquityIssue, composition, heldWeights(sectorWeights),
          profile, issuerCountry, null, kind == PositionKind.MARGIN, null, kind == PositionKind.PRIVATE_EQUITY, null);
    }

    /** Sums the account value and the exposure of two positions of the same security. */
    Position plus(Position other) {
      return new Position(idSecuritycurrency, name, value + other.value, leverage, kind, idEquityIssue, composition,
          weights, profile, issuerCountry, assetclassType, outsideClassification, bondIssuer, privatePosition,
          privateBondIssuerName, exposure + other.exposure, currency);
    }

    private static Map<WeightKey, Weight> heldWeights(Map<EconomicSector, Double> sectorWeights) {
      if (sectorWeights == null || sectorWeights.isEmpty()) {
        return Map.of();
      }
      Map<WeightKey, Weight> map = new TreeMap<>();
      sectorWeights
          .forEach((sector, weight) -> map.put(new WeightKey(SectorSleeve.HELD, sector), Weight.of(weight, null)));
      return map;
    }
  }

  /**
   * Calculates both groupings of the company look-through: by reporting asset class and totalled per company across all
   * classes, together with fund headers, per-class and overall concentration figures, and unreviewed bond issuers.
   *
   * @param currency    reporting currency
   * @param positions   positions of the scope; several positions of one security are combined
   * @param issues      every issue that a direct equity or a holding refers to, keyed by id
   * @param includeCash include cash accounts in the rows and the denominator
   * @param logos       logo for an ISIN, may answer null
   * @param info        publication dates and warnings of the profiles used
   * @return the look-through whose summed rows equal the denominator before rounding in both groupings
   */
  public static LookThroughDto calculate(String currency, List<Position> positions, Map<Integer, Issue> issues,
      boolean includeCash, Function<String, InstrumentLogoRefDto> logos, SectorReportInfoDto info) {
    var run = new Run(issues);
    var combined = combine(positions, includeCash);
    combined.forEach(p -> run.denominator += p.value());
    combined.forEach(run::add);
    return run.result(currency, includeCash, logos, info);
  }

  /**
   * Sums the company rows and closing rows of the grouping by asset class, which together must equal the denominator.
   *
   * @param lookThrough calculated look-through
   * @return unrounded sum of every summed row
   */
  public static double summedRows(LookThroughDto lookThrough) {
    return lookThrough.companies().stream().mapToDouble(CompanyRowDto::amount).sum()
        + lookThrough.closingRows().stream().mapToDouble(ClosingRowDto::amount).sum();
  }

  /**
   * Sums the company totals and total closing rows across asset classes, which together must equal the denominator.
   *
   * @param lookThrough calculated look-through
   * @return unrounded sum of every summed row in the company-total grouping
   */
  public static double summedTotalRows(LookThroughDto lookThrough) {
    return lookThrough.companyTotals().stream().mapToDouble(CompanyTotalDto::amount).sum()
        + lookThrough.totalClosingRows().stream().mapToDouble(ClosingRowDto::amount).sum();
  }

  /** Several positions of one security become one, ordered by id and without zero values. */
  static List<Position> combine(List<Position> positions, boolean includeCash) {
    Map<Integer, Position> byId = new TreeMap<>();
    for (Position position : positions) {
      byId.merge(position.idSecuritycurrency(), position, Position::plus);
    }
    return byId.values().stream()
        .filter(p -> (p.value() != 0 || p.exposure() != 0) && (p.kind() != PositionKind.CASH || includeCash)).toList();
  }

  static Double percentage(double amount, double denominator) {
    return denominator > 0 ? amount * 100.0 / denominator : null;
  }

  static SourceDto source(Position position, Double weight, double amount) {
    boolean balance = position.kind() == PositionKind.CASH || position.outsideClassification();
    return new SourceDto(position.idSecuritycurrency(), position.name(), position.value(),
        balance ? 1.0 : position.leverage(), balance ? position.value() : position.exposure(), weight, amount);
  }

  static List<SourceDto> mergeSources(List<SourceDto> sources) {
    Map<Integer, SourceDto> byId = new TreeMap<>();
    for (SourceDto s : sources) {
      byId.merge(s.idSecuritycurrency(), s,
          (a, b) -> new SourceDto(a.idSecuritycurrency(), a.name(), a.accountValueSecurityMC(), a.leverageFactor(),
              a.exposure(), a.weight() != null && b.weight() != null ? a.weight() + b.weight() : null,
              a.amount() + b.amount()));
    }
    return List.copyOf(byId.values());
  }

  private static String classId(AssetclassType type) {
    return type == null ? "NONE" : type.name();
  }

  private record PendingClosing(AssetclassType assetclassType, ReportRowType type, Position position, String label,
      SourceDto source) {
  }

  /** Accumulators of one calculation, partitioned by reporting asset class. */
  private static final class Run {
    private final Map<Integer, Issue> issues;
    private final Map<AssetclassType, Map<String, CompanyAccumulator>> companiesByClass = new HashMap<>();
    private final Map<AssetclassType, Map<EconomicSector, Double>> sectorsByClass = new HashMap<>();
    private final Map<AssetclassType, Double> grossByClass = new HashMap<>();
    private final Map<AssetclassType, Double> economicGrossByClass = new HashMap<>();
    private final Map<AssetclassType, Double> identifiedGrossByClass = new HashMap<>();
    private final List<FundDto> funds = new ArrayList<>();
    private final List<PendingClosing> closings = new ArrayList<>();
    private double denominator;
    private boolean fundHeld;
    private boolean holdingsPublished;

    private Run(Map<Integer, Issue> issues) {
      this.issues = issues;
    }

    private void add(Position position) {
      double value = position.value();
      AssetclassType held = position.assetclassType();
      if (position.kind() == PositionKind.CASH || position.outsideClassification()) {
        grossByClass.merge(held, Math.abs(value), Double::sum);
        addClosing(held,
            position.kind() == PositionKind.CASH ? ReportRowType.CASH : ReportRowType.OUTSIDE_CLASSIFICATION, position,
            null, null, value);
        return;
      }
      double exposure = position.exposure();
      addSectorsAndGross(position, held, exposure);
      addClosing(held, ReportRowType.LEVERAGE_RESIDUAL, position, null, null, value - exposure);
      addExposure(position, held, exposure);
    }

    private void addSectorsAndGross(Position position, AssetclassType held, double exposure) {
      if (position.weights().isEmpty()) {
        boolean lookedThrough = position.kind() == PositionKind.FUND || position.kind() == PositionKind.CFD;
        double grossWeight = lookedThrough && position.composition() != null ? position.composition().grossWeight()
            : 1.0;
        grossByClass.merge(held, Math.abs(exposure) * grossWeight, Double::sum);
        return;
      }
      position.weights().forEach((key, weight) -> {
        AssetclassType cls = key.sleeve().reportingClass(held);
        double grossAmount = Math.abs(exposure) * weight.grossWeight();
        grossByClass.merge(cls, grossAmount, Double::sum);
        if (key.sector().macroGroup() != null) {
          sectorsByClass.computeIfAbsent(cls, _ -> new EnumMap<>(EconomicSector.class)).merge(key.sector(),
              exposure * weight.weight(), Double::sum);
          economicGrossByClass.merge(cls, grossAmount, Double::sum);
        }
      });
    }

    private void addExposure(Position position, AssetclassType held, double exposure) {
      switch (position.kind()) {
      case DIRECT_EQUITY -> addDirectEquity(position, held, exposure);
      case PRIVATE_EQUITY -> addClosing(held, ReportRowType.PRIVATE_POSITION, position, position.name(), null,
          exposure);
      case DIRECT_NON_EQUITY -> addDirectNonEquity(position, held, exposure);
      default -> addFund(position, held, exposure);
      }
    }

    private void addDirectEquity(Position position, AssetclassType held, double exposure) {
      Issue issue = position.idEquityIssue() == null ? null : issues.get(position.idEquityIssue());
      if (issue == null) {
        addClosing(held, ReportRowType.NOT_IDENTIFIED, position, position.name(), null, exposure);
      } else {
        company(held, issue.groupKey(), issue.companyKey()).addEquity(issue, position, null, exposure, null);
        identifiedGrossByClass.merge(held, Math.abs(exposure), Double::sum);
      }
    }

    private void addDirectNonEquity(Position position, AssetclassType held, double exposure) {
      if (position.privatePosition()) {
        String label = position.privateBondIssuerName() != null ? position.privateBondIssuerName() : position.name();
        addClosing(held, ReportRowType.PRIVATE_POSITION, position, label, null, exposure);
        return;
      }
      if (position.bondIssuer() != null) {
        Issuer issuer = position.bondIssuer();
        String resolvedCountry = issuer.countryCode() != null ? issuer.countryCode() : position.issuerCountry();
        String localCcy = BondHoldings.countryCurrency(resolvedCountry);
        String posCcy = position.currency() == null || position.currency().isBlank() ? null
            : position.currency().strip().toUpperCase(Locale.ROOT);
        double localAmount = 0.0;
        double hardAmount = 0.0;
        double unknownAmount = 0.0;
        if (posCcy == null || localCcy == null) {
          unknownAmount = exposure;
        } else if (posCcy.equals(localCcy)) {
          localAmount = exposure;
        } else {
          hardAmount = exposure;
        }
        company(held, issuer.groupKey(), issuer.companyKey()).addBond(issuer, position, null, exposure, localAmount,
            hardAmount, unknownAmount, directBondSector(position), position.issuerCountry());
        identifiedGrossByClass.merge(held, Math.abs(exposure), Double::sum);
        return;
      }
      boolean directBond = held == AssetclassType.FIXED_INCOME || held == AssetclassType.CONVERTIBLE_BOND;
      addClosing(held, directBond ? ReportRowType.NOT_IDENTIFIED : ReportRowType.NON_EQUITY, position,
          directBond ? position.name() : null, null, exposure);
    }

    private static EconomicSector directBondSector(Position position) {
      if (position.weights().size() != 1) {
        return null;
      }
      EconomicSector sector = position.weights().keySet().iterator().next().sector();
      return sector == EconomicSector.UNCLASSIFIED || sector == EconomicSector.NON_EQUITY ? null : sector;
    }

    private void addFund(Position position, AssetclassType held, double exposure) {
      fundHeld = true;
      Composition composition = position.composition();
      if (composition == null) {
        addClosing(held, ReportRowType.FUND_REMAINDER, position, null, 1.0, exposure);
        funds.add(new FundDto(position.idSecuritycurrency(), position.name(), position.value(), position.leverage(),
            exposure, 0, exposure, 0, position.value() - exposure, null, null, 0, position.profile()));
        return;
      }
      holdingsPublished |= !composition.holdings().isEmpty() || !composition.bonds().isEmpty();
      Map<AssetclassType, Double> identifiedByClass = new HashMap<>();
      double identifiedWeight = 0;
      double identified = 0;
      int count = 0;
      AssetclassType equityClass = SectorSleeve.EQUITIES.reportingClass(held);
      for (Holding holding : composition.holdings()) {
        Issue issue = issues.get(holding.idEquityIssue());
        if (issue != null) {
          double amount = exposure * holding.weight();
          company(equityClass, issue.groupKey(), issue.companyKey()).addEquity(issue, position, holding.weight(),
              amount, holding);
          identifiedByClass.merge(equityClass, holding.weight(), Double::sum);
          identifiedGrossByClass.merge(equityClass, Math.abs(exposure) * holding.grossWeight(), Double::sum);
          identifiedWeight += holding.weight();
          identified += amount;
          count++;
        }
      }
      for (BondHolding bond : composition.bonds()) {
        Issuer issuer = bond.issuer();
        if (issuer != null) {
          AssetclassType bondClass = bond.sleeve().reportingClass(held);
          double amount = exposure * bond.weight();
          double localAmount;
          double hardAmount;
          double unknownAmount;
          if (bond.knownWeight() == null || bond.localWeight() == null) {
            localAmount = 0.0;
            hardAmount = 0.0;
            unknownAmount = amount;
          } else {
            localAmount = exposure * bond.localWeight();
            hardAmount = exposure * (bond.knownWeight() - bond.localWeight());
            unknownAmount = exposure * (bond.weight() - bond.knownWeight());
          }
          company(bondClass, issuer.groupKey(), issuer.companyKey()).addBond(issuer, position, bond.weight(), amount,
              localAmount, hardAmount, unknownAmount, null, null);
          identifiedByClass.merge(bondClass, bond.weight(), Double::sum);
          identifiedGrossByClass.merge(bondClass, Math.abs(exposure) * bond.grossWeight(), Double::sum);
          identifiedWeight += bond.weight();
          identified += amount;
          count++;
        }
      }
      double nonEquityWeight = 0;
      double nonEquity = 0;
      double remainder = 0;
      if (position.weights().isEmpty()) {
        nonEquityWeight = composition.nonEquityWeight();
        nonEquity = exposure * nonEquityWeight;
        double remainderWeight = 1.0 - identifiedWeight - nonEquityWeight;
        if (Math.abs(remainderWeight) > EPS_ZERO) {
          remainder = exposure * remainderWeight;
          addClosing(held, ReportRowType.FUND_REMAINDER, position, null, remainderWeight, remainder);
        }
        if (Math.abs(nonEquityWeight) > EPS_ZERO) {
          addClosing(held, ReportRowType.NON_EQUITY, position, null, nonEquityWeight, nonEquity);
        }
      } else {
        Map<AssetclassType, Double> nonEquityByClass = new HashMap<>();
        Map<AssetclassType, Double> investableByClass = new HashMap<>();
        position.weights().forEach((key, weight) -> {
          AssetclassType cls = key.sleeve().reportingClass(held);
          if (key.sector() == EconomicSector.NON_EQUITY) {
            nonEquityByClass.merge(cls, weight.weight(), Double::sum);
          } else {
            investableByClass.merge(cls, weight.weight(), Double::sum);
          }
        });
        Set<AssetclassType> classes = new TreeSet<>(CLASS_ORDER);
        classes.addAll(nonEquityByClass.keySet());
        classes.addAll(investableByClass.keySet());
        classes.addAll(identifiedByClass.keySet());
        for (AssetclassType cls : classes) {
          double nonEqW = nonEquityByClass.getOrDefault(cls, 0.0);
          if (Math.abs(nonEqW) > EPS_ZERO) {
            double amount = exposure * nonEqW;
            addClosing(cls, ReportRowType.NON_EQUITY, position, null, nonEqW, amount);
            nonEquityWeight += nonEqW;
            nonEquity += amount;
          }
          double remW = investableByClass.getOrDefault(cls, 0.0) - identifiedByClass.getOrDefault(cls, 0.0);
          if (Math.abs(remW) > EPS_ZERO) {
            double amount = exposure * remW;
            addClosing(cls, ReportRowType.FUND_REMAINDER, position, null, remW, amount);
            remainder += amount;
          }
        }
      }
      funds.add(new FundDto(position.idSecuritycurrency(), position.name(), position.value(), position.leverage(),
          exposure, identified, remainder, nonEquity, position.value() - exposure, identifiedWeight, nonEquityWeight,
          count, position.profile()));
    }

    private CompanyAccumulator company(AssetclassType assetclassType, String groupKey, String companyKey) {
      return companiesByClass.computeIfAbsent(assetclassType, _ -> new TreeMap<>()).computeIfAbsent(groupKey,
          _ -> new CompanyAccumulator(groupKey, companyKey));
    }

    private void addClosing(AssetclassType assetclassType, ReportRowType type, Position position, String label,
        Double weight, double amount) {
      if (amount != 0) {
        closings.add(new PendingClosing(assetclassType, type, position, label, source(position, weight, amount)));
      }
    }

    private LookThroughDto result(String currency, boolean includeCash, Function<String, InstrumentLogoRefDto> logos,
        SectorReportInfoDto info) {
      Set<AssetclassType> classes = new TreeSet<>(CLASS_ORDER);
      classes.addAll(companiesByClass.keySet());
      closings.forEach(c -> classes.add(c.assetclassType()));

      Map<AssetclassType, Double> classTotals = new LinkedHashMap<>();
      Map<String, List<ClassAmountDto>> classAmountsByGroup = new HashMap<>();
      for (AssetclassType cls : classes) {
        double companySum = companiesByClass.getOrDefault(cls, Map.of()).values().stream()
            .mapToDouble(CompanyAccumulator::amount).sum();
        double closingSum = closings.stream().filter(c -> c.assetclassType() == cls)
            .mapToDouble(c -> c.source().amount()).sum();
        classTotals.put(cls, companySum + closingSum);
        companiesByClass.getOrDefault(cls, Map.of())
            .forEach((key, acc) -> classAmountsByGroup.computeIfAbsent(key, _ -> new ArrayList<>())
                .add(new ClassAmountDto(cls, acc.amount(), percentage(acc.amount(), denominator))));
      }

      List<CompanyRowDto> allCompanies = new ArrayList<>();
      List<ClosingRowDto> allClosings = new ArrayList<>();
      List<AssetclassTotalDto> assetclassTotals = new ArrayList<>();
      var classSides = new ReportSides();
      for (AssetclassType cls : classes) {
        double classTotal = classTotals.get(cls);
        List<CompanyRowDto> classCompanies = buildClassCompanies(cls, classTotal, classAmountsByGroup, logos);
        List<ClosingRowDto> classClosings = buildClassClosings(cls, classTotal);
        allCompanies.addAll(classCompanies);
        allClosings.addAll(classClosings);
        var sides = new ReportSides();
        classCompanies.forEach(c -> sides.add(c.rowType(), c.amount()));
        classClosings.forEach(c -> sides.add(c.rowType(), c.amount()));
        classSides.add(sides);
        ConcentrationDto classConcentration = concentrationForClass(cls, classTotal, classCompanies);
        assetclassTotals.add(new AssetclassTotalDto(cls, classTotal, percentage(classTotal, denominator),
            sides.positive(), sides.negative(), sides.leverageResidual(), classConcentration));
      }

      List<CompanyTotalDto> companyTotals = buildCompanyTotals(classes, classAmountsByGroup, logos);
      List<ClosingRowDto> totalClosingRows = buildTotalClosings(allClosings);
      var totalSides = new ReportSides();
      companyTotals.forEach(c -> c.classAmounts().forEach(ca -> totalSides.add(c.rowType(), ca.amount())));
      totalClosingRows.forEach(c -> totalSides.add(c.rowType(), c.amount()));
      ConcentrationDto overallConcentration = concentrationForTotals(companyTotals);
      UnreviewedIssuersDto unreviewed = unreviewedIssuers(companyTotals);
      return new LookThroughDto(currency, denominator, classSides.positive(), classSides.negative(),
          totalSides.positive(), totalSides.negative(), classSides.leverageResidual(), includeCash, allCompanies,
          assetclassTotals, companyTotals, funds, allClosings, totalClosingRows, overallConcentration, unreviewed,
          fundHeld && !holdingsPublished, info);
    }

    private List<CompanyRowDto> buildClassCompanies(AssetclassType cls, double classTotal,
        Map<String, List<ClassAmountDto>> classAmountsByGroup, Function<String, InstrumentLogoRefDto> logos) {
      List<CompanyAccumulator> ordered = sortCompanies(companiesByClass.getOrDefault(cls, Map.of()));
      List<CompanyRowDto> result = new ArrayList<>(ordered.size());
      int rank = 0;
      for (CompanyAccumulator acc : ordered) {
        Integer position = acc.amount() > 0 ? ++rank : null;
        List<ClassAmountDto> others = classAmountsByGroup.getOrDefault(acc.groupKey, List.of()).stream()
            .filter(c -> c.assetclassType() != cls).toList();
        result.add(acc.toClassRow(cls, position, denominator, classTotal, others, logos));
      }
      return result;
    }

    private List<ClosingRowDto> buildClassClosings(AssetclassType cls, double classTotal) {
      List<ClosingRowDto> result = new ArrayList<>();
      for (ReportRowType type : CLOSING_ORDER) {
        List<PendingClosing> ofType = closings.stream().filter(c -> c.assetclassType() == cls && c.type() == type)
            .toList();
        if (type == ReportRowType.PRIVATE_POSITION || type == ReportRowType.NOT_IDENTIFIED) {
          for (PendingClosing row : ofType) {
            double amount = row.source().amount();
            String rowId = classId(cls) + "/" + type + "/" + row.position().idSecuritycurrency();
            result.add(new ClosingRowDto(rowId, cls, type, row.position().idSecuritycurrency(), row.label(), amount,
                percentage(amount, denominator), percentage(amount, classTotal), List.of(row.source())));
          }
        } else if (!ofType.isEmpty()) {
          List<SourceDto> sources = ofType.stream().map(PendingClosing::source).toList();
          double amount = sources.stream().mapToDouble(SourceDto::amount).sum();
          String rowId = classId(cls) + "/" + type;
          result.add(new ClosingRowDto(rowId, cls, type, null, null, amount, percentage(amount, denominator),
              percentage(amount, classTotal), sources));
        }
      }
      return result;
    }

    private List<CompanyTotalDto> buildCompanyTotals(Set<AssetclassType> classes,
        Map<String, List<ClassAmountDto>> classAmountsByGroup, Function<String, InstrumentLogoRefDto> logos) {
      Map<String, CompanyAccumulator> totals = new TreeMap<>();
      for (AssetclassType cls : classes) {
        companiesByClass.getOrDefault(cls, Map.of()).forEach((key, acc) -> totals
            .computeIfAbsent(key, _ -> new CompanyAccumulator(acc.groupKey, acc.companyKey)).merge(acc));
      }
      List<CompanyAccumulator> ordered = sortCompanies(totals);
      List<CompanyTotalDto> result = new ArrayList<>(ordered.size());
      int rank = 0;
      for (CompanyAccumulator acc : ordered) {
        Integer position = acc.amount() > 0 ? ++rank : null;
        result.add(
            acc.toTotalRow(position, denominator, classAmountsByGroup.getOrDefault(acc.groupKey, List.of()), logos));
      }
      return result;
    }

    private List<ClosingRowDto> buildTotalClosings(List<ClosingRowDto> classClosings) {
      List<ClosingRowDto> result = new ArrayList<>();
      for (ReportRowType type : CLOSING_ORDER) {
        List<ClosingRowDto> ofType = classClosings.stream().filter(c -> c.rowType() == type).toList();
        if (type == ReportRowType.PRIVATE_POSITION || type == ReportRowType.NOT_IDENTIFIED) {
          for (ClosingRowDto row : ofType) {
            String rowId = "TOTAL/" + type + "/" + row.idSecuritycurrency();
            result.add(new ClosingRowDto(rowId, row.assetclassType(), type, row.idSecuritycurrency(), row.name(),
                row.amount(), row.percentage(), null, row.sources()));
          }
        } else if (!ofType.isEmpty()) {
          List<SourceDto> merged = LookThroughCalculator
              .mergeSources(ofType.stream().flatMap(r -> r.sources().stream()).toList());
          double amount = ofType.stream().mapToDouble(ClosingRowDto::amount).sum();
          result.add(new ClosingRowDto("TOTAL/" + type, null, type, null, null, amount, percentage(amount, denominator),
              null, merged));
        }
      }
      return result;
    }

    private ConcentrationDto concentrationForClass(AssetclassType cls, double classTotal,
        List<CompanyRowDto> classCompanies) {
      List<CompanyRowDto> ranked = classCompanies.stream().filter(c -> c.rank() != null).toList();
      double topTen = ranked.stream().limit(TOP).mapToDouble(CompanyRowDto::amount).sum();
      LargestCompanyDto largest = ranked.isEmpty() ? null
          : new LargestCompanyDto(ranked.getFirst().companyKey(), ranked.getFirst().isin(), ranked.getFirst().name(),
              ranked.getFirst().amount(), percentage(ranked.getFirst().amount(), classTotal),
              ranked.getFirst().sources().size());
      return concentration(ranked.size(), topTen, classTotal, largest, sectorsByClass.getOrDefault(cls, Map.of()),
          grossByClass.getOrDefault(cls, 0.0), economicGrossByClass.getOrDefault(cls, 0.0),
          identifiedGrossByClass.getOrDefault(cls, 0.0));
    }

    private ConcentrationDto concentrationForTotals(List<CompanyTotalDto> totals) {
      List<CompanyTotalDto> ranked = totals.stream().filter(c -> c.rank() != null).toList();
      double topTen = ranked.stream().limit(TOP).mapToDouble(CompanyTotalDto::amount).sum();
      LargestCompanyDto largest = ranked.isEmpty() ? null
          : new LargestCompanyDto(ranked.getFirst().companyKey(), ranked.getFirst().isin(), ranked.getFirst().name(),
              ranked.getFirst().amount(), percentage(ranked.getFirst().amount(), denominator),
              ranked.getFirst().sources().size());
      Map<EconomicSector, Double> allSectors = new EnumMap<>(EconomicSector.class);
      sectorsByClass.values().forEach(map -> map.forEach((s, v) -> allSectors.merge(s, v, Double::sum)));
      double totalGross = grossByClass.values().stream().mapToDouble(Double::doubleValue).sum();
      double totalEconomicGross = economicGrossByClass.values().stream().mapToDouble(Double::doubleValue).sum();
      double totalIdentifiedGross = identifiedGrossByClass.values().stream().mapToDouble(Double::doubleValue).sum();
      return concentration(ranked.size(), topTen, denominator, largest, allSectors, totalGross, totalEconomicGross,
          totalIdentifiedGross);
    }

    private static ConcentrationDto concentration(int companyCount, double topTen, double denom,
        LargestCompanyDto largestCompany, Map<EconomicSector, Double> sectors, double gross, double economicGross,
        double identifiedGross) {
      var largestSector = sectors.entrySet().stream().filter(e -> e.getValue() > 0)
          .max(Comparator.comparingDouble((Map.Entry<EconomicSector, Double> e) -> e.getValue())
              .thenComparing(Map.Entry::getKey, Comparator.reverseOrder()))
          .orElse(null);
      double sectorAmount = largestSector == null ? 0 : largestSector.getValue();
      return new ConcentrationDto(companyCount, topTen, percentage(topTen, denom), largestCompany,
          largestSector == null ? null : largestSector.getKey(), sectorAmount,
          largestSector == null ? null : percentage(sectorAmount, denom), percentage(economicGross, gross),
          percentage(identifiedGross, gross));
    }

    private static UnreviewedIssuersDto unreviewedIssuers(List<CompanyTotalDto> totals) {
      int count = 0;
      double amount = 0;
      for (CompanyTotalDto row : totals) {
        if (row.rowType() == ReportRowType.BOND_ISSUER && row.sector() != EconomicSector.SOVEREIGN
            && row.sector() != EconomicSector.GOVERNMENT_RELATED) {
          count++;
          amount += row.amount();
        }
      }
      return new UnreviewedIssuersDto(count, amount);
    }

    private static List<CompanyAccumulator> sortCompanies(Map<String, CompanyAccumulator> map) {
      return map.entrySet().stream()
          .sorted(Comparator.comparing((Map.Entry<String, CompanyAccumulator> e) -> e.getValue().amount() > 0 ? 0 : 1)
              .thenComparingDouble(e -> e.getValue().amount() > 0 ? -e.getValue().amount() : e.getValue().amount())
              .thenComparing(Map.Entry::getKey))
          .map(Map.Entry::getValue).toList();
    }
  }

  /** Exposure of one equity issue or one bond issuer within a company accumulator. */
  private static final class ItemAccumulator {
    private final String rowId;
    private final ReportRowType rowType;
    private final Issue issue;
    private final Issuer issuer;
    private final Map<Integer, SourceAccumulator> sources = new TreeMap<>();
    private double direct;
    private double throughFunds;
    private double localCurrencyAmount;
    private double hardCurrencyAmount;
    private double unknownCurrencyAmount;
    private String fileName;
    private EconomicSector fileSector;
    private EconomicSector directSector;
    private String directCountry;

    private ItemAccumulator(Issue issue) {
      this.rowId = "E:" + issue.idEquityIssue();
      this.rowType = ReportRowType.LISTING;
      this.issue = issue;
      this.issuer = null;
    }

    private ItemAccumulator(Issuer issuer) {
      this.rowId = "B:" + issuer.idBondIssuer();
      this.rowType = ReportRowType.BOND_ISSUER;
      this.issue = null;
      this.issuer = issuer;
    }

    private void addSource(Position position, Double weight, double amount) {
      sources.computeIfAbsent(position.idSecuritycurrency(), _ -> new SourceAccumulator(position)).add(weight, amount);
    }

    private ItemAccumulator copy() {
      ItemAccumulator copy = issue != null ? new ItemAccumulator(issue) : new ItemAccumulator(issuer);
      copy.direct = direct;
      copy.throughFunds = throughFunds;
      copy.localCurrencyAmount = localCurrencyAmount;
      copy.hardCurrencyAmount = hardCurrencyAmount;
      copy.unknownCurrencyAmount = unknownCurrencyAmount;
      copy.fileName = fileName;
      copy.fileSector = fileSector;
      copy.directSector = directSector;
      copy.directCountry = directCountry;
      sources.forEach((id, src) -> copy.sources.computeIfAbsent(id, _ -> new SourceAccumulator(src.position))
          .add(src.weight, src.amount));
      return copy;
    }

    private void merge(ItemAccumulator other) {
      direct += other.direct;
      throughFunds += other.throughFunds;
      localCurrencyAmount += other.localCurrencyAmount;
      hardCurrencyAmount += other.hardCurrencyAmount;
      unknownCurrencyAmount += other.unknownCurrencyAmount;
      fileName = fileName == null ? other.fileName : fileName;
      fileSector = fileSector == null ? other.fileSector : fileSector;
      directSector = directSector == null ? other.directSector : directSector;
      directCountry = directCountry == null ? other.directCountry : directCountry;
      other.sources.forEach((id, src) -> sources.computeIfAbsent(id, _ -> new SourceAccumulator(src.position))
          .add(src.weight, src.amount));
    }

    private double amount() {
      return direct + throughFunds;
    }

    private Integer idEquityIssue() {
      return issue == null ? null : issue.idEquityIssue();
    }

    private Integer idBondIssuer() {
      return issuer == null ? null : issuer.idBondIssuer();
    }

    private String isin() {
      return issue == null ? null : issue.isin();
    }

    private String name() {
      if (issue != null) {
        return issue.name() != null ? issue.name() : fileName;
      }
      return issuer.name();
    }

    private EconomicSector sector() {
      if (issue != null) {
        return issue.sector() != null ? issue.sector() : fileSector;
      }
      return issuer.sector() != null ? issuer.sector() : directSector;
    }

    private String countryCode() {
      if (issue != null) {
        return issue.countryCode();
      }
      return issuer.countryCode() != null ? issuer.countryCode() : directCountry;
    }

    private Integer idSecuritycurrency() {
      return issue == null ? null : issue.idSecuritycurrency();
    }

    private IssueDto dto() {
      List<SourceDto> sourceDtos = sources.values().stream().map(s -> source(s.position, s.weight, s.amount)).toList();
      boolean bond = rowType == ReportRowType.BOND_ISSUER;
      return new IssueDto(rowId, rowType, idEquityIssue(), idBondIssuer(), isin(), name(), sector(), countryCode(),
          idSecuritycurrency(), direct, throughFunds, amount(), bond ? localCurrencyAmount : null,
          bond ? hardCurrencyAmount : null, bond ? unknownCurrencyAmount : null, sourceDtos);
    }
  }

  /** Contribution of one held position to a company, its fund weights summed over the items of the group. */
  private static final class SourceAccumulator {
    private final Position position;
    private Double weight;
    private double amount;

    private SourceAccumulator(Position position) {
      this.position = position;
    }

    private void add(Double addedWeight, double addedAmount) {
      amount += addedAmount;
      if (addedWeight != null) {
        weight = weight == null ? addedWeight : weight + addedWeight;
      }
    }
  }

  private static final class CompanyAccumulator {
    private final String groupKey;
    private final String companyKey;
    private final Map<String, ItemAccumulator> items = new TreeMap<>();
    private final Map<Integer, SourceAccumulator> sources = new TreeMap<>();

    private CompanyAccumulator(String groupKey, String companyKey) {
      this.groupKey = groupKey;
      this.companyKey = companyKey;
    }

    /** A null weight marks a direct holding. */
    private void addEquity(Issue issue, Position position, Double weight, double amount, Holding holding) {
      var target = items.computeIfAbsent("E:" + issue.idEquityIssue(), _ -> new ItemAccumulator(issue));
      if (weight == null) {
        target.direct += amount;
      } else {
        target.throughFunds += amount;
      }
      if (holding != null) {
        target.fileName = target.fileName == null ? holding.fileName() : target.fileName;
        target.fileSector = target.fileSector == null ? holding.fileSector() : target.fileSector;
      }
      target.addSource(position, weight, amount);
      addSource(position, weight, amount);
    }

    private void addBond(Issuer issuer, Position position, Double weight, double amount, double localAmount,
        double hardAmount, double unknownAmount, EconomicSector fallbackSector, String fallbackCountry) {
      var target = items.computeIfAbsent("B:" + issuer.idBondIssuer(), _ -> new ItemAccumulator(issuer));
      if (weight == null) {
        target.direct += amount;
      } else {
        target.throughFunds += amount;
      }
      target.localCurrencyAmount += localAmount;
      target.hardCurrencyAmount += hardAmount;
      target.unknownCurrencyAmount += unknownAmount;
      if (fallbackSector != null && target.directSector == null) {
        target.directSector = fallbackSector;
      }
      if (fallbackCountry != null && target.directCountry == null) {
        target.directCountry = fallbackCountry;
      }
      target.addSource(position, weight, amount);
      addSource(position, weight, amount);
    }

    private void addSource(Position position, Double weight, double amount) {
      sources.computeIfAbsent(position.idSecuritycurrency(), _ -> new SourceAccumulator(position)).add(weight, amount);
    }

    private void merge(CompanyAccumulator other) {
      other.items.forEach((key, item) -> items.merge(key, item.copy(), (a, b) -> {
        a.merge(b);
        return a;
      }));
      other.sources.forEach((id, src) -> sources.computeIfAbsent(id, _ -> new SourceAccumulator(src.position))
          .add(src.weight, src.amount));
    }

    private double direct() {
      return items.values().stream().mapToDouble(i -> i.direct).sum();
    }

    private double throughFunds() {
      return items.values().stream().mapToDouble(i -> i.throughFunds).sum();
    }

    private double amount() {
      return direct() + throughFunds();
    }

    private List<ItemAccumulator> orderedItems() {
      return items.values().stream().sorted(Comparator.comparingDouble((ItemAccumulator i) -> -Math.abs(i.amount()))
          .thenComparing(i -> i.issue != null ? 0 : 1).thenComparing(i -> i.rowId)).toList();
    }

    private ReportRowType rowType(ItemAccumulator lead) {
      return companyKey != null ? ReportRowType.COMPANY : lead.rowType;
    }

    private CompanyRowDto toClassRow(AssetclassType assetclassType, Integer rank, double denominator, double classTotal,
        List<ClassAmountDto> otherClasses, Function<String, InstrumentLogoRefDto> logos) {
      List<ItemAccumulator> ordered = orderedItems();
      ItemAccumulator lead = ordered.getFirst();
      double amount = amount();
      return new CompanyRowDto(classId(assetclassType) + "/" + groupKey, assetclassType, rowType(lead), rank,
          amount < 0, companyKey, lead.idEquityIssue(), lead.idBondIssuer(), lead.isin(), resolveName(ordered),
          lead.sector(), hasMixedSectors(ordered), resolveCountry(ordered), lead.idSecuritycurrency(),
          resolveLogo(ordered, logos), direct(), throughFunds(), amount, percentage(amount, denominator),
          percentage(amount, classTotal), sourceDtos(), ordered.stream().map(ItemAccumulator::dto).toList(),
          otherClasses);
    }

    private CompanyTotalDto toTotalRow(Integer rank, double denominator, List<ClassAmountDto> classAmounts,
        Function<String, InstrumentLogoRefDto> logos) {
      List<ItemAccumulator> ordered = orderedItems();
      ItemAccumulator lead = ordered.getFirst();
      double amount = amount();
      var sides = new ReportSides();
      classAmounts.forEach(ca -> sides.add(rowType(lead), ca.amount()));
      return new CompanyTotalDto("TOTAL/" + groupKey, rowType(lead), rank, amount < 0, companyKey, lead.idEquityIssue(),
          lead.idBondIssuer(), lead.isin(), resolveName(ordered), lead.sector(), hasMixedSectors(ordered),
          resolveCountry(ordered), lead.idSecuritycurrency(), resolveLogo(ordered, logos), direct(), throughFunds(),
          amount, percentage(amount, denominator), sides.positive(), sides.negative(), classAmounts, sourceDtos(),
          ordered.stream().map(ItemAccumulator::dto).toList());
    }

    private List<SourceDto> sourceDtos() {
      return sources.values().stream().map(s -> source(s.position, s.weight, s.amount)).toList();
    }

    private static boolean hasMixedSectors(List<ItemAccumulator> ordered) {
      return ordered.stream().map(ItemAccumulator::sector).filter(Objects::nonNull).distinct().count() > 1;
    }

    private static String resolveName(List<ItemAccumulator> ordered) {
      return ordered.stream().map(ItemAccumulator::name).filter(Objects::nonNull).findFirst().orElse(null);
    }

    private static String resolveCountry(List<ItemAccumulator> ordered) {
      return ordered.stream().map(ItemAccumulator::countryCode).filter(Objects::nonNull).findFirst().orElse(null);
    }

    private static InstrumentLogoRefDto resolveLogo(List<ItemAccumulator> ordered,
        Function<String, InstrumentLogoRefDto> logos) {
      return ordered.stream().map(ItemAccumulator::isin).filter(Objects::nonNull).map(logos).filter(Objects::nonNull)
          .findFirst().orElse(null);
    }
  }
}
