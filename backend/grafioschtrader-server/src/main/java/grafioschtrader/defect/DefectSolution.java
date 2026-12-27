package grafioschtrader.defect;

import java.time.LocalDate;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;

import grafiosch.BaseConstants;
import grafioschtrader.types.SecurityActionStepEvent;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "The known way to repair a defective security")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DefectSolution(@Schema(description = "What has to be done") DefectSolutionKind kind, @Schema(description = """
    The missing security action, only for the kinds SECURITY_ACTION and HINT; missing for a hint without known
    terms""") SecurityActionStepEvent event,
    @Schema(description = """
        Day of the security action or the active until date""") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate date) {
}
