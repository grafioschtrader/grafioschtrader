package grafiosch.entities;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.common.PropertyOnlyCreation;
import grafiosch.common.PropertySelectiveUpdatableOrWhenNull;
import grafiosch.gnet.DeliveryStatus;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetMessageCode;
import grafiosch.gnet.MessageVisibility;
import grafiosch.gnet.SendReceivedType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapKeyColumn;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

/**
 * Records messages exchanged between GT-Network instances for handshake, data requests, and notifications.
 *
 * The messaging model supports both point-to-point and broadcast communication patterns:
 * <ul>
 * <li>Point-to-point: Messages sent to a specific remote domain (e.g., handshake, data requests)</li>
 * <li>Broadcast: Messages sent to all domains matching certain criteria (e.g., maintenance announcements)</li>
 * </ul>
 *
 * Message threading is supported via {@code replyTo} (local reply chain) and {@code idSourceGNetMessage} (remote
 * message correlation). The combination enables both peers to track conversation threads.
 *
 * The {@code gnetMessageParamMap} contains typed parameters specific to each message code, enabling extensible payloads
 * without schema changes.
 *
 * @see GNetMessageCode for message code interface
 * @see SendReceivedType for message direction tracking
 */
@Entity
@Table(name = GNetMessage.TABNAME)
@Schema(description = """
    Records messages exchanged between GT-Network instances for handshake, data requests, and notifications.
    Each message is stored at both sender and receiver with appropriate direction flags. Supports conversation
    threading via replyTo (local) and idSourceGNetMessage (remote correlation). The gnetMessageParamMap
    contains typed parameters specific to each message code, enabling extensible payloads. Message codes ending
    with '_C' are client-initiated; codes ending with '_S' are server responses; codes containing '_ALL_' are
    broadcast to multiple recipients.""")
public class GNetMessage extends BaseID<Integer> {

  public static final String TABNAME = "g_net_message";
  public static final String GT_NET_MESSAGE_PARAM = "g_net_message_param";

  /**
   * Pluggable resolver for converting message code byte values to their string names. By default, resolves only core
   * protocol codes (0-54). Application modules can set a custom resolver that also handles app-specific codes (60+).
   */
  private static volatile Function<Byte, String> messageCodeResolver = value -> {
    GNetMessageCode code = GNetCoreMessageCode.getByValue(value);
    return code != null ? code.name() : null;
  };

