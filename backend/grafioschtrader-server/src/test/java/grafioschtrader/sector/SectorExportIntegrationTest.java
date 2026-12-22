package grafioschtrader.sector;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.zip.ZipInputStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.Role;
import grafiosch.entities.User;
import grafiosch.security.UserAuthentication;
import grafiosch.types.Language;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.TradingPlatformPlan;
import grafioschtrader.entities.Transaction;
import grafioschtrader.entities.Watchlist;
import grafioschtrader.reports.SectorAllocationReport;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.sector.SectorCalculation.WeightKey;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CompanyKeyOrigin;
import grafioschtrader.types.CountryKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorAssignment;
import grafioschtrader.types.SectorSleeve;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/** A shared issue, two different private files and a public decision by the user whose account is deleted. */
@GTIntegrationTestContext
@TestPropertySource(properties = { "gt.use.sector=true", "gt.sector.sources=", "gt.sector.load.cron=-",
    "g.background.worker.enabled=false", "gt.startup.price.update.task=false" })
@Transactional
class SectorExportIntegrationTest {
  private static final String HEADER = "as_of;isin;exchange;ticker;name;weight;asset_class;sector\n";
  private static final LocalDate DAY = LocalDate.of(2024, 1, 4);

  @PersistenceContext
  private EntityManager em;
  @Autowired
  private JdbcTemplate jdbc;
  @Autowired
  private Environment environment;
  @Autowired
  private EquityIssueJpaRepository issues;
  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private TenantJpaRepository tenants;
  @Autowired
  private TransactionJpaRepository transactions;
  @Autowired
  private SectorConfigService config;
  @Autowired
  private SectorManualService manual;
  @Autowired
  private SectorAdminService admin;
  @Autowired
  private CompanyKeyService companies;
  @Autowired
  private SectorAllocationReport reports;

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("A private import and account deletion leave another tenant's allocation, conflicts and restore intact")
  void restorePrivateAndSharedPositions() throws Exception {
    User a = owner("SectorA", true);
    User b = owner("SectorB", false);
    login(a);
    var shared = publicReference();
    var outside = fund(null, "Outside watchlist");
    config.setReplication(outside.getId(), Replication.PHYSICAL, null);
    manual.saveDistribution(outside.getId(), Map.of(EconomicSector.ENERGY, 1.0), "Outside distribution");

    login(b);
    var scope = preparePortfolio(b, shared, outside);
    var expected = reports.getAllocation(null, DAY, false, false);
    assertThat(expected.rows()).hasSize(2);
    assertThat(expected.rows().stream().filter(r -> r.sector() == EconomicSector.TECHNOLOGY).findFirst().orElseThrow()
        .amount()).isEqualTo(40.0);
    var conflicts = admin.conflicts();
    var before = export().get("gt_data.sql");

    login(a);
    var privateA = fund(a, "A fund");
    manual.importHoldings(privateA.getId(), (HEADER + """
        2025-01-02;CH0038863350;;;Private A;20;EQUITY;ENERGY
        2025-01-02;CH0000000114;;;Private A;20;EQUITY;ENERGY
        2025-01-02;CH0000000122;;;Private A;20;EQUITY;ENERGY
        2025-01-02;CH0000000130;;;Private A;20;EQUITY;ENERGY
        2025-01-02;CH0000000148;;;Private A;20;EQUITY;ENERGY
        """).getBytes(UTF_8), "A file");
    var proxyA = fund(a, "A proxy");
    config.setProxy(proxyA.getId(), shared.getId());
    reload();
    assertThat(admin.conflicts()).isEqualTo(conflicts);
    assertThat(count("security_sector_attempt", proxyA.getId())).isPositive();
    login(b);
    assertThat(reports.getAllocation(null, DAY, false, false)).isEqualTo(expected);
    var archive = export();
    assertThat(archive.get("gt_data.sql")).doesNotContain("Private A", "A file", "CH0000000122", "CH0000000130",
        "CH0000000148", "Outside distribution", "INSERT INTO `security_sector_attempt`",
        "INSERT INTO `equity_issue_observation`");
    assertThat(sectorInserts(archive.get("gt_data.sql"))).isEqualTo(sectorInserts(before));
    restore(archive, b, scope);

    login(a);
    // These two decisions must survive even when the last fund holding their issue disappears.
    manual.saveIssueSector(issues.findByIsin("CH0000000130").orElseThrow().getIdEquityIssue(), EconomicSector.UTILITIES,
        "Manual sector");
    var company = issues.findByIsin("CH0000000148").orElseThrow();
    company.setCompanyKey("KEEP");
    company.setCompanyKeyOrigin(CompanyKeyOrigin.MANUAL);
    reload();
    tenants.deleteMyDataAndUserAccount();
    reload();
    assertDeletion(privateA.getId(), proxyA.getId(), shared.getId());
    login(b);
    assertThat(reports.getAllocation(null, DAY, false, false)).isEqualTo(expected);
    assertThat(sectorInserts(export().get("gt_data.sql"))).isEqualTo(sectorInserts(before));
  }

