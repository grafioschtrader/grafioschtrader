package grafioschtrader.entities;

import java.io.Serializable;
import java.util.Objects;

import grafioschtrader.types.CommodityGroup;
import grafioschtrader.types.CommodityType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

/**
 * Fraction of a commodity security assigned to one commodity group and individual commodity or group remainder. The
 * published net weights of one commodity security sum to one. Short positions can contribute a negative weight;
 * offsetting rows may yield a zero net weight with a positive gross weight.
 */
@Entity
@Table(name = SecurityCommodityWeight.TABNAME)
@IdClass(SecurityCommodityWeight.SecurityCommodityWeightKey.class)
@Schema(description = "Fraction of a commodity security assigned to one commodity group and commodity type")
public class SecurityCommodityWeight {
  public static final String TABNAME = "security_commodity_weight";

  @Id
  @Column(name = "id_securitycurrency")
  private Integer idSecuritycurrency;

  @Id
  @Column(name = "commodity_group")
  private byte commodityGroup;

  @Id
  @Column(name = "commodity_type")
  private byte commodityType;

  @Column(name = "weight", nullable = false)
  private double weight;

  @Schema(description = "Sum of absolute source weights before netting")
  @Column(name = "gross_weight", nullable = false)
  private double grossWeight;

  public Integer getIdSecuritycurrency() {
    return idSecuritycurrency;
  }

  public void setIdSecuritycurrency(Integer idSecuritycurrency) {
    this.idSecuritycurrency = idSecuritycurrency;
  }

  public CommodityGroup getCommodityGroup() {
    return CommodityGroup.getByValue(commodityGroup);
  }

  public void setCommodityGroup(CommodityGroup commodityGroup) {
    this.commodityGroup = commodityGroup.getValue();
  }

  public CommodityType getCommodityType() {
    return CommodityType.getByValue(commodityType);
  }

  public void setCommodityType(CommodityType commodityType) {
    this.commodityType = commodityType.getValue();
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

  /** Composite primary key of {@link SecurityCommodityWeight}. */
  public static class SecurityCommodityWeightKey implements Serializable {
    private static final long serialVersionUID = 1L;

    private Integer idSecuritycurrency;
    private byte commodityGroup;
    private byte commodityType;

    public SecurityCommodityWeightKey() {
    }

    public SecurityCommodityWeightKey(Integer idSecuritycurrency, byte commodityGroup, byte commodityType) {
      this.idSecuritycurrency = idSecuritycurrency;
      this.commodityGroup = commodityGroup;
      this.commodityType = commodityType;
    }

    @Override
    public boolean equals(Object o) {
      return o instanceof SecurityCommodityWeightKey k && Objects.equals(idSecuritycurrency, k.idSecuritycurrency)
          && commodityGroup == k.commodityGroup && commodityType == k.commodityType;
    }

    @Override
    public int hashCode() {
      return Objects.hash(idSecuritycurrency, commodityGroup, commodityType);
    }
  }
}
