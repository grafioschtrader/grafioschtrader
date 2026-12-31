package grafioschtrader.repository;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.IntStream;

import grafioschtrader.defect.DividendRanking;
import grafioschtrader.entities.Dividend;

/**
 * Finds the dividends two sources both know. The ex-dates of two sources may differ by some days and their amounts by a
 * rounding, so comparing the ex-date alone would store a dividend twice.
 */
public final class DividendMatcher {

  /** Part of the usual distance between two payments their ex-dates may differ by, so neighbours are kept apart. */
  private static final int PART_OF_DISTANCE = 3;

  private DividendMatcher() {
  }

  /**
   * Leaves out the dividends another source knows as well. Each dividend of the other source accounts for at most one:
   * the one on the same ex-date whatever its amount is, otherwise the nearest one of about the same amount. A regular
   * and a special dividend on one day are therefore two dividends.
   *
   * @param dividends the dividends to filter, with their split-adjusted amounts
   * @param others    the dividends of the other source, with their split-adjusted amounts
   * @return the dividends without a counterpart, in the given order
   */
  public static List<Dividend> withoutCounterpart(List<Dividend> dividends, List<Dividend> others) {
    Set<Dividend> open = Collections.newSetFromMap(new IdentityHashMap<>());
    open.addAll(dividends);
    List<Dividend> withoutSameDay = new ArrayList<>();
    for (Dividend other : others) {
      open.stream().filter(dividend -> dividend.getExDate().equals(other.getExDate()))
          .min(Comparator.comparing((Dividend dividend) -> !isSameCurrency(dividend, other))
              .thenComparing(dividend -> Math.abs(dividend.getAmountAdjusted() - other.getAmountAdjusted())))
          .ifPresentOrElse(open::remove, () -> withoutSameDay.add(other));
    }
    int maxDays = Math.min(DividendRanking.SAME_EVENT_DAYS,
        Math.min(usualDistance(dividends), usualDistance(others)) / PART_OF_DISTANCE);
    for (Dividend other : withoutSameDay) {
      open.stream().filter(dividend -> daysBetween(dividend, other) <= maxDays && isSameAmount(dividend, other))
          .min(Comparator.comparing(dividend -> daysBetween(dividend, other))).ifPresent(open::remove);
    }
    return dividends.stream().filter(open::contains).toList();
  }

  /** Days between the ex-dates of two dividends. */
  public static long daysBetween(Dividend a, Dividend b) {
    return Math.abs(ChronoUnit.DAYS.between(a.getExDate(), b.getExDate()));
  }

  private static boolean isSameCurrency(Dividend a, Dividend b) {
    return Objects.equals(a.getCurrency(), b.getCurrency());
  }

  private static boolean isSameAmount(Dividend a, Dividend b) {
    return isSameCurrency(a, b) && Math
        .abs(a.getAmountAdjusted() - b.getAmountAdjusted()) <= Math.max(a.getAmountAdjusted(), b.getAmountAdjusted())
            * DividendRanking.SAME_AMOUNT_PERCENT / 100;
  }

  /** Median of the days between two ex-dates. Two ex-dates may be a regular and a special dividend and say nothing. */
  private static int usualDistance(List<Dividend> dividends) {
    List<LocalDate> dates = dividends.stream().map(Dividend::getExDate).distinct().sorted().toList();
    if (dates.size() < 3) {
      return Integer.MAX_VALUE;
    }
    int[] distances = IntStream.range(1, dates.size())
        .map(i -> (int) ChronoUnit.DAYS.between(dates.get(i - 1), dates.get(i))).sorted().toArray();
    return distances[distances.length / 2];
  }
}
