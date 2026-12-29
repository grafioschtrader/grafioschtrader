package grafioschtrader.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Body of applying an ISIN change.
 *
 * @param planVersion the plan version of the preview the tenant confirmed; without it nothing is booked
 */
@Schema(description = "Plan version of the confirmed preview of an ISIN change")
public record IsinChangeApplyRequestDto(String planVersion) {
}