  /**
   * The compositions of the automatic fund stay local, but the decisions about its issues and issuers travel. A
   * decision about an issue that no security of the exporting tenant refers to does not.
   */
  @Test
  @DisplayName("Manual decisions on equity issues and bond issuers travel without the automatic compositions")
  void exportManualIssueDecisions() throws Exception {
    User a = owner("SectorC", true);
    User b = owner("SectorD", false);
    login(a);
    var share = securities.findByIsinAndCurrency("CH0038863350", "CHF");
    manual.saveEquitySector(share.getId(), EconomicSector.CONSUMER_DEFENSIVE, "Share decision");
    var bond = securities.findByIsinAndCurrency("CH0353945394", "CHF");
    manual.setBondIssuer(bond.getId(), null, "Alpine Example");
    var automatic = security(null, "Automatic fund", AssetclassType.MULTI_ASSET, SpecialInvestmentInstruments.ETF);
    manual.importHoldings(automatic.getId(), (HEADER + """
        2025-01-02;CH0000000114;XSWX;DECIDED;Decided;40;EQUITY;ENERGY
        2025-01-02;CH0000000122;;;Undecided;20;EQUITY;ENERGY
        2025-01-02;;;;Summit Example 2% 2030;20;BOND;TECHNOLOGY
        2025-01-02;;;;Valley Example 2% 2030;20;BOND;TECHNOLOGY
        """).getBytes(UTF_8), "Automatic");
    var imported = security(null, "Imported bonds", AssetclassType.FIXED_INCOME, SpecialInvestmentInstruments.ETF);
    manual.importHoldings(imported.getId(), (HEADER + """
        2025-01-02;;;;Basin Example 2% 2030;100;BOND;TECHNOLOGY
        """).getBytes(UTF_8), "Imported");
    var outside = fund(null, "Outside fund");
    manual.importHoldings(outside.getId(), (HEADER + """
        2025-01-02;CH0000000148;;;Outside;100;EQUITY;ENERGY
        """).getBytes(UTF_8), "Outside");
    em.flush();
    companies.saveCompanyKey(issues.findByIsin("CH0000000114").orElseThrow().getIdEquityIssue(), "GROUP", false,
        "Same company");
    companies.saveCompanyKey(issues.findByIsin("CH0000000148").orElseThrow().getIdEquityIssue(), "OUT", false,
        "Outside decision");
    companies.saveBondCompanyKey(issuerOf("Summit%"), "SUMMIT", false, "Same issuer");
    var watchlist = new Watchlist(b.getIdTenant(), "Decisions");
    watchlist.setSecuritycurrencyList(List.of(share, bond, automatic, imported));
    em.persist(watchlist);
    em.flush();
    jdbc.update("UPDATE security_sector_profile SET source=?, manual_id_user=NULL, manual_reason=NULL "
        + "WHERE id_securitycurrency=?", SectorSource.ISHARES.getValue(), automatic.getId());
    jdbc.update("UPDATE equity_issue SET country_code='CH', country_kind=? WHERE isin='CH0038863350'",
        CountryKind.LOCATION_OF_RISK.getValue());
    em.clear();

    login(b);
    restore(export(), restored -> {
      assertThat(restored.queryForList("SELECT isin FROM equity_issue", String.class))
          .containsExactlyInAnyOrder("CH0038863350", "CH0000000114");
      assertThat(restored.queryForObject("SELECT sector FROM equity_issue WHERE isin='CH0038863350'", Byte.class))
          .isEqualTo(EconomicSector.CONSUMER_DEFENSIVE.getValue());
      assertThat(restored.queryForObject("SELECT country_kind FROM equity_issue WHERE isin='CH0038863350'", Byte.class))
          .isEqualTo(CountryKind.LOCATION_OF_RISK.getValue());
      assertThat(
          restored.queryForObject("SELECT company_key FROM equity_issue WHERE isin='CH0000000114'", String.class))
              .isEqualTo("GROUP");
      assertThat(restored.queryForList("SELECT symbol FROM equity_issue_listing", String.class)).contains("DECIDED");
      assertThat(restored.queryForList("SELECT id_securitycurrency FROM security_sector_profile", Integer.class))
          .containsExactly(imported.getId());
      assertThat(restored.queryForList("SELECT name FROM bond_issuer", String.class))
          .containsExactlyInAnyOrder("Alpine Example", "Summit Example 2% 2030", "Basin Example 2% 2030");
      assertThat(restored.queryForList("""
          SELECT i.name FROM fund_bond_holding h JOIN bond_issuer i USING (id_bond_issuer)""", String.class))
          .containsExactly("Basin Example 2% 2030");
      assertThat(restored.queryForObject("""
          SELECT i.name FROM security_sector_config c JOIN bond_issuer i USING (id_bond_issuer)
          WHERE c.id_securitycurrency=?""", String.class, bond.getId())).isEqualTo("Alpine Example");
    });
  }

