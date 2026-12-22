package grafioschtrader.sector;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipInputStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.Role;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.security.UserAuthentication;
import grafioschtrader.connector.sector.RawPosition;
import grafioschtrader.dto.sector.SectorAdminDto.MappingDto;
import grafioschtrader.dto.sector.SectorPanelRequest.CommodityWeightEntry;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityCommodityWeight;
import grafioschtrader.entities.SecuritySectorWeight;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.Watchlist;
import grafioschtrader.repository.SecurityCommodityWeightJpaRepository;
import grafioschtrader.repository.SecuritySectorConfigJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.repository.SecuritySectorWeightJpaRepository;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CommodityGroup;
import grafioschtrader.types.CommodityType;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorSleeve;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.TenantKindType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/** Stage 1 integration tests for commodity persistence, mapping separation, proxy rules, manual Pflege and export. */
@GTIntegrationTestContext
@TestPropertySource(properties = { "gt.use.sector=true", "gt.sector.sources=", "gt.sector.load.cron=-",
    "g.background.worker.enabled=false", "gt.startup.price.update.task=false" })
@Transactional
class CommoditySectorStage1IntegrationTest {

  private static final String HOLDINGS_HEADER = "as_of;isin;exchange;ticker;name;weight;asset_class;sector\n";

  @PersistenceContext
  private EntityManager em;
  @Autowired
  private EquityIssueService resolver;
  @Autowired
  private SectorAdminService admin;
  @Autowired
  private SectorConfigService configService;
  @Autowired
  private SectorManualService manualService;
  @Autowired
  private SectorPanelService panelService;
  @Autowired
  private SectorProxyService proxyService;
  @Autowired
  private SecuritySectorConfigJpaRepository configs;
  @Autowired
  private SecuritySectorProfileJpaRepository profiles;
  @Autowired
  private SecuritySectorWeightJpaRepository sectorWeights;
  @Autowired
  private SecurityCommodityWeightJpaRepository commodityWeights;
  @Autowired
  private TenantJpaRepository tenants;

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("L&G and Invesco equity holdings load cleanly while commodity seeds live in provider_value_map")
  void mappingSeparationProtectsEquityHoldingsAndSupportsCommodityAdmin() {
    User adminUser = createUser("CmdMapAdmin", true);
    login(adminUser);

    var landgRow = new RawPosition("CH0038863350", null, null, "Nestle", null, "Equity", "Consumer Staples", 100.0,
        "CH");
    SectorMappings landgEquity = resolver.resolveHoldings(SectorSource.LANDG, List.of(landgRow),
        LocalDate.of(2026, 3, 1), false);
    assertThat(landgEquity).isNotNull();

    var invescoRow = new RawPosition("CH0038863350", null, null, "Nestle", null, "Common Stock", "Consumer Staples",
        100.0, "CH");
    SectorMappings invescoEquity = resolver.resolveHoldings(SectorSource.INVESCO, List.of(invescoRow),
        LocalDate.of(2026, 3, 1), false);
    assertThat(invescoEquity).isNotNull();

    CommodityMappings landgCommodity = resolver.loadCommodityMappings(SectorSource.LANDG);
    assertThat(landgCommodity.group("Energy")).isEqualTo(CommodityGroup.ENERGY);
    assertThat(landgCommodity.type("  Copper (COMEX) ")).isEqualTo(CommodityType.COPPER);

    CommodityMappings invescoCommodity = resolver.loadCommodityMappings(SectorSource.INVESCO);
    assertThat(invescoCommodity.type("ICE Brent Crude Oil Future")).isEqualTo(CommodityType.BRENT_CRUDE);

    // Admin saves a commodity mapping with mixed case and extra spaces -> normalised key, null taxonomy.
    MappingDto saved = admin.saveMapping(new MappingDto(SectorSource.EXTRA_ETF, CommodityMappings.TYPE_DATASET,
        "  Feingold   Spot ", CommodityType.GOLD.name(), null));
    assertThat(saved.providerKey()).isEqualTo("feingold spot");
    assertThat(saved.taxonomy()).isNull();
    assertThat(resolver.loadCommodityMappings(SectorSource.EXTRA_ETF).type("Feingold Spot"))
        .isEqualTo(CommodityType.GOLD);

    // OTHER is rejected as a commodityType target.
    assertThatThrownBy(() -> admin.saveMapping(new MappingDto(SectorSource.EXTRA_ETF, CommodityMappings.TYPE_DATASET,
        "misc", CommodityType.OTHER.name(), null))).isInstanceOf(DataViolationException.class);
  }

