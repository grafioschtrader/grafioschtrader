package grafiosch.service;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Properties;
import java.util.SortedMap;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.commons.codec.digest.DigestUtils;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import grafiosch.BaseConstants;
import grafiosch.config.ExposedResourceBundleMessageSource;
import grafiosch.nls.NlsPayloadBuilder;

/**
 * Builds and caches the JSON document of translated texts that the client loads before it renders anything.
 *
 * <p>
 * The document is a pure function of the merged message bundles, so it is memoized per language together with its
 * {@code ETag}. Without the memo every request would re-map and re-hash roughly two thousand entries.
 * </p>
 *
 * <p>
 * The requested language is first reduced to one of {@link BaseConstants#G_LANGUAGE_CODES}; any other tag is answered
 * with English. The endpoint delivering this document is reachable without authentication, so the memo must be keyed by
 * that bounded set: keyed by the raw tag, every invented tag such as {@code xx-a1} would add a document of several
 * hundred kilobytes that is never released.
 * </p>
 */
@Service
public class NlsPayloadService {

  /** Language answered for every tag outside {@link BaseConstants#G_LANGUAGE_CODES}. */
  static final String FALLBACK_LANGUAGE = "en";

  private final Map<String, NlsPayload> payloadByLanguage = new ConcurrentHashMap<>();
  private final ObjectMapper objectMapper = new ObjectMapper();
  private final MessageSource messages;

  public NlsPayloadService(MessageSource messages) {
    this.messages = messages;
  }

  /**
   * The rendered texts for one locale together with a validator for conditional requests.
   *
   * @param json the JSON document delivered to the client
   * @param etag a strong validator derived from {@code json}
   */
  public record NlsPayload(String json, String etag) {
  }

  /**
   * Returns the texts for a language, building them on first use.
   *
   * @param language a language tag such as {@code en}, {@code de} or {@code de-CH}; a tag whose language is not
   *                 supported, a malformed tag and {@code null} are answered with English
   * @return the memoized payload for the supported language the tag reduces to
   */
  public NlsPayload getPayload(String language) {
    String supportedLanguage = toSupportedLanguage(language);
    if (!((ExposedResourceBundleMessageSource) messages).isCachingForever()) {
      // A finite cache interval means texts are expected to change while the server runs, which is a development
      // setting. Memoizing here would defeat it: the message source would re-read the edited file and this service
      // would keep answering from its own copy.
      return buildPayload(supportedLanguage);
    }
    return payloadByLanguage.computeIfAbsent(supportedLanguage, this::buildPayload);
  }

  /**
   * Reduces a language tag to its language part when that language is supported.
   *
   * @param languageTag the tag sent by the client, possibly with a region or malformed
   * @return a member of {@link BaseConstants#G_LANGUAGE_CODES}, or {@link #FALLBACK_LANGUAGE}
   */
  static String toSupportedLanguage(String languageTag) {
    String language = languageTag == null ? "" : Locale.forLanguageTag(languageTag).getLanguage();
    return BaseConstants.G_LANGUAGE_CODES.contains(language) ? language : FALLBACK_LANGUAGE;
  }

  /**
   * Discards the memoized payloads, so the next request rebuilds them. Used together with a message source cache clear
   * when texts are edited while the server keeps running.
   */
  public void evict() {
    payloadByLanguage.clear();
  }

  private NlsPayload buildPayload(String language) {
    Locale locale = Locale.forLanguageTag(language);
    Properties properties = ((ExposedResourceBundleMessageSource) messages).getMessages(locale);
    Map<String, String> rawEntries = new HashMap<>();
    for (Entry<Object, Object> entry : properties.entrySet()) {
      rawEntries.put(entry.getKey().toString(), entry.getValue() == null ? null : entry.getValue().toString());
    }
    // A SortedMap, serialized by Jackson: the order has to be deterministic because it decides the ETag and because
    // the migration diffs this document against a baseline.
    SortedMap<String, Object> payload = NlsPayloadBuilder.build(rawEntries);
    try {
      String json = objectMapper.writeValueAsString(payload);
      return new NlsPayload(json, DigestUtils.md5Hex(json));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Cannot serialize the NLS payload for locale " + locale, e);
    }
  }
}
