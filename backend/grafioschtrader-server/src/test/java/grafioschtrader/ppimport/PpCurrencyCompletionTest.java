package grafioschtrader.ppimport;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDate;
import java.util.*;

import org.junit.jupiter.api.*;

import grafioschtrader.ppimport.PpClientData.*;
import grafioschtrader.ppimport.PpClientData.PpBooking.Kind;
import grafioschtrader.ppimport.PpImportPlanner.*;
import grafioschtrader.types.PpFindingCode;

@DisplayName("Complete prices, costs and cash from daily closes")
class PpCurrencyCompletionTest {
  private final LocalDate day = LocalDate.of(2025, 1, 9);
  private final PpCurrencyCompletion completion = new PpCurrencyCompletion(_ -> 2);

  private Rate rate(String from, String to) {
    return new Rate(new Pair(from, to), day);
  }

  private final Map<Rate, Double> closes = Map.of(rate("USD", "CHF"), .8, rate("EUR", "USD"), 1.25, rate("EUR", "CHF"),
      1.05);

  private PpBooking trade(String x, String instrument) {
    return new PpBooking(x, Kind.PURCHASE, "a", "d", "", "", day.atStartOfDay(), null, x, 103, 10, "", instrument,
        List.of(new Unit(Unit.Kind.FEE, 2, x, 0, "", 0), new Unit(Unit.Kind.TAX, 1, x, 0, "", 0)), null);
  }

  private PpClientData source(PpBooking... items) {
    return new PpClientData(1, "CHF", List.of(new Account("a", "Test", "CHF", "", false)),
        List.of(new Depot("d", "Test", "a", "", false)),
        List.of(new Instrument("s", "Stock", "USD", "", "", "", "", "", false, List.of(), List.of()),
            new Instrument("local", "Local", "CHF", "", "", "", "", "", false, List.of(), List.of())),
        List.of(items), List.of(), Map.of(), Map.of(), true, List.of(), List.of(), "T", Set.of(), Map.of(), List.of(),
        "", Map.of());
  }

  @Test
  @DisplayName("Settled, foreign, third-currency and domestic purchases")
  void trades() {
    var local = trade("CHF", "local");
    var items = completion
        .complete(source(trade("CHF", "s"), trade("USD", "s"), trade("EUR", "s"), local, trade("EUR", "local")),
            Map.of(), closes)
        .bookings();
    assertEquals(125, items.get(0).gross().fxAmount());
    assertEquals(103, items.get(0).amount());
    assertEquals(82.4, items.get(1).amount(), 1e-8);
    assertEquals(100, items.get(1).gross().fxAmount());
    assertEquals(1.6, items.get(1).fees());
    assertEquals(103, items.get(2).amount());
    assertEquals(125, items.get(2).gross().fxAmount());
    assertEquals(.8, items.get(2).gross().rate());
    assertSame(local, items.get(3));
    assertNull(items.get(4).gross());
    assertEquals(108.15, items.get(4).amount(), 1e-8);
  }

  @Test
  @DisplayName("Missing market data leaves a pending trade and no balance")
  void pending() {
    var data = completion.complete(source(trade("USD", "s")), Map.of(), Map.of());
    assertEquals(Set.of("USD"), data.pending());
    var codes = new ArrayList<PpFindingCode>();
    var ledger = new PpLedger(data, "CHF", null, Set.of(day), _ -> 2, (_, _, code) -> codes.add(code));
    assertEquals(List.of(PpFindingCode.RATE_OPEN), codes);
    assertTrue(ledger.openAccounts.contains("a"));
  }

  @Test
  @DisplayName("Keep supplied foreign gross and PP snapshot, convert cash directly")
  void cash() {
    var gross = new Unit(Unit.Kind.GROSS_VALUE, 100, "CHF", 120, "USD", .833333);
    var original = new PpBooking("b", Kind.SALE, "a", "d", "", "", day.atStartOfDay(), null, "CHF", 100, 1, "", "s",
        List.of(gross), null);
    var cash = new PpBooking("f", Kind.FEE, "a", "", "", "", day.atStartOfDay(), null, "EUR", 10, 0, "", "", List.of(),
        null);
    var data = completion.complete(source(original, cash), Map.of(), closes);
    assertSame(original, data.bookings().getFirst());
    assertEquals(10.5, data.bookings().getLast().amount());
    var pp = new PpClientData(70, "CHF", List.of(), List.of(), List.of(), List.of(cash), List.of(), Map.of(), Map.of());
    assertSame(pp, completion.complete(pp, Map.of(), closes));
  }
}
