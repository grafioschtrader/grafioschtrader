package grafioschtrader.repository;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.BaseConstants;
import grafiosch.common.DataHelper;
import grafiosch.dto.LimitKey;
import grafiosch.entities.User;
import grafiosch.error.ValidationError;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.GeneralNotTranslatedWithArgumentsException;
import grafiosch.rest.helper.RestHelper;
import grafiosch.service.DailyLimitService;
import grafiosch.service.EntityLimitService;
import grafiosch.types.OperationType;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.dto.CashAccountTransfer;
import grafioschtrader.dto.ISecuritycurrencyIdDateClose;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.HoldSecurityaccountSecurity;
import grafioschtrader.entities.ImportTransactionHead;
import grafioschtrader.entities.ImportTransactionPos;
import grafioschtrader.entities.ImportTransactionPosFailed;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Transaction;
import grafioschtrader.instrument.SecurityMarginUnitsCheck;
import grafioschtrader.platform.ImportPosDraft;
import grafioschtrader.platformimport.CombineTemplateAndImpTransPos;
import grafioschtrader.types.ImportKnownOtherFlags;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * Implementation of custom repository operations for import transaction position management and lifecycle processing.
 *
 * <p>
 * This class serves as the core business logic layer for converting imported financial transaction data into validated,
 * permanent transaction records. It handles the entire import transaction lifecycle from initial data validation
 * through final transaction creation, including sophisticated correction mechanisms, duplicate detection, and
 * multi-currency support.
 * </p>
 */
public class ImportTransactionPosJpaRepositoryImpl implements ImportTransactionPosJpaRepositoryCustom {

  /** Numerical slack when comparing an absolute calculation difference against the configured rounding tolerance. */
  private static final double ROUNDING_TOLERANCE_EPSILON = 1e-6;

  /** Length of imp_trans_pos_failed.error_message. */
  private static final int MAX_LENGTH_FAILED_MESSAGE = 120;

  @Autowired
  private EntityLimitService entityLimitService;

  @Autowired
  private DailyLimitService dailyLimitService;

  @Autowired
  private ImportTransactionTemplateJpaRepository importTransactionTemplateJpaRepository;

  @Autowired
  private ImportTransactionHeadJpaRepository importTransactionHeadJpaRepository;

  @Autowired
  private ImportTransactionPosJpaRepository importTransactionPosJpaRepository;

  @Autowired
  private ImportTransactionPosFailedJpaRepository importTransactionPosFailedJpaRepository;

  @Autowired
  private DividendJpaRepository dividendJpaRepository;

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  private CurrencypairJpaRepository currencypairJpaRepository;

  @Autowired
  private CashaccountJpaRepository cashaccountJpaRepository;

  @Autowired
  private TransactionJpaRepository transactionJpaRepository;

  @Autowired
  private HistoryquoteJpaRepository historyquoteJpaRepository;

  @Autowired
  private TransactionTemplate transactionTemplate;

  @Autowired
  private HoldSecurityaccountSecurityJpaRepository holdSecurityaccountSecurityJpaRepository;

  @Autowired
  private MessageSource messageSource;

  @PersistenceContext
  private EntityManager entityManager;

  private final Logger log = LoggerFactory.getLogger(this.getClass());

  @Override
  public ImportTransactionPos saveNewPosWithLimitCheck(ImportTransactionPos importTransactionPos) {
    User user = entityLimitService.getCurrentUserOrNull();
    if (user != null) {
      // Rejected before the insert, so the caps are never overshot by the row that is about to be written.
      if (!entityLimitService.fitsWithinLimit(user, LimitKeyConfig.KEY_IMPORT_TRANSACTION_POS, null, 1)
          || !entityLimitService.fitsWithinLimit(user, LimitKeyConfig.KEY_IMPORT_TRANSACTION_POS_PER_HEAD,
              importTransactionPos.getIdTransactionHead(), 1)) {
        throw new SecurityException(BaseConstants.LIMIT_SECURITY_BREACH);
      }
      dailyLimitService.check(user, ImportTransactionPos.class.getSimpleName(), 1);
    }
    ImportTransactionPos saved = importTransactionPosJpaRepository.save(importTransactionPos);
    if (user != null) {
      dailyLimitService.log(user.getIdUser(), ImportTransactionPos.class.getSimpleName(), OperationType.ADD, 1);
    }
    return saved;
  }

  @Override
  @Transactional
  public void saveNewPositions(List<ImportPosDraft> drafts) {
    if (drafts.isEmpty()) {
      return;
    }
    User user = entityLimitService.getCurrentUserOrNull();
    if (user != null) {
      checkRoomForPositions(user, LimitKeyConfig.KEY_IMPORT_TRANSACTION_POS, null, drafts.size());
      checkRoomForPositions(user, LimitKeyConfig.KEY_IMPORT_TRANSACTION_POS_PER_HEAD,
          drafts.getFirst().getPosition().getIdTransactionHead(), drafts.size());
      dailyLimitService.check(user, ImportTransactionPos.class.getSimpleName(), drafts.size());
    }
    // The generated IDs are needed to link the two sides of a transfer and to store the reasons of a failure.
    importTransactionPosJpaRepository.saveAll(drafts.stream().map(ImportPosDraft::getPosition).toList());
    drafts.stream().filter(draft -> draft.getCounterpart() != null).forEach(draft -> draft.getPosition()
        .setConnectedIdTransactionPos(draft.getCounterpart().getPosition().getIdTransactionPos()));
    importTransactionPosFailedJpaRepository
        .saveAll(drafts.stream().filter(ImportPosDraft::isFailed).map(this::createFailedReason).toList());
    if (user != null) {
      dailyLimitService.log(user.getIdUser(), ImportTransactionPos.class.getSimpleName(), OperationType.ADD,
          drafts.size());
    }
  }

  private void checkRoomForPositions(User user, LimitKey limitKey, Integer parentId, int additional) {
    if (!entityLimitService.fitsWithinLimit(user, limitKey, parentId, additional)) {
      throw new GeneralNotTranslatedWithArgumentsException("gt.import.pos.limit",
          new Object[] { additional, entityLimitService.resolve(user, limitKey).orElse(0) });
    }
  }

  private ImportTransactionPosFailed createFailedReason(ImportPosDraft draft) {
    String message = messageSource.getMessage(draft.getMessageKey(), draft.getMessageArgs(),
        RestHelper.getUserLocale());
    return new ImportTransactionPosFailed(draft.getPosition().getIdTransactionPos(),
        draft.getIdTransactionImportTemplate(), draft.getLastMatchingProperty(),
        StringUtils.truncate(message, MAX_LENGTH_FAILED_MESSAGE));
  }

  @Override
  public List<CombineTemplateAndImpTransPos> getCombineTemplateAndImpTransPosListByTransactionHead(
      Integer idTransactionHead) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    List<CombineTemplateAndImpTransPos> combineTemplateAndImpTransPosList = new ArrayList<>();

    List<ImportTransactionTemplate> importTransactionTemplateList = importTransactionTemplateJpaRepository
        .getImportTemplateByImportTransPos(idTransactionHead, user.getIdTenant());

    importTransactionTemplateList.forEach(importTransactionTemplate -> {
      entityManager.detach(importTransactionTemplate);
      importTransactionTemplate.setTemplateAsTxt(null);
    });
    Map<Integer, ImportTransactionTemplate> importTransactionTemplateMap = importTransactionTemplateList.stream()
        .collect(Collectors.toMap(ImportTransactionTemplate::getIdTransactionImportTemplate, Function.identity()));

    List<ImportTransactionPos> importTransactionPosList = importTransactionPosJpaRepository
        .findByIdTransactionHeadAndIdTenant(idTransactionHead, user.getIdTenant());
    markPossibleDuplicatesOfHead(idTransactionHead, importTransactionPosList);
    List<ImportTransactionPos> dividendsByValueDate = importTransactionPosList.stream()
        .filter(ImportTransactionPos::needsDividendUnitsByValueDate).toList();
    if (!dividendsByValueDate.isEmpty()) {
      // The purchases and sales must be marked first, because a possible duplicate is booked already and does not hold
      // back a dividend. The dividends are marked afterwards, because the search compares their units.
      dividendsByValueDate.forEach(this::setCheckReadyForSingleTransaction);
      importTransactionPosJpaRepository.saveAll(dividendsByValueDate);
      markPossibleDuplicatesOfHead(idTransactionHead, dividendsByValueDate);
    }

