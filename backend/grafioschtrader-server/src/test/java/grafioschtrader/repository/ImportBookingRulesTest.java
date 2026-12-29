package grafioschtrader.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import grafioschtrader.repository.DividendHoldings.Period;

/** Rules of the transaction import which need neither a Spring context nor a database. */
class ImportBookingRulesTest {

  private static final LocalDate VALUE_DATE = LocalDate.of(2021, 3, 31);
  private static final LocalDate FIRST_DAY = LocalDate.of(2021, 2, 14);

  @Test
  void unitsMustBeUnchangedFrom45DaysBeforeTheValueDate() {
    assertThat(units(period(7, 10, FIRST_DAY, null))).isEqualTo(10.0);
    assertThat(units(period(7, 10, FIRST_DAY.plusDays(1), null))).isNull();
    assertThat(units(period(7, 10, FIRST_DAY, VALUE_DATE.minusDays(1)))).isEqualTo(10.0);
    assertThat(units(period(7, 10, FIRST_DAY, VALUE_DATE.minusDays(2)))).isNull();
    LocalDate change = LocalDate.of(2021, 3, 1);
    assertThat(units(period(7, 10, FIRST_DAY, change), period(7, 10, change.plusDays(1), null))).isEqualTo(10.0);
    assertThat(units(period(7, 10, FIRST_DAY, change), period(7, 12, change.plusDays(1), null))).isNull();
    assertThat(units(period(7, 10, FIRST_DAY, change), period(7, 10, change.plusDays(2), null))).isNull();
  }

  private static Double units(Period... periods) {
    return DividendHoldings.constantUnits(List.of(periods), 7, VALUE_DATE);
  }

  private static Period period(int id, double units, LocalDate from, LocalDate to) {
    return new Period(id, "USD", units, from, to);
  }

  @Test
  void onlyAnUnambiguousListingPaysTheDividend() {
    Period usd = period(7, 10, FIRST_DAY, null);
    Period cad = new Period(8, "CAD", 5, FIRST_DAY, null);
    assertThat(DividendHoldings.selectSecurity(List.of(usd), "CAD")).isEqualTo(7);
    assertThat(DividendHoldings.selectSecurity(List.of(usd, cad), "CAD")).isEqualTo(8);
    assertThat(DividendHoldings.selectSecurity(List.of(usd, cad), "EUR")).isNull();
    assertThat(DividendHoldings.selectSecurity(List.of(usd, period(9, 1, FIRST_DAY, null)), "USD")).isNull();
  }

  /** 0.02 CHF may stand for 0.025 and 0.03 USD for 0.025, so both amounts fit a rate of 1.1. */
  @ParameterizedTest
  @CsvSource({ "0.02,0.03,1.1,2,2,true", "0.02,0.04,1.1,2,2,false", "100,120,1.1,2,2,false", "1,111,110.6,2,0,true",
      "1,112,110.6,2,0,false" })
  void roundingExplainsTheRateOfATinyTransfer(double withdrawal, double deposit, double rate, int precisionFrom,
      int precisionTo, boolean accepted) {
    assertThat(TransactionJpaRepositoryImpl.isRoundedTransfer(-withdrawal, deposit, rate, precisionFrom, precisionTo))
        .isEqualTo(accepted);
  }

  @Test
  void everyKindOfLineBreakCountsOnce() throws IOException {
    for (String text : List.of("a\nb\nc", "a\r\nb\r\nc\r\n", "a\rb\rc", "a\n\nc\n")) {
      assertThat(hasMoreLines(text, 3)).as(text).isFalse();
      assertThat(hasMoreLines(text, 2)).as(text).isTrue();
    }
    assertThat(hasMoreLines("", 0)).isFalse();
  }

  private static boolean hasMoreLines(String text, int maxLines) throws IOException {
    return ImportTransactionHeadJpaRepositoryImpl
        .hasMoreLines(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), maxLines);
  }
}
