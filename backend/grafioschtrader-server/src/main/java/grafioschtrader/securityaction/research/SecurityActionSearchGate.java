package grafioschtrader.securityaction.research;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.entities.User;
import grafiosch.service.DailyLimitService;
import grafiosch.types.OperationType;
import grafioschtrader.config.LimitKeyConfig;

/**
 * Counts every web search against the daily budget of the user before it is sent, so that a failed one counts as well.
 * The check and the booking form one JVM-wide critical section, because {@link DailyLimitService#check} neither locks
 * the counter nor finds one that does not exist yet.
 */
@Service
public class SecurityActionSearchGate {

  private static final Object LOCK = new Object();

  private final DailyLimitService dailyLimitService;
  private final TransactionTemplate ownTransaction;

  public SecurityActionSearchGate(DailyLimitService dailyLimitService, PlatformTransactionManager transactionManager) {
    this.dailyLimitService = dailyLimitService;
    ownTransaction = new TransactionTemplate(transactionManager);
    ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  /**
   * Reserves one search.
   *
   * @param user the user on whose behalf the web is searched
   * @throws grafiosch.exceptions.LimitEntityTransactionException when the daily budget is used up
   */
  public void reserve(User user) {
    synchronized (LOCK) {
      ownTransaction.executeWithoutResult(_ -> {
        dailyLimitService.check(user, LimitKeyConfig.ENTITY_NAME_SECURITY_ACTION_SEARCH, 1);
        dailyLimitService.log(user.getIdUser(), LimitKeyConfig.ENTITY_NAME_SECURITY_ACTION_SEARCH, OperationType.ADD,
            1);
      });
    }
  }
}
