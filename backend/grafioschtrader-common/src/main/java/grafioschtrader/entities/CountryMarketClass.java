package grafioschtrader.entities;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.types.MarketClass;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Installation-wide reference data maintained by administrators independently of fund publications. */
@Entity
@Table(name = CountryMarketClass.TABNAME)
@Schema(description = "Current market classification of an issuer country")
public class CountryMarketClass {
  public static final String TABNAME = "country_market_class";

  @Id
  @Column(name = "country_code", length = 2)
  private String countryCode;

  @Column(name = "market_class", nullable = false)
  private byte marketClass;

  @Column(name = "last_modified_by")
  private Integer lastModifiedBy;

  @Column(name = "last_modified_time", nullable = false)
  @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND)
  private LocalDateTime lastModifiedTime;

  protected CountryMarketClass() {
  }

  public CountryMarketClass(String countryCode, MarketClass marketClass, Integer administrator) {
    this.countryCode = countryCode;
    setMarketClass(marketClass);
    this.lastModifiedBy = administrator;
    this.lastModifiedTime = LocalDateTime.now(ZoneOffset.UTC);
  }

  public String getCountryCode() {
    return countryCode;
  }

  public MarketClass getMarketClass() {
    return MarketClass.getByValue(marketClass);
  }

  public void setMarketClass(MarketClass marketClass) {
    this.marketClass = marketClass.getValue();
  }

  public Integer getLastModifiedBy() {
    return lastModifiedBy;
  }

  public LocalDateTime getLastModifiedTime() {
    return lastModifiedTime;
  }
}
