package grafioschtrader.sector;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.connector.sector.ClassificationAnswer;
import grafioschtrader.connector.sector.EquityIdentifiers;
import grafioschtrader.connector.sector.EquityIssueKey.Listing;
import grafioschtrader.connector.sector.FinanceDatabaseSectorConnector;
import grafioschtrader.connector.sector.PeerContent.Position;
import grafioschtrader.connector.sector.RawPosition;
import grafioschtrader.entities.EquityIssue;
import grafioschtrader.entities.EquityIssueListing;
import grafioschtrader.entities.EquityIssueListing.EquityIssueListingKey;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.StockexchangeMic;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.EquityIssueListingJpaRepository;
import grafioschtrader.repository.ProviderValueMapJpaRepository;
import grafioschtrader.repository.StockexchangeMicJpaRepository;
import grafioschtrader.sector.SectorMappings.Issue;
import grafioschtrader.sector.SectorMappings.SectorKey;
import grafioschtrader.types.CommodityGroup;
import grafioschtrader.types.CommodityType;
import grafioschtrader.types.CompanyKeyOrigin;
import grafioschtrader.types.CountryKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.HoldingType;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;

/**
 * Resolves a composition inside its publication transaction. A listing-only issue can acquire an ISIN later. The same
 * resolver serves direct equities, so an issuer file never has to create a tradable security.
 */
@Service
@Transactional
public class EquityIssueService {
  private static final Logger log = LoggerFactory.getLogger(EquityIssueService.class);

  private final EquityIssueJpaRepository issues;
  private final EquityIssueListingJpaRepository listings;
  private final ProviderValueMapJpaRepository mappings;
  private final FinanceDatabaseSectorConnector financeDatabase;
  private final EquityIssueMerger merger;
  private final EquityObservationService classification;
  private final StockexchangeMicJpaRepository exchanges;
  private final int maxNewIssues;
  private final int maxBondIssuers;

  public EquityIssueService(EquityIssueJpaRepository issues, EquityIssueListingJpaRepository listings,
      ProviderValueMapJpaRepository mappings, FinanceDatabaseSectorConnector financeDatabase, EquityIssueMerger merger,
      EquityObservationService classification, StockexchangeMicJpaRepository exchanges,
      @Value("${gt.sector.holdings.file.max.new.issues:2000}") int maxNewIssues,
      @Value("${gt.sector.holdings.file.max.rows:5000}") int maxBondIssuers) {
    this.maxBondIssuers = maxBondIssuers;
    this.maxNewIssues = maxNewIssues;
    this.issues = issues;
    this.listings = listings;
    this.mappings = mappings;
    this.financeDatabase = financeDatabase;
    this.merger = merger;
    this.classification = classification;
    this.exchanges = exchanges;
  }

