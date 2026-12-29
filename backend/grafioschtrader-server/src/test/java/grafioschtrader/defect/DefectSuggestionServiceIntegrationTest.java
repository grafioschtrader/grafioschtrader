package grafioschtrader.defect;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.Role;
import grafiosch.entities.User;
import grafioschtrader.gtnet.GTNetSecurityLookupService;
import grafioschtrader.gtnet.model.SecurityGtnetLookupDTO;
import grafioschtrader.gtnet.model.SecurityGtnetLookupRequest;
import grafioschtrader.gtnet.model.SecurityGtnetLookupResponse;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.TransactionType;

/**
 * The end this installation suggests for a security that a recorded security action has replaced, against
 * {@code grafioschtrader_t}. The chain A to B to C is made of three public securities nobody has booked on; every test
 * prepares its rows in the test transaction, which is rolled back afterwards.
 */
@GTIntegrationTestContext
@Transactional
class DefectSuggestionServiceIntegrationTest {

  private static final LocalDate TODAY = LocalDate.now(ZoneOffset.UTC);
  private static final LocalDate FIRST_ACTION = TODAY.minusDays(200);
  private static final LocalDate SECOND_ACTION = TODAY.minusDays(100);
  private static final LocalDate LAST_PRICE = TODAY.minusDays(90);

  @Autowired
  private DefectSuggestionService suggestionService;

  @Autowired
  private SecuritycurrencyDefectService defectService;

  @Autowired
  private GlobalparametersService globalparametersService;

  @Autowired
  private SecurityActionJpaRepository securityActionJpaRepository;

  @Autowired
  private SecurityEndService securityEndService;

  @Autowired
  private JdbcTemplate jdbc;

  private int a;
  private int b;
  private int c;

  @BeforeEach
  void prepare() {
    List<Integer> ids = jdbc.queryForList("""
        SELECT s.id_securitycurrency FROM security s
        JOIN securitycurrency sc ON sc.id_securitycurrency = s.id_securitycurrency
        WHERE sc.id_connector_history = 'gt.datafeed.yahoo' AND s.id_tenant_private IS NULL AND s.isin IS NOT NULL
          AND s.active_to_date >= UTC_DATE() AND s.active_from_date < ?
          AND NOT EXISTS (SELECT 1 FROM transaction t WHERE t.id_securitycurrency = s.id_securitycurrency)
          AND NOT EXISTS (SELECT 1 FROM bankrupt_security b WHERE b.id_securitycurrency = s.id_securitycurrency)
          AND NOT EXISTS (SELECT 1 FROM security_action x
            WHERE s.id_securitycurrency IN (x.id_security_old, x.id_security_new))
        ORDER BY s.id_securitycurrency LIMIT 3""", Integer.class, FIRST_ACTION);
    a = ids.get(0);
    b = ids.get(1);
    c = ids.get(2);
    for (int id : ids) {
      jdbc.update("DELETE FROM historyquote WHERE id_securitycurrency = ?", id);
      jdbc.update("INSERT INTO historyquote (id_securitycurrency, date, close, create_type) VALUES (?, ?, 10, ?)", id,
          LAST_PRICE, HistoryquoteCreateType.CONNECTOR_CREATED.getValue());
    }
  }

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("A replaced security nobody holds is offered its end: the last delivered price, not the action date")
  void endOfAReplacedSecurity() {
    recordAction(SecurityActionType.ISIN_CHANGE, a, b, SECOND_ACTION);
    User admin = login(Role.ROLE_ADMIN);

    assertThat(suggestionService.getSuggestions(admin, a)).singleElement().satisfies(suggestion -> {
      assertThat(suggestion.kind).isEqualTo(DefectSuggestionKind.ACTIVE_TO_DATE);
      assertThat(suggestion.local).isTrue();
      assertThat(suggestion.sourceDomains).isEmpty();
      assertThat(suggestion.activeToDate).isEqualTo(LAST_PRICE);
    });
    assertThat(suggestionService.getDefectGroup(admin, a).isSuggestionsAvailable()).isTrue();
    assertThat(groupInList(admin, a).isSuggestionsAvailable()).isTrue();
    assertThat(suggestionService.getDefectGroup(admin, b).isSuggestionsAvailable()).as("the successor").isFalse();

    User user = login(Role.ROLE_USER);
    assertThat(suggestionService.getSuggestions(user, a)).isEmpty();
    assertThat(suggestionService.getDefectGroup(user, a).isSuggestionsAvailable()).isFalse();
    assertThat(groupInList(user, a).isSuggestionsAvailable()).isFalse();
  }

