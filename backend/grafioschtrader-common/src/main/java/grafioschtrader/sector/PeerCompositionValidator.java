package grafioschtrader.sector;

import static grafioschtrader.types.EconomicSector.UNCLASSIFIED;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import grafioschtrader.connector.sector.EquityIdentifiers;
import grafioschtrader.connector.sector.PeerContent;
import grafioschtrader.connector.sector.PeerContent.Position;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1.Bond;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1.Composition;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1.Holding;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1.SleeveWeight;
import grafioschtrader.gtnet.model.FundInventoryDatasetV1.Offer;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.SectorSleeve;
import grafioschtrader.types.SectorSource;

/**
 * Checks the composition of a GTNet peer without clock, database or network. A peer is not trusted: a contradiction
 * rejects the whole message, because a wrong weight would look like a correct one in every report. A single identifier
 * that cannot be used rejects nothing, its weight stays in the unidentified part.
 */
public final class PeerCompositionValidator {

  /** Matches the tolerance for the weights a supplier has stored. */
  private static final double TOLERANCE = 1e-9;
  private static final int SOURCE_VERSION_LENGTH = 40;
  private static final int MAX_WEIGHTS = SectorSleeve.values().length * EconomicSector.values().length;
  /** The CUSIP issuer number or the normalised name, see {@link CompanyKeys#bondIssuerKey}. */
  private static final Pattern ISSUER_KEY = Pattern.compile("C:[A-Z0-9]{6}|N:.{1,78}");
  /** A peer never passes on what it has from a peer, and the others are local decisions or have no composition. */
  private static final Set<SectorSource> NO_ORIGIN = Set.of(SectorSource.GTNET, SectorSource.PROXY,
      SectorSource.DERIVED, SectorSource.FINDB);

  /** The first rule a message breaks, recorded as the reason of the attempt. */
  public enum Violation {
    IDENTITY, FORM, SIZE, DATES, NUMBERS, DUPLICATES, TOTAL, EQUITIES, BONDS, CURRENCY_PARTS
  }

  /**
   * @param maxRows    maximum number of equity and bond rows
   * @param maxAgeDays maximum age of a composition
   */
  public record Limits(int maxRows, int maxAgeDays) {
  }

  /** Either the content or the violation is null. */
  public record Result(PeerContent content, Violation violation) {
  }

  private record Check(Violation violation, BooleanSupplier fulfilled) {
  }

  private record Sum(double net, double gross) {
    static <T> Sum of(List<T> rows, ToDoubleFunction<T> net, ToDoubleFunction<T> gross) {
      return new Sum(rows.stream().mapToDouble(net).sum(), rows.stream().mapToDouble(gross).sum());
    }
  }

  private final Composition message;
  private final Offer offer;
  private final LocalDate today;
  private final Limits limits;
  private final boolean holdings;

  private PeerCompositionValidator(Composition message, Offer offer, LocalDate today, Limits limits) {
    this.message = message;
    this.offer = offer;
    this.today = today;
    this.limits = limits;
    this.holdings = CompositionKind.HOLDINGS.name().equals(message.kind());
  }

  /**
   * Checks a composition and converts it into GT values.
   *
   * @param message composition as received
   * @param offer   offer it was requested for
   * @param idGNet  peer that supplied it
   * @param today   current UTC date
   * @param limits  limits of this installation
   * @return the content, or the first rule the message breaks
   */
  public static Result check(Composition message, Offer offer, Integer idGNet, LocalDate today, Limits limits) {
    var validator = new PeerCompositionValidator(message, offer, today, limits);
    Violation violation = validator.violation();
    return violation == null ? new Result(validator.content(idGNet), null) : new Result(null, violation);
  }

  /**
   * Whether a composition is neither too old nor dated in the future. A future date would block every local source,
   * because an answer older than the published profile is never used.
   *
   * @param asOf       effective date, or null when the source states none
   * @param fetched    time the peer obtained it, its age in the absence of a date
   * @param today      current UTC date
   * @param maxAgeDays maximum age
   * @return false also when both times are missing
   */
  public static boolean withinDates(LocalDate asOf, LocalDateTime fetched, LocalDate today, int maxAgeDays) {
    LocalDate date = asOf != null ? asOf : fetched == null ? null : fetched.toLocalDate();
    return date != null && !date.isAfter(today.plusDays(1)) && !date.isBefore(today.minusDays(maxAgeDays));
  }

