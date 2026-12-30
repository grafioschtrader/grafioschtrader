package grafioschtrader.platformimport.pdf;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import grafioschtrader.common.GuardedText;
import grafioschtrader.entities.ImportTransactionPosFailed;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.platformimport.FailedParsedTemplateState;
import grafioschtrader.platformimport.ImportProperties;
import grafioschtrader.platformimport.ImportTextLines;

/**
 * Parses PDF text input against multiple transaction import templates simultaneously to extract financial transaction
 * data.
 *
 * <p>
 * This class attempts to match PDF document text against all available templates for a trading platform, determining
 * which template best fits the document structure. It handles both required and optional fields, and resolves conflicts
 * when multiple templates match the same document.
 * </p>
 *
 * <h3>Multi-Template Matching</h3>
 * <p>
 * The parser tries every template, which enables:
 * </p>
 * <ul>
 * <li>Automatic template selection based on document content</li>
 * <li>Fallback to alternative templates if primary template fails</li>
 * <li>Conflict resolution using template validity dates</li>
 * <li>Detailed error reporting showing how far each template progressed</li>
 * </ul>
 *
 * <h3>Two-Phase Parsing</h3>
 * <p>
 * Parsing occurs in two phases:
 * </p>
 * <ol>
 * <li><b>Required Properties</b> - All mandatory fields must match for template to be considered</li>
 * <li><b>Optional Properties</b> - Additional fields are parsed to complete transaction data</li>
 * </ol>
 *
 * <h3>Template Selection Logic</h3>
 * <p>
 * When multiple templates match the same document:
 * </p>
 * <ul>
 * <li>Templates that became valid before or on the transaction date are considered</li>
 * <li>The most recent valid template is selected</li>
 * <li>This handles document format changes over time</li>
 * </ul>
 *
 * <h3>Error Handling</h3>
 * <p>
 * When parsing fails, the class provides detailed diagnostic information showing:
 * </p>
 * <ul>
 * <li>Which templates were attempted</li>
 * <li>The last successfully matched field for each template</li>
 * <li>Template purposes and validity dates for troubleshooting</li>
 * </ul>
 *
 * <h3>Text Preprocessing</h3>
 * <p>
 * Input text is automatically normalized by removing empty lines, standardizing line endings, and collapsing multiple
 * spaces to ensure consistent parsing.
 * </p>
 */
public class ParseFormInputPDFasTXT {

  private static final Logger log = LoggerFactory.getLogger(ParseFormInputPDFasTXT.class);

  /** Original PDF text input to be parsed. */
  private String inputString;

  /** Map of available templates and their configurations for this parsing session. */
  private Map<TemplateConfigurationPDFasTXT, ImportTransactionTemplate> templateScannedMap;

  /** Normalized input text split into individual lines for processing. */
  private String[] formInputLines;

  /** The result of each template, in the order of the templates. */
  private final List<TemplateMatch> matches = new ArrayList<>();

  private final MatchTimeLimit timeLimit;

  private TemplateMatch chosen;
  private boolean noTemplateValidAtDate;

  /**
   * Creates a new PDF form parser with the specified input text and available templates.
   *
   * @param inputString        PDF text content to be parsed for transaction data
   * @param templateScannedMap Map of template configurations to import templates
   */
  public ParseFormInputPDFasTXT(String inputString,
      Map<TemplateConfigurationPDFasTXT, ImportTransactionTemplate> templateScannedMap) {
    this(inputString, templateScannedMap, new MatchTimeLimit());
  }

  /**
   * Creates a new PDF form parser with its own time limit.
   *
   * @param inputString        PDF text content to be parsed for transaction data
   * @param templateScannedMap Map of template configurations to import templates
   * @param timeLimit          the time for this document
   */
  public ParseFormInputPDFasTXT(String inputString,
      Map<TemplateConfigurationPDFasTXT, ImportTransactionTemplate> templateScannedMap, MatchTimeLimit timeLimit) {
    this.inputString = inputString;
    this.templateScannedMap = templateScannedMap;
    this.timeLimit = timeLimit;
  }

  /**
   * Parses the input text using all available templates to extract transaction properties.
   *
   * @return List of ImportProperties if parsing succeeded, null if no template matched
   */
  public List<ImportProperties> parseInput() {
    return parseInput(null);
  }

  /**
   * Parses the input text with an optional file number for tracking multiple documents. Processes the text through all
   * available templates and returns the best match.
   *
   * @param fileNumber Optional file identifier for batch processing
   * @return List of ImportProperties if parsing succeeded, null if no template matched
   */
  public List<ImportProperties> parseInput(Integer fileNumber) {
    formInputLines = ImportTextLines.of(inputString, true).lines();
    templateScannedMap.keySet().forEach(configuration -> matches.add(match(configuration, fileNumber)));
    if (isIncomplete()) {
      return null;
    }
    chosen = choose();
    return chosen == null ? null : chosen.getImportPropertiesList();
  }

  /** The result of each template, in the order of the templates. */
  public List<TemplateMatch> getMatches() {
    return matches;
  }

  /** The template an import uses, null when there is none. */
  public TemplateMatch getChosen() {
    return chosen;
  }

  /** Whether the time was over before all templates were tried, so that nobody knows which one is the right one. */
  public boolean isIncomplete() {
    return matches.stream().anyMatch(match -> match.getOutcome() == TemplateMatch.Outcome.NOT_FINISHED);
  }

