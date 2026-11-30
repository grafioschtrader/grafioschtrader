package grafioschtrader.service;

import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import grafioschtrader.algo.strategy.model.exposure.ExposureSampleFrequency;
import grafioschtrader.entities.Historyquote;

/** Calendar-period grouping; a period's last observed row is kept even when its final session has a missing quote. */
final class ExposureSignalSampling {
  private ExposureSignalSampling() { }

  static LocalDate start(LocalDate date, ExposureSampleFrequency frequency) {
    return switch (frequency) {
      case SAMPLE_DAILY -> date;
      case SAMPLE_WEEK_END -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
      case SAMPLE_MONTH_END -> date.withDayOfMonth(1);
    };
  }

  static LocalDate end(LocalDate start, ExposureSampleFrequency frequency) {
    return switch (frequency) {
      case SAMPLE_DAILY -> start;
      case SAMPLE_WEEK_END -> start.plusDays(6);
      case SAMPLE_MONTH_END -> start.with(TemporalAdjusters.lastDayOfMonth());
    };
  }

  static List<ExposureSignalEvaluator.Sample> sample(List<Historyquote> history, LocalDate through,
      ExposureSampleFrequency frequency) {
    Map<LocalDate, ExposureSignalEvaluator.Sample> periods = new LinkedHashMap<>();
    for (var quote : history) {
      if (!quote.getDate().isAfter(through))
        periods.put(start(quote.getDate(), frequency), ExposureSignalEvaluator.Sample.of(quote));
    }
    return List.copyOf(periods.values());
  }
}