  private Integer issuerOf(String name) {
    return jdbc.queryForObject("SELECT id_bond_issuer FROM bond_issuer WHERE name LIKE ?", Integer.class, name);
  }

  private Security publicReference() {
    var share = securities.findByIsinAndCurrency("CH0038863350", "CHF");
    manual.saveEquitySector(share.getId(), EconomicSector.CONSUMER_DEFENSIVE, "Shared decision");
    var shared = fund(null, "Public reference");
    config.setReplication(shared.getId(), Replication.PHYSICAL, null);
    manual.importHoldings(shared.getId(), (HEADER + """
        2025-01-02;CH0038863350;XSWX;EXPORT1;Public;70;EQUITY;CONSUMER_DEFENSIVE
        2025-01-02;;XSWX;EXPORT2;Listing;30;EQUITY;ENERGY
        """).getBytes(UTF_8), "Public file");
    return shared;
  }

  private record ExportScope(int fund, int distribution, int multiSleeve, int bond, int shared, int proxy,
      int omitted) {
  }

  private ExportScope preparePortfolio(User b, Security shared, Security outside) throws Exception {
    var watchlist = new Watchlist(b.getIdTenant(), "Shared");
    watchlist.setSecuritycurrencyList(List.of(shared));
    em.persist(watchlist);
    var privateB = fund(b, "B fund");
    buy(b, privateB);
    manual.importHoldings(privateB.getId(), (HEADER + """
        2025-01-02;CH0038863350;;;Private B;60;EQUITY;TECHNOLOGY
        2025-01-02;CH0000000114;;;B's \\test Zürich;40;EQUITY;TECHNOLOGY
        """).getBytes(UTF_8), "B file");
    var distribution = fund(b, "B allocation");
    manual.saveDistribution(distribution.getId(), Map.of(EconomicSector.UTILITIES, 1.0), "B manual");
    var multiSleeve = security(b, "B multi sleeve", AssetclassType.MULTI_ASSET, SpecialInvestmentInstruments.ETF);
    manual.saveSleeveDistribution(multiSleeve.getId(),
        Map.of(new WeightKey(SectorSleeve.EQUITIES, EconomicSector.TECHNOLOGY), 0.6,
            new WeightKey(SectorSleeve.FIXED_INCOME, EconomicSector.TECHNOLOGY), 0.4),
        "B multi sleeve");
    var bond = security(b, "B direct bond", AssetclassType.FIXED_INCOME,
        SpecialInvestmentInstruments.DIRECT_INVESTMENT);
    manual.saveDistribution(bond.getId(), Map.of(EconomicSector.SOVEREIGN, 1.0), "B sovereign");
    var proxy = fund(b, "B proxy");
    config.setProxy(proxy.getId(), shared.getId());
    var omitted = fund(b, "B other proxy");
    config.setProxy(omitted.getId(), outside.getId());
    reload();
    return new ExportScope(privateB.getId(), distribution.getId(), multiSleeve.getId(), bond.getId(), shared.getId(),
        proxy.getId(), omitted.getId());
  }

