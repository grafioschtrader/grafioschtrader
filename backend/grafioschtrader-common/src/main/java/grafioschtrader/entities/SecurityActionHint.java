package grafioschtrader.entities;

import java.time.LocalDateTime;

import grafiosch.entities.BaseID;
import grafioschtrader.types.SecurityActionHintReason;
import grafioschtrader.types.SecurityActionHintState;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * The case that the next security action of an instrument is missing in GT. It belongs to the instrument the action
 * starts from, so an instrument has at most one. Loads and GTNet peers create it, an administrator closes it by
 * recording the action or by dismissing the case. All times are UTC.
 */
@Entity
@Table(name = SecurityActionHint.TABNAME)
@Schema(description = "The case that the next security action of an instrument is missing")
public class SecurityActionHint extends BaseID<Integer> {
  public static final String TABNAME = "security_action_hint";

  /** Bit of {@link #sources}: the dividend load was redirected to another ISIN. */
  public static final byte SOURCE_DIVIDEND = 1;
  /** Bit of {@link #sources}: the split load was redirected to another ISIN. */
  public static final byte SOURCE_SPLIT = 2;
  /** Bit of {@link #sources}: a GTNet peer has recorded an action. */
  public static final byte SOURCE_GTNET = 4;
  /** Bit of {@link #sources}: the research of an instrument defect has found an action. */
  public static final byte SOURCE_RESEARCH = 8;
  /** Bit of {@link #sources}: a reverse split is recorded that has probably replaced the ISIN. */
  public static final byte SOURCE_REVERSE_SPLIT = 16;
  /** Bit of {@link #sources}: Nasdaq has announced a reverse split with a new CUSIP. */
  public static final byte SOURCE_NASDAQ = 32;

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "id_security_action_hint")
  private Integer idSecurityActionHint;

  @Column(name = "id_securitycurrency", nullable = false)
  private Integer idSecuritycurrency;

  /** ISIN of the instrument when the case was opened. */
  @Column(name = "isin_old", columnDefinition = "CHAR(12)", nullable = false)
  private String isinOld;

  /** Target of the latest redirect, null when no provider reported one. */
  @Column(name = "isin_target", columnDefinition = "CHAR(12)")
  private String isinTarget;

  @Column(name = "sources", nullable = false)
  private byte sources;

  @Column(name = "first_seen", nullable = false)
  private LocalDateTime firstSeen;

  @Column(name = "last_seen", nullable = false)
  private LocalDateTime lastSeen;

  /** Start of the latest accepted redirect request, which orders reports of concurrent loads. */
  @Column(name = "request_started_at")
  private LocalDateTime requestStartedAt;

  @Column(name = "occurrences", nullable = false)
  private int occurrences;

  @Column(name = "state", nullable = false)
  private byte state;

  /** Raised by every change of state, target or proposal; a request based on an older one is refused. */
  @Column(name = "revision", nullable = false)
  private int revision;

  /** The proposal as JSON, see {@link grafioschtrader.dto.SecurityActionProposal}. */
  @Column(name = "result_json", columnDefinition = "MEDIUMTEXT")
  private String resultJson;

  @Column(name = "reason_code")
  private Byte reasonCode;

  @Column(name = "decided_at")
  private LocalDateTime decidedAt;

  public SecurityActionHint() {
  }

  /** Opens a case for an instrument. */
  public SecurityActionHint(Security security, LocalDateTime now) {
    this.idSecuritycurrency = security.getIdSecuritycurrency();
    reset(security.getIsin(), now);
  }

  /** Starts over for another ISIN of the instrument. Key and revision stay, so an open dialog notices the change. */
  public final void reset(String isin, LocalDateTime now) {
    isinOld = isin;
    isinTarget = null;
    sources = 0;
    firstSeen = now;
    lastSeen = now;
    requestStartedAt = null;
    occurrences = 0;
    state = SecurityActionHintState.OPEN.getValue();
    resultJson = null;
    reasonCode = null;
    decidedAt = null;
  }

  /** Counts a report of a source. */
  public void seen(byte source, LocalDateTime now) {
    sources |= source;
    occurrences++;
    lastSeen = now;
  }

  @Override
  public Integer getId() {
    return idSecurityActionHint;
  }

  public Integer getIdSecurityActionHint() {
    return idSecurityActionHint;
  }

  public Integer getIdSecuritycurrency() {
    return idSecuritycurrency;
  }

  public String getIsinOld() {
    return isinOld;
  }

  public String getIsinTarget() {
    return isinTarget;
  }

  public void setIsinTarget(String isinTarget) {
    this.isinTarget = isinTarget;
  }

  public byte getSources() {
    return sources;
  }

  /** Whether nothing but a recorded reverse split speaks for this case. */
  public boolean isOnlyReverseSplit() {
    return sources == SOURCE_REVERSE_SPLIT;
  }

  public LocalDateTime getFirstSeen() {
    return firstSeen;
  }

  public LocalDateTime getLastSeen() {
    return lastSeen;
  }

  public LocalDateTime getRequestStartedAt() {
    return requestStartedAt;
  }

  public void setRequestStartedAt(LocalDateTime requestStartedAt) {
    this.requestStartedAt = requestStartedAt;
  }

  public int getOccurrences() {
    return occurrences;
  }

  public SecurityActionHintState getState() {
    return SecurityActionHintState.getByValue(state);
  }

  public void setState(SecurityActionHintState state) {
    this.state = state.getValue();
  }

  public int getRevision() {
    return revision;
  }

  public void raiseRevision() {
    revision++;
  }

  public String getResultJson() {
    return resultJson;
  }

  public void setResultJson(String resultJson) {
    this.resultJson = resultJson;
  }

  public SecurityActionHintReason getReason() {
    return reasonCode == null ? null : SecurityActionHintReason.getByValue(reasonCode);
  }

  public LocalDateTime getDecidedAt() {
    return decidedAt;
  }

  /** Stores the decision of an administrator, null for both to withdraw it. */
  public void setDecision(SecurityActionHintReason reason, LocalDateTime decidedAt) {
    this.reasonCode = reason == null ? null : reason.getValue();
    this.decidedAt = decidedAt;
  }
}
