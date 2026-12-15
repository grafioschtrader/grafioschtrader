package grafioschtrader.defect;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.defect.DefectSuggestionFilter.LocalConnectors;
import grafioschtrader.defect.DefectSuggestionFilter.RetryLimits;
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.model.SecurityGtnetLookupDTO;
import grafioschtrader.types.DefectCause;

/**
 * The corrections that GTNet answers yield for the defects of one security, built from real lookup DTOs as
 * {@code GTNetSecurityLookupService} returns them after matching the connectors.
 */
class DefectSuggestionFilterTest {
  private static final String ISIN = "CH0012032048";
  private static final String HISTORY = DefectField.ID_CONNECTOR_HISTORY.getColumn();
  private static final String ONVISTA = "gt.datafeed.onvista";
  private static final String CONSORS = "gt.datafeed.consorsbank";
  private static final String YAHOO = "gt.datafeed.yahoo";
  private static final RetryLimits LIMITS = new RetryLimits(4, 4, 4, 4);
  private static final LocalConnectors ALL = (_, _) -> true;

  private static Security security() {
    Security security = new Security();
    security.setIsin(ISIN);
    security.setCurrency("CHF");
    security.setTickerSymbol("ROG");
    security.setProductLink("https://issuer.example/fund/1");
    return security;
  }

  private static SecurityGtnetLookupDTO hit(String domain, String historyConnector, String historyExtension) {
    SecurityGtnetLookupDTO dto = new SecurityGtnetLookupDTO();
    dto.setSourceDomain(domain);
    dto.setIsin(ISIN);
    dto.setCurrency("CHF");
    dto.setMatchedHistoryConnector(historyConnector);
    dto.setMatchedHistoryUrlExtension(historyExtension);
    return dto;
  }

  private static InstrumentDefect removedHistory() {
    return new InstrumentDefect(HISTORY, DefectCause.CONNECTOR_REMOVED, ONVISTA, "8361828", null, null, false);
  }

  @Test
  @DisplayName("A connector this instance would not save is not suggested")
  void connectorNotAcceptedLocally() {
    LocalConnectors onlyYahoo = (_, id) -> Set.of(YAHOO).contains(id);
    List<DefectSuggestion> suggestions = DefectSuggestionFilter.suggest(security(), List.of(removedHistory()),
        List.of(hit("peer-a", CONSORS, "8361828")), onlyYahoo, LIMITS);
    assertThat(suggestions).isEmpty();
  }

  @Test
  @DisplayName("The defective pair itself is not suggested, the same connector with another extension is")
  void defectivePairIsLeftOut() {
    List<DefectSuggestion> suggestions = DefectSuggestionFilter.suggest(security(), List.of(removedHistory()),
        List.of(hit("peer-a", ONVISTA, " 8361828 "), hit("peer-b", ONVISTA, "999")), ALL, LIMITS);
    assertThat(suggestions).singleElement().satisfies(s -> {
      assertThat(s.connectorId).isEqualTo(ONVISTA);
      assertThat(s.urlExtension).isEqualTo("999");
      assertThat(s.sourceDomains).containsExactly("peer-b");
    });
  }

  @Test
  @DisplayName("Exhausted retries of the peer exclude a connector; a missing counter or a limit of 0 do not")
  void exhaustedRetriesOfPeer() {
    SecurityGtnetLookupDTO exhausted = hit("peer-a", CONSORS, "8361828");
    exhausted.setRetryHistoryLoad((short) 4);
    assertThat(DefectSuggestionFilter.suggest(security(), List.of(removedHistory()), List.of(exhausted), ALL, LIMITS))
        .isEmpty();
    assertThat(DefectSuggestionFilter.suggest(security(), List.of(removedHistory()), List.of(exhausted), ALL,
        new RetryLimits(0, 4, 4, 4))).hasSize(1);
    SecurityGtnetLookupDTO noCounter = hit("peer-a", CONSORS, "8361828");
    assertThat(DefectSuggestionFilter.suggest(security(), List.of(removedHistory()), List.of(noCounter), ALL, LIMITS))
        .hasSize(1);
  }

  @Test
  @DisplayName("A hit with another ISIN or another currency is not the same security")
  void otherInstrumentIsLeftOut() {
    SecurityGtnetLookupDTO otherIsin = hit("peer-a", CONSORS, "1");
    otherIsin.setIsin("CH0038863350");
    SecurityGtnetLookupDTO otherCurrency = hit("peer-b", CONSORS, "2");
    otherCurrency.setCurrency("EUR");
    assertThat(DefectSuggestionFilter.suggest(security(), List.of(removedHistory()),
        List.of(otherIsin, otherCurrency), ALL, LIMITS)).isEmpty();
  }

  @Test
  @DisplayName("An empty or equal product link is left out, a different one is suggested")
  void productLink() {
    InstrumentDefect broken = new InstrumentDefect(DefectField.PRODUCT_LINK.getColumn(),
        DefectCause.PRODUCT_LINK_BROKEN, "https://issuer.example/fund/1", null, null, null, false);
    SecurityGtnetLookupDTO empty = hit("peer-a", null, null);
    empty.setProductLink(" ");
    SecurityGtnetLookupDTO same = hit("peer-b", null, null);
    same.setProductLink("https://issuer.example/fund/1 ");
    SecurityGtnetLookupDTO moved = hit("peer-c", null, null);
    moved.setProductLink("https://issuer.example/fund/1-new");

    List<DefectSuggestion> suggestions = DefectSuggestionFilter.suggest(security(), List.of(broken),
        List.of(empty, same, moved), ALL, LIMITS);

    assertThat(suggestions).singleElement().satisfies(s -> {
      assertThat(s.productLink).isEqualTo("https://issuer.example/fund/1-new");
      assertThat(s.connectorId).isNull();
      assertThat(s.sourceDomains).containsExactly("peer-c");
    });
  }

  @Test
  @DisplayName("Two instances with the same suggestion yield one suggestion with two sources")
  void equalSuggestionsAreMerged() {
    List<DefectSuggestion> suggestions = DefectSuggestionFilter.suggest(security(), List.of(removedHistory()),
        List.of(hit("peer-a", CONSORS, "8361828"), hit("peer-b", CONSORS, "8361828 "), hit("peer-c", YAHOO, "ROG.SW")),
        ALL, LIMITS);
    assertThat(suggestions).hasSize(2);
    assertThat(suggestions.getFirst().connectorId).isEqualTo(CONSORS);
    assertThat(suggestions.getFirst().sourceDomains).containsExactly("peer-a", "peer-b");
    assertThat(suggestions.get(1).sourceDomains).containsExactly("peer-c");
  }
}
