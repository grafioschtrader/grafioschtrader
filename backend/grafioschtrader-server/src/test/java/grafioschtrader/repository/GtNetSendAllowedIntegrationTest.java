package grafioschtrader.repository;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.UserAccessHelper;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.security.UserAuthentication;
import grafioschtrader.connector.instrument.BaseFeedConnector;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.rest.GTIntegrationTestContext;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import tools.jackson.databind.json.JsonMapper;

/** Withdrawing the GTNet permission of a connector must stop sharing at once and keep it from being switched on. */
@GTIntegrationTestContext
@Transactional
class GtNetSendAllowedIntegrationTest {

  private static final String SHORT_ID = "fuw";
  private static final String ID_CONNECTOR = BaseFeedConnector.ID_PREFIX + SHORT_ID;

  @Autowired
  private GenericConnectorDefJpaRepository connectors;
  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private CurrencypairJpaRepository currencypairs;
  @Autowired
  private JsonMapper mapper;
  @PersistenceContext
  private EntityManager em;

  @BeforeEach
  void loginAdmin() {
    User admin = em.createQuery("SELECT u FROM User u", User.class).getResultStream()
        .filter(UserAccessHelper::hasHigherPrivileges).findFirst().orElseThrow();
    SecurityContextHolder.getContext().setAuthentication(new UserAuthentication(admin));
  }

  @AfterEach
  void logout() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("Withdrawn permission switches sending off for securities and currency pairs, others keep it")
  void withdrawnPermissionStopsSharing() throws Exception {
    List<Security> shares = em
        .createQuery("SELECT s FROM Security s WHERE s.idTenantPrivate IS NULL ORDER BY s.idSecuritycurrency",
            Security.class)
        .setMaxResults(2).getResultList();
    Security share = shares.getFirst();
    Security other = shares.getLast();
    Currencypair pair = em.createQuery("SELECT c FROM Currencypair c", Currencypair.class).setMaxResults(1)
        .getSingleResult();
    share.setIdConnectorHistory(ID_CONNECTOR);
    share.setIdConnectorIntra(null);
    pair.setIdConnectorHistory(null);
    pair.setIdConnectorIntra(ID_CONNECTOR);
    other.setIdConnectorHistory(null);
    other.setIdConnectorIntra(null);
    for (Securitycurrency<?> instrument : List.of(share, other, pair)) {
      send(instrument);
    }
    em.flush();

    saveConnector(false);
    for (Securitycurrency<?> instrument : List.of(share, other, pair)) {
      em.refresh(instrument);
    }
    assertFalse(share.isGtNetHistoricalSend() || share.isGtNetLastpriceSend());
    assertFalse(pair.isGtNetHistoricalSend() || pair.isGtNetLastpriceSend());
    assertTrue(other.isGtNetHistoricalSend() && other.isGtNetLastpriceSend());

    send(share);
    send(pair);
    GenericConnectorDef def = connectors.findByShortId(SHORT_ID).orElseThrow();
    var refused = assertThrows(DataViolationException.class, () -> securities.batchUpdateGTNetExchange(List.of(share)));
    assertArrayEquals(new Object[] { share.getName(), def.getReadableName() },
        refused.getDataViolation().getFirst().getData());
    assertThrows(DataViolationException.class, () -> securities.checkAndClearSecuritycurrencyConnectors(share));
    assertThrows(DataViolationException.class, () -> currencypairs.batchUpdateGTNetExchange(List.of(pair)));

    saveConnector(true);
    assertTrue(securities.batchUpdateGTNetExchange(List.of(share)).getFirst().isGtNetHistoricalSend());
    assertTrue(currencypairs.batchUpdateGTNetExchange(List.of(pair)).getFirst().isGtNetLastpriceSend());
  }

  private static void send(Securitycurrency<?> instrument) {
    instrument.setGtNetHistoricalSend(true);
    instrument.setGtNetLastpriceSend(true);
  }

  /** Saves the definition the way the edit dialog does, as a separate copy of the stored one. */
  private void saveConnector(boolean gtNetSendAllowed) throws Exception {
    GenericConnectorDef stored = connectors.findByShortId(SHORT_ID).orElseThrow();
    GenericConnectorDef edited = mapper.readValue(mapper.writeValueAsString(stored), GenericConnectorDef.class);
    edited.setGtNetSendAllowed(gtNetSendAllowed);
    connectors.saveOnlyAttributes(edited, stored, connectors.getUpdatePropertyLevels(stored));
    em.flush();
  }
}
