package grafioschtrader.sector;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.UserAccessHelper;
import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.ProgressStateType;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.config.FeatureConfig;
import grafioschtrader.connector.sector.EquityIdentifiers;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityDerivedLink;
import grafioschtrader.entities.SecuritySectorAttempt;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.SecurityDerivedLinkJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritySectorAttemptJpaRepository;
import grafioschtrader.repository.SecuritySectorConfigJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.repository.StockexchangeJpaRepository;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.DecisionOrigin;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.TaskTypeExtended;
import jakarta.persistence.EntityManager;

/** Keeps sector data tied to its instrument and takes a detached snapshot before a connector is called. */
@Service
@Transactional
public class SectorConfigService {
  private final FeatureConfig features;
  private final SecurityJpaRepository securities;
  private final StockexchangeJpaRepository exchanges;
  private final SecurityDerivedLinkJpaRepository links;
  private final SecuritySectorConfigJpaRepository configs;
  private final SecuritySectorProfileJpaRepository profiles;
  private final SecuritySectorAttemptJpaRepository attempts;
  private final EquityIssueJpaRepository issues;
  private final EquityIssueService resolver;
  private final BondIssuerService bonds;
  private final SectorProxyService proxies;
  private final SectorAccessService access;
  private final TaskDataChangeJpaRepository tasks;
  private final EntityManager entityManager;

  public SectorConfigService(FeatureConfig features, SecurityJpaRepository securities,
      StockexchangeJpaRepository exchanges, SecurityDerivedLinkJpaRepository links,
      SecuritySectorConfigJpaRepository configs, SecuritySectorProfileJpaRepository profiles,
      SecuritySectorAttemptJpaRepository attempts, EquityIssueJpaRepository issues, EquityIssueService resolver,
      SectorProxyService proxies, SectorAccessService access, TaskDataChangeJpaRepository tasks,
      EntityManager entityManager, BondIssuerService bonds) {
    this.bonds = bonds;
    this.tasks = tasks;
    this.access = access;
    this.proxies = proxies;
    this.features = features;
    this.securities = securities;
    this.exchanges = exchanges;
    this.links = links;
    this.configs = configs;
    this.profiles = profiles;
    this.attempts = attempts;
    this.issues = issues;
    this.resolver = resolver;
    this.entityManager = entityManager;
  }

  /** The request carries the configuration that governed the download, even with open-in-view enabled. */
  record Request(Security security, SecuritySectorConfig config, boolean publishedHoldings, LocalDateTime fetched,
      List<SecuritySectorAttempt> retries) {
    Integer id() {
      return security.getIdSecuritycurrency();
    }

    boolean matches(SecuritySectorConfig current) {
      return current != null && config.getIdentityStamp().equals(current.getIdentityStamp())
          && config.getReplication() == current.getReplication()
          && config.getReplicationOrigin() == current.getReplicationOrigin()
          && config.getAggregateSource() == current.getAggregateSource()
          && config.isNeedsConfirmation() == current.isNeedsConfirmation()
          && Objects.equals(config.getRefreshRequestedTime(), current.getRefreshRequestedTime())
          && Objects.equals(config.getIdProxySecuritycurrency(), current.getIdProxySecuritycurrency())
          && config.getProxyOrigin() == current.getProxyOrigin()
          && config.getIssuerSource() == current.getIssuerSource()
          && Objects.equals(config.getIssuerRef(), current.getIssuerRef());
    }
  }

  /**
   * Applies a saved instrument's new identity in the transaction that also saved its formula links.
   *
   * @param security saved instrument
   * @param before   original instrument or null on creation
   */
  public void afterSave(Security security, Security before) {
    if (features.isSector()) {
      configure(security, before, true);
    }
  }

  /** Keep an overlapping single-security task for the next load without scheduling another concurrent worker. */
  void defer(Integer id) {
    securities.findByIdForSecurityAction(id).filter(s -> !SectorProxyService.excluded(s)).ifPresent(security -> {
      var config = configure(security, null);
      if (!config.isNeedsConfirmation()
          && !SectorPublicationPolicy.protectedProfile(profiles.findById(id).orElse(null))) {
        markRequested(config);
      }
    });
  }

  /** @param id public instrument selected for an immediate refresh by the administrator */
  public void refreshNow(Integer id) {
    User user = access.editor();
    Security security = access.lockForWrite(user, id);
    if (security.getIdTenantPrivate() != null) {
      throw new DataViolationException("id.securitycurrency", "gt.sector.unsupported", null);
    }
    SecuritySectorConfig config = configure(security, null);
    if (config.isNeedsConfirmation()
        || SectorPublicationPolicy.protectedProfile(profiles.findForUpdate(id).orElse(null))) {
      throw new DataViolationException("id.securitycurrency", "gt.sector.profile.protected", null);
    }
    requestRefresh(config, user);
  }

