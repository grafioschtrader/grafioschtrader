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
 * A stored defect of an instrument: a field whose repair needs a user, recorded by a migration or a job because it
 * cannot be computed from the instrument afterwards. A migration that removes a connector records the old connector id
 * here before it clears the field, and job 43 records a dividend paying security without a dividend connector.
 *
 * <p>
 * The table holds at most one row per instrument and field. The cause of a defect is never stored; it follows from
 * {@code field} and {@code oldValue}. Rows are written only by native statements of the repository and deleted when a
 * save of the instrument resolves them, so the entity has no REST write path and needs no limit key.
 * </p>
 */
@Entity
@Table(name = SecuritycurrencyDefect.TABNAME)
public class SecuritycurrencyDefect implements Serializable {

  private static final long serialVersionUID = 1L;

  public static final String TABNAME = "securitycurrency_defect";

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "id_securitycurrency_defect")
  private Integer idSecuritycurrencyDefect;

  @Column(name = "id_securitycurrency")
  private Integer idSecuritycurrency;

  /** Column name of the defective field, for example {@code id_connector_history} or {@code product_link}. */
  @Column(name = "field")
  private String field;

  /** Value of the field before the defect: the removed connector id or the broken product link; may be null. */
  @Column(name = "old_value")
  private String oldValue;

  /** URL extension of a removed connector, otherwise null. */
  @Column(name = "old_url_extend")
  private String oldUrlExtend;

  /** Time of detection in UTC. */
  @Column(name = "detected_time")
  private LocalDateTime detectedTime;

  public Integer getIdSecuritycurrencyDefect() {
    return idSecuritycurrencyDefect;
  }

  public Integer getIdSecuritycurrency() {
    return idSecuritycurrency;
  }

  public String getField() {
    return field;
  }

  public String getOldValue() {
    return oldValue;
  }

  public String getOldUrlExtend() {
    return oldUrlExtend;
  }

  public LocalDateTime getDetectedTime() {
    return detectedTime;
  }

}
