package grafiosch.gnet.dataset;

import io.swagger.v3.oas.annotations.media.Schema;
import tools.jackson.databind.JsonNode;

@Schema(description = """
    Payload of GT_NET_DATASET_SEL_C. Names the dataset and the version of its contract, and carries the question in the
    shape this version defines.""")
public record GNetDatasetQueryMsg(
    @Schema(description = "Name of the dataset, for example 'security-action'") String dataset,
    @Schema(description = "Version of the contract the question is written in") int version,
    @Schema(description = "The question; its type is defined by dataset and version") JsonNode body) {
}
