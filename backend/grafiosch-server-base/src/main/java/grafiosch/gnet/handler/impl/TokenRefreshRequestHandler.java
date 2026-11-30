package grafiosch.gnet.handler.impl;

import java.util.Map;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import grafiosch.common.DataHelper;
import grafiosch.entities.GNet;
import grafiosch.entities.GNetConfig;
import grafiosch.entities.GNetMessage;
import grafiosch.entities.GNetMessage.GNetMessageParam;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetMessageCode;
import grafiosch.gnet.GNetTokenRotationService;
import grafiosch.gnet.handler.AbstractRequestHandler;
import grafiosch.gnet.handler.GNetMessageContext;
import grafiosch.gnet.handler.ValidationResult;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafiosch.gnet.model.msg.FirstHandshakeMsg;
import grafiosch.repository.GNetConfigJpaRepository;

/**
 * Handler for GT_NET_TOKEN_REFRESH_SEL_RR_C messages (token refresh requests).
 *
 * Processes requests to regenerate authentication tokens between established peers. Both sides generate new tokens,
 * replacing the existing ones in GNetConfig. This allows periodic token rotation for security without requiring a full
 * re-handshake.
 *
 * When no GNetMessageAnswer rules are configured, defaults to accepting the token refresh.
 *
 * <p>
 * A repeated refresh is not rotated a second time. The reply is stored with its parameters, so the inbound
 * deduplication answers a redelivery from that stored row and the peer receives the identical token pair. That is what
 * makes the refresh idempotent; this handler itself needs no repeat detection.
 * </p>
 */
@Component
public class TokenRefreshRequestHandler extends AbstractRequestHandler {

  @Autowired
  private GNetConfigJpaRepository gnetConfigJpaRepositoryFull;

  @Autowired
  private GNetTokenRotationService tokenRotationService;

  @Override
  public GNetMessageCode getSupportedMessageCode() {
    return GNetCoreMessageCode.GT_NET_TOKEN_REFRESH_SEL_RR_C;
  }

  @Override
  protected ValidationResult validateRequest(GNetMessageContext context) {
    if (context.getRemoteGNet() == null) {
      return ValidationResult.invalid("UNKNOWN_REMOTE", "Token refresh from unknown domain - handshake required first");
    }
    GNet remoteGNet = context.getRemoteGNet();
    if (remoteGNet.getGnetConfig() == null) {
      return ValidationResult.invalid("NO_CONNECTION",
          "Token refresh requires an established connection (GNetConfig must exist)");
    }
    if (context.getParams() == null || context.getParams().isEmpty()) {
      return ValidationResult.invalid("MISSING_TOKEN", "Token refresh requires tokenThis parameter");
    }
    return ValidationResult.ok();
  }

  @Override
  protected void processRequestSideEffects(GNetMessageContext context, GNetMessage storedRequest) {
    // No side effects before response determination
  }

  @Override
  protected void applyResponseSideEffects(GNetMessageContext context, GNetMessageCode responseCode,
      GNetMessage storedRequest) {
    if (responseCode.getValue() == GNetCoreMessageCode.GT_NET_TOKEN_REFRESH_ACCEPT_S.getValue()) {
      GNet remoteGNet = context.getRemoteGNet();

      // Extract the new token they sent us
      FirstHandshakeMsg refreshMsg = context.getParamsAs(FirstHandshakeMsg.class);
      String theirNewTokenForUs = refreshMsg.tokenThis;

      // Generate our new token for them
      String ourNewTokenForThem = DataHelper.generateGUID();

      // Update GNetConfig with both new tokens. The token we are replacing stays acceptable for the overlap window,
      // because this commit happens before the response is on the wire: without it a lost response would leave the
      // peer calling us with a token we no longer know, and the refresh that would repair it is itself authenticated.
      GNetConfig gnetConfig = gnetConfigJpaRepositoryFull.findById(remoteGNet.getIdGNet()).orElseThrow();
      gnetConfig.setTokenRemote(theirNewTokenForUs);
      tokenRotationService.rotateTokenThis(gnetConfig, ourNewTokenForThem);
      gnetConfigJpaRepositoryFull.save(gnetConfig);

      // Store the generated token for buildResponse to include in the response
      context.setHandlerData("ourNewTokenForThem", ourNewTokenForThem);
    }
  }

  @Override
  protected MessageEnvelope buildResponse(GNetMessageContext context, GNetMessageCode responseCode, String message,
      GNetMessage originalRequest) {
    if (responseCode.getValue() == GNetCoreMessageCode.GT_NET_TOKEN_REFRESH_ACCEPT_S.getValue()) {
      String ourNewTokenForThem = context.getHandlerData("ourNewTokenForThem", String.class);
      Map<String, GNetMessageParam> responseParams = convertPojoToParamMap(
          new FirstHandshakeMsg(ourNewTokenForThem != null ? ourNewTokenForThem : ""));
      GNetMessage responseMsg = storeResponseMessage(context, responseCode, message, responseParams, originalRequest);
      return createResponseEnvelope(context, responseMsg);
    }
    GNetMessage responseMsg = storeResponseMessage(context, responseCode, message,
        buildResponseParams(context, responseCode), originalRequest);
    return createResponseEnvelope(context, responseMsg);
  }

  @Override
  protected Optional<? extends GNetMessageCode> getDefaultResponseCode(GNetMessageContext context) {
    return Optional.of(GNetCoreMessageCode.GT_NET_TOKEN_REFRESH_ACCEPT_S);
  }
}
