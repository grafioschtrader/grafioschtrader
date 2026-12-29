package grafioschtrader.platform.degiro;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import grafiosch.exceptions.GeneralNotTranslatedWithArgumentsException;
import grafioschtrader.platformimport.csv.CsvBookingKind;
import grafioschtrader.platformimport.csv.CsvRecords.CsvRecord;
import grafioschtrader.platformimport.csv.TemplateConfigurationAndStateCsv;

/**
 * The lines of a DEGIRO account statement, checked against its running balances.
 *
 * <p>
 * The file lists the newest booking first and keeps one balance per currency. The balance proves that no line is
 * missing, and it gives the amount of lines that have none. DEGIRO keeps the balance more precisely than it prints it,
 * so a deviation of one cent is rounding. Statements up to 2020 contain single larger deviations without a line that
 * explains them; they are reported and do not prevent the import.
 * </p>
 *
 * @param rows        the lines, oldest first; lines without an amount that do not change the balance are left out
 * @param unexplained lines whose balance deviates, with the unexplained change as amount
 * @param numbers     number format of the file
 */
record DegiroStatement(List<DegiroAccountRow> rows, List<DegiroAccountRow> unexplained, DegiroNumbers numbers) {

  private static final long ROUNDING_CENTS = 1;

  private static final String DATE = "date";
  private static final String TIME = "time";
  private static final String VALUE_DATE = "valuta";
  private static final String PRODUCT = "sn";
  private static final String ISIN = "isin";
  static final String TEXT = "text";
  private static final String FX = "fx";
  private static final String CURRENCY = "cac";
  private static final String AMOUNT = "ta";
  private static final String BALANCE_CURRENCY = "bac";
  private static final String BALANCE = "bal";
  private static final String ORDER = "order";

  /**
   * Reads the records of a file.
   *
   * @param records     records after the header, newest first
   * @param columnCount number of columns of the header
   * @param template    template with its columns assigned to the header
   * @return the statement
   * @throws GeneralNotTranslatedWithArgumentsException when the structure, the number format or the balances of the
   *                                                    file are not those of a DEGIRO account statement
   */
  static DegiroStatement read(List<CsvRecord> records, int columnCount, TemplateConfigurationAndStateCsv template) {
    List<Line> lines = joinContinuations(records, columnCount, template.getPropertyColumnMapping());
    DegiroNumbers numbers = determineNumberFormat(lines);
    List<DegiroAccountRow> rows = new ArrayList<>();
    for (Line line : lines.reversed()) {
      rows.add(toRow(line, numbers, template));
    }
    return checkBalances(rows, numbers);
  }

  /** The fields of a booking by property name. */
  private record Line(int number, Map<String, String> fields) {
    String get(String property) {
      return fields.get(property);
    }
  }

  /** A long text or order ID may continue in a record that has no other content. */
  private static List<Line> joinContinuations(List<CsvRecord> records, int columnCount, Map<String, Integer> columns) {
    List<Line> lines = new ArrayList<>();
    for (CsvRecord record : records) {
      if (record.fields().size() != columnCount) {
        throw wrongStructure();
      }
      if (record.fields().get(columns.get(ORDER)).contains("\n")) {
        // A quote that is never closed has swallowed the rest of the file
        throw wrongStructure();
      }
      Map<String, String> fields = new HashMap<>();
      columns.forEach((property, column) -> fields.put(property, record.fields().get(column).strip()));
      if (!fields.get(DATE).isEmpty()) {
        lines.add(new Line(record.line(), fields));
      } else if (!fields.values().stream().allMatch(String::isEmpty)) {
        appendContinuation(lines, fields);
      }
    }
    return lines;
  }

  private static void appendContinuation(List<Line> lines, Map<String, String> continuation) {
    boolean onlyTextAndOrder = continuation.entrySet().stream()
        .allMatch(e -> e.getValue().isEmpty() || e.getKey().equals(TEXT) || e.getKey().equals(ORDER));
    if (lines.isEmpty() || !onlyTextAndOrder) {
      throw wrongStructure();
    }
    Map<String, String> fields = lines.getLast().fields();
    fields.merge(TEXT, continuation.get(TEXT), (a, b) -> (a + " " + b).strip());
    fields.merge(ORDER, continuation.get(ORDER), String::concat);
  }

