package grafioschtrader.defect;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.defect.DividendRanking.DividendCandidate;
import grafioschtrader.defect.DividendRanking.Payment;

/**
 * The order of the dividend connectors offered for a defective one, with the situations the live data of the providers
 * showed.
 */
class DividendRankingTest {

  private static final LocalDate TODAY = LocalDate.of(2026, 12, 24);
  private static final LocalDate MAY = LocalDate.of(2026, 5, 7);

  @Test
  @DisplayName("Without stored dividends two sources confirm each other and the experience at the exchange decides")
  void confirmedByOther() {
    List<ConnectorOption> options = rank(List.of(), Map.of("yahoo", 0.9, "eod", 0.6),
        candidate("eod", annual(MAY, 4, 1.9, "EUR")), candidate("yahoo", annual(MAY, 4, 1.9, "EUR")));

    assertThat(ids(options)).containsExactly("yahoo", "eod");
    assertThat(options).allMatch(ConnectorOption::confirmed);
    assertThat(options.getFirst().dividendCount()).isEqualTo(4);
    assertThat(options.getFirst().lastPrice()).isEqualTo(1.9);
    assertThat(options.getFirst().currency()).isEqualTo("EUR");
  }

  @Test
  @DisplayName("A single source, two addresses of one connector and different amounts confirm nothing")
  void unconfirmed() {
    assertThat(rank(List.of(), Map.of(), candidate("divvydiary", annual(MAY, 2, 0.8, "CHF"))))
        .noneMatch(ConnectorOption::confirmed);
    assertThat(rank(List.of(), Map.of(), candidate("yahoo", annual(MAY, 4, 1, "EUR")),
        candidate("yahoo", annual(MAY, 4, 1, "EUR")))).noneMatch(ConnectorOption::confirmed);
    assertThat(rank(List.of(), Map.of(), candidate("yahoo", annual(MAY, 4, 1, "EUR")),
        candidate("eod", annual(MAY, 4, 1.4, "EUR")))).noneMatch(ConnectorOption::confirmed);
  }

  @Test
  @DisplayName("Sources in different currencies confirm each other by their ex-dates")
  void otherCurrency() {
    // Constellation Software at Toronto: DivvyDiary states the declared USD, EODHD the CAD
    assertThat(rank(List.of(), Map.of(), candidate("divvydiary", annual(MAY, 4, 1, "USD")),
        candidate("eod", annual(MAY.plusDays(1), 4, 1.443, "CAD")))).allMatch(ConnectorOption::confirmed);

    // With stored dividends the source in their currency comes first
    assertThat(ids(rank(annual(MAY, 4, 1.443, "CAD"), Map.of("divvydiary", 0.99),
        candidate("divvydiary", annual(MAY, 4, 1, "USD")), candidate("eod", annual(MAY, 4, 1.443, "CAD")))))
            .containsExactly("eod", "divvydiary");
  }

  @Test
  @DisplayName("A source that contradicts the stored dividends or has ended is not eligible")
  void notEligible() {
    List<ConnectorOption> options = rank(annual(MAY.minusYears(1), 5, 2, "EUR"), Map.of("ended", 0.99, "other", 0.99),
        candidate("ended", annual(MAY.minusYears(2), 4, 2, "EUR")),
        candidate("other", annual(LocalDate.of(2026, 9, 1), 5, 2, "EUR")),
        candidate("amount", annual(MAY, 5, 3, "EUR")), candidate("yahoo", annual(MAY, 5, 2, "EUR")));

    assertThat(options.getFirst().idConnector()).isEqualTo("yahoo");
    assertThat(options.getFirst().confirmed()).isTrue();
    assertThat(options.getFirst().comparedDays()).isEqualTo(4);
    assertThat(options.getFirst().deviationPercent()).isZero();
    assertThat(problem(options, "ended")).isEqualTo(ConnectorOptionProblem.CONNECTOR_OUTDATED);
    assertThat(problem(options, "other")).isEqualTo(ConnectorOptionProblem.CONNECTOR_DEVIATING);
    assertThat(problem(options, "amount")).isEqualTo(ConnectorOptionProblem.CONNECTOR_DEVIATING);
  }

  @Test
  @DisplayName("The source that knows the latest dividend and misses the fewest comes before a more reliable one")
  void completeness() {
    List<Payment> quarterly = IntStream.range(0, 20)
        .mapToObj(i -> payment(LocalDate.of(2026, 12, 15).minusMonths(3L * i), 0.88, "USD")).toList();
    List<Payment> gaps = Stream.concat(quarterly.stream().limit(5), quarterly.stream().skip(10)).toList();
    List<ConnectorOption> options = rank(List.of(), Map.of("late", 0.99, "gaps", 0.95, "full", 0.5),
        candidate("late", quarterly.subList(1, 20)), candidate("gaps", gaps), candidate("full", quarterly));

    assertThat(ids(options)).containsExactly("full", "gaps", "late");
  }

  @Test
  @DisplayName("A dividend of the last days is compared, an announced one counts neither as the last nor as more")
  void aroundToday() {
    List<Payment> paid = annual(TODAY.minusDays(1), 4, 1, "USD");
    List<Payment> announced = Stream.concat(paid.stream(), Stream.of(payment(TODAY.plusMonths(3), 1, "USD"))).toList();

    List<ConnectorOption> options = rank(paid, Map.of(), candidate("divvydiary", announced), candidate("yahoo", paid));

    assertThat(options).allMatch(ConnectorOption::confirmed).allMatch(o -> o.dividendCount() == 4)
        .allMatch(o -> o.lastDate().equals(TODAY.minusDays(1)));
  }

  @Test
  @DisplayName("A recent split does not hide that a declared and a split-adjusted amount are the same dividends")
  void declaredAndAdjusted() {
    // SIX states the declared amount, DivvyDiary the adjusted one; EODHD both
    List<Payment> declared = List.of(new Payment(MAY.minusYears(1), 10.0, null, "CHF"),
        new Payment(MAY, 1.1, null, "CHF"));
    List<Payment> both = List.of(new Payment(MAY.minusYears(1), 10.0, 1.0, "CHF"), new Payment(MAY, 1.1, 1.1, "CHF"));
    assertThat(rank(List.of(), Map.of(), candidate("six", declared), candidate("eod", both)))
        .allMatch(ConnectorOption::confirmed);
  }

  private static List<ConnectorOption> rank(List<Payment> stored, Map<String, Double> reliability,
      DividendCandidate... candidates) {
    return DividendRanking.rank(TODAY, stored, reliability, List.of(candidates));
  }

  private static DividendCandidate candidate(String id, List<Payment> payments) {
    return new DividendCandidate(id, id, null, payments, List.of());
  }

  /** Dividends of consecutive years with the same amount, the last one on the given day. */
  private static List<Payment> annual(LocalDate last, int years, double amount, String currency) {
    return IntStream.range(0, years).mapToObj(i -> payment(last.minusYears(i), amount, currency)).toList();
  }

  private static Payment payment(LocalDate exDate, double amount, String currency) {
    return new Payment(exDate, null, amount, currency);
  }

  private static List<String> ids(List<ConnectorOption> options) {
    return options.stream().map(ConnectorOption::idConnector).toList();
  }

  private static ConnectorOptionProblem problem(List<ConnectorOption> options, String id) {
    return options.stream().filter(o -> o.idConnector().equals(id)).findFirst().orElseThrow().problem();
  }
}
