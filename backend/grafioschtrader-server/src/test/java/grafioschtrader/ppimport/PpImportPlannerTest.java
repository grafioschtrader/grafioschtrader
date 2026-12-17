package grafioschtrader.ppimport;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafiosch.dto.ValueKeyHtmlSelectOptions;
import grafioschtrader.dto.PpAnalysisResult;
import grafioschtrader.dto.PpAnalysisResult.*;
import grafioschtrader.dto.PpImportMapping;
import grafioschtrader.dto.PpImportMapping.*;
import grafioschtrader.entities.*;
import grafioschtrader.instrument.CostBasisMethods;
import grafioschtrader.instrument.SecurityCalcService;
import grafioschtrader.ppimport.PpClientData.*;
import grafioschtrader.ppimport.PpClientData.PpBooking.Kind;
import grafioschtrader.ppimport.PpImportPlanner.Market;
import grafioschtrader.reports.RealizedGainCalculator;
import grafioschtrader.reportviews.DateTransactionCurrencypairMap;
import grafioschtrader.types.*;

@DisplayName("PP replay in GT units and cash currencies")
class PpImportPlannerTest {
  private final LocalDate day = LocalDate.of(2024, 1, 9);

  @Test
  @DisplayName("Invalid dates are reported before persistence")
  void invalidDatesAreReportedBeforePersistence() {
    var bookings = List.of(booking(Kind.PURCHASE, -8, 100, 1),
        booking(Kind.DEPOSIT, (int) (LocalDate.of(2000, 1, 2).toEpochDay() - day.toEpochDay()), 100, 0));
    var data = new PpClientData(69, "CHF", List.of(new Account("a", "A", "CHF", "", false)),
        List.of(new Depot("d", "D", "a", "", false)),
        List.of(new Instrument("s", "Test", "CHF", "", "", "", "", "", false, List.of(), List.of())), bookings,
        List.of(), Map.of(), Map.of());
    var errors = new java.util.ArrayList<String>();
    new PpLedger(data, "CHF", null, Set.of(day), _ -> 2, (error, _, code) -> {
      if (error) {
        errors.add(code.key());
      }
    });
    assertEquals(List.of("early", "trading"), errors);
  }

  @Test
  @DisplayName("Same currency taxes and fees stay in the security currency")
  void sameCurrencyTaxesAndFeesStayInTheSecurityCurrency() {
    var fee = new Unit(PpClientData.Unit.Kind.FEE, 2, "CHF", 0, "", 0);
    var tax = new Unit(PpClientData.Unit.Kind.TAX, 1, "CHF", 0, "", 0);
    var plan = plan("CHF",
        List.of(booking(Kind.PURCHASE, 0, 103, 10, fee, tax), booking(Kind.SALE, 1, 57, 5, fee, tax)));
    assertEquals(10, plan.operations.getFirst().legs().getFirst().quotation());
    assertEquals(12, plan.operations.getLast().legs().getFirst().quotation());
    assertEquals(-46, plan.balances.get("a"));
  }

  @Test
  @DisplayName("Foreign purchase sale and ex date dividend")
  void foreignPurchaseSaleAndExDateDividend() {
    var gross = new Unit(PpClientData.Unit.Kind.GROSS_VALUE, 80, "CHF", 100, "USD", 0.8);
    var fee = new Unit(PpClientData.Unit.Kind.FEE, 2, "CHF", 3, "EUR", 0);
    var tax = new Unit(PpClientData.Unit.Kind.TAX, 1, "CHF", 0, "", 0);
    var dividend = new Unit(PpClientData.Unit.Kind.GROSS_VALUE, 8, "CHF", 10, "USD", 0.8);
    var plan = plan("USD", List.of(booking(Kind.PURCHASE, 0, 83, 10, gross, fee, tax),
        booking(Kind.SALE, 1, 77, 5, gross, fee, tax), booking(Kind.DIVIDEND, 2, 7, 0, dividend, tax)));
    var buy = plan.operations.getFirst().legs().getFirst();
    assertEquals(10, buy.quotation());
    assertEquals(2.5, buy.fee());
    assertEquals(1.25, buy.tax());
    assertEquals(20, plan.operations.get(1).legs().getFirst().quotation());
    var payment = plan.operations.getLast().legs().getFirst();
    assertEquals("d", payment.depot());
    assertEquals(10, payment.units());
    assertEquals(1, payment.quotation());
    assertEquals(1, plan.balances.get("a"));
    assertTrue(plan.overdraft.contains("a"));
  }

