package grafioschtrader.service;

import java.util.ArrayList;
import java.util.List;

import grafiosch.common.DataHelper;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.Transaction;
import grafioschtrader.service.SpinOffLegs.Rate;
import grafioschtrader.types.TransactionType;

/**
 * Amounts and bookings of a merger in one securities account, without database access. The old position is sold at the
 * value of the consideration, the cash part plus the successor units at the successor's close, and the successor units
 * are bought at that close. The cash account therefore receives exactly the cash part. A fraction of the successor paid
 * in cash is sold at the fraction price. Sale and purchase are tagged with the application like the pair of an ISIN
 * change and carry no role, because a role marks a spin-off leg.
 */
final class MergerLegs {

  private MergerLegs() {
  }

  /**
   * The amounts of one securities account, positive as an inflow to the cash account.
   *
   * @param cashPart         C, the cash part credited to the cash account
   * @param sale             S, the amount of the sale of the old position
   * @param saleQuote        q, the price per old unit at which the old position is sold, in the old currency
   * @param saleRoundingDiff the deviation of the sale from the direct conversion of its units and price, calculated
   *                         minus booked, null when there is none
   * @param successorUnits   the units of the successor, fraction included; 0 for a merger in cash only
   * @param purchase         B, the amount of the purchase of the successor, negative
   * @param fraction         the fraction of the successor that is sold, 0 when there is none
   * @param fractionAmount   F, the amount of the sale of the fraction
   */
  record Amounts(double cashPart, double sale, double saleQuote, Double saleRoundingDiff, double successorUnits,
      double purchase, double fraction, double fractionAmount) {
  }

  /**
   * Calculates the amounts of one securities account.
   *
   * @param units          n, the entitled old units at the end of the day before the action date
   * @param cashAmount     c, the cash per old unit in the old currency, 0 without cash part
   * @param ratio          r, successor units per old unit, 0 for a merger in cash only
   * @param successorClose Z, the successor's close in the share basis of the action date, ignored without successor
   * @param fractionPrice  the price at which a fraction of the successor is settled, null when fractions are delivered
   * @param fxOldToCash    the rate from the old currency to the currency of the cash account
   * @param fxNewToCash    the rate from the successor currency to the currency of the cash account
   * @param fxNewToOld     the rate from the successor currency to the old currency
   * @param precision      the number of decimals of the cash account currency
   * @return the amounts
   */
  static Amounts amounts(double units, double cashAmount, double ratio, double successorClose, Double fractionPrice,
      double fxOldToCash, double fxNewToCash, double fxNewToOld, int precision) {
    double cashPart = DataHelper.round(units * cashAmount * fxOldToCash, precision);
    double successorUnits = units * ratio;
    double purchase = ratio > 0 ? DataHelper.round(-successorUnits * successorClose * fxNewToCash, precision) : 0;
    double sale = DataHelper.round(cashPart - purchase, precision);
    double saleQuote = cashAmount + (ratio > 0 ? ratio * successorClose * fxNewToOld : 0);
    double diff = DataHelper.round(DataHelper.round(units * saleQuote * fxOldToCash, precision) - sale, precision);
    double fraction = ratio > 0 ? SecurityActionService.fractionToSettle(successorUnits, fractionPrice) : 0;
    double fractionAmount = fraction > 0 ? DataHelper.round(fraction * fractionPrice * fxNewToCash, precision) : 0;
    return new Amounts(cashPart, sale, saleQuote, diff == 0 ? null : diff, successorUnits, purchase, fraction,
        fractionAmount);
  }

  /**
   * Builds the bookings of one securities account in the order sale, purchase, fraction. The purchase is absent for a
   * merger in cash only, the fraction when there is none. Sale and purchase are connected to each other only after they
   * have been saved, because the connection needs both ids.
   *
   * @param action            the merger
   * @param tenant            the tenant
   * @param application       the application the bookings belong to
   * @param cash              the cash account
   * @param idSecurityaccount the securities account
   * @param units             n, the entitled old units
   * @param successorClose    Z, the price of the purchase
   * @param amounts           the amounts of the account
   * @param oldRate           the rate and pair from the old currency to the cash account currency
   * @param newRate           the rate and pair from the successor currency to the cash account currency
   * @return the bookings
   */
  static List<Transaction> book(SecurityAction action, Integer tenant, Integer application, Cashaccount cash,
      Integer idSecurityaccount, double units, double successorClose, Amounts amounts, Rate oldRate, Rate newRate) {
    List<Transaction> legs = new ArrayList<>();
    Transaction sale = leg(action, tenant, application, cash, idSecurityaccount, action.getSecurityOld(), units,
        amounts.saleQuote(), amounts.sale(), oldRate, TransactionType.REDUCE);
    sale.setCashaccountRoundingDiff(amounts.saleRoundingDiff());
    legs.add(sale);
    Security successor = action.getSecurityNew();
    if (successor != null) {
      legs.add(leg(action, tenant, application, cash, idSecurityaccount, successor, amounts.successorUnits(),
          successorClose, amounts.purchase(), newRate, TransactionType.ACCUMULATE));
      if (amounts.fraction() > 0) {
        legs.add(leg(action, tenant, application, cash, idSecurityaccount, successor, amounts.fraction(),
            action.getFractionPrice(), amounts.fractionAmount(), newRate, TransactionType.REDUCE));
      }
    }
    return legs;
  }

  private static Transaction leg(SecurityAction action, Integer tenant, Integer application, Cashaccount cash,
      Integer idSecurityaccount, Security security, double units, double quote, double amount, Rate rate,
      TransactionType type) {
    Transaction transaction = new Transaction(idSecurityaccount, cash, security, amount, units, quote, type, null, null,
        null, action.getActionDate().atStartOfDay(), rate.pairId() == null ? null : rate.multiplier(), rate.pairId(),
        null, null);
    transaction.setIdTenant(tenant);
    transaction.setIdSecurityActionApp(application);
    transaction.setNote(IsinChangePairDetector.SYSTEM_CREATED);
    transaction.setSkipClosedUntilCheck(true);
    return transaction;
  }
}
