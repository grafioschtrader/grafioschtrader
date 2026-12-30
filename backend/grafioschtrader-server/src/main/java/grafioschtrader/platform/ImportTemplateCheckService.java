package grafioschtrader.platform;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.User;
import grafiosch.exceptions.ResourceNotFoundException;
import grafioschtrader.entities.ImportTransactionPlatform;
import grafioschtrader.entities.ImportTransactionPos;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.entities.Security;
import grafioschtrader.platformimport.FormTemplateCheck;
import grafioschtrader.platformimport.ImportAmountCheck;
import grafioschtrader.platformimport.ParsedTemplateState;
import grafioschtrader.platformimport.TemplateFinding;
import grafioschtrader.platformimport.TemplateFindingCode;
import grafioschtrader.platformimport.TemplateFindingCode.Severity;
import grafioschtrader.platformimport.csv.TemplateConfigurationAndStateCsv;
import grafioschtrader.platformimport.pdf.ImportTransactionHelperPdf;
import grafioschtrader.platformimport.pdf.ParseFormInputPDFasTXT;
import grafioschtrader.platformimport.pdf.TemplateConfigurationPDFasTXT;
import grafioschtrader.platformimport.pdf.TemplateMatch;
import grafioschtrader.platformimport.pdf.TemplateMatch.Outcome;
import grafioschtrader.repository.ImportTransactionPlatformJpaRepository;
import grafioschtrader.repository.ImportTransactionTemplateJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.types.TemplateFormatType;
import grafioschtrader.types.TransactionType;

/**
 * Tells what an import would make of the text of a PDF document, with the stored templates of a group and optionally
 * with a draft that is not stored. It uses the matching, the choice of the template and the calculation of the import
 * and changes nothing.
 */
@Service
public class ImportTemplateCheckService {

  /** The line GT-PDF-Transform puts before every document. */
  private static final Pattern TRANSFORM_HEADER = Pattern.compile("(?m)^\\[\\d+\\|.*\\][ \\t]*$");

  private static final int MAX_PARTIAL_MATCHES = 10;

  private static final List<String> REQUIRED_VALUES = List.of("datetime", "transType", "cac", "ta");

  private final ImportTransactionPlatformJpaRepository platforms;
  private final ImportTransactionTemplateJpaRepository templates;
  private final SecurityJpaRepository securities;
  private final MessageSource messageSource;

  public ImportTemplateCheckService(ImportTransactionPlatformJpaRepository platforms,
      ImportTransactionTemplateJpaRepository templates, SecurityJpaRepository securities, MessageSource messageSource) {
    this.platforms = platforms;
    this.templates = templates;
    this.securities = securities;
    this.messageSource = messageSource;
  }

  /** What an import would use for a document. */
  public enum RecognizedBy {
    DRAFT, STORED, NONE,
    /** The time was over before all templates were tried. */
    INCOMPLETE
  }

  /** What can be said about a document. */
  public enum DocumentFindingCode {
    NOT_RECOGNIZED(Severity.ERROR), OTHER_TEMPLATE_WINS(Severity.ERROR), NO_TEMPLATE_VALID_AT_DATE(Severity.ERROR),
    EMPTY_REQUIRED_VALUE(Severity.ERROR), REPLACES_OTHER_TEMPLATE(Severity.WARNING),
    AMBIGUOUS_VALID_SINCE(Severity.WARNING), AMOUNT_DIFFERENCE(Severity.WARNING), SECURITY_NOT_FOUND(Severity.WARNING),
    UNITS_FROM_HOLDINGS(Severity.WARNING), REGEX_SLOW(Severity.WARNING), STORED_TEMPLATE_BROKEN(Severity.WARNING),
    COLUMN_MISSING(Severity.ERROR), COLUMN_AMBIGUOUS(Severity.ERROR), VALUE_NOT_READABLE(Severity.ERROR),
    LINE_INCOMPLETE(Severity.ERROR);

    private final Severity severity;

    DocumentFindingCode(Severity severity) {
      this.severity = severity;
    }
  }

  /**
   * A finding with its text in the language of the user.
   *
   * @param line line of the template it concerns, counted from 1, otherwise null
   */
  public record Finding(String code, Severity severity, Integer line, String message) {
  }

