package grafioschtrader.connector.sector;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Reads the first worksheet of an XLSX file as rows of cell texts, without a spreadsheet library. Shared strings,
 * inline strings and sparse cells are resolved; a missing cell is null. The decompressed size of the entries is counted
 * while reading and the number of rows is bounded, so an oversized or crafted file stops early instead of filling the
 * memory.
 */
final class XlsxSheetReader {
  private static final String SHARED_STRINGS = "xl/sharedStrings.xml";
  private static final String FIRST_SHEET = "xl/worksheets/sheet1.xml";
  /** A workbook whose single sheet is not numbered 1 still yields its first stored worksheet. */
  private static final Pattern ANY_SHEET = Pattern.compile("xl/worksheets/sheet[0-9]+\\.xml");
  private static final LocalDate EXCEL_EPOCH = LocalDate.of(1899, 12, 30);
  private static final List<DateTimeFormatter> TEXT_DATES = List.of(pattern("d-MMM-yyyy"), pattern("d MMM yyyy"),
      pattern("MMM d, yyyy"), pattern("MMMM d, yyyy"), pattern("d MMMM yyyy"), pattern("yyyy-MM-dd"),
      pattern("MM/dd/yyyy"), pattern("dd.MM.yyyy"));

  private XlsxSheetReader() {
  }

  /** The file exceeds a configured limit; the caller reports it as an insufficient answer. */
  static final class LimitExceededException extends Exception {
    private static final long serialVersionUID = 1L;

    LimitExceededException(String message) {
      super(message);
    }
  }

