package grafioschtrader.connector.instrument.generic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import grafioschtrader.dto.SecurityBaseDataDto;

/**
 * The URL extension rule of a generic connector endpoint: what can be saved and what the security lookup derives.
 */
class GenericUrlExtensionTemplateTest {

  private static SecurityBaseDataDto baseData(String isin, String ticker, String currency, String mic) {
    return new SecurityBaseDataDto("yahoo", "id", isin, currency, mic, "Name", ticker, null, null, null, null, null,
        null, null, null, null, Map.of());
  }

  @Test
  void derivesSwissFundKey() {
    assertTrue(GenericUrlExtensionTemplate.isValid("{valorCH}-393-1"));
    assertEquals(Optional.of("2340656-393-1"),
        GenericUrlExtensionTemplate.apply("{valorCH}-393-1", baseData("CH0023406561", null, "CHF", null)));
  }

  @ParameterizedTest
  @ValueSource(strings = { "", "US0378331005", "CH0023406560", "CH00234065A1", "CH0000000000" })
  void invalidSwissValor(String isin) {
    assertTrue(GenericUrlExtensionTemplate.apply("{valorCH}-393-1", baseData(isin, null, "CHF", null)).isEmpty());
  }

  @Test
  @DisplayName("All four placeholders are replaced with the stripped master data")
  void applyAllPlaceholders() {
    assertEquals(Optional.of("DE000A0S9GB0-XEON-EUR-XMUN"), GenericUrlExtensionTemplate
        .apply("{isin}-{ticker}-{currency}-{mic}", baseData("DE000A0S9GB0", " XEON ", "EUR", "XMUN")));
  }

  @Test
  @DisplayName("Fixed text next to a placeholder is copied: {ticker}.GTX becomes XEON.GTX")
  void applyFixedText() {
    assertEquals(Optional.of("XEON.GTX"),
        GenericUrlExtensionTemplate.apply("{ticker}.GTX", baseData("DE000A0S9GB0", "XEON", "EUR", "XMUN")));
  }

  @Test
  @DisplayName("A missing or blank value of a placeholder in the rule yields no extension")
  void applyMissingValue() {
    assertTrue(
        GenericUrlExtensionTemplate.apply("{ticker}.GTX", baseData("DE000A0S9GB0", null, "EUR", "XMUN")).isEmpty());
    assertTrue(
        GenericUrlExtensionTemplate.apply("{ticker}.GTX", baseData("DE000A0S9GB0", "  ", "EUR", "XMUN")).isEmpty());
    assertEquals(Optional.of("DE000A0S9GB0"),
        GenericUrlExtensionTemplate.apply("{isin}", baseData("DE000A0S9GB0", null, "EUR", "XMUN")),
        "a placeholder the rule does not contain is not required");
  }

  @Test
  @DisplayName("Rules made of known placeholders and allowed characters are valid")
  void validRules() {
    assertTrue(GenericUrlExtensionTemplate.isValid("{isin}"));
    assertTrue(GenericUrlExtensionTemplate.isValid("{ticker}.GTX"));
    assertTrue(GenericUrlExtensionTemplate.isValid("{isin}{currency}4"));
    assertTrue(GenericUrlExtensionTemplate.isValid("x_~:=^-{mic}"));
  }

  @ParameterizedTest
  @ValueSource(strings = { "{name}", "{isin", "isin}", "{{isin}}", "{ticker} ", "{isin}/x", "{isin}?a", "GTX", "{ISIN}",
      "" })
  @DisplayName("Unknown placeholders, unbalanced braces, blanks, URL characters and rules without placeholder fail")
  void invalidRules(String template) {
    assertFalse(GenericUrlExtensionTemplate.isValid(template));
    assertTrue(GenericUrlExtensionTemplate.apply(template, baseData("DE000A0S9GB0", "XEON", "EUR", "XMUN")).isEmpty());
  }
}
