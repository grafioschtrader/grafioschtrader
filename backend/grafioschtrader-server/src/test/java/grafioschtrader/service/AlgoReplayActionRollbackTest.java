package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import org.apache.commons.validator.routines.checkdigit.ISINCheckDigit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.entities.User;
import grafioschtrader.algo.SimulationTenantCreateDTO;
import grafioschtrader.entities.AlgoAssetclass;
import grafioschtrader.entities.AlgoSimulationResult;
import grafioschtrader.entities.AlgoTop;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.TradingDaysPlus;
import grafioschtrader.entities.TradingPlatformPlan;
import grafioschtrader.entities.Transaction;
import grafioschtrader.entities.Watchlist;
import grafioschtrader.repository.AlgoSimulationResultJpaRepository;
import grafioschtrader.repository.SimulationCleanupRepository;
import grafioschtrader.repository.SimulationSourceRepository;
import grafioschtrader.repository.SimulationTenantService;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.AlgoEventType;
import grafioschtrader.types.AlgoSimulationRunStatus;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.SimulationInitializationMode;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * A security action is booked for all securities accounts or for none. The class has no enclosing test transaction,
 * because only a committed database shows what the rollback left behind. It sweeps its rows before and after each test.
 */
@GTIntegrationTestContext
class AlgoReplayActionRollbackTest {

  private static final String PREFIX = "Replay rollback";
  private static final LocalDate OPENING = LocalDate.of(2020, 6, 15);
  private static final LocalDate END = LocalDate.of(2020, 6, 26);

  @PersistenceContext
  private EntityManager em;
  @Autowired
  private TransactionTemplate tx;
  @Autowired
  private SimulationTenantService simulations;
  @Autowired
  private SimulationCleanupRepository cleanup;
  @Autowired
  private TenantJpaRepository tenants;
  @Autowired
  private AlgoHistoricalReplayService replay;
  @Autowired
  private AlgoSimulationResultJpaRepository results;
  @Autowired
  private SimulationSourceRepository source;
  private User user;
  private Integer idEnvironment;

  @BeforeEach
  void removeLeftovers() {
    sweep();
  }

  private void fixture(SecurityActionType type) {
    tx.executeWithoutResult(_ -> {
      Tenant home = new Tenant(PREFIX + " home", "CHF", 0, TenantKindType.MAIN, false);
      em.persist(home);
      user = new User(home.getId());
      user.setIdUser(0);
      login();
      Security old = security("old", "CH998765480", 100);
      action(type, old, security("new", "CH998765481", 1000));
      account(home, "first", old);
      account(home, "second", old);
      for (LocalDate date = OPENING; !date.isAfter(END); date = date.plusDays(1)) {
        if (date.getDayOfWeek() != DayOfWeek.SATURDAY && date.getDayOfWeek() != DayOfWeek.SUNDAY
            && em.find(TradingDaysPlus.class, date) == null) {
          em.persist(new TradingDaysPlus(date));
        }
      }
      SimulationTenantCreateDTO request = new SimulationTenantCreateDTO();
      request.setIdAlgoTop(strategy(home));
      request.setTenantName(PREFIX + " env");
      request.setInitializationMode(SimulationInitializationMode.COPY_PORTFOLIO);
      request.setSimulationStartDate(OPENING);
      em.flush();
      try {
        idEnvironment = simulations.createSimulationTenant(request).getId();
      } catch (Exception failure) {
        throw new IllegalStateException(failure);
      }
    });
  }

