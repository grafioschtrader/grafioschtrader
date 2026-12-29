package grafioschtrader.repository;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.annotation.Annotation;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.multipart.MultipartFile;

import grafiosch.BaseConstants;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.GeneralNotTranslatedWithArgumentsException;
import grafiosch.repository.BaseRepositoryImpl;
import grafiosch.service.DailyLimitService;
import grafiosch.service.EntityLimitService;
import grafiosch.types.OperationType;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.entities.ImportTransactionHead;
import grafioschtrader.entities.ImportTransactionPlatform;
import grafioschtrader.entities.ImportTransactionPos;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Transaction;
import grafioschtrader.platform.GenericTransactionImport;
import grafioschtrader.platform.IPlatformTransactionImport;
import grafioschtrader.platformimport.ImportTransactionHelper;
import grafioschtrader.repository.ImportTransactionPosJpaRepositoryImpl.CreatedTransactionsResult;
import grafioschtrader.repository.ImportTransactionPosJpaRepositoryImpl.SavedImpPosAndTransaction;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.TemplateFormatType;
import jakarta.transaction.Transactional;

public class ImportTransactionHeadJpaRepositoryImpl extends BaseRepositoryImpl<ImportTransactionHead>
    implements ImportTransactionHeadJpaRepositoryCustom {

  @Autowired
  private ImportTransactionHeadJpaRepository importTransactionHeadJpaRepository;

  @Autowired
  private EntityLimitService entityLimitService;

  @Autowired
  private DailyLimitService dailyLimitService;

  @Autowired
  private ImportTransactionTemplateJpaRepository importTransactionTemplateJpaRepository;

  @Autowired
  private ImportTransactionPosJpaRepository importTransactionPosJpaRepository;

  @Autowired
  private ImportTransactionPosFailedJpaRepository importTransactionPosFailedJpaRepository;

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  private SecurityaccountJpaRepository securityaccountJpaRepository;

  @Autowired
  private TenantJpaRepository tenantJpaRepository;

  @Autowired
  private ImportTransactionPlatformJpaRepository importTransactionPlatformJpaRepository;

  @Autowired
  private TransactionJpaRepository transactionJpaRepository;

  @Autowired
  private GlobalparametersService globalparametersService;

  @Autowired(required = false)
  public List<IPlatformTransactionImport> platformTransactionImportList = new ArrayList<>();

  @Override
  public ImportTransactionHead saveOnlyAttributes(ImportTransactionHead importTransactionHead,
      ImportTransactionHead existingEntity, final Set<Class<? extends Annotation>> updatePropertyLevelClasses) {

    // An import head is tenant private, so UpdateCreate.createEntity takes the tenant branch and never reaches the
    // generic daily check. The counter is written by the resource on create, update and delete alike, so the budget
    // is checked here for both directions. The lifetime cap needs nothing here: it is registered as checked on the
    // generic create path.
    checkDailyLimit();
    ImportTransactionHead createImportTransactionHead = importTransactionHead;
    if (existingEntity != null) {
      createImportTransactionHead = existingEntity;
      createImportTransactionHead.setName(importTransactionHead.getName());
      createImportTransactionHead.setNote(importTransactionHead.getNote());
      createImportTransactionHead.setUseGtPlatform(importTransactionHead.isUseGtPlatform());
    }
    if (createImportTransactionHead.isUseGtPlatform()) {
      checkGtPlatformConfigured(createImportTransactionHead.getIdTenant());
    }
    return importTransactionHeadJpaRepository.save(createImportTransactionHead);
  }

  /** Checks today's CUD budget of the acting user for import heads. Skipped when there is no authenticated user. */
  private void checkDailyLimit() {
    User user = entityLimitService.getCurrentUserOrNull();
    if (user != null) {
      dailyLimitService.check(user, ImportTransactionHead.class.getSimpleName(), 1);
    }
  }

  /**
   * Ensures the Grafioschtrader import templates are available for this import head; required whenever the head carries
   * the use GT platform flag. Two independent settings have to agree: an administrator must have chosen the import
   * platform holding those templates for this instance, and the tenant must have opted in.
   *
   * @param idTenant the tenant of the import head
   * @return the instance wide Grafioschtrader import platform ID
   */
  private Integer checkGtPlatformConfigured(Integer idTenant) {
    Integer idGtImportPlatform = globalparametersService.getGtImportPlatformId();
    if (idGtImportPlatform == null || !tenantJpaRepository.getReferenceById(idTenant).isUseGtImportTemplates()) {
      throw new DataViolationException("use.gt.platform", "gt.imphead.gtplatform.notconfigured", null);
    }
    return idGtImportPlatform;
  }

  @Override
  @Modifying
  @Transactional
  public SuccessFailedDirectImportTransaction uploadPdfFileSecurityAccountTransactions(Integer idSecuritycashaccount,
      MultipartFile[] uploadFiles, boolean useGtPlatform) throws Exception {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    Securityaccount securityaccount = this.securityaccountJpaRepository
        .findByIdSecuritycashAccountAndIdTenant(idSecuritycashaccount, user.getIdTenant());
    if (securityaccount != null) {
      // The head is written with a plain save() rather than through UpdateCreate, so neither the lifetime cap nor the
      // daily budget would be consumed here. On a fully successful direct import the head is deleted again further
      // down, which is why only the daily budget is permanently spent by this path.
      checkHeadLimits();
      checkRoomForOneFurtherPosition();
      ImportTransactionHead importTransactionHead = new ImportTransactionHead(user.getIdTenant(), securityaccount,
          LocalDateTime.now().toString(), "Computer generated");
      importTransactionHead.setUseGtPlatform(useGtPlatform);
      importTransactionHead = importTransactionHeadJpaRepository.save(importTransactionHead);
      dailyLimitService.log(user.getIdUser(), ImportTransactionHead.class.getSimpleName(), OperationType.ADD, 1);
      this.getTemplateReadFilesAndSaveAsImport(importTransactionHead, uploadFiles, null);

      List<ImportTransactionPos> importTransactionPosList = importTransactionPosJpaRepository
          .findByIdTransactionHeadAndIdTenant(importTransactionHead.getIdTransactionHead(), user.getIdTenant());
      // A document that may already have been imported is treated like one that cannot be processed: nothing is
      // created and the user decides in the import head whether it is a duplicate.
      importTransactionPosJpaRepository.markPossibleDuplicatesOfHead(importTransactionHead.getIdTransactionHead(),
          importTransactionPosList);
      boolean possibleDuplicate = importTransactionPosList.stream().anyMatch(this::isPossibleDuplicate);
      if (possibleDuplicate || importTransactionPosList.stream().anyMatch(itp -> !itp.isReadyForTransaction())) {
        return new SuccessFailedDirectImportTransaction(importTransactionHead.getIdTransactionHead(),
            possibleDuplicate);
      } else {
        return createRealTransactions(importTransactionHead, importTransactionPosList);
      }

    } else {
      throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
    }
  }

  /**
   * Every pdf import is ready for transaction. A position may still be left without a transaction: when its creation
   * failed, or when it turned out to be a possible duplicate of a transaction created from an identical document of the
   * same upload. Then the import head is kept for the user to review.
   */
  private SuccessFailedDirectImportTransaction createRealTransactions(ImportTransactionHead importTransactionHead,
      List<ImportTransactionPos> importTransactionPosList) {
    CreatedTransactionsResult result = importTransactionPosJpaRepository
        .createAndSaveTransactionsFromImpPos(importTransactionPosList, null);
    List<SavedImpPosAndTransaction> savedImpPosAndTransactions = result.savedImpPosAndTransactions;
    boolean failed = importTransactionPosList.stream()
        .anyMatch(itp -> itp.getTransactionError() != null || itp.getIdTransaction() == null);
    if (failed) {
      return new SuccessFailedDirectImportTransaction(importTransactionHead.getIdTransactionHead(),
          importTransactionPosList.stream().anyMatch(this::isPossibleDuplicate));
    } else {
      // An import either happens in full or not at all: a batch that would breach the total transaction limit is
      // rejected before the first write, so reaching this point means every position was imported.
      importTransactionPosJpaRepository.deleteAll(
          savedImpPosAndTransactions.stream().map(spat -> spat.importTransactionPos).collect(Collectors.toList()));
      importTransactionHeadJpaRepository.delete(importTransactionHead);
      int noOfDifferentSecurities = (int) savedImpPosAndTransactions.stream()
          .map(spat -> spat.transaction.getSecurity().getIdSecuritycurrency()).distinct().count();
      return new SuccessFailedDirectImportTransaction(savedImpPosAndTransactions.size(), noOfDifferentSecurities);
    }
  }

  @Override
  public void uploadCsvPdfTxtFileSecurityAccountTransactions(Integer idTransactionHead, MultipartFile[] uploadFiles,
      Integer idTransactionImportTemplate) throws Exception {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    ImportTransactionHead importTransactionHead = importTransactionHeadJpaRepository
        .getReferenceById(idTransactionHead);
    if (user.getIdTenant().equals(importTransactionHead.getIdTenant())) {
      checkRoomForOneFurtherPosition();
      this.getTemplateReadFilesAndSaveAsImport(importTransactionHead, uploadFiles, idTransactionImportTemplate);
    } else {
      throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
    }

  }

  private void getTemplateReadFilesAndSaveAsImport(ImportTransactionHead importTransactionHead,
      MultipartFile[] uploadFiles, Integer idTransactionImportTemplate) throws Exception {
    SingleMultiTemplateFormatType singleMultiTemplateFormatType = getTemplateFormatTypeOfUpload(uploadFiles);

    if (singleMultiTemplateFormatType != null) {
      ImportTransactionPlatform importTransactionPlatform = resolveImportTransactionPlatform(importTransactionHead);

      List<ImportTransactionTemplate> importTransactionTemplateList = importTransactionTemplateJpaRepository
          .findByIdTransactionImportPlatformAndTemplateFormatTypeOrderByTemplatePurpose(
              importTransactionPlatform.getIdTransactionImportPlatform(),
              singleMultiTemplateFormatType.templateFormatType.getValue());

      Optional<IPlatformTransactionImport> pti = platformTransactionImportList.stream()
          .filter(platformTransactionImport -> platformTransactionImport.getID()
              .equals(importTransactionPlatform.getIdCsvImportImplementation()))
          .findFirst();

      if (pti.isPresent()) {
        readUploadedFilesAndSaveAsImport(importTransactionHead, importTransactionTemplateList, pti.get(), uploadFiles,
            singleMultiTemplateFormatType, idTransactionImportTemplate);
      } else {
        // Use Generic
        IPlatformTransactionImport ptiGeneric = new GenericTransactionImport();
        readUploadedFilesAndSaveAsImport(importTransactionHead, importTransactionTemplateList, ptiGeneric, uploadFiles,
            singleMultiTemplateFormatType, idTransactionImportTemplate);
      }
    }
  }

  /**
   * Resolves the import platform whose templates parse the uploaded documents. With the head's use GT platform flag
   * set, the instance's Grafioschtrader import platform is used (the GT platform has no platform specific import
   * implementation, so the generic import applies); otherwise the securities account's trading platform mapping, which
   * must exist in that case.
   *
   * @param importTransactionHead the import head of this upload
   * @return the platform providing the import templates
   */
  private ImportTransactionPlatform resolveImportTransactionPlatform(ImportTransactionHead importTransactionHead) {
    if (importTransactionHead.isUseGtPlatform()) {
      Integer idGtImportPlatform = checkGtPlatformConfigured(importTransactionHead.getIdTenant());
      return importTransactionPlatformJpaRepository.getReferenceById(idGtImportPlatform);
    }
    ImportTransactionPlatform importTransactionPlatform = importTransactionHead.getSecurityaccount()
        .getTradingPlatformPlan().getImportTransactionPlatform();
    if (importTransactionPlatform == null) {
      throw new DataViolationException("platform", "gt.imphead.platform.missing", null);
    }
    return importTransactionPlatform;
  }

  private SingleMultiTemplateFormatType getTemplateFormatTypeOfUpload(MultipartFile[] uploadFiles) {
    if (uploadFiles.length > 0) {
      String ending = uploadFiles[0].getOriginalFilename().toLowerCase();
      if (ending.endsWith(ImportTransactionHelper.CSV_FILE_NAME_ENDING)) {
        return new SingleMultiTemplateFormatType(TemplateFormatType.CSV, uploadFiles.length == 1, false);
      } else if (ending.endsWith(ImportTransactionHelper.TXT_FILE_NAME_ENDING)
          || ending.endsWith(ImportTransactionHelper.PDF_FILE_NAME_ENDING)) {
        return new SingleMultiTemplateFormatType(TemplateFormatType.PDF, uploadFiles.length == 1,
            ending.endsWith(ImportTransactionHelper.TXT_FILE_NAME_ENDING));
      }
    }
    return null;
  }

  private void readUploadedFilesAndSaveAsImport(ImportTransactionHead importTransactionHead,
      List<ImportTransactionTemplate> importTransactionTemplateList, IPlatformTransactionImport pti,
      MultipartFile[] uploadFiles, SingleMultiTemplateFormatType singleMultiTemplateFormatType,
      Integer idTransactionImportTemplate) throws Exception {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    if (singleMultiTemplateFormatType.singleFile) {
      if (singleMultiTemplateFormatType.gtTransformed) {
        // Import a GT (Grafiosch Transform) Transform txt file
        pti.importGTTransform(importTransactionHead, uploadFiles[0], importTransactionTemplateList,
            importTransactionPosJpaRepository, securityJpaRepository, importTransactionPosFailedJpaRepository,
            user.createAndGetJavaLocale());
      } else if (singleMultiTemplateFormatType.templateFormatType == TemplateFormatType.CSV) {
        // Import a csv file with many transaction
        checkCsvLines(uploadFiles[0]);
        pti.importCSV(importTransactionHead, uploadFiles[0], importTransactionTemplateList,
            importTransactionPosJpaRepository, securityJpaRepository, importTransactionPosFailedJpaRepository,
            user.createAndGetJavaLocale(), idTransactionImportTemplate);
      } else {
        // import single pdf
        pti.importSinglePdfAsPdf(importTransactionHead, uploadFiles[0], importTransactionTemplateList,
            importTransactionPosJpaRepository, securityJpaRepository, importTransactionPosFailedJpaRepository,
            user.createAndGetJavaLocale());
      }
    } else {
      // 2 files and more
      if (singleMultiTemplateFormatType.templateFormatType == TemplateFormatType.PDF) {
        pti.importMultiplePdfAsPdf(importTransactionHead, uploadFiles, importTransactionTemplateList,
            importTransactionPosJpaRepository, securityJpaRepository, importTransactionPosFailedJpaRepository,
            user.createAndGetJavaLocale());
      } else {
        // Multiple files were uploaded but the leading file is a CSV. CSV import supports only a single file (one file
        // carries many transactions); only PDF/TXT support multi-file batches.
        throw new GeneralNotTranslatedWithArgumentsException("gt.import.csv.single.file", null);
      }
    }
  }

  static class SingleMultiTemplateFormatType {
    public final TemplateFormatType templateFormatType;
    public final boolean singleFile;
    public final boolean gtTransformed;

    public SingleMultiTemplateFormatType(TemplateFormatType templateFormatType, boolean singleFile,
        boolean gtTransformed) {

      this.templateFormatType = templateFormatType;
      this.singleFile = singleFile;
      this.gtTransformed = gtTransformed;
    }
  }

  /**
   * Enforces the lifetime cap and the daily budget of an import head created outside {@code UpdateCreate}.
   *
   * @throws SecurityException when the tenant already holds the maximum number of import heads
   */
  private void checkHeadLimits() {
    User user = entityLimitService.getCurrentUserOrNull();
    if (user != null) {
      if (!entityLimitService.fitsWithinLimit(user, LimitKeyConfig.KEY_IMPORT_TRANSACTION_HEAD, null, 1)) {
        throw new SecurityException(BaseConstants.LIMIT_SECURITY_BREACH);
      }
      dailyLimitService.check(user, ImportTransactionHead.class.getSimpleName(), 1);
    }
  }

  /**
   * Rejects an upload before a single document is parsed when there is no room left for even one further position.
   *
   * <p>
   * How many positions a document yields is only known after it has been parsed, so the caps themselves are enforced
   * per row in {@code ImportTransactionPosJpaRepositoryImpl.saveNewPosWithLimitCheck}. This pre-check exists so that a
   * tenant that is already at its ceiling gets a clean refusal instead of parsing a whole batch to fail on its first
   * row.
   * </p>
   *
   * @throws GeneralNotTranslatedWithArgumentsException when the tenant total of import positions is exhausted. Many
   *                                                    kept imports are no attack, so this is not counted as a breach.
   */
  private void checkRoomForOneFurtherPosition() {
    User user = entityLimitService.getCurrentUserOrNull();
    if (user != null && !entityLimitService.fitsWithinLimit(user, LimitKeyConfig.KEY_IMPORT_TRANSACTION_POS, null, 1)) {
      throw new GeneralNotTranslatedWithArgumentsException("gt.import.pos.limit",
          new Object[] { 1, entityLimitService.resolve(user, LimitKeyConfig.KEY_IMPORT_TRANSACTION_POS).orElse(0) });
    }
  }

  /**
   * Rejects a CSV file with too many lines before a reader loads it. The count stops at the first line above the limit.
   *
   * @param uploadFile the uploaded CSV file
   * @throws IOException when the upload cannot be read
   */
  private void checkCsvLines(MultipartFile uploadFile) throws IOException {
    int maxLines = globalparametersService.getImportCsvMaxLines();
    try (InputStream is = new BufferedInputStream(uploadFile.getInputStream())) {
      if (hasMoreLines(is, maxLines)) {
        throw new GeneralNotTranslatedWithArgumentsException("gt.import.csv.too.many.lines", new Object[] { maxLines });
      }
    }
  }

  /**
   * Tells whether a text has more physical lines than allowed. LF, CR and CRLF end a line, and a last line without a
   * line break counts as well. Counting bytes is sufficient, because UTF-8 and the single byte encodings use
   * these two values for nothing else. Package private for unit tests.
   *
   * @param is       content of the file
   * @param maxLines most lines allowed
   * @return true as soon as one more line begins
   * @throws IOException when the content cannot be read
   */
  static boolean hasMoreLines(InputStream is, int maxLines) throws IOException {
    int lines = 0;
    int previous = '\n';
    for (int c = is.read(); c >= 0; c = is.read()) {
      boolean lineFeedOfCrLf = previous == '\r' && c == '\n';
      if (!lineFeedOfCrLf && (previous == '\n' || previous == '\r') && ++lines > maxLines) {
        return true;
      }
      previous = c;
    }
    return false;
  }

  @Override
  public int delEntityWithTenant(Integer id, Integer idTenant) {
    return importTransactionHeadJpaRepository.deleteByIdTransactionHeadAndIdTenant(id, idTenant);
  }

  @Override
  @Transactional
  public int rollbackImportedTransactions(Integer idTransactionHead) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    if (importTransactionHeadJpaRepository.findByIdTransactionHeadAndIdTenant(idTransactionHead,
        user.getIdTenant()) == null) {
      throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
    }
    List<ImportTransactionPos> importedPosList = importTransactionPosJpaRepository
        .findByIdTransactionHeadAndIdTenant(idTransactionHead, user.getIdTenant()).stream()
        .filter(itp -> itp.getIdTransaction() != null).toList();
    if (importedPosList.isEmpty()) {
      return 0;
    }
    dailyLimitService.check(user, ImportTransactionHead.class.getSimpleName(), 1);
    List<Transaction> transactions = transactionJpaRepository
        .findAllById(importedPosList.stream().map(ImportTransactionPos::getIdTransaction).toList()).stream()
        .filter(transaction -> transaction.getIdTenant().equals(user.getIdTenant())).toList();
    checkRollbackAllowed(user.getIdTenant(), idTransactionHead, transactions);

    // Deleting a transaction clears the link to the partner position of a transfer. It is remembered here and put back,
    // otherwise the re-import would book the two sides as an unrelated withdrawal and deposit.
    Map<Integer, Integer> connectedIdTransactionPosMap = new HashMap<>();
    importedPosList.stream().filter(itp -> itp.getConnectedIdTransactionPos() != null).forEach(
        itp -> connectedIdTransactionPosMap.put(itp.getIdTransactionPos(), itp.getConnectedIdTransactionPos()));

    getRollbackDeletionOrder(transactions).forEach(transactionJpaRepository::deleteSingleDoubleTransaction);

    importedPosList.forEach(itp -> {
      itp.setIdTransaction(null);
      itp.setConnectedIdTransactionPos(connectedIdTransactionPosMap.get(itp.getIdTransactionPos()));
    });
    importTransactionPosJpaRepository.saveAll(importedPosList);
    dailyLimitService.log(user.getIdUser(), ImportTransactionHead.class.getSimpleName(), OperationType.UPDATE, 1);
    return transactions.size();
  }

  /**
   * Refuses the rollback before the first delete when it could damage the data of the tenant.
   *
   * <p>
   * Other transactions dated on or after the day of the earliest imported transaction could depend on the imported ones
   * (units held, cash balance, an open margin position), so the rollback requires that there are none. A closed period
   * must stay unchanged, and the delete path does not check it. Transactions referenced by a simulation opening, a
   * security action, a security transfer or a standing order are not the plain result of an import.
   * </p>
   *
   * @param idTenant          the tenant of the import head
   * @param idTransactionHead the import head being rolled back
   * @param transactions      the transactions created from the positions of this head
   */
  private void checkRollbackAllowed(Integer idTenant, Integer idTransactionHead, List<Transaction> transactions) {
    List<Integer> linkedIds = getLinkedTransactionIds(transactions);
    if (!linkedIds.isEmpty()) {
      throw new DataViolationException("transaction", "gt.import.rollback.linked.transactions",
          new Object[] { linkedIds.stream().map(String::valueOf).collect(Collectors.joining(", ")) });
    }
    LocalDateTime fromTime = transactions.stream().map(Transaction::getTransactionTime).min(Comparator.naturalOrder())
        .get().toLocalDate().atStartOfDay();
    long foreignCount = importTransactionHeadJpaRepository.countForeignTransactionsFromTime(idTenant, fromTime,
        idTransactionHead);
    if (foreignCount > 0) {
      throw new DataViolationException("transaction.time", "gt.import.rollback.later.transactions",
          new Object[] { foreignCount, fromTime.toLocalDate() });
    }
    transactions.forEach(transactionJpaRepository::checkNotInClosedPeriod);
  }

  /**
   * Returns the IDs of the transactions that carry a link which an import never sets. Package private for unit tests.
   *
   * @param transactions the transactions created from the positions of an import head
   * @return the IDs of the linked transactions in ascending order, empty when there are none
   */
  static List<Integer> getLinkedTransactionIds(List<Transaction> transactions) {
    return transactions
        .stream().filter(t -> t.isSimulationOpening() || t.getIdSecurityActionApp() != null
            || t.getIdSecurityTransfer() != null || t.getIdStandingOrder() != null)
        .map(Transaction::getIdTransaction).sorted().toList();
  }

  /**
   * Determines the order in which the imported transactions are deleted: exactly the reverse of the order in which the
   * import created them, which the ascending transaction ID records. As the import books its positions sorted by
   * transaction time, this is also newest first, and every intermediate state is one the tenant already had during the
   * import. A cash-account transfer is deleted together with its counter side, so only one of the two IDs is returned.
   * Package private for unit tests.
   *
   * @param transactions the transactions created from the positions of an import head
   * @return the IDs to pass to {@code deleteSingleDoubleTransaction}, in deletion order
   */
  static List<Integer> getRollbackDeletionOrder(List<Transaction> transactions) {
    Set<Integer> deletedIds = new HashSet<>();
    List<Integer> deletionOrder = new ArrayList<>();
    transactions.stream().sorted(Comparator.comparing(Transaction::getIdTransaction).reversed()).forEach(t -> {
      if (deletedIds.add(t.getIdTransaction())) {
        deletionOrder.add(t.getIdTransaction());
        if (t.isCashaccountTransfer()) {
          deletedIds.add(t.getConnectedIdTransaction());
        }
      }
    });
    return deletionOrder;
  }

  private boolean isPossibleDuplicate(ImportTransactionPos itp) {
    return itp.getIdTransaction() == null && itp.getIdTransactionMaybe() != null && itp.getIdTransactionMaybe() > 0;
  }

  public static class SuccessFailedDirectImportTransaction {
    public Integer idTransactionHead;
    public Integer noOfImportedTransactions;
    public Integer noOfDifferentSecurities;
    public boolean failed = true;
    /** True when at least one position was not imported because it may already exist as a transaction. */
    public boolean possibleDuplicate;

    public SuccessFailedDirectImportTransaction(Integer idTransactionHead, boolean possibleDuplicate) {
      this.idTransactionHead = idTransactionHead;
      this.possibleDuplicate = possibleDuplicate;
    }

    public SuccessFailedDirectImportTransaction(Integer noOfImportedTransactions, Integer noOfDifferentSecurities) {
      this.noOfImportedTransactions = noOfImportedTransactions;
      this.noOfDifferentSecurities = noOfDifferentSecurities;
      this.failed = false;
    }

  }

}