  /** @return the source at the peer, null for one a newer version has introduced */
  public static SectorSource origin(String name) {
    return byName(SectorSource.values(), name);
  }

  /** An unknown origin is accepted, a source that a peer must not pass on is not. */
  public static boolean acceptsOrigin(String name) {
    SectorSource origin = origin(name);
    return origin == null || !NO_ORIGIN.contains(origin);
  }

  private static <E extends Enum<E>> E byName(E[] values, String name) {
    return Stream.of(values).filter(value -> value.name().equals(name)).findFirst().orElse(null);
  }

  private Violation violation() {
    return Stream
        .of(new Check(Violation.IDENTITY, this::isIdentity), new Check(Violation.FORM, this::isForm),
            new Check(Violation.SIZE, this::isSize), new Check(Violation.DATES, this::isDated),
            new Check(Violation.NUMBERS, this::areNumbers), new Check(Violation.DUPLICATES, this::isUnique),
            new Check(Violation.TOTAL, this::isTotal), new Check(Violation.EQUITIES, this::areEquities),
            new Check(Violation.BONDS, () -> areBonds(SectorSleeve.FIXED_INCOME)
                && areBonds(SectorSleeve.CONVERTIBLE_BOND)),
            new Check(Violation.CURRENCY_PARTS, () -> message.bonds().stream().allMatch(this::isCurrencyParts)))
        .filter(check -> !check.fulfilled().getAsBoolean()).map(Check::violation).findFirst().orElse(null);
  }

  private boolean isIdentity() {
    return message.isin() != null && message.isin().equals(offer.isin())
        && Objects.equals(message.assetClass(), offer.assetClass()) && Objects.equals(message.kind(), offer.kind())
        && acceptsOrigin(message.origin());
  }

  /** Only the total of the equities in a composition with holdings has no sector. */
  private boolean isForm() {
    if (message.weights() == null || message.holdings() == null || message.bonds() == null
        || Stream.of(message.weights(), message.holdings(), message.bonds()).flatMap(List::stream)
            .anyMatch(Objects::isNull)) {
      return false;
    }
    boolean rows = holdings || message.holdings().isEmpty() && message.bonds().isEmpty();
    return rows
        && message.weights().stream().allMatch(
            row -> sleeve(row.sleeve()) != null && (row.sector() == null) == (holdings && isEquities(row.sleeve())))
        && message.bonds().stream().map(row -> sleeve(row.sleeve()))
            .allMatch(sleeve -> sleeve == SectorSleeve.FIXED_INCOME || sleeve == SectorSleeve.CONVERTIBLE_BOND);
  }

  private boolean isSize() {
    int rows = message.holdings().size() + message.bonds().size();
    return message.rows() != null && message.rows() == rows && rows <= limits.maxRows()
        && message.weights().size() <= MAX_WEIGHTS
        && (message.sourceVersion() == null || message.sourceVersion().length() <= SOURCE_VERSION_LENGTH);
  }

  private boolean isDated() {
    boolean asOffered = offer.asOfDate() == null
        || message.asOfDate() != null && !message.asOfDate().isBefore(offer.asOfDate());
    return asOffered && withinDates(message.asOfDate(), message.fetchedTime(), today, limits.maxAgeDays());
  }

  private boolean areNumbers() {
    return isGross(message.unidentifiedGrossWeight(), 0.0) && isGross(message.grossWeight(), 0.0)
        && isFinite(message.rawWeightSum())
        && message.weights().stream().allMatch(row -> isGross(row.grossWeight(), row.weight()))
        && message.holdings().stream().allMatch(row -> isGross(row.grossWeight(), row.weight()))
        && message.bonds().stream().allMatch(row -> isGross(row.grossWeight(), row.weight()));
  }

  private static boolean isFinite(Double value) {
    return value != null && Double.isFinite(value);
  }

  private static boolean isGross(Double gross, Double net) {
    return isFinite(gross) && isFinite(net) && gross >= 0.0 && gross >= Math.abs(net) - TOLERANCE;
  }

  private boolean isUnique() {
    return isUnique(message.weights(), row -> List.of(row.sleeve(), Objects.requireNonNullElse(row.sector(), "")))
        && isUnique(message.holdings().stream().map(PeerCompositionValidator::position).toList(),
            row -> row.isin() != null ? row.isin() : row.listing())
        && isUnique(message.bonds(), row -> List.of(row.sleeve(), Objects.requireNonNullElse(row.issuerKey(), "")));
  }

