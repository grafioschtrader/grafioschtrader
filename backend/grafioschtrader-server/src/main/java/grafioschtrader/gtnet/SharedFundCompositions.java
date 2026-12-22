package grafioschtrader.gtnet;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import grafioschtrader.connector.sector.EquityIdentifiers;
import grafioschtrader.connector.sector.EquityIssueKey.Listing;
import grafioschtrader.connector.sector.SectorShareSources;
import grafioschtrader.entities.BondIssuer;
import grafioschtrader.entities.EquityIssue;
import grafioschtrader.entities.EquityIssueListing;
import grafioschtrader.entities.FundBondHolding;
import grafioschtrader.entities.FundHolding;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.entities.SecuritySectorWeight;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1.Bond;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1.Composition;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1.Holding;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1.SleeveWeight;
import grafioschtrader.gtnet.model.FundInventoryDatasetV1.Offer;
import grafioschtrader.repository.BondIssuerJpaRepository;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.EquityIssueListingJpaRepository;
import grafioschtrader.repository.FundBondHoldingJpaRepository;
import grafioschtrader.repository.FundHoldingJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritySectorConfigJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.repository.SecuritySectorWeightJpaRepository;
import grafioschtrader.sector.SectorProfileService;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.SectorSleeve;
import grafioschtrader.types.SectorSource;

/**
 * Selects and assembles the fund compositions this installation passes on. Both datasets use the same selection, so a
 * composition is never sent that would not be offered now. The caller provides the transaction.
 */
@Component
public class SharedFundCompositions {

  private static final Set<CompositionKind> KINDS = Set.of(CompositionKind.HOLDINGS, CompositionKind.AGGREGATED,
      CompositionKind.MANUAL);

  /** Several instruments can carry one ISIN, for example in different currencies. */
  private static final Comparator<Shared> NEWEST = Comparator
      .comparing((Shared shared) -> shared.profile().getAsOfDate(), Comparator.nullsFirst(Comparator.naturalOrder()))
      .thenComparing(shared -> shared.profile().getFetchedTime())
      .thenComparing(shared -> shared.profile().getIdSecuritycurrency(), Comparator.reverseOrder());

  /**
   * One composition that may be passed on.
   *
   * @param offer   what a peer is told about it before it asks for the composition
   * @param profile published profile it is read from
   */
  record Shared(Offer offer, SecuritySectorProfile profile) {
  }

  private final SectorShareSources sources;
  private final SecurityJpaRepository securities;
  private final SecuritySectorConfigJpaRepository configs;
  private final SecuritySectorProfileJpaRepository profiles;
  private final SecuritySectorWeightJpaRepository weights;
  private final FundHoldingJpaRepository holdings;
  private final FundBondHoldingJpaRepository bondHoldings;
  private final EquityIssueJpaRepository issues;
  private final EquityIssueListingJpaRepository listings;
  private final BondIssuerJpaRepository issuers;
  private final int maxRows;

  public SharedFundCompositions(SectorShareSources sources, SecurityJpaRepository securities,
      SecuritySectorConfigJpaRepository configs, SecuritySectorProfileJpaRepository profiles,
      SecuritySectorWeightJpaRepository weights, FundHoldingJpaRepository holdings,
      FundBondHoldingJpaRepository bondHoldings, EquityIssueJpaRepository issues,
      EquityIssueListingJpaRepository listings, BondIssuerJpaRepository issuers,
      @Value("${gt.sector.gtnet.max.rows:10000}") int maxRows) {
    this.sources = sources;
    this.securities = securities;
    this.configs = configs;
    this.profiles = profiles;
    this.weights = weights;
    this.holdings = holdings;
    this.bondHoldings = bondHoldings;
    this.issues = issues;
    this.listings = listings;
    this.issuers = issuers;
    this.maxRows = maxRows;
  }

