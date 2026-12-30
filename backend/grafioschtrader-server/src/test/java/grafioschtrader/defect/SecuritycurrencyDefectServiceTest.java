package grafioschtrader.defect;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.ZoneOffset;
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
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritycurrencyDefectJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.DefectCause;
import grafioschtrader.types.DistributionFrequency;
import grafioschtrader.types.HistoryquoteCreateType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * Detection, visibility and resolution of instrument defects against {@code grafioschtrader_t}. Every test prepares its
 * rows itself inside the test transaction, which is rolled back afterwards, so the test database keeps its state.
 */
@GTIntegrationTestContext
@Transactional
class SecuritycurrencyDefectServiceTest {

  private static final String HISTORY = DefectField.ID_CONNECTOR_HISTORY.getColumn();
  private static final String INTRA = DefectField.ID_CONNECTOR_INTRA.getColumn();
  private static final String DIVIDEND = DefectField.ID_CONNECTOR_DIVIDEND.getColumn();
  private static final String ONVISTA = "gt.datafeed.onvista";
  private static final String YAHOO = "gt.datafeed.yahoo";
  private static final int CONNECTOR = HistoryquoteCreateType.CONNECTOR_CREATED.getValue();
  private static final int GAP_FILLED = HistoryquoteCreateType.FILL_GAP_BY_CONNECTOR.getValue();
  private static final int MANUAL = HistoryquoteCreateType.ADD_MODIFIED_USER.getValue();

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

  @PersistenceContext
  private EntityManager entityManager;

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

    Map<String, InstrumentDefect> defects = defectsByField(defectService.getDefectGroup(loginAsAdmin(1), id));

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

