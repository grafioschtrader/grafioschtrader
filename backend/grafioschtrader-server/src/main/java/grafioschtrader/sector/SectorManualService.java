package grafioschtrader.sector;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;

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
import grafioschtrader.entities.EquityIssue;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.sector.SectorCalculation.Distribution;
import grafioschtrader.sector.SectorPublicationPolicy.Decision;
import grafioschtrader.types.CompanyKeyOrigin;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorOutcome;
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

  public SectorManualService(SectorAccessService access, SectorConfigService configuration,
      SecuritySectorProfileJpaRepository profiles, SectorProfileStore store, SectorProxyService proxies,
      EquityIssueService resolver, EquityObservationService classification, HoldingsFileImport files,
      DailyLimitService limits, UserJpaRepository users, EquityIssueJpaRepository issues) {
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
    String note = requireReason(reason);
    CompositionAnswer answer = files.parse(file);
    var rows = ((HoldingsContent) answer.content()).positions();
    String key = LimitKeyConfig.ENTITY_NAME_SECTOR_HOLDINGS_ROW;
    checkBudget(user, security, key, rows.size());
    SecuritySectorConfig config = editable(security, true);
    boolean privateFile = security.getIdTenantPrivate() != null;
    var mappings = resolver.resolveHoldings(SectorSource.HOLDINGS_FILE, rows, answer.asOfDate(), privateFile);
    Distribution distribution = SectorCalculator.calculate(answer, mappings, null).distribution();
    if (distribution == null) {
      throw new DataViolationException("sector.holdings.file", "gt.sector.file.total", null);
    }
    store.checkCapacity(security, distribution.holdings().size());
    publish(user, config, note, SectorSource.HOLDINGS_FILE, answer, distribution);
    if (privateFile) {
      limits.log(user.getIdUser(), key, OperationType.UPDATE, rows.size());
    }
  }

  /**
   * @param id      security receiving the distribution, including an owner's private direct investment
   * @param weights signed fractions of the whole instrument
   * @param reason  reason for the manual assignment
   */
  public void saveDistribution(Integer id, Map<EconomicSector, Double> weights, String reason) {
    User user = access.editor();
    Security security = access.lockForWrite(user, id);
    String note = requireReason(reason);
    Distribution distribution = SectorCalculator.manual(weights);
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
    if (security.isStockAndDirectInvestment() && (holdings || security.getIdTenantPrivate() == null)
        || security.isDerivedInstrument() || security.getLeverageFactor() != 1.0f
        || config.getIdProxySecuritycurrency() != null
        || holdings && config.getReplication() == Replication.SYNTHETIC) {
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
    validateComposition(security, config, profile.getSource() == SectorSource.HOLDINGS_FILE);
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