  @ParameterizedTest
  @EnumSource(value = SecurityActionType.class, names = { "ISIN_CHANGE", "MERGER" })
  @DisplayName("An error at the second of two securities accounts leaves nothing of the first one")
  void errorAtTheSecondAccountRollsTheFirstBack(SecurityActionType type) {
    fixture(type);
    var complete = run(false);
    assertThat(complete.getStatus()).as(complete.getFailureMessage()).isEqualTo(AlgoSimulationRunStatus.COMPLETED);
    assertThat(actionLegs()).as("sale and purchase per account").isEqualTo(4);
    assertThat(actionRows(complete)).isEqualTo(2);

    var failed = run(true);
    assertThat(failed.getStatus()).isEqualTo(AlgoSimulationRunStatus.RUN_FAILED);
    assertThat(failed.getFailureMessage()).isEqualTo("DataViolationException");
    assertThat(actionLegs()).isZero();
    assertThat(actionRows(failed)).isZero();
    assertThat(tx.<Long>execute(_ -> em
        .createQuery("SELECT COUNT(a) FROM SecurityActionApplication a WHERE a.idTenant = ?1", Long.class)
        .setParameter(1, idEnvironment).getSingleResult())).isZero();
  }

  /**
   * @param failing takes the cash accounts from the last securities account after the run was prepared, so that only
   *                the booking of that account fails
   */
  private AlgoSimulationResult run(boolean failing) {
    login();
    var prepared = tx.execute(_ -> replay.prepare(idEnvironment, END, user));
    if (failing) {
      tx.executeWithoutResult(_ -> {
        Portfolio empty = new Portfolio(idEnvironment, PREFIX + " empty", "CHF");
        em.persist(empty);
        em.createQuery("SELECT a FROM Securityaccount a WHERE a.idTenant = ?1 ORDER BY a.idSecuritycashAccount",
            Securityaccount.class).setParameter(1, idEnvironment).getResultList().getLast().setPortfolio(empty);
      });
    }
    replay.execute(idEnvironment, prepared.getId(), user);
    return results.findById(prepared.getId()).orElseThrow();
  }

  private long actionLegs() {
    return source.transactions(idEnvironment, END.plusDays(1)).stream().filter(t -> t.getIdSecurityActionApp() != null)
        .count();
  }

  private long actionRows(AlgoSimulationResult result) {
    return tx.<Long>execute(_ -> em
        .createQuery("SELECT COUNT(e) FROM AlgoEventLog e WHERE e.idSimulationResult = ?1 AND e.eventType = ?2",
            Long.class)
        .setParameter(1, result.getIdSimulationResult()).setParameter(2, AlgoEventType.SECURITY_ACTION)
        .getSingleResult());
  }

  private Integer strategy(Tenant home) {
    Watchlist watchlist = new Watchlist(home.getId(), PREFIX);
    watchlist.setSecuritycurrencyList(new ArrayList<>());
    em.persist(watchlist);
    AlgoTop top = new AlgoTop();
    top.setIdTenant(home.getId());
    top.setName(PREFIX);
    top.setPercentage(100f);
    top.setIdWatchlist(watchlist.getId());
    em.persist(top);
    AlgoAssetclass bucket = new AlgoAssetclass();
    bucket.setIdTenant(home.getId());
    bucket.setIdAlgoAssetclassParent(top.getId());
    bucket.setPercentage(100f);
    bucket.setName(PREFIX);
    em.persist(bucket);
    return top.getId();
  }

  /** A portfolio of its own with one securities account that holds 100 units on the opening date. */
  private void account(Tenant home, String name, Security security) {
    Portfolio portfolio = new Portfolio(home.getId(), PREFIX + " " + name, "CHF");
    em.persist(portfolio);
    Cashaccount cash = new Cashaccount(PREFIX + " " + name, 0.0, "CHF", portfolio);
    cash.setIdTenant(home.getId());
    em.persist(cash);
    Securityaccount custody = new Securityaccount(PREFIX + " C " + name, portfolio);
    custody.setIdTenant(home.getId());
    custody.setTradingPlatformPlan(em.createQuery("SELECT p FROM TradingPlatformPlan p", TradingPlatformPlan.class)
        .setMaxResults(1).getSingleResult());
    em.persist(custody);
    Transaction deposit = new Transaction(cash, 20_000.0, TransactionType.DEPOSIT, OPENING.atTime(9, 0));
    deposit.setIdTenant(home.getId());
    em.persist(deposit);
    Transaction purchase = new Transaction(custody.getId(), cash, security, -10_000.0, 100.0, 100.0,
        TransactionType.ACCUMULATE, 0.0, 0.0, null, OPENING.atTime(16, 0), null, null, null, false);
    purchase.setIdTenant(home.getId());
    em.persist(purchase);
  }

