package grafioschtrader.service;

import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;

import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.types.IsinChangePriceSource;

/**
 * Price of one old unit at which an ISIN change books its sale of the old and its purchase of the new security.
 * <p>
 * The closing price of the old security on the action date is the first choice. A fund merger, however, often takes
 * place days after the last trading day of the old fund, so this quote does not exist. When the action carries the
 * price of the cash settlement of fractions, the exchange value of one old unit follows from it and the conversion
 * ratio. Otherwise the last closing price before the action date is taken, but only when the price history of the old
 * security ends there; a gap in a history that continues after the action date is a data error and has no price.
 * </p>
 *
 * @param price     price of one old unit in the share basis traded on the action date
 * @param source    where the price comes from
 * @param quoteDate date of the closing price used, null for the exchange value of the fraction price
 */
public record IsinChangePairPrice(double price, IsinChangePriceSource source, LocalDate quoteDate) {

  /**
   * Determines the price of the pair.
   *
   * @param action          the ISIN change with action date, conversion ratio and fraction price
   * @param latestQuote     the latest quote of the old security on or before the action date, null when there is none
   * @param quoteAfter      whether the old security has a quote after the action date
   * @param splitFactor     factor converting a quote of the old security to the share basis traded on the action date,
   *                        the product of its splits after that date
   * @param sameCurrency    whether old and new security are traded in the same currency; the fraction price is in the
   *                        currency of the new security and can only price the old units without conversion
   * @return the price and its source, empty when none of the three sources applies
   */
  static Optional<IsinChangePairPrice> resolve(SecurityAction action, Historyquote latestQuote, boolean quoteAfter,
      double splitFactor, boolean sameCurrency) {
    LocalDate actionDate = action.getActionDate();
    if (latestQuote != null && latestQuote.getDate().equals(actionDate)) {
      return Optional.of(ofQuote(latestQuote, splitFactor, IsinChangePriceSource.CLOSE_ON_ACTION_DATE));
    }
    if (action.getFractionPrice() != null && sameCurrency) {
      return Optional.of(new IsinChangePairPrice(DataBusinessHelper.round(exchangeValue(action)),
          IsinChangePriceSource.FRACTION_EXCHANGE_VALUE, null));
    }
    if (latestQuote != null && !quoteAfter) {
      return Optional.of(ofQuote(latestQuote, splitFactor, IsinChangePriceSource.LAST_CLOSE_BEFORE));
    }
    return Optional.empty();
  }

  /**
   * Whether the old and the new security of an ISIN change are traded in the same currency.
   */
  static boolean sameCurrency(SecurityAction action) {
    return action.getSecurityNew() != null
        && Objects.equals(action.getSecurityOld().getCurrency(), action.getSecurityNew().getCurrency());
  }

  /**
   * Value of one old unit at the fraction price: one old unit becomes {@code toFactor / fromFactor} new units.
   */
  private static double exchangeValue(SecurityAction action) {
    return action.getFromFactor() == null ? action.getFractionPrice()
        : action.getFractionPrice() * action.getToFactor() / action.getFromFactor();
  }

  private static IsinChangePairPrice ofQuote(Historyquote quote, double splitFactor, IsinChangePriceSource source) {
    return new IsinChangePairPrice(DataBusinessHelper.round(quote.getClose() * splitFactor), source, quote.getDate());
  }
}
