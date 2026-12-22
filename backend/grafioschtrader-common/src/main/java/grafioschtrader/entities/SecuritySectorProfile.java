package grafioschtrader.entities;

import java.time.LocalDate;
import java.time.LocalDateTime;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.SectorAssignment;
import grafioschtrader.types.SectorQuality;
import grafioschtrader.types.SectorSource;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Last published sector distribution of a security. The profile and its holdings and weights form one publication. An
 * unsuccessful fetch updates only the attempt for that dataset.
 */
@Entity
@Table(name = SecuritySectorProfile.TABNAME)
@Schema(description = "Last published sector distribution of a security")
public class SecuritySectorProfile {
  public static final String TABNAME = "security_sector_profile";

  @Id
  @Column(name = "id_securitycurrency")
  private Integer idSecuritycurrency;

  @Column(name = "source", nullable = false)
  private byte source;

  @Column(name = "composition_kind", nullable = false)
  private byte compositionKind;

  @Column(name = "sector_assignment", nullable = false)
  private byte sectorAssignment;

  @Schema(description = "Proxy target supplying the composition, null for the security's own composition")
  @Column(name = "id_composition_securitycurrency")
  private Integer idCompositionSecuritycurrency;

  @Schema(description = "Issue of a directly held public equity, null for a fund")
  @Column(name = "id_equity_issue")
  private Integer idEquityIssue;

  @Column(name = "quality", nullable = false)
  private byte quality;

