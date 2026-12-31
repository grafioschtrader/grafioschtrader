package grafioschtrader.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.entities.Dividend;
import grafioschtrader.types.CreateType;

class DividendMatcherTest {
  private static final LocalDate DAY = LocalDate.of(2026, 6, 10);

  @Test
  @DisplayName("One day and a rounding apart is the same payment, another amount or another currency is not")
  void samePayment() {
    List<Dividend> known = List.of(dividend(DAY, 1.0, "CHF"));
    assertThat(DividendMatcher.withoutCounterpart(List.of(dividend(DAY.plusDays(1), 1.02, "CHF")), known)).isEmpty();
    assertThat(DividendMatcher.withoutCounterpart(List.of(dividend(DAY.plusDays(1), 0.5, "CHF")), known)).hasSize(1);
    assertThat(DividendMatcher.withoutCounterpart(List.of(dividend(DAY.plusDays(1), 1.0, "EUR")), known)).hasSize(1);
    assertThat(DividendMatcher.withoutCounterpart(List.of(dividend(DAY.plusDays(8), 1.0, "CHF")), known)).hasSize(1);
  }

  @Test
  @DisplayName("One known dividend accounts for the regular one only, the special one of the same day is left")
  void regularAndSpecialOnOneDay() {
    Dividend special = dividend(DAY, 4.0, "CHF");
    assertThat(DividendMatcher.withoutCounterpart(List.of(special, dividend(DAY, 1.01, "CHF")),
        List.of(dividend(DAY, 1.0, "CHF")))).containsExactly(special);
  }

  @Test
  @DisplayName("Weekly payments of the same amount are different payments, also at the end of a series")
  void weeklyPayments() {
    List<Dividend> weekly = IntStream.range(0, 6).mapToObj(week -> dividend(DAY.plusWeeks(week), 0.1, "CHF")).toList();
    assertThat(DividendMatcher.withoutCounterpart(weekly, List.of(dividend(DAY.plusWeeks(2), 0.1, "CHF"))))
        .extracting(Dividend::getExDate).hasSize(5).doesNotContain(DAY.plusWeeks(2));
    assertThat(DividendMatcher.withoutCounterpart(weekly, List.of(dividend(DAY.plusWeeks(6), 0.1, "CHF")))).hasSize(6);
    assertThat(DividendMatcher.withoutCounterpart(List.of(dividend(DAY.plusWeeks(6), 0.1, "CHF")), weekly)).hasSize(1);
  }

  private static Dividend dividend(LocalDate exDate, double amount, String currency) {
    return new Dividend(1, exDate, null, amount, amount, currency, CreateType.CONNECTOR_CREATED);
  }
}
