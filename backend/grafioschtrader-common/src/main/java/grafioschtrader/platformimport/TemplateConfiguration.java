package grafioschtrader.platformimport;

import java.text.DecimalFormatSymbols;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.commons.lang3.EnumUtils;

import grafiosch.BaseConstants;
import grafiosch.common.EnumHelper;
import grafiosch.common.ValueFormatConverter;
import grafiosch.exceptions.DataViolationException;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.types.ImportKnownOtherFlags;
import grafioschtrader.types.TransactionType;

/**
 * Abstract base class for configuring and parsing transaction import templates from PDF or CSV text sources.
 *
 * <p>
 * This class handles configuration parsing, number formatting, date/time patterns, transaction type mappings, and
 * locale-specific formatting rules.
 * </p>
 *
 * <h3>Template Structure</h3>
 * <p>
 * Templates contain property definitions followed by a configuration section marked by the [END] delimiter.
 * </p>
 *
 * <h3>Configuration Options</h3>
 * <p>
 * Configuration keys supported in the [END] section:
 * </p>
 * <ul>
 * <li>dateFormat - Date format pattern (e.g., "yyyy-MM-dd")</li>
 * <li>timeFormat - Time format pattern (e.g., "HH:mm:ss")</li>
 * <li>transType - Transaction type mappings: "TRANSACTION_TYPE|word1,word2,word3"</li>
 * <li>overRuleSeparators - Custom number separators (e.g., "All<'|.>")</li>
 * <li>otherFlagOptions - Feature flags separated by "|"</li>
 * <li>ignoreTaxOnDivInt - Transaction type for tax exemption</li>
 * <li>calcRounding - Accepted rounding tolerance of the total amount (e.g., "0.01,JPY=1")</li>
 * <li>quotationDecimals - Decimal places to which the document rounds the quotation (e.g., "2,JPY=0")</li>
 * </ul>
 *
 * <p>
 * This class is not thread-safe. Everything that is wrong with the template is collected as {@link TemplateFinding}.
 * </p>
 */
public abstract class TemplateConfiguration {

  /**
   * Delimiter marking the start of the configuration section in template text. All lines after this marker contain
   * configuration key-value pairs.
   */
  public static final String SECTION_END = "[END]";

  /** Configuration key for tax exemption on dividend/interest transactions. */
  private static final String CONF_IGNORE_TAX_ON_DIV_INT = "ignoreTaxOnDivInt";

  /** Configuration key for transaction type mappings. */
  protected static final String CONF_TRANSACTION_TYPE = "transType";

  /** Configuration key for date format pattern. */
  private static final String CONF_DATE_FORMAT = "dateFormat";

  /** Configuration key for time format pattern. */
  protected static final String CONF_TIME_FORMAT = "timeFormat";

  /** Configuration key for custom number format separators. */
  private static final String CONF_OVER_RULE_SEPARATORS = "overRuleSeparators";

  /** Configuration key for optional feature flags. */
  private static final String CONF_OTHER_FLAG_OPTIONS = "otherFlagOptions";

  /**
   * Configuration key for the accepted calculation rounding tolerance (default plus optional per-currency overrides).
   */
  private static final String CONF_CALC_ROUNDING = "calcRounding";

  /**
   * Configuration key for the number of decimal places to which the document rounds the quotation (default plus
   * optional per-currency overrides). It allows the quotation to be calculated back from the total amount.
   */
  private static final String CONF_QUOTATION_DECIMALS = "quotationDecimals";

  /** Highest number of decimal places accepted by quotationDecimals, the precision of a stored quotation. */
  private static final int QUOTATION_DECIMALS_MAX = BaseConstants.FID_MAX_FRACTION_DIGITS;

  /**
   * Map key under which the default (currency-independent) rounding tolerance is stored in {@link #calcRoundingMap}. A
   * real per-currency override is keyed by the three-letter ISO currency code, so this sentinel cannot collide.
   */
  public static final String CALC_ROUNDING_DEFAULT_KEY = "*";

  /** Transaction types GT uses only for its own calculations. */
  private static final Set<TransactionType> NOT_IMPORTABLE = EnumSet.of(TransactionType.HYPOTHETICAL_BUY,
      TransactionType.HYPOTHETICAL_SELL, TransactionType.ACCRUED_INTEREST);

