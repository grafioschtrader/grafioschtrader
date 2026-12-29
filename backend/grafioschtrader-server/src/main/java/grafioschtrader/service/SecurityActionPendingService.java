package grafioschtrader.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.dto.PendingSecurityActionChainDto;
import grafioschtrader.dto.PendingSecurityActionChainDto.Obstacle;
import grafioschtrader.dto.PendingSecurityActionChainDto.Step;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionApplication;
import grafioschtrader.repository.SecurityActionApplicationJpaRepository;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.types.SecurityActionType;

/** Groups the security actions a tenant still has to apply into chains, so that a dialog can lead through them. */
@Service
public class SecurityActionPendingService {
  private final SecurityActionJpaRepository actions;
  private final SecurityActionApplicationJpaRepository applications;
  private final SecurityActionService securityActionService;
  private final SpinOffParentRefreshService parentRefresh;

  public SecurityActionPendingService(SecurityActionJpaRepository actions,
      SecurityActionApplicationJpaRepository applications, SecurityActionService securityActionService,
      SpinOffParentRefreshService parentRefresh) {
    this.actions = actions;
    this.applications = applications;
    this.securityActionService = securityActionService;
    this.parentRefresh = parentRefresh;
  }

  /**
   * The open chains of a tenant, the one with the oldest first step first. A reversed action is open again only while
   * the tenant's transactions still make it concern the tenant.
   *
   * @param tenant the tenant
   * @return the chains, empty when nothing is open
   */
  @Transactional(readOnly = true)
  public List<PendingSecurityActionChainDto> pendingChains(Integer tenant) {
    List<SecurityAction> all = actions.findAllByOrderByActionDateDesc();
    Map<Integer, SecurityActionApplication> active = applications.findByIdTenant(tenant).stream()
        .filter(a -> !a.isReversed())
        .collect(Collectors.toMap(a -> a.getSecurityAction().getIdSecurityAction(), a -> a));
    Set<Integer> affected = SecurityActionService.affectedActionIds(all, active,
        securityActionService.affectsByTrades(tenant, all));
    List<SecurityAction> open = all.stream()
        .filter(a -> affected.contains(a.getIdSecurityAction()) && !active.containsKey(a.getIdSecurityAction()))
        .toList();
    return chains(open).stream()
        .map(chain -> new PendingSecurityActionChainDto(chain.stream().map(this::step).toList())).toList();
  }

  /**
   * Divides open actions into chains. Two actions belong together when one leads to the old security of the other, or
   * when both have the same old security, like two spin-offs of one company, neither of which leads to the other.
   *
   * @param open the open actions of a tenant
   * @return the chains by the date of their first step, each ordered by date; of two actions of one day the one that
   *         leads to the other comes first
   */
  static List<List<SecurityAction>> chains(Collection<SecurityAction> open) {
    List<List<SecurityAction>> chains = new ArrayList<>();
    for (SecurityAction action : open) {
      List<SecurityAction> joined = new ArrayList<>(List.of(action));
      chains.removeIf(chain -> {
        boolean connected = chain.stream().anyMatch(other -> belongTogether(action, other));
        if (connected) {
          joined.addAll(chain);
        }
        return connected;
      });
      chains.add(joined);
    }
    Comparator<SecurityAction> order = Comparator.comparing(SecurityAction::getActionDate)
        .thenComparing(a -> SecurityActionChain
            .earlierActions(open, a.getSecurityOld().getIdSecuritycurrency(), a.getActionDate()).size())
        .thenComparing(SecurityAction::getIdSecurityAction);
    chains.forEach(chain -> chain.sort(order));
    chains.sort(Comparator.comparing(List::getFirst, order));
    return chains;
  }

  private static boolean belongTogether(SecurityAction a, SecurityAction b) {
    Integer oldA = a.getSecurityOld().getIdSecuritycurrency();
    Integer oldB = b.getSecurityOld().getIdSecuritycurrency();
    return oldA.equals(oldB) || SecurityActionChain.leadsTo(a, oldB) || SecurityActionChain.leadsTo(b, oldA);
  }

  private Step step(SecurityAction action) {
    Security old = action.getSecurityOld();
    return new Step(action.getIdSecurityAction(), action.getActionType(), action.getActionDate(), old.getName(),
        old.getIsin(), SecurityActionChain.successors(action).map(s -> s.getName() + " · " + s.getIsin()).toList(),
        obstacle(action));
  }

  /** The conditions under which the preview of a spin-off or a merger is refused although its turn has come. */
  private Obstacle obstacle(SecurityAction action) {
    if (action.getActionType() == SecurityActionType.ISIN_CHANGE) {
      return null;
    }
    Integer idOld = action.getSecurityOld().getIdSecuritycurrency();
    if (action.getActionType() == SecurityActionType.SPIN_OFF && parentRefresh.isPending(idOld)) {
      return Obstacle.SECURITY_ACTION_OBSTACLE_HISTORY_RELOADING;
    }
    List<Integer> priced = Stream
        .concat(Stream.of(idOld), SecurityActionChain.successors(action).map(Security::getIdSecuritycurrency)).toList();
    return actions.existsLaterSpinOffWithUndeterminedHistory(priced, action.getActionDate())
        ? Obstacle.SECURITY_ACTION_OBSTACLE_HISTORY_BASIS
        : null;
  }
}
