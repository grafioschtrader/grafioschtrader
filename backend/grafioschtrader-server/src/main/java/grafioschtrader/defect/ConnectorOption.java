package grafioschtrader.defect;

import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    A connector that delivered prices for a security with a defective price connector, with what was measured""")
public record ConnectorOption(@Schema(description = "Id of the connector") String idConnector,
    @Schema(description = "Name of the connector") String readableName,
    @Schema(description = "URL extension, null when the connector needs none") String urlExtension,
    @Schema(description = """
        First day with a price, null for an intraday
        connector""") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate oldestDate,
    @Schema(description = """
        Day of the last price, null when an intraday connector
        states none""") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate lastDate,
    @Schema(description = "The last price") Double lastPrice, @Schema(description = """
        Trading days of the exchange in the past year without a price; null for an intraday
        connector""") Integer missingDays, @Schema(description = """
        Whether open, high and low come with nearly every price; null for an intraday connector""") Boolean openHighLow,
    @Schema(description = """
        Days with a price here and in GT the deviation was measured on; for an intraday connector 1 when a recent
        closing price was at hand""") Integer comparedDays, @Schema(description = """
        Typical deviation from the stored prices in percent, null without a comparison""") Double deviationPercent,
    @Schema(description = """
        Whether the stored prices or another connector confirm the prices, so that the connector delivers this security
        and not another listing""") boolean confirmed,
    @Schema(description = "Why the connector cannot be chosen, null when it can") ConnectorOptionProblem problem,
    @Schema(description = "Domains of the GTNet instances that use this address") List<String> sourceDomains) {
}
