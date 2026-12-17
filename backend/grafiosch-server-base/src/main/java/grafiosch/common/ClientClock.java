package grafiosch.common;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import grafiosch.BaseConstants;

/**
 * Calendar dates in the requesting browser's time zone. Background jobs and callers without a valid zone use UTC.
 * Resolve today on the request thread and pass it explicitly to asynchronous work.
 */
public final class ClientClock {

  private ClientClock() {
  }

  public static ZoneId zone() {
    var requested = requestedZone();
    return requested == null ? ZoneOffset.UTC : requested;
  }

  /** @return whether the request supplied a valid zone, including explicit UTC */
  public static boolean hasZone() {
    return requestedZone() != null;
  }

  private static ZoneId requestedZone() {
    if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
      String zone = attributes.getRequest().getHeader(BaseConstants.TIME_ZONE_HEADER);
      if (zone != null) {
        try {
          return ZoneId.of(zone);
        } catch (DateTimeException _) {
          // Older clients and invalid headers must not prevent a request from being handled.
        }
      }
    }
    return null;
  }

  public static LocalDate today() {
    return LocalDate.now(zone());
  }
}