  @Test
  @DisplayName("Commodity proxy chain derived -> CFD -> synthetic ETF resolves; low coverage and non-commodity targets fail")
  void commodityProxyChainAndSyntheticReplication() {
    User adminUser = createUser("CmdProxyAdmin", true);
    login(adminUser);

    Security synthGoldEtf = createSecurity(null, "Synthetic Gold Basket ETF", AssetclassType.COMMODITIES,
        SpecialInvestmentInstruments.ETF, null);
    manualService.saveCommodityDistribution(synthGoldEtf.getId(),
        List.of(new CommodityWeightEntry(CommodityGroup.PRECIOUS_METALS, CommodityType.GOLD, 0.7),
            new CommodityWeightEntry(CommodityGroup.PRECIOUS_METALS, CommodityType.SILVER, 0.3)),
        "Synthetic commodity ETF breakdown");
    configService.setReplication(synthGoldEtf.getId(), Replication.SYNTHETIC, null);
    em.flush();

    // Confirming SYNTHETIC on a COMMODITIES instrument keeps its published profile intact.
    assertThat(profiles.findById(synthGoldEtf.getId())).isPresent();
    assertThat(commodityWeights.findByIdSecuritycurrency(synthGoldEtf.getId())).hasSize(2);

    // CFD pointing to the synthetic commodity ETF, and derived commodity instrument pointing to the CFD.
    Security goldCfd = createSecurity(null, "Gold Spot CFD", AssetclassType.COMMODITIES,
        SpecialInvestmentInstruments.CFD, null);
    configService.setProxy(goldCfd.getId(), synthGoldEtf.getId());

    Security derivedGold = createSecurity(null, "Gold 100g CHF", AssetclassType.COMMODITIES,
        SpecialInvestmentInstruments.DIRECT_INVESTMENT, goldCfd.getId());
    configService.setProxy(derivedGold.getId(), goldCfd.getId());
    em.flush();
    em.clear();

    assertThat(commodityWeights.findByIdSecuritycurrency(derivedGold.getId()))
        .extracting(SecurityCommodityWeight::getCommodityType)
        .containsExactlyInAnyOrder(CommodityType.GOLD, CommodityType.SILVER);

    // Candidate picker for a commodity instrument lists synthGoldEtf, not low-coverage or equity targets.
    Security lowCoverageEtf = createSecurity(null, "Low Coverage Commodity ETF", AssetclassType.COMMODITIES,
        SpecialInvestmentInstruments.ETF, null);
    manualService.saveCommodityDistribution(lowCoverageEtf.getId(),
        List.of(new CommodityWeightEntry(CommodityGroup.PRECIOUS_METALS, CommodityType.GOLD, 0.4),
            new CommodityWeightEntry(CommodityGroup.UNCLASSIFIED, CommodityType.OTHER, 0.6)),
        "Only 40% economic coverage");

    Security equityEtf = createSecurity(null, "Physical Equity ETF", AssetclassType.EQUITIES,
        SpecialInvestmentInstruments.ETF, null);
    configService.setReplication(equityEtf.getId(), Replication.PHYSICAL, null);
    manualService.saveDistribution(equityEtf.getId(), Map.of(EconomicSector.TECHNOLOGY, 1.0), "Equity manual");

    Security otherCommodity = createSecurity(null, "Unmapped Commodity ETC", AssetclassType.COMMODITIES,
        SpecialInvestmentInstruments.ISSUER_RISK_PRODUCT, null);
    em.flush();

    var candidates = panelService.proxyCandidates(otherCommodity.getId(), "");
    assertThat(candidates).extracting(c -> c.idSecuritycurrency()).contains(synthGoldEtf.getId())
        .doesNotContain(lowCoverageEtf.getId(), equityEtf.getId(), goldCfd.getId(), derivedGold.getId());

    assertThatThrownBy(() -> configService.setProxy(otherCommodity.getId(), lowCoverageEtf.getId()))
        .isInstanceOf(DataViolationException.class);
    assertThatThrownBy(() -> configService.setProxy(otherCommodity.getId(), equityEtf.getId()))
        .isInstanceOf(DataViolationException.class);
  }

