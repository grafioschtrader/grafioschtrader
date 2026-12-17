package grafioschtrader.ppimport;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

import grafiosch.dto.ValueKeyHtmlSelectOptions;
import grafiosch.exceptions.DataViolationException;
import grafioschtrader.dto.PpAnalysisResult;
import grafioschtrader.dto.PpAnalysisResult.*;
import grafioschtrader.dto.PpImportMapping;
import grafioschtrader.dto.PpImportMapping.*;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.ppimport.PpClientData.*;
import grafioschtrader.ppimport.PpClientData.PpBooking.Kind;
import grafioschtrader.ppimport.PpImportPlanner.Market;
import grafioschtrader.types.CostBasisMethod;
import grafioschtrader.types.PpBondDenomination;
import grafioschtrader.types.PpFindingCode;
import grafioschtrader.types.PpSplitBasis;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.TransactionType;

/** End-to-end wire conversion and planning against PP 0.91.0 exports, without a live market data feed. */
@DisplayName("PP reference portfolio")
class PpReferencePortfolioTest {
  private static final String ROOT = "/testdata/portfolioperformance/";
  private static final String SAMPLE = "pp/kommer.binary";
  private static final String OWN = "reference/reference";

  record Expected(Map<String, Double> balances, Map<String, Double> units) {
  }

  @Test
  @DisplayName("Index is only eligible for watchlists")
  void indexIsOnlyEligibleForWatchlists() {
    var asset = new Assetclass();
    asset.setSpecialInvestmentInstrument(SpecialInvestmentInstruments.NON_INVESTABLE_INDICES);
    var index = new Security();
    index.setCurrency("EUR");
    index.setAssetClass(asset);
    assertThrows(DataViolationException.class, () -> PpAnalysisService.requireEligible(index, "EUR", false));
    assertSame(index, PpAnalysisService.requireEligible(index, "EUR", true));
    assertThrows(DataViolationException.class, () -> PpAnalysisService.requireEligible(null, "EUR", true));
  }

  private PpClientData read(String path, String password) throws IOException {
    try (var stream = getClass().getResourceAsStream(ROOT + path + ".portfolio")) {
      assertNotNull(stream, path);
      var document = new PpFileReader().read(stream.readAllBytes(), password);
      assertEquals(70, document.client().getVersion());
      return PpModelConverter.convert(document.client());
    }
  }

  @Test
  @DisplayName("Sample has nine paired purchases and one adjusted split")
  void sampleHasNinePairedPurchasesAndOneAdjustedSplit() throws Exception {
    var data = read(SAMPLE, null);
    assertEquals(data, read(SAMPLE + "+pwd", "123456"));
    assertEquals(
        Map.of(Kind.PURCHASE, 9L, Kind.DIVIDEND, 81L, Kind.DEPOSIT, 5L, Kind.INBOUND_DELIVERY, 4L,
            Kind.OUTBOUND_DELIVERY, 3L),
        data.bookings().stream().collect(Collectors.groupingBy(PpBooking::kind, Collectors.counting())));
    assertEquals(Set.of("^GDAXI", "^DJI", "^IXIC"),
        data.instruments().stream().filter(s -> s.currency().isEmpty() && s.ticker().startsWith("^"))
            .map(Instrument::ticker).collect(Collectors.toSet()));
    assertTrue(data.instruments().stream().anyMatch(s -> s.name().equals("Bitcoin") && s.isin().isEmpty()));
    assertEquals(1, data.instruments().stream().flatMap(s -> s.events().stream())
        .filter(e -> e.kind() == PpClientData.Event.Kind.STOCK_SPLIT).count());
    checkExpected(data, plan(data), "pp/expected-kommer.json");
  }

