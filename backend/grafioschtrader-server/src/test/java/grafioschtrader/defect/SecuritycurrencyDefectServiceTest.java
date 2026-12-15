package grafioschtrader.defect;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.apache.commons.lang3.SerializationUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.Globalparameters;
import grafiosch.entities.Role;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.repository.GlobalparametersJpaRepository;
import grafioschtrader.GlobalParamKeyDefault;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Security;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritycurrencyDefectJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.DefectCause;

/**
 * Detection, visibility and resolution of instrument defects against {@code grafioschtrader_t}. Every test prepares its
 * rows itself inside the test transaction, which is rolled back afterwards, so the test database keeps its state.
 */
@GTIntegrationTestContext
@Transactional
class SecuritycurrencyDefectServiceTest {

  private static final String HISTORY = DefectField.ID_CONNECTOR_HISTORY.getColumn();
  private static final String INTRA = DefectField.ID_CONNECTOR_INTRA.getColumn();
  private static final String ONVISTA = "gt.datafeed.onvista";
  private static final String YAHOO = "gt.datafeed.yahoo";

  @Autowired
  private SecuritycurrencyDefectService defectService;

  @Autowired
  private SecuritycurrencyDefectJpaRepository defectRepository;

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  private CurrencypairJpaRepository currencypairJpaRepository;

  @Autowired
  private GlobalparametersJpaRepository globalparametersJpaRepository;

  @Autowired
  private GlobalparametersService globalparametersService;

  @Autowired
  private JdbcTemplate jdbc;

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("An exhausted history retry counter is a defect, an intraday counter with the limit -1 is none")
  void retryExhausted() {
    int id = activePublicYahooSecurity();
    short maxHistory = globalparametersService.getMaxHistoryRetry();
    jdbc.update(
        "UPDATE securitycurrency SET retry_history_load = ?, retry_intra_load = 50 WHERE id_securitycurrency = ?",
        maxHistory, id);
    Globalparameters intraRetry = globalparametersJpaRepository.findById(GlobalParamKeyDefault.GLOB_KEY_INTRA_RETRY)
        .orElseThrow();
    intraRetry.setPropertyInt(-1);
    globalparametersJpaRepository.saveAndFlush(intraRetry);

    Map<String, InstrumentDefect> defects = defectsByField(defectService.getDefectGroup(admin(1), id));

    assertThat(defects.get(HISTORY)).isNotNull();
    assertThat(defects.get(HISTORY).cause).isEqualTo(DefectCause.RETRY_EXHAUSTED);
    assertThat(defects.get(HISTORY).retryCount).isEqualTo(maxHistory);
    assertThat(defects.get(HISTORY).oldValue).isEqualTo(YAHOO);
    assertThat(defects.get(HISTORY).dismissible).isFalse();
    assertThat(defects).doesNotContainKey(INTRA);
  }

  @Test
  @DisplayName("An instrument without price data never appears, even with an exhausted retry counter")
  void bankruptSecurityHidden() {
    int id = activePublicYahooSecurity();
    jdbc.update("UPDATE securitycurrency SET retry_history_load = ? WHERE id_securitycurrency = ?",
        globalparametersService.getMaxHistoryRetry(), id);
    defectRepository.recordDefect(id, INTRA, ONVISTA, null);
    jdbc.update("""
        INSERT INTO bankrupt_security (id_securitycurrency, created_by, last_modified_by, version)
        VALUES (?, 0, 0, 0)""", id);

    assertThat(defectService.getDefectGroup(admin(1), id).defects).isEmpty();
    assertThat(defectService.getVisibleDefects(admin(1)).groups).noneMatch(g -> g.idSecuritycurrency.equals(id));
  }

  @Test
  @DisplayName("A stored defect takes precedence over a computed defect of the same field")
  void storedBeforeComputed() {
    int id = activePublicYahooSecurity();
    jdbc.update("UPDATE securitycurrency SET retry_history_load = ? WHERE id_securitycurrency = ?",
        globalparametersService.getMaxHistoryRetry(), id);
    defectRepository.recordDefect(id, HISTORY, ONVISTA, "STOCK/1/eod_history");

    InstrumentDefect defect = defectsByField(defectService.getDefectGroup(admin(1), id)).get(HISTORY);

    assertThat(defect.cause).isEqualTo(DefectCause.CONNECTOR_REMOVED);
    assertThat(defect.oldValue).isEqualTo(ONVISTA);
    assertThat(defect.oldUrlExtend).isEqualTo("STOCK/1/eod_history");
    assertThat(defect.detectedTime).isNotNull();
    assertThat(defect.retryCount).isNull();
    assertThat(defect.dismissible).isTrue();
  }

  @Test
  @DisplayName("The private security of another tenant is invisible and refused, also for an administrator")
  void privateSecurityOfOtherTenant() {
    Map<String, Object> row = jdbc.queryForMap("""
        SELECT s.id_securitycurrency, s.id_tenant_private FROM security s
        WHERE s.id_tenant_private IS NOT NULL AND s.active_to_date >= UTC_DATE() LIMIT 1""");
    int id = ((Number) row.get("id_securitycurrency")).intValue();
    int owner = ((Number) row.get("id_tenant_private")).intValue();
    defectRepository.recordDefect(id, HISTORY, ONVISTA, null);
    User stranger = admin(owner + 100_000);

    assertThat(defectService.getVisibleDefects(admin(owner)).groups).anyMatch(g -> g.idSecuritycurrency == id);
    assertThat(defectService.getVisibleDefects(stranger).groups).noneMatch(g -> g.idSecuritycurrency == id);
    assertThatThrownBy(() -> defectService.getDefectGroup(stranger, id)).isInstanceOf(SecurityException.class);
    assertThatThrownBy(() -> defectService.dismiss(stranger, id, HISTORY)).isInstanceOf(SecurityException.class);
    assertThat(defectRepository.findByIdSecuritycurrency(id)).hasSize(1);
  }