  /** Whether several templates match the document, but none is valid at its date. */
  public boolean isNoTemplateValidAtDate() {
    return noTemplateValidAtDate;
  }

  /**
   * Returns the template that successfully parsed the given transaction properties. Used to identify which template
   * configuration matched the document.
   *
   * @param importPropertiesList The transaction properties that were successfully parsed
   * @return The import transaction template that generated these properties
   */
  public ImportTransactionTemplate getSuccessTemplate(List<ImportProperties> importPropertiesList) {
    return matches.stream().filter(match -> match.getImportPropertiesList() == importPropertiesList).findFirst()
        .orElseThrow().getTemplate();
  }

  /**
   * Generates failure records for transaction import tracking when parsing fails. Creates diagnostic information
   * showing the progress of each attempted template.
   *
   * @param idTransactionPos Transaction position ID for error tracking
   * @return List of failure records with template IDs and last matched properties
   */
  public List<ImportTransactionPosFailed> getImportTransactionPosFailed(Integer idTransactionPos) {
    List<ImportTransactionPosFailed> importTransactionPosFailedList = new ArrayList<>();
    for (TemplateMatch match : matches) {
      importTransactionPosFailedList.add(new ImportTransactionPosFailed(idTransactionPos,
          match.getTemplate().getIdTransactionImportTemplate(), match.getLastMatchingField()));
    }
    return importTransactionPosFailedList;
  }

  /**
   * Returns diagnostic information about parsing failures for troubleshooting. Shows the last successfully matched
   * property for each attempted template.
   *
   * @return List of failed template states with progress information
   */
  public List<FailedParsedTemplateState> getLastMatchingProperties() {
    List<FailedParsedTemplateState> failedParseTemplateStateList = new ArrayList<>();
    for (TemplateMatch match : matches) {
      failedParseTemplateStateList.add(new FailedParsedTemplateState(match.getTemplate().getTemplatePurpose(),
          match.getTemplate().getValidSince(), match.getLastMatchingField()));
    }
    return failedParseTemplateStateList;
  }

  /**
   * Matches the document with one template. Whatever goes wrong concerns this template only.
   *
   * @param configuration the template
   * @param fileNumber    Optional file identifier for batch processing
   */
  private TemplateMatch match(TemplateConfigurationPDFasTXT configuration, Integer fileNumber) {
    FormInputTemplateMatchState state = new FormInputTemplateMatchState(configuration, fileNumber, timeLimit);
    if (timeLimit.isDocumentOver()) {
      return new TemplateMatch(state, TemplateMatch.Outcome.NOT_FINISHED);
    }
    timeLimit.startTemplate();
    try {
      for (int row = 0; row < formInputLines.length && !state.isFormMatches(); row++) {
        state.matchTemplatesProperties(formInputLines, row);
      }
      if (state.isFormMatches()) {
        state.scanForOptionalProperties(formInputLines);
        return new TemplateMatch(state, TemplateMatch.Outcome.MATCHES);
      }
    } catch (GuardedText.TooSlowException | StackOverflowError e) {
      log.warn("Import template {} takes too long for a document",
          configuration.getImportTransactionTemplate().getIdTransactionImportTemplate());
      return new TemplateMatch(state,
          timeLimit.isDocumentOver() ? TemplateMatch.Outcome.NOT_FINISHED : TemplateMatch.Outcome.TOO_SLOW);
    } catch (Exception e) {
      // For example a value in a table that cannot be converted; its text does not belong in the log
      log.debug("Import template {} failed on a document: {}",
          configuration.getImportTransactionTemplate().getIdTransactionImportTemplate(), e.getClass().getSimpleName());
    }
    return new TemplateMatch(state, TemplateMatch.Outcome.NOT_MATCHING);
  }

  /**
   * Chooses the template for the document. The only one that matches is taken regardless of its date. Among several,
   * the one that became valid last before or on the day of the document wins. With the same date the one saved first
   * wins, a template that is not saved comes last.
   *
   * @return the chosen template, null when none can be used
   */
  private TemplateMatch choose() {
    List<TemplateMatch> candidates = new ArrayList<>();
    for (TemplateMatch match : matches) {
      if (match.getOutcome() == TemplateMatch.Outcome.MATCHES) {
        if (match.getImportPropertiesList().getFirst().getTransactionType() == null) {
          match.setExclusion(TemplateMatch.Exclusion.NO_TRANSACTION_TYPE);
        } else {
          candidates.add(match);
        }
      }
    }
    if (candidates.size() < 2) {
      return candidates.isEmpty() ? null : candidates.getFirst();
    }
    candidates.forEach(ParseFormInputPDFasTXT::excludeByDate);
    TemplateMatch latest = candidates.stream().filter(match -> match.getExclusion() == null)
        .max(Comparator.comparing(TemplateMatch::getValidSince).thenComparing(
            match -> match.getTemplate().getIdTransactionImportTemplate(),
            Comparator.nullsFirst(Comparator.reverseOrder())))
        .orElse(null);
    noTemplateValidAtDate = latest == null;
    return latest;
  }

  private static void excludeByDate(TemplateMatch match) {
    if (match.getDatetime() == null) {
      match.setExclusion(TemplateMatch.Exclusion.NO_DATE);
    } else if (match.getValidSince().isAfter(match.getDatetime().toLocalDate())) {
      match.setExclusion(TemplateMatch.Exclusion.NOT_YET_VALID);
    }
  }
}