    importTransactionPosList.forEach(importTransactionPos -> {
      importTransactionPos.calcDiffCashaccountAmountWhenPossible();
      Integer idTemplate = importTransactionPos.getIdTransactionImportTemplate();

      combineTemplateAndImpTransPosList.add(new CombineTemplateAndImpTransPos(importTransactionPos,
          idTemplate == null ? null : importTransactionTemplateMap.get(idTemplate)));
    });
    return combineTemplateAndImpTransPosList;
  }

  @Override
  @Modifying
  @Transactional
  public List<ImportTransactionPos> setSecurity(Integer idSecuritycurrency, List<Integer> idTransactionPosList) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    Security security = securityJpaRepository
        .findByIdTenantPrivateIsNullOrIdTenantPrivateAndIdSecuritycurrency(idSecuritycurrency, user.getIdTenant());
    return setImportTransactionPosValue(user.getIdTenant(), idTransactionPosList, security, true,
        ImportTransactionPos::setSecurityRemoveFromFlag);
  }

  @Override
  public List<ImportTransactionPos> setCashAccount(Integer idSecuritycashAccount, List<Integer> idTransactionPosList) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    Cashaccount cashaccount = cashaccountJpaRepository.findByIdSecuritycashAccountAndIdTenant(idSecuritycashAccount,
        user.getIdTenant());
    return setImportTransactionPosValue(user.getIdTenant(), idTransactionPosList, cashaccount, true,
        ImportTransactionPos::setCashaccount);
  }

  @Override
  public List<ImportTransactionPos> setIdTransactionMayBe(Integer idTransactionMaybe,
      List<Integer> idTransactionPosList) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return setImportTransactionPosValue(user.getIdTenant(), idTransactionPosList, idTransactionMaybe, false,
        ImportTransactionPos::setIdTransactionMaybe);
  }

  /**
   * Generic utility method for setting values on multiple import transaction positions with security validation. This
   * method provides a reusable pattern for batch updates while ensuring tenant security and proper readiness status
   * recalculation after each modification.
   *
   * @param <V>                  The type of value being set on the import positions
   * @param idTenant             The tenant ID for security validation
   * @param idTransactionPosList List of import position IDs to update
   * @param value                The value to set on each position (null allowed if requireValue is false)
   * @param requireValue         Whether the value is required (throws SecurityException if null when true)
   * @param setter               BiConsumer function that applies the value to each import position
   * @return List of updated import transaction positions with recalculated readiness status
   * @throws SecurityException if value is null when required, or if any position belongs to different tenant
   */
  private <V> List<ImportTransactionPos> setImportTransactionPosValue(Integer idTenant,
      List<Integer> idTransactionPosList, V value, boolean requireValue, BiConsumer<ImportTransactionPos, V> setter) {
    List<ImportTransactionPos> setImportTransactionPosList = new ArrayList<>();
    if (value == null && requireValue) {
      throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
    }
    idTransactionPosList.forEach(idTransactionPos -> {
      ImportTransactionPos importTransactionPos = importTransactionPosJpaRepository
          .findByIdTransactionPosAndIdTenant(idTransactionPos, idTenant);
      if (importTransactionPos != null) {
        setter.accept(importTransactionPos, value);
        setImportTransactionPosList.add(importTransactionPos);
      } else {
        throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
      }
    });
    return saveAndCheckReady(setImportTransactionPosList);
  }

  @Override
  public void deleteMultiple(List<Integer> idTransactionPosList) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    List<ImportTransactionPos> importTransactionPosList = importTransactionPosJpaRepository
        .findAllById(idTransactionPosList);
    List<ImportTransactionPos> iTPDeleteList = importTransactionPosList.stream()
        .filter(importTransactionPos -> importTransactionPos.getIdTenant().equals(user.getIdTenant()))
        .collect(Collectors.toList());
    importTransactionPosJpaRepository.deleteAllInBatch(iTPDeleteList);
  }

  @Override
  public List<ImportTransactionPos> adjustCurrencyExRateOrQuotation(List<Integer> idTransactionPosList) {
    return correctDataWithFN(idTransactionPosList, ImportTransactionPos::adjustCurrencyExRateOrQuotation);
  }

  @Override
  public List<ImportTransactionPos> acceptTotalDiff(List<Integer> idTransactionPosList) {
    return correctDataWithFN(idTransactionPosList, ImportTransactionPos::adjustAcceptedTotalDiffToDiffTotal);
  }

  /**
   * Applies data correction functions to import positions with calculation discrepancies. This utility method provides
   * a reusable pattern for correction operations that only apply to positions with non-zero cash account amount
   * differences.
   *
   * <p>
   * The method filters positions to only process those belonging to the authenticated user and having actual
   * calculation differences, then applies the specified correction function and updates the readiness status.
   * </p>
   *
   * @param <V>                  Generic type parameter for flexibility
   * @param idTransactionPosList List of import position IDs to process
   * @param adjuster             Consumer function that applies the specific correction logic
   * @return List of corrected import transaction positions with updated readiness status
   */
  private <V> List<ImportTransactionPos> correctDataWithFN(List<Integer> idTransactionPosList,
      Consumer<ImportTransactionPos> adjuster) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    final List<ImportTransactionPos> changedImportTransactionPosList = new ArrayList<>();
    List<ImportTransactionPos> importTransactionPosList = importTransactionPosJpaRepository
        .findAllById(idTransactionPosList);
    importTransactionPosList.forEach(importTransactionPos -> {
      if (importTransactionPos.getIdTenant().equals(user.getIdTenant())) {
        importTransactionPos.calcDiffCashaccountAmountWhenPossible();
        if (importTransactionPos.getDiffCashaccountAmount() != 0.0) {
          changedImportTransactionPosList.add(importTransactionPos);
          adjuster.accept(importTransactionPos);
        }
      }
    });
    return saveAndCheckReady(changedImportTransactionPosList);
  }

  @Override
  public void markPossibleDuplicatesOfHead(Integer idTransactionHead,
      List<ImportTransactionPos> importTransactionPosList) {
    List<ImportTransactionPos> itpList = new ArrayList<>();
    Map<Integer, Integer> mayHasTransactionIdPosMap = Arrays
        .stream(importTransactionPosJpaRepository
            .getIdTransactionPosWithPossibleTransactionByIdTransactionHead(idTransactionHead))
        .collect(Collectors.toMap(p -> p[0], p -> p[1], (a, _) -> a));
    importTransactionPosList.forEach(itp -> {
      var valueBefore = itp.getIdTransactionMaybe();
      if (!(itp.getIdTransactionMaybe() != null && itp.getIdTransactionMaybe().equals(0))) {
        itp.setIdTransactionMaybe(mayHasTransactionIdPosMap.get(itp.getIdTransactionPos()));
        if (!Objects.equals(valueBefore, itp.getIdTransactionMaybe())) {
          itpList.add(itp);
        }
      }
    });
    importTransactionPosJpaRepository.saveAll(itpList);
  }

  /**
   * Saves import transaction positions and updates their readiness status with duplicate detection. This method
   * performs the critical step of determining transaction readiness while also identifying potential duplicate
   * transactions for user review.
   *
   * <p>
   * The method:
   * </p>
   * <ul>
   * <li>Validates each position's readiness for transaction creation</li>
   * <li>Queries for potential duplicate transactions in the system</li>
   * <li>Updates maybe-transaction references for duplicate detection</li>
   * <li>Preserves user-confirmed non-duplicate settings (idTransactionMaybe = 0)</li>
   * <li>Saves all positions with updated status</li>
   * </ul>
   *
   * @param importTransactionPosList List of import positions to save and validate
   * @return Updated list of saved import transaction positions with readiness and duplicate status
   */
  private List<ImportTransactionPos> saveAndCheckReady(List<ImportTransactionPos> importTransactionPosList) {
    List<ImportTransactionPos> dividendsByValueDate = importTransactionPosList.stream()
        .filter(ImportTransactionPos::needsDividendUnitsByValueDate).toList();
    if (!dividendsByValueDate.isEmpty()) {
      // The search for duplicates compares the units, which are determined here.
      dividendsByValueDate.forEach(this::setCheckReadyForSingleTransaction);
      importTransactionPosJpaRepository.saveAllAndFlush(dividendsByValueDate);
    }
    // Only a position without a transaction can be a duplicate; the query itself skips those the user confirmed
    // as no duplicate (idTransactionMaybe == 0).
    List<Integer> idTransactionPosList = importTransactionPosList.stream().filter(itp -> itp.getIdTransaction() == null)
        .map(ImportTransactionPos::getIdTransactionPos).collect(Collectors.toList());
    Map<Integer, Integer> mayHasTransactionIdPosMap = idTransactionPosList.isEmpty() ? new HashMap<>()
        : Arrays
            .stream(importTransactionPosJpaRepository
                .getIdTransactionPosWithPossibleTransactionByIdTransactionPos(idTransactionPosList))
            .collect(Collectors.toMap(p -> p[0], p -> p[1], (a, _) -> a));
    importTransactionPosList.forEach(itp -> {
      setCheckReadyForSingleTransaction(itp);
      if ((itp.getIdTransactionMaybe() == null || !itp.getIdTransactionMaybe().equals(0))) {
        itp.setIdTransactionMaybe(mayHasTransactionIdPosMap.get(itp.getIdTransactionPos()));
      }
    });
    return importTransactionPosJpaRepository.saveAll(importTransactionPosList);
  }

  @Override
  public void setCheckReadyForSingleTransaction(ImportTransactionPos itp) {
    // Persist the template's rounding tolerance for this currency while the (transient) template config is still
    // available, so it can be applied when the transaction is created from the reloaded position.
    if (itp.getCalcRoundingMap() != null) {
      itp.setCalcRoundingStep(itp.resolveConfiguredRoundingStep());
    }
    if (itp.needsDividendUnitsByValueDate() && !resolveDividendByValueDate(itp)) {
      return;
    }
    if (itp.needsDividendUnitsFromHoldings()) {
      if (itp.getSecurity() != null && itp.getExDate() != null && itp.getQuotation() != null) {
        importTransactionPosJpaRepository.findDividendUnits(itp.getIdTenant(), itp.getIdTransactionHead(),
            itp.getSecurity().getIdSecuritycurrency(), itp.getExDate().minusDays(1)).ifPresent(itp::setUnits);
      }
      if (itp.getUnits() == null) {
        itp.setReadyForTransaction(false);
        return;
      }
    }
    replaceRoundedQuotationOnce(itp);
    if (itp.getCashaccount() != null && itp.getTransactionTime() != null && itp.getTransactionType() != null
        && itp.getCashaccountAmount() != null) {
      switch (itp.getTransactionType()) {
      case DIVIDEND:
        // Obviously there are also dividends at the weekend. GT does not support this,
        // so the payment day is postponed.
        itp.setTransactionTime(adjustIfWeekend(itp.getTransactionTime()));
      case ACCUMULATE:
      case REDUCE:
      case FINANCE_COST:
        if (itp.getSecurity() != null) {
          itp.calcDiffCashaccountAmountWhenPossible();
          autoAcceptRoundingDiff(itp);
          if (itp.getDiffCashaccountAmount() == 0.0
              || (itp.getDiffCashaccountAmount() != 0.0 && itp.getAcceptedTotalDiff() != null
                  && itp.getDiffCashaccountAmount() == itp.getAcceptedTotalDiff().doubleValue())) {
            itp.setReadyForTransaction(true);
          }
        }
        break;
      default:
        itp.setReadyForTransaction(true);
        break;
      }
    }
  }

  /**
   * Determines security, units, ex-date and dividend per unit of a dividend whose document names only the value date.
   * Everything derived earlier is dropped first, because the holdings change while purchases and sales of the same
   * import are still open, and when an import is rolled back.
   *
   * @param itp dividend that is not booked yet
   * @return true when units and dividend per unit are known and the readiness can be checked; false when the position
   *         stays open
   */
  private boolean resolveDividendByValueDate(ImportTransactionPos itp) {
    itp.clearDividendByValueDate();
    if (itp.getIdTransactionPos() == null || itp.getIsin() == null || itp.getCashaccountAmount() == null) {
      return false;
    }
    LocalDate valueDate = LocalDate.parse(itp.getField1StringImp());
    if (importTransactionPosJpaRepository.countOpenTradesOfIsinBefore(itp.getIdTransactionHead(), itp.getIsin(),
        valueDate) > 0) {
      return false;
    }
    List<DividendHoldings.Period> periods = importTransactionPosJpaRepository
        .findHoldingsOfIsinInPeriod(itp.getIdTenant(), itp.getIdTransactionHead(), itp.getIsin(),
            DividendHoldings.firstDay(valueDate), DividendHoldings.lastDay(valueDate))
        .stream().map(DividendHoldings.Period::of).toList();
    if (!periods.isEmpty()) {
      Integer idSecuritycurrency = DividendHoldings.selectSecurity(periods, itp.getCurrencyAccount());
      if (idSecuritycurrency == null) {
        return false;
      }
      if (itp.getSecurity() == null || !itp.getSecurity().getIdSecuritycurrency().equals(idSecuritycurrency)) {
        itp.setSecurity(securityJpaRepository.findById(idSecuritycurrency).orElse(null));
      }
    }
    if (itp.getSecurity() == null) {
      return false;
    }
    Double units = findDividendUnitsByValueDate(itp, valueDate, periods);
    if (units == null) {
      return false;
    }
    itp.setDividendByValueDate(units);
    return true;
  }

  private Double findDividendUnitsByValueDate(ImportTransactionPos itp, LocalDate valueDate,
      List<DividendHoldings.Period> periods) {
    Integer idSecuritycurrency = itp.getSecurity().getIdSecuritycurrency();
    List<LocalDate> exDates = dividendJpaRepository.findExDatesByPayDateBetween(idSecuritycurrency,
        valueDate.minusDays(DividendHoldings.PAY_DATE_TOLERANCE_DAYS),
        valueDate.plusDays(DividendHoldings.PAY_DATE_TOLERANCE_DAYS));
    if (exDates.size() == 1) {
      LocalDate exDate = exDates.getFirst();
      Double units = importTransactionPosJpaRepository
          .findDividendUnits(itp.getIdTenant(), itp.getIdTransactionHead(), idSecuritycurrency, exDate.minusDays(1))
          .orElse(null);
      itp.setExDate(units == null ? null : exDate);
      return units;
    }
    return DividendHoldings.constantUnits(periods, idSecuritycurrency, valueDate);
  }

  /**
   * Replaces a quotation printed rounded by the document with the one calculated back from the total amount, when the
   * import template configures quotationDecimals. The configuration is transient and only present while the position is
   * created, so this happens once; it is cleared afterwards so that later checks in the same run leave the quotation
   * alone. A calculated quotation outside the rounding interval of the printed one keeps the printed quotation and is
   * reported as transaction error, which also leaves the calculation difference visible.
   *
   * @param itp the newly created import position
   */
  private void replaceRoundedQuotationOnce(ImportTransactionPos itp) {
    Integer decimals = itp.resolveQuotationDecimals();
    itp.setQuotationDecimalsMap(null);
    if (decimals != null) {
      Double printedQuotation = itp.getQuotation();
      if (!itp.replaceRoundedQuotation(decimals)) {
        itp.setTransactionError(messageSource.getMessage("gt.import.quotation.outside.rounding",
            new Object[] { String.valueOf(printedQuotation),
                String
                    .valueOf(DataHelper.round(itp.reverseCalculateQuotation(), BaseConstants.FID_MAX_FRACTION_DIGITS)),
                decimals },
            RestHelper.getUserLocale()));
      }
    }
  }

  /**
   * Automatically accepts a small calculation difference when it lies within the rounding tolerance configured in the
   * import template (calcRounding). Such differences originate from rounding on the trading platform's document (e.g.
   * {@code 175 * 1.2546 = 219.555} booked as {@code 219.56}). When accepted, the imported amount is booked to the cash
   * account and the residual difference is later recorded on the transaction. Has no effect when the template
   * configures no tolerance, the difference is zero, or the user already decided on the difference.
   *
   * @param itp the import position whose calculation difference is evaluated
   */
  private void autoAcceptRoundingDiff(ImportTransactionPos itp) {
    if (itp.getDiffCashaccountAmount() != 0.0 && itp.getAcceptedTotalDiff() == null) {
      Double step = itp.getCalcRoundingStep();
      if (step != null && Math.abs(itp.getDiffCashaccountAmount()) <= step + ROUNDING_TOLERANCE_EPSILON) {
        itp.adjustAcceptedTotalDiffToDiffTotal();
      }
    }
  }

  /**
   * Adjusts weekend dates for dividend payments to ensure compliance with business day requirements. Since dividend
   * payments typically occur on business days, this method moves Saturday payments to Friday and Sunday payments to
   * Monday to align with standard trading calendar practices.
   *
   * @param date Date to be checked and potentially adjusted
   * @return Adjusted date: Friday for Saturday dates, Monday for Sunday dates, unchanged for weekdays
   */
  private LocalDateTime adjustIfWeekend(LocalDateTime date) {
    DayOfWeek dayOfWeek = date.getDayOfWeek();
    if (dayOfWeek == DayOfWeek.SATURDAY) {
      return date.minusDays(1);
    } else if (dayOfWeek == DayOfWeek.SUNDAY) {
      return date.plusDays(1);
    }
    return date;
  }

  @Override
  public void addPossibleExchangeRateForDividend(ImportTransactionHead importTransactionHead,
      ImportTransactionPos itp) {
    if (convertDividendToCashCurrency(itp)) {
      setCheckReadyForSingleTransaction(itp);
    }
    if (itp.isReadyForTransaction() && itp.getTransactionType() == TransactionType.DIVIDEND
        && itp.getCurrencyExRate() == null
        && !itp.getSecurity().getCurrency().equals(itp.getCashaccount().getCurrency())) {
      itp.addKnowOtherFlags(ImportKnownOtherFlags.CAN_CASH_SECURITY_CURRENCY_MISMATCH_BUT_EXCHANGE_RATE);
    }
  }

  @Override
  public List<ImportTransactionPos> createAndSaveTransactionsByIds(List<Integer> idTransactionPosList) {
    List<ImportTransactionPos> importTransactionPosList = importTransactionPosJpaRepository
        .findAllById(idTransactionPosList);
    if (!importTransactionPosList.isEmpty()) {
      Map<Integer, ImportTransactionPos> idItpMap = checkConnectedImpTransaction(importTransactionPosList);
      createAndSaveTransactionsFromImpPos(importTransactionPosList, idItpMap);
    }
    return importTransactionPosList;
  }

  /**
   * Validates that all connected import transactions are included in the processing batch. This method ensures that
   * cash account transfer transactions, which require both withdrawal and deposit positions, have all their connected
   * components available for processing.
   *
   * <p>
   * Connected transactions represent paired operations like cash transfers between accounts where both sides must be
   * processed together to maintain transaction integrity.
   * </p>
   *
   * @param importTransactionPosList List of import positions to validate for connected transactions
   * @return Map of position IDs to import positions for efficient connected transaction lookup
   * @throws GeneralNotTranslatedWithArgumentsException if connected transactions are missing from the batch
   */
  private Map<Integer, ImportTransactionPos> checkConnectedImpTransaction(
      List<ImportTransactionPos> importTransactionPosList) {
    Map<Integer, ImportTransactionPos> idItpMap = importTransactionPosList.stream()
        .collect(Collectors.toMap(ImportTransactionPos::getIdTransactionPos, Function.identity()));
    Set<Integer> idConnectedSet = importTransactionPosList.stream()
        .filter(itp -> itp.getConnectedIdTransactionPos() != null)
        .map(ImportTransactionPos::getConnectedIdTransactionPos).collect(Collectors.toSet());
    idConnectedSet.removeAll(idItpMap.keySet());
    if (!idConnectedSet.isEmpty()) {
      List<Integer> filePartList = idConnectedSet.stream()
          .map(id -> idItpMap.values().stream().filter(ipt -> ipt.getConnectedIdTransactionPos().equals(id)))
          .findFirst().get().map(ImportTransactionPos::getIdFilePart).collect(Collectors.toList());
      throw new GeneralNotTranslatedWithArgumentsException("gt.import.column.missing.connected",
          new Object[] { filePartList.stream().map(String::valueOf).collect(Collectors.joining(",")) });
    }
    return idItpMap;
  }

  @Override
  public CreatedTransactionsResult createAndSaveTransactionsFromImpPos(
      List<ImportTransactionPos> importTransactionPosList, Map<Integer, ImportTransactionPos> idItpMap) {

    List<Currencypair> currencypairs = null;
    Set<Integer> doneCashaccountTranssferId = new HashSet<>();

    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();

    List<SavedImpPosAndTransaction> savedImpPosAndTransactions = new ArrayList<>();
    ImportTransactionHead importTransactionHead = importTransactionHeadJpaRepository
        .findByIdTransactionHeadAndIdTenant(importTransactionPosList.get(0).getIdTransactionHead(), user.getIdTenant());

    if (importTransactionHead != null) {
      // Sort by transaction time is required
      Collections.sort(importTransactionPosList);
      throwWhenImportWouldExceedTransactionLimit(importTransactionPosList, idItpMap, importTransactionHead, user);
      for (ImportTransactionPos itp : importTransactionPosList) {
        if (!doneCashaccountTranssferId.contains(itp.getIdTransactionPos())) {
          boolean connectedTransfer = idItpMap != null && itp.getConnectedIdTransactionPos() != null
              && idItpMap.containsKey(itp.getIdTransactionPos());
          ImportTransactionPos otherItp = connectedTransfer ? idItpMap.get(itp.getConnectedIdTransactionPos()) : null;
          if (isPossibleDuplicate(itp) || connectedTransfer && isPossibleDuplicate(otherItp)) {
            // Left as import position; the user may still confirm it as no duplicate and convert it afterwards
            if (connectedTransfer) {
              doneCashaccountTranssferId.add(otherItp.getIdTransactionPos());
            }
            continue;
          }
          if (connectedTransfer && !(isConvertible(itp, importTransactionHead, user)
              && isConvertible(otherItp, importTransactionHead, user))) {
            // A transfer is booked with both sides or not at all
            doneCashaccountTranssferId.add(otherItp.getIdTransactionPos());
            continue;
          }
          Integer idCurrencypair = null;
          // Only transaction that belongs to this tenant will be processed
          if (isConvertible(itp, importTransactionHead, user)) {
            adjustBondUnitsAndQuotation(importTransactionHead, itp);
            convertDividendToCashCurrency(itp);
            correctSecurityCurrencyMissmatch(importTransactionHead, itp);
            try {
              idCurrencypair = setPossibleMissingCurrencyExRate(itp);
            } catch (DataViolationException dvex) {
              saveTransactionErrors(itp, dvex);
              continue;
            }

            if (idCurrencypair == null) {
              idCurrencypair = getPossibleCurrencypairAndLoadCurrencypairs(itp, idItpMap, currencypairs,
                  importTransactionPosList.size() > 1);
            }
            itp.calcCashaccountAmount();
          }
          if (connectedTransfer) {
            // Connected cash account transfer
            savedImpPosAndTransactions.addAll(saveCashAccountTransferOrErrors(
                new ImportTransactionPos[] { itp, otherItp }, user, idCurrencypair));
            doneCashaccountTranssferId.add(otherItp.getIdTransactionPos());
          } else {
            // Other transaction
            Optional<SavedImpPosAndTransaction> saved = saveSingleTransaction(importTransactionHead, itp, user,
                idCurrencypair);
            saved.ifPresent(savedImpPosAndTransactions::add);
          }
        }
      }
    } else {
      throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
    }
    return new CreatedTransactionsResult(savedImpPosAndTransactions);
  }

  private boolean isConvertible(ImportTransactionPos itp, ImportTransactionHead importTransactionHead, User user) {
    return itp.isReadyForTransaction()
        && itp.getIdTransactionHead().equals(importTransactionHead.getIdTransactionHead())
        && itp.getCashaccount().getIdTenant().equals(user.getIdTenant());
  }

  /**
   * Decides right before a transaction would be written whether the position may already exist as a transaction. The
   * check is repeated here instead of trusting the stored flag, because the flag is only refreshed when an import head
   * is loaded or a position changes: a direct PDF import never loads the head, and an identical position converted
   * earlier in the same batch only exists as a transaction from that moment on. A found match is stored in
   * {@code idTransactionMaybe}, so the position shows up as a possible duplicate.
   *
   * @param itp the position about to be converted, its {@code idTransactionMaybe} is refreshed in place
   * @return true when the position must not be converted; false when it has a transaction already (an update), the user
   *         confirmed it as no duplicate, or no matching transaction exists
   */
  private boolean isPossibleDuplicate(ImportTransactionPos itp) {
    if (itp.getIdTransaction() != null || Integer.valueOf(0).equals(itp.getIdTransactionMaybe())) {
      return false;
    }
    Integer[][] matches = importTransactionPosJpaRepository
        .getIdTransactionPosWithPossibleTransactionByIdTransactionPos(List.of(itp.getIdTransactionPos()));
    Integer idTransactionMaybe = matches.length == 0 ? null : matches[0][1];
    if (!Objects.equals(idTransactionMaybe, itp.getIdTransactionMaybe())) {
      // A stale reference (the matching transaction was deleted meanwhile) is cleared as well
      itp.setIdTransactionMaybe(idTransactionMaybe);
      importTransactionPosJpaRepository.save(itp);
    }
    return idTransactionMaybe != null;
  }

  /**
   * Fails the whole import before the first write when it would push the tenant over its total transaction cap.
   *
   * <p>
   * Previously the loop imported whatever fitted and reported the rest as a warning count, which left a half-imported
   * statement behind. A pre-check is the only all-or-nothing mechanism available here: both
   * {@code saveSingleTransaction} and {@code saveCashAccountTransferTransaction} commit in their own
   * {@code transactionTemplate}, so throwing from inside the loop would keep the already written transactions and
   * merely add an error on top.
   * </p>
   *
   * <p>
   * The count mirrors the write loop exactly rather than using the list size: a position carrying an
   * {@code idTransaction} updates an existing transaction and adds nothing, a connected cash-account transfer is two
   * positions producing up to two transactions, and a position that is not ready or belongs to another import head or
   * another tenant produces none. An update-only batch therefore sums to zero and can never fail.
   * </p>
   *
   * <p>
   * Like every other cap this is not serialized against concurrent transaction creation, so it bounds flooding rather
   * than guaranteeing the cap can never be overshot.
   * </p>
   *
   * @param importTransactionPosList the sorted positions about to be imported
   * @param idItpMap                 lookup for connected transfer partners, may be null
   * @param importTransactionHead    the import head the positions must belong to
   * @param user                     the importing user
   * @throws GeneralNotTranslatedWithArgumentsException when the import would exceed the cap
   */
  private void throwWhenImportWouldExceedTransactionLimit(List<ImportTransactionPos> importTransactionPosList,
      Map<Integer, ImportTransactionPos> idItpMap, ImportTransactionHead importTransactionHead, User user) {
    Optional<Integer> maxTransactionOpt = entityLimitService.resolve(user, LimitKeyConfig.KEY_TRANSACTION);
    if (maxTransactionOpt.isEmpty()) {
      return;
    }
    int newTransactions = countNewTransactions(importTransactionPosList, idItpMap, importTransactionHead,
        user.getIdTenant());
    int tenantTransactionCount = transactionJpaRepository.countByIdTenant(user.getIdTenant());
    if (tenantTransactionCount + newTransactions > maxTransactionOpt.get()) {
      throw new GeneralNotTranslatedWithArgumentsException("gt.transaction.limit.import.exceeded",
          new Object[] { maxTransactionOpt.get(), tenantTransactionCount, newTransactions });
    }
  }

  /**
   * Counts how many transactions the batch would create. It mirrors the write loop exactly rather than using the list
   * size, so the two cannot drift apart: a position carrying an {@code idTransaction} updates an existing transaction
   * and adds nothing, a connected cash-account transfer is two positions producing up to two transactions, and a
   * position that is not ready or belongs to another import head or another tenant produces none.
   *
   * <p>
   * Package private so the accounting can be unit tested without a repository or a security context.
   * </p>
   *
   * @param importTransactionPosList the sorted positions about to be imported
   * @param idItpMap                 lookup for connected transfer partners, may be null
   * @param importTransactionHead    the import head the positions must belong to
   * @param idTenant                 the importing tenant
   * @return the number of transactions the batch would create
   */
  static int countNewTransactions(List<ImportTransactionPos> importTransactionPosList,
      Map<Integer, ImportTransactionPos> idItpMap, ImportTransactionHead importTransactionHead, Integer idTenant) {
    Set<Integer> countedTransferPartner = new HashSet<>();
    int newTransactions = 0;
    for (ImportTransactionPos itp : importTransactionPosList) {
      if (countedTransferPartner.contains(itp.getIdTransactionPos())) {
        continue;
      }
      boolean connectedTransfer = idItpMap != null && itp.getConnectedIdTransactionPos() != null
          && idItpMap.containsKey(itp.getIdTransactionPos());
      ImportTransactionPos otherItp = connectedTransfer ? idItpMap.get(itp.getConnectedIdTransactionPos()) : null;
      if (connectedTransfer) {
        countedTransferPartner.add(otherItp.getIdTransactionPos());
      }
      if (!itp.isReadyForTransaction()
          || !itp.getIdTransactionHead().equals(importTransactionHead.getIdTransactionHead())
          || !itp.getCashaccount().getIdTenant().equals(idTenant) || isMarkedAsPossibleDuplicate(itp)
          || connectedTransfer && isMarkedAsPossibleDuplicate(otherItp)) {
        continue;
      }
      newTransactions += (itp.getIdTransaction() == null ? 1 : 0)
          + (connectedTransfer && otherItp.getIdTransaction() == null ? 1 : 0);
    }
    return newTransactions;
  }

  /**
   * A position already flagged as a possible duplicate is skipped by the write loop. The write loop refreshes the flag
   * per position, so the count can deviate in two rare cases: identical positions of the same batch are only flagged
   * while writing (count too high), and a stale flag whose transaction was deleted is cleared while writing (count too
   * low). Like the cap itself, this bounds flooding rather than being exact.
   */
  private static boolean isMarkedAsPossibleDuplicate(ImportTransactionPos itp) {
    return itp.getIdTransaction() == null && itp.getIdTransactionMaybe() != null && itp.getIdTransactionMaybe() > 0;
  }

  /**
   * Adjusts bond transaction units and quotations based on existing portfolio holdings. This method handles the
   * scenario where bond transactions are imported with unit=1 but should reflect the actual holding quantity. It looks
   * up existing holdings and adjusts both units and quotation to match the portfolio position.
   *
   * <p>
   * This correction is necessary because some trading platforms report bond transactions differently than the actual
   * holding structure, requiring adjustment based on the current portfolio state to maintain accurate transaction
   * records.
   * </p>
   *
   * @param importTransactionHead The transaction header containing portfolio context
   * @param itp                   The import transaction position to potentially adjust
   */
  private void adjustBondUnitsAndQuotation(ImportTransactionHead importTransactionHead, ImportTransactionPos itp) {
    if (itp.getKnownOtherFlags().contains(
        ImportKnownOtherFlags.CAN_BOND_ADJUST_UNITS_AND_QUOTATION_WHEN_UNITS_EQUAL_ONE) && itp.getUnits().equals(1.0)) {
      Optional<HoldSecurityaccountSecurity> hssMatching = getHoldings(importTransactionHead, itp, false);
      if (hssMatching.isPresent()) {
        HoldSecurityaccountSecurity hss = hssMatching.get();
        itp.setUnits(hss.getHodlings());
        itp.setQuotation(itp.getQuotation() / itp.getUnits());
      }
    }
  }

  /**
   * Resolves security currency mismatches by selecting the correct security based on portfolio holdings. When a
   * security exists in multiple currencies (same ISIN, different currencies), this method determines the correct
   * security by examining the portfolio's actual holdings and matching against the ISIN/currency combination.
   *
   * <p>
   * This resolution is necessary when import templates cannot distinguish between securities with the same ISIN but
   * different trading currencies. The method uses portfolio holdings as the authoritative source for determining the
   * correct security currency.
   * </p>
   *
   * @param importTransactionHead The transaction header containing portfolio context
   * @param itp                   The import transaction position with potential currency mismatch
   */
  private void correctSecurityCurrencyMissmatch(ImportTransactionHead importTransactionHead, ImportTransactionPos itp) {
    if (itp.getKnownOtherFlags().contains(ImportKnownOtherFlags.SECURITY_CURRENCY_MISMATCH)) {
      Optional<HoldSecurityaccountSecurity> hssMatching = getHoldings(importTransactionHead, itp, true);
      if (hssMatching.isPresent()) {
        itp.removeKnowOtherFlags(ImportKnownOtherFlags.SECURITY_CURRENCY_MISMATCH);
        Security security = securityJpaRepository.getReferenceById(hssMatching.get().getHssk().getIdSecuritycurrency());
        itp.setSecurity(security);
      }
    }
  }

  /**
   * Represents a foreign-currency dividend entirely in the document's cash account currency. The payout currency
   * supplies the units for the amounts, while ISIN and cash currency identify the target security independently of
   * holdings. The explicit document rate converts quotation and costs; when rounding gross and taxes separately shifts
   * their difference by a cent against a net-converted bank credit, the quotation absorbs that conversion residual.
   * Also runs on retries of positions imported before this correction.
   */
  private boolean convertDividendToCashCurrency(ImportTransactionPos itp) {
    Double rate = itp.getCurrencyExRate();
    String sourceCurrency = itp.getCurrencySecurity();
    if (itp.getIdTransaction() != null || itp.getTransactionType() != TransactionType.DIVIDEND || itp.getIsin() == null
        || itp.getCashaccount() == null || itp.getQuotation() == null || itp.getUnits() == null || itp.getUnits() <= 0
        || itp.getCashaccountAmount() == null || itp.getAccruedInterest() != null || sourceCurrency == null
        || rate == null || !Double.isFinite(rate) || rate <= 0
        || !Objects.equals(itp.getCurrencyAccount(), itp.getCashaccount().getCurrency())
        || sourceCurrency.equals(itp.getCurrencyAccount())) {
      return false;
    }
    String costCurrency = itp.getCurrencyCost();
    if (costCurrency != null && !costCurrency.equals(sourceCurrency)
        && !costCurrency.equals(itp.getCurrencyAccount())) {
      return false;
    }
    Security target = securityJpaRepository.findByIsinAndCurrency(itp.getIsin(), itp.getCurrencyAccount());
    if (target == null) {
      return false;
    }
    if (normalizeDividendToCashCurrency(itp, target, rate, costCurrency)) {
      return true;
    }
    return itp.getKnownOtherFlags().contains(ImportKnownOtherFlags.CAN_BASE_CURRENCY_MAYBE_INVERSE)
        && normalizeDividendToCashCurrency(itp, target, 1.0 / rate, costCurrency);
  }

  private boolean normalizeDividendToCashCurrency(ImportTransactionPos itp, Security target, double rate,
      String costCurrency) {
    if (!Double.isFinite(rate) || rate <= 0) {
      return false;
    }
    double bookedCash = DataBusinessHelper.roundStandard(itp.getCashaccountAmount());
    double quotation = DataHelper.round(itp.getQuotation() * rate, BaseConstants.FID_MAX_FRACTION_DIGITS);
    double costRate = costCurrency == null || costCurrency.equals(itp.getCurrencySecurity()) ? rate : 1.0;
    Double tax = convertDividendCost(itp.getTaxCost(), costRate);
    Double fees = convertDividendCost(itp.getTransactionCost(), costRate);
    double convertedCosts = (tax == null ? 0.0 : tax) + (fees == null ? 0.0 : fees);
    boolean matchesComponents = amountsMatch(calcConvertedDividendCash(itp.getUnits(), quotation, convertedCosts),
        bookedCash);
    if (!matchesComponents && !reconcilesUnroundedDividendNet(itp, rate, costRate, bookedCash)) {
      return false;
    }
    if (!matchesComponents) {
      quotation = DataHelper.round((bookedCash + convertedCosts) / itp.getUnits(),
          BaseConstants.FID_MAX_FRACTION_DIGITS);
      if (!amountsMatch(calcConvertedDividendCash(itp.getUnits(), quotation, convertedCosts), bookedCash)) {
        return false;
      }
    }
    applyConvertedDividend(itp, target, quotation, tax, fees, costCurrency);
    return true;
  }

  private boolean reconcilesUnroundedDividendNet(ImportTransactionPos itp, double rate, double costRate,
      double bookedCash) {
    double sourceGross = DataBusinessHelper.round(itp.getUnits() * itp.getQuotation());
    double rawCosts = (itp.getTaxCost() == null ? 0.0 : itp.getTaxCost())
        + (itp.getTransactionCost() == null ? 0.0 : itp.getTransactionCost());
    return amountsMatch(calcTargetNetCash(sourceGross, rawCosts, rate, costRate), bookedCash) || amountsMatch(
        calcTargetNetCash(DataBusinessHelper.roundStandard(sourceGross), rawCosts, rate, costRate), bookedCash);
  }

  private double calcTargetNetCash(double sourceGross, double rawCosts, double rate, double costRate) {
    return DataBusinessHelper
        .roundStandard(costRate == rate ? (sourceGross - rawCosts) * rate : sourceGross * rate - rawCosts);
  }

  private double calcConvertedDividendCash(double units, double quotation, double convertedCosts) {
    return DataBusinessHelper.roundStandard(DataBusinessHelper.round(units * quotation) - convertedCosts);
  }

  private boolean amountsMatch(double candidate, double expected) {
    return Double.isFinite(candidate) && Math.abs(candidate - expected) <= ROUNDING_TOLERANCE_EPSILON;
  }

  private void applyConvertedDividend(ImportTransactionPos itp, Security target, double quotation, Double tax,
      Double fees, String costCurrency) {
    itp.setQuotation(quotation);
    itp.setTaxCost(tax, null, false);
    itp.setTransactionCost(fees);
    itp.setCurrencyCost(costCurrency == null ? null : target.getCurrency());
    itp.setCurrencySecurity(target.getCurrency());
    itp.setCurrencyExRate(null);
    itp.setSecurityRemoveFromFlag(target);
    itp.removeKnowOtherFlags(ImportKnownOtherFlags.CAN_CASH_SECURITY_CURRENCY_MISMATCH_BUT_EXCHANGE_RATE);
    itp.calcDiffCashaccountAmountWhenPossible();
  }

  private Double convertDividendCost(Double cost, double rate) {
    return cost == null ? null : DataBusinessHelper.roundStandard(cost * rate);
  }

  /**
   * Retrieves security holdings from the portfolio for validation and correction purposes. This method looks up
   * holdings based on ISIN, security account, and date to support various correction scenarios like currency mismatch
   * resolution and bond adjustments.
   *
   * @param importTransactionHead The transaction header containing portfolio context
   * @param itp                   The import transaction position requiring holdings lookup
   * @param unitsMustMatch        Whether to filter holdings by exact unit match (for bond adjustments)
   * @return Optional containing matching holdings, with preference for exact unit matches when required
   */
  private Optional<HoldSecurityaccountSecurity> getHoldings(ImportTransactionHead importTransactionHead,
      ImportTransactionPos itp, boolean unitsMustMatch) {
    LocalDate exDateOrTransactionDate = itp.getExDate() != null ? itp.getExDate()
        : itp.getTransactionTime().toLocalDate();
    List<HoldSecurityaccountSecurity> hssList = holdSecurityaccountSecurityJpaRepository
        .getByISINAndSecurityAccountAndDate(itp.getIsin(),
            importTransactionHead.getSecurityaccount().getIdSecuritycashAccount(), exDateOrTransactionDate);
    return hssList.stream().filter(hss -> !unitsMustMatch || itp.getUnits().equals(hss.getHodlings()) && unitsMustMatch)
        .findFirst().map(Optional::of).orElseGet(() -> hssList.stream().findFirst());
  }

  /**
   * Automatically sets missing currency exchange rates for dividend transactions in foreign currencies. This method
   * handles ETF and fund dividends that are paid in a different currency than the security's trading currency,
   * requiring automatic exchange rate lookup and application.
   *
   * <p>
   * The method:
   * </p>
   * <ul>
   * <li>Creates or finds the appropriate currency pair</li>
   * <li>Looks up historical exchange rates for the transaction date</li>
   * <li>Applies exchange rates to dividend amounts and tax costs</li>
   * <li>Adjusts quotations for currency conversion</li>
   * </ul>
   *
   * @param itp The import transaction position requiring exchange rate calculation
   * @return The currency pair ID used for the exchange rate, or null if no rate was needed
   * @throws DataViolationException when no exchange rate exists on or before the transaction date
   */
  private Integer setPossibleMissingCurrencyExRate(ImportTransactionPos itp) {
    if (itp.getCurrencyExRate() == null
        && itp.getKnownOtherFlags()
            .contains(ImportKnownOtherFlags.CAN_CASH_SECURITY_CURRENCY_MISMATCH_BUT_EXCHANGE_RATE)
        && itp.getCashaccount().getCurrency() != null && itp.getSecurity().getCurrency() != null
        && !itp.getCashaccount().getCurrency().equals(itp.getSecurity().getCurrency())) {
      Currencypair currencypair = DataBusinessHelper.getCurrencypairWithSetOfFromAndTo(itp.getSecurity().getCurrency(),
          itp.getCashaccount().getCurrency());
      // It is as currency
      Integer idCurrencypair = this.currencypairJpaRepository.findOrCreateCurrencypairByFromAndToCurrency(
          currencypair.getFromCurrency(), currencypair.getToCurrency(), true).getIdSecuritycurrency();
      ISecuritycurrencyIdDateClose idc = historyquoteJpaRepository
          .getCertainOrOlderDayInHistorquoteByIdSecuritycurrency(idCurrencypair, itp.getTransactionTime().toLocalDate(),
              false);
      if (idc == null) {
        throw new DataViolationException("currencypair", "gt.import.exchangerate.missing",
            new Object[] { currencypair.getFromCurrency() + "/" + currencypair.getToCurrency(),
                itp.getTransactionTime().toLocalDate() });
      }
      itp.setCurrencyExRate(idc.getClose());
      if (itp.getTaxCost() != null) {
        itp.setTaxCost(itp.getTaxCost() / idc.getClose(), 0.0, false);
      }
      itp.setQuotation(itp.getQuotation() / idc.getClose());
      return idCurrencypair;
    }
    return null;
  }

  /**
   * Determines and loads currency pairs for multi-currency transactions with exchange rates. This method identifies the
   * appropriate currency pair based on transaction type and manages efficient currency pair loading for batch
   * operations.
   *
   * <p>
   * Currency pair determination logic:
   * </p>
   * <ul>
   * <li><b>WITHDRAWAL:</b> From transaction currency to connected transaction currency</li>
   * <li><b>DEPOSIT:</b> From connected transaction currency to transaction currency</li>
   * <li><b>Other types:</b> From security currency to cash account currency</li>
   * </ul>
   *
   * @param itp                            The import transaction position with exchange rate information
   * @param idItpMap                       Map of connected import positions for transfer transactions
   * @param currencypairs                  Pre-loaded currency pairs for efficiency (may be null)
   * @param loadCurrencypairsWhenNotLoaded Whether to load all currency pairs if not provided
   * @return The currency pair ID for the transaction, or null if no currency pair needed
   */
  private Integer getPossibleCurrencypairAndLoadCurrencypairs(ImportTransactionPos itp,
      Map<Integer, ImportTransactionPos> idItpMap, List<Currencypair> currencypairs,
      boolean loadCurrencypairsWhenNotLoaded) {
    Integer idCurrencypair = null;
    Currencypair currencypair = null;
    if (itp.getCurrencyExRate() != null) {
      // Must have a currencypair
      switch (itp.getTransactionType()) {
      case WITHDRAWAL:
        currencypair = DataBusinessHelper.getCurrencypairWithSetOfFromAndTo(itp.getCurrencyAccount(),
            idItpMap.get(itp.getConnectedIdTransactionPos()).getCurrencyAccount());
        break;
      case DEPOSIT:
        currencypair = DataBusinessHelper.getCurrencypairWithSetOfFromAndTo(
            idItpMap.get(itp.getConnectedIdTransactionPos()).getCurrencyAccount(), itp.getCurrencyAccount());
        break;
      default:
        currencypair = DataBusinessHelper.getCurrencypairWithSetOfFromAndTo(itp.getCurrencySecurity(),
            itp.getCashaccount().getCurrency());
      }
      if (currencypair == null) {
        // Source and target currency are equal or unknown, there is no pair to convert with
        return null;
      }
      if (currencypairs == null && loadCurrencypairsWhenNotLoaded) {
        currencypairs = this.currencypairJpaRepository.findAll();
      }
      if (currencypairs != null) {
        idCurrencypair = this.currencypairJpaRepository.findOrCreateCurrencypairByFromAndToCurrency(currencypairs,
            currencypair.getFromCurrency(), currencypair.getToCurrency()).getIdSecuritycurrency();
      } else {
        idCurrencypair = this.currencypairJpaRepository.findOrCreateCurrencypairByFromAndToCurrency(
            currencypair.getFromCurrency(), currencypair.getToCurrency(), true).getIdSecuritycurrency();
      }
    }
    return idCurrencypair;
  }

  /**
   * Books a cash account transfer in its own database transaction. A transfer that violates a rule, such as a forbidden
   * overdraft, is rolled back; both positions stay open with the reason and the remaining positions are processed.
   *
   * @param itpList        the two sides of the transfer
   * @param user           the authenticated user
   * @param idCurrencypair the currency pair ID for multi-currency transfers
   * @return the saved pairs, empty when the transfer could not be booked
   */
  private List<SavedImpPosAndTransaction> saveCashAccountTransferOrErrors(ImportTransactionPos[] itpList, User user,
      Integer idCurrencypair) {
    Integer[] idTransactions = Stream.of(itpList).map(ImportTransactionPos::getIdTransaction).toArray(Integer[]::new);
    try {
      return transactionTemplate.execute(_ -> saveCashAccountTransferTransaction(itpList, user, idCurrencypair));
    } catch (DataViolationException dvex) {
      for (int i = 0; i < itpList.length; i++) {
        itpList[i].setIdTransaction(idTransactions[i]);
        saveTransactionErrors(itpList[i], dvex);
      }
      return List.of();
    }
  }

  /**
   * Creates and saves cash account transfer transactions from paired import positions. This method handles the
   * coordination of withdrawal and deposit transactions that represent money transfers between cash accounts, ensuring
   * both sides are created atomically with proper transaction linking.
   *
   * <p>
   * The method:
   * </p>
   * <ul>
   * <li>Creates paired Transaction objects for withdrawal and deposit</li>
   * <li>Handles existing transaction updates for import corrections</li>
   * <li>Ensures proper transaction sequencing and reference linking</li>
   * <li>Updates import positions with created transaction IDs</li>
   * </ul>
   *
   * @param itpList        Array of exactly two import positions (withdrawal and deposit)
   * @param user           The authenticated user for tenant validation
   * @param idCurrencypair The currency pair ID for multi-currency transfers
   * @return List of saved transaction and import position pairs
   */
  private List<SavedImpPosAndTransaction> saveCashAccountTransferTransaction(ImportTransactionPos[] itpList, User user,
      Integer idCurrencypair) {
    Transaction[] existingTransactions = new Transaction[2];
    Transaction[] transactions = new Transaction[2];
    for (int i = 0; i < itpList.length; i++) {
      transactions[i] = new Transaction(itpList[i].getCashaccount(), itpList[i].getCashaccountAmount(),
          itpList[i].getTransactionType(), itpList[i].getTransactionTime());
      transactions[i].setCurrencyExRate(itpList[i].getCurrencyExRate());
      transactions[i].setIdCurrencypair(idCurrencypair);
      transactions[i].setTaxCost(itpList[i].getTaxCost());
      transactions[i].setIdTenant(user.getIdTenant());
      if (itpList[i].getIdTransaction() != null) {
        existingTransactions[i] = transactionJpaRepository.findByIdTransactionAndIdTenant(itpList[i].getIdTransaction(),
            user.getIdTenant());
        transactions[i]
            .setIdTransaction(existingTransactions[i] == null ? null : existingTransactions[i].getIdTransaction());
      }
    }
    CashAccountTransfer cashAccountTransfer = new CashAccountTransfer(transactions);
    CashAccountTransfer cashAccountTransferExisting = existingTransactions[0] != null
        ? new CashAccountTransfer(existingTransactions)
        : new CashAccountTransfer(cashAccountTransfer.getWithdrawalTransaction(),
            cashAccountTransfer.getDepositTransaction());
    cashAccountTransfer = transactionJpaRepository.updateCreateCashaccountTransfer(cashAccountTransfer,
        cashAccountTransferExisting);
    transactions = cashAccountTransfer.getTransactionsAsArray();
    int i = (itpList[0].getTransactionType() == transactions[0].getTransactionType()) ? 0 : 1;
    itpList[i].setIdTransaction(transactions[0].getIdTransaction());
    itpList[(i + 1) % 2].setIdTransaction(transactions[1].getIdTransaction());
    Stream.of(itpList).forEach(itp -> {
      itp.setIdTransactionMaybe(null);
      itp.setTransactionError(null);
    });
    List<SavedImpPosAndTransaction> sip = new ArrayList<>();
    for (int k = 0; k < itpList.length; k++) {
      sip.add(
          new SavedImpPosAndTransaction(transactions[(i + k) % 2], importTransactionPosJpaRepository.save(itpList[k])));
    }
    return sip;
  }

  /**
   * Creates and saves a single financial transaction from an import position with error handling. This method converts
   * a validated import position into a permanent transaction record, applying proper transactional boundaries and
   * comprehensive error handling for data violations.
   *
   * <p>
   * The method executes within a transaction template to ensure:
   * </p>
   * <ul>
   * <li>Atomic transaction creation or update</li>
   * <li>Proper rollback on validation errors</li>
   * <li>Error capture and storage for user feedback</li>
   * <li>Import position updates with transaction references</li>
   * </ul>
   *
   * @param importTransactionHead The transaction header containing context
   * @param itp                   The import transaction position to convert
   * @param user                  The authenticated user for tenant validation
   * @param idCurrencypair        The currency pair ID for multi-currency transactions
   * @return Optional containing the saved transaction and position pair, empty if creation failed
   */
  private Optional<SavedImpPosAndTransaction> saveSingleTransaction(ImportTransactionHead importTransactionHead,
      ImportTransactionPos itp, User user, Integer idCurrencypair) {

    return transactionTemplate.execute(status -> {
      try {
        // Book the imported document amount (so the cash account ties out to the statement) and let validation
        // record the residual rounding difference when either the user explicitly accepted the total difference
        // ("Accept difference total") or the template configured a calcRounding tolerance for this currency.
        // Otherwise keep the previous behaviour of booking the calculated amount.
        Double roundingStep = itp.getCalcRoundingStep();
        boolean explicitlyAccepted = itp.getAcceptedTotalDiff() != null;
        double cashaccountAmount = explicitlyAccepted || roundingStep != null ? itp.getCashaccountAmount()
            : itp.getCalcCashaccountAmount();
        Transaction transaction = new Transaction(importTransactionHead.getSecurityaccount().getIdSecuritycashAccount(),
            itp.getCashaccount(), itp.getSecurity(), cashaccountAmount, itp.getUnits(), itp.getQuotation(),
            itp.getTransactionType(), itp.getTaxCost(), itp.getTransactionCost(), itp.getAccruedInterest(),
            itp.getTransactionTime(), itp.getCurrencyExRate(), idCurrencypair, itp.getExDate(),
            itp.getTaxableInterest());
        transaction.setAcceptableRoundingStep(roundingStep);
        transaction.setRoundingDiffExplicitlyAccepted(explicitlyAccepted);
        if (itp.getTransactionType() == TransactionType.FINANCE_COST) {
          linkFinanceCostToOpenMarginPosition(importTransactionHead, itp, transaction);
        }

        Transaction existingEntity = null;
        if (itp.getIdTransaction() != null) {
          // Existing transaction, it will be checked for the right tenant
          existingEntity = transactionJpaRepository.findByIdTransactionAndIdTenant(itp.getIdTransaction(),
              user.getIdTenant());
        }

        if (itp.getIdTransaction() == null || itp.getIdTransaction() != null && existingEntity != null) {
          // New or existing transaction can be created or updated
          transaction.setIdTenant(user.getIdTenant());
          Transaction savedTransaction = transactionJpaRepository.saveOnlyAttributesFormImport(transaction,
              existingEntity);
          itp.setIdTransaction(savedTransaction.getIdTransaction());
          itp.setIdTransactionMaybe(null);
          itp.setTransactionError(null);
          return Optional
              .of(new SavedImpPosAndTransaction(savedTransaction, importTransactionPosJpaRepository.save(itp)));
        }
      } catch (DataViolationException dvex) {
        saveTransactionErrors(itp, dvex);
      } catch (Exception ex) {
        log.error(ex.getMessage(), ex);
        status.setRollbackOnly();
      }
      return Optional.empty();
    });
  }

  /**
   * Resolves the mandatory link between an imported finance cost and its open margin position. A finance cost on a
   * margin instrument must reference the opening transaction via connectedIdTransaction, otherwise the transaction
   * validation treats it as an opening position and fails. Since import documents carry no reference to the opening
   * transaction, the open position is determined from the existing margin transactions of the security account: the
   * link is set only when exactly one position is open at the transaction time. With none or several open positions the
   * import position is failed with a translated error, so the user creates the transaction manually.
   *
   * @param importTransactionHead the transaction header providing the target security account
   * @param itp                   the import position of type FINANCE_COST
   * @param transaction           the transaction being built, receiving the connected transaction ID
   * @throws DataViolationException if no or more than one open margin position exists at the transaction time
   */
  private void linkFinanceCostToOpenMarginPosition(ImportTransactionHead importTransactionHead,
      ImportTransactionPos itp, Transaction transaction) {
    if (itp.getSecurity() != null && itp.getSecurity().isMarginInstrument()) {
      List<Transaction> marginTransactions = transactionJpaRepository
          .getMarginTransactionMapForSecurityaccountAndSecurity(
              importTransactionHead.getSecurityaccount().getIdSecuritycashAccount(),
              itp.getSecurity().getIdSecuritycurrency());
      List<Transaction> openPositions = SecurityMarginUnitsCheck.getOpenPositionsAt(marginTransactions,
          itp.getTransactionTime());
      if (openPositions.size() == 1) {
        transaction.setConnectedIdTransaction(openPositions.getFirst().getIdTransaction());
      } else {
        throw new DataViolationException("transaction.type",
            openPositions.isEmpty() ? "gt.import.financecost.no.open.position"
                : "gt.import.financecost.ambiguous.open.position",
            new Object[] { itp.getSecurity().getName(), itp.getTransactionTime().toLocalDate() });
      }
    }
  }

  /**
   * Captures and stores detailed error information for failed transaction creation attempts. This method processes
   * validation exceptions and converts them into user-friendly error messages stored on the import position for
   * troubleshooting and correction guidance.
   *
   * <p>
   * Error information includes:
   * </p>
   * <ul>
   * <li>Field-specific validation failure details</li>
   * <li>Constraint violation descriptions</li>
   * <li>Business rule validation messages</li>
   * <li>Formatted error text for user display</li>
   * </ul>
   *
   * @param itp  The import transaction position that failed transaction creation
   * @param dvex The data violation exception containing detailed error information
   */
  private void saveTransactionErrors(ImportTransactionPos itp, DataViolationException dvex) {
    final StringBuilder errorStringBuilder = new StringBuilder();
    ValidationError validationError = RestHelper.createValidationError(dvex, messageSource);
    validationError.getFieldErrors()
        .forEach(fe -> errorStringBuilder.append(fe.getField() + ": " + fe.getMessage() + BaseConstants.NEW_LINE));
    itp.setTransactionError(errorStringBuilder.toString());
    importTransactionPosJpaRepository.save(itp);
  }

  @Override
  public void setTrasactionIdToNullWhenExists(Integer idTransaction) {
    importTransactionPosJpaRepository.findByIdTransaction(idTransaction).ifPresent(itp -> {
      itp.setIdTransaction(null);
      itp.setConnectedIdTransactionPos(null);
      importTransactionPosJpaRepository.save(itp);
    });
  }

  @Override
  @Transactional
  public int assignSecurityToMatchingImportPositions(Security security) {
    if (security == null || security.getIsin() == null || security.getCurrency() == null) {
      return 0;
    }

    List<ImportTransactionPos> matchingPositions = importTransactionPosJpaRepository
        .findByIsinAndCurrencyWithNoSecurity(security.getIsin(), security.getCurrency());

    if (matchingPositions.isEmpty()) {
      return 0;
    }

    log.info("Auto-assigning security {} (ISIN={}, currency={}) to {} import positions",
        security.getIdSecuritycurrency(), security.getIsin(), security.getCurrency(), matchingPositions.size());

    for (ImportTransactionPos itp : matchingPositions) {
      itp.setSecurityRemoveFromFlag(security);
      setCheckReadyForSingleTransaction(itp);
    }

    importTransactionPosJpaRepository.saveAll(matchingPositions);
    return matchingPositions.size();
  }

  /**
   * Data holder class that links a successfully created transaction with its corresponding import position. This class
   * serves as a return type for transaction creation operations, providing both the permanent transaction record and
   * the updated import position that references it.
   *
   * <p>
   * This pairing is essential for:
   * </p>
   * <ul>
   * <li>Tracking the relationship between import data and created transactions</li>
   * <li>Providing feedback on successful transaction creation</li>
   * <li>Supporting rollback operations if needed</li>
   * <li>Maintaining audit trails for import processing</li>
   * </ul>
   *
   * <p>
   * The class uses public fields for simplicity and performance, as it serves as a data transfer object within the
   * import processing workflow.
   * </p>
   */
  public static class SavedImpPosAndTransaction {
    /** The successfully created or updated transaction record */
    public Transaction transaction;

    /** The import position that was converted to the transaction, now containing transaction reference */
    public ImportTransactionPos importTransactionPos;

    /**
     * Creates a new link between a saved transaction and its corresponding import position.
     *
     * @param transaction          The successfully created or updated transaction
     * @param importTransactionPos The import position that was converted, updated with transaction ID
     */
    public SavedImpPosAndTransaction(Transaction transaction, ImportTransactionPos importTransactionPos) {
      this.transaction = transaction;
      this.importTransactionPos = importTransactionPos;
    }

  }

  /**
   * Result of {@link #createAndSaveTransactionsFromImpPos(List, Map)}. Carries the successfully created
   * transaction/position pairs together with the number of transactions that were not created because the tenant
   * reached the total transaction limit ({@code gt.max.transaction}). Already-created transactions are kept; positions
   * not imported because of the limit are left untouched so they can be imported later.
   */
  public static class CreatedTransactionsResult {
    /** The successfully created or updated transaction and position pairs. */
    public final List<SavedImpPosAndTransaction> savedImpPosAndTransactions;

    public CreatedTransactionsResult(List<SavedImpPosAndTransaction> savedImpPosAndTransactions) {
      this.savedImpPosAndTransactions = savedImpPosAndTransactions;
    }
  }
}
