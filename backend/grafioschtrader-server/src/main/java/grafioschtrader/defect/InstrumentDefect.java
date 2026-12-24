package grafioschtrader.defect;

import java.time.LocalDate;
import java.time.LocalDateTime;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.types.DefectCause;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    One defect of an instrument: a field whose connector or product link no longer works and that a user has to
    repair. At most one defect exists per instrument and field; a stored defect takes precedence over a computed
    one.""")
public class InstrumentDefect {

  @Schema(description = """
      Column name of the defective field: id_connector_history, id_connector_intra, id_connector_dividend,
      id_connector_split or product_link. The client translates it as field.toUpperCase().""")
  public final String field;

  @Schema(description = "Cause of the defect, translated by the client under the name of the constant")
  public final DefectCause cause;

  @Schema(description = """
      Value of the field before the defect: the removed connector id or the broken product link. For a computed cause
      it is the current connector id. Null for a dividend connector that was never set.""")
  public final String oldValue;

  @Schema(description = """
      Last day the field still worked: for historical prices the newest quote a connector delivered, for intraday prices
      the UTC day of the last intraday update. Null for other fields and when nothing was ever loaded.""")
  @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)
  public final LocalDate lastSuccessDate;

  @Schema(description = "URL extension of a removed connector, otherwise null")
  public final String oldUrlExtend;

  @Schema(description = "UTC time of detection of a stored defect; null for a computed cause")
  @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME)
  public final LocalDateTime detectedTime;

  @Schema(description = "Retry counter of the connector; set only for RETRY_EXHAUSTED")
  public final Short retryCount;

  @Schema(description = """
      True for a stored defect when the caller may edit the instrument; only such a defect can be dismissed. A computed
      defect disappears only when the instrument is repaired.""")
  public final boolean dismissible;

  public InstrumentDefect(String field, DefectCause cause, String oldValue, String oldUrlExtend,
      LocalDateTime detectedTime, Short retryCount, boolean dismissible) {
    this(field, cause, oldValue, null, oldUrlExtend, detectedTime, retryCount, dismissible);
  }

  public InstrumentDefect(String field, DefectCause cause, String oldValue, LocalDate lastSuccessDate,
      String oldUrlExtend, LocalDateTime detectedTime, Short retryCount, boolean dismissible) {
    this.field = field;
    this.cause = cause;
    this.oldValue = oldValue;
    this.lastSuccessDate = lastSuccessDate;
    this.oldUrlExtend = oldUrlExtend;
    this.detectedTime = detectedTime;
    this.retryCount = retryCount;
    this.dismissible = dismissible;
  }

  /** Returns a copy that may be dismissed by the caller. */
  public InstrumentDefect asDismissible() {
    return new InstrumentDefect(field, cause, oldValue, lastSuccessDate, oldUrlExtend, detectedTime, retryCount, true);
  }

  /** Returns a copy carrying the last day the field still worked. */
  public InstrumentDefect withLastSuccessDate(LocalDate date) {
    return new InstrumentDefect(field, cause, oldValue, date, oldUrlExtend, detectedTime, retryCount, dismissible);
  }
}
