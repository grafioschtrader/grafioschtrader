package grafioschtrader.defect;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.connector.securitysearch.VenueQuote;
import grafioschtrader.connector.securitysearch.VenueQuoteResult;
import grafioschtrader.dto.ConnectorAlternativeDto;
import grafioschtrader.dto.SecurityLookupCandidateDto;
import grafioschtrader.dto.SecurityLookupResponse;
import grafioschtrader.entities.Security;
import grafioschtrader.types.ConnectorProbeStatus;
import grafioschtrader.types.SecuritySearchStatus;

/** How the venues of several providers are joined and which connectors a venue is taken over with. */
class TradingVenueServiceTest {

  private static final LocalDate TODAY = LocalDate.of(2026, 12, 24);
  private static final LocalDate YESTERDAY = TODAY.minusDays(1);

  private static VenueQuoteResult answer(String provider, VenueQuote... quotes) {
    return new VenueQuoteResult(provider, SecuritySearchStatus.OK, List.of(quotes));
  }

  @Test
  @DisplayName("A venue two providers list keeps the later price and the only known volume; other currencies are left out")
  void merge() {
    LocalDate old = LocalDate.of(2021, 6, 30);
    Map<String, VenueQuote> venues = TradingVenueService.merge(List.of(
        answer("consorsbank", new VenueQuote("STU", "Stuttgart", "XSTU", "EUR", old, 53.35, null),
            new VenueQuote("HAM", "Hamburg", "HAMA", "EUR", YESTERDAY, 52.0, null),
            new VenueQuote("GAT", "Tradegate BSX", null, "EUR", old, 53.0, null)),
        answer("onvista", new VenueQuote("HAM", "Hamburg", "HAMA", "EUR", YESTERDAY.minusDays(1), 51.5, 31475.0),
            new VenueQuote("PNK", "Nasdaq OTC", null, "USD", YESTERDAY, 59.94, null))),
        "EUR");
    assertThat(venues).containsOnlyKeys("XSTU", "HAMA", "GAT");
    assertThat(venues.get("HAMA")).isEqualTo(new VenueQuote("HAM", "Hamburg", "HAMA", "EUR", YESTERDAY, 52.0, 31475.0));
  }

  @Test
  @DisplayName("A price in pence belongs to a security in pounds")
  void minorUnit() {
    assertThat(TradingVenueService.merge(
        List.of(answer("consorsbank", new VenueQuote("LSE", "London", "XLON", "GBp", YESTERDAY, 11048.0, null))),
        "GBP")).containsOnlyKeys("XLON");
  }

  private static ConnectorAlternativeDto connector(String id, ConnectorProbeStatus status, LocalDate last,
      LocalDate oldest) {
    return new ConnectorAlternativeDto(id, id, id + "-url", status, last, 52.0, 1, oldest, null, null);
  }

  private static SecurityLookupResponse lookup(boolean typeMismatch, List<ConnectorAlternativeDto> history,
      List<ConnectorAlternativeDto> intra) {
    var candidate = new SecurityLookupCandidateDto("consorsbank", "1", "STO", "DE000LED4000", "EUR", "HAMA", "OSRAM",
        "OSR", null, null, null, null, null, null, null, null, null, 1, typeMismatch, SecuritySearchStatus.OK, null,
        Map.of(), history, intra, List.of(), List.of(), false, List.of(), Map.of(), List.of());
    return new SecurityLookupResponse(List.of(candidate), List.of(), true, true, List.of());
  }

  @Test
  @DisplayName("The history reaching back furthest wins; a connector with old prices or a failed trial is not proposed")
  void furthestReach() {
    var history = List.of(
        connector("stale", ConnectorProbeStatus.OK, LocalDate.of(2021, 6, 30), LocalDate.of(2000, 1, 3)),
        connector("failed", ConnectorProbeStatus.REQUEST_FAILED, null, null),
        connector("short", ConnectorProbeStatus.OK, YESTERDAY, LocalDate.of(2020, 1, 3)),
        connector("long", ConnectorProbeStatus.OK, YESTERDAY, LocalDate.of(2013, 7, 8)));
    TradingVenueTakeOver takeOver = TradingVenueService.choose(lookup(false, history, List.of()), new Security(), 270,
        TODAY);
    assertThat(takeOver).isEqualTo(new TradingVenueTakeOver(270, "long", "long-url", null, null));
  }

  @Test
  @DisplayName("Intraday prices come from the history connector when it delivers them as well")
  void sameConnectorForBothFeeds() {
    var history = List.of(connector("b", ConnectorProbeStatus.OK, YESTERDAY, LocalDate.of(2013, 7, 8)));
    var intra = List.of(connector("a", ConnectorProbeStatus.OK, YESTERDAY, null),
        connector("b", ConnectorProbeStatus.OK, YESTERDAY, null));
    assertThat(TradingVenueService.choose(lookup(false, history, intra), new Security(), 270, TODAY))
        .isEqualTo(new TradingVenueTakeOver(270, "b", "b-url", "b", "b-url"));
  }

  @Test
  @DisplayName("A connector the security has already stays when it delivers at the new venue")
  void presentConnector() {
    Security security = new Security();
    security.setIdConnectorHistory("short");
    security.setIdConnectorIntra("b");
    var history = List.of(connector("long", ConnectorProbeStatus.OK, YESTERDAY, LocalDate.of(2013, 7, 8)),
        connector("short", ConnectorProbeStatus.OK, YESTERDAY, LocalDate.of(2020, 1, 3)));
    var intra = List.of(connector("a", ConnectorProbeStatus.OK, YESTERDAY, null),
        connector("b", ConnectorProbeStatus.OK, YESTERDAY, null));
    assertThat(TradingVenueService.choose(lookup(false, history, intra), security, 270, TODAY))
        .isEqualTo(new TradingVenueTakeOver(270, "short", "short-url", "b", "b-url"));
    assertThat(TradingVenueService.choose(lookup(true, history, intra), security, 270, TODAY))
        .as("a listing of another instrument type").isEqualTo(new TradingVenueTakeOver(270, null, null, null, null));
  }
}
