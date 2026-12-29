package grafioschtrader.gtnet;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import grafiosch.gnet.dataset.GNetDatasetClient;
import grafiosch.gnet.dataset.GNetDatasetContract;
import grafiosch.gnet.dataset.GNetDatasetReader;
import grafiosch.gnet.dataset.GNetDatasetResult;
import grafiosch.gnet.dataset.GNetDatasetResult.Failure;
import grafiosch.gnet.dataset.GNetDatasetResult.Scope;
import grafiosch.gnet.dataset.GNetDatasetResult.Success;
import grafiosch.gnet.dataset.GNetDatasetSession;
import grafiosch.gnet.dataset.GNetDatasetSupplier;
import grafioschtrader.common.DateBusinessHelper;
import grafioschtrader.connector.instrument.IFeedConnector.FeedSupport;
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.PeerListing.PeerFeed;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.Feed;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.FeedUse;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.Listing;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.Query;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.State;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.service.SecurityActionHintService;
import grafioschtrader.types.DistributionFrequency;

/**
 * Asks the GTNet peers how they carry many securities, with one query per batch. Only peers that offer the dataset are
 * asked. What cannot be trusted in an answer counts as not stated, and nothing is stored here. Call it outside of a
 * transaction, because every query waits for another server.
 */
@Service
public class SecurityStatePeerService {

  private static final Duration TIME_FOR_ALL = Duration.ofMinutes(5);
  private static final int MAX_FEEDS = 10;
  /** Longest URL extension of a security. */
  private static final int MAX_URL_EXTENSION = 254;

  private static final GNetDatasetContract<List<Listing>, List<State>> CONTRACT = new GNetDatasetContract<>(
      List.of(new GNetDatasetReader<>(SecurityStateDatasetV1.DATASET, Query::new,
          answer -> Objects.requireNonNull(answer.states(), "states"))));

  private final GNetDatasetClient client;
  private final SecurityJpaRepository securities;
  private final PeerConnectorMatcher connectorMatcher;

  public SecurityStatePeerService(GNetDatasetClient client, SecurityJpaRepository securities,
      PeerConnectorMatcher connectorMatcher) {
    this.client = client;
    this.securities = securities;
    this.connectorMatcher = connectorMatcher;
  }

  /**
   * What the peers stated.
   *
   * @param peers      ids of the peers that offer the dataset, whether they have answered or not
   * @param listings   the statements by security; a security is missing when no peer knows it
   * @param unanswered number of peers that did not answer the question for a security
   */
  public record PeerStates(Set<Integer> peers, Map<Integer, List<PeerListing>> listings,
      Map<Integer, Integer> unanswered) {

    public static final PeerStates NONE = new PeerStates(Set.of(), Map.of(), Map.of());

    public List<PeerListing> listingsOf(Integer idSecuritycurrency) {
      return listings.getOrDefault(idSecuritycurrency, List.of());
    }

    public int unansweredOf(Integer idSecuritycurrency) {
      return unanswered.getOrDefault(idSecuritycurrency, 0);
    }
  }

  /**
   * Asks all peers that offer the dataset.
   *
   * @param idSecuritycurrencies the securities; a private one or one without a valid ISIN is left out
   * @return the statements of the peers
   */
  public PeerStates ask(Collection<Integer> idSecuritycurrencies) {
    // Visibility, ISIN and currency are read here, right before sending
    Map<Listing, Integer> asked = new LinkedHashMap<>();
    securities.findAllById(idSecuritycurrencies).stream().filter(SecurityActionHintService::isEligible)
        .forEach(security -> asked.put(toListing(security), security.getIdSecuritycurrency()));
    if (asked.isEmpty()) {
      return PeerStates.NONE;
    }
    GNetDatasetSession session = new GNetDatasetSession(TIME_FOR_ALL);
    Set<Integer> peers = new HashSet<>();
    Map<Integer, List<PeerListing>> listings = new HashMap<>();
    Map<Integer, Integer> unanswered = new HashMap<>();
    List<Listing> all = List.copyOf(asked.keySet());
    for (GNetDatasetSupplier<List<Listing>, List<State>> supplier : client.suppliers(session, CONTRACT)) {
      peers.add(supplier.peer().getIdGNet());
      Set<Listing> open = new HashSet<>(all);
      int batchSize = client.batchSize(supplier);
      boolean goOn = true;
      for (int start = 0; goOn && start < all.size(); start += batchSize) {
        goOn = ask(session, supplier, all.subList(start, Math.min(all.size(), start + batchSize)), open,
            state -> listings
                .computeIfAbsent(asked.get(new Listing(state.isin(), state.currency())), _ -> new ArrayList<>())
                .add(toPeerListing(supplier.peer().getDomainRemoteName(), state)));
      }
      open.forEach(listing -> unanswered.merge(asked.get(listing), 1, Integer::sum));
    }
    return new PeerStates(peers, listings, unanswered);
  }

