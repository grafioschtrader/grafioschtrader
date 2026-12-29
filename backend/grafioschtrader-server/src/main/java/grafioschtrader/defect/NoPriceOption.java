package grafioschtrader.defect;

import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.defect.ConnectorCorrection.NoPriceData;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "A possible marking of a security as without price data")
public record NoPriceOption(@Schema(description = """
    Day from which no prices are delivered any
    more""") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate noDataSince, @Schema(description = """
    First day without trading that can be saved as well, null when the instances state none or different
    ones""") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate noTradingSince,
    @Schema(description = "Domains of the GTNet instances that have marked the security") List<String> sourceDomains,
    @Schema(description = "What speaks against this marking, null when nothing does") NoPriceProblem problem) {

  /** Whether this option covers the marking; the day without trading is optional. */
  boolean isOffering(NoPriceData marking) {
    return noDataSince.equals(marking.noDataSince())
        && (marking.noTradingSince() == null || marking.noTradingSince().equals(noTradingSince));
  }

  /** Whether there is exactly one option and nothing speaks against it. */
  static boolean isRecommended(List<NoPriceOption> options) {
    return options != null && options.size() == 1 && options.getFirst().problem() == null;
  }
}
