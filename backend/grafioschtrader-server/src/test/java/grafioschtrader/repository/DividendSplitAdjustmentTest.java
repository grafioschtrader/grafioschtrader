package grafioschtrader.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.instrument.divvydiary.DivvyDiaryConnector;
import grafioschtrader.connector.instrument.eodhistoricaldata.EodHistoricalDataConnector;
import grafioschtrader.entities.Dividend;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.types.CreateType;

/**
 * Amount as paid and split-adjusted amount of real dividends. The delivered amounts were read from DivvyDiary in
 * December 2026, the expected ones are the published distributions.
 */
class DividendSplitAdjustmentTest {

  private final IFeedConnector divvyDiary = new DivvyDiaryConnector();

  @Test
  @DisplayName("DivvyDiary delivers the dividends of a split instrument already adjusted")
  void deliveredAmountIsAdjusted() {
    // NVIDIA paid 0.16 USD before the splits 4:1 and 10:1, and 0.04 USD between them
    var splits = List.of(split("2021-07-20", 1, 4), split("2024-06-10", 1, 10));
    var dividends = List.of(adjusted("2021-06-09", 0.004), adjusted("2024-03-05", 0.004), adjusted("2024-06-11", 0.01));
    DividendSplitsHelper.splitAdjustDividends(splits, dividends, divvyDiary, LocalDate.parse("2024-06-11"));
    assertAmounts(dividends.get(0), 0.16, 0.004);
    assertAmounts(dividends.get(1), 0.04, 0.004);
    assertAmounts(dividends.get(2), 0.01, 0.01);
  }

  @Test
  @DisplayName("DivvyDiary leaves the amounts as paid when no dividend followed the split")
  void splitAfterLastDividend() {
    // AMC paid 0.20 USD and later 0.03 USD, then merged ten shares into one in August 2023
    var dividends = List.of(adjusted("2019-12-06", 0.2), adjusted("2020-03-06", 0.03));
    DividendSplitsHelper.splitAdjustDividends(List.of(split("2023-08-24", 10, 1)), dividends, divvyDiary,
        LocalDate.parse("2020-03-06"));
    assertAmounts(dividends.get(0), 0.2, 2);
    assertAmounts(dividends.get(1), 0.03, 0.3);
  }

  @Test
  @DisplayName("A dividend of the calendar is as paid and does not hide that the delivered ones miss the split")
  void calendarDividendAfterSplit() {
    var calendar = new Dividend(1, LocalDate.parse("2026-12-01"), null, 1.2, 1.2, "USD", CreateType.CONNECTOR_CREATED);
    var dividends = List.of(adjusted("2026-11-02", 0.071), calendar);
    DividendSplitsHelper.splitAdjustDividends(List.of(split("2026-11-19", 2, 1)), dividends, divvyDiary,
        LocalDate.parse("2026-11-02"));
    assertAmounts(dividends.get(0), 0.071, 0.142);
    assertAmounts(calendar, 1.2, 1.2);
  }

  @Test
  @DisplayName("Amounts as paid are converted by GT")
  void deliveredAmountIsAsPaid() {
    var dividend = new Dividend(1, LocalDate.parse("2024-03-05"), null, 0.04, null, "USD",
        CreateType.CONNECTOR_CREATED);
    DividendSplitsHelper.splitAdjustDividends(List.of(split("2024-06-10", 1, 10)), List.of(dividend),
        new EodHistoricalDataConnector(), LocalDate.parse("2024-03-05"));
    assertAmounts(dividend, 0.04, 0.004);
  }

  private static void assertAmounts(Dividend dividend, double asPaid, double adjusted) {
    assertThat(dividend.getAmount()).isCloseTo(asPaid, within(1e-9));
    assertThat(dividend.getAmountAdjusted()).isCloseTo(adjusted, within(1e-9));
  }

  private static Dividend adjusted(String exDate, double amount) {
    return new Dividend(1, LocalDate.parse(exDate), null, null, amount, "USD", CreateType.CONNECTOR_CREATED);
  }

  private static Securitysplit split(String date, int from, int to) {
    return new Securitysplit(1, LocalDate.parse(date), from, to, CreateType.CONNECTOR_CREATED);
  }
}
