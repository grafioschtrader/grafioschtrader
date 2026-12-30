package grafioschtrader.platformimport.csv;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.apache.commons.lang3.EnumUtils;
import org.apache.commons.lang3.StringUtils;

import grafioschtrader.common.GuardedText;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.platformimport.ImportFieldCatalog;
import grafioschtrader.platformimport.ImportProperties;
import grafioschtrader.platformimport.TemplateConfiguration;
import grafioschtrader.platformimport.TemplateFindingCode;
import grafioschtrader.types.TemplateFormatType;

/**
 * CSV-specific template configuration for parsing financial transaction data from CSV documents.
 *
 * <p>
 * This class extends TemplateConfiguration to handle CSV file format specifics including column mappings, field
 * delimiters, and multi-row transaction processing. CSV templates map column headers from trading platform exports to
 * transaction fields, enabling automated import of transaction data.
 * </p>
 *
 * <h3>CSV Template Structure</h3>
 * <p>
 * CSV templates define mappings between CSV column headers and transaction fields:
 * </p>
 *
 * <pre>
 * cac=Currency
 * ta=Total Amount
 * datetime=Date
 * transType=Transaction Type
 * [END]
 * templateId=1
 * delimiterField=,
 * dateFormat=dd.MM.yyyy
 * transType=ACCUMULATE|Purchase,Buy
 * </pre>
 *
 * <h3>CSV-Specific Configuration</h3>
 * <p>
 * Additional configuration options for CSV processing:
 * </p>
 * <ul>
 * <li>templateId - Unique identifier for CSV template selection (mandatory)</li>
 * <li>delimiterField - Column separator character like "," or ";" (mandatory)</li>
 * <li>bond - Bond price indicator: "quotation|%" for percentage-based pricing</li>
 * <li>ignoreLineByFieldValue - Skip rows: "ta||-" ignores rows with "-" in total amount</li>
 * <li>bookingText - Kind of booking by the beginning of its text: "FEE|Transaktionsgebühr", may be repeated. Evaluated
 * only by import implementations for account statements, see {@link CsvBookingKind}</li>
 * </ul>
 *
 * <h3>Multi-Row Transaction Support</h3>
 * <p>
 * CSV files can contain multiple transactions and support features like:
 * </p>
 * <ul>
 * <li>Order field - Links related transaction rows together</li>
 * <li>Line filtering - Ignores header/footer rows or invalid data</li>
 * <li>Partial fills - Handles split executions across multiple rows</li>
 * </ul>
 *
 * <h3>Usage Example</h3>
 *
 * <pre>{@code
 * // Create CSV template configuration
 * TemplateConfigurationAndStateCsv csvConfig = new TemplateConfigurationAndStateCsv(template, Locale.GERMAN,
 *     templateList);
 *
 * // Parse template
 * csvConfig.parseTemplateAndThrowError(true);
 *
 * // Validate against CSV header
 * String csvHeader = "Date,Currency,Amount,Transaction Type";
 * boolean isValid = csvConfig.isValidTemplateForForm(csvHeader);
 *
 * // Access column mappings
 * Map<Integer, String> columnMappings = csvConfig.getColumnPropertyMapping();
 * String delimiter = csvConfig.getDelimiterField();
 * }</pre>
 *
 * <h3>State Management</h3>
 * <p>
 * This class maintains parsing state including column mappings that are populated when validating against actual CSV
 * headers. The same instance can be reused for parsing multiple CSV files with the same structure.
 * </p>
 */
public class TemplateConfigurationAndStateCsv extends TemplateConfiguration {

  /** Configuration key for CSV template identifier, this value is required */
  private static final String CONF_TEMPLATE_ID = "templateId";

  /** Configuration key for CSV field delimiter. */
  private static final String CONF_DELIMITER_FIELD = "delimiterField";

  /** Configuration key for bond price percentage indicator. It may have a percentage sign. */
  private static final String CONF_BOND_FIELD_INDICATOR = "bond";