  private static DegiroNumbers determineNumberFormat(List<Line> lines) {
    Character decimalSeparator = null;
    for (Line line : lines) {
      for (String property : List.of(AMOUNT, BALANCE)) {
        String amount = line.get(property);
        if (!amount.isEmpty()) {
          Character c = DegiroNumbers.decimalSeparatorOf(amount);
          if (c == null || decimalSeparator != null && !decimalSeparator.equals(c)) {
            throw wrongNumberFormat(line.number());
          }
          decimalSeparator = c;
        }
      }
    }
    return new DegiroNumbers(decimalSeparator == null ? '.' : decimalSeparator);
  }

  private static DegiroAccountRow toRow(Line line, DegiroNumbers numbers, TemplateConfigurationAndStateCsv template) {
    try {
      DateTimeFormatter dateFormat = DateTimeFormatter.ofPattern(template.getDateFormat());
      LocalDate date = LocalDate.parse(line.get(DATE), dateFormat);
      LocalTime time = LocalTime.parse(line.get(TIME), DateTimeFormatter.ofPattern(template.getTimeFormat()));
      LocalDate valueDate = line.get(VALUE_DATE).isEmpty() ? date : LocalDate.parse(line.get(VALUE_DATE), dateFormat);
      boolean hasAmount = !line.get(AMOUNT).isEmpty();
      String currency = line.get(BALANCE_CURRENCY);
      if (currency.isEmpty() || hasAmount && !currency.equals(line.get(CURRENCY))) {
        throw wrongStructure();
      }
      return new DegiroAccountRow(line.number(), LocalDateTime.of(date, time), valueDate, line.get(PRODUCT),
          line.get(ISIN), line.get(TEXT), line.get(FX).isEmpty() ? null : numbers.number(line.get(FX)), currency,
          hasAmount ? numbers.cents(line.get(AMOUNT)) : null, numbers.cents(line.get(BALANCE)), line.get(ORDER),
          template.getBookingKind(line.get(TEXT)));
    } catch (NumberFormatException _) {
      throw wrongNumberFormat(line.number());
    } catch (DateTimeException _) {
      throw wrongStructure();
    }
  }

  /**
   * Follows the balance of every currency from the oldest line on. A reordered or edited file breaks at almost every
   * line and is rejected; a few deviations are reported.
   */
  private static DegiroStatement checkBalances(List<DegiroAccountRow> oldestFirst, DegiroNumbers numbers) {
    Map<String, Long> balances = new HashMap<>();
    List<DegiroAccountRow> rows = new ArrayList<>();
    List<DegiroAccountRow> unexplained = new ArrayList<>();
    int explained = 0;
    for (DegiroAccountRow row : oldestFirst) {
      Long before = balances.put(row.currency(), row.balance());
      if (row.amount() == null) {
        DegiroAccountRow completed = completeAmount(row, before == null ? null : row.balance() - before);
        if (completed != null) {
          rows.add(completed);
        }
        continue;
      }
      rows.add(row);
      if (before != null) {
        long rest = row.balance() - before - row.amount();
        if (Math.abs(rest) <= ROUNDING_CENTS) {
          explained++;
        } else {
          unexplained.add(row.withAmount(rest));
        }
      }
    }
    if (unexplained.size() > explained) {
      throw new GeneralNotTranslatedWithArgumentsException("gt.import.degiro.balance", new Object[] {
          String.valueOf(unexplained.stream().mapToInt(DegiroAccountRow::line).min().getAsInt()) });
    }
    return new DegiroStatement(rows, unexplained, numbers);
  }

  /**
   * Gives a line without amount the change of the balance as amount.
   *
   * @param row    line without amount
   * @param change change of the balance, null for the oldest line of a currency
   * @return the completed line; null when nothing was booked and the line does not matter to the user
   */
  private static DegiroAccountRow completeAmount(DegiroAccountRow row, Long change) {
    if (row.kind() == CsvBookingKind.SWEEP) {
      return row.withAmount(change);
    }
    if (change != null && Math.abs(change) > ROUNDING_CENTS) {
      return row.withAmount(change);
    }
    // A trade, a corporate action or an unknown text must be seen by the user, even when no money moved
    boolean report = row.kind() == null || row.kind() == CsvBookingKind.MANUAL || row.isTrade();
    return report ? row.withAmount(0L) : null;
  }

  private static GeneralNotTranslatedWithArgumentsException wrongStructure() {
    return new GeneralNotTranslatedWithArgumentsException("gt.import.column.missmatch", null);
  }

  private static GeneralNotTranslatedWithArgumentsException wrongNumberFormat(int line) {
    return new GeneralNotTranslatedWithArgumentsException("gt.import.degiro.number.format",
        new Object[] { String.valueOf(line) });
  }
}
