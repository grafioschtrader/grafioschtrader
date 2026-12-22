package grafioschtrader.sector;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.connector.sector.CompositionAnswer;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritySectorConfigJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.sector.SectorAttemptService.Attempt;
import grafioschtrader.sector.SectorAttemptService.Fetch;
import grafioschtrader.sector.SectorCalculation.CommodityCoverage;
import grafioschtrader.sector.SectorCalculation.Distribution;
import grafioschtrader.sector.SectorCalculation.Weight;
import grafioschtrader.sector.SectorCalculation.WeightKey;
import grafioschtrader.sector.SectorPublicationPolicy.Decision;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.DecisionOrigin;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorAssignment;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorQuality;
import grafioschtrader.types.SectorSleeve;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.SpecialInvestmentInstruments;

/** Resolves physical reference chains under the configuration locks and publishes copies in the target transaction. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
class SectorProxyService {
  private final SecurityJpaRepository securities;
  private final SecuritySectorConfigJpaRepository configs;
  private final SecuritySectorProfileJpaRepository profiles;
  private final SectorProfileStore store;
  private final SectorAttemptService attempts;
  private final EquityIssueService resolver;

  SectorProxyService(SecurityJpaRepository securities, SecuritySectorConfigJpaRepository configs,
      SecuritySectorProfileJpaRepository profiles, SectorProfileStore store, SectorAttemptService attempts,
      EquityIssueService resolver) {
    this.securities = securities;
    this.configs = configs;
    this.profiles = profiles;
    this.store = store;
    this.attempts = attempts;
    this.resolver = resolver;
  }

  /** Forex, a currency instrument and a non-investable index stay outside the classification. */
  static boolean excluded(Security security) {
    var instrument = security.getAssetClass().getSpecialInvestmentInstrument();
    return instrument == SpecialInvestmentInstruments.FOREX
        || instrument == SpecialInvestmentInstruments.NON_INVESTABLE_INDICES || currencyCategory(security);
  }

  /** A CFD on a share, a fund or a commodity. A currency CFD stays with the excluded currency categories. */
  static boolean classifiableCfd(Security security) {
    return security.getAssetClass().getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.CFD
        && !currencyCategory(security);
  }

  private static boolean currencyCategory(Security security) {
    return switch (security.getAssetClass().getCategoryType()) {
    case CURRENCY_PAIR, CURRENCY_CASH, CURRENCY_FOREIGN -> true;
    default -> false;
    };
  }

  /**
   * Synthetic replication excludes an instrument's own composition for equities, bonds and mixed funds because their
   * carrier portfolio differs from the index. Synthetic UCITS commodity funds carry their commodity index breakdown
   * directly and are therefore not blocked here.
   */
  static boolean syntheticBlocksOwnComposition(Security security, SecuritySectorConfig config) {
    return security.getAssetClass().getCategoryType() != AssetclassType.COMMODITIES
        && config.getReplication() == Replication.SYNTHETIC;
  }

  /**
   * A CFD has no ISIN and no composition of its own, so every CFD, including a currency CFD, is resolved through a
   * proxy and never through a connector.
   */
  static boolean needsProxy(Security security, SecuritySectorConfig config) {
    return security.getAssetClass().getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.CFD
        || security.isDerivedInstrument() || security.getLeverageFactor() != 1.0f
        || config.getIdProxySecuritycurrency() != null
        || syntheticBlocksOwnComposition(security, config) && config.getAggregateSource() == null;
  }

  void validate(Security owner, Integer target) {
    if (target != null
        && ((owner.isStockAndDirectInvestment() || owner.isBondDirectInvestment()) && !owner.isDerivedInstrument()
            || terminal(owner, target) == null)) {
      throw new DataViolationException("id.proxy.securitycurrency", "gt.sector.proxy.invalid", null);
    }
  }

  /** Validate the audience of each edge, including a public intermediate used by a private fund. */
  private Integer terminal(Security owner, Integer next) {
    if (owner.getAssetClass().getCategoryType() == AssetclassType.COMMODITIES) {
      return commodityTerminal(owner, next);
    }
    Set<Integer> seen = new HashSet<>();
    seen.add(owner.getIdSecuritycurrency());
    while (next != null && seen.add(next)) {
      Security target = securities.findByIdForSecurityAction(next).orElse(null);
      if (target == null || excluded(target) || target.getLeverageFactor() != 1.0f
          || !SectorAccessService.readable(target, owner.getIdTenantPrivate())) {
        return null;
      }
      var config = configs.findForUpdate(next).orElse(null);
      if (config == null || config.isNeedsConfirmation() || config.getReplication() != Replication.PHYSICAL
          || (config.getReplicationOrigin() != DecisionOrigin.ADMIN
              && config.getReplicationOrigin() != DecisionOrigin.CONNECTOR)) {
        return null;
      }
      if (config.getIdProxySecuritycurrency() == null) {
        // A CFD is never a terminal: without a further proxy it has no composition to copy.
        return target.isDerivedInstrument() || classifiableCfd(target) ? null : next;
      }
      owner = target;
      next = config.getIdProxySecuritycurrency();
    }
    return null;
  }

  /**
   * Commodity proxies require every link to stay in {@link AssetclassType#COMMODITIES}. Intermediates may be CFDs or
   * derived instruments without confirmed replication; the terminal must have its own published commodity profile with
   * at least 50 % economic group coverage regardless of physical or synthetic replication.
   */
  private Integer commodityTerminal(Security owner, Integer next) {
    Set<Integer> seen = new HashSet<>();
    seen.add(owner.getIdSecuritycurrency());
    while (next != null && seen.add(next)) {
      Security target = securities.findByIdForSecurityAction(next).orElse(null);
      if (target == null || excluded(target) || target.getAssetClass().getCategoryType() != AssetclassType.COMMODITIES
          || target.getLeverageFactor() != 1.0f || !SectorAccessService.readable(target, owner.getIdTenantPrivate())) {
        return null;
      }
      var config = configs.findForUpdate(next).orElse(null);
      if (config == null || config.isNeedsConfirmation()) {
        return null;
      }
      if (config.getIdProxySecuritycurrency() == null) {
        if (target.isDerivedInstrument() || classifiableCfd(target)) {
          return null;
        }
        var profile = profiles.findForUpdate(next).orElse(null);
        if (profile == null || profile.getSource() == SectorSource.PROXY || profile.isRecomputePending()) {
          return null;
        }
        CommodityCoverage coverage = store.commodityCoverage(next);
        return coverage != null && coverage.groupCoverage() >= 0.5 ? next : null;
      }
      owner = target;
      next = config.getIdProxySecuritycurrency();
    }
    return null;
  }

  void publishDecision(Security security, SecuritySectorConfig config) {
    publish(security, config, store.forUpdate(security.getIdSecuritycurrency()), null);
  }

  /** A missing, unconfirmed or no longer accessible reference must never expose a substitute portfolio. */
  SectorOutcome publish(Security security, SecuritySectorConfig config, SecuritySectorProfile profile,
      SecuritySectorConfig requested) {
    SecuritySectorProfile target = target(security, config);
    boolean copied = target != null && store.copy(security, profile, target);
    SectorOutcome outcome = copied
        ? target.getQuality() == SectorQuality.VALID ? SectorOutcome.VALID : SectorOutcome.PARTIAL
        : SectorOutcome.INSUFFICIENT;
    LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
    var answer = new CompositionAnswer(outcome, null, null, null, true, copied ? target.getAsOfDate() : null, null,
        Replication.UNKNOWN, null, null, copied ? null : "gt.sector.proxy.required", 0);
    if (!copied) {
      Distribution distribution;
      if (security.getAssetClass().getCategoryType() == AssetclassType.COMMODITIES) {
        distribution = CommodityCalculator.proxyFallback();
      } else {
        Map<WeightKey, Weight> fallback = Map.of(new WeightKey(SectorSleeve.HELD, EconomicSector.UNCLASSIFIED),
            Weight.of(1.0, SectorAssignment.CATEGORY_ESTIMATE));
        var totals = SectorCalculator.sleeveTotals(fallback, security.getAssetClass().getCategoryType());
        distribution = new Distribution(CompositionKind.CATEGORY, SectorAssignment.CATEGORY_ESTIMATE,
            SectorQuality.PARTIAL, 1, 1, totals.equityWeight(), totals.nonEquityWeight(), 1, 0, List.of(), fallback);
      }
      store.publish(profile, Decision.REPLACE, SectorSource.DERIVED, answer, now, distribution, null);
    }
    var attempt = new Attempt(new Fetch(SectorSource.PROXY, "proxy", now, answer),
        new SectorCalculation(outcome, null, List.of(), List.of()));
    // An explicit decision requests a load even when its target already has a usable profile.
    attempts.finish(config, requested, List.of(attempt), 0, requested != null);
    propagate(security.getIdSecuritycurrency());
    if (copied) {
      resolver.deleteUnreferenced();
    }
    return outcome;
  }

  private SecuritySectorProfile target(Security owner, SecuritySectorConfig config) {
    Integer id = terminal(owner, config.getIdProxySecuritycurrency());
    if (id == null) {
      return null;
    }
    return profiles.findForUpdate(id)
        .filter(p -> p.getSource() != SectorSource.PROXY && !p.isRecomputePending()
            && !(p.getCompositionKind() == CompositionKind.CATEGORY && p.getQuality() == SectorQuality.PARTIAL))
        .orElse(null);
  }

  /** Follow decisions rather than only published copies. An intermediate may have lost its target. */
  void propagate(Integer id) {
    cascade(id, false);
  }

  void invalidate(Integer id) {
    cascade(id, true);
  }

  private void cascade(Integer id, boolean invalidate) {
    Set<Integer> visited = new HashSet<>();
    visited.add(id);
    Set<Integer> targets = Set.of(id);
    while (!targets.isEmpty()) {
      Set<Integer> next = new HashSet<>();
      for (var dependent : configs.findByIdProxySecuritycurrencyIn(targets)) {
        Integer child = dependent.getIdSecuritycurrency();
        if (visited.add(child)) {
          updateCopy(child, invalidate);
          next.add(child);
        }
      }
      targets = next;
    }
    if (visited.size() > 1) {
      resolver.deleteUnreferenced();
    }
  }

  private void updateCopy(Integer id, boolean invalidate) {
    Security owner = securities.findByIdForSecurityAction(id).orElse(null);
    SecuritySectorConfig config = configs.findForUpdate(id).orElse(null);
    SecuritySectorProfile profile = profiles.findForUpdate(id).orElse(null);
    if (owner == null || config == null || SectorPublicationPolicy.protectedProfile(profile)) {
      return;
    }
    SecuritySectorProfile target = invalidate || config.isNeedsConfirmation() ? null : target(owner, config);
    if (target != null) {
      if (profile == null) {
        profile = new SecuritySectorProfile();
        profile.setIdSecuritycurrency(id);
      }
      if (store.copy(owner, profile, target)) {
        return;
      }
    }
    if (profile != null && profile.getContentHash() != null && profile.getSource() == SectorSource.PROXY) {
      profiles.delete(profile);
    }
  }
}