  /**
   * Finds what may be passed on for the given ISINs.
   *
   * @param isins ISINs as received, valid or not
   * @return at most one composition per valid ISIN. A private fund is missing like an unknown one
   */
  Map<String, Shared> find(Collection<String> isins) {
    Set<String> valid = isins.stream().map(EquityIdentifiers::validIsin).filter(Objects::nonNull)
        .collect(Collectors.toSet());
    if (valid.isEmpty()) {
      return Map.of();
    }
    Map<Integer, Security> funds = securities.findByIsinInAndIdTenantPrivateIsNull(valid).stream()
        .collect(Collectors.toMap(Security::getIdSecuritycurrency, Function.identity()));
    Map<Integer, SecuritySectorConfig> decisions = configs.findAllById(funds.keySet()).stream()
        .collect(Collectors.toMap(SecuritySectorConfig::getIdSecuritycurrency, Function.identity()));
    List<SecuritySectorProfile> candidates = profiles.findAllById(funds.keySet()).stream()
        .filter(profile -> isShared(funds.get(profile.getIdSecuritycurrency()),
            decisions.get(profile.getIdSecuritycurrency()), profile))
        .toList();
    Map<Integer, Integer> rows = countRows(candidates);
    Map<String, Shared> result = new HashMap<>();
    for (SecuritySectorProfile profile : candidates) {
      int count = rows.getOrDefault(profile.getIdSecuritycurrency(), 0);
      if (count <= maxRows) {
        Offer offer = offer(funds.get(profile.getIdSecuritycurrency()), profile, count);
        result.merge(offer.isin(), new Shared(offer, profile), (a, b) -> NEWEST.compare(a, b) >= 0 ? a : b);
      }
    }
    return result;
  }

  private boolean isShared(Security fund, SecuritySectorConfig config, SecuritySectorProfile profile) {
    return config != null && !config.isNeedsConfirmation() && sources.includes(profile.getSource())
        && KINDS.contains(profile.getCompositionKind()) && SectorProfileService.isExchangeable(fund, config);
  }

  private static Offer offer(Security fund, SecuritySectorProfile profile, int rows) {
    return new Offer(EquityIdentifiers.validIsin(fund.getIsin()), fund.getAssetClass().getCategoryType().name(),
        profile.getCompositionKind().name(), profile.getSource().name(), profile.getAsOfDate(),
        profile.getFetchedTime(), rows);
  }

  /** Counts the rows as they would be sent, without reading the compositions of a whole inventory. */
  private Map<Integer, Integer> countRows(List<SecuritySectorProfile> candidates) {
    Map<Integer, SectorSource> withHoldings = candidates.stream()
        .filter(profile -> profile.getCompositionKind() == CompositionKind.HOLDINGS)
        .collect(Collectors.toMap(SecuritySectorProfile::getIdSecuritycurrency, SecuritySectorProfile::getSource));
    Map<Integer, Integer> rows = new HashMap<>();
    if (!withHoldings.isEmpty()) {
      for (Object[] row : holdings.countNameable(withHoldings.keySet())) {
        rows.merge(((Number) row[0]).intValue(), ((Number) row[1]).intValue(), Integer::sum);
      }
      for (Object[] row : bondHoldings.countIssuers(withHoldings.keySet())) {
        Integer id = ((Number) row[0]).intValue();
        boolean names = sources.includesName(withHoldings.get(id));
        rows.merge(id, ((Number) row[names ? 1 : 2]).intValue(), Integer::sum);
      }
    }
    return rows;
  }

  /**
   * Assembles the message of one composition. It carries no name and no sector of an equity and only the keys of the
   * bond issuers, because those can come from a peer or a source that must not be passed on.
   *
   * @param shared selection of {@link #find} in the same transaction
   * @return the composition
   */
  Composition read(Shared shared) {
    SecuritySectorProfile profile = shared.profile();
    Offer offer = shared.offer();
    Integer id = profile.getIdSecuritycurrency();
    boolean withHoldings = profile.getCompositionKind() == CompositionKind.HOLDINGS;
    List<SecuritySectorWeight> published = weights.findByIdSecuritycurrency(id);
    List<Holding> positions = new ArrayList<>();
    double unidentified = 0.0;
    if (withHoldings) {
      unidentified = Objects.requireNonNullElse(profile.getUnidentifiedGrossWeight(), 0.0)
          + addPositions(id, positions);
    }
    List<Bond> bonds = withHoldings ? bonds(id, sources.includesName(profile.getSource())) : List.of();
    return new Composition(offer.isin(), offer.assetClass(), offer.kind(), offer.origin(), offer.asOfDate(),
        offer.fetchedTime(), positions.size() + bonds.size(), profile.getPublishedDate(), profile.getSourceVersion(),
        Objects.requireNonNullElse(profile.getRawWeightSum(), 1.0),
        published.stream().mapToDouble(SecuritySectorWeight::getGrossWeight).sum(), unidentified,
        withHoldings ? withEquityTotal(published) : published.stream().map(SharedFundCompositions::weight).toList(),
        positions, bonds);
  }