  /**
   * @param xlsx          the downloaded workbook
   * @param maxUnzipped   largest number of decompressed bytes over all entries read
   * @param maxRows       largest number of worksheet rows
   * @return the rows of the first worksheet, each as a list of cell texts indexed by column
   * @throws LimitExceededException when a limit is exceeded
   * @throws IOException            when the file is no readable XLSX
   */
  static List<List<String>> read(byte[] xlsx, long maxUnzipped, int maxRows) throws LimitExceededException,
      IOException {
    byte[] sharedStrings = null;
    byte[] sheet = null;
    byte[] otherSheet = null;
    long unzipped = 0;
    try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(xlsx))) {
      ZipEntry entry;
      while ((entry = zip.getNextEntry()) != null) {
        String name = entry.getName();
        boolean other = otherSheet == null && ANY_SHEET.matcher(name).matches();
        if (SHARED_STRINGS.equals(name) || FIRST_SHEET.equals(name) || other) {
          byte[] content = readLimited(zip, maxUnzipped - unzipped);
          unzipped += content.length;
          if (SHARED_STRINGS.equals(name)) {
            sharedStrings = content;
          } else if (FIRST_SHEET.equals(name)) {
            sheet = content;
          } else {
            otherSheet = content;
          }
        }
      }
    }
    sheet = sheet == null ? otherSheet : sheet;
    if (sheet == null) {
      throw new IOException("No worksheet");
    }
    try {
      List<String> strings = sharedStrings == null ? List.of() : sharedStrings(sharedStrings);
      return rows(sheet, strings, maxRows);
    } catch (XMLStreamException e) {
      throw new IOException("Malformed worksheet", e);
    }
  }

  /**
   * A date written as English text, for instance {@code 25-Nov-2026} or {@code Nov 25, 2026}, or as an Excel serial
   * number of the 1900 date system.
   *
   * @param value cell text, possibly with a prefix such as {@code As of}
   * @return the date or null when the text holds none
   */
  static LocalDate date(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    String text = value.strip().replaceFirst("(?i)^as\\s+of[:\\s]*", "").strip();
    if (text.matches("[0-9]+(\\.[0-9]+)?")) {
      long days = (long) Double.parseDouble(text);
      return days > 0 && days < 2_958_466 ? EXCEL_EPOCH.plusDays(days) : null;
    }
    for (DateTimeFormatter format : TEXT_DATES) {
      try {
        return LocalDate.parse(text, format);
      } catch (DateTimeParseException _) {
        // Try the next written form.
      }
    }
    return null;
  }

  private static DateTimeFormatter pattern(String pattern) {
    return new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern).toFormatter(Locale.ENGLISH);
  }

  private static byte[] readLimited(InputStream in, long remaining) throws IOException, LimitExceededException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buffer = new byte[8192];
    long total = 0;
    int read;
    while ((read = in.read(buffer)) != -1) {
      total += read;
      if (total > remaining) {
        throw new LimitExceededException("Decompressed workbook too large");
      }
      out.write(buffer, 0, read);
    }
    return out.toByteArray();
  }

  private static XMLStreamReader reader(byte[] xml) throws XMLStreamException {
    XMLInputFactory factory = XMLInputFactory.newFactory();
    factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
    factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
    return factory.createXMLStreamReader(new ByteArrayInputStream(xml));
  }

  /** Each {@code si} element is one string; rich text runs are concatenated, phonetic hints skipped. */
  private static List<String> sharedStrings(byte[] xml) throws XMLStreamException {
    List<String> strings = new ArrayList<>();
    XMLStreamReader xr = reader(xml);
    StringBuilder current = null;
    boolean phonetic = false;
    while (xr.hasNext()) {
      int event = xr.next();
      if (event == XMLStreamReader.START_ELEMENT) {
        switch (xr.getLocalName()) {
        case "si" -> current = new StringBuilder();
        case "rPh" -> phonetic = true;
        case "t" -> {
          String text = xr.getElementText();
          if (current != null && !phonetic) {
            current.append(text);
          }
        }
        default -> {
          // Formatting elements carry no text.
        }
        }
      } else if (event == XMLStreamReader.END_ELEMENT) {
        if ("si".equals(xr.getLocalName()) && current != null) {
          strings.add(current.toString());
          current = null;
        } else if ("rPh".equals(xr.getLocalName())) {
          phonetic = false;
        }
      }
    }
    return strings;
  }

  private static List<List<String>> rows(byte[] xml, List<String> strings, int maxRows)
      throws XMLStreamException, LimitExceededException {
    List<List<String>> rows = new ArrayList<>();
    XMLStreamReader xr = reader(xml);
    List<String> row = null;
    int column = 0;
    String type = null;
    String value = null;
    while (xr.hasNext()) {
      int event = xr.next();
      if (event == XMLStreamReader.START_ELEMENT) {
        switch (xr.getLocalName()) {
        case "row" -> {
          String number = xr.getAttributeValue(null, "r");
          int index = number == null ? rows.size() : Integer.parseInt(number) - 1;
          if (index >= maxRows || rows.size() >= maxRows) {
            throw new LimitExceededException("Too many rows");
          }
          row = new ArrayList<>();
          // Sparse rows: an omitted row is kept as an empty one, so row positions stay those of the sheet.
          while (rows.size() < index) {
            rows.add(List.of());
          }
          rows.add(row);
        }
        case "c" -> {
          String reference = xr.getAttributeValue(null, "r");
          column = reference == null ? (row == null ? 0 : row.size()) : columnIndex(reference);
          type = xr.getAttributeValue(null, "t");
          value = null;
        }
        case "v" -> value = xr.getElementText();
        case "t" -> value = (value == null ? "" : value) + xr.getElementText();
        default -> {
          // Formulas and formatting are ignored; only the cached value counts.
        }
        }
      } else if (event == XMLStreamReader.END_ELEMENT && "c".equals(xr.getLocalName()) && row != null) {
        while (row.size() <= column) {
          row.add(null);
        }
        row.set(column, cellText(type, value, strings));
      }
    }
    return rows;
  }

  private static String cellText(String type, String value, List<String> strings) {
    if (value == null) {
      return null;
    }
    if ("s".equals(type)) {
      int index = Integer.parseInt(value.strip());
      return index >= 0 && index < strings.size() ? strings.get(index) : null;
    }
    return value;
  }

  /** Zero-based column of a cell reference such as {@code AB12}. */
  static int columnIndex(String reference) {
    int column = 0;
    for (int i = 0; i < reference.length() && Character.isLetter(reference.charAt(i)); i++) {
      column = column * 26 + Character.toUpperCase(reference.charAt(i)) - 'A' + 1;
    }
    return column - 1;
  }
}
