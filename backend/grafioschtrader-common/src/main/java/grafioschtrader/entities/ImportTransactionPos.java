package grafioschtrader.entities;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;

import grafiosch.BaseConstants;
import grafiosch.common.DataHelper;
import grafiosch.entities.TenantBaseID;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.platformimport.ImportProperties;
import grafioschtrader.platformimport.ImportTransactionHelper;
import grafioschtrader.platformimport.TemplateConfiguration;
import grafioschtrader.types.ImportKnownOtherFlags;
import grafioschtrader.types.TransactionType;
import grafioschtrader.validation.ValidCurrencyCodeValidator;
import grafioschtrader.validation.ValidISIN;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Basic;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.validation.constraints.Size;

@Schema(description = """
    This is the item data of a transaction import that is carried out using import templates.
    There is one item per PDF file and an import of a CSV file can determine several items.
    An item is usually mapped directly to a transaction. Certain properties are read directly
    from the import, others must be derived from those read directly. For example, the cash
    account is determined using the currency of the transaction document. Some properties are
    also calculated and are used to make a comparison with the imported values, for example the total amount.""")
@Entity
@Table(name = ImportTransactionPos.TABNAME)
public class ImportTransactionPos extends TenantBaseID implements Comparable<ImportTransactionPos> {

  private final static Logger log = LoggerFactory.getLogger(ImportTransactionPos.class);

  public static final String TABNAME = "imp_trans_pos";

  private static final String CSV_FILE = "C";
  private static final String PDF_FILE = "P";
  private static final String PDF_TEXT_FILE = "T";

  /** Floating point slack when testing whether a calculated quotation lies within the printed rounding interval. */
  private static final double QUOTATION_ROUNDING_EPSILON = 1e-9;

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Basic(optional = false)
  @Column(name = "id_trans_pos")
  private Integer idTransactionPos;

  @JsonIgnore
  @Column(name = "id_tenant")
  private Integer idTenant;

  @Column(name = "id_trans_head")
  private Integer idTransactionHead;

  @Schema(description = "Transaction type such as buy, sell, etc.")
  @Column(name = "transaction_type")
  private Byte transactionType;

  @Schema(description = """
      Kind of booking recognized in the document. Set only by import implementations of a platform which need it to
      tell a purchase, a sale or a corporate action that could not be evaluated from other positions.""")
  @Basic(optional = false)
  @Column(name = "transaction_type_imp")
  private String transactionTypeImp;

