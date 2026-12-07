package grafioschtrader.service;

import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.*;

import grafioschtrader.algo.strategy.model.exposure.ExposureSampleFrequency;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;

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
   * The sample a signal decides on through a given day. For {@code SAMPLE_DAILY} it is the newest session of the observed
   * instrument with a stored closing quote; for {@code SAMPLE_WEEK_END} / {@code SAMPLE_MONTH_END} the last session of
   * the newest complete period, whether its quote is stored or not, so the caller can report a missing one. Never after
   * {@code through}. Shared by the replay and portfolio monitoring, so both decide on the same sample.
   *
   * @param observed  the instrument whose series is observed
   * @param history   its genuine daily rows in ascending date order, possibly reaching beyond {@code through}
   * @param frequency the sample frequency of the signal
   * @param through   the newest day that may be sampled
   * @param calendar  exchange sessions of the instrument
   * @return the sample date, or empty when there is none
   */
  static Optional<LocalDate> sampleDate(Security observed, List<Historyquote> history,
      ExposureSampleFrequency frequency, LocalDate through, AlgoReplayCalendar calendar) {
    if (frequency == ExposureSampleFrequency.SAMPLE_DAILY) {
      for (int i = history.size() - 1; i >= 0; i--) {
        LocalDate date = history.get(i).getDate();
        if (!date.isAfter(through) && calendar.lastSession(observed, date, date).isPresent())
          return Optional.of(date);
      }
      return Optional.empty();
    }
    LocalDate period = start(through, frequency);
    Optional<LocalDate> last = calendar.lastSession(observed, period, end(period, frequency));
    if (last.isEmpty() || last.get().isAfter(through)) {
      period = start(period.minusDays(1), frequency);
      last = calendar.lastSession(observed, period, end(period, frequency));
    }
    return last;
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
