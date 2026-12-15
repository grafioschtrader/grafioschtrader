package grafioschtrader.entities;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

/**
 * Last attempt to obtain a composition for a security from one dataset. Independent datasets of the same source have
 * separate outcomes and retry dates. An attempt does not replace the last successful profile.
 */
@Entity
@Table(name = SecuritySectorAttempt.TABNAME)
@IdClass(SecuritySectorAttempt.SecuritySectorAttemptKey.class)
@Schema(description = "Last attempt to obtain a composition for a security from one dataset")
public class SecuritySectorAttempt {
  public static final String TABNAME = "security_sector_attempt";

  @Id
  @Column(name = "id_securitycurrency")
  private Integer idSecuritycurrency;

  @Id
  @Column(name = "source")
  private byte source;

  @Schema(description = "Dataset within the source, for example holdings or sectors")
  @Id
  @Column(name = "dataset", length = 30)
  private String dataset;

  @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND)
  @Column(name = "attempt_time", nullable = false)
  private LocalDateTime attemptTime;

  @Schema(description = "Hash of the identifying security fields at the time of the request")
  @Column(name = "identity_stamp", columnDefinition = "CHAR(64)", nullable = false)
  private String identityStamp;

  @Column(name = "outcome", nullable = false)
  private byte outcome;

  @Column(name = "http_status")
  private Short httpStatus;

  @Column(name = "reason", length = 255)
  private String reason;

  @Schema(description = "Effective date reported by the source, null if unavailable")
  @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)
  @Column(name = "as_of_date")
  private LocalDate asOfDate;

  @Schema(description = "Unmapped keys with their dataset and weight")
  @Column(name = "unmapped", columnDefinition = "JSON")
  private String unmapped;

  @Schema(description = "Exchange, ticker and weight of each unidentified position")
  @Column(name = "unresolved", columnDefinition = "JSON")
  private String unresolved;

  @Schema(description = "Original weights from an aggregated answer, null for holdings")
  @Column(name = "raw_weights", columnDefinition = "JSON")
  private String rawWeights;

  @Column(name = "retry_count", nullable = false)
  private byte retryCount;

  @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)
  @Column(name = "next_due")
  private LocalDate nextDue;

  @Schema(description = """
      Identity stamp of the security when its creator was last told that the issuer no longer knows the product of its
      product link; null after a usable answer""")
  @Column(name = "link_notice_stamp", columnDefinition = "CHAR(64)")
  private String linkNoticeStamp;

  public Integer getIdSecuritycurrency() {
    return idSecuritycurrency;
  }

  public void setIdSecuritycurrency(Integer idSecuritycurrency) {
    this.idSecuritycurrency = idSecuritycurrency;
  }

  public SectorSource getSource() {
    return SectorSource.getByValue(source);
  }

  public void setSource(SectorSource source) {
    this.source = source.getValue();
  }

  public String getDataset() {
    return dataset;
  }

  public void setDataset(String dataset) {
    this.dataset = dataset;
  }

  public LocalDateTime getAttemptTime() {
    return attemptTime;
  }

  public void setAttemptTime(LocalDateTime attemptTime) {
    this.attemptTime = attemptTime;
  }

  public String getIdentityStamp() {
    return identityStamp;
  }

  public void setIdentityStamp(String identityStamp) {
    this.identityStamp = identityStamp;
  }

  public SectorOutcome getOutcome() {
    return SectorOutcome.getByValue(outcome);
  }

  public void setOutcome(SectorOutcome outcome) {
    this.outcome = outcome.getValue();
  }

  public Short getHttpStatus() {
    return httpStatus;
  }

  public void setHttpStatus(Short httpStatus) {
    this.httpStatus = httpStatus;
  }

  public String getReason() {
    return reason;
  }

  public void setReason(String reason) {
    this.reason = reason;
  }

  public LocalDate getAsOfDate() {
    return asOfDate;
  }

  public void setAsOfDate(LocalDate asOfDate) {
    this.asOfDate = asOfDate;
  }

  public String getUnmapped() {
    return unmapped;
  }

  public void setUnmapped(String unmapped) {
    this.unmapped = unmapped;
  }

  public String getUnresolved() {
    return unresolved;
  }

  public void setUnresolved(String unresolved) {
    this.unresolved = unresolved;
  }

  public String getRawWeights() {
    return rawWeights;
  }

  public void setRawWeights(String rawWeights) {
    this.rawWeights = rawWeights;
  }

  public byte getRetryCount() {
    return retryCount;
  }

  public void setRetryCount(byte retryCount) {
    this.retryCount = retryCount;
  }

  public LocalDate getNextDue() {
    return nextDue;
  }

  public void setNextDue(LocalDate nextDue) {
    this.nextDue = nextDue;
  }

  public String getLinkNoticeStamp() {
    return linkNoticeStamp;
  }

  public void setLinkNoticeStamp(String linkNoticeStamp) {
    this.linkNoticeStamp = linkNoticeStamp;
  }

  /** Composite primary key of {@link SecuritySectorAttempt}. */
  public static class SecuritySectorAttemptKey implements Serializable {
    private static final long serialVersionUID = 1L;

    private Integer idSecuritycurrency;
    private byte source;
    private String dataset;

    public SecuritySectorAttemptKey() {
    }

    public SecuritySectorAttemptKey(Integer idSecuritycurrency, byte source, String dataset) {
      this.idSecuritycurrency = idSecuritycurrency;
      this.source = source;
      this.dataset = dataset;
    }

    @Override
    public boolean equals(Object o) {
      return o instanceof SecuritySectorAttemptKey k && Objects.equals(idSecuritycurrency, k.idSecuritycurrency)
          && source == k.source && Objects.equals(dataset, k.dataset);
    }

    @Override
    public int hashCode() {
      return Objects.hash(idSecuritycurrency, source, dataset);
    }
  }
}
