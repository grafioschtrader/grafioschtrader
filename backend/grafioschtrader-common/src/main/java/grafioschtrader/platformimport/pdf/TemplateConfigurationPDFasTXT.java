package grafioschtrader.platformimport.pdf;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.platformimport.ImportFieldCatalog;
import grafioschtrader.platformimport.TemplateConfiguration;
import grafioschtrader.platformimport.TemplateFindingCode;
import grafioschtrader.types.TemplateFormatType;

/**
 * PDF-specific template configuration for parsing financial transaction data from PDF documents converted to text.
 *
 * <p>
 * This class handles PDF documents that contain a single transaction per document. It uses an anchor point system to
 * locate transaction fields within the PDF text structure. Fields are defined with anchor points that reference static
 * text elements to precisely locate variable data.
 * </p>
 *
 * <h3>Anchor Point System</h3>
 * <p>
 * Transaction values are located using anchor points that reference static text:
 * </p>
 * <ul>
 * <li><b>P</b> - Previous word (also works at line beginning)</li>
 * <li><b>N</b> - Next word (also works at line end)</li>
 * <li><b>Pc</b> - Previous concatenated (no space between anchor and value)</li>
 * <li><b>Nc</b> - Next concatenated (no space between anchor and value)</li>
 * <li><b>SL</b> - Start of same line</li>
 * <li><b>PL</b> - Start of previous line</li>
 * <li><b>NL</b> - Start of next line</li>
 * </ul>
 *
 * <h3>Field Positioning</h3>
 * <p>
 * Fields are defined using the format: <code>{fieldName|anchor1|anchor2|...}</code>
 * </p>
 * <p>
 * Additional field options:
 * </p>
 * <ul>
 * <li><b>R</b> - Repeatable (for table rows with multiple executions)</li>
 * <li><b>O</b> - Optional (field may not be present in all documents)</li>
 * </ul>
 *
 * <h3>Regular Expression Support</h3>
 * <p>
 * Anchor points can use regular expressions for flexible matching:
 * </p>
 * <ul>
 * <li>Non-capture groups: <code>(?:CREDIT|DEBIT)</code></li>
 * <li>Multiple word options: <code>[Purchase|Buy|Kauf]</code></li>
 * </ul>
 *
 * <h3>PDF Template Example</h3>
 *
 * <pre>
 * Transaction Date: {datetime|P|N}
 * (?:Purchase|Sale) Order {transType|P|N}
 * ISIN: {isin|P} Security Name
 * Quantity: {units|P} at {quotation|P|N}
 * Total Amount: {ta|P|N}
 * [END]
 * dateFormat=dd.MM.yyyy
 * transType=ACCUMULATE|Purchase
 * transType=REDUCE|Sale
 * </pre>
 *
 * <h3>Declarative Approach</h3>
 * <p>
 * This class follows a declarative approach where templates define field positions rather than imperative code. This
 * enables handling diverse trading platform PDF formats without custom implementations for each platform.
 * </p>
 */
public class TemplateConfigurationPDFasTXT extends TemplateConfiguration {

  private final Logger log = LoggerFactory.getLogger(this.getClass());

  /** Pattern to match field definitions like {transType|P|N}. */
  private static final Pattern templatePropertyMatcher = Pattern.compile("(\\{[A-Z,a-z]{2}\\w*[\\|A-Za-z]*\\})");

  /** Regex pattern for matching any non-whitespace string values. */
  private String stringTypeRegex = "[^\\s]*";

  /** List of configured properties with their anchor points and options. */
  private List<PropertyWithOptionsConfiguration> propertyOptionsList = new ArrayList<>();

  /** Template lines split for processing. */
  private String[] templateLines;

  /**
   * Creates a new PDF template configuration.
   *
   * @param importTransactionTemplate The template containing PDF field definitions
   * @param userLocale                User's locale for number and date formatting
   */
  public TemplateConfigurationPDFasTXT(ImportTransactionTemplate importTransactionTemplate, Locale userLocale) {
    super(importTransactionTemplate, userLocale);
  }

