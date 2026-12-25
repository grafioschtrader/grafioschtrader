package grafioschtrader.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import grafioschtrader.entities.Transaction;
import grafioschtrader.service.AlgoHistoricalValuationService.Predecessor;
import grafioschtrader.service.AlgoReplayInputs.ReplayAction;
import grafioschtrader.types.SecurityActionType;

/**
 * Answers which security of an instrument is valid on a day of a replay when ISIN changes replaced it. On the action
 * date and later it is the new security, before it the old one, whichever of them the caller names.
 *
 * <p>
 * The line is fixed by the captured actions and does not depend on what the run holds. An ISIN change of the period
 * switches only when the run can book it. One dated up to the opening is not booked by the run: it counts as carried
 * out, unless the opening ledger still holds the old security, in which case the line stays with the old security for
 * the whole run.
 * </p>
 */
final class AlgoReplayInstrumentLine {

  /** The line of a run without ISIN changes: every security stands for itself. */
  static final AlgoReplayInstrumentLine NONE = new AlgoReplayInstrumentLine(List.of(), LocalDate.MIN, Set.of());

  /** The switching ISIN changes by old security. */
  private final Map<Integer, ReplayAction> next = new HashMap<>();
  /** The same by successor; of several old securities with one successor the first one counts. */
  private final Map<Integer, ReplayAction> previous = new HashMap<>();
  /** By successor the ISIN changes whose old security the opening ledger still holds. */
  private final Map<Integer, ReplayAction> notCarriedOut = new HashMap<>();

  /**
   * @param actions       the captured actions
   * @param opening       the opening date of the run
   * @param heldAtOpening the securities the opening ledger holds
   */
  AlgoReplayInstrumentLine(List<ReplayAction> actions, LocalDate opening, Collection<Integer> heldAtOpening) {
    actions.stream().filter(action -> action.type() == SecurityActionType.ISIN_CHANGE)
        .sorted(Comparator.comparing(ReplayAction::date).thenComparing(ReplayAction::id)).forEach(action -> {
          boolean booked = action.date().isAfter(opening);
          if (booked && action.carriedOut() || !booked && !heldAtOpening.contains(action.idOld())) {
            if (next.putIfAbsent(action.idOld(), action) == null) {
              previous.putIfAbsent(action.idNew(), action);
            }
          } else if (!booked) {
            notCarriedOut.putIfAbsent(action.idNew(), action);
          }
        });
  }

  /**
   * Builds the line of a run.
   *
   * @param inputs        the captured inputs
   * @param openingLedger the bookings up to the opening date
   * @param opening       the opening date
   */
  static AlgoReplayInstrumentLine of(AlgoReplayInputs.Snapshot inputs, List<Transaction> openingLedger,
      LocalDate opening) {
    Set<Integer> held = inputs.actionsOrEmpty().stream()
        .filter(action -> action.type() == SecurityActionType.ISIN_CHANGE && !action.date().isAfter(opening))
        .map(ReplayAction::idOld).filter(id -> isHeld(id, inputs, openingLedger, opening)).collect(Collectors.toSet());
    return new AlgoReplayInstrumentLine(inputs.actionsOrEmpty(), opening, held);
  }

  private static boolean isHeld(Integer idSecurity, AlgoReplayInputs.Snapshot inputs, List<Transaction> openingLedger,
      LocalDate opening) {
    List<Transaction> trades = openingLedger.stream()
        .filter(t -> t.getSecurity() != null && idSecurity.equals(t.getSecurity().getId())).toList();
    return !SpinOffApplyService.entitlement(trades, inputs.splitsOf(idSecurity), opening.plusDays(1)).isEmpty();
  }

  /**
   * The security that stands for an instrument on a day.
   *
   * @param idSecurity any security of the line
   * @param date       the day
   * @return the valid security, the argument itself outside every line
   */
  Integer current(Integer idSecurity, LocalDate date) {
    Set<Integer> visited = new HashSet<>();
    Integer current = idSecurity;
    ReplayAction step = next.get(current);
    if (step != null && !date.isBefore(step.date())) {
      while (step != null && !date.isBefore(step.date()) && visited.add(current)) {
        current = step.idNew();
        step = next.get(current);
      }
    } else {
      step = previous.get(current);
      while (step != null && date.isBefore(step.date()) && visited.add(current)) {
        current = step.idOld();
        step = previous.get(current);
      }
    }
    while (notCarriedOut.containsKey(current) && visited.add(current)) {
      current = notCarriedOut.get(current).idOld();
    }
    return current;
  }

  /** The same value for all securities of a line, so that two of them can be recognised as one instrument. */
  Integer key(Integer idSecurity) {
    return current(idSecurity, LocalDate.MAX);
  }

  /** The day from which a successor replaces a security, null when none does. */
  LocalDate replacedOn(Integer idSecurity) {
    ReplayAction step = next.get(idSecurity);
    return step == null ? null : step.date();
  }

  /** The ISIN change that made a security the successor of a line, null when none did. */
  ReplayAction deliveredBy(Integer idSecurity) {
    return previous.get(idSecurity);
  }

  /** The securities a security replaced up to a day, the latest first, see {@link Predecessor}. */
  List<Predecessor> predecessors(Integer idSecurity, LocalDate date) {
    List<Predecessor> predecessors = new ArrayList<>();
    Set<Integer> visited = new HashSet<>();
    ReplayAction step = previous.get(idSecurity);
    // Without a price the ISIN change lacks its value, so its older quotes are not converted
    while (step != null && step.unavailable() == null && !date.isBefore(step.date()) && visited.add(step.idNew())) {
      predecessors.add(new Predecessor(step.idOld(), step.date(), terms(step).convertUnits(1)));
      step = previous.get(step.idOld());
    }
    return predecessors;
  }

  /**
   * How many units of one security of a line stand for one unit of another one. It is the ratio of the events, also
   * where a split of the old security has converted its units already, because an order names its units without
   * regard to splits.
   *
   * @param idFrom the security the units are given in
   * @param idTo   the security they are wanted in
   * @return the factor, 1 when both are the same
   */
  double orderRatio(Integer idFrom, Integer idTo) {
    Double later = ratioToSuccessor(idFrom, idTo);
    return later != null ? later : 1 / ratioToSuccessor(idTo, idFrom);
  }

  private Double ratioToSuccessor(Integer idOld, Integer idNew) {
    double ratio = 1;
    Set<Integer> visited = new HashSet<>();
    Integer id = idNew;
    while (!id.equals(idOld) && visited.add(id)) {
      ReplayAction step = previous.getOrDefault(id, notCarriedOut.get(id));
      if (step == null) {
        return null;
      }
      ratio = ratio * step.toFactor() / step.fromFactor();
      id = step.idOld();
    }
    return ratio;
  }

  /** The captured conversion of an ISIN change; a split of the same event is already contained in it. */
  static SecurityActionTerms terms(ReplayAction action) {
    return new SecurityActionTerms(action.fromFactor(), action.toFactor(), null, action.containedInUnits());
  }
}
