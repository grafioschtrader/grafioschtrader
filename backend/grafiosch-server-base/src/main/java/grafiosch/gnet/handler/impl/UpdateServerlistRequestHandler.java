package grafiosch.gnet.handler.impl;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetConfig;
import grafiosch.entities.GNetMessage;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetMessageCode;
import grafiosch.gnet.handler.AbstractRequestHandler;
import grafiosch.gnet.handler.GNetMessageContext;
import grafiosch.gnet.handler.ValidationResult;
import grafiosch.gnet.m2m.model.GNetPublicDTO;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafiosch.repository.GNetJpaRepository;

/**
 * Handler for GT_NET_UPDATE_SERVERLIST_SEL_RR_C messages.
 *
 * Processes requests from remote servers to share the local server list. When accepted, the response includes the list
 * of known GTNet servers that have spreadCapability enabled.
 *
 * Auto-accept behavior: If this remote was previously granted server list access (serverlistAccessGranted = true in
 * GNetConfig) and has not since revoked, the request is automatically accepted without requiring manual approval or
 * GNetMessageAnswer rules.
 */
@Component
public class UpdateServerlistRequestHandler extends AbstractRequestHandler {

  private static final Logger log = LoggerFactory.getLogger(UpdateServerlistRequestHandler.class);

  @Autowired
  private GNetJpaRepository gnetJpaRepository;

  @Override
  public GNetMessageCode getSupportedMessageCode() {
    return GNetCoreMessageCode.GT_NET_UPDATE_SERVERLIST_SEL_RR_C;
  }

  @Override
  protected ValidationResult validateRequest(GNetMessageContext context) {
    // Must be from a known remote
    if (context.getRemoteGNet() == null) {
      return ValidationResult.invalid("UNKNOWN_REMOTE",
          "Server list request from unknown domain - handshake required first");
    }
    return ValidationResult.ok();
  }

  @Override
  protected Optional<? extends GNetMessageCode> checkPriorApproval(GNetMessageContext context) {
    // Check if this remote was previously granted access
    GNet remoteGNet = context.getRemoteGNet();
    GNetConfig config = remoteGNet != null ? remoteGNet.getGnetConfig() : null;
    if (config != null && config.isServerlistAccessGranted()) {
      log.info("Auto-accepting server list request from {} - previously granted access", context.getSourceDomain());
      return Optional.of(GNetCoreMessageCode.GT_NET_UPDATE_SERVERLIST_ACCEPT_S);
    }
    return Optional.empty();
  }

  @Override
  protected void processRequestSideEffects(GNetMessageContext context, GNetMessage storedRequest) {
    // No side effects on request receipt
  }

  @Override
  protected void applyResponseSideEffects(GNetMessageContext context, GNetMessageCode responseCode,
      GNetMessage storedRequest) {
    if (responseCode.getValue() == GNetCoreMessageCode.GT_NET_UPDATE_SERVERLIST_ACCEPT_S.getValue()) {
      // Grant server list access to this remote
      GNet remoteGNet = context.getRemoteGNet();
      GNetConfig config = remoteGNet.getGnetConfig();
      if (config != null && !config.isServerlistAccessGranted()) {
        config.setServerlistAccessGranted(true);
        saveGNetConfig(config);
        log.info("Granted server list access to {}", context.getSourceDomain());
      }
    }
  }

  @Override
  protected MessageEnvelope buildResponse(GNetMessageContext context, GNetMessageCode responseCode, String message,
      GNetMessage originalRequest) {
    GNetMessage responseMsg = storeResponseMessage(context, responseCode, message, null, originalRequest);
    MessageEnvelope envelope = createResponseEnvelope(context, responseMsg);

    // Include server list in payload for ACCEPT responses
    if (responseCode.getValue() == GNetCoreMessageCode.GT_NET_UPDATE_SERVERLIST_ACCEPT_S.getValue()) {
      List<GNetPublicDTO> serverList = buildShareableServerList(context);
      envelope.payload = objectMapper.valueToTree(serverList);
      log.info("Including {} servers in server list response to {}", serverList.size(), context.getSourceDomain());
    }

    return envelope;
  }

  /**
   * Builds the list of servers to share with the requester.
   *
   * @param context the message context
   * @return list of GNetPublicDTO representing shareable servers
   */
  private List<GNetPublicDTO> buildShareableServerList(GNetMessageContext context) {
    Integer excludeId = context.getRemoteGNet().getIdGNet();
    List<GNet> shareableServers = gnetJpaRepository.findShareableServers(excludeId);
    return shareableServers.stream().map(GNetPublicDTO::new).collect(Collectors.toList());
  }
}
