package grafiosch.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A published release that is newer than the installed one, sent to the main administrator with the login answer.
 */
@Schema(description = "Published release that is newer than the installed version")
public record ReleaseUpdate(
    @Schema(description = "Version of the published release, without the leading V") String version,
    @Schema(description = "Version this instance runs") String installedVersion,
    @Schema(description = "Public page with the notes of the release") String url) {
}