  /** Configuration key for line filtering rules. */
  private static final String CONF_IGNORE_LINE_BY_FIELD_VALUE = "ignoreLineByFieldValue";

  /** Configuration key that assigns the beginning of a booking text to a kind of booking. */
  private static final String CONF_BOOKING_TEXT = "bookingText";

  /** Time for comparing one value with a rule for leaving out lines; it only ends expressions that explode. */
  private static final Duration IGNORE_RULE_LIMIT = Duration.ofMillis(200);

  /** Beginnings of booking texts with their kind, the longest first. */
  private final List<BookingText> bookingTexts = new ArrayList<>();

  /** Values of bookingText that name an unknown kind, no text or a text used before. */
  private final List<String> bookingTextErrors = new ArrayList<>();

  /** Contains the header to property mapping of a template */
  private Map<String, String> columnHeaderNamePropertyMap = new HashMap<>();

  /** Contains the csv column number to property mapping. It starts with 0. */
  private Map<Integer, String> columnPropertyMapping;

  /** Contains the internal property name to column mapping. It starts with 0. */
  private Map<String, Integer> propertyColumnMapping;

  /** Rules for ignoring CSV rows based on field values. */
  private final Map<String, Pattern> ignoreLineByFieldValueMap = new HashMap<>();

  /** Unique identifier for this CSV template. */
  private Integer templateId;

  /** Character used to separate CSV columns (e.g., "," or ";"). */
  private String delimiterField;

  /** Property name that contains bond pricing information. */
  private String bondProperty;

  /** Indicator text that marks bond percentage pricing (e.g., "%"). */
  private String bondIndicator;

  /** Whether this template supports transaction order linking. */
  private boolean orderSupport;

  /** List of existing template IDs for uniqueness validation. */
  private List<TemplateIdPurposeCsv> templateIdPurposeCsvList;

  /**
   * Creates a new CSV template configuration.
   *
   * @param importTransactionTemplate The template containing CSV mapping definitions
   * @param userLocale                User's locale for number and date formatting
   * @param templateIdPurposeCsvList  Existing templates for ID uniqueness validation
   */
  public TemplateConfigurationAndStateCsv(ImportTransactionTemplate importTransactionTemplate, Locale userLocale,
      List<TemplateIdPurposeCsv> templateIdPurposeCsvList) {
    super(importTransactionTemplate, userLocale);
    this.templateIdPurposeCsvList = templateIdPurposeCsvList;
  }

  /** Reads the assignment of columns to fields, one per line. */
  @Override
  protected void readTemplateProperties(String[] templateLines, int startRowConfig) {
    // A reader for booking texts belongs to one platform and has fields of its own
    boolean ownFields = !bookingTexts.isEmpty() || !bookingTextErrors.isEmpty();
    for (int i = 0; i < startRowConfig; i++) {
      String[] fieldColumn = templateLines[i].split("=");
      if (fieldColumn.length < 2) {
        addFinding(TemplateFindingCode.CONFIG_LINE_INVALID, i, templateLines[i], templateLines[i]);
        continue;
      }
      if (!ownFields && !ImportFieldCatalog.fields(TemplateFormatType.CSV).contains(fieldColumn[0])) {
        addFinding(TemplateFindingCode.UNKNOWN_FIELD, i, fieldColumn[0], fieldColumn[0]);
      }
      columnHeaderNamePropertyMap.put(fieldColumn[1], fieldColumn[0]);
    }
    if (columnHeaderNamePropertyMap.isEmpty()) {
      addFinding(TemplateFindingCode.NO_FIELDS, null, SECTION_END);
    }
  }

