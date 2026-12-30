package grafioschtrader.repository;

import java.io.IOException;
import java.io.InputStream;
import java.lang.annotation.Annotation;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.apache.commons.lang3.SerializationUtils;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import grafiosch.BaseConstants;
import grafiosch.common.DataHelper;
import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.common.PropertySelectiveUpdatableOrWhenNull;
import grafiosch.common.UserAccessHelper;
import grafiosch.dto.ValueKeyHtmlSelectOptions;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.ResourceNotFoundException;
import grafiosch.repository.BaseRepositoryImpl;
import grafiosch.service.DailyLimitService;
import grafiosch.service.EntityLimitService;
import grafiosch.service.ProposeChangeService;
import grafiosch.types.OperationType;
import grafioschtrader.GlobalConstants;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.dto.SuccessFailedImportTransactionTemplate;
import grafioschtrader.entities.ImportTransactionPlatform;
import grafioschtrader.entities.ImportTransactionPos;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.platform.TransactionImportHelper;
import grafioschtrader.platformimport.FormTemplateCheck;
import grafioschtrader.platformimport.ImportProperties;
import grafioschtrader.platformimport.ParsedTemplateState;
import grafioschtrader.platformimport.TemplateConfiguration;
import grafioschtrader.platformimport.csv.TemplateConfigurationAndStateCsv;
import grafioschtrader.platformimport.csv.TemplateIdPurposeCsv;
import grafioschtrader.platformimport.pdf.ImportTransactionHelperPdf;
import grafioschtrader.platformimport.pdf.ParseFormInputPDFasTXT;
import grafioschtrader.platformimport.pdf.TemplateConfigurationPDFasTXT;
import grafioschtrader.types.TemplateCategory;
import grafioschtrader.types.TemplateFormatType;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Implementation of custom repository operations for import transaction template management and processing.
 *
 * <p>
 * This implementation class provides the core business logic for managing import transaction templates, which serve as
 * parsing rules for converting raw financial data from various sources (CSV files, PDF documents) into structured
 * transaction records. The class handles template validation, storage, retrieval, and sophisticated parsing operations
 * against multiple template formats.
 * </p>
 *
 * <h3>Key Capabilities</h3>
 *
 * <h4>Template Validation and Processing</h4>
 * <p>
 * Provides comprehensive template validation ensuring templates are syntactically correct and contain all required
 * parsing rules before storage. Supports both CSV and PDF template formats with format-specific validation logic.
 * </p>
 *
 * <h4>Multi-Format Template Support</h4>
 * <ul>
 * <li><b>CSV Templates:</b> For parsing structured comma-separated value files with configurable column mappings and
 * data transformation rules</li>
 * <li><b>PDF Templates:</b> For extracting transaction data from PDF statements using text pattern matching and regular
 * expressions</li>
 * </ul>
 *
 * <h4>Template Lifecycle Management</h4>
 * <p>
 * Supports complete template lifecycle including creation, validation, export for backup/deployment, and bulk import
 * with detailed success/failure tracking. Templates are versioned by date and support multiple languages for
 * international trading platforms.
 * </p>
 *
 * <h4>Platform Integration</h4>
 * <p>
 * Enables seamless integration with various trading platforms by providing template export/import capabilities with
 * standardized filename formats for easy identification and deployment across different environments.
 * </p>
 */
