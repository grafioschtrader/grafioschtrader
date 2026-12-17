package grafioschtrader.ppimport;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import grafioschtrader.GlobalConstants;
import grafioschtrader.ppimport.PpClientData.Account;
import grafioschtrader.ppimport.PpClientData.Notice;
import grafioschtrader.ppimport.PpClientData.PpBooking;
import grafioschtrader.ppimport.PpClientData.PpBooking.Kind;
import grafioschtrader.ppimport.PpClientData.Rejection;
import grafioschtrader.ppimport.PpClientData.Unit;
import grafioschtrader.types.PpFindingCode;

@DisplayName("Convert Parqet activities into the import model")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ParqetConverterTest {
  private PpClientData data;
  private Map<String, PpBooking> bookings;

  @BeforeAll
  void read() throws IOException {
    data = ParqetReaderTest.read(ParqetReaderTest.fixture("parqet-basic.csv"), null).data();
    bookings = data.bookings().stream().collect(Collectors.toMap(PpBooking::id, Function.identity()));
  }

  private PpBooking row(int number, String holding) {
    return bookings.get("row:" + number + ":" + holding);
  }

  @Test
  @DisplayName("Cash holdings, prettified brokers and synthetic settlement accounts form one group")
  void structure() {
    assertTrue(data.fundCash());
    assertEquals("PQ", data.notePrefix());
    assertEquals("EUR", data.baseCurrency());
    var accounts = data.accounts().stream().collect(Collectors.toMap(Account::id, Account::name));
    assertEquals(Map.of("cash:hld_cash1", "TR Cash", "cash:hld_cash2", "Girokonto", "settle:DKB:EUR", "DKB EUR",
        "settle::EUR", "Parqet EUR", "settle:DKB:USD", "DKB USD"), accounts);
    assertEquals(List.of("Trade Republic", "DKB", "Parqet"),
        data.depots().stream().map(PpClientData.Depot::name).toList());
    assertTrue(data.depots().stream().allMatch(d -> d.reference().isEmpty() && "Parqet".equals(d.group())));
    assertTrue(data.accounts().stream().allMatch(a -> "Parqet".equals(a.group())));
  }

  @Test
  @DisplayName("The group joins all accounts and depots into one proposal named after it")
  void oneProposal() {
    var ledger = new PpLedger(data, "EUR", null, java.util.Set.of(), _ -> 2, (_, _, _) -> {
    });
    var proposals = new PpStructure(data, List.of("Parqet"), ledger, (_, _, _) -> {
    }).proposals("EUR");
    assertEquals(1, proposals.size());
    assertEquals("Parqet 2", proposals.getFirst().name());
    assertEquals(data.accounts().size() + data.depots().size(), proposals.getFirst().accounts().size());
  }

  @Test
  @DisplayName("The settlement account follows broker and currency")
  void settlement() {
    assertEquals("cash:hld_cash1", row(3, "hld_aapl").account());
    assertEquals("settle:DKB:EUR", row(6, "hld_msft").account());
    assertEquals("settle::EUR", row(8, "hld_msft").account());
    assertEquals("settle:DKB:USD", row(19, "hld_msft").account());
    assertEquals("broker:", row(8, "hld_msft").depot());
  }

  @Test
  @DisplayName("A synthetic name is cut so that the currency still fits")
  void nameCut() {
    String broker = "b".repeat(GlobalConstants.FIELD_SIZE_MAX_Securitycashaccount_Name + 5);
    String csv = "date;type;holding;assettype;identifier;broker;currency;price;shares;amount\n"
        + "2024-01-03;Buy;h;Security;US0378331005;" + broker + ";EUR;1;1;1\n";
    var account = ParqetReaderTest.read(csv.getBytes(), null).data().accounts().getFirst();
    assertEquals(GlobalConstants.FIELD_SIZE_MAX_Securitycashaccount_Name, account.name().length());
    assertTrue(account.name().endsWith("b EUR"));
  }

  @Test
  @DisplayName("Instruments keep the trading currency, or leave it open without originalcurrency")
  void instruments() {
    var byId = data.instruments().stream().collect(Collectors.toMap(PpClientData.Instrument::id, Function.identity()));
    var apple = byId.get("holding:hld_aapl");
    assertEquals("USD", apple.currency());
    assertFalse(apple.currencyOpen());
    assertEquals("US0378331005", apple.isin());
    assertEquals("XETRA", apple.exchange());
    var msft = byId.get("holding:hld_msft");
    assertEquals("EUR", msft.currency());
    assertTrue(msft.currencyOpen());
    var btc = byId.get("holding:hld_btc");
    assertTrue(btc.noProposal());
    assertEquals("BTC", btc.ticker());
    assertEquals("", btc.isin());
  }

  @Test
  @DisplayName("Trades carry their total cash amount, costs and the gross value from fxrate")
  void trades() {
    var buy = row(3, "hld_aapl");
    assertEquals(Kind.PURCHASE, buy.kind());
    assertEquals(1621, buy.amount());
    assertEquals(10, buy.shares());
    assertEquals(1800, buy.gross().fxAmount(), 1e-9);
    assertEquals("USD", buy.gross().fx());
    assertEquals(1800, buy.grossValue("USD"), 1e-9);
    var dividend = row(4, "hld_aapl");
    assertEquals(Kind.DIVIDEND, dividend.kind());
    assertEquals(15, dividend.amount());
    assertEquals(5, dividend.units().stream().filter(u -> u.kind() == Unit.Kind.TAX).mapToDouble(Unit::amount).sum());
    assertEquals(1201, row(6, "hld_msft").amount());
    assertEquals(1200, row(17, "hld_msft").amount());
    assertEquals("Line one\nline two; with \"quote\"", row(17, "hld_msft").note());
  }

  @Test
  @DisplayName("A negative tax becomes a separate tax refund and a warning")
  void taxCredit() {
    var sale = row(7, "hld_msft");
    assertEquals(Kind.SALE, sale.kind());
    assertEquals(649, sale.amount());
    var refund = bookings.get(sale.id() + ":tax");
    assertEquals(Kind.TAX_REFUND, refund.kind());
    assertEquals(10, refund.amount());
    assertEquals(sale.account(), refund.account());
    assertTrue(data.notices().contains(new PpClientData.Notice(PpFindingCode.PQ_TAX_CREDIT, sale.id())));
  }

  @Test
  @DisplayName("Deliveries carry the gross value; one without value keeps zero for the completion")
  void deliveries() {
    var in = row(8, "hld_msft");
    assertEquals(Kind.INBOUND_DELIVERY, in.kind());
    assertEquals(0, in.amount());
    assertTrue(PpCurrencyCompletion.valueless(in));
    var out = row(19, "hld_msft");
    assertEquals(Kind.OUTBOUND_DELIVERY, out.kind());
    assertEquals(700, out.amount());
    assertEquals("USD", out.currency());
  }

  @Test
  @DisplayName("Cash rows: deposits, interest by sign, costs counted once, fee refunds")
  void cash() {
    assertEquals(Kind.DEPOSIT, row(2, "hld_cash1").kind());
    assertEquals(Kind.DEPOSIT, row(5, "hld_cash2").kind());
    assertEquals(Kind.REMOVAL, row(13, "hld_cash2").kind());
    var interest = row(9, "hld_cash1");
    assertEquals(Kind.INTEREST, interest.kind());
    assertEquals(4, interest.amount());
    var charge = row(10, "hld_cash1");
    assertEquals(Kind.INTEREST_CHARGE, charge.kind());
    assertEquals(2, charge.amount());
    var cost = row(11, "hld_cash1");
    assertEquals(Kind.FEE, cost.kind());
    assertEquals(3, cost.amount());
    var refund = row(12, "hld_cash1");
    assertEquals(Kind.FEE_REFUND, refund.kind());
    assertEquals(4, refund.amount());
  }

  @Test
  @DisplayName("A price in percent of the nominal value gives one bond hint and no price deviation")
  void bondInPercent() {
    String csv = """
        date;type;holding;holdingname;identifier;broker;currency;price;shares;amount;tax;fee
        2025-01-06;Buy;hld_bond;Bond 2030;CH0012345678;DKB;CHF;98,5;1000;985;0;0
        2025-01-07;Buy;hld_bond;Bond 2030;CH0012345678;DKB;CHF;99;1000;990;0;0
        """;
    var notices = ParqetReaderTest.read(csv.getBytes(StandardCharsets.UTF_8), null).data().notices();
    assertEquals(List.of(PpFindingCode.PQ_BOND_PERCENT),
        notices.stream().map(Notice::code).filter(c -> c.name().startsWith("PQ_")).toList());
  }

  @Test
  @DisplayName("Rejections, counts and warnings")
  void findings() {
    assertTrue(data.rejections().contains(new Rejection(PpFindingCode.PQ_INTEREST, "row:18:hld_msft")));
    assertTrue(data.rejections().contains(new Rejection(PpFindingCode.CURRENCY, "row:20:hld_msft")));
    assertNull(row(18, "hld_msft"));
    assertEquals(Map.of("unknowntypes", 1, "future", 1), data.ignored());
    var prices = data.notices().stream().filter(n -> n.code() == PpFindingCode.PQ_PRICE).toList();
    assertEquals(1, prices.size());
    assertTrue(prices.getFirst().subject().endsWith("row:21:hld_msft"));
    assertEquals("Buy", data.sourceType(row(3, "hld_aapl")));
  }
}
