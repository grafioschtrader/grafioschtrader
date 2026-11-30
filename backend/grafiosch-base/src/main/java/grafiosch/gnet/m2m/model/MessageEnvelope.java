package grafiosch.gnet.m2m.model;

import java.time.LocalDateTime;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonProperty;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetMessage;
import grafiosch.entities.GNetMessage.GNetMessageParam;
import grafiosch.gnet.GNetTime;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.JsonNode;

/**
 * Wrapper for all machine-to-machine (M2M) communication between GTNet instances.
 *
 * Every HTTP request/response between peers is wrapped in a MessageEnvelope, providing:
 * <ul>
 * <li>Sender identification (sourceDomain)</li>
 * <li>Reply correlation (souceIdForReply links to the sender's message ID)</li>
 * <li>Message type and parameters (messageCode, gnetMessageParamMap)</li>
 * <li>Optional arbitrary payload (JSON node for type-specific data like GTNet during handshake)</li>
 * </ul>
 *
 */
@Schema(description = """
    Wrapper for machine-to-machine (M2M) communication between GTNet instances. Every HTTP request/response is
    wrapped in this envelope, providing sender identification, reply correlation, message type with parameters,
    and optional JSON payload for type-specific data. Used by BaseDataClient for sending and GNetM2MResource
    for receiving.""")
public class MessageEnvelope {

  @Schema(description = """
      Base URL of the sending domain (e.g., 'https://example.com:8080'). Identifies the origin of the message
      and is used by the receiver to look up the corresponding GTNet entry for token validation.""")
  @NotBlank
  @Size(max = 255)
  public String sourceDomain;

  @Schema(description = """
      The sender's local message ID (idGNetMessage). The receiver stores this in their idSourceGNetMessage field
      when saving the received message, enabling cross-system message correlation, and uses it to recognize a repeated
      delivery. Absent for a code whose sender keeps no message row of its own - the ping and the machine-to-machine
      payload exchanges - which is why the protocol descriptor decides per code whether it must be present.""")
  @JsonProperty("idSourceGtNetMessage")
  public Integer idSourceGNetMessage;

  @Schema(description = """
      For cancellation messages, the sender-local ID of the maintenance or discontinuation announcement being
      cancelled. The receiver resolves this value against idSourceGNetMessage and stores its own local original ID.""")
  public Integer idOriginalMessage;

  @Schema(description = "UTC timestamp when the message was created. Used for ordering and staleness detection.")
  @NotNull
  public LocalDateTime timestamp;

  @Schema(description = "Message type code from GTNetMessageCodeType. Determines how the receiver processes this message.")
  public byte messageCode;

  @Schema(description = """
      Typed parameters specific to this message code. Key is parameter name, value contains the actual data.
      Structure defined by GNetModelHelper for each message type.""")
  @JsonProperty("gtNetMessageParamMap")
  public Map<@Size(max = 32) String, @Valid GNetMessageParam> gnetMessageParamMap;

  @Schema(description = """
      Indicates whether the sending server is currently busy. When true, the recipient should limit communication to
      server status changes only. This flag is set from the source GTNet entry's serverBusy field and allows
      capacity-constrained servers to reduce message load.""")
  public boolean serverBusy;

  @Schema(description = "Optional free-text message for human-readable context or notes.")
  @Size(max = 1000)
  public String message;

  @Schema(description = """
      Optional JSON payload for complex, type-specific data. Used during handshake to transmit the full GTNet
      entity of the sender. Can contain any serializable object based on the message code.""")
  public JsonNode payload;

  @Schema(description = """
      The sender's GTNet entry containing current status and capabilities. Always included in every message
      to keep the receiver's local copy of this remote's configuration synchronized. Uses GNetPublicDTO
      to exclude sensitive authentication tokens.""")
  @JsonProperty("sourceGtNet")
  public GNetPublicDTO sourceGNet;

