package grafioschtrader.entities;

import java.io.Serializable;
import java.util.Objects;

import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.SectorAssignment;
import grafioschtrader.types.SectorSleeve;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

/**
 * Fraction of a security assigned to one sleeve and sector, including the residual categories. The published net
 * weights of one security across all sleeves sum to one. Short positions can contribute a negative weight; offsetting
 * rows may yield a zero net weight with a positive gross weight.
 */
@Entity
@Table(name = SecuritySectorWeight.TABNAME)
@IdClass(SecuritySectorWeight.SecuritySectorWeightKey.class)
@Schema(description = "Fraction of a security assigned to one sleeve and sector, including the residual categories")
public class SecuritySectorWeight {
  public static final String TABNAME = "security_sector_weight";

  @Id
  @Column(name = "id_securitycurrency")
  private Integer idSecuritycurrency;

  @Id
  @Column(name = "sleeve")
  private byte sleeve;

  @Id
  @Column(name = "sector")
  private byte sector;

  @Column(name = "weight", nullable = false)
  private double weight;

  @Schema(description = "Sum of absolute source weights before netting")
  @Column(name = "gross_weight", nullable = false)
  private double grossWeight;

  @Schema(description = "Origin of the sector classification for this sleeve entry")
  @Column(name = "sector_assignment", nullable = false)
  private byte sectorAssignment;

  public Integer getIdSecuritycurrency() {
    return idSecuritycurrency;
  }

  public void setIdSecuritycurrency(Integer idSecuritycurrency) {
    this.idSecuritycurrency = idSecuritycurrency;
  }

  public SectorSleeve getSleeve() {
    return SectorSleeve.getByValue(sleeve);
  }

  public void setSleeve(SectorSleeve sleeve) {
    this.sleeve = sleeve.getValue();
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

  public double getGrossWeight() {
    return grossWeight;
  }

  public void setGrossWeight(double grossWeight) {
    this.grossWeight = grossWeight;
  }

  public SectorAssignment getSectorAssignment() {
    return SectorAssignment.getByValue(sectorAssignment);
  }

  public void setSectorAssignment(SectorAssignment sectorAssignment) {
    this.sectorAssignment = sectorAssignment.getValue();
  }

  /** Composite primary key of {@link SecuritySectorWeight}. */
  public static class SecuritySectorWeightKey implements Serializable {
    private static final long serialVersionUID = 1L;

    private Integer idSecuritycurrency;
    private byte sleeve;
    private byte sector;

    public SecuritySectorWeightKey() {
    }

    public SecuritySectorWeightKey(Integer idSecuritycurrency, byte sleeve, byte sector) {
      this.idSecuritycurrency = idSecuritycurrency;
      this.sleeve = sleeve;
      this.sector = sector;
    }

    @Override
    public boolean equals(Object o) {
      return o instanceof SecuritySectorWeightKey k && Objects.equals(idSecuritycurrency, k.idSecuritycurrency)
          && sleeve == k.sleeve && sector == k.sector;
    }

    @Override
    public int hashCode() {
      return Objects.hash(idSecuritycurrency, sleeve, sector);
    }
  }
}