  /** Wildcard separator configuration applying to all locales. */
  private static final String ALL_SEPARATOR = "All";

  /** Set of optional feature flags that can modify import behavior. */
  protected EnumSet<ImportKnownOtherFlags> importKnownOtherFlagsSet = EnumSet.noneOf(ImportKnownOtherFlags.class);

  /** The import transaction template being configured. */
  protected ImportTransactionTemplate importTransactionTemplate;

  /** Lines of the template with their numbers in the original text. */
  private ImportTextLines textLines;

  /** Everything found so far. */
  private final List<TemplateFinding> findings = new ArrayList<>();

  /** User's locale for number and date formatting. */
  protected Locale userLocale;

  /** Decimal separator character for number parsing (e.g., '.' or ','). */
  protected char decimalSeparator;

  /** Transaction type text that should be treated as tax-exempt. */
  protected String ignoreTaxOnDivInt;

  /**
   * Accepted rounding tolerance between the calculated cash amount and the imported amount. The default value is stored
   * under {@link #CALC_ROUNDING_DEFAULT_KEY}; per-currency overrides are keyed by the upper-case ISO currency code of
   * the cash account. Empty when the template does not configure calcRounding.
   */
  protected Map<String, Double> calcRoundingMap = new HashMap<>();

  /**
   * Number of decimal places to which the document rounds the quotation. The default value is stored under
   * {@link #CALC_ROUNDING_DEFAULT_KEY}; per-currency overrides are keyed by the upper-case ISO currency code of the
   * quotation. Empty when the template does not configure quotationDecimals.
   */
  protected Map<String, Integer> quotationDecimalsMap = new HashMap<>();

  /** Regex pattern for matching thousand separators in numbers. */
  protected String thousandSeparatorsPattern = "";

  /** Regex pattern for recognizing numeric values in text. */
  protected String numberTypeRegex;

  /** A part of a date format: a quoted text, the same letter one or more times, or the characters between them. */
  private static final Pattern DATE_PATTERN_PART = Pattern.compile("'[^']*'|([A-Za-z])\\1*|[^A-Za-z']+");

  /** Regex pattern for recognizing date values in text. */
  protected String dateTypeRegex;

  /** Regex pattern for recognizing time values in text. */
  protected String timeTypeRegex;

  /** Locale-specific formatting symbols for numbers. */
  protected DecimalFormatSymbols decimalFormatSymbols;

  /** Static mapping of property names to their expected Java data types. */
  protected static Map<String, Class<?>> propertyDataTypeMap = ValueFormatConverter
      .getDataTypeOfPropertiesByBean(new ImportProperties(null, null, null));

  /** Date format pattern string (e.g., "yyyy-MM-dd"). */
  protected String dateFormat;

  /** Time format pattern string (e.g., "HH:mm:ss"). */
  protected String timeFormat;

  private Integer dateFormatRow;
  private Integer timeFormatRow;

  /** Whether the template names its separators, otherwise the locale of the user decides. */
  private boolean overRulesSeparators;

  /**
   * Maps transaction type text from trading platform documents to internal transaction types. Examples: "Purchase" ->
   * ACCUMULATE, "Sale" -> REDUCE, "Dividend" -> DIVIDEND
   */
  protected Map<String, TransactionType> transactionTypesMap = new HashMap<>();

  /**
   * Abstract method that subclasses must implement to read template-specific properties. This method is called after
   * the configuration section has been parsed.
   *
   * @param templateLines  Array of template lines, already normalized
   * @param startRowConfig Index where the configuration section begins (after [END])
   */
  protected abstract void readTemplateProperties(String[] templateLines, int startRowConfig);

  /**
   * Constructs a new template configuration with the specified import template and user locale.
   *
   * @param importTransactionTemplate The import template containing the raw template text
   * @param userLocale                The user's locale for formatting numbers and dates
   */
  protected TemplateConfiguration(ImportTransactionTemplate importTransactionTemplate, Locale userLocale) {
    this.importTransactionTemplate = importTransactionTemplate;
    this.userLocale = userLocale;
  }

