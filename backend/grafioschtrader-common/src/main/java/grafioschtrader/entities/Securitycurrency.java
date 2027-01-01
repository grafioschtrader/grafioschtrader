/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package grafioschtrader.entities;

import static jakarta.persistence.InheritanceType.JOINED;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;

import grafiosch.BaseConstants;
import grafiosch.common.DataHelper;
import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.entities.Auditable;
import grafiosch.validation.WebUrl;
import grafioschtrader.common.DataBusinessHelper;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Basic;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.DiscriminatorColumn;
import jakarta.persistence.DiscriminatorType;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Inheritance;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.validation.constraints.Size;

/**
 * It is not mapped to transaction, because the right way goes from security account -> Transaction -> Security.
 */
@Entity
@Table(name = Securitycurrency.TABNAME)
@Inheritance(strategy = JOINED)
@DiscriminatorColumn(name = "dtype", discriminatorType = DiscriminatorType.STRING)
public abstract class Securitycurrency<S> extends Auditable implements Serializable {

  public static final String TABNAME = "securitycurrency";

  private static final long serialVersionUID = 1L;

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Basic(optional = false)
  @Column(name = "id_securitycurrency")
  protected Integer idSecuritycurrency;

  @Schema(description = "This is the reference to the corresponding connector of the historical price data.")
  @Column(name = "id_connector_history")
  @PropertyAlwaysUpdatable
  protected String idConnectorHistory;

  @Schema(description = "This is a comment on the instrument that any user can view.")
  @Column(name = "note")
  @Size(max = BaseConstants.FID_MAX_LETTERS)
  @PropertyAlwaysUpdatable
  protected String note;

