package grafiosch.rest;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import grafiosch.dto.WebPushDeviceDTO;
import grafiosch.entities.User;
import grafiosch.entities.WebPushSubscription;
import grafiosch.service.DemoAccountService;
import grafiosch.webpush.WebPushOutcome;
import grafiosch.webpush.WebPushRequestLimiter;
import grafiosch.webpush.WebPushRequestLimiter.Purpose;
import grafiosch.webpush.WebPushService;
import grafiosch.webpush.WebPushService.UnavailableReason;
import grafiosch.webpush.WebPushService.WebPushConfigDTO;
import grafiosch.webpush.WebPushSubscriptionService;
import grafiosch.webpush.WebPushSubscriptionService.Activation;
import grafiosch.webpush.WebPushSubscriptionService.ConfirmState;
import grafiosch.webpush.WebPushVapidKeyService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Web Push notifications to the devices of the signed-in user. Every access to a device is restricted to the caller's
 * own rows; a foreign id answers 404. The browser names its own subscription by the hex SHA-256 of its endpoint in the
 * header {@value #ENDPOINT_HASH_HEADER}, so the endpoint, a capability URL, is sent only on activation.
 */
@RestController
@RequestMapping(RequestMappings.WEBPUSH_MAP)
@Tag(name = WebPushSubscription.TABNAME, description = "Web Push notifications to the devices of the user")
public class WebPushResource {
  public static final String ENDPOINT_HASH_HEADER = "X-Push-Endpoint-Hash";

  private final WebPushService webPushService;
  private final WebPushSubscriptionService subscriptionService;
  private final WebPushVapidKeyService keyService;
  private final WebPushRequestLimiter limiter;
  private final DemoAccountService demoAccounts;

  public WebPushResource(WebPushService webPushService, WebPushSubscriptionService subscriptionService,
      WebPushVapidKeyService keyService, WebPushRequestLimiter limiter, DemoAccountService demoAccounts) {
    this.webPushService = webPushService;
    this.subscriptionService = subscriptionService;
    this.keyService = keyService;
    this.limiter = limiter;
    this.demoAccounts = demoAccounts;
  }

  @Schema(description = "Client keys of a push subscription, as PushSubscription.toJSON() returns them")
  public record SubscriptionKeys(
      @Schema(description = "Client public key, uncompressed P-256 point as base64url") String p256dh,
      @Schema(description = "Client auth secret, 16 bytes as base64url") String auth) {
  }

  @Schema(description = "Explicit activation of the requesting browser")
  public record ActivationRequest(@Schema(description = "PushSubscription.endpoint") String endpoint,
      @Schema(description = "PushSubscription keys") SubscriptionKeys keys,
      @Schema(description = "Name of the device, 1 to 50 characters") String deviceName) {
  }

  @Schema(description = "Endpoint hash of the browser's subscription")
  public record ConfirmRequest(@Schema(description = "Hex SHA-256 of PushSubscription.endpoint") String endpointHash) {
  }

  @Schema(description = "Whose subscription the browser holds")
  public record ConfirmResponse(@Schema(description = "OWN, UNKNOWN or OTHER_USER") ConfirmState state) {
  }

  @Schema(description = "Editable attributes of a device")
  public record DeviceUpdate(@Schema(description = "Name of the device, 1 to 50 characters") String deviceName,
      @Schema(description = "Whether notifications on this device carry the full text") boolean fullContent) {
  }

  @Schema(description = "Answer of the push service to a test notification")
  public record TestResponse(@Schema(description = """
      ACCEPTED (accepted by the push service, not proof of display), GONE, REJECTED or TRANSIENT; null when push is \
      unavailable""") WebPushOutcome outcome) {
  }

  @Operation(summary = "Availability and public key", description = """
      available, the first unmet condition as reason, and the VAPID public key the browser subscribes with.""")
  @GetMapping(value = "/config", produces = APPLICATION_JSON_VALUE)
  public WebPushConfigDTO config() {
    // Visitors share a demo account's public password; none of them may receive its notifications on a phone
    return demoAccounts.isDemo(currentUser()) ? new WebPushConfigDTO(false, UnavailableReason.DEMO_ACCOUNT, null)
        : webPushService.config();
  }

  @Operation(summary = "The devices of the user")
  @GetMapping(value = "/subscription", produces = APPLICATION_JSON_VALUE)
  public List<WebPushDeviceDTO> list(@RequestHeader(value = ENDPOINT_HASH_HEADER, required = false) String hash) {
    return subscriptionService.list(currentUser().getIdUser(), hash);
  }

  @Operation(summary = "Activate the requesting browser", description = """
      Creates the subscription, refreshes the caller's own one, or takes over the one another user registered on the
      same browser.""")
  @PostMapping(value = "/subscription", produces = APPLICATION_JSON_VALUE)
  public WebPushDeviceDTO activate(@RequestBody ActivationRequest request) {
    User user = currentUser();
    demoAccounts.assertNotDemo(user);
    SubscriptionKeys keys = request.keys() == null ? new SubscriptionKeys(null, null) : request.keys();
    return subscriptionService.activate(user.getIdUser(),
        new Activation(request.endpoint(), keys.p256dh(), keys.auth(), request.deviceName()));
  }

  @Operation(summary = "Confirm the subscription after a sign-in", description = """
      Never creates or takes over a row. 30 requests per hour and user.""")
  @PostMapping(value = "/subscription/confirm", produces = APPLICATION_JSON_VALUE)
  public ConfirmResponse confirm(@RequestBody ConfirmRequest request) {
    Integer idUser = currentUser().getIdUser();
    if (!limiter.tryConsume(Purpose.CONFIRM, idUser)) {
      throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
    }
    return new ConfirmResponse(subscriptionService.confirm(idUser, request.endpointHash()));
  }

  @Operation(summary = "Rename a device and set its content choice")
  @PutMapping(value = "/subscription/{id}", produces = APPLICATION_JSON_VALUE)
  public WebPushDeviceDTO update(@PathVariable Integer id, @RequestBody DeviceUpdate update) {
    return subscriptionService.update(currentUser(), id, update.deviceName(), update.fullContent());
  }

  @Operation(summary = "Delete the subscription of the requesting browser", description = """
      Named by the header X-Push-Endpoint-Hash; only a subscription of the caller is deleted.""")
  @DeleteMapping(value = "/subscription/this")
  public ResponseEntity<Void> deleteThis(@RequestHeader(value = ENDPOINT_HASH_HEADER, required = false) String hash) {
    return subscriptionService.deleteThis(currentUser(), hash) ? ResponseEntity.noContent().build()
        : ResponseEntity.notFound().build();
  }

  @Operation(summary = "Delete a device")
  @DeleteMapping(value = "/subscription/{id}")
  public ResponseEntity<Void> delete(@PathVariable Integer id) {
    subscriptionService.delete(currentUser(), id);
    return ResponseEntity.noContent().build();
  }

  @Operation(summary = "Send a test notification to a device", description = """
      Full text, independent of the content choice. The answer is that of the push service, which accepted the message
      or not; it does not tell whether the device showed it. 5 requests per 10 minutes and user.""")
  @PostMapping(value = "/subscription/{id}/test", produces = APPLICATION_JSON_VALUE)
  public TestResponse test(@PathVariable Integer id) {
    User user = currentUser();
    demoAccounts.assertNotDemo(user);
    if (!limiter.tryConsume(Purpose.TEST, user.getIdUser())) {
      throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
    }
    return new TestResponse(subscriptionService.test(user, id));
  }

  @Operation(summary = "Rotate the VAPID key pair", description = """
      Deletes the key pair and every subscription of the instance; every device must be activated again.""")
  @PreAuthorize("hasRole('ADMIN')")
  @DeleteMapping(value = "/admin/vapidkey")
  public ResponseEntity<Void> rotateKey() {
    keyService.rotate();
    return ResponseEntity.noContent().build();
  }

  private static User currentUser() {
    return (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
  }
}
