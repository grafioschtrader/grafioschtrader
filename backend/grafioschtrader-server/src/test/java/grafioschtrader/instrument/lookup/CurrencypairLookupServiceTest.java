package grafioschtrader.instrument.lookup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.instrument.generic.GenericConnectorHttp;
import grafioschtrader.connector.instrument.generic.GenericFeedConnector;
import grafioschtrader.connector.securitysearch.FixtureHttpServer;
import grafioschtrader.dto.ConnectorAlternativeDto;
import grafioschtrader.dto.CurrencypairLookupResponse;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.types.ConnectorProbeStatus;

/**
 * A generic currency pair connector in the currency pair lookup: probed for fiat pairs, not for cryptocurrency pairs.
 * The connector runs its real HTTP code against a local fixture server.
 */
class CurrencypairLookupServiceTest {

  @Test
  @DisplayName("A generic CURRENCY_PAIR connector is probed for a fiat pair and skipped for a cryptocurrency pair")
  void genericCurrencyPairConnector() {
    try (FixtureHttpServer server = new FixtureHttpServer()) {
      server.status("/fx/EURUSD", 200, GenericConnectorDefs.HISTORY_CSV);
      IFeedConnector fxubc = new GenericFeedConnector(
          GenericConnectorDefs.currencyPairDef("fxubc_gen", server.baseUrl()), null,
          GenericConnectorHttp.withLoopback());
      CurrencypairLookupService service = new CurrencypairLookupService(List.of(), () -> List.of(fxubc),
          new ConnectorProbe());

      CurrencypairLookupResponse fiat = service.lookup("EUR", "USD");
      assertEquals(1, fiat.historyConnectors().size());
      ConnectorAlternativeDto history = fiat.historyConnectors().getFirst();
      assertEquals("gt.datafeed.fxubc_gen", history.idConnector());
      assertEquals(ConnectorProbeStatus.OK, history.probeStatus());
      assertNull(history.urlExtension(), "the ticker is built from the two currencies");
      assertEquals(LocalDate.of(2026, 12, 1), history.oldestDate());
      assertEquals(List.of("/fx/EURUSD"), server.requests().stream().map(r -> r.split("\\?")[0]).toList());

      DeliveringConnectors delivered = service.deliveringConnectors(new Currencypair("EUR", "USD"));
      assertEquals(history, delivered.history().getFirst().connector());
      assertEquals(history.sampleCount(), delivered.history().getFirst().quotes().size());
      assertTrue(delivered.intraday().isEmpty());

      server.requests().clear();
      CurrencypairLookupResponse crypto = service.lookup("BTC", "USD");
      assertTrue(crypto.historyConnectors().isEmpty());
      assertTrue(server.requests().isEmpty(), "the ECB rates of fxubc_gen exist for fiat pairs only");
    }
  }
}
