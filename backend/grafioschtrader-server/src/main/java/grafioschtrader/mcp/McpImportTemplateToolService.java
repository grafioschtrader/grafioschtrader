package grafioschtrader.mcp;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import grafiosch.common.UserAccessHelper;
import grafiosch.entities.User;
import grafioschtrader.connector.instrument.generic.ConnectorDraftException;
import grafioschtrader.connector.instrument.generic.ConnectorDraftReader;
import grafioschtrader.entities.ImportTransactionPlatform;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.platform.ImportTemplateCheckService;
import grafioschtrader.platform.ImportTemplateCheckService.TemplateCheck;
import grafioschtrader.repository.ImportTransactionPlatformJpaRepository;
import grafioschtrader.repository.ImportTransactionTemplateJpaRepository;
import grafioschtrader.types.TemplateCategory;
import grafioschtrader.types.TemplateFormatType;

/** Does the work of {@link GTMcpImportTemplateTools} and checks what a client sends. */
@Service
@ConditionalOnProperty(prefix = "gt.use", name = "mcp", havingValue = "true")
public class McpImportTemplateToolService {

  private static final Logger log = LoggerFactory.getLogger(McpImportTemplateToolService.class);

  static final String GUIDE_PDF = "importtemplate/guide-pdf.md";

  /** Reason of a refused id. */
  private static final String LIST_HINT = GTMcpImportTemplateTools.LIST_TOOL;

  private static final int MAX_DOCUMENTS = 5;
  private static final int MAX_DOCUMENT_LENGTH = 20_000;

  private final ImportTransactionPlatformJpaRepository platforms;
  private final ImportTransactionTemplateJpaRepository templates;
  private final ImportTemplateCheckService checkService;

  public McpImportTemplateToolService(ImportTransactionPlatformJpaRepository platforms,
      ImportTransactionTemplateJpaRepository templates, ImportTemplateCheckService checkService) {
    this.platforms = platforms;
    this.templates = templates;
    this.checkService = checkService;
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
    if (!TemplateFormatType.PDF.name().equals(documentType)) {
      throw McpToolException.invalidArgument("documentType", "PDF");
    }
    return new Guide(TemplateFormatType.PDF,
        new ClassPathResource(GUIDE_PDF).getContentAsString(StandardCharsets.UTF_8));
  }

  /**
   * Checks documents with the templates of a group.
   *
   * @param idTemplateGroup  the group
   * @param documents        the texts of the documents
   * @param draft            the draft as the client sent it, null for the stored templates alone
   * @param idImportTemplate the stored template the draft replaces, null for a new one
   */
  TemplateCheck checkImportTemplate(Integer idTemplateGroup, List<String> documents, Map<String, Object> draft,
      Integer idImportTemplate) {
    requireGroup(idTemplateGroup);
    requireDocuments(documents);
    if (draft == null && idImportTemplate != null) {
      throw McpToolException.invalidArgument("idImportTemplate", "only together with draft");
    }
    ImportTransactionTemplate template = draft == null ? null
        : createTemplate(readDraft(draft), idTemplateGroup, idImportTemplate);
    try {
      return checkService.check(idTemplateGroup, documents, template, currentUser());
    } catch (RuntimeException e) {
      // The message can contain text of the document, so only the kind and the place of the failure are logged
      IllegalStateException withoutText = new IllegalStateException(e.getClass().getName());
      withoutText.setStackTrace(e.getStackTrace());
      log.error("Check of an import template failed", withoutText);
      throw new McpToolException(McpErrorCode.INTERNAL, "gt.imptemplate.check.failed");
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
    if (draft.documentType() != TemplateFormatType.PDF) {
      throw McpToolException.invalidArgument("documentType", "PDF");
    }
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