  /**
   * A reference is an issuer-specific identifier. The connector alone constructs the URL.
   *
   * @param id        public security
   * @param source    issuer or null to clear the reference
   * @param reference product number, ISIN or ticker
   */
  public void setIssuerReference(Integer id, SectorSource source, String reference) {
    User user = access.editor();
    Security security = access.lockForWrite(user, id);
    String value = reference == null || reference.isBlank() ? null : reference.strip().toUpperCase(Locale.ROOT);
    if (security.getIdTenantPrivate() != null || security.isStockAndDirectInvestment()
        || security.isBondDirectInvestment() || !validReference(security, source, value)) {
      throw new DataViolationException("issuer.ref", "gt.sector.issuer.invalid", null);
    }
    SecuritySectorConfig config = configure(security, null);
    if (config.getIssuerSource() != source || !Objects.equals(config.getIssuerRef(), value)) {
      config.setIssuerSource(source);
      config.setIssuerRef(value);
      config.setIdUser(user.getIdUser());
      configure(security, null, true);
    }
  }

  private static boolean validReference(Security security, SectorSource source, String value) {
    if (source == null || value == null) {
      return source == null && value == null;
    }
    return switch (source) {
    case ISHARES -> value.matches("[0-9]{1,80}");
    case XTRACKERS -> EquityIdentifiers.validIsin(value) != null;
    case SPDR -> value.matches("[A-Z][A-Z0-9.-]{0,29}");
    case INVESCO -> EquityIdentifiers.validIsin(value) != null
        && value.startsWith("US") == (security.getAssetClass().getCategoryType() == AssetclassType.COMMODITIES);
    case AMUNDI, LANDG -> EquityIdentifiers.validIsin(value) != null && !value.startsWith("US");
    case VANECK -> value.matches("[A-Z][A-Z0-9]{0,29}");
    default -> false;
    };
  }

  /**
   * @param id     security on which to set the reference
   * @param target confirmed physical security, or null to withdraw the explicit proxy
   */
  public void setProxy(Integer id, Integer target) {
    User user = access.editor();
    Security security = access.lockForWrite(user, id);
    SecuritySectorConfig config = configure(security, null);
    var profile = profiles.findForUpdate(id).orElse(null);
    if (SectorPublicationPolicy.protectedProfile(profile)) {
      throw new DataViolationException("id.proxy.securitycurrency", "gt.sector.profile.protected", null);
    }
    proxies.validate(security, target);
    config.setIdProxySecuritycurrency(target);
    config.setProxyOrigin(target == null ? null : DecisionOrigin.ADMIN);
    requestRefresh(config, user);
    if (target != null) {
      proxies.publishDecision(security, config);
    } else if (profile != null && profile.getSource() == SectorSource.PROXY) {
      profiles.delete(profile);
      proxies.invalidate(id);
      resolver.deleteUnreferenced();
    }
  }

  /**
   * @param id              instrument reviewed by the administrator
   * @param replication     confirmed method of replication
   * @param aggregateSource provider confirmed to report the economic exposure of a synthetic fund, if any
   */
  public void setReplication(Integer id, Replication replication, SectorSource aggregateSource) {
    User user = access.editor();
    Security security = access.lockForWrite(user, id);
    if (!UserAccessHelper.isAdmin(user) || replication == null || security.isBondDirectInvestment()
        || security.isStockAndDirectInvestment() && replication == Replication.SYNTHETIC
        || aggregateSource != null && (replication != Replication.SYNTHETIC || security.getIdTenantPrivate() != null
            || aggregateSource != SectorSource.EULERPOOL && aggregateSource != SectorSource.YAHOO)) {
      throw new DataViolationException("sector.replication", "gt.sector.unsupported", null);
    }
    SecuritySectorConfig config = configure(security, null);
    var profile = profiles.findForUpdate(id).orElse(null);
    if (replication == Replication.SYNTHETIC && profile != null && profile.getSource() == SectorSource.HOLDINGS_FILE) {
      throw new DataViolationException("sector.replication", "gt.sector.profile.protected", null);
    }
    config.setReplication(replication);
    config.setReplicationOrigin(DecisionOrigin.ADMIN);
    config.setAggregateSource(aggregateSource);
    requestRefresh(config, user);
    if (security.getAssetClass().getCategoryType() != AssetclassType.COMMODITIES) {
      if (replication != Replication.PHYSICAL) {
        proxies.invalidate(id);
      }
      if (SectorProxyService.syntheticBlocksOwnComposition(security, config) && profile != null
          && profile.getSource() != SectorSource.PROXY && profile.getSource() != SectorSource.MANUAL
          && (profile.getSource() != aggregateSource || profile.getCompositionKind() != CompositionKind.AGGREGATED)) {
        profiles.delete(profile);
        resolver.deleteUnreferenced();
      } else if (replication == Replication.PHYSICAL) {
        proxies.propagate(id);
      }
    }
  }

