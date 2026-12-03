package grafioschtrader.entities;

import com.fasterxml.jackson.annotation.JsonIgnore;

import grafiosch.entities.AdminEntity;
import grafiosch.entities.BaseID;
import grafioschtrader.types.SpinOffTaxTreatmentDe;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Size;

/**
 * One target security of a spin-off. A spin-off has one to ten allotments, all of which take their share of the
 * parent's cost from the same state immediately before the ex-date. The child bookings of an application find their
 * allotment by the application's action and their own security, because a target occurs only once per action.
 */
@Schema(description = """
    One target security of a spin-off with its ratio, its economic cost allocation and its German tax treatment.""")
@Entity
@Table(name = SecurityActionAllotment.TABNAME)
public class SecurityActionAllotment extends BaseID<Integer> implements AdminEntity {

  public static final String TABNAME = "security_action_allotment";

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "id_security_action_allotment")
  private Integer idSecurityActionAllotment;

  @JsonIgnore
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "id_security_action", referencedColumnName = "id_security_action")
  private SecurityAction securityAction;

  @Schema(description = """
      Target security of the allotment. When a spin-off is recorded, a target that does not exist yet is given by its
      currency only and the ISIN in isinNew; the server then proposes it from the instrument lookup.""")
  @ManyToOne(fetch = FetchType.EAGER)
  @JoinColumn(name = "id_security_new", referencedColumnName = "id_securitycurrency")
  private Security securityNew;

  @Schema(description = "ISIN of the target security, denormalized for display")
  @Column(name = "isin_new")
  @Size(max = 12)
  private String isinNew;

  @Schema(description = "Parent units on the ex-date in the share basis of that day")
  @Column(name = "from_factor")
  private Integer fromFactor;

  @Schema(description = "Target units allotted per fromFactor parent units")
  @Column(name = "to_factor")
  private Integer toFactor;

  @Schema(description = """
      Economic share of the parent's cost basis that passes to this target, strictly between 0 and 1. The shares of all
      allotments of the action add up to less than 1.""")
  @Column(name = "cost_allocation")
  @DecimalMin(value = "0", inclusive = false)
  @DecimalMax(value = "1", inclusive = false)
  private Double costAllocation;

  @Schema(description = "Evidence of the economic allocation, for example an issuer notice")
  @Column(name = "cost_allocation_source")
  @Size(max = 255)
  private String costAllocationSource;

  @Schema(description = "German tax treatment of this target; required, the column is NOT NULL")
  @Column(name = "tax_treatment_de")
  private Byte taxTreatmentDe;

  @Schema(description = """
      German allocation when it differs from the economic one; only allowed with the treatments COST_SPLIT and
      UNDETERMINED.""")
  @Column(name = "cost_allocation_de")
  @DecimalMin(value = "0", inclusive = false)
  @DecimalMax(value = "1", inclusive = false)
  private Double costAllocationDe;

  @Override
  public Integer getId() {
    return idSecurityActionAllotment;
  }

  public Integer getIdSecurityActionAllotment() {
    return idSecurityActionAllotment;
  }

  public void setIdSecurityActionAllotment(Integer idSecurityActionAllotment) {
    this.idSecurityActionAllotment = idSecurityActionAllotment;
  }

  public SecurityAction getSecurityAction() {
    return securityAction;
  }

  public void setSecurityAction(SecurityAction securityAction) {
    this.securityAction = securityAction;
  }

  public Security getSecurityNew() {
    return securityNew;
  }

  public void setSecurityNew(Security securityNew) {
    this.securityNew = securityNew;
  }

  /** Id of the target security, null while the target is only proposed. */
  @JsonIgnore
  public Integer getIdSecurityNew() {
    return securityNew == null ? null : securityNew.getIdSecuritycurrency();
  }

  public String getIsinNew() {
    return isinNew;
  }

  public void setIsinNew(String isinNew) {
    this.isinNew = isinNew;
  }

  public Integer getFromFactor() {
    return fromFactor;
  }

  public void setFromFactor(Integer fromFactor) {
    this.fromFactor = fromFactor;
  }

  public Integer getToFactor() {
    return toFactor;
  }

  public void setToFactor(Integer toFactor) {
    this.toFactor = toFactor;
  }

  /** Target units per parent unit, {@code toFactor / fromFactor}. */
  @JsonIgnore
  public double getRatio() {
    return (double) toFactor / fromFactor;
  }

  public Double getCostAllocation() {
    return costAllocation;
  }

  public void setCostAllocation(Double costAllocation) {
    this.costAllocation = costAllocation;
  }

  public String getCostAllocationSource() {
    return costAllocationSource;
  }

  public void setCostAllocationSource(String costAllocationSource) {
    this.costAllocationSource = costAllocationSource;
  }

  public SpinOffTaxTreatmentDe getTaxTreatmentDe() {
    return taxTreatmentDe == null ? null : SpinOffTaxTreatmentDe.getByValue(taxTreatmentDe);
  }

  public void setTaxTreatmentDe(SpinOffTaxTreatmentDe taxTreatmentDe) {
    this.taxTreatmentDe = taxTreatmentDe == null ? null : taxTreatmentDe.getValue();
  }

  public Double getCostAllocationDe() {
    return costAllocationDe;
  }

  public void setCostAllocationDe(Double costAllocationDe) {
    this.costAllocationDe = costAllocationDe;
  }

  /** The allocation German tax law applies: the German one when recorded, otherwise the economic one. */
  @JsonIgnore
  public Double getEffectiveCostAllocationDe() {
    return costAllocationDe != null ? costAllocationDe : costAllocation;
  }
}
