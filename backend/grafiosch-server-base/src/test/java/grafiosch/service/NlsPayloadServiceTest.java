package grafiosch.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Locale;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafiosch.config.ExposedResourceBundleMessageSource;
import grafiosch.service.NlsPayloadService.NlsPayload;

/**
 * The text endpoint is public, so the memo of {@link NlsPayloadService} must not grow with the language tags a client
 * invents. Runs against the real library bundle {@code i18n/messages} with the production setting of caching forever.
 */
class NlsPayloadServiceTest {

  private NlsPayloadService service;

  @BeforeEach
  void setUp() {
    ExposedResourceBundleMessageSource messageSource = new ExposedResourceBundleMessageSource();
    messageSource.setBasename("classpath:i18n/messages");
    messageSource.setDefaultEncoding("UTF-8");
    messageSource.setDefaultLocale(Locale.US);
    messageSource.setCacheSeconds(-1);
    service = new NlsPayloadService(messageSource);
  }

  @Test
  @DisplayName("Invented and unsupported language tags are answered with the memoized English document")
  void unknownTagsShareTheEnglishPayload() {
    NlsPayload english = service.getPayload("en");
    for (int i = 0; i < 500; i++) {
      assertThat(service.getPayload("xx-a" + i)).isSameAs(english);
    }
    assertThat(service.getPayload("fr")).isSameAs(english);
    assertThat(service.getPayload("not a tag")).isSameAs(english);
    assertThat(service.getPayload(null)).isSameAs(english);
  }

  @Test
  @DisplayName("A region is ignored and German stays a document of its own")
  void regionReducesToTheLanguage() {
    NlsPayload german = service.getPayload("de");
    assertThat(service.getPayload("de-CH")).isSameAs(german);
    assertThat(service.getPayload("DE")).isSameAs(german);
    assertThat(german.etag()).isNotEqualTo(service.getPayload("en").etag());
  }
}