  /** The security that belongs to the values of a document. */
  public record FoundSecurity(String name, String isin, String currency) {
  }

  /** The values one template read and what GT calculates from them. */
  public record Result(List<Map<String, Object>> rows, TransactionType transactionType, Double calculatedAmount,
      Double difference, ImportAmountCheck.Status amountStatus, ImportAmountCheck.Reason notCalculableReason,
      FoundSecurity security) {
  }

  /**
   * A template that matches a document.
   *
   * @param idImportTemplate null for the draft
   * @param exclusion        why it cannot be chosen, null when it can
   */
  public record Candidate(boolean draft, Integer idImportTemplate, String purpose, LocalDate validSince,
      LocalDateTime documentDate, TemplateMatch.Exclusion exclusion) {
  }

  /** Where the matching of a template ended: the last field found, the one expected next and its line. */
  public record StoppedAt(Integer idImportTemplate, String purpose, String lastField, String nextField, int nextLine) {
  }

  /**
   * The result for one document.
   *
   * @param result         values of the template an import would use
   * @param draftResult    values of the draft when it matches but another template is used
   * @param stoppedAt      where the draft failed
   * @param partialMatches without a draft, where the stored templates failed, the ones that came furthest first
   */
  public record DocumentCheck(RecognizedBy recognizedBy, Result result, Result draftResult, List<Candidate> candidates,
      StoppedAt stoppedAt, List<StoppedAt> partialMatches, List<Finding> findings) {
  }

  /** The result of a check. With an error in the findings of the draft the documents were not matched. */
  public record TemplateCheck(List<Finding> findings, List<DocumentCheck> documents) {
  }

  /** Whether the text consists of several documents of GT-PDF-Transform. */
  public static boolean containsSeveralDocuments(String document) {
    return TRANSFORM_HEADER.matcher(document).results().count() > 1;
  }

  /**
   * Checks the text of one document with the stored templates, for the dialog of the user interface.
   *
   * @param form text and id of the group; receives the result
   */
  @Transactional(readOnly = true)
  public FormTemplateCheck checkForm(FormTemplateCheck form, User user) {
    ImportTransactionPlatform platform = getPlatform(form.getIdTransactionImportPlatform());
    ParseFormInputPDFasTXT parser = parse(prepare(form.getPdfAsTxt(), platform),
        ImportTransactionHelperPdf.readTemplates(storedPdfTemplates(platform), user.createAndGetJavaLocale()));
    TemplateMatch chosen = parser.getChosen();
    if (chosen == null) {
      form.setFailedParseTemplateStateList(parser.getLastMatchingProperties());
    } else {
      ImportTransactionPos position = createPosition(chosen, user);
      form.setAmountStatus(ImportAmountCheck.of(position).status());
      form.setImportTransactionPos(position);
      form.setSuccessParsedTemplateState(
          new ParsedTemplateState(chosen.getTemplate().getTemplatePurpose(), chosen.getTemplate().getValidSince()));
    }
    return form;
  }

  /**
   * Checks documents with the stored PDF templates of a group and a draft.
   *
   * @param idPlatform the group
   * @param documents  texts of the documents
   * @param draft      the draft with the id of its group, null for the stored templates alone. With the id of a stored
   *                   template it takes its place.
   * @param user       the user whose locale and tenant count
   */
  @Transactional(readOnly = true)
  public TemplateCheck check(Integer idPlatform, List<String> documents, ImportTransactionTemplate draft, User user) {
    ImportTransactionPlatform platform = getPlatform(idPlatform);
    Locale locale = user.createAndGetJavaLocale();
    List<Finding> findings = draft == null ? List.of() : checkRules(draft, locale);
    if (findings.stream().anyMatch(finding -> finding.severity() == Severity.ERROR)) {
      return new TemplateCheck(findings, List.of());
    }
    List<ImportTransactionTemplate> stored = storedPdfTemplates(platform);
    List<ImportTransactionTemplate> competing = new ArrayList<>(stored);
    if (draft != null) {
      competing.removeIf(template -> template.getId().equals(draft.getId()));
      competing.add(draft);
    }
    List<ImportTransactionTemplate> broken = new ArrayList<>();
    var context = new Context(draft, stored, ImportTransactionHelperPdf.readTemplates(competing, locale, broken::add),
        broken, user, locale);
    return new TemplateCheck(findings,
        documents.stream().map(document -> checkDocument(prepare(document, platform), context)).toList());
  }

