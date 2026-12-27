package grafioschtrader.defect;

import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "A possible end of a defective security")
public record EndOption(@Schema(description = """
    The active until date to save. No delivered price and no transaction of this installation is
    later""") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate activeToDate,
    @Schema(description = """
        True when a security action recorded here has replaced the security; other instances then have not been
        considered""") boolean local,
    @Schema(description = "Domains of the GTNet instances that have ended the security") List<String> sourceDomains,
    @Schema(description = "What speaks against this end, null when nothing does") EndProblem problem) {

  /** Whether there is exactly one option and nothing speaks against it. */
  static boolean isRecommended(List<EndOption> options) {
    return options != null && options.size() == 1 && options.getFirst().problem() == null;
  }
}