  /**
   * Processes CSV-specific configuration options from the template. Handles templateId, delimiterField, bond
   * indicators, and line filtering rules.
   *
   * @param splitEqual Configuration key and value pair
   */
  @Override
  protected boolean addionalConfigurations(String[] splitEqual, int row) {
    switch (splitEqual[0]) {
    case CONF_TEMPLATE_ID:
      templateId = Integer.parseInt(splitEqual[1]);
      break;
    case CONF_DELIMITER_FIELD:
      delimiterField = splitEqual[1];
      break;
    case CONF_BOND_FIELD_INDICATOR:
      String[] propertyIndicator = splitEqual[1].split(Pattern.quote("|"));
      bondProperty = propertyIndicator[0];
      bondIndicator = propertyIndicator[1];
      break;
    case CONF_IGNORE_LINE_BY_FIELD_VALUE:
      String ignoreField[] = splitEqual[1].split(Pattern.quote("||"));
      try {
        ignoreLineByFieldValueMap.put(ignoreField[0], Pattern.compile(ignoreField[1]));
      } catch (PatternSyntaxException e) {
        addFinding(TemplateFindingCode.REGEX_INVALID, row, ignoreField[0], ignoreField[1]);
      }
      break;
    case CONF_BOOKING_TEXT:
      addBookingText(splitEqual.length > 1 ? splitEqual[1] : "");
      break;
    default:
      return false;
    }
    return true;
  }

  /**
   * Adds the assignment of a booking text. The transaction types of all kinds are made known by the name of the kind,
   * so such a template needs no transType option.
   *
   * @param value kind and beginning of the text, separated by a vertical bar
   */
  private void addBookingText(String value) {
    String[] kindText = value.split(Pattern.quote("|"), 2);
    CsvBookingKind kind = EnumUtils.getEnum(CsvBookingKind.class, kindText[0].strip());
    String start = kindText.length > 1 ? normalizeBookingText(kindText[1]) : "";
    if (kind == null || start.isEmpty() || bookingTexts.stream().anyMatch(b -> b.start().equals(start))) {
      bookingTextErrors.add(value);
      return;
    }
    bookingTexts.add(new BookingText(kind, start));
    bookingTexts.sort(Comparator.comparingInt((BookingText b) -> b.start().length()).reversed());
    for (CsvBookingKind k : CsvBookingKind.values()) {
      if (k.getTransactionType() != null) {
        transactionTypesMap.put(k.name(), k.getTransactionType());
      }
    }
  }

  /**
   * Tells whether a template assigns booking texts to kinds of booking, without evaluating it.
   *
   * @param templateAsTxt text of the template
   * @return true when at least one line starts with the bookingText option
   */
  public static boolean containsBookingText(String templateAsTxt) {
    return templateAsTxt.lines().anyMatch(line -> line.startsWith(CONF_BOOKING_TEXT + "="));
  }

  private static String normalizeBookingText(String text) {
    return StringUtils.normalizeSpace(text).toLowerCase(Locale.ROOT);
  }

  /**
   * Determines the kind of booking by its text. Case and repeated spaces are ignored. When several beginnings match,
   * the longest one wins.
   *
   * @param text booking text of a line
   * @return the kind, null when the template does not know the text
   */
  public CsvBookingKind getBookingKind(String text) {
    String normalized = normalizeBookingText(text);
    return bookingTexts.stream().filter(b -> normalized.startsWith(b.start())).map(BookingText::kind).findFirst()
        .orElse(null);
  }

  /**
   * Returns the CSV field delimiter character.
   *
   * @return Field delimiter (e.g., "," or ";")
   */
  public String getDelimiterField() {
    return delimiterField;
  }

  /**
   * Validates whether this template can process a CSV file with the given header line. Creates column mappings if all
   * required headers are found in the CSV.
   *
   * @param headerLine First line of CSV containing column headers
   * @return true if all template columns are found in the CSV header
   */
  public boolean isValidTemplateForForm(String headerLine) {
    return isValidTemplateForForm(StringUtils.splitByWholeSeparatorPreserveAllTokens(headerLine, delimiterField));
  }

