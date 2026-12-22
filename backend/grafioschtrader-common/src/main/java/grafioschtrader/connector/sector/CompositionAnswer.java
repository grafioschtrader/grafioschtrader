package grafioschtrader.connector.sector;

import java.time.LocalDate;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorMatchMethod;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.WeightBasis;
import grafioschtrader.types.WeightUnit;

/**
 * Response to a request for one fund dataset. Only the effective date determines the age of the composition.
 *
 * @param content       positions or sector weights, absent on failure
 * @param basis         denominator of the list, independent of the asset split which always covers the whole fund
 * @param complete      whether the source supplied the entire list for that basis
 * @param asOfDate      effective date, null when the source supplies no such date
 * @param publishedDate publication date, if known
 * @param replication   replication method from the issuer, otherwise UNKNOWN
 * @param matchMethod   how the fund was identified, null for a local composition
 * @param httpStatus    HTTP status of the request, zero when none is available
 */
public record CompositionAnswer(SectorOutcome outcome, CompositionContent content, WeightUnit unit, WeightBasis basis,
    boolean complete, @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate asOfDate,
    @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate publishedDate, Replication replication,
    SectorMatchMethod matchMethod, String sourceVersion, String reason, int httpStatus) {

  /**
   * Returns this answer with the given match method when it has none, so that a failed request still tells how the fund
   * was identified.
   */
  public CompositionAnswer withMatchMethod(SectorMatchMethod method) {
    return matchMethod != null || method == null ? this
        : new CompositionAnswer(outcome, content, unit, basis, complete, asOfDate, publishedDate, replication, method,
            sourceVersion, reason, httpStatus);
  }
}
