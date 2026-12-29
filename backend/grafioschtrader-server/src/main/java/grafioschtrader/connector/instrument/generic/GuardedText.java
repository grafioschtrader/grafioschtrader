package grafioschtrader.connector.instrument.generic;

import java.time.Duration;
import java.util.regex.Pattern;

/**
 * A text on which a regular expression of a connector definition can be given up. An expression with excessive
 * backtracking runs practically forever and does not react to an interrupt by itself; it only ever asks its text for
 * the next character, so the text is the place to stop it: when the thread is interrupted or a time limit is over.
 */
final class GuardedText implements CharSequence {

  /** Asking for the time is slower than reading a character, so it is done only once per this many characters. */
  private static final int TIME_CHECK_MASK = 0x3FF;

  private final String text;
  private final long deadlineNanos;
  private int reads;

  private GuardedText(String text, long deadlineNanos) {
    this.text = text;
    this.deadlineNanos = deadlineNanos;
  }

  /** A text whose matching ends only when the thread is interrupted. */
  static GuardedText untilInterrupted(String text) {
    return new GuardedText(text, System.nanoTime() + Duration.ofDays(1).toNanos());
  }

  /** Tells whether the whole text matches the pattern. */
  static boolean matches(Pattern pattern, String text, Duration limit) {
    return pattern.matcher(new GuardedText(text, System.nanoTime() + limit.toNanos())).matches();
  }

  @Override
  public char charAt(int index) {
    if (Thread.currentThread().isInterrupted()
        || (++reads & TIME_CHECK_MASK) == 0 && System.nanoTime() - deadlineNanos > 0) {
      throw new IllegalStateException("Regular expression given up: it takes too long");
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