  /**
   * Parses the template and throws an exception when it cannot be used.
   *
   * @param forSaving true to refuse every error; false to refuse only what makes a stored template unusable
   * @throws DataViolationException with the errors
   */
  public void parseTemplateAndThrowError(boolean forSaving) {
    parseTemplate();
    final DataViolationException dataViolationException = new DataViolationException();
    findings.stream().filter(finding -> forSaving ? finding.isError() : finding.code().isBlocking())
        .forEach(finding -> dataViolationException.addDataViolation(finding.field(), finding.messageKey(),
            finding.arguments().toArray(), false));
    if (dataViolationException.hasErrors()) {
      throw dataViolationException;
    }
  }

  /**
   * Reads fields and configuration of the template and checks all rules. A rule that is broken does not end the check,
   * so that all findings can be shown at once.
   *
   * @return all findings, errors and warnings
   */
  public List<TemplateFinding> parseTemplate() {
    textLines = ImportTextLines.of(importTransactionTemplate.getTemplateAsTxt(), false);
    int startRowConfig = readTemplateConfiguration(textLines.lines());
    decimalSeparator = decimalFormatSymbols.getDecimalSeparator();
    numberTypeRegex = createNumberRegexByLocale();
    if (startRowConfig < 0) {
      addFinding(TemplateFindingCode.END_MISSING, null, SECTION_END);
    } else {
      readTemplateProperties(textLines.lines(), startRowConfig);
    }
    validateTemplate();
    return getFindings();
  }

  /** The findings of {@link #parseTemplate()}. */
  public List<TemplateFinding> getFindings() {
    return Collections.unmodifiableList(findings);
  }

  /** Whether documents can be matched with this template, even if it may not be saved like this again. */
  public boolean isExecutable() {
    return findings.stream().noneMatch(finding -> finding.code().isBlocking());
  }

  /**
   * Adds a finding.
   *
   * @param row index of the normalized line, null when the finding concerns no line
   */
  protected void addFinding(TemplateFindingCode code, Integer row, String field, Object... arguments) {
    findings.add(TemplateFinding.of(code, originalLine(row), field, arguments));
  }

  /** Adds a finding whose message is more precise than the one of its code. */
  protected void addFindingWithMessage(TemplateFindingCode code, Integer row, String field, String messageKey,
      Object... arguments) {
    findings.add(TemplateFinding.withMessage(code, originalLine(row), field, messageKey, arguments));
  }

  /** The number of a normalized line in the original text. */
  protected Integer originalLine(Integer row) {
    return row == null ? null : textLines.lineNumbers()[row];
  }

  /**
   * Reads the configuration section of the template, the lines after the [END] marker.
   *
   * @param templateLines Array of all template lines
   * @return Index of the line containing [END], or -1 if not found
   */
  private int readTemplateConfiguration(String[] templateLines) {
    int startRowConfig = -1;
    String[] separators = new String[1];
    for (int i = 0; i < templateLines.length; i++) {
      if (templateLines[i].toUpperCase().equals(SECTION_END)) {
        startRowConfig = i;
      } else if (startRowConfig >= 0) {
        String[] keyValue = templateLines[i].split("=", 2);
        try {
          if (!readConfigurationLine(keyValue, i, separators)) {
            addFinding(TemplateFindingCode.UNKNOWN_CONFIG_KEY, i, keyValue[0], keyValue[0]);
          }
        } catch (RuntimeException e) {
          addFinding(TemplateFindingCode.CONFIG_LINE_INVALID, i, keyValue[0], keyValue[0]);
        }
      }
    }
    try {
      createSeparatorPattern(separators[0]);
    } catch (RuntimeException e) {
      addFinding(TemplateFindingCode.CONFIG_LINE_INVALID, null, CONF_OVER_RULE_SEPARATORS, CONF_OVER_RULE_SEPARATORS);
      thousandSeparatorsPattern = "";
      createSeparatorPattern(null);
    }
    overRulesSeparators = separators[0] != null;
    return startRowConfig;
  }

