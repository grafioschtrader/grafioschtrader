package grafioschtrader.platformimport.pdf;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.platformimport.ImportProperties;

/** What one template made of a document. */
public class TemplateMatch {

  /** How the matching ended. */
  public enum Outcome {
    /** All required fields were found. */
    MATCHES,
    /** A required field was not found. */
    NOT_MATCHING,
    /** The template used up its time. */
    TOO_SLOW,
    /** The time of the document was over before the template was finished. */
    NOT_FINISHED
  }

  /** Why a matching template cannot be chosen. */
  public enum Exclusion {
    NO_TRANSACTION_TYPE, NO_DATE, NOT_YET_VALID
  }

  private final FormInputTemplateMatchState state;
  private final Outcome outcome;
  private Exclusion exclusion;

  TemplateMatch(FormInputTemplateMatchState state, Outcome outcome) {
    this.state = state;
    this.outcome = outcome;
  }

  public Outcome getOutcome() {
    return outcome;
  }

  public Exclusion getExclusion() {
    return exclusion;
  }

  void setExclusion(Exclusion exclusion) {
    this.exclusion = exclusion;
  }

  public ImportTransactionTemplate getTemplate() {
    return state.getTemplateConfigurationPDFasTXT().getImportTransactionTemplate();
  }

  /** The values of the document, one entry for each row of a table. */
  public List<ImportProperties> getImportPropertiesList() {
    return state.getImportPropertiesList();
  }

  /** The values by field name as they were read, before anything is converted or summed up. */
  public List<Map<String, Object>> getRows() {
    return state.getImportPropertiesList().stream().map(ImportProperties::getFieldValues).toList();
  }

  /** The date and time that was read, null without one. */
  public LocalDateTime getDatetime() {
    return state.getImportPropertiesList().getFirst().getDatetime();
  }

  public String getLastMatchingField() {
    return state.getLastMatchingProperty();
  }

  /** The field the matching waited for when the document ended. */
  public String getNextField() {
    return state.getNextProperty().getFieldName();
  }

  /** The line of {@link #getNextField()} in the original text of the template. */
  public int getNextFieldLine() {
    return state.getTemplateConfigurationPDFasTXT().getOriginalLine(state.getNextProperty());
  }

  /** Number of fields up to the one the matching stopped at. */
  public int getProgress() {
    return state.getPropertyIndex();
  }

  /** Date from which the template is valid; a template without one is always valid. */
  LocalDate getValidSince() {
    LocalDate validSince = getTemplate().getValidSince();
    return validSince == null ? LocalDate.MIN : validSince;
  }
}
