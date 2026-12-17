/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package grafioschtrader.entities;

import grafioschtrader.GlobalConstants;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;

import grafiosch.BaseConstants;
import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.entities.TenantBaseID;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Basic;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Schema(description = "A watchlist is a personal compilation of instruments with price performance and other details.")
@Entity
@Table(name = Watchlist.TABNAME)
public class Watchlist extends TenantBaseID implements Serializable {

  public static final String TABNAME = "watchlist";
  public static final String TABNAME_SEC_CUR = "watchlist_sec_cur";

  private static final long serialVersionUID = 1L;
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Basic(optional = false)
  @Column(name = "id_watchlist")
  private Integer idWatchlist;

  @Schema(description = "Name of the watchlist, is determined by the user and must be unique for the tenant.")
  @Basic(optional = false)
  @NotNull
  @Size(min = 1, max = GlobalConstants.FIELD_SIZE_MAX_Watchlist_Name)
  @PropertyAlwaysUpdatable
  private String name;

  @Schema(description = """
      Contains the instruments on this watchlist as a list. This must have a lazy loading,
      otherwise it would be loaded too much unused. In addition, the payload of this list can become quite large.""")
  @JsonIgnore
  @JoinTable(name = TABNAME_SEC_CUR, joinColumns = {
      @JoinColumn(name = "id_watchlist", referencedColumnName = "id_watchlist") }, inverseJoinColumns = {
          @JoinColumn(name = "id_securitycurrency", referencedColumnName = "id_securitycurrency") })
  @OrderBy(value = "id_securitycurrency")
  @ManyToMany(fetch = FetchType.LAZY)
  private List<Securitycurrency<?>> securitycurrencyList;

  @Schema(description = "Reference to the tenant")
  @Column(name = "id_tenant")
  private Integer idTenant;

  @Schema(description = "Time of the last intraday price update, used to determine the time interval for the next earliest possible price update.")
  @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = BaseConstants.STANDARD_DATE_TIME_FORMAT)
  @Column(name = "last_timestamp")
  protected LocalDateTime lastTimestamp;

  public Watchlist() {
  }

  public Watchlist(Integer idTenant, String name) {
    this.idTenant = idTenant;
    this.name = name;
  }

  @JsonIgnore
  @Override
  public Integer getId() {
    return idWatchlist;
  }

  @Override
  public Integer getIdTenant() {
    return idTenant;
  }

  @Override
  public void setIdTenant(Integer idTenant) {
    this.idTenant = idTenant;
  }

  public Integer getIdWatchlist() {
    return idWatchlist;
  }

  public void setIdWatchlist(Integer idWatchlist) {
    this.idWatchlist = idWatchlist;
  }

  public String getName() {
    return name;
  }

  public void setName(String name) {
    this.name = name;
  }

  public List<Securitycurrency<?>> getSecuritycurrencyList() {
    return securitycurrencyList;
  }

  public void setSecuritycurrencyList(List<Securitycurrency<?>> securitycurrencyList) {
    this.securitycurrencyList = securitycurrencyList;
  }

  @SuppressWarnings("unchecked")
  public <T> List<T> getSecuritycurrencyListByType(Class<T> type) {
    List<T> resultSecuritycurrency = new ArrayList<>();
    for (Securitycurrency<?> securitycurrency : securitycurrencyList) {
      if (type.isInstance(securitycurrency)) {
        resultSecuritycurrency.add((T) securitycurrency);
      }
    }
    return resultSecuritycurrency;
  }

  public LocalDateTime getLastTimestamp() {
    return lastTimestamp;
  }

  public void setLastTimestamp(LocalDateTime lastTimestamp) {
    this.lastTimestamp = lastTimestamp;
  }

  @JsonIgnore
  public int getWatchlistLength() {
    return securitycurrencyList.size();
  }

  @Override
  public String toString() {
    return "entities.Watchlist[ idWatchlist=" + idWatchlist + " ]";
  }

}
