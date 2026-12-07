package grafioschtrader.task.exec;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import grafiosch.BaseConstants;
import grafiosch.entities.Globalparameters;
import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.repository.GlobalparametersJpaRepository;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.repository.UserJpaRepository;
import grafiosch.service.DemoAccountService;
import grafiosch.service.DemoAccountService.DemoLanguage;
import grafiosch.task.ITask;
import grafiosch.types.ITaskType;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.GlobalParamKeyDefault;
import grafioschtrader.repository.DemoAccountResetService;
import grafioschtrader.repository.DemoAccountResetService.DemoSource;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Resets the demo accounts every night to a copy of their source. Visitors share these accounts and change their data,
 * so each one is emptied and copied anew. German and English demo accounts have their own source.
 * <ul>
 * <li>{@code g.demo.account.pattern.de} and {@code g.demo.account.pattern.en} in application.properties name the demo
 * accounts by their e-mail address. An installation without demo accounts configures a pattern that matches
 * nothing.</li>
 * <li>{@code gt.source.demo.idtenant.de} and {@code gt.source.demo.idtenant.en} in the global settings are the source
 * tenants. A language whose source is missing or unusable is skipped.</li>
 * </ul>
 *
 * <p>
 * Without an entity the task resets every demo account of both languages. With an entity {@code User} it is the retry
 * of exactly that account, queued when a simulation of the account was still running. Each account is reset in its own
 * transaction by {@link DemoAccountResetService}. When an account fails, the task throws at the end, so the task row is
 * marked as failed; accounts still waiting for a retry do not count as failed.
 * </p>
 */
@Component
public class CopyTenantToDemoAccountsTask implements ITask {

  /** The last retry; it ends as failed when the simulation of the account is still running. */
  private static final int MAX_RETRY_ATTEMPT = 8;

  private static final int RETRY_DELAY_MINUTES = 15;

  private static final String SIMULATION_RUN_ACTIVE = "gt.simulation.delete.run.active";

  private static final Logger log = LoggerFactory.getLogger(CopyTenantToDemoAccountsTask.class);

  private final UserJpaRepository userJpaRepository;
  private final GlobalparametersJpaRepository globalparametersJpaRepository;
  private final TenantJpaRepository tenantJpaRepository;
  private final TaskDataChangeJpaRepository taskDataChangeRepository;
  private final DemoAccountResetService demoAccountResetService;
  private final DemoAccountService demoAccountService;

  public CopyTenantToDemoAccountsTask(UserJpaRepository userJpaRepository,
      GlobalparametersJpaRepository globalparametersJpaRepository, TenantJpaRepository tenantJpaRepository,
      TaskDataChangeJpaRepository taskDataChangeRepository, DemoAccountResetService demoAccountResetService,
      DemoAccountService demoAccountService) {
    this.userJpaRepository = userJpaRepository;
    this.globalparametersJpaRepository = globalparametersJpaRepository;
    this.tenantJpaRepository = tenantJpaRepository;
    this.taskDataChangeRepository = taskDataChangeRepository;
    this.demoAccountResetService = demoAccountResetService;
    this.demoAccountService = demoAccountService;
  }

  @Override
  public ITaskType getTaskType() {
    return TaskTypeExtended.COPY_SOURCE_ACCOUNT_TO_DEMO_ACCOUNTS;
  }

  @Scheduled(cron = "${gt.demo.account.tenant.copy}", zone = BaseConstants.TIME_ZONE)
  public void createCopyTenantToDemoAccountsTask() {
    TaskDataChange taskDataChange = new TaskDataChange(getTaskType(), TaskDataExecPriority.PRIO_LOW);
    taskDataChangeRepository.save(taskDataChange);
  }

  /**
   * Runs without a transaction of its own; every account gets one in {@link DemoAccountResetService#reset}.
   *
   * @throws IllegalStateException naming the failed accounts and skipped languages, when there is one
   */
  @Override
  public void doWork(TaskDataChange taskDataChange) {
    List<String> failures = new ArrayList<>();
    Set<Integer> protectedTenants = Stream.of(DemoLanguage.values()).map(this::sourceIdTenant)
        .filter(Objects::nonNull).collect(Collectors.toUnmodifiableSet());
    if (taskDataChange.getIdEntity() == null) {
      for (DemoLanguage language : DemoLanguage.values()) {
        Optional<DemoSource> source = resolveSource(language, protectedTenants, failures);
        if (source.isPresent()) {
          for (User target : userJpaRepository.getUsersByMailPattern(demoAccountService.patternOf(language))) {
            resetAccount(source.get(), target.getIdUser(), 0, failures);
          }
        }
      }
    } else {
      retryAccount(taskDataChange, protectedTenants, failures);
    }
    if (!failures.isEmpty()) {
      throw new IllegalStateException("Reset of demo accounts failed: " + String.join("; ", failures));
    }
  }