  @Test
  @DisplayName("A merger replaces a security, a spin-off and an action of today do not")
  void onlyAReplacementCounts() {
    User admin = login(Role.ROLE_ADMIN);
    recordAction(SecurityActionType.SPIN_OFF, a, null, SECOND_ACTION);
    recordAction(SecurityActionType.ISIN_CHANGE, b, c, TODAY);
    recordAction(SecurityActionType.MERGER, c, null, SECOND_ACTION);
    assertThat(suggestionService.getSuggestions(admin, a)).isEmpty();
    assertThat(suggestionService.getSuggestions(admin, b)).isEmpty();
    assertThat(suggestionService.getSuggestions(admin, c)).hasSize(1);
  }

  @Test
  @DisplayName("A position of any tenant prevents the suggestion; a later booking moves the end to its day")
  void heldSecurity() {
    recordAction(SecurityActionType.ISIN_CHANGE, a, b, SECOND_ACTION);
    User admin = login(Role.ROLE_ADMIN);
    book(a, TransactionType.ACCUMULATE, FIRST_ACTION);
    assertThat(suggestionService.getSuggestions(admin, a)).isEmpty();
    assertThat(suggestionService.getDefectGroup(admin, a).isSuggestionsAvailable()).isFalse();

    book(a, TransactionType.REDUCE, TODAY.minusDays(20));
    assertThat(suggestionService.getSuggestions(admin, a)).singleElement()
        .satisfies(suggestion -> assertThat(suggestion.activeToDate).isEqualTo(TODAY.minusDays(20)));
  }

  @Test
  @DisplayName("In the chain A to B to C, B stays while a tenant holds A and has not applied the first action")
  void neededInAChain() {
    int first = recordAction(SecurityActionType.ISIN_CHANGE, a, b, FIRST_ACTION);
    recordAction(SecurityActionType.ISIN_CHANGE, b, c, SECOND_ACTION);
    int tenant = book(a, TransactionType.ACCUMULATE, FIRST_ACTION.minusDays(10));
    User admin = login(Role.ROLE_ADMIN);
    assertThat(suggestionService.getSuggestions(admin, b)).isEmpty();

    jdbc.update("INSERT INTO security_action_application (id_security_action, id_tenant) VALUES (?, ?)", first, tenant);
    book(a, TransactionType.REDUCE, FIRST_ACTION);
    book(b, TransactionType.ACCUMULATE, FIRST_ACTION);
    assertThat(suggestionService.getSuggestions(admin, b)).as("held after the application").isEmpty();
    book(b, TransactionType.REDUCE, SECOND_ACTION);
    assertThat(suggestionService.getSuggestions(admin, b)).singleElement()
        .satisfies(suggestion -> assertThat(suggestion.activeToDate).isEqualTo(LAST_PRICE));
  }

