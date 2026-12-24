package grafioschtrader.connector.instrument.yahoo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Historical prices as the chart endpoint of Yahoo delivered them on 2026-12-24, against the price that was quoted.
 */
class YahooFloatPriceTest {

  @Test
  @DisplayName("The exact value of a 32-bit float becomes the quoted price again")
  void floatBecomesQuotedPrice() {
    assertEquals(730.22, YahooFeedConnectorCOM.fromFloat(730.219970703125));
    assertEquals(84.52, YahooFeedConnectorCOM.fromFloat(84.5199966430664));
    assertEquals(0.9233, YahooFeedConnectorCOM.fromFloat(0.92330002784729));
    assertEquals(7313.68, YahooFeedConnectorCOM.fromFloat(7313.68017578125));
    assertEquals(84.5, YahooFeedConnectorCOM.fromFloat(84.5));
  }

  @Test
  @DisplayName("A price with more precision than a 32-bit float keeps all its digits")
  void preciseValueIsUntouched() {
    assertEquals(737.815, YahooFeedConnectorCOM.fromFloat(737.815));
    assertEquals(98765.43217, YahooFeedConnectorCOM.fromFloat(98765.43217));
  }
}