  private void assertDeletion(int privateA, int proxyA, int shared) {
    for (String table : List.of("security", "securitycurrency", "security_sector_config", "security_sector_profile",
        "security_sector_weight", "fund_holding", "security_sector_attempt")) {
      assertThat(count(table, privateA) + count(table, proxyA)).as(table).isZero();
    }
    assertThat(
        jdbc.queryForList("SELECT isin FROM equity_issue WHERE isin IN ('CH0000000114','CH0000000122')", String.class))
            .containsExactly("CH0000000114");
    assertThat(jdbc.queryForObject(
        "SELECT sector FROM equity_issue WHERE isin='CH0038863350' AND manual_id_user IS NULL", Byte.class))
            .isEqualTo(EconomicSector.CONSUMER_DEFENSIVE.getValue());
    assertThat(jdbc.queryForObject("""
        SELECT COUNT(*) FROM security_sector_config c JOIN security_sector_profile p USING (id_securitycurrency)
        WHERE c.id_securitycurrency=? AND c.id_user IS NULL AND p.manual_id_user IS NULL""", Integer.class, shared))
        .isOne();
    var manualIssue = issues.findByIsin("CH0000000130").orElseThrow();
    assertThat(manualIssue.getSector()).isEqualTo(EconomicSector.UTILITIES);
    assertThat(manualIssue.getManualIdUser()).isNull();
    assertThat(issues.findByIsin("CH0000000148").orElseThrow().getCompanyKey()).isEqualTo("KEEP");
  }

  private User owner(String name, boolean administrator) {
    var tenant = new Tenant(name, "CHF", 0, TenantKindType.MAIN, false);
    em.persist(tenant);
    var user = new User(name + "@test.local", "unused", name, "en", 0);
    user.setIdTenant(tenant.getId());
    var role = em.createQuery("SELECT r FROM Role r WHERE r.rolename = :name", Role.class)
        .setParameter("name", administrator ? Role.ROLE_ADMIN : Role.ROLE_USER).getSingleResult();
    user.setRoles(List.of(role));
    em.persist(user);
    em.flush();
    return user;
  }

  private static void login(User user) {
    SecurityContextHolder.getContext().setAuthentication(new UserAuthentication(user));
  }

  private Security fund(User owner, String name) {
    var template = securities.findByIsinAndCurrency("CH0237935652", "CHF");
    var fund = new Security(name, "CHF", template.getAssetClass(), template.getStockexchange(),
        template.getActiveFromDate(), template.getActiveToDate(), null, null, null);
    fund.setIdTenantPrivate(owner == null ? null : owner.getIdTenant());
    fund.setLeverageFactor(1f);
    em.persist(fund);
    return fund;
  }

  private Security security(User owner, String name, AssetclassType category, SpecialInvestmentInstruments instrument) {
    var template = securities.findByIsinAndCurrency("CH0237935652", "CHF");
    List<Assetclass> existing = em
        .createQuery("SELECT a FROM Assetclass a WHERE a.categoryType = :cat AND a.specialInvestmentInstrument = :si",
            Assetclass.class)
        .setParameter("cat", category.getValue()).setParameter("si", instrument.getValue()).setMaxResults(1)
        .getResultList();
    Assetclass assetclass;
    if (existing.isEmpty()) {
      assetclass = new Assetclass(category, instrument, "Export " + category.name(), "Export " + category.name());
      em.persist(assetclass);
    } else {
      assetclass = existing.getFirst();
    }
    var created = new Security(name, "CHF", assetclass, template.getStockexchange(), template.getActiveFromDate(),
        template.getActiveToDate(), null, null, null);
    created.setIdTenantPrivate(owner == null ? null : owner.getIdTenant());
    created.setLeverageFactor(1f);
    em.persist(created);
    return created;
  }