  @Schema(description = "All historical price data was loaded for the last time on this date.")
  @Basic(optional = false)
  @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = BaseConstants.STANDARD_DATE_TIME_FORMAT)
  @Column(name = "full_load_timestamp")
  protected LocalDateTime fullLoadTimestamp;

  @Schema(description = "This is the reference to the corresponding connector of the intraday price data.")
  @Column(name = "id_connector_intra")
  @PropertyAlwaysUpdatable
  protected String idConnectorIntra;

  @Schema(description = "Retry counter of failed attempts to download historical price data from the data source.")
  @Column(name = "retry_history_load")
  @PropertyAlwaysUpdatable
  protected Short retryHistoryLoad = 0;

  /** Number of pauses of {@code gt.history.retry.pauses} that have been started since the retry limit was reached. */
  @JsonIgnore
  @Column(name = "history_pause_step")
  protected Short historyPauseStep = 0;

  /**
   * Day from which the history connector is requested again. Null while no pause is running, that is before the retry
   * limit is reached or after the last pause has been used up. Only meaningful while the retry limit is reached.
   */
  @JsonIgnore
  @Column(name = "history_next_attempt")
  protected LocalDate historyNextAttempt;

  @Schema(description = "Repeat counter of failed attempts to download intraday price data from the data source.")
  @Column(name = "retry_intra_load")
  @PropertyAlwaysUpdatable
  protected Short retryIntraLoad = 0;

  @Schema(title = """
      The URL with access to the historical data differs for each security.
      Therefore, depending on the data source, additional information must be provided for the creation of the URL.""")
  @Column(name = "url_history_extend")
  @Size(min = 1, max = 254)
  @PropertyAlwaysUpdatable
  private String urlHistoryExtend;

  @Schema(title = """
      The URL with access to the intraday data differs for each security.
      Therefore, depending on the data source, additional information must be provided for the creation of the URL.""")
  @Column(name = "url_intra_extend")
  @Size(min = 1, max = 254)
  @PropertyAlwaysUpdatable
  private String urlIntraExtend;

  @Schema(description = "Link to trading exchange, probably not needed for currency pairs. But possibly for cryptocurrency pairs.")
  @Column(name = "stockexchange_link")
  @PropertyAlwaysUpdatable
  @Size(max = BaseConstants.FIELD_SIZE_MAX_G_WEB_URL)
  @WebUrl
  protected String stockexchangeLink;

  // @Max(value=?) @Min(value=?)//if you know range of your decimal fields
  // consider using these annotations to enforce
  // field validation
  @Schema(description = "Last closing price of the previous trading day. But can also be on the “after hours” price.")
  @Column(name = "s_prev_close")
  protected Double sPrevClose;

  @Schema(title = """
      The percentage daily change in shares is usually calculated on the basis
      of the last closing price of the previous trading day. However, it can also
      be based on the after-hours price or the opening price.""")
  @Column(name = "s_change_percentage")
  protected Double sChangePercentage;

  @Schema(description = "Time of the last intraday price update")
  @Basic(optional = false)
  @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = BaseConstants.STANDARD_DATE_TIME_FORMAT)
  @Column(name = "s_timestamp")
  // @NotNull
  protected LocalDateTime sTimestamp;

  /** UTC valuation time supplied by a feed. The polling interval remains tied to sTimestamp. */
  @Column(name = "s_quote_time")
  @JsonIgnore
  private LocalDateTime sQuoteTime;

  @Schema(description = "Opening price for the last or current trading day")
  @Column(name = "s_open")
  protected Double sOpen;

  @Schema(description = "The most current price - possibly with after hour trade.")
  @Column(name = "s_last")
  protected Double sLast;

  @Schema(description = "Lowest price for the last or current trading day.")
  @Column(name = "s_low")
  protected Double sLow;

  @Schema(description = "Higest price for the last or current trading day.")
  @Column(name = "s_high")
  protected Double sHigh;

  @Schema(description = """
      Number of fraction digits the intraday prices of this instrument are rounded to in this response. Set by the
      backend only for index levels, which follow the precision of their currency; null when the prices keep their
      full precision. The stored prices are never rounded.""", accessMode = Schema.AccessMode.READ_ONLY)
  @JsonProperty(access = JsonProperty.Access.READ_ONLY)
  @Transient
  private Integer priceFractionDigits;

  @JsonIgnore
  @JoinColumn(name = "id_securitycurrency")
  @OneToMany(cascade = CascadeType.ALL, fetch = FetchType.LAZY)
  @OrderBy("date ASC")
  protected List<Historyquote> historyquoteList;

  @Schema(description = "Receive intraday prices for this instrument via GTNet.")
  @Column(name = "gt_net_lastprice_recv")
  @PropertyAlwaysUpdatable
  private boolean gtNetLastpriceRecv = false;

  @Schema(description = "Receive historical price data for this instrument via GTNet.")
  @Column(name = "gt_net_historical_recv")
  @PropertyAlwaysUpdatable
  private boolean gtNetHistoricalRecv = false;

  @Schema(description = "Share intraday prices of this instrument via GTNet.")
  @Column(name = "gt_net_lastprice_send")
  @PropertyAlwaysUpdatable
  private boolean gtNetLastpriceSend = false;

  @Schema(description = "Share historical price data of this instrument via GTNet.")
  @Column(name = "gt_net_historical_send")
  @PropertyAlwaysUpdatable
  private boolean gtNetHistoricalSend = false;

  @Schema(description = "Timestamp when GTNet exchange settings were last modified.")
  @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = BaseConstants.STANDARD_DATE_TIME_FORMAT)
  @Column(name = "gt_net_last_modified_time")
  private LocalDateTime gtNetLastModifiedTime;

  /** Initializes required UTC instants even when an instrument has no price or GTNet update yet. */
  @PrePersist
  protected void initializeTimestamps() {
    LocalDateTime now = LocalDateTime.now();
    if (sTimestamp == null) {
      sTimestamp = now;
    }
    if (gtNetLastModifiedTime == null) {
      gtNetLastModifiedTime = now;
    }
  }

  public abstract String getName();

  @JsonIgnore
  public abstract boolean expectVolume();

  public Securitycurrency() {
  }

  public Securitycurrency(Integer idSecuritycurrency) {
    this.idSecuritycurrency = idSecuritycurrency;
  }

  public Securitycurrency(Integer idSecuritycurrency, LocalDateTime sTimestamp) {
    this.idSecuritycurrency = idSecuritycurrency;
    this.sTimestamp = sTimestamp;
  }

  @JsonIgnore
  @Override
  public Integer getId() {
    return idSecuritycurrency;
  }

  public Integer getIdSecuritycurrency() {
    return idSecuritycurrency;
  }

  public void setIdSecuritycurrency(Integer idSecuritycurrency) {
    this.idSecuritycurrency = idSecuritycurrency;
  }

  public String getIdConnectorHistory() {
    return idConnectorHistory;
  }

  public void setIdConnectorHistory(String idConnectorHistory) {
    this.idConnectorHistory = blankToNull(idConnectorHistory);
  }

  public String getNote() {
    return note;
  }

  public void setNote(String note) {
    this.note = note;
  }

  public String getIdConnectorIntra() {
    return idConnectorIntra;
  }

  public void setIdConnectorIntra(String idConnectorIntra) {
    String next = blankToNull(idConnectorIntra);
    if (!Objects.equals(this.idConnectorIntra, next)) {
      sQuoteTime = null;
    }
    this.idConnectorIntra = next;
  }

  @JsonProperty("sLow")
  public Double getSLow() {
    return roundPriceForDelivery(sLow);
  }

  public void setSLow(Double sLow) {
    this.sLow = sLow;
  }

  @JsonProperty("sHigh")
  public Double getSHigh() {
    return roundPriceForDelivery(sHigh);
  }

  public void setSHigh(Double sHigh) {
    this.sHigh = sHigh;
  }

  @JsonProperty("sOpen")
  public Double getSOpen() {
    return roundPriceForDelivery(sOpen);
  }

  public void setSOpen(Double sOpen) {
    this.sOpen = sOpen;
  }

  public Short getRetryHistoryLoad() {
    return retryHistoryLoad;
  }

  public void setRetryHistoryLoad(Short retryHistoryLoad) {
    this.retryHistoryLoad = retryHistoryLoad;
  }

  public Short getHistoryPauseStep() {
    return historyPauseStep;
  }

  public LocalDate getHistoryNextAttempt() {
    return historyNextAttempt;
  }

  /**
   * Sets the state of the pauses between further attempts of the history connector.
   *
   * @param historyPauseStep   number of pauses already started
   * @param historyNextAttempt day of the next attempt, or null when none is planned
   */
  public void setHistoryPause(Short historyPauseStep, LocalDate historyNextAttempt) {
    this.historyPauseStep = historyPauseStep;
    this.historyNextAttempt = historyNextAttempt;
  }

  public Short getRetryIntraLoad() {
    return retryIntraLoad;
  }

  public void setRetryIntraLoad(Short retryIntraLoad) {
    this.retryIntraLoad = retryIntraLoad;
  }

  public String getStockexchangeLink() {
    return stockexchangeLink;
  }

  public void setStockexchangeLink(String stockexchangeLink) {
    this.stockexchangeLink = stockexchangeLink;
  }

  @JsonProperty("sPrevClose")
  public Double getSPrevClose() {
    return roundPriceForDelivery(sPrevClose);
  }

  public void setSPrevClose(Double sPrevClose) {
    this.sPrevClose = sPrevClose;
  }

  @JsonProperty("sChangePercentage")
  public Double getSChangePercentage() {
    return sChangePercentage == null ? null : DataBusinessHelper.roundPercentage(sChangePercentage);
  }

  public LocalDateTime getFullLoadTimestamp() {
    return fullLoadTimestamp;
  }

  public void setFullLoadTimestamp(LocalDateTime fullLoadTimestamp) {
    this.fullLoadTimestamp = fullLoadTimestamp;
  }

  public void setSChangePercentage(Double sChangePercentage) {
    this.sChangePercentage = sChangePercentage;
  }

  @JsonProperty("sTimestamp")
  public LocalDateTime getSTimestamp() {
    return sQuoteTime != null ? sQuoteTime : sTimestamp;
  }

  /** Timestamp used for throttling and restoring an unsuccessful update. */
  @JsonIgnore
  public LocalDateTime getIntradayUpdateTime() {
    return sTimestamp;
  }

  @JsonIgnore
  public LocalDateTime getSQuoteTime() {
    return sQuoteTime;
  }

  /** A replacement price from another feed, history or GTNet carries its own timestamp. */
  public void setSTimestamp(LocalDateTime sTimestamp) {
    setIntradayTimes(sTimestamp, null);
  }

  public void setIntradayTimes(LocalDateTime updatedAt, LocalDateTime quotedAt) {
    this.sTimestamp = updatedAt;
    this.sQuoteTime = quotedAt;
  }

  @JsonProperty("sLast")
  public Double getSLast() {
    return roundPriceForDelivery(sLast);
  }

  public void setSLast(Double sLast) {
    this.sLast = sLast;
  }

  public Integer getPriceFractionDigits() {
    return priceFractionDigits;
  }

  /**
   * Makes the intraday prices of this instance come out rounded to the given number of fraction digits. Meant to be
   * called at the REST boundary as the very last step, after every calculation that uses the prices, because the price
   * getters return rounded values from then on. Persistence is unaffected: the entity uses field access, so neither
   * dirty checking nor the stored row ever sees the rounded value.
   *
   * @param priceFractionDigits the number of fraction digits, or null to deliver full precision
   */
  public void setPriceFractionDigits(Integer priceFractionDigits) {
    this.priceFractionDigits = priceFractionDigits;
  }

  private Double roundPriceForDelivery(Double price) {
    // An if instead of a conditional expression: Double and double operands would unbox a null price
    if (price == null || priceFractionDigits == null) {
      return price;
    }
    return DataHelper.round(price, priceFractionDigits);
  }

  /*
   * public Integer getCreateUserId() { return createUserId; }
   *
   * public void setCreateUserId(Integer createUserId) { this.createUserId = createUserId; }
   */
  public List<Historyquote> getHistoryquoteList() {
    return historyquoteList;
  }

  public void setHistoryquoteList(List<Historyquote> historyquoteList) {
    this.historyquoteList = historyquoteList;
  }

  public void sortHistoryquoteASC() {
    Comparator<Historyquote> dateComprator = (h1, h2) -> h1.getDate().compareTo(h2.getDate());
    historyquoteList.sort(dateComprator);
  }

  public String getUrlIntraExtend() {
    return urlIntraExtend;
  }

  public void setUrlIntraExtend(String urlIntraExtend) {
    String next = blankToNull(urlIntraExtend);
    if (!Objects.equals(this.urlIntraExtend, next)) {
      sQuoteTime = null;
    }
    this.urlIntraExtend = next;
  }

  public String getUrlHistoryExtend() {
    return urlHistoryExtend;
  }

  public void setUrlHistoryExtend(String urlUrlHistoryExtend) {
    this.urlHistoryExtend = blankToNull(urlUrlHistoryExtend);
  }

  /**
   * An input field the user has cleared arrives as an empty string. It means that there is no value, which the size
   * limits of the columns accept only as null.
   *
   * @param value the value of a connector id or a URL extension
   * @return the value, null when it is blank
   */
  protected static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value;
  }

  public boolean isGtNetLastpriceRecv() {
    return gtNetLastpriceRecv;
  }

  public void setGtNetLastpriceRecv(boolean gtNetLastpriceRecv) {
    this.gtNetLastpriceRecv = gtNetLastpriceRecv;
  }

  public boolean isGtNetHistoricalRecv() {
    return gtNetHistoricalRecv;
  }

  public void setGtNetHistoricalRecv(boolean gtNetHistoricalRecv) {
    this.gtNetHistoricalRecv = gtNetHistoricalRecv;
  }

  public boolean isGtNetLastpriceSend() {
    return gtNetLastpriceSend;
  }

  public void setGtNetLastpriceSend(boolean gtNetLastpriceSend) {
    this.gtNetLastpriceSend = gtNetLastpriceSend;
  }

  public boolean isGtNetHistoricalSend() {
    return gtNetHistoricalSend;
  }

  public void setGtNetHistoricalSend(boolean gtNetHistoricalSend) {
    this.gtNetHistoricalSend = gtNetHistoricalSend;
  }

  public LocalDateTime getGtNetLastModifiedTime() {
    return gtNetLastModifiedTime;
  }

  public void setGtNetLastModifiedTime(LocalDateTime gtNetLastModifiedTime) {
    this.gtNetLastModifiedTime = gtNetLastModifiedTime;
  }

  public void clearUnusedFields() {
    urlHistoryExtend = idConnectorHistory != null ? urlHistoryExtend : null;
    urlIntraExtend = idConnectorIntra != null ? urlIntraExtend : null;
  }

  public boolean isActiveForIntradayUpdate(LocalDate now) {
    return true;
  }

}