  /**
   * Builds the source-specific snapshot consumed by the sector calculator. Resolve explicit ISINs first so that
   * listing-only rows in the same file already see any merges. Read the final sectors after all observations.
   *
   * @param source      issuer or file source
   * @param rows        source positions with their original identifiers
   * @param asOfDate    effective date of the file, if known
   * @param privateFile link solely by ISIN and keep all other file data on the fund
   * @return provider mappings and the unambiguously identified public equities
   */
  public SectorMappings resolveHoldings(SectorSource source, List<RawPosition> rows, LocalDate asOfDate,
      boolean privateFile) {
    Map<String, HoldingType> types = new HashMap<>();
    Map<String, String> markets = new HashMap<>();
    Map<String, String> countries = new HashMap<>();
    Map<SectorKey, EconomicSector> sectors = new HashMap<>();
    for (var mapping : mappings.findBySource(source.getValue())) {
      switch (mapping.getDataset()) {
      case "exchange" -> markets.put(mapping.getProviderKey(), mapping.getTarget());
      case "assetClass" -> types.put(mapping.getProviderKey(), HoldingType.valueOf(mapping.getTarget()));
      case EquityObservationService.COUNTRY -> countries.put(mapping.getProviderKey(), mapping.getTarget());
      case CommodityMappings.GROUP_DATASET, CommodityMappings.TYPE_DATASET -> {
      }
      default -> sectors.put(new SectorKey(mapping.getDataset(), mapping.getProviderKey()),
          EconomicSector.valueOf(mapping.getTarget()));
      }
    }
    record Position(RawPosition row, String isin) {
    }
    List<Position> equities = new ArrayList<>();
    for (RawPosition row : rows) {
      // An explicit asset class takes precedence over any coincidental listing or issuer ticker of a bond.
      if (row.assetClassKey() != null && types.get(row.assetClassKey()) != HoldingType.EQUITY) {
        continue;
      }
      String isin = EquityIdentifiers.validIsin(row.isin());
      if (row.assetClassKey() != null || knownEquity(source, isin)) {
        equities.add(new Position(row, isin));
      }
    }
    equities.sort(Comparator.comparing(position -> position.isin() == null));
    ImportBudget budget = source == SectorSource.HOLDINGS_FILE ? new ImportBudget(privateFile) : null;
    Map<RawPosition, EquityIssue> resolved = new HashMap<>();
    for (Position position : equities) {
      RawPosition row = position.row();
      Listing listing = privateFile ? null : EquityIdentifiers.listing(markets.get(row.exchange()), row.ticker());
      EquityIssue issue = resolve(position.isin(), listing, row.ticker(), source, budget);
      if (issue != null) {
        if (!privateFile) {
          observeFileRow(source, row, asOfDate, issue);
        }
        resolved.put(row, issue);
      }
    }
    Map<RawPosition, Issue> snapshot = new HashMap<>();
    resolved.forEach((row, issue) -> snapshot.put(row, snapshot(issue)));
    return new SectorMappings(types, sectors, snapshot, privateFile, countries, maxBondIssuers);
  }

  /**
   * Loads the immutable commodity group and concrete commodity type mappings configured for one source.
   *
   * @param source connector source
   * @return normalised lookup table for {@link CommodityCalculator}
   */
  @Transactional(readOnly = true)
  public CommodityMappings loadCommodityMappings(SectorSource source) {
    Map<String, CommodityGroup> groups = new HashMap<>();
    Map<String, CommodityType> types = new HashMap<>();
    for (var mapping : mappings.findBySource(source.getValue())) {
      String key = CommodityMappings.normalizeKey(mapping.getProviderKey());
      if (key == null) {
        continue;
      }
      if (CommodityMappings.GROUP_DATASET.equals(mapping.getDataset())) {
        groups.put(key, CommodityGroup.valueOf(mapping.getTarget()));
      } else if (CommodityMappings.TYPE_DATASET.equals(mapping.getDataset())) {
        CommodityType type = CommodityType.valueOf(mapping.getTarget());
        if (type.isConcrete()) {
          types.put(key, type);
        }
      }
    }
    return new CommodityMappings(groups, types);
  }

  /**
   * Resolves the equities of a GTNet peer by ISIN or listing. The peer states no name and no sector, so nothing is
   * observed: a new issue is classified like every other one. An ISIN comes first, as in a file.
   *
   * @param positions validated positions; one without a usable identifier stays unresolved
   * @return the issues found or created
   */
  public Map<Position, Issue> resolvePeer(List<Position> positions) {
    Set<String> markets = exchanges
        .findAllById(positions.stream().map(Position::listing).filter(Objects::nonNull).map(Listing::mic)
            .collect(Collectors.toSet()))
        .stream().map(StockexchangeMic::getMic).collect(Collectors.toSet());
    Map<Position, EquityIssue> resolved = new HashMap<>();
    positions.stream()
        .filter(row -> row.isin() != null || row.listing() != null && markets.contains(row.listing().mic()))
        .sorted(Comparator.comparing(row -> row.isin() == null)).forEach(row -> {
          EquityIssue issue = resolve(row.isin(), row.listing(), row.listing() == null ? null : row.listing().symbol(),
              SectorSource.GTNET, null);
          if (issue != null) {
            resolved.put(row, issue);
          }
        });
    Map<Position, Issue> snapshot = new HashMap<>();
    resolved.forEach((row, issue) -> snapshot.put(row, snapshot(issue)));
    return snapshot;
  }

