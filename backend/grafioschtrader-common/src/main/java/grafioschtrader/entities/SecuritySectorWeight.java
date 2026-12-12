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
 * Fraction of a security assigned to one sector, including the residual categories. The published weights of one
 * security sum to one. Short positions can contribute a negative weight.
 */
@Entity
@Table(name = SecuritySectorWeight.TABNAME)
@IdClass(SecuritySectorWeight.SecuritySectorWeightKey.class)
@Schema(description = "Fraction of a security assigned to one sector, including the residual categories")
public class SecuritySectorWeight {
  public static final String TABNAME = "security_sector_weight";

  @Id
  @Column(name = "id_securitycurrency")
  private Integer idSecuritycurrency;

  @Id
  @Column(name = "sector")
  private byte sector;

  @Column(name = "weight", nullable = false)
  private double weight;

  public Integer getIdSecuritycurrency() {
    return idSecuritycurrency;
  }

  public void setIdSecuritycurrency(Integer idSecuritycurrency) {
    this.idSecuritycurrency = idSecuritycurrency;
  }

  public EconomicSector getSector() {
    return EconomicSector.getByValue(sector);
  }

  public void setSector(EconomicSector sector) {
    this.sector = sector.getValue();
  }

  public double getWeight() {
    return weight;
  }

  public void setWeight(double weight) {
    this.weight = weight;
  }

  /** Composite primary key of {@link SecuritySectorWeight}. */
  public static class SecuritySectorWeightKey implements Serializable {
    private static final long serialVersionUID = 1L;

    private Integer idSecuritycurrency;
    private byte sector;

    public SecuritySectorWeightKey() {
    }

    public SecuritySectorWeightKey(Integer idSecuritycurrency, byte sector) {
      this.idSecuritycurrency = idSecuritycurrency;
      this.sector = sector;
    }

    @Override
    public boolean equals(Object o) {
      return o instanceof SecuritySectorWeightKey k && Objects.equals(idSecuritycurrency, k.idSecuritycurrency)
          && sector == k.sector;
    }

    @Override
    public int hashCode() {
      return Objects.hash(idSecuritycurrency, sector);
    }
  }
}
