package grafioschtrader.connector.securitysearch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.connector.instrument.IFeedConnector.FeedSupport;
import grafioschtrader.connector.instrument.comdirect.ComdirectFeedConnector;
import grafioschtrader.dto.OtherListing;
import grafioschtrader.dto.SecurityBaseDataDto;
import grafioschtrader.dto.SecuritySearchCandidateDto;
import grafioschtrader.entities.MicProviderMap;
import grafioschtrader.repository.MicProviderMapRepository;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.DistributionFrequency;
import grafioschtrader.types.SecuritySearchStatus;
import grafioschtrader.types.SpecialInvestmentInstruments;

/**
 * onvista against recorded answers: SAP (DE0007164600) on Xetra and the regional exchanges, and the US Treasury 4%
 * 2024/34 (US91282CJZ59), whose bond snapshot carries its terms.
 */
class OnvistaSecuritySearchTest {

  private static final String SAP = "DE0007164600";
  private static final String UST = "US91282CJZ59";

  private FixtureHttpServer server;
  private MicProviderMapRepository repository;

  @BeforeEach
  void setUp() {
    server = new FixtureHttpServer();
    repository = mock(MicProviderMapRepository.class);
    when(repository.findByIdProviderMic_IdProvider(OnvistaSecuritySearch.PROVIDER_ID)).thenReturn(
        List.of(row("XETR", "GER"), row("XFRA", "FRA"), row("XSTU", "STU"), row("XMUN", "MUN"), row("XSWX", "SWX")));
  }

  @AfterEach
  void stopServer() {
    server.close();
  }

  private static MicProviderMap row(String mic, String code) {
    return new MicProviderMap(OnvistaSecuritySearch.PROVIDER_ID, mic, code, null);
  }

  private OnvistaSecuritySearch onvista() {
    return new OnvistaSecuritySearch(repository, server.baseUrl(), Duration.ofSeconds(5));
  }

  @Test
  @DisplayName("The independent onvista search supplies the venue notation for comdirect")
  void share() {
    server.fixture("/instruments/query?q=", "onvista/query-sap.json")
        .fixture("/instruments/query", "onvista/query-sap.json")
        .fixture("/instruments/STOCK/82849/snapshot", "onvista/snapshot-sap.json");
    var search = onvista();
    assertTrue(search.getFeedConnectorShortId().isEmpty());
    assertTrue(search.covers(AssetclassType.EQUITIES, SpecialInvestmentInstruments.DIRECT_INVESTMENT));
    SecuritySearchResult result = search.search(SecuritySearchQuery.of(SAP, "EUR", "XSTU", null));
    assertEquals(SecuritySearchStatus.OK, result.status());
    SecuritySearchCandidateDto stuttgart = result.candidates().stream().filter(c -> "XSTU".equals(c.mic())).findFirst()
        .orElseThrow();
    assertTrue(stuttgart.providerInstrumentId().startsWith("STOCK/82849/eod_history?idNotation="));
    assertEquals("SAP", stuttgart.providerSymbol());
    assertEquals("EUR", stuttgart.currency());
    assertTrue(result.candidates().stream().noneMatch(c -> c.mic() == null), "Tradegate, gettex have no GT MIC");

    SecurityBaseDataDto data = search.getSecurityBaseData(stuttgart, Locale.GERMAN).data();
    assertEquals(Optional.of("aktien/detail/uebersicht.html?ID_NOTATION=22031"),
        new ComdirectFeedConnector().deriveUrlExtension(data, FeedSupport.FS_INTRA));
    assertEquals(new InstrumentType(AssetclassType.EQUITIES, SpecialInvestmentInstruments.DIRECT_INVESTMENT),
        OnvistaInstrumentTypeMapper.map(stuttgart.providerInstrumentType()).orElseThrow());
  }

  @Test
  @DisplayName("Bond: WKN as ticker; maturity, issue date, nominal, semi-annual coupon and issuer country")
  void bond() {
    server.fixture("/instruments/query", "onvista/query-ust.json").fixture("/bonds/ISIN:" + UST + "/snapshot",
        "onvista/bond-snapshot-ust.json");
    SecuritySearchCandidateDto frankfurt = onvista().search(SecuritySearchQuery.of(UST, "USD", "XFRA", null))
        .candidates().stream().filter(c -> "XFRA".equals(c.mic())).findFirst().orElseThrow();
    assertEquals("A3LUB5", frankfurt.providerSymbol());
    assertEquals("USD", frankfurt.currency());
    SecurityBaseDataDto data = onvista().getSecurityBaseData(frankfurt, Locale.GERMAN).data();
    assertEquals(LocalDate.of(2034, 2, 15), data.activeToDate());
    assertEquals(LocalDate.of(2024, 2, 15), data.activeFromDate());
    assertEquals(100, data.denomination());
    assertEquals(DistributionFrequency.DF_SEMI_ANNUAL, data.distributionFrequency());
    assertEquals("US", data.issuerCountry());
  }

