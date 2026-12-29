package grafioschtrader.defect;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.Predicate;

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
import grafiosch.entities.User;
import grafiosch.security.UserAuthentication;
import grafioschtrader.defect.ConnectorCorrection.NewConnector;
import grafioschtrader.defect.ConnectorCorrection.NewListing;
import grafioschtrader.defect.ConnectorCorrection.NoPriceData;
import grafioschtrader.defect.ConnectorProposalResult.Unanswered;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritycurrencyConnectorProposal;
import grafioschtrader.gtnet.PeerListing;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritycurrencyConnectorProposalJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.rest.SecurityResource;
import grafioschtrader.types.DistributionFrequency;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.TaskTypeExtended;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import tools.jackson.databind.ObjectMapper;

/**
 * Saving another stock exchange, the marking as without price data and the distribution frequency, against
 * {@code grafioschtrader_t}. Every test runs in a transaction that is rolled back.
 */
@GTIntegrationTestContext
@Transactional
class ConnectorCorrectionStateTest {

  private static final String YAHOO = "gt.datafeed.yahoo";
  private static final String ADDRESS = "AAA.DE";
  private static final LocalDate LAST_PRICE = LocalDate.of(2024, 3, 4);
  private static final LocalDate NO_DATA_SINCE = LocalDate.of(2024, 3, 5);

  @Autowired
  private SecurityResource resource;
  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private SecuritycurrencyConnectorProposalJpaRepository proposals;
  @Autowired
  private ObjectMapper objectMapper;
  @Autowired
  private JdbcTemplate jdbc;
  @PersistenceContext
  private EntityManager em;

  private Integer id;

  @BeforeEach
  void prepare() {
    login(UserAccessHelper::isAdmin);
    id = jdbc.queryForObject("""
        SELECT s.id_securitycurrency FROM security s JOIN assetclass a ON a.id_asset_class = s.id_asset_class
        JOIN securitycurrency sc ON sc.id_securitycurrency = s.id_securitycurrency
        WHERE s.id_tenant_private IS NULL AND s.isin IS NOT NULL AND a.category_type = 0 AND sc.created_by <> 1
          AND a.spec_invest_instrument = 0 AND s.active_to_date > CURDATE() AND s.id_link_securitycurrency IS NULL
          AND NOT EXISTS (SELECT 1 FROM bankrupt_security b WHERE b.id_securitycurrency = s.id_securitycurrency)
          AND NOT EXISTS (SELECT 1 FROM security_action x WHERE x.id_security_old = s.id_securitycurrency)
        ORDER BY s.id_securitycurrency LIMIT 1""", Integer.class);
    jdbc.update("""
        UPDATE securitycurrency SET id_connector_history = ?, url_history_extend = ?, retry_history_load = 1000,
          id_connector_intra = ?, url_intra_extend = ?, retry_intra_load = 0 WHERE id_securitycurrency = ?""", YAHOO,
        ADDRESS, YAHOO, ADDRESS, id);
    jdbc.update("""
        UPDATE security SET id_stockexchange = (SELECT id_stockexchange FROM stockexchange WHERE mic = 'XETR'),
          active_from_date = ?, dist_frequency = 1, id_connector_dividend = NULL, url_dividend_extend = NULL,
          id_connector_split = NULL, url_split_extend = NULL WHERE id_securitycurrency = ?""", LAST_PRICE.minusYears(4),
        id);
    jdbc.update("DELETE FROM transaction WHERE id_securitycurrency = ?", id);
    jdbc.update("DELETE FROM historyquote_legacy WHERE id_securitycurrency = ?", id);
    jdbc.update("DELETE FROM historyquote WHERE id_securitycurrency = ?", id);
    jdbc.update("DELETE FROM dividend WHERE id_securitycurrency = ?", id);
    jdbc.update("DELETE FROM task_data_change WHERE id_entity = ?", id);
    addPrice(LAST_PRICE);
    em.clear();
    // Every save commits in operation; within the transaction of the test it must be written before the context is
    // cleared
    em.unwrap(Session.class).setHibernateFlushMode(FlushMode.ALWAYS);
  }