public class ImportTransactionTemplateJpaRepositoryImpl extends BaseRepositoryImpl<ImportTransactionTemplate>
    implements ImportTransactionTemplateJpaRepositoryCustom {

  private static final Logger log = LoggerFactory.getLogger(ImportTransactionTemplateJpaRepositoryImpl.class);

  /** Property holding the template group, which carries the rights on a template. */
  private static final String PARENT_PROPERTY = "idTransactionImportPlatform";

  private static final Set<Class<? extends Annotation>> UPDATE_LEVELS = Set
      .of(PropertySelectiveUpdatableOrWhenNull.class, PropertyAlwaysUpdatable.class);

  @Autowired
  private ImportTransactionPlatformJpaRepository importTransactionPlatformJpaRepository;

  @Autowired
  private ImportTransactionTemplateJpaRepository importTransactionTemplateJpaRepository;

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  private DailyLimitService dailyLimitService;

  @Autowired
  private EntityLimitService entityLimitService;

  @Autowired
  private ProposeChangeService proposeChangeService;

  @Override
  public ImportTransactionTemplate saveOnlyAttributes(ImportTransactionTemplate importTransactionTemplate,
      ImportTransactionTemplate existingEntity, final Set<Class<? extends Annotation>> updatePropertyLevelClasses) {
    validateTemplate(importTransactionTemplate);
    if (existingEntity != null) {
      importTransactionTemplate.setCreatedBy(existingEntity.getCreatedBy());
      importTransactionTemplate.setCreationTime(existingEntity.getCreationTime());
    }
    try {
      return importTransactionTemplateJpaRepository.saveAndFlush(importTransactionTemplate);
    } catch (DataIntegrityViolationException e) {
      // Another request saved a template with the same key after the check
      log.warn("Template not saved: {}", e.getMessage());
      throw keyNotUnique(importTransactionTemplate.getTemplatePurpose());
    }
  }

  @Override
  public void validateTemplate(ImportTransactionTemplate importTransactionTemplate) {
    final Integer idTemplate = importTransactionTemplate.getIdTransactionImportTemplate();
    if (idTemplate != null) {
      Integer idPlatformStored = importTransactionTemplateJpaRepository.findIdPlatformByIdTemplate(idTemplate)
          .orElseThrow(() -> new ResourceNotFoundException(idTemplate));
      if (!idPlatformStored.equals(importTransactionTemplate.getIdTransactionImportPlatform())) {
        throw new DataViolationException("IMPORT_TRANSACTION_PLATFORM", "gt.imptemplate.group.fixed", new Object[0]);
      }
    }
    validateSyntax(importTransactionTemplate);
    findByKey(importTransactionTemplate).filter(other -> !other.getIdTransactionImportTemplate().equals(idTemplate))
        .ifPresent(other -> {
          throw keyNotUnique(other.getTemplatePurpose());
        });
  }

  private void validateSyntax(ImportTransactionTemplate importTransactionTemplate) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    TemplateConfiguration importTemplate = null;
    if (importTransactionTemplate.getTemplateFormatType() == TemplateFormatType.PDF) {
      importTemplate = new TemplateConfigurationPDFasTXT(importTransactionTemplate, user.createAndGetJavaLocale());
    } else {
      List<TemplateIdPurposeCsv> templateIdPurposeCsvList = importTransactionTemplateJpaRepository
          .getTemplateIdPurposeCsv(importTransactionTemplate.getIdTransactionImportPlatform());
      importTemplate = new TemplateConfigurationAndStateCsv(importTransactionTemplate, user.createAndGetJavaLocale(),
          templateIdPurposeCsvList);
    }
    importTemplate.parseTemplateAndThrowError(true);
  }

  private Optional<ImportTransactionTemplate> findByKey(ImportTransactionTemplate itt) {
    return importTransactionTemplateJpaRepository
        .findByIdTransactionImportPlatformAndTemplateCategoryAndTemplateFormatTypeAndValidSinceAndTemplateLanguage(
            itt.getIdTransactionImportPlatform(), itt.getTemplateCategory().getValue(),
            itt.getTemplateFormatType().getValue(), itt.getValidSince(), itt.getTemplateLanguage());
  }

  private DataViolationException keyNotUnique(String templatePurpose) {
    return new DataViolationException("VALID_SINCE", "gt.imptemplate.notunique.key", new Object[] { templatePurpose });
  }

  @Override
  @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
  public void proposeNewTemplate(ImportTransactionTemplate importTransactionTemplate, String noteRequest)
      throws ReflectiveOperationException {
    final Integer idPlatform = importTransactionTemplate.getIdTransactionImportPlatform();
    ImportTransactionPlatform platform = importTransactionPlatformJpaRepository.findByIdAndLock(idPlatform)
        .orElseThrow(() -> new ResourceNotFoundException(idPlatform));
    proposeChangeService.proposeNewEntity(importTransactionTemplate, platform, PARENT_PROPERTY, noteRequest);
  }

  @Override
  @Transactional
  public FormTemplateCheck checkFormAgainstTemplate(FormTemplateCheck formTemplateCheck, Locale userLocale)
      throws Exception {
    List<ImportTransactionTemplate> importTransactionTemplateList = importTransactionTemplateJpaRepository
        .findByIdTransactionImportPlatformAndTemplateFormatTypeOrderByTemplatePurpose(
            formTemplateCheck.getIdTransactionImportPlatform(), TemplateFormatType.PDF.getValue());

    Map<TemplateConfigurationPDFasTXT, ImportTransactionTemplate> templateScannedMap = ImportTransactionHelperPdf
        .readTemplates(importTransactionTemplateList, userLocale);
    ParseFormInputPDFasTXT parseInputPDFasTXT = new ParseFormInputPDFasTXT(formTemplateCheck.getPdfAsTxt(),
        templateScannedMap);
    List<ImportProperties> importPropertiesList = parseInputPDFasTXT.parseInput();

    if (importPropertiesList != null) {
      // Found matching template
      ImportTransactionPos importTransactionPos = ImportTransactionPos
          .createFromImportPropertiesSecurity(importPropertiesList);
      TransactionImportHelper.setSecurityToImportWhenPossible(importTransactionPos, securityJpaRepository);
      importTransactionPos.calcDiffCashaccountAmountWhenPossible();
      formTemplateCheck.setImportTransactionPos(importTransactionPos);
      ImportTransactionTemplate importTransactionTemplate = parseInputPDFasTXT.getSuccessTemplate(importPropertiesList);
      formTemplateCheck.setSuccessParsedTemplateState(new ParsedTemplateState(
          importTransactionTemplate.getTemplatePurpose(), importTransactionTemplate.getValidSince()));
    } else {
      // Found no matching template
      formTemplateCheck.setFailedParseTemplateStateList(parseInputPDFasTXT.getLastMatchingProperties());
    }
    return formTemplateCheck;
  }

  @Override
  public List<ValueKeyHtmlSelectOptions> getPossibleLanguagesForTemplate() {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    Locale userLocale = user.createAndGetJavaLocale();
    return Arrays.stream(Locale.getAvailableLocales()).filter(DataBusinessHelper.distinctByKey(Locale::getLanguage))
        .map(loc -> new ValueKeyHtmlSelectOptions(loc.getLanguage(), loc.getDisplayLanguage(userLocale)))
        .sorted((x, y) -> x.value.compareTo(y.value)).collect(Collectors.toList());
  }

  @Override
  public List<ValueKeyHtmlSelectOptions> getCSVTemplateIdsAsValueKeyHtmlSelectOptions(
      Integer idTransactionImportPlatform) {
    List<TemplateIdPurposeCsv> tpcList = importTransactionTemplateJpaRepository
        .getTemplateIdPurposeCsv(idTransactionImportPlatform);
    List<ValueKeyHtmlSelectOptions> vkhsoList = new ArrayList<>();
    tpcList.forEach(tpc -> vkhsoList.add(new ValueKeyHtmlSelectOptions(tpc.getIdTransactionImportTemplate().toString(),
        tpc.getTemplateId() + " - " + tpc.getTemplatePurpose())));
    return vkhsoList;
  }

  @Override
  public void getTemplatesByPlatformPlanAsZip(Integer idTransactionImportPlatform, HttpServletResponse response) {
    Optional<ImportTransactionPlatform> itpOpt = importTransactionPlatformJpaRepository
        .findById(idTransactionImportPlatform);
    if (itpOpt.isPresent()) {
      List<ImportTransactionTemplate> importTransactionTemplateList = importTransactionTemplateJpaRepository
          .findByIdTransactionImportPlatformOrderByTemplatePurpose(idTransactionImportPlatform);
      final DateTimeFormatter dateFormat = DateTimeFormatter.ofPattern(GlobalConstants.SHORT_STANDARD_DATE_FORMAT);
      // setting headers
      response.setStatus(HttpServletResponse.SC_OK);
      response.addHeader("Content-Disposition", "attachment; filename=\"" + itpOpt.get().getName() + "\"");
      try {
        ZipOutputStream zipOutStream = new ZipOutputStream(response.getOutputStream());

        for (ImportTransactionTemplate itt : importTransactionTemplateList) {
          ZipEntry zipEntry = new ZipEntry(getTemplateFileName(itt, dateFormat));
          zipOutStream.putNextEntry(zipEntry);
          itt.replacePurposeInTemplateAsText();
          zipOutStream.write(itt.getTemplateAsTxt().getBytes());
          zipOutStream.closeEntry();
        }
        zipOutStream.close();
      } catch (Exception e) {
        log.error(e.getMessage(), e);
      }
    }
  }

  /**
   * Generates a standardized filename for template export based on template metadata. This method creates consistent,
   * descriptive filenames that include all essential template identification information, enabling easy recognition and
   * sorting of template files during export, backup, or deployment operations.
   *
   * <p>
   * The filename format follows the pattern:
   * </p>
   * <code>{category}-{format}-{date}-{language}.tmpl</code>
   *
   * <p>
   * Where:
   * </p>
   * <ul>
   * <li><b>category:</b> Template category (accumulate, dividend, etc.) in lowercase</li>
   * <li><b>format:</b> Template format type (csv, pdf) in lowercase</li>
   * <li><b>date:</b> Valid since date in yyyy-MM-dd format</li>
   * <li><b>language:</b> Template language code (en, de, fr, etc.)</li>
   * <li><b>.tmpl:</b> Standard template file extension</li>
   * </ul>
   *
   * @param itt        The import transaction template to generate filename for
   * @param dateFormat Configured date formatter for consistent date representation
   * @return Standardized filename incorporating all template metadata
   */
  private String getTemplateFileName(ImportTransactionTemplate itt, DateTimeFormatter dateFormat) {
    return itt.getTemplateCategory().name().toLowerCase() + "-" + itt.getTemplateFormatType() + "-"
        + itt.getValidSince().format(dateFormat) + "-" + itt.getTemplateLanguage() + ".tmpl";
  }

  @Override
  public SuccessFailedImportTransactionTemplate uploadImportTemplateFiles(Integer idTransactionImportPlatform,
      MultipartFile[] uploadFiles) throws Exception {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    final DateTimeFormatter dateFormat = DateTimeFormatter.ofPattern(GlobalConstants.SHORT_STANDARD_DATE_FORMAT);
    SuccessFailedImportTransactionTemplate sfitt = new SuccessFailedImportTransactionTemplate();
    for (MultipartFile uploadFile : uploadFiles) {
      ImportTransactionTemplate itt;
      try {
        itt = createFromFileName(uploadFile.getOriginalFilename(), dateFormat);
      } catch (IllegalArgumentException | DateTimeParseException e) {
        sfitt.fileNameError++;
        continue;
      }
      if (!itt.isLanguageLocaleOK()) {
        sfitt.fileNameError++;
        continue;
      }
      try {
        itt.setTemplateAsTxt(getTemplateAsText(uploadFile));
        if (!itt.copyPurposeInTextToFieldPurpose() || !itt.hasStorableTextLengths()) {
          sfitt.contentError++;
          continue;
        }
      } catch (IOException e) {
        sfitt.contentError++;
        continue;
      }
      itt.setIdTransactionImportPlatform(idTransactionImportPlatform);
      saveImportedTemplate(user, itt, uploadFile.getOriginalFilename(), sfitt);
    }

    return sfitt;
  }

  /**
   * Creates a template from the parts of a file name in the format category-format-date-language.tmpl.
   *
   * @param originalFileName the name of the uploaded file
   * @param dateFormat       format of the date in the file name
   * @return a template with the metadata of the file name
   * @throws IllegalArgumentException if a part is missing or the category or format is unknown
   */
  private ImportTransactionTemplate createFromFileName(String originalFileName, DateTimeFormatter dateFormat) {
    String[] parts = originalFileName.replaceFirst("\\.tmpl$", "").split("-");
    if (parts.length < 4) {
      throw new IllegalArgumentException(originalFileName);
    }
    ImportTransactionTemplate itt = new ImportTransactionTemplate(TemplateCategory.valueOf(parts[0].toUpperCase()),
        TemplateFormatType.valueOf(parts[1].toUpperCase()), parts[3].toLowerCase());
    itt.setValidSince(LocalDate.parse(parts[2], dateFormat));
    return itt;
  }

  /**
   * Saves the template of one uploaded file, or a data change request when its group belongs to another user, and counts
   * the outcome.
   *
   * <p>
   * Everything that is written consumes one unit of the daily {@code ImportTransactionTemplate} budget, exactly as in
   * the dialog. A file that changes nothing costs nothing, not even with an exhausted budget. An upload that runs out
   * of budget keeps the files it already processed and fails on the first one that no longer fits; uploading the same
   * files again on another day continues there.
   * </p>
   *
   * @param user     the user who uploads the file
   * @param itt      the template of the file with all metadata and the id of its group
   * @param fileName name of the file, which becomes the reason of a data change request
   * @param sfitt    counters of the upload
   */
  private void saveImportedTemplate(final User user, ImportTransactionTemplate itt, String fileName,
      SuccessFailedImportTransactionTemplate sfitt) throws ReflectiveOperationException {
    final Integer idPlatform = itt.getIdTransactionImportPlatform();
    final ImportTransactionPlatform platform = importTransactionPlatformJpaRepository.findById(idPlatform)
        .orElseThrow(() -> new ResourceNotFoundException(idPlatform));
    final boolean hasRights = UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete(user, platform);
    final ImportTransactionTemplate ittExisting = findByKey(itt).orElse(null);
    if (ittExisting != null) {
      if (itt.hasSameContent(ittExisting)) {
        sfitt.unchanged++;
        return;
      }
      // The stored template stays as it is, because the request consists of the differences to it
      ImportTransactionTemplate ittChanged = SerializationUtils.clone(ittExisting);
      DataHelper.updateEntityWithUpdatable(itt, ittChanged, UPDATE_LEVELS);
      itt = ittChanged;
    }
    if (!hasRights && isAlreadyProposed(user, itt, ittExisting, platform)) {
      sfitt.unchanged++;
      return;
    }

    final String entityName = ImportTransactionTemplate.class.getSimpleName();
    dailyLimitService.check(user, entityName, 1);
    try {
      if (hasRights) {
        saveUploaded(user, itt, ittExisting, sfitt);
      } else {
        proposeUploaded(itt, ittExisting, platform, StringUtils.left(fileName, BaseConstants.FID_MAX_LETTERS), sfitt);
      }
    } catch (DataViolationException e) {
      sfitt.contentError++;
      return;
    }
    dailyLimitService.log(user.getIdUser(), entityName, ittExisting == null ? OperationType.ADD : OperationType.UPDATE,
        1);
  }

  private boolean isAlreadyProposed(User user, ImportTransactionTemplate itt, ImportTransactionTemplate ittExisting,
      ImportTransactionPlatform platform) throws ReflectiveOperationException {
    return ittExisting == null
        ? proposeChangeService.isNewEntityAlreadyProposed(user.getIdUser(), itt, platform, PARENT_PROPERTY)
        : proposeChangeService.isChangeAlreadyProposed(user.getIdUser(), itt, ittExisting, UPDATE_LEVELS);
  }

  private void saveUploaded(User user, ImportTransactionTemplate itt, ImportTransactionTemplate ittExisting,
      SuccessFailedImportTransactionTemplate sfitt) {
    // A new file adds a row outside the generic create, so the lifetime cap is checked here; an update adds none.
    if (ittExisting == null
        && !entityLimitService.fitsWithinLimit(user, LimitKeyConfig.KEY_IMPORT_TRANSACTION_TEMPLATE, null, 1)) {
      throw new SecurityException(BaseConstants.LIMIT_SECURITY_BREACH);
    }
    saveOnlyAttributes(itt, ittExisting, UPDATE_LEVELS);
    if (ittExisting == null) {
      sfitt.successNew++;
    } else {
      sfitt.successUpdated++;
    }
  }

  private void proposeUploaded(ImportTransactionTemplate itt, ImportTransactionTemplate ittExisting,
      ImportTransactionPlatform platform, String noteRequest, SuccessFailedImportTransactionTemplate sfitt)
      throws ReflectiveOperationException {
    validateTemplate(itt);
    if (ittExisting == null) {
      importTransactionTemplateJpaRepository.proposeNewTemplate(itt, noteRequest);
      sfitt.proposedNew++;
    } else {
      proposeChangeService.proposeChange(itt, ittExisting, platform, UPDATE_LEVELS, noteRequest);
      sfitt.proposedUpdated++;
    }
  }

  /**
   * Extracts text content from uploaded template files with proper encoding handling. This method safely reads the
   * content of uploaded MultipartFile objects, ensuring proper character encoding (UTF-8) and complete content
   * extraction for template processing and validation.
   *
   * @param uploadFile The multipart file containing template content to extract
   * @return The complete text content of the uploaded file as UTF-8 encoded string, or null if file is empty
   * @throws IOException if file reading fails due to I/O errors or stream access issues
   */
  private String getTemplateAsText(MultipartFile uploadFile) throws IOException {
    String templateAsText = null;
    if (!uploadFile.isEmpty()) {
      InputStream initialStream = uploadFile.getInputStream();
      byte[] buffer = new byte[initialStream.available()];
      initialStream.read(buffer);
      templateAsText = new String(buffer, StandardCharsets.UTF_8);
    }
    return templateAsText;
  }

}
