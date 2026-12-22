package grafioschtrader.sector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.connector.sector.ClassificationAnswer;
import grafioschtrader.connector.sector.RawPosition;
import grafioschtrader.entities.EquityIssue;
import grafioschtrader.entities.EquityIssueObservation;
import grafioschtrader.entities.FundHolding;
import grafioschtrader.entities.ProviderValueMap;
import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.EquityIssueListingJpaRepository;
import grafioschtrader.repository.EquityIssueObservationJpaRepository;
import grafioschtrader.repository.FundHoldingJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.CompanyKeyOrigin;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.CountryKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.SectorAssignment;
import grafioschtrader.types.SectorCheck;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorQuality;
import grafioschtrader.types.SectorSource;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/** Two synthetic exchange listings of the same issue, initially supplied without an ISIN. */
@GTIntegrationTestContext
@Transactional
class EquityIssueServiceTest {

  private static final String ISIN = "CH0012032048";
  private static final LocalDate AS_OF = LocalDate.of(2026, 1, 12);

  @Autowired
  private EquityIssueService resolver;
  @Autowired
  private EquityObservationService classification;
  @Autowired
  private EquityIssueJpaRepository issues;
  @Autowired
  private EquityIssueListingJpaRepository listings;
  @Autowired
  private EquityIssueObservationJpaRepository observations;
  @Autowired
  private FundHoldingJpaRepository holdings;
  @Autowired
  private SecuritySectorProfileJpaRepository profiles;
  @PersistenceContext
  private EntityManager em;

  @ParameterizedTest
  @ValueSource(booleans = { true, false })
  @DisplayName("Files with and without ISINs converge on one identity even after repeating the first file")
  void importFilesInEitherOrder(boolean isinFirst) {
    importFile(isinFirst);
    reload();
    List<Integer> ids = importFile(!isinFirst);
    reload();
    Integer issue = issues.findByIsin(ISIN).orElseThrow().getIdEquityIssue();
    assertThat(ids).containsExactly(issue, issue);
    assertThat(importFile(isinFirst)).containsExactly(issue, issue);
    reload();
    assertThat(listings.findByIdEquityIssue(issue)).hasSize(2);
    assertThat(observations.findByIdEquityIssue(issue)).hasSize(1);
  }

  private List<Integer> importFile(boolean identified) {
    String isin = identified ? ISIN : null;
    List<RawPosition> rows = List.of(
        new RawPosition(isin, "SIX Swiss Exchange", "TEST.A", "Example", null, "Equity", "Health Care", 0.7, null),
        new RawPosition(isin, "NASDAQ", "TEST.B", "Example", null, "Equity", "Health Care", 0.3, null));
    SectorMappings mappings = resolver.resolveHoldings(SectorSource.ISHARES, rows, AS_OF, false);
    return rows.stream().map(row -> mappings.issues().get(row).idEquityIssue()).toList();
  }

  @Test
  @DisplayName("After an ISIN change the listing is blocked and the file row is identified by its new ISIN")
  void isinChangeResolvesByIsin() {
    // Telecom Italia: Borsa Italiana TIT moved from IT0003497168 to IT0005712671
    Integer old = resolveTit("IT0003497168");
    reload();
    Integer changed = resolveTit("IT0005712671");
    reload();

    assertThat(changed).isNotNull().isNotEqualTo(old);
    assertThat(issues.findById(changed).orElseThrow().getIsin()).isEqualTo("IT0005712671");
    assertThat(issues.findById(old).orElseThrow().getIsin()).isEqualTo("IT0003497168");
    assertThat(listings.findByIdEquityIssue(old)).singleElement().satisfies(listing -> {
      assertThat(listing.getMic() + ":" + listing.getSymbol()).isEqualTo("XMIL:TIT");
      assertThat(listing.isBlocked()).isTrue();
    });
    assertThat(listings.findByIdEquityIssue(changed)).isEmpty();
    // A repeated file finds the new issue again, a row without ISIN cannot be identified by the blocked listing
    assertThat(resolveTit("IT0005712671")).isEqualTo(changed);
    assertThat(resolveTit(null)).isNull();
  }

  private Integer resolveTit(String isin) {
    RawPosition row = new RawPosition(isin, "Borsa Italiana", "TIT", "Telecom Italia", null, "Equity", "Communication",
        1.0, null);
    var issue = resolver.resolveHoldings(SectorSource.ISHARES, List.of(row), AS_OF, false).issues().get(row);
    return issue == null ? null : issue.idEquityIssue();
  }