  /**
   * Reads one line of the configuration.
   *
   * @param keyValue   key and value of the line, only the key when it has no equals sign
   * @param row        index of the line
   * @param separators receives the value of overRuleSeparators
   * @return false when nobody knows the key
   */
  private boolean readConfigurationLine(String[] keyValue, int row, String[] separators) {
    switch (keyValue[0]) {
    case CONF_IGNORE_TAX_ON_DIV_INT -> ignoreTaxOnDivInt = keyValue[1];
    case CONF_TRANSACTION_TYPE -> readTransactionType(keyValue[1], row);
    case CONF_DATE_FORMAT -> {
      dateFormat = keyValue[1];
      dateFormatRow = row;
      dateTypeRegex = toRegex(dateFormat);
    }
    case CONF_TIME_FORMAT -> {
      timeFormat = keyValue[1];
      timeFormatRow = row;
      timeTypeRegex = toRegex(timeFormat);
    }
    case CONF_OVER_RULE_SEPARATORS -> separators[0] = keyValue[1];
    case CONF_OTHER_FLAG_OPTIONS -> processOtherFlagOptions(keyValue[1], row);
    case CONF_CALC_ROUNDING -> readNumbers(keyValue, row, this::parseCalcRounding,
        TemplateFindingCode.CALC_ROUNDING_INVALID);
    case CONF_QUOTATION_DECIMALS -> readNumbers(keyValue, row, this::parseQuotationDecimals,
        TemplateFindingCode.QUOTATION_DECIMALS_INVALID);
    case ImportTransactionTemplate.CONF_TEMPLATE_PURPOSE -> {
      // Read by the template itself
    }
    default -> {
      return addionalConfigurations(keyValue, row);
    }
    }
    return true;
  }

  private void readNumbers(String[] keyValue, int row, Consumer<String> parser, TemplateFindingCode code) {
    String value = keyValue.length > 1 ? keyValue[1] : "";
    try {
      parser.accept(value);
    } catch (RuntimeException e) {
      addFinding(code, row, keyValue[0], value);
    }
  }

  private void readTransactionType(String value, int row) {
    String[] typeWords = value.split(Pattern.quote("|"));
    TransactionType transactionType = EnumUtils.getEnumIgnoreCase(TransactionType.class, typeWords[0]);
    String[] words = typeWords[1].split(",");
    if (transactionType == null || NOT_IMPORTABLE.contains(transactionType)) {
      addFinding(TemplateFindingCode.UNKNOWN_TRANSACTION_TYPE, row, CONF_TRANSACTION_TYPE, typeWords[0]);
      return;
    }
    for (String word : words) {
      transactionTypesMap.put(word.trim(), transactionType);
    }
  }

  /**
   * Processes optional feature flags that modify transaction import behavior. Flags enable special handling for
   * different trading platform quirks and document formats.
   *
   * <p>
   * Available flags include:
   * </p>
   * <ul>
   * <li>BOND_QUOTATION_CORRECTION - Adjusts bond interest rates for payment frequency</li>
   * <li>NO_TAX_ON_DIVIDEND_INTEREST - Marks dividends as tax-exempt</li>
   * <li>BASE_CURRENCY_MAYBE_INVERSE - Handles reverse currency pair scenarios</li>
   * <li>CASH_SECURITY_CURRENCY_MISMATCH_BUT_EXCHANGE_RATE - Auto-calculates missing exchange rates</li>
   * </ul>
   *
   * @param flagOptionsStr Pipe-separated list of flag names
   * @param row            index of the line
   */
  private void processOtherFlagOptions(String flagOptionsStr, int row) {
    String[] flagOptions = flagOptionsStr.split(Pattern.quote("|"));
    for (String flagOption : flagOptions) {
      String option = "CAN_" + flagOption;
      ImportKnownOtherFlags okof = EnumHelper.enumContainsNameAsString(option, ImportKnownOtherFlags.class);
      if (okof != null) {
        importKnownOtherFlagsSet.add(okof);
      } else {
        addFinding(TemplateFindingCode.UNKNOWN_FLAG, row, CONF_OTHER_FLAG_OPTIONS, flagOption);
      }
    }
  }

