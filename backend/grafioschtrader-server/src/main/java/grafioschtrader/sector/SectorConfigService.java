package grafioschtrader.sector;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.Locale;
import java.util.Objects;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.UserAccessHelper;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafioschtrader.config.FeatureConfig;
import grafioschtrader.connector.sector.EquityIdentifiers;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityDerivedLink;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.SecurityDerivedLinkJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritySectorAttemptJpaRepository;
import grafioschtrader.repository.SecuritySectorConfigJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.repository.StockexchangeJpaRepository;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.DecisionOrigin;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.SpecialInvestmentInstruments;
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
  private final SectorProxyService proxies;
  private final SectorAccessService access;
  private final EntityManager entityManager;

  public SectorConfigService(FeatureConfig features, SecurityJpaRepository securities,
      StockexchangeJpaRepository exchanges, SecurityDerivedLinkJpaRepository links,
      SecuritySectorConfigJpaRepository configs, SecuritySectorProfileJpaRepository profiles,
      SecuritySectorAttemptJpaRepository attempts, EquityIssueJpaRepository issues, EquityIssueService resolver,
      SectorProxyService proxies, SectorAccessService access, EntityManager entityManager) {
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
  record Request(Security security, SecuritySectorConfig config, boolean publishedHoldings) {
    Integer id() {
      return security.getIdSecuritycurrency();
    }

    boolean matches(SecuritySectorConfig current) {
      return current != null && config.getIdentityStamp().equals(current.getIdentityStamp())
          && config.getReplication() == current.getReplication()
          && config.getReplicationOrigin() == current.getReplicationOrigin()
          && config.getAggregateSource() == current.getAggregateSource()
          && config.isNeedsConfirmation() == current.isNeedsConfirmation()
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
      configure(security, before);
    }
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
    if (!UserAccessHelper.isAdmin(user) || replication == null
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
    if (replication != Replication.PHYSICAL) {
      proxies.invalidate(id);
    }
    if (replication == Replication.SYNTHETIC && profile != null && profile.getSource() != SectorSource.PROXY
        && profile.getSource() != SectorSource.MANUAL
        && (profile.getSource() != aggregateSource || profile.getCompositionKind() != CompositionKind.AGGREGATED)) {
      profiles.delete(profile);
      resolver.deleteUnreferenced();
    } else if (replication == Replication.PHYSICAL) {
      proxies.propagate(id);
    }
  }

  void requestRefresh(SecuritySectorConfig config, User user) {
    attempts.deleteByIdSecuritycurrency(config.getIdSecuritycurrency());
    config.setIdUser(user.getIdUser());
    config.setNeedsConfirmation(false);
    config.setUpdatedTime(LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS));
    config.setRefreshRequestedTime(config.getUpdatedTime());
  }

  /** Serialise creation on the parent, including for existing securities without a configuration. */
  Request prepare(Integer id) {
    Security security = securities.findByIdForSecurityAction(id).orElse(null);
    if (security == null) {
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
    return new Request(security, config, profile != null && profile.getCompositionKind() == CompositionKind.HOLDINGS);
  }

  SecuritySectorConfig configure(Security security, Security before) {
    Integer id = security.getIdSecuritycurrency();
    SecuritySectorConfig config = configs.findForUpdate(id).orElseGet(SecuritySectorConfig::new);
    String stamp = stamp(security, config.getIssuerRef());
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
    boolean decisionChanged = applyRules(security, config);
    if (changed || category || decisionChanged) {
      if (!created || profiles.existsById(id)) {
        invalidate(config, security, changed || category);
      }
      LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
      config.setIdentityStamp(stamp);
      config.setUpdatedTime(now);
      config.setRefreshRequestedTime(now);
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

  private String stamp(Security security, String issuerRef) {
    // The editor may supply only the exchange id. The persisted MIC identifies the listing.
    String mic = exchanges.findById(security.getStockexchange().getIdStockexchange()).orElseThrow().getMic();
    StringBuilder material = new StringBuilder();
    append(material, security.getIsin(), security.getCurrency(), mic, security.getTickerSymbol(),
        security.getProductLink(), issuerRef, security.getIdLinkSecuritycurrency(), security.getFormulaPrices(),
        security.getIdConnectorIntra(), security.getUrlIntraExtend());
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
