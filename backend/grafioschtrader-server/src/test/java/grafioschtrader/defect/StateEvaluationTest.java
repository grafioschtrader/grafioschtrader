package grafioschtrader.defect;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.defect.ConnectorCorrection.NewConnector;
import grafioschtrader.defect.ConnectorCorrection.NewListing;
import grafioschtrader.defect.ConnectorCorrection.NoPriceData;
import grafioschtrader.defect.ConnectorProposalResult.Unanswered;
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.PeerListing;
import grafioschtrader.gtnet.PeerListing.PeerFeed;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.FeedUse;
import grafioschtrader.types.DistributionFrequency;
import jakarta.validation.Validation;
import tools.jackson.databind.json.JsonMapper;

/** What the statements of other instances about a security offer, and what of it GT recommends. */
class StateEvaluationTest {

  private static final LocalDate TODAY = LocalDate.of(2026, 12, 29);
  private static final LocalDate SILENT = LocalDate.of(2026, 6, 8);
  private static final Unanswered ONE_HISTORY = new Unanswered(1, 0, 0, 0);

  // ---- without price data

  @Test
  @DisplayName("A marking is recommended when the last own price is of the stated day or the days before")
  void noPriceConfirmed() {
    ConnectorProposalResult result = history(List.of(), Unanswered.NONE, marked("one", SILENT, null, null));
    assertThat(noPrice(result, SILENT.minusDays(1))).containsExactly((NoPriceProblem) null);
    assertThat(noPrice(result, SILENT)).containsExactly((NoPriceProblem) null);
    assertThat(noPrice(result, SILENT.minusDays(EndEvaluation.TOLERANCE_DAYS))).containsExactly((NoPriceProblem) null);
    assertThat(noPrice(result, SILENT.minusDays(EndEvaluation.TOLERANCE_DAYS + 1)))
        .containsExactly(NoPriceProblem.NO_PRICE_DIFFERENT_DATES);
  }

  @Test
  @DisplayName("A later price, a missing answer and different days speak against it, the most serious one is stated")
  void noPriceProblems() {
    PeerListing one = marked("one", SILENT, null, null);
    assertThat(noPrice(history(List.of(), ONE_HISTORY, one), SILENT.plusDays(1)))
        .containsExactly(NoPriceProblem.NO_PRICE_LATER_PRICES);
    assertThat(noPrice(history(List.of(), Unanswered.NONE, one, marked("two", null, null, SILENT.plusDays(9))), SILENT))
        .containsExactly(NoPriceProblem.NO_PRICE_LATER_PRICES);
    assertThat(noPrice(history(List.of(), ONE_HISTORY, one, marked("two", SILENT.minusDays(2), null, null)),
        SILENT.minusDays(2))).containsOnly(NoPriceProblem.NO_PRICE_DIFFERENT_DATES).hasSize(2);
    assertThat(noPrice(history(List.of(), ONE_HISTORY, one), SILENT))
        .containsExactly(NoPriceProblem.NO_PRICE_SEARCH_INCOMPLETE);
    assertThat(noPrice(history(List.of(), new Unanswered(0, 0, 0, 1), one), SILENT))
        .containsExactly(NoPriceProblem.NO_PRICE_SEARCH_INCOMPLETE);
  }

  @Test
  @DisplayName("Nothing is offered while a source delivers, an instance ended or replaced it, or no history was searched")
  void noPriceNotOffered() {
    PeerListing one = marked("one", SILENT, null, null);
    assertThat(
        noPrice(history(List.of(option(SILENT, ConnectorOptionProblem.CONNECTOR_OUTDATED, true)), Unanswered.NONE, one),
            SILENT)).hasSize(1);
    assertThat(noPrice(
        history(List.of(option(TODAY, ConnectorOptionProblem.CONNECTOR_DEVIATING, false)), Unanswered.NONE, one),
        SILENT)).isEmpty();
    assertThat(noPrice(history(List.of(option(TODAY, null, false)), Unanswered.NONE, one), SILENT)).isEmpty();
    assertThat(noPrice(history(null, Unanswered.NONE, one), SILENT)).isEmpty();
    assertThat(noPrice(history(List.of(), Unanswered.NONE, marked("one", null, SILENT, null)), SILENT)).isEmpty();
    PeerListing ended = new PeerListing("two", SILENT, null, false, null, null, null, null, null, null);
    assertThat(noPrice(history(List.of(), Unanswered.NONE, one, ended), SILENT)).isEmpty();
    PeerListing replaced = new PeerListing("two", null, null, true, null, null, null, null, null, null);
    assertThat(noPrice(history(List.of(), Unanswered.NONE, one, replaced), SILENT)).isEmpty();
  }

