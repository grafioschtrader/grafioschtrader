package grafioschtrader.dto;

import java.time.LocalDate;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    Proposal for extending the active range of a security whose last transactions were booked after its end, typically
    the redemption of a bond a day or two after the last traded day. The administrator may change both values before
    the active until date is moved and the missing prices are added.""")
public class ActiveToExtension {

  @Schema(description = "The current active until date; the new date may not lie before it")
  @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)
  public final LocalDate currentActiveToDate;

  @Schema(description = "Proposed new active until date: the date of the latest transaction after the current end")
  @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)
  public final LocalDate activeToDate;

  @Schema(description = """
      Proposed close of the added prices: the price of the latest sale after the current end, which for a bond is the
      redemption. Without such a sale 100 for a bond, otherwise the last close up to the current end. Null when neither
      exists.""")
  public final Double close;

  public ActiveToExtension(LocalDate currentActiveToDate, LocalDate activeToDate, Double close) {
    this.currentActiveToDate = currentActiveToDate;
    this.activeToDate = activeToDate;
    this.close = close;
  }
}
