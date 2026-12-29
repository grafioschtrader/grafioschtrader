package grafioschtrader.connector.instrument.generic;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Compares the closing prices of a provider with those GT holds for the same instrument. It answers whether both mean
 * the same instrument and the same unit, and on which days the provider changes the way it adjusts its prices.
 *
 * <p>
 * The ratio of both prices is constant between two such changes, whatever the price itself does. A change is found by
 * comparing the median ratio of the {@value #WINDOW} days before and after each day, so single wrong prices do not
 * count. For the same reason the daily returns are compared by their ranks: one price that is wrong by a factor of 100
 * is enough to bring an ordinary correlation of the same share from above 0.9 to zero. A change within the first or
 * last {@value #WINDOW} common days cannot be found.
 * </p>
 */
final class ConnectorQuoteComparison {

  static final int MIN_COMMON_DAYS = 60;
  static final int WINDOW = 20;
  /** Two medians that differ by no more than this mean the same adjustment. */
  static final double TOLERANCE = 0.002;
  static final double MIN_RANK_CORRELATION = 0.8;
  private static final double OUTLIER = 0.1;
  private static final double SMALL_DEVIATION = 0.005;

  /**
   * A day from which the provider adjusts its prices differently.
   *
   * @param date   first day of the new adjustment
   * @param index  its position among the common days
   * @param factor ratio before the change divided by the ratio after it, 4 for a 4:1 split the provider ignores
   */
  record Change(LocalDate date, int index, double factor) {
  }

  /**
   * The result.
   *
   * @param days            common days in ascending order
   * @param changes         changes in ascending order
   * @param factor          price of the provider divided by the one of GT since the last change
   * @param rankCorrelation rank correlation of the daily returns, null when a series never moves
   * @param outliers        days whose ratio is more than 10 % off the one of their time
   * @param daysOffHalfPct  number of days whose ratio is more than 0.5 % off the one of their time
   */
  record Result(List<LocalDate> days, List<Change> changes, double factor, Double rankCorrelation,
      List<LocalDate> outliers, int daysOffHalfPct) {

    boolean tooShort() {
      return days.size() < MIN_COMMON_DAYS;
    }

    boolean sameInstrument() {
      return rankCorrelation == null || rankCorrelation >= MIN_RANK_CORRELATION;
    }
  }

  private ConnectorQuoteComparison() {
  }

  /**
   * Compares two series of positive closing prices.
   *
   * @param provider closing prices of the provider by day
   * @param own      traded closing prices of GT by day
   */
  static Result compare(Map<LocalDate, Double> provider, Map<LocalDate, Double> own) {
    TreeMap<LocalDate, Double> common = new TreeMap<>(provider);
    common.keySet().retainAll(own.keySet());
    List<LocalDate> days = List.copyOf(common.keySet());
    if (days.size() < MIN_COMMON_DAYS) {
      return new Result(days, List.of(), Double.NaN, null, List.of(), 0);
    }
    int n = days.size();
    double[] providerPrices = new double[n];
    double[] ownPrices = new double[n];
    double[] ratios = new double[n];
    for (int i = 0; i < n; i++) {
      providerPrices[i] = provider.get(days.get(i));
      ownPrices[i] = own.get(days.get(i));
      ratios[i] = Math.log(providerPrices[i] / ownPrices[i]);
    }
    List<Integer> starts = segmentStarts(ratios);
    List<Change> changes = new ArrayList<>();
    List<LocalDate> outliers = new ArrayList<>();
    int daysOff = 0;
    double median = 0;
    for (int s = 0; s < starts.size(); s++) {
      int end = s + 1 < starts.size() ? starts.get(s + 1) : n;
      double before = median;
      median = median(ratios, starts.get(s), end);
      if (s > 0) {
        changes.add(new Change(days.get(starts.get(s)), starts.get(s), Math.exp(before - median)));
      }
      for (int i = starts.get(s); i < end; i++) {
        double deviation = Math.abs(Math.exp(ratios[i] - median) - 1);
        if (deviation > OUTLIER) {
          outliers.add(days.get(i));
        }
        if (deviation > SMALL_DEVIATION) {
          daysOff++;
        }
      }
    }
    return new Result(days, changes, Math.exp(median), rankCorrelation(returns(providerPrices), returns(ownPrices)),
        outliers, daysOff);
  }

  /** Positions at which a segment of constant adjustment starts, the first one is 0. */
  private static List<Integer> segmentStarts(double[] x) {
    double threshold = Math.log(1 + TOLERANCE);
    List<Integer> starts = new ArrayList<>(List.of(0));
    int core = -1;
    double coreStep = 0;
    int previous = -1;
    for (int i = WINDOW; i <= x.length - WINDOW; i++) {
      double step = median(x, i - WINDOW, i) - median(x, i, i + WINDOW);
      if (Math.abs(step) <= threshold) {
        continue;
      }
      if (core >= 0 && (previous != i - 1 || step > 0 != coreStep > 0)) {
        addStart(starts, x, core);
        core = -1;
      }
      if (core < 0 || Math.abs(step) > Math.abs(coreStep)) {
        core = i;
        coreStep = step;
      }
      previous = i;
    }
    if (core >= 0) {
      addStart(starts, x, core);
    }
    List<Integer> sorted = new ArrayList<>(starts.stream().sorted().distinct().toList());
    mergeEqualSegments(sorted, x, threshold);
    return sorted;
  }

  /** The day near the core that separates the level before it best from the one after it. */
  private static void addStart(List<Integer> starts, double[] x, int core) {
    int low = Math.max(1, core - WINDOW);
    int high = Math.min(x.length - 1, core + WINDOW);
    double before = median(x, core - WINDOW, core);
    double after = median(x, core, core + WINDOW);
    double cost = 0;
    for (int i = low; i < high; i++) {
      cost += Math.abs(x[i] - after);
    }
    int best = low;
    double bestCost = cost;
    for (int k = low + 1; k <= high; k++) {
      cost += Math.abs(x[k - 1] - before) - Math.abs(x[k - 1] - after);
      if (cost < bestCost - 1e-12) {
        best = k;
        bestCost = cost;
      }
    }
    starts.add(best);
  }

  private static void mergeEqualSegments(List<Integer> starts, double[] x, double threshold) {
    int s = 1;
    while (s < starts.size()) {
      int end = s + 1 < starts.size() ? starts.get(s + 1) : x.length;
      double before = median(x, starts.get(s - 1), starts.get(s));
      if (Math.abs(before - median(x, starts.get(s), end)) <= threshold) {
        starts.remove(s);
        s = 1;
      } else {
        s++;
      }
    }
  }

  private static double[] returns(double[] prices) {
    double[] returns = new double[prices.length - 1];
    for (int i = 1; i < prices.length; i++) {
      returns[i - 1] = prices[i] / prices[i - 1] - 1;
    }
    return returns;
  }

  private static Double rankCorrelation(double[] a, double[] b) {
    double[] ranksA = ranks(a);
    double[] ranksB = ranks(b);
    double mean = (a.length + 1) / 2.0;
    double covariance = 0;
    double varianceA = 0;
    double varianceB = 0;
    for (int i = 0; i < a.length; i++) {
      covariance += (ranksA[i] - mean) * (ranksB[i] - mean);
      varianceA += (ranksA[i] - mean) * (ranksA[i] - mean);
      varianceB += (ranksB[i] - mean) * (ranksB[i] - mean);
    }
    return varianceA == 0 || varianceB == 0 ? null : covariance / Math.sqrt(varianceA * varianceB);
  }

  /** Ranks from 1; equal values share the mean of their ranks. */
  private static double[] ranks(double[] values) {
    Integer[] order = new Integer[values.length];
    Arrays.setAll(order, i -> i);
    Arrays.sort(order, (i, k) -> Double.compare(values[i], values[k]));
    double[] ranks = new double[values.length];
    for (int start = 0; start < order.length;) {
      int end = start;
      while (end < order.length && values[order[end]] == values[order[start]]) {
        end++;
      }
      for (int i = start; i < end; i++) {
        ranks[order[i]] = (start + 1 + end) / 2.0;
      }
      start = end;
    }
    return ranks;
  }

  private static double median(double[] x, int from, int to) {
    double[] part = Arrays.copyOfRange(x, from, to);
    Arrays.sort(part);
    return (part[part.length / 2] + part[(part.length - 1) / 2]) / 2;
  }
}
