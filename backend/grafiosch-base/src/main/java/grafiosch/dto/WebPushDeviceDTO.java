package grafiosch.dto;

import java.time.LocalDateTime;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    A device of the signed-in user that receives Web Push notifications. Endpoint and client keys are never sent; the
    platform is derived from the host of the push service.""")
public record WebPushDeviceDTO(@Schema(description = "Id of the subscription") Integer id,
    @Schema(description = "Name of the device, proposed by the client and editable") String deviceName,
    @Schema(description = "Whether notifications on this device carry the full text instead of the short one") boolean fullContent,
    @Schema(description = "Push service of the device: APPLE, GOOGLE, MOZILLA, MICROSOFT or OTHER") String platform,
    @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND) @Schema(description = "Activation, UTC") LocalDateTime createdAt,
    @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND) @Schema(description = "Last confirmation by the device after a sign-in, UTC") LocalDateTime lastSeenAt,
    @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND) @Schema(description = """
        Last acceptance of a notification by the push service, UTC. Acceptance is not proof that the device showed it.""") LocalDateTime lastSuccessAt,
    @Schema(description = "Consecutive failed sends; for diagnosis only") int failureCount,
    @Schema(description = "Whether this is the browser that sent the request, matched by the endpoint hash header") boolean thisDevice) {
}
