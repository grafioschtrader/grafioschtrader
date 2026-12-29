package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.apache.commons.validator.routines.checkdigit.ISINCheckDigit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.entities.Role;
import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.repository.RoleJpaRepository;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.connector.instrument.BaseFeedConnector;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.task.exec.SecurityLoadHistoricalIntraPriceDataTask;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.TaskTypeExtended;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;

/**
 * An administrator records the steps of an ISIN chain one after the other, while GT still loads the prices of the
 * security the previous step has created. Both write the row of that security. The data is committed, because the
 * conflict only exists between two transactions, and removed before and after each test.
 */
@GTIntegrationTestContext
class SecurityActionDuringPriceLoadIntegrationTest {
  private static final LocalDate ACTION_DATE = LocalDate.of(2024, 11, 7);
  private static final String ISIN_OLD = isin("CH998765480");
  private static final String ISIN_NEW = isin("CH998765481");
  private static final double CONCURRENT_PRICE = 5.25;

  @Autowired
  private EntityManagerFactory emf;
  @Autowired
  private EntityManager em;
  @Autowired
  private PlatformTransactionManager transactionManager;
  @Autowired
  private JdbcTemplate jdbc;
  @Autowired
  private RoleJpaRepository roles;
  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private SecurityActionService actionService;
  @Autowired
  private SecurityLoadHistoricalIntraPriceDataTask loadTask;

  private Integer idOld;

