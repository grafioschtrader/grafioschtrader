package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.types.TransactionType;

/**
 * A round trip is classified as a win or a loss by what it realized, and the transaction costs left the account just as
 * the price difference did. A trip that only looks profitable before its two commissions must therefore not be counted
 * as a win.
 */
@DisplayName("Round trips of a historical replay")
class AlgoReplayRoundTripsTest {

  private static final Integer SECURITY = 42;
  private static final LocalDate OPENING = LocalDate.of(2020, 2, 6);

  @Test
  @DisplayName("A trip without costs realizes the plain price difference")
  void withoutCosts() {
    AlgoReplayRoundTrips trips = new AlgoReplayRoundTrips();
    trips.add(null, SECURITY, TransactionType.ACCUMULATE, 10, 100, null);
    trips.add(null, SECURITY, TransactionType.REDUCE, 10, 110, null);
    assertThat(trips.closedTrades()).singleElement().extracting(AlgoReplayMetrics.Trade::realizedGain).isEqualTo(100.0);
  }

  @Test
  @DisplayName("The cost of every fill is taken out of what the trip realized")
  void costsAreNetted() {
    AlgoReplayRoundTrips trips = new AlgoReplayRoundTrips();
    trips.add(null, SECURITY, TransactionType.ACCUMULATE, 10, 100, 15.0);
    trips.add(null, SECURITY, TransactionType.REDUCE, 10, 110, 15.0);
    assertThat(trips.closedTrades()).singleElement().extracting(AlgoReplayMetrics.Trade::realizedGain)
        .as("100 gross less the two commissions").isEqualTo(70.0);
  }

  @Test
  @DisplayName("Costs can turn a trip that was profitable on price alone into a loss")
  void costsCanTurnAWinIntoALoss() {
    AlgoReplayRoundTrips trips = new AlgoReplayRoundTrips();
    trips.add(null, SECURITY, TransactionType.ACCUMULATE, 10, 100, 30.0);
    trips.add(null, SECURITY, TransactionType.REDUCE, 10, 102, 30.0);
    assertThat(trips.closedTrades()).singleElement().extracting(AlgoReplayMetrics.Trade::realizedGain)
        .as("20 gross against 60 of commission").isEqualTo(-40.0);
  }

  @Test
  @DisplayName("Every fill of a lifecycle contributes its cost, not only the two that open and close it")
  void costOfEveryFillCounts() {
    AlgoReplayRoundTrips trips = new AlgoReplayRoundTrips();
    trips.add(null, SECURITY, TransactionType.ACCUMULATE, 10, 100, 10.0);
    trips.add(null, SECURITY, TransactionType.ACCUMULATE, 10, 90, 10.0);
    trips.add(null, SECURITY, TransactionType.REDUCE, 5, 95, 10.0);
    assertThat(trips.closedTrades()).as("the position is not flat yet").isEmpty();
    trips.add(null, SECURITY, TransactionType.REDUCE, 15, 105, 10.0);
    assertThat(trips.closedTrades()).singleElement().extracting(AlgoReplayMetrics.Trade::realizedGain)
        .as("-1000 -900 +475 +1575 less four commissions").isEqualTo(110.0);
  }

  @Test
  @DisplayName("A spin-off splits the result between parent and child and leaves every trade with its strategy")
  void spinOffSplitsTheResult() {
    Integer child = 43;
    AlgoReplayRoundTrips trips = new AlgoReplayRoundTrips();
    // The stored units of the last day are twice those of the action date, because the parent is split 1:2 later
    trips.useUnitBasis((security, date) -> SECURITY.equals(security) && date.isBefore(OPENING.plusDays(20)) ? 2 : 1);
    trips.open(null, SECURITY, 60, 90, OPENING);
    trips.open(7, SECURITY, 40, 90, OPENING);

    trips.spinOff(SECURITY, 25, OPENING.plusDays(5));
    trips.open(null, child, 100.0 / 3, 75, OPENING.plusDays(5));
    LocalDate afterSplit = OPENING.plusDays(30);
    trips.add(null, SECURITY, TransactionType.REDUCE, 120, 37.5, null, null, null, afterSplit);
    trips.add(7, SECURITY, TransactionType.REDUCE, 80, 37.5, null, null, null, afterSplit);
    trips.add(null, child, TransactionType.REDUCE, 100.0 / 3, 75, null, null, null, afterSplit);

    // Bought for 9000, parent sold for 7500 and child for 2500: 60 and 40 percent of the 1000 on the parent
    assertThat(trips.closedTrades()).extracting(trade -> Math.round(trade.realizedGain() * 1e6) / 1e6)
        .containsExactly(600.0, 400.0, 0.0);
  }

  @Test
  @DisplayName("An ISIN change continues a round trip on the successor, a later split of it included")
  void isinChangeContinuesTheTrade() {
    LocalDate change = OPENING.plusDays(10);
    LocalDate split = OPENING.plusDays(20);
    int successor = SECURITY + 1;
    AlgoReplayRoundTrips trips = new AlgoReplayRoundTrips();
    trips.useUnitBasis((id, date) -> id == successor && date.isBefore(split) ? 2 : 1);
    trips.open(7, SECURITY, 100, 10, OPENING);
    trips.isinChange(SECURITY, successor, 0.1, change);
    assertThat(trips.closedTrades()).as("the pair of the change is no trade").isEmpty();
    trips.add(7, successor, TransactionType.REDUCE, 20, 60, null, null, null, split.plusDays(1));
    assertThat(trips.closedTrades()).as("bought for 1000, 10 units became 20, sold for 1200").singleElement()
        .extracting(AlgoReplayMetrics.Trade::realizedGain).isEqualTo(200.0);
  }

