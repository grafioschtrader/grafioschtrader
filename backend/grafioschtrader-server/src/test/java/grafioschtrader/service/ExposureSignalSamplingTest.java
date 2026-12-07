package grafioschtrader.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.LocalDate;
import java.util.*;

import org.junit.jupiter.api.Test;

import grafioschtrader.algo.strategy.model.exposure.*;
import grafioschtrader.entities.*;
import grafioschtrader.repository.*;
import grafioschtrader.types.HistoryquoteCreateType;

class ExposureSignalSamplingTest {
  @Test
  void monthlyUnitUsesMonthClosesOfTheSameDailyRows() {
    List<Historyquote> quotes = new ArrayList<>();
    LocalDate start = LocalDate.of(2020, 1, 1), end = LocalDate.of(2020, 11, 30);
    for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1))
      quotes.add(new Historyquote(1, HistoryquoteCreateType.CONNECTOR_CREATED, d, d.getMonthValue() * 10));
    var rows = ExposureSignalSampling.through(quotes, end);
    var config = ExposureSignalEvaluatorTest.config("PRICE > SMA(10, \"M\")", "PRICE < SMA(200)");
    var decision = ExposureSignalEvaluator.decide(rows, config, ExposureRegime.UNKNOWN);
    // Month closes 20..110 of February to November.
    assertThat(decision.indicators().get("SMA(10,\"M\")")).isEqualTo(65);
    // May 15..31: 17*50; Jun 30*60, Jul 31*70, Aug 31*80, Sep 30*90, Oct 31*100, Nov 30*110.
    assertThat(decision.indicators().get("SMA(200)")).isEqualTo(82);
    assertThat(ExposureSignalSampling.through(quotes, LocalDate.of(2020, 1, 31))).hasSize(31);
  }

  @Test
  void lastSessionRespectsMonthEndHolidayAndWeekends() {
    var holidays = mock(TradingDaysMinusJpaRepository.class);
    var calendar = new AlgoReplayCalendar(holidays, mock(TradingDaysPlusJpaRepository.class));
    var security = new Security();
    var exchange = new Stockexchange();
    exchange.setIdStockexchange(3);
    security.setStockexchange(exchange);
    var holiday = new TradingDaysMinus(3, LocalDate.of(2020, 7, 31));
    when(holidays.findByTradingDaysMinusKey_IdStockexchangeAndTradingDaysMinusKey_TradingDateMinusBetween(eq(3), any(),
        any())).thenReturn(List.of(holiday));
    assertThat(calendar.lastSession(security, LocalDate.of(2020, 7, 1), LocalDate.of(2020, 7, 31)))
        .contains(LocalDate.of(2020, 7, 30));
    assertThat(calendar.lastSession(security, LocalDate.of(2020, 5, 1), LocalDate.of(2020, 5, 31)))
        .contains(LocalDate.of(2020, 5, 29));
  }

  @Test
  void sampleDateIsTheLastSessionOfTheNewestCompletePeriod() {
    var holidays = mock(TradingDaysMinusJpaRepository.class);
    var calendar = new AlgoReplayCalendar(holidays, mock(TradingDaysPlusJpaRepository.class));
    var security = new Security();
    var exchange = new Stockexchange();
    exchange.setIdStockexchange(3);
    security.setStockexchange(exchange);
    when(holidays.findByTradingDaysMinusKey_IdStockexchangeAndTradingDaysMinusKey_TradingDateMinusBetween(eq(3), any(),
        any())).thenReturn(List.of(new TradingDaysMinus(3, LocalDate.of(2020, 7, 31))));
    // A quote on the holiday Friday 31 July, none on Thursday 30 July.
    List<Historyquote> history = List.of(
        new Historyquote(1, HistoryquoteCreateType.CONNECTOR_CREATED, LocalDate.of(2020, 7, 29), 10),
        new Historyquote(1, HistoryquoteCreateType.CONNECTOR_CREATED, LocalDate.of(2020, 7, 31), 11));

    assertThat(sample(security, history, ExposureSampleFrequency.SAMPLE_MONTH_END, 30, calendar))
        .as("Thursday 30 July is the last session of July").contains(LocalDate.of(2020, 7, 30));
    assertThat(sample(security, history, ExposureSampleFrequency.SAMPLE_MONTH_END, 29, calendar))
        .as("July is not complete yet, so June is sampled").contains(LocalDate.of(2020, 6, 30));
    assertThat(sample(security, history, ExposureSampleFrequency.SAMPLE_WEEK_END, 29, calendar))
        .contains(LocalDate.of(2020, 7, 24));
    assertThat(sample(security, history, ExposureSampleFrequency.SAMPLE_DAILY, 31, calendar))
        .as("a quote on a holiday is no sample").contains(LocalDate.of(2020, 7, 29));
  }

  private static Optional<LocalDate> sample(Security security, List<Historyquote> history,
      ExposureSampleFrequency frequency, int julyDay, AlgoReplayCalendar calendar) {
    return ExposureSignalSampling.sampleDate(security, history, frequency, LocalDate.of(2020, 7, julyDay), calendar);
  }
}
