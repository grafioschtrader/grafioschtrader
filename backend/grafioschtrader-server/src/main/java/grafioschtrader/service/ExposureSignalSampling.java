package grafioschtrader.service;

import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.*;

import grafioschtrader.algo.strategy.model.exposure.ExposureSampleFrequency;
import grafioschtrader.entities.Historyquote;

/** Decision periods of an exposure signal: when a weekly or monthly signal is checked, and which rows it sees. */
final class ExposureSignalSampling {
  private ExposureSignalSampling() {
  }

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

  /**
   * The daily rows visible on a decision day. Weekly and monthly indicators condense these rows themselves (see
   * IndicatorUnit), so a period's last observed row counts even when its final session has a missing quote.
   */
  static List<ExposureSignalEvaluator.Sample> through(List<Historyquote> history, LocalDate through) {
    List<ExposureSignalEvaluator.Sample> rows = new ArrayList<>();
    for (var quote : history)
      if (!quote.getDate().isAfter(through))
        rows.add(ExposureSignalEvaluator.Sample.of(quote));
    return List.copyOf(rows);
  }
}
