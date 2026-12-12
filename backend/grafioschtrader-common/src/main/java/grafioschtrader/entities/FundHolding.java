package grafioschtrader.entities;

import java.io.Serializable;
import java.util.Objects;

import grafioschtrader.types.EconomicSector;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

/**
 * Net and gross weights of one identified equity issue in a fund. Several source rows can offset each other. The gross
 * weight preserves their combined size when measuring coverage. Private file details remain with this fund.
 */
@Entity
@Table(name = FundHolding.TABNAME)
@IdClass(FundHolding.FundHoldingKey.class)
@Schema(description = "Net and gross weights of one identified equity issue in a fund")
public class FundHolding {
  public static final String TABNAME = "fund_holding";

  @Id
  @Column(name = "id_securitycurrency")
  private Integer idSecuritycurrency;

  @Id
  @Column(name = "id_equity_issue")
  private Integer idEquityIssue;

  @Schema(description = "Net fraction of the whole fund, negative for a short position")
  @Column(name = "weight", nullable = false)
  private double weight;

  @Schema(description = "Sum of absolute weights before offsetting opposite positions")
  @Column(name = "gross_weight", nullable = false)
  private double grossWeight;

  @Schema(description = "Constituent name from a private holdings file, visible only with this fund")
  @Column(name = "file_name", length = 120)
  private String fileName;

  @Schema(description = "Sector from a private holdings file, used only for this fund")
  @Column(name = "file_sector")
  private Byte fileSector;

  public Integer getIdSecuritycurrency() {
    return idSecuritycurrency;
  }

  public void setIdSecuritycurrency(Integer idSecuritycurrency) {
    this.idSecuritycurrency = idSecuritycurrency;
  }

  public Integer getIdEquityIssue() {
    return idEquityIssue;
  }

  public void setIdEquityIssue(Integer idEquityIssue) {
    this.idEquityIssue = idEquityIssue;
  }

  public double getWeight() {
    return weight;
  }

  public void setWeight(double weight) {
    this.weight = weight;
  }

  public double getGrossWeight() {
    return grossWeight;
  }

  public void setGrossWeight(double grossWeight) {
    this.grossWeight = grossWeight;
  }

  public String getFileName() {
    return fileName;
  }

  public void setFileName(String fileName) {
    this.fileName = fileName;
  }

  public EconomicSector getFileSector() {
    return fileSector == null ? null : EconomicSector.getByValue(fileSector);
  }

  public void setFileSector(EconomicSector fileSector) {
    this.fileSector = fileSector == null ? null : fileSector.getValue();
  }

  /** Composite primary key of {@link FundHolding}. */
  public static class FundHoldingKey implements Serializable {
    private static final long serialVersionUID = 1L;

    private Integer idSecuritycurrency;
    private Integer idEquityIssue;

    public FundHoldingKey() {
    }

    public FundHoldingKey(Integer idSecuritycurrency, Integer idEquityIssue) {
      this.idSecuritycurrency = idSecuritycurrency;
      this.idEquityIssue = idEquityIssue;
    }

    @Override
    public boolean equals(Object o) {
      return o instanceof FundHoldingKey k && Objects.equals(idSecuritycurrency, k.idSecuritycurrency)
          && Objects.equals(idEquityIssue, k.idEquityIssue);
    }

    @Override
    public int hashCode() {
      return Objects.hash(idSecuritycurrency, idEquityIssue);
    }
  }
}
