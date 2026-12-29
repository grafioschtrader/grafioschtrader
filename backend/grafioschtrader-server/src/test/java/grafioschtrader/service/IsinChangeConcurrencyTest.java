package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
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
import grafioschtrader.dto.IsinChangeApplyRequestDto;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.TradingPlatformPlan;
import grafioschtrader.entities.Transaction;
import grafioschtrader.repository.SecuritysplitJpaRepositoryImpl;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManager;

/**
 * Recording and split import with committed data, because the lock on the old security shows only between transactions.
 * The test deletes its instruments before and after every run.
 */
@GTIntegrationTestContext
class IsinChangeConcurrencyTest {
  private static final LocalDate ACTION_DATE = LocalDate.of(2024, 11, 7);
  private static final String ISIN_OLD = isin("CH998765480");
  private static final String TENANT_NAME = "Concurrent ISIN change";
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
    deleteTenants();
    for (Integer id : jdbc.queryForList("SELECT id_securitycurrency FROM security WHERE isin IN (?, ?)", Integer.class,
        ISIN_OLD, ISIN_NEW)) {
      jdbc.update("DELETE FROM security_action WHERE id_security_old = ? OR id_security_new = ?", id, id);
      jdbc.update("DELETE FROM securitysplit WHERE id_securitycurrency = ?", id);
      jdbc.update("DELETE FROM historyquote WHERE id_securitycurrency = ?", id);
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

  @Test
  @DisplayName("Two tenants apply the same ISIN change at the same time: both are counted")
  void countsTwoSimultaneousApplications() throws Exception {
    assertThat(record(new CountDownLatch(0))).isEqualTo("recorded");
    Integer idAction = jdbc.queryForObject("SELECT id_security_action FROM security_action WHERE id_security_old = ?",
        Integer.class, old.getId());
    List<Integer> tenants = new TransactionTemplate(transactionManager).execute(_ -> {
      em.persist(new Historyquote(old.getId(), HistoryquoteCreateType.CONNECTOR_CREATED, ACTION_DATE, 10));
      return List.of(tenantHoldingOld(), tenantHoldingOld());
    });
    CountDownLatch start = new CountDownLatch(1);
    CyclicBarrier previewed = new CyclicBarrier(2);
    List<Future<String>> results;
    try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
      results = tenants.stream().map(id -> executor.submit(() -> apply(idAction, id, start, previewed))).toList();
      start.countDown();
    }
    assertThat(List.of(results.get(0).get(), results.get(1).get())).containsExactly("applied", "applied");
    assertThat(count("SELECT applied_count FROM security_action WHERE id_security_action = ?", idAction)).isEqualTo(2);
    assertThat(count("SELECT COUNT(*) FROM security_action_application WHERE id_security_action = ?", idAction))
        .isEqualTo(2);
  }

  private String apply(Integer idAction, Integer idTenant, CountDownLatch start, CyclicBarrier previewed)
      throws Exception {
    signIn(idTenant);
    try {
      start.await();
      String planVersion = service.previewIsinChange(idAction).planVersion();
      previewed.await();
      service.applyIsinChange(idAction, new IsinChangeApplyRequestDto(planVersion));
      return "applied";
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  private Integer tenantHoldingOld() {
    Tenant tenant = new Tenant(TENANT_NAME, "CHF", 0, TenantKindType.MAIN, false);
    em.persist(tenant);
    Portfolio portfolio = new Portfolio(tenant.getId(), "Concurrent", "CHF");
    em.persist(portfolio);
    Cashaccount cash = new Cashaccount("Concurrent CHF", 0.0, "CHF", portfolio);
    cash.setIdTenant(tenant.getId());
    cash.setBorrowingRate(0.0);
    em.persist(cash);
    Securityaccount account = new Securityaccount("Concurrent", portfolio);
    account.setIdTenant(tenant.getId());
    account.setTradingPlatformPlan(em.createQuery("SELECT p FROM TradingPlatformPlan p", TradingPlatformPlan.class)
        .setMaxResults(1).getSingleResult());
    em.persist(account);
    Transaction purchase = new Transaction(account.getId(), cash, old, -1000.0, 100.0, 10.0, TransactionType.ACCUMULATE,
        null, null, null, ACTION_DATE.minusYears(1).atStartOfDay(), null, null, null, null);
    purchase.setIdTenant(tenant.getId());
    em.persist(purchase);
    return tenant.getId();
  }

  private void deleteTenants() {
    for (Integer id : jdbc.queryForList("SELECT id_tenant FROM tenant WHERE tenant_name = ?", Integer.class,
        TENANT_NAME)) {
      jdbc.update("DELETE FROM task_data_change WHERE entity = 'Tenant' AND id_entity = ?", id);
      jdbc.update("""
          DELETE m FROM security_action_app_move m JOIN security_action_application a
          ON a.id_security_action_app = m.id_security_action_app WHERE a.id_tenant = ?""", id);
      jdbc.update("""
          UPDATE security_action_application SET id_transaction_sell = NULL, id_transaction_buy = NULL
          WHERE id_tenant = ?""", id);
      jdbc.update("DELETE FROM transaction WHERE id_tenant = ?", id);
      jdbc.update("DELETE FROM security_action_application WHERE id_tenant = ?", id);
      jdbc.update("""
          DELETE c, s FROM securitycashaccount b JOIN portfolio p ON p.id_portfolio = b.id_portfolio
          LEFT JOIN cashaccount c ON c.id_securitycash_account = b.id_securitycash_account
          LEFT JOIN securityaccount s ON s.id_securitycash_account = b.id_securitycash_account
          WHERE p.id_tenant = ?""", id);
      jdbc.update("""
          DELETE b FROM securitycashaccount b JOIN portfolio p ON p.id_portfolio = b.id_portfolio
          WHERE p.id_tenant = ?""", id);
      jdbc.update("DELETE FROM portfolio WHERE id_tenant = ?", id);
      jdbc.update("DELETE FROM tenant WHERE id_tenant = ?", id);
    }
  }

  private static void signIn(Integer idTenant) {
    User admin = new User(idTenant);
    admin.setIdUser(0);
    admin.setLocaleStr("en");
    var authentication = new UsernamePasswordAuthenticationToken("concurrent admin", "");
    authentication.setDetails(admin);
    SecurityContextHolder.getContext().setAuthentication(authentication);
  }

  private String record(CountDownLatch start) throws Exception {
    signIn(1);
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
