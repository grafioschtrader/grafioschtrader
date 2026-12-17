package grafioschtrader.ppimport;

import static grafioschtrader.config.LimitKeyConfig.ENTITY_NAME_PP_IMPORT_REQUEST;
import static grafioschtrader.config.LimitKeyConfig.KEY_DAY_PP_IMPORT_REQUEST;

import java.time.LocalDate;
import java.time.ZoneOffset;

import org.springframework.stereotype.Service;

import grafiosch.entities.User;
import grafiosch.error.LimitEntityTransactionError;
import grafiosch.exceptions.LimitEntityTransactionException;
import grafiosch.repository.UserEntityChangeCountJpaRepository;
import grafiosch.service.EntityLimitService;

/**
 * Charges analysis and dry runs to one configurable GT daily budget before decryption. The reservation survives
 * validation failures and rollbacks. A receipt is required for the subsequent uncharged commit.
 */
@Service
public class PpRequestBudget {
  private final EntityLimitService limits;
  private final UserEntityChangeCountJpaRepository counters;

  /**
   * Use the same configuration and persistent counters as other GT request limits.
   *
   * @param limits   resolves user, role and default budgets
   * @param counters shared atomic daily operation counters
   */
  public PpRequestBudget(EntityLimitService limits, UserEntityChangeCountJpaRepository counters) {
    this.limits = limits;
    this.counters = counters;
  }

  /**
   * Reserve one request on a fixed UTC day, independent of the client-selected zone. As in McpToolCallLimitService, the
   * insert and conditional update commit separately to avoid competing shared-lock upgrades on first use.
   *
   * @param user authenticated caller
   * @throws LimitEntityTransactionException if the user has consumed today's budget
   */
  public void reserve(User user) {
    var limit = limits.resolve(user, KEY_DAY_PP_IMPORT_REQUEST);
    if (limit.isEmpty()) {
      return;
    }
    LocalDate day = LocalDate.now(ZoneOffset.UTC);
    counters.insertIgnoreZeroCount(user.getIdUser(), day, ENTITY_NAME_PP_IMPORT_REQUEST);
    if (counters.incrementInsertBelowLimit(user.getIdUser(), day, ENTITY_NAME_PP_IMPORT_REQUEST, limit.get()) == 0) {
      throw new LimitEntityTransactionException(
          new LimitEntityTransactionError(ENTITY_NAME_PP_IMPORT_REQUEST, limit.get(), limit.get()));
    }
  }
}