  /**
   * Creates number format separator patterns for parsing monetary amounts from trading platform documents. Different
   * regions and platforms use varying thousands/decimal separators, requiring flexible parsing.
   *
   * <p>
   * Supports configurations like:
   * </p>
   * <ul>
   * <li>"All<'|.>" - Use apostrophe thousands, period decimal for all locales</li>
   * <li>"de-CH<'|.>" - Swiss format (apostrophe thousands, period decimal)</li>
   * <li>"de-DE<.|,>" - German format (period thousands, comma decimal)</li>
   * </ul>
   *
   * @param separatorsConfig Separator configuration string, or null to use locale defaults
   */
  private void createSeparatorPattern(String separatorsConfig) {
    decimalFormatSymbols = new DecimalFormatSymbols(userLocale);
    String thousandSeparators = "" + decimalFormatSymbols.getGroupingSeparator();

    Separators separators = setAndOverRuleSeparators(separatorsConfig);

    if (separators != null) {
      decimalFormatSymbols.setDecimalSeparator(separators.decimalSeparator);
      thousandSeparators = separators.thousandSeparators;
    }

    if (thousandSeparators.contains("'")) {
      thousandSeparators += "’";
    } else if (thousandSeparators.contains("’")) {
      thousandSeparators += "'";
    }

    if (thousandSeparators.length() > 1) {
      thousandSeparatorsPattern = "[";
    }
    for (int k = 0; k < thousandSeparators.length(); k++) {
      thousandSeparatorsPattern += Pattern.quote(thousandSeparators.substring(k, k + 1))
          + (k + 1 == thousandSeparators.length() ? "" : "|");
    }
    if (thousandSeparators.length() > 1) {
      thousandSeparatorsPattern += "]";
    }
  }

  /**
   * Parses separator configuration and applies overrides if they match the current locale.
   *
   * @param separatorsConfig Separator configuration string (e.g., "de-CH<'|.>")
   * @return Separators object with parsed values, or null if no match found
   */
  private Separators setAndOverRuleSeparators(String separatorsConfig) {
    if (separatorsConfig != null) {
      Pattern p = Pattern.compile("((?:" + ALL_SEPARATOR + "|[a-z]{2,2}\\-[A-Z]{2,2})<[ '\\.\\,’]{0,3}\\|.?>)");
      Matcher matcher = p.matcher(separatorsConfig);
      String userLaCo = userLocale.toString().replace("_", "-");
      while (matcher.find()) {
        String match = matcher.group();
        if (match.startsWith(ALL_SEPARATOR) || match.startsWith(userLaCo) && match.endsWith(">")) {
          return setSeparators(match);
        }
      }
    }
    return null;
  }

  /**
   * Extracts separator values from a locale-specific configuration match.
   *
   * @param localMatch A matched separator configuration (e.g., "de-CH<'|.>")
   * @return Separators object with extracted thousand and decimal separators
   */
  private Separators setSeparators(String localMatch) {
    Pattern pSeparators = Pattern.compile("<([ '\\.\\,’]{0,3})\\|(.?)>");
    Matcher mSeparators = pSeparators.matcher(localMatch);
    while (mSeparators.find()) {
      Separators separators = new Separators(mSeparators.group(1));
      separators.decimalSeparator = mSeparators.group(2).equals("") ? null : mSeparators.group(2).charAt(0);
      return separators;
    }
    return null;
  }

  /**
   * Parses the calcRounding configuration value into {@link #calcRoundingMap}. The value is a comma separated list
   * where a bare number sets the default tolerance and every {@code CUR=value} token sets a per-currency override, e.g.
   * {@code 0.01,JPY=1,CHF=0.05}. The decimal separator is always a dot, independent of the user locale.
   *
   * @param value the raw configuration value (right-hand side of {@code calcRounding=})
   * @throws IllegalArgumentException if a number cannot be parsed, is not positive, or a currency code is malformed
   */
  private void parseCalcRounding(String value) {
    for (String token : value.split(",")) {
      token = token.trim();
      if (token.isEmpty()) {
        continue;
      }
      int eq = token.indexOf('=');
      if (eq < 0) {
        calcRoundingMap.put(CALC_ROUNDING_DEFAULT_KEY, parsePositiveDouble(token));
      } else {
        String currency = token.substring(0, eq).trim().toUpperCase();
        if (!currency.matches("[A-Z]{3}")) {
          throw new IllegalArgumentException("Invalid currency code: " + currency);
        }
        calcRoundingMap.put(currency, parsePositiveDouble(token.substring(eq + 1)));
      }
    }
  }

