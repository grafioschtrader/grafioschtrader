package grafioschtrader.repository;

import java.lang.annotation.Annotation;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.BaseConstants;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.GeneralNotTranslatedWithArgumentsException;
import grafiosch.repository.BaseRepositoryImpl;
import grafiosch.service.EntityLimitService;
import grafiosch.types.OperationType;
import grafioschtrader.GlobalConstants;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.common.SecurityaccountTradingEligibility;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.dto.CashAccountTransfer;
import grafioschtrader.dto.ClosedMarginUnits;
import grafioschtrader.dto.ExDateFromTaxDataResult;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.IctaxSecurityTaxData;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Securitycashaccount;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.TradingDaysPlus;
import grafioschtrader.entities.Transaction;
import grafioschtrader.exceptions.TransactionLimitExceededException;
import grafioschtrader.instrument.SecurityGeneralUnitsCheck;
import grafioschtrader.instrument.SecurityMarginUnitsCheck;
import grafioschtrader.reportviews.currencypair.CurrencypairWithTransaction;
import grafioschtrader.reportviews.transaction.CashaccountTransactionPosition;
import grafioschtrader.repository.helper.TransactionPreImage;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.tax.swiss.ictax.IctaxExDateMatcher;
import grafioschtrader.types.TransactionType;

