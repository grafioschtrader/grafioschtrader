package grafioschtrader.entities;

import grafioschtrader.types.CompanyKeyOrigin;
import grafioschtrader.types.CountryKind;
import grafioschtrader.types.EconomicSector;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Shared issuer identity used by direct bonds and by the debt sleeves of funds. */
@Entity
@Table(name = BondIssuer.TABNAME)
public class BondIssuer {
  public static final String TABNAME = "bond_issuer";
  public static final int KEY_LENGTH = 80;
  public static final int NAME_LENGTH = 100;

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "id_bond_issuer")
  private Integer idBondIssuer;

  @Column(name = "issuer_key", length = KEY_LENGTH, nullable = false, updatable = false)
  private String issuerKey;

  @Column(name = "name", length = NAME_LENGTH)
  private String name;

  @Column(name = "company_key", length = 20)
  private String companyKey;

  @Column(name = "company_key_origin")
  private Byte companyKeyOrigin;

  @Column(name = "manual_reason", length = 255)
  private String manualReason;

  @Column(name = "sector")
  private Byte sector;

  @Column(name = "country_code", columnDefinition = "CHAR(2)")
  private String countryCode;

  @Column(name = "country_kind")
  private Byte countryKind;

  public Integer getIdBondIssuer() {
    return idBondIssuer;
  }

  public String getIssuerKey() {
    return issuerKey;
  }

  public String getName() {
    return name;
  }

  public void setName(String name) {
    this.name = name;
  }

  public String getCompanyKey() {
    return companyKey;
  }

  public void setCompanyKey(String companyKey) {
    this.companyKey = companyKey;
  }

  public CompanyKeyOrigin getCompanyKeyOrigin() {
    return companyKeyOrigin == null ? null : CompanyKeyOrigin.getByValue(companyKeyOrigin);
  }

  public void setCompanyKeyOrigin(CompanyKeyOrigin origin) {
    this.companyKeyOrigin = origin == null ? null : origin.getValue();
  }

  public String getManualReason() {
    return manualReason;
  }

  public void setManualReason(String manualReason) {
    this.manualReason = manualReason;
  }

  public EconomicSector getSector() {
    return sector == null ? null : EconomicSector.getByValue(sector);
  }

  public void setSector(EconomicSector sector) {
    this.sector = sector == null ? null : sector.getValue();
  }

  public String getCountryCode() {
    return countryCode;
  }

  public CountryKind getCountryKind() {
    return countryKind == null ? null : CountryKind.getByValue(countryKind);
  }

  public void setCountry(String countryCode, CountryKind countryKind) {
    this.countryCode = countryCode;
    this.countryKind = countryCode == null ? null : countryKind.getValue();
  }
}
