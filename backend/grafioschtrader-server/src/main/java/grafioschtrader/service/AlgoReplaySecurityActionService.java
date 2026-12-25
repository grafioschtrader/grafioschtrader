package grafioschtrader.service;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;

import grafioschtrader.entities.Security;
import grafioschtrader.entities.Transaction;
import grafioschtrader.repository.SecurityActionApplicationJpaRepository;
import grafioschtrader.repository.SimulationSourceRepository;
import grafioschtrader.service.AlgoReplayInputs.ReplayAction;
import grafioschtrader.service.AlgoReplayInputs.ReplayAllotment;
import grafioschtrader.service.AlgoReplaySecurityActionBooking.Booked;
import grafioschtrader.service.AlgoReplaySecurityActionBooking.Converted;
import grafioschtrader.service.AlgoReplaySecurityActionBooking.Merged;
import grafioschtrader.types.AlgoEventType;
import grafioschtrader.types.SecurityActionType;

/**
 * The security action step of a replay day. It books the ISIN changes, spin-offs and mergers of held positions. An
 * action that cannot be booked is reported when it concerns a held position, so that a result which ignores it says so.
 */
@Service
public class AlgoReplaySecurityActionService {

  /** Convention of a run that left out a security action or whose opening ledger seems to lack one. */
  static final String INCOMPLETE = "REPLAY_SECURITY_ACTIONS_INCOMPLETE";

  private static final String RATIONALE_SPIN_OFF = "REPLAY_ACTION_SPIN_OFF";
  private static final String RATIONALE_ISIN_CHANGE = "REPLAY_ACTION_ISIN_CHANGE";
  private static final String RATIONALE_MERGER = "REPLAY_ACTION_MERGER";
  private static final String RATIONALE_HISTORY_BASIS = "REPLAY_ACTION_HISTORY_BASIS";
  private static final String RATIONALE_NOT_BOOKED = "REPLAY_ACTION_NOT_BOOKED";
  private static final String RATIONALE_BEFORE_OPENING = "REPLAY_ACTION_BEFORE_OPENING";

  /** Days around the ex-date in which a purchase of the target counts as the recorded spin-off. */
  private static final int RECORDED_WINDOW_DAYS = 10;

  /** Names the day the strategies decide again after a spin-off or merger. */
  private static final String DECISIONS_CONTINUE = "gt.simulation.action.decisions.continue";

  /** States the fraction of a unit that an ISIN change or merger settled in cash. */
  private static final String FRACTION_SOLD = "gt.simulation.action.fraction";

  /** States the cash part of a merger per old unit. */
  private static final String CASH_PER_UNIT = "gt.simulation.action.cash";

  private final AlgoReplaySecurityActionBooking booking;
  private final SimulationSourceRepository source;
  private final SecurityActionApplicationJpaRepository applications;
  private final MessageSource messageSource;

  public AlgoReplaySecurityActionService(AlgoReplaySecurityActionBooking booking, SimulationSourceRepository source,
      SecurityActionApplicationJpaRepository applications, MessageSource messageSource) {
    this.booking = booking;
    this.source = source;
    this.applications = applications;
    this.messageSource = messageSource;
  }

  /**
   * Carries out or reports the actions whose day has come, before anything else of that day is booked. An old security
   * that ends before an action the run leaves out is sold at its last close on that end, so its position is examined on
   * the earlier of the two days. The exposure signals switch to the security of the day, whether or not it is held.
   *
   * @param state the run
   * @param date  the day the replay is about to process
   */
  void process(AlgoReplayState state, LocalDate date) {
    AlgoExposureSignalService.followInstrumentLine(state, date);
    // The report of an action on a security that an ISIN change delivers the same day needs the converted units
    List<ReplayAction> due = state.openActions.stream().filter(action -> !dueOn(state, action).isAfter(date))
        .sorted(Comparator.comparing(ReplayAction::date).thenComparing(action -> deliveredThatDay(state, action)))
        .toList();
    if (due.isEmpty()) {
      return;
    }
    state.openActions.removeAll(due);
    for (ReplayAction action : due) {
      if (action.carriedOut()) {
        carryOut(state, action);
        continue;
      }
      List<Transaction> ledger = source.transactions(state.idTenant(), date.plusDays(1));
      double held = heldUnits(state, action, entitledThrough(state, action), ledger);
      if (held > 0) {
        report(state, action, date, held, RATIONALE_NOT_BOOKED);
      }
    }
  }

