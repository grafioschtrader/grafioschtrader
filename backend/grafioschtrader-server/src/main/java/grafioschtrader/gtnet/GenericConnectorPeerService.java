package grafioschtrader.gtnet;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.annotation.JsonIgnore;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetConfigEntity;
import grafiosch.entities.GNetEntity;
import grafiosch.entities.User;
import grafiosch.gnet.dataset.GNetDatasetClient;
import grafiosch.gnet.dataset.GNetDatasetContract;
import grafiosch.gnet.dataset.GNetDatasetReader;
import grafiosch.gnet.dataset.GNetDatasetResult.Failure;
import grafiosch.gnet.dataset.GNetDatasetResult.Success;
import grafiosch.gnet.dataset.GNetDatasetSession;
import grafiosch.gnet.dataset.GNetDatasetSupplier;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult;
import grafioschtrader.connector.instrument.generic.ConnectorDefinitionExchange;
import grafioschtrader.connector.instrument.generic.ConnectorDefinitionExchange.Content;
import grafioschtrader.connector.instrument.generic.ConnectorDefinitionExchange.Difference;
import grafioschtrader.connector.instrument.generic.ConnectorDraft.InstrumentType;
import grafioschtrader.connector.instrument.generic.ConnectorDraftCheckService;
import grafioschtrader.connector.instrument.generic.ConnectorDraftException;
import grafioschtrader.connector.instrument.generic.ConnectorDraftException.Reason;
import grafioschtrader.connector.instrument.generic.ConnectorDraftMessages;
import grafioschtrader.connector.instrument.generic.ConnectorDraftService;
import grafioschtrader.connector.instrument.generic.ConnectorOfferComparator;
import grafioschtrader.connector.instrument.generic.ConnectorOfferComparator.Comparison;
import grafioschtrader.connector.instrument.generic.ConnectorOfferComparator.Impact;
import grafioschtrader.connector.instrument.generic.ConnectorOfferComparator.OfferState;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Answer;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Connector;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Example;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Offer;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Query;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Shows the connector definitions the GTNet peers offer and takes one over or updates an own connector with it, always
 * on the decision of an administrator.
 *
 * <p>
 * Call it outside of a transaction, because every query waits for another server.
 * </p>
 */
@Service
public class GenericConnectorPeerService {

  private static final Duration TIME_FOR_ALL = Duration.ofSeconds(30);
  private static final int MAX_PAGES = 10;
  /** Longest text of a peer that is shown without being checked. */
  private static final int MAX_SHOWN = 64;
  private static final int MAX_EXTENSION = 254;
  /** Failure code of a peer whose pages were not read completely. */
  static final String INCOMPLETE = "INCOMPLETE";
  private static final byte DEFAULT_CONSUMER_USAGE = 10;

  private static final GNetDatasetContract<Query, Answer> CONTRACT = new GNetDatasetContract<>(
      List.of(new GNetDatasetReader<>(GenericConnectorDatasetV1.DATASET, query -> query,
          GenericConnectorPeerService::requirePage)));

  private final GNetDatasetClient client;
  private final ConnectorDefinitionExchange exchange;
  private final ConnectorOfferComparator comparator;
  private final ConnectorDraftCheckService checkService;
  private final ConnectorDraftService draftService;
  private final ConnectorDraftMessages messages;

  public GenericConnectorPeerService(GNetDatasetClient client, ConnectorDefinitionExchange exchange,
      ConnectorOfferComparator comparator, ConnectorDraftCheckService checkService, ConnectorDraftService draftService,
      ConnectorDraftMessages messages) {
    this.client = client;
    this.exchange = exchange;
    this.comparator = comparator;
    this.checkService = checkService;
    this.draftService = draftService;
    this.messages = messages;
  }

  @Schema(description = "The connectors the peers offer")
  public record PeerOffers(@Schema(description = "Number of peers that could be asked") int peersAsked,
      List<OfferRow> offers, List<PeerProblem> problems) {
  }

  @Schema(description = "A peer that did not answer, or not completely")
  public record PeerProblem(String domain, @Schema(description = """
      Failure code of the dataset query, or INCOMPLETE when only a part was read""") String code) {
  }

  @Schema(description = "A peer that offers the definition of a row")
  public record OfferPeer(String domain, @Schema(description = """
      Whether the peer shares the prices of this provider. For information only""") boolean pricesMayBeSent,
      List<Example> examples, @JsonIgnore int priority) {
  }

