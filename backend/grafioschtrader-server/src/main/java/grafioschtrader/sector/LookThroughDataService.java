package grafioschtrader.sector;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.connector.sector.EquityIdentifiers;
import grafioschtrader.entities.EquityIssue;
import grafioschtrader.entities.EquityIssueListing;
import grafioschtrader.entities.EquityIssueListing.EquityIssueListingKey;
import grafioschtrader.entities.FundBondHolding;
import grafioschtrader.entities.FundHolding;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import grafioschtrader.repository.BondIssuerJpaRepository;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.EquityIssueListingJpaRepository;
import grafioschtrader.repository.FundBondHoldingJpaRepository;
import grafioschtrader.repository.FundHoldingJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.sector.LookThroughCalculator.BondHolding;
import grafioschtrader.sector.LookThroughCalculator.Composition;
import grafioschtrader.sector.LookThroughCalculator.Holding;
import grafioschtrader.sector.LookThroughCalculator.Issue;
import grafioschtrader.sector.LookThroughCalculator.Issuer;
import grafioschtrader.sector.LookThroughCalculator.Position;
import grafioschtrader.sector.LookThroughCalculator.PositionKind;
import grafioschtrader.sector.SectorReportDataService.Classification;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.CountryKind;
import grafioschtrader.types.SpecialInvestmentInstruments;

/**
 * Reads published compositions, equity issues and bond issuers for the look-through. The read access to every position
 * and proxy chain is checked by {@link SectorReportDataService#load}, which also supplies the published sector weights,
 * so the company and sector figures use the same publication.
 */
@Service
public class LookThroughDataService {
  private final SectorReportDataService data;
  private final SecuritySectorProfileJpaRepository profiles;
  private final FundHoldingJpaRepository holdings;
  private final EquityIssueJpaRepository issues;
  private final EquityIssueListingJpaRepository listings;
  private final FundBondHoldingJpaRepository bondHoldings;
  private final BondIssuerJpaRepository issuers;

  public LookThroughDataService(SectorReportDataService data, SecuritySectorProfileJpaRepository profiles,
      FundHoldingJpaRepository holdings, EquityIssueJpaRepository issues, EquityIssueListingJpaRepository listings,
      FundBondHoldingJpaRepository bondHoldings, BondIssuerJpaRepository issuers) {
    this.data = data;
    this.profiles = profiles;
    this.holdings = holdings;
    this.issues = issues;
    this.listings = listings;
    this.bondHoldings = bondHoldings;
    this.issuers = issuers;
  }

  /**
   * Input of the look-through calculation.
   *
   * @param positions       positions with their kind, issue link and composition
   * @param issues          every issue referred to by a position or a holding
   * @param classifications published sector classification by security id, for the report information
   */
  public record LookThroughInput(List<Position> positions, Map<Integer, Issue> issues,
      Map<Integer, Classification> classifications) {
  }

  /**
   * Prepares the positions of the authorized reporting scope for the look-through.
   *
   * @param summaries    positions after valuation in the reporting currency
   * @param includeBonds read bond issuers only for reports that use them
   * @return positions, issues and classifications from one consistent read
   */
  @Transactional(readOnly = true)
  public LookThroughInput load(List<SecurityPositionSummary> summaries, boolean includeBonds) {
    Map<Integer, Classification> classifications = data.load(summaries);
    Map<Integer, Security> instruments = new LinkedHashMap<>();
    summaries.stream().map(SecurityPositionSummary::getSecurity)
        .filter(s -> s.getId() > 0 && (!s.isMarginInstrument() || SectorProxyService.classifiableCfd(s)))
        .forEach(s -> instruments.putIfAbsent(s.getId(), s));
    Map<Integer, SecuritySectorProfile> published = profiles.findAllById(instruments.keySet()).stream()
        .collect(Collectors.toMap(SecuritySectorProfile::getIdSecuritycurrency, Function.identity()));
    List<Integer> fundIds = instruments.values().stream()
        .filter(s -> lookedThrough(kind(s)) && published.containsKey(s.getId())).map(Security::getId).toList();
    Map<Integer, List<Holding>> compositions = new HashMap<>();
    if (!fundIds.isEmpty()) {
      for (FundHolding row : holdings.findByIdSecuritycurrencyIn(fundIds)) {
        compositions.computeIfAbsent(row.getIdSecuritycurrency(), _ -> new ArrayList<>()).add(new Holding(
            row.getIdEquityIssue(), row.getWeight(), row.getGrossWeight(), row.getFileName(), row.getFileSector()));
      }
    }
    Map<Integer, Integer> directIssues = directIssues(instruments.values(), published);
    Set<Integer> issueIds = new HashSet<>(directIssues.values());
    compositions.values().forEach(rows -> rows.forEach(h -> issueIds.add(h.idEquityIssue())));
    Map<Integer, Issue> issueMap = issues.findAllById(issueIds).stream()
        .collect(Collectors.toMap(EquityIssue::getIdEquityIssue, LookThroughDataService::issue));
    BondData bonds = includeBonds ? loadBonds(fundIds, classifications) : new BondData(Map.of(), Map.of());
    List<Position> positions = summaries.stream().map(summary -> position(summary,
        classifications.get(summary.getSecurity().getId()), published, compositions, directIssues, bonds)).toList();
    return new LookThroughInput(positions, issueMap, classifications);
  }