  /**
   * Processes PDF template lines to extract field definitions with anchor points. Each line before [END] is analyzed
   * for field definitions like {datetime|P|N}.
   *
   * @param templateLines  Array of template lines
   * @param startRowConfig Index where configuration section begins
   */
  @Override
  protected void readTemplateProperties(String[] templateLines, int startRowConfig) {
    log.debug("Import template: {}", importTransactionTemplate.getIdTransactionImportTemplate());
    this.templateLines = templateLines;
    for (int i = 0; i < startRowConfig; i++) {
      createRowPropertiesPattern(i, startRowConfig - 1);
    }
    checkFields();
  }

  /**
   * Processes a single template line to extract field definitions and create property configurations.
   *
   * @param row      Current line index being processed
   * @param lastLine Index of the last template line
   */
  private void createRowPropertiesPattern(int row, int lastLine) {
    String[] words = templateLines[row].split("\\s+(?![^\\[]*\\])");
    Matcher matcher = templatePropertyMatcher.matcher(templateLines[row]);
    while (matcher.find()) {
      // Every property with Options like {date|P|N}
      String definition = matcher.group(1);
      String withoutBraces = definition.substring(1, definition.length() - 1);
      String[] options = withoutBraces.split(Pattern.quote("|"));
      int column = getColumnOfPropertyInRow(words, withoutBraces);
      Class<?> dataType = propertyDataTypeMap.get(options[0]);
      if (!ImportFieldCatalog.fields(TemplateFormatType.PDF).contains(options[0])) {
        addFinding(TemplateFindingCode.UNKNOWN_FIELD, row, definition, options[0]);
      }
      PropertyWithOptionsConfiguration property = new PropertyWithOptionsConfiguration(options[0], dataType,
          addBraces(getValuePattern(dataType)), row, column);
      propertyOptionsList.add(property);
      for (int i = 1; i < options.length; i++) {
        applyOption(property, options[i], definition, words, lastLine);
      }
      try {
        property.createRegex();
      } catch (PatternSyntaxException e) {
        addFinding(TemplateFindingCode.REGEX_INVALID, row, definition, definition);
      }
    }
  }

  /**
   * Applies one option of a field definition.
   *
   * @param property   the field
   * @param option     the option, an anchor point, R or O
   * @param definition the whole definition, for a finding
   * @param words      words of the line of the field
   * @param lastLine   index of the last line before the configuration
   */
  private void applyOption(PropertyWithOptionsConfiguration property, String option, String definition, String[] words,
      int lastLine) {
    int row = property.getLineNo();
    int column = property.propteryColumn;
    switch (option) {
    case "P" -> {
      property.prevRegex = getPrevStringPattern(words, column);
      checkAnchorWord(words, column - 1, row, definition);
    }
    case "N" -> {
      property.nextRegex = getNextStringPattern(words, column);
      checkAnchorWord(words, column + 1, row, definition);
    }
    case "Pc" -> property.prevConcatenatedString = getPrevConcatenatedString(words, column, definition);
    case "Nc" -> property.nextConcatenatedString = getNextConcatenatedString(words, column, definition);
    case "PL", "PLI" -> {
      if (row == 0) {
        addFindingWithMessage(TemplateFindingCode.ANCHOR_INVALID, row, definition, "gt.imptemplate.pl.row");
        return;
      }
      property.startPL = getFirstWord(templateLines[row - 1].split("\\s+", 2), row, definition, option, 1);
      property.startLineSingleCount = option.equals("PL");
    }
    case "SL", "SLI" -> {
      property.startSL = getFirstWord(words, row, definition, option, 2);
      property.startLineSingleCount = option.equals("SL");
    }
    case "NL", "NLI" -> {
      if (row >= lastLine) {
        addFindingWithMessage(TemplateFindingCode.ANCHOR_INVALID, row, definition, "gt.imptemplate.nl.row");
        return;
      }
      property.startNL = getFirstWord(templateLines[row + 1].split("\\s+", 2), row, definition, option, 1);
      property.startLineSingleCount = option.equals("NL");
    }
    case "R" -> {
      property.firstColumnTable = true;
      return;
    }
    case "O" -> {
      property.optional = true;
      return;
    }
    default -> {
      addFinding(TemplateFindingCode.ANCHOR_INVALID, row, definition, option);
      return;
    }
    }
    property.anchorCount++;
  }

