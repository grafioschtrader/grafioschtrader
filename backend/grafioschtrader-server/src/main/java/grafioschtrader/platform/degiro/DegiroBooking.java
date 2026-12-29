package grafioschtrader.platform.degiro;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import grafioschtrader.platformimport.ImportProperties;
import grafioschtrader.platformimport.csv.CsvBookingKind;

/**
 * Lines of an account statement that belong together and what they result in: one position, the two positions of a
 * transfer, a position the user has to record, or nothing.
 *
 * @param kind       kind of booking, null for an unknown text
 * @param lead       line that gives time, product and line number
 * @param rows       all lines, oldest first
 * @param properties input of the position; withdrawal and deposit for {@link CsvBookingKind#FX}; empty otherwise
 * @param messageKey NLS key of the reason when the user has to record the booking, else null
 * @param messageArg argument of the reason
 */
record DegiroBooking(CsvBookingKind kind, DegiroAccountRow lead, List<DegiroAccountRow> rows,
    List<ImportProperties> properties, String messageKey, String messageArg) {

  static DegiroBooking of(CsvBookingKind kind, DegiroAccountRow lead, List<DegiroAccountRow> rows,
      List<ImportProperties> properties) {
    return new DegiroBooking(kind, lead, rows, properties, null, null);
  }

  /** Lines that cancel each other out. */
  static DegiroBooking dropped(CsvBookingKind kind, List<DegiroAccountRow> rows) {
    return new DegiroBooking(kind, rows.getFirst(), rows, List.of(), null, null);
  }

  static DegiroBooking failed(CsvBookingKind kind, DegiroAccountRow lead, List<DegiroAccountRow> rows,
      String messageKey, String messageArg) {
    return new DegiroBooking(kind, lead, rows, List.of(), messageKey, messageArg);
  }

  static DegiroBooking failed(DegiroAccountRow row, String messageKey) {
    return failed(row.kind(), row, List.of(row), messageKey, row.text());
  }

  boolean isFailed() {
    return messageKey != null;
  }

  /**
   * The amount the user has to account for.
   *
   * @return currency and signed cents when the lines changed the balance of exactly one currency; the unknown or zero
   *         amount of a single line is left out
   */
  Map.Entry<String, Long> openAmount() {
    Map<String, Long> sums = rows.stream().filter(r -> r.amount() != null)
        .collect(Collectors.groupingBy(DegiroAccountRow::currency, TreeMap::new,
            Collectors.summingLong(DegiroAccountRow::amount)));
    sums.values().removeAll(Collections.singleton(0L));
    return sums.size() == 1 ? sums.entrySet().iterator().next() : null;
  }
}