  @Test
  @DisplayName("Same day transfer at fifo cost realizes no gain")
  void sameDayTransferAtFifoCostRealizesNoGain() {
    var fee = new Unit(PpClientData.Unit.Kind.FEE, 2, "CHF", 0, "", 0);
    var plan = plan("CHF", List.of(booking(Kind.PURCHASE, 0, 102, 10, fee), booking(Kind.PURCHASE, 1, 200, 10),
        booking(Kind.SECURITY_TRANSFER, 1, 999, 15)));
    var legs = plan.operations.getLast().legs();
    assertEquals(4, legs.size());
    assertEquals(202, legs.getFirst().amount());
    assertEquals(202d / 15, legs.getLast().quotation());
    assertEquals(-302, plan.balances.get("a"));
    assertEquals(0, plan.balances.get("b"));

    var asset = new Assetclass();
    asset.setCategoryType(AssetclassType.EQUITIES);
    asset.setSpecialInvestmentInstrument(SpecialInvestmentInstruments.DIRECT_INVESTMENT);
    var stock = new Security();
    stock.setIdSecuritycurrency(1);
    stock.setName("Test");
    stock.setCurrency("CHF");
    stock.setAssetClass(asset);
    var account = new Cashaccount(1, "CHF");
    var trades = new java.util.ArrayList<Transaction>();
    for (var op : plan.operations) {
      var l = op.legs().getFirst();
      var t = new Transaction(1, account, stock, l.units(), l.quotation(), l.type(), l.tax(), l.fee(), null,
          op.source().time(), null);
      t.setCashaccountAmount(l.amount());
      t.setIdTransaction(trades.size() + 1);
      trades.add(t);
    }
    var calculator = new RealizedGainCalculator(new SecurityCalcService(), "CHF", Map.of("CHF", 2), 2);
    var report = calculator.calculate(Map.of(stock, trades), Map.of(), day.plusDays(2),
        new DateTransactionCurrencypairMap("CHF", day.plusDays(2), List.of(), List.of(), false),
        CostBasisMethods.all(CostBasisMethod.FIFO), false, null);
    assertEquals(1, report.years.size());
    assertEquals(0, report.grandNetMC, 1e-6);
  }

  @Test
  @DisplayName("Inflows before outflows and neutral delivery")
  void inflowsBeforeOutflowsAndNeutralDelivery() {
    var plan = plan("CHF", List.of(booking(Kind.REMOVAL, 0, 40, 0), booking(Kind.DEPOSIT, 0, 45, 0),
        booking(Kind.TAX, 1, 3, 0), booking(Kind.FEE_REFUND, 2, 1, 0), booking(Kind.INBOUND_DELIVERY, 3, 500, 20)));
    assertEquals(3, plan.balances.get("a"));
    assertTrue(plan.overdraft.isEmpty());
    assertEquals(500, plan.operations.getLast().legs().getFirst().amount());
  }

  @Test
  @DisplayName("Delivery amounts include fees and taxes exactly once")
  void deliveryAmountsIncludeFeesAndTaxesExactlyOnce() {
    var fee = new Unit(PpClientData.Unit.Kind.FEE, 2, "CHF", 0, "", 0);
    var tax = new Unit(PpClientData.Unit.Kind.TAX, 1, "CHF", 0, "", 0);
    var plan = plan("CHF", List.of(booking(Kind.INBOUND_DELIVERY, 0, 103, 10, fee, tax),
        booking(Kind.OUTBOUND_DELIVERY, 1, 57, 5, fee, tax)));
    var inbound = plan.operations.getFirst().legs().getLast();
    var outbound = plan.operations.getLast().legs().getFirst();
    assertEquals(10, inbound.quotation());
    assertEquals(-103, inbound.amount());
    assertEquals(12, outbound.quotation());
    assertEquals(57, outbound.amount());
    for (var leg : List.of(inbound, outbound)) {
      assertEquals(2, leg.fee());
      assertEquals(1, leg.tax());
    }
    assertEquals(0, plan.balances.get("a"));
  }

  @Test
  @DisplayName("A one-cent shortfall stays one cent even after a large opening balance")
  void minorUnitFunding() {
    var plan = plan("CHF", List.of(booking(Kind.PURCHASE, 0, 100.01, 1)),
        List.of(new Balance("a", day.minusDays(1), 100, "")));
    assertEquals(.01, plan.completion.summary("a").fundingSum());
    assertEquals(0, plan.balances.get("a"));
  }

  private PpBooking booking(Kind kind, int offset, double amount, double shares, Unit... costs) {
    return new PpBooking(kind.name() + offset, kind, "a", "d", "", "e", day.plusDays(offset).atTime(10, 0),
        kind == Kind.DIVIDEND ? day : null, "CHF", amount, shares, "", "s", List.of(costs), null);
  }

  private PpImportPlanner plan(String currency, List<PpBooking> bookings) {
    return plan(currency, bookings, null);
  }

  @Test
  @DisplayName("Fund before purchases, reconcile after dividends and preserve the dividend depot after merging")
  void funding() {
    var other = new PpBooking("other", Kind.PURCHASE, "b", "e", "", "", day.atStartOfDay(), null, "CHF", 200, 20, "",
        "s", List.of(), null);
    var plan = plan("CHF", List.of(other, booking(Kind.PURCHASE, 0, 100, 10), booking(Kind.DIVIDEND, 0, 8, 0)),
        List.of(new Balance("a", day.minusDays(1), 20, "open"), new Balance("a", day, 5, "end"),
            new Balance("a", day.plusDays(1), -2, "debt")));
    assertEquals(20, plan.operations.getFirst().legs().getFirst().amount());
    assertEquals(80, plan.operations.get(2).legs().getFirst().amount());
    assertEquals("d", plan.operations.get(3).legs().getFirst().depot());
    assertEquals(10, plan.operations.get(3).legs().getFirst().units());
    assertEquals(-3, plan.operations.get(4).legs().getFirst().amount());
    assertEquals(-2, plan.balances.get("a"));
    assertEquals(Set.of("a"), plan.overdraft);
    assertEquals(new CashCompletion(1, 80, 1, 20, 2, 10), plan.completion.summary("a"));
    assertEquals(new CashCompletion(1, 200, 0, 0, 0, 0), plan.completion.summary("b"));
  }

