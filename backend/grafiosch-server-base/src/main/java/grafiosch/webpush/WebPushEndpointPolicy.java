package grafiosch.webpush;

import java.net.IDN;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * The allow-list of push service hosts. It is checked when a subscription is stored and again before every send, so a
 * user cannot make the server POST to an internal address.
 *
 * <p>
 * An endpoint must use {@code https}, carry no user info and have no port or port 443. Its host is lower-cased,
 * converted with {@link IDN#toASCII(String)} and freed of a trailing dot; an IPv4 or IPv6 literal is refused. An entry
 * {@code host} matches that host only, an entry {@code *.domain} every host ending in {@code .domain} on a dot
 * boundary.
 * </p>
 */
public class WebPushEndpointPolicy {
  public static final String DEFAULT_ALLOWED_HOSTS = "*.push.apple.com,fcm.googleapis.com,"
      + "updates.push.services.mozilla.com,*.notify.windows.com";

  private final List<String> entries;

  public WebPushEndpointPolicy(String allowedHosts) {
    this.entries = Arrays.stream((allowedHosts == null ? "" : allowedHosts).split(",")).map(String::trim)
        .filter(entry -> !entry.isEmpty()).map(entry -> entry.toLowerCase(Locale.ROOT)).toList();
  }

  /**
   * Whether the server may send to this endpoint.
   *
   * @param endpoint the push service URL of a subscription
   * @return true when scheme, port and host satisfy the policy
   */
  public boolean isAllowed(String endpoint) {
    URI uri = parse(endpoint);
    if (uri == null || !"https".equalsIgnoreCase(uri.getScheme()) || uri.getRawUserInfo() != null
        || uri.getPort() != -1 && uri.getPort() != 443) {
      return false;
    }
    String host = normalizeHost(uri.getHost());
    if (host == null || isIpLiteral(host)) {
      return false;
    }
    return entries.stream().anyMatch(entry -> matches(entry, host));
  }

  private static boolean matches(String entry, String host) {
    if (entry.startsWith("*.")) {
      String domain = entry.substring(1);
      return host.endsWith(domain) && host.length() > domain.length();
    }
    return entry.equals(host);
  }

  static URI parse(String endpoint) {
    if (endpoint == null || endpoint.isBlank()) {
      return null;
    }
    try {
      URI uri = new URI(endpoint.trim());
      return uri.isAbsolute() && uri.getRawAuthority() != null ? uri : null;
    } catch (Exception _) {
      return null;
    }
  }

  /** Lower case, ASCII form, without trailing dot; null for an unusable host. */
  static String normalizeHost(String host) {
    if (host == null || host.isEmpty()) {
      return null;
    }
    try {
      String ascii = IDN.toASCII(host, IDN.ALLOW_UNASSIGNED).toLowerCase(Locale.ROOT);
      while (ascii.endsWith(".")) {
        ascii = ascii.substring(0, ascii.length() - 1);
      }
      return ascii.isEmpty() ? null : ascii;
    } catch (IllegalArgumentException _) {
      return null;
    }
  }

  private static boolean isIpLiteral(String host) {
    return host.startsWith("[") || host.contains(":") || host.matches("[0-9.]+");
  }

  /**
   * The push service of an endpoint, for the device list and the log.
   *
   * @return APPLE, GOOGLE, MOZILLA, MICROSOFT or OTHER
   */
  public static String platform(String endpoint) {
    URI uri = parse(endpoint);
    String host = uri == null ? null : normalizeHost(uri.getHost());
    if (host == null) {
      return "OTHER";
    }
    if (host.endsWith(".push.apple.com")) {
      return "APPLE";
    }
    if (host.equals("fcm.googleapis.com") || host.endsWith(".googleapis.com")) {
      return "GOOGLE";
    }
    if (host.endsWith(".mozilla.com")) {
      return "MOZILLA";
    }
    if (host.endsWith(".notify.windows.com")) {
      return "MICROSOFT";
    }
    return "OTHER";
  }
}