  private void carryOut(AlgoReplayState state, ReplayAction action) {
    switch (action.type()) {
    case ISIN_CHANGE -> isinChange(state, action);
    case SPIN_OFF -> spinOff(state, action);
    case MERGER -> merger(state, action);
    }
  }

  /** Books a spin-off after the income of the days before it, then continues the state of the run and reports it. */
  private void spinOff(AlgoReplayState state, ReplayAction action) {
    state.dividends.processThrough(action.date().minusDays(1));
    List<Booked> booked = booking.bookSpinOff(state, action);
    if (booked.isEmpty()) {
      return;
    }
    state.carryOver(action, booked.stream().mapToDouble(Booked::parentUnits).sum());
    for (Booked account : booked) {
      state.write(AlgoEventType.SECURITY_ACTION, action.date(), null, action.idOld(), account.parentUnits(),
          action.oldPrice(), account.cashChange(), account.currency(), RATIONALE_SPIN_OFF,
          received(state, action, account.parentUnits()));
    }
  }

  /** Books an ISIN change like {@link #spinOff}. Its units are entitled to a distribution of the successor that day. */
  private void isinChange(AlgoReplayState state, ReplayAction action) {
    state.dividends.processThrough(action.date().minusDays(1));
    List<Converted> converted = booking.bookIsinChange(state, action);
    if (converted.isEmpty()) {
      return;
    }
    state.carryOver(action, converted.stream().flatMap(account -> account.fractions().stream()).toList());
    Security successor = state.securities.get(action.idNew());
    for (Converted account : converted) {
      Booked booked = account.account();
      state.dividends.addEntitlement(action.idOld(), successor, action.date(), booked.idSecurityaccount(),
          account.cashaccount(), account.remainingUnits());
      state.write(AlgoEventType.SECURITY_ACTION, action.date(), null, action.idOld(), booked.parentUnits(),
          action.oldPrice(), booked.cashChange(), booked.currency(), RATIONALE_ISIN_CHANGE,
          replacedBy(state, action, successor, account.successorUnits(), account.soldFraction()));
    }
  }

  /**
   * Books a merger like {@link #spinOff}. The delivered units get no distribution of that day, because they did not
   * exist before. A signal target on the old security ends also when the run holds none of it.
   */
  private void merger(AlgoReplayState state, ReplayAction action) {
    state.dividends.processThrough(action.date().minusDays(1));
    List<Merged> merged = booking.bookMerger(state, action);
    AlgoExposureSignalService.drop(state, action.idOld());
    if (merged.isEmpty()) {
      return;
    }
    double saleQuote = merged.getFirst().amounts().saleQuote();
    state.carryOverMerger(action, saleQuote, merged.stream().mapToDouble(m -> m.amounts().successorUnits()).sum(),
        merged.stream().mapToDouble(m -> m.amounts().fraction()).sum());
    for (Merged account : merged) {
      Booked booked = account.account();
      state.write(AlgoEventType.SECURITY_ACTION, action.date(), null, action.idOld(), booked.parentUnits(), saleQuote,
          booked.cashChange(), booked.currency(), RATIONALE_MERGER, consideration(state, action, account.amounts()));
    }
  }

  /** What one securities account received in a merger, and when the strategies continue. */
  private String consideration(AlgoReplayState state, ReplayAction action, MergerLegs.Amounts amounts) {
    List<String> parts = new ArrayList<>();
    if (action.idNew() != null) {
      parts.add(replacedBy(state, action, state.securities.get(action.idNew()), amounts.successorUnits(),
          amounts.fraction()));
    }
    if (action.cashAmount() != null) {
      Object[] cash = { price(state, action.cashAmount()), state.securities.get(action.idOld()).getCurrency() };
      parts.add(messageSource.getMessage(CASH_PER_UNIT, cash, CASH_PER_UNIT, state.locale));
    }
    return withResumption(state, action, String.join(", ", parts));
  }

