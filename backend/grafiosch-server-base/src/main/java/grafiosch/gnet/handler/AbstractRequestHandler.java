package grafiosch.gnet.handler;

import java.util.Map;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Autowired;

import grafiosch.entities.GNetMessage;
import grafiosch.entities.GNetMessage.GNetMessageParam;
import grafiosch.gnet.GNetMessageCode;
import grafiosch.gnet.GNetMessageCodeRegistry;
import grafiosch.gnet.MessageCategory;
import grafiosch.gnet.m2m.model.MessageEnvelope;

/**
 * Abstract base class for handlers that process incoming request messages.
 *
 * Request messages expect a response, which may be:
 * <ul>
 * <li>Immediate: Generated automatically via GNetMessageAnswer rules</li>
 * <li>Deferred: Stored for manual admin review and later response</li>
 * </ul>
 *
 * This class implements the Template Method pattern, providing a consistent request handling flow:
 * <ol>
 * <li>Validate the request</li>
 * <li>Store the incoming message</li>
 * <li>Process request-specific side effects</li>
 * <li>Attempt automatic response via GNetMessageAnswer rules</li>
 * <li>Return immediate response or await manual handling</li>
 * </ol>
 *
 * Subclasses implement the abstract methods to provide request-specific behavior.
 */
public abstract class AbstractRequestHandler extends AbstractGNetMessageHandler {

  @Autowired
  protected GNetResponseResolver responseResolver;

  @Autowired
  private GNetMessageCodeRegistry messageCodeRegistry;

  @Override
  public final MessageCategory getCategory() {
    return MessageCategory.REQUEST;
  }

  @Override
  public final HandlerResult<GNetMessage, MessageEnvelope> handle(GNetMessageContext context) throws Exception {
    // 1. Validate the request
    ValidationResult validation = validateRequest(context);
    if (!validation.valid()) {
      onValidationFailed(context, validation);
      return new HandlerResult.ProcessingError<>(validation.errorCode(), validation.message());
    }

    // 1b. Pre-process hook for early responses (e.g., not-in-list rejection for handshake)
    Optional<HandlerResult<GNetMessage, MessageEnvelope>> earlyResult = preProcess(context);
    if (earlyResult.isPresent()) {
      return earlyResult.get();
    }

    // 2. Store the incoming message
    GNetMessage storedRequest = storeIncomingMessage(context);

    // 3. Process request-specific side effects (e.g., store remote GTNet for handshake)
    processRequestSideEffects(context, storedRequest);

    // 4. Check for prior approval (e.g., previously granted server list access)
    Optional<? extends GNetMessageCode> priorApproval = checkPriorApproval(context);
    if (priorApproval.isPresent()) {
      GNetMessageCode responseCode = priorApproval.get();
      applyResponseSideEffects(context, responseCode, storedRequest);
      MessageEnvelope response = buildResponse(context, responseCode, null, storedRequest);
      return new HandlerResult.ImmediateResponse<>(response);
    }

    // 4b. Some requests are left to the administrator whatever the rules say
    if (!mayAnswerAutomatically(context)) {
      return new HandlerResult.AwaitingManualResponse<>(storedRequest);
    }

    // 5. Try automatic response via GNetMessageAnswer rules
    Optional<GNetResponseResolver.ResolvedResponse> autoResponse = responseResolver
        .resolveAutoResponse(context.getAutoResponseRules(), context.getRemoteGNet(), context.getParams());

    if (autoResponse.isPresent()) {
      // 6a. Build and return automatic response
      GNetResponseResolver.ResolvedResponse resolved = autoResponse.get();

      // Apply any post-response actions (e.g., update GTNet state after accept)
      applyResponseSideEffects(context, resolved.responseCode(), storedRequest);

      MessageEnvelope response = buildResponse(context, resolved.responseCode(), resolved.message(), storedRequest);
      applyWaitDaysApply(response, resolved.waitDaysApply());
      return new HandlerResult.ImmediateResponse<>(response);
    } else {
      // 6b. Check for handler default response (e.g., handshake defaults to ACCEPT)
      Optional<? extends GNetMessageCode> defaultResponse = getDefaultResponseCode(context);
      if (defaultResponse.isPresent()) {
        GNetMessageCode responseCode = defaultResponse.get();
        applyResponseSideEffects(context, responseCode, storedRequest);
        MessageEnvelope response = buildResponse(context, responseCode, null, storedRequest);
        return new HandlerResult.ImmediateResponse<>(response);
      }
      // 6c. No auto-response, no default, wait for admin
      return new HandlerResult.AwaitingManualResponse<>(storedRequest);
    }
  }

  /**
   * Persists and transfers the cooling-off period selected by an automatic response rule. Only a rejecting answer
   * carries it; on an acceptance it would lock the requester out of access that was just granted.
   */
  private void applyWaitDaysApply(MessageEnvelope response, Short waitDaysApply) {
    if (response == null || waitDaysApply == null || !messageCodeRegistry.isRejection(response.messageCode)) {
      return;
    }
    response.waitDaysApply = waitDaysApply;
    if (response.idSourceGNetMessage != null) {
      gnetMessageJpaRepository.findById(response.idSourceGNetMessage).ifPresent(message -> {
        message.setWaitDaysApply(waitDaysApply);
        gnetMessageJpaRepository.save(message);
      });
    }
  }