  @ParameterizedTest
  @ValueSource(booleans = { true, false })
  @DisplayName("The same ISIN merges both listings, positions and observations in either import order")
  void mergeAndReimport(boolean swissFirst) {
    Integer first = resolve(swissFirst, null);
    Integer second = resolve(!swissFirst, null);
    assertThat(first).isNotEqualTo(second);
    Integer fund = createFund(first, second);
    assertThat(resolve(swissFirst, ISIN)).isEqualTo(first);
    assertThat(resolve(!swissFirst, ISIN)).isEqualTo(first);
    reload();

    assertThat(resolve(swissFirst, null)).isEqualTo(first);
    assertThat(resolve(!swissFirst, null)).isEqualTo(first);
    reload();
    assertThat(issues.findById(second)).isEmpty();
    EquityIssue merged = issues.findByIsin(ISIN).orElseThrow();
    assertThat(merged.getIdEquityIssue()).isEqualTo(first);
    assertThat(merged.getSector()).isEqualTo(EconomicSector.HEALTH_CARE);
    assertThat(listings.findByIdEquityIssue(first)).extracting(l -> l.getMic() + ":" + l.getSymbol())
        .containsExactlyInAnyOrder("XSWX:TEST.A", "XNAS:TEST.B");
    assertThat(observations.findByIdEquityIssue(first)).extracting(EquityIssueObservation::getSource)
        .containsExactlyInAnyOrder(SectorSource.ISHARES, SectorSource.HOLDINGS_FILE);
    assertThat(profiles.findById(fund).orElseThrow().isRecomputePending()).isTrue();
    assertThat(holdings.findByIdSecuritycurrency(fund)).singleElement().satisfies(holding -> {
      assertThat(holding.getIdEquityIssue()).isEqualTo(first);
      assertThat(holding.getWeight()).isCloseTo(0.4, within(1e-12));
      assertThat(holding.getGrossWeight()).isCloseTo(0.6, within(1e-12));
    });

    // A newly mapped issuer key competes with the observation retained from the other listing.
    ProviderValueMap mapping = new ProviderValueMap();
    mapping.setSource(SectorSource.ISHARES);
    mapping.setDataset("sector");
    mapping.setProviderKey("Test sector");
    mapping.setTarget(EconomicSector.ENERGY.name());
    classification.saveMapping(mapping);
    reload();
    EquityIssue remapped = issues.findById(first).orElseThrow();
    assertThat(remapped.getSector()).isEqualTo(EconomicSector.ENERGY);
    assertThat(remapped.getSectorCheck()).isEqualTo(SectorCheck.CONFLICT);
  }

  @ParameterizedTest
  @ValueSource(booleans = { true, false })
  @DisplayName("Conflicting manual sectors or company keys block the merge until one decision is withdrawn")
  void manualConflict(boolean sectors) {
    Integer first = resolve(true, ISIN);
    Integer second = resolve(false, null);
    EquityIssue target = issues.findById(first).orElseThrow();
    EquityIssue source = issues.findById(second).orElseThrow();
    if (sectors) {
      target.setSectorSource(SectorSource.MANUAL);
      target.setSector(EconomicSector.ENERGY);
      source.setSectorSource(SectorSource.MANUAL);
      source.setSector(EconomicSector.UTILITIES);
    } else {
      target.setCompanyKeyOrigin(CompanyKeyOrigin.MANUAL_SPLIT);
      source.setCompanyKeyOrigin(CompanyKeyOrigin.MANUAL);
      source.setCompanyKey("COMPANY");
    }
    Integer fund = createFund(first, second);
    assertThat(resolve(false, ISIN)).isNull();
    reload();
    target = issues.findById(first).orElseThrow();
    assertThat(target.isMergeBlocked()).isTrue();
    assertThat(issues.findById(second).orElseThrow().isMergeBlocked()).isTrue();
    assertThat(holdings.findByIdSecuritycurrency(fund)).hasSize(2);
    assertThat(listings.findByIdEquityIssue(second)).hasSize(1);

    if (sectors) {
      target.setSectorSource(null);
      target.setSector(null);
    } else {
      target.setCompanyKeyOrigin(null);
    }
    assertThat(resolve(false, ISIN)).isEqualTo(first);
    reload();
    EquityIssue retained = issues.findById(first).orElseThrow();
    assertThat(retained.isMergeBlocked()).isFalse();
    assertThat(issues.findById(second)).isEmpty();
    if (sectors) {
      assertThat(retained.getSector()).isEqualTo(EconomicSector.UTILITIES);
      assertThat(retained.getSectorSource()).isEqualTo(SectorSource.MANUAL);
    } else {
      assertThat(retained.getCompanyKey()).isEqualTo("COMPANY");
      assertThat(retained.getCompanyKeyOrigin()).isEqualTo(CompanyKeyOrigin.MANUAL);
    }
  }

