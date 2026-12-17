package grafioschtrader.ppimport;

import java.nio.charset.Charset;
import java.time.DateTimeException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import grafioschtrader.platform.GenericTransactionImportCSV;

/**
 * Accept the activities export of Parqet: a CSV file separated by semicolons whose header names at least the activity
 * type, the amount and a date. Columns are matched by name with case ignored, so their order and any additional column
 * do not matter.
 */
@Component
public final class ParqetReader implements ImportFileReader.Reader {
  static final String FORMAT = "Parqet CSV";
  private static final char SEPARATOR = ';';

  @Override
  public boolean accepts(byte[] content) {
    String text = decode(content);
    int end = text.indexOf('\n');
    var header = columns(end < 0 ? text : text.substring(0, end));
    return header.contains("type") && header.contains("amount")
        && (header.contains("date") || header.contains("datetime"));
  }

  @Override
  public ImportDocument read(byte[] content, ImportContext context) {
    try {
      var rows = records(decode(content));
      if (rows.isEmpty())
        throw PpFileReader.invalid("unknown.format");
      var header = rows.getFirst().stream().map(ParqetReader::name).toList();
      List<Map<String, String>> records = new ArrayList<>();
      for (var row : rows.subList(1, rows.size())) {
        if (row.stream().allMatch(String::isBlank))
          continue;
        Map<String, String> record = new LinkedHashMap<>();
        for (int i = 0; i < header.size() && i < row.size(); i++)
          if (!header.get(i).isEmpty())
            record.putIfAbsent(header.get(i), row.get(i).strip());
        records.add(record);
      }
      return new ImportDocument(FORMAT, 0, new ParqetConverter(header.contains("date")).convert(records, context));
    } catch (DateTimeException | NumberFormatException _) {
      throw PpFileReader.invalid("unknown.format");
    }
  }

  private static Set<String> columns(String line) {
    return records(line).stream().findFirst().orElse(List.of()).stream().map(ParqetReader::name)
        .collect(Collectors.toSet());
  }

  private static String name(String column) {
    return column.strip().toLowerCase(Locale.ROOT);
  }

  /**
   * Decode with the charset the content is valid in, without a byte order mark.
   *
   * @param content uploaded bytes
   * @return text of the file
   */
  static String decode(byte[] content) {
    String text = new String(content, Charset.forName(GenericTransactionImportCSV.resolveCharset(content)));
    return text.startsWith("﻿") ? text.substring(1) : text;
  }

  /**
   * Split the text into records as RFC 4180 describes, with a semicolon as separator. A quoted field may contain
   * separators, line breaks and doubled quotes, so the text is never split into lines first.
   *
   * @param text decoded file
   * @return fields per record, without the trailing empty field of a closing separator
   */
  static List<List<String>> records(String text) {
    List<List<String>> result = new ArrayList<>();
    List<String> record = new ArrayList<>();
    var field = new StringBuilder();
    boolean quoted = false, started = false;
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (quoted) {
        // A line break inside a note is kept as one LF, whatever the line ends of the file.
        if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n')
          continue;
        if (c != '"')
          field.append(c);
        else if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
          field.append('"');
          i++;
        } else
          quoted = false;
      } else if (c == '"') {
        quoted = true;
        started = true;
      } else if (c == SEPARATOR) {
        record.add(field.toString());
        field.setLength(0);
        started = true;
      } else if (c == '\n' || c == '\r') {
        if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n')
          i++;
        end(result, record, field, started);
        record = new ArrayList<>();
        started = false;
      } else {
        field.append(c);
        started = true;
      }
    }
    end(result, record, field, started);
    return result;
  }

  private static void end(List<List<String>> result, List<String> record, StringBuilder field, boolean started) {
    if (!started && record.isEmpty())
      return;
    record.add(field.toString());
    field.setLength(0);
    if (record.size() > 1 && record.getLast().isEmpty())
      record.removeLast();
    result.add(record);
  }
}
