package grafiosch.common;

import java.util.List;
import java.util.Locale;

/**
 * The user interface languages an application offers, as ISO 639-1 codes. Every application built on the libraries
 * chooses its set with the property {@code g.languages}; Grafioschtrader keeps the library default {@code de,en},
 * while Graflandlord adds {@code fr}. English is always part of the set, because {@code messages.properties} is English
 * and the fallback of the message source and of the frontend.
 *
 * <p>
 * The holder exists for code without access to the Spring context, such as validators and DTOs. It is initialized once
 * at context start by {@code grafiosch.config.UiLanguagesConfiguration}. While uninitialized it answers with
 * {@code de,en}, so plain unit tests behave like Grafioschtrader.
 * </p>
 */
public final class UiLanguages {

  /** The set answered before initialization; equal to the default of {@code g.languages}. */
  static final List<String> DEFAULT_CODES = List.of("de", "en");

  private static volatile List<String> codes = DEFAULT_CODES;
  private static volatile boolean initialized;

  private UiLanguages() {
  }

  /**
   * Returns the offered languages.
   *
   * @return immutable list of lower-case ISO 639-1 codes in the configured order
   */
  public static List<String> codes() {
    return codes;
  }

  /**
   * Checks whether the language of a code or language tag is offered.
   *
   * @param code a language code or tag such as {@code fr} or {@code fr-CH}; null and blank are never supported
   * @return true when the language part of the code is one of {@link #codes()}, compared case-insensitively
   */
  public static boolean isSupported(String code) {
    if (code == null || code.isBlank()) {
      return false;
    }
    String language = Locale.forLanguageTag(code.trim().replace('_', '-')).getLanguage();
    return codes.contains(language);
  }

  /**
   * Sets the offered languages. Only {@code grafiosch.config.UiLanguagesConfiguration} calls this, once per context
   * start, after it has validated the codes; it is public solely because that class lives in another module. A test JVM
   * may start several contexts, so a repeated call with the same set is accepted; a repeated call with a different set
   * is a configuration error.
   *
   * @param languageCodes validated, lower-case codes that contain {@code en}
   * @throws IllegalStateException when the holder was already initialized with a different set
   */
  public static synchronized void initialize(List<String> languageCodes) {
    List<String> newCodes = List.copyOf(languageCodes);
    if (initialized && !codes.equals(newCodes)) {
      throw new IllegalStateException("UI languages already initialized with " + codes + ", requested " + newCodes);
    }
    codes = newCodes;
    initialized = true;
  }
}
