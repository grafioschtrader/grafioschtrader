package grafioschtrader.defect;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    What the security dialog is filled with when a defective security moves to another trading venue, or stays at its
    own with a connector that works. A connector is named only when it has just delivered recent prices for the venue;
    without one the user chooses it in the dialog.""")
public record TradingVenueTakeOver(@Schema(description = "The stock exchange of the venue") Integer idStockexchange,
    @Schema(description = "Connector for historical prices, null when none delivered") String idConnectorHistory,
    @Schema(description = "URL extension of the history connector, null when it needs none") String urlHistoryExtend,
    @Schema(description = "Connector for intraday prices, null when none delivered") String idConnectorIntra,
    @Schema(description = "URL extension of the intraday connector, null when it needs none") String urlIntraExtend) {
}