  @Test
  @DisplayName("Desktop containers preserve costs dates and cross entries")
  void desktopContainersPreserveCostsDatesAndCrossEntries() throws Exception {
    var data = read(OWN, null);
    assertEquals(data, read(OWN + "-zip", null));
    assertEquals(data, read(OWN + "-aes256", "pp-fixture"));
    assertEquals(19, data.bookings().size());
    assertEquals(1, data.watches().size());
    assertTrue(data.accounts().stream().anyMatch(Account::retired));
    var plan = plan(data);
    var cash = plan.operations.stream().filter(o -> o.source().kind() == Kind.CASH_TRANSFER).findFirst().orElseThrow();
    assertEquals(LocalDateTime.of(2024, 1, 9, 10, 15), cash.source().time());
    assertEquals(-90, cash.legs().getFirst().amount());
    assertEquals(100, cash.legs().getLast().amount());
    assertEquals(1.11111111, cash.legs().getLast().rate());
    var dividend = plan.operations.stream().filter(o -> o.source().kind() == Kind.DIVIDEND).findFirst().orElseThrow();
    assertEquals(LocalDate.of(2024, 1, 10), dividend.source().exDate());
    assertEquals(0, dividend.source().shares());
    assertEquals(9, dividend.legs().getFirst().units());
    var foreign = plan.operations.stream().filter(o -> o.source().kind() == Kind.PURCHASE && o.source().gross() != null)
        .findFirst().orElseThrow();
    assertEquals(2 / 0.9, foreign.legs().getFirst().fee(), 1e-9);
    assertEquals(1 / 0.9, foreign.legs().getFirst().tax(), 1e-9);
    checkExpected(data, plan, "reference/expected.json");
  }

  @Test
  @DisplayName("Invalid files fail the date checks")
  void invalidFilesFailTheDateChecks() throws IOException {
    for (String suffix : List.of("early", "holiday")) {
      var data = read("reference/invalid-" + suffix, null);
      var errors = new ArrayList<String>();
      var days = data.bookings().stream().map(PpBooking::date).filter(d -> d.getDayOfYear() != 1)
          .collect(Collectors.toSet());
      new PpLedger(data, "EUR", null, days, _ -> 2, (error, _, code) -> {
        if (error) {
          errors.add(code.key());
        }
      });
      assertEquals(List.of(suffix.equals("early") ? "early" : "trading"), errors);
    }
  }

  @Test
  @DisplayName("Fifo transfer after same day acquisition")
  void fifoTransferAfterSameDayAcquisition() throws Exception {
    var data = read("pp/Issue4446FIFOTransferWithSameDayPurchase.binary", null);
    var plan = plan(data);
    var transfer = plan.operations.stream().filter(o -> o.source().kind() == Kind.SECURITY_TRANSFER).findFirst()
        .orElseThrow();
    assertEquals(LocalDateTime.of(2025, 3, 31, 10, 49, 33), transfer.source().time());
    assertEquals(4992.54, transfer.legs().getFirst().amount());
    assertEquals(18, transfer.legs().getLast().units());
    assertEquals(Set.of(transfer.source().id()), plan.deferredTransfers);
    assertTrue(plan.balances.values().stream().allMatch(v -> v == 0));
    var withoutPurchase = data.bookings().stream().filter(b -> b.kind() != Kind.PURCHASE
        || !b.depot().equals(transfer.source().depot()) || !b.date().equals(transfer.source().date())).toList();
    var uncovered = new PpClientData(data.version(), data.baseCurrency(), data.accounts(), data.depots(),
        data.instruments(), withoutPurchase, data.watches(), data.ignored(), data.conversions());
    assertThrows(DataViolationException.class, () -> plan(uncovered));
  }

  @Test
  @DisplayName("Transfer at acquisition cost with shared settlement account")
  void transferAtAcquisitionCostWithSharedSettlementAccount() throws Exception {
    var plan = plan(read("pp/Issue672CapitalGainsIfSecurityIsTransferred.binary", null));
    var legs = plan.operations.getLast().legs();
    assertEquals(4, legs.size());
    assertEquals(88.31, legs.getFirst().quotation(), 1e-9);
    assertEquals(legs.getFirst().quotation(), legs.getLast().quotation());
    assertEquals(116.90, plan.balances.values().iterator().next());
  }

  @Test
  @DisplayName("Currency gains round trip")
  void currencyGainsRoundTrip() throws Exception {
    var data = read("pp/IssueCurrencyGainsRoundingError.binary", null);
    var errors = new ArrayList<String>();
    var ledger = new PpLedger(data, "EUR", null, Set.of(), _ -> 2, (error, _, key) -> {
      if (error && key != PpFindingCode.TRADING) {
        errors.add(key.key());
      }
    });
    assertTrue(errors.isEmpty(), errors.toString());
    for (var a : data.accounts()) {
      assertEquals(a.currency().equals("EUR") ? 16170.08 : 0, ledger.balances.get(a.id()));
    }
    // Caterpillar paid after the sale, without an ex-date and into a non-reference account.
    // Isolate the four currency transfers so dividend resolution cannot mask a rounding regression.
    var transfers = data.bookings().stream().filter(b -> b.kind() == Kind.CASH_TRANSFER).toList();
    var plan = plan(new PpClientData(data.version(), data.baseCurrency(), data.accounts(), data.depots(),
        data.instruments(), transfers, data.watches(), data.ignored(), data.conversions()));
    assertEquals(List.of(4229.94, 5239.86, 3709.05, 5307.38),
        plan.operations.stream().map(o -> o.legs().getLast().amount()).toList());
  }

