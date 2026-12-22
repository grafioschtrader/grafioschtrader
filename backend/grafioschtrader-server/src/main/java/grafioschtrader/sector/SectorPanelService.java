package grafioschtrader.sector;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.UserAccessHelper;
import grafiosch.dto.LimitKey;
import grafiosch.dto.ValueKeyHtmlSelectOptions;
import grafiosch.entities.GNet;
import grafiosch.entities.User;
import grafiosch.repository.GNetJpaRepository;
import grafiosch.repository.UserEntityChangeCountJpaRepository;
import grafiosch.repository.UserJpaRepository;
import grafiosch.service.EntityLimitService;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.dto.sector.SectorPanelDto;
import grafioschtrader.dto.sector.SectorPanelDto.AttemptDto;
import grafioschtrader.dto.sector.SectorPanelDto.BondIssuerDto;
import grafioschtrader.dto.sector.SectorPanelDto.CommodityWeightDto;
import grafioschtrader.dto.sector.SectorPanelDto.ConfigDto;
import grafioschtrader.dto.sector.SectorPanelDto.ConstituentDto;
import grafioschtrader.dto.sector.SectorPanelDto.IssueDto;
import grafioschtrader.dto.sector.SectorPanelDto.LimitsDto;
import grafioschtrader.dto.sector.SectorPanelDto.PermissionsDto;
import grafioschtrader.dto.sector.SectorPanelDto.ProfileDto;
import grafioschtrader.dto.sector.SectorPanelDto.WeightDto;
import grafioschtrader.dto.sector.SectorPanelRequest.ProxyCandidate;
import grafioschtrader.entities.EquityIssue;
import grafioschtrader.entities.EquityIssueObservation.EquityIssueObservationKey;
import grafioschtrader.entities.FundHolding;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityCommodityWeight;
import grafioschtrader.entities.SecuritySectorAttempt;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.entities.SecuritySectorWeight;
import grafioschtrader.repository.BondIssuerJpaRepository;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.EquityIssueObservationJpaRepository;
import grafioschtrader.repository.FundHoldingJpaRepository;
import grafioschtrader.repository.SecurityCommodityWeightJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritySectorAttemptJpaRepository;
import grafioschtrader.repository.SecuritySectorConfigJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.repository.SecuritySectorWeightJpaRepository;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CommodityType;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.DecisionOrigin;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.SpecialInvestmentInstruments;
import tools.jackson.databind.ObjectMapper;

/**
 * Reads the sector panel of one security. Every read goes through {@link SectorAccessService}, so the composition of a
 * private security, including the names of its file, reaches only its owning tenant.
 */
@Service
@Transactional(readOnly = true)
public class SectorPanelService {
  static final int TOP_CONSTITUENTS = 25;
  private static final int MAX_PROXY_CANDIDATES = 500;

  private final SectorAccessService access;
  private final SecurityJpaRepository securities;
  private final SecuritySectorConfigJpaRepository configs;
  private final SecuritySectorProfileJpaRepository profiles;
  private final SecuritySectorWeightJpaRepository weights;
  private final SecurityCommodityWeightJpaRepository commodityWeights;
  private final FundHoldingJpaRepository holdings;
  private final EquityIssueJpaRepository issues;
  private final EquityIssueObservationJpaRepository observations;
  private final GNetJpaRepository gnets;
  private final BondIssuerJpaRepository bondIssuers;
  private final SecuritySectorAttemptJpaRepository attempts;
  private final UserJpaRepository users;
  private final EntityLimitService entityLimits;
  private final UserEntityChangeCountJpaRepository counters;
  private final ObjectMapper mapper;
  private final int fileMaxRows;
  private final int fileMaxNewIssues;
  private final int tenantMaxRows;

