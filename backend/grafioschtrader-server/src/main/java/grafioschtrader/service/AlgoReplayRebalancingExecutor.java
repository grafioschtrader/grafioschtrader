package grafioschtrader.service;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.algo.RebalancingPlan;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Transaction;
import grafioschtrader.exceptions.TransactionLimitExceededException;
import grafioschtrader.types.AlgoEventType;
import grafioschtrader.types.AlgoRebalancingTrigger;
import grafioschtrader.types.AlgoRecommendationAction;
import grafioschtrader.types.TransactionType;

/**
 * Executes the rebalancing phases of a historical replay: initial purchase of cash-only openings, periodic checkpoints,
 * follow-up completion of underfunded purchases and booking of the resulting plan lines.
 */
@Service
public class AlgoReplayRebalancingExecutor {

  /** Rationale of a rebalancing that was refused for a reason other than being unconfigured. */
  private static final String RATIONALE_REBALANCE_UNAVAILABLE = "REPLAY_REBALANCE_UNAVAILABLE";

  /** Rationale of the one row that names what the initial purchase never managed to buy. */
  private static final String RATIONALE_PURCHASE_INCOMPLETE = "REPLAY_PURCHASE_INCOMPLETE";

  /** Details of a fill the settling account could only pay a part of, so the order was cut down to it. */
  private static final String RATIONALE_ORDER_REDUCED = "REPLAY_ORDER_REDUCED";

  /**
   * Trading days the initial purchase may take. An order decided at a close is filled at the next one, so the phase
   * legitimately spans more than a single day; a line that cannot be funded at all must not hold it open for the rest
   * of the run. Only purchases still missing are retried, never the drift of an instrument inside its security band.
   */
  private static final int MAX_INITIAL_PURCHASE_DAYS = 5;

  /** Rationale of the plan row of a trading day that completes the purchases of the preceding checkpoint. */
  private static final String RATIONALE_REBALANCE_FOLLOW_UP = "REPLAY_REBALANCE_FOLLOW_UP";

  /**
   * Trading days after a checkpoint on which its unpaid purchases are completed. Money a sale of the checkpoint
   * released is spendable from the following day, so one day usually suffices; the bound keeps a purchase that cannot
   * be funded at all from being retried until the next checkpoint.
   */
  private static final int MAX_REBALANCE_FOLLOW_UP_DAYS = 5;

  /** Follow-up days that are tried without a fill, because the proceeds of the checkpoint's sales may still settle. */
  private static final int SETTLEMENT_FOLLOW_UP_DAYS = 2;

  private final AlgoRebalancingService rebalancing;
  private final AlgoReplayBooking booking;
  private final AlgoReplayCalendar calendar;

  public AlgoReplayRebalancingExecutor(AlgoRebalancingService rebalancing, AlgoReplayBooking booking,
      AlgoReplayCalendar calendar) {
    this.rebalancing = rebalancing;
    this.booking = booking;
    this.calendar = calendar;
  }

  /** Runs either the initial purchase phase or the periodic checkpoint / follow-up phase for one trading day. */
  void executeDay(AlgoReplayState state, LocalDate date) {
    if (state.initialPurchaseRequired && !state.initialPurchaseSettled) {
      purchaseInitial(state, date);
    } else {
      rebalance(state, date);
    }
  }