  private boolean knownEquity(SectorSource source, String isin) {
    if (source != SectorSource.EULERPOOL) {
      return false;
    }
    return isin != null && (issues.findByIsin(isin).isPresent() || financeDatabase.containsEquity(isin));
  }

  private Issue snapshot(EquityIssue issue) {
    String smallest = null;
    if (issue.getIsin() == null) {
      smallest = listings.findByIdEquityIssue(issue.getIdEquityIssue()).stream().filter(row -> !row.isBlocked())
          .map(row -> new Listing(row.getMic(), row.getSymbol()).key()).min(String::compareTo).orElseThrow();
    }
    return new Issue(issue.getIdEquityIssue(), issue.getIsin(), smallest, issue.getSector());
  }

  private void observeFileRow(SectorSource source, RawPosition row, LocalDate asOfDate, EquityIssue issue) {
    if (issue.getName() == null && row.name() != null) {
      issue.setName(row.displayName(EquityIssue.NAME_LENGTH), source);
    }
    if (row.sectorKey() != null || row.country() != null) {
      var answer = new ClassificationAnswer(SectorOutcome.VALID, "sector", row.sectorKey(), null, row.country(),
          asOfDate, null, 0);
      classification.record(issue, source, answer, CountryKind.LOCATION_OF_RISK);
      classification.select(issue);
    }
  }

  /**
   * Links a public direct equity by ISIN and its own exchange. Private instruments never obtain an issue here.
   *
   * @param security public direct equity from the load scope
   * @return identified issue, or null for a private, ambiguous or unidentified position
   */
  public EquityIssue resolveDirect(Security security) {
    if (security.getIdTenantPrivate() != null) {
      return null;
    }
    String mic = security.getStockexchange() == null ? null : security.getStockexchange().getMic();
    String symbol = security.getTickerSymbol();
    var issue = resolve(EquityIdentifiers.validIsin(security.getIsin()), EquityIdentifiers.listing(mic, symbol), symbol,
        SectorSource.DERIVED, null);
    if (issue != null && issue.getIdSecuritycurrency() == null) {
      issue.setIdSecuritycurrency(security.getIdSecuritycurrency());
    }
    return issue;
  }

  /** Count actual inserts, never repeated rows, existing issues or merges. */
  private final class ImportBudget {
    private final boolean privateFile;
    private int created;

    private ImportBudget(boolean privateFile) {
      this.privateFile = privateFile;
    }

    void reserve() {
      if (++created > maxNewIssues) {
        throw new DataViolationException("sector.holdings.file", "gt.sector.file.issues",
            new Object[] { maxNewIssues });
      }
    }
  }

  private EquityIssue resolve(String isin, Listing listing, String rawSymbol, SectorSource source,
      ImportBudget budget) {
    if (isin == null && listing == null) {
      return null;
    }
    EquityIssueListing link = null;
    EquityIssue listed = null;
    if (listing != null) {
      link = listings.findById(new EquityIssueListingKey(listing.mic(), listing.symbol())).orElse(null);
      if (link != null) {
        if (!link.isBlocked()) {
          listed = issues.findForUpdate(link.getIdEquityIssue()).orElseThrow();
          if (listed.getIsin() != null && isin != null && !isin.equals(listed.getIsin())) {
            link.setBlocked(true);
          }
        }
        if (link.isBlocked()) {
          // The listing names another issue than the ISIN, for example after the issuer changed its ISIN. The ISIN
          // is the stronger identifier: resolve by it alone and neither use nor merge the listing's issue.
          return isin == null ? null : reconcile(isin, null, budget);
        }
        if (listed.getIsin() != null) {
          return listed;
        }
      }
      var match = financeDatabase.resolve(listing, isin);
      if (match.ambiguous()) {
        return null;
      }
      isin = match.isin();
    }
    EquityIssue issue = reconcile(isin, listed, budget);
    if (issue == null) {
      return null;
    }
    if (listing != null && link == null) {
      var created = new EquityIssueListing();
      created.setIdEquityIssue(issue.getIdEquityIssue());
      created.setMic(listing.mic());
      created.setSymbol(listing.symbol());
      created.setRawSymbol(rawSymbol.strip());
      created.setSource(source);
      listings.save(created);
    }
    return issue;
  }

