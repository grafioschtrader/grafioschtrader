package grafioschtrader.entities;

import java.io.Serializable;
import java.util.Objects;

import grafioschtrader.types.SectorSource;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

/**
 * Exchange and symbol identifying one equity issue. A blocked listing preserves the conflicting symbol for review and
 * must not identify a constituent.
 */
@Entity
@Table(name = EquityIssueListing.TABNAME)
@IdClass(EquityIssueListing.EquityIssueListingKey.class)
@Schema(description = "Exchange and symbol identifying one equity issue")
public class EquityIssueListing {
  public static final String TABNAME = "equity_issue_listing";

  @Id
  @Column(name = "mic", columnDefinition = "CHAR(4)")
  private String mic;

  @Schema(description = "Normalised full symbol on this market")
  @Id
  @Column(name = "symbol", length = 30)
  private String symbol;

  @Column(name = "id_equity_issue", nullable = false)
  private Integer idEquityIssue;

  @Schema(description = "Symbol as supplied by the source")
  @Column(name = "raw_symbol", length = 30, nullable = false)
  private String rawSymbol;

  @Column(name = "source", nullable = false)
  private byte source;

  @Column(name = "blocked", nullable = false)
  private boolean blocked;

  public String getMic() {
    return mic;
  }

  public void setMic(String mic) {
    this.mic = mic;
  }

  public String getSymbol() {
    return symbol;
  }

  public void setSymbol(String symbol) {
    this.symbol = symbol;
  }

  public Integer getIdEquityIssue() {
    return idEquityIssue;
  }

  public void setIdEquityIssue(Integer idEquityIssue) {
    this.idEquityIssue = idEquityIssue;
  }

  public String getRawSymbol() {
    return rawSymbol;
  }

  public void setRawSymbol(String rawSymbol) {
    this.rawSymbol = rawSymbol;
  }

  public SectorSource getSource() {
    return SectorSource.getByValue(source);
  }

  public void setSource(SectorSource source) {
    this.source = source.getValue();
  }

  public boolean isBlocked() {
    return blocked;
  }

  public void setBlocked(boolean blocked) {
    this.blocked = blocked;
  }

  /** Composite primary key of {@link EquityIssueListing}. */
  public static class EquityIssueListingKey implements Serializable {
    private static final long serialVersionUID = 1L;

    private String mic;
    private String symbol;

    public EquityIssueListingKey() {
    }

    public EquityIssueListingKey(String mic, String symbol) {
      this.mic = mic;
      this.symbol = symbol;
    }

    @Override
    public boolean equals(Object o) {
      return o instanceof EquityIssueListingKey k && Objects.equals(mic, k.mic) && Objects.equals(symbol, k.symbol);
    }

    @Override
    public int hashCode() {
      return Objects.hash(mic, symbol);
    }
  }
}
