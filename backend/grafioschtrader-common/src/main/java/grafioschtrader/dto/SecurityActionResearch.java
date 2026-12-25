package grafioschtrader.dto;

import java.time.LocalDateTime;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;

import grafiosch.BaseConstants;
import grafioschtrader.types.SecurityActionResearchOutcome;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Outcome of the latest research of a case with a language model")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SecurityActionResearch(SecurityActionResearchOutcome outcome,
    @Schema(description = "When the research ended, UTC") @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND) LocalDateTime finishedAt,
    @Schema(description = "Provider and model that gave the result, absent when the notices of Nasdaq sufficed") String model,
    @Schema(description = "Addresses of the pages GT has read") List<String> urls,
    @Schema(description = "Steps of the model that no source has proved and that were left out") int droppedSteps,
    @Schema(description = "What the model could not clarify, plain text") String openPoints) {

  public SecurityActionResearch {
    urls = urls == null ? List.of() : urls;
  }
}