  void requestRefresh(SecuritySectorConfig config, User user) {
    attempts.deleteByIdSecuritycurrency(config.getIdSecuritycurrency());
    config.setIdUser(user.getIdUser());
    config.setNeedsConfirmation(false);
    config.setUpdatedTime(LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS));
    markRequested(config);
    enqueue(config.getIdSecuritycurrency());
  }

  /** DATETIME stores whole seconds. Even a second click within the same second must survive a late download. */
  private static void markRequested(SecuritySectorConfig config) {
    LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
    LocalDateTime previous = config.getRefreshRequestedTime();
    config.setRefreshRequestedTime(previous == null || now.isAfter(previous) ? now : previous.plusSeconds(1));
  }

  private void enqueue(Integer id) {
    var type = TaskTypeExtended.SECURITY_SECTOR_LOAD;
    if (!tasks.existsByIdTaskAndIdEntityAndProgressStateType(type.getValue(), id,
        ProgressStateType.PROG_WAITING.getValue())) {
      tasks.save(new TaskDataChange(type, TaskDataExecPriority.PRIO_VERY_LOW, LocalDateTime.now(), id,
          Security.class.getSimpleName()));
    }
  }

  /** Serialise creation on the parent, including for existing securities without a configuration. */
  Request prepare(Integer id) {
    Security security = securities.findByIdForSecurityAction(id).orElse(null);
    if (security == null || SectorProxyService.excluded(security)) {
      return null;
    }
    SecuritySectorConfig config = configure(security, null);
    var profile = profiles.findById(id).orElse(null);
    if (SectorPublicationPolicy.protectedProfile(profile) || config.isNeedsConfirmation()) {
      return null;
    }
    entityManager.flush();
    entityManager.detach(config);
    entityManager.detach(security);
    if (profile != null) {
      entityManager.detach(profile);
    }
    var retries = profile == null && config.getRefreshRequestedTime() == null ? attempts.findByIdSecuritycurrency(id)
        : List.<SecuritySectorAttempt>of();
    return new Request(security, config, profile != null && profile.getCompositionKind() == CompositionKind.HOLDINGS,
        profile == null ? null : profile.getFetchedTime(), retries);
  }

  SecuritySectorConfig configure(Security security, Security before) {
    return configure(security, before, false);
  }

  private SecuritySectorConfig configure(Security security, Security before, boolean schedule) {
    Integer id = security.getIdSecuritycurrency();
    SecuritySectorConfig config = configs.findForUpdate(id).orElseGet(SecuritySectorConfig::new);
    String stamp = stamp(security, config);
    boolean created = config.getIdSecuritycurrency() == null;
    boolean changed = !stamp.equals(config.getIdentityStamp());
    boolean category = before != null && !sameClassification(security, before);
    if (created) {
      config.setIdSecuritycurrency(id);
      config.setReplication(Replication.UNKNOWN);
      config.setReplicationOrigin(DecisionOrigin.DEFAULT);
    }
    if (changed) {
      config.setAggregateSource(null);
      if (config.getReplicationOrigin() == DecisionOrigin.CONNECTOR) {
        config.setReplicationOrigin(DecisionOrigin.DEFAULT);
      }
    }
    bonds.configure(security, config, before, changed);
    boolean decisionChanged = applyRules(security, config);
    if (changed || category || decisionChanged) {
      if (!created || profiles.existsById(id)) {
        invalidate(config, security, changed || category);
      }
      LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
      config.setIdentityStamp(stamp);
      config.setUpdatedTime(now);
      if (!SectorProxyService.excluded(security) && !config.isNeedsConfirmation()) {
        markRequested(config);
        if (schedule) {
          enqueue(id);
        }
      } else {
        config.setRefreshRequestedTime(null);
      }
      return configs.save(config);
    }
    return config;
  }

  /** A connector or an administrator can override the name rule. Re-evaluate it on a rename alone, too. */
  private boolean applyRules(Security security, SecuritySectorConfig config) {
    Replication previous = config.getReplication();
    Integer proxy = config.getIdProxySecuritycurrency();
    if (config.getReplicationOrigin() == DecisionOrigin.DEFAULT
        || config.getReplicationOrigin() == DecisionOrigin.NAME_RULE) {
      String name = security.getName().toLowerCase(Locale.ROOT);
      boolean synthetic = security.getAssetClass()
          .getSpecialInvestmentInstrument() != SpecialInvestmentInstruments.DIRECT_INVESTMENT
          && (name.contains("swap") || name.contains("synthetic"));
      config.setReplication(synthetic ? Replication.SYNTHETIC : Replication.UNKNOWN);
      config.setReplicationOrigin(synthetic ? DecisionOrigin.NAME_RULE : DecisionOrigin.DEFAULT);
    }
    if (config.getProxyOrigin() != DecisionOrigin.ADMIN) {
      Integer link = automaticProxy(security);
      config.setIdProxySecuritycurrency(link);
      config.setProxyOrigin(link == null ? null : DecisionOrigin.DERIVED_LINK);
    }
    return previous != config.getReplication() || !Objects.equals(proxy, config.getIdProxySecuritycurrency());
  }

  private Integer automaticProxy(Security security) {
    String formula = security.getFormulaPrices();
    if (!security.isDerivedInstrument() || formula != null && !formula.isBlank() && !"o".equals(formula.trim())
        || !links.findByIdEmIdSecuritycurrencyOrderByIdEmIdSecuritycurrency(security.getIdSecuritycurrency())
            .isEmpty()) {
      return null;
    }
    return securities.findById(security.getIdLinkSecuritycurrency())
        .filter(target -> SectorAccessService.readable(target, security.getIdTenantPrivate()))
        .filter(target -> !SectorProxyService.excluded(target)).map(Security::getIdSecuritycurrency).orElse(null);
  }

  static boolean sameClassification(Security first, Security second) {
    return first.getLeverageFactor() == second.getLeverageFactor()
        && Objects.equals(first.getIdTenantPrivate(), second.getIdTenantPrivate())
        && Objects.equals(first.getAssetClass().getIdAssetClass(), second.getAssetClass().getIdAssetClass());
  }

  private void invalidate(SecuritySectorConfig config, Security security, boolean identityChanged) {
    Integer id = config.getIdSecuritycurrency();
    var profile = profiles.findForUpdate(id).orElse(null);
    boolean manual = SectorPublicationPolicy.protectedProfile(profile);
    boolean incompatibleFile = manual && config.getReplication() == Replication.SYNTHETIC
        && profile.getSource() == SectorSource.HOLDINGS_FILE;
    if (identityChanged && (manual || config.getProxyOrigin() == DecisionOrigin.ADMIN) || incompatibleFile) {
      config.setNeedsConfirmation(true);
    }
    if (profile != null && !manual) {
      profiles.delete(profile);
    }
    attempts.deleteByIdSecuritycurrency(id);
    proxies.invalidate(id);
    // An edited product link must not erase the observations of an unchanged ISIN. Another currency listing
    // can take over the navigation link when this security no longer belongs to the issue.
    issues.findByIdSecuritycurrency(id).ifPresent(issue -> {
      String isin = issue.getIsin();
      if (isin == null || security.getIdTenantPrivate() != null
          || !isin.equals(EquityIdentifiers.validIsin(security.getIsin()))) {
        issue.setIdSecuritycurrency(isin == null ? null : issues.findGlobalSecurity(isin));
      }
    });
    resolver.deleteUnreferenced();
  }

  private String stamp(Security security, SecuritySectorConfig config) {
    // The editor may supply only the exchange id. The persisted MIC identifies the listing.
    String mic = exchanges.findById(security.getStockexchange().getIdStockexchange()).orElseThrow().getMic();
    StringBuilder material = new StringBuilder();
    append(material, security.getIsin(), security.getCurrency(), mic, security.getTickerSymbol(),
        security.getProductLink(), config.getIssuerRef(), security.getIdLinkSecuritycurrency(),
        security.getFormulaPrices(), security.getIdConnectorIntra(), security.getUrlIntraExtend());
    if (config.getIssuerSource() != null) {
      append(material, config.getIssuerSource());
    }
    links.findByIdEmIdSecuritycurrencyOrderByIdEmIdSecuritycurrency(security.getIdSecuritycurrency()).stream()
        .sorted(Comparator.comparing(SecurityDerivedLink::getVarName))
        .forEach(link -> append(material, link.getVarName(), link.getIdLinkSecuritycurrency()));
    return SectorContentHash.sha256(material.toString());
  }

  private static void append(StringBuilder material, Object... parts) {
    for (Object part : parts) {
      String value = Objects.toString(part, "");
      material.append(part == null ? -1 : value.length()).append(':').append(value);
    }
  }
}