  private static SleeveWeight weight(SecuritySectorWeight row) {
    return new SleeveWeight(row.getSleeve().name(), row.getSector().name(), row.getWeight(), row.getGrossWeight());
  }

  /** The sectors of the equities are those of the issues, whatever source they come from. Only their total is sent. */
  private static List<SleeveWeight> withEquityTotal(List<SecuritySectorWeight> published) {
    Map<Boolean, List<SecuritySectorWeight>> byEquity = published.stream()
        .collect(Collectors.partitioningBy(row -> row.getSleeve() == SectorSleeve.EQUITIES));
    List<SleeveWeight> result = new ArrayList<>();
    List<SecuritySectorWeight> equities = byEquity.get(true);
    if (!equities.isEmpty()) {
      result.add(new SleeveWeight(SectorSleeve.EQUITIES.name(), null,
          equities.stream().mapToDouble(SecuritySectorWeight::getWeight).sum(),
          equities.stream().mapToDouble(SecuritySectorWeight::getGrossWeight).sum()));
    }
    byEquity.get(false).stream().map(SharedFundCompositions::weight).forEach(result::add);
    return result;
  }

  /**
   * Names each equity by its ISIN, or by its smallest unblocked listing if it has none.
   *
   * @return the gross weight of the equities whose listings are all blocked, which nothing can name
   */
  private double addPositions(Integer id, List<Holding> positions) {
    List<FundHolding> rows = holdings.findByIdSecuritycurrency(id);
    Map<Integer, String> isins = issues.findAllById(rows.stream().map(FundHolding::getIdEquityIssue).toList()).stream()
        .filter(issue -> issue.getIsin() != null)
        .collect(Collectors.toMap(EquityIssue::getIdEquityIssue, EquityIssue::getIsin));
    List<Integer> withoutIsin = rows.stream().map(FundHolding::getIdEquityIssue)
        .filter(issue -> !isins.containsKey(issue)).toList();
    Map<Integer, Listing> smallest = listings.findByIdEquityIssueInAndBlockedFalse(withoutIsin).stream()
        .collect(Collectors.toMap(EquityIssueListing::getIdEquityIssue,
            row -> new Listing(row.getMic(), row.getSymbol()),
            (first, second) -> first.key().compareTo(second.key()) <= 0 ? first : second));
    double nameless = 0.0;
    for (FundHolding row : rows) {
      String isin = isins.get(row.getIdEquityIssue());
      Listing listing = smallest.get(row.getIdEquityIssue());
      if (isin != null) {
        positions.add(new Holding(isin, null, null, row.getWeight(), row.getGrossWeight()));
      } else if (listing != null) {
        positions.add(new Holding(null, listing.mic(), listing.symbol(), row.getWeight(), row.getGrossWeight()));
      } else {
        nameless += row.getGrossWeight();
      }
    }
    return nameless;
  }

  /** @param names whether the keys built from issuer names may be sent; in an uploaded file they are texts of a user */
  private List<Bond> bonds(Integer id, boolean names) {
    List<FundBondHolding> rows = bondHoldings.findByIdSecuritycurrency(id);
    Map<Integer, String> keys = issuers
        .findAllById(rows.stream().map(FundBondHolding::getIdBondIssuer).collect(Collectors.toSet())).stream()
        .collect(Collectors.toMap(BondIssuer::getIdBondIssuer, BondIssuer::getIssuerKey));
    return rows.stream().filter(row -> names || keys.get(row.getIdBondIssuer()).startsWith("C:"))
        .map(row -> new Bond(keys.get(row.getIdBondIssuer()), row.getSleeve().name(), row.getWeight(),
            row.getGrossWeight(), row.getLocalWeight(), row.getKnownWeight()))
        .toList();
  }
}