  @Test
  @DisplayName("A user with limited editing rights cannot dismiss the defect of a foreign public instrument")
  void limitedEditorCannotDismiss() {
    int id = activePublicYahooSecurity();
    defectRepository.recordDefect(id, HISTORY, ONVISTA, null);
    User limited = user(1, Role.ROLE_LIMIT_EDIT);

    assertThat(defectsByField(defectService.getDefectGroup(limited, id)).get(HISTORY).dismissible).isFalse();
    assertThatThrownBy(() -> defectService.dismiss(limited, id, HISTORY)).isInstanceOf(SecurityException.class);
    assertThatThrownBy(() -> defectService.dismiss(admin(1), id, "name")).isInstanceOf(DataViolationException.class);
    defectService.dismiss(admin(1), id, HISTORY);
    assertThat(defectRepository.findByIdSecuritycurrency(id)).isEmpty();
  }

  @Test
  @DisplayName("Setting a history connector resolves the stored defect and starts with a retry counter of 0")
  void saveResolvesDefectAndResetsRetry() throws Exception {
    int id = jdbc.queryForObject("SELECT id_securitycurrency FROM security WHERE isin = 'US5801351017' LIMIT 1",
        Integer.class);
    jdbc.update("""
        UPDATE securitycurrency SET id_connector_history = NULL, url_history_extend = NULL, retry_history_load = 4
        WHERE id_securitycurrency = ?""", id);
    defectRepository.recordDefect(id, HISTORY, ONVISTA, "STOCK/85938/eod_history?idNotation=9385690");
    login(admin(1));
    Security existing = securityJpaRepository.findById(id).orElseThrow();
    Security sent = SerializationUtils.clone(existing);
    assertThat(sent.getRetryHistoryLoad()).isEqualTo((short) 4);
    sent.setIdConnectorHistory(YAHOO);
    sent.setUrlHistoryExtend("MCD");

    Security saved = securityJpaRepository.saveOnlyAttributes(sent, existing,
        securityJpaRepository.getUpdatePropertyLevels(existing));

    assertThat(saved.getRetryHistoryLoad()).isEqualTo((short) 0);
    assertThat(defectRepository.findByIdSecuritycurrency(id)).noneMatch(d -> d.getField().equals(HISTORY));
  }

  @Test
  @DisplayName("A currency pair without a history connector can be saved and keeps its defect")
  void currencypairWithoutHistoryConnector() throws Exception {
    int id = jdbc.queryForObject(
        "SELECT id_securitycurrency FROM currencypair WHERE from_currency = 'EUR' AND to_currency = 'CAD'",
        Integer.class);
    // Without an intraday connector the save makes no network request to check its URL.
    jdbc.update("""
        UPDATE securitycurrency SET id_connector_history = NULL, url_history_extend = NULL, id_connector_intra = NULL,
        url_intra_extend = NULL WHERE id_securitycurrency = ?""", id);
    defectRepository.recordDefect(id, HISTORY, ONVISTA, null);
    login(admin(1));
    Currencypair existing = currencypairJpaRepository.findById(id).orElseThrow();
    Currencypair sent = SerializationUtils.clone(existing);

    currencypairJpaRepository.saveOnlyAttributes(sent, existing,
        currencypairJpaRepository.getUpdatePropertyLevels(existing));

    assertThat(defectRepository.findByIdSecuritycurrency(id)).anyMatch(d -> d.getField().equals(HISTORY));
  }

  /** An active public security whose history and intraday connector is Yahoo, which needs no API key. */
  private int activePublicYahooSecurity() {
    return jdbc.queryForObject("""
        SELECT s.id_securitycurrency FROM security s
        JOIN securitycurrency sc ON sc.id_securitycurrency = s.id_securitycurrency
        WHERE sc.id_connector_history = ? AND sc.id_connector_intra = ? AND s.id_tenant_private IS NULL
          AND s.active_to_date >= UTC_DATE() AND sc.created_by <> 1
          AND NOT EXISTS (SELECT 1 FROM bankrupt_security b WHERE b.id_securitycurrency = s.id_securitycurrency)
          AND NOT EXISTS (SELECT 1 FROM securitycurrency_defect d
            WHERE d.id_securitycurrency = s.id_securitycurrency)
        ORDER BY s.id_securitycurrency LIMIT 1""", Integer.class, YAHOO, YAHOO);
  }

  private static Map<String, InstrumentDefect> defectsByField(InstrumentDefectGroup group) {
    return group.defects.stream().collect(Collectors.toMap(d -> d.field, d -> d));
  }

  private static User admin(int idTenant) {
    return user(idTenant, Role.ROLE_ADMIN);
  }

  private static User user(int idTenant, String role) {
    User user = new User(idTenant);
    user.setIdUser(1);
    user.setLocaleStr("de-CH");
    user.setRoles(List.of(new Role(role)));
    return user;
  }

  private static void login(User user) {
    var authentication = new UsernamePasswordAuthenticationToken("defect", "", List.of());
    authentication.setDetails(user);
    SecurityContextHolder.getContext().setAuthentication(authentication);
  }
}