  private static <T> boolean isUnique(List<T> rows, Function<T, Object> identity) {
    Set<Object> seen = new HashSet<>();
    return rows.stream().map(identity).filter(Objects::nonNull).allMatch(seen::add);
  }

  private boolean isTotal() {
    Sum total = sum(message.weights());
    return isEqual(total.net(), 1.0) && isEqual(total.gross(), message.grossWeight());
  }

  /** The rest without a name must be able to exist: a net rest of 0.60 needs a gross weight of at least 0.60. */
  private boolean areEquities() {
    double unidentified = message.unidentifiedGrossWeight();
    if (!holdings) {
      return unidentified == 0.0;
    }
    Sum equities = sum(message.weights().stream().filter(row -> isEquities(row.sleeve())).toList());
    Sum named = Sum.of(message.holdings(), Holding::weight, Holding::grossWeight);
    return isEqual(equities.gross(), named.gross() + unidentified)
        && Math.abs(equities.net() - named.net()) <= unidentified + TOLERANCE;
  }

  private boolean areBonds(SectorSleeve sleeve) {
    Sum total = sum(message.weights().stream().filter(row -> sleeve(row.sleeve()) == sleeve).toList());
    Sum issuers = Sum.of(
        message.bonds().stream().filter(row -> sleeve(row.sleeve()) == sleeve && isIssuerKey(row.issuerKey())).toList(),
        Bond::weight, Bond::grossWeight);
    double rest = total.gross() - issuers.gross();
    return rest >= -TOLERANCE && Math.abs(total.net() - issuers.net()) <= rest + TOLERANCE;
  }

  /** The three amounts the reports show as local, foreign and unknown currency. Offsetting positions stay valid. */
  private boolean isCurrencyParts(Bond row) {
    if (row.localWeight() == null && row.knownWeight() == null) {
      return true;
    }
    return isFinite(row.localWeight()) && isFinite(row.knownWeight())
        && Math.abs(row.localWeight()) + Math.abs(row.knownWeight() - row.localWeight())
            + Math.abs(row.weight() - row.knownWeight()) <= row.grossWeight() + TOLERANCE;
  }

  private static Sum sum(List<SleeveWeight> rows) {
    return Sum.of(rows, SleeveWeight::weight, SleeveWeight::grossWeight);
  }

  private static boolean isEqual(double first, double second) {
    return Math.abs(first - second) <= TOLERANCE;
  }

  private static SectorSleeve sleeve(String name) {
    return byName(SectorSleeve.values(), name);
  }

  private static boolean isEquities(String sleeve) {
    return SectorSleeve.EQUITIES.name().equals(sleeve);
  }

  private static boolean isIssuerKey(String key) {
    return key != null && ISSUER_KEY.matcher(key).matches();
  }

  private static Position position(Holding row) {
    boolean both = row.isin() != null && (row.mic() != null || row.symbol() != null);
    return new Position(both ? null : EquityIdentifiers.validIsin(row.isin()),
        both || row.isin() != null ? null : EquityIdentifiers.listing(row.mic(), row.symbol()), row.weight(),
        row.grossWeight());
  }

  private PeerContent content(Integer idGNet) {
    List<PeerContent.SleeveWeight> weights = new ArrayList<>();
    for (SleeveWeight row : message.weights()) {
      if (row.sector() != null) {
        EconomicSector sector = byName(EconomicSector.values(), row.sector());
        weights.add(new PeerContent.SleeveWeight(sleeve(row.sleeve()), sector == null ? UNCLASSIFIED : sector,
            row.weight(), row.grossWeight()));
      }
    }
    return new PeerContent(idGNet, origin(message.origin()),
        holdings ? CompositionKind.HOLDINGS : CompositionKind.AGGREGATED, message.rawWeightSum(),
        message.grossWeight(), message.unidentifiedGrossWeight(), weights,
        message.holdings().stream().map(PeerCompositionValidator::position).toList(),
        message.bonds().stream().filter(row -> isIssuerKey(row.issuerKey()))
            .map(row -> new PeerContent.Bond(row.issuerKey(), sleeve(row.sleeve()), row.weight(), row.grossWeight(),
                row.localWeight(), row.knownWeight()))
            .toList());
  }
}
