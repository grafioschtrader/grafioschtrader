package grafioschtrader.gtnet.model;

import java.time.LocalDate;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.GlobalConstants;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.types.CreateType;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A split another GTNet instance stores for a security, as part of the security metadata lookup.
 */
@Schema(description = "A split of the looked-up security. fromFactor old units become toFactor new units.")
public record SplitGtnetDTO(
    @Schema(description = "First day on which the security trades in the new units") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate splitDate,
    @Schema(description = "Units before the split") Integer fromFactor,
    @Schema(description = "Units after the split") Integer toFactor) {

  private static final LocalDate OLDEST_DATE = LocalDate.parse(GlobalConstants.OLDEST_TRADING_DAY);
  private static final int MAX_FACTOR = 99_999_999;

  /**
   * Copies the instance-agnostic part of a split.
   *
   * @param split a split of this instance
   * @return the DTO for the wire
   */
  public static SplitGtnetDTO of(Securitysplit split) {
    return new SplitGtnetDTO(split.getSplitDate(), split.getFromFactor(), split.getToFactor());
  }

  /**
   * Whether the received split can be stored: it is complete, within the ranges of {@link Securitysplit} and has
   * already taken place.
   *
   * @return true when it can be stored
   */
  public boolean usable() {
    return splitDate != null && !splitDate.isBefore(OLDEST_DATE) && !splitDate.isAfter(LocalDate.now())
        && inRange(fromFactor) && inRange(toFactor);
  }

  private static boolean inRange(Integer factor) {
    return factor != null && factor >= 1 && factor <= MAX_FACTOR;
  }

  /**
   * Converts a usable split into one of this instance, which a later answer of a split connector may replace.
   *
   * @param idSecuritycurrency the local security
   * @return the split, not yet stored
   */
  public Securitysplit toSecuritysplit(Integer idSecuritycurrency) {
    return new Securitysplit(idSecuritycurrency, splitDate, fromFactor, toFactor, CreateType.CONNECTOR_CREATED);
  }
}
