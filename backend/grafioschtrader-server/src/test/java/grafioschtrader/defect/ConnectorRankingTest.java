package grafioschtrader.defect;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.defect.ConnectorRanking.HistoryCandidate;
import grafioschtrader.defect.ConnectorRanking.IntradayCandidate;
import grafioschtrader.defect.ConnectorRanking.Quote;
import grafioschtrader.defect.ConnectorRanking.Reference;

/**
 * The order of the connectors offered for a defective one, with the situations the live data of the providers showed.
 */
class ConnectorRankingTest {

  private static final LocalDate TODAY = LocalDate.of(2026, 12, 24);
  private static final LocalDate YESTERDAY = TODAY.minusDays(1);
  private static final LocalDate LONG_AGO = LocalDate.of(2020, 1, 2);

  @Test
  @DisplayName("A listing in another currency and one that has ended are not eligible, whatever their history")
  void otherListingAndEndedConnector() {
    // db x-trackers MSCI Europe at SIX: Boursorama delivers another listing, EOD stopped years ago
    List<ConnectorOption> options = rankHistory(reference(weekdays(LONG_AGO, day(-60)), Map.of()),
        List.of(history("boursorama", LocalDate.of(2010, 1, 4), YESTERDAY, 1.33, true),
            history("eod", LocalDate.of(2010, 1, 4), LocalDate.of(2024, 1, 11), 1, true),
            history("yahoo", LocalDate.of(2023, 4, 3), YESTERDAY, 1, true)));

    assertThat(ids(options)).containsExactly("yahoo", "boursorama", "eod");
    assertThat(options.getFirst().confirmed()).isTrue();
    assertThat(options.get(1).problem()).isEqualTo(ConnectorOptionProblem.CONNECTOR_DEVIATING);
    assertThat(options.get(1).deviationPercent()).isBetween(32.9, 33.1);
    assertThat(options.get(2).problem()).isEqualTo(ConnectorOptionProblem.CONNECTOR_OUTDATED);
  }

  @Test
  @DisplayName("With a long stored history the present data and the experience at the exchange decide, not the age")
  void qualityBeforeAge() {
    Reference reference = reference(weekdays(LONG_AGO, day(-60)), Map.of("six", 0.97, "yahoo", 0.9));
    HistoryCandidate six = history("six", LocalDate.of(2015, 1, 5), YESTERDAY, 1, true);
    HistoryCandidate yahoo = history("yahoo", LocalDate.of(2000, 1, 3), YESTERDAY, 1, true);
    HistoryCandidate gaps = withGap(history("gaps", LocalDate.of(2000, 1, 3), YESTERDAY, 1, true), day(-40), day(-20));
    HistoryCandidate closeOnly = history("closeOnly", LocalDate.of(2000, 1, 3), YESTERDAY, 1, false);
    HistoryCandidate adjusted = history("adjusted", LocalDate.of(2000, 1, 3), YESTERDAY, 0.985, true);

    List<ConnectorOption> options = rankHistory(reference,
        List.of(gaps, closeOnly, adjusted, yahoo, six));

    assertThat(ids(options)).containsExactly("six", "yahoo", "adjusted", "closeOnly", "gaps");
    assertThat(options.getLast().missingDays()).isEqualTo(weekdays(day(-40), day(-20)).size());
  }

  @Test
  @DisplayName("A connector that starts after the last stored price leaves a gap and comes later")
  void gapBehindStoredHistory() {
    Reference reference = reference(weekdays(LONG_AGO, day(-200)), Map.of("young", 0.99, "old", 0.6));
    HistoryCandidate young = history("young", day(-100), YESTERDAY, 1, true);
    HistoryCandidate old = history("old", LONG_AGO, YESTERDAY, 1, true);

    List<ConnectorOption> options = rankHistory(reference, List.of(young, old));

    assertThat(ids(options)).containsExactly("old", "young");
    assertThat(options).allMatch(ConnectorOption::confirmed);
  }

  @Test
  @DisplayName("Without stored prices the longest history comes first")
  void ageWithoutStoredHistory() {
    List<ConnectorOption> options = rankHistory(reference(new TreeMap<>(), Map.of("six", 0.97)),
        List.of(history("six", LocalDate.of(2018, 1, 3), YESTERDAY, 1, true),
            history("yahoo", LocalDate.of(2005, 1, 3), YESTERDAY, 1, true)));

    assertThat(ids(options)).containsExactly("yahoo", "six");
    assertThat(options.getFirst().confirmed()).isTrue();
  }

  @Test
  @DisplayName("A single connector without stored prices and two addresses of one connector confirm nothing")
  void nobodyConfirms() {
    Reference reference = reference(new TreeMap<>(), Map.of());
    HistoryCandidate one = history("consorsbank", day(-300), YESTERDAY, 1, true);

    assertThat(rankHistory(reference, List.of(one))).noneMatch(ConnectorOption::confirmed);
    assertThat(rankHistory(reference, List.of(one, one))).noneMatch(ConnectorOption::confirmed);
  }

