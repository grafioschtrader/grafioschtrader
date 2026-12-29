package grafioschtrader.connector.instrument.generic;

import static grafioschtrader.config.LimitKeyConfig.ENTITY_NAME_CONNECTOR_DRAFT_CHECK;
import static grafioschtrader.config.LimitKeyConfig.KEY_DAY_CONNECTOR_DRAFT_CHECK;

import java.time.LocalDate;
import java.time.ZoneOffset;

import org.springframework.stereotype.Service;

import grafiosch.entities.User;
import grafiosch.error.LimitEntityTransactionError;
import grafiosch.exceptions.LimitEntityTransactionException;
import grafiosch.repository.UserEntityChangeCountJpaRepository;
import grafiosch.service.EntityLimitService;

/**
 * The daily budget of connector checks. Every check makes this installation call an address of the user's choice, so
 * the unit is reserved before the first request and stays consumed when the request fails.
 */
@Service
public class ConnectorCheckBudget {

  private final EntityLimitService limits;
  private final UserEntityChangeCountJpaRepository counters;

  public ConnectorCheckBudget(EntityLimitService limits, UserEntityChangeCountJpaRepository counters) {
    this.limits = limits;
    this.counters = counters;
  }

  /**
   * Reserves one check for the current UTC day. The insert and the conditional update commit separately, so that two
   * first checks of a day do not wait for each other's lock.
   *
   * @param user the user who asked for the check
   * @throws LimitEntityTransactionException when the budget of the day is used up
   */
  public void reserve(User user) {
    var limit = limits.resolve(user, KEY_DAY_CONNECTOR_DRAFT_CHECK);
    if (limit.isEmpty()) {
      return;
    }
    LocalDate day = LocalDate.now(ZoneOffset.UTC);
    counters.insertIgnoreZeroCount(user.getIdUser(), day, ENTITY_NAME_CONNECTOR_DRAFT_CHECK);
    if (counters.incrementInsertBelowLimit(user.getIdUser(), day, ENTITY_NAME_CONNECTOR_DRAFT_CHECK,
        limit.get()) == 0) {
      throw new LimitEntityTransactionException(
          new LimitEntityTransactionError(ENTITY_NAME_CONNECTOR_DRAFT_CHECK, limit.get(), limit.get()));
    }
  }
}
