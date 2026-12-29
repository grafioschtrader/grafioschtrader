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
import grafioschtrader.platformimport.csv.CsvRecords;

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
   * Split the text into records with a semicolon as separator.
   *
   * @param text decoded file
   * @return fields per record, without the trailing empty field of a closing separator
   */
  static List<List<String>> records(String text) {
    return CsvRecords.parse(text, SEPARATOR, true).stream().map(CsvRecords.CsvRecord::fields).toList();
  }
}
