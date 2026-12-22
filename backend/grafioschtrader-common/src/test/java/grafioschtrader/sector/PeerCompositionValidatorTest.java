package grafioschtrader.sector;

import static grafioschtrader.sector.PeerCompositionValidator.Violation.BONDS;
import static grafioschtrader.sector.PeerCompositionValidator.Violation.CURRENCY_PARTS;
import static grafioschtrader.sector.PeerCompositionValidator.Violation.DATES;
import static grafioschtrader.sector.PeerCompositionValidator.Violation.DUPLICATES;
import static grafioschtrader.sector.PeerCompositionValidator.Violation.EQUITIES;
import static grafioschtrader.sector.PeerCompositionValidator.Violation.FORM;
import static grafioschtrader.sector.PeerCompositionValidator.Violation.IDENTITY;
import static grafioschtrader.sector.PeerCompositionValidator.Violation.NUMBERS;
import static grafioschtrader.sector.PeerCompositionValidator.Violation.SIZE;
import static grafioschtrader.sector.PeerCompositionValidator.Violation.TOTAL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.connector.sector.EquityIssueKey.Listing;
import grafioschtrader.connector.sector.PeerContent;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1.Bond;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1.Composition;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1.Holding;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1.SleeveWeight;
import grafioschtrader.gtnet.model.FundInventoryDatasetV1.Offer;
import grafioschtrader.sector.PeerCompositionValidator.Limits;
import grafioschtrader.sector.PeerCompositionValidator.Violation;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.SectorSleeve;
import grafioschtrader.types.SectorSource;

/** One mixed fund that is accepted, and one contradiction for each rule. */
class PeerCompositionValidatorTest {

  private static final LocalDate TODAY = LocalDate.of(2026, 12, 20);
  private static final LocalDate AS_OF = LocalDate.of(2026, 12, 10);
  private static final String FUND = "IE00B4L5Y983";
  private static final String SHARE = "CH0012005267";
  private static final Limits LIMITS = new Limits(5, 120);

  /** 60 % equities in two positions, 30 % bonds of one issuer and 10 % cash. Each case changes a single statement. */
  private static final class Message {
    private String isin = FUND;
    private String assetClass = "MULTI_ASSET";
    private String kind = "HOLDINGS";
    private String origin = "ISHARES";
    private LocalDate asOf = AS_OF;
    private LocalDateTime fetched = AS_OF.atStartOfDay();
    private Integer rows;
    private String version = "1";
    private Double gross = 1.0;
    private Double unidentified = 0.0;
    private List<SleeveWeight> weights = List.of(weight("EQUITIES", null, 0.6),
        weight("FIXED_INCOME", "TECHNOLOGY", 0.3), weight("HELD", "NON_EQUITY", 0.1));
    private List<Holding> holdings = List.of(new Holding(SHARE, null, null, 0.4, 0.4),
        new Holding(null, "XSWX", "ROG", 0.2, 0.2));
    private List<Bond> bonds = List.of(new Bond("C:037833", "FIXED_INCOME", 0.3, 0.3, 0.1, 0.2));

    private Composition build() {
      int count = (holdings == null ? 0 : holdings.size()) + (bonds == null ? 0 : bonds.size());
      return new Composition(isin, assetClass, kind, origin, asOf, fetched,
          rows == null ? Integer.valueOf(count) : rows, null, version, 1.0, gross, unidentified, weights, holdings,
          bonds);
    }
  }

  private static SleeveWeight weight(String sleeve, String sector, double weight) {
    return new SleeveWeight(sleeve, sector, weight, Math.abs(weight));
  }

  private static PeerCompositionValidator.Result check(Consumer<Message> change) {
    Message message = new Message();
    change.accept(message);
    Offer offer = new Offer(FUND, "MULTI_ASSET", "AGGREGATED".equals(message.kind) ? "AGGREGATED" : "HOLDINGS",
        "ISHARES", message.asOf == null ? null : AS_OF, AS_OF.atStartOfDay(), 3);
    return PeerCompositionValidator.check(message.build(), offer, 7, TODAY, LIMITS);
  }

  private static void rejected(Violation expected, Consumer<Message> change) {
    var result = check(change);
    assertEquals(expected, result.violation());
    assertNull(result.content());
  }

  private static PeerContent accepted(Consumer<Message> change) {
    var result = check(change);
    assertNull(result.violation());
    return result.content();
  }