  public SectorPanelService(SectorAccessService access, SecurityJpaRepository securities,
      SecuritySectorConfigJpaRepository configs, SecuritySectorProfileJpaRepository profiles,
      SecuritySectorWeightJpaRepository weights, SecurityCommodityWeightJpaRepository commodityWeights,
      FundHoldingJpaRepository holdings, EquityIssueJpaRepository issues, SecuritySectorAttemptJpaRepository attempts,
      UserJpaRepository users, EntityLimitService entityLimits, UserEntityChangeCountJpaRepository counters,
      ObjectMapper mapper, BondIssuerJpaRepository bondIssuers, EquityIssueObservationJpaRepository observations,
      GNetJpaRepository gnets,
      @Value("${gt.sector.holdings.file.max.rows:5000}") int fileMaxRows,
      @Value("${gt.sector.holdings.file.max.new.issues:2000}") int fileMaxNewIssues,
      @Value("${gt.sector.holdings.tenant.max.rows:20000}") int tenantMaxRows) {
    this.access = access;
    this.securities = securities;
    this.configs = configs;
    this.profiles = profiles;
    this.weights = weights;
    this.commodityWeights = commodityWeights;
    this.holdings = holdings;
    this.issues = issues;
    this.bondIssuers = bondIssuers;
    this.observations = observations;
    this.gnets = gnets;
    this.attempts = attempts;
    this.users = users;
    this.entityLimits = entityLimits;
    this.counters = counters;
    this.mapper = mapper;
    this.fileMaxRows = fileMaxRows;
    this.fileMaxNewIssues = fileMaxNewIssues;
    this.tenantMaxRows = tenantMaxRows;
  }

  /**
   * Collects the published state, the decisions and the last attempts of a security together with the actions the
   * caller may perform. Currencies, Forex and non-investable indices have no sector panel. A CFD offers only the proxy.
   *
   * @param id security selected by the user
   * @return the panel, or null when the security does not exist, has no panel or is not readable
   */
  public SectorPanelDto load(Integer id) {
    Security security = securities.findById(id).orElse(null);
    if (security == null || !access.canRead(security) || SectorProxyService.excluded(security)) {
      return null;
    }
    SecuritySectorConfig config = configs.findById(id).orElse(null);
    SecuritySectorProfile profile = profiles.findById(id).orElse(null);
    Integer compositionId = compositionOwner(id, profile);
    List<FundHolding> rows = compositionId == null ? List.of() : holdings.findByIdSecuritycurrency(compositionId);
    EquityIssue issue = security.isStockAndDirectInvestment() && security.getIdTenantPrivate() == null
        ? issues.findByIdSecuritycurrency(id).orElse(null)
        : null;
    User editor = access.editorOrNull();
    boolean replicationUnconfirmed = profile != null && profile.getIdCompositionSecuritycurrency() == null
        && profile.getCompositionKind() == CompositionKind.HOLDINGS
        && (config == null || config.getReplication() == Replication.UNKNOWN);
    return new SectorPanelDto(id, security.getName(), security.getIsin(), security.getIdTenantPrivate() != null,
        security.getLeverageFactor(), security.isStockAndDirectInvestment(), security.isBondDirectInvestment(),
        security.getAssetClass().getCategoryType(), security.isDerivedInstrument(), withProxyName(config(config)),
        profile(profile),
        weights.findByIdSecuritycurrency(id).stream()
            .sorted(Comparator.comparingDouble(SecuritySectorWeight::getWeight).reversed()
                .thenComparingInt(w -> w.getSleeve().getValue()).thenComparingInt(w -> w.getSector().getValue()))
            .map(w -> new WeightDto(w.getSleeve(), w.getSector(), w.getWeight())).toList(),
        security.getAssetClass().getCategoryType() == AssetclassType.COMMODITIES ? commodityWeights(id) : List.of(),
        constituents(rows), rows.size(), attempts(id), issue(issue), bondIssuer(security, config),
        replicationUnconfirmed, shortWarning(security, config), permissions(editor, security, config, profile, issue),
        limits(editor, security));
  }