  /**
   * Parses the quotationDecimals configuration value into {@link #quotationDecimalsMap}. The syntax is that of
   * calcRounding: a bare number sets the default and every {@code CUR=value} token sets a per-currency override, e.g.
   * {@code 2,JPY=0}. Each value is a whole number of decimal places between 0 and {@link #QUOTATION_DECIMALS_MAX}.
   *
   * @param value the raw configuration value (right-hand side of {@code quotationDecimals=})
   * @throws IllegalArgumentException if a value is not a whole number in range or a currency code is malformed
   */
  private void parseQuotationDecimals(String value) {
    for (String token : value.split(",")) {
      token = token.trim();
      if (token.isEmpty()) {
        continue;
      }
      int eq = token.indexOf('=');
      if (eq < 0) {
        quotationDecimalsMap.put(CALC_ROUNDING_DEFAULT_KEY, parseDecimalPlaces(token));
      } else {
        String currency = token.substring(0, eq).trim().toUpperCase();
        if (!currency.matches("[A-Z]{3}")) {
          throw new IllegalArgumentException("Invalid currency code: " + currency);
        }
        quotationDecimalsMap.put(currency, parseDecimalPlaces(token.substring(eq + 1)));
      }
    }
  }

  private int parseDecimalPlaces(String numberStr) {
    int parsed = Integer.parseInt(numberStr.trim());
    if (parsed < 0 || parsed > QUOTATION_DECIMALS_MAX) {
      throw new IllegalArgumentException("Decimal places out of range: " + numberStr);
    }
    return parsed;
  }

  /**
   * Parses a strictly positive double using a dot as the decimal separator.
   *
   * @param numberStr the number text to parse
   * @return the parsed value
   * @throws IllegalArgumentException if the value is not a number or is not greater than zero
   */
  private double parsePositiveDouble(String numberStr) {
    double parsed = Double.parseDouble(numberStr.trim());
    if (!Double.isFinite(parsed) || parsed <= 0) {
      throw new IllegalArgumentException("Rounding value must be positive: " + numberStr);
    }
    return parsed;
  }

  /**
   * Hook method for subclasses to handle additional configuration options. Called during configuration parsing for
   * unrecognized configuration keys.
   *
   * @param splitEqual Array containing the configuration key and value (split on "=")
   * @param row        index of the line
   * @return true when the key is known
   */
  protected boolean addionalConfigurations(String[] splitEqual, int row) {
    return false;
  }

  /**
   * Checks what every template needs: a date format, an assignment of transaction types and formats that can be used.
   */
  protected void validateTemplate() {
    if (dateFormat == null || !isDatePattern(dateFormat)) {
      addFinding(TemplateFindingCode.DATE_FORMAT_INVALID, dateFormatRow, CONF_DATE_FORMAT);
    }
    if (timeFormat != null && !isDatePattern(timeFormat)) {
      addFinding(TemplateFindingCode.TIME_FORMAT_INVALID, timeFormatRow, CONF_TIME_FORMAT);
    }
    if (transactionTypesMap.isEmpty()
        && findings.stream().noneMatch(f -> f.code() == TemplateFindingCode.UNKNOWN_TRANSACTION_TYPE)) {
      addFinding(TemplateFindingCode.TRANSACTION_TYPES_MISSING, null, CONF_TRANSACTION_TYPE);
    }
    if (!overRulesSeparators) {
      addFinding(TemplateFindingCode.NUMBER_FORMAT_BY_USER, null, CONF_OVER_RULE_SEPARATORS);
    }
    for (int row = 0; row < textLines.lines().length; row++) {
      if (PersonalDataDetector.containsPersonalData(textLines.lines()[row])) {
        addFinding(TemplateFindingCode.PERSONAL_DATA_SUSPECTED, row, null);
      }
    }
  }

