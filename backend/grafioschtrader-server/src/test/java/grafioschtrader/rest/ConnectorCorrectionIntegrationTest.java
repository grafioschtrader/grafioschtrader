package grafioschtrader.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import org.hibernate.FlushMode;
import org.hibernate.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.UserAccessHelper;
import grafiosch.entities.Role;
import grafiosch.entities.User;
import grafiosch.security.UserAuthentication;
import grafioschtrader.defect.ConnectorCorrection;
import grafioschtrader.defect.ConnectorCorrection.NewConnector;
import grafioschtrader.defect.ConnectorCorrectionResult;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Security;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * Replacing the connectors of several securities with one request, against {@code grafioschtrader_t}. The addresses are
 * chosen so that no provider is asked: Yahoo tests none on saving, and the invalid ones are refused before a request is
 * sent.
 */
@GTIntegrationTestContext
@Transactional
class ConnectorCorrectionIntegrationTest {

  private static final String YAHOO = "gt.datafeed.yahoo";
  private static final String FINANZEN_NET = "gt.datafeed.finanzennet";
  private static final String INVALID = "no valid address";

  @Autowired
  private SecurityResource resource;
  @Autowired
  private CurrencypairResource currencypairResource;
  @Autowired
  private CurrencypairJpaRepository currencypairs;
  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private JdbcTemplate jdbc;
  @PersistenceContext
  private EntityManager em;

  private List<Integer> ids;

  @BeforeEach
  void prepare() {
    User admin = em.createQuery("SELECT u FROM User u", User.class).getResultStream()
        .filter(UserAccessHelper::hasHigherPrivileges).findFirst().orElseThrow();
    SecurityContextHolder.getContext().setAuthentication(new UserAuthentication(admin));
    ids = jdbc.queryForList("""
        SELECT s.id_securitycurrency FROM security s JOIN assetclass a ON a.id_asset_class = s.id_asset_class
        WHERE s.id_tenant_private IS NULL AND s.isin IS NOT NULL AND a.category_type = 0
          AND a.spec_invest_instrument = 0 AND s.active_to_date > CURDATE()
        ORDER BY s.id_securitycurrency LIMIT 3""", Integer.class);
    assertThat(ids).hasSize(3);
    for (Integer id : ids) {
      jdbc.update("""
          UPDATE securitycurrency SET id_connector_history = NULL, url_history_extend = NULL,
            id_connector_intra = ?, url_intra_extend = ? WHERE id_securitycurrency = ?""", FINANZEN_NET, INVALID, id);
      jdbc.update("""
          UPDATE security SET id_connector_dividend = NULL, url_dividend_extend = NULL, id_connector_split = NULL,
            url_split_extend = NULL WHERE id_securitycurrency = ?""", id);
    }
    em.clear();
  }

  @AfterEach
  void logout() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("A security that cannot be saved is reported with its reason and does not stop the others")
  void savesTheOthers() throws Exception {
    List<ConnectorCorrectionResult> results = resource.correctConnectors(List.of(history(ids.get(0), YAHOO, "AAA.DE"),
        intraday(ids.get(1), FINANZEN_NET, "also bad"), history(ids.get(2), YAHOO, "CCC.DE"))).getBody();

    assertThat(results).extracting(ConnectorCorrectionResult::idSecuritycurrency).containsExactlyElementsOf(ids);
    assertThat(results.get(0).error()).isNull();
    assertThat(results.get(1).error()).isNotBlank();
    assertThat(results.get(2).error()).isNull();

    Security last = securities.findById(ids.get(2)).orElseThrow();
    assertThat(last.getIdConnectorHistory()).isEqualTo(YAHOO);
    assertThat(last.getUrlHistoryExtend()).isEqualTo("CCC.DE");
    assertThat(last.getUrlIntraExtend()).isEqualTo(INVALID);
    assertThat(securities.findById(ids.get(1)).orElseThrow().getUrlIntraExtend()).isEqualTo(INVALID);
  }

  /**
   * Only the intraday connector is changed: another history connector would delete and reload the prices of the pair in
   * a transaction of its own, which the rollback of this test does not undo.
   */
  @Test
  @DisplayName("A connector of a currency pair is replaced by its own request, one that is no pair is reported")
  void savesCurrencypairs() throws Exception {
    Integer id = jdbc.queryForObject("""
        SELECT id_securitycurrency FROM currencypair WHERE from_currency = 'JPY' AND to_currency = 'CHF'""",
        Integer.class);
    jdbc.update("""
        UPDATE securitycurrency SET id_connector_intra = NULL, url_intra_extend = NULL
        WHERE id_securitycurrency = ?""", id);
    em.clear();
    // Every save commits in operation; within the transaction of the test it must be written before the next one
    em.unwrap(Session.class).setHibernateFlushMode(FlushMode.ALWAYS);
    String historyConnector = currencypairs.findById(id).orElseThrow().getIdConnectorHistory();

    List<ConnectorCorrectionResult> results = currencypairResource
        .correctConnectors(List.of(intraday(ids.getFirst(), YAHOO, "AAA.DE"), intraday(id, YAHOO, null))).getBody();

    assertThat(results).extracting(ConnectorCorrectionResult::idSecuritycurrency).containsExactly(ids.getFirst(), id);
    assertThat(results.getFirst().error()).isNotBlank();
    assertThat(results.getLast().error()).isNull();
    Currencypair saved = currencypairs.findById(id).orElseThrow();
    assertThat(saved.getIdConnectorIntra()).isEqualTo(YAHOO);
    assertThat(saved.getIdConnectorHistory()).isEqualTo(historyConnector);
    assertThat(securities.findById(ids.getFirst()).orElseThrow().getIdConnectorIntra()).isEqualTo(FINANZEN_NET);
  }

