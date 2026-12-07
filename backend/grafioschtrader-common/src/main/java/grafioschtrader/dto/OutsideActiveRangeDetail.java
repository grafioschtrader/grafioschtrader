package grafioschtrader.dto;

import java.time.LocalDate;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.types.ActiveRangeDeviationKind;
import grafioschtrader.types.TransactionType;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    One transaction of a main tenant outside the active range of a security, or one of its positions still open after
    the end. These are the facts a notice to the tenant reports, so the administrator sees what the client will read.""")
public class OutsideActiveRangeDetail {

  @Schema(description = """
      BEFORE_START or AFTER_END for a transaction, derived from its date and the active range; OPEN_AFTER_END for an
      open position""")
  public final ActiveRangeDeviationKind kind;

  @Schema(description = "The transaction; null for an open position")
  public final Integer idTransaction;

  @Schema(description = "The client")
  public final Integer idTenant;

  @Schema(description = "Name of the client")
  public final String tenantName;

  @Schema(description = """
      Nicknames of the users who own the client with write access, comma separated. A notice reaches exactly these
      users; read-only viewers cannot correct a transaction.""")
  public final String nicknames;

  @Schema(description = "Date of the transaction, or the first day of the open holding period")
  @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)
  public final LocalDate date;

  @Schema(description = "Type of the transaction; null for an open position")
  public final TransactionType transactionType;

  @Schema(description = "Units of the transaction, or the holdings of the open position")
  public final double units;

  @Schema(description = "Price of the transaction; null for an open position")
  public final Double quotation;

  @Schema(description = "Portfolio of the securities account; null for a transaction without a securities account")
  public final String portfolioName;

  @Schema(description = "Securities account; null for a transaction without a securities account")
  public final String securityaccountName;

  @Schema(description = """
      Key of the row: 'T' followed by the transaction id, or 'O' followed by the client and the securities account
      name for an open position""")
  public final String rowKey;

  public OutsideActiveRangeDetail(ActiveRangeDeviationKind kind, Integer idTransaction, Integer idTenant,
      String tenantName, String nicknames, LocalDate date, TransactionType transactionType, double units,
      Double quotation, String portfolioName, String securityaccountName) {
    this.kind = kind;
    this.idTransaction = idTransaction;
    this.idTenant = idTenant;
    this.tenantName = tenantName;
    this.nicknames = nicknames;
    this.date = date;
    this.transactionType = transactionType;
    this.units = units;
    this.quotation = quotation;
    this.portfolioName = portfolioName;
    this.securityaccountName = securityaccountName;
    this.rowKey = kind == ActiveRangeDeviationKind.OPEN_AFTER_END ? "O" + idTenant + "-" + securityaccountName
        : "T" + idTransaction;
  }
}
