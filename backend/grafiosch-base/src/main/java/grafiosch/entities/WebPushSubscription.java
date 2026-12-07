package grafiosch.entities;

import java.time.LocalDateTime;

import com.fasterxml.jackson.annotation.JsonIgnore;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * The Web Push subscription of one browser installation of a user, created by an explicit activation on that device.
 * The endpoint is a capability URL of the browser vendor's push service; together with the client keys
 * {@code p256dh} and {@code auth} it lets the server send encrypted notifications to the device.
 *
 * <p>
 * A row disappears only through the user, the deletion of the account, a password reset by mail, a rotation of the
 * VAPID key, or the push service answering {@code 404}/{@code 410}. Transient failures of the push service are only
 * counted. The entity is never sent over REST; the device list receives a {@code WebPushDeviceDTO}.
 * </p>
 */
@Entity
@Table(name = WebPushSubscription.TABNAME)
public class WebPushSubscription extends UserBaseID {
  public static final String TABNAME = "web_push_subscription";
  public static final int DEVICE_NAME_MAX_LENGTH = 50;
  public static final int ENDPOINT_MAX_LENGTH = 1024;

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "id_web_push_subscription")
  private Integer idWebPushSubscription;

  @Column(name = "id_user", nullable = false)
  private Integer idUser;

  @JsonIgnore
  @Column(name = "endpoint", nullable = false, length = ENDPOINT_MAX_LENGTH)
  private String endpoint;

  /** Hex SHA-256 of the endpoint, unique; the endpoint itself is too long for a unique index. */
  @JsonIgnore
  @Column(name = "endpoint_hash", nullable = false, length = 64)
  private String endpointHash;

  @JsonIgnore
  @Column(name = "p256dh", nullable = false, length = 100)
  private String p256dh;

  @JsonIgnore
  @Column(name = "auth", nullable = false, length = 30)
  private String auth;

  @Column(name = "device_name", nullable = false, length = DEVICE_NAME_MAX_LENGTH)
  private String deviceName;

  /** Whether notifications on this device carry the full text; otherwise only the short text. */
  @Column(name = "full_content", nullable = false)
  private boolean fullContent;

  @Column(name = "created_at", nullable = false)
  private LocalDateTime createdAt;

  /** Last confirmation of the row by the client after a sign-in. */
  @Column(name = "last_seen_at", nullable = false)
  private LocalDateTime lastSeenAt;

  /** Last acceptance of a notification by the push service. */
  @Column(name = "last_success_at")
  private LocalDateTime lastSuccessAt;

  @Column(name = "last_failure_at")
  private LocalDateTime lastFailureAt;

  /** HTTP status of the last failure, 0 for a timeout or an I/O error. */
  @Column(name = "last_failure_status")
  private Short lastFailureStatus;

  /** Consecutive failures, reset by a success; for diagnosis only. */
  @Column(name = "failure_count", nullable = false)
  private short failureCount;

  protected WebPushSubscription() {
  }

  public WebPushSubscription(Integer idUser, String endpoint, String endpointHash, String p256dh, String auth,
      String deviceName, LocalDateTime now) {
    this.idUser = idUser;
    this.endpoint = endpoint;
    this.endpointHash = endpointHash;
    this.p256dh = p256dh;
    this.auth = auth;
    this.deviceName = deviceName;
    this.createdAt = now;
    this.lastSeenAt = now;
  }

  /**
   * Gives the row to a new owner or refreshes it with the keys of a new activation. A row taken over from another user
   * starts again with the short text and without delivery history.
   *
   * @param newOwner   the activating user
   * @param p256dh     client public key of the new subscription
   * @param auth       client auth secret of the new subscription
   * @param deviceName name proposed or edited on the device
   * @param now        time of the activation, UTC
   */
  public void activate(Integer newOwner, String p256dh, String auth, String deviceName, LocalDateTime now) {
    if (!newOwner.equals(idUser)) {
      idUser = newOwner;
      fullContent = false;
      createdAt = now;
      lastSuccessAt = null;
      lastFailureAt = null;
      lastFailureStatus = null;
      failureCount = 0;
    }
    this.p256dh = p256dh;
    this.auth = auth;
    this.deviceName = deviceName;
    this.lastSeenAt = now;
  }

  @Override
  public Integer getId() {
    return idWebPushSubscription;
  }

  public Integer getIdWebPushSubscription() {
    return idWebPushSubscription;
  }

  @Override
  public Integer getIdUser() {
    return idUser;
  }

  @Override
  public void setIdUser(Integer idUser) {
    this.idUser = idUser;
  }

  public String getEndpoint() {
    return endpoint;
  }

  public String getEndpointHash() {
    return endpointHash;
  }

  public String getP256dh() {
    return p256dh;
  }

  public String getAuth() {
    return auth;
  }

  public String getDeviceName() {
    return deviceName;
  }

  public void setDeviceName(String deviceName) {
    this.deviceName = deviceName;
  }

  public boolean isFullContent() {
    return fullContent;
  }

  public void setFullContent(boolean fullContent) {
    this.fullContent = fullContent;
  }

  public LocalDateTime getCreatedAt() {
    return createdAt;
  }

  public LocalDateTime getLastSeenAt() {
    return lastSeenAt;
  }

  public void setLastSeenAt(LocalDateTime lastSeenAt) {
    this.lastSeenAt = lastSeenAt;
  }

  public LocalDateTime getLastSuccessAt() {
    return lastSuccessAt;
  }

  public LocalDateTime getLastFailureAt() {
    return lastFailureAt;
  }

  public Short getLastFailureStatus() {
    return lastFailureStatus;
  }

  public short getFailureCount() {
    return failureCount;
  }
}