  /**
   * The one-time purchase of an environment that opened without positions. It is sized by the rebalancing rules - the
   * same targets, the same tolerance - but it is not a rebalancing: it is not gated by the checkpoint interval, it
   * retries the lines it could not fill, and it is what starts the interval once it is done.
   *
   * <p>
   * The phase only buys. The first attempt sizes every instrument to its exact target; a retry completes only an
   * instrument not held yet or one outside its security band. The price moves between the close an order is decided at
   * and the close it is filled at, so an exact target is never met, and chasing it would sell the winners and buy the
   * losers in small orders every day until the attempts run out. That drift is left to the first checkpoint.
   * </p>
   *
   * <p>
   * A tactical bucket is not bought in here. Its positions are opened by the entry strategy that makes it tactical, so
   * a cash-only environment whose buckets are all tactical performs no purchase at all and waits for its strategies,
   * which is correct rather than a missing buy.
   * </p>
   */
  private void purchaseInitial(AlgoReplayState state, LocalDate date) {
    if (!state.rebalancingConfigured) {
      state.initialPurchaseSettled = true;
      return;
    }
    RebalancingPlan plan;
    try {
      // The purchase is not a checkpoint, so the plan is asked to treat this very day as the last redeployment.
      state.measurement.checkpoints++;
      plan = rebalancing.initialPlan(state.idTenant(), state.algoTop, date, state.locale, state.market,
          state.initialPurchaseAttempts > 0, AlgoExposureSignalService.initialScales(state));
    } catch (DataViolationException e) {
      state.write(AlgoEventType.UNAVAILABLE, date, null, null, null, null, null, null, RATIONALE_REBALANCE_UNAVAILABLE,
          booking.describe(e, state.locale));
      settleInitialPurchase(state, date, List.of());
      return;
    }
    List<RebalancingPlan.Line> due = bookingOrder(plan).stream()
        .filter(line -> line.action() == AlgoRecommendationAction.REBALANCE_BUY && tradableOn(state, line, date))
        .toList();
    if (due.isEmpty() || state.initialPurchaseAttempts >= MAX_INITIAL_PURCHASE_DAYS) {
      settleInitialPurchase(state, date, due.isEmpty() ? List.of() : due);
      return;
    }
    state.initialPurchaseAttempts++;
    state.write(AlgoEventType.ALLOCATION_PLAN, date, null, null, null, null, null, plan.currency(),
        AlgoRebalancingTrigger.INITIAL.name());
    for (RebalancingPlan.Line line : due) {
      bookLine(state, date, line, AlgoEventType.ALLOCATION_FILL);
    }
  }

  /**
   * Ends the purchase phase and starts the checkpoint interval at the day it completed, so the first rebalancing falls
   * one interval after the portfolio was established and not one interval after the environment was opened.
   *
   * @param state    the running replay
   * @param date     the day the phase ended on
   * @param unfilled lines still outside their tolerance after the allowed attempts, named in one row so the reader
   *                 knows the portfolio never reached its targets
   */
  private void settleInitialPurchase(AlgoReplayState state, LocalDate date, List<RebalancingPlan.Line> unfilled) {
    state.initialPurchaseSettled = true;
    state.lastRebalancedOn = date;
    if (!unfilled.isEmpty()) {
      state.write(AlgoEventType.UNAVAILABLE, date, null, null, null, null, null, null, RATIONALE_PURCHASE_INCOMPLETE,
          unfilled.stream().map(RebalancingPlan.Line::label).collect(Collectors.joining(", ")));
    }
  }

  private void rebalance(AlgoReplayState state, LocalDate date) {
    // A hierarchy without a rebalancing strategy is a normal configuration; only its instruments are traded. That
    // case is decided before the call, so everything the plan still refuses is a real impediment and is reported.
    if (!state.rebalancingConfigured) {
      return;
    }
    RebalancingPlan plan;
    try {
      // The cheap half of the question first: building a plan values every position and reads a quote per instrument
      // and per currency pair, which a day between two checkpoints has no use for.
      if (!rebalancing.isCheckpointDue(state.idTenant(), state.algoTop, date, state.lastRebalancedOn)) {
        if (!state.rebalanceFollowUpClasses.isEmpty()) {
          completeCheckpoint(state, date);
        }
        return;
      }
      state.measurement.checkpoints++;
      plan = rebalancing.plan(state.idTenant(), state.algoTop, date, state.locale, state.lastRebalancedOn, state.market,
          state.exposureScales);
    } catch (DataViolationException e) {
      // A configuration that cannot be compared is named once per interval rather than once per day, which is why the
      // interval advances here too.
      state.lastRebalancedOn = date;
      state.write(AlgoEventType.UNAVAILABLE, date, null, null, null, null, null, null, RATIONALE_REBALANCE_UNAVAILABLE,
          booking.describe(e, state.locale));
      return;
    }
    // The checkpoint was evaluated, so the next one is one interval away whether or not anything was traded.
    // Advancing only on a traded day would ask a checkpoint that found nothing again on the following day.
    LocalDate previousCheckpoint = state.lastRebalancedOn;
    state.checkpointPostponed = false;
    state.lastRebalancedOn = date;
    state.rebalanceFollowUpClasses.clear();
    state.rebalanceFollowUpAttempts = 0;
    if (plan.trigger() == AlgoRebalancingTrigger.NONE) {
      recordClassResiduals(state, date, plan, Map.of(), null);
      return;
    }
    state.write(AlgoEventType.REBALANCE_PLAN, date, null, null, null, null, null, plan.currency(),
        plan.trigger().name());
    Map<Integer, Double> executed = new HashMap<>();
    for (RebalancingPlan.Line line : bookingOrder(plan)) {
      executed.merge(line.idParentNode(), bookLine(state, date, line, AlgoEventType.REBALANCE_FILL), Double::sum);
    }
    state.rebalanceFollowUpClasses.addAll(recordClassResiduals(state, date, plan, executed, null));
    if (state.checkpointPostponed) {
      // The follow-up completes purchases only, a sale refused for a pending security action would wait an interval.
      state.lastRebalancedOn = previousCheckpoint;
    }
  }