  /** What is the same for all documents of a check. */
  private record Context(ImportTransactionTemplate draft, List<ImportTransactionTemplate> stored,
      Map<TemplateConfigurationPDFasTXT, ImportTransactionTemplate> competing, List<ImportTransactionTemplate> broken,
      User user, Locale locale) {
  }

  /**
   * Checks the rules a template has to obey to be saved, without a document. A key that is in use is not reported: it
   * depends on the content of the other template whether that is an error.
   *
   * @param draft the draft with the id of its group; receives the purpose named in its text
   * @return the errors, empty when the draft can be saved
   */
  public List<Finding> findErrors(ImportTransactionTemplate draft, User user) {
    return checkRules(draft, user.createAndGetJavaLocale()).stream()
        .filter(finding -> finding.severity() == Severity.ERROR
            && !finding.code().equals(TemplateFindingCode.KEY_NOT_UNIQUE.name()))
        .toList();
  }

  /**
   * Checks the rules a template has to obey.
   *
   * @param draft the template with the id of its group; receives the purpose named in its text
   */
  List<Finding> checkRules(ImportTransactionTemplate draft, Locale locale) {
    List<TemplateFinding> findings = new ArrayList<>(readRules(draft, locale));
    if (!draft.copyPurposeInTextToFieldPurpose() || draft.getTemplatePurpose().isBlank()
        || draft.getTemplatePurpose().length() > ImportTransactionTemplate.MAX_LENGTH_PURPOSE) {
      findings.add(TemplateFinding.of(TemplateFindingCode.PURPOSE_INVALID, null,
          ImportTransactionTemplate.CONF_TEMPLATE_PURPOSE, ImportTransactionTemplate.MAX_LENGTH_PURPOSE));
    }
    templates.findByKeyOf(draft).filter(other -> !other.getId().equals(draft.getId())).ifPresent(other -> findings
        .add(TemplateFinding.of(TemplateFindingCode.KEY_NOT_UNIQUE, null, "validSince", other.getTemplatePurpose())));
    return findings.stream().map(finding -> new Finding(finding.code().name(), finding.code().getSeverity(),
        finding.line(), describe(finding, locale))).toList();
  }

  private List<TemplateFinding> readRules(ImportTransactionTemplate template, Locale locale) {
    if (template.getTemplateFormatType() != TemplateFormatType.CSV) {
      return new TemplateConfigurationPDFasTXT(template, locale).parseTemplate();
    }
    if (TemplateConfigurationAndStateCsv.containsBookingText(template.getTemplateAsTxt())
        || platformImport(getPlatform(template.getIdTransactionImportPlatform())).hasOwnCsvReader()) {
      // The general rules do not apply to such a template either
      return List.of(TemplateFinding.of(TemplateFindingCode.OWN_CSV_IMPORT, null, null));
    }
    return new TemplateConfigurationAndStateCsv(template, locale,
        templates.getTemplateIdPurposeCsv(template.getIdTransactionImportPlatform())).parseTemplate();
  }

  /** The message with the field it is about, because several findings have the same message. */
  private String describe(TemplateFinding finding, Locale locale) {
    String message = messageSource.getMessage(finding.messageKey(), finding.arguments().toArray(), locale);
    return finding.field() == null ? message : finding.field() + ": " + message;
  }

