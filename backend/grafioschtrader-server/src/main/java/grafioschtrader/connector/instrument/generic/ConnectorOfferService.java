package grafioschtrader.connector.instrument.generic;

import static grafioschtrader.connector.instrument.generic.ConnectorDraftException.invalid;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.connector.instrument.BaseFeedConnector;
import grafioschtrader.connector.instrument.generic.ConnectorDefinitionExchange.ConspicuousPlace;
import grafioschtrader.connector.instrument.generic.ConnectorDefinitionExchange.Content;
import grafioschtrader.connector.instrument.generic.ConnectorDraft.Feed;
import grafioschtrader.connector.instrument.generic.ConnectorDraft.InstrumentType;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Connector;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Example;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Offer;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.GenericConnectorDefJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.types.GTNetDefinitionState;
import io.swagger.v3.oas.annotations.media.Schema;

/** Offers the definition of a generic connector to the GTNet peers and assembles what they receive. */
@Service
public class ConnectorOfferService {

  private final ConnectorDefinitionExchange exchange;
  private final ConnectorDraftMessages messages;
  private final GenericConnectorDefJpaRepository connectorDefs;
  private final SecurityJpaRepository securities;
  private final CurrencypairJpaRepository currencypairs;

  public ConnectorOfferService(ConnectorDefinitionExchange exchange, ConnectorDraftMessages messages,
      GenericConnectorDefJpaRepository connectorDefs, SecurityJpaRepository securities,
      CurrencypairJpaRepository currencypairs) {
    this.exchange = exchange;
    this.messages = messages;
    this.connectorDefs = connectorDefs;
    this.securities = securities;
    this.currencypairs = currencypairs;
  }

  @Schema(description = "What leaves the installation when a connector is offered over GTNet")
  public record OfferPreview(GTNetDefinitionState state,
      @Schema(description = "Why the connector cannot be offered, null when it can") String reason,
      @Schema(description = "To be sent back with the offer, null when the connector cannot be offered") String fingerprint,
      @Schema(description = "The definition with all endpoints, null when it cannot be exchanged") Connector connector,
      @Schema(description = """
          Endpoints such as FS_INTRA/SECURITY that are sent only after they have delivered data""") List<String> endpointsNotUsed,
      List<Example> examples,
      @Schema(description = "Whether the peers are told that this installation shares the prices") boolean pricesMayBeSent,
      @Schema(description = "Fixed values that could be a secret. Not every secret is found") List<ConspicuousPlace> conspicuousPlaces) {
  }

  /**
   * Shows what a peer would receive.
   *
   * @param idGenericConnector the connector
   * @return the preview, empty when there is no such connector
   */
  @Transactional(readOnly = true)
  public Optional<OfferPreview> preview(Integer idGenericConnector) {
    return connectorDefs.findById(idGenericConnector).map(this::preview);
  }

  private OfferPreview preview(GenericConnectorDef def) {
    try {
      requireNotFromPeer(def);
      Content content = exchange.requireOfferable(def);
      Set<String> used = ConnectorDefinitionExchange.usedKinds(def);
      return new OfferPreview(def.getGtNetDefState(), null, content.fingerprint(),
          ConnectorDefinitionExchange.toConnector(content),
          content.draft().endpoints().stream().map(ConnectorDefinitionExchange::kind)
              .filter(kind -> !used.contains(kind)).toList(),
          examples(def), def.isGtNetSendAllowed(), ConnectorDefinitionExchange.conspicuousPlaces(content));
    } catch (ConnectorDraftException e) {
      return new OfferPreview(def.getGtNetDefState(), messages.text(e), null, null, List.of(), List.of(),
          def.isGtNetSendAllowed(), List.of());
    }
  }

  /**
   * Offers a connector or withdraws its offer.
   *
   * @param idGenericConnector the connector
   * @param offered            false to withdraw the offer
   * @param fingerprint        of the content the administrator has seen; needed only to offer
   * @return the saved connector, empty when there is none
   * @throws ConnectorDraftException when the connector cannot be offered or has changed since the preview
   */
  @Transactional
  public Optional<GenericConnectorDef> changeOffer(Integer idGenericConnector, boolean offered, String fingerprint) {
    return connectorDefs.findLocked(idGenericConnector).map(def -> changeOffer(def, offered, fingerprint));
  }

  private GenericConnectorDef changeOffer(GenericConnectorDef def, boolean offered, String fingerprint) {
    if (offered) {
      requireNotFromPeer(def);
      if (!exchange.requireOfferable(def).fingerprint().equals(fingerprint)) {
        throw invalid("shortId", "gt.connector.gtnet.changed");
      }
      def.setGtNetDefState(GTNetDefinitionState.OFFERED);
    } else if (def.getGtNetDefState() == GTNetDefinitionState.OFFERED) {
      def.setGtNetDefState(GTNetDefinitionState.OWN);
    }
    return connectorDefs.save(def);
  }

  /** A definition goes to others only from an installation whose administrator is responsible for its content. */
  private static void requireNotFromPeer(GenericConnectorDef def) {
    if (def.getGtNetDefState() == GTNetDefinitionState.FROM_PEER) {
      throw invalid("shortId", "gt.connector.gtnet.from.peer");
    }
  }

  /**
   * What a peer receives of a connector.
   *
   * @return empty when the connector is not offered or may not be sent at present
   */
  public Optional<Offer> toOffer(GenericConnectorDef def) {
    return exchange.toOffer(def).map(connector -> new Offer(connector, def.isGtNetSendAllowed(), examples(def)));
  }

  private List<Example> examples(GenericConnectorDef def) {
    String idConnector = BaseFeedConnector.ID_PREFIX + def.getShortId();
    List<Example> examples = new ArrayList<>();
    securities.findExampleOfConnector(idConnector, LocalDate.now(), Limit.of(1)).stream()
        .map(security -> toExample(idConnector, InstrumentType.SECURITY, security)).forEach(examples::add);
    currencypairs.findExampleOfConnector(idConnector, Limit.of(1)).stream()
        .map(pair -> toExample(idConnector, InstrumentType.CURRENCY, pair)).forEach(examples::add);
    return examples;
  }

  private static Example toExample(String idConnector, InstrumentType type, Securitycurrency<?> instrument) {
    boolean history = idConnector.equals(instrument.getIdConnectorHistory()) && instrument.getRetryHistoryLoad() == 0;
    boolean intra = idConnector.equals(instrument.getIdConnectorIntra()) && instrument.getRetryIntraLoad() == 0;
    List<String> feeds = Stream.of(history ? Feed.FS_HISTORY.name() : null, intra ? Feed.FS_INTRA.name() : null)
        .filter(feed -> feed != null).toList();
    Security security = instrument instanceof Security s ? s : null;
    Currencypair pair = instrument instanceof Currencypair c ? c : null;
    return new Example(type.name(), feeds, security == null ? null : security.getIsin(),
        security == null ? null : security.getCurrency(), pair == null ? null : pair.getFromCurrency(),
        pair == null ? null : pair.getToCurrency(), history ? instrument.getUrlHistoryExtend() : null,
        intra ? instrument.getUrlIntraExtend() : null);
  }
}
