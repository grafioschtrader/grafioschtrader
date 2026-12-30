package grafioschtrader.mcp;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.apache.commons.lang3.EnumUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import grafiosch.BaseConstants;
import grafiosch.common.UserAccessHelper;
import grafiosch.entities.User;
import grafioschtrader.connector.instrument.generic.ConnectorDraftException;
import grafioschtrader.connector.instrument.generic.ConnectorDraftReader;
import grafioschtrader.entities.ImportTransactionPlatform;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.platform.ImportCsvTemplateCheckService;
import grafioschtrader.platform.ImportTemplateCheckService;
import grafioschtrader.platform.ImportTemplateSaveService;
import grafioschtrader.repository.ImportTransactionPlatformJpaRepository;
import grafioschtrader.repository.ImportTransactionTemplateJpaRepository;
import grafioschtrader.types.TemplateCategory;
import grafioschtrader.types.TemplateFormatType;

/** Does the work of {@link GTMcpImportTemplateTools} and checks what a client sends. */
@Service
@ConditionalOnProperty(prefix = "gt.use", name = "mcp", havingValue = "true")
public class McpImportTemplateToolService {

  private static final Logger log = LoggerFactory.getLogger(McpImportTemplateToolService.class);

  static final String GUIDE = "importtemplate/guide-%s.md";

  /** Reason of a refused id. */
  private static final String LIST_HINT = GTMcpImportTemplateTools.LIST_TOOL;

  private static final int MAX_DOCUMENTS = 5;
  private static final int MAX_DOCUMENT_LENGTH = 20_000;
  private static final int MAX_CSV_DATA_LINES = 50;

  private final ImportTransactionPlatformJpaRepository platforms;
  private final ImportTransactionTemplateJpaRepository templates;
  private final ImportTemplateCheckService checkService;
  private final ImportCsvTemplateCheckService csvCheckService;
  private final ImportTemplateSaveService saveService;

  public McpImportTemplateToolService(ImportTransactionPlatformJpaRepository platforms,
      ImportTransactionTemplateJpaRepository templates, ImportTemplateCheckService checkService,
      ImportCsvTemplateCheckService csvCheckService, ImportTemplateSaveService saveService) {
    this.platforms = platforms;
    this.templates = templates;
    this.checkService = checkService;
    this.csvCheckService = csvCheckService;
    this.saveService = saveService;
  }

  /**
   * A template group.
   *
   * @param savesDirectly whether a change by the current user takes effect without a change request
   * @param templates     number of templates by document type
   */
  public record GroupInfo(Integer idTemplateGroup, String name, boolean savesDirectly,
      Map<TemplateFormatType, Long> templates) {
  }

  /** A template without its text. */
  public record TemplateInfo(Integer idImportTemplate, String purpose, TemplateCategory category,
      TemplateFormatType documentType, String language, LocalDate validSince, Integer version) {
  }

  /** All groups or one group with its templates. */
  public record TemplateList(List<GroupInfo> templateGroups, List<TemplateInfo> importTemplates)
      implements McpToolExecutor.RowCount {
    @Override
    public int rowCount() {
      return templateGroups.size() + (importTemplates == null ? 0 : importTemplates.size());
    }
  }

  /** A stored template in the form of a draft. */
  public record StoredTemplate(Integer idTemplateGroup, Integer idImportTemplate, Integer version,
      ImportTemplateDraft draft) {
  }

  /**
   * What became of a template.
   *
   * @param idImportTemplate the stored template, null for a new one that is only requested
   * @param version          its version, for the next change
   */
  public record SavedTemplate(ImportTemplateSaveService.Outcome outcome, Integer idImportTemplate, Integer version,
      List<String> nextSteps) {
  }

  /** The guide on how to write a template. */
  public record Guide(TemplateFormatType documentType, String guide) {
  }

