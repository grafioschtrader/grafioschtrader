package grafioschtrader.connector.instrument.test;

import static org.assertj.core.api.Assertions.assertThat;

import java.text.ParseException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import grafioschtrader.GlobalConstants;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.instrument.ecb.EcbCrossRateConnector;
import grafioschtrader.connector.instrument.ecb.EcbLoader;
import grafioschtrader.connector.instrument.test.ConnectorTestHelper.CurrencyPairHistoricalDate;
import grafioschtrader.repository.EcbExchangeRatesRepository;
import grafioschtrader.test.start.GTforTest;

/**
 * Checks the cross rate calculation of {@link EcbCrossRateConnector}. The connector reads only the table
 * ecb_exchange_rates, which in production is filled by the daily job LoadEcbCurrencyExchangeRatesTask. The test
 * database gets no such rows from its Flyway test data, and the test profile switches off the catch-up of missed daily
 * jobs, so a freshly built grafioschtrader_t has an empty table. The test therefore loads the ECB history itself when
 * the table does not yet reach the youngest date it asks for.
 */
@SpringBootTest(classes = GTforTest.class)
@ActiveProfiles("test")
@TestInstance(Lifecycle.PER_CLASS)
public class EcbCrossRateConnectorTest extends BaseFeedConnectorCheck {

  private static final String TO_DATE = "2025-01-13";

  @Autowired
  private EcbCrossRateConnector ecbCrossRateConnector;

  @Autowired
  private EcbExchangeRatesRepository ecbExchangeRatesRepository;

  @BeforeAll
  void loadEcbRatesWhenMissing() {
    LocalDate requiredDate = LocalDate.parse(TO_DATE);
    LocalDate maxDate = ecbExchangeRatesRepository.getMaxDate();
    if (maxDate == null || maxDate.isBefore(requiredDate)) {
      new EcbLoader().update(ecbExchangeRatesRepository);
      maxDate = ecbExchangeRatesRepository.getMaxDate();
    }
    assertThat(maxDate).as("ECB exchange rates could not be loaded into ecb_exchange_rates, see the log of EcbLoader")
        .isNotNull().isAfterOrEqualTo(requiredDate);
  }

  @Test
  void getEodCurrencyHistoryTest() throws ParseException {
    getEodCurrencyHistory();
  }

  @Override
  protected List<CurrencyPairHistoricalDate> getHistoricalCurrencies() {
    String oldestDate = "2000-01-04";
    String youngFromDate = "2025-01-03";
    String toDate = TO_DATE;

    final List<CurrencyPairHistoricalDate> currencies = new ArrayList<>();
    try {
      currencies.add(new CurrencyPairHistoricalDate("ZAR", "NOK", 7, youngFromDate, toDate));
      currencies.add(
          new CurrencyPairHistoricalDate(GlobalConstants.MC_USD, GlobalConstants.MC_JPY, 7, youngFromDate, toDate));
      currencies.add(new CurrencyPairHistoricalDate("ZAR", "NOK", 6406, oldestDate, toDate));
      currencies.add(new CurrencyPairHistoricalDate(GlobalConstants.MC_EUR, GlobalConstants.MC_CHF, 6400, oldestDate,
          youngFromDate));
      currencies.add(new CurrencyPairHistoricalDate(GlobalConstants.MC_CHF, GlobalConstants.MC_USD, 6400, oldestDate,
          youngFromDate));
      currencies.add(new CurrencyPairHistoricalDate(GlobalConstants.MC_USD, GlobalConstants.MC_CHF, 6400, oldestDate,
          youngFromDate));
      currencies.add(new CurrencyPairHistoricalDate(GlobalConstants.MC_USD, GlobalConstants.MC_JPY, 6400, oldestDate,
          youngFromDate));

    } catch (ParseException pe) {
      pe.printStackTrace();
    }
    return currencies;
  }

  @Override
  protected IFeedConnector getIFeedConnector() {
    return ecbCrossRateConnector;
  }

}
