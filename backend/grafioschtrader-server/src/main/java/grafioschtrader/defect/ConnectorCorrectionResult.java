package grafioschtrader.defect;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "What became of the replaced connectors of one security")
public record ConnectorCorrectionResult(Integer idSecuritycurrency,
    @Schema(description = "Why the security could not be saved, in the language of the user; null when it was") String error) {
}
