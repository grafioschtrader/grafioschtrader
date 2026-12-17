package grafioschtrader.dto;

import grafioschtrader.types.PpImportJobState;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    State of a background check or import of a portfolio export. The client polls it until the state is DONE or \
    FAILED.""")
public record PpImportJobStatus(@Schema(description = "Opaque random identifier of the job.") String id,
    @Schema(description = "Queued, running, done with a report, or failed without one.") PpImportJobState state,
    @Schema(description = "True for a check that rolls back all portfolio and booking changes.") boolean dryRun,
    @Schema(description = "Source bookings saved so far.") int completed,
    @Schema(description = "Planned source bookings, zero until the writes begin.") int total,
    @Schema(description = "Result of the check or import, present only in state DONE.") PpImportReport report,
    @Schema(description = "Localized reason of a failure without report, null otherwise.") String message) {
}
