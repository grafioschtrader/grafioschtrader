package grafioschtrader.securityaction.research;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.common.UserAccessHelper;
import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.TaskBackgroundException;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.repository.UserJpaRepository;
import grafiosch.types.ProgressStateType;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.dto.SecurityActionHintDtos.ResearchOffer;
import grafioschtrader.dto.SecurityActionHintDtos.ResearchRun;
import grafioschtrader.dto.SecurityActionHintDtos.ResearchRunState;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityActionHint;
import grafioschtrader.entities.Tenant;
import grafioschtrader.repository.SecurityActionHintJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.securityaction.research.SecurityActionResearchRun.Case;
import grafioschtrader.securityaction.research.SecurityActionResearchRun.Finding;
import grafioschtrader.securityaction.research.SecurityActionResearchRun.Services;
import grafioschtrader.service.SecurityActionChainService;
import grafioschtrader.service.SecurityActionHintService;
import grafioschtrader.types.AIRequestPurpose;
import grafioschtrader.types.TaskTypeExtended;
import grafioschtrader.udffill.ai.AIChatModelProvider;
import grafioschtrader.udffill.ai.AIChatModelProvider.AIProviderChoice;

/**
 * Starts the research of a case on request of an administrator, runs it in the background task and tells its state. The
 * latest task of a case is the state of its research; a finished one has left its outcome in the proposal.
 */
@Service
public class SecurityActionResearchService {

  /** Reason of a failure that has no more precise one, such as a restart of the server. */
  static final String FAILED_ABORTED = "gt.security.action.research.aborted";
  static final String REASON_NO_PROVIDER = "gt.security.action.research.no.provider";
  static final String REASON_NO_SEARCH_KEY = "gt.security.action.research.no.search.key";

  private static final byte TASK_TYPE = TaskTypeExtended.SECURITY_ACTION_RESEARCH.getValue();
  private static final String ENTITY = SecurityActionHint.class.getSimpleName();

  /** Text keys of the values that leave the installation. */
  private static final List<String> SEARCH_FIELDS = List.of("ISIN", "CUSIP", "TICKER_SYMBOL", "NAME");
  private static final List<String> MODEL_FIELDS = List.of("SECURITY_ACTION_RESEARCH_RECORDED",
      "SECURITY_ACTION_RESEARCH_PAGES");

  private final SecurityActionHintJpaRepository hints;
  private final SecurityJpaRepository securities;
  private final SecurityActionHintService hintService;
  private final SecurityActionChainService chain;
  private final TaskDataChangeJpaRepository tasks;
  private final UserJpaRepository users;
  private final TenantJpaRepository tenants;
  private final Services services;
  private final TransactionTemplate readOnly;

  public SecurityActionResearchService(SecurityActionHintJpaRepository hints, SecurityJpaRepository securities,
      SecurityActionHintService hintService, SecurityActionChainService chain, TaskDataChangeJpaRepository tasks,
      UserJpaRepository users, TenantJpaRepository tenants, SecurityActionWebSearch webSearch,
      SecurityActionSearchGate searchGate, SourceReader sourceReader, AIChatModelProvider models,
      ResearchStepVerifier verifier, PlatformTransactionManager transactionManager) {
    this.hints = hints;
    this.securities = securities;
    this.hintService = hintService;
    this.chain = chain;
    this.tasks = tasks;
    this.users = users;
    this.tenants = tenants;
    services = new Services(webSearch, searchGate, sourceReader, models, verifier);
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
    List<AIProviderChoice> providers = providersOf(user);
    String reason = providers.isEmpty() ? REASON_NO_PROVIDER
        : services.webSearch().isConfigured() ? null : REASON_NO_SEARCH_KEY;
    String tenant = user.getIdTenant() == null ? null
        : tenants.findById(user.getIdTenant()).map(Tenant::getTenantName).orElse(null);
    return new ResearchOffer(reason == null, reason, providers.stream().map(AIProviderChoice::label).toList(), tenant,
        SecurityActionResearchRun.MAX_ROUNDS * providers.size(), SecurityActionResearchRun.MAX_SEARCHES, SEARCH_FIELDS,
        MODEL_FIELDS);
  }

