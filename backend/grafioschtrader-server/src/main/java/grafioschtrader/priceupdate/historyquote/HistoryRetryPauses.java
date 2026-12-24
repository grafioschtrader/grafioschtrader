package grafioschtrader.priceupdate.historyquote;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import grafioschtrader.entities.Securitycurrency;

/**
 * The pauses of {@code gt.history.retry.pauses}. They keep an instrument from staying without prices for good when its
 * data source was unavailable long enough to use up {@code gt.history.retry}: the history connector is requested once
 * after each pause. An instrument that still fails after the last pause is left alone until someone repairs it or resets
 * its counter.
 *
 * @param days length of each pause in days, empty when no further attempts are made
 */
public record HistoryRetryPauses(List<Integer> days) {

  private static final String SWITCHED_OFF = "0";
  private static final Pattern FORMAT = Pattern.compile("[1-9][0-9]{0,2}(,[1-9][0-9]{0,2})*");

  /**
   * Reads the value of the global parameter.
   *
   * @param value comma-separated days such as {@code 6,12,20}, or {@code 0} for no further attempts
   * @return the pauses, or empty when the value is malformed
   */
  public static Optional<HistoryRetryPauses> parse(String value) {
    if (SWITCHED_OFF.equals(value)) {
      return Optional.of(new HistoryRetryPauses(List.of()));
    }
    return FORMAT.matcher(value).matches()
        ? Optional.of(new HistoryRetryPauses(Arrays.stream(value.split(",")).map(Integer::valueOf).toList()))
        : Optional.empty();
  }

  /** Records a load the connector answered: the counter and the pauses start over. */
  static void registerSuccess(Securitycurrency<?> securitycurrency) {
    securitycurrency.setRetryHistoryLoad((short) 0);
    securitycurrency.setHistoryPause((short) 0, null);
  }

  /**
   * Records a failed load of the connector. The counter rises up to the limit and not beyond, because the values above
   * it count the failed requests to GTNet. From the limit on, the next pause starts with each failure. A failure during
   * a pause, for example of a manual repair, leaves the planned attempt as it is.
   *
   * @param securitycurrency the instrument, whose counter and pause are changed
   * @param retryBefore      counter before this load
   * @param maxRetry         value of {@code gt.history.retry}
   * @param today            day of the failed load
   */
  void registerFailure(Securitycurrency<?> securitycurrency, short retryBefore, short maxRetry, LocalDate today) {
    boolean limitReachedBefore = retryBefore >= maxRetry;
    short retry = limitReachedBefore ? retryBefore : (short) (retryBefore + 1);
    securitycurrency.setRetryHistoryLoad(retry);
    if (retry < maxRetry) {
      securitycurrency.setHistoryPause((short) 0, null);
      return;
    }
    LocalDate nextAttempt = securitycurrency.getHistoryNextAttempt();
    if (limitReachedBefore && nextAttempt != null && nextAttempt.isAfter(today)) {
      return;
    }
    // The pauses of an earlier outage do not count
    short step = limitReachedBefore ? securitycurrency.getHistoryPauseStep() : 0;
    if (step < days.size()) {
      securitycurrency.setHistoryPause((short) (step + 1), today.plusDays(days.get(step)));
    } else {
      securitycurrency.setHistoryPause(step, null);
    }
  }
}