  @AfterEach
  void logout() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("Another exchange with the same address keeps the old prices apart, reloads and drops the intraday part")
  void movesToAnOfferedExchange() throws Exception {
    store(result(List.of(listing("XFRA", ADDRESS)), List.of(), List.of()));

    assertThat(save(listingCorrection("XFRA", ADDRESS))).isNull();

    assertThat(jdbc.queryForMap("""
        SELECT e.mic, sc.id_connector_history, sc.url_history_extend, sc.id_connector_intra, sc.url_intra_extend
        FROM security s JOIN securitycurrency sc ON sc.id_securitycurrency = s.id_securitycurrency
        JOIN stockexchange e ON e.id_stockexchange = s.id_stockexchange WHERE s.id_securitycurrency = ?""", id))
        .containsEntry("mic", "XFRA").containsEntry("id_connector_history", YAHOO)
        .containsEntry("url_history_extend", ADDRESS).containsEntry("id_connector_intra", null)
        .containsEntry("url_intra_extend", null);
    assertThat(count("SELECT COUNT(*) FROM historyquote_legacy WHERE id_securitycurrency = ?", id)).isEqualTo(1);
    assertThat(count("SELECT COUNT(*) FROM task_data_change WHERE id_task = ? AND id_entity = ?",
        TaskTypeExtended.SECURITY_LOAD_HISTORICAL_INTRA_PRICE_DATA.getValue(), id)).isEqualTo(1);
  }

  @Test
  @DisplayName("An exchange or an address the search did not find is refused, as is one that has changed since")
  void refusesWhatIsNotOffered() throws Exception {
    store(result(List.of(listing("XFRA", ADDRESS)), List.of(), List.of()));
    assertThat(save(listingCorrection("XSWX", ADDRESS))).isNotBlank();
    assertThat(save(listingCorrection("XFRA", "BBB.DE"))).isNotBlank();

    jdbc.update("UPDATE securitycurrency SET url_history_extend = 'CCC.DE' WHERE id_securitycurrency = ?", id);
    em.clear();
    assertThat(save(listingCorrection("XFRA", ADDRESS))).isNotBlank();
    assertThat(mic()).isEqualTo("XETR");
  }

  @Test
  @DisplayName("A security with prices does not move to an exchange without market value")
  void refusesExchangeWithoutMarketValue() throws Exception {
    jdbc.update("UPDATE stockexchange SET mic = 'XXXX' WHERE id_stockexchange = "
        + "(SELECT id_stockexchange FROM (SELECT MIN(id_stockexchange) id_stockexchange FROM stockexchange "
        + "WHERE no_market_value = 1) e)");
    store(result(List.of(listing("XXXX", ADDRESS)), List.of(), List.of()));
    assertThat(save(listingCorrection("XXXX", ADDRESS))).isNotBlank();
    assertThat(mic()).isEqualTo("XETR");
  }

  @Test
  @DisplayName("The marking is saved without a note, one that exists keeps its own")
  void marks() throws Exception {
    store(result(List.of(), List.of(marked("one.example")), List.of()));
    assertThat(save(marking())).isNull();
    assertThat(jdbc.queryForMap("SELECT no_data_since, note FROM bankrupt_security WHERE id_securitycurrency = ?", id))
        .containsEntry("no_data_since", java.sql.Date.valueOf(NO_DATA_SINCE)).containsEntry("note", null);

    jdbc.update("UPDATE bankrupt_security SET no_data_since = '2023-01-02', note = 'own' WHERE id_securitycurrency = ?",
        id);
    em.clear();
    assertThat(save(marking())).isNull();
    assertThat(jdbc.queryForMap("SELECT no_data_since, note FROM bankrupt_security WHERE id_securitycurrency = ?", id))
        .containsEntry("no_data_since", java.sql.Date.valueOf("2023-01-02")).containsEntry("note", "own");
  }

  @Test
  @DisplayName("A price delivered after the search prevents the marking")
  void laterPricePreventsTheMarking() throws Exception {
    store(result(List.of(), List.of(marked("one.example")), List.of()));
    addPrice(LAST_PRICE.plusDays(20));
    em.clear();
    assertThat(save(marking())).isNotBlank();
    assertThat(count("SELECT COUNT(*) FROM bankrupt_security WHERE id_securitycurrency = ?", id)).isZero();
  }

  @Test
  @DisplayName("Another frequency and a dividend connector are both kept, no dividends and a connector exclude each other")
  void frequencyWithConnector() throws Exception {
    store(result(List.of(), List.of(stating(DistributionFrequency.DF_QUARTERLY)), List.of()));
    assertThat(save(frequency(DistributionFrequency.DF_QUARTERLY, new NewConnector(YAHOO, ADDRESS)))).isNull();
    assertThat(jdbc.queryForMap("""
        SELECT dist_frequency, id_connector_dividend, url_dividend_extend FROM security
        WHERE id_securitycurrency = ?""", id)).containsEntry("id_connector_dividend", YAHOO)
        .containsEntry("url_dividend_extend", ADDRESS)
        .satisfies(row -> assertThat(((Number) row.get("dist_frequency")).byteValue())
            .isEqualTo(DistributionFrequency.DF_QUARTERLY.getValue()));

    assertThat(frequency(DistributionFrequency.DF_NONE, new NewConnector(YAHOO, ADDRESS)).isCombinationAllowed())
        .isFalse();
    assertThat(frequency(DistributionFrequency.DF_NONE, null).isCombinationAllowed()).isTrue();
  }

