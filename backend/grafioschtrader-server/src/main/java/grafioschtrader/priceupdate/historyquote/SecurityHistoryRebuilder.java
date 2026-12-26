package grafioschtrader.priceupdate.historyquote;

import org.hibernate.exception.SnapshotIsolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafioschtrader.entities.Security;
import grafioschtrader.repository.SecurityJpaRepository;

/**
 * Rebuilds the price history of a security in a transaction of its own and repeats it when another transaction has
 * changed the security in the meantime. The download takes seconds, and an administrator who records the steps of an
 * ISIN chain changes a security right after GT has created it and begun to load it. The row is not locked during the
 * download, because the administrator would then wait for it.
 */
@Component
public class SecurityHistoryRebuilder {

  private static final Logger log = LoggerFactory.getLogger(SecurityHistoryRebuilder.class);

  private static final int MAX_ATTEMPTS = 3;

  private final SecurityJpaRepository securityJpaRepository;
  private final PlatformTransactionManager platformTransactionManager;

  public SecurityHistoryRebuilder(SecurityJpaRepository securityJpaRepository,
      PlatformTransactionManager platformTransactionManager) {
    this.securityJpaRepository = securityJpaRepository;
    this.platformTransactionManager = platformTransactionManager;
  }

  /**
   * Loads the complete price history again. Every attempt reads the security anew and downloads the prices again, since
   * the change may concern its connector or its active period.
   *
   * @param idSecuritycurrency the security
   * @return the saved security, null when it does not exist
   */
  public Security rebuild(Integer idSecuritycurrency) {
    for (int attempt = 1;; attempt++) {
      try {
        return new TransactionTemplate(platformTransactionManager).execute(_ -> securityJpaRepository
            .findById(idSecuritycurrency).map(securityJpaRepository::rebuildSecurityCurrencypairHisotry).orElse(null));
      } catch (final RuntimeException ex) {
        if (attempt == MAX_ATTEMPTS || !isConcurrentChange(ex)) {
          throw ex;
        }
        log.info("Security {} was changed while its prices were loaded, attempt {} of {} is repeated",
            idSecuritycurrency, attempt, MAX_ATTEMPTS);
      }
    }
  }

  /**
   * Tells whether a write failed only because another transaction was faster. Spring does not translate the snapshot
   * conflict of MariaDB (error 1020), so the causes are searched for it.
   *
   * @param ex the failure of a write
   * @return true when the same work can succeed in a new transaction
   */
  static boolean isConcurrentChange(Throwable ex) {
    for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
      if (cause instanceof ConcurrencyFailureException || cause instanceof SnapshotIsolationException) {
        return true;
      }
    }
    return false;
  }
}
