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
import java.util.stream.Stream;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import grafiosch.gnet.dataset.GNetDatasetClient;
import grafiosch.gnet.dataset.GNetDatasetContract;
import grafiosch.gnet.dataset.GNetDatasetReader;
import grafiosch.gnet.dataset.GNetDatasetResult.Failure;
import grafiosch.gnet.dataset.GNetDatasetResult.Scope;
import grafiosch.gnet.dataset.GNetDatasetResult.Success;
import grafiosch.gnet.dataset.GNetDatasetSession;
import grafiosch.gnet.dataset.GNetDatasetSupplier;
import grafioschtrader.connector.sector.CompositionAnswer;
import grafioschtrader.connector.sector.EquityIdentifiers;
import grafioschtrader.connector.sector.SectorSources;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1.Composition;
import grafioschtrader.gtnet.model.FundInventoryDatasetV1;
import grafioschtrader.gtnet.model.FundInventoryDatasetV1.Offer;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.sector.PeerCompositionValidator;
import grafioschtrader.sector.PeerCompositionValidator.Limits;
import grafioschtrader.sector.SectorPublicationPolicy;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.WeightBasis;
import grafioschtrader.types.WeightUnit;

/**
 * Asks the GTNet peers which funds they have, and later for the composition of a single fund. It keeps nothing itself:
 * the offers belong to the load that asked for them. Call it outside of a transaction.
 */
@Service
public class GTNetFundExchangeService {

  /** The inventory precedes the downloads from the local sources, whose time counts too. */
  private static final Duration TIME_FOR_FUNDS = Duration.ofHours(4);

  private static final GNetDatasetContract<List<String>, List<Offer>> INVENTORY = new GNetDatasetContract<>(
      List.of(new GNetDatasetReader<>(FundInventoryDatasetV1.DATASET, FundInventoryDatasetV1.Query::new,
          answer -> Objects.requireNonNull(answer.offers(), "offers"))));

  private static final GNetDatasetContract<String, Optional<Composition>> COMPOSITION = new GNetDatasetContract<>(
      List.of(new GNetDatasetReader<>(FundCompositionDatasetV1.DATASET, FundCompositionDatasetV1.Query::new,
          answer -> Optional.ofNullable(answer.composition()))));

  private static final Set<String> KINDS = Set.of(CompositionKind.HOLDINGS.name(), CompositionKind.AGGREGATED.name(),
      CompositionKind.MANUAL.name());

  /** Holdings before aggregated weights, then the newer date, then the better origin, else the order of the peers. */
  private static final Comparator<Offer> CHOICE = Comparator
      .comparing((Offer offer) -> kind(offer) != CompositionKind.HOLDINGS)
      .thenComparing(Offer::asOfDate, Comparator.nullsLast(Comparator.reverseOrder()))
      .thenComparingInt(GTNetFundExchangeService::originRank);

  private final GNetDatasetClient client;
  private final SectorSources sources;
  private final SecurityJpaRepository securities;
  private final SecuritySectorProfileJpaRepository profiles;
  private final GlobalparametersService parameters;
  private final int maxRows;

  public GTNetFundExchangeService(GNetDatasetClient client, SectorSources sources, SecurityJpaRepository securities,
      SecuritySectorProfileJpaRepository profiles, GlobalparametersService parameters,
      @Value("${gt.sector.gtnet.max.rows:10000}") int maxRows) {
    this.client = client;
    this.sources = sources;
    this.securities = securities;
    this.profiles = profiles;
    this.parameters = parameters;
    this.maxRows = maxRows;
  }

  private Limits limits() {
    return new Limits(maxRows, parameters.getSectorMaxAgeDays());
  }

  /**
   * Asks every peer which of the funds it has.
   *
   * @param funds funds of this load that are due
   * @return for each fund with a usable offer one connector per offer, in the order to ask them
   * @throws InterruptedException when the load was cancelled
   */
  public Map<Integer, List<PeerCompositionConnector>> offers(Collection<Integer> funds) throws InterruptedException {
    if (funds.isEmpty() || !sources.includes(SectorSource.GTNET)) {
      return Map.of();
    }
    var session = new GNetDatasetSession(TIME_FOR_FUNDS);
    Map<Integer, Map<String, Offer>> byPeer = new LinkedHashMap<>();
    Optional<Integer> peer = nextPeer(session, byPeer.keySet());
    while (peer.isPresent()) {
      byPeer.put(peer.get(), inventory(session, peer.get(), funds));
      peer = nextPeer(session, byPeer.keySet());
    }
    return usable(session, funds, byPeer);
  }