  @Test
  @DisplayName("COMMODITIES rejects holdings import and sector distribution; manual commodity distribution sets both weight tables")
  void manualCommodityDistributionAndPermissions() throws Exception {
    User adminUser = createUser("CmdManualAdmin", true);
    login(adminUser);

    Security commodityEtf = createSecurity(null, "Physical Gold ETF", AssetclassType.COMMODITIES,
        SpecialInvestmentInstruments.ETF, null);
    Security equityEtf = createSecurity(null, "Global Equity ETF", AssetclassType.EQUITIES,
        SpecialInvestmentInstruments.ETF, null);

    // Server-side rejection of non-commodity write paths for COMMODITIES.
    assertThatThrownBy(() -> manualService.importHoldings(commodityEtf.getId(),
        (HOLDINGS_HEADER + "2026-01-01;CH0038863350;;;Test;100;EQUITY;ENERGY\n").getBytes(UTF_8), "Attempt import"))
            .isInstanceOf(DataViolationException.class);
    assertThatThrownBy(() -> manualService.saveDistribution(commodityEtf.getId(),
        Map.of(EconomicSector.NON_EQUITY, 1.0), "Attempt sector dist")).isInstanceOf(DataViolationException.class);

    // Server-side rejection of commodity write path for EQUITIES.
    assertThatThrownBy(() -> manualService.saveCommodityDistribution(equityEtf.getId(),
        List.of(new CommodityWeightEntry(CommodityGroup.PRECIOUS_METALS, CommodityType.GOLD, 1.0)),
        "Wrong asset class")).isInstanceOf(DataViolationException.class);

    // Panel permissions for COMMODITIES vs EQUITIES.
    var commodityPanelBefore = panelService.load(commodityEtf.getId());
    assertThat(commodityPanelBefore.permissions().editCommodityDistribution()).isTrue();
    assertThat(commodityPanelBefore.permissions().distribution()).isFalse();
    assertThat(commodityPanelBefore.permissions().holdingsFile()).isFalse();

    var equityPanel = panelService.load(equityEtf.getId());
    assertThat(equityPanel.permissions().editCommodityDistribution()).isFalse();
    assertThat(equityPanel.permissions().distribution()).isTrue();

    // Save manual commodity distribution and verify both weight tables + panel DTO.
    manualService.saveCommodityDistribution(commodityEtf.getId(),
        List.of(new CommodityWeightEntry(CommodityGroup.PRECIOUS_METALS, CommodityType.GOLD, 0.85),
            new CommodityWeightEntry(CommodityGroup.PRECIOUS_METALS, CommodityType.OTHER, 0.15)),
        "Gold bullion with small silver allocation");
    em.flush();
    em.clear();

    assertThat(sectorWeights.findByIdSecuritycurrency(commodityEtf.getId())).singleElement().satisfies(w -> {
      assertThat(w.getSleeve()).isEqualTo(SectorSleeve.HELD);
      assertThat(w.getSector()).isEqualTo(EconomicSector.NON_EQUITY);
      assertThat(w.getWeight()).isEqualTo(1.0);
    });
    var panelAfter = panelService.load(commodityEtf.getId());
    assertThat(panelAfter.commodityWeights()).hasSize(2);
    assertThat(panelAfter.commodityWeights().get(0).commodityType()).isEqualTo(CommodityType.GOLD);
    assertThat(panelAfter.commodityWeights().get(1).commodityType()).isEqualTo(CommodityType.OTHER);

    // Unlinked commodity CFD without proxy gets proxyFallback (UNCLASSIFIED in both weight tables).
    Security orphanCfd = createSecurity(null, "Orphan Commodity CFD", AssetclassType.COMMODITIES,
        SpecialInvestmentInstruments.CFD, null);
    em.flush();
    proxyService.publishDecision(orphanCfd, configService.configure(orphanCfd, null));
    em.flush();
    em.clear();
    assertThat(sectorWeights.findByIdSecuritycurrency(orphanCfd.getId())).singleElement()
        .extracting(SecuritySectorWeight::getSector).isEqualTo(EconomicSector.UNCLASSIFIED);
    assertThat(commodityWeights.findByIdSecuritycurrency(orphanCfd.getId())).singleElement()
        .extracting(SecurityCommodityWeight::getCommodityGroup).isEqualTo(CommodityGroup.UNCLASSIFIED);
  }

