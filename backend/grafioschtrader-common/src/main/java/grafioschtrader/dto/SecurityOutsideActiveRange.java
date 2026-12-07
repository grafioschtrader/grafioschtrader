package grafioschtrader.dto;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.entities.Security;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    A security that at least one main tenant traded outside its active range or still holds after its end. Simulation
    tenants are not counted, because they repeat the data of their source tenant. The row disappears once the active
    range covers every transaction and no position stays open after the end.""")
public class SecurityOutsideActiveRange {

  @Schema(description = "The security, complete, so that the administrator can edit it and open its price views")
  public final Security security;

  @Schema(description = "Identifier of the security, the key of the row")
  public final Integer idSecuritycurrency;

  @Schema(description = """
      Earliest date of a transaction outside the active range, the first day the range would have to include. Null
      when the security has only open positions after the end.""")
  @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)
  public final LocalDate firstOutsideDate;

  @Schema(description = """
      Latest date of a transaction outside the active range, the last day the range would have to include. Null when
      the security has only open positions after the end.""")
  @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)
  public final LocalDate lastOutsideDate;

  @Schema(description = "Number of transactions of all main tenants booked before the first day of the active range")
  public final int countTransactionBefore;

  @Schema(description = "Number of transactions of all main tenants booked after the last day of the active range")
  public final int countTransactionAfter;

  @Schema(description = "Number of holdings of all main tenants still open although the active range has ended")
  public final int countOpenPosition;

  @Schema(description = "Number of main tenants with at least one such transaction or open position")
  public final int countTenant;

  @Schema(description = """
      Largest number of days a transaction lies before the first or after the last day of the active range. A
      redemption booked a day or two after the end yields a small value; a large one points to a wrong active range or
      a wrong transaction date. Null when the security has only open positions after the end.""")
  public final Integer maxDaysOutside;

  @Schema(description = """
      Number of days the earliest transaction lies before the first day of the active range; null without a transaction
      before it. Used to tint the column of the active from date.""")
  public final Integer daysBeforeStart;

  @Schema(description = """
      Number of days the latest transaction lies after the last day of the active range; null without a transaction
      after it. Used to tint the column of the active until date.""")
  public final Integer daysAfterEnd;

  public SecurityOutsideActiveRange(Security security, ISecurityOutsideActiveRange row) {
    this.security = security;
    this.idSecuritycurrency = row.getIdSecuritycurrency();
    this.firstOutsideDate = row.getFirstOutsideDate();
    this.lastOutsideDate = row.getLastOutsideDate();
    this.countTransactionBefore = zeroIfNull(row.getCountTransactionBefore());
    this.countTransactionAfter = zeroIfNull(row.getCountTransactionAfter());
    this.countOpenPosition = zeroIfNull(row.getCountOpenPosition());
    this.countTenant = zeroIfNull(row.getCountTenant());
    this.maxDaysOutside = row.getMaxDaysOutside();
    // With a transaction before the start the earliest outside date is one of them, likewise the latest after the end.
    this.daysBeforeStart = countTransactionBefore > 0 && firstOutsideDate != null
        ? (int) ChronoUnit.DAYS.between(firstOutsideDate, security.getActiveFromDate())
        : null;
    this.daysAfterEnd = countTransactionAfter > 0 && lastOutsideDate != null
        ? (int) ChronoUnit.DAYS.between(security.getActiveToDate(), lastOutsideDate)
        : null;
  }

  private static int zeroIfNull(Integer value) {
    return value == null ? 0 : value;
  }
}