  private record BondData(Map<Integer, Issuer> issuers, Map<Integer, List<BondHolding>> holdings) {
  }

  /**
   * Resolve direct and indirect references in one batch, after the position and proxy access checks. An issuer known
   * only from a GTNet peer has no name and is shown with its key.
   */
  private BondData loadBonds(List<Integer> fundIds, Map<Integer, Classification> classifications) {
    List<FundBondHolding> rows = fundIds.isEmpty() ? List.of() : bondHoldings.findByIdSecuritycurrencyIn(fundIds);
    Set<Integer> ids = classifications.values().stream().map(Classification::idBondIssuer).filter(Objects::nonNull)
        .collect(Collectors.toSet());
    rows.forEach(row -> ids.add(row.getIdBondIssuer()));
    Map<Integer, Issuer> byId = new HashMap<>();
    issuers.findAllById(ids).forEach(i -> byId.put(i.getIdBondIssuer(),
        new Issuer(i.getIdBondIssuer(), i.getName() == null ? i.getIssuerKey() : i.getName(), i.getSector(),
            i.getCompanyKey(), i.getCountryCode(), i.getCountryKind() == CountryKind.LOCATION_OF_RISK)));
    Map<Integer, List<BondHolding>> byFund = new HashMap<>();
    for (var row : rows) {
      byFund.computeIfAbsent(row.getIdSecuritycurrency(), _ -> new ArrayList<>())
          .add(new BondHolding(byId.get(row.getIdBondIssuer()), row.getSleeve(), row.getWeight(), row.getGrossWeight(),
              row.getLocalWeight(), row.getKnownWeight()));
    }
    return new BondData(byId, byFund);
  }

  static PositionKind kind(Security security) {
    if (security.getId() < 0) {
      return PositionKind.CASH;
    }
    if (SectorProxyService.classifiableCfd(security)) {
      return PositionKind.CFD;
    }
    if (security.isMarginInstrument()) {
      return PositionKind.MARGIN;
    }
    if (!security.isDerivedInstrument() && security.getAssetClass()
        .getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.DIRECT_INVESTMENT) {
      if (security.isStockAndDirectInvestment()) {
        return security.getIdTenantPrivate() == null ? PositionKind.DIRECT_EQUITY : PositionKind.PRIVATE_EQUITY;
      }
      return PositionKind.DIRECT_NON_EQUITY;
    }
    return PositionKind.FUND;
  }

  private static Position position(SecurityPositionSummary summary, Classification classification,
      Map<Integer, SecuritySectorProfile> published, Map<Integer, List<Holding>> compositions,
      Map<Integer, Integer> directIssues, BondData bonds) {
    Security security = summary.getSecurity();
    PositionKind kind = kind(security);
    Composition composition = null;
    if (lookedThrough(kind) && published.containsKey(security.getId())) {
      var profile = published.get(security.getId());
      Double nonEquity = profile.getNonEquityWeight();
      composition = new Composition(compositions.getOrDefault(security.getId(), List.of()),
          bonds.holdings().getOrDefault(security.getId(), List.of()), nonEquity == null ? 0 : nonEquity,
          profile.getGrossWeight() == null ? 1.0 : profile.getGrossWeight());
    }
    Integer issuer = classification == null ? null : classification.idBondIssuer();
    return new Position(security.getId(), security.getName(), summary.accountValueSecurityMC,
        security.getLeverageFactor(), kind, directIssues.get(security.getId()), composition,
        classification == null ? Map.of() : classification.weights(),
        classification == null ? null : classification.profile(), issuerCountry(security, kind),
        security.getAssetClass().getCategoryType(),
        kind != PositionKind.CASH && SectorReportDataService.outsideClassification(security),
        issuer == null ? null : bonds.issuers().get(issuer), security.getIdTenantPrivate() != null,
        classification == null ? null : classification.privateBondIssuerName(),
        SectorReportDataService.positionExposure(summary),
        kind == PositionKind.DIRECT_NON_EQUITY ? security.getCurrency() : null);
  }

