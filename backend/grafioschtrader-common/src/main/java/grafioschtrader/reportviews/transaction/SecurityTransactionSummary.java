package grafioschtrader.reportviews.transaction;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import grafiosch.BaseConstants;
import grafiosch.common.DataHelper;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Transaction;
import grafioschtrader.reportviews.securityaccount.DisposalEstimate;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Container for all transactions related to a single security with aggregated position summary.
 *
 * <p>
 * This class aggregates individual transactions into a comprehensive view that includes detailed transaction history
 * and calculated position metrics such as gains, losses, and current holdings. Provides special handling for margin
 * trading instruments where child transactions must be properly ordered relative to their parent positions.
 * </p>
 *
 * <p>
 * The transaction list maintains chronological order with margin child transactions inserted immediately after their
 * parent transactions for proper position tracking.
 * </p>
 */
public class SecurityTransactionSummary {

  @Schema(description = "List of individual transaction positions with calculated gains/losses")
  public List<SecurityTransactionPosition> transactionPositionList = new ArrayList<>();

  @Schema(description = "Aggregated position summary with total holdings and performance metrics")
  public SecurityPositionSummary securityPositionSummary;

  /**
   * Creates a new transaction summary for the specified security.
   *
   * @param security             the security for which transactions are being summarized
   * @param mainCurrency         the base currency for position calculations
   * @param currencyPrecisionMap map of currency codes to decimal precision settings
   */
  public SecurityTransactionSummary(Security security, String mainCurrency, Map<String, Integer> currencyPrecisionMap) {
    securityPositionSummary = new SecurityPositionSummary(mainCurrency, security, currencyPrecisionMap);
    securityPositionSummary.securitycurrency = security;
  }

  /**
   * Creates and adds a transaction position with calculated gains/losses.
   *
   * <p>
   * For margin instruments, child transactions are inserted at the appropriate position relative to their parent
   * transaction to maintain proper position hierarchy. Regular transactions are appended to the end of the list.
   * </p>
   *
   * @param transaction the transaction to add to the summary
   */
  public void createAndAddPositionGainLoss(Transaction transaction) {
    if (transaction.getSecurity().isMarginInstrument() && transaction.getConnectedIdTransaction() != null) {
      insertMarginChild(transaction);
    } else {
      transactionPositionList.add(new SecurityTransactionPosition(transaction, securityPositionSummary));
    }
  }

  /**
   * Adds the position of a hypothetical sale whose costs were estimated, marking the cost components that are
   * incomplete so the client can highlight them.
   *
   * @param transaction the hypothetical sale, already carrying the known estimated costs
   * @param estimate    the disposal cost estimate the costs were taken from
   */
  public void createAndAddPositionGainLoss(Transaction transaction, DisposalEstimate estimate) {
    SecurityTransactionPosition position = new SecurityTransactionPosition(transaction, securityPositionSummary);
    position.disposalTransactionCostIncomplete = !estimate.commissionComplete();
    position.disposalTaxCostIncomplete = !estimate.taxComplete();
    position.disposalDetails = estimate.details().isEmpty() ? null : estimate.details();
    transactionPositionList.add(position);
  }

  /**
   * Fills in the per-transaction currency result across the whole list.
   *
   * <p>
   * It cannot be computed while the transactions are being walked, because each transaction's share depends on the rate
   * of the reporting date, which is only settled afterwards. Every flow gets a value, purchases included — the previous
   * calculation produced one for sales alone — and the individual values sum to the {@code gainLossCurrencyMC} of the
   * position.
   * </p>
   *
   * <p>
   * A security already denominated in the main currency is skipped: it carries no currency result, and the rate lookup
   * would otherwise hand out the cash account cross rate for it.
   * </p>
   *
   * @param reportExchangeRate rate from the security currency into the main currency at the reporting date
   */
  public void applyReportRate(final double reportExchangeRate) {
    if (securityPositionSummary.getSecurity().getCurrency().equals(securityPositionSummary.mainCurrency)) {
      return;
    }
    transactionPositionList.forEach(position -> position.applyReportRate(reportExchangeRate));
  }