  @Test
  @DisplayName("The day without trading is offered only when all instances that marked the security agree")
  void noTradingSince() {
    PeerListing one = marked("one", SILENT, TODAY, null);
    assertThat(NoPriceEvaluation.evaluate(history(List.of(), Unanswered.NONE, one), SILENT, TODAY))
        .containsExactly(new NoPriceOption(SILENT, TODAY, List.of("one"), null));
    assertThat(NoPriceEvaluation.evaluate(history(List.of(), Unanswered.NONE, one, marked("two", SILENT, null, null)),
        SILENT, TODAY)).containsExactly(new NoPriceOption(SILENT, null, List.of("one", "two"), null));
  }

  // ---- another stock exchange

  @Test
  @DisplayName("One confirmed exchange is recommended; a third one, a missing answer or no confirmation prevents it")
  void listings() {
    ConnectorOption confirmed = option(TODAY, null, true);
    assertThat(listing(confirmed, Unanswered.NONE, at("one", "XFRA"))).isNull();
    assertThat(listing(confirmed, Unanswered.NONE, at("one", "XFRA"), at("two", "XETR"))).isNull();
    assertThat(listing(confirmed, Unanswered.NONE, at("one", "XFRA"), at("two", "XBER")))
        .isEqualTo(ListingProblem.LISTING_DIFFERENT_MICS);
    assertThat(listing(option(TODAY, null, false), Unanswered.NONE, at("one", "XFRA")))
        .isEqualTo(ListingProblem.LISTING_UNCONFIRMED);
    assertThat(listing(confirmed, ONE_HISTORY, at("one", "XFRA"))).isEqualTo(ListingProblem.LISTING_SEARCH_INCOMPLETE);
    assertThat(
        listing(option(TODAY, ConnectorOptionProblem.CONNECTOR_DEVIATING, false), Unanswered.NONE, at("one", "XFRA")))
            .isEqualTo(ListingProblem.LISTING_DEVIATING);
  }

  @Test
  @DisplayName("With working closing prices an exchange is recommended only for the address they already come from")
  void listingForIntradayOnly() {
    Security security = new Security();
    security.setIdConnectorHistory("c");
    security.setUrlHistoryExtend("OSR.HM");
    SearchBase base = SearchBase.of(security, TODAY);
    assertThat(intradayOnly(at("OSR.HM", true), base)).isNull();
    assertThat(intradayOnly(at("OSR.DE", true), base)).isEqualTo(ListingProblem.LISTING_PRESENT_DELIVERS);
    assertThat(intradayOnly(at("OSR.DE", false), base)).isEqualTo(ListingProblem.LISTING_UNCONFIRMED);
    assertThat(intradayOnly(at("OSR.HM", true), null)).isEqualTo(ListingProblem.LISTING_PRESENT_DELIVERS);
  }

  @Test
  @DisplayName("Working closing prices keep their connector on the other exchange, which must deliver intraday as well")
  void optionAtExchange() {
    List<PeerListing> peers = List.of(at("one", "HAMA"), at("two", "XETR"));
    ConnectorOption other = at("OTHER", true);
    ConnectorOption present = at("OSR.HM", true);
    NewConnector delivering = new NewConnector("c", "OSR.HM");
    assertThat(ListingEvaluation.optionAt("HAMA", "Hamburg", List.of(other, present), List.of(present), peers, null))
        .get().satisfies(option -> {
          assertThat(option.history()).isSameAs(other);
          assertThat(option.sourceDomains()).containsExactly("one");
        });
    assertThat(
        ListingEvaluation.optionAt("HAMA", "Hamburg", List.of(other, present), List.of(present), peers, delivering))
            .get().extracting(ListingOption::history).isSameAs(present);
    assertThat(ListingEvaluation.optionAt("HAMA", "Hamburg", List.of(present), List.of(), peers, delivering)).isEmpty();
    assertThat(ListingEvaluation.optionAt("HAMA", "Hamburg", List.of(present), List.of(), peers, null)).get()
        .extracting(ListingOption::intraday).isNull();

    ConnectorOption deviating = option(TODAY, ConnectorOptionProblem.CONNECTOR_DEVIATING, false);
    assertThat(ListingEvaluation.optionAt("HAMA", "Hamburg", List.of(deviating), List.of(present), peers, null)).get()
        .extracting(ListingOption::history).isSameAs(deviating);
    assertThat(ListingEvaluation.optionAt("HAMA", "Hamburg", List.of(deviating), List.of(present), peers, delivering))
        .isEmpty();
  }

