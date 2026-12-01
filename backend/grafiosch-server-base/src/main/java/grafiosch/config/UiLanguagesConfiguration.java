package grafiosch.config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;

import grafiosch.common.UiLanguages;
import grafiosch.types.Language;
import jakarta.annotation.PostConstruct;

/**
 * Reads the user interface languages of the application from {@code g.languages} and publishes them through
 * {@link UiLanguages}. Without the property the set is {@code de,en}; an application that offers more languages sets
 * it in its own {@code application.properties} and ships the matching library and application bundles.
 *
 * <p>
 * The default lives in the {@code @Value} fallback and deliberately not in {@code grafiosch-application.properties}:
 * an application imports that file with {@code spring.config.import}, and an imported file takes precedence over the
 * file importing it, so a value there could not be overridden by the application.
 * </p>
 *
 * <p>
 * The context start fails for a set the build cannot serve: without English, with a code that is no {@link Language},
 * or with a language whose {@code i18n/messages_<code>.properties} is missing from the class path. Failing early is
 * deliberate, because a missing bundle would otherwise show English texts to users who chose that language.
 * </p>
 */
@Configuration
public class UiLanguagesConfiguration {

  /** The language every set must contain; {@code messages.properties} is English. */
  static final String MANDATORY_LANGUAGE = "en";

  @Value("${g.languages:de,en}")
  private String languages;

  @PostConstruct
  void initializeUiLanguages() {
    UiLanguages.initialize(parseAndValidate(languages));
  }

  /**
   * Splits and checks the configured codes.
   *
   * @param value comma-separated ISO 639-1 codes, for example {@code de,en,fr}
   * @return the lower-case codes in their configured order, without duplicates
   * @throws IllegalStateException when the set cannot be served by this build
   */
  static List<String> parseAndValidate(String value) {
    List<String> codes = new ArrayList<>();
    for (String raw : Arrays.asList((value == null ? "" : value).split(","))) {
      String code = raw.trim().toLowerCase(Locale.ROOT);
      if (!code.isEmpty() && !codes.contains(code)) {
        codes.add(code);
      }
    }
    if (!codes.contains(MANDATORY_LANGUAGE)) {
      throw new IllegalStateException("g.languages must contain " + MANDATORY_LANGUAGE + ", found: " + value);
    }
    for (String code : codes) {
      if (Arrays.stream(Language.values()).noneMatch(l -> l.getKey().equals(code))) {
        throw new IllegalStateException("g.languages contains " + code + ", which is not a known language");
      }
      String bundle = "i18n/messages_" + code + ".properties";
      if (!MANDATORY_LANGUAGE.equals(code) && !new ClassPathResource(bundle).exists()) {
        throw new IllegalStateException(
            "g.languages contains " + code + ", but " + bundle + " is missing from the class path");
      }
    }
    return List.copyOf(codes);
  }
}
