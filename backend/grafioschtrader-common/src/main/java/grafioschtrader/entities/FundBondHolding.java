package grafioschtrader.entities;

import java.io.Serializable;

import grafioschtrader.types.SectorSleeve;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

/** Signed net fraction and sum of absolute source fractions for one issuer in one debt sleeve of a fund. */
@Entity
@Table(name = FundBondHolding.TABNAME)
@IdClass(FundBondHolding.Key.class)
public class FundBondHolding {
  public static final String TABNAME = "fund_bond_holding";

  public record Key(Integer idSecuritycurrency, Integer idBondIssuer, byte sleeve) implements Serializable {
  }

  @Id
  @Column(name = "id_securitycurrency")
  private Integer idSecuritycurrency;

  @Id
  @Column(name = "id_bond_issuer")
  private Integer idBondIssuer;

  @Id
  @Column(name = "sleeve")
  private byte sleeve;

  @Column(name = "weight", nullable = false)
  private double weight;

  @Column(name = "gross_weight", nullable = false)
  private double grossWeight;

  @Column(name = "local_weight")
  private Double localWeight;

  @Column(name = "known_weight")
  private Double knownWeight;

  protected FundBondHolding() {
  }

  public FundBondHolding(Key key) {
    idSecuritycurrency = key.idSecuritycurrency();
    idBondIssuer = key.idBondIssuer();
    sleeve = key.sleeve();
  }

  public Key key() {
    return new Key(idSecuritycurrency, idBondIssuer, sleeve);
  }

  public Integer getIdSecuritycurrency() {
    return idSecuritycurrency;
  }

  public Integer getIdBondIssuer() {
    return idBondIssuer;
  }

  public SectorSleeve getSleeve() {
    return SectorSleeve.getByValue(sleeve);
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

  public Double getLocalWeight() {
    return localWeight;
  }

  public void setLocalWeight(Double localWeight) {
    this.localWeight = localWeight;
  }

  public Double getKnownWeight() {
    return knownWeight;
  }

  public void setKnownWeight(Double knownWeight) {
    this.knownWeight = knownWeight;
  }
}
