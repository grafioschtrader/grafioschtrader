package grafioschtrader.connector.instrument.generic;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * A data provider on this computer. The test decides on the answer from the request, so that it can depend on the
 * requested dates; every request is recorded.
 */
public final class ProviderServer implements AutoCloseable {

  /** An answer: status, media type, body and the pause after each of its first ten bytes. */
  record Answer(int status, String contentType, String body, long pauseMillis) {
    static Answer json(String body) {
      return new Answer(200, "application/json", body, 0);
    }

    static Answer status(int status, String body) {
      return new Answer(status, "text/html", body, 0);
    }

    static Answer dripping(String body, long pauseMillis) {
      return new Answer(200, "application/json", body, pauseMillis);
    }
  }

  private final HttpServer server;
  private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
  private final List<HttpExchange> requests = new CopyOnWriteArrayList<>();
  private volatile Function<URI, Answer> answers;

  public ProviderServer() {
    try {
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    server.setExecutor(executor);
    server.createContext("/", exchange -> {
      requests.add(exchange);
      Answer answer = answers.apply(exchange.getRequestURI());
      byte[] body = answer.body().getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", answer.contentType());
      exchange.sendResponseHeaders(answer.status(), body.length == 0 ? -1 : body.length);
      try (OutputStream out = exchange.getResponseBody()) {
        int position = 0;
        while (answer.pauseMillis() > 0 && position < Math.min(10, body.length)) {
          out.write(body, position++, 1);
          out.flush();
          Thread.sleep(answer.pauseMillis());
        }
        out.write(body, position, body.length - position);
      } catch (InterruptedException _) {
        Thread.currentThread().interrupt();
      }
    });
    server.start();
  }

  ProviderServer answer(Function<URI, Answer> newAnswers) {
    answers = newAnswers;
    return this;
  }

  public ProviderServer answerJson(String body) {
    return answer(_ -> Answer.json(body));
  }

  public String baseUrl() {
    return "http://127.0.0.1:" + server.getAddress().getPort() + "/";
  }

  /** Path and query of every request received so far. */
  public List<String> requested() {
    return requests.stream().map(exchange -> exchange.getRequestURI().toString()).toList();
  }

  /** The values of a header of the last request. */
  List<String> lastHeader(String name) {
    return requests.getLast().getRequestHeaders().getOrDefault(name, List.of());
  }

  @Override
  public void close() {
    server.stop(0);
    executor.shutdownNow();
  }
}
