package grafioschtrader.service;

import java.util.function.Supplier;

/**
 * Wall time a replay spends in each of its steps, for the simulation run log. A step is booked inclusive of everything
 * it calls: a step started while another one is running books nothing of its own, so a valuation inside the mean
 * reversion counts as mean reversion and the sums stay disjoint. What no step covers - the loop, the progress writes,
 * the cancellation checks - is the difference between the worker duration and the sum of the steps.
 *
 * <p>
 * One instance belongs to one worker thread and is not thread safe.
 * </p>
 */
public class AlgoReplayTiming {

  /** The measured steps of a replay; the names are stored in {@code algo_simulation_run_log.failed_step}. */
  public enum Step {
    /** From entering the worker to the first timeline date: reset, opening valuation, state and schedules. */
    INIT,
    /** Valuations not made inside another step, i.e. those of the liquidation phase. */
    VALUATION,
    /** Initial purchase, checkpoints and their follow-up days. */
    REBALANCING,
    /** Evaluation and execution of the exposure signals. */
    EXPOSURE,
    /** Evaluation and fills of the mean reversion strategies. */
    MEAN_REVERSION,
    /** Dividends, terminal events, custody fees, standing orders and overdraft interest. */
    INCOME,
    /** Valuation series, metrics and the final result row. */
    FINISH
  }

  private final long[] nanos = new long[Step.values().length];
  private Step current;
  private long startedAt;
  private Step failedStep;

  /**
   * Starts a step unless another one is running, in which case the time belongs to that one.
   *
   * @param step the step that begins
   */
  public void begin(Step step) {
    if (current == null) {
      current = step;
      startedAt = System.nanoTime();
    }
  }

  /** Ends the running step, if any, and books its time. */
  public void end() {
    if (current != null) {
      nanos[current.ordinal()] += System.nanoTime() - startedAt;
      current = null;
    }
  }

  /**
   * Runs work as the given step, or as part of the running step when one is running.
   *
   * @param step the step the work belongs to
   * @param work the work
   * @return what the work returned
   */
  public <T> T measure(Step step, Supplier<T> work) {
    if (current != null) {
      return work.get();
    }
    begin(step);
    try {
      return work.get();
    } catch (RuntimeException | Error e) {
      failedStep = step;
      throw e;
    } finally {
      end();
    }
  }

  /**
   * Runs work as the given step, or as part of the running step when one is running.
   *
   * @param step the step the work belongs to
   * @param work the work
   */
  public void measure(Step step, Runnable work) {
    measure(step, () -> {
      work.run();
      return null;
    });
  }

  /**
   * Records the step a failure leaves behind - the one that threw, or the one still open - and closes it, so that its
   * time up to the failure is booked.
   */
  public void markFailed() {
    if (failedStep == null) {
      failedStep = current;
    }
    end();
  }

  /** @return the step a failure occurred in, or null when none failed or the failure was outside every step */
  public Step failedStep() {
    return failedStep;
  }

  /**
   * @param step a step
   * @return the time booked for it, in whole milliseconds
   */
  public int millis(Step step) {
    return (int) Math.min(Integer.MAX_VALUE, nanos[step.ordinal()] / 1_000_000L);
  }
}
