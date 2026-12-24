package grafioschtrader.defect;

import java.time.LocalDateTime;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;

import grafiosch.BaseConstants;
import grafioschtrader.dto.SecurityActionHintDtos.ResearchRunState;
import grafioschtrader.types.DefectResearchOutcome;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    State of the researches into the cause of a security's defects. The latest task and the stored result are
    independent of each other: a failed research leaves an earlier result in place.""")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DefectResearchState(
    @Schema(description = "State of the latest research while it waits or runs or after it failed, null otherwise") ResearchRunState state,
    @Schema(description = "Message key of the reason of a failure") String messageKey,
    @Schema(description = "Outcome of the stored result, null without one") DefectResearchOutcome outcome,
    @Schema(description = "When the research of the stored result ended, UTC") @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND) LocalDateTime finishedAt) {
}