  @Test
  @DisplayName("A consistent composition is accepted; its equities follow from the positions")
  void consistent() {
    PeerContent content = accepted(_ -> {
    });
    assertEquals(7, content.idGNet());
    assertEquals(SectorSource.ISHARES, content.origin());
    assertEquals(CompositionKind.HOLDINGS, content.kind());
    assertEquals(
        List.of(new PeerContent.SleeveWeight(SectorSleeve.FIXED_INCOME, EconomicSector.TECHNOLOGY, 0.3, 0.3),
            new PeerContent.SleeveWeight(SectorSleeve.HELD, EconomicSector.NON_EQUITY, 0.1, 0.1)),
        content.weights());
    assertEquals(List.of(new PeerContent.Position(SHARE, null, 0.4, 0.4),
        new PeerContent.Position(null, new Listing("XSWX", "ROG"), 0.2, 0.2)), content.positions());
    assertEquals(
        List.of(new PeerContent.Bond("C:037833", SectorSleeve.FIXED_INCOME, 0.3, 0.3, 0.1, 0.2)), content.bonds());
  }

  @Test
  @DisplayName("Another fund, asset class or kind than offered and a source a peer must not pass on are rejected")
  void identity() {
    rejected(IDENTITY, m -> m.isin = "IE00B5BMR087");
    rejected(IDENTITY, m -> m.assetClass = "EQUITIES");
    rejected(IDENTITY, m -> m.kind = "MANUAL");
    for (String origin : List.of("GTNET", "PROXY", "DERIVED", "FINDB")) {
      rejected(IDENTITY, m -> m.origin = origin);
    }
    assertNull(accepted(m -> m.origin = "SOURCE_OF_A_NEWER_VERSION").origin());
  }

  @Test
  @DisplayName("Lists, sleeves and the row without a sector must fit the kind")
  void form() {
    rejected(FORM, m -> m.holdings = null);
    rejected(FORM, m -> m.weights = List.of(weight("SLEEVE_OF_A_NEWER_VERSION", "ENERGY", 1.0)));
    rejected(FORM, m -> m.weights = List.of(weight("EQUITIES", "ENERGY", 0.6), weight("FIXED_INCOME", "ENERGY", 0.4)));
    rejected(FORM, m -> m.bonds = List.of(new Bond("C:037833", "EQUITIES", 0.3, 0.3, null, null)));
    rejected(FORM, m -> m.kind = "AGGREGATED");
  }

  @Test
  @DisplayName("The number of rows must be the received one and within the limit, a text must fit its column")
  void size() {
    rejected(SIZE, m -> m.rows = 2);
    rejected(SIZE, m -> m.holdings = List.of(new Holding("a", null, null, 0.1, 0.1),
        new Holding("b", null, null, 0.1, 0.1), new Holding("c", null, null, 0.1, 0.1),
        new Holding("d", null, null, 0.1, 0.1), new Holding("e", null, null, 0.2, 0.2)));
    rejected(SIZE, m -> m.version = "x".repeat(41));
  }

  @Test
  @DisplayName("Too old, in the future or older than offered; without a date the time of the download counts")
  void dates() {
    rejected(DATES, m -> m.asOf = TODAY.plusDays(2));
    rejected(DATES, m -> m.asOf = AS_OF.minusDays(1));
    accepted(m -> m.asOf = TODAY.plusDays(1));
    accepted(m -> m.asOf = null);
    rejected(DATES, m -> {
      m.asOf = null;
      m.fetched = TODAY.minusDays(121).atStartOfDay();
    });
    rejected(DATES, m -> {
      m.asOf = null;
      m.fetched = null;
    });
  }

  @Test
  @DisplayName("A missing or infinite number and a gross weight below the net weight are rejected")
  void numbers() {
    rejected(NUMBERS, m -> m.gross = null);
    rejected(NUMBERS, m -> m.unidentified = -0.1);
    rejected(NUMBERS, m -> m.holdings = List.of(new Holding(SHARE, null, null, Double.NaN, 0.4)));
    rejected(NUMBERS, m -> m.holdings = List.of(new Holding(SHARE, null, null, -0.6, 0.5)));
  }

  @Test
  @DisplayName("Two spellings of one ISIN are one position, unusable identifiers are never duplicates")
  void duplicates() {
    rejected(DUPLICATES, m -> m.holdings = List.of(new Holding(SHARE, null, null, 0.4, 0.4),
        new Holding(SHARE.toLowerCase(), null, null, 0.2, 0.2)));
    rejected(DUPLICATES, m -> m.weights = List.of(weight("EQUITIES", null, 0.6), weight("HELD", "NON_EQUITY", 0.2),
        weight("HELD", "NON_EQUITY", 0.2)));
    rejected(DUPLICATES, m -> m.bonds = List.of(new Bond("C:037833", "FIXED_INCOME", 0.1, 0.1, null, null),
        new Bond("C:037833", "FIXED_INCOME", 0.2, 0.2, null, null)));
    PeerContent content = accepted(m -> m.holdings = List.of(new Holding("CH0012005268", null, null, 0.4, 0.4),
        new Holding("unknown", null, null, 0.2, 0.2)));
    content.positions().forEach(row -> {
      assertNull(row.isin());
      assertNull(row.listing());
    });
  }