  @Schema(description = "A definition, once for all peers that offer the same one")
  public record OfferRow(String shortId, OfferState state,
      @Schema(description = "Why the offer cannot be used, null when it can") String reason, List<OfferPeer> peers,
      @Schema(description = "To be sent back as it is, null for an unusable offer") Connector connector,
      @Schema(description = "The own connector with this short id, null for none") Integer idGenericConnector,
      @Schema(description = "Whether the own connector is activated, null for none") Boolean activated,
      @Schema(description = "To be sent back with an update") String ownFingerprint, List<Difference> differences,
      Impact impact, @Schema(description = """
          Proposed description by language for a new connector, null otherwise""") Map<String, String> proposedDescription) {
  }

  /** An offer as one peer made it; the content is null when it breaks a rule. */
  private record Received(String shortId, Content content, ConnectorDraftException problem, OfferPeer peer) {
  }

  /**
   * Asks the peers for the connectors they offer and compares them with the own ones.
   *
   * @param shortId of the only connector to ask for, null for all
   */
  public PeerOffers findOffers(String shortId) {
    GNetDatasetSession session = new GNetDatasetSession(TIME_FOR_ALL);
    List<GNetDatasetSupplier<Query, Answer>> suppliers = client.suppliers(session, CONTRACT);
    List<Received> received = new ArrayList<>();
    List<PeerProblem> problems = new ArrayList<>();
    for (GNetDatasetSupplier<Query, Answer> supplier : suppliers) {
      List<Offer> offers = new ArrayList<>();
      String code = readPages(session, supplier, shortId, offers);
      if (code != null) {
        problems.add(new PeerProblem(supplier.peer().getDomainRemoteName(), code));
      }
      received.addAll(check(offers, shortId, supplier.peer()));
    }
    return new PeerOffers(suppliers.size(), toRows(received), problems);
  }

  /** Checks the size of a page as well, because the rest of the run works with it. */
  private static Answer requirePage(Answer answer) {
    if (answer.offers() == null || answer.offers().size() > GenericConnectorDatasetV1.PAGE_SIZE) {
      throw new IllegalArgumentException("Not a page of offers");
    }
    return answer;
  }

  /**
   * Reads all pages of one peer.
   *
   * @return null when everything was read, otherwise the code of the problem
   */
  private String readPages(GNetDatasetSession session, GNetDatasetSupplier<Query, Answer> supplier, String shortId,
      List<Offer> offers) {
    String after = null;
    for (int page = 0; page < MAX_PAGES; page++) {
      switch (client.ask(session, supplier, new Query(shortId, after))) {
      case Failure<Answer>(var _, String code) -> {
        return offers.isEmpty() ? code : INCOMPLETE;
      }
      case Success<Answer>(Answer answer) -> {
        offers.addAll(answer.offers());
        String next = answer.nextShortId();
        if (next == null || shortId != null) {
          return null;
        }
        if (after != null && next.compareTo(after) <= 0) {
          return INCOMPLETE;
        }
        after = next;
      }
      }
    }
    return INCOMPLETE;
  }

  /** Checks each offer of a peer on its own; one that is stated twice contradicts itself. */
  private List<Received> check(List<Offer> offers, String asked, GNet peer) {
    int priority = peer.getEntityByKind(CONTRACT.kind().getValue()).map(GNetEntity::getGnetConfigEntity)
        .map(GNetConfigEntity::getConsumerUsage).orElse(DEFAULT_CONSUMER_USAGE);
    List<Offer> named = offers.stream().filter(offer -> offer != null && offer.connector() != null
        && offer.connector().shortId() != null && (asked == null || asked.equals(offer.connector().shortId())))
        .toList();
    Map<String, Long> counts = named.stream()
        .collect(Collectors.groupingBy(offer -> offer.connector().shortId(), Collectors.counting()));
    Set<String> reported = new HashSet<>();
    List<Received> received = new ArrayList<>();
    for (Offer offer : named) {
      String shortId = offer.connector().shortId();
      OfferPeer offerPeer = new OfferPeer(peer.getDomainRemoteName(), offer.pricesMayBeSent(),
          usableExamples(offer.examples()), priority);
      if (counts.get(shortId) == 1) {
        received.add(check(offer.connector(), offerPeer));
      } else if (reported.add(shortId)) {
        received.add(new Received(shortId, null,
            new ConnectorDraftException(Reason.INVALID, "shortId", "gt.connector.gtnet.twice"), offerPeer));
      }
    }
    return received;
  }

  private Received check(Connector connector, OfferPeer peer) {
    try {
      return new Received(connector.shortId(), exchange.read(connector), null, peer);
    } catch (ConnectorDraftException e) {
      return new Received(connector.shortId(), null, e, peer);
    }
  }

