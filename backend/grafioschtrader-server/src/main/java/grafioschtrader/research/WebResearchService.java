package grafioschtrader.research;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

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
import grafioschtrader.entities.Tenant;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.research.WebResearchRun.Services;
import grafioschtrader.types.AIRequestPurpose;
import grafioschtrader.types.TaskTypeExtended;
import grafioschtrader.udffill.ai.AIChatModelProvider;
import grafioschtrader.udffill.ai.AIChatModelProvider.AIProviderChoice;

/**
 * The part of a research in the web that does not depend on its case: what it costs, its background task and its run.
 * The latest task of an entity is the state of its research.
 */
@Service
public class WebResearchService {

  /** Reason of a failure that has no more precise one, such as a restart of the server. */
  public static final String FAILED_ABORTED = "gt.security.action.research.aborted";
  static final String REASON_NO_PROVIDER = "gt.security.action.research.no.provider";
  static final String REASON_NO_SEARCH_KEY = "gt.security.action.research.no.search.key";

  /** Text keys of the values the search service receives. */
  private static final List<String> SEARCH_FIELDS = List.of("ISIN", "CUSIP", "TICKER_SYMBOL", "NAME");

  private final TaskDataChangeJpaRepository tasks;
  private final UserJpaRepository users;
  private final TenantJpaRepository tenants;
  private final Services services;

  public WebResearchService(TaskDataChangeJpaRepository tasks, UserJpaRepository users, TenantJpaRepository tenants,
      SecurityActionWebSearch webSearch, SecurityActionSearchGate searchGate, SourceReader sourceReader,
      AIChatModelProvider models) {
    this.tasks = tasks;
    this.users = users;
    this.tenants = tenants;
    services = new Services(webSearch, searchGate, sourceReader, models);
  }

  /**
   * Describes what a research costs and passes on.
   *
   * @param user        the administrator, whose home tenant pays the model calls
   * @param purpose     purpose of the model calls
   * @param modelFields text keys of the values the model receives besides those of the search
   * @return the offer, with the reason when no research is possible
   */
  public ResearchOffer offer(User user, AIRequestPurpose purpose, List<String> modelFields) {
    List<AIProviderChoice> providers = services.models().getProviders(user, purpose);
    String reason = providers.isEmpty() ? REASON_NO_PROVIDER
        : services.webSearch().isConfigured() ? null : REASON_NO_SEARCH_KEY;
    String tenant = user.getIdTenant() == null ? null
        : tenants.findById(user.getIdTenant()).map(Tenant::getTenantName).orElse(null);
    return new ResearchOffer(reason == null, reason, providers.stream().map(AIProviderChoice::label).toList(), tenant,
        WebResearchRun.MAX_ROUNDS * providers.size(), WebResearchRun.MAX_SEARCHES, SEARCH_FIELDS, modelFields);
  }

  /**
   * Refuses a start for which a provider or a key is missing.
   *
   * @param offer the offer for the administrator
   * @throws DataViolationException with the reason when no research is possible
   */
  public static void requirePossible(ResearchOffer offer) {
    if (!offer.possible()) {
      throw new DataViolationException("research", offer.reasonKey(), null);
    }
  }

  /**
   * Enqueues a research unless one is waiting or running. The caller holds a lock that serializes the starts of the
   * same entity.
   *
   * @param taskType type of the task
   * @param entity   name of the entity
   * @param idEntity its id
   * @param user     the administrator
   */
  public void enqueue(TaskTypeExtended taskType, String entity, Integer idEntity, User user) {
    if (!isPending(taskType, entity, idEntity)) {
      TaskDataChange task = new TaskDataChange(taskType, TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now(),
          idEntity, entity);
      task.setOldValueNumber(user.getIdUser().doubleValue());
      tasks.save(task);
    }
  }

  /** @return true while a research of the entity is waiting or running */
  public boolean isPending(TaskTypeExtended taskType, String entity, Integer idEntity) {
    return List.of(ProgressStateType.PROG_WAITING, ProgressStateType.PROG_RUNNING).stream()
        .anyMatch(state -> tasks.existsByIdTaskAndEntityAndIdEntityAndProgressStateType(taskType.getValue(), entity,
            idEntity, state.getValue()));
  }

  /**
   * The state of the latest research of each entity.
   *
   * @param taskType   type of the task
   * @param entity     name of the entity
   * @param idEntities the ids of the entities
   * @return the state by id; an entity without a research or with a finished one is missing
   */
  public Map<Integer, ResearchRun> unfinishedRuns(TaskTypeExtended taskType, String entity,
      Collection<Integer> idEntities) {
    if (idEntities.isEmpty()) {
      return Map.of();
    }
    return tasks.findLatestPerEntity(taskType.getValue(), entity, idEntities).stream()
        .filter(task -> task.getProgressStateType() != ProgressStateType.PROG_PROCESSED)
        .collect(Collectors.toMap(TaskDataChange::getIdEntity, WebResearchService::toRun));
  }

  private static ResearchRun toRun(TaskDataChange task) {
    return switch (task.getProgressStateType()) {
    case PROG_WAITING -> new ResearchRun(ResearchRunState.WAITING, null);
    case PROG_RUNNING -> new ResearchRun(ResearchRunState.RUNNING, null);
    case PROG_TIMEOUT -> new ResearchRun(ResearchRunState.FAILED, WebResearchRun.FAILED_TIME);
    default -> new ResearchRun(ResearchRunState.FAILED,
        task.getFailedMessageCode() == null ? FAILED_ABORTED : task.getFailedMessageCode());
    };
  }

  /**
   * Finds the administrator who has started a research.
   *
   * @param idUser the user the task names, null for a task that was created by hand
   * @return the administrator
   * @throws TaskBackgroundException when the user is missing or no administrator any more
   */
  public User requireAdmin(Integer idUser) throws TaskBackgroundException {
    User user = idUser == null ? null : users.findById(idUser).orElse(null);
    if (user == null || !UserAccessHelper.isAdmin(user)) {
      throw new TaskBackgroundException(FAILED_ABORTED, false);
    }
    return user;
  }

  /**
   * Runs a research. No database transaction may be open.
   *
   * @param assignment what is researched
   * @param user       the administrator
   * @param available  time until the task times out
   * @return the finding
   * @throws TaskBackgroundException with the message key of the cause when the research ends without a result
   */
  public <F> F run(ResearchAssignment<?, F> assignment, User user, Duration available) throws TaskBackgroundException {
    return new WebResearchRun<>(services, assignment, user, available).execute();
  }
}