  @Test
  @DisplayName("The weights add up to the whole fund and to the stated gross weight")
  void total() {
    rejected(TOTAL, m -> m.gross = 1.1);
    rejected(TOTAL, m -> m.weights = List.of(weight("EQUITIES", null, 0.6), weight("FIXED_INCOME", "ENERGY", 0.3)));
  }

  @Test
  @DisplayName("Equities 0.60 net and gross cannot consist of +0.80 and -0.20, whose gross weight is 1.00")
  void equities() {
    rejected(EQUITIES, m -> m.holdings = List.of(new Holding(SHARE, null, null, 0.8, 0.8),
        new Holding(null, "XSWX", "ROG", -0.2, 0.2)));
    rejected(EQUITIES, m -> m.holdings = List.of(new Holding(SHARE, null, null, 0.4, 0.4)));
    // The rest of 0.20 needs a gross weight of at least 0.20
    accepted(m -> {
      m.holdings = List.of(new Holding(SHARE, null, null, 0.4, 0.4));
      m.unidentified = 0.2;
    });
    rejected(EQUITIES, m -> {
      m.holdings = List.of();
      m.bonds = List.of();
      m.weights = List.of(weight("HELD", "NON_EQUITY", 1.0));
      m.unidentified = 0.1;
    });
  }

  @Test
  @DisplayName("A debt sleeve of +0.30 cannot consist of a single issuer of -0.30; an unusable key only loses its row")
  void bonds() {
    rejected(BONDS, m -> m.bonds = List.of(new Bond("C:037833", "FIXED_INCOME", -0.3, 0.3, null, null)));
    rejected(BONDS, m -> m.bonds = List.of(new Bond("C:037833", "FIXED_INCOME", 0.4, 0.4, null, null)));
    rejected(BONDS, m -> m.bonds = List.of(new Bond("C:037833", "CONVERTIBLE_BOND", 0.3, 0.3, null, null)));
    PeerContent content = accepted(
        m -> m.bonds = List.of(new Bond("N:", "FIXED_INCOME", 0.1, 0.1, null, null),
            new Bond("C:03783", "FIXED_INCOME", 0.1, 0.1, null, null),
            new Bond("N:" + "A".repeat(78), "FIXED_INCOME", 0.1, 0.1, null, null)));
    assertEquals(1, content.bonds().size());
    assertEquals(0.3, content.weights().getFirst().weight());
  }

  @Test
  @DisplayName("Local, foreign and unknown currency fit into the gross weight, also with offsetting positions")
  void currencyParts() {
    accepted(m -> {
      m.weights = List.of(weight("EQUITIES", null, 0.6), new SleeveWeight("FIXED_INCOME", "TECHNOLOGY", 0.1, 0.3),
          weight("HELD", "NON_EQUITY", 0.3));
      m.gross = 1.2;
      m.bonds = List.of(new Bond("C:037833", "FIXED_INCOME", 0.1, 0.3, 0.2, 0.1));
    });
    rejected(CURRENCY_PARTS, m -> m.bonds = List.of(new Bond("C:037833", "FIXED_INCOME", 0.3, 0.3, 0.1, null)));
    rejected(CURRENCY_PARTS, m -> m.bonds = List.of(new Bond("C:037833", "FIXED_INCOME", 0.3, 0.3, 0.4, 0.3)));
  }

  @Test
  @DisplayName("An aggregate keeps its sectors, an unknown sector becomes unclassified")
  void aggregated() {
    PeerContent content = accepted(m -> {
      m.kind = "AGGREGATED";
      m.holdings = List.of();
      m.bonds = List.of();
      m.weights = List.of(weight("EQUITIES", "ENERGY", 0.7), weight("EQUITIES", "SECTOR_OF_A_NEWER_VERSION", 0.3));
    });
    assertEquals(
        List.of(new PeerContent.SleeveWeight(SectorSleeve.EQUITIES, EconomicSector.ENERGY, 0.7, 0.7),
            new PeerContent.SleeveWeight(SectorSleeve.EQUITIES, EconomicSector.UNCLASSIFIED, 0.3, 0.3)),
        content.weights());
    rejected(EQUITIES, m -> {
      m.kind = "AGGREGATED";
      m.holdings = List.of();
      m.bonds = List.of();
      m.weights = List.of(weight("EQUITIES", "ENERGY", 1.0));
      m.unidentified = 0.1;
    });
  }
}
