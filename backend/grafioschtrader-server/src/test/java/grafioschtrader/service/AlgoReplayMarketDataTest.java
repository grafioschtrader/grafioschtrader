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

  /** GE Aerospace: 84.98 before the first spin-off, 175.36 before the second one. */
  private AlgoReplayMarketData parentOfTwoSpinOffs(boolean firstConvertible) {
    LocalDate first = LocalDate.of(2023, 1, 4);
    LocalDate second = LocalDate.of(2024, 4, 2);
    Historyquote early = new Historyquote(1, first.minusDays(1), 84.98);
    early.setVolume(500L);
    var descending = List.of(new Historyquote(4, second.plusDays(1), 140), new Historyquote(3, second, 136.47),
        new Historyquote(2, second.minusDays(1), 175.36), early);
    when(repository.history(eq(7), any(LocalDate.class), any(Limit.class))).thenReturn(descending);
    when(repository.signalHistory(eq(7), any(LocalDate.class), any(Limit.class))).thenReturn(descending);
    // Quotes of the child from trading before the issue, then its first close as an issued share
    when(repository.history(eq(9), any(LocalDate.class), any(Limit.class))).thenReturn(
        List.of(new Historyquote(6, second.plusDays(1), 137.71), new Historyquote(5, second.minusDays(3), 110)));
    var instrument = new AlgoReplayInputs.Instrument("USD", null, null, null, null, null, false, null, null, null, null,
        List.of(), List.of(), null, null);
    var childSplit = new AlgoReplayInputs.Instrument("USD", null, null, null, null, null, false, null, null, null, null,
        List.of(), List.of(new AlgoReplayInputs.Split(second.plusDays(9), 1, 2)), null, null);
    var market = new AlgoReplayMarketData(repository, first, second.plusDays(20));
    market.setInputs(new AlgoReplayInputs.Snapshot(AlgoReplayInputs.SNAPSHOT_VERSION, false, false, 0,
        java.util.Map.of(), java.util.Map.of(), java.util.Map.of(7, instrument, 9, childSplit), List.of())
            .withActions(List.of(spinOff(1, first, 70.20, firstConvertible, 8, 3, 60.098, first),
                spinOff(2, second, 136.47, true, 9, 4, 137.71, second.plusDays(1)))));
    return market;
  }

  private static AlgoReplayInputs.ReplayAction spinOff(int id, LocalDate date, double parentClose, boolean convertible,
      int idChild, int parentUnits, double childClose, LocalDate childCloseDate) {
    return new AlgoReplayInputs.ReplayAction(id, grafioschtrader.types.SecurityActionType.SPIN_OFF, date, 7, null, null,
        null, false, null, null, parentClose, null, null,
        List.of(new AlgoReplayInputs.ReplayAllotment(idChild, "USD", parentUnits, 1, childClose, childCloseDate)),
        List.of(), convertible, null);
  }

  @Test
  @DisplayName("A decision after a spin-off sees earlier parent quotes without the delivered value, one before it not")
  void spinOffConvertsEarlierQuotesOnlyFromTheActionDateOn() {
    var market = parentOfTwoSpinOffs(true);
    LocalDate second = LocalDate.of(2024, 4, 2);
    double firstFactor = 70.20 / (70.20 + 60.098 / 3);
    double secondFactor = 136.47 / (136.47 + 137.71 / 4);
    assertEquals(0.778, firstFactor, 5e-4);
    assertEquals(0.799, secondFactor, 5e-4);

    for (var after : List.of(market.history(7, second), market.signalHistory(7, second))) {
      assertEquals(84.98 * 0.621, after.getFirst().getClose(), 0.05);
      assertEquals(84.98 * firstFactor * secondFactor, after.getFirst().getClose(), 1e-9);
      assertEquals(500L, after.getFirst().getVolume(), "a spin-off changes no number of shares");
      assertEquals(175.36 * secondFactor, after.get(1).getClose(), 1e-9);
      assertEquals(136.47, after.getLast().getClose(), 1e-9);
    }
    var before = market.history(7, second.minusDays(1));
    assertEquals(84.98 * firstFactor, before.getFirst().getClose(), 1e-9);
    assertEquals(175.36, before.getLast().getClose(), 1e-9);
    assertEquals(84.98, market.history(7, LocalDate.of(2023, 1, 3)).getLast().getClose());
    assertEquals(secondFactor, market.actionPriceFactor(7, second.minusDays(1), second), 1e-12);
    assertEquals(1, market.actionPriceFactor(7, second, second.plusDays(1)));
    assertEquals(175.36, market.close(7, second.minusDays(1)), "the valuation keeps the stored close");
    assertTrue(market.takeUnconvertedReads().isEmpty());
    // The factor of the second one contains a child price of the next day
    assertTrue(market.conversionPending(7, second));
    assertTrue(!market.conversionPending(7, second.plusDays(1)) && !market.conversionPending(7, second.minusDays(1)));
  }

  private static final int OLD = 7;
  private static final int SUCCESSOR = 8;
  private static final LocalDate CHANGE = LocalDate.of(2024, 3, 1);

  /**
   * An ISIN change 10 : 1 at a price of 5 per old unit, with quotes of the successor from before the change.
   *
   * @param oldFactor  what the stored closes of the old security are multiplied with
   * @param contained  whether a split of the old security contains the conversion
   * @param oldSplits  splits of the old security
   * @param newSplits  splits of the successor
   * @param laterSteps further actions
   */
  private AlgoReplayMarketData isinChange(double oldFactor, boolean contained, List<AlgoReplayInputs.Split> oldSplits,
      List<AlgoReplayInputs.Split> newSplits, AlgoReplayInputs.ReplayAction... laterSteps) {
    Historyquote before = new Historyquote(2, CHANGE.minusDays(1), 4 * oldFactor);
    before.setVolume(Math.round(1000 / oldFactor));
    quotes(OLD, new Historyquote(3, CHANGE.plusDays(1), 99), before);
    quotes(SUCCESSOR, new Historyquote(6, CHANGE.plusDays(1), 55), new Historyquote(5, CHANGE.minusDays(1), 77),
        new Historyquote(4, CHANGE.minusDays(5), 33));
    var actions = new ArrayList<AlgoReplayInputs.ReplayAction>();
    actions.add(new AlgoReplayInputs.ReplayAction(1, grafioschtrader.types.SecurityActionType.ISIN_CHANGE, CHANGE, OLD,
        SUCCESSOR, 10, 1, contained, null, null, contained ? 50.0 : 5.0, 50.0, CHANGE.plusDays(1), List.of(), List.of(),
        true, null));
    actions.addAll(List.of(laterSteps));
    var market = new AlgoReplayMarketData(repository, CHANGE.minusDays(20), CHANGE.plusDays(40));
    market.setInputs(new AlgoReplayInputs.Snapshot(AlgoReplayInputs.SNAPSHOT_VERSION, false, false, 0,
        java.util.Map.of(), java.util.Map.of(),
        java.util.Map.of(OLD, instrument(oldSplits), SUCCESSOR, instrument(newSplits)), List.of())
            .withActions(actions));
    market.setInstrumentLine(new AlgoReplayInstrumentLine(actions, CHANGE.minusDays(20), List.of()), _ -> null);
    return market;
  }

  private void quotes(int id, Historyquote... descending) {
    when(repository.history(eq(id), any(LocalDate.class), any(Limit.class))).thenReturn(List.of(descending));
    when(repository.signalHistory(eq(id), any(LocalDate.class), any(Limit.class))).thenReturn(List.of(descending));
  }

  private static AlgoReplayInputs.Instrument instrument(List<AlgoReplayInputs.Split> splits) {
    return new AlgoReplayInputs.Instrument("USD", null, null, null, null, null, false, null, null, null, null,
        List.of(), splits, null, null);
  }

  @Test
  @DisplayName("After an ISIN change both securities answer with one series in units of the successor")
  void isinChangeJoinsTheSeries() {
    // The later split 1:2 of the successor is contained in its stored closes, so 55 were traded as 110.
    var split = new AlgoReplayInputs.Split(CHANGE.plusDays(10), 1, 2);
    var market = isinChange(1, false, List.of(), List.of(split));
    for (int id : new int[] { OLD, SUCCESSOR }) {
      var before = market.history(id, CHANGE.minusDays(1));
      assertEquals(4.0, before.getLast().getClose(), "nobody knew the change before its date");
      var after = market.signalHistory(id, CHANGE.plusDays(1));
      assertEquals(List.of(CHANGE.minusDays(5), CHANGE.minusDays(1), CHANGE.plusDays(1)),
          after.stream().map(Historyquote::getDate).toList(), "one quote per day");
      assertEquals(66.0, after.getFirst().getClose(), 1e-9, "own quotes of the successor before the old ones begin");
      assertEquals(40.0, after.get(1).getClose(), 1e-9);
      assertEquals(100L, after.get(1).getVolume());
      assertEquals(110.0, after.getLast().getClose(), 1e-9);
      var split2 = market.history(id, split.date());
      assertEquals(20.0, split2.get(1).getClose(), 1e-9);
      assertEquals(200L, split2.get(1).getVolume());
      assertEquals(2, market.history(id, CHANGE).size(), "the day of the change has no quote");
    }
    assertTrue(!market.hasEnded(OLD, CHANGE.minusDays(1)) && market.hasEnded(OLD, CHANGE));
    assertEquals(25.0, market.close(SUCCESSOR, CHANGE), "the price of the booking in the stored basis");
    assertNull(market.tradedClose(SUCCESSOR, CHANGE), "nobody can trade at it");
    assertEquals(CHANGE.plusDays(1), market.awaitedFirstClose(SUCCESSOR, CHANGE));
  }

  @Test
  @DisplayName("A merger ends the series of the old security, and the successor waits for its first close")
  void mergerEndsTheSeries() {
    quotes(OLD, new Historyquote(3, CHANGE.plusDays(1), 99), new Historyquote(2, CHANGE.minusDays(1), 4));
    quotes(SUCCESSOR, new Historyquote(5, CHANGE.plusDays(2), 80), new Historyquote(4, CHANGE.minusDays(1), 70));
    var merger = new AlgoReplayInputs.ReplayAction(1, grafioschtrader.types.SecurityActionType.MERGER, CHANGE, OLD,
        SUCCESSOR, 2, 1, false, null, 10.0, null, 80.0, CHANGE.plusDays(2), List.of(), List.of(), true, null);
    for (LocalDate opening : List.of(CHANGE.minusDays(20), CHANGE)) {
      var market = new AlgoReplayMarketData(repository, opening, CHANGE.plusDays(40));
      market.setInputs(new AlgoReplayInputs.Snapshot(AlgoReplayInputs.SNAPSHOT_VERSION, false, false, 0,
          java.util.Map.of(), java.util.Map.of(),
          java.util.Map.of(OLD, instrument(List.of()), SUCCESSOR, instrument(List.of())), List.of())
              .withActions(List.of(merger)));
      boolean booked = opening.isBefore(CHANGE);
      assertEquals(booked, market.hasEnded(OLD, CHANGE));
      assertTrue(!market.hasEnded(OLD, CHANGE.minusDays(1)));
      assertEquals(booked ? 4.0 : 99.0, market.history(OLD, CHANGE.plusDays(3)).getLast().getClose());
      assertEquals(booked ? 4.0 : 99.0, market.signalHistory(OLD, CHANGE.plusDays(3)).getLast().getClose());
      assertEquals(70.0, market.history(SUCCESSOR, CHANGE).getLast().getClose(), "nothing is converted");
      assertEquals(CHANGE.plusDays(2), market.awaitedFirstClose(SUCCESSOR, CHANGE));
      assertNull(market.awaitedFirstClose(SUCCESSOR, CHANGE.plusDays(2)));
    }
  }

  @Test
  @DisplayName("A split that contains the ISIN change converts the closes once")
  void isinChangeContainedInASplit() {
    // The stored closes of the old security are adjusted for the consolidation 10:1 on the action date.
    var market = isinChange(10, true, List.of(new AlgoReplayInputs.Split(CHANGE, 10, 1)), List.of());
    assertEquals(4.0, market.history(OLD, CHANGE.minusDays(1)).getLast().getClose(), 1e-9);
    var after = market.history(OLD, CHANGE.plusDays(1));
    assertEquals(40.0, after.get(1).getClose(), 1e-9);
    assertEquals(100L, after.get(1).getVolume());
    assertEquals(55.0, after.getLast().getClose(), 1e-9);
  }

  @Test
  @DisplayName("A spin-off of the successor also converts the quotes from before the ISIN change")
  void isinChangeFollowedByASpinOff() {
    LocalDate exDate = CHANGE.plusDays(5);
    var market = isinChange(1, false, List.of(), List.of(),
        new AlgoReplayInputs.ReplayAction(2, grafioschtrader.types.SecurityActionType.SPIN_OFF, exDate, SUCCESSOR, null,
            null, null, false, null, null, 45.0, null, null,
            List.of(new AlgoReplayInputs.ReplayAllotment(9, "USD", 3, 1, 15.0, exDate)), List.of(), true, null));
    var after = market.history(SUCCESSOR, exDate);
    assertEquals(40.0 * 45 / 50, after.get(1).getClose(), 1e-9);
    assertEquals(100L, after.get(1).getVolume());
    assertEquals(55.0 * 45 / 50, after.getLast().getClose(), 1e-9);
    assertEquals(40.0, market.history(SUCCESSOR, exDate.minusDays(1)).get(1).getClose(), 1e-9);
  }

  @Test
  @DisplayName("Quotes with an undetermined history basis stay unconverted and are named once a signal reads them")
  void undeterminedHistoryBasisIsNotConverted() {
    var market = parentOfTwoSpinOffs(false);
    assertEquals(84.98, market.history(7, LocalDate.of(2023, 6, 1)).getFirst().getClose());
    assertEquals(List.of(1), market.takeUnconvertedReads().stream().map(AlgoReplayInputs.ReplayAction::id).toList());
    assertTrue(market.takeUnconvertedReads().isEmpty());
    assertEquals(84.98 * 136.47 / (136.47 + 137.71 / 4),
        market.history(7, LocalDate.of(2024, 4, 3)).getFirst().getClose(), 1e-9);
  }

  @Test
  @DisplayName("A delivered share is valued at the price of its booking until its first close, but cannot be traded")
  void deliveredShareHasAPriceUntilItsFirstClose() {
    var market = parentOfTwoSpinOffs(true);
    LocalDate second = LocalDate.of(2024, 4, 2);
    assertEquals(110.0, market.close(9, second), "a run that did not receive the share learns nothing of its price");
    assertEquals(second.plusDays(1), market.awaitedFirstClose(9, second));

    market.deliver(9, second, second.plusDays(1), 137.71);

    assertEquals(110.0, market.close(9, second.minusDays(1)));
    assertEquals(137.71 / 2, market.close(9, second), 1e-9, "in the stored basis, before the later split 1:2");
    assertNull(market.tradedClose(9, second));
    assertNull(market.exactClose(9, second));
    assertEquals(137.71, market.close(9, second.plusDays(1)));
    assertEquals(2 * 137.71, market.tradedClose(9, second.plusDays(1)), 1e-9);
    assertNull(market.awaitedFirstClose(9, second.plusDays(1)));
    assertNull(market.awaitedFirstClose(9, second.minusDays(1)));
  }
}