  /** What one securities account got for its units, such as {@code 10.5 GE Aerospace (10:1), fraction 0.5 at 41.00}. */
  private String replacedBy(AlgoReplayState state, ReplayAction action, Security successor, double successorUnits,
      double soldFraction) {
    var units = new DecimalFormat("0.####", DecimalFormatSymbols.getInstance(state.locale));
    String details = units.format(successorUnits) + " " + successor.getName() + " (" + action.fromFactor() + ":"
        + action.toFactor() + ")";
    if (soldFraction == 0) {
      return details;
    }
    Object[] fraction = { units.format(soldFraction), price(state, action.fractionPrice()) };
    return details + ", " + messageSource.getMessage(FRACTION_SOLD, fraction, FRACTION_SOLD, state.locale);
  }

  private static String price(AlgoReplayState state, double price) {
    return new DecimalFormat("0.00####", DecimalFormatSymbols.getInstance(state.locale)).format(price);
  }

  /** What one securities account received, such as {@code 25 GE Vernova (4:1)}, and when the strategies continue. */
  private String received(AlgoReplayState state, ReplayAction action, double parentUnits) {
    var format = new DecimalFormat("0.####", DecimalFormatSymbols.getInstance(state.locale));
    String details = action.allotments().stream()
        .map(target -> format.format(parentUnits * target.ratio()) + " "
            + state.securities.get(target.idSecurity()).getName() + " (" + target.fromFactor() + ":"
            + target.toFactor() + ")")
        .collect(Collectors.joining(", "));
    return withResumption(state, action, details);
  }

  /** Adds the day the strategies decide again when the delivered securities have no close on the action date. */
  private String withResumption(AlgoReplayState state, ReplayAction action, String details) {
    LocalDate resumed = action.lastPriceDate();
    return resumed.isAfter(action.date())
        ? details + "; " + messageSource.getMessage(DECISIONS_CONTINUE, new Object[] { resumed.toString() },
            DECISIONS_CONTINUE, state.locale)
        : details;
  }

  /**
   * Reports the spin-offs whose history basis is undetermined and whose earlier quotes a signal of the day has read.
   * Those quotes cannot be converted, so the signal may have taken the spin-off for a fall in price.
   *
   * @param state the run
   * @param date  the day whose signals were evaluated
   */
  void reportUnconvertedReads(AlgoReplayState state, LocalDate date) {
    for (ReplayAction action : state.market.takeUnconvertedReads()) {
      if (state.reportedHistoryBasis.add(action.id())) {
        state.securityActionsIncomplete = true;
        state.write(AlgoEventType.UNAVAILABLE, date, null, action.idOld(), null, null, null, null,
            RATIONALE_HISTORY_BASIS, describe(state, action));
      }
    }
  }

  /**
   * Reports the actions up to the opening date that the opening ledger seems to lack. The environment copies the ledger
   * of the main client, so an action the client never applied is missing in it. An ISIN change or merger is missing
   * when units of the old security are still held; a spin-off when a securities account held the parent before the
   * ex-date and has no matching purchase of every target.
   *
   * @param state the run
   */
  void checkOpening(AlgoReplayState state) {
    LocalDate opening = state.run.getOpeningDate();
    List<ReplayAction> earlier = state.inputs.actionsOrEmpty().stream()
        .filter(action -> !action.date().isAfter(opening) && state.securities.containsKey(action.idOld())).toList();
    if (earlier.isEmpty()) {
      return;
    }
    Set<Integer> applied = applications.findByIdTenant(state.idTenant()).stream().filter(a -> !a.isReversed())
        .map(a -> a.getSecurityAction().getIdSecurityAction()).collect(Collectors.toSet());
    List<Transaction> ledger = source.transactions(state.idTenant(), opening.plusDays(1));
    for (ReplayAction action : earlier) {
      if (!applied.contains(action.id())) {
        double lacking = action.type() == SecurityActionType.SPIN_OFF ? unrecordedUnits(state, action, ledger)
            : heldUnits(state, action, opening, ledger);
        if (lacking > 0) {
          report(state, action, opening, lacking, RATIONALE_BEFORE_OPENING);
        }
      }
    }
  }