  private Optional<Integer> nextPeer(GNetDatasetSession session, Set<Integer> finished) {
    return client.suppliers(session, INVENTORY).stream().map(supplier -> supplier.peer().getIdGNet())
        .filter(id -> !finished.contains(id)).findFirst();
  }

  private <I, M> Optional<GNetDatasetSupplier<I, M>> supplier(GNetDatasetSession session,
      GNetDatasetContract<I, M> contract, Integer idGNet) {
    return client.suppliers(session, contract).stream().filter(s -> idGNet.equals(s.peer().getIdGNet())).findFirst();
  }

  /**
   * Works through the funds in batches. The supplier is determined again for each batch, since an administrator can end
   * an agreement during a load, and a refusal excludes the peer for the rest of the session.
   */
  private Map<String, Offer> inventory(GNetDatasetSession session, Integer idGNet, Collection<Integer> funds)
      throws InterruptedException {
    Map<String, Offer> offers = new HashMap<>();
    Set<String> asked = new HashSet<>();
    Deque<Integer> open = new ArrayDeque<>(funds);
    int limit = Integer.MAX_VALUE;
    while (!open.isEmpty()) {
      if (Thread.interrupted()) {
        throw new InterruptedException();
      }
      var supplier = supplier(session, INVENTORY, idGNet).orElse(null);
      if (supplier == null) {
        return offers;
      }
      List<Integer> batch = open.stream().limit(Math.max(1, Math.min(limit, client.batchSize(supplier)))).toList();
      List<String> isins = publicIsins(batch).filter(isin -> !asked.contains(isin)).toList();
      if (!isins.isEmpty()) {
        switch (client.ask(session, supplier, isins)) {
        case Success<List<Offer>>(List<Offer> answers) -> answers.stream()
            .filter(offer -> offer != null && isins.contains(offer.isin()))
            .forEach(offer -> offers.putIfAbsent(offer.isin(), offer));
        case Failure<List<Offer>>(Scope scope, String _) when scope == Scope.SIZE && isins.size() > 1 -> {
          limit = batch.size() / 2;
          continue;
        }
        case Failure<List<Offer>> _ -> {
          // Says nothing about the funds of the batch
        }
        }
        asked.addAll(isins);
      }
      batch.forEach(_ -> open.removeFirst());
    }
    return offers;
  }

  /** Read right before a message is sent, because an instrument may have become private since the load began. */
  private Stream<String> publicIsins(List<Integer> funds) {
    return securities.findAllById(funds).stream().filter(fund -> fund.getIdTenantPrivate() == null)
        .map(fund -> EquityIdentifiers.validIsin(fund.getIsin())).filter(Objects::nonNull).distinct();
  }

  private Map<Integer, List<PeerCompositionConnector>> usable(GNetDatasetSession session, Collection<Integer> funds,
      Map<Integer, Map<String, Offer>> byPeer) {
    Map<Integer, SecuritySectorProfile> published = profiles.findAllById(funds).stream()
        .collect(Collectors.toMap(SecuritySectorProfile::getIdSecuritycurrency, Function.identity()));
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    Map<Integer, List<PeerCompositionConnector>> result = new HashMap<>();
    for (Security fund : securities.findAllById(funds)) {
      String isin = EquityIdentifiers.validIsin(fund.getIsin());
      AssetclassType category = fund.getAssetClass().getCategoryType();
      SecuritySectorProfile profile = published.get(fund.getIdSecuritycurrency());
      List<PeerCompositionConnector> connectors = new ArrayList<>();
      byPeer.forEach((idGNet, offers) -> {
        Offer offer = offers.get(isin);
        if (offer != null && category.name().equals(offer.assetClass()) && isValid(offer, today)
            && canReplace(offer, profile, today)) {
          connectors.add(new PeerCompositionConnector(this, session, idGNet, offer));
        }
      });
      if (!connectors.isEmpty()) {
        connectors.sort(Comparator.comparing(PeerCompositionConnector::offer, CHOICE));
        result.put(fund.getIdSecuritycurrency(), connectors);
      }
    }
    return result;
  }