  /**
   * Sets a custom message code resolver. Call this during application startup to enable resolution of app-specific
   * message codes.
   *
   * @param resolver function that converts byte value to enum name string
   */
  public static void setMessageCodeResolver(Function<Byte, String> resolver) {
    messageCodeResolver = resolver;
  }

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "id_g_net_message")
  private Integer idGNetMessage;

  @Schema(description = """
      Foreign key to GTNet. For sent messages (SEND), this is the ID of the target remote domain. For received
      messages (RECEIVED), this is the ID of the source remote domain. This bidirectional interpretation enables
      grouping messages by conversation partner.""")
  @Column(name = "id_g_net")
  private Integer idGNet;

  @Schema(description = """
      UTC timestamp when this message was created. All timestamps in GTNet use UTC to ensure consistent ordering
      across time zones and enable proper correlation of request-response pairs.""")
  @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = BaseConstants.STANDARD_DATE_TIME_FORMAT)
  @Column(name = "timestamp")
  private LocalDateTime timestamp;

  @Schema(description = """
      Direction indicator for the message. Uses SendReceivedType enum: SEND (0) for outgoing messages, RECEIVED (1)
      for incoming messages, ANSWER (2) for transient response messages that may not be persisted. This field enables
      filtering and display of message threads from the local perspective.""")
  @Column(name = "send_recv")
  private byte sendRecv;

  @Schema(description = """
      The message ID from the remote system, used for reply correlation. When responding to a received message,
      this field stores the remote's idGNetMessage so the remote can match our response to its original request.
      Enables conversation threading across system boundaries.""")
  @PropertyOnlyCreation
  @Column(name = "id_source_g_net_message")
  private Integer idSourceGNetMessage;

  @Schema(description = """
      Local reply chain reference. Points to a previous local GNetMessage that this message is replying to.
      Used in conjunction with idSourceGNetMessage for full conversation threading. Null for initial messages
      that don't reply to anything.""")
  @PropertyOnlyCreation
  @Column(name = "reply_to")
  private Integer replyTo;

  @Schema(description = """
      Reference to the original announcement message that this cancellation message refers to. Only used for
      cancellation message codes (GT_NET_MAINTENANCE_CANCEL_ALL_C and GT_NET_OPERATION_DISCONTINUED_CANCEL_ALL_C).
      Enables the GNetFutureMessageDeliveryTask to find recipients who received the original announcement and
      need the cancellation, vs. recipients who haven't received the original and should receive neither.""")
  @PropertyOnlyCreation
  @Column(name = "id_original_message")
  private Integer idOriginalMessage;

  @Schema(description = """
      The message type code. Determines the message semantics and expected payload structure. Codes ending with '_C'
      are client-initiated requests; codes ending with '_S' are server responses; codes containing '_ALL_' are
      broadcast to multiple recipients.""")
  @PropertySelectiveUpdatableOrWhenNull
  @Column(name = "message_code")
  private byte messageCode;

  @Schema(description = """
      Optional free-text message content. Typically used for human-readable notes added by administrators, such as
      reasons for rejection or additional context. Displayed alongside the structured message parameters in the UI.""")
  @PropertyOnlyCreation
  @Column(name = "message")
  private String message;

  @Schema(description = """
      Visibility level for this message. Controls who can see the message:
      ALL_USERS (0) = visible to everyone, ADMIN_ONLY (1) = visible only to administrators.
      Thread visibility rules: replies to ADMIN_ONLY threads are forced to ADMIN_ONLY,
      replies to ALL_USERS threads can be either visibility level.""")
  @PropertyOnlyCreation
  @Column(name = "visibility")
  private byte visibility = MessageVisibility.ALL_USERS.getValue();

  @Schema(description = """
      Error message code for failed operations. Contains the i18n key (not yet translated) that describes what went
      wrong. The frontend translates this code to the user's language for display. Null when the message represents
      a successful operation.""")
  @Column(name = "error_msg_code")
  private String errorMsgCode;

  @Schema(description = """
      Read status flag for inbox management. Set to true when the administrator has viewed/acknowledged this message.
      Used to highlight unread messages in the UI and track which messages require attention.""")
  @PropertyAlwaysUpdatable
  @Column(name = "has_been_read")
  private boolean hasBeenRead;

  @Schema(description = """
      Delivery status for outgoing messages. Tracks whether the message was successfully transmitted to the remote
      domain. PENDING (0) = queued or retries possible, DELIVERED (1) = successfully sent, FAILED (2) = all retries
      exhausted. For received messages (sendRecv = RECEIVED), this field is not applicable.""")
  @Column(name = "delivery_status")
  private byte deliveryStatus = DeliveryStatus.PENDING.getValue();

  @Schema(description = """
      Cooling-off period in days after a negative/rejection response. If set, the requesting domain must wait this
      many days before submitting another request of the same type. Helps prevent request spam and gives
      administrators time to review persistent requesters. 0 means no waiting period.""")
  @Min(value = 0)
  @Max(value = 9999)
  @Column(name = "wait_days_apply", nullable = false)
  private Short waitDaysApply = 0;

  @ElementCollection(fetch = FetchType.EAGER)
  @MapKeyColumn(name = "param_name")
  @CollectionTable(name = GT_NET_MESSAGE_PARAM, joinColumns = @JoinColumn(name = "id_g_net_message"))
  private Map<String, GNetMessageParam> gnetMessageParamMap = new HashMap<>();

  @Schema(description = """
      Transient field indicating whether this message can be deleted. Computed by the backend based on message type,
      delivery status, and whether the message is still awaiting a response. Messages with replyTo set (response messages)
      should not show a checkbox as they are cascade-deleted with their parent request.""")
  @Transient
  private boolean canDelete;

  public GNetMessage() {
  }

  public GNetMessage(Integer idGNet, LocalDateTime timestamp, byte sendRecv, Integer replyTo, byte messageCode,
      String message, Map<String, GNetMessageParam> gnetMessageParamMap) {
    super();
    this.idGNet = idGNet;
    this.timestamp = timestamp;
    this.sendRecv = sendRecv;
    this.replyTo = replyTo;
    this.messageCode = messageCode;
    this.message = message;
    this.gnetMessageParamMap = gnetMessageParamMap;
  }

  public Integer getIdGNetMessage() {
    return idGNetMessage;
  }

  public void setIdGNetMessage(Integer idGNetMessage) {
    this.idGNetMessage = idGNetMessage;
  }

  public Integer getIdGNet() {
    return idGNet;
  }

  public void setIdGNet(Integer idGNet) {
    this.idGNet = idGNet;
  }

  public LocalDateTime getTimestamp() {
    return timestamp;
  }

  public void setTimestamp(LocalDateTime timestamp) {
    this.timestamp = timestamp;
  }

  public SendReceivedType getSendRecv() {
    return SendReceivedType.getSendReceivedType(sendRecv);
  }

  public void setSendRecv(SendReceivedType sendReceivedType) {
    this.sendRecv = sendReceivedType.getValue();
  }

  public Integer getIdSourceGNetMessage() {
    return idSourceGNetMessage;
  }

  public void setIdSourceGNetMessage(Integer idSourceGNetMessage) {
    this.idSourceGNetMessage = idSourceGNetMessage;
  }

  public Integer getReplyTo() {
    return replyTo;
  }

  public void setReplyTo(Integer replyTo) {
    this.replyTo = replyTo;
  }

  public Integer getIdOriginalMessage() {
    return idOriginalMessage;
  }

  public void setIdOriginalMessage(Integer idOriginalMessage) {
    this.idOriginalMessage = idOriginalMessage;
  }

  /**
   * Gets the raw byte value of the message code.
   *
   * @return the message code byte value
   */
  public byte getMessageCodeValue() {
    return messageCode;
  }

  /**
   * Gets the message code as a string enum name for JSON serialization. Uses the configured resolver to convert the
   * byte value to the corresponding enum constant name (e.g., "GT_NET_MAINTENANCE_ALL_C"). This transient field enables
   * the frontend to display translated message code labels.
   *
   * @return the enum constant name, or null if the code is not recognized
   */
  @Transient
  @Schema(description = """
      The message code as a string enum name for display. Converted from the internal byte value to enable frontend
      translation lookup. Examples: GT_NET_PING, GT_NET_MAINTENANCE_ALL_C, GT_NET_LASTPRICE_EXCHANGE_SEL_C.""")
  public String getMessageCode() {
    return messageCodeResolver.apply(messageCode);
  }

  /**
   * Sets the message code using a GNetMessageCode interface.
   *
   * @param messageCode the message code implementing GNetMessageCode
   */
  public void setMessageCode(GNetMessageCode messageCode) {
    this.messageCode = messageCode.getValue();
  }

  /**
   * Sets the message code using a raw byte value.
   *
   * @param messageCode the message code byte value
   */
  public void setMessageCodeValue(byte messageCode) {
    this.messageCode = messageCode;
  }

  public String getMessage() {
    return message;
  }

  public void setMessage(String message) {
    this.message = message;
  }

  /**
   * Gets the visibility level for this message.
   *
   * @return the MessageVisibility enum value
   */
  public MessageVisibility getVisibility() {
    return MessageVisibility.getByValue(visibility);
  }

  /**
   * Sets the visibility level for this message.
   *
   * @param visibility the MessageVisibility enum value
   */
  public void setVisibility(MessageVisibility visibility) {
    this.visibility = visibility.getValue();
  }

  /**
   * Gets the raw byte value of the visibility.
   *
   * @return the visibility byte value
   */
  public byte getVisibilityValue() {
    return visibility;
  }

  /**
   * Sets the visibility using a raw byte value.
   *
   * @param visibility the visibility byte value
   */
  public void setVisibilityValue(byte visibility) {
    this.visibility = visibility;
  }

  public String getErrorMsgCode() {
    return errorMsgCode;
  }

  public void setErrorMsgCode(String errorMsgCode) {
    this.errorMsgCode = errorMsgCode;
  }

  public Map<String, GNetMessageParam> getGnetMessageParamMap() {
    return gnetMessageParamMap;
  }

  public void setGnetMessageParamMap(Map<String, GNetMessageParam> gnetMessageParamMap) {
    this.gnetMessageParamMap = gnetMessageParamMap;
  }

  public boolean isHasBeenRead() {
    return hasBeenRead;
  }

  public void setHasBeenRead(boolean hasBeenRead) {
    this.hasBeenRead = hasBeenRead;
  }

  public DeliveryStatus getDeliveryStatus() {
    return DeliveryStatus.getDeliveryStatus(deliveryStatus);
  }

  public void setDeliveryStatus(DeliveryStatus deliveryStatus) {
    this.deliveryStatus = deliveryStatus.getValue();
  }

  @Override
  public Integer getId() {
    return idGNetMessage;
  }

  public Short getWaitDaysApply() {
    return waitDaysApply;
  }

  public void setWaitDaysApply(Short waitDaysApply) {
    this.waitDaysApply = waitDaysApply;
  }

  public boolean isCanDelete() {
    return canDelete;
  }

  public void setCanDelete(boolean canDelete) {
    this.canDelete = canDelete;
  }

  @Embeddable
  public static class GNetMessageParam extends BaseParam {
    public GNetMessageParam() {
    }

    public GNetMessageParam(String paramValue) {
      this.paramValue = paramValue;
    }

    /**
     * The bound belongs here rather than on {@link BaseParam}, because the column widths of the two element collections
     * differ: {@code g_net_message_param.param_value} is {@code varchar(255)} while
     * {@code algo_rule_strategy_param.param_value} is {@code varchar(24)}. Bean Validation aggregates constraints
     * across the hierarchy, so declaring it on the override adds it for GTNet parameters alone. Without it an over-long
     * inbound value is a {@code DataException} and an HTTP 500 instead of a protocol rejection.
     */
    @Override
    @Size(max = 255)
    public String getParamValue() {
      return super.getParamValue();
    }
  }

  public void checkAndUpdateSomeValues() {
    waitDaysApply = waitDaysApply == null ? 0 : waitDaysApply;
    // Remove entries with null paramValue as the database doesn't allow nulls
    if (gnetMessageParamMap != null) {
      gnetMessageParamMap.entrySet().removeIf(e -> e.getValue() == null || e.getValue().getParamValue() == null);
    }
  }

  @Override
  public String toString() {
    String paramMapStr = (gnetMessageParamMap != null) ? gnetMessageParamMap.entrySet().stream()
        .map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(", ", "{", "}")) : "null";

    return "GNetMessage [idGNetMessage=" + idGNetMessage + ", idGNet=" + idGNet + ", timestamp=" + timestamp
        + ", sendRecv=" + sendRecv + ", idSourceGNetMessage=" + idSourceGNetMessage + ", replyTo=" + replyTo
        + ", idOriginalMessage=" + idOriginalMessage + ", messageCode=" + messageCode + ", message=" + message
        + ", visibility=" + visibility + ", errorMsgCode=" + errorMsgCode + ", hasBeenRead=" + hasBeenRead
        + ", deliveryStatus=" + deliveryStatus + ", waitDaysApply=" + waitDaysApply + ", gnetMessageParamMap="
        + paramMapStr + "]";
  }
}