  /** A fund and a CFD are both distributed by the copied composition. The overlap of funds stays limited to funds. */
  private static boolean lookedThrough(PositionKind kind) {
    return kind == PositionKind.FUND || kind == PositionKind.CFD;
  }

  /**
   * The issuer country of a held security counts for a direct equity, a private equity and a direct non-equity
   * investment such as a direct bond. A fund's own country is its domicile, which says nothing about where it invests.
   */
  static String issuerCountry(Security security, PositionKind kind) {
    boolean direct = kind == PositionKind.DIRECT_EQUITY || kind == PositionKind.PRIVATE_EQUITY
        || kind == PositionKind.DIRECT_NON_EQUITY;
    return direct ? EquityIdentifiers.countryCode(security.getIssuerCountry()) : null;
  }

  /**
   * Links each public direct equity to its issue: the issue its profile names, else the issue of its ISIN, so every GT
   * security of that ISIN counts, else the issue of its exchange and full symbol unless that listing is blocked.
   */
  private Map<Integer, Integer> directIssues(Collection<Security> instruments,
      Map<Integer, SecuritySectorProfile> published) {
    Map<Integer, Integer> result = new HashMap<>();
    Map<Integer, String> isins = new HashMap<>();
    Map<Integer, EquityIssueListingKey> listingKeys = new HashMap<>();
    for (Security security : instruments) {
      if (kind(security) != PositionKind.DIRECT_EQUITY) {
        continue;
      }
      SecuritySectorProfile profile = published.get(security.getId());
      if (profile != null && profile.getCompositionKind() == CompositionKind.ISSUE
          && profile.getIdCompositionSecuritycurrency() == null && profile.getIdEquityIssue() != null) {
        result.put(security.getId(), profile.getIdEquityIssue());
        continue;
      }
      String isin = EquityIdentifiers.validIsin(security.getIsin());
      if (isin != null) {
        isins.put(security.getId(), isin);
      } else {
        var listing = EquityIdentifiers.listing(
            security.getStockexchange() == null ? null : security.getStockexchange().getMic(),
            security.getTickerSymbol());
        if (listing != null) {
          listingKeys.put(security.getId(), new EquityIssueListingKey(listing.mic(), listing.symbol()));
        }
      }
    }
    addByIsin(result, isins);
    addByListing(result, listingKeys);
    return result;
  }

  private void addByIsin(Map<Integer, Integer> result, Map<Integer, String> isins) {
    if (!isins.isEmpty()) {
      Map<String, Integer> byIsin = issues.findByIsinIn(new HashSet<>(isins.values())).stream()
          .collect(Collectors.toMap(EquityIssue::getIsin, EquityIssue::getIdEquityIssue));
      isins.forEach((id, isin) -> {
        if (byIsin.containsKey(isin)) {
          result.put(id, byIsin.get(isin));
        }
      });
    }
  }

  private void addByListing(Map<Integer, Integer> result, Map<Integer, EquityIssueListingKey> listingKeys) {
    if (!listingKeys.isEmpty()) {
      Map<EquityIssueListingKey, Integer> byListing = listings.findAllById(new HashSet<>(listingKeys.values())).stream()
          .filter(l -> !l.isBlocked()).collect(Collectors
              .toMap(l -> new EquityIssueListingKey(l.getMic(), l.getSymbol()), EquityIssueListing::getIdEquityIssue));
      listingKeys.forEach((id, key) -> {
        Integer issue = byListing.get(key);
        if (issue != null) {
          result.put(id, issue);
        }
      });
    }
  }

  static Issue issue(EquityIssue issue) {
    return new Issue(issue.getIdEquityIssue(), issue.getIsin(), issue.getName(), issue.getSector(),
        issue.getCompanyKey(), issue.getCountryCode(), issue.getCountryKind() == CountryKind.LOCATION_OF_RISK,
        issue.getIdSecuritycurrency());
  }

  /** Funds of the positions with a published profile and a value, each once, for the overlap matrix. */
  public static List<Position> heldFunds(List<Position> positions) {
    return LookThroughCalculator.combine(positions, false).stream()
        .filter(p -> p.kind() == PositionKind.FUND && p.composition() != null).toList();
  }
}