  /**
   * Completes on a later trading day the purchases a checkpoint could not pay for. A rebalancing books its sales and
   * purchases on the same day, but the proceeds of a sale are spendable only from the following day, so a purchase that
   * depends on them is cut down to the cash already there. Without this step the remainder would wait a whole interval
   * for the next checkpoint.
   *
   * <p>
   * Only purchases of the classes the checkpoint left short are booked. The plan sizes those classes towards their
   * target without the tolerance, because the decision was already taken; sales are not repeated, since they never
   * depend on money arriving. The interval is not moved: the checkpoint remains the day the portfolio was compared.
   * </p>
   *
   * @param state the running replay
   * @param date  the day of the follow-up decision
   */
  private void completeCheckpoint(AlgoReplayState state, LocalDate date) {
    RebalancingPlan plan;
    try {
      state.measurement.checkpoints++;
      plan = rebalancing.followUpPlan(state.idTenant(), state.algoTop, date, state.locale, state.lastRebalancedOn,
          state.market, Set.copyOf(state.rebalanceFollowUpClasses), state.exposureScales);
    } catch (DataViolationException e) {
      state.rebalanceFollowUpClasses.clear();
      return;
    }
    Set<Integer> classes = Set.copyOf(state.rebalanceFollowUpClasses);
    List<RebalancingPlan.Line> due = bookingOrder(plan).stream()
        .filter(
            line -> classes.contains(line.idParentNode()) && !line.reducesExposure() && line.recommendedUnits() != 0)
        .toList();
    state.rebalanceFollowUpClasses.clear();
    if (due.isEmpty()) {
      return;
    }
    state.rebalanceFollowUpAttempts++;
    state.write(AlgoEventType.REBALANCE_PLAN, date, null, null, null, null, null, plan.currency(),
        RATIONALE_REBALANCE_FOLLOW_UP);
    Map<Integer, Double> executed = new HashMap<>();
    for (RebalancingPlan.Line line : due) {
      executed.merge(line.idParentNode(), bookLine(state, date, line, AlgoEventType.REBALANCE_FILL), Double::sum);
    }
    Set<Integer> stillShort = recordClassResiduals(state, date, plan, executed, classes);
    // A sale of the checkpoint fills at the next close and is spendable the day after, so its proceeds can arrive on
    // the second follow-up day at the earliest. A later day that still buys nothing has no money to wait for.
    boolean progressed = executed.values().stream().anyMatch(amount -> Math.abs(amount) > 1e-8);
    if ((progressed || state.rebalanceFollowUpAttempts < SETTLEMENT_FOLLOW_UP_DAYS)
        && state.rebalanceFollowUpAttempts < MAX_REBALANCE_FOLLOW_UP_DAYS) {
      state.rebalanceFollowUpClasses.addAll(stillShort);
    }
  }

