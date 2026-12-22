package grafioschtrader.gtnet.model;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.types.SecurityActionType;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A security action another GTNet instance recorded for a security, as part of the security metadata lookup. Only the
 * instance-agnostic data travels: no ids, no counters of the instance and no history basis of its connector, which the
 * adopting instance determines anew.
 */
@Schema(description = """
    An ISIN change or spin-off recorded by another GTNet instance for the looked-up security as old or parent security.
    An action is identified by type, old ISIN and action date.""")
public record SecurityActionGtnetDTO(@Schema(description = "ISIN_CHANGE or SPIN_OFF") SecurityActionType actionType,
    @Schema(description = "Date on which the action takes effect") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate actionDate,
    @Schema(description = "ISIN of the old or parent security") String isinOld,
    @Schema(description = "New ISIN of an ISIN change; null for a spin-off") String isinNew,
    @Schema(description = "Currency of the successor of an ISIN change; null for a spin-off") String currencyNew,
    @Schema(description = "Units of the old security the ratio refers to") Integer fromFactor,
    @Schema(description = "Units of the successor for fromFactor units of the old security") Integer toFactor,
    @Schema(description = "Price per successor unit at which fractions were settled; null when unknown or for a spin-off") Double fractionPrice,
    @Schema(description = "Not sent any more, because a note is written for the own instance; older peers may send one") String note,
    @Schema(description = "Delivered securities of a spin-off; empty for an ISIN change") List<SecurityActionAllotmentGtnetDTO> allotments) {

  /**
   * Copies the instance-agnostic part of an action.
   *
   * @param action the action of this instance
   * @return the DTO for the wire
   */
  public static SecurityActionGtnetDTO of(SecurityAction action) {
    Security successor = action.getSecurityNew();
    return new SecurityActionGtnetDTO(action.getActionType(), action.getActionDate(), action.getIsinOld(),
        action.getIsinNew(), successor == null ? null : successor.getCurrency(), action.getFromFactor(),
        action.getToFactor(), action.getFractionPrice(), null,
        action.getAllotments().stream().map(SecurityActionAllotmentGtnetDTO::of).toList());
  }

  /**
   * Whether the action may be offered to other instances: neither its successor nor a delivered security of a spin-off
   * is a private security of a tenant.
   *
   * @param action the action of this instance
   * @return true when every security it names is public
   */
  public static boolean isShareable(SecurityAction action) {
    Security successor = action.getSecurityNew();
    return (successor == null || Objects.isNull(successor.getIdTenantPrivate()))
        && action.getAllotments().stream().noneMatch(SecurityActionAllotmentGtnetDTO::isPrivate);
  }

  /**
   * Whether two actions are the same action: same type, old ISIN and action date.
   *
   * @param otherType    type of the other action
   * @param otherIsinOld old ISIN of the other action
   * @param otherDate    date of the other action
   * @return true when they identify the same action
   */
  public boolean identifies(SecurityActionType otherType, String otherIsinOld, LocalDate otherDate) {
    return actionType == otherType && actionDate != null && actionDate.equals(otherDate) && isinOld != null
        && isinOld.equalsIgnoreCase(otherIsinOld);
  }
}
