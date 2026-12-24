package grafioschtrader.defect;

import java.time.LocalDate;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    A place at which a defective security is or was traded in its currency, with the last price a data provider lists
    there. A venue without a GT stock exchange is shown as well, but the security cannot move to it.""")
public record TradingVenue(
    @Schema(description = "MIC of the GT stock exchange, otherwise the exchange code of the provider; unique in the list") String venueKey,
    @Schema(description = "Name of the venue as the provider writes it") String tradingVenue,
    @Schema(description = "GT stock exchange of the venue, null when this installation has none") Integer idStockexchange,
    @Schema(description = "Name of the GT stock exchange, null when this installation has none") String stockexchangeName,
    @Schema(description = "True for the stock exchange the security has now") boolean currentVenue,
    @Schema(description = "True when the last price is recent enough to count the security as traded there") boolean active,
    @Schema(description = "Day of the last price in UTC, null when no provider names one") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate lastPriceDate,
    @Schema(description = "The last price") Double lastPrice,
    @Schema(description = "Units traded within four weeks, null when no provider names them") Double volume4Weeks) {
}