  private List<CommodityWeightDto> commodityWeights(Integer id) {
    return commodityWeights.findByIdSecuritycurrency(id).stream()
        .sorted(Comparator.comparingInt((SecurityCommodityWeight w) -> w.getCommodityGroup().getValue())
            .thenComparing(w -> w.getCommodityType() == CommodityType.OTHER)
            .thenComparing(
                Comparator.comparingDouble((SecurityCommodityWeight w) -> Math.abs(w.getWeight())).reversed())
            .thenComparingInt(w -> w.getCommodityType().getValue()))
        .map(
            w -> new CommodityWeightDto(w.getCommodityGroup(), w.getCommodityType(), w.getWeight(), w.getGrossWeight()))
        .toList();
  }

  private BondIssuerDto bondIssuer(Security security, SecuritySectorConfig config) {
    if (config == null || !security.isBondDirectInvestment()) {
      return null;
    }
    if (config.getIdBondIssuer() != null) {
      return bondIssuers.findById(config.getIdBondIssuer())
          .map(i -> new BondIssuerDto(i.getIdBondIssuer(), i.getIssuerKey(), i.getName())).orElse(null);
    }
    return security.getIdTenantPrivate() == null || config.getPrivateBondIssuerName() == null ? null
        : new BondIssuerDto(null, null, config.getPrivateBondIssuerName());
  }

  /** Shared directory for the filterable issuer picker of an editable direct bond. */
  public List<ValueKeyHtmlSelectOptions> bondIssuerCandidates(Integer id) {
    var editor = access.editorOrNull();
    Security bond = securities.findById(id).orElse(null);
    if (editor == null || bond == null || !SectorAccessService.writable(editor, bond) || !chooseIssuer(bond)) {
      return List.of();
    }
    return bondIssuers.findAll().stream().map(i -> new ValueKeyHtmlSelectOptions(i.getIdBondIssuer().toString(),
        i.getName() == null ? i.getIssuerKey() : i.getName() + " (" + i.getIssuerKey() + ")")).sorted().toList();
  }

  private static boolean chooseIssuer(Security security) {
    return security.isBondDirectInvestment() && CompanyKeys.bondIssuerKey(security.getIsin(), null) == null;
  }

  /**
   * Lists the securities that may supply the composition of another: readable for the owner's audience, with a
   * replication confirmed as physical by an administrator or a connector, leverage 1 and no pending confirmation.
   *
   * @param id    security that receives the proxy
   * @param query part of the name or ISIN; null or blank lists all candidates
   * @return at most 500 candidates ordered by name
   */
  public List<ProxyCandidate> proxyCandidates(Integer id, String query) {
    Security owner = securities.findById(id).orElse(null);
    if (owner == null || !access.canRead(owner)) {
      return List.of();
    }
    String pattern = "%" + (query == null ? "" : query.strip().replace("%", "").replace("_", "")) + "%";
    List<Object[]> rows = owner.getAssetClass().getCategoryType() == AssetclassType.COMMODITIES
        ? configs.findCommodityProxyCandidates(owner.getIdTenantPrivate(), id, pattern,
            AssetclassType.COMMODITIES.getValue(), SpecialInvestmentInstruments.CFD.getValue(),
            SectorSource.PROXY.getValue(), MAX_PROXY_CANDIDATES)
        : configs.findProxyCandidates(owner.getIdTenantPrivate(), id, pattern, Replication.PHYSICAL.getValue(),
            DecisionOrigin.CONNECTOR.getValue(), DecisionOrigin.ADMIN.getValue(), MAX_PROXY_CANDIDATES);
    return rows.stream()
        .map(r -> new ProxyCandidate(((Number) r[0]).intValue(), (String) r[1], (String) r[2], (String) r[3])).toList();
  }

  /** A copied profile shows the constituents of its proxy target when the target is still readable. */
  private Integer compositionOwner(Integer id, SecuritySectorProfile profile) {
    if (profile == null || profile.getCompositionKind() != CompositionKind.HOLDINGS) {
      return null;
    }
    Integer target = profile.getIdCompositionSecuritycurrency();
    if (target == null) {
      return id;
    }
    return access.canRead(target) ? target : null;
  }

