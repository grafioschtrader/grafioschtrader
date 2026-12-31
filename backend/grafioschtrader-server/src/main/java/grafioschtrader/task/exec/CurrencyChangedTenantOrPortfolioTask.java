package grafioschtrader.task.exec;

import java.util.Arrays;
import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.TaskDataChange;
import grafiosch.task.ITask;
import grafiosch.types.ITaskType;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Tenant;
import grafioschtrader.repository.HoldCashaccountBalanceJpaRepository;
import grafioschtrader.repository.HoldCashaccountDepositJpaRepository;
import grafioschtrader.repository.HoldSecurityaccountSecurityJpaRepository;
import grafioschtrader.repository.PortfolioJpaRepository;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.service.HoldDailyTotalMarker;
import grafioschtrader.types.TaskTypeExtended;

/**
 * If the main currency of a tenant or one of their portfolios changes, any missing currency pairs must be created for
 * this main currency. The position tables must also be reconstructed.
 */
@Component
public class CurrencyChangedTenantOrPortfolioTask implements ITask {

  @Autowired
  private TenantJpaRepository tenantJpaRepository;

  @Autowired
  private PortfolioJpaRepository portfolioJpaRepository;

  @Autowired
  private HoldSecurityaccountSecurityJpaRepository holdSecurityaccountSecurityRepository;

  @Autowired
  private HoldCashaccountDepositJpaRepository holdCashaccountDepositJpaRepository;

  @Autowired
  private HoldCashaccountBalanceJpaRepository holdCashaccountBalanceJpaRepository;

  @Autowired
  private HoldDailyTotalMarker holdDailyTotalMarker;

  @Override
  public ITaskType getTaskType() {
    return TaskTypeExtended.CURRENCY_CHANGED_ON_TENANT_OR_PORTFOLIO;
  }

  @Override
  public List<String> getAllowedEntities() {
    return Arrays.asList(Portfolio.class.getSimpleName(), Tenant.class.getSimpleName());
  }

  @Override
  // READ_COMMITTED: a booking may commit while this job waits for the lock of the tenant
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void doWork(TaskDataChange taskDataChange) {
    Integer idEntity = taskDataChange.getIdEntity();
    Integer idTenant = Tenant.class.getSimpleName().equals(taskDataChange.getEntity())
        ? tenantJpaRepository.createNotExistingCurrencypairs(idEntity).map(Tenant::getIdTenant).orElse(null)
        : portfolioJpaRepository.createNotExistingCurrencypairs(idEntity);
    if (idTenant == null) {
      // The tenant or portfolio was deleted while the job was waiting
      return;
    }
    holdSecurityaccountSecurityRepository.createSecurityHoldingsEntireByTenant(idTenant);
    // The order of a booking, balance before deposit, so that the two never wait for each other
    holdCashaccountBalanceJpaRepository.createCashaccountBalanceEntireByTenant(idTenant);
    holdCashaccountDepositJpaRepository.createCashaccountDepositTimeFrameByTenant(idTenant);
    holdDailyTotalMarker.markDirtyInFull(idTenant);
  }

}
