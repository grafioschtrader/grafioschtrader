package grafioschtrader.entities;

import java.time.LocalDate;
import java.time.LocalDateTime;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;

import grafiosch.BaseConstants;
import grafiosch.entities.BaseID;
import grafioschtrader.types.IsinChangePriceSource;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.validation.constraints.NotNull;

/**
 * Records a tenant's application (or reversal) of a SecurityAction ISIN change. Each tenant can apply a given
 * SecurityAction at most once; this entity tracks the resulting sell/buy transactions.
 */
@Schema(description = "Tracks a tenant's application of an ISIN change event, including the generated transactions.")
@Entity
@Table(name = SecurityActionApplication.TABNAME)
public class SecurityActionApplication extends BaseID<Integer> {

  public static final String TABNAME = "security_action_application";
  /**
   * The transactions an ISIN change moved to its successor, one row per application and transaction. It has no entity:
   * the named queries {@code Transaction.*Reassigned*} write and read it as a whole.
   */
  public static final String TABNAME_MOVE = "security_action_app_move";

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "id_security_action_app")
  private Integer idSecurityActionApp;

  @ManyToOne(fetch = FetchType.EAGER)
  @JoinColumn(name = "id_security_action", referencedColumnName = "id_security_action")
  @NotNull
  private SecurityAction securityAction;

  @JsonIgnore
  @Column(name = "id_tenant")
  @NotNull
  private Integer idTenant;

  @Schema(description = "System-created SELL transaction of an ISIN change for the old security; null for a spin-off")
  @Column(name = "id_transaction_sell")
  private Integer idTransactionSell;

  @Schema(description = "System-created BUY transaction of an ISIN change for the new security; null for a spin-off")
  @Column(name = "id_transaction_buy")
  private Integer idTransactionBuy;

  @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND)
  @Column(name = "applied_time")
  @NotNull
  private LocalDateTime appliedTime;

  @Schema(description = "Whether this application has been reversed")
  @Column(name = "is_reversed", columnDefinition = "TINYINT", length = 1)
  private boolean reversed;

  @Schema(description = """
      Number of securities accounts in which the tenant had already carried out the ISIN change before applying it, by
      own transactions or by a pair of an earlier application whose records were lost. Only set in the answer to
      applying the ISIN change.""")
  @Transient
  private Integer alreadyPerformedCount;

  @Transient
  private Integer bookedAccounts;

  @Transient
  private Integer skippedAccounts;

  @Schema(description = """
      Price of one old unit at which the sale and purchase pair of the ISIN change was booked. Only set in the answer to
      applying the ISIN change, and only when a pair was booked or taken over.""")
  @Transient
  private Double pairPrice;

  @Schema(description = """
      Where the price of the pair comes from: the close on the action date, the exchange value of the fraction price or
      the last close of a price history that ended before the action date. Only set together with the pair price.""")
  @Transient
  private IsinChangePriceSource pairPriceSource;

  @Schema(description = "Date of the closing price the pair was priced with; null for the exchange value of the fraction price")
  @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)
  @Transient
  private LocalDate pairPriceDate;

  @Override
  public Integer getId() {
    return idSecurityActionApp;
  }

  public Integer getIdSecurityActionApp() {
    return idSecurityActionApp;
  }

  public void setIdSecurityActionApp(Integer idSecurityActionApp) {
    this.idSecurityActionApp = idSecurityActionApp;
  }

  public SecurityAction getSecurityAction() {
    return securityAction;
  }

  public void setSecurityAction(SecurityAction securityAction) {
    this.securityAction = securityAction;
  }

  public Integer getIdTenant() {
    return idTenant;
  }

  public void setIdTenant(Integer idTenant) {
    this.idTenant = idTenant;
  }

  public Integer getIdTransactionSell() {
    return idTransactionSell;
  }

  public void setIdTransactionSell(Integer idTransactionSell) {
    this.idTransactionSell = idTransactionSell;
  }

  public Integer getIdTransactionBuy() {
    return idTransactionBuy;
  }

  public void setIdTransactionBuy(Integer idTransactionBuy) {
    this.idTransactionBuy = idTransactionBuy;
  }

  public LocalDateTime getAppliedTime() {
    return appliedTime;
  }

  public void setAppliedTime(LocalDateTime appliedTime) {
    this.appliedTime = appliedTime;
  }

  public boolean isReversed() {
    return reversed;
  }

  public void setReversed(boolean reversed) {
    this.reversed = reversed;
  }

  public Integer getAlreadyPerformedCount() {
    return alreadyPerformedCount;
  }

  public void setAlreadyPerformedCount(Integer alreadyPerformedCount) {
    this.alreadyPerformedCount = alreadyPerformedCount;
  }

  public Integer getBookedAccounts() {
    return bookedAccounts;
  }

  public void setBookedAccounts(Integer bookedAccounts) {
    this.bookedAccounts = bookedAccounts;
  }

  public Integer getSkippedAccounts() {
    return skippedAccounts;
  }

  public void setSkippedAccounts(Integer skippedAccounts) {
    this.skippedAccounts = skippedAccounts;
  }

  public Double getPairPrice() {
    return pairPrice;
  }

  public IsinChangePriceSource getPairPriceSource() {
    return pairPriceSource;
  }

  public LocalDate getPairPriceDate() {
    return pairPriceDate;
  }

  /**
   * Reports the price of the booked pair in the answer to applying the ISIN change.
   *
   * @param price  price of one old unit
   * @param source where the price comes from
   * @param date   date of the closing price used, null for the exchange value of the fraction price
   */
  public void setPairPrice(double price, IsinChangePriceSource source, LocalDate date) {
    this.pairPrice = price;
    this.pairPriceSource = source;
    this.pairPriceDate = date;
  }
}
