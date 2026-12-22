package grafioschtrader.connector.sector;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Downloads an issuer file with a size limit. The body is read only up to the limit, so an oversized answer is cut off
 * instead of being held in memory. The connector builds the URL from a verified identifier; no link stored on a
 * security is ever requested.
 */
final class IssuerDownload {
  private static final Duration TIMEOUT = Duration.ofSeconds(30);
  private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(TIMEOUT)
      .followRedirects(HttpClient.Redirect.NORMAL).build();
  private static final HttpClient DIRECT = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

  private IssuerDownload() {
  }

  /**
   * @param status   HTTP status
   * @param body     the body, null when it exceeded the limit
   * @param tooLarge whether the body exceeded the limit
   */
  record Answer(int status, byte[] body, boolean tooLarge) {
  }

  /**
   * @param url      HTTPS address built by the connector
   * @param maxBytes largest accepted body
   * @return status and body
   * @throws IOException          when no answer arrives
   * @throws InterruptedException when the waiting thread is interrupted
   */
  static Answer get(String url, long maxBytes) throws IOException, InterruptedException {
    return send(builder(url).header("Accept", "*/*").GET().build(), maxBytes);
  }

  /** Stays on the specified host without following redirects. Only the product page needs the audience cookie. */
  static Answer get(String url, String cookie, long maxBytes) throws IOException, InterruptedException {
    HttpRequest.Builder request = builder(url).header("Accept", "*/*");
    if (cookie != null) {
      request.header("Cookie", cookie);
    }
    return send(DIRECT, request.GET().build(), maxBytes);
  }

  /**
   * Sends a JSON query to a product data service that answers only to POST.
   *
   * @param url      HTTPS address built by the connector
   * @param json     request body built by the connector from a verified identifier
   * @param maxBytes largest accepted body
   * @return status and body
   * @throws IOException          when no answer arrives
   * @throws InterruptedException when the waiting thread is interrupted
   */
  static Answer post(String url, String json, long maxBytes) throws IOException, InterruptedException {
    return send(builder(url).header("Accept", "application/json").header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(json)).build(), maxBytes);
  }

  private static HttpRequest.Builder builder(String url) {
    return HttpRequest.newBuilder(URI.create(url)).timeout(TIMEOUT).header("User-Agent",
        "Mozilla/5.0 (compatible; portfolio-client)");
  }

  /** Follows at most three redirects on the original HTTPS host, spacing each additional request. */
  static Answer metadata(String url, String accept, String language, long maxBytes, Duration pause)
      throws IOException, InterruptedException {
    URI origin = URI.create(url);
    URI current = origin;
    for (int redirects = 0;; redirects++) {
      var request = builder(current.toString()).header("Accept", accept);
      if (language != null) {
        request.header("Accept-Language", language);
      }
      var response = DIRECT.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
      int status = response.statusCode();
      if (status != 301 && status != 302 && status != 303 && status != 307 && status != 308) {
        return read(response, maxBytes);
      }
      response.body().close();
      String location = response.headers().firstValue("Location").orElse(null);
      if (redirects == 3 || location == null) {
        return new Answer(status, null, false);
      }
      current = current.resolve(location);
      if (!"https".equalsIgnoreCase(current.getScheme()) || !origin.getHost().equalsIgnoreCase(current.getHost())
          || current.getPort() != origin.getPort() || current.getUserInfo() != null) {
        return new Answer(status, null, false);
      }
      Thread.sleep(pause);
    }
  }

  private static Answer send(HttpRequest request, long maxBytes) throws IOException, InterruptedException {
    return send(HTTP, request, maxBytes);
  }

  private static Answer send(HttpClient client, HttpRequest request, long maxBytes)
      throws IOException, InterruptedException {
    return read(client.send(request, HttpResponse.BodyHandlers.ofInputStream()), maxBytes);
  }

  private static Answer read(HttpResponse<InputStream> response, long maxBytes) throws IOException {
    try (InputStream in = response.body()) {
      if (response.statusCode() != 200) {
        return new Answer(response.statusCode(), null, false);
      }
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      long total = 0;
      int read;
      while ((read = in.read(buffer)) != -1) {
        total += read;
        if (total > maxBytes) {
          return new Answer(response.statusCode(), null, true);
        }
        out.write(buffer, 0, read);
      }
      return new Answer(response.statusCode(), out.toByteArray(), false);
    }
  }
}
