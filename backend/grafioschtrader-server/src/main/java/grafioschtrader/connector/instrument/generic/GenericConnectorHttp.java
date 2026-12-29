package grafioschtrader.connector.instrument.generic;

import java.io.IOException;
import java.net.CookieHandler;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.function.Predicate;

import grafioschtrader.udffill.http.UDFFillHttp;

/**
 * Sends the requests of the generic connectors. Any user with editing rights chooses their addresses and reads the raw
 * response in the endpoint test, so the server must not become a way into its own network:
 * <ul>
 * <li>only http and https, no user info in the URL;</li>
 * <li>a host is refused when one of its addresses is not public ({@link UDFFillHttp#isPublic});</li>
 * <li>at most {@value #MAX_REDIRECTS} redirects, followed here rather than by the client, so that each target passes
 * the same checks; none leads from https to http;</li>
 * <li>a request header that carries a secret is not sent on to another host;</li>
 * <li>a response is read up to a maximum size.</li>
 * </ul>
 * The client resolves the host again when it connects. Both lookups are answered by the address cache of the JVM, which
 * keeps a positive answer for 30 seconds by default.
 */
public final class GenericConnectorHttp {

  static final int MAX_REDIRECTS = 5;
  private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(30);
  private static final Set<Integer> REDIRECT_STATUS = Set.of(301, 302, 303, 307, 308);
  private static final Set<Integer> REDIRECT_KEEPS_METHOD = Set.of(307, 308);

  /** Largest response of a connector in operation. Decades of daily prices take a few megabytes. */
  static final long MAX_BODY_BYTES = 50L * 1024 * 1024;

  private final Predicate<InetAddress> addressAllowed;
  private final long maxBodyBytes;

  private GenericConnectorHttp(Predicate<InetAddress> addressAllowed, long maxBodyBytes) {
    this.addressAllowed = addressAllowed;
    this.maxBodyBytes = maxBodyBytes;
  }

  /** The instance every connector of a running installation uses. */
  public static GenericConnectorHttp publicAddressesOnly() {
    return new GenericConnectorHttp(UDFFillHttp::isPublic, MAX_BODY_BYTES);
  }

  /** Reaches this computer as well. Only for tests that answer the requests with a local server. */
  public static GenericConnectorHttp withLoopback() {
    return new GenericConnectorHttp(address -> address.isLoopbackAddress() || UDFFillHttp.isPublic(address),
        MAX_BODY_BYTES);
  }

  /** The same rules for addresses with another maximum size of a response. */
  GenericConnectorHttp withMaxBodyBytes(long maxBytes) {
    return new GenericConnectorHttp(addressAllowed, maxBytes);
  }

  /**
   * Sends a request and follows its redirects.
   *
   * @param version HTTP version the client offers
   * @param cookies cookies shared by the redirects of this request, null for none
   * @param request the request; its User-Agent and other headers are kept for the redirects
   * @param secrets values whose headers stay with the host of the request; null entries are ignored
   * @return the last response, which is a redirect itself when it names no usable target
   * @throws AddressRefusedException when the URL or the target of a redirect is refused
   * @throws UnknownHostException    when a host does not resolve
   * @throws BodyTooLargeException   when the response exceeds the maximum size
   */
  public HttpResponse<String> send(HttpClient.Version version, CookieHandler cookies, HttpRequest request,
      String... secrets) throws IOException, InterruptedException {
    HttpClient.Builder builder = HttpClient.newBuilder().version(version).followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(CONNECT_TIMEOUT);
    if (cookies != null) {
      builder.cookieHandler(cookies);
    }
    try (HttpClient client = builder.build()) {
      HttpRequest current = request;
      for (int redirects = 0;; redirects++) {
        checkTarget(current.uri());
        HttpResponse<String> response = sendOnce(client, current);
        URI target = redirectTarget(response);
        if (target == null) {
          return response;
        }
        if (redirects == MAX_REDIRECTS) {
          throw new AddressRefusedException("More than " + MAX_REDIRECTS + " redirects");
        }
        current = redirected(current, target, response.statusCode(), secrets);
      }
    }
  }

