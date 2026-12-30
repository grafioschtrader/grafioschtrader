package grafioschtrader.platformimport;

import grafiosch.BaseConstants;
import grafiosch.common.DataHelper;
import grafioschtrader.entities.ImportTransactionPos;
import grafioschtrader.types.TransactionType;

/**
 * Compares the amount GT calculates from the values of a document with the printed one. The import and the check of a
 * template both use it, so that a template cannot pass the check and then leave a difference in the import.
 *
 * @param calculatedAmount the amount calculated by GT, null when it cannot be calculated
 * @param difference       calculated amount minus the printed one with its sign, null when it cannot be calculated
 */
public record ImportAmountCheck(Status status, Reason reason, Double calculatedAmount, Double difference) {

  /** Compensates the inexact representation of a difference that equals the tolerance. */
  private static final double ROUNDING_TOLERANCE_EPSILON = 1e-6;

  /** The result of the comparison. */
  public enum Status {
    MATCHES, WITHIN_ROUNDING, DIFFERENT, NOT_CALCULABLE
  }

  /** Why there is nothing to compare. */
  public enum Reason {
    /** The total amount was not read. */
    TOTAL_MISSING,
    /** Quantity or price was not read. */
    UNITS_OR_QUOTATION_MISSING,
    /** The quantity follows from the holdings during the import. */
    UNITS_FROM_HOLDINGS,
    /** A booking on the cash account has nothing to calculate. */
    CASH_BOOKING
  }

  /**
   * A quotation the document prints rounded, although the total amount leads to one that does not round to it.
   *
   * @param printed    the printed quotation
   * @param calculated the quotation calculated back from the total amount
   * @param decimals   number of decimal places of the printed quotation
   */
  public record QuotationMismatch(Double printed, Double calculated, int decimals) {
  }

  /**
   * Checks the amount of a position that was created from a document and has its security, if one was found. Like the
   * import, this can replace the quotation and accept the difference of the position.
   */
  public static ImportAmountCheck of(ImportTransactionPos position) {
    Reason reason = findReason(position);
    if (reason != null) {
      return new ImportAmountCheck(Status.NOT_CALCULABLE, reason, null, null);
    }
    position.setCalcRoundingStep(position.resolveConfiguredRoundingStep());
    replaceRoundedQuotation(position);
    position.calcDiffCashaccountAmountWhenPossible();
    acceptRoundingDifference(position);
    double difference = DataHelper.round(position.getDiffCashaccountAmount(),
        BaseConstants.FID_STANDARD_FRACTION_DIGITS);
    Status status = difference == 0.0 ? Status.MATCHES
        : position.getAcceptedTotalDiff() == null ? Status.DIFFERENT : Status.WITHIN_ROUNDING;
    return new ImportAmountCheck(status, null, position.getCalcCashaccountAmount(), difference);
  }

  private static Reason findReason(ImportTransactionPos position) {
    TransactionType transactionType = position.getTransactionType();
    if (transactionType != TransactionType.ACCUMULATE && transactionType != TransactionType.REDUCE
        && transactionType != TransactionType.DIVIDEND && transactionType != TransactionType.FINANCE_COST) {
      return Reason.CASH_BOOKING;
    } else if (position.getCashaccountAmount() == null) {
      return Reason.TOTAL_MISSING;
    } else if (position.needsDividendUnitsFromHoldings()) {
      return Reason.UNITS_FROM_HOLDINGS;
    }
    return position.getUnits() == null || position.getQuotation() == null ? Reason.UNITS_OR_QUOTATION_MISSING : null;
  }

  /**
   * Replaces a quotation printed rounded by the document with the one calculated back from the total amount, when the
   * import template configures quotationDecimals. The configuration is transient and only present while the position is
   * created, so this happens once; it is cleared afterwards so that later checks in the same run leave the quotation
   * alone. A calculated quotation outside the rounding interval of the printed one keeps the printed quotation.
   *
   * @return the two quotations when they do not fit together, otherwise null
   */
  public static QuotationMismatch replaceRoundedQuotation(ImportTransactionPos position) {
    Integer decimals = position.resolveQuotationDecimals();
    position.setQuotationDecimalsMap(null);
    if (decimals == null) {
      return null;
    }
    Double printed = position.getQuotation();
    return position.replaceRoundedQuotation(decimals) ? null
        : new QuotationMismatch(printed,
            DataHelper.round(position.reverseCalculateQuotation(), BaseConstants.FID_MAX_FRACTION_DIGITS), decimals);
  }

  /**
   * Automatically accepts a small calculation difference when it lies within the rounding tolerance configured in the
   * import template (calcRounding). Such differences originate from rounding on the trading platform's document (e.g.
   * {@code 175 * 1.2546 = 219.555} booked as {@code 219.56}). When accepted, the imported amount is booked to the cash
   * account and the residual difference is later recorded on the transaction. Has no effect when the template
   * configures no tolerance, the difference is zero, or the user already decided on the difference.
   */
  public static void acceptRoundingDifference(ImportTransactionPos position) {
    if (position.getDiffCashaccountAmount() != 0.0 && position.getAcceptedTotalDiff() == null) {
      Double step = position.getCalcRoundingStep();
      if (step != null && Math.abs(position.getDiffCashaccountAmount()) <= step + ROUNDING_TOLERANCE_EPSILON) {
        position.adjustAcceptedTotalDiffToDiffTotal();
      }
    }
  }
}
