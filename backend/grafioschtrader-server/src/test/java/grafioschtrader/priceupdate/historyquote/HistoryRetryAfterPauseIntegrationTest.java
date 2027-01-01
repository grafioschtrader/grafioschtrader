package grafioschtrader.priceupdate.historyquote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import grafioschtrader.entities.Security;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.service.GlobalparametersService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * The selection of the instruments whose pause is over runs against the test database. Changes are rolled back, or
 * restored where the test needs committed data.
 */
@GTIntegrationTestContext
@Transactional
class HistoryRetryAfterPauseIntegrationTest {

  private static final int NUMBER_OF_CASES = 7;

  @Autowired
  private GlobalparametersService parameters;
  @Autowired
  private IHistoryquoteEntityAccess<Security> historyAccess;
  @Autowired
  private PlatformTransactionManager transactionManager;
  @PersistenceContext
  private EntityManager em;

  @Test
  @DisplayName("Only active instruments at the limit whose pause is over or was never recorded are due")
  void selectsDueInstruments() {
    LocalDate today = LocalDate.now();
    short limit = parameters.getMaxHistoryRetry();
    short allPauses = (short) parameters.getHistoryRetryPauses().days().size();
    List<Security> cases = em.createQuery("""
        SELECT s FROM Security s WHERE s.idConnectorHistory IS NOT NULL AND s.activeToDate >= ?1
        ORDER BY s.idSecuritycurrency""", Security.class).setParameter(1, today).setMaxResults(NUMBER_OF_CASES)
        .getResultList();
    assertEquals(NUMBER_OF_CASES, cases.size());

    Security pauseOver = prepare(cases.get(0), limit, 1, today);
    Security neverRecorded = prepare(cases.get(1), limit, 0, null);
    Security countedByGTNet = prepare(cases.get(2), limit + 5, 2, today.minusDays(3));
    prepare(cases.get(3), limit, 1, today.plusDays(1));
    prepare(cases.get(4), limit, allPauses, null);
    prepare(cases.get(5), limit - 1, 1, today.minusDays(1));
    prepare(cases.get(6), limit, 1, today).setActiveToDate(today.minusDays(1));

    var connectorThru = new HistoryquoteThruConnector<>(em, parameters, List.of(), historyAccess, Security.class, null);
    List<Security> due = new ArrayList<>(
        connectorThru.findDueAfterPause(null).stream().map(paused -> paused.securityCurrency()).toList());
    due.retainAll(cases);
    assertEquals(List.of(pauseOver, neverRecorded, countedByGTNet),
        due.stream().sorted((a, b) -> a.getIdSecuritycurrency() - b.getIdSecuritycurrency()).toList());

    int idStockexchange = pauseOver.getStockexchange().getIdStockexchange();
    assertEquals(due.stream().filter(s -> s.getStockexchange().getIdStockexchange() == idStockexchange).count(),
        connectorThru.findDueAfterPause(List.of(idStockexchange)).stream()
            .filter(p -> cases.contains(p.securityCurrency())).count());
  }

  @Test
  @DisplayName("After the close of an exchange only its own instruments without prices are requested")
  void emptyInstrumentsAreLimitedToTheExchange() {
    List<Security> cases = em.createQuery("""
        SELECT s FROM Security s WHERE s.idConnectorHistory IS NOT NULL
        ORDER BY s.stockexchange.idStockexchange, s.idSecuritycurrency""", Security.class).getResultList();
    Security first = cases.getFirst();
    Security last = cases.getLast();
    Integer idStockexchange = first.getStockexchange().getIdStockexchange();
    assertNotEquals(idStockexchange, last.getStockexchange().getIdStockexchange());
    for (Security security : List.of(first, last)) {
      prepare(security, 0, 0, null);
      em.createQuery("DELETE FROM Historyquote h WHERE h.idSecuritycurrency = ?1")
          .setParameter(1, security.getIdSecuritycurrency()).executeUpdate();
    }

    var connectorThru = new HistoryquoteThruConnector<>(em, parameters, List.of(), historyAccess, Security.class, null);
    assertTrue(connectorThru.findEmptyHistoryquote(null).containsAll(List.of(first, last)));
    List<Security> ofExchange = connectorThru.findEmptyHistoryquote(List.of(idStockexchange));
    assertTrue(ofExchange.contains(first));
    assertFalse(ofExchange.contains(last));
  }

  @Test
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  @DisplayName("The daily job finds due instruments without a surrounding transaction")
  void selectsDueInstrumentsWithoutTransaction() {
    LocalDate today = LocalDate.now();
    var transaction = new TransactionTemplate(transactionManager);
    Security before = em.createQuery("""
        SELECT s FROM Security s WHERE s.idConnectorHistory IS NOT NULL AND s.activeToDate >= ?1
        ORDER BY s.idSecuritycurrency""", Security.class).setParameter(1, today).setMaxResults(1).getResultList()
        .getFirst();
    Integer id = before.getIdSecuritycurrency();
    transaction
        .executeWithoutResult(_ -> prepare(em.find(Security.class, id), parameters.getMaxHistoryRetry(), 1, today));
    try {
      var connectorThru = new HistoryquoteThruConnector<>(em, parameters, List.of(), historyAccess, Security.class,
          null);
      assertTrue(connectorThru.findDueAfterPause(null).stream()
          .anyMatch(paused -> paused.securityCurrency().getIdSecuritycurrency().equals(id)));
    } finally {
      transaction.executeWithoutResult(_ -> prepare(em.find(Security.class, id), before.getRetryHistoryLoad(),
          before.getHistoryPauseStep(), before.getHistoryNextAttempt()));
    }
  }

  private Security prepare(Security security, int retry, int pauseStep, LocalDate nextAttempt) {
    security.setRetryHistoryLoad((short) retry);
    security.setHistoryPause((short) pauseStep, nextAttempt);
    return security;
  }
}
