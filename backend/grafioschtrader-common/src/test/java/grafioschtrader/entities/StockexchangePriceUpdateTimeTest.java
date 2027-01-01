package grafioschtrader.entities;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The prices of an exchange are requested three hours after each close from Monday to Friday. 2027-01-04 is a Monday.
 */
class StockexchangePriceUpdateTimeTest {

  @ParameterizedTest(name = "{0} closing at {1}, seen at {2}: last close {3}, next update {4}")
  @CsvSource({
      // Winter time in Zurich, one minute before and exactly at the end of the waiting time
      "Europe/Zurich, 17:40, 2027-01-05T19:39:00Z, 2027-01-04T17:40, 2027-01-05T19:40:00Z",
      "Europe/Zurich, 17:40, 2027-01-05T19:40:00Z, 2027-01-05T17:40, 2027-01-06T19:40:00Z",
      // The New York close of Friday is due on Saturday in UTC, the next one after the weekend
      "America/New_York, 20:00, 2027-01-09T03:59:00Z, 2027-01-07T20:00, 2027-01-09T04:00:00Z",
      "America/New_York, 20:00, 2027-01-09T04:00:00Z, 2027-01-08T20:00, 2027-01-12T04:00:00Z",
      // Due after midnight of the exchange
      "Europe/Berlin, 22:00, 2027-01-05T23:30:00Z, 2027-01-04T22:00, 2027-01-06T00:00:00Z",
      // An exchange that is open around the clock is due every day, not only on Saturday
      "UTC, 23:59, 2027-01-06T02:59:00Z, 2027-01-05T23:59, 2027-01-07T02:59:00Z",
      // The exchange is a day ahead of UTC
      "Pacific/Auckland, 16:45, 2027-01-03T20:00:00Z, 2027-01-01T16:45, 2027-01-04T06:45:00Z",
      "Europe/Zurich, 17:40, 2027-01-10T12:00:00Z, 2027-01-08T17:40, 2027-01-11T19:40:00Z" })
  void closeAndNextUpdate(String timeZone, LocalTime close, Instant now, LocalDateTime lastClose, Instant nextUpdate) {
    Stockexchange stockexchange = stockexchange(timeZone, close);

    assertEquals(lastClose, stockexchange.getLastSettledClose(now));
    assertEquals(nextUpdate, stockexchange.getNextPriceUpdateTime(now));
  }

  @Test
  @DisplayName("An update that ran before the waiting time was over does not count for that close")
  void dueUntilAnUpdateRanLateEnough() {
    Stockexchange stockexchange = stockexchange("Europe/Zurich", LocalTime.of(17, 40));
    Instant now = Instant.parse("2027-01-05T20:00:00Z");

    assertTrue(stockexchange.isPriceUpdateDue(now));
    stockexchange.setLastDirectPriceUpdate(LocalDateTime.ofInstant(now.minusSeconds(3600), ZoneOffset.UTC));
    assertTrue(stockexchange.isPriceUpdateDue(now));
    stockexchange.setLastDirectPriceUpdate(LocalDateTime.ofInstant(now, ZoneOffset.UTC));
    assertFalse(stockexchange.isPriceUpdateDue(now));
    assertFalse(stockexchange.isPriceUpdateDue(Instant.parse("2027-01-06T19:39:00Z")));
    assertTrue(stockexchange.isPriceUpdateDue(Instant.parse("2027-01-06T19:40:00Z")));
  }

  private static Stockexchange stockexchange(String timeZone, LocalTime close) {
    Stockexchange stockexchange = new Stockexchange();
    stockexchange.setTimeZone(timeZone);
    stockexchange.setTimeClose(close);
    return stockexchange;
  }
}
