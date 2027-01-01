package grafioschtrader.entities;

import java.util.List;

import grafiosch.common.ImportDataRequired;
import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.entities.BaseID;
import grafioschtrader.GlobalConstants;
import grafioschtrader.validation.ValidCurrencyCode;
import grafioschtrader.validation.ValidISIN;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Basic;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Position entity representing a single security to be imported via GTNet. Each position contains identification data
 * (ISIN, ticker symbol) and currency for looking up security metadata from GTNet peers.
 */
@Schema(description = """
    Position entity for GTNet security import. Represents a single security to be looked up from
    GTNet peers. Contains identification data (ISIN, ticker symbol) and currency. After successful
    lookup, the idSecuritycurrency field links to the matched or created security.
    """)
@Entity
@Table(name = GTNetSecurityImpPos.TABNAME)
public class GTNetSecurityImpPos extends BaseID<Integer> {

  public static final String TABNAME = "gt_net_security_imp_pos";

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Basic(optional = false)
  @Column(name = "id_gt_net_security_imp_pos")
  private Integer idGtNetSecurityImpPos;

  @Schema(description = "Reference to the parent import header.")
  @NotNull
  @Column(name = "id_gt_net_security_imp_head")
  private Integer idGtNetSecurityImpHead;

  @Schema(description = """
      International Securities Identification Number (ISIN) for the security.
      Either ISIN or ticker symbol (or both) should be provided for lookup.""")
  @PropertyAlwaysUpdatable
  @ValidISIN
  @Size(max = 12)
  @Column(name = "isin")
  private String isin;

  @Schema(description = """
      Stock ticker symbol for the security. Either ISIN or ticker symbol (or both)
      should be provided for lookup. Maximum 6 characters.""")
  @PropertyAlwaysUpdatable
  @Size(max = GlobalConstants.FIELD_SIZE_MAX_Security_Ticker_Symbol)
  @Column(name = "ticker_symbol")
  private String tickerSymbol;

  @Schema(description = "ISO 4217 currency code for the security (3 characters, e.g., 'USD', 'EUR').")
  @PropertyAlwaysUpdatable
  @ImportDataRequired
  @NotNull
  @ValidCurrencyCode
  @Size(min = 3, max = 3)
  @Column(name = "currency")
  private String currency;

  @Schema(description = """
      Reference to the matched or created security after successful GTNet lookup.
      Null until a security is successfully matched or created from the lookup results.""")
  @OneToOne(fetch = FetchType.EAGER)
  @JoinColumn(name = "id_securitycurrency")
  private Security security;

  @Schema(description = """
      True when the import created the referenced security itself, false when it merely matched an already existing
      one. Both cases write id_securitycurrency, so nothing else tells them apart: neither security nor
      securitycurrency records where a row came from. The flag separates the GTNetSecurityImport lifetime cap from the
      ordinary Security cap, so network synchronisation cannot exhaust a user's manual budget.

      It is a bound on active import volume, not an immutable ledger. Rows that existed before the flag was
      introduced are all false and cannot be backfilled, and deleting an import set cascades its positions away, after
      which its securities stop counting against either cap.""")
  @Column(name = "security_created_by_import")
  private boolean securityCreatedByImport;

  @Schema(description = """
      List of gaps (mismatches) identified during the last GTNet import attempt.
      Transient field populated when loading positions for display. Contains details about
      what didn't match (asset class, connectors), also when a security was created or linked
      nevertheless. A connector gap is left out once the linked security has a connector for this feed.""")
  @Transient
  private List<GTNetSecurityImpGap> gaps;

  public GTNetSecurityImpPos() {
    super();
  }

  public GTNetSecurityImpPos(Integer idGtNetSecurityImpHead, String isin, String tickerSymbol, String currency) {
    super();
    this.idGtNetSecurityImpHead = idGtNetSecurityImpHead;
    this.isin = isin;
    this.tickerSymbol = tickerSymbol;
    this.currency = currency;
  }

  public boolean isSecurityCreatedByImport() {
    return securityCreatedByImport;
  }

  public void setSecurityCreatedByImport(boolean securityCreatedByImport) {
    this.securityCreatedByImport = securityCreatedByImport;
  }

  public Integer getIdGtNetSecurityImpPos() {
    return idGtNetSecurityImpPos;
  }

  public void setIdGtNetSecurityImpPos(Integer idGtNetSecurityImpPos) {
    this.idGtNetSecurityImpPos = idGtNetSecurityImpPos;
  }

  public Integer getIdGtNetSecurityImpHead() {
    return idGtNetSecurityImpHead;
  }

  public void setIdGtNetSecurityImpHead(Integer idGtNetSecurityImpHead) {
    this.idGtNetSecurityImpHead = idGtNetSecurityImpHead;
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

  public String getCurrency() {
    return currency;
  }

  public void setCurrency(String currency) {
    this.currency = currency;
  }

  public Security getSecurity() {
    return security;
  }

  public void setSecurity(Security security) {
    this.security = security;
  }

  public List<GTNetSecurityImpGap> getGaps() {
    return gaps;
  }

  public void setGaps(List<GTNetSecurityImpGap> gaps) {
    this.gaps = gaps;
  }

  @Override
  public Integer getId() {
    return this.idGtNetSecurityImpPos;
  }

  @Override
  public String toString() {
    return "GTNetSecurityImpPos [idGtNetSecurityImpPos=" + idGtNetSecurityImpPos + ", idGtNetSecurityImpHead="
        + idGtNetSecurityImpHead + ", isin=" + isin + ", tickerSymbol=" + tickerSymbol + ", currency=" + currency
        + ", security=" + (security != null ? security.getIdSecuritycurrency() : null) + "]";
  }
}
