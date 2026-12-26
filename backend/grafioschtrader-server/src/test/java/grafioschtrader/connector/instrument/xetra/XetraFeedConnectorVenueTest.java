package grafioschtrader.connector.instrument.xetra;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import grafioschtrader.entities.Security;
import grafioschtrader.entities.Stockexchange;

/** The venue whose prices a security receives when its stock exchange and the one of the connector differ. */
class XetraFeedConnectorVenueTest {

  @ParameterizedTest(name = "{0} at {1} receives the prices of {2}")
  @CsvSource({ "DE0006969603, XETR, XETR", "DE0006969603, XFRA, XFRA", "XETR:DE0006969603, HAMA, XETR",
      "XFRA:DE0006969603, XETR, XFRA", "ARIVA:DE0006969603, XETR, XETR" })
  void intradayVenue(String urlExtend, String micOfSecurity, String micOfPrices) {
    Stockexchange stockexchange = new Stockexchange();
    stockexchange.setMic(micOfSecurity);
    Security security = new Security();
    security.setStockexchange(stockexchange);
    security.setUrlIntraExtend(urlExtend);

    assertThat(new XetraFeedConnector().getSecurityIntradayDownloadLink(security))
        .endsWith("?isin=DE0006969603&mic=" + micOfPrices);
  }
}
