package grafioschtrader.ppimport;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.List;

import org.junit.jupiter.api.*;

import grafioschtrader.ppimport.PpClientData.PpBooking;
import grafioschtrader.ppimport.PpClientData.PpBooking.Kind;

@DisplayName("Ghostfolio account references and net settlement")
class GhostfolioConverterTest {
  @Test
  @DisplayName("Only investments create depots and listings. Pence and costs are normalized")
  void basic() throws IOException {
    var data = GhostfolioReaderTest.read(GhostfolioReaderTest.fixture("ghostfolio-basic"), "Europe/Zurich").data();
    assertEquals(3, data.accounts().size());
    assertEquals("Unassigned", data.accounts().getLast().name());
    assertEquals("CHF", data.accounts().getLast().currency());
    assertEquals("Example Bank", data.platforms().get("e"));
    assertEquals(List.of("e", "u"), data.depots().stream().map(PpClientData.Depot::reference).toList());
    assertEquals(List.of("YAHOO:OMV.VI", "MANUAL:intel", "YAHOO:CAN.L"),
        data.instruments().stream().map(PpClientData.Instrument::id).toList());
    var items = data.bookings();
    assertEquals(List.of(Kind.PURCHASE, Kind.DIVIDEND, Kind.SALE, Kind.FEE, Kind.INTEREST, Kind.PURCHASE, Kind.PURCHASE,
        Kind.PURCHASE), items.stream().map(PpBooking::kind).toList());
    assertEquals(List.of(101d, 9d, 59d, 3d, 5d, 41d, 10.1, 10d), items.stream().map(PpBooking::amount).toList());
    assertEquals("e:depot", items.get(1).depot());
    assertEquals(1, items.get(1).fees());
    assertEquals("Custody January", items.get(3).note());
    assertEquals("", items.get(3).instrument());
    assertEquals("ghostfolio:unassigned", items.get(4).account());
    assertEquals("GBP", items.get(6).currency());
    assertEquals(.1, items.get(6).fees());
    assertEquals(1, data.conversions().get("GBp → GBP"));
    assertEquals(-4, data.balances().getLast().value());
  }
}