public class TransactionJpaRepositoryImpl extends BaseRepositoryImpl<Transaction>
    implements TransactionJpaRepositoryCustom {

  @Autowired
  private EntityLimitService entityLimitService;

  @Autowired
  private TransactionJpaRepository transactionJpaRepository;

  @Autowired
  private PortfolioJpaRepository portfolioJpaRepository;

  @Autowired
  private SecuritysplitJpaRepository securitysplitJpaRepository;

  @Autowired
  private GlobalparametersService globalparametersService;

  @Autowired
  private SecurityaccountJpaRepository securityaccountJpaRepository;

  @Autowired
  private TradingDaysPlusJpaRepository tradingDaysPlusJpaRepository;

  @Autowired
  private HoldSecurityaccountSecurityJpaRepository holdSecurityaccountSecurityRepository;

  @Autowired
  private HoldCashaccountBalanceJpaRepository holdCashaccountBalanceJpaRepository;

  @Autowired
  private HoldCashaccountDepositJpaRepository holdCashaccountDepositJpaRepository;

  @Autowired
  private CurrencypairJpaRepository currencypairJpaRepository;

  @Autowired
  private TenantJpaRepository tenantJpaRepository;

  @Autowired
  private IctaxSecurityTaxDataJpaRepository ictaxSecurityTaxDataJpaRepository;

  // Circular Dependency -> Lazy
  private CashaccountJpaRepository cashaccountJpaRepository;

  // Circular Dependency -> Lazy
  private ImportTransactionPosJpaRepository importTransactionPosJpaRepository;

  ///////////////////////////////////////////////////////////////////////////////
  // Methods with general Transaction
  //////////////////////////////////////////////////////////////////////////////
  @Autowired
  public void setCashaccountJpaRepository(@Lazy final CashaccountJpaRepository cashaccountJpaRepository) {
    this.cashaccountJpaRepository = cashaccountJpaRepository;
  }

  @Autowired
  public void setImportTransactionPosJpaRepository(
      @Lazy final ImportTransactionPosJpaRepository importTransactionPosJpaRepository) {
    this.importTransactionPosJpaRepository = importTransactionPosJpaRepository;
  }

  @Override
  public List<Transaction> getSecurityAccountWithFeesAndIntrerestTransactionsByTenant(Integer idTenant) {
    return transactionJpaRepository.getSecurityAccountTransactionsByTenant(idTenant,
        TransactionType.DIVIDEND.getValue());
  }

  @Override
  public List<Transaction> getTransactionsByIdPortfolio(Integer idPortfolio, Integer idTenant) {
    Portfolio portfolio = portfolioJpaRepository.getReferenceById(idPortfolio);
    if (!idTenant.equals(portfolio.getIdTenant())) {
      throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
    }
    return transactionJpaRepository.getTransactionsByIdPortfolio(idPortfolio);
  }

  @Override
  // READ_COMMITTED: HoldDailyTotalService may commit the marker of the tenant while this booking waits for it
  @Transactional(isolation = Isolation.READ_COMMITTED)
  @Modifying
  public CashAccountTransfer updateCreateCashaccountTransfer(CashAccountTransfer cashAccountTransfer,
      CashAccountTransfer cashAccountTransferExisting) {

    cashAccountTransferExisting = new CashAccountTransfer(
        prepareTransactionUpdate(cashAccountTransfer.getWithdrawalTransaction()),
        prepareTransactionUpdate(cashAccountTransfer.getDepositTransaction()));
    checkTransactionSecurityAndCashaccountBeforSave(cashAccountTransfer.getWithdrawalTransaction());
    checkTransactionSecurityAndCashaccountBeforSave(cashAccountTransfer.getDepositTransaction());
    checkCurrencypair(cashAccountTransfer.getWithdrawalTransaction(),
        cashAccountTransfer.getWithdrawalTransaction().getCashaccount().getCurrency(),
        cashAccountTransfer.getDepositTransaction().getCashaccount().getCurrency(),
        cashAccountTransfer.getDepositTransaction());
    cashAccountTransfer.getDepositTransaction().clearCurrencypairExRate();

    cashAccountTransfer.setToMinus();

    Integer withdrawalCurrencyFraction = globalparametersService
        .getPrecisionForCurrency(cashAccountTransfer.getWithdrawalTransaction().getCashaccount().getCurrency());

    cashAccountTransfer.validateWithdrawalCashaccountAmount(withdrawalCurrencyFraction);
    cashAccountTransfer.makeAbsToatalAmount();
    // Snapshot both sides before anything is saved: a transfer whose date or accounts moved has to recalculate the
    // holdings of where it used to be, and merge overwrites the existing instances in place.
    final TransactionPreImage withdrawalPreImage = TransactionPreImage
        .of(cashAccountTransferExisting.getWithdrawalTransaction());
    final TransactionPreImage depositPreImage = TransactionPreImage
        .of(cashAccountTransferExisting.getDepositTransaction());
    CashAccountTransfer newCashAccountTransfer = new CashAccountTransfer(
        processAndSaveTransaction(cashAccountTransfer.getWithdrawalTransaction(),
            cashAccountTransferExisting.getWithdrawalTransaction(), withdrawalPreImage, null, true, true),
        processAndSaveTransaction(cashAccountTransfer.getDepositTransaction(),
            cashAccountTransferExisting.getDepositTransaction(), depositPreImage, null, true, true));
    newCashAccountTransfer.connectTransactions();
    CashAccountTransfer cat = new CashAccountTransfer(
        this.transactionJpaRepository.saveAll(newCashAccountTransfer.getTransactionAsList()));
    holdCashaccountDepositJpaRepository.adjustCashaccountDepositOrWithdrawal(cat.getDepositTransaction(),
        depositPreImage, cat.getWithdrawalTransaction(), withdrawalPreImage);
    return cat;
  }

  @Override
//  @Transactional
//  @Modifying
  public Transaction saveOnlyAttributesFormImport(final Transaction transaction, Transaction existingEntity) {
    // return processAndSaveTransaction(transaction, existingEntity, null, false,
    // false);
    return saveOnly(transaction, existingEntity, null);
  }

  @Override
  // READ_COMMITTED: HoldDailyTotalService may commit the marker of the tenant while this booking waits for it
  @Transactional(isolation = Isolation.READ_COMMITTED)
  @Modifying
  public Transaction saveOnlyAttributes(final Transaction transaction, Transaction existingEntity,
      final Set<Class<? extends Annotation>> updatePropertyLevelClasses) {
    return saveOnly(transaction, existingEntity, updatePropertyLevelClasses);
  }

  @Override
  @Transactional
  @Modifying
  public Transaction updateTaxableInterest(final Integer idTransaction, final boolean taxableInterest) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    final Transaction transaction = transactionJpaRepository.findByIdTransactionAndIdTenant(idTransaction,
        user.getIdTenant());
    if (transaction == null) {
      throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
    }
    assertOpeningUnchanged(transaction);
    if (transaction.getTransactionType() != TransactionType.DIVIDEND
        && transaction.getTransactionType() != TransactionType.INTEREST_CASHACCOUNT) {
      throw new GeneralNotTranslatedWithArgumentsException("gt.transaction.taxableinterest.wrong.type", null);
    }
    // The taxable flag is a read-time tax-reporting input only, so no holdings recalculation is required.
    // Save directly to bypass the closedUntil / active-to-date / trading-period guards of the normal save path.
    transaction.setTaxableInterest(taxableInterest);
    transaction.setSkipClosedUntilCheck(true);
    return transactionJpaRepository.save(transaction);
  }

  @Override
  @Transactional
  @Modifying
  public ExDateFromTaxDataResult applyExDatesFromTaxData(final short taxYear) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    final List<Transaction> dividends = transactionJpaRepository
        .getDividendTransactionsByTenantAndPeriod(user.getIdTenant(), TransactionType.DIVIDEND.getValue(),
            LocalDate.of(taxYear, 1, 1), LocalDate.of(taxYear, 12, 31))
        .stream().filter(t -> !t.isSimulationOpening()).toList();

    final List<Transaction> withoutExDate = dividends.stream().filter(t -> t.getExDate() == null).toList();
    final int alreadySet = dividends.size() - withoutExDate.size();
    if (withoutExDate.isEmpty()) {
      return new ExDateFromTaxDataResult(dividends.size(), alreadySet, 0, 0);
    }

    final List<String> isins = withoutExDate.stream().map(t -> t.getSecurity().getIsin()).distinct().toList();
    final List<IctaxSecurityTaxData> taxData = ictaxSecurityTaxDataJpaRepository.findByIsinInAndTaxYear(isins, taxYear);
    final Map<Transaction, LocalDate> matches = IctaxExDateMatcher.assignExDates(withoutExDate, taxData,
        IctaxExDateMatcher.DEFAULT_TOLERANCE_DAYS);

    // The ex-date is a read-time tax-reporting input only, so no holdings recalculation is required. Save directly to
    // bypass the closedUntil / active-to-date / trading-period guards of the normal save path (same rationale as
    // updateTaxableInterest).
    for (Map.Entry<Transaction, LocalDate> entry : matches.entrySet()) {
      final Transaction transaction = entry.getKey();
      transaction.setExDate(entry.getValue());
      transaction.setSkipClosedUntilCheck(true);
      transactionJpaRepository.save(transaction);
    }
    return new ExDateFromTaxDataResult(dividends.size(), alreadySet, matches.size(),
        withoutExDate.size() - matches.size());
  }

  @Override
  public void throwWhenTransactionLimitReached(Integer idTenant, int rows) {
    if (rows < 0) {
      throw new IllegalArgumentException("Transaction row count must not be negative");
    }
    if (rows == 0) {
      return;
    }
    Optional<Integer> maxOpt = entityLimitService.resolveForCurrentUser(LimitKeyConfig.KEY_TRANSACTION);
    if (maxOpt.isPresent() && (long) transactionJpaRepository.countByIdTenant(idTenant) + rows > maxOpt.get()) {
      throw new TransactionLimitExceededException(maxOpt.get());
    }
  }

  private Transaction saveOnly(final Transaction transaction, Transaction existingEntity,
      final Set<Class<? extends Annotation>> updatePropertyLevelClasses) {
    if (transaction.getSecurity() != null && transaction.getIdTenant() != null) {
      tenantJpaRepository.lockMonitoringTenant(transaction.getIdTenant());
    }
    existingEntity = prepareTransactionUpdate(transaction);
    assertSpinOffEntitlement(existingEntity, transaction);
    // Must happen before checkTransactionSecurityAndCashaccountBeforSave and the save: existingEntity is the managed
    // instance that merge writes the new values into, so the old coordinates are only readable now.
    final TransactionPreImage preImage = TransactionPreImage.of(existingEntity);
    Securityaccount securityaccount = checkTransactionSecurityAndCashaccountBeforSave(transaction);
    checkCurrencypair(transaction);
    return processAndSaveTransaction(transaction, existingEntity, preImage, securityaccount, true, false);
  }

  /**
   * Resolves the persisted pre-image, protects the opening ledger and retains metadata that JSON cannot supply. New
   * internal opening bookings have no id and keep their server-assigned metadata.
   */
  private Transaction prepareTransactionUpdate(Transaction transaction) {
    if (transaction.getIdTransaction() == null) {
      return null;
    }
    Transaction stored = transactionJpaRepository.findByIdTransactionAndIdTenant(transaction.getIdTransaction(),
        transaction.getIdTenant());
    if (stored == null) {
      throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
    }
    assertOpeningUnchanged(stored);
    assertNotSpinOffLeg(stored);
    transaction.setSimulationOpening(stored.isSimulationOpening());
    transaction.setAlgoFillId(stored.getAlgoFillId());
    transaction.setAlgoSignalId(stored.getAlgoSignalId());
    transaction.setAlgoTrancheTargets(stored.getAlgoTrancheTargets());
    return stored;
  }

  /** Checks the stored link as well, so changing one side cannot alter a protected transfer. */
  private void assertOpeningUnchanged(Transaction stored) {
    Transaction connected = !stored.isCashaccountTransfer() ? null
        : transactionJpaRepository.findByIdTransactionAndIdTenant(stored.getConnectedIdTransaction(),
            stored.getIdTenant());
    if (stored.isSimulationOpening() || connected != null && connected.isSimulationOpening()) {
      throw new GeneralNotTranslatedWithArgumentsException("gt.simulation.opening.protected", null);
    }
  }

  @Override
  public ClosedMarginUnits getClosedMarginUnitsByIdTransaction(final Integer idTransaction) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    List<Transaction> transactions = transactionJpaRepository
        .findByIdTenantAndConnectedIdTransactionAndUnitsIsNotNull(user.getIdTenant(), idTransaction);
    Double units = transactions.stream().filter(
        t -> t.getTransactionType() == TransactionType.ACCUMULATE || t.getTransactionType() == TransactionType.REDUCE)
        .map(t -> t.getUnits() * (t.getTransactionType() == TransactionType.ACCUMULATE ? 1 : -1))
        .reduce(0.0, (a, b) -> a + b);
    return new ClosedMarginUnits(!transactions.isEmpty(), units);
  }

  /**
   * Validates that a transaction's cash and security accounts belong to the correct tenant, and that the transaction
   * date is not within a closed period.
   *
   * @param transaction the transaction to validate
   * @return the security account if one is associated with the transaction, null otherwise
   * @throws SecurityException      if accounts don't belong to the current tenant
   * @throws DataViolationException if transaction date is within a closed period
   */
  private Securityaccount checkTransactionSecurityAndCashaccountBeforSave(Transaction transaction) {
    Securityaccount securityaccount = null;
    if (transaction.getIdSecurityaccount() != null) {
      securityaccount = securityaccountJpaRepository
          .findByIdSecuritycashAccountAndIdTenant(transaction.getIdSecurityaccount(), transaction.getIdTenant());
      if (securityaccount == null) {
        throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
      }
    }
    final Cashaccount cashaccount = this.cashaccountJpaRepository.findByIdSecuritycashAccountAndIdTenant(
        transaction.getCashaccount().getIdSecuritycashAccount(), transaction.getIdTenant());
    if (cashaccount == null) {
      throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
    } else {
      transaction.setCashaccount(cashaccount);
    }

    // Validate transaction date against closedUntil restriction
    checkTransactionDateAgainstClosedUntil(transaction, cashaccount);

    // Validate transaction date against the accounts' active-until date
    checkTransactionDateAgainstActiveToDate(transaction, cashaccount, securityaccount);

    // Validate trading period restrictions
    checkTradingPeriodAllowed(transaction, securityaccount);

    return securityaccount;
  }

  /**
   * Validates that the transaction date does not fall after the active-until date of the cash account or, when present,
   * the security account. A {@code null} active-until date means the account is active indefinitely and imposes no
   * restriction. This complements the closedUntil check by preventing bookings into terminated accounts.
   *
   * @param transaction     the transaction to validate
   * @param cashaccount     the cash account associated with the transaction (always present)
   * @param securityaccount the security account associated with the transaction, or null for cash-only transactions
   * @throws DataViolationException if the transaction date is after an account's active-until date
   */
  private void checkTransactionDateAgainstActiveToDate(Transaction transaction, Cashaccount cashaccount,
      Securityaccount securityaccount) {
    LocalDate transactionDate = transaction.getTransactionTime().toLocalDate();
    checkSingleAccountActiveToDate(cashaccount, transactionDate);
    checkSingleAccountActiveToDate(securityaccount, transactionDate);
  }

  /**
   * Throws a {@link DataViolationException} when the given account has an active-until date that is before the
   * transaction date. Does nothing when the account is null or has no active-until date.
   *
   * @param account         the cash or security account to check (may be null)
   * @param transactionDate the date of the transaction
   */
  private void checkSingleAccountActiveToDate(Securitycashaccount account, LocalDate transactionDate) {
    if (account == null || account.getActiveToDate() == null) {
      return;
    }
    if (transactionDate.isAfter(account.getActiveToDate())) {
      throw new DataViolationException("transaction.time", "gt.transaction.date.after.account.active",
          new Object[] { account.getName(), account.getActiveToDate() });
    }
  }

  /**
   * Validates that the transaction date is after the effective closedUntil date. Uses portfolio's closedUntil if set,
   * otherwise falls back to tenant's closedUntil.
   *
   * @param transaction the transaction to validate
   * @throws DataViolationException if transaction date is on or before closedUntil
   */
  @Override
  public void checkNotInClosedPeriod(Transaction transaction) {
    checkTransactionDateAgainstClosedUntil(transaction, transaction.getCashaccount());
  }

  private void checkTransactionDateAgainstClosedUntil(Transaction transaction, Cashaccount cashaccount) {
    if (transaction.isSkipClosedUntilCheck()) {
      return;
    }
    Portfolio portfolio = cashaccount.getPortfolio();
    LocalDate effectiveClosedUntil = portfolio != null ? portfolio.getClosedUntil() : null;

    if (effectiveClosedUntil == null) {
      // Fallback to tenant's closedUntil
      Tenant tenant = tenantJpaRepository.getReferenceById(transaction.getIdTenant());
      effectiveClosedUntil = tenant.getClosedUntil();
    }

    if (effectiveClosedUntil != null) {
      LocalDate transactionDate = transaction.getTransactionTime().toLocalDate();
      if (!transactionDate.isAfter(effectiveClosedUntil)) {
        throw new DataViolationException("transaction.time", "gt.transaction.date.in.closed.period",
            new Object[] { effectiveClosedUntil });
      }
    }
  }

  /**
   * Validates that the transaction's instrument type is allowed by the security account's trading period definitions.
   * If the security account has no trading period rows, all trading is allowed (backward compatibility). Otherwise, at
   * least one period must match the transaction's special investment instrument (exact match) and optionally asset
   * class type (NULL acts as wildcard), with the transaction date falling within the period's date range.
   *
   * @param transaction     the transaction to validate
   * @param securityaccount the security account (may be null for cash-only transactions)
   * @throws DataViolationException if the instrument type is not allowed in this account at the transaction date
   */
  private void checkTradingPeriodAllowed(Transaction transaction, Securityaccount securityaccount) {
    if (securityaccount == null || transaction.getSecurity() == null) {
      return;
    }
    Assetclass assetclass = transaction.getSecurity().getAssetClass();
    if (!SecurityaccountTradingEligibility.allows(securityaccount, assetclass,
        transaction.getTransactionTime().toLocalDate())) {
      throw new DataViolationException("transaction.time", "gt.trading.period.not.allowed",
          new Object[] { assetclass.getCategoryType(), assetclass.getSpecialInvestmentInstrument() });
    }
  }

  /**
   * Validates that a create/update transaction would not cause a negative cash account balance when overdraft is
   * forbidden. Overdraft is forbidden when {@code cashaccount.borrowingRate} is {@code null}. When it is non-null (even
   * 0.0), overdraft is allowed and no check is performed.
   *
   * @param transaction    the transaction being created or updated
   * @param existingEntity the previous version of the transaction (for updates), or null for new transactions
   * @throws DataViolationException if the projected minimum balance would be negative
   */
  private void checkOverdraftAllowed(Transaction transaction, Transaction existingEntity) {
    Cashaccount cashaccount = transaction.getCashaccount();
    if (cashaccount.getBorrowingRate() != null) {
      return;
    }

    double delta = existingEntity != null && existingEntity.getCashaccountAmount() != null
        ? transaction.getCashaccountAmount() - existingEntity.getCashaccountAmount()
        : transaction.getCashaccountAmount();

    if (delta >= 0) {
      return;
    }

    throwWhenBalanceWouldTurnNegative(cashaccount, transaction.getTransactionTime().toLocalDate(), delta);
  }

  /**
   * Validates that deleting a transaction would not cause a negative cash account balance when overdraft is forbidden.
   * Deleting reverses the transaction's effect, so the delta is the negation of the original cash account amount.
   *
   * @param transaction the transaction being deleted
   * @throws DataViolationException if the projected minimum balance after deletion would be negative
   */
  private void checkOverdraftAllowedForDelete(Transaction transaction) {
    Cashaccount cashaccount = transaction.getCashaccount();
    if (cashaccount.getBorrowingRate() != null) {
      return;
    }
    double delta = -transaction.getCashaccountAmount();
    if (delta >= 0) {
      return;
    }

    throwWhenBalanceWouldTurnNegative(cashaccount, transaction.getTransactionTime().toLocalDate(), delta);
  }

  /**
   * Rejects a change of the cash account amount that would let the balance of the account drop below zero on the
   * transaction date or on any later date. Earlier dates are not affected by the change.
   *
   * <p>
   * The balance valid on the transaction date is the row of that date, or when there is none, the most recent earlier
   * row. It must be taken on or before the date, not strictly before it: when the date already has a row, that row
   * holds the balance of the day including its other bookings, and the transaction being deleted or updated is part of
   * it. The balance strictly before the date ignored both, so deleting the first deposit into an empty account was
   * rejected although the account merely returned to zero, and a withdrawal covered by a deposit of the same day was
   * rejected too.
   * </p>
   *
   * @param cashaccount the cash account whose balance changes
   * @param txDate      the date from which the change applies
   * @param delta       the negative change of the balance from {@code txDate} onwards
   * @throws DataViolationException if the lowest projected balance would be negative
   */
  private void throwWhenBalanceWouldTurnNegative(Cashaccount cashaccount, LocalDate txDate, double delta) {
    Integer idCashaccount = cashaccount.getIdSecuritycashAccount();
    double projectedMin = projectMinBalance(
        holdCashaccountBalanceJpaRepository.getBalanceOnOrBeforeDate(idCashaccount, txDate),
        holdCashaccountBalanceJpaRepository.getMinBalanceFromDate(idCashaccount, txDate), delta);
    if (projectedMin < 0) {
      throw new DataViolationException("cashaccount.amount", "gt.cashaccount.overdraft.not.allowed",
          new Object[] { DataBusinessHelper.round(projectedMin) });
    }
  }

  /**
   * Projects the lowest balance of a cash account from a date onwards after its balance changed by {@code delta} from
   * that date. Package private so the arithmetic can be unit tested without a repository.
   *
   * @param balanceOnDate the balance valid on the date (the row of the date or the most recent earlier one), null when
   *                      the account has no row on or before the date
   * @param minFromDate   the lowest balance of all rows on or after the date, null when there are none
   * @param delta         the change of the balance from the date onwards
   * @return the lowest projected balance from the date onwards
   */
  static double projectMinBalance(Double balanceOnDate, Double minFromDate, double delta) {
    double balanceOnTxDate = balanceOnDate != null ? balanceOnDate : 0.0;
    return Math.min(balanceOnTxDate, minFromDate != null ? minFromDate : balanceOnTxDate) + delta;
  }

  /**
   * Validates currency pair for a transaction when security is involved.
   *
   * @param transaction the transaction to validate
   */
  private void checkCurrencypair(final Transaction transaction) {
    if (transaction.getSecurity() != null) {
      this.checkCurrencypair(transaction, transaction.getSecurity().getCurrency(),
          transaction.getCashaccount().getCurrency(), null);
    }
  }

  /**
   * Validates currency pair configuration and exchange rates for a transaction. Checks if the specified currency pair
   * matches the source and target currencies, and validates that exchange rates are within acceptable limits.
   *
   * @param transaction    the transaction to validate
   * @param sourceCurrency the source currency (typically security currency)
   * @param targetCurrency the target currency (typically cash account currency)
   * @param deposit        the receiving side when the transaction is the withdrawal of a cash account transfer, else
   *                       null. For a transfer of a few cents the rounding of the two amounts alone may exceed the limit.
   * @throws DataViolationException if currency pair is wrong or exchange rate exceeds limits
   */
  private void checkCurrencypair(final Transaction transaction, final String sourceCurrency,
      final String targetCurrency, final Transaction deposit) {

    if (sourceCurrency.equals(targetCurrency)) {
      transaction.setIdCurrencypair(null);
    }
    transaction.clearCurrencypairExRate();

    if (transaction.getIdCurrencypair() != null) {
      Currencypair currencypairRequried = DataBusinessHelper.getCurrencypairWithSetOfFromAndTo(sourceCurrency,
          targetCurrency);
      Currencypair currencypairFound = currencypairJpaRepository.findByFromCurrencyAndToCurrency(
          currencypairRequried.getFromCurrency(), currencypairRequried.getToCurrency());
      if (!transaction.getIdCurrencypair().equals(currencypairFound.getIdSecuritycurrency())) {
        throw new DataViolationException("currencypair", "gt.trans.wrong.currencypair", new Object[] {});
      }
      Double expectedExchangeRate = currencypairJpaRepository.getClosePriceForDate(currencypairFound,
          transaction.getTransactionTime().toLocalDate());
      if (expectedExchangeRate != null) {
        double diff = 100.0 / (expectedExchangeRate / Math.abs(expectedExchangeRate - transaction.getCurrencyExRate()));
        if (diff >= GlobalConstants.ACCEPTESD_PERCENTAGE_EXCHANGE_RATE_DIFF
            && (deposit == null || !isRoundedTransfer(transaction.getCashaccountAmount(),
                deposit.getCashaccountAmount(), expectedExchangeRate,
                globalparametersService.getPrecisionForCurrency(sourceCurrency),
                globalparametersService.getPrecisionForCurrency(targetCurrency)))) {
          throw new DataViolationException("currencypair", "gt.exchangerate.exceeds.expected",
              new Object[] { transaction.getCurrencyExRate(), DataBusinessHelper.round(diff), expectedExchangeRate });
        }
      }
    }
  }

  /**
   * Tells whether the two amounts of a cash account transfer fit the expected exchange rate when each of them may be
   * rounded by half of the smallest unit of its currency. Package private for unit tests.
   *
   * @param withdrawal          amount taken from the source account, the sign is ignored
   * @param deposit             amount received on the target account, the sign is ignored
   * @param expectedRate        price of one unit of the source currency in the target currency
   * @param withdrawalPrecision decimal places of the source currency
   * @param depositPrecision    decimal places of the target currency
   * @return true when rounding alone explains the deviation from the expected rate
   */
  static boolean isRoundedTransfer(double withdrawal, double deposit, double expectedRate, int withdrawalPrecision,
      int depositPrecision) {
    double tolerance = 0.5 / Math.pow(10, depositPrecision) + 0.5 / Math.pow(10, withdrawalPrecision) * expectedRate;
    return Math.abs(Math.abs(deposit) - Math.abs(withdrawal) * expectedRate) <= tolerance;
  }

  /**
   * Core transaction processing method that handles all transaction types. Validates amounts, processes business logic,
   * and saves the transaction with proper adjustments.
   *
   * @param transaction           the transaction to process
   * @param existingEntity        existing entity if updating, null if creating
   * @param preImage              snapshot of the existing entity's account and date, taken before the save, or null
   * @param securityaccount       the security account associated with the transaction
   * @param adjustHoldings        whether to adjust account holdings after saving
   * @param isCashAccountTransfer whether this is part of a cash account transfer
   * @return the processed and saved transaction
   * @throws DataViolationException if validation fails
   */
  private Transaction processAndSaveTransaction(final Transaction transaction, Transaction existingEntity,
      TransactionPreImage preImage, Securityaccount securityaccount, boolean adjustHoldings,
      boolean isCashAccountTransfer) {
    Transaction newTransaction = null;

    if (transaction.getTransactionType() == TransactionType.WITHDRAWAL && transaction.getCashaccountAmount() > 0.0) {
      // This amount must be always minus but from the client a positive total amount
      // is accepted
      transaction.setCashaccountAmount(transaction.getCashaccountAmount() * -1);
    }
    Integer currencyFraction = globalparametersService
        .getPrecisionForCurrency(transaction.getCashaccount().getCurrency());
    switch (transaction.getTransactionType()) {
    case ACCUMULATE:
    case REDUCE:
    case DIVIDEND:
    case FINANCE_COST:
      List<Transaction> existingTransactions = checkTradingDayAndUnitsIntegrity(transaction);
      transaction.validateCashaccountAmount(getOpenPositionMarginPosition(transaction), currencyFraction);
      checkOverdraftAllowed(transaction, existingEntity);
      newTransaction = saveSecurityTransaction(transaction, preImage, securityaccount, adjustHoldings);
      if (newTransaction.isMarginOpenPosition() && !existingTransactions.isEmpty()) {
        adjustMarginClosePosition(newTransaction, existingTransactions, currencyFraction, adjustHoldings);
      }
      break;

    case FEE:
      // Fee can be plus not only minus
      transaction.setCashaccountAmount(transaction.getCashaccountAmount() * -1.0);
    case WITHDRAWAL:
    case DEPOSIT:
    case INTEREST_CASHACCOUNT:
      transaction.clearAccountTransaction();
      transaction.validateCashaccountAmount(null, currencyFraction);
      checkOverdraftAllowed(transaction, existingEntity);
      newTransaction = saveTransactionAndCorrectCashaccountBalance(transaction, preImage, adjustHoldings,
          isCashAccountTransfer);
      break;
    default:
      break;
    }
    return newTransaction;
  }

  /**
   * Adjusts margin close position amounts when the opening margin transaction changes. Recalculates cash account
   * amounts for all connected closing transactions.
   *
   * <p>
   * Each close transaction's cash effect changes here, so its cash account balance holdings have to be recalculated
   * too. The open position's own recalculation does not cover them: a close may sit in a different cash account, and
   * even in the same account the replay is seeded from the open position's date, which says nothing about a close that
   * changed amount without changing date.
   * </p>
   *
   * @param openPositionMarginTransaction the opening margin transaction
   * @param existingTransactions          list of existing closing transactions to adjust
   * @param currencyFraction              currency precision for amount calculations
   * @param adjustHoldings                whether the hold tables should be recalculated
   */
  private void adjustMarginClosePosition(Transaction openPositionMarginTransaction,
      List<Transaction> existingTransactions, Integer currencyFraction, boolean adjustHoldings) {
    for (Transaction closeTransaction : existingTransactions) {
      closeTransaction.setCashaccountAmount(
          closeTransaction.recalculateCloseMarginPos(openPositionMarginTransaction.getQuotation()));
      closeTransaction.validateCashaccountAmount(openPositionMarginTransaction, currencyFraction);
      Transaction savedCloseTransaction = transactionJpaRepository.save(closeTransaction);
      if (adjustHoldings) {
        transactionJpaRepository.flush();
        holdCashaccountBalanceJpaRepository.adjustCashaccountBalance(savedCloseTransaction, null);
      }
    }
  }

  /**
   * Retrieves the opening margin position transaction for a closing margin transaction.
   *
   * @param transaction the margin transaction (close or finance cost)
   * @return the opening margin transaction, or null if not applicable
   * @throws SecurityException if connected transaction doesn't belong to current tenant
   */
  private Transaction getOpenPositionMarginPosition(Transaction transaction) {
    Transaction openPositionMarginTransaction = null;
    if (transaction.isMarginInstrument() && !transaction.isMarginOpenPosition()) {
      openPositionMarginTransaction = this.transactionJpaRepository
          .findByIdTransactionAndIdTenant(transaction.getConnectedIdTransaction(), transaction.getIdTenant());
      if (openPositionMarginTransaction == null) {
        throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
      } else if (transaction.getTransactionType() == TransactionType.FINANCE_COST) {
        openPositionMarginTransaction = null;
      }
    }
    return openPositionMarginTransaction;
  }

  /**
   * Validates trading day and units integrity for security transactions. Ensures transaction occurs on a valid trading
   * day and units are consistent.
   *
   * @param transaction the transaction to validate
   * @return list of existing transactions for the same security and account
   * @throws DataViolationException if transaction occurs on non-trading day or units are invalid
   */
  private List<Transaction> checkTradingDayAndUnitsIntegrity(Transaction transaction) {
    final List<Transaction> transactions = filterMarginTransaction(transaction,
        transactionJpaRepository.findByIdSecurityaccountAndIdSecurity(transaction.getIdSecurityaccount(),
            transaction.getSecurity().getIdSecuritycurrency()));

    Optional<TradingDaysPlus> tradingDayPlusOpt = tradingDaysPlusJpaRepository
        .findById(transaction.getTransactionTime().toLocalDate());
    if (tradingDayPlusOpt.isEmpty()) {
      throw new DataViolationException("transaction.time", "transaction.time.notrading", null);
    }
    checkUnitsIntegrity((transaction.getIdTransaction() == null) ? OperationType.ADD : OperationType.UPDATE,
        transactions, transaction, transaction.getSecurity());
    return transactions;
  }

  private Transaction saveSecurityTransaction(Transaction transaction, TransactionPreImage preImage,
      Securityaccount securityaccount, boolean adjustHoldings) {
    if (transaction.isMarginInstrument()) {
      transaction.setTaxableInterest(null);
    } else if (transaction.getTransactionType() == TransactionType.DIVIDEND
        && transaction.isTaxableInterest() == null) {
      transaction.setTaxableInterest(false);
    }
    Transaction transactioinNew = saveTransactionAndCorrectCashaccountBalance(transaction, preImage, adjustHoldings,
        false);
    if (adjustHoldings) {
      adjustSecurityaccountHoldings(transactioinNew, preImage, securityaccount);
    }
    return transactioinNew;
  }

  /**
   * A margin transaction may only contain those transactions that belong to the opening transaction. All other
   * transactions are filtered out.
   *
   * @param targetTransaction The current transaction.
   * @param transactions      The transactions of a specific security in a specific securities account.
   * @return The transactions relevant to a particular margin position.
   */
  private List<Transaction> filterMarginTransaction(final Transaction targetTransaction,
      List<Transaction> transactions) {
    List<Transaction> transactionsMargin = transactions;
    if (targetTransaction.isMarginInstrument()) {
      if (targetTransaction.isMarginOpenPosition()) {
        // Open position -> add all other positions
        if (targetTransaction.getIdTransaction() == null) {
          transactionsMargin = new ArrayList<>();
        } else {
          transactionsMargin = transactions.stream()
              .filter(t -> targetTransaction.getIdTransaction().equals(t.getConnectedIdTransaction())
                  && targetTransaction.getTransactionType() != TransactionType.FINANCE_COST)
              .collect(Collectors.toList());
        }
      } else {
        // A close position -> add all other positions
        transactionsMargin = transactions.stream()
            .filter(t -> (targetTransaction.getConnectedIdTransaction().equals(t.getConnectedIdTransaction())
                || targetTransaction.getConnectedIdTransaction().equals(t.getIdTransaction()))
                && !t.getIdTransaction().equals(targetTransaction.getIdTransaction())
                && targetTransaction.getTransactionType() != TransactionType.FINANCE_COST)
            .collect(Collectors.toList());
      }
    }
    return transactionsMargin;
  }

  /**
   * Adjusts security account holdings for ACCUMULATE and REDUCE transactions.
   *
   * <p>
   * When an update moved the transaction to another security account or to another security, the series it moved away
   * from still contains it and is rebuilt from the database as well. Without that second rebuild the old series keeps
   * counting units the account no longer holds.
   * </p>
   *
   * @param transaction     the transaction that affects holdings, already saved or deleted and flushed
   * @param preImage        snapshot of the transaction's former security account and security, or null
   * @param securityaccount the security account (retrieved if null)
   */
  private void adjustSecurityaccountHoldings(Transaction transaction, TransactionPreImage preImage,
      Securityaccount securityaccount) {
    if (transaction.getTransactionType() != TransactionType.ACCUMULATE
        && transaction.getTransactionType() != TransactionType.REDUCE) {
      return;
    }
    Securityaccount targetSecurityaccount = securityaccount == null
        ? securityaccountJpaRepository.findByIdSecuritycashAccountAndIdTenant(transaction.getIdSecurityaccount(),
            transaction.getIdTenant())
        : securityaccount;
    if (preImage != null && preImage.securityPositionChanged(transaction.getIdSecurityaccount(),
        transaction.getSecurity() == null ? null : transaction.getSecurity().getIdSecuritycurrency())) {
      // Only the security may have changed, in which case the account is unchanged and can be reused.
      Securityaccount formerSecurityaccount = preImage.idSecurityaccount().equals(transaction.getIdSecurityaccount())
          ? targetSecurityaccount
          : securityaccountJpaRepository.findByIdSecuritycashAccountAndIdTenant(preImage.idSecurityaccount(),
              transaction.getIdTenant());
      if (formerSecurityaccount != null) {
        holdSecurityaccountSecurityRepository.rebuildHoldingsForSecurityaccountAndSecurity(formerSecurityaccount,
            preImage.idSecuritycurrency());
      }
    }
    holdSecurityaccountSecurityRepository.rebuildHoldingsForSecurityaccountAndSecurity(targetSecurityaccount,
        transaction.getSecurity().getIdSecuritycurrency());
  }

  /**
   * Persists the transaction and brings the cash-account hold tables back in line with it.
   *
   * @param transaction           the transaction to save
   * @param preImage              snapshot of the transaction's former cash account and date, or null on a create
   * @param adjustHoldings        whether the hold tables should be recalculated
   * @param isCashAccountTransfer true when the caller adjusts the deposit holdings itself for both transfer sides
   * @return the saved transaction
   */
  private Transaction saveTransactionAndCorrectCashaccountBalance(Transaction transaction, TransactionPreImage preImage,
      boolean adjustHoldings, boolean isCashAccountTransfer) {
    transaction = transactionJpaRepository.save(transaction);
    if (adjustHoldings) {
      // The recalculation reads the transaction back with native queries and groups by tt_date, which @PreUpdate only
      // derives at flush time. Without this the replay of an update would aggregate the pre-update row.
      transactionJpaRepository.flush();
      holdCashaccountBalanceJpaRepository.adjustCashaccountBalance(transaction, preImage);
      if (!isCashAccountTransfer && (transaction.getTransactionType() == TransactionType.DEPOSIT
          || transaction.getTransactionType() == TransactionType.WITHDRAWAL)) {
        holdCashaccountDepositJpaRepository.adjustCashaccountDepositOrWithdrawal(transaction, preImage, null, null);
      }
    }
    return transaction;
  }

  @Override
  // READ_COMMITTED: HoldDailyTotalService may commit the marker of the tenant while this booking waits for it
  @Transactional(isolation = Isolation.READ_COMMITTED)
  @Modifying
  public void deleteSingleDoubleTransaction(final Integer idTransaction) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    deleteSingleDoubleTransactionOfTenant(user.getIdTenant(), idTransaction);
  }

  @Override
  // READ_COMMITTED: HoldDailyTotalService may commit the marker of the tenant while this booking waits for it
  @Transactional(isolation = Isolation.READ_COMMITTED)
  @Modifying
  public void deleteSingleDoubleTransactionOfTenant(final Integer idTenant, final Integer idTransaction) {
    tenantJpaRepository.lockMonitoringTenant(idTenant);

    final Transaction transaction = transactionJpaRepository.findByIdTransactionAndIdTenant(idTransaction, idTenant);
    if (transaction != null) {
      assertOpeningUnchanged(transaction);
      assertNotSpinOffLeg(transaction);
      assertSpinOffEntitlement(transaction, null);
      if (transaction.getSecurity() != null) {
        checkOverdraftAllowedForDelete(transaction);
        deleteSecurityTransaction(transaction);
      } else {
        Transaction connectedTransaction = null;
        if (transaction.isCashaccountTransfer()) {
          connectedTransaction = transactionJpaRepository
              .findByIdTransactionAndIdTenant(transaction.getConnectedIdTransaction(), transaction.getIdTenant());
          checkOverdraftAllowedForDelete(transaction);
          checkOverdraftAllowedForDelete(connectedTransaction);
          removeTransaction(connectedTransaction);
        } else {
          checkOverdraftAllowedForDelete(transaction);
        }
        removeTransaction(transaction);
        if (transaction.getTransactionType() == TransactionType.DEPOSIT
            || transaction.getTransactionType() == TransactionType.WITHDRAWAL) {
          // A delete needs no pre-image: the transaction never moved, it is simply gone from its own account and date.
          holdCashaccountDepositJpaRepository.adjustCashaccountDepositOrWithdrawal(transaction, null,
              connectedTransaction, null);
        }
      }
    }
  }

  private static void assertNotSpinOffLeg(Transaction transaction) {
    if (transaction.getSecurityActionRole() != null) {
      throw new DataViolationException("id.transaction", "gt.transaction.spinoff.leg.protected", null);
    }
  }

  private void assertSpinOffEntitlement(Transaction before, Transaction after) {
    if (movesUnits(before) && movesUnits(after) && before.getTransactionType() == after.getTransactionType()
        && java.util.Objects.equals(before.getUnits(), after.getUnits())
        && java.util.Objects.equals(before.getIdSecurityaccount(), after.getIdSecurityaccount())
        && java.util.Objects.equals(before.getSecurity().getId(), after.getSecurity().getId())
        && java.util.Objects.equals(before.getTransactionDate(), after.getTransactionDate())) {
      return;
    }
    if (transactionJpaRepository.precedesSpinOffEntitlement(before)
        || transactionJpaRepository.precedesSpinOffEntitlement(after)) {
      throw new DataViolationException("units", "gt.transaction.spinoff.entitlement.changed", null);
    }
  }

  private static boolean movesUnits(Transaction transaction) {
    return transaction != null && transaction.getSecurity() != null && transaction.getIdSecurityaccount() != null
        && (transaction.getTransactionType() == TransactionType.ACCUMULATE
            || transaction.getTransactionType() == TransactionType.REDUCE);
  }

  /**
   * Deletes a security transaction with proper validation and holdings adjustment.
   *
   * @param transaction the security transaction to delete
   */
  private void deleteSecurityTransaction(final Transaction transaction) {
    final List<Transaction> transactions = filterMarginTransaction(transaction,
        transactionJpaRepository.findByIdSecurityaccountAndIdSecurity(transaction.getIdSecurityaccount(),
            transaction.getSecurity().getIdSecuritycurrency()));

    checkUnitsIntegrity(OperationType.DELETE, transactions, transaction, transaction.getSecurity());
    removeTransaction(transaction);
    adjustSecurityaccountHoldings(transaction, null, null);
  }

  /**
   * Validates units integrity for security transactions using appropriate checker. Uses margin-specific or general
   * units checker based on instrument type.
   *
   * @param operationType     the type of operation (ADD, UPDATE, DELETE)
   * @param transactions      existing transactions for the security
   * @param targetTransaction the transaction being processed
   * @param security          the security entity
   */
  private void checkUnitsIntegrity(final OperationType operationyType, final List<Transaction> transactions,
      final Transaction targetTransaction, final Security security) {
    if (targetTransaction.isMarginInstrument()) {
      SecurityMarginUnitsCheck.checkUnitsIntegrity(securitysplitJpaRepository, operationyType, transactions,
          targetTransaction, security);
    } else {
      SecurityGeneralUnitsCheck.checkUnitsIntegrity(securitysplitJpaRepository, operationyType, transactions,
          targetTransaction, targetTransaction.getSecurity());
    }
  }

  ///////////////////////////////////////////////////////////////////////////////
  // Methods with Transaction which touches cash account
  //////////////////////////////////////////////////////////////////////////////

  /**
   * Removes a transaction and adjusts related data. Clears import references, deletes the transaction, and adjusts cash
   * account balance in holdings.
   *
   * @param transaction the transaction to remove
   */
  private void removeTransaction(final Transaction transaction) {
    importTransactionPosJpaRepository.setTrasactionIdToNullWhenExists(transaction.getIdTransaction());
    transactionJpaRepository.delete(transaction);
    transactionJpaRepository.flush();
    holdCashaccountBalanceJpaRepository.adjustCashaccountBalance(transaction, null);
  }

  ///////////////////////////////////////////////////////////////////////////////
  // Methods with Transaction which uses mainly security account
  //////////////////////////////////////////////////////////////////////////////

  @Override
  public CurrencypairWithTransaction getTransactionForCurrencyPair(final Integer idTenant, final Integer idCurrencypair,
      final boolean forChart) {

    final Currencypair currencypair = currencypairJpaRepository.getReferenceById(idCurrencypair);
    currencypairJpaRepository.updateLastPrice(currencypair);
    final CurrencypairWithTransaction cwt = new CurrencypairWithTransaction(currencypair);
    if (forChart) {
      addTransactionsForChart(idTenant, currencypair, cwt);
      final Currencypair currencypairReverse = currencypairJpaRepository
          .findByFromCurrencyAndToCurrency(currencypair.getToCurrency(), currencypair.getFromCurrency());
      if (currencypairReverse != null) {
        cwt.cwtReverse = new CurrencypairWithTransaction(currencypairReverse);
        addTransactionsForChart(idTenant, currencypairReverse, cwt.cwtReverse);
      }
    }

    return cwt;
  }

  /**
   * Adds transaction data to currency pair analysis for charting purposes. Calculates sum amounts and gain/loss based
   * on transaction history and current rates.
   *
   * @param idTenant     the tenant ID for filtering transactions
   * @param currencypair the currency pair to analyze
   * @param cwt          the currency pair transaction object to populate
   */
  private void addTransactionsForChart(final Integer idTenant, final Currencypair currencypair,
      final CurrencypairWithTransaction cwt) {
    List<Transaction> transactionList = this.transactionJpaRepository.findByCurrencypair(idTenant,
        currencypair.getIdSecuritycurrency());
    transactionList = transactionList.stream()
        .filter(transaction -> !(transaction.getCashaccount().getCurrency().equals(currencypair.getToCurrency())
            && transaction.isCashaccountTransfer()))
        .collect(Collectors.toList());
    cwt.transactionList = transactionList;

    for (final Transaction transaction : transactionList) {
      if (transaction.getCashaccount().getCurrency().equals(currencypair.getToCurrency())) {
        // For Security transaction with foreign currency, for example EUR/CHF -> CHF
        cwt.sumAmountTo -= transaction.getCashaccountAmount();
        cwt.sumAmountFrom -= transaction.getCashaccountAmount() / transaction.getCurrencyExRateNotNull();
      } else {
        // For cash transfer, for example EUR/CHF -> EUR
        cwt.sumAmountFrom += transaction.getCashaccountAmount();
        cwt.sumAmountTo += transaction.getCashaccountAmount() * transaction.getCurrencyExRateNotNull();
      }
    }
    if (currencypair.getSLast() != null) {
      cwt.gainTo = cwt.sumAmountFrom * currencypair.getSLast() - cwt.sumAmountTo;
      cwt.gainFrom = cwt.gainTo / currencypair.getSLast();
    }
  }

  @Override
  public CashaccountTransactionPosition[] getTransactionsWithBalanceForCashaccount(final Integer idSecuritycashAccount,
      int year, int[] transactionTypes) {
    final Integer idTenant = ((User) SecurityContextHolder.getContext().getAuthentication().getDetails()).getIdTenant();
    final List<Transaction> transactions = year == 0
        ? transactionJpaRepository.findByCashaccount_idSecuritycashAccountAndIdTenantOrderByTransactionTimeDesc(
            idSecuritycashAccount, idTenant)
        : transactionJpaRepository.findByTenantAndCashaccountAndYearAndTransactionType(idSecuritycashAccount, idTenant,
            LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31), transactionTypes);
    final CashaccountTransactionPosition[] cashaccountTransactionPositions = new CashaccountTransactionPosition[transactions
        .size()];
    if (cashaccountTransactionPositions.length > 0) {
      int precision = globalparametersService
          .getPrecisionForCurrency(transactions.get(0).getCashaccount().getCurrency());
      for (int i = cashaccountTransactionPositions.length - 1; i >= 0; i--) {
        cashaccountTransactionPositions[i] = new CashaccountTransactionPosition(transactions.get(i),
            (i == cashaccountTransactionPositions.length - 1) ? transactions.get(i).getCashaccountAmount()
                : cashaccountTransactionPositions[i + 1].balance + transactions.get(i).getCashaccountAmount());

      }
      for (CashaccountTransactionPosition cashaccountTransactionPosition : cashaccountTransactionPositions) {
        cashaccountTransactionPosition.roundBalance(precision);
      }

    }
    return cashaccountTransactionPositions;
  }

}