  @Test
  @DisplayName("An exchange that is not recorded here is a hint that cannot be chosen and never recommended")
  void unknownExchange() {
    ListingOption unknown = new ListingOption("HAMA", "Hamburg", null, null, List.of("one"), null);
    ConnectorProposalResult result = new ConnectorProposalResult(List.of(), null, null, List.of(at("one", "HAMA")),
        List.of(unknown), Unanswered.NONE, null);
    List<ListingOption> options = ListingEvaluation.evaluate(result, "XETR");
    assertThat(options).singleElement().satisfies(option -> {
      assertThat(option.problem()).isEqualTo(ListingProblem.LISTING_UNKNOWN_EXCHANGE);
      assertThat(option.isSelectable()).isFalse();
    });
    assertThat(ListingOption.isRecommended(options)).isFalse();

    assertThat(ListingEvaluation.isTradedAt(at("one", "HAMA"), "HAMA", TODAY)).isTrue();
    assertThat(ListingEvaluation.isTradedAt(at("one", "XETR"), "HAMA", TODAY)).isFalse();
    List<PeerFeed> feeds = List.of(new PeerFeed(FeedUse.HISTORY, null, "X", false));
    assertThat(ListingEvaluation
        .isTradedAt(new PeerListing("one", SILENT, null, false, null, "HAMA", null, null, null, feeds), "HAMA", TODAY))
            .isFalse();
    assertThat(ListingEvaluation
        .isTradedAt(new PeerListing("one", null, null, false, null, "HAMA", null, SILENT, null, feeds), "HAMA", TODAY))
            .isFalse();
    assertThat(ListingEvaluation.isTradedAt(new PeerListing("one", null, null, false, null, "HAMA", null, null, null,
        List.of(new PeerFeed(FeedUse.HISTORY, null, "X", true))), "HAMA", TODAY)).isFalse();
  }

  // ---- distribution frequency

  @Test
  @DisplayName("No distribution is offered only without one in two years, and recommended only without contradiction")
  void frequencies() {
    PeerListing none = distributing("one", DistributionFrequency.DF_NONE);
    PeerListing yearly = distributing("two", DistributionFrequency.DF_YEAR);
    assertThat(frequency(List.of(), Unanswered.NONE, null, none)).containsExactly("DF_NONE true");
    assertThat(frequency(List.of(), Unanswered.NONE, TODAY.minusMonths(25), none)).containsExactly("DF_NONE true");
    assertThat(frequency(List.of(), Unanswered.NONE, TODAY.minusMonths(11), none)).isEmpty();
    assertThat(frequency(List.of(option(TODAY.minusMonths(3), null, true)), Unanswered.NONE, null, none)).isEmpty();
    assertThat(frequency(List.of(), new Unanswered(0, 0, 1, 0), null, none)).containsExactly("DF_NONE false");
    assertThat(frequency(List.of(), Unanswered.NONE, null, none, yearly)).containsExactly("DF_NONE false",
        "DF_YEAR false");
    assertThat(frequency(List.of(), Unanswered.NONE, null, distributing("one", DistributionFrequency.DF_QUARTERLY)))
        .as("the present one").isEmpty();
  }

  // ---- stored result and correction

  @Test
  @DisplayName("A result stored before the new values were recorded still offers its connectors, but nothing new")
  void olderResult() {
    ConnectorProposalResult result = JsonMapper.builder().build().readValue("""
        {"history":[],"intraday":null,"dividend":null,
         "peers":[{"domain":"one","activeToDate":"2020-01-31","lastPriceDate":null,"replaced":false}]}""",
        ConnectorProposalResult.class);
    assertThat(result.peers().getFirst().activeToDate()).isEqualTo(LocalDate.of(2020, 1, 31));
    assertThat(result.peers().getFirst().feeds()).isEmpty();
    assertThat(result.base()).isNull();
    assertThat(result.listings()).isEmpty();
    assertThat(result.unanswered()).isEqualTo(Unanswered.NONE);
  }

  @Test
  @DisplayName("The base of a search is lost with another connector, currency or frequency and with a newer price")
  void searchBase() {
    Security security = new Security();
    security.setCurrency("EUR");
    security.setIdConnectorHistory("gt.datafeed.xetra");
    security.setUrlHistoryExtend("");
    SearchBase base = SearchBase.of(security, SILENT);
    assertThat(base.isUnchanged(security, SILENT)).isTrue();
    assertThat(base.isUnchanged(security, SILENT.plusDays(1))).isFalse();
    assertThat(SearchBase.of(security, null).isUnchanged(security, SILENT)).isFalse();
    security.setDistributionFrequency(DistributionFrequency.DF_YEAR);
    assertThat(base.isUnchanged(security, SILENT)).isFalse();
  }

