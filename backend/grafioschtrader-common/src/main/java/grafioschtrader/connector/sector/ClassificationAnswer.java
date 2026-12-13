package grafioschtrader.connector.sector;

import java.time.LocalDate;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.types.SectorOutcome;

/**
 * One source's observation about an equity issue. The dataset and original sector key allow a later mapping correction
 * without another request. The country is passed as the source writes it, an ISO code or an English name, and resolved
 * when the observation is recorded, so that an unknown name can be mapped later. The date is the effective date
 * reported by the source, if known.
 */
public record ClassificationAnswer(SectorOutcome outcome, String dataset, String providerKey, String name,
    String country, @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate asOfDate, String reason,
    int httpStatus) {
}
