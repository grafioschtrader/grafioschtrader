package grafioschtrader.defect;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "The defective price connectors of the public securities with possible replacements")
public record ConnectorProposals(
    @Schema(description = "Whether the caller may start a search, which only an administrator may") boolean startable,
    @Schema(description = "Whether a search is waiting or running") boolean running, @Schema(description = """
        One row per security and defective price connector, ordered by name""") List<ConnectorProposalRow> rows) {
}