  @Test
  @DisplayName("The onvista search discards unmatched instruments and incomplete snapshots")
  void noMatchAndIncompleteSnapshot() {
    assertNull(OnvistaSecuritySearch.findInstrument(
        "{\"list\":[{\"isin\":\"DE0007164600\",\"entityType\":\"WARRANT\"" + ",\"entityValue\":\"1\"}]}", UST));
    assertTrue(
        OnvistaSecuritySearch.parseSnapshot("{\"instrument\":{\"isin\":\"" + SAP + "\"}}", SAP, null, Map.of())
            .isEmpty());
    assertEquals(DistributionFrequency.DF_YEAR, OnvistaSecuritySearch.couponFrequency("Jahr"));
    assertNull(OnvistaSecuritySearch.couponFrequency("unbekannt"));
    assertEquals(new InstrumentType(null, SpecialInvestmentInstruments.MUTUAL_FUND),
        OnvistaInstrumentTypeMapper.map("FUND").orElseThrow());
  }

  @Test
  @DisplayName("Ashford of 2026-12-25: the former ISIN lists no venue, but leads to the present one")
  void formerIsin() {
    server.fixture("/instruments/query", "onvista/query-ashford-former-isin.json");
    VenueQuoteResult result = onvista().venueQuotes("US0441038694", "XNYS");
    assertEquals(SecuritySearchStatus.NO_MATCH, result.status());
    assertTrue(result.quotes().isEmpty());
    assertEquals(new OtherListing(OnvistaSecuritySearch.PROVIDER_ID, "US0441037944", "AHTR",
        "Ashford Hospitality Trust", "https://www.onvista.de/aktien/Ashford-Hospitality-Trust-Aktie-US0441037944"),
        result.otherListing());
  }

  @Test
  @DisplayName("No other listing without a hit, with several, for a derivative and for an invalid ISIN")
  void noOtherListing() {
    String share = "{\"entityType\":\"STOCK\",\"isin\":\"" + SAP + "\",\"homeSymbol\":\"no symbol\"}";
    assertEquals(new OtherListing(OnvistaSecuritySearch.PROVIDER_ID, SAP, null, null, null),
        OnvistaSecuritySearch.findOtherListing("{\"list\":[" + share + "]}"));
    for (String list : List.of("", share + "," + share, share.replace("STOCK", "DERIVATIVE"),
        share.replace(SAP, "DE0007164601"))) {
      assertNull(OnvistaSecuritySearch.findOtherListing("{\"list\":[" + list + "]}"), list);
    }
  }

  @Test
  @DisplayName("OSRAM of 2026-12-24: only Hamburg and the US OTC market still quote it")
  void venuesOfOsram() {
    List<VenueQuote> venues = OnvistaSecuritySearch.parseVenues(
        FixtureHttpServer.readFixture("onvista/snapshot-osram.json"), "DE000LED4000", Map.of("HAM", "HAMA"));
    assertEquals(List.of(new VenueQuote("HAM", "Hamburg", "HAMA", "EUR", LocalDate.of(2026, 12, 23), 52.0, 31475.0),
        new VenueQuote("PNK", "Nasdaq OTC", null, "USD", LocalDate.of(2026, 10, 6), 59.94, null)), venues);
  }

  @Test
  @DisplayName("Index: the official notation on the queried exchange, neither its publisher nor the quote of a bank")
  void index() {
    server.fixture("/instruments/query", "onvista/query-nasdaq-composite.json")
        .fixture("/instruments/INDEX/324985/snapshot", "onvista/snapshot-nasdaq-composite.json");
    SecuritySearchResult result = onvista().search(SecuritySearchQuery.of("XC0009694271", "USD", "XNAS", null));
    assertEquals(1, result.candidates().size());
    SecuritySearchCandidateDto composite = result.candidates().getFirst();
    assertEquals("NASDAQ Composite", composite.name());
    assertEquals("XNAS", composite.mic());
    assertEquals("USD", composite.currency());
    assertEquals(new InstrumentType(null, SpecialInvestmentInstruments.NON_INVESTABLE_INDICES),
        OnvistaInstrumentTypeMapper.map(composite.providerInstrumentType()).orElseThrow());

    assertEquals(List.of("INDEX/4359526/eod_history?idNotation=4359526"),
        OnvistaSecuritySearch
            .parseSnapshot(FixtureHttpServer.readFixture("onvista/snapshot-sp500.json"), "US78378X1072", "XNYS",
                Map.of())
            .stream().map(SecuritySearchCandidateDto::providerInstrumentId).toList(),
        "the indication of UBS is no notation of the index");
  }
}
