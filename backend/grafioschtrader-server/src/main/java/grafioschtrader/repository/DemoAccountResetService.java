package grafioschtrader.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.Role;
import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.repository.UserJpaRepository;
import grafiosch.service.DemoAccountService;
import grafiosch.service.DemoAccountService.DemoLanguage;
import grafiosch.service.UserService;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.entities.Tenant;
import grafioschtrader.types.TaskTypeExtended;
import grafioschtrader.types.TenantKindType;

/**
 * Resets one demo account to the copy of its source, as one transaction. The nightly task
 * {@link grafioschtrader.task.exec.CopyTenantToDemoAccountsTask} calls it once per account, so that a failing account
 * never undoes or blocks the reset of another.
 *
 * <p>
 * Nothing is written before the target has been validated: the e-mail pattern alone never authorises a deletion,
 * because a viewer login or a managed client has its own address and may match a pattern by accident.
 * </p>
 */
@Service
public class DemoAccountResetService {

  /**
   * A validated demo source.
   *
   * @param language         the language whose demo accounts are reset from this source
   * @param owner            the sole writable user of the source tenant
   * @param idTenant         the source tenant
   * @param protectedTenants the tenants of both configured sources, which no reset may touch
   */
  public record DemoSource(DemoLanguage language, User owner, Integer idTenant, Set<Integer> protectedTenants) {
  }

  private final UserJpaRepository userJpaRepository;
  private final TenantJpaRepository tenantJpaRepository;
  private final CopyTenantService copyTenantService;
  private final UserService userService;
  private final TaskDataChangeJpaRepository taskDataChangeJpaRepository;
  private final DemoAccountService demoAccountService;

  public DemoAccountResetService(UserJpaRepository userJpaRepository, TenantJpaRepository tenantJpaRepository,
      CopyTenantService copyTenantService, UserService userService,
      TaskDataChangeJpaRepository taskDataChangeJpaRepository, DemoAccountService demoAccountService) {
    this.userJpaRepository = userJpaRepository;
    this.tenantJpaRepository = tenantJpaRepository;
    this.copyTenantService = copyTenantService;
    this.userService = userService;
    this.taskDataChangeJpaRepository = taskDataChangeJpaRepository;
    this.demoAccountService = demoAccountService;
  }

  /**
   * Validates the demo account, removes its relations and its tenant data, writes the copy of the source, restores the
   * account settings and queues the rebuild of the holdings. A rollback discards all of it, including the queued
   * rebuild. READ COMMITTED has the reason given at {@code TenantBaseImpl.deleteMyDataAndUserAccount}: the deletion
   * scans shared tables while price and corporate-action jobs commit.
   *
   * @param source     the validated source of the account's language
   * @param idDemoUser the demo user
   * @throws IllegalArgumentException when the account is no resettable demo account of this source
   * @throws Exception                when a step fails, among them a {@code DataViolationException} with
   *                                  {@code gt.simulation.delete.run.active} while a simulation of the account runs
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED,
      rollbackFor = Exception.class)
  public void reset(DemoSource source, Integer idDemoUser) throws Exception {
    User demo = lockAndValidateTarget(source, idDemoUser);
    tenantJpaRepository.resetDemoAccountRelations(demo, source.protectedTenants());
    tenantJpaRepository.deleteDemoTenantData(demo, source.protectedTenants());
    copyTenantService.copyTenant(source.owner(), demo);
    userService.resetDemoAccountSettings(demo, source.owner());
    taskDataChangeJpaRepository.save(new TaskDataChange(TaskTypeExtended.REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT,
        TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now().plusMinutes(1), demo.getIdTenant(),
        Tenant.class.getSimpleName()));
  }

  /**
   * Locks the demo user and its tenant and checks every condition under which the account may be emptied.
   *
   * @throws IllegalArgumentException naming the violated condition
   */
  private User lockAndValidateTarget(DemoSource source, Integer idDemoUser) {
    User demo = userJpaRepository.lockById(idDemoUser)
        .orElseThrow(() -> refused(idDemoUser, "the user does not exist"));
    if (demoAccountService.languageOf(demo.getUsername()).filter(source.language()::equals).isEmpty()) {
      throw refused(idDemoUser, "its address matches not exactly the pattern of " + source.language());
    }
    if (demo.isHomeTenantReadOnly()) {
      throw refused(idDemoUser, "it is a read-only login");
    }
    if (Role.ROLE_ADMIN.equals(demo.getMostPrivilegedRole())) {
      throw refused(idDemoUser, "it is an administrator");
    }
    Integer idTenant = demo.getIdTenant();
    Tenant tenant = idTenant == null ? null : tenantJpaRepository.lockMonitoringTenant(idTenant).orElse(null);
    if (tenant == null) {
      throw refused(idDemoUser, "its tenant does not exist");
    }
    if (tenant.getTenantKindType() != TenantKindType.MAIN) {
      throw refused(idDemoUser, "its tenant " + idTenant + " is no main tenant");
    }
    if (source.protectedTenants().contains(idTenant)) {
      throw refused(idDemoUser, "its tenant " + idTenant + " is a demo source");
    }
    List<User> writable = userJpaRepository.findByIdTenantAndHomeTenantReadOnlyFalse(idTenant);
    if (writable.size() != 1 || !writable.getFirst().getIdUser().equals(idDemoUser)) {
      throw refused(idDemoUser, "it is not the sole writable user of tenant " + idTenant);
    }
    return demo;
  }

  private static IllegalArgumentException refused(Integer idDemoUser, String reason) {
    return new IllegalArgumentException("Demo account " + idDemoUser + " is not reset: " + reason);
  }
}
