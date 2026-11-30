package grafiosch.gnet.model;

import java.time.LocalDateTime;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetMessageAttemptStatus;
import io.swagger.v3.oas.annotations.media.Schema;

/** Administrator-facing delivery outcome for one message and target peer. */
@Schema(description = "Per-target delivery outcome of an outgoing GTNet background message.")
public class GNetMessageAttemptView {

  public final Integer idGNetMessageAttempt;
  public final Integer idGNetMessage;
  private final byte messageCode;

  @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = BaseConstants.STANDARD_DATE_TIME_FORMAT)
  public final LocalDateTime messageTimestamp;

  public final Integer idGNet;
  public final String targetDomain;
  private final byte attemptStatus;
  public final int tryCount;

  @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = BaseConstants.STANDARD_DATE_TIME_FORMAT)
  public final LocalDateTime lastAttemptTimestamp;

  @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = BaseConstants.STANDARD_DATE_TIME_FORMAT)
  public final LocalDateTime sendTimestamp;

  public final String lastError;

  public GNetMessageAttemptView(Integer idGNetMessageAttempt, Integer idGNetMessage, byte messageCode,
      LocalDateTime messageTimestamp, Integer idGNet, String targetDomain, byte attemptStatus, int tryCount,
      LocalDateTime lastAttemptTimestamp, LocalDateTime sendTimestamp, String lastError) {
    this.idGNetMessageAttempt = idGNetMessageAttempt;
    this.idGNetMessage = idGNetMessage;
    this.messageCode = messageCode;
    this.messageTimestamp = messageTimestamp;
    this.idGNet = idGNet;
    this.targetDomain = targetDomain;
    this.attemptStatus = attemptStatus;
    this.tryCount = tryCount;
    this.lastAttemptTimestamp = lastAttemptTimestamp;
    this.sendTimestamp = sendTimestamp;
    this.lastError = lastError;
  }

  public GNetCoreMessageCode getMessageCode() {
    return GNetCoreMessageCode.getByValue(messageCode);
  }

  public GNetMessageAttemptStatus getAttemptStatus() {
    return GNetMessageAttemptStatus.getByValue(attemptStatus);
  }
}