  private void retryAccount(TaskDataChange taskDataChange, Set<Integer> protectedTenants, List<String> failures) {
    Integer idUser = taskDataChange.getIdEntity();
    int attempt = taskDataChange.getOldValueNumber() == null ? 1 : taskDataChange.getOldValueNumber().intValue();
    Optional<DemoLanguage> language = userJpaRepository.findById(idUser)
        .flatMap(user -> demoAccountService.languageOf(user.getUsername()));
    if (language.isEmpty()) {
      failures.add("user " + idUser + ": no demo account");
      return;
    }
    resolveSource(language.get(), protectedTenants, failures)
        .ifPresent(source -> resetAccount(source, idUser, attempt, failures));
  }

  /**
   * Resets one account. A running simulation of the account postpones it by a retry of this account alone, so that the
   * retry never empties a neighbour that has already been reset.
   *
   * @param attempt 0 for the scheduled run, otherwise the number of the retry
   */
  private void resetAccount(DemoSource source, Integer idUser, int attempt, List<String> failures) {
    try {
      demoAccountResetService.reset(source, idUser);
    } catch (DataViolationException dve) {
      boolean simulationActive = dve.getDataViolation().stream()
          .anyMatch(v -> SIMULATION_RUN_ACTIVE.equals(v.getMessageKey()));
      if (simulationActive && attempt < MAX_RETRY_ATTEMPT) {
        queueRetry(idUser, attempt + 1);
      } else {
        failed(idUser, dve, failures);
      }
    } catch (Exception e) {
      failed(idUser, e, failures);
    }
  }

  private void queueRetry(Integer idUser, int attempt) {
    TaskDataChange retry = new TaskDataChange(getTaskType(), TaskDataExecPriority.PRIO_LOW,
        LocalDateTime.now().plusMinutes(RETRY_DELAY_MINUTES), idUser, User.class.getSimpleName());
    retry.setOldValueNumber((double) attempt);
    taskDataChangeRepository.save(retry);
    log.info("Demo account {} is postponed by a running simulation, retry {} queued", idUser, attempt);
  }

  private void failed(Integer idUser, Exception e, List<String> failures) {
    log.error("Demo account {} could not be reset", idUser, e);
    failures.add("user " + idUser + ": " + e.getMessage());
  }

  /**
   * Resolves and checks the source of a language before any account of it is touched. A skipped language counts as one
   * failure and never stops the other language.
   */
  private Optional<DemoSource> resolveSource(DemoLanguage language, Set<Integer> protectedTenants,
      List<String> failures) {
    Integer idTenant = sourceIdTenant(language);
    String reason = null;
    User owner = null;
    if (idTenant == null) {
      reason = "the global parameter " + sourceKey(language) + " is not set";
    } else {
      List<User> writable = userJpaRepository.findByIdTenantAndHomeTenantReadOnlyFalse(idTenant);
      if (writable.size() != 1) {
        reason = "tenant " + idTenant + " has " + writable.size() + " writable users instead of one";
      } else if (demoAccountService.isDemo(writable.getFirst())) {
        reason = "the owner of tenant " + idTenant + " is itself a demo account";
      } else if (tenantJpaRepository.countTransactionsOnOwnPrivateInstruments(idTenant) > 0) {
        reason = "tenant " + idTenant + " has transactions on its own private instruments";
      } else {
        owner = writable.getFirst();
      }
    }
    if (reason != null) {
      log.error("Demo accounts of language {} are skipped: {}", language, reason);
      failures.add("language " + language + ": " + reason);
      return Optional.empty();
    }
    return Optional.of(new DemoSource(language, owner, idTenant, protectedTenants));
  }

  private Integer sourceIdTenant(DemoLanguage language) {
    return globalparametersJpaRepository.findById(sourceKey(language)).map(Globalparameters::getPropertyInt)
        .orElse(null);
  }

  private static String sourceKey(DemoLanguage language) {
    return language == DemoLanguage.DE ? GlobalParamKeyDefault.GLOB_KEY_SOURCE_DEMO_ID_TENANT_DE
        : GlobalParamKeyDefault.GLOB_KEY_SOURCE_DEMO_ID_TENANT_EN;
  }

}