  @Test
  @DisplayName("Saving the present connector starts its attempts anew")
  void savesThePresentConnector() throws Exception {
    Integer id = ids.getFirst();
    jdbc.update("""
        UPDATE securitycurrency SET id_connector_intra = ?, url_intra_extend = 'AAA.DE', retry_intra_load = 1000
        WHERE id_securitycurrency = ?""", YAHOO, id);
    em.clear();
    // Every save commits in operation; within the transaction of the test it must be written before the next one
    em.unwrap(Session.class).setHibernateFlushMode(FlushMode.ALWAYS);

    assertThat(resource.correctConnectors(List.of(intraday(id, YAHOO, "AAA.DE"))).getBody()).singleElement()
        .satisfies(result -> assertThat(result.error()).isNull());

    Security saved = securities.findById(id).orElseThrow();
    assertThat(saved.getIdConnectorIntra()).isEqualTo(YAHOO);
    assertThat(saved.getRetryIntraLoad()).isEqualTo((short) 0);
  }

  @Test
  @DisplayName("An unchanged address is tested again once the connector builds another address from the security")
  void testsUnchangedAddressOfAnotherListing() throws Exception {
    Security changed = stored(ids.getFirst());
    changed.setName(changed.getName() + "x");
    assertThat(save(changed).getName()).isEqualTo(changed.getName());

    Security otherIsin = stored(ids.getFirst());
    otherIsin.setIsin("US0378331005".equals(otherIsin.getIsin()) ? "US5949181045" : "US0378331005");
    assertThatThrownBy(() -> save(otherIsin)).hasMessageContaining(INVALID);
  }

  @Test
  @DisplayName("An end is saved in spite of a defective address, but not while it is held or before its last price")
  void endsASecurity() throws Exception {
    LocalDate lastPrice = LocalDate.now(ZoneOffset.UTC).minusYears(1);
    for (Integer id : ids) {
      jdbc.update("DELETE FROM transaction WHERE id_securitycurrency = ?", id);
      jdbc.update("DELETE FROM historyquote WHERE id_securitycurrency = ?", id);
      jdbc.update("INSERT INTO historyquote (id_securitycurrency, date, close, create_type) VALUES (?, ?, 10, ?)", id,
          lastPrice, HistoryquoteCreateType.CONNECTOR_CREATED.getValue());
      jdbc.update("UPDATE security SET active_from_date = ? WHERE id_securitycurrency = ?", lastPrice.minusYears(5),
          id);
    }
    jdbc.update("""
        INSERT INTO transaction (id_cash_account, id_security_account, id_securitycurrency, id_tenant, units,
          transaction_time, tt_date, quotation, transaction_type, cashaccount_amount)
        SELECT id_cash_account, id_security_account, ?, id_tenant, 10, ?, ?, 10, ?, 0 FROM transaction
        WHERE id_security_account IS NOT NULL ORDER BY id_transaction LIMIT 1""", ids.get(1),
        lastPrice.minusDays(9).atTime(10, 0), lastPrice.minusDays(9), TransactionType.ACCUMULATE.getValue());
    em.clear();
    // Every save commits in operation; within the transaction of the test it must be written before the next one
    em.unwrap(Session.class).setHibernateFlushMode(FlushMode.ALWAYS);

    List<ConnectorCorrectionResult> results = resource.correctConnectors(
        List.of(end(ids.get(0), lastPrice), end(ids.get(1), lastPrice), end(ids.get(2), lastPrice.minusDays(1))))
        .getBody();

    assertThat(results).extracting(result -> result.error() == null).containsExactly(true, false, false);
    assertThat(stored(ids.get(0)).getActiveToDate()).isEqualTo(lastPrice);
    assertThat(stored(ids.get(1)).getActiveToDate()).isAfter(lastPrice);
    assertThat(stored(ids.get(2)).getActiveToDate()).isAfter(lastPrice);
  }

  @Test
  @DisplayName("Only an administrator ends a security")
  void endNeedsAnAdministrator() {
    User user = new User(1);
    user.setIdUser(1);
    user.setRoles(List.of(new Role(Role.ROLE_USER)));
    SecurityContextHolder.getContext().setAuthentication(new UserAuthentication(user));
    assertThatThrownBy(() -> resource.correctConnectors(List.of(end(ids.getFirst(), LocalDate.of(2020, 1, 1)))))
        .isInstanceOf(SecurityException.class);
  }

  private static ConnectorCorrection end(Integer id, LocalDate activeToDate) {
    return new ConnectorCorrection(id, null, null, null, activeToDate, null, null, null);
  }

  private Security save(Security changed) throws Exception {
    Security existing = stored(changed.getIdSecuritycurrency());
    return securities.saveOnlyAttributes(changed, existing, Set.copyOf(securities.getUpdatePropertyLevels(existing)));
  }

  private Security stored(Integer id) {
    Security security = securities.findById(id).orElseThrow();
    em.detach(security);
    return security;
  }

  private static ConnectorCorrection history(Integer id, String idConnector, String urlExtension) {
    return new ConnectorCorrection(id, new NewConnector(idConnector, urlExtension), null, null, null, null, null, null);
  }

  private static ConnectorCorrection intraday(Integer id, String idConnector, String urlExtension) {
    return new ConnectorCorrection(id, null, new NewConnector(idConnector, urlExtension), null, null, null, null, null);
  }
}
