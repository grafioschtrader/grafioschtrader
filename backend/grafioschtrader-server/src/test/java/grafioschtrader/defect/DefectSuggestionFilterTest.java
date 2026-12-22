package grafioschtrader.defect;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.defect.DefectSuggestionFilter.LocalConnectors;
import grafioschtrader.defect.DefectSuggestionFilter.RetryLimits;
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.model.MergerGtnetDTO;
import grafioschtrader.gtnet.model.SecurityActionGtnetDTO;
import grafioschtrader.gtnet.model.SecurityGtnetLookupDTO;
import grafioschtrader.types.DefectCause;
import grafioschtrader.types.SecurityActionType;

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
    assertThat(DefectSuggestionFilter.suggest(security(), List.of(removedHistory()), List.of(otherIsin, otherCurrency),
        ALL, LIMITS)).isEmpty();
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

  private static final LocalDate TODAY = LocalDate.of(2026, 12, 15);
  private static final Predicate<SecurityActionGtnetDTO> NOTHING_LOCAL = _ -> false;

  private static SecurityActionGtnetDTO isinChange(LocalDate date, String isinNew, String note) {
    return new SecurityActionGtnetDTO(SecurityActionType.ISIN_CHANGE, date, ISIN, isinNew, "CHF", 1, 1, null, note,
        List.of());
  }

  private static SecurityGtnetLookupDTO hitWithActions(String domain, SecurityActionGtnetDTO... actions) {
    SecurityGtnetLookupDTO dto = hit(domain, null, null);
    dto.setSecurityActions(List.of(actions));
    return dto;
  }

  /** Slack into Salesforce: 26.79 USD and 97 shares per 1250, fractions settled at 240. */
  private static MergerGtnetDTO merger(LocalDate date, String note) {
    return new MergerGtnetDTO(date, ISIN, "CHF", "US79466L3024", "USD", 1250, 97, 26.79, 240.0, note);
  }

  private static SecurityGtnetLookupDTO hitWithMerger(String domain, MergerGtnetDTO merger) {
    SecurityGtnetLookupDTO dto = hit(domain, null, null);
    dto.setMergers(List.of(merger));
    return dto;
  }

  @Test
  @DisplayName("A merger of this instance suppresses the merger suggestion even with another date")
  void localMergerSuppressesMergerSuggestion() {
    List<DefectSuggestion> suggestions = DefectSuggestionFilter.suggestReplacements(security(),
        List.of(hitWithMerger("a.example", merger(LocalDate.of(2021, 7, 21), null))), NOTHING_LOCAL, true, TODAY);

    assertThat(suggestions).isEmpty();
  }

  @Test
  @DisplayName("A local ISIN change of the same ISIN on the same day does not suppress a merger suggestion")
  void localIsinChangeDoesNotSuppressMerger() {
    LocalDate date = LocalDate.of(2021, 7, 21);
    List<DefectSuggestion> suggestions = DefectSuggestionFilter.suggestReplacements(security(),
        List.of(hitWithMerger("a.example", merger(date, null))),
        action -> action.identifies(SecurityActionType.ISIN_CHANGE, ISIN, date), false, TODAY);

    assertThat(suggestions).singleElement().satisfies(s -> {
      assertThat(s.kind).isEqualTo(DefectSuggestionKind.SECURITY_ACTION);
      assertThat(s.securityAction).isNull();
      assertThat(s.merger.cashAmount()).isEqualTo(26.79);
    });
  }

  @Test
  @DisplayName("Two equal mergers with different notes become one suggestion with the note of the first instance")
  void equalMergersAreMerged() {
    LocalDate date = LocalDate.of(2021, 7, 21);
    List<DefectSuggestion> suggestions = DefectSuggestionFilter.suggestReplacements(security(),
        List.of(hitWithMerger("a.example", merger(date, "Salesforce")),
            hitWithMerger("b.example", merger(date, "Übernahme"))),
        NOTHING_LOCAL, false, TODAY);

    assertThat(suggestions).singleElement().satisfies(s -> {
      assertThat(s.sourceDomains).containsExactly("a.example", "b.example");
      assertThat(s.merger.note()).isEqualTo("Salesforce");
    });
  }

  @Test
  @DisplayName("A merger suggestion suppresses the earlier active until date and sorts with the actions by date")
  void mergerSuppressesActiveToDateAndSortsWithActions() {
    LocalDate mergerDate = LocalDate.of(2021, 7, 21);
    SecurityGtnetLookupDTO peer = hitWithMerger("a.example", merger(mergerDate, null));
    peer.setActiveToDate(mergerDate);
    List<DefectSuggestion> suggestions = DefectSuggestionFilter.suggestReplacements(
        securityActiveTo(TODAY.plusYears(5)),
        List.of(peer, hitWithActions("b.example", isinChange(LocalDate.of(2020, 3, 2), "CH1111111111", null))),
        NOTHING_LOCAL, false, TODAY);

    assertThat(suggestions).extracting(s -> s.kind).containsOnly(DefectSuggestionKind.SECURITY_ACTION);
    assertThat(suggestions).extracting(s -> s.securityAction == null ? "merger" : "isinChange")
        .containsExactly("isinChange", "merger");
  }

  private static SecurityGtnetLookupDTO hitEndingOn(String domain, LocalDate activeToDate) {
    SecurityGtnetLookupDTO dto = hit(domain, null, null);
    dto.setActiveToDate(activeToDate);
    return dto;
  }

  private static Security securityActiveTo(LocalDate activeToDate) {
    Security security = security();
    security.setActiveToDate(activeToDate);
    return security;
  }

  @Test
  @DisplayName("An ISIN change of two instances that differs only in the note becomes one suggestion")
  void equalActionsAreMerged() {
    LocalDate date = LocalDate.of(2020, 3, 2);
    List<DefectSuggestion> suggestions = DefectSuggestionFilter.suggestReplacements(
        securityActiveTo(TODAY.plusYears(5)),
        List.of(hitWithActions("a.example", isinChange(date, "CH1111111111", "merger")),
            hitWithActions("b.example", isinChange(date, "CH1111111111", "Fusion"))),
        NOTHING_LOCAL, false, TODAY);

    assertThat(suggestions).singleElement().satisfies(s -> {
      assertThat(s.kind).isEqualTo(DefectSuggestionKind.SECURITY_ACTION);
      assertThat(s.sourceDomains).containsExactly("a.example", "b.example");
      assertThat(s.securityAction.isinNew()).isEqualTo("CH1111111111");
      assertThat(s.securityAction.note()).isEqualTo("merger");
    });
  }

  @Test
  @DisplayName("Actions that differ in date or new ISIN stay separate, ordered by action date")
  void differingActionsStaySeparate() {
    List<DefectSuggestion> suggestions = DefectSuggestionFilter.suggestReplacements(security(),
        List.of(hitWithActions("a.example", isinChange(LocalDate.of(2021, 1, 4), "CH1111111111", null)),
            hitWithActions("b.example", isinChange(LocalDate.of(2020, 3, 2), "CH2222222222", null))),
        NOTHING_LOCAL, false, TODAY);

    assertThat(suggestions).extracting(s -> s.securityAction.isinNew()).containsExactly("CH2222222222", "CH1111111111");
  }

  @Test
  @DisplayName("An action this instance already recorded is not suggested, and then neither is an earlier end")
  void recordedActionIsLeftOut() {
    LocalDate date = LocalDate.of(2020, 3, 2);
    SecurityGtnetLookupDTO peer = hitWithActions("a.example", isinChange(date, "CH1111111111", null));
    peer.setActiveToDate(date);
    List<DefectSuggestion> suggestions = DefectSuggestionFilter.suggestReplacements(
        securityActiveTo(TODAY.plusYears(5)), List.of(peer),
        action -> action.identifies(SecurityActionType.ISIN_CHANGE, ISIN.toLowerCase(), date), false, TODAY);

    assertThat(suggestions).extracting(s -> s.kind).containsExactly(DefectSuggestionKind.ACTIVE_TO_DATE);
  }

  @Test
  @DisplayName("A suggested action suppresses the earlier active until date of the same lookup")
  void actionSuppressesActiveToDate() {
    LocalDate date = LocalDate.of(2020, 3, 2);
    List<DefectSuggestion> suggestions = DefectSuggestionFilter.suggestReplacements(
        securityActiveTo(TODAY.plusYears(5)),
        List.of(hitWithActions("a.example", isinChange(date, "CH1111111111", null)),
            hitEndingOn("b.example", LocalDate.of(2019, 11, 29))),
        NOTHING_LOCAL, false, TODAY);

    assertThat(suggestions).extracting(s -> s.kind).containsExactly(DefectSuggestionKind.SECURITY_ACTION);
  }

  @Test
  @DisplayName("Only an end before today and before the own end is suggested, one suggestion per date")
  void activeToDate() {
    LocalDate pastEnd = LocalDate.of(2019, 11, 29);
    List<DefectSuggestion> suggestions = DefectSuggestionFilter.suggestReplacements(
        securityActiveTo(LocalDate.of(2036, 1, 1)),
        List.of(hitEndingOn("a.example", pastEnd), hitEndingOn("b.example", pastEnd),
            hitEndingOn("c.example", TODAY.plusDays(1)), hitEndingOn("d.example", LocalDate.of(2018, 6, 1))),
        NOTHING_LOCAL, false, TODAY);

    assertThat(suggestions).extracting(s -> s.activeToDate).containsExactly(LocalDate.of(2018, 6, 1), pastEnd);
    assertThat(suggestions.get(1).sourceDomains).containsExactly("a.example", "b.example");
    assertThat(DefectSuggestionFilter.suggestReplacements(securityActiveTo(LocalDate.of(2015, 1, 1)),
        List.of(hitEndingOn("a.example", pastEnd)), NOTHING_LOCAL, false, TODAY)).isEmpty();
  }

  @Test
  @DisplayName("Actions of another instrument found by ticker are ignored")
  void actionsOfOtherInstrumentAreIgnored() {
    SecurityGtnetLookupDTO other = hitWithActions("a.example",
        isinChange(LocalDate.of(2020, 3, 2), "CH1111111111", null));
    other.setIsin("US0000000001");
    assertThat(DefectSuggestionFilter.suggestReplacements(security(), List.of(other), NOTHING_LOCAL, false, TODAY))
        .isEmpty();
  }
}