  /**
   * Pre-process hook called after validation but before message storage. Can return an immediate response to
   * short-circuit the template method flow (e.g., for early rejection when the remote server is not in our list).
   *
   * Default returns empty (normal flow continues).
   *
   * @param context the message context
   * @return Optional containing an early result to return, or empty to continue normal flow
   */
  protected Optional<HandlerResult<GNetMessage, MessageEnvelope>> preProcess(GNetMessageContext context)
      throws Exception {
    return Optional.empty();
  }

  /**
   * Checks if this request should be auto-accepted based on prior approval.
   *
   * Override this method to implement "repeat approval" logic where a previously approved request type from the same
   * remote can be auto-accepted without requiring GNetMessageAnswer rules.
   *
   * @param context the message context
   * @return Optional containing the response code if prior approval exists, empty otherwise
   */
  protected Optional<? extends GNetMessageCode> checkPriorApproval(GNetMessageContext context) {
    return Optional.empty();
  }

  /**
   * Whether the automatic response rules may decide this request. Override it when accepting the request would open
   * something only an administrator may open; the request then waits as a whole for a manual answer.
   *
   * @param context the message context
   * @return true when the rules and the default response of the handler apply
   */
  protected boolean mayAnswerAutomatically(GNetMessageContext context) {
    return true;
  }

  /**
   * Returns the default response code when no GNetMessageAnswer rule matches and no prior approval exists. Default
   * returns empty (await manual review). Override for handlers that should auto-respond even without rules (e.g.,
   * handshake defaults to ACCEPT).
   *
   * @param context the message context
   * @return Optional containing the default response code, or empty to await manual review
   */
  protected Optional<? extends GNetMessageCode> getDefaultResponseCode(GNetMessageContext context) {
    return Optional.empty();
  }

  /**
   * Validates the incoming request.
   *
   * Subclasses should check:
   * <ul>
   * <li>Required parameters are present</li>
   * <li>Parameter values are valid</li>
   * <li>Pre-conditions are met (e.g., remote domain is known)</li>
   * </ul>
   *
   * @param context the message context
   * @return validation result indicating success or failure with error details
   */
  protected abstract ValidationResult validateRequest(GNetMessageContext context);

  /**
   * Records whatever a refused request should still leave behind, called after {@link #validateRequest} has rejected
   * the message and before the error is returned. The message itself is deliberately not stored - a caller that was
   * refused must not appear as a partner - so this hook exists for the cases where the refusal is nevertheless worth
   * knowing about on this side.
   *
   * <p>
   * The default does nothing. An override must be cheap and must not throw: it runs on a request that is already being
   * refused, and an exception here would turn a clean refusal into a failed request.
   * </p>
   *
   * @param context    the message context
   * @param validation the failed result, carrying the error code that says why
   */
  protected void onValidationFailed(GNetMessageContext context, ValidationResult validation) {
    // Nothing by default; a refused request usually leaves no trace.
  }

  /**
   * Processes request-specific side effects before response determination.
   *
   * Called after the message is stored but before auto-response is evaluated. Use for operations that must happen
   * regardless of the response, such as storing a new remote GTNet entity during first handshake.
   *
   * @param context       the message context
   * @param storedRequest the persisted request message
   */
  protected abstract void processRequestSideEffects(GNetMessageContext context, GNetMessage storedRequest);

  /**
   * Applies side effects after a response is determined.
   *
   * Called only when an automatic response is generated. Use for operations that depend on the response type, such as
   * updating GTNet state flags after accepting a request.
   *
   * Default implementation does nothing. Override if response-dependent side effects are needed.
   *
   * @param context       the message context
   * @param responseCode  the determined response code
   * @param storedRequest the original request message
   */
  protected void applyResponseSideEffects(GNetMessageContext context, GNetMessageCode responseCode,
      GNetMessage storedRequest) {
    // Default: no side effects
  }

  /**
   * Builds the response envelope for the given response code.
   *
   * Default implementation creates a response message with the given code and message, stores it, and wraps it in an
   * envelope. Override to customize response building (e.g., add payload).
   *
   * @param context         the message context
   * @param responseCode    the response message code
   * @param message         optional text message
   * @param originalRequest the original request message (for reply linking)
   * @return the response envelope ready for transmission
   */
  protected MessageEnvelope buildResponse(GNetMessageContext context, GNetMessageCode responseCode, String message,
      GNetMessage originalRequest) {
    Map<String, GNetMessageParam> responseParams = buildResponseParams(context, responseCode);
    GNetMessage responseMsg = storeResponseMessage(context, responseCode, message, responseParams, originalRequest);
    return createResponseEnvelope(context, responseMsg);
  }

  /**
   * Builds the response parameters map.
   *
   * Default implementation returns an empty map. Override to add response-specific parameters.
   *
   * @param context      the message context
   * @param responseCode the response message code
   * @return map of parameter names to values
   */
  protected Map<String, GNetMessageParam> buildResponseParams(GNetMessageContext context,
      GNetMessageCode responseCode) {
    return new java.util.HashMap<>();
  }
}
