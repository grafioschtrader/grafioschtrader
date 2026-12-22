package grafiosch.gnet.handler;

import java.util.LinkedHashSet;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetEntity;
import grafiosch.gnet.AcceptRequestTypes;
import grafiosch.gnet.ExchangeKindTypeRegistry;
import grafiosch.gnet.GNetServerStateTypes;
import grafiosch.gnet.IExchangeKindType;
import grafiosch.gnet.dataset.GNetDatasetRegistry;
import tools.jackson.databind.JsonNode;

/**
 * Abstract base class for handling data exchange request messages.
 *
 * Provides common functionality for parsing entity kinds from DataRequestMsg payloads and updating
 * GNetEntity/GNetConfigEntity states. Uses the ExchangeKindTypeRegistry for application-agnostic kind resolution.
 *
 * Subclasses should implement request validation and can override entity update behavior.
 */
public abstract class AbstractDataRequestHandler extends AbstractRequestHandler {

  @Autowired
  protected ExchangeKindTypeRegistry exchangeKindRegistry;

  @Autowired
  private GNetDatasetRegistry datasetRegistry;

  /**
   * Extracts the entity kinds from the DataRequestMsg payload.
   *
   * Parses the payload JSON directly and resolves kind names via the registry, because the entityKinds field uses the
   * IExchangeKindType interface which Jackson cannot deserialize without type info.
   *
   * @param context the message context
   * @return set of requested entity kinds, or empty set if payload is missing or has no entity kinds
   */
  protected Set<IExchangeKindType> getRequestedEntityKinds(GNetMessageContext context) {
    if (!context.hasPayload()) {
      return Set.of();
    }
    try {
      JsonNode payload = context.getPayload();
      JsonNode entityKindsNode = payload.get("entityKinds");
      if (entityKindsNode == null || !entityKindsNode.isArray() || entityKindsNode.isEmpty()) {
        return Set.of();
      }
      Set<IExchangeKindType> kinds = new LinkedHashSet<>();
      for (JsonNode kindNode : entityKindsNode) {
        IExchangeKindType kind = null;
        if (kindNode.isObject()) {
          // Serialized as object with "name" and/or "value" fields
          JsonNode nameNode = kindNode.get("name");
          if (nameNode != null && nameNode.isString()) {
            kind = exchangeKindRegistry.getByName(nameNode.asString());
          }
          if (kind == null) {
            JsonNode valueNode = kindNode.get("value");
            if (valueNode != null && valueNode.isNumber()) {
              kind = exchangeKindRegistry.getByValue((byte) valueNode.intValue());
            }
          }
        } else if (kindNode.isString()) {
          // Serialized as enum name string
          kind = exchangeKindRegistry.getByName(kindNode.asString());
        } else if (kindNode.isNumber()) {
          // Serialized as byte value
          kind = exchangeKindRegistry.getByValue((byte) kindNode.intValue());
        }
        if (kind != null) {
          kinds.add(kind);
        }
      }
      return kinds;
    } catch (Exception e) {
      return Set.of();
    }
  }

  /**
   * Gets or creates a GNetEntity for the specified kind.
   *
   * @param gnet the GTNet to search/create entity in
   * @param kind the exchange kind
   * @return existing or newly created GNetEntity
   */
  protected GNetEntity getOrCreateEntity(GNet gnet, IExchangeKindType kind) {
    return gnet.getGnetEntities().stream().filter(e -> e.getEntityKindValue() == kind.getValue()).findFirst()
        .orElseGet(() -> {
          GNetEntity newEntity = new GNetEntity();
          newEntity.setIdGNet(gnet.getIdGNet());
          newEntity.setEntityKindValue(kind.getValue());
          newEntity.setServerState(GNetServerStateTypes.SS_OPEN);
          gnet.getGnetEntities().add(newEntity);
          return newEntity;
        });
  }

  /**
   * Updates an entity for accept: sets state to OPEN and creates config entity.
   *
   * @param gnet the GTNet containing the entity
   * @param kind the exchange kind to update
   */
  protected void updateEntityForAccept(GNet gnet, IExchangeKindType kind) {
    GNetEntity entity = getOrCreateEntity(gnet, kind);
    entity.setAcceptRequest(AcceptRequestTypes.AC_OPEN);
    entity.setServerState(GNetServerStateTypes.SS_OPEN);
  }

  /**
   * Grants the accepted kinds: creates the GNetConfigEntity, or switches a revoked one on again, through
   * {@link grafiosch.gnet.GNetGrantService#grant}. Called after initial entity creation to ensure IDs are available.
   *
   * @param gnet  the GTNet with entities to update
   * @param kinds the entity kinds to create config entities for
   */
  protected void createConfigEntitiesForAcceptedKinds(GNet gnet, Set<IExchangeKindType> kinds) {
    for (IExchangeKindType kind : kinds) {
      gnet.getEntityByKind(kind.getValue()).ifPresent(grantService::grant);
    }
  }

  /**
   * Updates myGNet's entity to reflect that this server offers the specified entity kind. Only sets acceptRequest to
   * AC_OPEN if currently closed - preserves AC_PUSH_OPEN if already set. The datasets of the kind are announced with
   * the same save, so the peer learns from the answer what it can ask for.
   *
   * @param myGNet the local GTNet
   * @param kind   the exchange kind
   */
  protected void updateMyEntityForAccept(GNet myGNet, IExchangeKindType kind) {
    GNetEntity entity = getOrCreateEntity(myGNet, kind);
    if (!entity.isAccepting()) {
      entity.setAcceptRequest(AcceptRequestTypes.AC_OPEN);
    }
    entity.setServerState(GNetServerStateTypes.SS_OPEN);
    datasetRegistry.publish(myGNet);
  }
}