    User admin = loginAsAdmin(1);
    assertThat(defectService.getDefectGroup(admin, id).defects).isEmpty();
    assertThat(defectService.getVisibleDefects(admin).groups).noneMatch(g -> g.idSecuritycurrency.equals(id));
  }

  @Test
  @DisplayName("A stored defect takes precedence over a computed defect of the same field")
  void storedBeforeComputed() {
    int id = activePublicYahooSecurity();
    jdbc.update("UPDATE securitycurrency SET retry_history_load = ? WHERE id_securitycurrency = ?",
        globalparametersService.getMaxHistoryRetry(), id);
    defectRepository.recordDefect(id, HISTORY, ONVISTA, "STOCK/1/eod_history");

    InstrumentDefect defect = defectsByField(defectService.getDefectGroup(loginAsAdmin(1), id)).get(HISTORY);

    assertThat(defect.cause).isEqualTo(DefectCause.CONNECTOR_REMOVED);
    assertThat(defect.oldValue).isEqualTo(ONVISTA);
    assertThat(defect.oldUrlExtend).isEqualTo("STOCK/1/eod_history");
    assertThat(defect.detectedTime).isNotNull();
    assertThat(defect.retryCount).isNull();
    assertThat(defect.dismissible).isTrue();
  }

  @Test
  @DisplayName("An active security without price connectors is defective, unless its prices need no connector")
  void missingPriceConnectors() {
    int id = activePublicYahooSecurity();
    User admin = loginAsAdmin(1);
    replaceQuotes(id, Map.of(3, CONNECTOR));
    assertThat(defectsByField(defectService.getDefectGroup(admin, id))).doesNotContainKeys(HISTORY, INTRA);

    jdbc.update("UPDATE securitycurrency SET id_connector_history = NULL WHERE id_securitycurrency = ?", id);
    Map<String, InstrumentDefect> defects = defectsByField(defectService.getDefectGroup(admin, id));
    assertThat(defects).containsKey(HISTORY).doesNotContainKey(INTRA);
    assertThat(defects.get(HISTORY).cause).isEqualTo(DefectCause.CONNECTOR_MISSING);
    assertThat(defects.get(HISTORY).lastSuccessDate).isEqualTo(LocalDate.now(ZoneOffset.UTC).minusDays(3));
    assertThat(defects.get(HISTORY).dismissible).isFalse();

    jdbc.update("UPDATE securitycurrency SET id_connector_intra = NULL WHERE id_securitycurrency = ?", id);
    assertThat(defectsByField(defectService.getDefectGroup(admin, id)).get(INTRA).cause)
        .isEqualTo(DefectCause.CONNECTOR_MISSING);
    assertThat(defectService.getVisibleDefects(admin).groups).anyMatch(g -> g.idSecuritycurrency == id);

    // A risk-free rate has historical values only
    jdbc.update("DELETE FROM risk_free_rate_mapping WHERE currency = 'CHF'");
    jdbc.update("""
        INSERT INTO risk_free_rate_mapping (currency, id_securitycurrency, created_by, last_modified_by, version)
        VALUES ('CHF', ?, 0, 0, 0)""", id);
    assertThat(defectsByField(defectService.getDefectGroup(admin, id))).containsKey(HISTORY).doesNotContainKey(INTRA);
    jdbc.update("DELETE FROM risk_free_rate_mapping WHERE id_securitycurrency = ?", id);

    // The prices of a derived security are calculated
    jdbc.update("UPDATE security SET id_link_securitycurrency = ? WHERE id_securitycurrency = ?", eurCadId(), id);
    assertThat(defectService.getDefectGroup(admin, id).defects)
        .noneMatch(d -> d.cause == DefectCause.CONNECTOR_MISSING);
    jdbc.update("UPDATE security SET id_link_securitycurrency = NULL WHERE id_securitycurrency = ?", id);

    // The prices of a security that is not quoted on the market are entered by a user
    jdbc.update("""
        UPDATE stockexchange SET no_market_value = 1
        WHERE id_stockexchange = (SELECT id_stockexchange FROM security WHERE id_securitycurrency = ?)""", id);
    assertThat(defectService.getDefectGroup(admin, id).defects)
        .noneMatch(d -> d.cause == DefectCause.CONNECTOR_MISSING);
  }

  @Test
  @DisplayName("A distributing security without a dividend connector is defective, a bond or a non-distributing one not")
  void missingDividendConnector() {
    int id = activePublicYahooSecurity();
    User admin = loginAsAdmin(1);
    distribution(id, DistributionFrequency.DF_YEAR, null, AssetclassType.EQUITIES);
    InstrumentDefect defect = defectsByField(defectService.getDefectGroup(admin, id)).get(DIVIDEND);
    assertThat(defect.cause).isEqualTo(DefectCause.CONNECTOR_MISSING);
    assertThat(defect.dismissible).isFalse();
    assertThat(defectService.getVisibleDefects(admin).groups).anyMatch(g -> g.idSecuritycurrency == id);

    distribution(id, DistributionFrequency.DF_YEAR, YAHOO, AssetclassType.EQUITIES);
    assertThat(defectsByField(defectService.getDefectGroup(admin, id))).doesNotContainKey(DIVIDEND);
    distribution(id, DistributionFrequency.DF_NONE, null, AssetclassType.EQUITIES);
    assertThat(defectsByField(defectService.getDefectGroup(admin, id))).doesNotContainKey(DIVIDEND);
    distribution(id, DistributionFrequency.DF_YEAR, null, AssetclassType.FIXED_INCOME);
    assertThat(defectsByField(defectService.getDefectGroup(admin, id))).doesNotContainKey(DIVIDEND);

    distribution(id, DistributionFrequency.DF_YEAR, null, AssetclassType.EQUITIES);
    jdbc.update("UPDATE security SET active_to_date = UTC_DATE() - INTERVAL 1 DAY WHERE id_securitycurrency = ?", id);
    assertThat(defectService.getDefectGroup(admin, id).defects).isEmpty();
  }

  /** Turns the security into a direct investment of the category with this distribution frequency and connector. */
  private void distribution(int id, DistributionFrequency frequency, String connector, AssetclassType category) {
    assertThat(jdbc.update("""
        UPDATE security SET dist_frequency = ?, id_connector_dividend = ?, retry_dividend_load = 0, id_asset_class =
          (SELECT MIN(id_asset_class) FROM assetclass WHERE category_type = ? AND spec_invest_instrument = 0)
        WHERE id_securitycurrency = ?""", frequency.getValue(), connector, category.getValue(), id)).isEqualTo(1);
    entityManager.clear();
  }

  @Test
  @DisplayName("A currency pair without an intraday connector is defective")
  void missingConnectorOfCurrencyPair() {
    int id = eurCadId();
    jdbc.update("UPDATE securitycurrency SET id_connector_intra = NULL WHERE id_securitycurrency = ?", id);

    assertThat(defectsByField(defectService.getDefectGroup(loginAsAdmin(1), id)).get(INTRA).cause)
        .isEqualTo(DefectCause.CONNECTOR_MISSING);
  }

  @Test
  @DisplayName("The private security of another tenant is invisible and refused, also for an administrator")
  void privateSecurityOfOtherTenant() {
    // The test data has no private security, so a public one becomes private inside the rolled back transaction.
    int id = activePublicYahooSecurity();
    int owner = jdbc.queryForObject("SELECT MIN(id_tenant) FROM tenant", Integer.class);
    jdbc.update("UPDATE security SET id_tenant_private = ? WHERE id_securitycurrency = ?", owner, id);
    defectRepository.recordDefect(id, HISTORY, ONVISTA, null);

    assertThat(defectService.getVisibleDefects(loginAsAdmin(owner)).groups).anyMatch(g -> g.idSecuritycurrency == id);
    User stranger = loginAsAdmin(owner + 100_000);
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
    User limited = loginAs(1, Role.ROLE_LIMIT_EDIT);

    assertThat(defectsByField(defectService.getDefectGroup(limited, id)).get(HISTORY).dismissible).isFalse();
    assertThatThrownBy(() -> defectService.dismiss(limited, id, HISTORY)).isInstanceOf(SecurityException.class);
    User admin = loginAsAdmin(1);
    assertThatThrownBy(() -> defectService.dismiss(admin, id, "name")).isInstanceOf(DataViolationException.class);
    defectService.dismiss(admin, id, HISTORY);
    assertThat(defectRepository.findByIdSecuritycurrency(id)).isEmpty();
  }

  @Test
  @DisplayName("Prices are out of date from the 31st day on, for a non-investable index from the 91st day on")
  void stalePriceBoundary() {
    int id = activePublicYahooSecurity();
    setStaleDays(30);
    User admin = loginAsAdmin(1);

    replaceQuotes(id, Map.of(30, CONNECTOR));
    assertThat(defectsByField(defectService.getDefectGroup(admin, id))).doesNotContainKey(HISTORY);
    replaceQuotes(id, Map.of(31, CONNECTOR));
    InstrumentDefect defect = defectsByField(defectService.getDefectGroup(admin, id)).get(HISTORY);
    assertThat(defect.cause).isEqualTo(DefectCause.PRICE_STALE);
    assertThat(defect.oldValue).isEqualTo(YAHOO);
    assertThat(defect.retryCount).isNull();
    assertThat(defect.detectedTime).isNull();
    assertThat(defect.dismissible).isFalse();
    assertThat(defectService.getVisibleDefects(admin).groups).anyMatch(g -> g.idSecuritycurrency == id);

    jdbc.update("""
        UPDATE assetclass SET spec_invest_instrument = 10
        WHERE id_asset_class = (SELECT id_asset_class FROM security WHERE id_securitycurrency = ?)""", id);
    replaceQuotes(id, Map.of(90, CONNECTOR));
    assertThat(defectsByField(defectService.getDefectGroup(admin, id))).doesNotContainKey(HISTORY);
    replaceQuotes(id, Map.of(91, CONNECTOR));
    assertThat(defectsByField(defectService.getDefectGroup(admin, id)).get(HISTORY).cause)
        .isEqualTo(DefectCause.PRICE_STALE);
  }

  @Test
  @DisplayName("Only a price the connector delivered proves that it works, not the gap filling and not a manual price")
  void onlyDeliveredPricesCount() {
    int id = activePublicYahooSecurity();
    setStaleDays(30);
    User admin = loginAsAdmin(1);
    for (int createType : new int[] { GAP_FILLED, MANUAL }) {
      replaceQuotes(id, Map.of(40, CONNECTOR, 1, createType));
      InstrumentDefect defect = defectsByField(defectService.getDefectGroup(admin, id)).get(HISTORY);
      assertThat(defect.cause).isEqualTo(DefectCause.PRICE_STALE);
      assertThat(defect.lastSuccessDate).isEqualTo(LocalDate.now(ZoneOffset.UTC).minusDays(40));
    }
    replaceQuotes(id, Map.of(40, CONNECTOR, 1, CONNECTOR));
    assertThat(defectsByField(defectService.getDefectGroup(admin, id))).doesNotContainKey(HISTORY);
    replaceQuotes(id, Map.of(40, GAP_FILLED));
    assertThat(defectsByField(defectService.getDefectGroup(admin, id))).as("never delivered")
        .doesNotContainKey(HISTORY);
  }

  @Test
  @DisplayName("Out of date prices give way to the retry limit, are hidden without price data and can be switched off")
  void stalePriceIsTheLastCause() {
    int id = activePublicYahooSecurity();
    setStaleDays(30);
    replaceQuotes(id, Map.of(40, CONNECTOR));
    User admin = loginAsAdmin(1);
    jdbc.update("UPDATE securitycurrency SET retry_history_load = ? WHERE id_securitycurrency = ?",
        globalparametersService.getMaxHistoryRetry(), id);
    assertThat(defectService.getDefectGroup(admin, id).defects).filteredOn(d -> d.field.equals(HISTORY)).singleElement()
        .satisfies(d -> assertThat(d.cause).isEqualTo(DefectCause.RETRY_EXHAUSTED));
    jdbc.update("UPDATE securitycurrency SET retry_history_load = 0 WHERE id_securitycurrency = ?", id);

    setStaleDays(0);
    assertThat(defectsByField(defectService.getDefectGroup(admin, id))).doesNotContainKey(HISTORY);
    setStaleDays(30);
    assertThat(defectsByField(defectService.getDefectGroup(admin, id))).containsKey(HISTORY);
    jdbc.update("""
        INSERT INTO bankrupt_security (id_securitycurrency, created_by, last_modified_by, version)
        VALUES (?, 0, 0, 0)""", id);
    assertThat(defectService.getDefectGroup(admin, id).defects).isEmpty();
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
    loginAsAdmin(1);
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
  @DisplayName("A missing currency pair row does not prevent other defective instruments from showing their price links")
  void missingCurrencyPairRow() {
    User admin = loginAsAdmin(1);
    int orphanId = -1;
    jdbc.update("""
        INSERT INTO securitycurrency (id_securitycurrency, dtype, id_connector_intra, gt_net_lastprice_send,
          gt_net_historical_send, created_by, last_modified_by, version)
        VALUES (?, 'C', ?, 0, 0, 0, 0, 0)""", orphanId, YAHOO);
    defectRepository.recordDefect(orphanId, HISTORY, ONVISTA, null);
    int id = eurCadId();
    jdbc.update("""
        UPDATE securitycurrency SET id_connector_history = ?, id_connector_intra = ?, retry_history_load = ?
        WHERE id_securitycurrency = ?""", YAHOO, YAHOO, globalparametersService.getMaxHistoryRetry(), id);

    List<InstrumentDefectGroup> groups = defectService.getVisibleDefects(admin).groups;

    assertThat(groups).noneMatch(g -> g.idSecuritycurrency == orphanId);
    assertThat(groups).filteredOn(g -> g.idSecuritycurrency == id).singleElement().satisfies(group -> {
      assertThat(group.name).isEqualTo("EUR/CAD");
      assertThat(group.getHistoricalUrl()).contains("/quote/EURCAD=X/history");
      assertThat(group.getIntradayUrl()).endsWith("/chart/EURCAD=X");
    });
    assertThatThrownBy(() -> defectService.getDefectGroup(admin, orphanId)).isInstanceOf(SecurityException.class);
    assertThat(defectService.publicConnectorDefects(null).keySet())
        .extracting(Securitycurrency::getIdSecuritycurrency).contains(id).doesNotContain(orphanId);
  }

  @Test
  @DisplayName("A currency pair without a history connector can be saved and keeps its defect")
  void currencypairWithoutHistoryConnector() throws Exception {
    int id = eurCadId();
    // Without an intraday connector the save makes no network request to check its URL.
    jdbc.update("""
        UPDATE securitycurrency SET id_connector_history = NULL, url_history_extend = NULL, id_connector_intra = NULL,
        url_intra_extend = NULL WHERE id_securitycurrency = ?""", id);
    defectRepository.recordDefect(id, HISTORY, ONVISTA, null);
    loginAsAdmin(1);
    Currencypair existing = currencypairJpaRepository.findById(id).orElseThrow();
    Currencypair sent = SerializationUtils.clone(existing);

    currencypairJpaRepository.saveOnlyAttributes(sent, existing,
        currencypairJpaRepository.getUpdatePropertyLevels(existing));

    assertThat(defectRepository.findByIdSecuritycurrency(id)).anyMatch(d -> d.getField().equals(HISTORY));
  }

  private void setStaleDays(int days) {
    Globalparameters staleDays = globalparametersJpaRepository
        .findById(GlobalParamKeyDefault.GLOB_KEY_DEFECT_STALE_DAYS).orElseThrow();
    staleDays.setPropertyInt(days);
    globalparametersJpaRepository.saveAndFlush(staleDays);
  }

  /** Replaces the history quotes of an instrument by one per entry: days before today and its create type. */
  private void replaceQuotes(int id, Map<Integer, Integer> createTypeByAge) {
    jdbc.update("DELETE FROM historyquote WHERE id_securitycurrency = ?", id);
    createTypeByAge.forEach((age, createType) -> jdbc.update("""
        INSERT INTO historyquote (id_securitycurrency, date, close, create_type) VALUES (?, ?, 10, ?)""", id,
        LocalDate.now(ZoneOffset.UTC).minusDays(age), createType));
  }

  /** The currency pair EUR/CAD, created inside the rolled back transaction when the database does not have it. */
  private int eurCadId() {
    List<Integer> existing = jdbc.queryForList(
        "SELECT id_securitycurrency FROM currencypair WHERE from_currency = 'EUR' AND to_currency = 'CAD'",
        Integer.class);
    if (!existing.isEmpty()) {
      return existing.getFirst();
    }
    jdbc.update("""
        INSERT INTO securitycurrency (dtype, id_connector_history, id_connector_intra, gt_net_lastprice_send,
          gt_net_historical_send, created_by, last_modified_by, version)
        VALUES ('C', ?, ?, 0, 0, 0, 0, 0)""", YAHOO, YAHOO);
    int id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Integer.class);
    jdbc.update("INSERT INTO currencypair (id_securitycurrency, from_currency, to_currency) VALUES (?, 'EUR', 'CAD')",
        id);
    return id;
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

  private static User loginAsAdmin(int idTenant) {
    return loginAs(idTenant, Role.ROLE_ADMIN);
  }

  /** Provider links use the authenticated user's permissions to decide whether an API key may be exposed. */
  private static User loginAs(int idTenant, String role) {
    User user = new User(idTenant);
    user.setIdUser(1);
    user.setLocaleStr("de-CH");
    user.setRoles(List.of(new Role(role)));
    var authentication = new UsernamePasswordAuthenticationToken("defect", "", List.of());
    authentication.setDetails(user);
    SecurityContextHolder.getContext().setAuthentication(authentication);
    return user;
  }
}
