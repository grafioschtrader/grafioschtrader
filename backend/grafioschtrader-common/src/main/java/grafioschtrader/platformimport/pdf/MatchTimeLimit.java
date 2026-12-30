package grafioschtrader.platformimport.pdf;

import java.time.Duration;
import java.util.function.LongSupplier;

import grafioschtrader.common.GuardedText;

/**
 * How long the templates may work on one document. A template that uses up its share is given up, the others go on
 * until the time of the document is over.
 */
public class MatchTimeLimit {

  private static final Duration PER_DOCUMENT = Duration.ofSeconds(5);
  private static final Duration PER_TEMPLATE = Duration.ofSeconds(1);

  private final LongSupplier clock;
  private final long documentDeadline;
  private final long perTemplateNanos;
  private long templateDeadline;

  /** Starts the time of a document with the limits of the import. */
  public MatchTimeLimit() {
    this(PER_DOCUMENT, PER_TEMPLATE, System::nanoTime);
  }

  /**
   * Starts the time of a document.
   *
   * @param clock a clock like {@link System#nanoTime()}
   */
  public MatchTimeLimit(Duration perDocument, Duration perTemplate, LongSupplier clock) {
    this.clock = clock;
    documentDeadline = clock.getAsLong() + perDocument.toNanos();
    perTemplateNanos = perTemplate.toNanos();
    templateDeadline = documentDeadline;
  }

  /** Starts the share of the next template. */
  void startTemplate() {
    long end = clock.getAsLong() + perTemplateNanos;
    templateDeadline = end - documentDeadline > 0 ? documentDeadline : end;
  }

  boolean isDocumentOver() {
    return clock.getAsLong() - documentDeadline > 0;
  }

  /** Ends the current template when its share is used up. */
  void check() {
    if (clock.getAsLong() - templateDeadline > 0) {
      throw new GuardedText.TooSlowException();
    }
  }

  /** The text for a regular expression of the current template. */
  CharSequence guard(String text) {
    return GuardedText.until(text, templateDeadline, clock);
  }
}