  TemplateList listImportTemplates(Integer idTemplateGroup) {
    User user = currentUser();
    if (idTemplateGroup != null) {
      ImportTransactionPlatform group = requireGroup(idTemplateGroup);
      List<ImportTransactionTemplate> members = templates
          .findByIdTransactionImportPlatformOrderByTemplatePurpose(idTemplateGroup);
      return new TemplateList(List.of(info(group, members, user)),
          members.stream()
              .map(template -> new TemplateInfo(template.getId(), template.getTemplatePurpose(),
                  template.getTemplateCategory(), template.getTemplateFormatType(), template.getTemplateLanguage(),
                  template.getValidSince(), template.getVersion()))
              .toList());
    }
    Map<Integer, List<ImportTransactionTemplate>> byGroup = templates.findAll().stream()
        .collect(Collectors.groupingBy(ImportTransactionTemplate::getIdTransactionImportPlatform));
    return new TemplateList(
        platforms.findAll().stream().sorted(Comparator.comparing(ImportTransactionPlatform::getName))
            .map(group -> info(group, byGroup.getOrDefault(group.getId(), List.of()), user)).toList(),
        null);
  }

  private static GroupInfo info(ImportTransactionPlatform group, List<ImportTransactionTemplate> members, User user) {
    return new GroupInfo(group.getId(), group.getName(),
        UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete(user, group), members.stream().collect(Collectors
            .groupingBy(ImportTransactionTemplate::getTemplateFormatType, TreeMap::new, Collectors.counting())));
  }

  StoredTemplate getImportTemplate(Integer idImportTemplate) {
    ImportTransactionTemplate template = requireTemplate(idImportTemplate);
    // The entity is detached here, so adding the purpose to its text changes nothing in the database
    template.replacePurposeInTemplateAsText();
    return new StoredTemplate(template.getIdTransactionImportPlatform(), template.getId(), template.getVersion(),
        new ImportTemplateDraft(template.getTemplateCategory(), template.getTemplateFormatType(),
            template.getTemplateLanguage(), template.getValidSince(), template.getTemplateAsTxt()));
  }

  Guide getImportTemplateGuide(String documentType) throws IOException {
    TemplateFormatType formatType = EnumUtils.getEnum(TemplateFormatType.class, documentType);
    if (formatType == null) {
      throw McpToolException.invalidArgument("documentType", "PDF, CSV");
    }
    return new Guide(formatType, new ClassPathResource(GUIDE.formatted(formatType.name().toLowerCase(Locale.ROOT)))
        .getContentAsString(StandardCharsets.UTF_8));
  }

  /**
   * Checks PDF documents with the templates of a group, or a CSV file with one template.
   *
   * @param idTemplateGroup  the group
   * @param documents        the texts of the documents
   * @param draft            the draft as the client sent it, null for the stored templates alone
   * @param idImportTemplate the stored template the draft replaces, null for a new one. Without a draft the stored
   *                         template for CSV to check
   * @return a {@link ImportTemplateCheckService.TemplateCheck} for PDF, a
   *         {@link ImportCsvTemplateCheckService.CsvTemplateCheck} for CSV
   */
  Object checkImportTemplate(Integer idTemplateGroup, List<String> documents, Map<String, Object> draft,
      Integer idImportTemplate) {
    requireGroup(idTemplateGroup);
    requireDocuments(documents);
    ImportTransactionTemplate template = draft != null
        ? createTemplate(readDraft(draft), idTemplateGroup, idImportTemplate)
        : idImportTemplate == null ? null : requireStoredCsvTemplate(idImportTemplate, idTemplateGroup);
    boolean csv = template != null && template.getTemplateFormatType() == TemplateFormatType.CSV;
    if (csv) {
      requireCsvDocument(documents);
    }
    try {
      if (csv) {
        return csvCheckService.check(template, draft == null, documents.getFirst(), currentUser());
      }
      return checkService.check(idTemplateGroup, documents, template, currentUser());
    } catch (RuntimeException e) {
      // The message can contain text of the document, so only the kind and the place of the failure are logged
      IllegalStateException withoutText = new IllegalStateException(e.getClass().getName());
      withoutText.setStackTrace(e.getStackTrace());
      log.error("Check of an import template failed", withoutText);
      throw new McpToolException(McpErrorCode.INTERNAL, "gt.imptemplate.check.failed");
    }
  }

