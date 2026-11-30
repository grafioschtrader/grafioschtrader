package grafioschtrader.entities;

import java.time.LocalDateTime;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;

import grafiosch.BaseConstants;
import grafiosch.entities.GNetSupplierDetail;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;

/**
 * Stores intraday (last price) settings for a GTNet supplier detail entry. Uses a shared primary key with
 * {@link GNetSupplierDetail} (one-to-one relationship). Cleanup is handled by ON DELETE CASCADE at the database level.
 */
@Entity
@Table(name = GTNetSupplierDetailLast.TABNAME)
@Schema(description = """
    Intraday price settings for a supplier detail entry. Contains retry counter and
    last intraday update timestamp. Linked 1:1 to g_net_supplier_detail via shared PK.""")
public class GTNetSupplierDetailLast {

  public static final String TABNAME = "gt_net_supplier_detail_last";

  @Id
  @Column(name = "id_g_net_supplier_detail")
  private Integer idGNetSupplierDetail;

  @JsonIgnore
  @OneToOne
  @JoinColumn(name = "id_g_net_supplier_detail", insertable = false, updatable = false)
  private GNetSupplierDetail gnetSupplierDetail;

  @Schema(description = "Retry counter for failed intraday price data downloads.")
  @Column(name = "retry_intra_load")
  private Short retryIntraLoad = 0;

  @Schema(description = "Timestamp of the last intraday price update.")
  @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = BaseConstants.STANDARD_DATE_TIME_FORMAT)
  @Column(name = "s_timestamp")
  private LocalDateTime sTimestamp;

  public GTNetSupplierDetailLast() {
  }

  public GTNetSupplierDetailLast(Integer idGNetSupplierDetail) {
    this.idGNetSupplierDetail = idGNetSupplierDetail;
  }

  public Integer getIdGNetSupplierDetail() {
    return idGNetSupplierDetail;
  }

  public void setIdGNetSupplierDetail(Integer idGNetSupplierDetail) {
    this.idGNetSupplierDetail = idGNetSupplierDetail;
  }

  public Short getRetryIntraLoad() {
    return retryIntraLoad;
  }

  public void setRetryIntraLoad(Short retryIntraLoad) {
    this.retryIntraLoad = retryIntraLoad;
  }

  @JsonProperty("sTimestamp")
  public LocalDateTime getSTimestamp() {
    return sTimestamp;
  }

  public void setSTimestamp(LocalDateTime sTimestamp) {
    this.sTimestamp = sTimestamp;
  }
}
