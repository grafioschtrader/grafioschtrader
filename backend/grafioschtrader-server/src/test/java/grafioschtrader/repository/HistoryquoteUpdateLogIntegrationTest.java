package grafioschtrader.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.rest.GTIntegrationTestContext;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * Counting the securities with new prices runs against the test database. Changes are rolled back.
 */
@GTIntegrationTestContext
@Transactional
class HistoryquoteUpdateLogIntegrationTest {

  @Autowired
  private HistoryquoteUpdateLogJpaRepository updateLogs;
  @PersistenceContext
  private EntityManager em;

  @Test
  @DisplayName("A security with several new prices counts once, one without new prices not at all")
  void countsSecuritiesWithNewQuotes() {
    Security security = em.createQuery("SELECT s FROM Security s ORDER BY s.idSecuritycurrency", Security.class)
        .setMaxResults(1).getSingleResult();
    Integer idStockexchange = security.getStockexchange().getIdStockexchange();
    LocalDate oldest = LocalDate.now().minusDays(30);
    em.createQuery("DELETE FROM Historyquote h WHERE h.idSecuritycurrency = ?1 AND h.date >= ?2")
        .setParameter(1, security.getIdSecuritycurrency()).setParameter(2, oldest).executeUpdate();
    LocalDateTime since = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS).plusYears(1);
    assertTrue(updateLogs.countSecuritiesWithNewQuotes(List.of(idStockexchange), oldest, since).isEmpty());

    for (int daysBack = 1; daysBack <= 2; daysBack++) {
      Historyquote quote = new Historyquote();
      quote.setIdSecuritycurrency(security.getIdSecuritycurrency());
      quote.setDate(LocalDate.now().minusDays(daysBack));
      quote.setClose(100d);
      quote.setCreateModifyTime(since);
      em.persist(quote);
    }
    em.flush();

    var counted = updateLogs.countSecuritiesWithNewQuotes(List.of(idStockexchange), oldest, since);
    assertEquals(1, counted.size());
    assertEquals(idStockexchange, counted.getFirst().getIdStockexchange());
    assertEquals(1, counted.getFirst().getSecurities());
  }
}
