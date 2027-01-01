package grafioschtrader.defect;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.Role;
import grafiosch.entities.User;
import grafiosch.security.UserAuthentication;
import grafioschtrader.defect.ConnectorProposalResult.Unanswered;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.entities.SecuritycurrencyConnectorProposal;
import grafioschtrader.gtnet.PeerListing;
import grafioschtrader.repository.SecuritycurrencyConnectorProposalJpaRepository;
import grafioschtrader.repository.SecuritycurrencyDefectJpaRepository;
import grafioschtrader.repository.SecuritycurrencyDefectJpaRepository.ConnectorReliability;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.DistributionFrequency;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.TaskTypeExtended;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import tools.jackson.databind.ObjectMapper;

/**
 * Which stored search results are offered for which defects, against {@code grafioschtrader_t}. Every test prepares its
 * rows inside the test transaction, which is rolled back afterwards. The search itself asks the data providers and is
 * not run here; its rules are covered by {@link ConnectorRankingTest} and {@link DividendRankingTest}.
 */
@GTIntegrationTestContext
@Transactional
class ConnectorProposalServiceTest {

  private static final String HISTORY = DefectField.ID_CONNECTOR_HISTORY.getColumn();
  private static final String DIVIDEND = DefectField.ID_CONNECTOR_DIVIDEND.getColumn();
  private static final String INTRA = DefectField.ID_CONNECTOR_INTRA.getColumn();
  private static final String YAHOO = "gt.datafeed.yahoo";
  private static final String SIX = "gt.datafeed.six";

  @Autowired
  private ConnectorProposalService proposalService;

  @Autowired
  private SecuritycurrencyDefectService defectService;

  @Autowired
  private SecuritycurrencyConnectorProposalJpaRepository proposals;

  @Autowired
  private SecuritycurrencyDefectJpaRepository defects;

  @Autowired
  private ObjectMapper objectMapper;

  @Autowired
  private JdbcTemplate jdbc;

  @PersistenceContext
  private EntityManager entityManager;

  @Test
  @DisplayName("Each defective price connector has a row with its options, the present one only if it delivers again")
  void rowsPerDefect() {
    int id = publicSecurityWithoutHistoryConnector();
    assertThat(rowsOf(id, admin())).singleElement().satisfies(row -> {
      assertThat(row.field()).isEqualTo(HISTORY);
      assertThat(row.checkedAt()).isNull();
      assertThat(row.recommended()).isFalse();
      assertThat(row.options()).isEmpty();
    });

    jdbc.update("""
        UPDATE securitycurrency SET retry_intra_load = 1000, id_connector_intra = ?, url_intra_extend = 'ABC'
        WHERE id_securitycurrency = ?""", YAHOO, id);
    jdbc.update("UPDATE globalparameters SET property_int = 5 WHERE property_name = 'gt.intra.retry'");
    entityManager.clear();
    store(id, 0, result(List.of(option(SIX, "X", true), option(YAHOO, "ABC", true)),
        List.of(option(YAHOO, "ABC", true), option(SIX, "X", false)), null, null));

    List<ConnectorProposalRow> rows = rowsOf(id, admin());
    assertThat(rows).extracting(ConnectorProposalRow::field).containsExactly(HISTORY, INTRA);
    assertThat(rows.getFirst().options()).extracting(ConnectorOption::idConnector).containsExactly(SIX, YAHOO);
    assertThat(rows.getFirst().recommended()).isTrue();
    assertThat(rows.getFirst().options().getFirst().lastDate()).isEqualTo(LocalDate.of(2026, 12, 23));
    assertThat(rows.getLast().options()).extracting(ConnectorOption::idConnector).containsExactly(YAHOO, SIX);
    assertThat(rows.getLast().recommended()).isTrue();

    ConnectorOption outdated = new ConnectorOption(YAHOO, YAHOO, "ABC", null, LocalDate.of(2026, 6, 8), 10.5, null,
        null, 0, null, false, ConnectorOptionProblem.CONNECTOR_OUTDATED, List.of(), null, null, null);
    store(id, 0, result(null, List.of(option(SIX, "X", false), outdated), null, null));
    assertThat(rowsOf(id, admin()).getLast().options()).extracting(ConnectorOption::idConnector).containsExactly(SIX);

    // Switched off, not given up: a price in the search does not make it usable
    jdbc.update("UPDATE securitycurrency SET retry_intra_load = 0, id_connector_intra = 'gt.datafeed.gone' "
        + "WHERE id_securitycurrency = ?", id);
    entityManager.clear();
    store(id, 0, result(null, List.of(option("gt.datafeed.gone", "ABC", true)), null, null));
    assertThat(rowsOf(id, admin()).getLast().options()).isEmpty();
  }

