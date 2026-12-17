package grafioschtrader.ppimport;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.google.protobuf.ByteString;

import grafioschtrader.ppimport.PpClientData.PpBooking.Kind;
import grafioschtrader.ppimport.PpWire.*;

@DisplayName("PP units, linked trades and account proposals")
class PpModelConverterTest {
  @Test
  @DisplayName("Dividend agrees with client69Xml")
  void dividendAgreesWithClient69Xml() throws IOException {
    var doc = new PpFileReader().read(PpFileReaderTest.fixture(69, "binary.portfolio"), null);
    var data = PpModelConverter.convert(doc.client());
    var dividend = data.bookings().getFirst();
    assertEquals("EUR", data.baseCurrency());
    assertEquals("DE000CBK1001", data.instruments().getFirst().isin());
    assertEquals(Kind.DIVIDEND, dividend.kind());
    assertEquals(LocalDateTime.of(2019, 5, 27, 0, 0), dividend.time());
    assertEquals(LocalDate.of(2019, 5, 23), dividend.exDate());
    assertEquals(70, dividend.shares());
    assertEquals(10.07, dividend.amount());
    assertEquals(14, dividend.grossValue("EUR"), 1e-8);
  }

  @Test
  @DisplayName("Linked purchase uses one set of costs and connects both cash accounts")
  void linkedPurchaseUsesOneSetOfCostsAndConnectsBothCashAccounts() {
    var fee = Cost.newBuilder().setKind(Cost.Kind.FEE).setCurrency("GBX").setAmount(200);
    var trade = Entry.newBuilder().setId("trade").setLink("payment").setDepot("d").setInstrument("s")
        .setShares(150000000).setCurrency("GBp").setAmount(15200).addCosts(fee);
    var client = PClient.newBuilder().setBase("GBP")
        .addInstruments(
            Instrument.newBuilder().setId("s").setCurrency("GBX").addPrices(Quote.newBuilder().setClose(12000000000L)))
        .addCash(Cash.newBuilder().setId("a").setName("Cash").setCurrency("GBX"))
        .addCash(Cash.newBuilder().setId("b").setName("Cash").setCurrency("GBP"))
        .addCash(Cash.newBuilder().setId("c").setName("Separate").setCurrency("ZAc"))
        .addDepots(Depot.newBuilder().setId("d").setName("Depot").setReference("a"))
        .addEntries(Entry.newBuilder().setId("payment").setLink("trade").setAccount("b").addCosts(fee))
        .addEntries(trade).build();
    var data = PpModelConverter.convert(client);
    assertEquals(1, data.bookings().size());
    assertEquals(1.2, data.instruments().getFirst().prices().getFirst().close());
    assertEquals(1.5, data.bookings().getFirst().grossValue("GBP"));
    assertEquals(1.5, data.bookings().getFirst().shares());
    assertEquals("ZAR", data.accounts().getLast().currency());
    var issues = new ArrayList<String>();
    PpLedger.Diagnostic diagnostic = (_, _, key) -> issues.add(key.key());
    var ledger = new PpLedger(data, "GBP", LocalDate.of(2020, 1, 1), Set.of(), _ -> 2, diagnostic);
    var proposals = new PpStructure(data, List.of("Depot"), ledger, diagnostic).proposals("GBP");
    assertEquals(2, proposals.size());
    assertEquals("Depot 2", proposals.getFirst().name());
    assertEquals("Cash 2", proposals.getFirst().accounts().getLast().name());
    assertEquals(-1.52, ledger.balances.get("b"));
    assertTrue(issues.containsAll(List.of("closed", "trading", "early", "multiple", "negative")));
  }

  @Test
  @DisplayName("Dividend does not join an unrelated depot or borrow its holding")
  void dividendDoesNotJoinAnUnrelatedDepotOrBorrowItsHolding() {
    var client = PClient.newBuilder().setBase("EUR").addCash(Cash.newBuilder().setId("a").setCurrency("EUR"))
        .addDepots(Depot.newBuilder().setId("d")).addInstruments(Instrument.newBuilder().setId("s").setCurrency("EUR"))
        .addEntries(Entry.newBuilder().setId("i").setKind(Entry.Kind.INBOUND_DELIVERY).setDepot("d").setInstrument("s")
            .setShares(100000000).setAmount(2500).setCurrency("EUR"))
        .addEntries(Entry.newBuilder().setId("v").setKind(Entry.Kind.DIVIDEND).setAccount("a").setInstrument("s")
            .setAmount(100).setCurrency("EUR"))
        .build();
    var data = PpModelConverter.convert(client);
    var ledger = new PpLedger(data, "EUR", null, Set.of(), _ -> 2, (_, _, _) -> {
    });
    var errors = new ArrayList<String>();
    var structure = new PpStructure(data, List.of(), ledger, (_, _, key) -> errors.add(key.key()));
    assertEquals(2, structure.proposals("EUR").size());
    assertEquals(List.of("dividend.no.securityaccount", "dividend.no.holding"), errors);
  }

  @Test
  @DisplayName("Transfer uses forex and same time deposit precedes withdrawal")
  void transferUsesForexAndSameTimeDepositPrecedesWithdrawal() {
    var gross = Cost.newBuilder().setCurrency("EUR").setAmount(10000).setFx("USD").setForeign(12500)
        .setRate(Decimal.newBuilder().setScale(1).setUnscaled(ByteString.copyFrom(new byte[] { 8 })));
    var client = PClient.newBuilder().setBase("EUR").addCash(Cash.newBuilder().setId("a").setCurrency("EUR"))
        .addCash(Cash.newBuilder().setId("b").setCurrency("USD"))
        .addEntries(Entry.newBuilder().setId("t").setKind(Entry.Kind.CASH_TRANSFER).setAccount("a").setOtherAccount("b")
            .setAmount(10000).setCurrency("EUR").addCosts(gross))
        .addEntries(Entry.newBuilder().setId("d").setKind(Entry.Kind.DEPOSIT).setAccount("a").setAmount(10000))
        .addEntries(Entry.newBuilder().setId("f").setKind(Entry.Kind.FEE_REFUND).setAccount("b").setAmount(155))
        .build();
    var data = PpModelConverter.convert(client);
    assertEquals(0.8, data.bookings().getFirst().gross().rate());
    var ledger = new PpLedger(data, "CHF", null, Set.of(), _ -> 2, (_, _, key) -> assertEquals("early", key.key()));
    assertEquals(0, ledger.balances.get("a"));
    assertEquals(126.55, ledger.balances.get("b"));
    assertTrue(ledger.negative.isEmpty());
    assertEquals(4, ledger.rows);
    assertEquals(Set.of("EUR/USD", "USD/EUR", "USD/CHF", "EUR/CHF"), ledger.pairs);
  }
}
