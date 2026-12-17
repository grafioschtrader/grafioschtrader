package grafioschtrader.dto;

import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.dto.PpAnalysisResult.Finding;
import grafioschtrader.types.PpRowStatus;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Validation and execution results. Only a committed import returns portfolio IDs.")
public record PpImportReport(@Schema(description = "True when all operations passed validation.") boolean success,
    @Schema(description = "True when rollback was requested.") boolean dryRun,
    @Schema(description = "Created portfolios, empty after rollback.") List<Integer> portfolioIds,
    @Schema(description = "Results in processing order.") List<Row> rows,
    @Schema(description = "Localized diagnostics from validation and persistence.") List<Finding> findings,
    @Schema(description = "Created watchlists, empty after rollback.") List<Integer> watchlistIds,
    @Schema(description = "Prices planned or saved on success, zero on failure.") int priceCount,
    @Schema(description = "Single-use receipt for this user, file and mapping, null except after a successful dry run.") String verification,
    @Schema(description = "Completed cash accounts after planning") List<PpAnalysisResult.AccountRow> accounts) {

  @Schema(description = "Result of a grouped PP operation, with the source date in ISO format and translated errors.")
  public record Row(@Schema(description = "PP booking UUID.") String uuid,
      @Schema(description = "Source booking day.") @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate date,
      @Schema(description = "PP booking kind.") String type,
      @Schema(description = "GT security name, null for cash operations.") String security,
      @Schema(description = "GT transaction legs for this booking.") String operations,
      @Schema(description = "Success, initial error or consequence of an earlier failure.") PpRowStatus status,
      @Schema(description = "Localized failure explanation, null on success.") String message) {
  }
}
