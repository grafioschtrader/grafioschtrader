package grafioschtrader.connector.instrument.test;

import java.text.ParseException;
import java.util.ArrayList;
import java.util.List;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.instrument.swissfunddata.SwissFundDataConnector;
import grafioschtrader.connector.instrument.test.ConnectorTestHelper.SecurityHistoricalDate;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.types.SpecialInvestmentInstruments;

class SwissFundDataConnectorTest extends BaseFeedConnectorCheck {

  private static final String MIGROS_45_V = "Migros Bank (CH) Fonds 45 V";

  @Test
  void getEodSecurityHistoryTest() {
    getEodSecurityHistory(false);
  }

  @Test
  @DisplayName("A security with a number of the former site is served through its ISIN")
  void getEodSecurityHistoryWithFormerNumberTest() throws Exception {
    SecurityHistoricalDate hd = new SecurityHistoricalDate(MIGROS_45_V, "CH0023406561",
        SpecialInvestmentInstruments.MUTUAL_FUND, "79260", null, 1627, "2017-06-30", "2023-12-08");
    List<Historyquote> historyquotes = getIFeedConnector().getEodSecurityHistory(hd.security, hd.from, hd.to);
    Assertions.assertThat(historyquotes).hasSize(hd.expectedRows);
    Assertions.assertThat(historyquotes.getFirst().getDate()).isEqualTo(hd.from);
    Assertions.assertThat(historyquotes.getLast().getDate()).isEqualTo(hd.to);
  }

  @Override
  protected List<SecurityHistoricalDate> getHistoricalSecurities(HistoricalIntra histroricalIntra) {
    List<SecurityHistoricalDate> hisoricalDate = new ArrayList<>();
    try {
      hisoricalDate.add(new SecurityHistoricalDate(MIGROS_45_V, SpecialInvestmentInstruments.MUTUAL_FUND,
          "749bdd22-dd57-4f5f-b9c8-be55e8893b1d", null, "CHF", 1627, "2017-06-30", "2023-12-08"));
      hisoricalDate.add(new SecurityHistoricalDate("Focused SICAV - Global Bond (EUR hedged) F-UKdist",
          SpecialInvestmentInstruments.MUTUAL_FUND, "ef229f4b-fa6d-46a8-96c7-c843909f2925", null, "EUR", 2359,
          "2010-09-28", "2023-12-08"));
    } catch (ParseException pe) {
      pe.printStackTrace();
    }
    return hisoricalDate;
  }

  @Override
  protected IFeedConnector getIFeedConnector() {
    return new SwissFundDataConnector();
  }

}