  @Test
  @DisplayName("Prices stored in another currency recommend a connector only if another instance uses its address")
  void storedInOtherCurrency() {
    int id = publicSecurityWithoutHistoryConnector();
    store(id, 0, result(List.of(replacingEuro(List.of())), null, null, null));
    assertThat(rowsOf(id, admin()).getFirst().recommended()).isFalse();

    store(id, 0, result(List.of(replacingEuro(List.of("https://peer.example"))), null, null, null));
    assertThat(rowsOf(id, admin()).getFirst().recommended()).isTrue();
    assertThat(solutionOf(id, admin())).isEqualTo(new DefectSolution(DefectSolutionKind.CONNECTOR, null, null));
  }

  private static ConnectorOption replacingEuro(List<String> sourceDomains) {
    return new ConnectorOption(SIX, SIX, "X", LocalDate.of(2010, 1, 4), LocalDate.of(2026, 12, 23), 10.5, 0, true, 60,
        12.03, false, null, sourceDomains, null, null, "EUR");
  }

  @Test
  @DisplayName("A distributing security without dividend connector has a row; an older result says nothing about it")
  void dividendRow() {
    int id = publicSecurityWithoutHistoryConnector();
    jdbc.update("""
        UPDATE security SET id_connector_dividend = NULL, dist_frequency = 1, id_asset_class = (
          SELECT MIN(id_asset_class) FROM assetclass WHERE category_type = 0 AND spec_invest_instrument = 0)
        WHERE id_securitycurrency = ?""", id);
    entityManager.clear();
    store(id, 0, result(List.of(option(SIX, "X", true)), null, null, null));
    assertThat(rowsOf(id, admin())).extracting(ConnectorProposalRow::field).containsExactly(DIVIDEND, HISTORY);
    assertThat(rowsOf(id, admin()).getFirst().checkedAt()).isNull();

    store(id, 0, result(null, null, List.of(), null));
    assertThat(rowsOf(id, admin()).getFirst()).satisfies(row -> {
      assertThat(row.checkedAt()).isNotNull();
      assertThat(row.recommended()).isFalse();
      assertThat(row.options()).isEmpty();
    });

    store(id, 0, result(null, null, List.of(option(YAHOO, "ABC", true)), null));
    assertThat(rowsOf(id, admin()).getFirst()).satisfies(row -> {
      assertThat(row.recommended()).isTrue();
      assertThat(row.options()).extracting(ConnectorOption::idConnector).containsExactly(YAHOO);
    });
  }

  @Test
  @DisplayName("A currency pair is listed like a security, without ISIN and exchange, and never ends")
  void currencypair() {
    int id = jdbc.queryForObject("""
        SELECT id_securitycurrency FROM currencypair WHERE from_currency = 'JPY' AND to_currency = 'CHF'""",
        Integer.class);
    jdbc.update("""
        UPDATE securitycurrency SET id_connector_history = NULL, id_connector_intra = ?, retry_intra_load = 0
        WHERE id_securitycurrency = ?""", YAHOO, id);
    entityManager.clear();
    assertThat(rowsOf(id, admin())).singleElement().satisfies(row -> assertThat(row.checkedAt()).isNull());
    assertThat(solutionOf(id, admin())).isNull();

    store(id, 0, result(List.of(option(YAHOO, null, true)), null, null, null));
    assertThat(rowsOf(id, admin())).singleElement().satisfies(row -> {
      assertThat(row.dtype()).isEqualTo("C");
      assertThat(row.name()).isEqualTo("JPY/CHF");
      assertThat(row.isin()).isNull();
      assertThat(row.currency()).isEqualTo("CHF");
      assertThat(row.field()).isEqualTo(HISTORY);
      assertThat(row.recommended()).isTrue();
      assertThat(row.options()).extracting(ConnectorOption::idConnector).containsExactly(YAHOO);
    });
    assertThat(solutionOf(id, admin())).isEqualTo(new DefectSolution(DefectSolutionKind.CONNECTOR, null, null));
    assertThat(proposalService.getProposals(admin()).ends()).noneMatch(end -> end.idSecuritycurrency() == id);
    assertThat(defectService.publicSecuritiesWithConnectorDefect()).doesNotContain(id);
  }