  @Test
  @DisplayName("A merger closes every trade at the value received and opens the successor without a strategy")
  void mergerClosesTheTrades() {
    LocalDate date = OPENING.plusDays(10);
    int successor = SECURITY + 1;
    // 10.00 in cash and one successor share at 80.00 for two old units, a fraction is settled at 82.00
    var amounts = MergerLegs.amounts(101, 10, 0.5, 80, 82.0, 1, 1, 1, 2);
    assertThat(amounts.saleQuote()).isEqualTo(50);
    assertThat(amounts.sale()).isEqualTo(5050);
    AlgoReplayRoundTrips trips = new AlgoReplayRoundTrips();
    // The old security is split 1:2 after the merger, which changes nothing any more
    trips.useUnitBasis((id, day) -> SECURITY.equals(id) && day.isBefore(OPENING.plusDays(20)) ? 2 : 1);
    trips.open(null, SECURITY, 61, 40, OPENING);
    trips.open(7, SECURITY, 40, 45, OPENING);

    trips.merger(SECURITY, amounts.saleQuote(), date);
    trips.open(null, successor, amounts.successorUnits(), 80, date);
    trips.add(null, successor, TransactionType.REDUCE, amounts.fraction(), 82, null, null, null, date);
    assertThat(trips.closedTrades()).extracting(AlgoReplayMetrics.Trade::realizedGain)
        .containsExactlyInAnyOrder(610.0, 200.0);

    trips.add(null, successor, TransactionType.REDUCE, 50, 90, null, null, null, date.plusDays(1));
    assertThat(trips.closedTrades()).as("50 units with a gain of 10 and half a unit with a gain of 2").hasSize(3).last()
        .extracting(AlgoReplayMetrics.Trade::realizedGain).isEqualTo(501.0);
  }

  @Test
  @DisplayName("A position still open on the end date contributes no round trip at all")
  void openPositionIsNoTrip() {
    AlgoReplayRoundTrips trips = new AlgoReplayRoundTrips();
    trips.add(null, SECURITY, TransactionType.ACCUMULATE, 10, 100, 10.0);
    assertThat(trips.closedTrades()).isEmpty();
  }

  @Test
  @DisplayName("Selling a position held on the opening day closes a round trip measured from its opening value")
  void openingPositionIsContinued() {
    AlgoReplayRoundTrips trips = new AlgoReplayRoundTrips();
    trips.open(null, SECURITY, 300, 50, OPENING);
    trips.add(null, SECURITY, TransactionType.ACCUMULATE, 250, 40, 5.0, null, null, OPENING.plusDays(10));
    trips.add(null, SECURITY, TransactionType.REDUCE, 550, 60, 5.0, null, null, OPENING.plusDays(20));
    assertThat(trips.closedTrades()).singleElement().extracting(AlgoReplayMetrics.Trade::realizedGain)
        .as("-15000 -10000 +33000 less two commissions").isEqualTo(7990.0);
  }

  @Test
  @DisplayName("A split between the fills does not leave a closed position with a remainder")
  void splitBetweenFills() {
    LocalDate split = OPENING.plusDays(5);
    AlgoReplayRoundTrips trips = new AlgoReplayRoundTrips();
    trips.useUnitBasis((_, date) -> date.isBefore(split) ? 5 : 1);
    trips.open(null, SECURITY, 600, 100, OPENING);
    trips.add(null, SECURITY, TransactionType.REDUCE, 2000, 21, null, null, null, split);
    assertThat(trips.closedTrades()).as("1000 of 3000 units in the split basis remain").isEmpty();
    trips.add(null, SECURITY, TransactionType.REDUCE, 1000, 22, null, null, null, split.plusDays(1));
    assertThat(trips.closedTrades()).singleElement().extracting(AlgoReplayMetrics.Trade::realizedGain)
        .as("-60000 +42000 +22000").isEqualTo(4000.0);
  }

  @Test
  @DisplayName("An opening position that is never sold, or nothing held at all, closes no round trip")
  void openingPositionStillHeld() {
    AlgoReplayRoundTrips trips = new AlgoReplayRoundTrips();
    trips.open(null, SECURITY, 100, 50, OPENING);
    trips.open(null, SECURITY + 1, 0, 50, OPENING);
    trips.add(null, SECURITY, TransactionType.REDUCE, 40, 55, null, null, null, OPENING.plusDays(1));
    assertThat(trips.closedTrades()).isEmpty();
  }

  @Test
  @DisplayName("A strategy keeps a lifecycle of its own, and so does the rebalancing")
  void lifecyclesAreSeparate() {
    AlgoReplayRoundTrips trips = new AlgoReplayRoundTrips();
    trips.add(7, SECURITY, TransactionType.ACCUMULATE, 10, 100, 5.0);
    trips.add(null, SECURITY, TransactionType.ACCUMULATE, 10, 100, 5.0);
    assertThat(trips.closedTrades()).as("neither lifecycle returned to flat").isEmpty();
    trips.add(7, SECURITY, TransactionType.REDUCE, 10, 120, 5.0);
    assertThat(trips.closedTrades()).singleElement().extracting(AlgoReplayMetrics.Trade::realizedGain).isEqualTo(190.0);
  }
}
