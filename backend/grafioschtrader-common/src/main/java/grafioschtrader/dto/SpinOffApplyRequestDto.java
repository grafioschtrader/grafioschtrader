package grafioschtrader.dto;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Body of applying a spin-off. The plan version of the preview the tenant confirmed lets the server refuse the booking
 * when anything that feeds the amounts changed in the meantime.
 *
 * @param planVersion the plan version of the confirmed preview
 * @param decisions   one decision per securities account of the preview
 */
@Schema(description = "Plan version of the confirmed spin-off preview and one decision per securities account")
public record SpinOffApplyRequestDto(String planVersion, List<SpinOffDecisionDto> decisions) {
}
