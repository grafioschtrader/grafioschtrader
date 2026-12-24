package grafioschtrader.entities;

import java.io.Serializable;
import java.time.LocalDateTime;

import grafioschtrader.types.DefectResearchOutcome;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * The result of the researches into the cause of a security's defects, at most one row per security. ISIN and exchange
 * are those the research was made for; when a save of the security changes them, its history connector or ends it, the
 * row is deleted.
 *
 * <p>
 * Only an administrator starts a research, so the entity has no generic REST write path and needs no limit key. It
 * names no user and can be obtained again, which is why it is not part of the personal data export.
 * </p>
 */
@Entity
@Table(name = SecuritycurrencyDefectResearch.TABNAME)
public class SecuritycurrencyDefectResearch implements Serializable {

  private static final long serialVersionUID = 1L;

  public static final String TABNAME = "securitycurrency_defect_research";

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "id_defect_research")
  private Integer idDefectResearch;

  @Column(name = "id_securitycurrency", nullable = false)
  private Integer idSecuritycurrency;

  @Column(name = "isin", columnDefinition = "CHAR(12)", nullable = false)
  private String isin;

  @Column(name = "id_stockexchange", nullable = false)
  private Integer idStockexchange;

  /** Outcome of the research that counts, see {@link grafioschtrader.dto.DefectResearchResult#effective()}. */
  @Column(name = "outcome", nullable = false)
  private byte outcome;

  /** When that research ended, UTC. */
  @Column(name = "finished_at", nullable = false)
  private LocalDateTime finishedAt;

  /** The findings as JSON, see {@link grafioschtrader.dto.DefectResearchResult}. */
  @Column(name = "result_json", columnDefinition = "MEDIUMTEXT", nullable = false)
  private String resultJson;

  public SecuritycurrencyDefectResearch() {
  }

  public SecuritycurrencyDefectResearch(Integer idSecuritycurrency) {
    this.idSecuritycurrency = idSecuritycurrency;
  }

  /** Stores a result for the present ISIN and exchange of the security. */
  public void setResult(Security security, DefectResearchOutcome outcome, LocalDateTime finishedAt, String resultJson) {
    this.isin = security.getIsin();
    this.idStockexchange = security.getStockexchange().getIdStockexchange();
    this.outcome = outcome.getValue();
    this.finishedAt = finishedAt;
    this.resultJson = resultJson;
  }

  public Integer getIdDefectResearch() {
    return idDefectResearch;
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

  public DefectResearchOutcome getOutcome() {
    return DefectResearchOutcome.getByValue(outcome);
  }

  public LocalDateTime getFinishedAt() {
    return finishedAt;
  }

  public String getResultJson() {
    return resultJson;
  }
}
