package grafioschtrader.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.UserAccessHelper;
import grafiosch.entities.User;
import grafiosch.security.UserAuthentication;
import grafioschtrader.defect.ConnectorCorrection;
import grafioschtrader.defect.ConnectorCorrection.NewConnector;
import grafioschtrader.defect.ConnectorCorrectionResult;
import grafioschtrader.entities.Security;
import grafioschtrader.repository.SecurityJpaRepository;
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
    return new ConnectorCorrection(id, new NewConnector(idConnector, urlExtension), null, null);
  }

  private static ConnectorCorrection intraday(Integer id, String idConnector, String urlExtension) {
    return new ConnectorCorrection(id, null, new NewConnector(idConnector, urlExtension), null);
  }
}
