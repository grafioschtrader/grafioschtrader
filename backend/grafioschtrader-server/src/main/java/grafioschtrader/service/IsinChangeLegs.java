package grafioschtrader.service;

import java.util.ArrayList;
import java.util.List;

import grafiosch.common.DataHelper;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.Transaction;
import grafioschtrader.service.SpinOffLegs.Rate;
import grafioschtrader.types.TransactionType;

/**
 * Amounts and bookings of an ISIN change in one securities account, without database access. The old position is sold
 * and the converted units of the successor are bought for the same amount, so the pair leaves the cash account
 * unchanged. A fraction of the successor paid in cash is sold at the fraction price. All legs are booked at noon: a
 * split of the same day counts from midnight on and has converted the position before it is sold.
 */
final class IsinChangeLegs {

  /** Hour of the day at which every leg is booked. */
  static final int BOOKING_HOUR = 12;

  private IsinChangeLegs() {
  }

  /**
   * The amounts of one securities account in the currency of the cash account, positive as an inflow.
   *
   * @param amount         the amount of the sale; the purchase has the same amount with the opposite sign
   * @param successorUnits the units of the successor, fraction included
   * @param fraction       the fraction of the successor that is sold, 0 when there is none
   */
  record Amounts(double amount, double successorUnits, double fraction) {
  }

  /**
   * The part of a fraction that belongs to one owner of the units.
   *
   * @param idAlgoStrategy the strategy that owns the units, null for units without a strategy
   * @param units          for the owners the converted units, for the result the part of the fraction
   */
  record OwnerUnits(Integer idAlgoStrategy, double units) {
  }

  /**
   * Calculates the amounts of one securities account.
   *
   * @param units         the old units at the end of the day before the action, in the share basis of the action date
   * @param oldPrice      the price of one old unit in the same share basis
   * @param terms         the conversion of the ISIN change
   * @param fractionPrice the price at which a fraction of the successor is settled, null when fractions are delivered
   * @param fxToCash      the rate from the security currency to the currency of the cash account
   * @param precision     the number of decimals of the cash account currency
   * @return the amounts
   */
  static Amounts amounts(double units, double oldPrice, SecurityActionTerms terms, Double fractionPrice,
      double fxToCash, int precision) {
    double successorUnits = terms.convertUnits(units);
    return new Amounts(DataHelper.round(units * oldPrice * fxToCash, precision), successorUnits,
        SecurityActionService.fractionToSettle(successorUnits, fractionPrice));
  }

  /**
   * Splits the fraction of a securities account among the owners of its units in proportion to their converted units.
   * The last owner takes the rounding remainder, so the parts always add up to the fraction.
   *
   * @param fraction the fraction of the securities account
   * @param owners   the owners with their converted units; an owner without units gets no part
   * @return one part per owner, empty when there is no fraction
   */
  static List<OwnerUnits> fractionParts(double fraction, List<OwnerUnits> owners) {
    List<OwnerUnits> holding = owners.stream().filter(owner -> owner.units() > 0).toList();
    double total = holding.stream().mapToDouble(OwnerUnits::units).sum();
    List<OwnerUnits> parts = new ArrayList<>();
    if (fraction <= 0) {
      return parts;
    }
    double remaining = fraction;
    for (int i = 0; i < holding.size(); i++) {
      OwnerUnits owner = holding.get(i);
      double part = DataBusinessHelper
          .round(i == holding.size() - 1 ? remaining : fraction * owner.units() / total);
      remaining -= part;
      if (part > 0) {
        parts.add(new OwnerUnits(owner.idAlgoStrategy(), part));
      }
    }
    return parts;
  }

  /**
   * Builds the bookings of one securities account in the order sale, purchase, fraction. Sale and purchase are
   * connected to each other only after they have been saved, because the connection needs both ids.
   *
   * @param action            the ISIN change
   * @param tenant            the tenant
   * @param application       the application the bookings belong to
   * @param cash              the cash account
   * @param idSecurityaccount the securities account
   * @param units             the old units
   * @param oldPrice          the price of one old unit
   * @param newPrice          the price of one unit of the successor of the same total value
   * @param amounts           the amounts of the account
   * @param rate              the rate and pair from the security currency to the cash account currency
   * @param parts             the parts of the fraction per owner, see {@link #fractionParts}
   * @param precision         the number of decimals of the cash account currency
   * @return the bookings
   */
  static List<Transaction> book(SecurityAction action, Integer tenant, Integer application, Cashaccount cash,
      Integer idSecurityaccount, double units, double oldPrice, double newPrice, Amounts amounts, Rate rate,
      List<OwnerUnits> parts, int precision) {
    List<Transaction> legs = new ArrayList<>();
    legs.add(leg(action, tenant, application, cash, idSecurityaccount, action.getSecurityOld(), units, oldPrice,
        amounts.amount(), rate, TransactionType.REDUCE));
    legs.add(leg(action, tenant, application, cash, idSecurityaccount, action.getSecurityNew(),
        amounts.successorUnits(), newPrice, -amounts.amount(), rate, TransactionType.ACCUMULATE));
    for (OwnerUnits part : parts) {
      double amount = DataHelper.round(part.units() * action.getFractionPrice() * rate.multiplier(), precision);
      Transaction sale = leg(action, tenant, application, cash, idSecurityaccount, action.getSecurityNew(),
          part.units(), action.getFractionPrice(), amount, rate, TransactionType.REDUCE);
      sale.setIdAlgoStrategy(part.idAlgoStrategy());
      legs.add(sale);
    }
    return legs;
  }

  /**
   * Connects the sale and the purchase of a saved pair with each other.
   *
   * @param legs the saved bookings of one securities account in the order of {@link #book}
   */
  static void connectPair(List<Transaction> legs) {
    legs.get(0).setConnectedIdTransaction(legs.get(1).getIdTransaction());
    legs.get(1).setConnectedIdTransaction(legs.get(0).getIdTransaction());
  }

  private static Transaction leg(SecurityAction action, Integer tenant, Integer application, Cashaccount cash,
      Integer idSecurityaccount, Security security, double units, double quote, double amount, Rate rate,
      TransactionType type) {
    Transaction transaction = new Transaction(idSecurityaccount, cash, security, amount, units, quote, type, null, null,
        null, action.getActionDate().atTime(BOOKING_HOUR, 0), rate.pairId() == null ? null : rate.multiplier(),
        rate.pairId(), null, null);
    transaction.setIdTenant(tenant);
    transaction.setIdSecurityActionApp(application);
    transaction.setNote(IsinChangePairDetector.SYSTEM_CREATED);
    transaction.setSkipClosedUntilCheck(true);
    return transaction;
  }
}
