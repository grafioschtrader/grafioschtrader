package grafioschtrader.service;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

import org.springframework.stereotype.Service;

import grafiosch.entities.User;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.instrument.lookup.SuccessorSecurityProposer;
import grafioschtrader.service.SecurityActionHintService.CaseReference;
import grafioschtrader.service.SecurityActionNotifier.RecordedNotice;

/**
 * Records a security action of any kind for an administrator. The instruments that are missing here are looked up
 * before the transaction that saves the action, because the lookup can take several seconds. The targets of a spin-off
 * are first checked for duplicates and for the parent, so that no lookup runs needlessly.
 */
@Service
public class SecurityActionRecorder {

  private final SecurityActionService actionService;
  private final SpinOffActionService spinOffService;
  private final MergerActionService mergerService;
  private final SecurityActionHintService hintService;
  private final SuccessorSecurityProposer successorProposer;
  private final SecurityActionNotifier notifier;

  public SecurityActionRecorder(SecurityActionService actionService, SpinOffActionService spinOffService,
      MergerActionService mergerService, SecurityActionHintService hintService,
      SuccessorSecurityProposer successorProposer, SecurityActionNotifier notifier) {
    this.actionService = actionService;
    this.spinOffService = spinOffService;
    this.mergerService = mergerService;
    this.hintService = hintService;
    this.successorProposer = successorProposer;
    this.notifier = notifier;
  }

  /**
   * Records an action and sends the concerned tenants a message about it.
   *
   * @param action    the action as the administrator entered it
   * @param reference the case it settles, null without one
   * @param admin     the administrator
   * @return the saved action
   * @throws Exception when the action is refused or an instrument cannot be saved
   */
  public SecurityAction record(SecurityAction action, CaseReference reference, User admin) throws Exception {
    return record(action, reference, admin, notifier.immediately(admin.getIdUser()));
  }

  /**
   * Records an action and leaves it to the caller to tell the concerned tenants.
   *
   * @param notices receives what they have to be told, within the transaction that saves the action
   * @see #record(SecurityAction, CaseReference, User)
   */
  SecurityAction record(SecurityAction action, CaseReference reference, User admin, Consumer<RecordedNotice> notices)
      throws Exception {
    return switch (action.getActionType()) {
    case ISIN_CHANGE -> {
      Security old = actionService.resolveOldSecurity(action);
      Integer idOld = old.getIdSecuritycurrency();
      Optional<Security> successor = successorProposer.propose(old, action, admin.createAndGetJavaLocale());
      yield inCase(reference, idOld, () -> actionService.createSecurityAction(action, idOld, successor, notices));
    }
    case SPIN_OFF -> {
      spinOffService.requireDistinctTargets(action);
      Map<Integer, Security> targets = spinOffService.lookUpTargets(action, admin.createAndGetJavaLocale());
      yield inCase(reference, idOfOld(action), () -> spinOffService.record(action, targets, admin, notices));
    }
    case MERGER -> {
      Security successor = mergerService.lookUpSuccessor(action, admin.createAndGetJavaLocale());
      yield inCase(reference, idOfOld(action), () -> mergerService.record(action, successor, admin, notices));
    }
    };
  }

  private SecurityAction inCase(CaseReference reference, Integer idOld, Callable<SecurityAction> recording)
      throws Exception {
    return reference == null ? recording.call() : hintService.recordFromCase(reference, idOld, recording);
  }

  private static Integer idOfOld(SecurityAction action) {
    return action.getSecurityOld() == null ? null : action.getSecurityOld().getIdSecuritycurrency();
  }
}
