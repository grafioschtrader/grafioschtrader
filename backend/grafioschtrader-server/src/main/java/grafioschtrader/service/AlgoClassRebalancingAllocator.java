package grafioschtrader.service;

import java.time.LocalDate;
import java.util.*;

/** Selects a bounded number of instruments for one class adjustment, without reading or writing market state. */
public final class AlgoClassRebalancingAllocator {
  public static final double EPSILON = 1e-8;

  private AlgoClassRebalancingAllocator() {
  }

  /**
   * Exposure and weight refer to one distinct security, aggregated across its accounts.
   *
   * @param lowerShare lower limit of the security in percent of the class target amount
   * @param upperShare upper limit of the security in percent of the class target amount
   */
  public record Candidate(int idSecurity, double weight, double exposure, Long volume, boolean eligible,
      double lowerShare, double upperShare) {

    /** A candidate whose limits are the weight plus and minus one class-wide band, filled in by the allocation. */
    public Candidate(int idSecurity, double weight, double exposure, Long volume, boolean eligible) {
      this(idSecurity, weight, exposure, volume, eligible, Double.NaN, Double.NaN);
    }

    private Candidate withBand(double deviation) {
      return new Candidate(idSecurity, weight, exposure, volume, eligible, weight - deviation, weight + deviation);
    }
  }

  /** Positive amounts increase exposure; negative amounts reduce it, regardless of long/short transaction direction. */
  public record Selection(Map<Integer, Double> changes, double residual, String reason) {
  }

  /**
   * Uses target-class amounts for bands. Ranking is fixed before allocation; the first candidate may use its full band
   * capacity before another instrument is selected. The random tie key is independent of input ordering.
   */
  public static Selection allocate(double target, double actual, double deviation, int limit,
      List<Candidate> candidates, int idTop, int idClass, LocalDate date) {
    return allocateAmount(target, target - actual, deviation, limit, candidates, idTop, idClass, date);
  }

  /**
   * Places a class adjustment of a given size rather than the full gap to the class target. A class that only funds the
   * purchase of another class is reduced by that amount, which is less than its distance to its own target; the bands
   * of its instruments are still measured against its target amount.
   *
   * @param target    target amount of the class, the base of the security bands
   * @param requested signed exposure change to place; positive increases, negative reduces
   * @param deviation security band in percentage points of the class target
   * @param limit     maximum number of instruments to trade
   * @return the selected changes and what could not be placed
   */
  public static Selection allocateAmount(double target, double requested, double deviation, int limit,
      List<Candidate> candidates, int idTop, int idClass, LocalDate date) {
    if (!Double.isFinite(deviation) || deviation < 0 || deviation > 100)
      throw new IllegalArgumentException("Invalid security band or trade limit");
    return allocateAmount(target, requested, limit, candidates.stream().map(c -> c.withBand(deviation)).toList(), idTop,
        idClass, date);
  }

  /**
   * Places a class adjustment within the limits each candidate carries. The capacity of a candidate runs from its lower
   * to its upper limit, measured against the class target amount, never above the whole class target, and a candidate
   * weighted 0 is never bought.
   *
   * @param target     target amount of the class, the base of the security limits
   * @param requested  signed exposure change to place; positive increases, negative reduces
   * @param limit      maximum number of instruments to trade
   * @param candidates the instruments of the class with their resolved limits
   * @return the selected changes and what could not be placed
   */
  public static Selection allocateAmount(double target, double requested, int limit, List<Candidate> candidates,
      int idTop, int idClass, LocalDate date) {
    if (limit < 1
        || candidates.stream().anyMatch(c -> !Double.isFinite(c.lowerShare()) || !Double.isFinite(c.upperShare())))
      throw new IllegalArgumentException("Invalid security band or trade limit");
    boolean increasing = requested > 0;
    Comparator<Candidate> order = Comparator.comparingDouble(c -> {
      double drift = target > 0 ? c.exposure() / target * 100 - c.weight() : c.exposure();
      return increasing ? drift : -drift;
    });
    order = order.thenComparing(Comparator.comparingLong(AlgoClassRebalancingAllocator::volume).reversed())
        .thenComparingLong(c -> tieKey(idTop, idClass, date, c.idSecurity())).thenComparingInt(Candidate::idSecurity);
    List<Candidate> ranked = candidates.stream().filter(Candidate::eligible).sorted(order).toList();
    Map<Integer, Double> changes = new LinkedHashMap<>();
    double remaining = Math.abs(requested);
    for (Candidate candidate : ranked) {
      if (remaining <= EPSILON || changes.size() >= limit)
        break;
      double lower = target * Math.max(0, candidate.lowerShare()) / 100;
      double upper = candidate.weight() == 0 ? 0 : target * Math.min(100, candidate.upperShare()) / 100;
      double capacity = Math.max(0, increasing ? upper - candidate.exposure() : candidate.exposure() - lower);
      double amount = Math.min(remaining, capacity);
      if (amount > EPSILON) {
        changes.put(candidate.idSecurity(), increasing ? amount : -amount);
        remaining -= amount;
      }
    }
    String reason = remaining <= EPSILON ? null
        : changes.size() >= limit ? "REBALANCE_TRADE_LIMIT" : "REBALANCE_BAND_OR_ELIGIBILITY_LIMIT";
    return new Selection(Collections.unmodifiableMap(changes), Math.copySign(remaining, requested), reason);
  }

  private static long volume(Candidate candidate) {
    return candidate.volume() == null || candidate.volume() < 0 ? -1 : candidate.volume();
  }

  /** SplitMix64 of hierarchy IDs, valuation day and instrument ID: stable across JVMs and replay tenants. */
  private static long tieKey(int top, int bucket, LocalDate date, int security) {
    long value = ((long) top << 32) ^ bucket ^ date.toEpochDay() * 0x9e3779b97f4a7c15L ^ security;
    value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
    value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
    return value ^ (value >>> 31);
  }
}
