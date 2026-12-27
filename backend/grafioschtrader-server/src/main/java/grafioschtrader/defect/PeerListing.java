package grafioschtrader.defect;

import java.time.LocalDate;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;

/**
 * How another GTNet instance carried a security when it was asked. Stored with the result of a search and read for the
 * end of the security.
 *
 * @param domain        the domain of the instance
 * @param activeToDate  its active until date
 * @param lastPriceDate the day of its newest stored price, null when it states none
 * @param replaced      whether it has recorded an ISIN change or a merger of the security, which says more than its end
 */
record PeerListing(String domain, @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate activeToDate,
    @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate lastPriceDate, boolean replaced) {

  /** Whether the security has ended there before the day. */
  boolean isEnded(LocalDate day) {
    return activeToDate != null && activeToDate.isBefore(day);
  }
}
