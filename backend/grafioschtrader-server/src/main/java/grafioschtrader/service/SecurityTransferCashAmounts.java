package grafioschtrader.service;

import grafiosch.BaseConstants;
import grafiosch.common.DataHelper;

/**
 * The cash amounts of the four bookings of a security transfer. The sale credits the source cash account with the
 * value of the units at the closing price, converted into that account's currency; the purchase debits the target
 * cash account with the same value converted into its currency. The cash transfer between the two accounts moves
 * exactly these amounts, so that each cash account ends with the balance it had before.
 *
 * <p>
 * Between two currencies the rate of the cash transfer is derived from the two amounts and rounded to
 * {@link BaseConstants#FID_MAX_FRACTION_DIGITS}. {@code CashAccountTransfer} recomputes the withdrawal from the deposit
 * with that rounded rate and accepts no difference. For a large amount or a small rate (Japanese yen into Swiss francs)
 * the recomputed withdrawal can miss the converted sale value by a minor unit or more. The sale is then booked with the
 * recomputed amount and its difference to the converted value is accepted as a rounding difference of the sale, so
 * both cash accounts still end unchanged.
 * </p>
 *
 * @param sellAmount        amount credited by the sale and withdrawn by the cash transfer, in the source cash account
 *                          currency, rounded to its precision
 * @param buyAmount         amount debited by the purchase and deposited by the cash transfer, in the target cash
 *                          account currency, rounded to its precision; positive
 * @param transferRate      exchange rate of the cash transfer from the source to the target cash account currency, or
 *                          {@code null} when both accounts have the same currency
 * @param sellRoundingDiff  absolute difference between {@code sellAmount} and the converted sale value, to be accepted
 *                          as rounding difference of the sale, or {@code null} when there is none
 */
public record SecurityTransferCashAmounts(double sellAmount, double buyAmount, Double transferRate,
    Double sellRoundingDiff) {

  /**
   * Computes the amounts of a transfer.
   *
   * @param units           transferred units
   * @param closePrice      closing price of the security on the transfer date, in the security currency
   * @param sellRate        rate security currency → source cash account currency, {@code null} when they are equal
   * @param buyRate         rate security currency → target cash account currency, {@code null} when they are equal
   * @param sourcePrecision fraction digits of the source cash account currency
   * @param targetPrecision fraction digits of the target cash account currency
   * @param sameCurrency    whether the source and the target cash account have the same currency
   * @return the amounts of the sale, the purchase and the rate of the cash transfer
   */
  public static SecurityTransferCashAmounts of(double units, double closePrice, Double sellRate, Double buyRate,
      int sourcePrecision, int targetPrecision, boolean sameCurrency) {
    double value = units * closePrice;
    double sellValue = DataHelper.round(value * (sellRate == null ? 1.0 : sellRate), sourcePrecision);
    if (sameCurrency) {
      return new SecurityTransferCashAmounts(sellValue, sellValue, null, null);
    }
    double buyAmount = DataHelper.round(value * (buyRate == null ? 1.0 : buyRate), targetPrecision);
    double transferRate = DataHelper.round(buyAmount / sellValue, BaseConstants.FID_MAX_FRACTION_DIGITS);
    double sellAmount = DataHelper.round(buyAmount / transferRate, sourcePrecision);
    Double sellRoundingDiff = sellAmount == sellValue ? null
        : DataHelper.round(Math.abs(sellAmount - sellValue), sourcePrecision);
    return new SecurityTransferCashAmounts(sellAmount, buyAmount, transferRate, sellRoundingDiff);
  }
}
