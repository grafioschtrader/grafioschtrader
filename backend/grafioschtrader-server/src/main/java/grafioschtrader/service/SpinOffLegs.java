package grafioschtrader.service;

import java.util.ArrayList;
import java.util.List;

import grafiosch.common.DataHelper;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.Transaction;
import grafioschtrader.types.SecurityActionRole;
import grafioschtrader.types.TransactionType;

/**
 * Computes and builds the cash-neutral security bookings of one securities account: a technical sale and repurchase of
 * the parent over all entitled units and one purchase per target.
 */
final class SpinOffLegs {

  /**
   * Exchange rate of a leg.
   *
   * @param pairId     the currency pair, null for the same currency
   * @param multiplier factor from the leg's currency into the other currency
   */
  record Rate(Integer pairId, double multiplier) {
  }

  /**
   * One target of the account as the amounts need it.
   *
   * @param idSecuritycurrency the target, tie-break when two child amounts are equal
   * @param ratio              target units per parent unit
   * @param close              the target close in the share basis of the ex-date
   * @param fxToParent         rate from the target currency to the parent currency on the day of the close
   * @param fxToCash           rate from the target currency to the cash account currency on the ex-date
   */
  record TargetInput(Integer idSecuritycurrency, double ratio, double close, double fxToParent, double fxToCash) {
  }

  /**
   * Cash account amounts of the legs of one account. They add up to 0 exactly.
   *
   * @param sale         the parent sale
   * @param repurchase   the parent repurchase
   * @param child        the purchase of each target, aligned with the targets
   * @param roundingDiff the deviation of each purchase from its direct conversion, null when there is none
   */
  record Amounts(double sale, double repurchase, double[] child, Double[] roundingDiff) {
  }

  /**
   * One child leg to book.
   *
   * @param security the target
   * @param units    the allotted units
   * @param close    the target close in the share basis of the ex-date
   * @param rate     the rate from the target currency to the cash account currency
   * @param amount   the cash account amount before withheld tax
   * @param diff     the rounding difference against the direct conversion, null when there is none
   * @param tax      the withheld tax in the cash account currency, 0 when none
   */
  record ChildLeg(Security security, double units, double close, Rate rate, double amount, Double diff, double tax) {
  }

  private SpinOffLegs() {
  }

  /** The theoretical parent close before the spin-off: {@code P + sum r_k * Z_k * fx_k->P}. */
  static double theoreticalParentClose(double parentClose, List<TargetInput> targets) {
    double value = parentClose;
    for (TargetInput target : targets) {
      value += target.ratio() * target.close() * target.fxToParent();
    }
    return value;
  }

  /**
   * Computes the amounts of the legs. Every child amount goes through the parent currency ({@code fx_k->P * fx_P->K}),
   * so the residue {@code D = -(S + R) - sum C_k} contains rounding only, at most {@code (m + 2) / 2} minor units. It
   * is added to the child with the largest absolute amount, on a tie to the target with the smallest id, so the result
   * does not depend on the order of recording. Each child carries its own deviation from the direct conversion
   * {@code -n_k * Z_k * fx_k->K} as rounding difference.
   *
   * @param parentUnits the entitled parent units N
   * @param parentClose the parent close P on the ex-date
   * @param targets     the targets
   * @param parentRate  the rate from the parent currency to the cash account currency on the ex-date
   * @param precision   the precision of the cash account currency
   * @return the amounts
   */
  static Amounts amounts(double parentUnits, double parentClose, List<TargetInput> targets, double parentRate,
      int precision) {
    double salePrice = theoreticalParentClose(parentClose, targets);
    double sale = DataHelper.round(parentUnits * salePrice * parentRate, precision);
    double repurchase = DataHelper.round(-parentUnits * parentClose * parentRate, precision);
    double[] child = new double[targets.size()];
    double sum = 0;
    int largest = -1;
    for (int i = 0; i < targets.size(); i++) {
      TargetInput t = targets.get(i);
      child[i] = DataHelper.round(-parentUnits * t.ratio() * t.close() * t.fxToParent() * parentRate, precision);
      sum += child[i];
      if (largest < 0 || Math.abs(child[i]) > Math.abs(child[largest]) || Math.abs(child[i]) == Math.abs(child[largest])
          && t.idSecuritycurrency() < targets.get(largest).idSecuritycurrency()) {
        largest = i;
      }
    }
    if (largest >= 0) {
      child[largest] = DataHelper.round(child[largest] + DataHelper.round(-(sale + repurchase) - sum, precision),
          precision);
    }
    Double[] roundingDiff = new Double[targets.size()];
    for (int i = 0; i < targets.size(); i++) {
      TargetInput t = targets.get(i);
      double direct = DataHelper.round(-parentUnits * t.ratio() * t.close() * t.fxToCash(), precision);
      double diff = DataHelper.round(child[i] - direct, precision);
      roundingDiff[i] = diff == 0 ? null : diff;
    }
    return new Amounts(sale, repurchase, child, roundingDiff);
  }

  /**
   * Builds the legs of one account: sale, repurchase and one purchase per target. A withheld tax lowers the cash
   * account amount of its child leg and is stored as its tax cost in the security currency, so the legs of the account
   * add up to the negative withheld tax.
   */
  static List<Transaction> book(SecurityAction action, Integer tenant, Integer application, Cashaccount cash,
      Integer idSecurityaccount, double parentUnits, double parentClose, double salePrice, double saleAmount,
      double repurchaseAmount, Rate parentRate, List<ChildLeg> children) {
    List<Transaction> legs = new ArrayList<>();
    legs.add(leg(action, tenant, application, cash, idSecurityaccount, action.getSecurityOld(), parentUnits, salePrice,
        saleAmount, parentRate, TransactionType.REDUCE, SecurityActionRole.SPIN_OFF_SALE));
    legs.add(leg(action, tenant, application, cash, idSecurityaccount, action.getSecurityOld(), parentUnits,
        parentClose, repurchaseAmount, parentRate, TransactionType.ACCUMULATE, SecurityActionRole.SPIN_OFF_REPURCHASE));
    for (ChildLeg child : children) {
      Transaction purchase = leg(action, tenant, application, cash, idSecurityaccount, child.security(), child.units(),
          child.close(), child.amount() - child.tax(), child.rate(), TransactionType.ACCUMULATE,
          SecurityActionRole.SPIN_OFF_CHILD);
      purchase.setCashaccountRoundingDiff(child.diff());
      purchase.setTaxCost(taxCost(child.tax(), child.rate()));
      legs.add(purchase);
    }
    return legs;
  }

  /** The withheld tax in the security currency, null when none was withheld. */
  static Double taxCost(double tax, Rate rate) {
    return tax > 0 ? tax / rate.multiplier() : null;
  }

  private static Transaction leg(SecurityAction action, Integer tenant, Integer application, Cashaccount cash,
      Integer idSecurityaccount, Security security, double units, double quote, double amount, Rate rate,
      TransactionType type, SecurityActionRole role) {
    Transaction transaction = new Transaction(idSecurityaccount, cash, security, amount, units, quote, type, null, null,
        null, action.getActionDate().atStartOfDay(), rate.pairId() == null ? null : rate.multiplier(), rate.pairId(),
        null, null);
    transaction.setIdTenant(tenant);
    transaction.setIdSecurityActionApp(application);
    transaction.setSecurityActionRole(role);
    transaction.setNote("System-Created");
    transaction.setSkipClosedUntilCheck(true);
    return transaction;
  }
}
