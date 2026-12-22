package grafioschtrader.gtnet;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import grafiosch.gnet.dataset.GNetDatasetClient;
import grafiosch.gnet.dataset.GNetDatasetContract;
import grafiosch.gnet.dataset.GNetDatasetReader;
import grafiosch.gnet.dataset.GNetDatasetResult.Failure;
import grafiosch.gnet.dataset.GNetDatasetResult.Scope;
import grafiosch.gnet.dataset.GNetDatasetResult.Success;
import grafiosch.gnet.dataset.GNetDatasetSession;
import grafiosch.gnet.dataset.GNetDatasetSupplier;
import grafioschtrader.connector.sector.ClassificationAnswer;
import grafioschtrader.connector.sector.EquityIdentifiers;
import grafioschtrader.connector.sector.EquityIssueKey.Listing;
import grafioschtrader.connector.sector.SectorSources;
import grafioschtrader.entities.EquityIssue;
import grafioschtrader.entities.EquityIssueListing;
import grafioschtrader.entities.EquityIssueObservation;
import grafioschtrader.gtnet.model.EquitySectorDatasetV1;
import grafioschtrader.gtnet.model.EquitySectorDatasetV1.Equity;
import grafioschtrader.gtnet.model.EquitySectorDatasetV1.Query;
import grafioschtrader.gtnet.model.EquitySectorDatasetV1.Result;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.EquityIssueListingJpaRepository;
import grafioschtrader.sector.EquityObservationService;
import grafioschtrader.sector.PeerClassification;
import grafioschtrader.sector.PeerClassification.Statement;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;

/**
 * Asks the GTNet peers for what the local sector sources do not know. It keeps nothing between two calls, so loads that
 * overlap do not see each other's answers. Call it outside of a transaction.
 */
@Service
public class GTNetSectorExchangeService {

  private static final Duration TIME_FOR_EQUITIES = Duration.ofMinutes(30);

  private static final GNetDatasetContract<List<Equity>, List<Result>> EQUITIES = new GNetDatasetContract<>(
      List.of(new GNetDatasetReader<>(EquitySectorDatasetV1.DATASET, Query::new,
          answer -> Objects.requireNonNull(answer.results(), "results"))));

  private final GNetDatasetClient client;
  private final SectorSources sources;
  private final EquityIssueJpaRepository issues;
  private final EquityIssueListingJpaRepository listings;
  private final EquityObservationService classification;

  public GTNetSectorExchangeService(GNetDatasetClient client, SectorSources sources, EquityIssueJpaRepository issues,
      EquityIssueListingJpaRepository listings, EquityObservationService classification) {
    this.client = client;
    this.sources = sources;
    this.issues = issues;
    this.listings = listings;
    this.classification = classification;
  }

  /**
   * Asks peer after peer, each only for the issues for which no peer before has supplied a sector known here.
   *
   * @param issueIds issues without a local sector
   * @return the answers of the issues for which at least one query was sent, empty when GTNet is not a source
   * @throws InterruptedException when the load was cancelled
   */
  public Map<Integer, PeerClassification> classify(Collection<Integer> issueIds) throws InterruptedException {
    Map<Integer, PeerClassification> answers = new HashMap<>();
    if (issueIds.isEmpty() || !sources.includes(SectorSource.GTNET)) {
      return answers;
    }
    var session = new GNetDatasetSession(TIME_FOR_EQUITIES);
    Set<Integer> finished = new HashSet<>();
    Optional<Integer> peer = nextPeer(session, finished);
    while (peer.isPresent()) {
      askPeer(session, peer.get(), issueIds.stream()
          .filter(id -> !answers.containsKey(id) || !answers.get(id).hasSector()).toList(), answers);
      finished.add(peer.get());
      peer = nextPeer(session, finished);
    }
    return answers;
  }

  private Optional<Integer> nextPeer(GNetDatasetSession session, Set<Integer> finished) {
    return client.suppliers(session, EQUITIES).stream().map(supplier -> supplier.peer().getIdGNet())
        .filter(id -> !finished.contains(id)).findFirst();
  }

