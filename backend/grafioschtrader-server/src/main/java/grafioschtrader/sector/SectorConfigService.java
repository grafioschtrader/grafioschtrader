package grafioschtrader.sector;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.config.FeatureConfig;
import grafioschtrader.connector.sector.EquityIdentifiers;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityDerivedLink;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.entities.SecuritySectorProfile;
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
  private final EntityManager entityManager;

  public SectorConfigService(FeatureConfig features, SecurityJpaRepository securities,
      StockexchangeJpaRepository exchanges, SecurityDerivedLinkJpaRepository links,
      SecuritySectorConfigJpaRepository configs, SecuritySectorProfileJpaRepository profiles,
      SecuritySectorAttemptJpaRepository attempts, EquityIssueJpaRepository issues, EquityIssueService resolver,
      EntityManager entityManager) {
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

  /** Serialise creation on the parent, including for existing securities without a configuration. */
  Request prepare(Integer id) {
    Security security = securities.findByIdForSecurityAction(id).orElse(null);
    if (security == null || security.getIdTenantPrivate() != null) {
      return null;
    }
    SecuritySectorConfig config = configure(security, null);
    var profile = profiles.findById(id).orElse(null);
    if (SectorPublicationPolicy.protectedProfile(profile)) {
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

  private SecuritySectorConfig configure(Security security, Security before) {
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
    if (changed || category) {
      if (!created || profiles.existsById(id)) {
        invalidate(config, security, changed);
      }
      LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
      config.setIdentityStamp(stamp);
      config.setUpdatedTime(now);
      config.setRefreshRequestedTime(now);
      return configs.save(config);
    }
    return config;
  }

  static boolean sameClassification(Security first, Security second) {
    return first.getLeverageFactor() == second.getLeverageFactor()
        && Objects.equals(first.getIdTenantPrivate(), second.getIdTenantPrivate())
        && Objects.equals(first.getAssetClass().getIdAssetClass(), second.getAssetClass().getIdAssetClass());
  }

  private void invalidate(SecuritySectorConfig config, Security security, boolean identityChanged) {
    Integer id = config.getIdSecuritycurrency();
    SecuritySectorProfile profile = profiles.findForUpdate(id).orElse(null);
    boolean manual = SectorPublicationPolicy.protectedProfile(profile);
    if (identityChanged && (manual || config.getIdProxySecuritycurrency() != null)) {
      config.setNeedsConfirmation(true);
    }
    if (profile != null && !manual) {
      profiles.delete(profile);
    }
    attempts.deleteByIdSecuritycurrency(id);
    List<Integer> targets = List.of(id);
    while (!targets.isEmpty()) {
      List<SecuritySectorProfile> dependent = profiles.findByIdCompositionSecuritycurrencyIn(targets);
      targets = dependent.stream().map(SecuritySectorProfile::getIdSecuritycurrency).toList();
      profiles.deleteAll(dependent);
    }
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
