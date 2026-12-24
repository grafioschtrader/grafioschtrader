package grafioschtrader.defect;

import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;

import grafiosch.BaseConstants;
import grafioschtrader.dto.DefectResearchResult.Run;
import grafioschtrader.types.DefectResearchTakeOver;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "The stored result of the researches into the cause of a security's defects")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DefectResearchDetail(
    @Schema(description = "Exchange of the security, to compare with the exchange a source names") String stockexchange,
    @Schema(description = "Currency of the security") String currency,
    @Schema(description = "The latest research with a result, null without one") Run finding,
    @Schema(description = "What can be taken over, one entry per event of the finding in the same order") List<TakeOver> takeOvers,
    @Schema(description = "A later research that settled nothing, null without one") Run unclear) {

  @Schema(description = "How an administrator can take over an event as things stand now, with the values of the dialog")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record TakeOver(
      @Schema(description = "The dialog, null when nothing can be taken over") DefectResearchTakeOver kind,
      @Schema(description = "End of the security, only for ACTIVE_TO_DATE") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate activeToDate,
      @Schema(description = "The end lies after the event, because later prices or bookings exist") boolean afterEvent,
      @Schema(description = "First day without trading, only for NO_PRICE_DATA and when the event states it") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate noTradingSince,
      @Schema(description = "First day without a price, only for NO_PRICE_DATA") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate noDataSince) {

    static final TakeOver NONE = new TakeOver(null, null, false, null, null);
  }
}