  private void buy(User user, Security fund) throws Exception {
    Integer id = user.getIdTenant();
    var portfolio = new Portfolio(id, "Sector export", "CHF");
    em.persist(portfolio);
    var cash = new Cashaccount("CHF", 0.0, "CHF", portfolio);
    cash.setIdTenant(id);
    em.persist(cash);
    var plan = new TradingPlatformPlan();
    plan.setPlatformPlanNameByLanguage("Sector export", Language.ENGLISH);
    plan.setPlatformPlanNameByLanguage("Sektorexport", Language.GERMAN);
    em.persist(plan);
    var depot = new Securityaccount("Depot", portfolio);
    depot.setIdTenant(id);
    depot.setTradingPlatformPlan(plan);
    em.persist(depot);
    em.persist(new Historyquote(fund.getId(), HistoryquoteCreateType.CONNECTOR_CREATED, DAY, 100.0));
    var deposit = new Transaction(cash, 100.0, TransactionType.DEPOSIT, DAY.minusDays(1).atTime(8, 0));
    deposit.setIdTenant(id);
    transactions.saveOnlyAttributes(deposit, null, null);
    var trade = new Transaction(depot.getId(), cash, fund, -100.0, 1.0, 100.0, TransactionType.ACCUMULATE, 0.0, 0.0,
        null, DAY.atTime(10, 0), null, null, null, false);
    trade.setIdTenant(id);
    transactions.saveOnlyAttributes(trade, null, null);
  }

  private void reload() {
    em.flush();
    em.clear();
  }

  private int count(String table, int id) {
    return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE id_securitycurrency=?", Integer.class, id);
  }