  private boolean isValid(Offer offer, LocalDate today) {
    return offer.kind() != null && KINDS.contains(offer.kind()) && offer.rows() != null && offer.rows() >= 0
        && offer.rows() <= limits().maxRows() && PeerCompositionValidator.acceptsOrigin(offer.origin())
        && PeerCompositionValidator.withinDates(offer.asOfDate(), offer.fetchedTime(), today, limits().maxAgeDays());
  }

  /** Leaves out what the publication would refuse anyway, so that no large answer is requested for nothing. */
  private boolean canReplace(Offer offer, SecuritySectorProfile published, LocalDate today) {
    if (published == null) {
      return true;
    }
    LocalDate previous = published.getAsOfDate();
    if (previous != null && (offer.asOfDate() == null ? !previous.isBefore(today.minusDays(limits().maxAgeDays()))
        : offer.asOfDate().isBefore(previous))) {
      return false;
    }
    return published.getSource() == SectorSource.GTNET || published.getCompositionKind() != kind(offer)
        || !Objects.equals(previous, offer.asOfDate());
  }

  /** The manual distribution of another administrator is an ordinary aggregate here. */
  private static CompositionKind kind(Offer offer) {
    return CompositionKind.HOLDINGS.name().equals(offer.kind()) ? CompositionKind.HOLDINGS : CompositionKind.AGGREGATED;
  }

  /** The order of the local sources, followed by the decisions of users and an origin this version does not know. */
  private static int originRank(Offer offer) {
    return switch (PeerCompositionValidator.origin(offer.origin())) {
    case HOLDINGS_FILE -> 100;
    case MANUAL -> 101;
    case null -> 102;
    case SectorSource origin -> SectorPublicationPolicy.rank(origin, kind(offer));
    };
  }

  boolean isSupplier(GNetDatasetSession session, Integer idGNet) {
    return supplier(session, COMPOSITION, idGNet).isPresent();
  }

  /**
   * Requests and checks one composition.
   *
   * @param session            session of the load
   * @param idGNet             peer that made the offer
   * @param idSecuritycurrency local fund
   * @param offer              offer of the peer
   * @return the validated composition or the reason why there is none
   */
  CompositionAnswer composition(GNetDatasetSession session, Integer idGNet, Integer idSecuritycurrency, Offer offer) {
    if (publicIsins(List.of(idSecuritycurrency)).noneMatch(offer.isin()::equals)) {
      return failure(SectorOutcome.SKIPPED, null);
    }
    var supplier = supplier(session, COMPOSITION, idGNet).orElse(null);
    if (supplier == null) {
      return failure(SectorOutcome.SKIPPED, null);
    }
    return switch (client.ask(session, supplier, offer.isin())) {
    case Success<Optional<Composition>>(Optional<Composition> message) -> message
        .map(composition -> toAnswer(composition, offer, idGNet))
        .orElseGet(() -> failure(SectorOutcome.NOT_FOUND, null));
    case Failure<Optional<Composition>>(Scope _, String code) -> failure(SectorOutcome.TRANSIENT_FAILURE, code);
    };
  }

  private CompositionAnswer toAnswer(Composition message, Offer offer, Integer idGNet) {
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    var result = PeerCompositionValidator.check(message, offer, idGNet, today, limits());
    if (result.violation() != null) {
      return failure(SectorOutcome.INVALID, result.violation().name());
    }
    // The date of publication is shown only. One that cannot be right is dropped.
    LocalDate publishedDate = message.publishedDate() != null
        && PeerCompositionValidator.withinDates(message.publishedDate(), null, today, limits().maxAgeDays())
            ? message.publishedDate()
            : null;
    return new CompositionAnswer(SectorOutcome.VALID, result.content(), WeightUnit.FRACTION, WeightBasis.WHOLE_FUND,
        true, message.asOfDate(), publishedDate, Replication.UNKNOWN, null, message.sourceVersion(), null, 0);
  }

  private static CompositionAnswer failure(SectorOutcome outcome, String reason) {
    return new CompositionAnswer(outcome, null, null, null, false, null, null, Replication.UNKNOWN, null, null, reason,
        0);
  }
}
