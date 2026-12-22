package grafioschtrader.sector;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.UserAccessHelper;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.repository.UserJpaRepository;
import grafiosch.service.DailyLimitService;
import grafiosch.types.OperationType;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.connector.sector.CompositionAnswer;
import grafioschtrader.connector.sector.HoldingsContent;
import grafioschtrader.connector.sector.HoldingsFileImport;
import grafioschtrader.dto.sector.SectorPanelRequest.CommodityWeightEntry;
import grafioschtrader.dto.sector.SectorPanelRequest.WeightEntry;
import grafioschtrader.entities.EquityIssue;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.sector.SectorCalculation.Distribution;
import grafioschtrader.sector.SectorCalculation.WeightKey;
import grafioschtrader.sector.SectorPublicationPolicy.Decision;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CompanyKeyOrigin;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSleeve;
import grafioschtrader.types.SectorSource;

/** Publishes authorised manual changes together with their holdings, dependent copies and daily counters. */
@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class SectorManualService {
  private final SectorAccessService access;
  private final SectorConfigService configuration;
  private final SecuritySectorProfileJpaRepository profiles;
  private final SectorProfileStore store;
  private final SectorProxyService proxies;
  private final EquityIssueService resolver;
  private final EquityObservationService classification;
  private final HoldingsFileImport files;
  private final DailyLimitService limits;
  private final UserJpaRepository users;
  private final EquityIssueJpaRepository issues;
  private final BondIssuerService bonds;

  public SectorManualService(SectorAccessService access, SectorConfigService configuration,
      SecuritySectorProfileJpaRepository profiles, SectorProfileStore store, SectorProxyService proxies,
      EquityIssueService resolver, EquityObservationService classification, HoldingsFileImport files,
      DailyLimitService limits, UserJpaRepository users, EquityIssueJpaRepository issues, BondIssuerService bonds) {
    this.bonds = bonds;
    this.access = access;
    this.configuration = configuration;
    this.profiles = profiles;
    this.store = store;
    this.proxies = proxies;
    this.resolver = resolver;
    this.classification = classification;
    this.files = files;
    this.limits = limits;
    this.users = users;
    this.issues = issues;
  }

  /**
   * Replaces a fund's composition. Count every input row even when duplicate positions share one holding.
   *
   * @param id     security receiving the new holdings
   * @param file   UTF-8 holdings file
   * @param reason reason for the manual import
   */
  public void importHoldings(Integer id, byte[] file, String reason) {
    User user = access.editor();
    Security security = access.lockForWrite(user, id);
    if (security.getAssetClass().getCategoryType() == AssetclassType.COMMODITIES) {
      throw new DataViolationException("id.securitycurrency", "gt.sector.unsupported", null);
    }
    String note = requireReason(reason);
    CompositionAnswer answer = files.parse(file);
    var rows = ((HoldingsContent) answer.content()).positions();
    String key = LimitKeyConfig.ENTITY_NAME_SECTOR_HOLDINGS_ROW;
    checkBudget(user, security, key, rows.size());
    SecuritySectorConfig config = editable(security, true);
    boolean privateFile = security.getIdTenantPrivate() != null;
    var mappings = resolver.resolveHoldings(SectorSource.HOLDINGS_FILE, rows, answer.asOfDate(), privateFile);
    SectorCalculation calculation = SectorPublicationPolicy
        .assess(SectorCalculator.calculate(answer, mappings, null, security.getAssetClass().getCategoryType()));
    Distribution distribution = calculation.distribution();
    if (distribution == null) {
      throw new DataViolationException("sector.holdings.file",
          calculation.outcome() == SectorOutcome.INSUFFICIENT ? "gt.sector.file.insufficient" : "gt.sector.file.total",
          null);
    }
    store.checkCapacity(security, distribution.holdings().size() + distribution.bondHoldings().size());
    publish(user, config, note, SectorSource.HOLDINGS_FILE, answer, distribution);
    if (privateFile) {
      limits.log(user.getIdUser(), key, OperationType.UPDATE, rows.size());
    }
  }

  /**
   * Changes the issuer of a direct bond without replacing its sector distribution. A private decision shares the daily
   * budget of a manual distribution.
   *
   * @param id           security the caller may edit
   * @param idBondIssuer existing issuer, or null to enter a name or withdraw the choice
   * @param name         issuer name, or null to use the id or withdraw the choice
   */
  public void setBondIssuer(Integer id, Integer idBondIssuer, String name) {
    User user = access.editor();
    Security security = access.lockForWrite(user, id);
    String key = SecuritySectorProfile.class.getSimpleName();
    checkBudget(user, security, key, 1);
    SecuritySectorConfig config = configuration.configure(security, null);
    bonds.choose(security, config, idBondIssuer, name);
    config.setIdUser(user.getIdUser());
    config.setUpdatedTime(LocalDateTime.now(ZoneOffset.UTC));
    if (security.getIdTenantPrivate() != null) {
      limits.log(user.getIdUser(), key, OperationType.UPDATE, 1);
    }
  }

  /**
   * Saves an unsplit manual distribution in {@link SectorSleeve#HELD}.
   *
   * @param id      security receiving the distribution, including a direct bond or an owner's private direct investment
   * @param weights signed fractions of the whole instrument
   * @param reason  reason for the manual assignment
   */
  public void saveDistribution(Integer id, Map<EconomicSector, Double> weights, String reason) {
    if (weights == null) {
      throw new DataViolationException("sector.weights", "gt.sector.distribution", null);
    }
    Map<WeightKey, Double> bySleeve = new TreeMap<>();
    for (var entry : weights.entrySet()) {
      if (entry.getKey() == null) {
        throw new DataViolationException("sector.weights", "gt.sector.distribution", null);
      }
      bySleeve.put(new WeightKey(SectorSleeve.HELD, entry.getKey()), entry.getValue());
    }
    saveSleeveDistribution(id, bySleeve, reason);
  }

  /**
   * Saves a manual distribution from either sleeve-keyed entries or an unsplit sector map in {@link SectorSleeve#HELD}.
   *
   * @param id      security receiving the distribution
   * @param entries sleeve-keyed entries, or null/empty when {@code weights} supplies an unsplit distribution
   * @param weights sector-only weights in {@link SectorSleeve#HELD}, or null/empty when {@code entries} is supplied
   * @param reason  reason for the manual assignment
   */
  public void saveDistribution(Integer id, List<WeightEntry> entries, Map<EconomicSector, Double> weights,
      String reason) {
    boolean hasEntries = entries != null && !entries.isEmpty();
    boolean hasWeights = weights != null && !weights.isEmpty();
    if (hasEntries && hasWeights) {
      throw new DataViolationException("sector.weights", "gt.sector.distribution", null);
    }
    if (!hasEntries) {
      saveDistribution(id, weights, reason);
      return;
    }
    Map<WeightKey, Double> bySleeve = new TreeMap<>();
    for (WeightEntry entry : entries) {
      if (entry == null || entry.sector() == null || entry.weight() == null || !Double.isFinite(entry.weight())) {
        throw new DataViolationException("sector.weights", "gt.sector.distribution", null);
      }
      WeightKey key = new WeightKey(entry.sleeve() == null ? SectorSleeve.HELD : entry.sleeve(), entry.sector());
      if (bySleeve.put(key, entry.weight()) != null) {
        throw new DataViolationException("sector.weights", "gt.sector.distribution", null);
      }
    }
    saveSleeveDistribution(id, bySleeve, reason);
  }

  /**
   * Saves a manual distribution keyed by sleeve and sector. Direct bonds accept only a single allowed sector with
   * weight 1 in {@link SectorSleeve#HELD}.
   *
   * @param id      security receiving the distribution
   * @param weights signed fractions of the whole instrument keyed by sleeve and sector
   * @param reason  reason for the manual assignment
   */
  public void saveSleeveDistribution(Integer id, Map<WeightKey, Double> weights, String reason) {
    User user = access.editor();
    Security security = access.lockForWrite(user, id);
    if (security.getAssetClass().getCategoryType() == AssetclassType.COMMODITIES) {
      throw new DataViolationException("id.securitycurrency", "gt.sector.unsupported", null);
    }
    String note = requireReason(reason);
    if (security.isBondDirectInvestment()) {
      validateDirectBond(security, weights);
    }
    Distribution distribution = SectorCalculator.manual(weights, security.getAssetClass().getCategoryType());
    if (distribution == null) {
      throw new DataViolationException("sector.weights", "gt.sector.distribution", null);
    }
    String key = SecuritySectorProfile.class.getSimpleName();
    checkBudget(user, security, key, 1);
    publish(user, editable(security, false), note, SectorSource.MANUAL, localAnswer(), distribution);
    if (security.getIdTenantPrivate() != null) {
      limits.log(user.getIdUser(), key, OperationType.UPDATE, 1);
    }
  }

  /**
   * Saves a manual commodity distribution for a {@link AssetclassType#COMMODITIES} instrument, writing both
   * {@code security_commodity_weight} and {@code security_sector_weight} {@code (HELD, NON_EQUITY, 1.0, 1.0)}
   * atomically and propagating the update to dependent commodity proxies.
   *
   * @param id      commodity security receiving the manual distribution
   * @param entries signed fractions keyed by commodity group and type
   * @param reason  reason for the manual assignment
   */
  public void saveCommodityDistribution(Integer id, List<CommodityWeightEntry> entries, String reason) {
    User user = access.editor();
    Security security = access.lockForWrite(user, id);
    String note = requireReason(reason);
    SecuritySectorConfig config = configuration.configure(security, null);
    validateCommodityComposition(security, config);
    Distribution distribution = CommodityCalculator.manual(entries);
    if (distribution == null) {
      throw new DataViolationException("commodity.weights", "gt.sector.commodity.distribution", null);
    }
    String key = SecuritySectorProfile.class.getSimpleName();
    checkBudget(user, security, key, 1);
    publish(user, config, note, SectorSource.MANUAL, localAnswer(), distribution);
    if (security.getIdTenantPrivate() != null) {
      limits.log(user.getIdUser(), key, OperationType.UPDATE, 1);
    }
  }

  private static void validateDirectBond(Security security, Map<WeightKey, Double> weights) {
    if (weights == null || weights.size() != 1) {
      throw new DataViolationException("sector.weights", "gt.sector.distribution", null);
    }
    var entry = weights.entrySet().iterator().next();
    WeightKey key = entry.getKey();
    Double weight = entry.getValue();
    if (key == null || key.sleeve() != SectorSleeve.HELD || key.sector() == null || weight == null
        || !Double.isFinite(weight) || Math.abs(weight - 1.0) > 1e-9) {
      throw new DataViolationException("sector.weights", "gt.sector.distribution", null);
    }
    EconomicSector sector = key.sector();
    boolean allowed = sector.macroGroup() != null || sector == EconomicSector.CORPORATE_UNSPECIFIED
        || security.getAssetClass().getCategoryType() == AssetclassType.FIXED_INCOME
            && (sector == EconomicSector.SOVEREIGN || sector == EconomicSector.GOVERNMENT_RELATED);
    if (!allowed) {
      throw new DataViolationException("economic.sector", "gt.sector.unsupported", null);
    }
  }

  private void checkBudget(User user, Security security, String key, int count) {
    if (security.getIdTenantPrivate() != null) {
      // The first daily counter row may not exist yet. Serialise even two uploads for different funds.
      users.lockById(user.getIdUser()).orElseThrow();
      limits.check(user, key, count);
    }
  }

  private SecuritySectorConfig editable(Security security, boolean holdings) {
    SecuritySectorConfig config = configuration.configure(security, null);
    validateComposition(security, config, holdings);
    return config;
  }

  private void validateComposition(Security security, SecuritySectorConfig config, boolean holdings) {
    if (security.getAssetClass().getCategoryType() == AssetclassType.COMMODITIES
        || security.isStockAndDirectInvestment() && (holdings || security.getIdTenantPrivate() == null)
        || holdings && security.isBondDirectInvestment() || security.isDerivedInstrument()
        || security.isMarginInstrument() || security.getLeverageFactor() != 1.0f
        || config.getIdProxySecuritycurrency() != null
        || holdings && config.getReplication() == Replication.SYNTHETIC) {
      throw new DataViolationException("id.securitycurrency", "gt.sector.unsupported", null);
    }
  }

  private void validateCommodityComposition(Security security, SecuritySectorConfig config) {
    if (security.getAssetClass().getCategoryType() != AssetclassType.COMMODITIES || security.isDerivedInstrument()
        || security.isMarginInstrument() || security.getLeverageFactor() != 1.0f
        || config.getIdProxySecuritycurrency() != null) {
      throw new DataViolationException("id.securitycurrency", "gt.sector.unsupported", null);
    }
  }

  private void publish(User user, SecuritySectorConfig config, String reason, SectorSource source,
      CompositionAnswer answer, Distribution distribution) {
    Integer id = config.getIdSecuritycurrency();
    SecuritySectorProfile profile = store.forUpdate(id);
    profile.setManualIdUser(user.getIdUser());
    profile.setManualReason(reason);
    store.publish(profile, Decision.REPLACE, source, answer, LocalDateTime.now(ZoneOffset.UTC), distribution, null);
    config.setNeedsConfirmation(false);
    config.setRefreshRequestedTime(null);
    proxies.propagate(id);
  }

  /**
   * Confirms an existing manual composition after a change of identity without changing its author or effective date.
   *
   * @param id instrument whose holdings or manual distribution still apply
   */
  public void confirmManualProfile(Integer id) {
    User user = access.editor();
    Security security = access.lockForWrite(user, id);
    SecuritySectorConfig config = configuration.configure(security, null);
    var profile = profiles.findForUpdate(id).orElse(null);
    if (!SectorPublicationPolicy.protectedProfile(profile)) {
      throw new DataViolationException("id.securitycurrency", "gt.sector.unsupported", null);
    }
    if (profile.getSource() == SectorSource.MANUAL
        && security.getAssetClass().getCategoryType() == AssetclassType.COMMODITIES) {
      validateCommodityComposition(security, config);
    } else {
      validateComposition(security, config, profile.getSource() == SectorSource.HOLDINGS_FILE);
    }
    config.setNeedsConfirmation(false);
    config.setRefreshRequestedTime(null);
    config.setIdUser(user.getIdUser());
    config.setUpdatedTime(LocalDateTime.now(ZoneOffset.UTC));
    proxies.propagate(id);
  }

  /**
   * @param id instrument whose manual distribution or imported file is withdrawn
   */
  public void removeManualProfile(Integer id) {
    User user = access.editor();
    Security security = access.lockForWrite(user, id);
    SecuritySectorConfig config = configuration.configure(security, null);
    var profile = profiles.findForUpdate(id).orElse(null);
    if (SectorPublicationPolicy.protectedProfile(profile)) {
      profiles.delete(profile);
      proxies.invalidate(id);
      resolver.deleteUnreferenced();
      configuration.requestRefresh(config, user);
    }
  }

  /**
   * Sets the shared classification of a public direct equity and updates funds and other listings immediately.
   *
   * @param id     public direct investment
   * @param sector canonical sector or null to restore selection from observations
   * @param reason reason for the correction
   */
  public void saveEquitySector(Integer id, EconomicSector sector, String reason) {
    User user = access.editor();
    Security security = access.lockForWrite(user, id);
    String note = requireReason(reason);
    if (!security.isStockAndDirectInvestment() || security.getIdTenantPrivate() != null
        || sector != null && sector.macroGroup() == null) {
      throw new DataViolationException("economic.sector", "gt.sector.unsupported", null);
    }
    SecuritySectorConfig config = configuration.configure(security, null);
    if (SectorPublicationPolicy.protectedProfile(profiles.findForUpdate(id).orElse(null))) {
      throw new DataViolationException("economic.sector", "gt.sector.profile.protected", null);
    }
    var issue = resolver.resolveDirect(security);
    if (issue == null || SectorProxyService.needsProxy(security, config)) {
      throw new DataViolationException("id.securitycurrency", "gt.sector.unsupported", null);
    }
    Integer issueId = applyIssueSector(user, issue, sector, note);
    store.publish(store.forUpdate(id), Decision.REPLACE, SectorSource.DERIVED, localAnswer(),
        LocalDateTime.now(ZoneOffset.UTC), SectorCalculator.direct(issue.getSector()), issueId);
    config.setRefreshRequestedTime(null);
    proxies.propagate(id);
    recomputeDependents(issueId);
  }

  /**
   * Confirms or corrects the canonical sector of an equity issue from the conflict list, also for an issue that no GT
   * security represents. Funds holding the issue, its direct listing and their proxies are recalculated at once.
   *
   * @param idEquityIssue issue with conflicting or blocked classification
   * @param sector        canonical sector, or null to return to the selection from the observations
   * @param reason        reason for the decision
   */
  public void saveIssueSector(Integer idEquityIssue, EconomicSector sector, String reason) {
    User user = access.editor();
    if (!UserAccessHelper.isAdmin(user)) {
      throw new AccessDeniedException("Only an administrator decides the canonical sector");
    }
    String note = requireReason(reason);
    if (sector != null && sector.macroGroup() == null) {
      throw new DataViolationException("economic.sector", "gt.sector.unsupported", null);
    }
    EquityIssue issue = issues.findForUpdate(idEquityIssue).orElseThrow();
    recomputeDependents(applyIssueSector(user, issue, sector, note));
  }

  private Integer applyIssueSector(User user, EquityIssue issue, EconomicSector sector, String note) {
    issue.setSector(sector);
    issue.setSectorSource(sector == null ? null : SectorSource.MANUAL);
    issue.setSectorAsOf(null);
    // The reason column is shared with a manual company key, which keeps its reason when the sector is withdrawn.
    boolean manualCompany = issue.getCompanyKeyOrigin() == CompanyKeyOrigin.MANUAL
        || issue.getCompanyKeyOrigin() == CompanyKeyOrigin.MANUAL_SPLIT;
    if (sector != null || !manualCompany) {
      issue.setManualIdUser(sector == null ? null : user.getIdUser());
      issue.setManualReason(sector == null ? null : note);
    }
    classification.select(issue);
    Integer issueId = issue.getIdEquityIssue();
    classification.markDependentProfiles(issueId);
    return issueId;
  }

  /** Recalculates the funds, direct listings and proxies that the resolver marked for the issue. */
  void recomputeDependents(Integer issueId) {
    for (var profile : profiles.findByIssueOrHolding(issueId)) {
      if (profile.isRecomputePending() && profile.getIdCompositionSecuritycurrency() == null) {
        store.recompute(profile.getIdSecuritycurrency());
        proxies.propagate(profile.getIdSecuritycurrency());
      }
    }
  }

  static String requireReason(String reason) {
    if (reason == null || reason.isBlank() || reason.strip().length() > 255) {
      throw new DataViolationException("manual.reason", "gt.sector.reason", null);
    }
    return reason.strip();
  }

  private static CompositionAnswer localAnswer() {
    return new CompositionAnswer(SectorOutcome.VALID, null, null, null, true, null, null, Replication.UNKNOWN, null,
        null, null, 0);
  }
}