  @Test
  @DisplayName("The reliability for currency pairs counts the pairs and not the securities")
  void currencypairReliability() {
    long pairs = jdbc.queryForObject("SELECT COUNT(*) FROM currencypair", Long.class);
    jdbc.update("""
        UPDATE securitycurrency SET id_connector_history = 'gt.datafeed.test', retry_history_load = 0
        WHERE dtype = 'C'""");
    jdbc.update("""
        UPDATE securitycurrency SET retry_history_load = 2
        WHERE id_securitycurrency = (SELECT MIN(id_securitycurrency) FROM currencypair)""");
    assertThat(defects.findCurrencypairConnectorReliability()).filteredOn(row -> HISTORY.equals(row.getField()))
        .singleElement().satisfies(row -> {
          assertThat(row.getSecurities()).isEqualTo(pairs);
          assertThat(row.getWorking()).isEqualTo(pairs - 1);
        });
  }

  @Test
  @DisplayName("A result that is too old or belongs to another ISIN is not offered, a private security never listed")
  void unusableResults() {
    int id = publicSecurityWithoutHistoryConnector();
    ConnectorProposalResult result = result(List.of(option(SIX, "X", true)), null, null, null);
    store(id, ConnectorProposalService.VALID_DAYS + 1, result);
    assertThat(rowsOf(id, admin())).singleElement().satisfies(row -> assertThat(row.checkedAt()).isNull());

    store(id, 1, result);
    assertThat(rowsOf(id, admin())).singleElement().satisfies(row -> assertThat(row.options()).hasSize(1));

    jdbc.update("UPDATE securitycurrency_connector_proposal SET isin = 'US0378331005' WHERE id_securitycurrency = ?",
        id);
    entityManager.clear();
    assertThat(rowsOf(id, admin())).singleElement().satisfies(row -> assertThat(row.options()).isEmpty());

    jdbc.update("UPDATE security SET id_tenant_private = 1 WHERE id_securitycurrency = ?", id);
    entityManager.clear();
    assertThat(rowsOf(id, admin())).isEmpty();
  }

  @Test
  @DisplayName("A user without the right to edit the security sees a change request and may not start the search")
  void otherUser() {
    int id = publicSecurityWithoutHistoryConnector();
    assertThat(rowsOf(id, admin())).allMatch(row -> !row.changeRequest());
    assertThat(proposalService.getProposals(admin()).startable()).isTrue();

    User other = user(Role.ROLE_USER);
    assertThat(rowsOf(id, other)).allMatch(ConnectorProposalRow::changeRequest);
    assertThat(proposalService.getProposals(other).startable()).isFalse();
  }

  @Test
  @DisplayName("An administrator is offered the end other instances state, and its connectors lose the recommendation")
  void endOfOtherInstances() {
    int id = publicSecurityWithoutHistoryConnector();
    notHeldWithLastPrice(id, LocalDate.of(2024, 3, 5));
    // The intraday price of a delisted security can still agree with its last closing price
    store(id, 0, result(List.of(), List.of(option(SIX, "X", true)), null, List.of(
        new PeerListing("one.example", LocalDate.of(2024, 3, 1), LocalDate.of(2024, 3, 5), false, null, null, null,
            null, null, null),
        new PeerListing("two.example", LocalDate.of(2036, 1, 1), null, false, null, null, null, null, null, null))));
    jdbc.update("""
        UPDATE securitycurrency SET retry_intra_load = 1000, id_connector_intra = ? WHERE id_securitycurrency = ?""",
        YAHOO, id);
    entityManager.clear();

    ConnectorProposals proposals = proposalService.getProposals(admin());
    assertThat(proposals.ends()).filteredOn(end -> end.idSecuritycurrency() == id).singleElement().satisfies(end -> {
      assertThat(end.recommended()).isTrue();
      assertThat(end.options())
          .containsExactly(new EndOption(LocalDate.of(2024, 3, 5), false, List.of("one.example"), null));
    });
    assertThat(rowsOf(id, admin())).allSatisfy(row -> {
      assertThat(row.recommended()).isFalse();
      assertThat(row.preferred()).isEqualTo(DefectSolutionKind.END);
    });
    assertThat(solutionOf(id, admin()))
        .isEqualTo(new DefectSolution(DefectSolutionKind.END, null, LocalDate.of(2024, 3, 5)));

    User other = user(Role.ROLE_USER);
    assertThat(proposalService.getProposals(other).ends()).isEmpty();
    assertThat(rowsOf(id, other)).extracting(ConnectorProposalRow::recommended).containsExactly(false, true);
    assertThat(solutionOf(id, other)).isEqualTo(new DefectSolution(DefectSolutionKind.CONNECTOR, null, null));
  }

