package grafioschtrader.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.MigrationSections;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.SpecialInvestmentInstruments;

/**
 * On a new installation the first fundamental and sector loads run before the user has a watchlist. They must cover the
 * included securities nevertheless, while a database in use keeps its narrower scope. Everything is rolled back.
 */
@GTIntegrationTestContext
@Transactional
@TestPropertySource(properties = { "g.background.worker.enabled=false", "gt.startup.price.update.task=false" })
class FirstLoadScopeTest {

  private static final String MIGRATION = "src/main/resources/db/migration/V0_41_1__instrument_defect_cause.sql";
  private static final byte EQUITIES = AssetclassType.EQUITIES.getValue();
  private static final byte DIRECT = SpecialInvestmentInstruments.DIRECT_INVESTMENT.getValue();
  private static final byte INDEX = SpecialInvestmentInstruments.NON_INVESTABLE_INDICES.getValue();

  @Autowired
  private JdbcTemplate jdbc;
  @Autowired
  private SecurityFundamentalJpaRepository fundamentals;
  @Autowired
  private SecuritySectorConfigJpaRepository configs;

  private final LocalDate today = LocalDate.now(ZoneOffset.UTC);
  private Integer equity;
  private Integer other;
  private Integer index;

  @BeforeEach
  void newInstallation() {
    jdbc.update("DELETE FROM watchlist_sec_cur");
    // Detaching the transactions is quicker than deleting them with everything that refers to them.
    jdbc.update("SET STATEMENT check_constraint_checks = 0 FOR UPDATE transaction SET id_securitycurrency = NULL");
    jdbc.update("DELETE FROM security_sector_config");
    equity = createSecurity("First equity", DIRECT);
    other = createSecurity("Second equity", DIRECT);
    index = createSecurity("First index", INDEX);
  }

  @Test
  @DisplayName("The fundamental load covers every active equity until a security is in use")
  void fundamentalScope() {
    jdbc.update("INSERT INTO security_fundamental (id_securitycurrency, metric, source, value, currency, fetched_time, "
        + "source_check, state) VALUES (?, 1, 1, 5, 'CHF', NOW(), 1, 1)", other);
    assertThat(fundamentals.findScopeIds(EQUITIES, DIRECT, today)).contains(equity, other).doesNotContain(index);
    fundamentals.deleteOutOfScope(EQUITIES, DIRECT, today);
    assertThat(storedFundamentals(other)).isEqualTo(1);

    addToWatchlist(equity);

    assertThat(fundamentals.findScopeIds(EQUITIES, DIRECT, today)).containsExactly(equity);
    fundamentals.deleteOutOfScope(EQUITIES, DIRECT, today);
    assertThat(storedFundamentals(other)).isZero();
  }

  @Test
  @DisplayName("The migration requests the sectors of the included securities but not of an index")
  void sectorsOfNewInstallation() throws IOException {
    jdbc.execute(MigrationSections.read(MIGRATION, "sector_first_load"));
    List<Integer> requested = configs.findRequestedIds();
    assertThat(requested).contains(equity, other).doesNotContain(index);

    jdbc.execute(MigrationSections.read(MIGRATION, "sector_first_load"));
    assertThat(configs.findRequestedIds()).as("the script can run again").isEqualTo(requested);
  }

  @Test
  @DisplayName("The migration requests nothing where a security is already in a watchlist")
  void sectorsOfDatabaseInUse() throws IOException {
    addToWatchlist(equity);
    jdbc.execute(MigrationSections.read(MIGRATION, "sector_first_load"));
    assertThat(configs.findRequestedIds()).isEmpty();
  }

  private Integer storedFundamentals(Integer id) {
    return jdbc.queryForObject("SELECT COUNT(*) FROM security_fundamental WHERE id_securitycurrency = ?",
        Integer.class, id);
  }

  private void addToWatchlist(Integer id) {
    jdbc.update("INSERT INTO tenant (tenant_name, create_id_user, tenant_kind_type, currency) "
        + "VALUES ('First load scope', 0, 0, 'CHF')");
    Integer idTenant = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Integer.class);
    jdbc.update("INSERT INTO watchlist (id_tenant, name) VALUES (?, 'First load scope')", idTenant);
    jdbc.update("INSERT INTO watchlist_sec_cur (id_watchlist, id_securitycurrency) VALUES (LAST_INSERT_ID(), ?)", id);
  }

  private Integer createSecurity(String name, byte instrument) {
    jdbc.update("INSERT INTO securitycurrency (dtype, created_by, creation_time, last_modified_by, last_modified_time, "
        + "version, gt_net_lastprice_send, gt_net_historical_send) VALUES ('S', 0, NOW(), 0, NOW(), 0, 0, 0)");
    Integer id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Integer.class);
    jdbc.update("""
        INSERT INTO security (id_securitycurrency, name, currency, id_asset_class, id_stockexchange, active_from_date,
          active_to_date, dist_frequency, leverage_factor)
        SELECT ?, ?, 'CHF', (SELECT MIN(id_asset_class) FROM assetclass
          WHERE category_type = ? AND spec_invest_instrument = ?), MIN(id_stockexchange), '2020-01-01', '2070-01-01', 0,
          1
        FROM stockexchange""", id, name, EQUITIES, instrument);
    return id;
  }
}
