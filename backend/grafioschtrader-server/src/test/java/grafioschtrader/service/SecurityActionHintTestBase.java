package grafioschtrader.service;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

import org.apache.commons.validator.routines.checkdigit.CheckDigitException;
import org.apache.commons.validator.routines.checkdigit.ISINCheckDigit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.entities.User;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionHint;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.repository.SecurityActionHintJpaRepository;
import grafioschtrader.rest.SecurityActionResource;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.SecurityActionStepEvent;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.SpecialInvestmentInstruments;
import jakarta.persistence.EntityManager;

/**
 * Four instruments that replaced each other. They are committed, because a report of a load runs in a transaction of
 * its own, and removed after each test.
 */
abstract class SecurityActionHintTestBase {
  static final LocalDate STEP_1 = LocalDate.of(2023, 3, 10);
  static final LocalDate STEP_2 = LocalDate.of(2024, 11, 7);
  static final LocalDate STEP_3 = LocalDate.of(2026, 11, 19);

  private static final List<String> ISINS = List.of(isin("CH998765480"), isin("CH998765481"), isin("CH998765482"),
      isin("CH998765483"));

  @Autowired
  EntityManager em;
  @Autowired
  JdbcTemplate jdbc;
  @Autowired
  PlatformTransactionManager transactionManager;
  @Autowired
  SecurityActionResource resource;
  @Autowired
  SecurityActionHintService hintService;
  @Autowired
  SecurityActionHintJpaRepository hints;

  Security a;
  Security b;
  Security c;
  Security d;

  @BeforeEach
  void commitInstruments() {
    deleteTestData();
    authenticate("ROLE_ADMIN");
    a = commitInstrument(0);
    b = commitInstrument(1);
    c = commitInstrument(2);
    d = commitInstrument(3);
  }

  @AfterEach
  void deleteTestData() {
    SecurityContextHolder.clearContext();
    String in = "(" + String.join(",", ISINS.stream().map(isin -> "'" + isin + "'").toList()) + ")";
    jdbc.update("DELETE FROM security_action WHERE isin_old IN " + in);
    for (Integer id : jdbc.queryForList("SELECT id_securitycurrency FROM security WHERE isin IN " + in,
        Integer.class)) {
      jdbc.update("DELETE FROM securitysplit WHERE id_securitycurrency = ?", id);
      jdbc.update("DELETE FROM dividend WHERE id_securitycurrency = ?", id);
      jdbc.update("DELETE FROM task_data_change WHERE id_entity = ?", id);
      jdbc.update("DELETE FROM security WHERE id_securitycurrency = ?", id);
      jdbc.update("DELETE FROM securitycurrency WHERE id_securitycurrency = ?", id);
    }
  }

  static void authenticate(String role) {
    User user = new User(1);
    user.setIdUser(0);
    user.setLocaleStr("en");
    var authentication = new UsernamePasswordAuthenticationToken("security action hint", "",
        List.of(new SimpleGrantedAuthority(role)));
    authentication.setDetails(user);
    SecurityContextHolder.getContext().setAuthentication(authentication);
  }

  private Security commitInstrument(int index) {
    return inTransaction(() -> {
      Security security = new Security("Hint " + index, "CHF", firstEquityClass(), firstExchange(),
          STEP_1.minusYears(10), STEP_3.plusYears(50), null, "HINT", ISINS.get(index));
      security.setLeverageFactor(1);
      security.setCreatedBy(0);
      em.persist(security);
      return security;
    });
  }

  <T> T inTransaction(java.util.function.Supplier<T> work) {
    return new TransactionTemplate(transactionManager).execute(_ -> work.get());
  }

  SecurityActionHint hintOf(Security security) {
    return hints.findAll().stream().filter(hint -> hint.getIdSecuritycurrency().equals(security.getId())).findFirst()
        .orElse(null);
  }

  /** Records through the endpoint of the administrator, without a case. */
  SecurityAction record(Security old, Security successor, LocalDate date, Integer from, Integer to) {
    try {
      return resource.createSecurityAction(request(old, successor, date, from, to), null, null, null).getBody();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  static SecurityAction request(Security old, Security successor, LocalDate date, Integer from, Integer to) {
    SecurityAction request = new SecurityAction();
    request.setActionType(SecurityActionType.ISIN_CHANGE);
    request.setSecurityOld(old);
    request.setIsinOld(old.getIsin());
    request.setIsinNew(successor.getIsin());
    request.setActionDate(date);
    request.setFromFactor(from);
    request.setToFactor(to);
    return request;
  }

  static SecurityActionStep isinChange(Security old, Security successor, LocalDate date, Integer from, Integer to) {
    return new SecurityActionStep(SecurityActionStepEvent.ISIN_CHANGE, date, old.getIsin(), old.getCurrency(),
        successor.getIsin(), successor.getCurrency(), from, to, null, null, List.of(), List.of());
  }

  /** A changed copy of a step, given as the changes to its components. */
  static SecurityActionStep step(SecurityActionStepEvent event, LocalDate date, Security old, String isinNew,
      String currencyNew, Integer from, Integer to, Double cash, SecurityActionStep.Allotment... allotments) {
    return new SecurityActionStep(event, date, old.getIsin(), old.getCurrency(), isinNew, currencyNew, from, to, null,
        cash, Arrays.asList(allotments), List.of());
  }

  void change(Security security, Consumer<Security> change) {
    inTransaction(() -> {
      change.accept(em.find(Security.class, security.getId()));
      return null;
    });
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

  static String isin(String base) {
    try {
      return base + new ISINCheckDigit().calculate(base);
    } catch (CheckDigitException e) {
      throw new IllegalStateException(e);
    }
  }
}