  /**
   * Saves a draft as a new template of a group, or a request for it.
   *
   * @param idTemplateGroup the group
   * @param draft           the draft as the client sent it
   * @param reason          the reason of a request
   */
  SavedTemplate createImportTemplate(Integer idTemplateGroup, Map<String, Object> draft, String reason)
      throws Exception {
    User user = McpConnectorToolService.requireWritable();
    requireGroup(idTemplateGroup);
    requireReason(reason);
    ImportTransactionTemplate template = createSavableTemplate(draft, idTemplateGroup, null, user);
    try {
      return savedTemplate(saveService.create(template, reason, user));
    } catch (ImportTemplateSaveService.TooManyTemplatesException e) {
      // Not the SecurityException of the user interface: an assistant would be told that the object is not the user's
      throw new McpToolException(McpErrorCode.DOMAIN_ERROR, "gt.imptemplate.max.templates");
    }
  }

  /**
   * Replaces a stored template by a draft, or saves a request for it.
   *
   * @param idImportTemplate the stored template
   * @param version          its version when the client read it
   * @param draft            the complete draft as the client sent it
   * @param reason           the reason of a request
   */
  SavedTemplate updateImportTemplate(Integer idImportTemplate, Integer version, Map<String, Object> draft,
      String reason) throws Exception {
    User user = McpConnectorToolService.requireWritable();
    Integer idTemplateGroup = requireTemplate(idImportTemplate).getIdTransactionImportPlatform();
    requireReason(reason);
    ImportTransactionTemplate template = createSavableTemplate(draft, idTemplateGroup, idImportTemplate, user);
    return savedTemplate(saveService.update(idImportTemplate, version, template, reason, user));
  }

  private ImportTransactionTemplate createSavableTemplate(Map<String, Object> draft, Integer idTemplateGroup,
      Integer idImportTemplate, User user) {
    ImportTransactionTemplate template = createTemplate(readDraft(draft), idTemplateGroup, idImportTemplate);
    List<ImportTemplateCheckService.Finding> errors = checkService.findErrors(template, user);
    if (!errors.isEmpty()) {
      throw new McpToolException(McpErrorCode.INVALID_ARGUMENT, "gt.imptemplate.draft.errors")
          .with("parameter", "draft").with("findings", errors);
    }
    return template;
  }

  private static SavedTemplate savedTemplate(ImportTemplateSaveService.SaveResult result) {
    ImportTransactionTemplate stored = result.template();
    return new SavedTemplate(result.outcome(), stored == null ? null : stored.getId(),
        stored == null ? null : stored.getVersion(), List.of(nextStep(result.outcome())));
  }

  private static String nextStep(ImportTemplateSaveService.Outcome outcome) {
    return switch (outcome) {
    case CREATED, UPDATED -> """
        The template is in use from the next import on, for all users of the group. The user now imports the document \
        in GT and compares the transaction with it.""";
    case PROPOSED_NEW, PROPOSED_CHANGE -> """
        Only a data change request was saved. An import uses the template after the owner of the group, an \
        administrator or a privileged user has accepted the request in GT.""";
    case UNCHANGED_STORED -> "Nothing was saved: the stored template already has this content.";
    case UNCHANGED_REQUESTED -> """
        Nothing was saved: the user already has an open data change request with this content. It has no effect \
        before somebody accepts it in GT.""";
    };
  }

  private static void requireReason(String reason) {
    if (reason == null || reason.isBlank() || reason.length() > BaseConstants.FID_MAX_LETTERS) {
      throw McpToolException.invalidArgument("reason", "1 - " + BaseConstants.FID_MAX_LETTERS + " characters");
    }
  }

  private static void requireDocuments(List<String> documents) {
    if (documents == null || documents.isEmpty() || documents.size() > MAX_DOCUMENTS) {
      throw McpToolException.invalidArgument("documents", "1 - " + MAX_DOCUMENTS);
    }
    for (int i = 0; i < documents.size(); i++) {
      String document = documents.get(i);
      String parameter = "documents[" + i + "]";
      if (document == null || document.isBlank() || document.length() > MAX_DOCUMENT_LENGTH) {
        throw McpToolException.invalidArgument(parameter, "1 - " + MAX_DOCUMENT_LENGTH + " characters");
      }
      if (ImportTemplateCheckService.containsSeveralDocuments(document)) {
        throw new McpToolException(McpErrorCode.INVALID_ARGUMENT, "gt.imptemplate.check.several.documents")
            .with("parameter", parameter);
      }
    }
  }

