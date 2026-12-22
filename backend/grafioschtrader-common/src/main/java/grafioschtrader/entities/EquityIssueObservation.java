package grafioschtrader.entities;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.types.CountryKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

/**
 * Last answer and last attempt of a source and dataset for an equity issue. Retaining the original sector key allows a
 * mapping correction to take effect without downloading the answer again. A failed attempt keeps the last answer.
 */
@Entity
@Table(name = EquityIssueObservation.TABNAME)
@IdClass(EquityIssueObservation.EquityIssueObservationKey.class)
@Schema(description = "Last classification attempt for an equity issue by source and dataset")
public class EquityIssueObservation {
  public static final String TABNAME = "equity_issue_observation";
  public static final int RAW_KEY_LENGTH = 80;

  @Id
  @Column(name = "id_equity_issue")
  private Integer idEquityIssue;

  @Id
  @Column(name = "source")
  private byte source;

  @Schema(description = "Dataset within the source, for example holdings or sectors")
  @Id
  @Column(name = "dataset", length = 30)
  private String dataset;

  @Schema(description = "Sector key as supplied by the source, before mapping")
  @Column(name = "raw_key", length = RAW_KEY_LENGTH)
  private String rawKey;

  @Schema(description = "Sector mapped when the answer arrived, null for an unmapped key")
  @Column(name = "sector")
  private Byte sector;

  @Column(name = "country_code", columnDefinition = "CHAR(2)")
  private String countryCode;

  @Schema(description = "Whether the source states the issuer's country or a fund's location of risk")
  @Column(name = "country_kind")
  private Byte countryKind;

  @Schema(description = "Country as the source spells it, kept so that a later mapping can resolve an unknown name")
  @Column(name = "country_key", length = 60)
  private String countryKey;

  @Schema(description = "Effective date reported by the source, null if unavailable")
  @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)
  @Column(name = "as_of_date")
  private LocalDate asOfDate;

  @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND)
  @Column(name = "attempt_time", nullable = false)
  private LocalDateTime attemptTime;

  @Schema(description = """
      Time of the last answer in substance, a classification or the statement that the source does not know the issue.
      A technical failure changes only the attempt; null while the source has never answered.""")
  @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND)
  @Column(name = "answer_time")
  private LocalDateTime answerTime;

  @Column(name = "outcome", nullable = false)
  private byte outcome;

  @Column(name = "http_status")
  private Short httpStatus;

  @Schema(description = "Source of the sector at the GTNet peer, null for a local source or an origin unknown here")
  @Column(name = "origin_source")
  private Byte originSource;

  @Schema(description = "GTNet peer that supplied the content, null for a local source or a deleted peer")
  @Column(name = "id_g_net")
  private Integer idGNet;

  public Integer getIdEquityIssue() {
    return idEquityIssue;
  }

  public void setIdEquityIssue(Integer idEquityIssue) {
    this.idEquityIssue = idEquityIssue;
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

  public String getRawKey() {
    return rawKey;
  }

  public void setRawKey(String rawKey) {
    this.rawKey = rawKey;
  }

  public EconomicSector getSector() {
    return sector == null ? null : EconomicSector.getByValue(sector);
  }

  public void setSector(EconomicSector sector) {
    this.sector = sector == null ? null : sector.getValue();
  }

  public String getCountryCode() {
    return countryCode;
  }

  public void setCountryCode(String countryCode) {
    this.countryCode = countryCode;
  }

  public CountryKind getCountryKind() {
    return countryKind == null ? null : CountryKind.getByValue(countryKind);
  }

  public void setCountryKind(CountryKind countryKind) {
    this.countryKind = countryKind == null ? null : countryKind.getValue();
  }

  public String getCountryKey() {
    return countryKey;
  }

  public void setCountryKey(String countryKey) {
    this.countryKey = countryKey;
  }

  public LocalDate getAsOfDate() {
    return asOfDate;
  }

  public void setAsOfDate(LocalDate asOfDate) {
    this.asOfDate = asOfDate;
  }

  public LocalDateTime getAttemptTime() {
    return attemptTime;
  }

  public void setAttemptTime(LocalDateTime attemptTime) {
    this.attemptTime = attemptTime;
  }

  public LocalDateTime getAnswerTime() {
    return answerTime;
  }

  public void setAnswerTime(LocalDateTime answerTime) {
    this.answerTime = answerTime;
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

  public SectorSource getOriginSource() {
    return originSource == null ? null : SectorSource.getByValue(originSource);
  }

  public void setOriginSource(SectorSource originSource) {
    this.originSource = originSource == null ? null : originSource.getValue();
  }

  public Integer getIdGNet() {
    return idGNet;
  }

  public void setIdGNet(Integer idGNet) {
    this.idGNet = idGNet;
  }

  /** Composite primary key of {@link EquityIssueObservation}. */
  public static class EquityIssueObservationKey implements Serializable {
    private static final long serialVersionUID = 1L;

    private Integer idEquityIssue;
    private byte source;
    private String dataset;

    public EquityIssueObservationKey() {
    }

    public EquityIssueObservationKey(Integer idEquityIssue, byte source, String dataset) {
      this.idEquityIssue = idEquityIssue;
      this.source = source;
      this.dataset = dataset;
    }

    @Override
    public boolean equals(Object o) {
      return o instanceof EquityIssueObservationKey k && Objects.equals(idEquityIssue, k.idEquityIssue)
          && source == k.source && Objects.equals(dataset, k.dataset);
    }

    @Override
    public int hashCode() {
      return Objects.hash(idEquityIssue, source, dataset);
    }
  }
}
