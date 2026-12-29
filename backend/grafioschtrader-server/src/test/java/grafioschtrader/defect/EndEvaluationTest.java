package grafioschtrader.defect;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.defect.EndEvaluation.StatedEnd;
import grafioschtrader.gtnet.PeerListing;

/** Which ends of other instances are offered, and which of them GT recommends. */
class EndEvaluationTest {

  private static final LocalDate TODAY = LocalDate.of(2026, 12, 27);
  private static final LocalDate ENDED = LocalDate.of(2019, 4, 30);
  private static final LocalDate ACTIVE = LocalDate.of(2036, 1, 1);

  @Test
  @DisplayName("Equal ends are one option with all instances, active and future ones say nothing")
  void equalEnds() {
    List<PeerListing> peers = List.of(peer("two", ENDED, null), peer("one", ENDED, ENDED), peer("three", ACTIVE, null),
        peer("four", TODAY, null));
    assertThat(evaluate(peers, ownLastPrice(null), null, false))
        .containsExactly(new EndOption(ENDED, false, List.of("one", "two"), null));
  }

  @Test
  @DisplayName("An own price two days later moves the end, one a month later speaks against it")
  void ownPriceAfterTheEnd() {
    List<PeerListing> peers = List.of(peer("one", ENDED, null));
    assertThat(evaluate(peers, ownLastPrice(ENDED.plusDays(2)), null, false))
        .containsExactly(new EndOption(ENDED.plusDays(2), false, List.of("one"), null));
    assertThat(evaluate(peers, ownLastPrice(ENDED.plusDays(30)), null, false)).singleElement()
        .satisfies(option -> assertThat(option.problem()).isEqualTo(EndProblem.END_LATER_PRICES));
  }

  @Test
  @DisplayName("A later price of another instance or of a usable connector speaks against the end")
  void tradedElsewhere() {
    List<PeerListing> traded = List.of(peer("one", ENDED, null), peer("two", ACTIVE, TODAY.minusDays(3)));
    assertThat(evaluate(traded, ownLastPrice(null), null, false)).extracting(EndOption::problem)
        .containsExactly(EndProblem.END_LATER_PRICES);

    List<PeerListing> ended = List.of(peer("one", ENDED, null));
    assertThat(evaluate(ended, ownLastPrice(null), List.of(connector(TODAY.minusDays(3), null)), false))
        .extracting(EndOption::problem).containsExactly(EndProblem.END_LATER_PRICES);
    assertThat(evaluate(ended, ownLastPrice(null),
        List.of(connector(TODAY.minusDays(3), ConnectorOptionProblem.values()[0])), false))
            .extracting(EndOption::problem).containsOnlyNulls();
  }

  @Test
  @DisplayName("Different ends stay separate, the latest first, unless the own last price makes them the same day")
  void differentEnds() {
    List<PeerListing> peers = List.of(peer("one", ENDED, null), peer("two", ENDED.plusDays(3), null));
    List<EndOption> options = evaluate(peers, ownLastPrice(null), null, false);
    assertThat(options).extracting(EndOption::activeToDate).containsExactly(ENDED.plusDays(3), ENDED);
    assertThat(options).extracting(EndOption::problem).containsOnly(EndProblem.END_DIFFERENT_DATES);
    assertThat(EndOption.isRecommended(options)).isFalse();

    assertThat(evaluate(peers, ownLastPrice(ENDED.plusDays(4)), null, false))
        .containsExactly(new EndOption(ENDED.plusDays(4), false, List.of("one", "two"), null));
  }

  @Test
  @DisplayName("An open hint withdraws the recommendation, a recorded successor the end of all instances")
  void missingAction() {
    List<PeerListing> peers = List.of(peer("one", ENDED, null));
    assertThat(evaluate(peers, ownLastPrice(null), null, true)).extracting(EndOption::problem)
        .containsExactly(EndProblem.END_OPEN_HINT);
    assertThat(EndEvaluation.statedBy(List.of(peer("one", ENDED, null),
        new PeerListing("two", ENDED, null, true, null, null, null, null, null, null)), TODAY)).isEmpty();
  }

  private static List<EndOption> evaluate(List<PeerListing> peers,
      Function<LocalDate, Optional<LocalDate>> ownLastPrice, List<ConnectorOption> history, boolean openHint) {
    List<StatedEnd> stated = EndEvaluation.statedBy(peers, TODAY);
    return EndEvaluation.evaluate(stated, false, ownLastPrice, peers, history, openHint);
  }

  private static Function<LocalDate, Optional<LocalDate>> ownLastPrice(LocalDate price) {
    return end -> Optional.of(price == null || price.isBefore(end) ? end : price);
  }

  private static PeerListing peer(String domain, LocalDate activeToDate, LocalDate lastPrice) {
    return new PeerListing(domain, activeToDate, lastPrice, false, null, null, null, null, null, null);
  }

  private static ConnectorOption connector(LocalDate lastDate, ConnectorOptionProblem problem) {
    return new ConnectorOption("c", "c", null, lastDate.minusYears(1), lastDate, 10.0, 0, true, 60, 0.0, true, problem,
        List.of(), null, null, null);
  }
}
