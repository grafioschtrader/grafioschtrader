package grafioschtrader.gtnet.model;

import java.time.LocalDate;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A merger another GTNet instance recorded for a security, as part of the security metadata lookup. It travels apart
 * from {@link SecurityActionGtnetDTO}: an instance that does not know the action type MERGER would reject the whole
 * answer on the unknown enum value, while it ignores an unknown property. Only the instance-agnostic terms travel; the
 * German tax treatment is decided by each instance itself.
 */
@Schema(description = """
    A merger with a cash component recorded by another GTNet instance for the looked-up security as old security. The
    holders receive cash, shares of a successor or both. A merger is identified by old ISIN and action date.""")
public record MergerGtnetDTO(
    @Schema(description = "Date on which the merger takes effect") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate actionDate,
    @Schema(description = "ISIN of the old security") String isinOld,
    @Schema(description = "Trading currency of the old security, in which the cash amount is paid") String currencyOld,
    @Schema(description = "ISIN of the successor; null for a takeover in cash only") String isinNew,
    @Schema(description = "Trading currency of the successor; null for a takeover in cash only") String currencyNew,
    @Schema(description = "Units of the old security the ratio refers to; null for a takeover in cash only") Integer fromFactor,
    @Schema(description = "Units of the successor for fromFactor units of the old security") Integer toFactor,
    @Schema(description = "Cash per old unit in the currency of the old security; null for a merger in shares only") Double cashAmount,
    @Schema(description = "Price per successor unit at which fractions are settled in cash; null delivers them") Double fractionPrice,
    @Schema(description = "Not sent any more, because a note is written for the own instance; older peers may send one") String note) {

  /**
   * Copies the instance-agnostic part of a merger.
   *
   * @param action a merger of this instance
   * @return the DTO for the wire
   */
  public static MergerGtnetDTO of(SecurityAction action) {
    Security old = action.getSecurityOld();
    Security successor = action.getSecurityNew();
    return new MergerGtnetDTO(action.getActionDate(), action.getIsinOld(), old == null ? null : old.getCurrency(),
        action.getIsinNew(), successor == null ? null : successor.getCurrency(), action.getFromFactor(),
        action.getToFactor(), action.getCashAmount(), action.getFractionPrice(), null);
  }

  /**
   * Whether the merger may be offered to other instances: its successor is not a private security of a tenant. A
   * takeover in cash only names no successor and may always be offered.
   *
   * @param action a merger of this instance
   * @return true when it names no private security
   */
  public static boolean isShareable(SecurityAction action) {
    Security successor = action.getSecurityNew();
    return successor == null || successor.getIdTenantPrivate() == null;
  }

  /**
   * Whether two mergers are the same merger: same old ISIN, regardless of case, and same action date.
   *
   * @param otherIsinOld old ISIN of the other merger
   * @param otherDate    date of the other merger
   * @return true when they identify the same merger
   */
  public boolean identifies(String otherIsinOld, LocalDate otherDate) {
    return actionDate != null && actionDate.equals(otherDate) && isinOld != null
        && isinOld.equalsIgnoreCase(otherIsinOld);
  }

  /** @return this merger without its note, as the key that compares the mergers of several instances */
  public MergerGtnetDTO withoutNote() {
    return new MergerGtnetDTO(actionDate, isinOld, currencyOld, isinNew, currencyNew, fromFactor, toFactor, cashAmount,
        fractionPrice, null);
  }
}