  @BeforeEach
  void fixtures() {
    removeData();
    User admin = new User(1);
    admin.setIdUser(0);
    admin.setLocaleStr("en");
    admin.setRoles(List.of(roles.findByRolename(Role.ROLE_ADMIN)));
    var authentication = new UsernamePasswordAuthenticationToken("load conflict admin", "",
        List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
    authentication.setDetails(admin);
    SecurityContextHolder.getContext().setAuthentication(authentication);
    idOld = new TransactionTemplate(transactionManager).execute(_ -> {
      equity("Load conflict new", ISIN_NEW, null);
      return equity("Load conflict old", ISIN_OLD, LoadedDuringRecording.ID).getIdSecuritycurrency();
    });
  }

  @AfterEach
  void cleanUp() {
    SecurityContextHolder.clearContext();
    removeData();
  }

  @Test
  @DisplayName("An ISIN change is recorded although a price load has written the security since it was read")
  void recordsAfterConcurrentWrite() throws Exception {
    // One session for the whole request, as open-in-view keeps it: the security stays managed between the lookup of
    // the successor and the transaction that records the change
    EntityManager session = emf.createEntityManager();
    TransactionSynchronizationManager.bindResource(emf, new EntityManagerHolder(session));
    try {
      Security old = securities.findById(idOld).orElseThrow();
      writeFromAnotherConnection();

      actionService.createSecurityAction(isinChange(old), idOld, Optional.empty(), _ -> {
      });
    } finally {
      TransactionSynchronizationManager.unbindResource(emf);
      session.close();
    }

    Security saved = securities.findById(idOld).orElseThrow();
    assertThat(saved.getActiveToDate()).isEqualTo(ACTION_DATE);
    assertThat(saved.getSLast()).as("the write of the price load is kept").isEqualTo(CONCURRENT_PRICE);
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM security_action WHERE isin_old = ?", Integer.class, ISIN_OLD))
        .isEqualTo(1);
  }

  @Test
  @DisplayName("The prices are stored although the security was changed while they were downloaded")
  void loadsPricesAfterConcurrentWrite() {
    var connector = new LoadedDuringRecording(this::writeFromAnotherConnection);
    securities.getFeedConnectors().add(connector);
    try {
      loadTask.doWork(new TaskDataChange(TaskTypeExtended.SECURITY_LOAD_HISTORICAL_INTRA_PRICE_DATA,
          TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now(), idOld, Security.class.getSimpleName()));
    } finally {
      securities.getFeedConnectors().remove(connector);
    }

    assertThat(jdbc.queryForList("SELECT close FROM historyquote WHERE id_securitycurrency = ? ORDER BY date",
        Double.class, idOld)).containsExactly(10.0, 11.0);
    Security saved = securities.findById(idOld).orElseThrow();
    assertThat(saved.getSLast()).as("the concurrent write is kept").isEqualTo(CONCURRENT_PRICE);
    assertThat(saved.getRetryHistoryLoad()).isZero();
    assertThat(connector.downloads).isEqualTo(2);
  }

  private void writeFromAnotherConnection() {
    CompletableFuture.runAsync(
        () -> jdbc.update("UPDATE securitycurrency SET s_last = ?, version = version + 1 WHERE id_securitycurrency = ?",
            CONCURRENT_PRICE, idOld))
        .orTimeout(20, TimeUnit.SECONDS).join();
  }

  private static SecurityAction isinChange(Security old) {
    SecurityAction action = new SecurityAction();
    action.setActionType(SecurityActionType.ISIN_CHANGE);
    action.setSecurityOld(old);
    action.setIsinOld(ISIN_OLD);
    action.setIsinNew(ISIN_NEW);
    action.setActionDate(ACTION_DATE);
    action.setFromFactor(15);
    action.setToFactor(1);
    return action;
  }

  private Security equity(String name, String isin, String idConnectorHistory) {
    Assetclass assetClass = em.createQuery("""
        SELECT a FROM Assetclass a WHERE a.categoryType = :type AND a.specialInvestmentInstrument = :instrument
        ORDER BY a.idAssetClass""", Assetclass.class).setParameter("type", AssetclassType.EQUITIES.getValue())
        .setParameter("instrument", SpecialInvestmentInstruments.DIRECT_INVESTMENT.getValue()).setMaxResults(1)
        .getSingleResult();
    Stockexchange exchange = em
        .createQuery("SELECT s FROM Stockexchange s ORDER BY s.idStockexchange", Stockexchange.class).setMaxResults(1)
        .getSingleResult();
    Security security = new Security(name, "CHF", assetClass, exchange, LocalDate.of(2020, 1, 1),
        LocalDate.of(2099, 12, 31), null, "LOADCONF", isin);
    security.setLeverageFactor(1);
    security.setCreatedBy(0);
    security.setIdConnectorHistory(idConnectorHistory);
    em.persist(security);
    return security;
  }

  private void removeData() {
    String ids = "(SELECT id_securitycurrency FROM security WHERE isin IN (?, ?))";
    jdbc.update("DELETE FROM security_action WHERE isin_old IN (?, ?)", ISIN_OLD, ISIN_NEW);
    jdbc.update("DELETE FROM task_data_change WHERE entity = 'Security' AND id_entity IN " + ids, ISIN_OLD, ISIN_NEW);
    jdbc.update("DELETE FROM historyquote WHERE id_securitycurrency IN " + ids, ISIN_OLD, ISIN_NEW);
    List<Integer> securityIds = jdbc.queryForList("SELECT id_securitycurrency FROM security WHERE isin IN (?, ?)",
        Integer.class, ISIN_OLD, ISIN_NEW);
    for (Integer id : securityIds) {
      jdbc.update("DELETE FROM security WHERE id_securitycurrency = ?", id);
      jdbc.update("DELETE FROM securitycurrency WHERE id_securitycurrency = ?", id);
    }
  }

  private static String isin(String base) {
    try {
      return base + new ISINCheckDigit().calculate(base);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  /** Delivers two prices; during the first download another transaction writes the security. */
  private static class LoadedDuringRecording extends BaseFeedConnector {
    private static final String SHORT_ID = "loadconflicttest";
    private static final String ID = "gt.datafeed." + SHORT_ID;
    private final Runnable duringFirstDownload;
    private int downloads;

    LoadedDuringRecording(Runnable duringFirstDownload) {
      super(Map.of(FeedSupport.FS_HISTORY, new FeedIdentifier[] { FeedIdentifier.SECURITY }), SHORT_ID,
          "Load conflict test", null, EnumSet.noneOf(UrlCheck.class));
      this.duringFirstDownload = duringFirstDownload;
    }

    @Override
    public List<Historyquote> getEodSecurityHistory(Security security, LocalDate from, LocalDate to) {
      if (++downloads == 1) {
        duringFirstDownload.run();
      }
      return List.of(quote(LocalDate.of(2024, 11, 4), 10), quote(LocalDate.of(2024, 11, 5), 11));
    }

    private static Historyquote quote(LocalDate date, double close) {
      Historyquote quote = new Historyquote();
      quote.setDate(date);
      quote.setClose(close);
      return quote;
    }
  }
}
