package grafioschtrader.securityaction.research;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.entities.User;
import grafiosch.exceptions.TaskBackgroundException;
import grafioschtrader.dto.SecurityActionHintDtos.ResearchOffer;
import grafioschtrader.dto.SecurityActionHintDtos.ResearchRun;
import grafioschtrader.dto.SecurityActionProposal;
import grafioschtrader.dto.SecurityActionResearch;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityActionHint;
import grafioschtrader.repository.SecurityActionHintJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.research.SecurityNames;
import grafioschtrader.research.SourceDocument;
import grafioschtrader.research.WebResearchRun;
import grafioschtrader.research.WebResearchService;
import grafioschtrader.securityaction.research.SecurityActionAssignment.Case;
import grafioschtrader.securityaction.research.SecurityActionAssignment.Finding;
import grafioschtrader.service.SecurityActionChainService;
import grafioschtrader.service.SecurityActionHintService;
import grafioschtrader.service.SecurityActionStepCheck;
import grafioschtrader.types.AIRequestPurpose;
import grafioschtrader.types.SecurityActionResearchOutcome;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Starts the research of a case on request of an administrator, runs it in the background task and tells its state. The
 * latest task of a case is the state of its research; a finished one has left its outcome in the proposal.
 */
@Service
public class SecurityActionResearchService {

  private static final TaskTypeExtended TASK_TYPE = TaskTypeExtended.SECURITY_ACTION_RESEARCH;
  private static final String ENTITY = SecurityActionHint.class.getSimpleName();

  /** The search for the notices of Nasdaq precedes those of the run. */
  private static final int MAX_SEARCHES = WebResearchRun.MAX_SEARCHES + 1;
  /** Text keys of the values the model receives besides those of the search. */
  private static final List<String> MODEL_FIELDS = List.of("SECURITY_ACTION_RESEARCH_RECORDED",
      "SECURITY_ACTION_RESEARCH_PAGES");

  private final SecurityActionHintJpaRepository hints;
  private final SecurityJpaRepository securities;
  private final SecurityActionHintService hintService;
  private final SecurityActionChainService chain;
  private final WebResearchService webResearch;
  private final ResearchStepVerifier verifier;
  private final SecurityActionStepCheck stepCheck;
  private final TransactionTemplate readOnly;

  public SecurityActionResearchService(SecurityActionHintJpaRepository hints, SecurityJpaRepository securities,
      SecurityActionHintService hintService, SecurityActionChainService chain, WebResearchService webResearch,
      ResearchStepVerifier verifier, SecurityActionStepCheck stepCheck, PlatformTransactionManager transactionManager) {
    this.hints = hints;
    this.securities = securities;
    this.hintService = hintService;
    this.chain = chain;
    this.webResearch = webResearch;
    this.verifier = verifier;
    this.stepCheck = stepCheck;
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
    return webResearch.offer(user, AIRequestPurpose.RESEARCH_SECURITY_ACTION, MODEL_FIELDS, MAX_SEARCHES);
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
   * Researches a case and stores the outcome. The notices of Nasdaq are read first. When they tell what replaced the
   * instrument, no model is asked: a gap further on belongs to the case of the successor.
   *
   * @param idHint    the case
   * @param idUser    the administrator who has started the research
   * @param available time until the task times out
   * @throws TaskBackgroundException with the message key of the cause when the research ends without a result
   */
  public void run(Integer idHint, Integer idUser, Duration available) throws TaskBackgroundException {
    long started = System.nanoTime();
    User user = webResearch.requireAdmin(idUser);
    Case researched = readOnly.execute(_ -> readCase(idHint));
    if (researched == null) {
      throw new TaskBackgroundException(SecurityActionAssignment.FAILED_CHANGED, false);
    }
    Notices notices = findNotices(researched.security(), user);
    if (notices.result().isFirstStepKnown(researched.security())) {
      store(idHint, researched, notices, notices.finding(null));
      return;
    }
    Finding finding;
    try {
      finding = askModel(idHint, researched, user, available.minusNanos(System.nanoTime() - started));
    } catch (TaskBackgroundException e) {
      if (!notices.result().steps().isEmpty()) {
        store(idHint, researched, notices, notices.finding(null));
      }
      throw e;
    }
    store(idHint, researched, notices, notices.finding(finding));
  }

  private Finding askModel(Integer idHint, Case researched, User user, Duration available)
      throws TaskBackgroundException {
    String isinOld = researched.security().getIsin();
    return webResearch.run(
        new SecurityActionAssignment(researched, verifier, () -> SecurityActionHintService
            .isUnchanged(hints.findById(idHint).orElse(null), idHint, isinOld, researched.isinTarget())),
        user, available);
  }

  private void store(Integer idHint, Case researched, Notices notices, Finding finding) throws TaskBackgroundException {
    if (!hintService.takeOverResearch(idHint, researched.security().getIsin(), researched.isinTarget(), finding.steps(),
        notices.result().presentIsin(), finding.research())) {
      throw new TaskBackgroundException(SecurityActionAssignment.FAILED_CHANGED, false);
    }
  }

  /** What the notices of Nasdaq say about a case, with the addresses of the pages read. */
  private record Notices(NasdaqNoticeChain.Result result, List<String> urls) {

    /**
     * Adds the steps to what a model has found.
     *
     * @param finding the finding of the model, null when none was asked
     */
    private Finding finding(Finding finding) {
      if (finding != null && result.steps().isEmpty()) {
        return finding;
      }
      SecurityActionResearch asked = finding == null ? null : finding.research();
      List<SecurityActionStep> steps = finding == null ? result.steps()
          : SecurityActionProposal.combine(finding.steps(), result.steps());
      List<String> pages = Stream.concat(urls.stream(), asked == null ? Stream.empty() : asked.urls().stream())
          .distinct().toList();
      return new Finding(steps,
          new SecurityActionResearch(SecurityActionResearchOutcome.ACTIONS, SecurityActionHintService.now().withNano(0),
              asked == null ? null : asked.model(), pages, asked == null ? 0 : asked.droppedSteps(),
              asked == null ? null : asked.openPoints()));
    }
  }

  /** Looks for the notices of a security of the United States by its ticker and connects them. */
  private Notices findNotices(Security security, User user) {
    if (!NasdaqNoticeChain.canHaveNotices(security)) {
      return new Notices(NasdaqNoticeChain.Result.NONE, List.of());
    }
    String query = "site:" + NasdaqNotice.WEBSITE + " \"" + security.getTickerSymbol().strip()
        + "\" reverse stock split CUSIP number change " + SecurityNames.forSearch(security.getName());
    Map<String, SourceDocument> pages = webResearch.searchAndRead(user, query,
        hit -> NasdaqNotice.idOf(hit.url()).map(NasdaqNotice::address));
    List<NasdaqNotice> notices = pages.entrySet().stream()
        .map(page -> NasdaqNotice.parse(NasdaqNotice.idOf(page.getKey()).orElseThrow(), page.getValue()))
        .flatMap(Optional::stream).toList();
    NasdaqNoticeChain.Result result = NasdaqNoticeChain.follow(security, security.getCreationTime().toLocalDate(),
        notices, chain.reverseSplits(security));
    String presentIsin = stepCheck.isPrivateHere(result.presentIsin(), null) ? null : result.presentIsin();
    return new Notices(
        new NasdaqNoticeChain.Result(result.steps().stream().filter(stepCheck::isPlausible).toList(), presentIsin),
        pages.values().stream().map(SourceDocument::url).toList());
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
