package grafioschtrader.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.EquityIssue;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.SectorCheck;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.SpecialInvestmentInstruments;
import jakarta.persistence.EntityManager;

/**
 * An instrument marked as no longer receiving price data stays active until its maturity. The queries choosing what the
 * recurring dividend, fundamental and sector loads ask the providers for must leave it out nevertheless. Everything is
 * rolled back.
 */
@GTIntegrationTestContext
@Transactional
@TestPropertySource(properties = { "g.background.worker.enabled=false", "gt.startup.price.update.task=false" })
class BankruptSecurityQueryScopeTest {

  /** Long past, so that no other issue of the database is due. */
  private static final LocalDate DUE = LocalDate.of(2001, 5, 7);
  private static final byte EQUITIES = AssetclassType.EQUITIES.getValue();
  private static final byte DIRECT = SpecialInvestmentInstruments.DIRECT_INVESTMENT.getValue();

  @Autowired
  private JdbcTemplate jdbc;
  @Autowired
  private EntityManager em;
  @Autowired
  private DividendJpaRepository dividends;
  @Autowired
  private SecurityFundamentalJpaRepository fundamentals;
  @Autowired
  private EquityIssueJpaRepository issues;
  @Autowired
  private BankruptSecurityJpaRepository bankruptSecurities;

  @Test
  @DisplayName("The periodic dividend check leaves out a marked instrument that is still active")
  void dividendCheck() {
    Integer id = createSecurity("CH9988772008");
    assertThat(dividends.getIdSecurityForPeriodicallyUpdate(10, (short) 3)).contains(id);

    mark(id);

    assertThat(bankruptSecurities.findMarkedIds()).contains(id);
    assertThat(dividends.getIdSecurityForPeriodicallyUpdate(10, (short) 3)).doesNotContain(id);
  }

  @Test
  @DisplayName("The fundamental load leaves out a marked equity but keeps its stored values")
  void fundamentalLoad() {
    Integer id = createSecurity("CH9988772008");
    jdbc.update("UPDATE security SET id_asset_class = (SELECT MIN(id_asset_class) FROM assetclass "
        + "WHERE category_type = ? AND spec_invest_instrument = ?) WHERE id_securitycurrency = ?", EQUITIES, DIRECT, id);
    addToWatchlist(id);
    jdbc.update("INSERT INTO security_fundamental (id_securitycurrency, metric, source, value, currency, fetched_time, "
        + "source_check, state) VALUES (?, 1, 1, 5, 'CHF', NOW(), 1, 1)", id);
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    assertThat(fundamentals.findScopeIds(EQUITIES, DIRECT, today)).contains(id);

    mark(id);

    assertThat(fundamentals.findScopeIds(EQUITIES, DIRECT, today)).doesNotContain(id);
    fundamentals.deleteOutOfScope(EQUITIES, DIRECT, today);
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM security_fundamental WHERE id_securitycurrency = ?",
        Integer.class, id)).isEqualTo(1);
  }

  @Test
  @DisplayName("An equity used only by a marked instrument is classified for a request of that instrument alone")
  void equityOfMarkedInstrument() {
    Integer id = createSecurity("CH9988772008");
    Integer issue = createIssue(id);
    assertThat(due(null)).containsExactly(issue);

    mark(id);

    assertThat(due(null)).isEmpty();
    assertThat(due(id)).containsExactly(issue);
    assertThat(due(createSecurity("CH9988772016"))).isEmpty();
  }

  @Test
  @DisplayName("An equity of a marked instrument stays due while another security or a fund uses it")
  void equityWithOtherUse() {
    Integer marked = createSecurity("CH9988772008");
    Integer other = createSecurity("CH9988772016");
    Integer issue = createIssue(marked);
    mark(marked);

    profile(other, issue);
    assertThat(due(null)).as("profile of an unmarked security").containsExactly(issue);

    jdbc.update("UPDATE security_sector_profile SET id_equity_issue = NULL WHERE id_securitycurrency = ?", other);
    assertThat(due(null)).isEmpty();
    jdbc.update("INSERT INTO fund_holding (id_securitycurrency, id_equity_issue, weight, gross_weight) "
        + "VALUES (?, ?, 0.1, 0.1)", other, issue);
    assertThat(due(null)).as("holding of a fund").containsExactly(issue);
  }

  private List<Integer> due(Integer idSelected) {
    return issues.findDueForClassification(DUE, SectorSource.MANUAL.getValue(), null, idSelected).stream()
        .map(row -> ((Number) row[0]).intValue()).toList();
  }

  private void addToWatchlist(Integer id) {
    jdbc.update("INSERT INTO tenant (tenant_name, create_id_user, tenant_kind_type, currency) "
        + "VALUES ('Marked scope', 0, 0, 'CHF')");
    Integer idTenant = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Integer.class);
    jdbc.update("INSERT INTO watchlist (id_tenant, name) VALUES (?, 'Marked scope')", idTenant);
    jdbc.update("INSERT INTO watchlist_sec_cur (id_watchlist, id_securitycurrency) VALUES (LAST_INSERT_ID(), ?)", id);
  }

  private void mark(Integer id) {
    jdbc.update("INSERT INTO bankrupt_security (id_securitycurrency, created_by, last_modified_by, version) "
        + "VALUES (?, 0, 0, 0)", id);
  }

  private Integer createIssue(Integer idSecuritycurrency) {
    var issue = new EquityIssue();
    issue.setIsin("CH9988772008");
    issue.setIdSecuritycurrency(idSecuritycurrency);
    issue.setClassifyDue(DUE);
    issue.setUpdatedTime(LocalDateTime.now());
    issue.setSectorCheck(SectorCheck.UNCHECKED);
    Integer id = issues.saveAndFlush(issue).getIdEquityIssue();
    profile(idSecuritycurrency, id);
    return id;
  }

  private void profile(Integer idSecuritycurrency, Integer idEquityIssue) {
    jdbc.update("""
        INSERT INTO security_sector_profile (id_securitycurrency, id_equity_issue, source, composition_kind,
          sector_assignment, quality, fetched_time, computed_time, content_hash)
          VALUES (?, ?, 4, 1, 1, 1, NOW(), NOW(), REPEAT('a', 64))""", idSecuritycurrency, idEquityIssue);
  }

  private Integer createSecurity(String isin) {
    var assetclass = em.createQuery("SELECT a FROM Assetclass a ORDER BY a.idAssetClass", Assetclass.class)
        .setMaxResults(1).getSingleResult();
    var exchange = em.createQuery("SELECT s FROM Stockexchange s ORDER BY s.idStockexchange", Stockexchange.class)
        .setMaxResults(1).getSingleResult();
    var security = new Security("Marked " + isin, "CHF", assetclass, exchange, LocalDate.of(2020, 1, 1),
        LocalDate.of(2070, 1, 1), null, "GTMARK", isin);
    security.setLeverageFactor(1);
    security.setCreatedBy(0);
    security.setIdConnectorDividend("gt.datafeed.yahoo");
    em.persist(security);
    em.flush();
    return security.getIdSecuritycurrency();
  }
}