  private HttpResponse<String> sendOnce(HttpClient client, HttpRequest request)
      throws IOException, InterruptedException {
    HttpResponse.BodyHandler<String> text = HttpResponse.BodyHandlers.ofString();
    try {
      return client.send(request, info -> new LimitedBody(text.apply(info), maxBodyBytes));
    } catch (IOException e) {
      // The client wraps the error of the body into one of its own
      for (Throwable cause = e; cause != null; cause = cause.getCause()) {
        if (cause instanceof BodyTooLargeException tooLarge) {
          throw tooLarge;
        }
      }
      throw e;
    }
  }

  private void checkTarget(URI uri) throws UnknownHostException {
    String host = uri.getHost();
    if (!isHttp(uri) || host == null || uri.getRawUserInfo() != null) {
      throw new AddressRefusedException("Only http and https URLs with a host and without user info are allowed");
    }
    InetAddress[] addresses;
    try {
      addresses = InetAddress.getAllByName(host);
    } catch (UnknownHostException _) {
      throw new UnknownHostException("Host does not resolve: " + host);
    }
    if (!Arrays.stream(addresses).allMatch(addressAllowed)) {
      throw new AddressRefusedException("Host is not a public address: " + host);
    }
  }

  private static boolean isHttp(URI uri) {
    return "https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme());
  }

  private static URI redirectTarget(HttpResponse<String> response) {
    String location = response.headers().firstValue("Location").orElse(null);
    if (location == null || !REDIRECT_STATUS.contains(response.statusCode())) {
      return null;
    }
    URI target = response.uri().resolve(location);
    boolean downgrade = "https".equalsIgnoreCase(response.uri().getScheme())
        && "http".equalsIgnoreCase(target.getScheme());
    return downgrade ? null : target;
  }

  private static HttpRequest redirected(HttpRequest request, URI target, int status, String... secrets) {
    boolean sameHost = isSameHost(request.uri(), target);
    HttpRequest.Builder builder = HttpRequest.newBuilder(request,
        (_, value) -> sameHost
            || Arrays.stream(secrets).filter(Objects::nonNull).noneMatch(secret -> value.contains(secret)))
        .uri(target);
    if (!REDIRECT_KEEPS_METHOD.contains(status)) {
      builder.GET();
    }
    return builder.build();
  }

  /**
   * Tells whether two URLs name the same host. A URL without a host, such as the mere scheme, matches none.
   */
  static boolean isSameHost(URI first, URI second) {
    return first.getHost() != null && second.getHost() != null
        && first.getHost().toLowerCase(Locale.ROOT).equals(second.getHost().toLowerCase(Locale.ROOT));
  }

  /**
   * Passes a response on until it exceeds the maximum size, then cancels the transfer. The limiting subscriber of the
   * JDK reports the excess as an unspecific {@link IOException}, which looks like a failed connection.
   */
  private static final class LimitedBody implements HttpResponse.BodySubscriber<String> {
    private final HttpResponse.BodySubscriber<String> text;
    private final long maxBytes;
    private Flow.Subscription subscription;
    private long bytes;
    private boolean ended;

    LimitedBody(HttpResponse.BodySubscriber<String> text, long maxBytes) {
      this.text = text;
      this.maxBytes = maxBytes;
    }

    @Override
    public CompletionStage<String> getBody() {
      return text.getBody();
    }

    @Override
    public void onSubscribe(Flow.Subscription newSubscription) {
      subscription = newSubscription;
      text.onSubscribe(newSubscription);
    }

    @Override
    public void onNext(List<ByteBuffer> item) {
      if (ended) {
        return;
      }
      bytes += item.stream().mapToLong(ByteBuffer::remaining).sum();
      if (bytes > maxBytes) {
        subscription.cancel();
        onError(new BodyTooLargeException(maxBytes));
      } else {
        text.onNext(item);
      }
    }

    @Override
    public void onError(Throwable throwable) {
      if (!ended) {
        ended = true;
        text.onError(throwable);
      }
    }

    @Override
    public void onComplete() {
      if (!ended) {
        ended = true;
        text.onComplete();
      }
    }
  }
}