  @Test
  @DisplayName("Another exchange, the marking and the frequency are offered in the order of the solutions")
  void stateOfOtherInstances() {
    int id = publicSecurityWithoutHistoryConnector();
    LocalDate last = LocalDate.of(2024, 3, 4);
    LocalDate since = LocalDate.of(2024, 3, 5);
    jdbc.update("""
        UPDATE security SET id_connector_dividend = NULL, dist_frequency = 1, id_asset_class = (
          SELECT MIN(id_asset_class) FROM assetclass WHERE category_type = 0 AND spec_invest_instrument = 0)
        WHERE id_securitycurrency = ?""", id);
    jdbc.update("DELETE FROM dividend WHERE id_securitycurrency = ?", id);
    notHeldWithLastPrice(id, last);
    PeerListing marked = new PeerListing("one.example", LocalDate.of(2036, 1, 1), last, false, true, "XSWX",
        DistributionFrequency.DF_QUARTERLY, since, null, null);

    store(id, 0, stateResult(id, last, List.of(marked), List.of()));
    ConnectorProposals proposals = proposalService.getProposals(admin());
    assertThat(proposals.noPrices()).filteredOn(row -> row.idSecuritycurrency() == id).singleElement()
        .satisfies(row -> {
          assertThat(row.recommended()).isTrue();
          assertThat(row.options()).extracting(NoPriceOption::noDataSince).containsExactly(since);
        });
    assertThat(rowsOf(id, admin())).filteredOn(row -> DIVIDEND.equals(row.field())).singleElement()
        .satisfies(row -> assertThat(row.frequencies()).extracting(FrequencyOption::frequency)
            .containsExactly(DistributionFrequency.DF_QUARTERLY));
    assertThat(solutionOf(id, admin())).isEqualTo(new DefectSolution(DefectSolutionKind.NO_PRICE_DATA, null, since));

    ListingOption listing = new ListingOption("XFRA", "Frankfurt", option(YAHOO, "ABC.F", true), null, List.of(), null);
    store(id, 0, stateResult(id, last, List.of(marked), List.of(listing)));
    proposals = proposalService.getProposals(admin());
    assertThat(proposals.noPrices()).noneMatch(row -> row.idSecuritycurrency() == id);
    assertThat(proposals.listings()).filteredOn(row -> row.idSecuritycurrency() == id).singleElement()
        .satisfies(row -> assertThat(row.recommended()).isTrue());
    assertThat(solutionOf(id, admin())).isEqualTo(new DefectSolution(DefectSolutionKind.LISTING, null, null, "XFRA"));

    User other = user(Role.ROLE_USER);
    assertThat(proposalService.getProposals(other).listings()).isEmpty();
    assertThat(proposalService.getProposals(other).noPrices()).isEmpty();
  }