  private static List<Example> usableExamples(List<Example> examples) {
    if (examples == null) {
      return List.of();
    }
    Set<String> types = new HashSet<>();
    return examples.stream()
        .filter(example -> example != null && example.feeds() != null
            && example.feeds().stream().allMatch(Objects::nonNull) && isShort(example.historyExtension())
            && isShort(example.intraExtension()) && isComplete(example) && types.add(example.instrumentType()))
        .toList();
  }

  private static boolean isComplete(Example example) {
    if (InstrumentType.SECURITY.name().equals(example.instrumentType())) {
      return example.isin() != null && example.isin().matches("[A-Z0-9]{12}") && example.currency() != null
          && example.currency().matches("[A-Z]{3}");
    }
    return InstrumentType.CURRENCY.name().equals(example.instrumentType()) && example.fromCurrency() != null
        && example.fromCurrency().matches("[A-Z0-9]{2,5}") && example.toCurrency() != null
        && example.toCurrency().matches("[A-Z0-9]{2,5}");
  }

  private static boolean isShort(String extension) {
    return extension == null || extension.length() <= MAX_EXTENSION;
  }

  /** One row for all peers that offer the same content. */
  private List<OfferRow> toRows(List<Received> received) {
    Comparator<OfferPeer> byPriority = Comparator.comparingInt(OfferPeer::priority).thenComparing(OfferPeer::domain);
    Map<String, List<Received>> byContent = received.stream()
        .sorted(Comparator.comparing(Received::shortId).thenComparing(Received::peer, byPriority))
        .collect(Collectors.groupingBy(offer -> offer.content() != null ? offer.content().fingerprint()
            : offer.shortId() + " " + offer.peer().domain(), LinkedHashMap::new, Collectors.toList()));
    return byContent.values().stream().map(this::toRow).toList();
  }

  private OfferRow toRow(List<Received> sameContent) {
    Received first = sameContent.getFirst();
    List<OfferPeer> peers = sameContent.stream().map(Received::peer).toList();
    if (first.content() == null) {
      String shown = first.shortId().length() <= MAX_SHOWN ? first.shortId() : first.shortId().substring(0, MAX_SHOWN);
      return new OfferRow(shown, OfferState.UNUSABLE, messages.text(first.problem()), peers, null, null, null, null,
          List.of(), null, null);
    }
    Comparison comparison = comparator.compare(first.content());
    GenericConnectorDef own = comparison.own();
    return new OfferRow(first.shortId(), comparison.state(), messages.text(comparison.problem()), peers,
        ConnectorDefinitionExchange.toConnector(first.content()), own == null ? null : own.getIdGenericConnector(),
        own == null ? null : own.isActivated(), comparison.ownFingerprint(), comparison.differences(),
        comparison.impact(), comparison.state() == OfferState.NEW ? messages.description(first.content()) : null);
  }

  /**
   * Tries an offered connector with the examples of a peer. Nothing is stored.
   *
   * @param connector          the definition as {@link #findOffers} returned it
   * @param examples           the examples of one peer
   * @param idGenericConnector the own connector the offer would update, null for a new one
   * @param user               the administrator
   * @throws ConnectorDraftException when the definition breaks a rule
   */
  public ConnectorCheckResult check(Connector connector, List<Example> examples, Integer idGenericConnector,
      User user) {
    return checkService.checkOffer(exchange.read(connector).draft(), usableExamples(examples), idGenericConnector,
        user);
  }

  /**
   * Takes over a connector this installation does not have.
   *
   * @param connector    the definition as {@link #findOffers} returned it
   * @param readableName the name on this installation
   * @param description  the description by language
   * @param user         the administrator of the security context
   * @return the saved, inactive connector
   * @throws ConnectorDraftException when the connector cannot be taken over
   */
  public GenericConnectorDef takeOver(Connector connector, String readableName, Map<String, String> description,
      User user) throws Exception {
    return draftService.saveFromPeer(exchange.read(connector), readableName, description, user);
  }

  /**
   * Updates an own connector with the definition of a peer.
   *
   * @param connector          the definition as {@link #findOffers} returned it
   * @param idGenericConnector the own connector
   * @param ownFingerprint     of the own connector the differences were shown for
   * @param user               the administrator of the security context
   * @return the saved connector; an activated one must be loaded again by the caller
   * @throws ConnectorDraftException when the own connector has changed or the offer does not fit to it
   */
  public GenericConnectorDef update(Connector connector, Integer idGenericConnector, String ownFingerprint, User user)
      throws Exception {
    return draftService.updateFromPeer(exchange.read(connector), idGenericConnector, ownFingerprint, user);
  }
}