  /**
   * Sets the running total of the gain or loss in the main currency on every transaction from the first one that has a
   * gain or loss, so a reader can follow how the result of the security built up over time. The gains are summed in the
   * security currency and the total is converted at the rate of the reporting date. This is the valuation of the
   * realized and unrealized gain in the main currency of the position summary, so the last row of a closed position
   * matches the realized gain shown there; the drift of the invested money against the rates it was booked at stays in
   * the currency result. The rows therefore do not add up the gain column in the main currency, which converts each
   * transaction at the rate of its own date.
   *
   * <p>
   * A margin instrument is skipped: its list groups the closing and financing transactions under their opening
   * position, so a total along the list would not follow time.
   * </p>
   *
   * @param reportExchangeRate rate from the security currency into the main currency at the reporting date; null when
   *                           it could not be determined, which leaves the totals of a foreign currency security empty
   */
  public void accumulateGainLossMC(final Double reportExchangeRate) {
    if (securityPositionSummary.getSecurity().isMarginInstrument()) {
      return;
    }
    final Double rate = securityPositionSummary.getSecurity().getCurrency().equals(securityPositionSummary.mainCurrency)
        ? Double.valueOf(1.0)
        : reportExchangeRate;
    if (rate == null) {
      return;
    }
    Double totalSC = null;
    for (SecurityTransactionPosition position : transactionPositionList) {
      if (position.transactionGainLoss != null) {
        totalSC = DataHelper.round((totalSC == null ? 0.0 : totalSC) + position.transactionGainLoss,
            BaseConstants.FID_STANDARD_FRACTION_DIGITS);
      }
      position.gainLossCumulativeMC = totalSC == null ? null
          : DataHelper.round(totalSC * rate, securityPositionSummary.precisionMC);
    }
  }

  /**
   * Removes security object references from all transactions to reduce JSON payload size.
   *
   * <p>
   * This is typically used when the security information is already available in the summary and doesn't need to be
   * duplicated in each individual transaction.
   * </p>
   */
  public void setSecurityInTransactionToNull() {
    transactionPositionList
        .forEach(securityTransactionPosition -> securityTransactionPosition.setSecurityInTransactionToNull());
  }

  /**
   * Inserts a margin child transaction at the correct position relative to its parent.
   *
   * <p>
   * Margin trading uses a parent-child relationship where the opening position acts as the parent and subsequent
   * transactions (closes, financing costs) are children. This method ensures child transactions are grouped with their
   * parent for proper position tracking and reporting.
   * </p>
   *
   * <p>
   * The insertion logic finds the parent transaction and places the child immediately after all existing children of
   * the same parent, maintaining chronological order within the parent-child group.
   * </p>
   *
   * @param transaction the margin child transaction to insert
   */
  private void insertMarginChild(Transaction transaction) {
    for (int i = 0; i < transactionPositionList.size(); i++) {
      SecurityTransactionPosition stp = transactionPositionList.get(i);
      if (stp.transaction.getIdTransaction().equals(transaction.getConnectedIdTransaction())) {
        if (i < transactionPositionList.size() - 1) {
          SecurityTransactionPosition stpChild;
          do {
            i++;
            stpChild = transactionPositionList.get(i);
          } while (i < transactionPositionList.size() - 1 && !stpChild.transaction.isMarginOpenPosition()
              && stpChild.transaction.getConnectedIdTransaction().equals(transaction.getConnectedIdTransaction()));
          if (i == transactionPositionList.size() - 1 && !stpChild.transaction.isMarginOpenPosition()
              && stpChild.transaction.getConnectedIdTransaction().equals(transaction.getConnectedIdTransaction())) {
            i++;
          }
        } else {
          i = transactionPositionList.size();
        }
        transactionPositionList.add(i, new SecurityTransactionPosition(transaction, securityPositionSummary));
        return;
      }
    }
  }

  @Override
  public String toString() {
    return "SecurityTransactionSummary [transactionPositionList=" + transactionPositionList
        + ", securityPositionSummary=" + securityPositionSummary + "]";
  }

}
