package grafioschtrader.securityaction.research;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpClient.Redirect;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import grafiosch.entities.ConnectorApiKey;
import grafiosch.repository.ConnectorApiKeyJpaRepository;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Web search of Brave with the key of the installation. */
@Component
public class BraveWebSearch implements SecurityActionWebSearch {

  /** Id of the key in {@link ConnectorApiKey}. */
  public static final String ID_PROVIDER = "brave-search";
  public static final String READABLE_NAME = "Brave Search";

  private static final String ENDPOINT = "https://api.search.brave.com/res/v1/web/search";
  /** Identifiers must not be corrected, and the short texts are passed on without markup. */
  private static final String FIXED_PARAMETERS = "&count=10&country=ALL&result_filter=web&spellcheck=false&text_decorations=false";
  /** The service refuses a longer search text. */
  private static final int MAX_QUERY_LENGTH = 600;
  private static final Duration TIMEOUT = Duration.ofSeconds(20);

  private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
      .followRedirects(Redirect.NEVER).build();

  private final ConnectorApiKeyJpaRepository keys;
  private final ObjectMapper objectMapper;

  public BraveWebSearch(ConnectorApiKeyJpaRepository keys, ObjectMapper objectMapper) {
    this.keys = keys;
    this.objectMapper = objectMapper;
  }

  @Override
  public boolean isConfigured() {
    return keys.existsById(ID_PROVIDER);
  }

  @Override
  public List<Hit> search(String query) throws IOException, InterruptedException {
    String key = keys.findById(ID_PROVIDER).map(ConnectorApiKey::getApiKey)
        .orElseThrow(() -> new IOException("No key for " + READABLE_NAME));
    String text = query.substring(0, Math.min(query.length(), MAX_QUERY_LENGTH));
    HttpRequest request = HttpRequest
        .newBuilder(URI.create(ENDPOINT + "?q=" + URLEncoder.encode(text, StandardCharsets.UTF_8) + FIXED_PARAMETERS))
        .timeout(TIMEOUT).header("Accept", "application/json").header("X-Subscription-Token", key).build();
    HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    if (response.statusCode() != 200) {
      throw new IOException(READABLE_NAME + " answered status " + response.statusCode() + errorCode(response.body()));
    }
    return parse(response.body());
  }

  /** The code the service names for a refusal, such as an invalid key or a used up quota. */
  private String errorCode(String body) {
    try {
      String code = objectMapper.readTree(body).path("error").path("code").asString("");
      return code.isEmpty() ? "" : " (" + code + ")";
    } catch (JacksonException _) {
      return "";
    }
  }

  List<Hit> parse(String body) throws IOException {
    JsonNode results;
    try {
      results = objectMapper.readTree(body).path("web").path("results");
    } catch (JacksonException e) {
      throw new IOException(READABLE_NAME + " gave no readable answer", e);
    }
    List<Hit> hits = new ArrayList<>();
    for (JsonNode result : results) {
      String url = result.path("url").asString("");
      if (!url.isBlank()) {
        hits.add(new Hit(url, result.path("title").asString(""), result.path("description").asString("")));
      }
    }
    return hits;
  }
}