  @Test
  @DisplayName("Only the documented parts of a correction can be saved together")
  void combinations() {
    NewConnector connector = new NewConnector("gt.datafeed.xetra", null);
    NewListing listing = new NewListing("XFRA", connector, null);
    NoPriceData noPrice = new NoPriceData(SILENT, null);
    DistributionFrequency yearly = DistributionFrequency.DF_YEAR;
    assertThat(isValid(null, connector, TODAY, null, null, null)).isFalse();
    assertThat(isValid(null, null, TODAY, null, null, null)).isTrue();
    assertThat(isValid(null, null, TODAY, null, noPrice, null)).isFalse();
    assertThat(isValid(null, connector, null, listing, null, yearly)).isTrue();
    assertThat(isValid(connector, null, null, listing, null, null)).isFalse();
    assertThat(isValid(null, connector, null, null, noPrice, yearly)).isTrue();
    assertThat(isValid(null, null, null, listing, noPrice, null)).isFalse();
    assertThat(isValid(connector, connector, null, null, null, yearly)).isTrue();
    assertThat(isValid(null, connector, null, null, null, DistributionFrequency.DF_NONE)).isFalse();
    assertThat(isValid(null, null, null, new NewListing("XFRA", null, null), null, null)).isFalse();
    assertThat(isValid(null, null, null, null, new NoPriceData(null, SILENT), null)).isFalse();
  }

  private static boolean isValid(NewConnector history, NewConnector dividend, LocalDate end, NewListing listing,
      NoPriceData noPrice, DistributionFrequency frequency) {
    try (var factory = Validation.byDefaultProvider().configure()
        .messageInterpolator(new org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator())
        .buildValidatorFactory()) {
      return factory.getValidator()
          .validate(new ConnectorCorrection(1, history, null, dividend, end, listing, noPrice, frequency)).isEmpty();
    }
  }

  private static List<NoPriceProblem> noPrice(ConnectorProposalResult result, LocalDate lastPrice) {
    return NoPriceEvaluation.evaluate(result, lastPrice, TODAY).stream().map(NoPriceOption::problem).toList();
  }

  private static ListingProblem listing(ConnectorOption history, Unanswered unanswered, PeerListing... peers) {
    ListingOption option = new ListingOption("XFRA", "Frankfurt", history, null, List.of("one"), null);
    ConnectorProposalResult result = new ConnectorProposalResult(List.of(), null, null, Arrays.asList(peers),
        List.of(option), unanswered, null);
    return ListingEvaluation.evaluate(result, "XETR").getFirst().problem();
  }

  /** The judgement of Hamburg when only the intraday connector of a security on Xetra is defective. */
  private static ListingProblem intradayOnly(ConnectorOption history, SearchBase base) {
    ListingOption option = new ListingOption("HAMA", "Hamburg", history, history, List.of("one"), null);
    ConnectorProposalResult result = new ConnectorProposalResult(null, List.of(), null,
        List.of(at("one", "HAMA"), at("two", "XETR")), List.of(option), Unanswered.NONE, base);
    return ListingEvaluation.evaluate(result, "XETR").getFirst().problem();
  }

  private static List<String> frequency(List<ConnectorOption> dividend, Unanswered unanswered, LocalDate lastDividend,
      PeerListing... peers) {
    ConnectorProposalResult result = new ConnectorProposalResult(null, null, dividend, Arrays.asList(peers), null,
        unanswered, null);
    return FrequencyEvaluation.evaluate(result, DistributionFrequency.DF_QUARTERLY, lastDividend, TODAY).stream()
        .map(option -> option.frequency() + " " + option.recommended()).toList();
  }

  private static ConnectorProposalResult history(List<ConnectorOption> history, Unanswered unanswered,
      PeerListing... peers) {
    return new ConnectorProposalResult(history, null, null, Arrays.asList(peers), null, unanswered, null);
  }

  private static PeerListing marked(String domain, LocalDate noData, LocalDate noTrading, LocalDate lastPrice) {
    return new PeerListing(domain, null, lastPrice, false, lastPrice == null ? null : true, "XETR", null, noData,
        noTrading, null);
  }

  private static PeerListing at(String domain, String mic) {
    return new PeerListing(domain, null, null, false, null, mic, null, null, null,
        List.of(new PeerFeed(FeedUse.HISTORY, null, "X", false)));
  }

  private static PeerListing distributing(String domain, DistributionFrequency frequency) {
    return new PeerListing(domain, null, null, false, null, null, frequency, null, null, null);
  }

  private static ConnectorOption at(String urlExtension, boolean confirmed) {
    return new ConnectorOption("c", "c", urlExtension, TODAY.minusYears(1), TODAY, 10.0, 0, true, 60, 0.0, confirmed,
        null, List.of(), null, null, null);
  }

  private static ConnectorOption option(LocalDate lastDate, ConnectorOptionProblem problem, boolean confirmed) {
    return new ConnectorOption("c", "c", null, lastDate.minusYears(1), lastDate, 10.0, 0, true, 60, 0.0, confirmed,
        problem, List.of(), null, null, null);
  }
}
