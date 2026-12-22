package grafioschtrader.entities;

import java.time.LocalDate;
import java.time.LocalDateTime;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.types.CompanyKeyOrigin;
import grafioschtrader.types.CountryKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.SectorCheck;
import grafioschtrader.types.SectorSource;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Shared identity and canonical sector of an equity, independent of a tradable security. An ISIN or an unblocked
 * listing identifies the issue. A private fund's file contributes neither a name nor a sector to the shared issue.
 */
@Entity
@Table(name = EquityIssue.TABNAME)
@Schema(description = "Shared identity and canonical sector of an equity, independent of a tradable security")
public class EquityIssue {
  public static final String TABNAME = "equity_issue";
  public static final int NAME_LENGTH = 120;

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "id_equity_issue")
  private Integer idEquityIssue;

  @Column(name = "isin", columnDefinition = "CHAR(12)")
  private String isin;

  @Schema(description = "Public name of the issue, null until supplied by a public source or an administrator")
  @Column(name = "name", length = NAME_LENGTH)
  private String name;

  @Schema(description = "Source that supplied the name, null for a name recorded before the source was kept")
  @Column(name = "name_source")
  private Byte nameSource;

  @Schema(description = "Common identifier of share classes grouped into one company")
  @Column(name = "company_key", length = 20)
  private String companyKey;

  @Column(name = "company_key_origin")
  private Byte companyKeyOrigin;

  @Column(name = "country_code", columnDefinition = "CHAR(2)")
  private String countryCode;

  @Column(name = "country_source")
  private Byte countrySource;

  @Schema(description = "Whether the country is the issuer's country or only a fund's location of risk")
  @Column(name = "country_kind")
  private Byte countryKind;

  @Schema(description = "Optional link to one global security with the same ISIN")
  @Column(name = "id_securitycurrency")
  private Integer idSecuritycurrency;

  @Column(name = "sector")
  private Byte sector;

  @Column(name = "sector_source")
  private Byte sectorSource;

  @Column(name = "sector_check", nullable = false)
  private byte sectorCheck;

  @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)
  @Column(name = "sector_as_of")
  private LocalDate sectorAsOf;

  @Schema(description = "Next date for a classification request, null when none is needed")
  @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)
  @Column(name = "classify_due")
  private LocalDate classifyDue;

  @Column(name = "manual_reason", length = 255)
  private String manualReason;

  @Column(name = "manual_id_user")
  private Integer manualIdUser;

  @Schema(description = "Two issues carry conflicting manual decisions and require administrator review")
  @Column(name = "merge_blocked", nullable = false)
  private boolean mergeBlocked;

  @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND)
  @Column(name = "updated_time", nullable = false)
  private LocalDateTime updatedTime;

  public Integer getIdEquityIssue() {
    return idEquityIssue;
  }

  public void setIdEquityIssue(Integer idEquityIssue) {
    this.idEquityIssue = idEquityIssue;
  }

  public String getIsin() {
    return isin;
  }

  public void setIsin(String isin) {
    this.isin = isin;
  }

  public String getName() {
    return name;
  }

  /** Sets the name together with its source, because a name may only be passed on to a peer by its source. */
  public void setName(String name, SectorSource nameSource) {
    this.name = name;
    this.nameSource = nameSource == null ? null : nameSource.getValue();
  }

  public SectorSource getNameSource() {
    return nameSource == null ? null : SectorSource.getByValue(nameSource);
  }

  public String getCompanyKey() {
    return companyKey;
  }

  public void setCompanyKey(String companyKey) {
    this.companyKey = companyKey;
  }

  public CompanyKeyOrigin getCompanyKeyOrigin() {
    return companyKeyOrigin == null ? null : CompanyKeyOrigin.getByValue(companyKeyOrigin);
  }

  public void setCompanyKeyOrigin(CompanyKeyOrigin companyKeyOrigin) {
    this.companyKeyOrigin = companyKeyOrigin == null ? null : companyKeyOrigin.getValue();
  }

  public String getCountryCode() {
    return countryCode;
  }

  public void setCountryCode(String countryCode) {
    this.countryCode = countryCode;
  }

  public SectorSource getCountrySource() {
    return countrySource == null ? null : SectorSource.getByValue(countrySource);
  }

  public void setCountrySource(SectorSource countrySource) {
    this.countrySource = countrySource == null ? null : countrySource.getValue();
  }

  public CountryKind getCountryKind() {
    return countryKind == null ? null : CountryKind.getByValue(countryKind);
  }

  public void setCountryKind(CountryKind countryKind) {
    this.countryKind = countryKind == null ? null : countryKind.getValue();
  }

  public Integer getIdSecuritycurrency() {
    return idSecuritycurrency;
  }

  public void setIdSecuritycurrency(Integer idSecuritycurrency) {
    this.idSecuritycurrency = idSecuritycurrency;
  }

  public EconomicSector getSector() {
    return sector == null ? null : EconomicSector.getByValue(sector);
  }

  public void setSector(EconomicSector sector) {
    this.sector = sector == null ? null : sector.getValue();
  }

  public SectorSource getSectorSource() {
    return sectorSource == null ? null : SectorSource.getByValue(sectorSource);
  }

  public void setSectorSource(SectorSource sectorSource) {
    this.sectorSource = sectorSource == null ? null : sectorSource.getValue();
  }

  public SectorCheck getSectorCheck() {
    return SectorCheck.getByValue(sectorCheck);
  }

  public void setSectorCheck(SectorCheck sectorCheck) {
    this.sectorCheck = sectorCheck.getValue();
  }

  public LocalDate getSectorAsOf() {
    return sectorAsOf;
  }

  public void setSectorAsOf(LocalDate sectorAsOf) {
    this.sectorAsOf = sectorAsOf;
  }

  public LocalDate getClassifyDue() {
    return classifyDue;
  }

  public void setClassifyDue(LocalDate classifyDue) {
    this.classifyDue = classifyDue;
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

  public boolean isMergeBlocked() {
    return mergeBlocked;
  }

  public void setMergeBlocked(boolean mergeBlocked) {
    this.mergeBlocked = mergeBlocked;
  }

  public LocalDateTime getUpdatedTime() {
    return updatedTime;
  }

  public void setUpdatedTime(LocalDateTime updatedTime) {
    this.updatedTime = updatedTime;
  }
}
