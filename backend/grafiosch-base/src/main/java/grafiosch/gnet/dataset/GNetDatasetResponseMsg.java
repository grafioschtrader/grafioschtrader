package grafiosch.gnet.dataset;

import io.swagger.v3.oas.annotations.media.Schema;
import tools.jackson.databind.JsonNode;

@Schema(description = """
    Payload of GT_NET_DATASET_RESPONSE_S. Repeats the dataset and version of the question, so that an answer to another
    question is recognized, and carries the answer.""")
public record GNetDatasetResponseMsg(@Schema(description = "Name of the dataset that was asked for") String dataset,
    @Schema(description = "Version of the contract the answer is written in") int version,
    @Schema(description = "Number of rows in the body, for the exchange log of the consumer") int transferred,
    @Schema(description = "The answer; its type is defined by dataset and version") JsonNode body) {
}