  @Test
  @DisplayName("With a defective intraday connector alone another exchange is offered, also after newer closing prices")
  void exchangeForIntradayOnly() {
    int id = publicSecurityWithoutHistoryConnector();
    LocalDate last = LocalDate.now(ZoneOffset.UTC).minusDays(5);
    jdbc.update("""
        UPDATE securitycurrency SET id_connector_history = ?, url_history_extend = 'ABC.F', retry_history_load = 0,
          id_connector_intra = ?, url_intra_extend = 'ABC.DE', retry_intra_load = 1000
        WHERE id_securitycurrency = ?""", YAHOO, YAHOO, id);
    jdbc.update("UPDATE globalparameters SET property_int = 5 WHERE property_name = 'gt.intra.retry'");
    notHeldWithLastPrice(id, last);
    ConnectorOption address = option(YAHOO, "ABC.F", true);
    store(id, 0, intradayResult(id, last, new ListingOption("XFRA", "Frankfurt", address, address, List.of(), null)));
    jdbc.update("INSERT INTO historyquote (id_securitycurrency, date, close, create_type) VALUES (?, ?, 10, 0)", id,
        last.plusDays(1));
    entityManager.clear();

    assertThat(listingsOf(id)).singleElement().satisfies(row -> {
      assertThat(row.recommended()).isTrue();
      assertThat(row.options()).extracting(ListingOption::mic).containsExactly("XFRA");
    });
    assertThat(rowsOf(id, admin())).extracting(ConnectorProposalRow::field).containsExactly(INTRA);

    store(id, 0, intradayResult(id, last, new ListingOption("HAMB", "Hamburg", null, null, List.of("one"), null)));
    assertThat(listingsOf(id)).singleElement().satisfies(row -> {
      assertThat(row.recommended()).isFalse();
      assertThat(row.options()).extracting(ListingOption::problem)
          .containsExactly(ListingProblem.LISTING_UNKNOWN_EXCHANGE);
    });
    // Recorded meanwhile: the exchange has to be searched before it can be offered
    store(id, 0, intradayResult(id, last, new ListingOption("XSWX", "SIX", null, null, List.of("one"), null)));
    assertThat(listingsOf(id)).isEmpty();
  }

  private List<SecurityProposalRow<ListingOption>> listingsOf(int id) {
    return proposalService.getProposals(admin()).listings().stream().filter(row -> row.idSecuritycurrency() == id)
        .toList();
  }

  private ConnectorProposalResult intradayResult(int id, LocalDate lastPrice, ListingOption listing) {
    Security security = (Security) defects.findInstruments(List.of(id)).getFirst();
    return new ConnectorProposalResult(null, List.of(), null, List.of(), List.of(listing), Unanswered.NONE,
        SearchBase.of(security, lastPrice));
  }

  private ConnectorProposalResult stateResult(int id, LocalDate lastPrice, List<PeerListing> peers,
      List<ListingOption> listings) {
    Security security = (Security) defects.findInstruments(List.of(id)).getFirst();
    return new ConnectorProposalResult(List.of(), null, List.of(), peers, listings, Unanswered.NONE,
        SearchBase.of(security, lastPrice));
  }

  private DefectSolution solutionOf(int id, User user) {
    SecurityContextHolder.getContext().setAuthentication(new UserAuthentication(user));
    try {
      InstrumentDefectGroup group = defectService.getDefectGroup(user, id);
      proposalService.addSolutions(user, List.of(group));
      return group.getSolution();
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  private void notHeldWithLastPrice(int id, LocalDate lastPrice) {
    jdbc.update("DELETE FROM transaction WHERE id_securitycurrency = ?", id);
    jdbc.update("DELETE FROM historyquote WHERE id_securitycurrency = ?", id);
    jdbc.update("INSERT INTO historyquote (id_securitycurrency, date, close, create_type) VALUES (?, ?, 10, ?)", id,
        lastPrice, HistoryquoteCreateType.CONNECTOR_CREATED.getValue());
    jdbc.update("UPDATE security SET active_from_date = ? WHERE id_securitycurrency = ?", lastPrice.minusYears(5), id);
    entityManager.clear();
  }

  @Test
  @DisplayName("Starting twice enqueues one search")
  void startOnce() {
    jdbc.update("DELETE FROM task_data_change WHERE id_task = ?", TaskTypeExtended.DEFECT_CONNECTOR_SEARCH.getValue());
    assertThat(proposalService.getProposals(admin()).running()).isFalse();
    proposalService.start();
    proposalService.start();
    entityManager.flush();
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_data_change WHERE id_task = ?", Integer.class,
        TaskTypeExtended.DEFECT_CONNECTOR_SEARCH.getValue())).isEqualTo(1);
    assertThat(proposalService.getProposals(admin()).running()).isTrue();
  }

