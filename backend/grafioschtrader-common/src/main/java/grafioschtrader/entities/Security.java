/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package grafioschtrader.entities;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Locale;

import org.hibernate.annotations.Type;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;

import grafiosch.BaseConstants;
import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.common.PropertyOnlyCreation;
import grafiosch.common.PropertySelectiveUpdatableOrWhenNull;
import grafiosch.entities.AdditionalRights;
import grafiosch.entities.User;
import grafiosch.entities.projection.IUDFSupport;
import grafiosch.validation.AfterEqual;
import grafiosch.validation.DateRange;
import grafiosch.validation.WebUrl;
import grafioschtrader.GlobalConstants;
import grafioschtrader.dto.InstrumentLogoRefDto;
import grafioschtrader.entities.projection.IFormulaInSecurity;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.DistributionFrequency;
import grafioschtrader.types.FundTaxClass;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.validation.NonZeroFloatConstraint;
import grafioschtrader.validation.ValidCurrencyCode;
import grafioschtrader.validation.ValidISIN;
import io.hypersistence.utils.hibernate.type.json.JsonType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Basic;
import jakarta.persistence.Column;
import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.NamedAttributeNode;
import jakarta.persistence.NamedEntityGraph;
import jakarta.persistence.NamedStoredProcedureQuery;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Schema(description = "Contains the characteristics of a security that may be traded")
@Entity
@Table(name = Security.TABNAME)
@DiscriminatorValue("S")
@DateRange(start = "activeFromDate", end = "activeToDate")
@NamedStoredProcedureQuery(name = "Security.deleteUpdateHistoryQuality", procedureName = "deleteUpdateHistoryQuality ")
@NamedEntityGraph(name = "graph.security.historyquote", attributeNodes = { @NamedAttributeNode("historyquoteList"),
    @NamedAttributeNode("assetClass"), @NamedAttributeNode("stockexchange") })
