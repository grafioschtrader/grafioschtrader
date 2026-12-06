package grafioschtrader.entities;

import static jakarta.persistence.InheritanceType.JOINED;

import java.io.Serializable;
import java.util.List;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonProperty;

import grafiosch.entities.TenantBaseID;
import jakarta.persistence.Basic;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.DiscriminatorColumn;
import jakarta.persistence.DiscriminatorType;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Inheritance;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;

/**
 * Entity which is the base class for all levels assignment (tenant portfolio, asset class, security)
 *
 */
@Entity
@Table(name = AlgoTopAssetSecurity.TABNAME)
@Inheritance(strategy = JOINED)
@DiscriminatorColumn(name = "dtype", discriminatorType = DiscriminatorType.STRING)
public abstract class AlgoTopAssetSecurity extends TenantBaseID implements Serializable {

  public static final String TABNAME = "algo_top_asset_security";

  private static final long serialVersionUID = 1L;

  /** Auto-generated primary key shared by every node in the algo hierarchy. */
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Basic(optional = false)
  @Column(name = "id_algo_assetclass_security")
  protected Integer idAlgoAssetclassSecurity;

  /**
   * Rules and strategies assigned directly to this hierarchy node. The strategy owns this required reference, so
   * deletion cascades to the strategies without nulling their parent.
   */
  @JoinColumn(name = "id_algo_assetclass_security", nullable = false, insertable = false, updatable = false)
  @OneToMany(cascade = CascadeType.REMOVE, fetch = FetchType.EAGER)
  private List<AlgoRuleStrategy> algoRuleStrategyList;

  /** Tenant that owns this hierarchy node. */
  @Column(name = "id_tenant")
  protected Integer idTenant;

  /** Target allocation of this node within its parent, in percentage points. */
  @Column(name = "percentage")
  protected Float percentage;

  /**
   * Optional lower limit of the allocation range, parent-relative like {@link #percentage}. Null derives the limit from
   * the rebalancing configuration and the role of the node (AlgoAllocationRange).
   */
  @DecimalMin("0")
  @DecimalMax("100")
  @Column(name = "lower_percentage")
  protected Double lowerPercentage;

  /** Optional upper limit of the allocation range, parent-relative like {@link #percentage}; null derives it. */
  @DecimalMin("0")
  @DecimalMax("100")
  @Column(name = "upper_percentage")
  protected Double upperPercentage;

  /** Effective allocation range of this node as the server resolves it; filled by the hierarchy view only. */
  @Transient
  @JsonProperty(access = JsonProperty.Access.READ_ONLY)
  private ResolvedRange resolvedRange;

  /**
   * The allocation range a node actually works with, for display: both limits in parent-relative percent, which side
   * the user set explicitly, and the role that decided the derived side.
   *
   * @param lower         effective lower limit, null when the hierarchy has no rebalancing configuration to derive it
   *                      from; a derived class tolerance may lie below 0
   * @param upper         effective upper limit, null like lower; a derived tolerance may lie above 100
   * @param lowerExplicit the lower limit is stored on the node
   * @param upperExplicit the upper limit is stored on the node
   * @param role          STRATEGIC, OWNED or SIGNAL
   */
  public record ResolvedRange(Double lower, Double upper, boolean lowerExplicit, boolean upperExplicit, String role)
      implements Serializable {
  }

  public Integer getIdAlgoAssetclassSecurity() {
    return idAlgoAssetclassSecurity;
  }

  public void setIdAlgoAssetclassSecurity(Integer idAlgoAssetclassSecurity) {
    this.idAlgoAssetclassSecurity = idAlgoAssetclassSecurity;
  }

  @Override
  public Integer getIdTenant() {
    return idTenant;
  }

  @Override
  public void setIdTenant(Integer idTenant) {
    this.idTenant = idTenant;
  }

  @JsonProperty(access = JsonProperty.Access.READ_ONLY)
  public List<AlgoStrategy> getAlgoStrategyList() {
    return (algoRuleStrategyList != null)
        ? this.algoRuleStrategyList.stream().filter(algoRuleStrategy -> algoRuleStrategy instanceof AlgoStrategy)
            .map(algoStrategy -> (AlgoStrategy) algoStrategy).collect(Collectors.toList())
        : null;
  }

  public Float getPercentage() {
    return percentage;
  }

  public void setPercentage(Float percentage) {
    this.percentage = percentage;
  }

  public Double getLowerPercentage() {
    return lowerPercentage;
  }

  public void setLowerPercentage(Double lowerPercentage) {
    this.lowerPercentage = lowerPercentage;
  }

  public Double getUpperPercentage() {
    return upperPercentage;
  }

  public void setUpperPercentage(Double upperPercentage) {
    this.upperPercentage = upperPercentage;
  }

  public ResolvedRange getResolvedRange() {
    return resolvedRange;
  }

  public void setResolvedRange(ResolvedRange resolvedRange) {
    this.resolvedRange = resolvedRange;
  }

  @Override
  public Integer getId() {
    return idAlgoAssetclassSecurity;
  }

}