  @Test
  @DisplayName("The reliability of a connector counts the active securities of the exchange and the working ones")
  void reliability() {
    int id = publicSecurityWithoutHistoryConnector();
    int idStockexchange = jdbc.queryForObject("SELECT id_stockexchange FROM security WHERE id_securitycurrency = ?",
        Integer.class, id);
    jdbc.update("""
        UPDATE securitycurrency SET id_connector_history = 'gt.datafeed.test', retry_history_load = 0
        WHERE id_securitycurrency IN (SELECT id_securitycurrency FROM security WHERE id_stockexchange = ?)""",
        idStockexchange);
    jdbc.update("UPDATE securitycurrency SET retry_history_load = 2 WHERE id_securitycurrency = ?", id);
    jdbc.update("""
        UPDATE security SET id_connector_dividend = 'gt.datafeed.dividend', retry_dividend_load = 0
        WHERE id_stockexchange = ?""", idStockexchange);
    jdbc.update("UPDATE security SET retry_dividend_load = 2 WHERE id_securitycurrency = ?", id);
    long active = jdbc.queryForObject(
        "SELECT COUNT(*) FROM security WHERE id_stockexchange = ? AND active_to_date >= UTC_DATE()", Long.class,
        idStockexchange);

    List<ConnectorReliability> rows = defects.findConnectorReliability(idStockexchange, LocalDate.now(ZoneOffset.UTC));

    assertThat(rows).filteredOn(row -> HISTORY.equals(row.getField())).singleElement().satisfies(row -> {
      assertThat(row.getIdConnector()).isEqualTo("gt.datafeed.test");
      assertThat(row.getSecurities()).isEqualTo(active);
      assertThat(row.getWorking()).isEqualTo(active - 1);
    });
    assertThat(rows).filteredOn(row -> DIVIDEND.equals(row.getField())).singleElement().satisfies(row -> {
      assertThat(row.getSecurities()).isEqualTo(active);
      assertThat(row.getWorking()).isEqualTo(active - 1);
    });
  }

  private List<ConnectorProposalRow> rowsOf(int id, User user) {
    return proposalService.getProposals(user).rows().stream().filter(row -> row.idSecuritycurrency() == id).toList();
  }

  private void store(int id, int ageInDays, ConnectorProposalResult result) {
    jdbc.update("DELETE FROM securitycurrency_connector_proposal WHERE id_securitycurrency = ?", id);
    Securitycurrency<?> instrument = defects.findInstruments(List.of(id)).getFirst();
    SecuritycurrencyConnectorProposal row = new SecuritycurrencyConnectorProposal(id);
    row.setResult(instrument, LocalDateTime.now(ZoneOffset.UTC).minusDays(ageInDays),
        objectMapper.writeValueAsString(result));
    proposals.saveAndFlush(row);
    entityManager.clear();
  }

  /** A result as it was stored before the state of the security was asked for. */
  private static ConnectorProposalResult result(List<ConnectorOption> history, List<ConnectorOption> intraday,
      List<ConnectorOption> dividend, List<PeerListing> peers) {
    return new ConnectorProposalResult(history, intraday, dividend, peers, null, null, null);
  }

  private static ConnectorOption option(String idConnector, String urlExtension, boolean confirmed) {
    return new ConnectorOption(idConnector, idConnector, urlExtension, LocalDate.of(2010, 1, 4),
        LocalDate.of(2026, 12, 23), 10.5, 0, true, 60, 0.0, confirmed, null, List.of(), null, null, null);
  }

  /** A public security created by nobody a test logs in as, whose history connector is removed. */
  private int publicSecurityWithoutHistoryConnector() {
    int id = jdbc.queryForObject("""
        SELECT s.id_securitycurrency FROM security s
        JOIN securitycurrency sc ON sc.id_securitycurrency = s.id_securitycurrency
        JOIN stockexchange e ON e.id_stockexchange = s.id_stockexchange
        WHERE sc.id_connector_history = ? AND sc.id_connector_intra = ? AND s.id_tenant_private IS NULL
          AND s.isin IS NOT NULL AND s.active_to_date >= UTC_DATE() AND sc.created_by <> 1 AND e.no_market_value = 0
          AND s.id_link_securitycurrency IS NULL
          AND NOT EXISTS (SELECT 1 FROM bankrupt_security b WHERE b.id_securitycurrency = s.id_securitycurrency)
        ORDER BY s.id_securitycurrency LIMIT 1""", Integer.class, YAHOO, YAHOO);
    jdbc.update("""
        UPDATE securitycurrency SET id_connector_history = NULL, retry_intra_load = 0
        WHERE id_securitycurrency = ?""", id);
    entityManager.clear();
    return id;
  }

  private static User admin() {
    return user(Role.ROLE_ADMIN);
  }

  private static User user(String role) {
    User user = new User(1);
    user.setIdUser(1);
    user.setRoles(List.of(new Role(role)));
    return user;
  }
}
