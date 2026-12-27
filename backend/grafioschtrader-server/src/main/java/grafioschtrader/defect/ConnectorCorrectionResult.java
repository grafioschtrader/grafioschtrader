package grafioschtrader.defect;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "What became of the replaced connectors of one security or currency pair")
public record ConnectorCorrectionResult(Integer idSecuritycurrency,
    @Schema(description = "Why the instrument could not be saved, in the language of the user; null when it was") String error) {
}
