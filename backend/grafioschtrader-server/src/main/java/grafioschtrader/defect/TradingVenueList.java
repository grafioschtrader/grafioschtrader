package grafioschtrader.defect;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "The trading venues of a defective security in its currency")
public record TradingVenueList(
    @Schema(description = "The venues, the one with the most recent price first") List<TradingVenue> venues,
    @Schema(description = "Ids of the data providers that gave no answer, so that venues may be missing") List<String> failedProviders) {
}
