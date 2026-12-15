package grafioschtrader.gtnet.model;

import java.util.Objects;

import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityActionAllotment;
import grafioschtrader.types.SpinOffTaxTreatmentDe;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * One delivered security of a spin-off as another GTNet instance recorded it. Securities are named by ISIN and
 * currency, because ids differ between instances.
 */
@Schema(description = "A delivered security of a spin-off recorded by another GTNet instance")
public record SecurityActionAllotmentGtnetDTO(@Schema(description = "ISIN of the delivered security") String isinNew,
    @Schema(description = "Currency of the delivered security") String currencyNew,
    @Schema(description = "Units of the parent the ratio refers to") Integer fromFactor,
    @Schema(description = "Units delivered for fromFactor units of the parent") Integer toFactor,
    @Schema(description = "Share of the cost basis moved to the delivered security, 0 to 1") Double costAllocation,
    @Schema(description = "Where the cost allocation comes from") String costAllocationSource,
    @Schema(description = "German tax treatment of the delivery") SpinOffTaxTreatmentDe taxTreatmentDe,
    @Schema(description = "Cost allocation under German tax law, 0 to 1") Double costAllocationDe) {

  /**
   * Copies the instance-agnostic part of an allotment.
   *
   * @param allotment the allotment of this instance
   * @return the DTO for the wire
   */
  public static SecurityActionAllotmentGtnetDTO of(SecurityActionAllotment allotment) {
    Security delivered = allotment.getSecurityNew();
    return new SecurityActionAllotmentGtnetDTO(allotment.getIsinNew(),
        delivered == null ? null : delivered.getCurrency(), allotment.getFromFactor(), allotment.getToFactor(),
        allotment.getCostAllocation(), allotment.getCostAllocationSource(), allotment.getTaxTreatmentDe(),
        allotment.getCostAllocationDe());
  }

  /** Whether the delivered security is a private security of a tenant, which must not leave the instance. */
  static boolean isPrivate(SecurityActionAllotment allotment) {
    return allotment.getSecurityNew() != null && Objects.nonNull(allotment.getSecurityNew().getIdTenantPrivate());
  }
}
