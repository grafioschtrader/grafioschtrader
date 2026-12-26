package grafioschtrader.entities;

import java.io.Serializable;
import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * The connectors the latest search found for a security with a defective price connector, at most one row per security.
 * ISIN and exchange are those the search was made for; a row of another ISIN or exchange is ignored.
 *
 * <p>
 * Only the background search writes the rows, so the entity has no REST write path and needs no limit key. It names no
 * user and can be obtained again, which is why it is not part of the personal data export.
 * </p>
 */
@Entity
@Table(name = SecuritycurrencyConnectorProposal.TABNAME)
public class SecuritycurrencyConnectorProposal implements Serializable {

  private static final long serialVersionUID = 1L;

  public static final String TABNAME = "securitycurrency_connector_proposal";

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "id_connector_proposal")
  private Integer idConnectorProposal;

  @Column(name = "id_securitycurrency", nullable = false)
  private Integer idSecuritycurrency;

  @Column(name = "isin", columnDefinition = "CHAR(12)", nullable = false)
  private String isin;

  @Column(name = "id_stockexchange", nullable = false)
  private Integer idStockexchange;

  /** When the search ended, UTC. */
  @Column(name = "checked_at", nullable = false)
  private LocalDateTime checkedAt;

  /** The connectors as JSON. */
  @Column(name = "result_json", columnDefinition = "MEDIUMTEXT", nullable = false)
  private String resultJson;

  public SecuritycurrencyConnectorProposal() {
  }

  public SecuritycurrencyConnectorProposal(Integer idSecuritycurrency) {
    this.idSecuritycurrency = idSecuritycurrency;
  }

  /** Stores what a search found for the present ISIN and exchange of the security. */
  public void setResult(Security security, LocalDateTime checkedAt, String resultJson) {
    this.isin = security.getIsin();
    this.idStockexchange = security.getStockexchange().getIdStockexchange();
    this.checkedAt = checkedAt;
    this.resultJson = resultJson;
  }

  public Integer getIdConnectorProposal() {
    return idConnectorProposal;
  }

  public Integer getIdSecuritycurrency() {
    return idSecuritycurrency;
  }

  public String getIsin() {
    return isin;
  }

  public Integer getIdStockexchange() {
    return idStockexchange;
  }

  public LocalDateTime getCheckedAt() {
    return checkedAt;
  }

  public String getResultJson() {
    return resultJson;
  }
}