  @Test
  @DisplayName("An intraday price in pence is excluded, one of an earlier day is not confirmed")
  void intraday() {
    // HSBC in London: 12.306 pounds, comdirect delivers 1230.6 pence
    Reference reference = reference(new TreeMap<>(), Map.of("yahoo", 0.9, "boursorama", 0.6));
    Quote close = new Quote(YESTERDAY, 12.306, true);

    List<ConnectorOption> options = ConnectorRanking.rankIntraday(reference, close,
        List.of(intraday("comdirect", TODAY, 1230.6), intraday("rare", TODAY.minusDays(14), 12.306),
            intraday("boursorama", TODAY, 11.989), intraday("yahoo", null, 12.31)));

    assertThat(ids(options)).containsExactly("yahoo", "boursorama", "rare", "comdirect");
    assertThat(options.stream().map(ConnectorOption::confirmed)).containsExactly(true, true, false, false);
    assertThat(options.getLast().problem()).isEqualTo(ConnectorOptionProblem.CONNECTOR_DEVIATING);
    assertThat(ConnectorRanking.rankIntraday(reference, null, List.of(intraday("yahoo", TODAY, 12.31))))
        .noneMatch(ConnectorOption::confirmed);
  }

  @Test
  @DisplayName("Connectors that agree while the stored prices differ by an exchange rate are eligible, not recommended")
  void storedPricesInOtherCurrency() {
    Reference reference = reference(weekdays(LONG_AGO, day(-10)), Map.of());
    HistoryCandidate yahoo = history("yahoo", LONG_AGO, YESTERDAY, 1.15, true);
    HistoryCandidate six = history("six", LONG_AGO, YESTERDAY, 1.15, false);
    HistoryCandidate other = history("other", LONG_AGO, YESTERDAY, 1.5, true);

    List<ConnectorOption> options = ConnectorRanking.rankHistory(reference, List.of(other, six, yahoo),
        _ -> Optional.of("EUR"));
    assertThat(ids(options)).containsExactly("yahoo", "six", "other");
    assertThat(options.subList(0, 2)).allSatisfy(option -> {
      assertThat(option.problem()).isNull();
      assertThat(option.storedCurrency()).isEqualTo("EUR");
      assertThat(option.confirmed()).isFalse();
    });
    // Nobody confirms it
    assertThat(options.getLast().problem()).isEqualTo(ConnectorOptionProblem.CONNECTOR_DEVIATING);

    // A connector that agrees with the stored prices proves them right
    options = ConnectorRanking.rankHistory(reference,
        List.of(yahoo, six, history("eod", LONG_AGO, YESTERDAY, 1, true)), _ -> Optional.of("EUR"));
    assertThat(ids(options)).first().isEqualTo("eod");
    assertThat(options.subList(1, 3)).extracting(ConnectorOption::problem)
        .containsOnly(ConnectorOptionProblem.CONNECTOR_DEVIATING);
  }

  private static List<ConnectorOption> rankHistory(Reference reference, List<HistoryCandidate> candidates) {
    return ConnectorRanking.rankHistory(reference, candidates, _ -> Optional.empty());
  }

  private static LocalDate day(int fromToday) {
    return TODAY.plusDays(fromToday);
  }

  private static List<String> ids(List<ConnectorOption> options) {
    return options.stream().map(ConnectorOption::idConnector).toList();
  }

  private static Reference reference(NavigableMap<LocalDate, Double> stored, Map<String, Double> reliability) {
    return new Reference(TODAY, 30, stored, Set.copyOf(weekdays(TODAY.minusYears(1), YESTERDAY).keySet()), reliability);
  }

  /** The prices of the listing: they rise by a hundredth a day. */
  private static double price(LocalDate date) {
    return 100 + (date.toEpochDay() - LONG_AGO.toEpochDay()) / 100.0;
  }

  private static NavigableMap<LocalDate, Double> weekdays(LocalDate from, LocalDate to) {
    return days(from, to)
        .collect(Collectors.toMap(date -> date, ConnectorRankingTest::price, (a, _) -> a, TreeMap::new));
  }

  private static Stream<LocalDate> days(LocalDate from, LocalDate to) {
    return from.datesUntil(to.plusDays(1))
        .filter(date -> date.getDayOfWeek() != DayOfWeek.SATURDAY && date.getDayOfWeek() != DayOfWeek.SUNDAY);
  }

  private static HistoryCandidate history(String id, LocalDate from, LocalDate to, double factor, boolean openHighLow) {
    return new HistoryCandidate(id, id, null,
        days(from, to).map(date -> new Quote(date, price(date) * factor, openHighLow)).toList(), List.of());
  }

  private static HistoryCandidate withGap(HistoryCandidate candidate, LocalDate from, LocalDate to) {
    return new HistoryCandidate(candidate.idConnector(), candidate.readableName(), candidate.urlExtension(),
        candidate.quotes().stream().filter(quote -> quote.date().isBefore(from) || quote.date().isAfter(to)).toList(),
        List.of());
  }

  private static IntradayCandidate intraday(String id, LocalDate date, double price) {
    return new IntradayCandidate(id, id, null, date, price, List.of());
  }
}
