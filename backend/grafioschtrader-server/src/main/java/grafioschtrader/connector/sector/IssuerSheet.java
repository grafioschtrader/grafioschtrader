package grafioschtrader.connector.sector;

import java.io.IOException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import grafioschtrader.connector.sector.IssuerCompositionConnector.Rejection;
import grafioschtrader.types.SectorOutcome;

/**
 * The worksheet of an issuer file split into the metadata rows above the header, the header and the data rows. The
 * header is located by its column names, so added columns or metadata rows do not break the import.
 *
 * @param metadata rows above the header
 * @param columns  zero-based column per header name, keyed in lower case
 * @param dataRows rows below the header
 */
record IssuerSheet(List<List<String>> metadata, Map<String, Integer> columns, List<List<String>> dataRows) {

  /** Reads the first worksheet and turns exceeded limits and unreadable files into outcomes. */
  static List<List<String>> read(byte[] xlsx, long maxUnzipped, int maxRows) throws Rejection {
    try {
      return XlsxSheetReader.read(xlsx, maxUnzipped, maxRows);
    } catch (XlsxSheetReader.LimitExceededException e) {
      throw new Rejection(SectorOutcome.INSUFFICIENT, e.getMessage());
    } catch (IOException | RuntimeException _) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Unreadable workbook");
    }
  }

  /**
   * @param rows     all rows of the worksheet
   * @param required column names that identify the header row
   * @return the split sheet
   * @throws Rejection when no row carries all required names
   */
  static IssuerSheet locate(List<List<String>> rows, List<String> required) throws Rejection {
    for (int r = 0; r < rows.size(); r++) {
      Map<String, Integer> columns = new HashMap<>();
      List<String> row = rows.get(r);
      for (int c = 0; c < row.size(); c++) {
        String name = row.get(c);
        if (name != null && !name.isBlank()) {
          columns.putIfAbsent(key(name), c);
        }
      }
      if (required.stream().allMatch(name -> columns.containsKey(key(name)))) {
        return new IssuerSheet(rows.subList(0, r), columns, rows.subList(r + 1, rows.size()));
      }
    }
    throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Header not found");
  }

  int column(String name) {
    return columns.get(key(name));
  }

  /** Column of an optional header name, -1 when the file lacks it. */
  int optionalColumn(String name) {
    return columns.getOrDefault(key(name), -1);
  }

  /**
   * The date of a metadata cell starting with {@code As of}, or of the cell next to an {@code As of} or
   * {@code Holdings As Of} label.
   *
   * @return the effective date, null when the file states none
   */
  LocalDate asOfDate() {
    for (List<String> row : metadata) {
      for (int c = 0; c < row.size(); c++) {
        String text = row.get(c);
        String label = text == null ? null : text.strip().toLowerCase(Locale.ROOT);
        if (label == null || !label.startsWith("as of") && !label.startsWith("holdings as of")) {
          continue;
        }
        LocalDate date = XlsxSheetReader.date(text);
        if (date == null && c + 1 < row.size()) {
          date = XlsxSheetReader.date(row.get(c + 1));
        }
        if (date != null) {
          return date;
        }
      }
    }
    return null;
  }

  /** Cell of a row, null beyond the last cell or for an absent column. */
  static String cell(List<String> row, int column) {
    return column >= 0 && column < row.size() ? row.get(column) : null;
  }

  static boolean blank(List<String> row) {
    return row.stream().allMatch(IssuerCompositionConnector::missing);
  }

  private static String key(String name) {
    return name.strip().toLowerCase(Locale.ROOT);
  }
}