  private Security security(String name, String isinBase, double price) {
    Assetclass assetclass = em
        .createQuery("SELECT a FROM Assetclass a WHERE a.categoryType = ?1 AND a.specialInvestmentInstrument = ?2"
            + " ORDER BY a.idAssetClass", Assetclass.class)
        .setParameter(1, AssetclassType.EQUITIES.getValue())
        .setParameter(2, SpecialInvestmentInstruments.DIRECT_INVESTMENT.getValue()).setMaxResults(1).getSingleResult();
    Stockexchange exchange = em.createQuery("SELECT s FROM Stockexchange s ORDER BY s.idStockexchange",
        Stockexchange.class).setMaxResults(1).getSingleResult();
    Security security;
    try {
      security = new Security(PREFIX + " " + name, "CHF", assetclass, exchange, OPENING.minusYears(1),
          OPENING.plusYears(50), null, "ROLL", isinBase + new ISINCheckDigit().calculate(isinBase));
    } catch (Exception failure) {
      throw new IllegalStateException(failure);
    }
    security.setLeverageFactor(1);
    security.setCreatedBy(0);
    em.persist(security);
    for (LocalDate date = OPENING; !date.isAfter(END); date = date.plusDays(1)) {
      em.persist(new Historyquote(security.getId(), HistoryquoteCreateType.CONNECTOR_CREATED, date, price));
    }
    return security;
  }

  private void action(SecurityActionType type, Security old, Security successor) {
    SecurityAction action = new SecurityAction();
    action.setActionType(type);
    action.setSecurityOld(old);
    action.setIsinOld(old.getIsin());
    action.setSecurityNew(successor);
    action.setIsinNew(successor.getIsin());
    action.setFromFactor(10);
    action.setToFactor(1);
    action.setActionDate(OPENING.plusDays(3));
    action.setCreatedBy(0);
    action.setCreationTime(LocalDateTime.now());
    em.persist(action);
  }

  private void login() {
    var auth = new UsernamePasswordAuthenticationToken(PREFIX, "", List.of());
    auth.setDetails(user);
    SecurityContextHolder.getContext().setAuthentication(auth);
  }

  @AfterEach
  void cleanUp() {
    try {
      sweep();
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  /** Also runs before the fixture, so that an interrupted test can be repeated on the same database. */
  private void sweep() {
    List<Integer> ids = tx.execute(
        _ -> em.createQuery("SELECT t.idTenant FROM Tenant t WHERE t.tenantName LIKE ?1 ORDER BY t.idTenant DESC",
            Integer.class).setParameter(1, PREFIX + "%").getResultList());
    for (Integer id : ids) {
      tx.executeWithoutResult(_ -> {
        cleanup.deleteTenantData(id);
        em.clear();
        tenants.findById(id).ifPresent(tenants::delete);
      });
    }
    tx.executeWithoutResult(_ -> {
      em.createQuery("SELECT a FROM SecurityAction a WHERE a.securityOld.name LIKE ?1", SecurityAction.class)
          .setParameter(1, PREFIX + "%").getResultList().forEach(em::remove);
      em.flush();
      em.createQuery("SELECT s FROM Security s WHERE s.name LIKE ?1", Security.class).setParameter(1, PREFIX + "%")
          .getResultList().forEach(security -> {
            em.createQuery("DELETE FROM Historyquote h WHERE h.idSecuritycurrency = ?1")
                .setParameter(1, security.getId()).executeUpdate();
            em.remove(security);
          });
    });
  }
}