  @Basic(optional = false)
  @Column(name = "transaction_time")
  @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_ISO)
  private LocalDateTime transactionTime;

  @Schema(description = "Transferred after transactions, if set.")
  @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = BaseConstants.STANDARD_DATE_FORMAT)
  @Column(name = "ex_date")
  private LocalDate exDate;

  @Schema(description = "The cash account is determined from the currency of the transaction receipt.")
  @JoinColumn(name = "id_cash_account", referencedColumnName = "id_securitycash_account")
  @ManyToOne
  private Cashaccount cashaccount;

  @Schema(description = "Is transferred from the import and is used to determine the bank account for the corresponding portfolio.")
  @Size(max = 3)
  @Column(name = "currency_account")
  private String currencyAccount;

  @Schema(description = """
      -- NOT USED YET AND EMPTY --
      Account as text and number as specified in the importing document.""")
  @Size(min = 1, max = 32)
  @Column(name = "cash_account_imp")
  private String cashAccountImp;

  @Schema(description = """
      Corresponds to the transaction property of the same name. Is normally imported
      but can also be set by the system. If the dividend/interest is not paid in the
      currency of the security.""")
  @Column(name = "currency_ex_rate")
  private Double currencyExRate;

  @Size(max = 3)
  @Column(name = "currency_security")
  private String currencySecurity;

  @Schema(description = """
      The ISIN can be used to determine the instrument fairly precisely.
      Is imported or additionally set by the user.""")
  @ValidISIN
  @Column(name = "isin")
  private String isin;

  @Column(name = "symbol_imp")
  private String symbolImp;

  @Column(name = "security_name_imp")
  private String securityNameImp;

  @OneToOne(fetch = FetchType.EAGER)
  @JoinColumn(name = "id_securitycurrency")
  private Security security;

  @Schema(description = "The number of units in the transaction and, in the case of bonds, the nominal value, see also property 'per'.")
  @Column(name = "units")
  private Double units;

  @Schema(description = "This is the price, dividend per unit or the interest rate in percent for bonds.")
  @Column(name = "quotation")
  private Double quotation;

  @Schema(description = "All transaction costs")
  @Column(name = "tax_cost")
  private Double taxCost;

  @Schema(description = "The currency for taxes and transaction costs, if these are not in the currency of the instrument.")
  @Column(name = "transaction_cost")
  private Double transactionCost;

  @Schema(description = "The currency for taxes and transaction costs, if these are not in the currency of the instrument.")
  @Column(name = "currency_cost")
  private String currencyCost;

  @Schema(description = "The total sum, which is used to check whether the other details lead to this sum.")
  @Column(name = "cashaccount_amount")
  private Double cashaccountAmount;

  @Column(name = "accepted_total_diff")
  private Double acceptedTotalDiff;

  @Schema(description = """
      Accepted rounding tolerance (calcRounding) resolved from the import template for this position's cash-account
      currency, persisted at import time so it is available when the transaction is created later. Null when the
      template configured no tolerance for this currency.""")
  @Column(name = "calc_rounding_step")
  private Double calcRoundingStep;

  @Schema(description = "Accrued interest may be incurred when buying or selling a bond.")
  @Column(name = "accrued_interest")
  private Double accruedInterest;

  @Schema(description = """
      This field is reserved for special transaction import implementations.
      This is used to read a value from the document and feed it to a special implementation.""")
  @Column(name = "field1_string_imp")
  private String field1StringImp;

  @Schema(description = """
      Based on the imported data and any manual changes made by the user,
      the system checks whether this item can be made into a transaction when it is saved.""")
  @Column(name = "ready_for_transaction")
  private boolean readyForTransaction;

  @Schema(description = "The idTransaction of the new create transaction")
  @Column(name = "id_transaction")
  private Integer idTransaction;

  @Schema(description = """
      The import position is maybe reflectin an existing transaction. It is the id of this transaction.
      If 0, then a possible transaction has been detected. However, it has been skipped by the user and the
      position can therefore become a transaction.""")
  @Column(name = "id_transaction_maybe")
  private Integer idTransactionMaybe;

  @Schema(description = "With the successful import, there is a reference to the template that made this possible.")
  @Column(name = "id_trans_imp_template")
  private Integer idTransactionImportTemplate;

  @Schema(description = """
      This number is the line reference in a CSV file or as a reference in a TXT
      file created by GT-PDF-Transform.""")
  @Column(name = "id_file_part")
  private Integer idFilePart;

  @Schema(description = """
      File name of the file that was loaded via the file dialog or drag and drop.
      The file name can also contain the entire path.""")
  @Column(name = "file_name_original")
  private String fileNameOriginal;

  @JoinColumn(name = "id_trans_pos")
  @OneToMany(fetch = FetchType.EAGER, cascade = CascadeType.ALL)
  private List<ImportTransactionPosFailed> importTransactionPosFailedList;

  @Schema(description = "The idTransaction of a conneted transaction")
  @Column(name = "con_id_trans_pos")
  private Integer connectedIdTransactionPos;

  @Schema(description = "Contains several binary properties that are set by the system or that are predefined by the import template.")
  @Column(name = "known_other_flags")
  private Long knownOtherFlags;

  @Schema(description = """
      Before the transaction is saved, a validation of the transaction is carried out. A transaction-capable import item
      can cause such an error. For example, when selling a security if the specified number is not available.""")
  @Column(name = "transaction_error")
  private String transactionError;

  @Schema(description = "The total amount is calculated and should match the imported amount.")
  @Transient
  private double calcCashaccountAmount;

  @Schema(description = "It is the difference between the imported and calculated total. At best, this should be 0.")
  @Transient
  private double diffCashaccountAmount;

  /**
   * Accepted rounding tolerance configuration carried over from the import template during a single import run. Keyed
   * by upper-case ISO currency code with a default sentinel entry. Not persisted; the accepted decision is persisted in
   * {@code acceptedTotalDiff}.
   */
  @Schema(hidden = true)
  @Transient
  private transient Map<String, Double> calcRoundingMap;

  /**
   * Decimal places of the printed quotation carried over from the import template during a single import run. Keyed by
   * upper-case ISO currency code with a default sentinel entry. Not persisted; it is only needed once, when the
   * position is created, to replace a rounded quotation with the one calculated back from the total amount.
   */
  @Schema(hidden = true)
  @Transient
  private transient Map<String, Integer> quotationDecimalsMap;

  public ImportTransactionPos() {
  }

  public ImportTransactionPos(Integer idTenant, String fileNameOriginal, Integer idTransactionHead) {
    this.idTenant = idTenant;
    this.fileNameOriginal = fileNameOriginal;
    this.idTransactionHead = idTransactionHead;
  }

  public ImportTransactionPos(Integer idTenant, String fileNameOriginal, Integer idTransactionHead,
      Integer idTransactionImportTemplate) {
    this(idTenant, fileNameOriginal, idTransactionHead);
    this.idTransactionImportTemplate = idTransactionImportTemplate;
  }

  public Integer getIdTransactionPos() {
    return idTransactionPos;
  }

  public void setIdTransactionPos(Integer idTransactionPos) {
    this.idTransactionPos = idTransactionPos;
  }

  public Integer getIdTransactionHead() {
    return idTransactionHead;
  }

  public void setIdTransactionHead(Integer idTransactionHead) {
    this.idTransactionHead = idTransactionHead;
  }

  public TransactionType getTransactionType() {
    return this.transactionType == null ? null : TransactionType.getTransactionTypeByValue(this.transactionType);
  }

  public void setTransactionType(byte transactionType) {
    this.transactionType = transactionType;
  }

  public LocalDateTime getTransactionTime() {
    return transactionTime;
  }

  public void setTransactionTime(LocalDateTime transactionTime) {
    this.transactionTime = transactionTime;
  }

  public LocalDate getExDate() {
    return exDate;
  }

  public void setExDate(LocalDate exDate) {
    this.exDate = exDate;
  }

  public String getTransactionTypeImp() {
    return transactionTypeImp;
  }

  public void setTransactionTypeImp(String transactionTypeImp) {
    this.transactionTypeImp = transactionTypeImp;
  }

  public Cashaccount getCashaccount() {
    return cashaccount;
  }

  public void setCashaccount(Cashaccount cashaccount) {
    this.cashaccount = cashaccount;
  }

  public String getCurrencyAccount() {
    return currencyAccount;
  }

  public void setCurrencyAccount(String currencyAccount) {
    this.currencyAccount = currencyAccount;
  }

  public String getCashAccountImp() {
    return cashAccountImp;
  }

  public void setCashAccountImp(String cashAccountImp) {
    this.cashAccountImp = cashAccountImp;
  }

  public String getCurrencySecurity() {
    return currencySecurity;
  }

  public void setCurrencySecurity(String currencySecurity) {
    this.currencySecurity = currencySecurity;
  }

  public String getIsin() {
    return isin;
  }

  public void setIsin(String isin) {
    this.isin = isin;
  }

  public boolean isReadyForTransaction() {
    return readyForTransaction;
  }

  public void setReadyForTransaction(boolean readyForTransaction) {
    this.readyForTransaction = readyForTransaction;
  }

  public String getSymbolImp() {
    return symbolImp;
  }

  public void setSymbolImp(String symbolImp) {
    this.symbolImp = symbolImp;
  }

  public String getSecurityNameImp() {
    return securityNameImp;
  }

  public void setSecurityNameImp(String securityNameImp) {
    this.securityNameImp = securityNameImp;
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

  public String getTransactionError() {
    return transactionError;
  }

  public void setTransactionError(String transactionError) {
    this.transactionError = transactionError;
  }

  public void adjustCurrencyExRateOrQuotation() {
    if (currencyExRate != null && currencyExRate != 1.0) {
      currencyExRate = cashaccountAmount / ((cashaccountAmount - diffCashaccountAmount) / currencyExRate);
    } else {
      double distributionFrequency = 1.0;
      if (security != null && getTransactionType() == TransactionType.DIVIDEND) {
        Double df = security.getSecurityTransImportDistributionFrequency();
        distributionFrequency = df == null ? distributionFrequency : df;
      }
      double factor = cashaccountAmount < 0 ? -1.0 : 1.0;
      quotation = quotation - (diffCashaccountAmount * factor) * distributionFrequency / units;
    }
  }

  public Double getTaxCost() {
    return taxCost;
  }

  public List<ImportTransactionPosFailed> getImportTransactionPosFailedList() {
    return importTransactionPosFailedList;
  }

  public void setImportTransactionPosFailedList(List<ImportTransactionPosFailed> importTransactionPosFailedList) {
    this.importTransactionPosFailedList = importTransactionPosFailedList;
  }

  public void setTaxCost(Double taxCost1, Double taxCost2, boolean add) {
    double tt1 = taxCost1 != null ? Math.abs(taxCost1) : 0.0;
    double tt2 = taxCost2 != null ? Math.abs(taxCost2) : 0.0;
    double taxCostC = tt1 + tt2 + (add && taxCost != null ? taxCost : 0.0);
    taxCost = taxCostC == 0.0 ? null : taxCostC;
  }

  public Double getTransactionCost() {
    return transactionCost;
  }

  public void setTransactionCost(Double transactionCost) {
    this.transactionCost = transactionCost;
  }

  public void setTransactionCost(Double transactionCost1, Double transactionCost2, Double reduceFromCost, boolean add) {
    setTransactionCost(transactionCost1, transactionCost2, null, reduceFromCost, add);
  }

  /** Combines up to three imported fees, subtracting a discount and optionally adding to previous executions. */
  public void setTransactionCost(Double transactionCost1, Double transactionCost2, Double transactionCost3,
      Double reduceFromCost, boolean add) {
    double tc1 = transactionCost1 != null ? Math.abs(transactionCost1) : 0.0;
    double tc2 = transactionCost2 != null ? Math.abs(transactionCost2) : 0.0;
    double tc3 = transactionCost3 != null ? Math.abs(transactionCost3) : 0.0;
    double reduce = reduceFromCost != null ? Math.abs(reduceFromCost) : 0.0;
    double transactionCostC = tc1 + tc2 + tc3 - reduce + (add && transactionCost != null ? transactionCost : 0.0);
    transactionCost = transactionCostC == 0.0 ? null : transactionCostC;
  }

  public String getCurrencyCost() {
    return currencyCost;
  }

  public void setCurrencyCost(String currencyCost) {
    this.currencyCost = currencyCost;
  }

  public Double getCashaccountAmount() {
    return cashaccountAmount;
  }

  public void setCashaccountAmount(Double cashaccountAmount) {
    this.cashaccountAmount = cashaccountAmount;
  }

  public Double getAcceptedTotalDiff() {
    return acceptedTotalDiff;
  }

  public void setAcceptedTotalDiff(Double acceptedTotalDiff) {
    this.acceptedTotalDiff = acceptedTotalDiff;
  }

  public void adjustAcceptedTotalDiffToDiffTotal() {
    acceptedTotalDiff = diffCashaccountAmount;
  }

  public Double getAccruedInterest() {
    return accruedInterest;
  }

  public void setAccruedInterest(Double accruedInterest, boolean add) {
    if (accruedInterest != null) {
      accruedInterest = Math.abs(accruedInterest);
      this.accruedInterest = add && this.accruedInterest != null ? this.accruedInterest + accruedInterest
          : accruedInterest;
    }
  }

  public String getField1StringImp() {
    return field1StringImp;
  }

  public void setField1StringImp(String field1StringImp) {
    this.field1StringImp = field1StringImp;
  }

  public Integer getIdTransaction() {
    return idTransaction;
  }

  public void setIdTransaction(Integer idTransaction) {
    this.idTransaction = idTransaction;
  }

  public Integer getIdTransactionMaybe() {
    return idTransactionMaybe;
  }

  public void setIdTransactionMaybe(Integer idTransactionMaybe) {
    this.idTransactionMaybe = idTransactionMaybe;
  }

  public Integer getIdTransactionImportTemplate() {
    return idTransactionImportTemplate;
  }

  public void setIdTransactionImportTemplate(Integer idTransactionImportTemplate) {
    this.idTransactionImportTemplate = idTransactionImportTemplate;
  }

  public Integer getIdFilePart() {
    return idFilePart;
  }

  public Security getSecurity() {
    return security;
  }

  public void setSecurity(Security security) {
    this.security = security;
  }

  public void setSecurityRemoveFromFlag(Security security) {
    this.security = security;
    removeKnowOtherFlags(ImportKnownOtherFlags.SECURITY_CURRENCY_MISMATCH);
  }

  public void setIdFilePart(Integer idFilePart) {
    this.idFilePart = idFilePart;
  }

  public String getFileNameOriginal() {
    return fileNameOriginal;
  }

  public void setFileNameOriginal(String fileNameOriginal) {
    this.fileNameOriginal = fileNameOriginal;
  }

  public Boolean getTaxableInterest() {
    return getTransactionType() != TransactionType.DIVIDEND ? null
        : getKnownOtherFlags().contains(ImportKnownOtherFlags.CAN_NO_TAX_ON_DIVIDEND_INTEREST) ? false : true;
  }

  @Override
  public Integer getId() {
    return idTransactionPos;
  }

  @Override
  public Integer getIdTenant() {
    return idTenant;
  }

  @Override
  public void setIdTenant(Integer idTenant) {
    this.idTenant = idTenant;
  }

  public double getDiffCashaccountAmount() {
    return diffCashaccountAmount;
  }

  public Integer getConnectedIdTransactionPos() {
    return connectedIdTransactionPos;
  }

  public void setConnectedIdTransactionPos(Integer connectedIdTransactionPos) {
    this.connectedIdTransactionPos = connectedIdTransactionPos;
  }

  public void addKnowOtherFlags(ImportKnownOtherFlags importKnownOtherFlags) {
    this.knownOtherFlags |= (1 << importKnownOtherFlags.ordinal());
  }

  public void removeKnowOtherFlags(ImportKnownOtherFlags importKnownOtherFlags) {
    this.knownOtherFlags &= ~(1 << importKnownOtherFlags.ordinal());
  }

  public EnumSet<ImportKnownOtherFlags> getKnownOtherFlags() {
    return knownOtherFlags == null ? EnumSet.noneOf(ImportKnownOtherFlags.class)
        : ImportKnownOtherFlags.decode(knownOtherFlags);
  }

  public void setKnownOtherFlags(EnumSet<ImportKnownOtherFlags> importKnownOtherFlagsSet) {
    this.knownOtherFlags = ImportKnownOtherFlags.encode(importKnownOtherFlagsSet);
  }

  public Boolean isCashaccountCurrencyDifferentFromSecurityAndNoExChangeRate() {
    if (this.cashaccount != null && this.security != null) {
      return !this.cashaccount.getCurrency().equals(security.getCurrency()) && this.currencyExRate == null;
    }
    return null;
  }

  /**
   * Calculates the cost amount after applying the exchange rate, if the required conditions are met.
   *
   * @param cost The original cost amount (can be null).
   * @return The cost after applying the exchange rate, or the original cost, if the exchange rate cannot be applied, or
   *         0 if the original cost amount is null.
   */
  private double calculateCostAfterExchange(Double cost) {
    if (cost == null) {
      return 0.0;
    }
    // Check the conditions under which the exchange rate should be applied.
    boolean applyExchangeRate = currencyExRate != null && currencyCost != null && currencyAccount != null
        && currencySecurity != null && !currencyAccount.equals(currencySecurity);
    return applyExchangeRate ? cost * currencyExRate : cost;

  }

  /**
   * Returns the tax cost after applying the exchange rate. Uses the common logic in calculateCostAfterExchange.
   */
  private double getTaxCostEx() {
    return calculateCostAfterExchange(this.taxCost);
  }

  /**
   * Returns the transaction cost after applying the exchange rate. Uses the common logic in calculateCostAfterExchange.
   */
  private double getTransactionCostEx() {
    return calculateCostAfterExchange(this.transactionCost);
  }

  public String getFileType() {
    if (fileNameOriginal == null) {
      return CSV_FILE;
    } else {
      return ImportTransactionHelper.isCsvEnding(fileNameOriginal) ? CSV_FILE
          : ImportTransactionHelper.isPdfEnding(fileNameOriginal) && idFilePart == null ? PDF_FILE : PDF_TEXT_FILE;
    }
  }

  public static ImportTransactionPos createFromImportPropertiesSuccess(Integer idTenant, String fileNameOriginal,
      Integer idTransactionHead, Integer idTransactionImportTemplate, ImportProperties importProperties) {
    importProperties.normalizeMinorCurrencyUnits();
    ImportTransactionPos importTransactionPos = new ImportTransactionPos(idTenant, fileNameOriginal, idTransactionHead,
        idTransactionImportTemplate);
    return createFromImportPropertiesForEveryKindOfTransaction(importTransactionPos, importProperties);
  }

  public static ImportTransactionPos createFromImportPropertiesSecurity(List<ImportProperties> importPropertiesList) {
    return createFromImportPropertiesSecuritySuccess(null, null, null, null, importPropertiesList);
  }

  /**
   * Creates a position that belongs to no file, for checking a PDF template.
   *
   * @param importPropertiesList the values of the document, one entry for each row of a table; they are normalized
   */
  public static ImportTransactionPos createFromPdfText(List<ImportProperties> importPropertiesList) {
    importPropertiesList.forEach(ImportProperties::normalizeMinorCurrencyUnits);
    return createFromImportPropertiesForSecurityTransaction(new ImportTransactionPos(null, null, null, null),
        importPropertiesList, false);
  }

  public static ImportTransactionPos createFromImportPropertiesSecuritySuccess(Integer idTenant,
      String fileNameOriginal, Integer idTransactionHead, Integer idTransactionImportTemplate,
      List<ImportProperties> importPropertiesList) {
    importPropertiesList.forEach(ImportProperties::normalizeMinorCurrencyUnits);
    ImportTransactionPos importTransactionPos = new ImportTransactionPos(idTenant, fileNameOriginal, idTransactionHead,
        idTransactionImportTemplate);
    return createFromImportPropertiesForSecurityTransaction(importTransactionPos, importPropertiesList,
        importTransactionPos.getFileType().equals(CSV_FILE));
  }

  /**
   * @param totalPerRow whether every row has its own total amount, as in a CSV file; a PDF document has only one
   */
  private static ImportTransactionPos createFromImportPropertiesForSecurityTransaction(
      ImportTransactionPos importTransactionPos, List<ImportProperties> importPropertiesList, boolean totalPerRow) {
    double units = 0.0;
    double posTotal = 0.0;
    boolean percentage = false;

    for (int i = 0; i < importPropertiesList.size(); i++) {
      ImportProperties ip = importPropertiesList.get(i);
      if (i == 0) {
        createFromImportPropertiesForEveryKindOfTransaction(importTransactionPos, ip);
        importTransactionPos.setTaxCost(ip.getTt1(), ip.getTt2(), false);
        importTransactionPos.setExDate(ip.getExdiv());
        if (checkCurrencyCodes(ip.getCin(), importTransactionPos, ip)) {
          importTransactionPos.setCurrencySecurity(ip.getCin());
        }
        importTransactionPos.setIsin(ip.getIsin());
        importTransactionPos.setSymbolImp(ip.getSymbol());
        importTransactionPos.setAccruedInterest(ip.getAc(), false);
        importTransactionPos.setCurrencyCost(ip.getCct());
        importTransactionPos.setSecurityNameImp(ip.getSn());
        percentage = ip.isPercentage();
      }
      // Repeatable Properties
      if (ip.getUnits() != null && ip.getQuotation() != null) {
        double transUnits = Math.abs(ip.getUnits()) / (percentage ? 100.0 : 1.0);
        units += transUnits;
        posTotal += transUnits * ip.getQuotation();
        if (i > 0) {
          if (ip.getTa() != null && totalPerRow) {
            Double previousTotal = importTransactionPos.getCashaccountAmount();
            importTransactionPos.setCashaccountAmount(previousTotal == null ? ip.getTa() : previousTotal + ip.getTa());
          }
          importTransactionPos.setTransactionCost(ip.getTc1(), ip.getTc2(), ip.getTc3(), ip.getReduce(), true);
          importTransactionPos.setTaxCost(ip.getTt1(), ip.getTt2(), true);
          importTransactionPos.setAccruedInterest(ip.getAc(), true);
        }
      }
    }

    if (units != 0.0 && posTotal != 0.0) {
      importTransactionPos.setUnits(units);
      importTransactionPos.setQuotation(posTotal / units);
    } else if (importTransactionPos.needsDividendUnitsFromHoldings() && importPropertiesList.size() == 1
        && importPropertiesList.getFirst().getUnits() == null) {
      // Preserve the printed price until the import account is available for the holdings lookup.
      importTransactionPos.setQuotation(importPropertiesList.getFirst().getQuotation());
    }

    return importTransactionPos;
  }

  /** Whether this template requests the eligible holding for a dividend without a printed quantity. */
  public boolean needsDividendUnitsFromHoldings() {
    return units == null && getTransactionType() == TransactionType.DIVIDEND
        && getKnownOtherFlags().contains(ImportKnownOtherFlags.CAN_DIVIDEND_UNITS_FROM_HOLDINGS);
  }

  /** Whether quantity and dividend per unit of this open dividend are derived from its value date. */
  @JsonIgnore
  public boolean needsDividendUnitsByValueDate() {
    return idTransaction == null && getTransactionType() == TransactionType.DIVIDEND
        && getKnownOtherFlags().contains(ImportKnownOtherFlags.DIVIDEND_UNITS_BY_VALUE_DATE);
  }

  /**
   * Drops everything derived for a dividend with a value date only. The tax of an earlier attempt to book it was
   * converted into the currency of the security and is converted back.
   */
  public void clearDividendByValueDate() {
    units = null;
    quotation = null;
    exDate = null;
    readyForTransaction = false;
    if (currencyExRate != null) {
      taxCost = taxCost == null ? null : DataBusinessHelper.roundStandard(taxCost * currencyExRate);
      currencyExRate = null;
    }
  }

  /**
   * Sets the quantity of a dividend with a value date only, and the dividend per unit that explains the credited amount
   * and the tax. When the security trades in another currency than the cash account, the exchange rate of the day is
   * applied while booking.
   *
   * @param units entitled units, greater than zero
   */
  public void setDividendByValueDate(double units) {
    this.units = units;
    quotation = (cashaccountAmount + (taxCost == null ? 0.0 : taxCost)) / units;
    removeKnowOtherFlags(ImportKnownOtherFlags.SECURITY_CURRENCY_MISMATCH);
    if (security.getCurrency().equals(currencyAccount)) {
      removeKnowOtherFlags(ImportKnownOtherFlags.CAN_CASH_SECURITY_CURRENCY_MISMATCH_BUT_EXCHANGE_RATE);
    } else {
      addKnowOtherFlags(ImportKnownOtherFlags.CAN_CASH_SECURITY_CURRENCY_MISMATCH_BUT_EXCHANGE_RATE);
    }
  }

  private static boolean checkCurrencyCodes(String currencyCode, ImportTransactionPos importTransactionPos,
      ImportProperties ip) {
    if (currencyCode != null) {
      ValidCurrencyCodeValidator validator = new ValidCurrencyCodeValidator();
      if (validator.isValid(currencyCode, null)) {
        return true;
      } else {
        log.warn("Wrong currency code in file {} and part {}", importTransactionPos.getFileNameOriginal(),
            ip.getFileOrLineNumber());
        return false;
      }
    }
    return true;
  }

  private static ImportTransactionPos createFromImportPropertiesForEveryKindOfTransaction(
      ImportTransactionPos importTransactionPos, ImportProperties ip) {
    importTransactionPos.setTransactionType(ip.getTransactionType().getValue());
    importTransactionPos.setTransactionTime(ip.getDatetime());
    if (checkCurrencyCodes(ip.getCac(), importTransactionPos, ip)) {
      importTransactionPos.setCurrencyAccount(ip.getCac());
    }
    importTransactionPos.setCashaccountAmount(ip.getTa());
    importTransactionPos.setField1StringImp(ip.getSf1());
    importTransactionPos.setIdFilePart(ip.getFileOrLineNumber());
    importTransactionPos.setKnownOtherFlags(ip.getKnownOtherFlags());
    importTransactionPos.setCalcRoundingMap(ip.getCalcRoundingMap());
    importTransactionPos.setQuotationDecimalsMap(ip.getQuotationDecimalsMap());
    // Some documents print an exchange rate of 1 although instrument and cash account share the currency. Such a rate
    // converts nothing and has no currency pair, so it is dropped.
    Double exchangeRate = ip.getCin() != null && ip.getCin().equals(ip.getCac()) ? null : ip.getCex();
    importTransactionPos.setCurrencyExRate(exchangeRate);
    importTransactionPos.setTransactionCost(ip.getTc1(), ip.getTc2(), ip.getTc3(), ip.getReduce(), false);
    return importTransactionPos;
  }

  public void calcCashaccountAmount() {
    switch (getTransactionType()) {
    case ACCUMULATE:
    case REDUCE:
    case DIVIDEND:
    case FINANCE_COST:
      // Security transactions should always have units and quotation at this stage.
      if (units != null && quotation != null) {
        correctQuotationForDividend();
        calcCashaccountAmount = DataBusinessHelper.round(units * quotation);

        double taxCostC = getTaxCostEx();
        double transactionCostC = getTransactionCostEx();
        double accruedInterestC = accruedInterest != null ? accruedInterest : 0;
        if (getTransactionType() == TransactionType.ACCUMULATE) {
          calcCashaccountAmount = (calcCashaccountAmount + taxCostC + transactionCostC + accruedInterestC) * -1.0;
          cashaccountAmount = cashaccountAmount != null ? Math.abs(cashaccountAmount) * -1.0 : null;
        } else if (getTransactionType() == TransactionType.FINANCE_COST) {
          // Mirrors Transaction.validateSecurityMarginCashaccountAmount: for margin instruments the finance cost
          // (units = number of days, quotation = daily cost) is the REDUCE formula negated, i.e. a cash outflow.
          boolean marginInstrument = security != null && security.isMarginInstrument();
          calcCashaccountAmount -= taxCostC + transactionCostC - (marginInstrument ? 0.0 : accruedInterestC);
          if (marginInstrument) {
            calcCashaccountAmount *= -1.0;
            cashaccountAmount = cashaccountAmount != null ? Math.abs(cashaccountAmount) * -1.0 : null;
          }
        } else {
          // For reduce and dividend
          calcCashaccountAmount -= taxCostC + transactionCostC - accruedInterestC;
          cashaccountAmount = cashaccountAmount != null ? Math.abs(cashaccountAmount) : null;
        }
        calcCashaccountAmount *= (currencyExRate != null ? this.currencyExRate : 1.0);
        calcCashaccountAmount = DataHelper.round(calcCashaccountAmount, BaseConstants.FID_STANDARD_FRACTION_DIGITS);
      }
      break;
    default:
      calcCashaccountAmount = cashaccountAmount;
    }
  }

  private void correctQuotationForDividend() {
    if (security != null && getTransactionType() == TransactionType.DIVIDEND
        && getKnownOtherFlags().contains(ImportKnownOtherFlags.CAN_BOND_QUOTATION_CORRECTION)
        && !getKnownOtherFlags().contains(ImportKnownOtherFlags.USED_BOND_QUOTATION_CORRECTION)) {
      Double df = security.getSecurityTransImportDistributionFrequency();
      if (df != null) {
        quotation /= df;
        addKnowOtherFlags(ImportKnownOtherFlags.USED_BOND_QUOTATION_CORRECTION);
      }
    }
  }

  public void calcDiffCashaccountAmountWhenPossible() {
    if ((importTransactionPosFailedList == null || importTransactionPosFailedList.isEmpty())
        && cashaccountAmount != null) {
      if (calcDiffCashaccountAmount() != 0.0
          && getKnownOtherFlags().contains(ImportKnownOtherFlags.CAN_BASE_CURRENCY_MAYBE_INVERSE)
          && currencyExRate != null) {
        double oldCurrencyExRate = currencyExRate;
        currencyExRate = 1 / currencyExRate;
        if (calcDiffCashaccountAmount() != 0.0) {
          currencyExRate = oldCurrencyExRate;
          calcDiffCashaccountAmount();
        }
      }
    }
  }

  private double calcDiffCashaccountAmount() {
    calcCashaccountAmount();
    diffCashaccountAmount = calcCashaccountAmount
        - DataHelper.round(cashaccountAmount, BaseConstants.FID_STANDARD_FRACTION_DIGITS);
    return diffCashaccountAmount;
  }

  public double getCalcCashaccountAmount() {
    return calcCashaccountAmount;
  }

  public Map<String, Double> getCalcRoundingMap() {
    return calcRoundingMap;
  }

  public void setCalcRoundingMap(Map<String, Double> calcRoundingMap) {
    this.calcRoundingMap = calcRoundingMap;
  }

  /**
   * Resolves the accepted rounding tolerance for this position's cash-account currency from the template configuration
   * map carried over during a single import run. A per-currency override takes precedence over the configured default.
   * This is the source for the persisted {@link #calcRoundingStep}.
   *
   * @return the accepted rounding tolerance, or null if the template configured none for this currency
   */
  public Double resolveConfiguredRoundingStep() {
    if (calcRoundingMap == null || calcRoundingMap.isEmpty()) {
      return null;
    }
    Double step = currencyAccount == null ? null : calcRoundingMap.get(currencyAccount.toUpperCase());
    return step != null ? step : calcRoundingMap.get(TemplateConfiguration.CALC_ROUNDING_DEFAULT_KEY);
  }

  public Map<String, Integer> getQuotationDecimalsMap() {
    return quotationDecimalsMap;
  }

  public void setQuotationDecimalsMap(Map<String, Integer> quotationDecimalsMap) {
    this.quotationDecimalsMap = quotationDecimalsMap;
  }

  /**
   * Resolves the number of decimal places to which the document rounds the quotation, from the template configuration
   * carried over during a single import run. The quotation is expressed in the instrument currency, or in the cash
   * account currency when the document names none, and a per-currency override of that currency takes precedence over
   * the configured default.
   *
   * @return the decimal places of the printed quotation, or null if the template configured none for this currency
   */
  public Integer resolveQuotationDecimals() {
    if (quotationDecimalsMap == null || quotationDecimalsMap.isEmpty()) {
      return null;
    }
    String currency = currencySecurity != null ? currencySecurity : currencyAccount;
    Integer decimals = currency == null ? null : quotationDecimalsMap.get(currency.toUpperCase());
    return decimals != null ? decimals : quotationDecimalsMap.get(TemplateConfiguration.CALC_ROUNDING_DEFAULT_KEY);
  }

  /**
   * Replaces a quotation that the document prints rounded with the exact one calculated back from the total amount.
   * Some platforms print the dividend per unit with two decimal places only, e.g. 0.04 for a true 0.0388, so that units
   * times quotation never reconciles with the booked amount. The calculated quotation is only accepted when it rounds
   * to the printed one, i.e. it lies within half a unit of the last printed decimal place; with two decimal places 0.04
   * accepts values from 0.035 to 0.045. Anything outside that interval indicates an inconsistent document or a wrongly
   * extracted field and is rejected.
   *
   * @param decimals number of decimal places to which the document rounds the quotation
   * @return false if a calculated quotation exists but lies outside the rounding interval of the printed one, in which
   *         case the quotation remains unchanged; true otherwise
   */
  public boolean replaceRoundedQuotation(int decimals) {
    Double calculated = reverseCalculateQuotation();
    if (calculated == null) {
      return true;
    }
    double halfStep = 0.5 / Math.pow(10, decimals);
    if (calculated <= 0 || Math.abs(calculated - quotation) > halfStep + QUOTATION_ROUNDING_EPSILON) {
      return false;
    }
    quotation = DataHelper.round(calculated, BaseConstants.FID_MAX_FRACTION_DIGITS);
    calcDiffCashaccountAmountWhenPossible();
    return true;
  }

  /**
   * Calculates the quotation back from the total amount by inverting the formula of {@link #calcCashaccountAmount()}:
   * the total amount is converted into the instrument currency, then taxes, transaction costs and accrued interest are
   * added back for a sale or a dividend and subtracted for a purchase.
   *
   * @return the calculated quotation, or null if the position does not reconcile only by its quotation: it is no buy,
   *         sell or dividend, a value is missing, it already reconciles, its quotation is corrected by the bond
   *         frequency, or its amounts are in different currencies without an exchange rate
   */
  public Double reverseCalculateQuotation() {
    if (!canReverseCalculateQuotation() || calcDiffCashaccountAmount() == 0.0) {
      return null;
    }
    double rate = currencyExRate != null ? currencyExRate : 1.0;
    double costs = getTaxCostEx() + getTransactionCostEx();
    double accruedInterestC = accruedInterest != null ? accruedInterest : 0;
    double amount = Math.abs(cashaccountAmount) / rate;
    double gross = getTransactionType() == TransactionType.ACCUMULATE ? amount - costs - accruedInterestC
        : amount + costs - accruedInterestC;
    return gross / units;
  }

  private boolean canReverseCalculateQuotation() {
    TransactionType transactionType = getTransactionType();
    return (transactionType == TransactionType.ACCUMULATE || transactionType == TransactionType.REDUCE
        || transactionType == TransactionType.DIVIDEND) && units != null && units != 0.0 && quotation != null
        && cashaccountAmount != null
        && (importTransactionPosFailedList == null || importTransactionPosFailedList.isEmpty())
        && !getKnownOtherFlags().contains(ImportKnownOtherFlags.CAN_BOND_QUOTATION_CORRECTION)
        && (currencyExRate != null || currencySecurity == null || currencySecurity.equals(currencyAccount));
  }

  public Double getCalcRoundingStep() {
    return calcRoundingStep;
  }

  public void setCalcRoundingStep(Double calcRoundingStep) {
    this.calcRoundingStep = calcRoundingStep;
  }

  @Override
  public int compareTo(ImportTransactionPos importTransactionPos1) {
    return this.transactionTime.compareTo(importTransactionPos1.getTransactionTime());
  }

  @Override
  public String toString() {
    return "ImportTransactionPos [idTransactionPos=" + idTransactionPos + ", idTenant=" + idTenant
        + ", idTransactionHead=" + idTransactionHead + ", transactionType=" + transactionType + ", transactionTypeImp="
        + transactionTypeImp + ", transactionTime=" + transactionTime + ", cashaccount=" + cashaccount
        + ", currencyAccount=" + currencyAccount + ", cashAccountImp=" + cashAccountImp + ", currencyExRate="
        + currencyExRate + ", currencySecurity=" + currencySecurity + ", isin=" + isin + ", symbolImp=" + symbolImp
        + ", securityNameImp=" + securityNameImp + ", security=" + security + ", units=" + units + ", quotation="
        + quotation + ", taxCost=" + taxCost + ", transactionCost=" + transactionCost + ", cashaccountAmount="
        + cashaccountAmount + ", accruedInterest=" + accruedInterest + ", field1StringImp=" + field1StringImp
        + ", idTransaction=" + idTransaction + ", idTransactionImportTemplate=" + idTransactionImportTemplate
        + ", idFilePart=" + idFilePart + ", fileNameOriginal=" + fileNameOriginal + ", importTransactionPosFailedList="
        + importTransactionPosFailedList + ", calcCashaccountAmount=" + calcCashaccountAmount
        + ", calcCashaccountAmount=" + diffCashaccountAmount + "]";
  }

}
