package grafioschtrader.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Stream;

import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionAllotment;

/**
 * Follows security actions that build on each other: the successor of an earlier action is the old security of a later
 * one, for example when a fund changes its ISIN twice.
 */
final class SecurityActionChain {

  /** Steps a chain is followed backwards; more are not expected and would point to a cycle in the data. */
  static final int MAX_STEPS = 10;

  private record Node(Integer idSecurity, LocalDate date) {
  }

  private SecurityActionChain() {
  }

  /**
   * The actions that lead to a security, that is those whose successor or target it is, and the actions leading to
   * their old securities in turn. An action dated after the step that builds on it does not belong to the chain.
   *
   * @param actions    all recorded actions
   * @param idSecurity the old security of an action
   * @param date       the date of this action
   * @return the earlier actions, the nearest step first
   */
  static List<SecurityAction> earlierActions(Collection<SecurityAction> actions, Integer idSecurity, LocalDate date) {
    List<SecurityAction> earlier = new ArrayList<>();
    List<Node> nodes = List.of(new Node(idSecurity, date));
    for (int step = 0; step < MAX_STEPS && !nodes.isEmpty(); step++) {
      List<Node> next = new ArrayList<>();
      for (Node node : nodes) {
        for (SecurityAction action : actions) {
          if (!action.getActionDate().isAfter(node.date()) && leadsTo(action, node.idSecurity())
              && !earlier.contains(action)) {
            earlier.add(action);
            next.add(new Node(action.getSecurityOld().getIdSecuritycurrency(), action.getActionDate()));
          }
        }
      }
      nodes = next;
    }
    return earlier;
  }

  /**
   * The action a tenant has to apply before a later step of the chain: the oldest earlier action that concerns the
   * tenant and is not applied. The units of that step would otherwise reach the old security of the later action only
   * after this one has converted its position.
   *
   * @param earlier the actions leading to the later step, see {@link #earlierActions}
   * @param applied whether the tenant has applied an action
   * @param affects whether an action concerns the tenant by its bookings on the old security
   * @return the action to apply first, empty when nothing stands in the way
   */
  static Optional<SecurityAction> firstToApply(List<SecurityAction> earlier, Predicate<SecurityAction> applied,
      Predicate<SecurityAction> affects) {
    return earlier.stream().filter(applied.negate()).filter(affects)
        .min(Comparator.comparing(SecurityAction::getActionDate));
  }

  /** Whether the security is the successor of an action or one of its targets. */
  static boolean leadsTo(SecurityAction action, Integer idSecurity) {
    return successors(action).anyMatch(s -> idSecurity.equals(s.getIdSecuritycurrency()));
  }

  /** The successor of an ISIN change or merger, the targets of a spin-off. */
  static Stream<Security> successors(SecurityAction action) {
    return Stream.concat(Stream.ofNullable(action.getSecurityNew()),
        action.getAllotments().stream().map(SecurityActionAllotment::getSecurityNew)).filter(Objects::nonNull);
  }
}
