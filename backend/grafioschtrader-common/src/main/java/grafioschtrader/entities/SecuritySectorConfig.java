package grafioschtrader.entities;

import java.time.LocalDateTime;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.types.DecisionOrigin;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorSource;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Replication, proxy and issuer decisions for a security. The row also keeps pending refresh requests. A decision can
 * exist before any source delivers a composition.
 */
@Entity
@Table(name = SecuritySectorConfig.TABNAME)
@Schema(description = "Replication, proxy and issuer decisions for a security")
public class SecuritySectorConfig {
  public static final String TABNAME = "security_sector_config";

  @Id
  @Column(name = "id_securitycurrency")
  private Integer idSecuritycurrency;

  @Column(name = "replication", nullable = false)
  private byte replication;

  @Column(name = "replication_origin", nullable = false)
  private byte replicationOrigin;

  @Schema(description = "Provider whose aggregate an administrator confirmed as the economic exposure of a swap fund")
  @Column(name = "aggregate_source")
  private Byte aggregateSource;

  @Column(name = "id_proxy_securitycurrency")
  private Integer idProxySecuritycurrency;

  @Column(name = "proxy_origin")
  private Byte proxyOrigin;

  @Column(name = "issuer_source")
  private Byte issuerSource;

  @Schema(description = "Identifier used by the issuer connector to build the request URL")
  @Column(name = "issuer_ref", length = 80)
  private String issuerRef;

  @Column(name = "id_bond_issuer")
  private Integer idBondIssuer;

  @Schema(description = "Free-text issuer of a private direct bond, visible only to its tenant")
  @Column(name = "private_bond_issuer_name", length = 100)
  private String privateBondIssuerName;

  @Schema(description = "Hash of the identifying security fields at the time of the request")
  @Column(name = "identity_stamp", columnDefinition = "CHAR(64)", nullable = false)
  private String identityStamp;

  @Column(name = "needs_confirmation", nullable = false)
  private boolean needsConfirmation;

  @Schema(description = "Pending request, cleared only when processing reaches a final outcome")
  @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND)
  @Column(name = "refresh_requested_time")
  private LocalDateTime refreshRequestedTime;

  @Column(name = "id_user")
  private Integer idUser;

  @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND)
  @Column(name = "updated_time", nullable = false)
  private LocalDateTime updatedTime;

  public Integer getIdSecuritycurrency() {
    return idSecuritycurrency;
  }

  public void setIdSecuritycurrency(Integer idSecuritycurrency) {
    this.idSecuritycurrency = idSecuritycurrency;
  }

  public Replication getReplication() {
    return Replication.getByValue(replication);
  }

  public void setReplication(Replication replication) {
    this.replication = replication.getValue();
  }

  public DecisionOrigin getReplicationOrigin() {
    return DecisionOrigin.getByValue(replicationOrigin);
  }

  public void setReplicationOrigin(DecisionOrigin replicationOrigin) {
    this.replicationOrigin = replicationOrigin.getValue();
  }

  public SectorSource getAggregateSource() {
    return aggregateSource == null ? null : SectorSource.getByValue(aggregateSource);
  }

  public void setAggregateSource(SectorSource aggregateSource) {
    this.aggregateSource = aggregateSource == null ? null : aggregateSource.getValue();
  }

  public Integer getIdProxySecuritycurrency() {
    return idProxySecuritycurrency;
  }

  public void setIdProxySecuritycurrency(Integer idProxySecuritycurrency) {
    this.idProxySecuritycurrency = idProxySecuritycurrency;
  }

  public DecisionOrigin getProxyOrigin() {
    return proxyOrigin == null ? null : DecisionOrigin.getByValue(proxyOrigin);
  }

  public void setProxyOrigin(DecisionOrigin proxyOrigin) {
    this.proxyOrigin = proxyOrigin == null ? null : proxyOrigin.getValue();
  }

  public SectorSource getIssuerSource() {
    return issuerSource == null ? null : SectorSource.getByValue(issuerSource);
  }

  public void setIssuerSource(SectorSource issuerSource) {
    this.issuerSource = issuerSource == null ? null : issuerSource.getValue();
  }

  public String getIssuerRef() {
    return issuerRef;
  }

  public void setIssuerRef(String issuerRef) {
    this.issuerRef = issuerRef;
  }

  public Integer getIdBondIssuer() {
    return idBondIssuer;
  }

  public void setIdBondIssuer(Integer idBondIssuer) {
    this.idBondIssuer = idBondIssuer;
  }

  public String getPrivateBondIssuerName() {
    return privateBondIssuerName;
  }

  public void setPrivateBondIssuerName(String privateBondIssuerName) {
    this.privateBondIssuerName = privateBondIssuerName;
  }

  public String getIdentityStamp() {
    return identityStamp;
  }

  public void setIdentityStamp(String identityStamp) {
    this.identityStamp = identityStamp;
  }

  public boolean isNeedsConfirmation() {
    return needsConfirmation;
  }

  public void setNeedsConfirmation(boolean needsConfirmation) {
    this.needsConfirmation = needsConfirmation;
  }

  public LocalDateTime getRefreshRequestedTime() {
    return refreshRequestedTime;
  }

  public void setRefreshRequestedTime(LocalDateTime refreshRequestedTime) {
    this.refreshRequestedTime = refreshRequestedTime;
  }

  public Integer getIdUser() {
    return idUser;
  }

  public void setIdUser(Integer idUser) {
    this.idUser = idUser;
  }

  public LocalDateTime getUpdatedTime() {
    return updatedTime;
  }

  public void setUpdatedTime(LocalDateTime updatedTime) {
    this.updatedTime = updatedTime;
  }
}