  @Test
  @DisplayName("Without administrator rights exchange and marking are refused, a frequency becomes a change request")
  void otherUser() throws Exception {
    store(result(List.of(listing("XFRA", ADDRESS)), List.of(stating(DistributionFrequency.DF_QUARTERLY)), List.of()));
    int requests = count("SELECT COUNT(*) FROM propose_change_entity WHERE id_entity = ?", id);
    login(user -> !UserAccessHelper.hasHigherPrivileges(user));

    assertThatThrownBy(() -> save(listingCorrection("XFRA", ADDRESS))).isInstanceOf(SecurityException.class);
    assertThatThrownBy(() -> save(marking())).isInstanceOf(SecurityException.class);
    assertThat(save(frequency(DistributionFrequency.DF_QUARTERLY, null))).isNull();

    assertThat(count("SELECT dist_frequency FROM security WHERE id_securitycurrency = ?", id)).isEqualTo(1);
    assertThat(count("SELECT COUNT(*) FROM propose_change_entity WHERE id_entity = ?", id))
        .isEqualTo(requests + 1);
  }

  // ---- requests

  private static ConnectorCorrection of(Integer id, NewConnector dividend, NewListing listing, NoPriceData marking,
      DistributionFrequency frequency) {
    return new ConnectorCorrection(id, null, null, dividend, null, listing, marking, frequency);
  }

  private ConnectorCorrection listingCorrection(String mic, String address) {
    return of(id, null, new NewListing(mic, new NewConnector(YAHOO, address), null), null, null);
  }

  private ConnectorCorrection marking() {
    return of(id, null, null, new NoPriceData(NO_DATA_SINCE, null), null);
  }

  private ConnectorCorrection frequency(DistributionFrequency frequency, NewConnector dividend) {
    return of(id, dividend, null, null, frequency);
  }

  /** @return the reason of a refusal, null when it was saved */
  private String save(ConnectorCorrection correction) throws Exception {
    return resource.correctConnectors(List.of(correction)).getBody().getFirst().error();
  }

  // ---- what the last search found

  private ConnectorProposalResult result(List<ListingOption> listings, List<PeerListing> peers,
      List<ConnectorOption> dividend) {
    return new ConnectorProposalResult(List.of(), null, dividend, peers, listings, Unanswered.NONE,
        SearchBase.of(securities.findById(id).orElseThrow(), LAST_PRICE));
  }

  private static ListingOption listing(String mic, String address) {
    return new ListingOption(mic, mic, new ConnectorOption(YAHOO, YAHOO, address, LocalDate.of(2010, 1, 4),
        LocalDate.of(2026, 12, 23), 10.5, 0, true, 60, 0.0, true, null, List.of(), null, null, null), null, List.of(),
        null);
  }

  private static PeerListing marked(String domain) {
    return peer(domain, NO_DATA_SINCE, null);
  }

  private static PeerListing stating(DistributionFrequency frequency) {
    return peer("one.example", null, frequency);
  }

  private static PeerListing peer(String domain, LocalDate noDataSince, DistributionFrequency frequency) {
    return new PeerListing(domain, LocalDate.of(2036, 1, 1), LAST_PRICE, false, true, "XETR", frequency, noDataSince,
        null, null);
  }

  private void store(ConnectorProposalResult result) {
    jdbc.update("DELETE FROM securitycurrency_connector_proposal WHERE id_securitycurrency = ?", id);
    SecuritycurrencyConnectorProposal row = new SecuritycurrencyConnectorProposal(id);
    Security security = securities.findById(id).orElseThrow();
    row.setResult(security, LocalDateTime.now(ZoneOffset.UTC), objectMapper.writeValueAsString(result));
    proposals.saveAndFlush(row);
    em.clear();
  }

  // ---- database

  private void login(Predicate<User> wanted) {
    User user = em.createQuery("SELECT u FROM User u ORDER BY u.idUser", User.class).getResultStream().filter(wanted)
        .findFirst().orElseThrow();
    SecurityContextHolder.getContext().setAuthentication(new UserAuthentication(user));
  }

  private void addPrice(LocalDate date) {
    jdbc.update("INSERT INTO historyquote (id_securitycurrency, date, close, create_type) VALUES (?, ?, 10, ?)", id,
        date, HistoryquoteCreateType.CONNECTOR_CREATED.getValue());
  }

  private String mic() {
    return jdbc.queryForObject("""
        SELECT e.mic FROM security s JOIN stockexchange e ON e.id_stockexchange = s.id_stockexchange
        WHERE s.id_securitycurrency = ?""", String.class, id);
  }

  private int count(String sql, Object... arguments) {
    return jdbc.queryForObject(sql, Integer.class, arguments);
  }
}
