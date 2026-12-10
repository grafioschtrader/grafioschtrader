package grafioschtrader.reportviews.transaction;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;

import grafiosch.BaseConstants;
import grafiosch.common.DataHelper;
import grafioschtrader.GlobalConstants;
import grafioschtrader.entities.Transaction;
import grafioschtrader.reportviews.securityaccount.CostLot;
import grafioschtrader.reportviews.securityaccount.DisposalCostDetail;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import grafioschtrader.types.CostBasisMethod;
import grafioschtrader.types.TransactionType;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Represents a single transaction with calculated gain/loss metrics and position tracking.
 *
 * <p>
 * This class wraps a transaction with computed performance metrics including gains/losses in both transaction and main
 * currencies, exchange rates, and position holdings after the transaction. Provides split-adjusted data for historical
 * analysis and charting.
 * </p>
 */
@Schema(description = "Transaction position with calculated gains, losses, and performance metrics")
public class SecurityTransactionPosition {
  @Schema(description = "The underlying transaction record")
  public Transaction transaction;

  @Schema(description = "Gain or loss from this transaction in transaction currency")
  public Double transactionGainLoss;

  @Schema(description = "Percentage gain or loss from this transaction")
  public Double transactionGainLossPercentage;

  @Schema(description = "Gain or loss from this transaction in main currency")
  public Double transactionGainLossMC;

  @Schema(description = """
      Running total of transactionGainLoss over this and all earlier transactions of the list, including a closing
      hypothetical sale, converted into the main currency at the rate of the reporting date, like the realized gain in
      main currency of the position summary; the currency result is not part of it. Null before the first transaction
      with a gain or loss, on a margin instrument, whose list groups the transactions of a position instead of ordering
      them by time, and when the reporting date rate is unknown.""")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public Double gainLossCumulativeMC;

  @Schema(description = "Exchange rate used for currency conversion")
  public Double transactionExchangeRate;

  @Schema(description = """
      Share of the position's currency result attributable to this transaction: its flow in the security currency
      multiplied by the difference between the reporting date rate and the rate of its own date. Null until
      SecurityTransactionSummary.applyReportRate has run, and null for a security denominated in the main currency,
      which has no currency result.""")
  public Double transactionGainLossCurrencyMC;

  /**
   * Signed flow of this transaction in the security currency, positive when money went into the position. Only needed
   * to finish {@link #transactionGainLossCurrencyMC} once the reporting rate is known, never serialised.
   */
  @JsonIgnore
  public Double flowSC;

  @Schema(description = "Split-adjusted quotation for historical chart display")
  public Double quotationSplitCorrection;

  @Schema(description = "Total holdings after this transaction (split-adjusted)")
  public Double holdingsSplitAdjusted;

  @Schema(description = """
      Only on a hypothetical sale with the disposal cost estimate switched on: true when the estimated transaction
      cost is incomplete, because a fee model or a matching rule is missing for at least one security account.""")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public Boolean disposalTransactionCostIncomplete;

  @Schema(description = """
      Only on a hypothetical sale with the disposal cost estimate switched on: true when the estimated tax is
      incomplete, because a tax model, a matching rule or a required input is missing.""")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public Boolean disposalTaxCostIncomplete;

  @Schema(description = "Matched rules and reasons of unknown components of the estimated costs of a hypothetical sale")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public List<DisposalCostDetail> disposalDetails;

  @Schema(description = """
      Only on a sale of a security that is not a margin instrument: the cost basis method by which its gain was
      calculated. The gain of a sale depends on it, the total return of the position does not.""")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public CostBasisMethod costBasisMethod;

  @Schema(description = """
      Only on a sale calculated by FIFO or LIFO: the purchases it consumed, each with the units and the cost that
      went into this sale. Their costs add up to the cost basis of the sale.""")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public List<CostLot> consumedLots;

  @Schema(description = """
      True when the purchases did not cover the units of this sale. The uncovered units were given their share of
      the proceeds as cost, so they show no gain, and the percentage is empty.""")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public Boolean costBasisIncomplete;

  /**
   * Cost of the units this sale took out, in security currency, only on a sale of a security that is not a margin
   * instrument. The realized gain report derives the proceeds from it, it is not part of the transaction list response.
   */
  @JsonIgnore
  public Double transactionCostBase;

  /** Decimal precision for main currency formatting */
  private int precisionMC;

  /**
   * Creates a transaction position by copying calculated metrics from the position summary.
   *
   * <p>
   * Rounds gain/loss values to standard precision and sets holdings to zero for hypothetical transactions. All monetary
   * values are formatted according to the configured currency precision.
   * </p>
   *
   * @param transaction             the underlying transaction
   * @param securityPositionSummary the position summary containing calculated metrics
   */
  public SecurityTransactionPosition(Transaction transaction, SecurityPositionSummary securityPositionSummary) {
    this.transaction = transaction;
    transactionGainLoss = (securityPositionSummary.transactionGainLoss == null) ? null
        : DataHelper.round(securityPositionSummary.transactionGainLoss, BaseConstants.FID_STANDARD_FRACTION_DIGITS);
    transactionGainLossPercentage = (securityPositionSummary.transactionGainLossPercentage == null) ? null
        : DataHelper.round(securityPositionSummary.transactionGainLossPercentage,
            GlobalConstants.FID_PERCENTAGE_FRACTION);
    transactionExchangeRate = securityPositionSummary.transactionExchangeRate;
    transactionGainLossMC = securityPositionSummary.transactionGainLossMC;
    flowSC = securityPositionSummary.transactionFlowSC;
    precisionMC = securityPositionSummary.precisionMC;
    costBasisMethod = securityPositionSummary.transactionCostBasisMethod;
    consumedLots = securityPositionSummary.transactionConsumedLots;
    costBasisIncomplete = securityPositionSummary.transactionCostBasisIncomplete;
    transactionCostBase = securityPositionSummary.transactionCostBase;
    holdingsSplitAdjusted = transaction.getTransactionType() == TransactionType.HYPOTHETICAL_SELL
        || transaction.getTransactionType() == TransactionType.HYPOTHETICAL_BUY ? 0.0 : securityPositionSummary.units;
  }

  public void setSecurityInTransactionToNull() {
    this.transaction.setSecuritycurrency(null);
  }

  public Double getTransactionGainLossCurrencyMC() {
    return transactionGainLossCurrencyMC == null ? null : DataHelper.round(transactionGainLossCurrencyMC, precisionMC);
  }

  /**
   * Finishes the per-transaction currency result now that the reporting date rate is known.
   *
   * @param reportExchangeRate rate from the security currency into the main currency at the reporting date
   */
  void applyReportRate(final double reportExchangeRate) {
    transactionGainLossCurrencyMC = flowSC == null ? null
        : flowSC
            * (reportExchangeRate - (transactionExchangeRate == null ? reportExchangeRate : transactionExchangeRate));
  }

  public Double getTransactionGainLossMC() {
    return transactionGainLossMC == null ? null : DataHelper.round(transactionGainLossMC, precisionMC);
  }

}
