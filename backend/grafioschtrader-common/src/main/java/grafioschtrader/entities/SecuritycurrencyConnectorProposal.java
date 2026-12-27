package grafioschtrader.entities;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * The connectors the latest search found for a security or currency pair with a defective connector, at most one row
 * per instrument. ISIN and exchange are those the search was made for; a row of another ISIN or exchange is ignored. A
 * currency pair has neither.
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

  @Column(name = "isin", columnDefinition = "CHAR(12)")
  private String isin;

  @Column(name = "id_stockexchange")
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

  /** Stores what a search found for the present ISIN and exchange of the instrument. */
  public void setResult(Securitycurrency<?> instrument, LocalDateTime checkedAt, String resultJson) {
    this.isin = isinOf(instrument);
    this.idStockexchange = idStockexchangeOf(instrument);
    this.checkedAt = checkedAt;
    this.resultJson = resultJson;
  }

  /** Whether the instrument still has the ISIN and the exchange the search was made for. */
  public boolean isOfPresentListing(Securitycurrency<?> instrument) {
    return Objects.equals(isin, isinOf(instrument)) && Objects.equals(idStockexchange, idStockexchangeOf(instrument));
  }

  private static String isinOf(Securitycurrency<?> instrument) {
    return instrument instanceof Security security ? security.getIsin() : null;
  }

  private static Integer idStockexchangeOf(Securitycurrency<?> instrument) {
    return instrument instanceof Security security ? security.getStockexchange().getIdStockexchange() : null;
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