  private DocumentCheck checkDocument(String document, Context context) {
    ParseFormInputPDFasTXT parser = parse(document, context.competing());
    TemplateMatch chosen = parser.getChosen();
    TemplateMatch draft = parser.getMatches().stream()
        .filter(match -> context.draft() != null && match.getTemplate() == context.draft()).findFirst().orElse(null);
    boolean draftMatches = draft != null && draft.getOutcome() == Outcome.MATCHES;
    RecognizedBy recognizedBy = parser.isIncomplete() ? RecognizedBy.INCOMPLETE
        : chosen == null ? RecognizedBy.NONE : chosen == draft ? RecognizedBy.DRAFT : RecognizedBy.STORED;

    Findings findings = createFindings(context.locale());
    addSelectionFindings(findings, parser, context, draft, document);
    Result result = chosen == null ? null : createResult(chosen, context.user(), findings);
    Result draftResult = draftMatches && chosen != draft ? createResult(draft, context.user(), findings) : null;
    return new DocumentCheck(recognizedBy, result, draftResult,
        parser.getMatches().stream().filter(match -> match.getOutcome() == Outcome.MATCHES)
            .map(match -> candidate(match, match == draft)).toList(),
        draft == null || draftMatches ? null : stoppedAt(draft, true),
        draft == null && recognizedBy == RecognizedBy.NONE ? partialMatches(parser) : List.of(), findings.list);
  }

  /** What the choice of the template has to say; the values of the documents are not concerned. */
  private void addSelectionFindings(Findings findings, ParseFormInputPDFasTXT parser, Context context,
      TemplateMatch draft, String document) {
    TemplateMatch chosen = parser.getChosen();
    if (parser.isNoTemplateValidAtDate()) {
      findings.add(DocumentFindingCode.NO_TEMPLATE_VALID_AT_DATE);
    }
    if (draft != null && !parser.isIncomplete()) {
      if (draft.getOutcome() != Outcome.MATCHES) {
        findings.add(DocumentFindingCode.NOT_RECOGNIZED);
      } else if (chosen != null && chosen != draft) {
        findings.add(DocumentFindingCode.OTHER_TEMPLATE_WINS, label(chosen.getTemplate()));
      } else if (chosen == draft) {
        TemplateMatch before = parse(document,
            ImportTransactionHelperPdf.readTemplates(context.stored(), context.locale())).getChosen();
        if (before != null && !before.getTemplate().getId().equals(context.draft().getId())) {
          findings.add(DocumentFindingCode.REPLACES_OTHER_TEMPLATE, label(before.getTemplate()));
        }
      }
    }
    if (chosen != null && parser.getMatches().stream()
        .filter(match -> match != chosen && match.getOutcome() == Outcome.MATCHES && match.getExclusion() == null)
        .anyMatch(match -> Objects.equals(match.getTemplate().getValidSince(), chosen.getTemplate().getValidSince()))) {
      findings.add(DocumentFindingCode.AMBIGUOUS_VALID_SINCE);
    }
    parser.getMatches().stream().filter(match -> match.getOutcome() == Outcome.TOO_SLOW)
        .forEach(match -> findings.add(DocumentFindingCode.REGEX_SLOW, label(match.getTemplate())));
    context.broken().forEach(template -> findings.add(DocumentFindingCode.STORED_TEMPLATE_BROKEN, label(template)));
  }

  private Result createResult(TemplateMatch match, User user, Findings findings) {
    // Creating the position converts the values, therefore the ones of the document are taken before
    List<Map<String, Object>> rows = match.getRows();
    return createResult(rows,
        match.getExclusion() == TemplateMatch.Exclusion.NO_TRANSACTION_TYPE ? null : createPosition(match, user),
        findings);
  }

  /**
   * Calculates an import position and collects what the user should know about it.
   *
   * @param rows     the values as they were read
   * @param position the position created from them, null when the transaction type is unknown
   * @param findings receives the findings
   */
  Result createResult(List<Map<String, Object>> rows, ImportTransactionPos position, Findings findings) {
    REQUIRED_VALUES.stream().filter(field -> isEmpty(rows.getFirst().get(field)))
        .forEach(field -> findings.add(DocumentFindingCode.EMPTY_REQUIRED_VALUE, field));
    if (position == null) {
      return new Result(rows, null, null, null, null, null, null);
    }
    ImportAmountCheck amount = ImportAmountCheck.of(position);
    if (amount.status() == ImportAmountCheck.Status.DIFFERENT) {
      findings.add(DocumentFindingCode.AMOUNT_DIFFERENCE, amount.difference());
    } else if (amount.reason() == ImportAmountCheck.Reason.UNITS_FROM_HOLDINGS) {
      findings.add(DocumentFindingCode.UNITS_FROM_HOLDINGS);
    }
    Security security = position.getSecurity();
    if (security == null && amount.reason() != ImportAmountCheck.Reason.CASH_BOOKING) {
      findings.add(DocumentFindingCode.SECURITY_NOT_FOUND);
    }
    return new Result(rows, position.getTransactionType(), amount.calculatedAmount(), amount.difference(),
        amount.status(), amount.reason(),
        security == null ? null : new FoundSecurity(security.getName(), security.getIsin(), security.getCurrency()));
  }

