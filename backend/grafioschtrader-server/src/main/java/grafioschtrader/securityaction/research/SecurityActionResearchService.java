package grafioschtrader.securityaction.research;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.entities.User;
import grafiosch.exceptions.TaskBackgroundException;
import grafioschtrader.dto.SecurityActionHintDtos.ResearchOffer;
import grafioschtrader.dto.SecurityActionHintDtos.ResearchRun;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityActionHint;
import grafioschtrader.repository.SecurityActionHintJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.research.WebResearchService;
import grafioschtrader.securityaction.research.SecurityActionAssignment.Case;
import grafioschtrader.securityaction.research.SecurityActionAssignment.Finding;
import grafioschtrader.service.SecurityActionChainService;
import grafioschtrader.service.SecurityActionHintService;
import grafioschtrader.types.AIRequestPurpose;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Starts the research of a case on request of an administrator, runs it in the background task and tells its state. The
 * latest task of a case is the state of its research; a finished one has left its outcome in the proposal.
 */
@Service
public class SecurityActionResearchService {

  private static final TaskTypeExtended TASK_TYPE = TaskTypeExtended.SECURITY_ACTION_RESEARCH;
  private static final String ENTITY = SecurityActionHint.class.getSimpleName();

  /** Text keys of the values the model receives besides those of the search. */
  private static final List<String> MODEL_FIELDS = List.of("SECURITY_ACTION_RESEARCH_RECORDED",
      "SECURITY_ACTION_RESEARCH_PAGES");

  private final SecurityActionHintJpaRepository hints;
  private final SecurityJpaRepository securities;
  private final SecurityActionHintService hintService;
  private final SecurityActionChainService chain;
  private final WebResearchService webResearch;
  private final ResearchStepVerifier verifier;
  private final TransactionTemplate readOnly;

  public SecurityActionResearchService(SecurityActionHintJpaRepository hints, SecurityJpaRepository securities,
      SecurityActionHintService hintService, SecurityActionChainService chain, WebResearchService webResearch,
      ResearchStepVerifier verifier, PlatformTransactionManager transactionManager) {
    this.hints = hints;
    this.securities = securities;
    this.hintService = hintService;
    this.chain = chain;
    this.webResearch = webResearch;
    this.verifier = verifier;
    readOnly = new TransactionTemplate(transactionManager);
    readOnly.setReadOnly(true);
  }

  /**
   * Describes what a research costs and passes on.
   *
   * @param user the administrator, whose home tenant pays the model calls
   * @return the offer, with the reason when no research is possible
   */
  public ResearchOffer offer(User user) {
    return webResearch.offer(user, AIRequestPurpose.RESEARCH_SECURITY_ACTION, MODEL_FIELDS);
  }

  /**
   * Enqueues the research of a case. Nothing is enqueued while one is waiting or running.
   *
   * @param idHint   the case
   * @param revision the revision the request is based on
   * @param user     the administrator
   * @throws grafiosch.exceptions.DataViolationException            when no research is possible
   * @throws org.springframework.web.server.ResponseStatusException with status 409 when the case is settled or has
   *                                                                changed
   */
  public void start(Integer idHint, Integer revision, User user) {
    WebResearchService.requirePossible(offer(user));
    hintService.changeLocked(idHint, (security, hint) -> {
      if (!Objects.equals(hint.getRevision(), revision) || !hint.getState().isUnsettled()
          || !SecurityActionHintService.isEligible(security)) {
        throw SecurityActionHintService.changed();
      }
      webResearch.enqueue(TASK_TYPE, ENTITY, idHint, user);
    });
  }

  /**
   * The state of the latest research of each case.
   *
   * @param idHints the cases
   * @return the state by case; a case without a research or with a finished one is missing
   */
  public Map<Integer, ResearchRun> unfinishedRuns(Collection<Integer> idHints) {
    return webResearch.unfinishedRuns(TASK_TYPE, ENTITY, idHints);
  }

  /**
   * Researches a case and stores the outcome.
   *
   * @param idHint    the case
   * @param idUser    the administrator who has started the research
   * @param available time until the task times out
   * @throws TaskBackgroundException with the message key of the cause when the research ends without a result
   */
  public void run(Integer idHint, Integer idUser, Duration available) throws TaskBackgroundException {
    User user = webResearch.requireAdmin(idUser);
    Case researched = readOnly.execute(_ -> readCase(idHint));
    if (researched == null) {
      throw new TaskBackgroundException(SecurityActionAssignment.FAILED_CHANGED, false);
    }
    String isinOld = researched.security().getIsin();
    Finding finding = webResearch.run(
        new SecurityActionAssignment(researched, verifier, () -> SecurityActionHintService
            .isUnchanged(hints.findById(idHint).orElse(null), idHint, isinOld, researched.isinTarget())),
        user, available);
    if (!hintService.takeOverResearch(idHint, isinOld, researched.isinTarget(), finding.steps(), finding.research())) {
      throw new TaskBackgroundException(SecurityActionAssignment.FAILED_CHANGED, false);
    }
  }

  /** Reads an unsettled case with the recorded actions of its instrument, null when it cannot be researched. */
  private Case readCase(Integer idHint) {
    SecurityActionHint hint = hints.findById(idHint).orElse(null);
    Security security = hint == null ? null : securities.findById(hint.getIdSecuritycurrency()).orElse(null);
    return !SecurityActionHintService.isEligible(security) || !hint.getState().isUnsettled()
        || !hint.getIsinOld().equals(security.getIsin()) ? null
            : new Case(idHint, security, hint.getIsinTarget(), chain.recordedSteps(security));
  }
}