  @Test
  @DisplayName("Export includes security_commodity_weight and restoreDefaults commodity seeds; deletion cascades")
  void exportAndDeletePrivateCommodityProfile() throws Exception {
    User user = createUser("CmdExportUser", false);
    login(user);

    Security privateGold = createSecurity(user, "Private Physical Gold", AssetclassType.COMMODITIES,
        SpecialInvestmentInstruments.DIRECT_INVESTMENT, null);
    var watchlist = new Watchlist(user.getIdTenant(), "Commodity Watchlist");
    watchlist.setSecuritycurrencyList(List.of(privateGold));
    em.persist(watchlist);
    manualService.saveCommodityDistribution(privateGold.getId(),
        List.of(new CommodityWeightEntry(CommodityGroup.PRECIOUS_METALS, CommodityType.GOLD, 1.0)), "Private gold bar");
    em.flush();
    em.clear();

    var response = new MockHttpServletResponse();
    tenants.getExportPersonalDataAsZip(response);
    Map<String, String> files = new HashMap<>();
    try (var zip = new ZipInputStream(new ByteArrayInputStream(response.getContentAsByteArray()))) {
      for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
        files.put(entry.getName(), new String(zip.readAllBytes(), UTF_8));
      }
    }
    String dataSql = files.get("gt_data.sql");
    assertThat(dataSql).contains("INSERT INTO `security_commodity_weight`");
    // restoreDefaults must include commodity seeds from V0_41_0.
    assertThat(dataSql).contains("'commodityGroup'", "'commodityType'", "'ice brent crude oil future'",
        "'precious metals, gold'");

    tenants.deleteMyDataAndUserAccount();
    em.flush();
    em.clear();
    assertThat(commodityWeights.findByIdSecuritycurrency(privateGold.getId())).isEmpty();
  }

  private User createUser(String name, boolean administrator) {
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

  private Security createSecurity(User owner, String name, AssetclassType category,
      SpecialInvestmentInstruments instrument, Integer derivedLinkId) {
    Assetclass assetclass = em
        .createQuery("SELECT a FROM Assetclass a WHERE a.categoryType = :cat AND a.specialInvestmentInstrument = :inst",
            Assetclass.class)
        .setParameter("cat", category.getValue()).setParameter("inst", instrument.getValue()).setMaxResults(1)
        .getResultStream().findFirst().orElseGet(() -> {
          var created = new Assetclass(category, "Test " + category + " " + instrument, instrument,
              grafiosch.types.Language.ENGLISH);
          created.getSubCategoryNLS().addText(grafiosch.types.Language.GERMAN.getKey(),
              "Test " + category + " " + instrument);
          em.persist(created);
          em.flush();
          return created;
        });
    var exchange = em.createQuery("SELECT e FROM Stockexchange e", grafioschtrader.entities.Stockexchange.class)
        .setMaxResults(1).getSingleResult();
    var security = new Security(name, "CHF", assetclass, exchange, LocalDate.of(2020, 1, 1), LocalDate.of(2099, 12, 31),
        grafioschtrader.types.DistributionFrequency.DF_NONE, null, null);
    security.setLeverageFactor(1.0f);
    if (owner != null) {
      security.setIdTenantPrivate(owner.getIdTenant());
    }
    if (derivedLinkId != null) {
      security.setIdLinkSecuritycurrency(derivedLinkId);
      security.setFormulaPrices("o");
    }
    em.persist(security);
    em.flush();
    configs.flush();
    return security;
  }
}
