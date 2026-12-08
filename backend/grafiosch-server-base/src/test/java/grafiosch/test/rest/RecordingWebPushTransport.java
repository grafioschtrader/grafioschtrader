package grafiosch.test.rest;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import grafiosch.webpush.WebPushTransport;

/**
 * Test implementation of {@link WebPushTransport}: it records every request and answers the status a test sets, per
 * endpoint or for all of them. Encryption, VAPID token, allow-list and the handling of the answer stay the production
 * code; only the network call is replaced, so no test ever reaches a real push service.
 *
 * <p>
 * An integration test installs it with
 * {@code @TestBean(methodName = "grafiosch.test.rest.RecordingWebPushTransport#create") WebPushTransport transport},
 * which replaces the HTTP transport in that test's application context and injects the instance into the field.
 * </p>
 */
public class RecordingWebPushTransport implements WebPushTransport {

  /** One request as the push service would have received it. */
  public record Request(URI endpoint, Map<String, String> headers, int bodyLength) {
    /** The value of a request header, null when absent. */
    public String header(String name) {
      return headers.get(name);
    }
  }

  private static final Response ACCEPTED = new Response(201, null, null);

  private final List<Request> requests = new CopyOnWriteArrayList<>();
  private final Map<URI, Response> answers = new ConcurrentHashMap<>();
  private volatile Response defaultAnswer = ACCEPTED;

  /** Factory method for {@code @TestBean}. */
  public static WebPushTransport create() {
    return new RecordingWebPushTransport();
  }

  @Override
  public Response send(URI endpoint, Map<String, String> headers, byte[] body) {
    requests.add(new Request(endpoint, Map.copyOf(headers), body.length));
    return answers.getOrDefault(endpoint, defaultAnswer);
  }

  /** Answers every endpoint without an own answer with this status. */
  public void answerAll(int status) {
    answerAll(status, null);
  }

  /** Answers every endpoint without an own answer with this status and {@code Retry-After} delay. */
  public void answerAll(int status, Duration retryAfter) {
    defaultAnswer = new Response(status, retryAfter, null);
  }

  /** Answers one endpoint with this status. */
  public void answer(String endpoint, int status) {
    answers.put(URI.create(endpoint), new Response(status, null, null));
  }

  /** The requests recorded since the last {@link #reset()}, in order. */
  public List<Request> requests() {
    return List.copyOf(requests);
  }

  /** The recorded requests to one endpoint. */
  public List<Request> requestsTo(String endpoint) {
    URI uri = URI.create(endpoint);
    return requests.stream().filter(r -> r.endpoint().equals(uri)).toList();
  }

  /** The recorded requests to any of the endpoints. */
  public List<Request> requestsTo(List<String> endpoints) {
    List<URI> uris = endpoints.stream().map(URI::create).toList();
    return requests.stream().filter(r -> uris.contains(r.endpoint())).toList();
  }

  /** Forgets the recorded requests and every answer; all endpoints answer {@code 201} again. */
  public void reset() {
    requests.clear();
    answers.clear();
    defaultAnswer = ACCEPTED;
  }
}