  private static boolean isEmpty(Object value) {
    return value == null || value instanceof String text && text.isBlank();
  }

  private ImportTransactionPos createPosition(TemplateMatch match, User user) {
    ImportTransactionPos position = ImportTransactionPos.createFromPdfText(match.getImportPropertiesList());
    TransactionImportHelper.setSecurityToImportWhenPossible(position, user.getIdTenant(), securities);
    return position;
  }

  private static Candidate candidate(TemplateMatch match, boolean draft) {
    ImportTransactionTemplate template = match.getTemplate();
    return new Candidate(draft, draft ? null : template.getId(), template.getTemplatePurpose(),
        template.getValidSince(), match.getDatetime(), match.getExclusion());
  }

  private static List<StoppedAt> partialMatches(ParseFormInputPDFasTXT parser) {
    return parser.getMatches().stream()
        .filter(match -> match.getOutcome() != Outcome.MATCHES && match.getLastMatchingField() != null)
        .sorted(Comparator.comparingInt(TemplateMatch::getProgress).reversed()).limit(MAX_PARTIAL_MATCHES)
        .map(match -> stoppedAt(match, false)).toList();
  }

  private static StoppedAt stoppedAt(TemplateMatch match, boolean draft) {
    return new StoppedAt(draft ? null : match.getTemplate().getId(), match.getTemplate().getTemplatePurpose(),
        match.getLastMatchingField(), match.getNextField(), match.getNextFieldLine());
  }

  private static String label(ImportTransactionTemplate template) {
    return template.getTemplatePurpose() + (template.getId() == null ? "" : " (" + template.getId() + ")");
  }

  private static ParseFormInputPDFasTXT parse(String document,
      Map<TemplateConfigurationPDFasTXT, ImportTransactionTemplate> competing) {
    ParseFormInputPDFasTXT parser = new ParseFormInputPDFasTXT(document, competing);
    parser.parseInput();
    return parser;
  }

  /** Removes the header of GT-PDF-Transform and repairs the text as the import of the platform does. */
  private String prepare(String document, ImportTransactionPlatform platform) {
    Matcher header = TRANSFORM_HEADER.matcher(document);
    String text = header.find() && document.substring(0, header.start()).isBlank() ? document.substring(header.end())
        : document;
    return platformImport(platform).cleanPdfText(text.stripLeading());
  }

  private IPlatformTransactionImport platformImport(ImportTransactionPlatform platform) {
    return IPlatformTransactionImport.select(platforms.getPlatformTransactionImport(),
        platform.getIdCsvImportImplementation());
  }

  private ImportTransactionPlatform getPlatform(Integer idPlatform) {
    return platforms.findById(idPlatform).orElseThrow(() -> new ResourceNotFoundException(idPlatform));
  }

  private List<ImportTransactionTemplate> storedPdfTemplates(ImportTransactionPlatform platform) {
    return templates.findByIdTransactionImportPlatformAndTemplateFormatTypeOrderByTemplatePurpose(platform.getId(),
        TemplateFormatType.PDF.getValue());
  }

  /** Starts the findings about a document or a line, with texts in the language of the user. */
  Findings createFindings(Locale locale) {
    return new Findings(messageSource, locale);
  }

  /** Collects the findings about one document. */
  static final class Findings {
    private final List<Finding> list = new ArrayList<>();
    private final MessageSource messageSource;
    private final Locale locale;

    private Findings(MessageSource messageSource, Locale locale) {
      this.messageSource = messageSource;
      this.locale = locale;
    }

    List<Finding> list() {
      return list;
    }

    void add(DocumentFindingCode code, Object... arguments) {
      list.add(new Finding(code.name(), code.severity, null, messageSource.getMessage(
          "gt.imptemplate.check." + code.name().toLowerCase(Locale.ROOT).replace('_', '.'), arguments, locale)));
    }
  }
}