  /**
   * Amounts use decision-day exposure so rounding and funding shortfalls can be compared with the requested plan.
   *
   * @param state    the running replay
   * @param date     the day of the decision
   * @param plan     the plan that was executed
   * @param executed exposure change actually booked, by AlgoAssetclass id
   * @param only     the classes to report, or null for every class of the plan
   * @return the classes whose purchase was left short by the execution alone, which a later day can complete
   */
  private Set<Integer> recordClassResiduals(AlgoReplayState state, LocalDate date, RebalancingPlan plan,
      Map<Integer, Double> executed, Set<Integer> only) {
    Set<Integer> purchaseShortfalls = new TreeSet<>();
    for (var adjustment : plan.classAdjustments()) {
      if (only != null && !only.contains(adjustment.idNode())) {
        continue;
      }
      double filled = executed.getOrDefault(adjustment.idNode(), 0.0);
      double residual = adjustment.requestedAdjustment() - filled;
      if (residual > 1e-8 && adjustment.requestedAdjustment() > 0 && adjustment.limitingReason() == null) {
        purchaseShortfalls.add(adjustment.idNode());
      }
      if (Math.abs(residual) > 1e-8) {
        state.write(AlgoEventType.UNAVAILABLE, date, null, null, null, null, residual, plan.currency(),
            "REBALANCE_RESIDUAL",
            String.format(Locale.ROOT, "class=%d requested=%.2f planned=%.2f executed=%.2f residual=%.2f reason=%s",
                adjustment.idNode(), adjustment.requestedAdjustment(), adjustment.plannedAdjustment(), filled, residual,
                adjustment.limitingReason() == null ? "REBALANCE_EXECUTION_SHORTFALL" : adjustment.limitingReason()));
      }
    }
    return purchaseShortfalls;
  }

  /**
   * The executable lines of a plan in the order they have to be booked: reductions first, the same order the live
   * notification raises them in.
   *
   * <p>
   * It buys less than it looks like it does. The overdraft guard of the write path takes the balance <em>before</em>
   * the day of the order, so a sale booked on the same day as a purchase does not raise what that purchase may spend;
   * it only stops the account from being read as lower. Money a sale released is available from the following day, and
   * a purchase that cannot be paid on the day itself is funded out of the other accounts of the environment instead.
   * </p>
   *
   * @param plan the comparison to execute
   * @return the lines to book, sells before buys
   */
  private static List<RebalancingPlan.Line> bookingOrder(RebalancingPlan plan) {
    return plan.executableLines().stream()
        .sorted(Comparator.comparing((RebalancingPlan.Line line) -> !line.reducesExposure())).toList();
  }

  private double bookLine(AlgoReplayState state, LocalDate date, RebalancingPlan.Line line, AlgoEventType fillType) {
    Security security = state.securities.get(line.idSecuritycurrency());
    if (security == null || !calendar.isTradableOn(state, security, date)) {
      return 0;
    }
    TransactionType type = line.action() == AlgoRecommendationAction.REBALANCE_BUY ? TransactionType.ACCUMULATE
        : TransactionType.REDUCE;
    try {
      Transaction fill = booking.book(state, security, null, Math.abs(line.recommendedUnits()), type, date);
      state.write(fillType, date, null, security.getId(), fill.getUnits(), fill.getQuotation(),
          line.recommendedAmount(), state.tenant.getCurrency(), line.rationale(),
          state.fx.details(fill.getAlgoFillId(), state.lastFillWasReduced ? RATIONALE_ORDER_REDUCED : null));
      return line.exposureChange() * Math.min(1, Math.abs(fill.getUnits() / line.recommendedUnits()));
    } catch (TransactionLimitExceededException | AlgoReplayFx.Failure e) {
      throw e;
    } catch (Exception e) {
      if (e.getMessage() != null && e.getMessage().contains("REPLAY_CUSTODY_FAILED")) {
        throw new IllegalArgumentException(e.getMessage(), e);
      }
      state.checkpointPostponed |= AlgoReplayBooking.ACTION_PENDING.equals(e.getMessage());
      state.write(AlgoEventType.UNAVAILABLE, date, null, security.getId(), null, null, null, null,
          AlgoReplayBooking.rationaleOf(e), booking.detailsOf(e, state.locale));
    }
    return 0;
  }

  private boolean tradableOn(AlgoReplayState state, RebalancingPlan.Line line, LocalDate date) {
    Security security = state.securities.get(line.idSecuritycurrency());
    return security != null && calendar.isTradableOn(state, security, date);
  }
}