  @Test
  @DisplayName("A GTNet supplier is asked only without a local end, and its end is left out while the security is needed")
  void supplierOfAnotherEnd() {
    recordAction(SecurityActionType.ISIN_CHANGE, a, b, SECOND_ACTION);
    Supplier supplier = new Supplier(
        jdbc.queryForMap("SELECT isin, currency FROM security WHERE id_securitycurrency = ?", a), SECOND_ACTION);
    var service = new DefectSuggestionService(defectService, supplier, globalparametersService,
        securityActionJpaRepository, securityEndService);

    assertThat(service.getSuggestions(login(Role.ROLE_ADMIN), a)).singleElement()
        .satisfies(suggestion -> assertThat(suggestion.local).isTrue());
    assertThat(supplier.questions).isZero();

    User user = login(Role.ROLE_USER);
    assertThat(service.getDefectGroup(user, a).isSuggestionsAvailable()).isTrue();
    assertThat(service.getSuggestions(user, a)).singleElement().satisfies(suggestion -> {
      assertThat(suggestion.local).isFalse();
      assertThat(suggestion.sourceDomains).containsExactly("one.example");
      assertThat(suggestion.activeToDate).isEqualTo(SECOND_ACTION);
    });

    book(a, TransactionType.ACCUMULATE, FIRST_ACTION);
    assertThat(service.getSuggestions(user, a)).isEmpty();
    assertThat(service.getSuggestions(login(Role.ROLE_ADMIN), a)).isEmpty();
    assertThat(supplier.questions).isEqualTo(3);
  }

  /** One other instance that has ended the security. */
  private static final class Supplier extends GTNetSecurityLookupService {
    private final SecurityGtnetLookupDTO answer = new SecurityGtnetLookupDTO();
    private int questions;

    private Supplier(Map<String, Object> security, LocalDate activeToDate) {
      answer.setIsin((String) security.get("isin"));
      answer.setCurrency((String) security.get("currency"));
      answer.setActiveToDate(activeToDate);
      answer.setSourceDomain("one.example");
    }

    @Override
    public boolean hasSecurityMetadataSuppliers() {
      return true;
    }

    @Override
    public SecurityGtnetLookupResponse lookupSecurity(SecurityGtnetLookupRequest request, Set<Integer> askedBefore) {
      questions++;
      return new SecurityGtnetLookupResponse(List.of(answer), 1, 1);
    }
  }

  private InstrumentDefectGroup groupInList(User user, int id) {
    return suggestionService.getVisibleDefects(user).groups.stream().filter(g -> g.idSecuritycurrency == id).findFirst()
        .orElseThrow();
  }

  private int recordAction(SecurityActionType type, int idOld, Integer idNew, LocalDate date) {
    jdbc.update("""
        INSERT INTO security_action (action_type, id_security_old, id_security_new, isin_old, isin_new, action_date,
          created_by)
        SELECT ?, s.id_securitycurrency, n.id_securitycurrency, s.isin, n.isin, ?, (SELECT MIN(id_user) FROM user)
        FROM security s LEFT JOIN security n ON n.id_securitycurrency = ? WHERE s.id_securitycurrency = ?""",
        type.getValue(), date, idNew, idOld);
    return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Integer.class);
  }

  /** Books 10 units on a securities account that has transactions already; returns its tenant. */
  private int book(int idSecurity, TransactionType type, LocalDate date) {
    jdbc.update("""
        INSERT INTO transaction (id_cash_account, id_security_account, id_securitycurrency, id_tenant, units,
          transaction_time, tt_date, quotation, transaction_type, cashaccount_amount)
        SELECT id_cash_account, id_security_account, ?, id_tenant, 10, ?, ?, 10, ?, 0 FROM transaction
        WHERE id_security_account IS NOT NULL ORDER BY id_transaction LIMIT 1""", idSecurity, date.atTime(10, 0), date,
        type.getValue());
    return jdbc.queryForObject("SELECT id_tenant FROM transaction WHERE id_transaction = LAST_INSERT_ID()",
        Integer.class);
  }

  private static User login(String role) {
    User user = new User(1);
    user.setIdUser(1);
    user.setLocaleStr("de-CH");
    user.setRoles(List.of(new Role(role)));
    var authentication = new UsernamePasswordAuthenticationToken("defect", "", List.of());
    authentication.setDetails(user);
    SecurityContextHolder.getContext().setAuthentication(authentication);
    return user;
  }
}
