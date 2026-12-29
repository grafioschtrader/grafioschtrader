package grafioschtrader.platform.degiro;

import java.time.LocalDate;
import java.time.LocalDateTime;

import grafioschtrader.platformimport.csv.CsvBookingKind;

/**
 * One booking line of a DEGIRO account statement. Amounts are whole cents, because comparing balances as floating point
 * numbers fails for deviations of exactly one cent.
 *
 * @param line      line in the file
 * @param time      booking time, exact to the minute
 * @param valueDate value date
 * @param product   name of the product, may be empty
 * @param isin      content of the ISIN column, which DEGIRO also uses for other identifiers; may be empty
 * @param text      booking text
 * @param fx        exchange rate printed on one of the two lines of a currency exchange, else null
 * @param currency  currency of the amount
 * @param amount    signed amount in cents, null when it is unknown
 * @param balance   balance after the booking in cents
 * @param order     order ID, may be empty
 * @param kind      kind of booking, null when the template does not know the text
 */
record DegiroAccountRow(int line, LocalDateTime time, LocalDate valueDate, String product, String isin, String text,
    Double fx, String currency, Long amount, long balance, String order, CsvBookingKind kind) {

  DegiroAccountRow withAmount(Long newAmount) {
    return new DegiroAccountRow(line, time, valueDate, product, isin, text, fx, currency, newAmount, balance, order,
        kind);
  }

  boolean isTrade() {
    return kind == CsvBookingKind.BUY || kind == CsvBookingKind.SELL;
  }
}
