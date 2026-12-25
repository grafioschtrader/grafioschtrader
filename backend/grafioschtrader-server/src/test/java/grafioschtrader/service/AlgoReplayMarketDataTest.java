package grafioschtrader.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Limit;

import grafioschtrader.entities.Historyquote;
import grafioschtrader.repository.AlgoTradingRepository;

/**
 * The no-look-ahead guarantee of a replay, as a property of the class rather than of the code that uses it.
 *
 * <p>
 * A decision engine asks for the history "through" a day and trusts what it gets. These tests assert that no request,
 * however it is phrased, can be answered with an observation of a later day - which is what makes a replayed result
 * mean anything at all.
 * </p>
 */
class AlgoReplayMarketDataTest {

  @Test
  void signalHistoryKeepsItsOwnLongerWindowAndNeverExposesAFutureRow() {
    var descending = new ArrayList<Historyquote>();
    LocalDate start = LocalDate.of(2010, 1, 1);
    LocalDate end = start.plusDays(2700);
    for (int i = 2700; i >= 0; i--)
      descending.add(new Historyquote(i + 1, start.plusDays(i), i + 1));
    when(repository.signalHistory(eq(7), eq(end), any(Limit.class))).thenReturn(descending);
    when(repository.history(eq(7), eq(end), any(Limit.class))).thenReturn(descending);
    var market = new AlgoReplayMarketData(repository, start.plusDays(2500), end);
    var early = market.signalHistory(7, start.plusDays(2500));
    assertEquals(2501, early.size());
    assertEquals(start.plusDays(2500), early.getLast().getDate());
    assertEquals(2600, market.signalHistory(7, end).size());
    assertEquals(1200, market.history(7, end).size());
    assertThrows(IllegalArgumentException.class, () -> market.signalHistory(7, end.plusDays(1)));
  }

  private static final LocalDate START = LocalDate.of(2026, 1, 1);
  private static final LocalDate END = START.plusDays(9);

  private final AlgoTradingRepository repository = mock(AlgoTradingRepository.class);

  @Test
  void volumeUsesLatestVisibleObservationEvenWhenItsVolumeIsMissing() {
    Historyquote first = new Historyquote(1, START, 100);
    first.setVolume(100L);
    Historyquote missing = new Historyquote(2, START.plusDays(1), 101);
    Historyquote future = new Historyquote(3, START.plusDays(2), 102);
    future.setVolume(999L);
    when(repository.history(eq(7), any(LocalDate.class), any(Limit.class))).thenReturn(List.of(future, missing, first));
    var market = new AlgoReplayMarketData(repository, START, END);
    assertEquals(100L, market.volume(7, START));
    assertNull(market.volume(7, START.plusDays(1)));
    assertNull(market.volume(7, START.minusDays(1)));
    assertEquals(999L, market.volume(7, START.plusDays(3)));
  }

  @Test
  @DisplayName("Valuations of a replay take the splits captured with the run, without reading them again")
  void splitsComeFromTheCapturedInstrument() {
    var split = new AlgoReplayInputs.Split(START.plusDays(3), 1, 5);
    var withSplit = new AlgoReplayInputs.Instrument("CHF", null, null, null, null, null, false, null, null, null, null,
        List.of(), List.of(split), null, null);
    var withoutSplit = new AlgoReplayInputs.Instrument("CHF", null, null, null, null, null, false, null, null, null,
        null, List.of(), List.of(), null, null);
    var market = new AlgoReplayMarketData(repository, START, END);
    assertNull(market.splitMap(7), "without captured inputs the valuation reads the database");
    market.setInputs(new AlgoReplayInputs.Snapshot(3, false, false, 0, java.util.Map.of(), java.util.Map.of(),
        java.util.Map.of(7, withSplit, 8, withoutSplit), List.of()));

    var splits = market.splitMap(7).get(7);
    assertEquals(1, splits.size());
    assertEquals(START.plusDays(3), splits.getFirst().getSplitDate());
    assertEquals(5.0, splits.getFirst().getFactor());
    assertTrue(market.splitMap(8).isEmpty(), "an instrument without splits has none");
    assertNull(market.splitMap(9), "an instrument the snapshot does not know is read from the database");
    assertTrue(market.splitMap(7) == market.splitMap(7), "built once per run");
  }

