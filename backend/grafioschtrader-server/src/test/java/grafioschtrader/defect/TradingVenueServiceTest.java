package grafioschtrader.defect;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.connector.securitysearch.VenueQuote;
import grafioschtrader.connector.securitysearch.VenueQuoteResult;
import grafioschtrader.types.SecuritySearchStatus;

/** How the venues of several providers are joined. */
class TradingVenueServiceTest {

  private static final LocalDate YESTERDAY = LocalDate.of(2026, 12, 23);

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
}