  private static LocalDate dueOn(AlgoReplayState state, ReplayAction action) {
    if (action.carriedOut()) {
      return action.date();
    }
    var instrument = state.inputs.instruments().get(action.idOld());
    LocalDate end = instrument == null ? null : instrument.activeToDate();
    return end != null && end.isBefore(action.date()) ? end : action.date();
  }

  /**
   * The day whose closing position the action concerns: the action date for an ISIN change, the day before for a
   * spin-off and a merger unless an ISIN change delivers their old security on the action date itself, the end of the
   * old security when it ends earlier, and never a day before the opening.
   */
  private static LocalDate entitledThrough(AlgoReplayState state, ReplayAction action) {
    LocalDate day = dueOn(state, action);
    if (day.equals(action.date()) && action.type() != SecurityActionType.ISIN_CHANGE
        && !deliveredThatDay(state, action)) {
      day = day.minusDays(1);
    }
    return day.isBefore(state.run.getOpeningDate()) ? state.run.getOpeningDate() : day;
  }

  private static boolean deliveredThatDay(AlgoReplayState state, ReplayAction action) {
    ReplayAction delivery = state.market.line().deliveredBy(action.idOld());
    return delivery != null && delivery.date().equals(action.date());
  }

  private static double heldUnits(AlgoReplayState state, ReplayAction action, LocalDate through,
      List<Transaction> ledger) {
    Security old = state.securities.get(action.idOld());
    return AlgoReplayTerminalEventService.terminalHoldings(ledger, old, through, state.splitsOf(action.idOld()))
        .stream().mapToDouble(AlgoReplayTerminalEventService.PositionHolding::units).sum();
  }

  /** Entitled parent units of the securities accounts in which a target of the spin-off was not recorded. */
  private static double unrecordedUnits(AlgoReplayState state, ReplayAction action, List<Transaction> ledger) {
    Map<Integer, Double> entitled = SpinOffApplyService.entitlement(tradesOf(ledger, action.idOld()),
        state.splitsOf(action.idOld()), action.date());
    return entitled.entrySet().stream()
        .filter(entry -> !action.allotments().stream()
            .allMatch(target -> isRecorded(state, action, target, entry.getKey(), entry.getValue(), ledger)))
        .mapToDouble(Map.Entry::getValue).sum();
  }

  /**
   * Whether an own booking of the user delivered a target. Unlike {@link SpinOffApplyService#candidates} this reads
   * opening bookings, because the whole ledger of an environment before its opening consists of them.
   */
  private static boolean isRecorded(AlgoReplayState state, ReplayAction action, ReplayAllotment target,
      Integer idSecurityaccount, double parentUnits, List<Transaction> ledger) {
    List<Transaction> window = tradesOf(ledger, target.idSecurity()).stream()
        .filter(t -> Objects.equals(idSecurityaccount, t.getIdSecurityaccount())
            && !t.getTransactionDate().isBefore(action.date().minusDays(RECORDED_WINDOW_DAYS))
            && !t.getTransactionDate().isAfter(action.date().plusDays(RECORDED_WINDOW_DAYS)))
        .toList();
    return SpinOffApplyService.manuallyRecordedTarget(window, parentUnits * target.toFactor() / target.fromFactor(),
        state.splitsOf(target.idSecurity()), action.date());
  }

  private static List<Transaction> tradesOf(List<Transaction> ledger, Integer idSecurity) {
    return ledger.stream().filter(t -> t.getSecurity() != null && idSecurity.equals(t.getSecurity().getId())).toList();
  }

  private void report(AlgoReplayState state, ReplayAction action, LocalDate date, double units, String rationale) {
    state.securityActionsIncomplete = true;
    String details = describe(state, action);
    if (action.unavailable() != null && RATIONALE_NOT_BOOKED.equals(rationale)) {
      String key = action.unavailable().key();
      details += ": " + messageSource.getMessage(key, action.unavailable().arguments().toArray(), key, state.locale);
    }
    state.write(AlgoEventType.UNAVAILABLE, date, null, action.idOld(), units, null, null, null, rationale, details);
  }

  private String describe(AlgoReplayState state, ReplayAction action) {
    String type = action.type().name();
    return messageSource.getMessage(type, null, type, state.locale) + " " + action.date();
  }
}
