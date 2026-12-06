package grafioschtrader.task.exec.unofficial;

import java.util.List;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

import grafiosch.entities.TaskDataChange;
import grafiosch.exceptions.TaskBackgroundException;
import grafiosch.task.ITask;
import grafiosch.types.ITaskType;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.repository.SecurityaccountJpaRepository;
import grafioschtrader.service.CustodyFeeRegenerationService;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Unofficial administrator task: deletes the custody fees generated for one securities account and books them again
 * from the custody section of its fee model, over the whole lifetime of the account. The administrator picks the
 * account in the task monitor and can repeat the task at will.
 *
 * <p>
 * The bean exists only when {@value UnofficialTaskScope#PROPERTY} names at least one user, so on every other
 * installation the task type is neither offered nor executable. It accepts only an account of a tenant of those users
 * ({@link UnofficialTaskScope}), also when the ID was typed in by hand.
 * </p>
 */
@Component
@ConditionalOnExpression(UnofficialTaskScope.ENABLED_EXPRESSION)
public class RegenerateCustodyFeesTask implements ITask {

  private static final String FAILED = "gt.custody.regenerate.failed";

  private final CustodyFeeRegenerationService custodyFeeRegenerationService;
  private final SecurityaccountJpaRepository securityaccountJpaRepository;
  private final UnofficialTaskScope unofficialTaskScope;

  public RegenerateCustodyFeesTask(CustodyFeeRegenerationService custodyFeeRegenerationService,
      SecurityaccountJpaRepository securityaccountJpaRepository, UnofficialTaskScope unofficialTaskScope) {
    this.custodyFeeRegenerationService = custodyFeeRegenerationService;
    this.securityaccountJpaRepository = securityaccountJpaRepository;
    this.unofficialTaskScope = unofficialTaskScope;
  }

  @Override
  public ITaskType getTaskType() {
    return TaskTypeExtended.UNOFFICIAL_REGENERATE_CUSTODY_FEES;
  }

  @Override
  public List<String> getAllowedEntities() {
    return List.of(Securityaccount.class.getSimpleName());
  }

  /**
   * Runs the regeneration in its own database transaction. A refusal has already rolled that transaction back when it
   * arrives here, so the task exception asks for no further rollback and only carries the reason to the task monitor.
   */
  @Override
  public void doWork(TaskDataChange taskDataChange) throws TaskBackgroundException {
    Integer idSecurityaccount = taskDataChange.getIdEntity();
    if (idSecurityaccount == null) {
      throw new TaskBackgroundException(FAILED, List.of("No securities account selected"), false);
    }
    Integer idTenant = securityaccountJpaRepository.findById(idSecurityaccount).map(Securityaccount::getIdTenant)
        .orElse(null);
    if (!unofficialTaskScope.allows(idTenant)) {
      throw new TaskBackgroundException(FAILED, List.of("Securities account " + idSecurityaccount
          + " does not belong to a tenant of a user named in " + UnofficialTaskScope.PROPERTY), false);
    }
    try {
      custodyFeeRegenerationService.regenerate(idSecurityaccount);
    } catch (RuntimeException e) {
      throw new TaskBackgroundException(FAILED,
          List.of(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()), false);
    }
  }
}
