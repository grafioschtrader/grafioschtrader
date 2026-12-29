package grafioschtrader.defect;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    The defective history, intraday and dividend connectors of the currency pairs and public securities with possible
    replacements, and the corrections that concern a security as a whole""")
public record ConnectorProposals(
    @Schema(description = "Whether the caller may start a search, which only an administrator may") boolean startable,
    @Schema(description = "Whether a search is waiting or running") boolean running, @Schema(description = """
        One row per instrument and defective connector, ordered by name""") List<ConnectorProposalRow> rows,
    @Schema(description = """
        The securities that can end, ordered by name; empty for a caller who is no
        administrator""") List<SecurityProposalRow<EndOption>> ends,
    @Schema(description = """
        The securities for which connectors were found on another stock exchange, ordered by name; empty for a caller who
        is no administrator""") List<SecurityProposalRow<ListingOption>> listings,
    @Schema(description = """
        The securities that can be marked as without price data, ordered by name; empty for a caller who is no
        administrator""") List<SecurityProposalRow<NoPriceOption>> noPrices) {
}
