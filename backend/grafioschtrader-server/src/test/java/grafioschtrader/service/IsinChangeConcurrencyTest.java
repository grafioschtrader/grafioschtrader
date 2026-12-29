package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.apache.commons.validator.routines.checkdigit.ISINCheckDigit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.repository.SecuritysplitJpaRepositoryImpl;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.SpecialInvestmentInstruments;
import jakarta.persistence.EntityManager;

/**
 * Recording and split import with committed data, because the lock on the old security shows only between transactions.
 * The test deletes its instruments before and after every run.
 */
@GTIntegrationTestContext
class IsinChangeConcurrencyTest {
  private static final LocalDate ACTION_DATE = LocalDate.of(2024, 11, 7);
  private static final String ISIN_OLD = isin("CH998765480");
  private static final String ISIN_NEW = isin("CH998765481");

  @Autowired
  private EntityManager em;
  @Autowired
  private SecurityActionService service;
  @Autowired
  private PlatformTransactionManager transactionManager;
  @Autowired
  private JdbcTemplate jdbc;
  @Autowired
  private AutowireCapableBeanFactory beans;

  private Security old;

  @BeforeEach
  void commitOldSecurity() {
    deleteTestData();
    old = new TransactionTemplate(transactionManager).execute(_ -> {
      Security security = new Security("Concurrent ISIN change", "CHF", firstEquityClass(), firstExchange(),
          ACTION_DATE.minusYears(5), ACTION_DATE.plusYears(50), null, "CONC", ISIN_OLD);
      security.setLeverageFactor(1);
      security.setCreatedBy(0);
      em.persist(security);
      return security;
    });
  }

  @AfterEach
  void deleteTestData() {
    for (Integer id : jdbc.queryForList("SELECT id_securitycurrency FROM security WHERE isin IN (?, ?)", Integer.class,
        ISIN_OLD, ISIN_NEW)) {
      jdbc.update("DELETE FROM security_action WHERE id_security_old = ? OR id_security_new = ?", id, id);
      jdbc.update("DELETE FROM securitysplit WHERE id_securitycurrency = ?", id);
      jdbc.update("DELETE FROM task_data_change WHERE entity = 'Security' AND id_entity = ?", id);
      jdbc.update("DELETE FROM security WHERE id_securitycurrency = ?", id);
      jdbc.update("DELETE FROM securitycurrency WHERE id_securitycurrency = ?", id);
    }
  }

  @Test
  @DisplayName("Two simultaneous recordings give one ISIN change and one successor")
  void recordsOneOfTwoSimultaneousRequests() throws Exception {
    CountDownLatch start = new CountDownLatch(1);
    List<Future<String>> results;
    try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
      results = List.of(executor.submit(() -> record(start)), executor.submit(() -> record(start)));
      start.countDown();
    }

    assertThat(List.of(results.get(0).get(), results.get(1).get())).containsExactlyInAnyOrder("recorded",
        "gt.security.action.successor.duplicate");
    assertThat(count("SELECT COUNT(*) FROM security_action WHERE id_security_old = ?", old.getId())).isEqualTo(1);
    assertThat(count("SELECT COUNT(*) FROM security WHERE isin = ?", ISIN_NEW)).isEqualTo(1);
  }

  @Test
  @DisplayName("The import replaces the splits in its own transaction, the event split of an unapplied change included")
  void importsSplitsInItsOwnTransaction() throws Exception {
    CountDownLatch start = new CountDownLatch(0);
    assertThat(record(start)).isEqualTo("recorded");
    var importer = new SecuritysplitJpaRepositoryImpl();
    beans.autowireBean(importer);

    ReflectionTestUtils.invokeMethod(importer, "updateSplitData", old,
        List.of(new Securitysplit(old.getId(), ACTION_DATE, 5, 1, CreateType.CONNECTOR_CREATED),
            new Securitysplit(old.getId(), ACTION_DATE.minusYears(2), 1, 2, CreateType.CONNECTOR_CREATED)),
        null, false);

    assertThat(jdbc.queryForList("SELECT split_date FROM securitysplit WHERE id_securitycurrency = ?", LocalDate.class,
        old.getId())).containsExactlyInAnyOrder(ACTION_DATE, ACTION_DATE.minusYears(2));
  }

  private String record(CountDownLatch start) throws Exception {
    User admin = new User(1);
    admin.setIdUser(0);
    admin.setLocaleStr("en");
    var authentication = new UsernamePasswordAuthenticationToken("concurrent admin", "");
    authentication.setDetails(admin);
    SecurityContextHolder.getContext().setAuthentication(authentication);
    SecurityAction request = new SecurityAction();
    request.setActionType(SecurityActionType.ISIN_CHANGE);
    request.setIsinOld(ISIN_OLD);
    request.setIsinNew(ISIN_NEW);
    request.setActionDate(ACTION_DATE);
    request.setFromFactor(5);
    request.setToFactor(1);
    try {
      start.await();
      service.createSecurityAction(request, old.getId(), Optional.empty(), _ -> {
      });
      return "recorded";
    } catch (DataViolationException e) {
      return e.getDataViolation().getFirst().getMessageKey();
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  private int count(String sql, Object argument) {
    return jdbc.queryForObject(sql, Integer.class, argument);
  }

  private Assetclass firstEquityClass() {
    return em.createQuery("""
        SELECT a FROM Assetclass a WHERE a.categoryType = :type AND a.specialInvestmentInstrument = :instrument
        ORDER BY a.idAssetClass
        """, Assetclass.class).setParameter("type", AssetclassType.EQUITIES.getValue())
        .setParameter("instrument", SpecialInvestmentInstruments.DIRECT_INVESTMENT.getValue()).setMaxResults(1)
        .getSingleResult();
  }

  private Stockexchange firstExchange() {
    return em.createQuery("SELECT s FROM Stockexchange s ORDER BY s.idStockexchange", Stockexchange.class)
        .setMaxResults(1).getSingleResult();
  }

  private static String isin(String base) {
    try {
      return base + new ISINCheckDigit().calculate(base);
    } catch (org.apache.commons.validator.routines.checkdigit.CheckDigitException e) {
      throw new IllegalStateException(e);
    }
  }
}
