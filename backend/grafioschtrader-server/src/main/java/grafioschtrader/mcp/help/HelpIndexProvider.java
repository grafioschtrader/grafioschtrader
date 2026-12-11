package grafioschtrader.mcp.help;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;

import grafioschtrader.udffill.http.UDFFillHttp;
import grafioschtrader.udffill.http.UDFFillHttp.FetchResult;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Loads the documentation index of a language from the published user manual and keeps it in memory. Nothing is loaded
 * before an assistant asks for help, so an instance whose users connect no assistant never calls the manual.
 *
 * <p>
 * A failed load keeps the index loaded before and is not repeated for {@link #RETRY_AFTER}, so an instance without
 * access to the manual does not wait for the timeout on every call.
 * </p>
 */
@Component
@ConditionalOnProperty(prefix = "gt.use", name = "mcp", havingValue = "true")
public class HelpIndexProvider {

  private static final Logger log = LoggerFactory.getLogger(HelpIndexProvider.class);

  private static final Duration RELOAD_AFTER = Duration.ofHours(24);
  private static final Duration RETRY_AFTER = Duration.ofMinutes(10);
  /** The index of a language has about 3 MB. */
  private static final int MAX_BODY_BYTES = 8 * 1024 * 1024;

  private static final JsonMapper JSON_MAPPER = JsonMapper.builder()
      .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

  private final UDFFillHttp udfFillHttp;
  private final ResourceLoader resourceLoader;
  private final String urlTemplate;
  private final Map<String, Slot> slots = new ConcurrentHashMap<>();

  /** The index of one language; guarded by its own monitor, so concurrent calls share one load. */
  private static final class Slot {
    private HelpSearchIndex index;
    private Instant nextLoad = Instant.MIN;
  }

  /**
   * @param urlTemplate {@code gt.mcp.help.index.url} with the placeholder <code>{language}</code>; https, or classpath
   *                    in a test; empty when the instance offers no help tools
   */
  public HelpIndexProvider(UDFFillHttp udfFillHttp, ResourceLoader resourceLoader,
      @Value("${gt.mcp.help.index.url:}") String urlTemplate) {
    this.udfFillHttp = udfFillHttp;
    this.resourceLoader = resourceLoader;
    this.urlTemplate = urlTemplate.strip();
  }

  /** Tells whether this instance has an address to load the documentation from. */
  public boolean isConfigured() {
    return !urlTemplate.isEmpty();
  }

  /**
   * The index of a language, loaded or reloaded when it is due.
   *
   * @param language {@code de} or {@code en}
   * @return the index, empty when it could never be loaded
   */
  public Optional<HelpSearchIndex> get(String language) {
    Slot slot = slots.computeIfAbsent(language, _ -> new Slot());
    synchronized (slot) {
      if (!Instant.now().isBefore(slot.nextLoad)) {
        String url = urlTemplate.replace("{language}", language);
        try {
          slot.index = load(language, url);
          slot.nextLoad = Instant.now().plus(RELOAD_AFTER);
        } catch (Exception e) {
          slot.nextLoad = Instant.now().plus(RETRY_AFTER);
          log.warn("The documentation index {} could not be loaded: {}", url, e.getMessage());
        }
      }
      return Optional.ofNullable(slot.index);
    }
  }

  private HelpSearchIndex load(String language, String url) throws Exception {
    HelpIndexDocument document = JSON_MAPPER.readValue(read(url), HelpIndexDocument.class);
    if (document.schemaVersion() != HelpIndexDocument.SCHEMA_VERSION) {
      throw new IllegalStateException("schema version " + document.schemaVersion() + " is not supported");
    }
    if (document.pages() == null || document.pages().isEmpty()) {
      throw new IllegalStateException("it holds no page");
    }
    return new HelpSearchIndex(language, document);
  }

  private String read(String url) throws Exception {
    if (url.startsWith(ResourceLoader.CLASSPATH_URL_PREFIX)) {
      return resourceLoader.getResource(url).getContentAsString(StandardCharsets.UTF_8);
    }
    FetchResult result = udfFillHttp.fetch(url, MAX_BODY_BYTES);
    if (!result.isSuccess()) {
      throw new IllegalStateException("status " + result.status());
    }
    return result.body();
  }
}
