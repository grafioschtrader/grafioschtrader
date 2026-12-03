package grafioschtrader.connector.instrument.swissfunddata;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.entities.Historyquote;

/**
 * Answer parsing of the Swiss Fund Data connector against answers of the SIX JSON API recorded on 2026-12-03: the price
 * history of Migros Bank (CH) Fonds 45 V and the ISIN search of the Focused SICAV Global Bond share classes.
 */
class SwissFundDataConnectorFixtureTest {

  @Test
  @DisplayName("Newest first with a repeated day becomes one quote per day, oldest first")
  void parseHistoryTest() {
    // 2026-11-27 is repeated, 2026-11-24 lies before the requested range
    String body = """
        {"isAccessRestricted":false,"availableCurrencies":["CHF"],"chosenCurrency":"CHF","historicalData":[
        [1796083200000,139.93],[1795996800000,139.43],[1795737600000,139.07],[1795737600000,139.07],
        [1795478400000,138.32]]}""";
    List<Historyquote> historyquotes = SwissFundDataConnector.parseHistory(body, LocalDate.parse("2026-11-25"),
        LocalDate.parse("2026-12-01"), "Migros Bank (CH) Fonds 45 V");
    assertThat(historyquotes).extracting(Historyquote::getDate).containsExactly(LocalDate.parse("2026-11-27"),
        LocalDate.parse("2026-11-30"), LocalDate.parse("2026-12-01"));
    assertThat(historyquotes).extracting(Historyquote::getClose).containsExactly(139.07, 139.43, 139.93);
  }

  @Test
  @DisplayName("A fund reserved for qualified investors delivers no quotes")
  void parseHistoryRestrictedTest() {
    String body = """
        {"isAccessRestricted":true,"historicalData":[[1796083200000,139.93]]}""";
    assertThat(SwissFundDataConnector.parseHistory(body, LocalDate.parse("2026-01-01"), LocalDate.parse("2026-12-31"),
        "restricted fund")).isEmpty();
  }

  @Test
  @DisplayName("The search yields only the share class with exactly this ISIN, an active one first")
  void findShareClassIdTest() {
    String body = """
        {"groups":{"shareClasses":[
        {"id":"ef60f170-3386-4d5c-8040-62826c6c9d74","shareClassIsin":"LU1164771658","shareClassLifecycle":"ACTIVE"},
        {"id":"11111111-1111-1111-1111-111111111111","shareClassIsin":"LU0526609390","shareClassLifecycle":"CLOSED"},
        {"id":"ef229f4b-fa6d-46a8-96c7-c843909f2925","shareClassIsin":"LU0526609390","shareClassLifecycle":"ACTIVE"}],
        "fundPromoters":[],"categories":[],"funds":[],"umbrellas":[]}}""";
    assertThat(SwissFundDataConnector.findShareClassId(body, "LU0526609390"))
        .isEqualTo("ef229f4b-fa6d-46a8-96c7-c843909f2925");
    assertThat(SwissFundDataConnector.findShareClassId(body, "CH0023406561")).isNull();
  }

}
