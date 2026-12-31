package grafioschtrader.task.exec;

import java.util.Optional;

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
 * Changed currency of tenant and portfolio it needs a creation of currencies and possible recreation of holing tables.
 */

@Component
public class CurrencyChangedTenantAndPortfolioTask implements ITask {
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
    return TaskTypeExtended.CURRENCY_CHANGED_ON_TENANT_AND_PORTFOLIO;
  }

  @Override
  // READ_COMMITTED: a booking may commit while this job waits for the lock of the tenant
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void doWork(TaskDataChange taskDataChange) {
    Integer idTenant = taskDataChange.getIdEntity();
    Optional<Tenant> tenantOpt = tenantJpaRepository.createNotExistingCurrencypairs(idTenant);
    if (tenantOpt.isPresent()) {
      for (Portfolio portfolio : tenantOpt.get().getPortfolioList()) {
        portfolioJpaRepository.createNotExistingCurrencypairs(portfolio.getIdPortfolio());
      }
      holdSecurityaccountSecurityRepository.createSecurityHoldingsEntireByTenant(idTenant);
      // The order of a booking, balance before deposit, so that the two never wait for each other
      holdCashaccountBalanceJpaRepository.createCashaccountBalanceEntireByTenant(idTenant);
      holdCashaccountDepositJpaRepository.createCashaccountDepositTimeFrameByTenant(idTenant);
      holdDailyTotalMarker.markDirtyInFull(idTenant);
    }
  }

}
