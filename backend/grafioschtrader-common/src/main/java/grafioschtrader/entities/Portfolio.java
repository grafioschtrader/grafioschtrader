/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package grafioschtrader.entities;

import java.io.Serializable;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonIgnore;

import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.entities.TenantBaseID;
import grafiosch.validation.AfterEqual;
import grafioschtrader.GlobalConstants;
import grafioschtrader.types.CostBasisMethod;
import grafioschtrader.types.TaxWithholding;
import grafioschtrader.validation.ValidCurrencyCode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Basic;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(description = "Entity containing the information of a portfolio")
@Entity
@Table(name = Portfolio.TABNAME)
public class Portfolio extends TenantBaseID implements Serializable {

  public static final String TABNAME = "portfolio";
  private static final long serialVersionUID = 1L;

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Basic(optional = false)
  @Column(name = "id_portfolio")
  private Integer idPortfolio;

  @Schema(description = "Name of portfolio, it is unique for a tenant")
  @Basic(optional = false)
  @NotBlank
  @Size(min = 1, max = GlobalConstants.FIELD_SIZE_MAX_Portfolio_Name)
  @PropertyAlwaysUpdatable
  private String name;

  @Schema(description = "Currency of security, ISO 4217")
  @Basic(optional = false)
  @ValidCurrencyCode
  @PropertyAlwaysUpdatable
  private String currency;

  @Schema(description = "ID fo Tenant")
  @Column(name = "id_tenant")
  private Integer idTenant;

  @Schema(description = """
      Transactions on or before this date are protected from modification. Takes priority over tenant-level setting.
      If null, the tenant's closedUntil value is used as fallback.""")
  @Column(name = "closed_until")
  @AfterEqual(value = GlobalConstants.OLDEST_TRADING_DAY)
  @PropertyAlwaysUpdatable
  private LocalDate closedUntil;

  @Schema(description = """
      Cost basis method of the security accounts of this portfolio. Null follows the method of the tenant, also when
      that one changes later. An explicit value, average cost included, stays whatever the tenant chooses.""")
  @Column(name = "cost_basis_method")
  @PropertyAlwaysUpdatable
  private Byte costBasisMethod;

  @Schema(description = """
      Whether a domestic paying agent withholds the tax on the capital income of the accounts of this portfolio. The
      German tax help needs it and assumes that a portfolio holds the accounts of a single institution. Null means
      not assigned yet.""")
  @Column(name = "tax_withholding")
  @PropertyAlwaysUpdatable
  private Byte taxWithholding;

  @Schema(description = """
      Benchmark instrument of the period performance comparison of this portfolio, a security or a currency pair.
      Null inherits the benchmark of the tenant. It is written only by the benchmark endpoint, never by a save of the
      portfolio itself, which is why it carries no update annotation.""")
  @Column(name = "id_benchmark")
  private Integer idBenchmark;

  @Schema(description = "The security accounts and cash accounts in this portfolio.")
  @OneToMany(mappedBy = "portfolio", orphanRemoval = true, fetch = FetchType.EAGER)
  private List<Securitycashaccount> securitycashaccountList;

  public Portfolio() {
  }

  public Portfolio(Integer idTenant, String name, String currency) {
    this.idTenant = idTenant;
    this.name = name;
    this.currency = currency;
  }

  @JsonIgnore
  @Override
  public Integer getId() {
    return idPortfolio;
  }

  public Integer getIdPortfolio() {
    return idPortfolio;
  }

  public void setIdPortfolio(Integer idPortfolio) {
    this.idPortfolio = idPortfolio;
  }

  public String getName() {
    return name;
  }

  public CostBasisMethod getCostBasisMethod() {
    return costBasisMethod == null ? null : CostBasisMethod.getCostBasisMethodByValue(costBasisMethod);
  }

  public void setCostBasisMethod(CostBasisMethod costBasisMethod) {
    this.costBasisMethod = costBasisMethod == null ? null : costBasisMethod.getValue();
  }

  public TaxWithholding getTaxWithholding() {
    return taxWithholding == null ? null : TaxWithholding.getTaxWithholdingByValue(taxWithholding);
  }

  public void setTaxWithholding(TaxWithholding taxWithholding) {
    this.taxWithholding = taxWithholding == null ? null : taxWithholding.getValue();
  }

  public Integer getIdBenchmark() {
    return idBenchmark;
  }

  public void setIdBenchmark(Integer idBenchmark) {
    this.idBenchmark = idBenchmark;
  }

  @Override
  public Integer getIdTenant() {
    return idTenant;
  }

  @Override
  public void setIdTenant(Integer idTenant) {
    this.idTenant = idTenant;
  }

  public void setName(String name) {
    this.name = name;
  }

  public String getCurrency() {
    return currency;
  }

  public void setCurrency(String currency) {
    this.currency = currency;
  }

  public LocalDate getClosedUntil() {
    return closedUntil;
  }

  public void setClosedUntil(LocalDate closedUntil) {
    this.closedUntil = closedUntil;
  }

  @JsonIgnore
  public List<Securitycashaccount> getSecuritycashaccountList() {
    return securitycashaccountList;
  }

  public void setSecuritycashaccountList(List<Securitycashaccount> securitycashaccountList) {
    this.securitycashaccountList = securitycashaccountList;
  }

  @SuppressWarnings("unused")
  private void setSecurityaccountList(List<Securityaccount> empty) {
  }

  public List<Securityaccount> getSecurityaccountList() {
    return (securitycashaccountList != null)
        ? this.securitycashaccountList.stream()
            .filter(securitycashaccount -> securitycashaccount instanceof Securityaccount)
            .map(securitycashaccount -> (Securityaccount) securitycashaccount).collect(Collectors.toList())
        : null;
  }

  public void setCashaccountList(List<Cashaccount> empty) {
  }

  public List<Cashaccount> getCashaccountList() {
    return (securitycashaccountList != null)
        ? this.securitycashaccountList.stream()
            .filter(securitycashaccount -> securitycashaccount instanceof Cashaccount)
            .map(securitycashaccount -> (Cashaccount) securitycashaccount).collect(Collectors.toList())
        : null;
  }

  public static Cashaccount getPreferedCashaccountForPorfolioBySecurityAccountAndCurrency(
      List<Cashaccount> cashaccountList, Integer idSecurityaccount, String currency) {
    return getPreferedCashaccountBySecurityAccountAndCurrency(cashaccountList, idSecurityaccount, currency);
  }

  private static Cashaccount getPreferedCashaccountBySecurityAccountAndCurrency(List<Cashaccount> cashaccountList,
      Integer idSecurityaccount, String currency) {
    for (Cashaccount cashaccount : cashaccountList) {
      if (cashaccount.getCurrency().equals(currency)) {
        if (cashaccount.getConnectIdSecurityaccount() == null || (cashaccount.getConnectIdSecurityaccount() != null
            && cashaccount.getConnectIdSecurityaccount().equals(idSecurityaccount))) {
          return cashaccount;
        }
      }
    }
    return null;
  }

  @Override
  public String toString() {
    return "Portfolio{" + "idPortfolio=" + idPortfolio + ", name=" + name + ", currency=" + currency
        + ", securitycashaccountList=" + securitycashaccountList + '}';
  }

}
