package grafioschtrader.gtnet;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import grafiosch.gnet.dataset.GNetDataset;
import grafiosch.gnet.dataset.GNetDatasetAnswer;
import grafiosch.gnet.dataset.IGNetDatasetProvider;
import grafioschtrader.config.FeatureConfig;
import grafioschtrader.connector.sector.EquityIdentifiers;
import grafioschtrader.connector.sector.EquityIssueKey.Listing;
import grafioschtrader.connector.sector.SectorShareSources;
import grafioschtrader.entities.EquityIssue;
import grafioschtrader.entities.EquityIssueListing;
import grafioschtrader.entities.EquityIssueListing.EquityIssueListingKey;
import grafioschtrader.entities.EquityIssueObservation;
import grafioschtrader.gtnet.model.EquitySectorDatasetV1;
import grafioschtrader.gtnet.model.EquitySectorDatasetV1.Answer;
import grafioschtrader.gtnet.model.EquitySectorDatasetV1.Equity;
import grafioschtrader.gtnet.model.EquitySectorDatasetV1.Query;
import grafioschtrader.gtnet.model.EquitySectorDatasetV1.Result;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.EquityIssueListingJpaRepository;
import grafioschtrader.repository.EquityIssueObservationJpaRepository;
import grafioschtrader.sector.EquityObservationService;
import grafioschtrader.types.CountryKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.SectorSource;

/**
 * Tells peers the sector, issuer country and name of equities in public use. Each field is sent only if its own source
 * may be shared, so nothing a peer has supplied is passed on. An issue known only from a private composition is
 * answered like an unknown one.
 */
@Component
public class EquitySectorDatasetProvider implements IGNetDatasetProvider<Query, Answer> {

  /** Sector with the source and date of the row it was taken from. */
  private record SharedSector(EconomicSector sector, SectorSource source, LocalDate asOfDate) {
  }

  private final FeatureConfig features;
  private final SectorShareSources shared;
  private final EquityIssueJpaRepository issues;
  private final EquityIssueListingJpaRepository listings;
  private final EquityIssueObservationJpaRepository observations;

  public EquitySectorDatasetProvider(FeatureConfig features, SectorShareSources shared, EquityIssueJpaRepository issues,
      EquityIssueListingJpaRepository listings, EquityIssueObservationJpaRepository observations) {
    this.features = features;
    this.shared = shared;
    this.issues = issues;
    this.listings = listings;
    this.observations = observations;
  }

  @Override
  public GNetDataset<Query, Answer> dataset() {
    return EquitySectorDatasetV1.DATASET;
  }

  @Override
  public boolean isAvailable() {
    return features.isSector();
  }

  @Override
  public int entryCount(Query query) {
    return query.queries().size();
  }

  @Override
  public GNetDatasetAnswer<Answer> answer(Query query) {
    List<EquityIssue> asked = find(query.queries());
    Set<Integer> publicUse = issues.publicUse(
        asked.stream().filter(Objects::nonNull).map(EquityIssue::getIdEquityIssue).collect(Collectors.toSet()));
    Map<Integer, List<EquityIssueObservation>> rows = observations.findByIdEquityIssueIn(publicUse).stream()
        .collect(Collectors.groupingBy(EquityIssueObservation::getIdEquityIssue));
    List<Result> results = new ArrayList<>();
    for (int position = 0; position < asked.size(); position++) {
      EquityIssue issue = asked.get(position);
      if (issue != null && publicUse.contains(issue.getIdEquityIssue())) {
        Result result = result(position, issue, rows.getOrDefault(issue.getIdEquityIssue(), List.of()));
        if (result.sector() != null || result.name() != null || result.country() != null) {
          results.add(result);
        }
      }
    }
    return new GNetDatasetAnswer<>(new Answer(results), results.size(), results.size());
  }

  /** @return the issue of each query, null where it is not known or the query does not name exactly one identifier */
  private List<EquityIssue> find(List<Equity> queries) {
    List<String> isins = new ArrayList<>();
    List<Listing> markets = new ArrayList<>();
    for (Equity query : queries) {
      boolean byListing = query != null && query.isin() == null;
      boolean byIsin = query != null && query.mic() == null && query.symbol() == null;
      isins.add(byIsin ? EquityIdentifiers.validIsin(query.isin()) : null);
      markets.add(byListing ? EquityIdentifiers.listing(query.mic(), query.symbol()) : null);
    }
    Map<String, EquityIssue> byIsin = issues
        .findByIsinIn(isins.stream().filter(Objects::nonNull).collect(Collectors.toSet())).stream()
        .collect(Collectors.toMap(EquityIssue::getIsin, Function.identity()));
    Map<Listing, Integer> byListing = listings
        .findAllById(markets.stream().filter(Objects::nonNull)
            .map(listing -> new EquityIssueListingKey(listing.mic(), listing.symbol())).collect(Collectors.toSet()))
        .stream().filter(row -> !row.isBlocked()).collect(
            Collectors.toMap(row -> new Listing(row.getMic(), row.getSymbol()), EquityIssueListing::getIdEquityIssue));
    Map<Integer, EquityIssue> listed = issues.findAllById(new HashSet<>(byListing.values())).stream()
        .collect(Collectors.toMap(EquityIssue::getIdEquityIssue, Function.identity()));
    List<EquityIssue> found = new ArrayList<>();
    for (int position = 0; position < queries.size(); position++) {
      Listing listing = markets.get(position);
      String isin = isins.get(position);
      found.add(isin != null ? byIsin.get(isin) : listing != null ? listed.get(byListing.get(listing)) : null);
    }
    return found;
  }

  private Result result(int position, EquityIssue issue, List<EquityIssueObservation> rows) {
    SharedSector sector = sector(issue, rows);
    String name = shared.includesName(issue.getNameSource()) ? issue.getName() : null;
    String country = shared.includes(issue.getCountrySource()) && issue.getCountryKind() == CountryKind.ISSUER
        ? issue.getCountryCode()
        : null;
    return sector == null ? new Result(position, null, null, null, name, country)
        : new Result(position, sector.sector().name(), sector.source().name(), sector.asOfDate(), name, country);
  }

  /** The published sector, or else that of the best source which may be shared. Null when there is none. */
  private SharedSector sector(EquityIssue issue, List<EquityIssueObservation> rows) {
    if (shared.includes(issue.getSectorSource()) && isBusinessSector(issue.getSector())) {
      return new SharedSector(issue.getSector(), issue.getSectorSource(), issue.getSectorAsOf());
    }
    return rows.stream().filter(row -> shared.includes(row.getSource()) && isBusinessSector(row.getSector()))
        .min(EquityObservationService.BY_PRECEDENCE)
        .map(row -> new SharedSector(row.getSector(), row.getSource(), row.getAsOfDate())).orElse(null);
  }

  /** Debt categories and residual weights say nothing about a company. */
  private static boolean isBusinessSector(EconomicSector sector) {
    return sector != null && sector.macroGroup() != null;
  }
}