  private Map<String, String> export() throws Exception {
    var response = new MockHttpServletResponse();
    tenants.getExportPersonalDataAsZip(response);
    Map<String, String> scripts = new HashMap<>();
    try (var zip = new ZipInputStream(new ByteArrayInputStream(response.getContentAsByteArray()))) {
      for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
        scripts.put(entry.getName(), new String(zip.readAllBytes(), UTF_8));
      }
    }
    return scripts;
  }

  private static List<String> sectorInserts(String sql) {
    return Arrays.stream(sql.split(";\n"))
        .filter(line -> line.startsWith("INSERT INTO `security_sector_") || line.startsWith("INSERT INTO `equity_issue")
            || line.startsWith("INSERT INTO `fund_holding`") || line.startsWith("INSERT INTO `bond_issuer`")
            || line.startsWith("INSERT INTO `fund_bond_holding`"))
        .toList();
  }

  /**
   * Restore the complete data script in a separate MariaDB session. Temporary tables shadow the test fixtures and
   * disappear on close. Use the actual table definitions from the ZIP, omitting the foreign keys MariaDB does not
   * support on temporary tables. The same keys are checked explicitly after the import.
   */
  private void restore(Map<String, String> archive, Consumer<JdbcTemplate> assertions) throws Exception {
    try (var target = new SingleConnectionDataSource(environment.getRequiredProperty("spring.datasource.url"),
        environment.getRequiredProperty("spring.datasource.username"),
        environment.getRequiredProperty("spring.datasource.password"), true)) {
      target.setAutoCommit(false);
      var restored = new JdbcTemplate(target);
      assertThat(restored.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("grafioschtrader_t");
      createEmptyTables(restored, archive);
      ScriptUtils.executeSqlScript(target.getConnection(),
          new ByteArrayResource(archive.get("gt_data.sql").getBytes(UTF_8)));
      assertions.accept(restored);
      assertReferences(restored);
    }
  }

  private void restore(Map<String, String> archive, User user, ExportScope scope) throws Exception {
    restore(archive, restored -> {
      assertThat(restored.queryForObject("""
          SELECT COUNT(*) FROM country_market_class WHERE last_modified_by IS NULL""", Integer.class)).isEqualTo(89);
      assertThat(restored.queryForObject("""
          SELECT COUNT(*) FROM provider_value_map WHERE dataset='exchange' AND provider_key='XSWX' AND source=8""",
          Integer.class)).isOne();
      assertThat(restored.queryForObject("""
          SELECT COUNT(*) FROM entity_limit WHERE entity_name IN ('SectorHoldingsRow','SecuritySectorProfile')""",
          Integer.class)).isEqualTo(2);
      assertThat(restored.queryForList("SELECT id_securitycurrency FROM security_sector_profile", Integer.class))
          .containsExactlyInAnyOrder(scope.fund(), scope.distribution(), scope.multiSleeve(), scope.bond(),
              scope.shared());
      assertThat(
          restored.queryForObject("SELECT manual_id_user FROM security_sector_profile WHERE id_securitycurrency=?",
              Integer.class, scope.fund())).isEqualTo(user.getIdUser());
      assertThat(restored.queryForObject(
          "SELECT id_proxy_securitycurrency FROM security_sector_config WHERE id_securitycurrency=?", Integer.class,
          scope.proxy())).isEqualTo(scope.shared());
      assertThat(restored.queryForObject(
          "SELECT id_proxy_securitycurrency FROM security_sector_config WHERE id_securitycurrency=?", Integer.class,
          scope.omitted())).isNull();
      assertThat(restored.queryForList("""
          SELECT h.file_name FROM fund_holding h JOIN equity_issue i USING (id_equity_issue)
          WHERE h.id_securitycurrency=? AND i.isin='CH0000000114'""", String.class, scope.fund()))
          .containsExactly("B's \\test Zürich");
      assertThat(restored.queryForList("SELECT symbol FROM equity_issue_listing", String.class)).contains("EXPORT1",
          "EXPORT2");
      assertThat(restored.queryForObject("""
          SELECT weight FROM security_sector_weight WHERE id_securitycurrency=? AND sleeve=? AND sector=?""",
          Double.class, scope.fund(), SectorSleeve.EQUITIES.getValue(), EconomicSector.TECHNOLOGY.getValue()))
              .isEqualTo(0.4);
      assertThat(restored.queryForObject("""
          SELECT weight FROM security_sector_weight WHERE id_securitycurrency=? AND sleeve=? AND sector=?""",
          Double.class, scope.multiSleeve(), SectorSleeve.EQUITIES.getValue(), EconomicSector.TECHNOLOGY.getValue()))
              .isEqualTo(0.6);
      assertThat(restored.queryForObject("""
          SELECT weight FROM security_sector_weight WHERE id_securitycurrency=? AND sleeve=? AND sector=?""",
          Double.class, scope.multiSleeve(), SectorSleeve.FIXED_INCOME.getValue(),
          EconomicSector.TECHNOLOGY.getValue())).isEqualTo(0.4);
      assertThat(restored.queryForObject("""
          SELECT sector_assignment FROM security_sector_weight WHERE id_securitycurrency=? AND sleeve=? AND sector=?""",
          Byte.class, scope.bond(), SectorSleeve.HELD.getValue(), EconomicSector.SOVEREIGN.getValue()))
              .isEqualTo(SectorAssignment.MANUAL.getValue());
    });
  }

  @Test
  @DisplayName("Replaying the sector migration script a second time is idempotent")
  void replayMigrationIsIdempotent() throws Exception {
    String script = new String(
        new ClassPathResource("db/migration/test/V28__sector_classification.sql").getInputStream().readAllBytes(),
        UTF_8);
    try (
        var target = new SingleConnectionDataSource(environment.getRequiredProperty("spring.datasource.url"),
            environment.getRequiredProperty("spring.datasource.username"),
            environment.getRequiredProperty("spring.datasource.password"), true);
        var statement = target.getConnection().createStatement()) {
      for (String sql : splitMigrationStatements(script)) {
        statement.execute(sql);
      }
      var check = new JdbcTemplate(target);
      assertThat(check.queryForObject("""
          SELECT target FROM provider_value_map WHERE source=7 AND dataset='sectors' AND provider_key='Government'""",
          String.class)).isEqualTo("SOVEREIGN");
      assertThat(check.queryForObject("""
          SELECT target FROM provider_value_map WHERE source=8 AND dataset='sector' AND provider_key='SOVEREIGN'""",
          String.class)).isEqualTo("SOVEREIGN");
      assertThat(check.queryForObject("""
          SELECT target FROM provider_value_map WHERE source=4 AND dataset='country' AND provider_key='Turkey'""",
          String.class)).isEqualTo("TR");
      assertThat(check.queryForObject("""
          SELECT target FROM provider_value_map WHERE source=4 AND dataset='bondSector' AND provider_key='Agency'""",
          String.class)).isEqualTo("GOVERNMENT_RELATED");
      assertThat(check.queryForObject(
          """
              SELECT target FROM provider_value_map WHERE source=4 AND dataset='bondSector' AND provider_key='Corporates'""",
          String.class)).isEqualTo("CORPORATE_UNSPECIFIED");
    }
  }

  private static List<String> splitMigrationStatements(String script) {
    List<String> result = new java.util.ArrayList<>();
    String delimiter = ";";
    StringBuilder buffer = new StringBuilder();
    for (String line : script.split("\\R")) {
      String trimmed = line.trim();
      if (trimmed.isEmpty() || trimmed.startsWith("--")) {
        continue;
      }
      if (trimmed.toUpperCase(java.util.Locale.ROOT).startsWith("DELIMITER ")) {
        delimiter = trimmed.substring("DELIMITER ".length()).trim();
        continue;
      }
      buffer.append(line).append('\n');
      String current = buffer.toString().stripTrailing();
      if (current.endsWith(delimiter)) {
        String sql = current.substring(0, current.length() - delimiter.length()).trim();
        if (!sql.isEmpty()) {
          result.add(sql);
        }
        buffer.setLength(0);
      }
    }
    String tail = buffer.toString().trim();
    if (!tail.isEmpty()) {
      result.add(tail);
    }
    return result;
  }

  private static void createEmptyTables(JdbcTemplate restored, Map<String, String> archive) {
    // Use the dump's SQL mode for table definitions with legacy zero-date defaults.
    restored.execute("SET @old_mode=@@sql_mode, sql_mode='NO_AUTO_VALUE_ON_ZERO'");
    var tables = new HashSet<String>();
    var definitions = Pattern.compile("(?ms)^CREATE TABLE `(\\w+)` \\(.*?^\\) ENGINE=.*?;")
        .matcher(archive.get("gt_ddl.sql"));
    while (definitions.find()) {
      String sql = definitions.group().replaceFirst("CREATE TABLE", "CREATE TEMPORARY TABLE")
          .replaceAll(",\\R  CONSTRAINT `[^`]+` FOREIGN KEY [^\\r\\n]+?(?=,?\\R)", "");
      restored.execute(sql);
      tables.add(definitions.group(1));
    }
    restored.execute("SET sql_mode=@old_mode");
    var inserts = Pattern.compile("(?m)^INSERT (?:IGNORE )?INTO `?(\\w+)").matcher(archive.get("gt_data.sql"));
    while (inserts.find()) {
      assertThat(tables).contains(inserts.group(1));
    }
  }

  /** The dump disables FK checks, so validate every sector foreign key against the restored parents explicitly. */
  private void assertReferences(JdbcTemplate restored) {
    var keys = jdbc.queryForList("""
        SELECT table_name, column_name, referenced_table_name, referenced_column_name
        FROM information_schema.key_column_usage WHERE table_schema = DATABASE() AND referenced_table_name IS NOT NULL
        AND (table_name LIKE 'security_sector_%' OR table_name LIKE 'equity_issue%'
        OR table_name IN ('fund_holding', 'fund_bond_holding'))""");
    assertThat(keys).isNotEmpty();
    for (var key : keys) {
      String orphans = """
          SELECT COUNT(*) FROM %1$s c LEFT JOIN %3$s p ON c.%2$s=p.%4$s
          WHERE c.%2$s IS NOT NULL AND p.%4$s IS NULL""".formatted(key.get("table_name"), key.get("column_name"),
          key.get("referenced_table_name"), key.get("referenced_column_name"));
      assertThat(restored.queryForObject(orphans, Integer.class)).as(orphans).isZero();
    }
  }
}