  private List<AIProviderChoice> providersOf(User user) {
    return services.models().getProviders(user, AIRequestPurpose.RESEARCH_SECURITY_ACTION);
  }

  /**
   * Enqueues the research of a case. Nothing is enqueued while one is waiting or running.
   *
   * @param idHint   the case
   * @param revision the revision the request is based on
   * @param user     the administrator
   * @throws DataViolationException                                 when no research is possible
   * @throws org.springframework.web.server.ResponseStatusException with status 409 when the case is settled or has
   *                                                                changed
   */
  public void start(Integer idHint, Integer revision, User user) {
    ResearchOffer offer = offer(user);
    if (!offer.possible()) {
      throw new DataViolationException("research", offer.reasonKey(), null);
    }
    hintService.changeLocked(idHint, (security, hint) -> {
      if (!Objects.equals(hint.getRevision(), revision) || !hint.getState().isUnsettled()
          || !SecurityActionHintService.isEligible(security)) {
        throw SecurityActionHintService.changed();
      }
      if (!isPending(idHint)) {
        TaskDataChange task = new TaskDataChange(TaskTypeExtended.SECURITY_ACTION_RESEARCH,
            TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now(), idHint, ENTITY);
        task.setOldValueNumber(user.getIdUser().doubleValue());
        tasks.save(task);
      }
    });
  }

  private boolean isPending(Integer idHint) {
    return List.of(ProgressStateType.PROG_WAITING, ProgressStateType.PROG_RUNNING).stream().anyMatch(state -> tasks
        .existsByIdTaskAndEntityAndIdEntityAndProgressStateType(TASK_TYPE, ENTITY, idHint, state.getValue()));
  }

  /**
   * The state of the latest research of each case.
   *
   * @param idHints the cases
   * @return the state by case; a case without a research or with a finished one is missing
   */
  public Map<Integer, ResearchRun> unfinishedRuns(Collection<Integer> idHints) {
    if (idHints.isEmpty()) {
      return Map.of();
    }
    return tasks.findLatestPerEntity(TASK_TYPE, ENTITY, idHints).stream()
        .filter(task -> task.getProgressStateType() != ProgressStateType.PROG_PROCESSED)
        .collect(Collectors.toMap(TaskDataChange::getIdEntity, SecurityActionResearchService::toRun));
  }

  private static ResearchRun toRun(TaskDataChange task) {
    return switch (task.getProgressStateType()) {
    case PROG_WAITING -> new ResearchRun(ResearchRunState.WAITING, null);
    case PROG_RUNNING -> new ResearchRun(ResearchRunState.RUNNING, null);
    case PROG_TIMEOUT -> new ResearchRun(ResearchRunState.FAILED, SecurityActionResearchRun.FAILED_TIME);
    default -> new ResearchRun(ResearchRunState.FAILED,
        task.getFailedMessageCode() == null ? FAILED_ABORTED : task.getFailedMessageCode());
    };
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
    User user = users.findById(idUser).filter(UserAccessHelper::isAdmin)
        .orElseThrow(() -> new TaskBackgroundException(FAILED_ABORTED, false));
    Case researched = readOnly.execute(_ -> readCase(idHint));
    if (researched == null) {
      throw new TaskBackgroundException(SecurityActionResearchRun.FAILED_CHANGED, false);
    }
    String isinOld = researched.security().getIsin();
    Finding finding = new SecurityActionResearchRun(services, researched, user, () -> SecurityActionHintService
        .isUnchanged(hints.findById(idHint).orElse(null), idHint, isinOld, researched.isinTarget()), available)
            .execute();
    if (!hintService.takeOverResearch(idHint, isinOld, researched.isinTarget(), finding.steps(), finding.research())) {
      throw new TaskBackgroundException(SecurityActionResearchRun.FAILED_CHANGED, false);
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