  @Test
  @DisplayName("A delivery that names its account is settled there and counts its fee once")
  void deliveryInOwnAccount() {
    var delivery = new PpBooking("in", Kind.INBOUND_DELIVERY, "b", "d", "", "", day.atTime(10, 0), null, "CHF", 51, 5,
        "", "s", List.of(new Unit(Unit.Kind.FEE, 1, "CHF", 0, "", 0)), null);
    var plan = plan("CHF", List.of(delivery), List.of());
    var legs = plan.operations.stream().filter(o -> o.source().id().equals("in")).findFirst().orElseThrow().legs();
    assertEquals(List.of("b", "b"), legs.stream().map(PpImportPlanner.Leg::account).toList());
    assertEquals(51, legs.getFirst().amount());
    assertEquals(-51, legs.getLast().amount());
    assertEquals(5, legs.getLast().units());
    assertEquals(0, plan.balances.get("b"));
  }

  @Test
  @DisplayName("A tax credit on a sale is credited to the cash account as a fee credit")
  void saleWithTaxCredit() {
    var deposit = new PpBooking("dep", Kind.DEPOSIT, "a", "", "", "", day.atTime(9, 0), null, "CHF", 200, 0, "", "",
        List.of(), null);
    var buy = new PpBooking("buy", Kind.PURCHASE, "a", "d", "", "", day.atTime(10, 0), null, "CHF", 103, 10, "", "s",
        List.of(new Unit(Unit.Kind.FEE, 3, "CHF", 0, "", 0)), null);
    var sell = new PpBooking("sell", Kind.SALE, "a", "d", "", "", day.atTime(11, 0), null, "CHF", 89, 10, "", "s",
        List.of(new Unit(Unit.Kind.FEE, 1, "CHF", 0, "", 0)), null);
    var credit = new PpBooking("sell:tax", Kind.TAX_REFUND, "a", "d", "", "", day.atTime(11, 0), null, "CHF", 2, 0, "",
        "", List.of(), null);
    var plan = plan("CHF", List.of(deposit, buy, sell, credit), List.of());
    var fee = plan.operations.stream().filter(o -> o.source().id().equals("sell:tax")).findFirst().orElseThrow().legs()
        .getFirst();
    assertEquals(TransactionType.FEE, fee.type());
    assertEquals(2, fee.amount());
    assertEquals(200 - 103 + 89 + 2, plan.balances.get("a"));
  }

  private PpImportPlanner plan(String currency, List<PpBooking> bookings, List<Balance> balances) {
    var stock = new Instrument("s", "Test", currency, "", "", "", "", "", false, List.of(), List.of());
    var data = new PpClientData(69, "CHF",
        List.of(new Account("a", "A", "CHF", "", false), new Account("b", "B", "CHF", "", false)),
        List.of(new Depot("d", "D", "a", "", false), new Depot("e", "E", "b", "", false)), List.of(stock), bookings,
        List.of(), Map.of(), Map.of());
    if (balances != null)
      data = new PpClientData(1, "CHF", data.accounts(), data.depots(), data.instruments(), bookings, List.of(),
          Map.of(), Map.of(), true, balances, List.of(), "T", Set.of(), Map.of(), List.of(), "", Map.of());
    var ledger = new PpLedger(data, "CHF", null, Set.of(), _ -> 2, (_, _, _) -> {
    });
    var structure = new PpStructure(data, List.of(), ledger, (_, _, _) -> {
    });
    var instrument = new InstrumentMatch("s", "Test", currency, "", "", "", "", List.of(),
        new SplitFinding(0, 0, 0, null), false, List.of(), false, null, false);
    var options = new Options(List.of(new ValueKeyHtmlSelectOptions("1", "Plan")), List.of(), List.of(), List.of(),
        null);
    var analysis = new PpAnalysisResult("Protobuf", 69, "CHF", ledger.counts(), structure.proposals("CHF"),
        List.of(instrument), List.of(), List.of(), List.of(), List.of(), options, null);
    var mapping = new PpImportMapping(
        List.of(new Group(List.of("a", "d"), "P", "CHF", null, null),
            new Group(List.of("b", "e"), "Q", "CHF", null, balances == null ? null : List.of("a", "d"))),
        List.of(new DepotChoice("d", 1, "a", List.of()), new DepotChoice("e", 1, "b", List.of())),
        List.of(new Selection("s", 1, null, null)));
    return PpImportPlanner.plan(data, new PpLayout(data, analysis, mapping, Set.of("CHF")),
        new Market(CostBasisMethod.FIFO, Map.of(), Map.of(), Map.of()));
  }
}
