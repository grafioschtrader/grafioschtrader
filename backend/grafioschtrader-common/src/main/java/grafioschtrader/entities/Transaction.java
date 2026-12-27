package grafioschtrader.entities;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;

import grafiosch.BaseConstants;
import grafiosch.common.DataHelper;
import grafiosch.entities.TenantBaseID;
import grafiosch.exceptions.DataViolationException;
import grafiosch.validation.AfterEqual;
import grafioschtrader.GlobalConstants;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.reportviews.DateTransactionCurrencypairMap;
import grafioschtrader.reportviews.SecurityCostPosition;
import grafioschtrader.types.SecurityActionRole;
import grafioschtrader.types.TransactionType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Basic;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Null;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import jakarta.validation.groups.Default;

@Schema(description = "Entity that contains the information for a single transaction. There are cash and securities transaction.")
@Entity
@Table(name = Transaction.TABNAME)
public class Transaction extends TenantBaseID implements Serializable, Comparable<Transaction> {

  public static final String TABNAME = "transaction";
  private static final Logger log = LoggerFactory.getLogger(Transaction.class);

  /** Numerical slack when comparing an absolute cash-amount difference against the configured rounding tolerance. */
  private static final double ROUNDING_STEP_EPSILON = 1e-6;

  private static final long serialVersionUID = 1L;
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "id_transaction")
  private Integer idTransaction;

  @Schema(description = "Explicit strategy assignment for a security fill; null means unassigned")
  @Column(name = "id_algo_strategy")
  private Integer idAlgoStrategy;

  @com.fasterxml.jackson.annotation.JsonIgnore
  @Column(name = "algo_fill_id")
  private String algoFillId;
  @com.fasterxml.jackson.annotation.JsonIgnore
  @Column(name = "algo_signal_id")
  private String algoSignalId;

  /** Internal fill evidence: tranche quantities fixed by the executed signal, never writable through REST. */
  @JsonIgnore
  @Column(name = "algo_tranche_targets")
  private String algoTrancheTargets;

  public String getAlgoTrancheTargets() {
    return algoTrancheTargets;
  }

  public void setAlgoTrancheTargets(String value) {
    algoTrancheTargets = value;
  }

  public String getAlgoFillId() {
    return algoFillId;
  }

  public void setAlgoFillId(String value) {
    algoFillId = value;
  }

  public String getAlgoSignalId() {
    return algoSignalId;
  }

  public void setAlgoSignalId(String value) {
    algoSignalId = value;
  }

  public Integer getIdAlgoStrategy() {
    return idAlgoStrategy;
  }

  public void setIdAlgoStrategy(Integer value) {
    idAlgoStrategy = value;
  }

  @Column(name = "simulation_opening")
  private boolean simulationOpening;

  @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
  public boolean isSimulationOpening() {
    return simulationOpening;
  }

  public void setSimulationOpening(boolean opening) {
    simulationOpening = opening;
  }

  @Schema(description = """
      Quantity when buying and selling securities or the number of days when financing costs
      The value is always positive when selling or buying a position.""")
  @Basic(optional = true)
  @Column(name = "units")
  @NotNull(groups = { SecurityTransaction.class })
  @Positive(groups = { SecurityTransaction.class })
  @Null(groups = { CashTransaction.class })
  private Double units;

  @Schema(description = "Instrument price or dividend per unit respectively the financing costs per day")
  @Basic(optional = true)
  @Column(name = "quotation")
  @NotNull(groups = { SecurityTransaction.class })
  @Null(groups = { CashTransaction.class })
  private Double quotation;

  @Schema(description = "Transaction type such as buy, sell, etc.")
  @Basic(optional = false)
  @Column(name = "transaction_type")
  @NotNull
  private byte transactionType;

  @Schema(description = "Account transfer transaction point to each other. Margin product close and finance cost position to margin open position.")
  @Column(name = "con_id_transaction")
  private Integer connectedIdTransaction;

  @Schema(description = "Not all dividends are taxable. Therefore, the user must mark this interest or dividend transaction as such.")
  @Column(name = "taxable_interest", nullable = true, columnDefinition = "TINYINT", length = 1)
  private Boolean taxableInterest;

  @Schema(description = "Taxes for a security or cash transaction (interest)")
  // @Max(value=?) @Min(value=?)//if you know range of your decimal fields
  // consider using these annotations to enforce field validation
  @Column(name = "tax_cost")
  private Double taxCost;

  @Schema(description = """
      Transaction costs may be incurred for certain types of transactions.
      This is the case when selling and buying instruments or when withdrawing money from an account.""")
  @Column(name = "transaction_cost")
  private Double transactionCost;

  @Column(name = "note")
  @Size(max = BaseConstants.FID_MAX_LETTERS)
  private String note;

  @Schema(description = "The sum of these amounts is the balance of the corresponding account. This value can therefore be both positive and negative.")
  @Basic(optional = false)
  @Column(name = "cashaccount_amount")
  @NotNull
  private Double cashaccountAmount;

  @Schema(description = """
      Residual rounding difference between the calculated cash amount (units * quotation +/- costs) and the
      imported document/bank amount that is actually booked to the cash account. Only set when a document import
      accepted a difference within the import template's calcRounding tolerance; null otherwise. It keeps the
      security-side math and the cash-side amount reconciled and is added back during cash-amount validation.""")
  @Column(name = "cashaccount_rounding_diff")
  private Double cashaccountRoundingDiff;

  @Schema(description = """
      The transaction time is the date and time when the transaction took place. The exact time is not so important,
      but it should be noted that the transaction time determines the sequence of transactions. It is the local time as
      printed on the statement, without a time zone, and is shown unchanged regardless of the viewer's time zone.""")
  @Basic(optional = false)
  @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_ISO)
  @Column(name = "transaction_time")
  @NotNull
  @AfterEqual(value = GlobalConstants.OLDEST_TRADING_DAY, format = BaseConstants.STANDARD_DATE_FORMAT)
  private LocalDateTime transactionTime;

  @Schema(description = """
      The transaction date is defined when an entity is saved, whereby only the date without the time is taken from 'transactionTime'.
      It was introduced for reasons of SQL performance.""")
  @JsonIgnore
  @Column(name = "tt_date")
  private LocalDate transactionDate;

  @Schema(description = """
      Sometimes the dividend is paid after a security has been sold, in which case the
      dividend date must be given.""")
  @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = BaseConstants.STANDARD_DATE_FORMAT)
  @Column(name = "ex_date")
  @AfterEqual(value = GlobalConstants.OLDEST_TRADING_DAY, format = BaseConstants.STANDARD_DATE_FORMAT)
  @Null(groups = { CashTransaction.class })
  private LocalDate exDate;

  @Schema(description = "Transaction on a security must be connected with a security account")
  @JoinColumn(name = "id_securitycurrency", referencedColumnName = "id_securitycurrency")
  @ManyToOne
  @NotNull(groups = { SecurityTransaction.class })
  @Null(groups = { CashTransaction.class })
  private Security security;

  @Schema(description = "Every transaction is connected with a cash account")
  // This reference is used for transaction removal
  @JoinColumn(name = "id_cash_account", referencedColumnName = "id_securitycash_account")
  @ManyToOne
  @NotNull
  private Cashaccount cashaccount;

  @Schema(description = "The currency exchange rate, it must be set with a currency pair")
  @Column(name = "currency_ex_rate")
  private Double currencyExRate;

  @Schema(description = "Id of currency pair is used in conjunction with currencyExRate")
  @Column(name = "id_currency_pair")
  Integer idCurrencypair;

  @Schema(description = """
      Every transaction relating to a security has security account.
      A cash transaction may also have a security account in case of security account costs""")
  @Column(name = "id_security_account")
  @NotNull(groups = { SecurityTransaction.class })
  private Integer idSecurityaccount;

  @JsonIgnore
  @Column(name = "id_tenant")
  private Integer idTenant;

  @Schema(description = """
      Used for accrued interest with bonds. When a CFD or Forex position is opened, it is the approximate finance cost
      per day of the whole position in the currency of the instrument.""")
  @Column(name = "asset_investment_value_1")
  @Null(groups = { CashTransaction.class })
  private Double assetInvestmentValue1;

  @Schema(description = "Multiplicator for CFD or value per point")
  @Column(name = "asset_investment_value_2")
  @Null(groups = { CashTransaction.class })
  private Double assetInvestmentValue2;

  @Schema(description = "Reference to the standing order that created this transaction, null if manually created")
  @Column(name = "id_standing_order")
  private Integer idStandingOrder;

  @Schema(description = "Reference to the security action application that created this transaction, null if not from ISIN change")
  @Column(name = "id_security_action_app")
  private Integer idSecurityActionApp;

  @Column(name = "security_action_role")
  private Byte securityActionRole;

  @Schema(description = "Reference to the security transfer that created this transaction, null if not from a transfer")
  @Column(name = "id_security_transfer")
  private Integer idSecurityTransfer;

  @Transient
  private boolean skipClosedUntilCheck = false;

  @Transient
  private Double securityRisk;

  @JsonIgnore
  @Transient
  private Double splitFactorFromBaseTransaction = 1.0;

  /**
   * Maximum cash-amount difference accepted as a rounding artifact during cash-amount validation (the import template's
   * calcRounding tolerance). When set and the calculated amount deviates from the booked amount by no more than this
   * value, the residual is recorded in {@link #cashaccountRoundingDiff} instead of failing. Null (the default for
   * manually entered transactions) means strict validation.
   */
  @JsonIgnore
  @Transient
  private Double acceptableRoundingStep;

  /**
   * Marks that a cash-amount difference was explicitly accepted by the user (the "Accept difference total" action on
   * the document import). When true, any residual between the calculated and booked amount is recorded in
   * {@link #cashaccountRoundingDiff} without a tolerance limit, instead of failing validation.
   */
  @JsonIgnore
  @Transient
  private boolean roundingDiffExplicitlyAccepted;

  public Transaction() {
  }

  public Transaction(Cashaccount cashaccount, Double cashaccountAmount, TransactionType transactionType,
      LocalDateTime transactionTime) {
    this.cashaccount = cashaccount;
    this.cashaccountAmount = cashaccountAmount;
    this.transactionType = transactionType.getValue();
    this.transactionTime = transactionTime;
  }

  public Transaction(Cashaccount cashAccount, Double cashaccountAmount, TransactionType transactionType,
      Double currencyExRate, LocalDateTime transactionTime, Integer idSecurityaccount, Double taxCost, String note) {
    this(cashAccount, cashaccountAmount, transactionType, transactionTime);
    this.currencyExRate = currencyExRate;
    this.idSecurityaccount = idSecurityaccount;
    this.taxCost = taxCost;
    this.note = note;
  }

  public Transaction(Integer idSecurityaccount, Cashaccount cashAccount, Security security, Double units,
      Double quotation, TransactionType transactionType, Double taxCost, Double transactionCost, Double accruedInterest,
      LocalDateTime transactionTime, Double currencyExRate) {
    this(idSecurityaccount, cashAccount, security, null, units, quotation, transactionType, taxCost, transactionCost,
        accruedInterest, transactionTime, currencyExRate, null, null, null);
  }

  /**
   * Main constructor for creating comprehensive security transactions with all possible parameters. Used for
   * transactions involving securities, currency exchanges, and various costs.
   *
   * @param idSecurityaccount     the security account ID for the transaction
   * @param cashAccount           the cash account affected by the transaction
   * @param security              the security being traded (null for cash-only transactions)
   * @param cashaccountAmount     the amount credited/debited to the cash account (calculated if null)
   * @param units                 the number of units traded (shares, contracts, etc.)
   * @param quotation             the price per unit of the security
   * @param transactionType       the type of transaction (buy, sell, dividend, etc.)
   * @param taxCost               any taxes associated with the transaction
   * @param transactionCost       any transaction fees or costs
   * @param assetInvestmentValue1 accrued interest for bonds or daily holding costs for CFDs
   * @param transactionTime       the date and time when the transaction occurred
   * @param currencyExRate        exchange rate if transaction involves currency conversion
   * @param idCurrencypair        currency pair ID used with the exchange rate
   * @param exDate                ex-dividend date for dividend transactions
   * @param taxableInterest       whether interest/dividend is subject to taxation
   */
  public Transaction(Integer idSecurityaccount, Cashaccount cashAccount, Security security, Double cashaccountAmount,
      Double units, Double quotation, TransactionType transactionType, Double taxCost, Double transactionCost,
      Double assetInvestmentValue1, LocalDateTime transactionTime, Double currencyExRate, Integer idCurrencypair,
      LocalDate exDate, Boolean taxableInterest) {
    this(cashAccount, cashaccountAmount, transactionType, transactionTime);
    this.idSecurityaccount = idSecurityaccount;
    this.units = units;
    this.quotation = quotation;
    this.security = security;
    this.taxCost = taxCost;
    this.transactionCost = transactionCost;
    this.assetInvestmentValue1 = assetInvestmentValue1;
    this.currencyExRate = currencyExRate;
    this.idCurrencypair = idCurrencypair;
    this.exDate = exDate;
    this.taxableInterest = taxableInterest;
  }

  @PrePersist
  public void onPrePersist() {
    transactionDate = this.transactionTime.toLocalDate();
  }

  @PreUpdate
  public void onPreUpdate() {
    transactionDate = this.transactionTime.toLocalDate();
  }

  @JsonIgnore
  @Override
  public Integer getId() {
    return idTransaction;
  }

  public Integer getIdTransaction() {
    return idTransaction;
  }

  public void setIdTransaction(Integer idTransaction) {
    this.idTransaction = idTransaction;
  }

  public Double getCashaccountAmount() {
    return cashaccountAmount;
  }

  public void setCashaccountAmount(Double cashaccountAmount) {
    this.cashaccountAmount = cashaccountAmount;
  }

  public Double getCashaccountRoundingDiff() {
    return cashaccountRoundingDiff;
  }

  public void setCashaccountRoundingDiff(Double cashaccountRoundingDiff) {
    this.cashaccountRoundingDiff = cashaccountRoundingDiff;
  }

  public void setAcceptableRoundingStep(Double acceptableRoundingStep) {
    this.acceptableRoundingStep = acceptableRoundingStep;
  }

  public void setRoundingDiffExplicitlyAccepted(boolean roundingDiffExplicitlyAccepted) {
    this.roundingDiffExplicitlyAccepted = roundingDiffExplicitlyAccepted;
  }

  public Integer getConnectedIdTransaction() {
    return connectedIdTransaction;
  }

  public void setConnectedIdTransaction(Integer connectedIdTransaction) {
    this.connectedIdTransaction = connectedIdTransaction;
  }

  public Double getCurrencyExRateNotNull() {
    return (currencyExRate == null || currencyExRate == 0.0) ? 1.0 : currencyExRate;
  }

  public Double getCurrencyExRate() {
    return currencyExRate;
  }

  public void setCurrencyExRate(Double currencyExRate) {
    this.currencyExRate = currencyExRate;
  }

  public Double getUnits() {
    return units;
  }

  public void setUnits(Double units) {
    this.units = units;
  }

  public Double getQuotation() {
    return quotation;
  }

  public void setQuotation(Double quotation) {
    this.quotation = quotation;
  }

  public TransactionType getTransactionType() {
    return TransactionType.getTransactionTypeByValue(this.transactionType);
  }

  public void setTransactionType(TransactionType transactionType) {
    this.transactionType = transactionType.getValue();
  }

  public Boolean isTaxableInterest() {
    return taxableInterest;
  }

  public void setTaxableInterest(Boolean taxableInterest) {
    this.taxableInterest = taxableInterest;
  }

  public Double getTaxCost() {
    return taxCost;
  }

  public void setTaxCost(Double taxCost) {
    this.taxCost = taxCost;
  }

  public Double getTransactionCost() {
    return transactionCost;
  }

  public void setTransactionCost(Double transactionCost) {
    this.transactionCost = transactionCost;
  }

  public String getNote() {
    return note;
  }

  public void setNote(String note) {
    this.note = note;
  }

  public LocalDateTime getTransactionTime() {
    return transactionTime;
  }

  /**
   * The business date of this transaction. It is the authoritative date for everything that is derived from a
   * transaction — in particular the period boundaries of the {@code hold_*} tables — because it is frozen when the
   * entity is written and, unlike {@code transactionTime}, never re-derived. {@code transactionTime} is stored in a
   * {@code TIMESTAMP} column and is therefore rendered in the database session's time zone, so moving the database to a
   * host in another zone silently shifts it.
   *
   * <p>
   * Falls back to the date part of {@code transactionTime} while the entity has not been persisted yet, because
   * {@code transactionDate} is only filled by {@link #onPrePersist()} / {@link #onPreUpdate()}.
   *
   * @return the transaction date, or null when neither date nor time is set
   */
  public LocalDate getTransactionDate() {
    return transactionDate != null ? transactionDate : (transactionTime == null ? null : transactionTime.toLocalDate());
  }

  @JsonIgnore
  public LocalDate getTransactionDateAsLocalDate() {
    return idTransaction < 0 ? this.transactionTime.toLocalDate() : transactionDate;
  }

  public LocalDate getExDate() {
    return exDate;
  }

  public void setExDate(LocalDate exDate) {
    this.exDate = exDate;
  }

  public void setTransactionTime(LocalDateTime transactionTime) {
    this.transactionTime = transactionTime;
  }

  public Cashaccount getCashaccount() {
    return cashaccount;
  }

  public void setCashaccount(Cashaccount cashAccount) {
    this.cashaccount = cashAccount;
  }

  public Integer getIdCurrencypair() {
    return idCurrencypair;
  }

  public void setIdCurrencypair(Integer idCurrencypair) {
    this.idCurrencypair = idCurrencypair;
  }

  public Integer getIdSecurityaccount() {
    return idSecurityaccount;
  }

  public void setIdSecurityaccount(Integer idSecurityaccount) {
    this.idSecurityaccount = idSecurityaccount;
  }

  public Security getSecurity() {
    return security;
  }

  // TODO why is it call setSecuritycurrency
  public void setSecuritycurrency(Security security) {
    this.security = security;
  }

  public Double getAssetInvestmentValue1() {
    return assetInvestmentValue1;
  }

  public void setAssetInvestmentValue1(Double assetInvestmentValue1) {
    this.assetInvestmentValue1 = assetInvestmentValue1;
  }

  public Double getAssetInvestmentValue2() {
    return assetInvestmentValue2;
  }

  public void setAssetInvestmentValue2(Double assetInvestmentValue2) {
    this.assetInvestmentValue2 = assetInvestmentValue2;
  }

  public Integer getIdStandingOrder() {
    return idStandingOrder;
  }

  public void setIdStandingOrder(Integer idStandingOrder) {
    this.idStandingOrder = idStandingOrder;
  }

  public Integer getIdSecurityActionApp() {
    return idSecurityActionApp;
  }

  public void setIdSecurityActionApp(Integer idSecurityActionApp) {
    this.idSecurityActionApp = idSecurityActionApp;
  }

  @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
  public SecurityActionRole getSecurityActionRole() {
    return securityActionRole == null ? null : SecurityActionRole.getByValue(securityActionRole);
  }

  public void setSecurityActionRole(SecurityActionRole securityActionRole) {
    this.securityActionRole = securityActionRole == null ? null : securityActionRole.getValue();
  }

  public Integer getIdSecurityTransfer() {
    return idSecurityTransfer;
  }

  public void setIdSecurityTransfer(Integer idSecurityTransfer) {
    this.idSecurityTransfer = idSecurityTransfer;
  }

  @JsonIgnore
  public boolean isSkipClosedUntilCheck() {
    return skipClosedUntilCheck;
  }

  public void setSkipClosedUntilCheck(boolean skipClosedUntilCheck) {
    this.skipClosedUntilCheck = skipClosedUntilCheck;
  }

  public Double getSecurityRisk() {
    return securityRisk;
  }

  public void setSecurityRisk(Double securityRisk) {
    this.securityRisk = securityRisk;
  }

  public Double getSplitFactorFromBaseTransaction() {
    return splitFactorFromBaseTransaction;
  }

  public void setSplitFactorFromBaseTransaction(Double splitFactorFromBaseTransaction) {
    this.splitFactorFromBaseTransaction = splitFactorFromBaseTransaction;
  }

  @Override
  public Integer getIdTenant() {
    return idTenant;
  }

  @Override
  public void setIdTenant(Integer idTenant) {
    this.idTenant = idTenant;
  }

  @JsonIgnore
  public Double getInterestMC(DateTransactionCurrencypairMap dateTransactionCurrencyMap) {
    double exchangeRateToMC = getExchangeRateOnCurrency(dateTransactionCurrencyMap.getMainCurrency(),
        dateTransactionCurrencyMap);
    return this.cashaccountAmount * exchangeRateToMC;
  }

  @JsonIgnore
  public Double getFeeMC(DateTransactionCurrencypairMap dateTransactionCurrencyMap) {
    double exchangeRateToMC = getExchangeRateOnCurrency(dateTransactionCurrencyMap.getMainCurrency(),
        dateTransactionCurrencyMap);
    return this.cashaccountAmount * exchangeRateToMC * -1.0;
  }

  @JsonIgnore
  public Double getTaxCostExRate(String mainCurency, double exchangeRateToMC) {
    return calcMCValue(mainCurency, this.taxCost, exchangeRateToMC);
  }

  @JsonIgnore
  public double getSeucritiesNetPrice() {
    return quotation * getUnitsMultiplyValuePerPoint();
  }

  public double getSeucritiesNetPrice(double buyQuotation) {
    return units * (quotation - buyQuotation / splitFactorFromBaseTransaction) * getValuePerPoint();
  }

  @JsonIgnore
  public double getUnitsMultiplyValuePerPoint() {
    return units * getValuePerPoint();
  }

  @JsonIgnore
  public double getValuePerPoint() {
    return isMarginInstrumentNotFinanceCost() ? this.assetInvestmentValue2 : 1.0;
  }

  @JsonIgnore
  public boolean isMarginInstrument() {
    return security.isMarginInstrument();
  }

  @JsonIgnore
  public boolean isMarginInstrumentNotFinanceCost() {
    return security.isMarginInstrument() && this.transactionType != TransactionType.FINANCE_COST.getValue();
  }

  @JsonIgnore
  public boolean isMarginOpenPosition() {
    return security.isMarginInstrument() && this.getConnectedIdTransaction() == null;
  }

  @JsonIgnore
  public boolean isMarginClosePosition() {
    return security.isMarginInstrument() && getConnectedIdTransaction() != null
        && this.transactionType != TransactionType.FINANCE_COST.getValue();
  }

  @JsonIgnore
  public Double getTransactionCostCurrencyExRate(String mainCurency, double exchangeRateToMC) {
    return calcMCValue(mainCurency, this.transactionCost, exchangeRateToMC);
  }

  @JsonIgnore
  public double getBasePriceForTransactionCost(String mainCurency, double exchangeRateToMC) {
    double acInterest = this.assetInvestmentValue1 != null ? assetInvestmentValue1 : 0;
    double value = getSeucritiesNetPrice() + acInterest;

    return calcMCValue(mainCurency, value, exchangeRateToMC);
  }

  @JsonIgnore
  public boolean isCashaccountTransfer() {
    return connectedIdTransaction != null && (transactionType == TransactionType.WITHDRAWAL.getValue()
        || transactionType == TransactionType.DEPOSIT.getValue());
  }

  /**
   * Determines the exchange rate to apply when converting from the cash account currency to the specified main
   * currency. Handles various currency scenarios including security and cash account currency differences.
   *
   * @param mc                         the main currency to convert to
   * @param dateTransactionCurrencyMap currency mapping context for rate lookups
   * @return exchange rate from cash account currency to main currency
   * @throws grafiosch.exceptions.DataViolationException if no rate is available for the required date
   */
  public double getExchangeRateOnCurrency(String mc, DateTransactionCurrencypairMap dateTransactionCurrencyMap) {
    return lookupExchangeRateOnCurrency(mc, dateTransactionCurrencyMap, true);
  }

  /**
   * Same as {@link #getExchangeRateOnCurrency(String, DateTransactionCurrencypairMap)}, but reports an unavailable rate
   * as null instead of aborting.
   *
   * <p>
   * A report that shows several currencies side by side uses this to keep going when one of them cannot be converted,
   * so a single instrument without price data no longer takes down the whole result.
   * </p>
   *
   * @param mc                         the main currency to convert to
   * @param dateTransactionCurrencyMap currency mapping context for rate lookups
   * @return exchange rate from cash account currency to main currency, or null when none is available
   */
  @JsonIgnore
  public Double getExchangeRateOnCurrencyOrNull(String mc, DateTransactionCurrencypairMap dateTransactionCurrencyMap) {
    return lookupExchangeRateOnCurrency(mc, dateTransactionCurrencyMap, false);
  }

  private Double lookupExchangeRateOnCurrency(String mc, DateTransactionCurrencypairMap dateTransactionCurrencyMap,
      boolean required) {
    if (!getCashaccount().getCurrency().equals(mc)
        && (getSecurity() == null || !getSecurity().getCurrency().equals(mc))) {

      return dateTransactionCurrencyMap.getPriceByDateAndFromCurrency(
          dateTransactionCurrencyMap.isUseUntilDateForFeeAndInterest() ? dateTransactionCurrencyMap.getUntilDate()
              : getTransactionDateAsLocalDate(),
          getCashaccount().getCurrency(), required);
    }
    return 1.0;
  }

  public void clearCurrencypairExRate() {
    if (idCurrencypair == null) {
      currencyExRate = null;

    } else if (currencyExRate == null) {
      idCurrencypair = null;
    }
  }

  /**
   * Clears transaction-specific fields based on the transaction type to ensure data consistency. Removes fields that
   * are not applicable for certain types of cash account transactions like fees, deposits, interest, and withdrawals.
   */
  public void clearAccountTransaction() {
    switch (this.getTransactionType()) {
    case FEE:
      connectedIdTransaction = null;
      idCurrencypair = null;
      taxCost = null;
      transactionCost = null;
      break;
    case DEPOSIT:
      idSecurityaccount = null;
      taxCost = null;
      break;
    case INTEREST_CASHACCOUNT:
      connectedIdTransaction = null;
      idCurrencypair = null;
      idSecurityaccount = null;
      transactionCost = null;
      break;
    default:
      // Withdrawal
      idSecurityaccount = null;
      taxCost = null;
    }
    this.clearCurrencypairExRate();
  }

  /**
   * Calculates cost and tax amounts in the main currency and optionally computes the base price. Converts transaction
   * costs and tax costs using appropriate exchange rates and populates the security cost position object with the
   * calculated values.
   *
   * @param mc                         the main currency for conversions
   * @param securityCostPosition       the cost position object to populate with calculated values
   * @param dateTransactionCurrencyMap currency mapping context for exchange rate lookups
   * @param calcBasePrice              whether to calculate the base price for transaction costs
   * @return the base price for transaction costs in main currency if calculated, 0.0 otherwise
   */
  public double calcCostTaxMaybeBasePrice(String mc, SecurityCostPosition securityCostPosition,
      DateTransactionCurrencypairMap dateTransactionCurrencyMap, boolean calcBasePrice) {

    double exchangeRateToMC = getExchangeRateOnCurrency(mc, dateTransactionCurrencyMap);
    double basePriceForTransactionCostMC = 0.0;

    Double taxCostMC = getTaxCostExRate(mc, exchangeRateToMC);

    if (taxCostMC != null) {
      securityCostPosition.taxCostMC = taxCostMC;
    }
    Double transactionCostMC = getTransactionCostCurrencyExRate(mc, exchangeRateToMC);
    securityCostPosition.transactionCostMC = transactionCostMC;
    if (calcBasePrice) {
      basePriceForTransactionCostMC = getBasePriceForTransactionCost(mc, exchangeRateToMC);
    }
    return basePriceForTransactionCostMC;
  }

  /**
   * Converts a value from transaction currency to main currency using currency conversion logic. Handles various
   * scenarios including transactions between different currencies and applies appropriate exchange rates based on
   * security currency, cash account currency, and main currency relationships.
   *
   * MC->main currency, T->Transaction<br>
   * When Cashaccount -> CHF (MC), Security -> CHF(MC) then nothing<br>
   * When Cashaccount -> GBP, Security -> CHF (MC) then nothing<br>
   * When Cashaccount -> CHF (MC), Security -> GBP then * exchange Rate (T)<br>
   * When Cashaccount -> GBP, Security -> GBP, MC = CHF then * exchange Rate (GBPCHF(MC)<br>
   * When Cashaccount -> GBP, Security -> USD, MC = CHF then / exchange Rate (T) * exchange Rate (GBPCHF(MC))<br>
   *
   * @param mainCurency      the target main currency
   * @param value            the value to convert (may be null)
   * @param exchangeRateToMC exchange rate from cash account currency to main currency
   * @return converted value in main currency, or null if input value is null
   */
  private Double calcMCValue(String mainCurency, Double value, double exchangeRateToMC) {
    Double valueMC = null;
    if (value != null) {
      boolean securityIsMC = this.getSecurity().getCurrency().equals(mainCurency);
      boolean cashaccountIsMC = this.getCashaccount().getCurrency().equals(mainCurency);
      boolean cashaccountIsSecurity = getCashaccount().getCurrency().equals(security.getCurrency());
      double exchangeRate = currencyExRate == null || currencyExRate == 0.0 || securityIsMC ? 1.0 : currencyExRate;
      if (!securityIsMC && !cashaccountIsMC && !cashaccountIsSecurity) {
        valueMC = value * exchangeRate * exchangeRateToMC;
      } else {
        if (!securityIsMC && !cashaccountIsMC) {
          valueMC = value * exchangeRateToMC;
        } else {
          valueMC = value * exchangeRate;
        }
      }
    }
    return valueMC;
  }

  @Override
  public int compareTo(Transaction transaction1) {
    return this.transactionTime.compareTo(transaction1.getTransactionTime());
  }

  /**
   * The one order in which the units check and every report walk the transactions of a security: by time, then by
   * {@link #calcRank()}, then by id. The time alone leaves transactions of the same minute in whatever order the
   * database returned them, which a calculation that consumes individual purchases cannot tolerate. A transaction that
   * is not saved yet has no id and comes last among its equals.
   */
  public static final Comparator<Transaction> CALC_ORDER = Comparator.comparing(Transaction::getTransactionTime)
      .thenComparingInt(Transaction::calcRank)
      .thenComparing(Transaction::getIdTransaction, Comparator.nullsLast(Comparator.naturalOrder()));

  /**
   * Rank of this transaction among transactions with the same time: spin-off sale (-1), purchase (0), income and every
   * other type (1), sale (2), purchase of a security account transfer (3). A dividend therefore sees the units of a
   * purchase of the same minute and still those of a sale of the same minute. The purchase of a transfer follows its
   * sale, which carries the same time, so that a pooled view over both security accounts realizes the sale before the
   * transferred units enter the pool again.
   *
   * <p>
   * Transactions without a security and those of margin instruments have no rank and are ordered by id alone: the close
   * of a margin position can be a purchase on a position opened by a sale and must stay behind it.
   * </p>
   *
   * @return the rank, deliberately not a getter so that it stays out of the JSON
   */
  public int calcRank() {
    if (getSecurityActionRole() == SecurityActionRole.SPIN_OFF_SALE) {
      return -1;
    }
    if (security == null || security.isMarginInstrument()) {
      return 0;
    }
    if (transactionType == TransactionType.ACCUMULATE.getValue()) {
      return idSecurityTransfer == null ? 0 : 3;
    }
    return transactionType == TransactionType.REDUCE.getValue() ? 2 : 1;
  }

  /**
   * Validates that the cash account amount matches the calculated amount based on transaction details. Performs
   * different validation logic for margin instruments versus general securities and can optionally auto-correct small
   * discrepancies by adjusting quotation or exchange rate.
   *
   * @param openPositionMarginTransaction the original margin position transaction (for margin closures)
   * @param currencyFraction              the number of decimal places for currency rounding
   * @throws DataViolationException if calculated amount doesn't match the recorded amount
   */
  public void validateCashaccountAmount(Transaction openPositionMarginTransaction, Integer currencyFraction) {
    double calcCashaccountAmount = 0;
    double buyQuotation = 0;
    switch (getTransactionType()) {
    case ACCUMULATE:
    case REDUCE:
    case DIVIDEND:
    case FINANCE_COST:
      checkNegativeQuoataion();
      if (this.security.isMarginInstrument()) {
        if (openPositionMarginTransaction != null) {
          buyQuotation = openPositionMarginTransaction.getQuotation();
        }
        calcCashaccountAmount = validateSecurityMarginCashaccountAmount(openPositionMarginTransaction);
      } else {
        calcCashaccountAmount = validateSecurityGeneralCashaccountAmount(0);
      }
      break;
    default:
      calcCashaccountAmount = cashaccountAmount;
    }
    // Document imports store calculated minus booked. A spin-off child stores the cash-neutral residual minus the
    // independently rounded child amount.
    if (cashaccountRoundingDiff != null) {
      if (getSecurityActionRole() == SecurityActionRole.SPIN_OFF_CHILD) {
        calcCashaccountAmount += cashaccountRoundingDiff;
      } else {
        calcCashaccountAmount -= cashaccountRoundingDiff;
      }
    }
    calcCashaccountAmount = DataHelper.round(calcCashaccountAmount, currencyFraction);
    double roundCashaccountAmount = DataHelper.round(cashaccountAmount, currencyFraction);

    // A not-yet-recorded difference is accepted and stored as the rounding residual so the booked (imported) amount
    // is kept and the calculated amount ties out to it. Acceptance is either explicit and unbounded (the user's
    // "Accept difference total" action) or bounded by the template's calcRounding tolerance. Differences that are
    // neither explicitly accepted nor within the tolerance still fail below.
    if (roundCashaccountAmount != calcCashaccountAmount && cashaccountRoundingDiff == null
        && (roundingDiffExplicitlyAccepted || (acceptableRoundingStep != null && Math
            .abs(calcCashaccountAmount - roundCashaccountAmount) <= acceptableRoundingStep + ROUNDING_STEP_EPSILON))) {
      cashaccountRoundingDiff = calcCashaccountAmount - roundCashaccountAmount;
      calcCashaccountAmount = roundCashaccountAmount;
    }

    if (roundCashaccountAmount == calcCashaccountAmount) {
      if (quotation != null && GlobalConstants.AUTO_CORRECT_TO_AMOUNT) {
        if (calcCashaccountAmount != DataHelper.round(cashaccountAmount,
            Math.min(BaseConstants.FID_MAX_FRACTION_DIGITS, currencyFraction + (currencyExRate == null ? 3 : 5)))) {
          correctSecurityTransactionToAmount(roundCashaccountAmount - cashaccountAmount, buyQuotation);
        }
      }
    } else {
      throw new DataViolationException("cashaccount.amount", "gt.cashaccount.amount.calc",
          new Object[] { calcCashaccountAmount, roundCashaccountAmount, cashaccountAmount });
    }
  }

  private void checkNegativeQuoataion() {
    if (getTransactionType() != TransactionType.DIVIDEND && getTransactionType() != TransactionType.FINANCE_COST
        && quotation < 0.0) {
      throw new IllegalArgumentException("Only dividend allows negative value for quotation!");
    }
  }

  /**
   * Validates and calculates the cash account amount for margin instrument transactions. Handles different scenarios:
   * opening new positions, closing positions, and finance costs. For new positions, calculates security risk and
   * ensures cash account reflects only costs.
   *
   * @param openPositionMarginTransaction the original margin position transaction (for closures)
   * @return the calculated cash account amount for the margin transaction
   * @throws DataViolationException if calculated security risk doesn't match the recorded value
   */
  private double validateSecurityMarginCashaccountAmount(Transaction openPositionMarginTransaction) {
    if (getConnectedIdTransaction() == null) {
      // Open new position accumulate or reduce
      double securityRiskC = DataBusinessHelper.round(Math.abs(validateSecurityGeneralCashaccountAmount(0))
          * (getTransactionType() == TransactionType.ACCUMULATE ? 1.0 : -1.0));
      securityRisk = DataBusinessHelper.round(securityRisk);

      if (securityRiskC != securityRisk) {
        throw new DataViolationException("security.risk", "gt.security.risk.calc",
            new Object[] { securityRiskC, securityRisk });
      }
    }
    return calculateBookedAmount(
        openPositionMarginTransaction == null ? 0 : openPositionMarginTransaction.getQuotation());
  }

  /**
   * Calculates the cash account amount of a transaction that is connected to an opening margin position.
   *
   * @param buyQuotation the quotation of the opening position, it has no influence on finance costs
   * @return the amount in the currency of the cash account
   */
  public double recalculateCloseMarginPos(double buyQuotation) {
    return calculateBookedAmount(buyQuotation);
  }

  private double calculateBookedAmount(double buyQuotation) {
    return DataBusinessHelper.divideMultiplyExchangeRate(calculateBookedAmountWithoutExchangeRate(buyQuotation),
        currencyExRate, security.getCurrency(), cashaccount.getCurrency());
  }

  /**
   * Calculates the amount booked on the cash account in the currency of the security. The validation and the automatic
   * adjustment both have to use it, otherwise an adjusted transaction is booked with another amount than the validated
   * one. Opening a margin position books only its costs, and a finance cost is a debit.
   *
   * @param buyQuotation the quotation of the opening position when a margin position is closed, otherwise 0
   * @return the signed amount before the exchange rate is applied
   */
  private double calculateBookedAmountWithoutExchangeRate(double buyQuotation) {
    if (isMarginOpenPosition()) {
      return ((taxCost == null ? 0.0 : taxCost) + (transactionCost == null ? 0.0 : transactionCost)) * -1.0;
    } else if (isMarginInstrument() && getTransactionType() == TransactionType.FINANCE_COST) {
      return calculateSecurityTransactionAmountWithoutExchangeRate(0) * -1.0;
    }
    return calculateSecurityTransactionAmountWithoutExchangeRate(buyQuotation);
  }

  /**
   * Corrects small discrepancies in transaction amounts by adjusting either the currency exchange rate or the quotation
   * price. Prioritizes adjusting exchange rate if a currency pair is involved, otherwise adjusts the quotation. Logs
   * the correction for audit purposes. An opening margin position books only its costs, therefore neither its exchange
   * rate nor its quotation is derived from that small amount; the amount itself is rounded.
   *
   * @param diff         the amount difference that needs to be corrected
   * @param buyQuotation the original buy quotation for margin calculations
   */
  private void correctSecurityTransactionToAmount(double diff, double buyQuotation) {
    if (isMarginOpenPosition()) {
      cashaccountAmount += diff;
      return;
    }
    if (idCurrencypair != null) {
      double oldCurrencyExRate = currencyExRate;
      currencyExRate = DataHelper.round(
          (calculateBookedAmount(buyQuotation) + diff) / calculateBookedAmountWithoutExchangeRate(buyQuotation),
          GlobalConstants.FID_MAX_CURRENCY_EX_RATE_FRACTION);
      log.debug("Corrected currency exchange rate for difference {} from {} to {}", diff, oldCurrencyExRate,
          currencyExRate);

    } else if (quotation != null) {
      double oldQuotation = quotation;
      // A higher quotation makes the amount of a purchase and of a finance cost smaller
      double direction = getTransactionType() == TransactionType.ACCUMULATE
          || getTransactionType() == TransactionType.FINANCE_COST ? -1.0 : 1.0;
      quotation = DataHelper.round(quotation + direction * diff / getUnitsMultiplyValuePerPoint(),
          BaseConstants.FID_MAX_FRACTION_DIGITS);
      log.debug("Corrected quotation for difference {} from {} to {}", diff, oldQuotation, quotation);
    }
    cashaccountAmount = calculateBookedAmount(buyQuotation);
  }

  // It is public for test
  public double validateSecurityGeneralCashaccountAmount(double buyQuotation) {
    return DataBusinessHelper.divideMultiplyExchangeRate(
        calculateSecurityTransactionAmountWithoutExchangeRate(buyQuotation), currencyExRate, security.getCurrency(),
        cashaccount.getCurrency());
  }

  /**
   * Calculates the transaction amount in the security's currency before applying exchange rate conversion. Handles the
   * sign convention where accumulate transactions are negative (cash outflow) and reduce/dividend transactions are
   * positive (cash inflow). Includes all associated costs.
   *
   * @param buyQuotation the original buy quotation for margin position calculations
   * @return transaction amount in security currency including all costs and fees
   */
  public double calculateSecurityTransactionAmountWithoutExchangeRate(double buyQuotation) {
    double calcCashaccountAmount = getSeucritiesNetPrice(buyQuotation);
    if (getTransactionType() == TransactionType.ACCUMULATE) {
      calcCashaccountAmount = (calcCashaccountAmount + calculateOtherCosts()) * -1.0;
    } else {
      // For reduce and dividend
      calcCashaccountAmount -= calculateOtherCosts();
    }
    return calcCashaccountAmount;
  }

  private double calculateOtherCosts() {
    double taxCostC = taxCost == null ? 0.0 : taxCost;
    double transactionCostC = transactionCost == null ? 0 : transactionCost;
    double accruedInterestC = assetInvestmentValue1 != null && !isMarginInstrument() ? assetInvestmentValue1 : 0;
    return taxCostC + transactionCostC
        + accruedInterestC * (getTransactionType() == TransactionType.ACCUMULATE ? 1.0 : -1.0);
  }

  @Override
  public String toString() {
    return "Transaction [idTransaction=" + idTransaction + ", units=" + units + ", quotation=" + quotation
        + ", transactionType=" + transactionType + ", connectedIdTransaction=" + connectedIdTransaction
        + ", taxableInterest=" + taxableInterest + ", taxCost=" + taxCost + ", transactionCost=" + transactionCost
        + ", note=" + note + ", cashaccountAmount=" + cashaccountAmount + ", transactionTime=" + transactionTime
        + ", transactionDate=" + transactionDate + ", exDate=" + exDate + ", security=" + security + ", cashaccount="
        + cashaccount + ", currencyExRate=" + currencyExRate + ", idCurrencypair=" + idCurrencypair
        + ", idSecurityaccount=" + idSecurityaccount + ", idTenant=" + idTenant + ", assetInvestmentValue1="
        + assetInvestmentValue1 + ", assetInvestmentValue2=" + assetInvestmentValue2 + ", securityRisk=" + securityRisk
        + "]";
  }

  public interface CashTransaction extends Default {
  }

  public interface SecurityTransaction extends Default {
  }

}
