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
  void monthlySmaUsesMonthClosesInsteadOfDailyRows() {
    List<Historyquote> quotes = new ArrayList<>();
    LocalDate start = LocalDate.of(2020, 1, 1), end = LocalDate.of(2020, 11, 30);
    for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1))
      quotes.add(new Historyquote(1, HistoryquoteCreateType.CONNECTOR_CREATED, d, d.getMonthValue() * 10));
    var months = ExposureSignalSampling.sample(quotes, end, ExposureSampleFrequency.SAMPLE_MONTH_END);
    var config = ExposureSignalEvaluatorTest.config("PRICE > SMA(10)", "PRICE < SMA(10)");
    var monthly = ExposureSignalEvaluator.decide(months, config, ExposureRegime.UNKNOWN);
    assertThat(months).hasSize(11);
    assertThat(monthly.indicators().get("SMA(10)")).isEqualTo(65);
    config.setEnterExpression("PRICE > SMA(200)");
    config.setExitExpression("PRICE < SMA(200)");
    var daily = ExposureSignalEvaluator.decide(
        ExposureSignalSampling.sample(quotes, end, ExposureSampleFrequency.SAMPLE_DAILY), config,
        ExposureRegime.UNKNOWN);
    // May 15..31: 17*50; Jun 30*60, Jul 31*70, Aug 31*80, Sep 30*90, Oct 31*100, Nov 30*110.
    assertThat(daily.indicators().get("SMA(200)")).isEqualTo(82);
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
}