  @Test
  @DisplayName("An issuer file's location of risk yields to Yahoo's issuer country; an unknown name awaits a mapping")
  void countryKinds() {
    RawPosition row = new RawPosition(ISIN, "SIX Swiss Exchange", "TEST.A", "Example", "South Korea", "Equity",
        "Health Care", 0.5, null);
    Integer id = resolver.resolveHoldings(SectorSource.ISHARES, List.of(row), AS_OF, false).issues().get(row)
        .idEquityIssue();
    reload();
    EquityIssue issue = issues.findById(id).orElseThrow();
    assertThat(issue.getCountryCode()).isEqualTo("KR");
    assertThat(issue.getCountryKind()).isEqualTo(CountryKind.LOCATION_OF_RISK);

    // Yahoo ranks below iShares for sectors, but it names the issuer's country.
    classification.record(issue, SectorSource.YAHOO,
        new ClassificationAnswer(SectorOutcome.VALID, "sector", null, null, "Switzerland", AS_OF, null, 200),
        CountryKind.ISSUER);
    classification.select(issue);
    reload();
    issue = issues.findById(id).orElseThrow();
    assertThat(issue.getCountryCode()).isEqualTo("CH");
    assertThat(issue.getCountrySource()).isEqualTo(SectorSource.YAHOO);
    assertThat(issue.getCountryKind()).isEqualTo(CountryKind.ISSUER);

    RawPosition unknown = new RawPosition("CH0012005267", "NASDAQ", "TESTC", "Example C", "Testland", "Equity",
        "Health Care", 0.2, null);
    Integer other = resolver.resolveHoldings(SectorSource.ISHARES, List.of(unknown), AS_OF, false).issues().get(unknown)
        .idEquityIssue();
    reload();
    assertThat(issues.findById(other).orElseThrow().getCountryCode()).isNull();
    assertThat(observations.findUnmappedCountries()).extracting(EquityIssueObservation::getCountryKey)
        .contains("Testland");
    ProviderValueMap mapping = new ProviderValueMap();
    mapping.setSource(SectorSource.ISHARES);
    mapping.setDataset(EquityObservationService.COUNTRY);
    mapping.setProviderKey("Testland");
    mapping.setTarget("DE");
    classification.saveMapping(mapping);
    reload();
    EquityIssue mapped = issues.findById(other).orElseThrow();
    assertThat(mapped.getCountryCode()).isEqualTo("DE");
    assertThat(mapped.getCountryKind()).isEqualTo(CountryKind.LOCATION_OF_RISK);
    assertThat(observations.findUnmappedCountries()).extracting(EquityIssueObservation::getCountryKey)
        .doesNotContain("Testland");
  }

  private Integer resolve(boolean swiss, String isin) {
    RawPosition row = swiss
        ? new RawPosition(isin, "SIX Swiss Exchange", "test/a", "Example", null, "Equity", "Test sector", 0.5, null)
        : new RawPosition(isin, "XNAS", "Test-B", "Example", null, "EQUITY", "HEALTH_CARE", -0.1, null);
    SectorSource source = swiss ? SectorSource.ISHARES : SectorSource.HOLDINGS_FILE;
    var result = resolver.resolveHoldings(source, List.of(row), AS_OF, false).issues().get(row);
    return result == null ? null : result.idEquityIssue();
  }

  private Integer createFund(Integer first, Integer second) {
    Integer fund = em.createQuery("SELECT MIN(s.idSecuritycurrency) FROM Security s", Integer.class).getSingleResult();
    SecuritySectorProfile profile = new SecuritySectorProfile();
    profile.setIdSecuritycurrency(fund);
    profile.setCompositionKind(CompositionKind.HOLDINGS);
    profile.setSource(SectorSource.HOLDINGS_FILE);
    profile.setSectorAssignment(SectorAssignment.CANONICAL);
    profile.setQuality(SectorQuality.PARTIAL);
    profile.setContentHash("a".repeat(64));
    profile.setFetchedTime(LocalDateTime.of(2026, 1, 14, 10, 0));
    profile.setComputedTime(profile.getFetchedTime());
    profiles.saveAndFlush(profile);
    addHolding(fund, first, 0.5);
    addHolding(fund, second, -0.1);
    holdings.flush();
    return fund;
  }

  private void addHolding(Integer fund, Integer issue, double weight) {
    FundHolding holding = new FundHolding();
    holding.setIdSecuritycurrency(fund);
    holding.setIdEquityIssue(issue);
    holding.setWeight(weight);
    holding.setGrossWeight(Math.abs(weight));
    holdings.save(holding);
  }

  private void reload() {
    em.flush();
    em.clear();
  }
}