  private void checkExpected(PpClientData data, PpImportPlanner plan, String path) throws Exception {
    Expected expected;
    try (var input = getClass().getResourceAsStream(ROOT + path)) {
      expected = new ObjectMapper().readValue(input, Expected.class);
    }
    var balances = new HashMap<String, Double>();
    data.accounts().forEach(a -> balances.put(a.name(), plan.balances.getOrDefault(a.id(), 0d)));
    assertEquals(expected.balances(), balances);
    var units = new HashMap<String, Double>();
    for (var operation : plan.operations) {
      for (var leg : operation.legs()) {
        if (leg.type() != TransactionType.ACCUMULATE && leg.type() != TransactionType.REDUCE) {
          continue;
        }
        var depot = data.depots().stream().filter(d -> d.id().equals(leg.depot())).findFirst().orElseThrow();
        var stock = data.instruments().stream().filter(s -> s.id().equals(operation.source().instrument())).findFirst()
            .orElseThrow();
        String key = depot.name() + "/" + (stock.isin().isEmpty() ? stock.name() : stock.isin());
        units.merge(key, leg.type() == TransactionType.ACCUMULATE ? leg.units() : -leg.units(), Double::sum);
      }
    }
    assertEquals(expected.units().keySet(), units.keySet());
    expected.units().forEach((key, value) -> assertEquals(value, units.get(key), 1e-9, key));
  }

  private PpImportPlanner plan(PpClientData data) {
    var ledger = new PpLedger(data, "EUR", null, Set.of(), _ -> 2, (_, _, _) -> {
    });
    var proposals = new PpStructure(data, List.of(), ledger, (_, _, _) -> {
    }).proposals("EUR");
    var groups = proposals.stream().map(p -> new Group(p.accounts().stream().map(AccountRow::uuid).sorted().toList(),
        p.name(), "EUR", CostBasisMethod.FIFO, null)).toList();
    var depots = data.depots().stream().map(d -> new DepotChoice(d.id(), 1, d.reference(), List.of())).toList();
    var matches = new ArrayList<InstrumentMatch>();
    var selections = new ArrayList<Selection>();
    var history = new HashMap<String, List<Securitysplit>>();
    for (var s : data.instruments()) {
      var bookings = ledger.byInstrument.get(s.id());
      if (bookings == null) {
        continue;
      }
      boolean bond = s.name().equals("Bond");
      var finding = new SplitFinding(0, 0, 0, null);
      if (!s.events().isEmpty()) {
        var split = new Securitysplit();
        split.setSplitDate(s.events().getFirst().date());
        split.setFromFactor(1);
        boolean amazon = s.isin().equals("US0231351067");
        split.setToFactor(amazon ? 20 : 2);
        history.put(s.id(), List.of(split));
        var closes = new TreeMap<LocalDate, Double>();
        closes.put(bookings.getFirst().date(), amazon ? 133.8 : 50d);
        finding = PpSplitDetector.detect(bookings, s.currency(), List.of(split), closes);
        assertEquals(s.name().equals("Original") ? PpSplitBasis.ORIGINAL : PpSplitBasis.ADJUSTED, finding.proposal());
      }
      matches.add(new InstrumentMatch(s.id(), s.name(), s.currency(), "", "", "", "", List.of(), finding, bond,
          List.of(), false, null, false));
      selections
          .add(new Selection(s.id(), matches.size(), finding.proposal(), bond ? PpBondDenomination.NOMINAL : null));
    }
    var options = new Options(List.of(new ValueKeyHtmlSelectOptions("1", "Plan")), List.of(), List.of(), List.of(),
        null);
    var analysis = new PpAnalysisResult("Protobuf", 70, "EUR", ledger.counts(), proposals, matches, List.of(),
        List.of(), List.of(), List.of(), options, null);
    var layout = new PpLayout(data, analysis, new PpImportMapping(groups, depots, selections),
        Set.of("EUR", "GBP", "USD"));
    return PpImportPlanner.plan(data, layout, new Market(CostBasisMethod.FIFO, Map.of(), history, Map.of()));
  }
}
