package grafioschtrader.platformimport.csv;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits CSV text into records as RFC 4180 describes. A quoted field may contain separators, line breaks and doubled
 * quotes, so the text is never split into lines first.
 */
public final class CsvRecords {

  private final String text;
  private final char separator;
  private final boolean dropTrailingEmptyField;
  private final List<CsvRecord> records = new ArrayList<>();
  private final StringBuilder field = new StringBuilder();
  private List<String> fields = new ArrayList<>();
  /** Whether the current record has begun; a line without any character is no record. */
  private boolean started;
  private int line = 1;
  private int recordLine = 1;

  /**
   * One record.
   *
   * @param line   physical line of the text in which the record begins, starting with 1
   * @param fields the fields without quotes
   */
  public record CsvRecord(int line, List<String> fields) {
  }

  private CsvRecords(String text, char separator, boolean dropTrailingEmptyField) {
    this.text = text;
    this.separator = separator;
    this.dropTrailingEmptyField = dropTrailingEmptyField;
  }

  /**
   * Splits a text into records. Empty lines are left out. A quote that is never closed extends its field to the end of
   * the text. A line break inside a field is kept as one LF, whatever the line ends of the file.
   *
   * @param text                   decoded text without byte order mark
   * @param separator              character between two fields
   * @param dropTrailingEmptyField true when a line may end with a separator that starts no further field
   * @return the records in the order of the text
   */
  public static List<CsvRecord> parse(String text, char separator, boolean dropTrailingEmptyField) {
    return new CsvRecords(text, separator, dropTrailingEmptyField).parse();
  }

  private List<CsvRecord> parse() {
    boolean quoted = false;
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      boolean crLf = c == '\r' && isNext(i, '\n');
      if ((c == '\n' || c == '\r') && !crLf) {
        line++;
      }
      if (quoted) {
        if (c == '"' && isNext(i, '"')) {
          field.append(c);
          i++;
        } else if (c == '"') {
          quoted = false;
        } else if (!crLf) {
          field.append(c);
        }
      } else if (c == '"') {
        quoted = true;
        started = true;
      } else if (c == separator) {
        endField();
        started = true;
      } else if (c == '\n' || c == '\r') {
        if (!crLf) {
          endRecord();
        }
      } else {
        field.append(c);
        started = true;
      }
    }
    endRecord();
    return records;
  }

  private boolean isNext(int i, char c) {
    return i + 1 < text.length() && text.charAt(i + 1) == c;
  }

  private void endField() {
    fields.add(field.toString());
    field.setLength(0);
  }

  private void endRecord() {
    if (started) {
      endField();
      if (dropTrailingEmptyField && fields.size() > 1 && fields.getLast().isEmpty()) {
        fields.removeLast();
      }
      records.add(new CsvRecord(recordLine, fields));
      fields = new ArrayList<>();
      started = false;
    }
    recordLine = line;
  }
}