  /**
   * Validates whether this template can process a CSV file with the given column headers and creates the column
   * mappings.
   *
   * @param headerFields the column headers in the order of the file
   * @return true if all template columns are found
   */
  public boolean isValidTemplateForForm(String[] headerFields) {
    columnPropertyMapping = new HashMap<>();
    propertyColumnMapping = new HashMap<>();
    for (int i = 0; i < headerFields.length; i++) {
      String property = columnHeaderNamePropertyMap.get(headerFields[i].strip());
      if (property != null) {
        columnPropertyMapping.put(i, property);
        propertyColumnMapping.put(property, i);
        if (property.equals(ImportProperties.ORDER)) {
          this.orderSupport = true;
        }
      }
    }
    return columnPropertyMapping.size() == columnHeaderNamePropertyMap.size();
  }

  /**
   * Validates CSV-specific template configuration including required delimiter and unique template ID.
   *
   * @param dataViolationException Exception to collect validation errors
   */
  @Override
  protected void validateTemplate() {
    if (delimiterField == null) {
      addFinding(TemplateFindingCode.DELIMITER_MISSING, null, CONF_DELIMITER_FIELD);
    }
    if (templateId == null) {
      addFinding(TemplateFindingCode.CSV_ID_MISSING, null, CONF_TEMPLATE_ID);
    } else if (templateIdPurposeCsvList != null) {
      templateIdPurposeCsvList.stream()
          .filter(tp -> tp.getTemplateId().equals(templateId)
              && (importTransactionTemplate.getIdTransactionImportTemplate() == null || !importTransactionTemplate
                  .getIdTransactionImportTemplate().equals(tp.getIdTransactionImportTemplate())))
          .findFirst().ifPresent(
              tp -> addFinding(TemplateFindingCode.CSV_ID_NOT_UNIQUE, null, CONF_TEMPLATE_ID, tp.getTemplatePurpose()));
    }
    for (String bookingTextError : bookingTextErrors) {
      addFinding(TemplateFindingCode.BOOKING_TEXT_INVALID, null, CONF_BOOKING_TEXT, bookingTextError);
    }
    super.validateTemplate();
  }

  /**
   * Returns whether this template supports transaction order linking. Order support enables grouping related
   * transaction rows together.
   *
   * @return true if order field is mapped in the template
   */
  public boolean isOrderSupport() {
    return orderSupport;
  }

  /**
   * Returns the property name that contains bond pricing information.
   *
   * @return Bond property name (e.g., "quotation")
   */
  public String getBondProperty() {
    return bondProperty;
  }

  /**
   * Returns the text indicator that marks bond percentage pricing.
   *
   * @return Bond indicator text (e.g., "%")
   */
  public String getBondIndicator() {
    return bondIndicator;
  }

  /**
   * Returns the unique template identifier for CSV template selection.
   *
   * @return Template ID number
   */
  public int getTemplateId() {
    return templateId;
  }

  /**
   * Returns the mapping from CSV column indices to transaction property names. Only populated after successful
   * validation against a CSV header.
   *
   * @return Map of column index to property name
   */
  public Map<Integer, String> getColumnPropertyMapping() {
    return columnPropertyMapping;
  }

  /**
   * Tells whether the import leaves out a line, because the whole value of one of its fields matches a rule of the
   * template. Only valid after the template was compared with the header.
   *
   * @param values the fields of the line
   * @throws grafioschtrader.common.GuardedText.TooSlowException when the regular expression of a rule takes too long
   */
  public boolean isLineIgnored(String[] values) {
    return ignoreLineByFieldValueMap.entrySet().stream().anyMatch(rule -> {
      Integer column = propertyColumnMapping.get(rule.getKey());
      return column != null && column < values.length
          && GuardedText.matches(rule.getValue(), values[column], IGNORE_RULE_LIMIT);
    });
  }

  /** The column headers the template expects in the file. */
  public Set<String> getColumnHeaders() {
    return columnHeaderNamePropertyMap.keySet();
  }

  /**
   * Returns the mapping from transaction property names to CSV column indices. Only populated after successful
   * validation against a CSV header.
   *
   * @return Map of property name to column index
   */
  public Map<String, Integer> getPropertyColumnMapping() {
    return propertyColumnMapping;
  }

  /** Normalized beginning of a booking text with its kind. */
  private record BookingText(CsvBookingKind kind, String start) {
  }

}
