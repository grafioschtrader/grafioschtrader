package grafioschtrader.common;

import java.time.Duration;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * A text on which a regular expression somebody else wrote can be given up. An expression with excessive backtracking
 * runs practically forever and does not react to an interrupt by itself; it only ever asks its text for the next
 * character, so the text is the place to stop it: when the thread is interrupted or a time limit is over.
 */
public final class GuardedText implements CharSequence {

  /** Asking for the time is slower than reading a character, so it is done only once per this many characters. */
  private static final int TIME_CHECK_MASK = 0x3FF;

  private final String text;
  private final long deadlineNanos;
  private final LongSupplier clock;
  private int reads;

  private GuardedText(String text, long deadlineNanos, LongSupplier clock) {
    this.text = text;
    this.deadlineNanos = deadlineNanos;
    this.clock = clock;
  }

  /** The matching was given up. */
  public static class TooSlowException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    public TooSlowException() {
      super("Regular expression given up: it takes too long");
    }
  }

  /** A text whose matching ends only when the thread is interrupted. */
  public static GuardedText untilInterrupted(String text) {
    return new GuardedText(text, System.nanoTime() + Duration.ofDays(1).toNanos(), System::nanoTime);
  }

  /**
   * A text whose matching ends at a point in time that several texts can share.
   *
   * @param deadlineNanos the end as a value of the clock
   * @param clock         a clock like {@link System#nanoTime()}
   */
  public static GuardedText until(String text, long deadlineNanos, LongSupplier clock) {
    return new GuardedText(text, deadlineNanos, clock);
  }

  /** Tells whether the whole text matches the pattern. */
  public static boolean matches(Pattern pattern, String text, Duration limit) {
    return pattern.matcher(new GuardedText(text, System.nanoTime() + limit.toNanos(), System::nanoTime)).matches();
  }

  @Override
  public char charAt(int index) {
    if (Thread.currentThread().isInterrupted()
        || (++reads & TIME_CHECK_MASK) == 0 && clock.getAsLong() - deadlineNanos > 0) {
      throw new TooSlowException();
    }
    return text.charAt(index);
  }

  @Override
  public int length() {
    return text.length();
  }

  @Override
  public CharSequence subSequence(int start, int end) {
    return text.substring(start, end);
  }

  @Override
  public String toString() {
    return text;
  }
}