  @Schema(description = """
      For response messages only: The idSourceGNetMessage of the original request being responded to.
      This allows the original requester to link the incoming response to their sent request.
      For example: Server A sends request (ID=100), Server B receives and stores it with idSourceGNetMessage=100.
      When Server B replies, replyToSourceId=100 so Server A can link the response to its original request.""")
  public Integer replyToSourceId;

  @Schema(description = """
      Cooling-off period in days after a negative/rejection response. If set, the requesting domain must wait this
      many days before submitting another request of the same type. 0 means no waiting period. Only applicable
      for REJECT response codes.""")
  public Short waitDaysApply;

  @Schema(description = """
      Visibility level for the message. Controls who can see the message on the receiving end:
      0 = ALL_USERS (visible to everyone), 1 = ADMIN_ONLY (visible only to administrators).
      Primarily used for admin-to-admin messages.""")
  @Min(0)
  @Max(1)
  public byte visibility;

  @Schema(description = """
      Stable, machine-readable reason for an outcome that is not a semantic answer. Carried by GT_NET_ERROR_S and by
      every refusal code, so the sender can distinguish a malformed envelope, a missing grant, an exhausted budget and
      an active cooling-off period without parsing the free-text message. Null on an ordinary response.""")
  @Size(max = 50)
  public String errorMsgCode;

  public MessageEnvelope() {
  }

  /**
   * The envelope of a machine-to-machine payload exchange: an intraday or historical price request, a push, a coverage
   * or metadata lookup, an exchange sync.
   *
   * <p>
   * These are not messages of a conversation. No row is written for them, so the envelope names no sender-local
   * message; the answer comes back in the same HTTP response and is read by {@code GNetResponseValidator}. The one
   * factory exists because every one of these senders needs exactly the same five fields, and a sender that forgot one
   * of them was refused by the peer for the whole release — the receiver reads the timestamp as UTC, which is what
   * {@code GNetTime} guarantees here.
   * </p>
   *
   * @param sourceGNet the local GTNet entry, which supplies the domain and the busy flag
   * @param messageCode the wire value of the code being sent, declared {@code transientSend()} in the protocol
   * @param payload     the request payload, already converted to a tree
   * @return the envelope to post to the peer
   */
  public static MessageEnvelope forExchange(GNet sourceGNet, byte messageCode, JsonNode payload) {
    MessageEnvelope me = new MessageEnvelope();
    me.sourceDomain = sourceGNet.getDomainRemoteName();
    me.sourceGNet = new GNetPublicDTO(sourceGNet);
    me.serverBusy = sourceGNet.isServerBusy();
    me.messageCode = messageCode;
    me.timestamp = GNetTime.now();
    me.payload = payload;
    return me;
  }

  public MessageEnvelope(GNet sourceGNet, GNetMessage gnetMsg) {
    this(sourceGNet, gnetMsg, sourceGNet.isServerBusy());
  }

  /**
   * Creates a new MessageEnvelope with the source server's GTNet entry and busy status.
   *
   * @param sourceGNet the GTNet entry of the sending server (converted to DTO to exclude tokens)
   * @param gnetMsg    the message to wrap
   * @param serverBusy  whether the source server is currently busy
   */
  public MessageEnvelope(GNet sourceGNet, GNetMessage gnetMsg, boolean serverBusy) {
    this.sourceDomain = sourceGNet.getDomainRemoteName();
    this.idSourceGNetMessage = gnetMsg.getIdGNetMessage();
    this.idOriginalMessage = gnetMsg.getIdOriginalMessage();
    this.timestamp = gnetMsg.getTimestamp();
    this.messageCode = gnetMsg.getMessageCodeValue();
    this.gnetMessageParamMap = gnetMsg.getGnetMessageParamMap();
    this.message = gnetMsg.getMessage();
    this.serverBusy = serverBusy;
    this.sourceGNet = new GNetPublicDTO(sourceGNet);
    this.waitDaysApply = gnetMsg.getWaitDaysApply();
    this.visibility = gnetMsg.getVisibilityValue();
    this.errorMsgCode = gnetMsg.getErrorMsgCode();
  }
}