  /**
   * Creates the regular expression that finds a date or time of the given format in the text of a document. A single
   * letter such as {@code d} stands for one or two digits, as {@link DateTimeFormatter} reads it.
   */
  private static String toRegex(String pattern) {
    return DATE_PATTERN_PART.matcher(pattern).replaceAll(part -> Matcher.quoteReplacement(partToRegex(part.group())));
  }

  private static String partToRegex(String part) {
    int length = part.length();
    return switch (part.charAt(0)) {
    case 'y', 'u' -> length == 2 ? "\\d{2}" : "\\d{4}";
    case 'M', 'L' -> length > 2 ? "\\p{L}+" : length == 2 ? "\\d{2}" : "\\d{1,2}";
    case 'd', 'm', 's' -> length == 2 ? "\\d{2}" : "\\d{1,2}";
    case 'H', 'h' -> "\\d{1,2}";
    case 'a' -> "[AaPp][Mm]";
    case '\'' -> length == 2 ? "'" : Pattern.quote(part.replace("'", ""));
    default -> Pattern.quote(part);
    };
  }

  /** The converter of the values uses the same formatter class. */
  private static boolean isDatePattern(String pattern) {
    try {
      DateTimeFormatter.ofPattern(pattern);
      return true;
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  /** Creates the converter from the text of a document to the values of the fields. */
  public ValueFormatConverter createValueFormatConverter() {
    return new ValueFormatConverter(dateFormat, timeFormat, getThousandSeparators(), thousandSeparatorsPattern,
        decimalSeparator, userLocale);
  }

  /**
   * Creates the number format with or without thousand and decimal separator.
   *
   * @param locale
   * @return
   */
  private String createNumberRegexByLocale() {
    return "(?:-?(?:(?:[0-9]{1,3}(?:" + thousandSeparatorsPattern + "[0-9]{3})*|\\d+)(?:\\" + decimalSeparator
        + "[0-9]+)?|\\" + decimalSeparator + "[0-9]+))";
  }

  public String getDateFormat() {
    return dateFormat;
  }

  public String getTimeFormat() {
    return timeFormat;
  }

  public char getDecimalSeparator() {
    return decimalSeparator;
  }

  public char getThousandSeparators() {
    return decimalFormatSymbols.getGroupingSeparator();
  }

  public String getThousandSeparatorsPattern() {
    return thousandSeparatorsPattern;
  }

  public Locale getLocale() {
    return userLocale;
  }

  public Map<String, TransactionType> getTransactionTypesMap() {
    return transactionTypesMap;
  }

  public static Map<String, Class<?>> getPropertyDataTypeMap() {
    return propertyDataTypeMap;
  }

  public ImportTransactionTemplate getImportTransactionTemplate() {
    return importTransactionTemplate;
  }

  public EnumSet<ImportKnownOtherFlags> getImportKnownOtherFlagsSet() {
    return importKnownOtherFlagsSet;
  }

  public String getIgnoreTaxOnDivInt() {
    return ignoreTaxOnDivInt;
  }

  /**
   * Returns the accepted rounding tolerance configuration. The default tolerance is keyed by
   * {@link #CALC_ROUNDING_DEFAULT_KEY}; per-currency overrides are keyed by upper-case ISO currency code. The map is
   * empty when the template does not configure calcRounding.
   *
   * @return map of currency code (or default sentinel) to accepted rounding tolerance
   */
  public Map<String, Double> getCalcRoundingMap() {
    return calcRoundingMap;
  }

  /**
   * Returns the configured decimal places of the quotation. The default is keyed by {@link #CALC_ROUNDING_DEFAULT_KEY};
   * per-currency overrides are keyed by upper-case ISO currency code. The map is empty when the template does not
   * configure quotationDecimals.
   *
   * @return map of currency code (or default sentinel) to decimal places of the printed quotation
   */
  public Map<String, Integer> getQuotationDecimalsMap() {
    return quotationDecimalsMap;
  }

  /**
   * Private inner class for holding separator configuration values.
   */
  private static class Separators {
    /** Thousand separator characters as a string. */
    public String thousandSeparators;

    /** Decimal separator character. */
    public char decimalSeparator;

    public Separators(String thousandSeparators) {
      this.thousandSeparators = thousandSeparators;
    }
  }
}