  /**
   * Works through the issues in batches. The supplier is determined again for each batch, since an administrator can
   * end an agreement during a load, and a refusal excludes the peer for the rest of the session.
   */
  private void askPeer(GNetDatasetSession session, Integer idGNet, List<Integer> issueIds,
      Map<Integer, PeerClassification> answers) throws InterruptedException {
    Deque<Integer> open = new ArrayDeque<>(issueIds);
    int limit = Integer.MAX_VALUE;
    while (!open.isEmpty()) {
      if (Thread.interrupted()) {
        throw new InterruptedException();
      }
      GNetDatasetSupplier<List<Equity>, List<Result>> supplier = client.suppliers(session, EQUITIES).stream()
          .filter(s -> idGNet.equals(s.peer().getIdGNet())).findFirst().orElse(null);
      if (supplier == null) {
        return;
      }
      int size = Math.max(1, Math.min(limit, client.batchSize(supplier)));
      List<Integer> batch = open.stream().limit(size).toList();
      Map<Integer, Equity> asked = identify(batch);
      if (!asked.isEmpty()) {
        asked.keySet().forEach(id -> answers.computeIfAbsent(id, _ -> new PeerClassification()));
        switch (client.ask(session, supplier, List.copyOf(asked.values()))) {
        case Success<List<Result>>(List<Result> results) -> takeOver(idGNet, List.copyOf(asked.keySet()), results,
            answers);
        case Failure<List<Result>>(Scope scope, String _) when scope == Scope.SIZE && asked.size() > 1 -> {
          limit = batch.size() / 2;
          continue;
        }
        case Failure<List<Result>> _ -> {
          // Says nothing about the issues of the batch; what the peer stated before stays
        }
        }
      }
      batch.forEach(_ -> open.removeFirst());
    }
  }

  /**
   * Identifiers of the issues that are in public use now. They are read right before the message is sent, because an
   * instrument may have become private and an issue may have received an ISIN since the load began.
   */
  private Map<Integer, Equity> identify(List<Integer> batch) {
    Map<Integer, EquityIssue> known = issues.findAllById(issues.publicUse(batch)).stream()
        .collect(Collectors.toMap(EquityIssue::getIdEquityIssue, Function.identity()));
    List<Integer> withoutIsin = known.values().stream().filter(issue -> issue.getIsin() == null)
        .map(EquityIssue::getIdEquityIssue).toList();
    Map<Integer, Listing> smallest = listings.findByIdEquityIssueInAndBlockedFalse(withoutIsin).stream()
        .collect(Collectors.toMap(EquityIssueListing::getIdEquityIssue,
            row -> new Listing(row.getMic(), row.getSymbol()),
            (first, second) -> Comparator.comparing(Listing::key).compare(first, second) <= 0 ? first : second));
    Map<Integer, Equity> asked = new LinkedHashMap<>();
    for (Integer id : batch) {
      EquityIssue issue = known.get(id);
      Listing listing = smallest.get(id);
      if (issue != null && issue.getIsin() != null) {
        asked.put(id, new Equity(issue.getIsin(), null, null));
      } else if (listing != null) {
        asked.put(id, new Equity(null, listing.mic(), listing.symbol()));
      }
    }
    return asked;
  }

  /** A missing row is the answer that the peer does not know the issue. An invalid or repeated one is no answer. */
  private void takeOver(Integer idGNet, List<Integer> asked, List<Result> results,
      Map<Integer, PeerClassification> answers) {
    Map<Integer, List<Result>> byPosition = new HashMap<>();
    results.stream().filter(row -> row != null && row.position() != null)
        .forEach(row -> byPosition.computeIfAbsent(row.position(), _ -> new ArrayList<>()).add(row));
    LocalDate latest = LocalDate.now(ZoneOffset.UTC).plusDays(1);
    for (int position = 0; position < asked.size(); position++) {
      PeerClassification answer = answers.get(asked.get(position));
      List<Result> rows = byPosition.getOrDefault(position, List.of());
      if (rows.isEmpty()) {
        answer.add(idGNet, null);
      } else if (rows.size() == 1 && isValid(rows.getFirst(), latest)) {
        answer.add(idGNet, toStatement(idGNet, rows.getFirst()));
      }
    }
  }

  private static boolean isValid(Result row, LocalDate latest) {
    SectorSource origin = origin(row.origin());
    return (row.sector() == null || row.sector().length() <= EquityIssueObservation.RAW_KEY_LENGTH)
        && (row.name() == null || row.name().length() <= EquityIssue.NAME_LENGTH)
        && (row.country() == null || row.country().equals(EquityIdentifiers.countryCode(row.country())))
        && (row.asOfDate() == null || !row.asOfDate().isAfter(latest)) && origin != SectorSource.GTNET
        && origin != SectorSource.PROXY && origin != SectorSource.DERIVED;
  }

  private Statement toStatement(Integer idGNet, Result row) {
    String key = row.sector() == null || row.sector().isBlank() ? null : row.sector();
    var sector = classification.mappedSector(SectorSource.GTNET, new ClassificationAnswer(SectorOutcome.VALID,
        EquityObservationService.PEER_DATASET, key, null, null, null, null, 0));
    return new Statement(idGNet, sector, key, origin(row.origin()), row.asOfDate(), row.name(), row.country());
  }

  /** @return the source at the peer, null for one a newer version has introduced */
  private static SectorSource origin(String name) {
    for (SectorSource source : SectorSource.values()) {
      if (source.name().equals(name)) {
        return source;
      }
    }
    return null;
  }
}