public class Security extends Securitycurrency<Security>
    implements Serializable, IFormulaInSecurity, IUDFSupport, AdditionalRights {

  public static final String TABNAME = "security";

  @Column(name = "issuer_country")
  @PropertyAlwaysUpdatable
  @grafioschtrader.validation.ValidTaxCountryCode
  private String issuerCountry;

  public String getIssuerCountry() {
    return issuerCountry;
  }

  public void setIssuerCountry(String issuerCountry) {
    this.issuerCountry = issuerCountry == null || issuerCountry.isBlank() ? null
        : issuerCountry.trim().toUpperCase(Locale.ROOT);
  }

  @Schema(description = "Optional simulation-only assumptions. Bond terms describe regular fixed-rate coupons.")
  @Type(JsonType.class)
  @Column(name = "simulation_metadata", columnDefinition = "json")
  @PropertyAlwaysUpdatable
  @Valid
  private SecuritySimulationMetadata simulationMetadata;

  public SecuritySimulationMetadata getSimulationMetadata() {
    return simulationMetadata;
  }

  public void setSimulationMetadata(SecuritySimulationMetadata simulationMetadata) {
    this.simulationMetadata = simulationMetadata;
  }

  public static final String SPLIT_ARRAY = "splitPropose";
  public static final String HISTORYQUOTE_PERIOD_ARRAY = "hpPropose";

  private static final long serialVersionUID = 1L;

  @Schema(description = "Currency of security, ISO 4217")
  @ValidCurrencyCode
  @Column(name = "currency")
  @PropertySelectiveUpdatableOrWhenNull
  private String currency;

  @Schema(description = "International Securities Identification Number, ISO 6166")
  @ValidISIN
  @Column(name = "isin")
  @PropertySelectiveUpdatableOrWhenNull
  private String isin;

  @Schema(description = "Public traded security has a ticker symbol which is a unique abbreviation")
  @Column(name = "ticker_symbol")
  @PropertyAlwaysUpdatable
  @Size(max = GlobalConstants.FIELD_SIZE_MAX_Security_Ticker_Symbol)
  private String tickerSymbol;

  @Schema(description = "The traded volume within one day. Adjusted accordingly throughout the day")
  @Column(name = "s_volume")
  private Long sVolume;

  @Schema(description = "Name of the instrument, this is not unique")
  @Basic(optional = false)
  @NotNull
  @Size(min = 2, max = 80)
  @PropertyAlwaysUpdatable
  private String name;

  @Schema(description = "Reference to the asset class")
  @JoinColumn(name = "id_asset_class", referencedColumnName = "id_asset_class")
  @ManyToOne(optional = false, fetch = FetchType.EAGER)
  @PropertyAlwaysUpdatable
  private Assetclass assetClass;

  @Schema(description = """
      For bonds it is the smallest tradable unit and for fixed-term deposits it is the price.
      Is currently not validated for purchases and sales.
      As an insolvent creditor may choose other denominations for partial or full repayment.""")
  @Column(name = "denomination")
  @PropertyAlwaysUpdatable
  private Integer denomination;

  @Schema(description = "Reference to the stock exchange.")
  @JoinColumn(name = "id_stockexchange", referencedColumnName = "id_stockexchange")
  @ManyToOne(optional = false, fetch = FetchType.EAGER)
  @PropertyAlwaysUpdatable
  @NotNull
  private Stockexchange stockexchange;

  @Schema(description = "HTML link to the product description")
  @Column(name = "product_link")
  @WebUrl
  @Size(max = BaseConstants.FIELD_SIZE_MAX_G_WEB_URL)
  @PropertyAlwaysUpdatable
  private String productLink;

  @Schema(description = "A security has a life span. This is defined with two dates. This is the date for trading from.")
  @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = BaseConstants.STANDARD_DATE_FORMAT)
  @Column(name = "active_from_date")
  @PropertyAlwaysUpdatable
  @NotNull
  @AfterEqual(value = GlobalConstants.OLDEST_TRADING_DAY, format = BaseConstants.STANDARD_DATE_FORMAT)
  private LocalDate activeFromDate;

  @Schema(description = "A security has a life span. This is defined with two dates. This is the date for delisting, due date, etc.")
  @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = BaseConstants.STANDARD_DATE_FORMAT)
  @Column(name = "active_to_date")
  @PropertyAlwaysUpdatable
  @NotNull
  @AfterEqual(value = GlobalConstants.OLDEST_TRADING_DAY, format = BaseConstants.STANDARD_DATE_FORMAT)
  private LocalDate activeToDate;

  @Schema(description = """
      Some security pays dividend or interest in a certain frequency.
      It is used for transaction import of bonds to check interest amount against coupon rate""")
  @Column(name = "dist_frequency")
  @PropertyAlwaysUpdatable
  private byte distributionFrequency;

  @Schema(description = """
      The class of an investment fund for the German Investmentsteuergesetz, which decides the partial exemption of
      its income for a private investor. It follows from the investment conditions of the fund. Only an ETF, a mutual
      fund or a pension fund can have one, null means not classified.""")
  @Column(name = "fund_tax_class")
  @PropertyAlwaysUpdatable
  private Byte fundTaxClass;

  @Schema(description = "Optional explicit reference to a shared instrument_logo entry; null uses automatic resolution")
  @Column(name = "id_instrument_logo")
  @PropertyAlwaysUpdatable
  private Integer idInstrumentLogo;

  @Schema(description = """
      Certain instruments are short and may still be leveraged, this is mapped with this.
      Used, for example, to correctly calculate the equity ratio for the portfolio.""")
  @Column(name = "leverage_factor")
  @PropertyAlwaysUpdatable
  @DecimalMin("-9.99")
  @DecimalMax("9.99")
  @NonZeroFloatConstraint
  private float leverageFactor;

  @Schema(description = "Contains Id of tenant if it is a private security which belongs to this tenant")
  @Column(name = "id_tenant_private")
  @PropertyOnlyCreation
  private Integer idTenantPrivate;

  @Schema(description = "Used for derived security, which depends on other security")
  @Size(min = 1, max = 255)
  @Column(name = "formula_prices")
  @PropertyAlwaysUpdatable
  private String formulaPrices;

  @Schema(description = """
      A derived instrument refers in minimum to another instrument.
      The ID of this instrument is held here.""")
  @Column(name = "id_link_securitycurrency")
  @PropertyAlwaysUpdatable
  private Integer idLinkSecuritycurrency;

  @Schema(description = "This is the reference to the corresponding connector of the dividend data.")
  @Column(name = "id_connector_dividend")
  @PropertyAlwaysUpdatable
  protected String idConnectorDividend;

  @Schema(title = """
      The URL with access to the dividend data differs for each security.
      Therefore, depending on the data source, additional information must be provided for the creation of the URL.""")
  @Column(name = "url_dividend_extend")
  @Size(min = 1, max = 254)
  @PropertyAlwaysUpdatable
  private String urlDividendExtend;

  @Schema(description = "Currency of the dividend when different of the security currency, ISO 4217")
  @ValidCurrencyCode(optional = true)
  @PropertyAlwaysUpdatable
  @Column(name = "dividend_currency")
  private String dividendCurrency;

  @Schema(description = "Repetition counter of failed attempts to download the dividends from the data source.")
  @Column(name = "retry_dividend_load")
  @PropertyAlwaysUpdatable
  private Short retryDividendLoad = 0;

  @Schema(description = "This is the reference to the corresponding connector of the split data.")
  @Column(name = "id_connector_split")
  @PropertyAlwaysUpdatable
  protected String idConnectorSplit;

  @Schema(title = """
      The URL with access to the split data differs for each security.
      Therefore, depending on the data source, additional information must be provided for the creation of the URL.""")
  @Column(name = "url_split_extend ")
  @Size(min = 1, max = 254)
  @PropertyAlwaysUpdatable
  private String urlSplitExtend;

  @Schema(description = "Retry counter of failed attempts to download splits from the data source.")
  @Column(name = "retry_split_load")
  @PropertyAlwaysUpdatable
  private Short retrySplitLoad = 0;

  @Schema(description = """
      If new dividends are contacted using the PULL procedure, this should be suspended until this date.
      This prevents the data provider from being contacted too frequently.""")
  @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = BaseConstants.STANDARD_DATE_TIME_FORMAT)
  @Column(name = "div_earliest_next_check")
  private LocalDateTime dividendEarliestNextCheck;

  @Schema(description = """
      A derived instrument can refer to more than one instrument.
      These others will be included here.""")
  @Transient
  @PropertyAlwaysUpdatable
  private SecurityDerivedLink securityDerivedLinks[];

  @Schema(description = "User proposal change for splits")
  @Transient
  private Securitysplit[] splitPropose;

  @Schema(description = "User proposal change for history quotes period")
  @Transient
  private HistoryquotePeriod[] hpPropose;

  @Schema(description = "Price for history quote period")
  @Transient
  private Double price;

  @Schema(description = "Backend-resolved company or issuer logo metadata for display")
  @Transient
  @JsonProperty(access = JsonProperty.Access.READ_ONLY)
  private InstrumentLogoRefDto resolvedLogo;

  public Security() {
    super();
  }

  public Security(String name, String currency, Assetclass assetClass, Stockexchange stockexchange,
      LocalDate activeFromDate, LocalDate activeToDate, DistributionFrequency distributionFrequency,
      String tickerSymbol, String isin) {
    this.name = name;
    this.currency = currency;
    this.assetClass = assetClass;
    this.stockexchange = stockexchange;
    this.activeFromDate = activeFromDate;
    this.activeToDate = activeToDate;
    this.distributionFrequency = (distributionFrequency != null ? distributionFrequency : DistributionFrequency.DF_NONE)
        .getValue();
    this.tickerSymbol = tickerSymbol;
    this.isin = isin;
  }

  public String getCurrency() {
    return currency;
  }

  /**
   * Sets the security currency normalized to the upper-case ISO 4217 code. The currency validator accepts codes
   * case-insensitively, so without this normalization a value like "GBp" could be persisted and would bypass the
   * case-sensitive minor-unit divider check of the price connectors.
   */
  public void setCurrency(String currency) {
    this.currency = currency == null ? null : currency.trim().toUpperCase(Locale.ROOT);
  }

  public String getIsin() {
    return isin;
  }

  public void setIsin(String isin) {
    this.isin = isin;
  }

  public String getTickerSymbol() {
    return tickerSymbol;
  }

  public void setTickerSymbol(String tickerSymbol) {
    this.tickerSymbol = tickerSymbol;
  }

  @JsonProperty("sVolume")
  public Long getSVolume() {
    return sVolume;
  }

  public void setSVolume(Long sVolume) {
    this.sVolume = sVolume;
  }

  @Override
  public String getName() {
    return name;
  }

  public void setName(String name) {
    this.name = name;
  }

  public Assetclass getAssetClass() {
    return assetClass;
  }

  public void setAssetClass(Assetclass assetClass) {
    this.assetClass = assetClass;
  }

  public Stockexchange getStockexchange() {
    return stockexchange;
  }

  public void setStockexchange(Stockexchange stockexchange) {
    this.stockexchange = stockexchange;
  }

  public LocalDate getActiveFromDate() {
    return activeFromDate;
  }

  public void setActiveFromDate(LocalDate activeFromDate) {
    this.activeFromDate = activeFromDate;
  }

  public LocalDate getActiveToDate() {
    return activeToDate;
  }

  public void setActiveToDate(LocalDate activeToDate) {
    this.activeToDate = activeToDate;
  }

  public DistributionFrequency getDistributionFrequency() {
    return DistributionFrequency.getDistributionFrequency(distributionFrequency);
  }

  public void setDistributionFrequency(DistributionFrequency distributionFrequency) {
    this.distributionFrequency = (distributionFrequency != null ? distributionFrequency : DistributionFrequency.DF_NONE)
        .getValue();
  }

  public FundTaxClass getFundTaxClass() {
    return fundTaxClass == null ? null : FundTaxClass.getFundTaxClassByValue(fundTaxClass);
  }

  public void setFundTaxClass(FundTaxClass fundTaxClass) {
    this.fundTaxClass = fundTaxClass == null ? null : fundTaxClass.getValue();
  }

  public float getLeverageFactor() {
    return leverageFactor;
  }

  public void setLeverageFactor(float leverageFactor) {
    this.leverageFactor = leverageFactor;
  }

  public String getProductLink() {
    return productLink;
  }

  public Integer getDenomination() {
    return denomination;
  }

  public void setDenomination(Integer denomination) {
    this.denomination = denomination;
  }

  public void setProductLink(String productLink) {
    this.productLink = productLink;
  }

  public Integer getIdTenantPrivate() {
    return idTenantPrivate;
  }

  public void setIdTenantPrivate(Integer idTenantPrivate) {
    this.idTenantPrivate = idTenantPrivate;
  }

  public Securitysplit[] getSplitPropose() {
    return splitPropose;
  }

  public void setSplitPropose(Securitysplit[] splitPropose) {
    this.splitPropose = splitPropose;
  }

  public HistoryquotePeriod[] getHpPropose() {
    return hpPropose;
  }

  public void setHpPropose(HistoryquotePeriod[] hpPropose) {
    this.hpPropose = hpPropose;
  }

  public Double getPrice() {
    return price;
  }

  public void setPrice(Double price) {
    this.price = price;
  }

  @Override
  public String getFormulaPrices() {
    return formulaPrices;
  }

  public void setFormulaPrices(String formulaPrices) {
    this.formulaPrices = formulaPrices;
  }

  @Override
  public boolean isCalculatedPrice() {
    return formulaPrices != null;
  }

  @JsonIgnore
  public boolean isStockAndDirectInvestment() {
    return getAssetClass().getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.DIRECT_INVESTMENT
        && getAssetClass().getCategoryType() == AssetclassType.EQUITIES;
  }

  @JsonIgnore
  public boolean isBondDirectInvestment() {
    return (getAssetClass().getCategoryType() == AssetclassType.FIXED_INCOME
        || getAssetClass().getCategoryType() == AssetclassType.CONVERTIBLE_BOND)
        && getAssetClass().getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.DIRECT_INVESTMENT;
  }

  /**
   * Whether a direct bond lacks the coupon rate a simulation needs to pay its interest. A simulation refuses to run
   * with such a bond, since it would otherwise earn nothing. A coupon rate of zero is a valid zero-coupon bond.
   */
  @JsonIgnore
  public boolean isSimulationCouponRateMissing() {
    return getAssetClass() != null && isBondDirectInvestment() && (simulationMetadata == null
        || simulationMetadata.getBondTerms() == null || simulationMetadata.getBondTerms().getCouponRate() == null);
  }

  @JsonIgnore
  public boolean isIssuerBearingInstrument() {
    if (getAssetClass() == null || getAssetClass().getSpecialInvestmentInstrument() == null) {
      return false;
    }
    return switch (getAssetClass().getSpecialInvestmentInstrument()) {
    case CFD, FOREX, NON_INVESTABLE_INDICES -> false;
    default -> true;
    };
  }

  @JsonIgnore
  public boolean isMarginInstrument() {
    return getAssetClass().getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.CFD
        || getAssetClass().getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.FOREX;
  }

  /** Whether a simulation must liquidate this instrument and exclude it from subsequent orders. */
  @Transient
  @Schema(description = "CFD, Forex and securities whose leverage factor differs from one are excluded from simulation trading", accessMode = Schema.AccessMode.READ_ONLY)
  @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
  public boolean isSimulationTradingExcluded() {
    return simulationTradingExcluded(getAssetClass() == null ? null : getAssetClass().getSpecialInvestmentInstrument(),
        leverageFactor);
  }

  /** Shared rule for current securities and frozen replay inputs; inverse instruments are excluded as well. */
  public static boolean simulationTradingExcluded(SpecialInvestmentInstruments instrument, double leverage) {
    return instrument == SpecialInvestmentInstruments.CFD || instrument == SpecialInvestmentInstruments.FOREX
        || leverage != 1;
  }

  @JsonIgnore
  public boolean isDerivedInstrument() {
    return idLinkSecuritycurrency != null;
  }

  @Override
  public Integer getIdLinkSecuritycurrency() {
    return idLinkSecuritycurrency;
  }

  public void setIdLinkSecuritycurrency(Integer idLinkSecuritycurrency) {
    this.idLinkSecuritycurrency = idLinkSecuritycurrency;
  }

  public SecurityDerivedLink[] getSecurityDerivedLinks() {
    return securityDerivedLinks;
  }

  public void setSecurityDerivedLinks(SecurityDerivedLink[] securityDerivedLinks) {
    this.securityDerivedLinks = securityDerivedLinks;
  }

  public String getIdConnectorDividend() {
    return idConnectorDividend;
  }

  public void setIdConnectorDividend(String idConnectorDividend) {
    this.idConnectorDividend = blankToNull(idConnectorDividend);
  }

  public String getUrlDividendExtend() {
    return urlDividendExtend;
  }

  public void setUrlDividendExtend(String urlDividendExtend) {
    this.urlDividendExtend = blankToNull(urlDividendExtend);
  }

  public String getDividendCurrency() {
    return dividendCurrency;
  }

  public void setDividendCurrency(String dividendCurrency) {
    this.dividendCurrency = dividendCurrency;
  }

  public Short getRetryDividendLoad() {
    return retryDividendLoad;
  }

  public void setRetryDividendLoad(Short retryDividendLoad) {
    this.retryDividendLoad = retryDividendLoad;
  }

  public String getIdConnectorSplit() {
    return idConnectorSplit;
  }

  public void setIdConnectorSplit(String idConnectorSplit) {
    this.idConnectorSplit = blankToNull(idConnectorSplit);
  }

  public String getUrlSplitExtend() {
    return urlSplitExtend;
  }

  public void setUrlSplitExtend(String urlSplitExtend) {
    this.urlSplitExtend = blankToNull(urlSplitExtend);
  }

  public Short getRetrySplitLoad() {
    return retrySplitLoad;
  }

  public void setRetrySplitLoad(Short retrySplitLoad) {
    this.retrySplitLoad = retrySplitLoad;
  }

  public LocalDateTime getDividendEarliestNextCheck() {
    return dividendEarliestNextCheck;
  }

  public void setDividendEarliestNextCheck(LocalDateTime dividendEarliestNextCheck) {
    this.dividendEarliestNextCheck = dividendEarliestNextCheck;
  }

  @Override
  public boolean isActiveForIntradayUpdate(LocalDate now) {
    return !now.isAfter(getActiveToDate());
  }

  @JsonIgnore
  public boolean canHaveDividendConnector() {
    return distributionFrequency != DistributionFrequency.DF_NONE.getValue() && isDividendCapableInstrument();
  }

  /**
   * Tells whether the dividends are loaded with a connector that has not used up its attempts. One that answers without
   * any dividend works.
   *
   * @param maxRetry number of failed attempts after which a connector is not used any more, 0 for never
   * @return true when a dividend connector is set and still used
   */
  public boolean hasWorkingDividendConnector(short maxRetry) {
    return idConnectorDividend != null && (maxRetry <= 0 || retryDividendLoad < maxRetry);
  }

  /**
   * Tells whether the kind of instrument can pay a dividend at all, judged by its asset class alone. Unlike
   * {@link #canHaveDividendConnector()} the distribution frequency is deliberately ignored: a stock configured with
   * {@code DF_NONE} may still start paying later, and the dividend calendar check must report exactly that case. A
   * directly held bond, a derived instrument or a credit derivative never pays a dividend, so a calendar entry for it
   * (e.g. a bond coupon) is irrelevant.
   *
   * @return true if the instrument could receive dividends given a matching distribution frequency
   */
  @JsonIgnore
  public boolean isDividendCapableInstrument() {
    if (isDerivedInstrument()) {
      return false;
    }
    boolean canHaveDividend = this.assetClass.getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.ETF
        || this.assetClass.getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.PENSION_FUNDS
        || this.assetClass.getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.MUTUAL_FUND;
    switch (this.assetClass.getCategoryType()) {
    case EQUITIES:
    case REAL_ESTATE:
      canHaveDividend = canHaveDividend
          || this.assetClass.getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.DIRECT_INVESTMENT;
      break;
    case COMMODITIES:
      canHaveDividend = assetClass.getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.ETF;
      break;
    case CURRENCY_PAIR:
      canHaveDividend = assetClass.getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.ETF;
      break;
    case CREDIT_DERIVATIVE:
      canHaveDividend = false;
      break;
    default:
      // Do nothing
      break;
    }
    return canHaveDividend;
  }

  public void clearProperties() {
    if (this.assetClass.getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.NON_INVESTABLE_INDICES) {
      // A non-investable index pays nothing, so a distribution frequency has no meaning there
      this.distributionFrequency = DistributionFrequency.DF_NONE.getValue();
    }
    if (!this.canHaveSplitConnector()) {
      this.idConnectorSplit = null;
      this.urlSplitExtend = null;
      this.retrySplitLoad = 0;
    }
    if (!this.canHaveDividendConnector()) {
      this.idConnectorDividend = null;
      this.urlDividendExtend = null;
      this.retryDividendLoad = 0;
    }
    if (this.stockexchange.isNoMarketValue() || leverageFactor == 0f) {
      this.leverageFactor = 1;
    }
    if (!isBondDirectInvestment()) {
      simulationMetadata = null;
    }
    if (!isIssuerBearingInstrument()) {
      issuerCountry = null;
    }
  }

  @Override
  public void clearUnusedFields() {
    super.clearUnusedFields();
    if (isMarginInstrument()) {
      isin = null;
    }
    if (idTenantPrivate != null) {
      isin = null;
      tickerSymbol = null;
    }
  }

  @JsonIgnore
  public boolean canHaveSplitConnector() {
    return isDerivedInstrument() ? false
        : !((this.assetClass.getCategoryType() == AssetclassType.CONVERTIBLE_BOND
            || this.assetClass.getCategoryType() == AssetclassType.FIXED_INCOME)
            && this.assetClass.getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.DIRECT_INVESTMENT)
            && (this.assetClass.getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.ETF
                || this.assetClass.getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.PENSION_FUNDS
                || this.assetClass.getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.MUTUAL_FUND
                || this.assetClass.getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.CFD
                || this.assetClass.getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.DIRECT_INVESTMENT);
  }

  @JsonIgnore
  public Double getSecurityTransImportDistributionFrequency() {
    Byte frequency = null;
    if ((assetClass.getCategoryType() == AssetclassType.FIXED_INCOME
        || assetClass.getCategoryType() == AssetclassType.CONVERTIBLE_BOND)
        && assetClass.getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.DIRECT_INVESTMENT) {
      frequency = getDistributionFrequency().getDistributionFrequencyAsNumberWhenFrequency();

    }
    return frequency == null ? null : frequency.doubleValue();
  }

  @Override
  public String toString() {
    return "Security [currency=" + currency + ", isin=" + isin + ", tickerSymbol=" + tickerSymbol + ", sVolume="
        + sVolume + ", name=" + name + ", assetClass=" + assetClass + ", denomination=" + denomination
        + ", stockexchange=" + stockexchange + ", productLink=" + productLink + ", activeFromDate=" + activeFromDate
        + ", activeToDate=" + activeToDate + ", distributionFrequency=" + distributionFrequency + ", leverageFactor="
        + leverageFactor + ", idTenantPrivate=" + idTenantPrivate + ", formulaPrices=" + formulaPrices
        + ", idLinkSecuritycurrency=" + idLinkSecuritycurrency + ", securityDerivedLinks="
        + Arrays.toString(securityDerivedLinks) + ", splitPropose=" + Arrays.toString(splitPropose) + ", hpPropose="
        + Arrays.toString(hpPropose) + ", price=" + price + ", idSecuritycurrency=" + idSecuritycurrency
        + ", sPrevClose=" + sPrevClose + ", sChangePercentage=" + sChangePercentage + ", sTimestamp=" + sTimestamp
        + ", sOpen=" + sOpen + ", sLast=" + sLast + ", sLow=" + sLow + ", sHigh=" + sHigh + "]";
  }

  @Override
  public boolean expectVolume() {
    return !(isDerivedInstrument()
        || this.assetClass.getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.NON_INVESTABLE_INDICES);
  }

  @Override
  public boolean tenantHasAccess(Integer idTenant) {
    return this.idTenantPrivate == null || this.idTenantPrivate.equals(idTenant);
  }

  @Override
  public boolean hasAdditionalRights(User user) {
    return this.getIdTenantPrivate() != null && this.getIdTenantPrivate().equals(user.getIdTenant());
  }

  public Integer getIdInstrumentLogo() {
    return idInstrumentLogo;
  }

  public void setIdInstrumentLogo(Integer idInstrumentLogo) {
    this.idInstrumentLogo = idInstrumentLogo;
  }

  public InstrumentLogoRefDto getResolvedLogo() {
    return resolvedLogo;
  }

  public void setResolvedLogo(InstrumentLogoRefDto resolvedLogo) {
    this.resolvedLogo = resolvedLogo;
  }

}
