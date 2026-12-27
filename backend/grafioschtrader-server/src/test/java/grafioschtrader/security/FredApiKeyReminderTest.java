package grafioschtrader.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.ObjectMapper;

import grafiosch.entities.ConnectorApiKey;
import grafiosch.entities.Globalparameters;
import grafiosch.entities.User;
import grafiosch.security.UserAuthentication;
import grafioschtrader.GlobalParamKeyDefault;
import grafioschtrader.connector.instrument.fred.FredFeedConnector;
import grafioschtrader.rest.GTIntegrationTestContext;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/** Who is reminded of the missing API key of FRED by the answer of the sign-in, against {@code grafioschtrader_t}. */
@GTIntegrationTestContext
@Transactional
class FredApiKeyReminderTest {

  @Autowired
  private TokenAuthenticationService tokenAuthenticationService;
  @Autowired
  private FredFeedConnector fredFeedConnector;
  @PersistenceContext
  private EntityManager em;
  @Value("${g.main.user.admin.mail}")
  private String mainAdminMail;

  @BeforeEach
  void removeKeyAndSwitchOn() {
    ConnectorApiKey key = em.find(ConnectorApiKey.class, "fred");
    if (key != null) {
      em.remove(key);
    }
    fredFeedConnector.resetConnectorApiKey();
    setReminder(1);
  }

  @Test
  @DisplayName("The main administrator is reminded while the key is missing")
  void mainAdministrator() throws Exception {
    assertThat(isReminded(user("=", mainAdminMail), true)).isTrue();
  }

  @Test
  @DisplayName("Nobody else is reminded, nor someone who first has to change the password")
  void others() throws Exception {
    assertThat(isReminded(user("<>", mainAdminMail), true)).isFalse();
    assertThat(isReminded(user("=", mainAdminMail), false)).isFalse();
  }

  @Test
  @DisplayName("The administrator can switch the reminder off")
  void switchedOff() throws Exception {
    setReminder(0);
    assertThat(isReminded(user("=", mainAdminMail), true)).isFalse();
  }

  @Test
  @DisplayName("An entered key ends the reminder")
  void keyExists() throws Exception {
    ConnectorApiKey key = new ConnectorApiKey();
    key.setIdProvider("fred");
    key.setApiKey("0123456789abcdef0123456789abcdef");
    em.persist(key);
    em.flush();
    try {
      assertThat(isReminded(user("=", mainAdminMail), true)).isFalse();
    } finally {
      fredFeedConnector.resetConnectorApiKey();
    }
  }

  private void setReminder(int value) {
    em.find(Globalparameters.class, GlobalParamKeyDefault.GLOB_KEY_FRED_API_KEY_REMINDER).setPropertyInt(value);
    em.flush();
  }

  private User user(String operator, String mail) {
    return em
        .createQuery("SELECT u FROM User u WHERE u.idTenant IS NOT NULL AND u.email " + operator + " ?1", User.class)
        .setParameter(1, mail).setMaxResults(1).getSingleResult();
  }

  private boolean isReminded(User user, boolean passwordRegexOk) throws Exception {
    MockHttpServletResponse response = new MockHttpServletResponse();
    tokenAuthenticationService.addJwtTokenToHeader(response, new UserAuthentication(user), passwordRegexOk);
    return new ObjectMapper().readTree(response.getContentAsString()).get("fredApiKeyReminder").booleanValue();
  }
}
