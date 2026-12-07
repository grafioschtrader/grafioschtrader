package grafioschtrader.service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Map;
import java.util.TreeSet;

import grafiosch.webpush.WebPushOutcome;
import tools.jackson.databind.json.JsonMapper;

/**
 * Per-device progress of the push step of one alarm, stored as JSON in {@code algo_message_alert.push_progress}. A
 * retry addresses only the subscriptions still pending, so a device that accepted is not sent the alarm again.
 *
 * @param pending  subscription ids still to be sent to
 * @param accepted subscription ids whose push service accepted the alarm
 * @param dropped  subscription ids that are gone, rejected or vanished
 */
record AlgoAlarmPushProgress(TreeSet<Integer> pending, TreeSet<Integer> accepted, TreeSet<Integer> dropped) {

  /** Outcomes of the push step, the values of {@code algo_message_alert.push_outcome}. */
  enum Outcome {
    ACCEPTED, PARTIAL, REJECTED, NO_DEVICE, DISABLED, EXPIRED
  }

  /** How long after the alarm a push still makes sense; the TTL is the time remaining to it. */
  static final Duration PUSH_WINDOW = Duration.ofHours(24);

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The first attempt: every subscription of the recipient is pending. */
  static AlgoAlarmPushProgress start(Collection<Integer> subscriptionIds) {
    return new AlgoAlarmPushProgress(new TreeSet<>(subscriptionIds), new TreeSet<>(), new TreeSet<>());
  }

  /**
   * Applies the outcomes of one send. {@code ACCEPTED} moves an id to {@code accepted}, {@code GONE} and
   * {@code REJECTED} to {@code dropped}, {@code TRANSIENT} keeps it pending. A pending id without outcome belongs to a
   * row that vanished meanwhile and is dropped.
   *
   * @param outcomes the outcome per addressed subscription id
   * @return the new progress
   */
  AlgoAlarmPushProgress apply(Map<Integer, WebPushOutcome> outcomes) {
    TreeSet<Integer> newPending = new TreeSet<>();
    TreeSet<Integer> newAccepted = new TreeSet<>(accepted);
    TreeSet<Integer> newDropped = new TreeSet<>(dropped);
    for (Integer id : pending) {
      WebPushOutcome outcome = outcomes.get(id);
      if (outcome == WebPushOutcome.ACCEPTED) {
        newAccepted.add(id);
      } else if (outcome == WebPushOutcome.TRANSIENT) {
        newPending.add(id);
      } else {
        newDropped.add(id);
      }
    }
    return new AlgoAlarmPushProgress(newPending, newAccepted, newDropped);
  }

  /** Whether no subscription is pending; not named as a bean property, so it stays out of the JSON. */
  boolean done() {
    return pending.isEmpty();
  }

  /** The outcome of a complete step: all accepted, some accepted, or none accepted. */
  Outcome completedOutcome() {
    if (accepted.isEmpty()) {
      return Outcome.REJECTED;
    }
    return dropped.isEmpty() ? Outcome.ACCEPTED : Outcome.PARTIAL;
  }

  /** The outcome when push became unavailable between two attempts. */
  Outcome unavailableOutcome() {
    return accepted.isEmpty() ? Outcome.DISABLED : Outcome.PARTIAL;
  }

  /**
   * The time a push of the alarm may still be delivered: the remainder of {@link #PUSH_WINDOW} after the alarm.
   *
   * @param alertTime time of the alarm, UTC; null counts as now
   * @param now       the current time, UTC
   * @return the remaining time, negative when the window has passed
   */
  static Duration remaining(LocalDateTime alertTime, LocalDateTime now) {
    return Duration.between(now, (alertTime == null ? now : alertTime).plus(PUSH_WINDOW));
  }

  /** Whether a push outcome counts as delivered for an alarm that has no other channel. */
  static boolean isSuccess(String outcome) {
    return Outcome.ACCEPTED.name().equals(outcome) || Outcome.PARTIAL.name().equals(outcome);
  }

  /** Outcomes after which a retry starts the push step anew, so a device registered afterwards receives the alarm. */
  static boolean resetsOnRetry(String outcome) {
    return Outcome.NO_DEVICE.name().equals(outcome) || Outcome.DISABLED.name().equals(outcome)
        || Outcome.REJECTED.name().equals(outcome);
  }

  String toJson() {
    return JSON.writeValueAsString(this);
  }

  static AlgoAlarmPushProgress fromJson(String json) {
    return json == null ? null : JSON.readValue(json, AlgoAlarmPushProgress.class);
  }
}
