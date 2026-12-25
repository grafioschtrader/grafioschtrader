package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.service.AlgoHistoricalValuationService.Predecessor;
import grafioschtrader.service.AlgoReplayInputs.ReplayAction;
import grafioschtrader.service.AlgoReplayInputs.ReplayReason;
import grafioschtrader.types.SecurityActionType;

@DisplayName("The valid security of an instrument over its ISIN changes")
class AlgoReplayInstrumentLineTest {

  private static final LocalDate OPENING = LocalDate.of(2024, 1, 2);
  private static final LocalDate FIRST = LocalDate.of(2024, 3, 1);
  private static final LocalDate SECOND = LocalDate.of(2024, 6, 3);

  private static ReplayAction change(int id, LocalDate date, int old, int successor, boolean bookable) {
    return new ReplayAction(id, SecurityActionType.ISIN_CHANGE, date, old, successor, 10, 1, false, null, null, 5.0, 50.0,
        date, List.of(), List.of(), true, bookable ? null : new ReplayReason("no.price", List.of()));
  }

  @Test
  @DisplayName("Every security of a chain names the one valid on the day")
  void chain() {
    var line = new AlgoReplayInstrumentLine(List.of(change(2, SECOND, 2, 3, true), change(1, FIRST, 1, 2, true)),
        OPENING, Set.of());
    for (int named : new int[] { 1, 2, 3 }) {
      assertThat(line.current(named, FIRST.minusDays(1))).isEqualTo(1);
      assertThat(line.current(named, FIRST)).isEqualTo(2);
      assertThat(line.current(named, SECOND.minusDays(1))).isEqualTo(2);
      assertThat(line.current(named, SECOND)).isEqualTo(3);
      assertThat(line.key(named)).isEqualTo(3);
    }
    assertThat(line.current(9, SECOND)).as("outside every line").isEqualTo(9);
    assertThat(line.replacedOn(1)).isEqualTo(FIRST);
    assertThat(line.replacedOn(3)).isNull();
    assertThat(line.predecessors(3, SECOND)).containsExactly(new Predecessor(2, SECOND, 0.1),
        new Predecessor(1, FIRST, 0.1));
    assertThat(line.predecessors(3, SECOND.minusDays(1))).isEmpty();
    assertThat(line.orderRatio(1, 3)).isEqualTo(0.01);
    assertThat(line.orderRatio(3, 1)).isEqualTo(100);
    assertThat(line.orderRatio(2, 2)).isEqualTo(1);
  }

  @Test
  @DisplayName("An ISIN change of the period that cannot be booked does not switch")
  void unbookable() {
    var line = new AlgoReplayInstrumentLine(List.of(change(1, FIRST, 1, 2, false)), OPENING, Set.of());
    assertThat(line.current(1, SECOND)).isEqualTo(1);
    assertThat(line.current(2, SECOND)).isEqualTo(2);
  }

  @Test
  @DisplayName("An earlier ISIN change counts as carried out unless the opening still holds the old security")
  void beforeTheOpening() {
    var earlier = List.of(change(1, OPENING.minusDays(9), 1, 2, true), change(2, SECOND, 2, 3, true));
    var carriedOut = new AlgoReplayInstrumentLine(earlier, OPENING, Set.of());
    assertThat(carriedOut.current(1, OPENING)).isEqualTo(2);
    assertThat(carriedOut.current(1, SECOND)).isEqualTo(3);
    var lacking = new AlgoReplayInstrumentLine(earlier.subList(0, 1), OPENING, Set.of(1));
    assertThat(lacking.current(1, SECOND)).isEqualTo(1);
    assertThat(lacking.current(2, SECOND)).as("the old security stands for its successor").isEqualTo(1);
    assertThat(lacking.orderRatio(2, 1)).isEqualTo(10);
  }
}
