package grafioschtrader.platform;

import java.io.BufferedReader;
import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import grafiosch.common.ValueFormatConverter;
import grafioschtrader.platformimport.ImportProperties;
import grafioschtrader.platformimport.TemplateConfiguration;
import grafioschtrader.platformimport.csv.TemplateConfigurationAndStateCsv;

/**
 * Reads the data lines of a CSV file with a template and decides which lines form one transaction. It stores nothing,
 * so that an import and the check of a template read a file in the same way.
 *
 * <p>
 * Lines with the same order number belong together, but only within one uninterrupted day: a platform may use a number
 * again later. Lines without an order number or with one of zeros only stand on their own.
 * </p>
 */
public class CsvTransactionReader {

  private static final Logger log = LoggerFactory.getLogger(CsvTransactionReader.class);

  /** Order value indicating no specific order grouping for individual transactions. */
  public static final String ORDER_NOTHING = "0";

  /** Pattern to match order values that should be treated as individual transactions. */
  private static final Pattern NO_ORDER = Pattern.compile("^" + ORDER_NOTHING + "+$");

  private static final String TRANSACTION_TYPE = "transType";

  private final TemplateConfigurationAndStateCsv template;
  private final Function<String, String[]> splitter;
  private final LineParser parser;

  /** Turns the fields of a line into the properties of a transaction. */
  @FunctionalInterface
  public interface LineParser {
    ParsedLine parse(int lineNumber, String[] values);
  }

  /** Receives what was read, in the order of the file. Line numbers are counted from 1 with the header. */
  public interface Target {
    /** @param rows the lines that form one transaction, or the two sides of a transfer between accounts */
    void transaction(List<ImportProperties> rows);

    /** A line that cannot become a transaction. */
    void failedLine(int lineNumber, ParsedLine line);

    /** A line the template wants to be left out. */
    default void ignoredLine(int lineNumber) {
    }
  }

  /**
   * The result of reading a single line.
   *
   * @param properties          the values, null when one of them could not be read
   * @param lastSuccessProperty the last field that was read
   * @param failedProperty      the field that could not be read, otherwise null
   * @param failedValue         its value, null when it is missing
   * @param errorMessage        what went wrong, null for a line that is only incomplete
   */
  public record ParsedLine(ImportProperties properties, String lastSuccessProperty, String failedProperty,
      String failedValue, String errorMessage) {

    /** Whether the line has values of a transaction. */
    public boolean hasSuccess() {
      return properties != null && !properties.maybeEmpty();
    }

    /** Whether the line has no value at all, like an empty line at the end of a file. */
    public boolean isEmpty() {
      return properties != null && lastSuccessProperty == null;
    }
  }

  /**
   * Creates a reader for a platform with rules of its own.
   *
   * @param template a template that was compared with the header of the file
   * @param splitter separates the fields of a line
   * @param parser   reads the fields of a line
   */
  public CsvTransactionReader(TemplateConfigurationAndStateCsv template, Function<String, String[]> splitter,
      LineParser parser) {
    this.template = template;
    this.splitter = splitter;
    this.parser = parser;
  }

  /** Creates a reader with the general rules. */
  public CsvTransactionReader(TemplateConfigurationAndStateCsv template) {
    this(template, line -> split(line, template.getDelimiterField()), createParser(template));
  }

  private static LineParser createParser(TemplateConfigurationAndStateCsv template) {
    ValueFormatConverter converter = createConverter(template);
    return (lineNumber, values) -> parseLine(lineNumber, values, template, converter);
  }

  /** The conversion of values with the formats of a template. */
  public static ValueFormatConverter createConverter(TemplateConfigurationAndStateCsv template) {
    return new ValueFormatConverter(template.getDateFormat(), template.getTimeFormat(),
        template.getThousandSeparators(), template.getThousandSeparatorsPattern(), template.getDecimalSeparator(),
        template.getLocale());
  }

  /** Splits one line into its fields, empty ones included. */
  public static String[] split(String line, String delimiter) {
    return StringUtils.splitByWholeSeparatorPreserveAllTokens(line, delimiter);
  }