  @Schema(description = "Effective date reported by the source, null if unavailable")
  @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)
  @Column(name = "as_of_date")
  private LocalDate asOfDate;

  @Schema(description = "Publication date reported by the source, when available")
  @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)
  @Column(name = "published_date")
  private LocalDate publishedDate;

  @Schema(description = "Time the source supplied the composition")
  @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND)
  @Column(name = "fetched_time", nullable = false)
  private LocalDateTime fetchedTime;

  @Schema(description = "Time the sector weights were last computed")
  @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND)
  @Column(name = "computed_time", nullable = false)
  private LocalDateTime computedTime;

  @Schema(description = "SHA-256 of the composition used to recognise unchanged content")
  @Column(name = "content_hash", columnDefinition = "CHAR(64)", nullable = false)
  private String contentHash;

  @Schema(description = "Sum of the original weights before scaling")
  @Column(name = "raw_weight_sum")
  private Double rawWeightSum;

  @Schema(description = "Sum of absolute weights before offsetting opposite positions")
  @Column(name = "gross_weight")
  private Double grossWeight;

  @Column(name = "equity_weight")
  private Double equityWeight;

  @Schema(description = "Equity weight attributed to identified issues")
  @Column(name = "identified_weight")
  private Double identifiedWeight;

  @Column(name = "non_equity_weight")
  private Double nonEquityWeight;

  @Schema(description = "Sum of absolute weights without a sector")
  @Column(name = "unresolved_gross_weight")
  private Double unresolvedGrossWeight;

  @Schema(description = "Absolute weight without an issue, unchanged when identified equities receive a sector")
  @Column(name = "unidentified_gross_weight")
  private Double unidentifiedGrossWeight;

  @Column(name = "source_version", length = 40)
  private String sourceVersion;

  @Column(name = "recompute_pending", nullable = false)
  private boolean recomputePending;

  @Column(name = "manual_reason", length = 255)
  private String manualReason;

  @Column(name = "manual_id_user")
  private Integer manualIdUser;

  @Schema(description = "Source of the composition at the GTNet peer, null for a local or an unknown one")
  @Column(name = "origin_source")
  private Byte originSource;

  @Schema(description = "GTNet peer that supplied or last confirmed the composition, null after its deletion")
  @Column(name = "id_g_net")
  private Integer idGNet;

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

  public CompositionKind getCompositionKind() {
    return CompositionKind.getByValue(compositionKind);
  }

  public void setCompositionKind(CompositionKind compositionKind) {
    this.compositionKind = compositionKind.getValue();
  }

  public SectorAssignment getSectorAssignment() {
    return SectorAssignment.getByValue(sectorAssignment);
  }

  public void setSectorAssignment(SectorAssignment sectorAssignment) {
    this.sectorAssignment = sectorAssignment.getValue();
  }

  public Integer getIdCompositionSecuritycurrency() {
    return idCompositionSecuritycurrency;
  }

  public void setIdCompositionSecuritycurrency(Integer idCompositionSecuritycurrency) {
    this.idCompositionSecuritycurrency = idCompositionSecuritycurrency;
  }

  public Integer getIdEquityIssue() {
    return idEquityIssue;
  }

  public void setIdEquityIssue(Integer idEquityIssue) {
    this.idEquityIssue = idEquityIssue;
  }

  public SectorQuality getQuality() {
    return SectorQuality.getByValue(quality);
  }

  public void setQuality(SectorQuality quality) {
    this.quality = quality.getValue();
  }

  public LocalDate getAsOfDate() {
    return asOfDate;
  }

  public void setAsOfDate(LocalDate asOfDate) {
    this.asOfDate = asOfDate;
  }

  public LocalDate getPublishedDate() {
    return publishedDate;
  }

  public void setPublishedDate(LocalDate publishedDate) {
    this.publishedDate = publishedDate;
  }

  public LocalDateTime getFetchedTime() {
    return fetchedTime;
  }

  public void setFetchedTime(LocalDateTime fetchedTime) {
    this.fetchedTime = fetchedTime;
  }

  public LocalDateTime getComputedTime() {
    return computedTime;
  }

  public void setComputedTime(LocalDateTime computedTime) {
    this.computedTime = computedTime;
  }

  public String getContentHash() {
    return contentHash;
  }

  public void setContentHash(String contentHash) {
    this.contentHash = contentHash;
  }

  public Double getRawWeightSum() {
    return rawWeightSum;
  }

  public void setRawWeightSum(Double rawWeightSum) {
    this.rawWeightSum = rawWeightSum;
  }

  public Double getGrossWeight() {
    return grossWeight;
  }

  public void setGrossWeight(Double grossWeight) {
    this.grossWeight = grossWeight;
  }

  public Double getEquityWeight() {
    return equityWeight;
  }

  public void setEquityWeight(Double equityWeight) {
    this.equityWeight = equityWeight;
  }

  public Double getIdentifiedWeight() {
    return identifiedWeight;
  }

  public void setIdentifiedWeight(Double identifiedWeight) {
    this.identifiedWeight = identifiedWeight;
  }

  public Double getNonEquityWeight() {
    return nonEquityWeight;
  }

  public void setNonEquityWeight(Double nonEquityWeight) {
    this.nonEquityWeight = nonEquityWeight;
  }

  public Double getUnresolvedGrossWeight() {
    return unresolvedGrossWeight;
  }

  public void setUnresolvedGrossWeight(Double unresolvedGrossWeight) {
    this.unresolvedGrossWeight = unresolvedGrossWeight;
  }

  public Double getUnidentifiedGrossWeight() {
    return unidentifiedGrossWeight;
  }

  public void setUnidentifiedGrossWeight(Double unidentifiedGrossWeight) {
    this.unidentifiedGrossWeight = unidentifiedGrossWeight;
  }

  public String getSourceVersion() {
    return sourceVersion;
  }

  public void setSourceVersion(String sourceVersion) {
    this.sourceVersion = sourceVersion;
  }

  public boolean isRecomputePending() {
    return recomputePending;
  }

  public void setRecomputePending(boolean recomputePending) {
    this.recomputePending = recomputePending;
  }

  public String getManualReason() {
    return manualReason;
  }

  public void setManualReason(String manualReason) {
    this.manualReason = manualReason;
  }

  public Integer getManualIdUser() {
    return manualIdUser;
  }

  public void setManualIdUser(Integer manualIdUser) {
    this.manualIdUser = manualIdUser;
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
}