  private static void requireCsvDocument(List<String> documents) {
    if (documents.size() > 1 || documents.getFirst().stripTrailing().lines().count() > MAX_CSV_DATA_LINES + 1) {
      throw McpToolException.invalidArgument("documents",
          "CSV: 1 text with the header and at most " + MAX_CSV_DATA_LINES + " lines");
    }
  }

  /** The stored template of the group, ready to be checked: its purpose is part of the text like in a draft. */
  private ImportTransactionTemplate requireStoredCsvTemplate(Integer idImportTemplate, Integer idTemplateGroup) {
    ImportTransactionTemplate template = requireTemplate(idImportTemplate);
    if (!idTemplateGroup.equals(template.getIdTransactionImportPlatform())
        || template.getTemplateFormatType() != TemplateFormatType.CSV) {
      throw McpToolException.invalidArgument("idImportTemplate",
          "without draft a CSV template of the group " + idTemplateGroup);
    }
    // Detached like in getImportTemplate
    template.replacePurposeInTemplateAsText();
    return template;
  }

  private static ImportTemplateDraft readDraft(Map<String, Object> values) {
    ImportTemplateDraft draft;
    try {
      draft = ConnectorDraftReader.read(values, ImportTemplateDraft.class, "draft");
    } catch (ConnectorDraftException e) {
      throw McpConnectorToolService.toToolException(e);
    }
    requireField("category", draft.category());
    requireField("documentType", draft.documentType());
    requireField("language", draft.language());
    requireField("validSince", draft.validSince());
    requireField("templateText", draft.templateText());
    if (draft.templateText().length() > ImportTransactionTemplate.MAX_LENGTH_TEMPLATE) {
      throw McpToolException.invalidArgument("templateText",
          "1 - " + ImportTransactionTemplate.MAX_LENGTH_TEMPLATE + " characters");
    }
    return draft;
  }

  private static void requireField(String field, Object value) {
    if (value == null || value instanceof String text && text.isBlank()) {
      throw new McpToolException(McpErrorCode.INVALID_ARGUMENT, "gt.connector.draft.required").with("parameter", field);
    }
  }

  private ImportTransactionTemplate createTemplate(ImportTemplateDraft draft, Integer idTemplateGroup,
      Integer idImportTemplate) {
    if (idImportTemplate != null) {
      ImportTransactionTemplate replaced = requireTemplate(idImportTemplate);
      if (!idTemplateGroup.equals(replaced.getIdTransactionImportPlatform())
          || replaced.getTemplateFormatType() != draft.documentType()) {
        throw McpToolException.invalidArgument("idImportTemplate",
            "a " + draft.documentType() + " template of the group " + idTemplateGroup);
      }
    }
    var template = new ImportTransactionTemplate(draft.category(), draft.documentType(), draft.language());
    template.setIdTransactionImportTemplate(idImportTemplate);
    template.setIdTransactionImportPlatform(idTemplateGroup);
    template.setValidSince(draft.validSince());
    template.setTemplateAsTxt(draft.templateText());
    if (!template.isLanguageLocaleOK()) {
      throw McpToolException.invalidArgument("language", "ISO 639, de");
    }
    return template;
  }

  private ImportTransactionPlatform requireGroup(Integer idTemplateGroup) {
    return platforms.findById(idTemplateGroup)
        .orElseThrow(() -> McpToolException.invalidArgument("idTemplateGroup", LIST_HINT));
  }

  private ImportTransactionTemplate requireTemplate(Integer idImportTemplate) {
    return templates.findById(idImportTemplate)
        .orElseThrow(() -> McpToolException.invalidArgument("idImportTemplate", LIST_HINT));
  }

  private static User currentUser() {
    return (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
  }
}