  /**
   * Reads all lines after the header.
   *
   * @param reader reader positioned at the first line after the header
   * @param target receives the transactions and the lines that are none
   * @throws grafioschtrader.common.GuardedText.TooSlowException when a rule for leaving out lines takes too long
   */
  public void read(BufferedReader reader, Target target) throws IOException {
    List<ImportProperties> rowsOfDay = new ArrayList<>();
    int lineNumber = 1;
    String line;
    while ((line = reader.readLine()) != null) {
      lineNumber++;
      String[] values = splitter.apply(line);
      if (template.isLineIgnored(values)) {
        target.ignoredLine(lineNumber);
        continue;
      }
      ParsedLine parsed = parser.parse(lineNumber, values);
      if (parsed.hasSuccess()) {
        if (!rowsOfDay.isEmpty() && !Objects.equals(day(rowsOfDay.getFirst()), day(parsed.properties()))) {
          handOverDay(rowsOfDay, target);
          rowsOfDay.clear();
        }
        rowsOfDay.add(parsed.properties());
      } else if (!parsed.isEmpty()) {
        target.failedLine(lineNumber, parsed);
      }
    }
    handOverDay(rowsOfDay, target);
  }

  private static LocalDate day(ImportProperties properties) {
    LocalDateTime datetime = properties.getDatetime();
    return datetime == null ? null : datetime.toLocalDate();
  }

  private void handOverDay(List<ImportProperties> rowsOfDay, Target target) {
    if (!template.isOrderSupport()) {
      rowsOfDay.forEach(row -> handOver(List.of(row), target));
      return;
    }
    Map<String, List<ImportProperties>> rowsByOrder = rowsOfDay.stream().collect(
        Collectors.groupingBy(row -> StringUtils.trimToEmpty(row.getOrder()), LinkedHashMap::new, Collectors.toList()));
    rowsByOrder.forEach((order, rows) -> {
      if (order.isEmpty() || NO_ORDER.matcher(order).matches()) {
        rows.forEach(row -> handOver(List.of(row), target));
      } else {
        handOver(rows, target);
      }
    });
  }

  /** Without a transaction type nobody knows what the lines are. */
  private static void handOver(List<ImportProperties> rows, Target target) {
    if (rows.getFirst().getTransactionType() == null) {
      rows.forEach(row -> target.failedLine(row.getFileOrLineNumber(),
          new ParsedLine(null, null, TRANSACTION_TYPE, null, null)));
    } else {
      target.transaction(rows);
    }
  }

  /**
   * Converts a single line with the general rules. It ends at the first value that cannot be read.
   *
   * @param lineNumber number of the line in the file
   * @param values     the fields of the line
   * @param template   the template that was compared with the header
   * @param converter  converts the values
   */
  public static ParsedLine parseLine(int lineNumber, String[] values, TemplateConfigurationAndStateCsv template,
      ValueFormatConverter converter) {
    String lastSuccessProperty = null;
    ImportProperties properties = new ImportProperties(template.getTransactionTypesMap(),
        template.getImportKnownOtherFlagsSet().clone(), lineNumber, template.getIgnoreTaxOnDivInt());
    properties.setCalcRoundingMap(template.getCalcRoundingMap());
    properties.setQuotationDecimalsMap(template.getQuotationDecimalsMap());
    for (int i = 0; i < values.length; i++) {
      String propertyName = template.getColumnPropertyMapping().get(i);
      String value = values[i];
      if (propertyName != null && !StringUtils.isEmpty(value)) {
        if (propertyName.equals(template.getBondProperty()) && value.contains(template.getBondIndicator())) {
          properties.setPer(template.getBondIndicator());
        }
        try {
          converter.convertAndSetValue(properties, propertyName, value,
              TemplateConfiguration.getPropertyDataTypeMap().get(propertyName));
        } catch (Exception ex) {
          log.debug("Line {}: field {} cannot be read", lineNumber, propertyName);
          return new ParsedLine(null, lastSuccessProperty, propertyName, value, ex.toString());
        }
        lastSuccessProperty = propertyName;
      }
    }
    return new ParsedLine(properties, lastSuccessProperty, null, null, null);
  }
}
