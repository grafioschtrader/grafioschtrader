package grafioschtrader.entities;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import tools.jackson.databind.json.JsonMapper;

/** The dialogs send a connector or URL extension the user has cleared as an empty string. */
class ClearedConnectorFieldsTest {

  private static final List<String> URL_EXTENSIONS = List.of("urlHistoryExtend", "urlIntraExtend", "urlDividendExtend",
      "urlSplitExtend");

  private final JsonMapper mapper = JsonMapper.builder().build();

  @ParameterizedTest
  @ValueSource(strings = { "", "  " })
  @DisplayName("Cleared connector fields of a security are stored as absent and pass the validation")
  void clearedFieldsOfSecurity(String cleared) {
    Security security = mapper.readValue("""
        {"idConnectorHistory":"%1$s","urlHistoryExtend":"%1$s","idConnectorIntra":"%1$s","urlIntraExtend":"%1$s",
        "idConnectorDividend":"%1$s","urlDividendExtend":"%1$s","idConnectorSplit":"%1$s","urlSplitExtend":"%1$s"}"""
        .formatted(cleared), Security.class);

    assertNull(security.getIdConnectorHistory());
    assertNull(security.getUrlHistoryExtend());
    assertNull(security.getIdConnectorIntra());
    assertNull(security.getUrlIntraExtend());
    assertNull(security.getIdConnectorDividend());
    assertNull(security.getUrlDividendExtend());
    assertNull(security.getIdConnectorSplit());
    assertNull(security.getUrlSplitExtend());
    try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
      Validator validator = factory.getValidator();
      URL_EXTENSIONS.forEach(field -> assertTrue(validator.validateProperty(security, field).isEmpty(), field));
    }
  }

  @Test
  @DisplayName("Cleared URL extensions of a currency pair are stored as absent, entered ones unchanged")
  void clearedFieldsOfCurrencypair() {
    Currencypair pair = mapper.readValue("{\"urlHistoryExtend\":\"\",\"urlIntraExtend\":\"EURUSD=X\"}",
        Currencypair.class);

    assertNull(pair.getUrlHistoryExtend());
    assertEquals("EURUSD=X", pair.getUrlIntraExtend());
  }
}
