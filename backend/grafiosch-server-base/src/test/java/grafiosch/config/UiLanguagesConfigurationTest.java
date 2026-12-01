package grafiosch.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The language set decides which bundles a user can be served; a set the build cannot serve must stop the start instead
 * of showing English texts to users who chose another language.
 */
class UiLanguagesConfigurationTest {

  @Test
  @DisplayName("Codes are trimmed, lower-cased and kept in order without duplicates")
  void normalizesCodes() {
    assertThat(UiLanguagesConfiguration.parseAndValidate(" DE, en ,de")).containsExactly("de", "en");
  }

  @Test
  @DisplayName("French is accepted, because the library ships its bundle")
  void acceptsFrench() {
    assertThat(UiLanguagesConfiguration.parseAndValidate("de,en,fr")).containsExactly("de", "en", "fr");
  }

  @Test
  @DisplayName("A set without English is rejected")
  void requiresEnglish() {
    assertThatThrownBy(() -> UiLanguagesConfiguration.parseAndValidate("de")).isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("must contain en");
  }

  @Test
  @DisplayName("A code that is no known language is rejected")
  void rejectsUnknownLanguage() {
    assertThatThrownBy(() -> UiLanguagesConfiguration.parseAndValidate("de,en,xx"))
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("not a known language");
  }

  @Test
  @DisplayName("A known language without library bundle is rejected")
  void rejectsLanguageWithoutBundle() {
    assertThatThrownBy(() -> UiLanguagesConfiguration.parseAndValidate("de,en,it"))
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("i18n/messages_it.properties");
  }
}