  /** Recheck listing-only issues against the new snapshot and apply the same merge rules as on re-import. */
  EquityIssue resolveAfterRefresh(Integer id) {
    EquityIssue issue = issues.findForUpdate(id).orElse(null);
    if (issue == null || issue.getIsin() != null) {
      return issue;
    }
    String isin = null;
    for (var row : listings.findByIdEquityIssue(id)) {
      if (!row.isBlocked()) {
        var match = financeDatabase.resolve(new Listing(row.getMic(), row.getSymbol()), isin);
        if (match.ambiguous()) {
          return null;
        }
        isin = match.isin();
      }
    }
    return isin == null ? issue : reconcile(isin, issue, null);
  }

  /**
   * Loads the last local FinanceDatabase snapshot after a restart, so that a blocked merge can be traced or retried.
   *
   * @return whether the FinanceDatabase source is enabled and its index could be read
   */
  public boolean loadIndex() {
    if (!financeDatabase.isAvailable()) {
      return false;
    }
    try {
      financeDatabase.loadCached();
      return true;
    } catch (IOException e) {
      log.warn("Cached FinanceDatabase index unreadable", e);
      return false;
    }
  }

  /**
   * Finds the other issue of a blocked merge without changing anything. Only a listing-only issue starts a merge, so
   * its listings are resolved again through the local FinanceDatabase index.
   *
   * @param listingOnly issue without ISIN
   * @return the issue that owns the resolved ISIN, or null when none is known or the listings are ambiguous
   */
  @Transactional(readOnly = true)
  public Integer mergePartner(EquityIssue listingOnly) {
    if (listingOnly.getIsin() != null || !financeDatabase.isAvailable()) {
      return null;
    }
    String isin = null;
    for (var row : listings.findByIdEquityIssue(listingOnly.getIdEquityIssue())) {
      if (!row.isBlocked()) {
        var match = financeDatabase.resolve(new Listing(row.getMic(), row.getSymbol()), isin);
        if (match.ambiguous()) {
          return null;
        }
        isin = match.isin();
      }
    }
    return isin == null ? null : issues.findByIsin(isin).map(EquityIssue::getIdEquityIssue).orElse(null);
  }

  private EquityIssue reconcile(String isin, EquityIssue listed, ImportBudget budget) {
    EquityIssue identified = isin == null ? null : issues.findByIsinForUpdate(isin).orElse(null);
    if (identified != null && listed != null) {
      return merger.merge(listed, identified) ? identified : null;
    }
    EquityIssue issue = identified != null ? identified : listed;
    if (issue == null) {
      if (budget != null) {
        budget.reserve();
      }
      issue = new EquityIssue();
      issue.setUpdatedTime(LocalDateTime.now(ZoneOffset.UTC));
      issue.setClassifyDue(LocalDate.now(ZoneOffset.UTC));
    }
    if (isin != null) {
      if (issue.getIsin() == null) {
        issue.setIsin(isin);
        issue.setClassifyDue(LocalDate.now(ZoneOffset.UTC));
        if (listed != null) {
          classification.markDependentProfiles(listed.getIdEquityIssue());
        }
      }
      if (issue.getIdSecuritycurrency() == null && (budget == null || !budget.privateFile)) {
        issue.setIdSecuritycurrency(issues.findGlobalSecurity(isin));
      }
      CompanyKeys.propose(issue);
    }
    return issue.getIdEquityIssue() == null ? issues.save(issue) : issue;
  }

  /** Removes identities left behind by a replaced composition while preserving every manual decision. */
  public int deleteUnreferenced() {
    return issues.deleteUnreferenced(SectorSource.MANUAL.getValue(), CompanyKeyOrigin.CUSIP_ISSUER.getValue());
  }
}