  @Test
  @DisplayName("Prices are quoted in the share basis of the requested day, and the stored quotes stay as they are")
  void historyIsInTheShareBasisOfTheRequestedDay() {
    // A consolidation from 5 to 1 on the fourth day: 22.78 were paid before it, the stored close is adjusted to 113.90.
    LocalDate splitDate = START.plusDays(3);
    Historyquote before = new Historyquote(1, START.plusDays(2), 113.90);
    before.setOpen(110.0);
    before.setHigh(115.0);
    before.setVolume(200L);
    Historyquote after = new Historyquote(2, splitDate, 120.0);
    after.setVolume(300L);
    var descending = List.of(after, before);
    when(repository.history(eq(7), any(LocalDate.class), any(Limit.class))).thenReturn(descending);
    when(repository.signalHistory(eq(7), any(LocalDate.class), any(Limit.class))).thenReturn(descending);
    var instrument = new AlgoReplayInputs.Instrument("CHF", null, null, null, null, null, false, null, null, null, null,
        List.of(), List.of(new AlgoReplayInputs.Split(splitDate, 5, 1)), null, null);
    var market = new AlgoReplayMarketData(repository, START, END);
    market.setInputs(new AlgoReplayInputs.Snapshot(3, false, false, 0, java.util.Map.of(), java.util.Map.of(),
        java.util.Map.of(7, instrument), List.of()));

    for (int day : new int[] { 3, 2, 5, 2, 3 }) {
      LocalDate asOf = START.plusDays(day);
      double factor = day < 3 ? 0.2 : 1.0;
      for (var series : List.of(market.history(7, asOf), market.signalHistory(7, asOf))) {
        Historyquote first = series.getFirst();
        assertEquals(113.90 * factor, first.getClose(), 1e-9);
        assertEquals(110.0 * factor, first.getOpen(), 1e-9);
        assertEquals(115.0 * factor, first.getHigh(), 1e-9);
        assertNull(first.getLow());
        assertEquals(day < 3 ? 1000L : 200L, first.getVolume());
        assertEquals(START.plusDays(2), first.getDate());
      }
      assertEquals(day < 3 ? 1 : 2, market.history(7, asOf).size());
    }
    assertEquals(22.78, market.tradedClose(7, START.plusDays(2)), 1e-9);
    assertEquals(120.0, market.tradedClose(7, splitDate));
    assertEquals(113.90, market.close(7, START.plusDays(2)), "the stored close is what the valuation expects");
    assertEquals(113.90, market.exactClose(7, START.plusDays(2)));
    assertEquals(200L, market.volume(7, START.plusDays(2)));
    assertNull(market.tradedClose(7, START), "no observation, no price");
    assertEquals(113.90, before.getClose());
    assertEquals(110.0, before.getOpen());
    assertEquals(200L, before.getVolume());
  }

  @Test
  @DisplayName("An instrument the captured inputs do not know takes its splits from the database")
  void uncapturedInstrumentUsesStoredSplits() {
    quotes();
    when(repository.splits(7)).thenReturn(List.of(new grafioschtrader.entities.Securitysplit(7, START.plusDays(3), 1, 2,
        grafioschtrader.types.CreateType.ADD_MODIFIED_USER)));
    var market = new AlgoReplayMarketData(repository, START, END);
    assertEquals(204.0, market.tradedClose(7, START.plusDays(2)));
    assertEquals(103.0, market.tradedClose(7, START.plusDays(3)));
  }

  /** Ten consecutive days at 100, 101, ... as the repository delivers them: newest first. */
  private void quotes() {
    List<Historyquote> descending = new ArrayList<>();
    for (int day = 9; day >= 0; day--) {
      descending.add(new Historyquote(day + 1, START.plusDays(day), 100 + day));
    }
    when(repository.history(eq(7), any(LocalDate.class), any(Limit.class))).thenReturn(descending);
  }

  @Test
  @DisplayName("A day in the middle of the run sees its own close and everything before it, and nothing after")
  void historyEndsAtTheRequestedDay() {
    quotes();
    var market = new AlgoReplayMarketData(repository, START, END);

    List<Historyquote> history = market.history(7, START.plusDays(4));

    assertEquals(5, history.size(), "the opening day plus four");
    assertEquals(START, history.getFirst().getDate(), "ascending, oldest first");
    assertEquals(START.plusDays(4), history.getLast().getDate());
    assertTrue(history.stream().noneMatch(quote -> quote.getDate().isAfter(START.plusDays(4))));
  }

  @Test
  @DisplayName("A day before the first observation has no price rather than the first one available")
  void noPriceBeforeTheFirstObservation() {
    quotes();
    var market = new AlgoReplayMarketData(repository, START, END);

    assertNull(market.close(7, START.minusDays(1)));
    assertTrue(market.history(7, START.minusDays(1)).isEmpty());
  }

  @Test
  @DisplayName("Asking beyond the horizon of the run is refused instead of answered")
  void horizonIsAHardBound() {
    quotes();
    var market = new AlgoReplayMarketData(repository, START, START.plusDays(4));

    assertThrows(IllegalArgumentException.class, () -> market.history(7, START.plusDays(5)));
  }

}
