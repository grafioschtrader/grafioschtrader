package grafioschtrader.connector.instrument.test;

import java.text.ParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import grafioschtrader.GlobalConstants;
import grafioschtrader.GrafioschtraderApplication;
import grafioschtrader.connector.instrument.fxubc.FxUbcFeedConnector;
import grafioschtrader.connector.instrument.test.ConnectorTestHelper.CurrencyPairHistoricalDate;
import grafioschtrader.entities.Historyquote;

/**
 * This test can often fail, because the provider may be to busy.
 *
 * The provider sends a wrong intermediate certificate. On a JDK whose truststore has no imported certificate for it,
 * the test passes only because the server's issuer is downloaded as the application does at startup. Java reads that
 * setting once, so run this class on its own:
 * {@code mvn test -pl grafioschtrader-server -Dtest=FxUbcFeedConnectorTest}.
 */
class FxUbcFeedConnectorTest {

  @BeforeAll
  static void enableCaIssuerDownload() {
    GrafioschtraderApplication.enableCaIssuerDownload();
  }

  private FxUbcFeedConnector fxUbcFeedConnector = new FxUbcFeedConnector();

  @Test
  void getEodCurrencyHistoryTest() throws ParseException {
    String oldestDate = "2000-01-04";
    String youngFromDate = "2023-09-18";
    String toDate = "2023-09-29";

    final List<CurrencyPairHistoricalDate> currencies = new ArrayList<>();
    currencies.add(new CurrencyPairHistoricalDate("ZAR", "NOK", 10, youngFromDate, toDate));
    currencies
        .add(new CurrencyPairHistoricalDate(GlobalConstants.MC_USD, GlobalConstants.MC_JPY, 10, youngFromDate, toDate));
    currencies.add(new CurrencyPairHistoricalDate("ZAR", "NOK", 5945, oldestDate, "2023-09-29"));
    currencies.add(
        new CurrencyPairHistoricalDate(GlobalConstants.MC_EUR, GlobalConstants.MC_CHF, 5946, oldestDate, "2023-09-29"));
    currencies.add(
        new CurrencyPairHistoricalDate(GlobalConstants.MC_USD, GlobalConstants.MC_CHF, 5946, oldestDate, "2023-09-29"));
    currencies.add(
        new CurrencyPairHistoricalDate(GlobalConstants.MC_USD, GlobalConstants.MC_JPY, 5946, oldestDate, "2023-09-29"));

    currencies.parallelStream().forEach(cphd -> {
      List<Historyquote> historyquotes = new ArrayList<>();
      try {
        historyquotes = fxUbcFeedConnector.getEodCurrencyHistory(cphd.currencypair, cphd.from, cphd.to);
        Collections.sort(historyquotes, Comparator.comparing(Historyquote::getDate));
      } catch (Exception e) {
        e.printStackTrace();
      }
      Assertions.assertThat(historyquotes.size()).isEqualTo(cphd.expectedRows);
      Assertions.assertThat(historyquotes.get(0).getDate()).isEqualTo(cphd.from);
      Assertions.assertThat(historyquotes.get(historyquotes.size() - 1).getDate()).isEqualTo(cphd.to);
      ConnectorTestHelper.checkHistoryquoteUniqueDate(cphd.currencypair.getName(), historyquotes);
    });
  }

}
