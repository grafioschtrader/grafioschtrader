package grafiosch.gnet.handler.impl;

import java.util.HashMap;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetEntity;
import grafiosch.entities.GNetMessage;
import grafiosch.entities.GNetMessage.GNetMessageParam;
import grafiosch.gnet.ExchangeKindTypeRegistry;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetMessageCode;
import grafiosch.gnet.IExchangeKindType;
import grafiosch.gnet.handler.AbstractDataRequestHandler;
import grafiosch.gnet.handler.GNetMessageContext;
import grafiosch.gnet.handler.ValidationResult;

/**
 * Handler for GT_NET_DATA_REQUEST_SEL_RR_C messages.
 *
 * Processes requests for data exchange via the DataRequestMsg payload. The payload contains an entityKinds set
 * specifying which syncable data types the requester wants to exchange.
 */
@Component
public class DataRequestHandler extends AbstractDataRequestHandler {

  @Override
  public GNetMessageCode getSupportedMessageCode() {
    return GNetCoreMessageCode.GT_NET_DATA_REQUEST_SEL_RR_C;
  }

  @Override
  protected ValidationResult validateRequest(GNetMessageContext context) {
    if (context.getRemoteGNet() == null) {
      return ValidationResult.invalid("UNKNOWN_REMOTE", "Data request from unknown domain - handshake required first");
    }

    Set<IExchangeKindType> requestedKinds = getRequestedEntityKinds(context);
    if (requestedKinds.isEmpty()) {
      return ValidationResult.invalid("MISSING_ENTITY_KINDS",
          "Data request must specify at least one entity kind in the payload");
    }

    return ValidationResult.ok();
  }

  @Override
  protected void processRequestSideEffects(GNetMessageContext context, GNetMessage storedRequest) {
    // The payload array is the authoritative wire form of the entity kinds; the parameter map is how a message is
    // persisted, and it is what every later local reader consults - the manual accept in particular. Normalising the
    // parameter from the payload here means those readers can never disagree with what the peer actually asked for,
    // and no code path reads a kind list straight off the wire.
    Set<IExchangeKindType> requestedKinds = getRequestedEntityKinds(context);
    if (storedRequest.getGnetMessageParamMap() == null) {
      storedRequest.setGnetMessageParamMap(new HashMap<>());
    }
    storedRequest.getGnetMessageParamMap().put(ExchangeKindTypeRegistry.ENTITY_KINDS_PARAM,
        new GNetMessageParam(requestedKinds.stream().map(IExchangeKindType::name).collect(Collectors.joining(","))));
    gnetMessageJpaRepository.saveMsg(storedRequest);
  }

  /**
   * Accepting a data request opens the own kind. A kind that is opened by hand only therefore keeps the whole request
   * waiting as long as it is closed here. The payload names the kinds; the parameter map of the message may be empty.
   */
  @Override
  protected boolean mayAnswerAutomatically(GNetMessageContext context) {
    GNet myGNet = context.getMyGNet();
    return getRequestedEntityKinds(context).stream().filter(IExchangeKindType::opensOnlyManually).allMatch(
        kind -> myGNet != null && myGNet.getEntityByKind(kind.getValue()).filter(GNetEntity::isAccepting).isPresent());
  }

  @Override
  protected void applyResponseSideEffects(GNetMessageContext context, GNetMessageCode responseCode,
      GNetMessage storedRequest) {
    GNet remoteGNet = context.getRemoteGNet();
    if (remoteGNet == null) {
      return;
    }

    Set<IExchangeKindType> requestedKinds = getRequestedEntityKinds(context);

    if (responseCode.getValue() == GNetCoreMessageCode.GT_NET_DATA_REQUEST_ACCEPT_S.getValue()) {
      // Step 1: Create/update GNetEntity without config entities to get IDs
      for (IExchangeKindType kind : requestedKinds) {
        updateEntityForAccept(remoteGNet, kind);
      }
      remoteGNet = saveRemoteGNet(remoteGNet);

      // Step 2: Now add GNetConfigEntity with proper IDs
      createConfigEntitiesForAcceptedKinds(remoteGNet, requestedKinds);
      saveRemoteGNet(remoteGNet);

      // Also update myGNet to reflect that this server now offers these entity kinds.
      GNet myGNet = context.getMyGNet();
      if (myGNet != null) {
        for (IExchangeKindType kind : requestedKinds) {
          updateMyEntityForAccept(myGNet, kind);
        }
        saveRemoteGNet(myGNet);
      }

      triggerExchangeSyncTask(context);
    } else if (responseCode.getValue() == GNetCoreMessageCode.GT_NET_DATA_REQUEST_REJECTED_S.getValue()) {
      // Only the grant is ended. Writing acceptRequest and serverState on the peer's row would look like a state
      // change and be undone by the peer's very next envelope, because both fields are re-synchronised from what the
      // peer publishes about itself. The grant is ours and survives.
      boolean changed = false;
      for (IExchangeKindType kind : requestedKinds) {
        changed |= grantService.clearGrant(remoteGNet, kind);
      }
      if (changed) {
        saveRemoteGNet(remoteGNet);
      }
    }
  }
}
