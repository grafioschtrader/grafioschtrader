package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.service.AlgoReplayActionInputs.Link;
import grafioschtrader.service.AlgoReplayInputs.ReplayAction;
import grafioschtrader.service.AlgoReplayInputs.ReplayAllotment;
import grafioschtrader.service.AlgoReplayInputs.ReplayRate;
import grafioschtrader.service.AlgoReplayInputs.ReplayReason;
import grafioschtrader.service.AlgoReplayInputs.Snapshot;
import grafioschtrader.types.SecurityActionType;

/** Which instruments the recorded security actions add to a replay, and how the actions are stored with it. */
class AlgoReplayActionInputsTest {

  private static final LocalDate OPENING = LocalDate.of(2024, 1, 2);
  private static final LocalDate LATER = OPENING.plusMonths(3);

  @Test
  @DisplayName("A predecessor joins whatever its date, a delivered instrument only by an action after the opening")
  void connectsPredecessorsAndDeliveredInstruments() {
    List<Link> links = List.of(link(SecurityActionType.ISIN_CHANGE, OPENING.minusYears(2), 1, 2),
        link(SecurityActionType.ISIN_CHANGE, LATER, 2, 3), link(SecurityActionType.SPIN_OFF, LATER, 3, 4, 5),
        link(SecurityActionType.MERGER, LATER, 5, 6), link(SecurityActionType.SPIN_OFF, OPENING, 3, 7),
        link(SecurityActionType.MERGER, LATER, 8, 3), link(SecurityActionType.MERGER, LATER, 6));

    // The merger 8 -> 3 is no other name of 3, and the spin-off of the opening date belongs to the opening ledger
    assertThat(AlgoReplayActionInputs.connected(List.of(3), links, OPENING)).containsExactly(1, 2, 3, 4, 5, 6);
    assertThat(AlgoReplayActionInputs.connected(List.of(), links, OPENING)).isEmpty();
  }

  @Test
  @DisplayName("A chain of deliveries is followed over ten steps")
  void followsAChainOverTenSteps() {
    List<Link> links = IntStream.range(0, 15)
        .mapToObj(i -> link(SecurityActionType.MERGER, LATER.plusDays(i), i, i + 1)).toList();

    assertThat(AlgoReplayActionInputs.connected(List.of(0), links, OPENING)).hasSize(11).contains(10)
        .doesNotContain(11);
  }

  @Test
  @DisplayName("Every action type survives the allocation, the fee models and the storage unchanged")
  void actionsSurviveTheSnapshot() {
    List<ReplayAction> actions = List.of(
        new ReplayAction(1, SecurityActionType.ISIN_CHANGE, LATER, 1, 2, 10, 1, true, 41.0, null, 40.5, 40.5,
            LATER.plusDays(2), List.of(), List.of(new ReplayRate("USD", "CHF", LATER, 9, 0.9)), true, null),
        new ReplayAction(2, SecurityActionType.SPIN_OFF, LATER, 2, null, null, null, false, null, null, 136.47, null,
            null, List.of(new ReplayAllotment(3, "USD", 4, 1, 137.71, LATER.plusDays(1))),
            List.of(new ReplayRate("USD", "USD", LATER, null, 1.0)), false, null),
        new ReplayAction(3, SecurityActionType.MERGER, LATER, 3, null, null, null, false, null, 26.79, null, null, null,
            List.of(), List.of(), true, new ReplayReason("gt.simulation.action.chain", List.of("Old"))));
    Snapshot snapshot = new Snapshot(AlgoReplayInputs.SNAPSHOT_VERSION, false, false, 0, Map.of(), Map.of(), Map.of(),
        List.of()).withActions(actions);

    Snapshot restored = AlgoReplayInputs
        .read(AlgoReplayInputs.write(snapshot.withAllocation(null).withFees(Map.of(), Map.of())));

    assertThat(restored.actionsOrEmpty()).isEqualTo(actions);
  }

  private static Link link(SecurityActionType type, LocalDate date, Integer idOld, Integer... delivered) {
    return new Link(type, date, idOld, List.of(delivered));
  }
}