  /** A capturing group in the word beside a field takes the place of the value. */
  private void checkAnchorWord(String[] words, int column, int row, String definition) {
    if (column < 0 || column >= words.length || !isNonCaptureGroup(words, column, 0)) {
      return;
    }
    try {
      if (Pattern.compile(words[column]).matcher("").groupCount() > 0) {
        addFinding(TemplateFindingCode.CAPTURING_GROUP, row, definition, words[column]);
      }
    } catch (PatternSyntaxException e) {
      // Found when the whole expression is created
    }
  }

  /** Checks which fields the template has. An optional field does not count as present. */
  private void checkFields() {
    if (propertyOptionsList.isEmpty()) {
      addFinding(TemplateFindingCode.NO_FIELDS, null, SECTION_END);
      return;
    }
    Set<String> required = new HashSet<>();
    Set<String> present = new HashSet<>();
    Set<Integer> tableRows = new HashSet<>();
    for (PropertyWithOptionsConfiguration property : propertyOptionsList) {
      present.add(property.fieldName);
      if (!property.optional) {
        required.add(property.fieldName);
      }
      if (property.firstColumnTable) {
        tableRows.add(property.getLineNo());
      }
    }
    checkRequiredFields(required, present);
    for (PropertyWithOptionsConfiguration property : propertyOptionsList) {
      if (property.anchorCount < 2 && !tableRows.contains(property.getLineNo())) {
        addFinding(TemplateFindingCode.SINGLE_ANCHOR, property.getLineNo(), property.fieldName, property.fieldName);
      }
    }
  }

  private void checkRequiredFields(Set<String> required, Set<String> present) {
    if (!required.contains("transType")) {
      // An optional transaction type still works for the documents that name it
      addFinding(present.contains("transType") ? TemplateFindingCode.REQUIRED_FIELD_MISSING
          : TemplateFindingCode.TRANSACTION_TYPE_FIELD_MISSING, null, "transType", "transType");
    }
    for (String field : List.of("cac", "ta")) {
      if (!required.contains(field)) {
        addFinding(TemplateFindingCode.REQUIRED_FIELD_MISSING, null, field, field);
      }
    }
    if (!required.contains("datetime") && !(required.contains("date") && required.contains("time"))) {
      addFinding(TemplateFindingCode.REQUIRED_FIELD_MISSING, null, "datetime", "datetime");
    }
    if (present.contains("time") && timeFormat == null) {
      addFinding(TemplateFindingCode.TIME_FORMAT_INVALID, null, CONF_TIME_FORMAT);
    }
    if (!present.contains("isin") && !present.contains("symbol")) {
      addFinding(TemplateFindingCode.NO_SECURITY_FIELD, null, "isin");
    }
  }

  /** The first word of a line, null with a finding when the line has too few words. */
  private String getFirstWord(String[] words, int row, String definition, String option, int requiredWords) {
    if (words.length >= requiredWords) {
      return words[0];
    }
    addFindingWithMessage(TemplateFindingCode.ANCHOR_INVALID, row, definition, "gt.imptemplate.line.beginning", option,
        requiredWords);
    return null;
  }

  /**
   * Returns the appropriate regex pattern for a field based on its data type.
   *
   * @param dataType Java class type of the field
   * @return Regex pattern string for matching the data type
   */
  private String getValuePattern(Class<?> dataType) {
    String typeRegext = null;
    if (String.class == dataType) {
      typeRegext = stringTypeRegex;
    } else if (Double.class == dataType || Integer.class == dataType) {
      typeRegext = numberTypeRegex;
    } else if (LocalDateTime.class == dataType || LocalDate.class == dataType) {
      typeRegext = dateTypeRegex;
    } else if (LocalTime.class == dataType) {
      typeRegext = timeTypeRegex;
    }

    return typeRegext;
  }

  /**
   * Finds the column index of a property within a template line.
   *
   * @param rowSplitSpace         Words from the template line
   * @param propertyOptionsString The property definition to locate
   * @return Column index, or -1 if not found
   */
  private int getColumnOfPropertyInRow(String[] rowSplitSpace, String propertyOptionsString) {
    for (int i = 0; i < rowSplitSpace.length; i++) {
      if (rowSplitSpace[i].contains(propertyOptionsString)) {
        return i;
      }
    }
    return -1;
  }

