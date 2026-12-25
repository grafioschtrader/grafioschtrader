package grafioschtrader.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.types.ProgressStateType;
import grafioschtrader.connector.instrument.BaseFeedConnector;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.instrument.IFeedConnector.FeedIdentifier;
import grafioschtrader.connector.instrument.IFeedConnector.FeedSupport;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.TaskTypeExtended;
import jakarta.persistence.EntityManager;

/**
 * The repeated price check after a split on the migrated test schema, in a rollback-only transaction. The provider is a
 * connector that returns the stored closes, so provider and database agree whether or not they are adjusted.
 */
@GTIntegrationTestContext
@Transactional
class SplitAdjustmentCheckIntegrationTest {
  private static final LocalDate SPLIT_DATE = LocalDate.now().minusDays(3);

  @Autowired
  private EntityManager em;
  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private SecuritysplitJpaRepository splits;
  @Autowired
  private HistoryquoteJpaRepository quotes;

  private final IFeedConnector provider = new StoredClosesConnector();
  private Security security;

  @BeforeEach
  void fixtures() {
    securities.getFeedConnectors().add(provider);
    Assetclass assetClass = em.createQuery("SELECT a FROM Assetclass a ORDER BY a.idAssetClass", Assetclass.class)
        .setMaxResults(1).getSingleResult();
    Stockexchange exchange = em
        .createQuery("SELECT s FROM Stockexchange s ORDER BY s.idStockexchange", Stockexchange.class).setMaxResults(1)
        .getSingleResult();
    security = new Security("Split check", "CHF", assetClass, exchange, SPLIT_DATE.minusYears(10),
        SPLIT_DATE.plusYears(10), null, "SPLCHK", null);
    security.setLeverageFactor(1);
    security.setCreatedBy(0);
    security.setIdConnectorHistory(provider.getID());
    security.setFullLoadTimestamp(LocalDateTime.now());
    em.persist(security);
  }

  @AfterEach
  void removeProvider() {
    securities.getFeedConnectors().remove(provider);
  }

  @Test
  @DisplayName("An unadjusted history is checked again, but by one waiting task only")
  void unadjustedHistoryKeepsOneCheck() throws Exception {
    closes(0.15, 1.5);
    check();
    check();
    assertThat(waiting(TaskTypeExtended.CHECK_RELOAD_SECURITY_ADJUSTED_HISTORICAL_PRICES)).isEqualTo(1);
    assertThat(waiting(TaskTypeExtended.HOLDINGS_SECURITY_REBUILD)).isZero();
  }

  @Test
  @DisplayName("An adjusted history ends the checks and lets the holdings follow the split")
  void adjustedHistoryEndsTheChecks() throws Exception {
    closes(1.6, 1.5);
    check();
    assertThat(waiting(TaskTypeExtended.CHECK_RELOAD_SECURITY_ADJUSTED_HISTORICAL_PRICES)).isZero();
    assertThat(waiting(TaskTypeExtended.HOLDINGS_SECURITY_REBUILD)).isEqualTo(1);
  }

  /** What task 38 does for a split of 10 old for 1 new share. */
  private void check() throws Exception {
    em.flush();
    splits.historicalDataUpdateWhenAdjusted(security,
        List.of(new Securitysplit(security.getId(), SPLIT_DATE, 10, 1, CreateType.CONNECTOR_CREATED)), Optional.empty(),
        true, true);
    em.flush();
  }

  private void closes(double before, double after) {
    for (LocalDate date = SPLIT_DATE.minusDays(40); date.isBefore(LocalDate.now()); date = date.plusDays(1)) {
      em.persist(new Historyquote(security.getId(), HistoryquoteCreateType.CONNECTOR_CREATED, date,
          date.isBefore(SPLIT_DATE) ? before : after));
    }
  }

  private long waiting(TaskTypeExtended type) {
    return em.createQuery("""
        SELECT COUNT(t) FROM TaskDataChange t WHERE t.idTask = ?1 AND t.idEntity = ?2 AND t.progressStateType = ?3""",
        Long.class).setParameter(1, type.getValue()).setParameter(2, security.getId())
        .setParameter(3, ProgressStateType.PROG_WAITING.getValue()).getSingleResult();
  }

  private class StoredClosesConnector extends BaseFeedConnector {
    StoredClosesConnector() {
      super(Map.of(FeedSupport.FS_HISTORY, new FeedIdentifier[] { FeedIdentifier.SECURITY }), "storedcloses",
          "Stored closes", null, EnumSet.noneOf(UrlCheck.class));
    }

    @Override
    public List<Historyquote> getEodSecurityHistory(Security security, LocalDate from, LocalDate to) {
      return quotes.findByIdSecuritycurrencyAndDateBetweenOrderByDate(security.getIdSecuritycurrency(), from, to);
    }
  }
}