  private static Listing toListing(Security security) {
    return new Listing(security.getIsin(), security.getCurrency());
  }

  /**
   * Asks one peer for some securities, for fewer at a time when its answer becomes too large.
   *
   * @param open the securities without an answer, from which the answered ones are removed
   * @param use  receives every usable statement
   * @return false when the peer need not be asked any further in this run
   */
  private boolean ask(GNetDatasetSession session, GNetDatasetSupplier<List<Listing>, List<State>> supplier,
      List<Listing> batch, Set<Listing> open, Consumer<State> use) {
    GNetDatasetResult<List<State>> result = client.ask(session, supplier, batch);
    return switch (result) {
    case Success<List<State>>(List<State> states) -> {
      open.removeAll(batch);
      requestedOnce(states, batch).forEach(use);
      yield true;
    }
    case Failure<List<State>>(Scope scope, String _) when scope == Scope.SIZE && batch.size() > 1 -> {
      int middle = batch.size() / 2;
      yield ask(session, supplier, batch.subList(0, middle), open, use)
          && ask(session, supplier, batch.subList(middle, batch.size()), open, use);
    }
    case Failure<List<State>>(Scope scope, String _) -> scope == Scope.QUERY || scope == Scope.SIZE;
    };
  }

  /** The states of requested securities; one stated several times contradicts itself and is left out. */
  private static List<State> requestedOnce(List<State> states, List<Listing> batch) {
    Set<Listing> requested = Set.copyOf(batch);
    return states.stream().filter(Objects::nonNull)
        .collect(Collectors.groupingBy(state -> new Listing(state.isin(), state.currency()))).entrySet().stream()
        .filter(e -> requested.contains(e.getKey()) && e.getValue().size() == 1).map(e -> e.getValue().getFirst())
        .toList();
  }

  // ---- checks of a received state

  private PeerListing toPeerListing(String domain, State state) {
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    LocalDate lastPrice = plausible(state.lastPriceDate(), today);
    return new PeerListing(domain, plausible(state.activeToDate(), LocalDate.MAX), lastPrice,
        Boolean.TRUE.equals(state.replaced()), lastPrice == null ? null : true, validMic(state.mic()),
        parse(DistributionFrequency.class, state.distributionFrequency()).orElse(null),
        plausible(state.noDataSince(), today), plausible(state.noTradingSince(), LocalDate.MAX),
        toFeeds(state.feeds()));
  }

  private static LocalDate plausible(LocalDate date, LocalDate latest) {
    return date == null || date.isBefore(DateBusinessHelper.getOldestTradingDayAsLocalDate()) || date.isAfter(latest)
        ? null
        : date;
  }

  private static String validMic(String mic) {
    return mic != null && mic.matches("[A-Z0-9]{4}") ? mic : null;
  }

  private static <E extends Enum<E>> Optional<E> parse(Class<E> type, String name) {
    try {
      return Optional.of(Enum.valueOf(type, String.valueOf(name)));
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }

  private List<PeerFeed> toFeeds(List<Feed> feeds) {
    if (feeds == null) {
      return List.of();
    }
    Map<FeedUse, List<Feed>> byUse = new LinkedHashMap<>();
    feeds.stream().limit(MAX_FEEDS).filter(Objects::nonNull).forEach(feed -> parse(FeedUse.class, feed.use())
        .ifPresent(use -> byUse.computeIfAbsent(use, _ -> new ArrayList<>()).add(feed)));
    return byUse.entrySet().stream().filter(e -> e.getValue().size() == 1)
        .map(e -> toFeed(e.getKey(), e.getValue().getFirst())).toList();
  }

  private PeerFeed toFeed(FeedUse use, Feed feed) {
    String urlExtension = feed.urlExtension() == null || feed.urlExtension().isBlank() ? null
        : feed.urlExtension().trim();
    String idConnector = urlExtension != null && urlExtension.length() > MAX_URL_EXTENSION ? null
        : connectorMatcher.match(feed.family(), feed.domainUrl(), feed.regexUrlPattern(), feedSupportOf(use))
            .orElse(null);
    return new PeerFeed(use, idConnector, urlExtension, Boolean.TRUE.equals(feed.failing()));
  }

  private static FeedSupport feedSupportOf(FeedUse use) {
    return switch (use) {
    case HISTORY -> FeedSupport.FS_HISTORY;
    case INTRADAY -> FeedSupport.FS_INTRA;
    case DIVIDEND -> FeedSupport.FS_DIVIDEND;
    };
  }
}