  /**
   * Extracts the prefix text that comes before a field in the same word. Used for concatenated anchor points (Pc
   * option).
   *
   * @param rowSplitSpace                Words from the template line
   * @param propertyColum                Column index of the property
   * @param propertyWithOptionsAndBraces Full property definition
   * @return Quoted regex pattern for the prefix text
   */
  private String getPrevConcatenatedString(String[] rowSplitSpace, int propertyColum,
      String propertyWithOptionsAndBraces) {
    String fullWord = rowSplitSpace[propertyColum];
    return Pattern.quote(fullWord.substring(0, fullWord.indexOf(propertyWithOptionsAndBraces)));
  }

  /**
   * Extracts the suffix text that comes after a field in the same word. Used for concatenated anchor points (Nc
   * option).
   *
   * @param rowSplitSpace                Words from the template line
   * @param propertyColum                Column index of the property
   * @param propertyWithOptionsAndBraces Full property definition
   * @return Quoted regex pattern for the suffix text
   */
  private String getNextConcatenatedString(String[] rowSplitSpace, int propertyColum,
      String propertyWithOptionsAndBraces) {
    String fullWord = rowSplitSpace[propertyColum];
    return Pattern.quote(
        fullWord.substring(fullWord.indexOf(propertyWithOptionsAndBraces) + propertyWithOptionsAndBraces.length()));
  }

  /**
   * Creates regex pattern for the word that precedes a field. Handles line beginning and non-capture group patterns.
   *
   * @param rowSplitSpace Words from the template line
   * @param propertyColum Column index of the property
   * @return Regex pattern for previous word anchor
   */
  private String getPrevStringPattern(String[] rowSplitSpace, int propertyColum) {
    if (propertyColum == 0) {
      // Property is at the beginning of the line
      return "^";
    } else {
      if (isNonCaptureGroup(rowSplitSpace, propertyColum, -1)) {
        return rowSplitSpace[propertyColum - 1] + "\\s+";
      } else {
        return Pattern.quote(rowSplitSpace[propertyColum - 1]) + "\\s+";
      }
    }
  }

  /**
   * Creates regex pattern for the word that follows a field. Handles line ending and non-capture group patterns.
   *
   * @param rowSplitSpace Words from the template line
   * @param propertyColum Column index of the property
   * @return Regex pattern for next word anchor
   */
  private String getNextStringPattern(String[] rowSplitSpace, int propertyColum) {
    if (propertyColum == rowSplitSpace.length - 1) {
      // Property is at the of the line
      return "$";
    } else {
      if (isNonCaptureGroup(rowSplitSpace, propertyColum, 1)) {
        return "\\s+" + rowSplitSpace[propertyColum + 1];
      } else {
        return "\\s+" + Pattern.quote(rowSplitSpace[propertyColum + 1]);
      }
    }
  }

  /**
   * Checks if a word is a non-capturing regex group pattern.
   *
   * @param rowSplitSpace Words from the template line
   * @param propertyColum Base column index
   * @param addValue      Offset to check (typically -1 or +1)
   * @return true if the word is a non-capture group like (?:option1|option2)
   */
  private boolean isNonCaptureGroup(String[] rowSplitSpace, int propertyColum, int addValue) {
    return rowSplitSpace[propertyColum + addValue].startsWith("(?:")
        && rowSplitSpace[propertyColum + addValue].endsWith(")");
  }

  /**
   * Wraps a regex pattern in capturing parentheses.
   *
   * @param regex The regex pattern to wrap
   * @return Pattern wrapped in parentheses for capture group
   */
  private String addBraces(String regex) {
    return "(" + regex + ")";
  }

  public List<PropertyWithOptionsConfiguration> getPropertyWithOptionsConfiguration() {
    return this.propertyOptionsList;
  }

  /**
   * Returns the number of columns (words) in the template line containing a property.
   *
   * @param property The property configuration
   * @return Number of space-separated words in the line
   */
  public int getColumnNoOnProperty(PropertyWithOptionsConfiguration property) {
    return templateLines[property.getLineNo()].split("\\s+").length;
  }

  /** The line of a property in the original text of the template, counted from 1. */
  int getOriginalLine(PropertyWithOptionsConfiguration property) {
    return originalLine(property.getLineNo());
  }

}
