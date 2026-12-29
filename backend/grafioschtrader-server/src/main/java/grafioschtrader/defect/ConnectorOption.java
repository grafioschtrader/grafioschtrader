package grafioschtrader.defect;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.defect.ConnectorCorrection.NewConnector;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    A connector that delivered prices or dividends for a security with a defective connector, with what was measured""")
public record ConnectorOption(@Schema(description = "Id of the connector") String idConnector,
    @Schema(description = "Name of the connector") String readableName,
    @Schema(description = "URL extension, null when the connector needs none") String urlExtension,
    @Schema(description = """
        First day with a price, only for a history
        connector""") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate oldestDate,
    @Schema(description = """
        Day of the last price, null when an intraday connector states none; the last ex-date for a dividend
        connector""") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate lastDate,
    @Schema(description = "The last price or dividend") Double lastPrice, @Schema(description = """
        Trading days of the exchange in the past year without a price; only for a history
        connector""") Integer missingDays, @Schema(description = """
        Whether open, high and low come with nearly every price; only for a history connector""") Boolean openHighLow,
    @Schema(description = """
        Days with a price or dividends here and in GT the deviation was measured on; for an intraday connector 1 when a
        recent closing price was at hand""") Integer comparedDays,
    @Schema(description = """
        Typical deviation from the stored prices or dividends in percent, null without a comparison""") Double deviationPercent,
    @Schema(description = """
        Whether the stored data or another connector confirm what it delivered, so that it belongs to this security and
        not to another listing""") boolean confirmed,
    @Schema(description = "Why the connector cannot be chosen, null when it can") ConnectorOptionProblem problem,
    @Schema(description = "Domains of the GTNet instances that use this address") List<String> sourceDomains,
    @Schema(description = """
        Number of dividends of the last years, only for a dividend connector""") Integer dividendCount,
    @Schema(description = """
        Currency of the last dividend, only for a dividend connector; a price has the currency of the
        security""") String currency, @Schema(description = """
        Other currency the stored prices of the security are presumably in, because several connectors agree and the
        stored prices differ from theirs by the exchange rate; only for a history connector, otherwise
        null""") String storedCurrency) {

  /** Whether this is the connector with this URL extension. */
  boolean isAddress(NewConnector connector) {
    return connector != null && idConnector.equals(connector.idConnector())
        && Objects.equals(DefectField.trimToNull(urlExtension), DefectField.trimToNull(connector.urlExtension()));
  }
}