  private static ConfigDto config(SecuritySectorConfig config) {
    return config == null ? null
        : new ConfigDto(config.getReplication(), config.getReplicationOrigin(), config.getAggregateSource(),
            config.getIdProxySecuritycurrency(), null, config.getProxyOrigin(), config.getIssuerSource(),
            config.getIssuerRef(), config.isNeedsConfirmation(), config.getRefreshRequestedTime());
  }

  private ConfigDto withProxyName(ConfigDto config) {
    if (config == null || config.idProxySecuritycurrency() == null) {
      return config;
    }
    String name = securities.findById(config.idProxySecuritycurrency()).filter(access::canRead).map(Security::getName)
        .orElse(null);
    return new ConfigDto(config.replication(), config.replicationOrigin(), config.aggregateSource(),
        config.idProxySecuritycurrency(), name, config.proxyOrigin(), config.issuerSource(), config.issuerRef(),
        config.needsConfirmation(), config.refreshRequestedTime());
  }

  private ProfileDto profile(SecuritySectorProfile profile) {
    if (profile == null) {
      return null;
    }
    Integer target = profile.getIdCompositionSecuritycurrency();
    Security proxy = target == null ? null : securities.findById(target).filter(access::canRead).orElse(null);
    var targetProfile = proxy == null ? null : profiles.findById(target).orElse(null);
    String author = profile.getManualIdUser() == null ? null
        : users.findById(profile.getManualIdUser()).map(User::getNickname).orElse(null);
    boolean fromPeer = profile.getSource() == SectorSource.GTNET;
    return new ProfileDto(profile.getSource(), profile.getCompositionKind(), profile.getSectorAssignment(),
        proxy == null ? null : target, proxy == null ? null : proxy.getName(),
        targetProfile == null ? null : targetProfile.getSource(), profile.getQuality(), profile.getAsOfDate(),
        profile.getPublishedDate(), profile.getFetchedTime(), profile.getComputedTime(), profile.getGrossWeight(),
        profile.getEquityWeight(), profile.getIdentifiedWeight(), profile.getNonEquityWeight(),
        profile.getUnresolvedGrossWeight(), profile.getUnidentifiedGrossWeight(), profile.isRecomputePending(),
        profile.getManualReason(), author, fromPeer ? profile.getOriginSource() : null,
        fromPeer ? peerDomain(profile.getIdGNet()) : null);
  }

  /** The ISIN stands in for a missing name; file names and sectors exist only in a readable private composition. */
  private List<ConstituentDto> constituents(List<FundHolding> rows) {
    List<FundHolding> top = rows.stream()
        .sorted(Comparator.comparingDouble((FundHolding h) -> Math.abs(h.getWeight())).reversed())
        .limit(TOP_CONSTITUENTS).toList();
    Map<Integer, EquityIssue> byId = issues.findAllById(top.stream().map(FundHolding::getIdEquityIssue).toList())
        .stream().collect(Collectors.toMap(EquityIssue::getIdEquityIssue, Function.identity()));
    return top.stream().map(h -> {
      EquityIssue issue = byId.get(h.getIdEquityIssue());
      String name = issue != null && issue.getName() != null ? issue.getName() : h.getFileName();
      String isin = issue == null ? null : issue.getIsin();
      return new ConstituentDto(h.getIdEquityIssue(), isin, name == null ? isin : name,
          issue != null && issue.getSector() != null ? issue.getSector() : h.getFileSector(), h.getWeight(),
          h.getGrossWeight());
    }).toList();
  }

  private List<AttemptDto> attempts(Integer id) {
    return attempts.findByIdSecuritycurrency(id).stream()
        .sorted(Comparator.comparing(SecuritySectorAttempt::getAttemptTime).reversed())
        .map(a -> new AttemptDto(a.getSource(), a.getDataset(), a.getAttemptTime(), a.getOutcome(), a.getHttpStatus(),
            a.getReason(), a.getAsOfDate(), size(a.getUnmapped()), size(a.getUnresolved()), a.getRetryCount(),
            a.getNextDue()))
        .toList();
  }

  private int size(String json) {
    return json == null ? 0 : mapper.readTree(json).size();
  }

  /** Origin and peer describe the sector, not a country a peer has supplied for a locally classified issue. */
  private IssueDto issue(EquityIssue issue) {
    if (issue == null) {
      return null;
    }
    var peer = issue.getSectorSource() != SectorSource.GTNET ? null
        : observations.findById(new EquityIssueObservationKey(issue.getIdEquityIssue(), SectorSource.GTNET.getValue(),
            EquityObservationService.PEER_DATASET)).orElse(null);
    return new IssueDto(issue.getIdEquityIssue(), issue.getSector(), issue.getSectorSource(), issue.getSectorCheck(),
        issue.getSectorAsOf(), issue.getManualReason(), peer == null ? null : peer.getOriginSource(),
        peer == null ? null : peerDomain(peer.getIdGNet()));
  }

  private String peerDomain(Integer idGNet) {
    return idGNet == null ? null : gnets.findById(idGNet).map(GNet::getDomainRemoteName).orElse(null);
  }

  /** The sign of a product is never guessed from its name; a borrowed composition with factor 1 is pointed out. */
  private static boolean shortWarning(Security security, SecuritySectorConfig config) {
    return security.getLeverageFactor() == 1.0f
        && (security.isDerivedInstrument() || config != null && config.getIdProxySecuritycurrency() != null);
  }

  /** Mirrors the checks of the write services so that the panel offers only actions that can succeed. */
  private static PermissionsDto permissions(User editor, Security security, SecuritySectorConfig config,
      SecuritySectorProfile profile, EquityIssue issue) {
    if (editor == null || !SectorAccessService.writable(editor, security)) {
      return new PermissionsDto(false, false, false, false, false, false, false, false, false, false, false);
    }
    if (SectorProxyService.classifiableCfd(security)) {
      return new PermissionsDto(false, false, false, true, false, false, false, false, false, false, false);
    }
    boolean open = security.getIdTenantPrivate() == null;
    boolean directEquity = security.isStockAndDirectInvestment();
    boolean directBond = security.isBondDirectInvestment();
    boolean direct = directEquity || directBond;
    boolean commodity = security.getAssetClass().getCategoryType() == AssetclassType.COMMODITIES;
    boolean manual = SectorPublicationPolicy.protectedProfile(profile);
    boolean confirmation = config != null && config.isNeedsConfirmation();
    boolean composable = !security.isDerivedInstrument() && security.getLeverageFactor() == 1.0f
        && (config == null || config.getIdProxySecuritycurrency() == null);
    boolean synthetic = config != null && config.getReplication() == Replication.SYNTHETIC;
    return new PermissionsDto(open && !direct, UserAccessHelper.isAdmin(editor) && !direct,
        open && !confirmation && !manual, !manual && (!direct || security.isDerivedInstrument()),
        !commodity && composable && !(directEquity && open), !commodity && composable && !direct && !synthetic, manual,
        manual && confirmation, open && directEquity && !manual && issue != null, chooseIssuer(security),
        commodity && composable);
  }

  private LimitsDto limits(User editor, Security security) {
    if (editor == null || security.getIdTenantPrivate() == null) {
      return null;
    }
    String rows = LimitKeyConfig.ENTITY_NAME_SECTOR_HOLDINGS_ROW;
    String distributions = SecuritySectorProfile.class.getSimpleName();
    return new LimitsDto(fileMaxRows, fileMaxNewIssues, tenantMaxRows,
        entityLimits.resolve(editor, LimitKey.dayCud(rows)).orElse(null),
        counters.getCudTransactionCount(editor.getIdUser(), rows),
        entityLimits.resolve(editor, LimitKey.dayCud(distributions)).orElse(null),
        counters.getCudTransactionCount(editor.getIdUser(), distributions));
  }
}
