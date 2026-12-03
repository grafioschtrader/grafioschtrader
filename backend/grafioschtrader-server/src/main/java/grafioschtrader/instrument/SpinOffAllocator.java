package grafioschtrader.instrument;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import grafiosch.common.DataHelper;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.entities.Transaction;
import grafioschtrader.reportviews.securityaccount.CostLedger;
import grafioschtrader.reportviews.securityaccount.CostLot;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import grafioschtrader.types.CostBasisMethod;

/**
 * Determines, for one securities account, the cost a spin-off removes from the parent and the lots every target
 * receives. All targets take their share from the same parent state immediately before the ex-date, so the order of
 * recording does not matter.
 */
final class SpinOffAllocator {
  /**
   * What one target receives.
   *
   * @param allocatedCost   the cost removed from the parent for this target, in the parent currency
   * @param childCost       that cost converted into the target currency
   * @param parentLotsAfter unused for a target, empty
   * @param childLots       the inherited lots, empty on average cost
   * @param childInvestedMC the main currency amount of the inherited cost
   * @param incomplete      whether the inherited cost is incomplete
   */
  record Allocation(double allocatedCost, double childCost, List<CostLot> parentLotsAfter, List<CostLot> childLots,
      double childInvestedMC, boolean incomplete) {
  }

  /**
   * One target of the group.
   *
   * @param idTarget       the target security, tie-break of the rounding
   * @param q              its economic allocation
   * @param fx             rate from the parent currency to the target currency on the ex-date
   * @param childUnits     the allotted units in the share basis of the report
   * @param childPrecision the precision of the target currency
   * @param childLeg       the child booking of the account
   */
  record TargetSpec(Integer idTarget, double q, double fx, double childUnits, int childPrecision,
      Transaction childLeg) {
  }

  /**
   * What the spin-off does in one securities account.
   *
   * @param allocatedCostTotal the cost removed from the parent for all targets together
   * @param parentLotsAfter    the parent lots with their remaining cost, empty on average cost
   * @param targets            what each target receives, by target security
   * @param incomplete         whether the cost of the parent was not fully known
   */
  record GroupAllocation(double allocatedCostTotal, List<CostLot> parentLotsAfter, Map<Integer, Allocation> targets,
      boolean incomplete) {

    /** The view of the parent sale: the whole removed cost and the remaining parent lots. */
    Allocation parentView() {
      return new Allocation(allocatedCostTotal, 0, parentLotsAfter, List.of(), 0, incomplete);
    }
  }

  private SpinOffAllocator() {
  }

  /**
   * Allocates the parent's cost of one account to all targets.
   *
   * @param parent            the parent position immediately before the ex-date
   * @param idSecurityaccount the securities account
   * @param method            the cost basis method of the account
   * @param parentUnits       the entitled parent units N in the share basis of the report
   * @param targets           the targets with a child booking in the account
   * @param parentRate        rate from the parent currency to the main currency, null without a main currency
   * @param parentPrecision   the precision of the parent currency
   */
  static GroupAllocation allocateGroup(SecurityPositionSummary parent, Integer idSecurityaccount,
      CostBasisMethod method, double parentUnits, List<TargetSpec> targets, Double parentRate, int parentPrecision) {
    if (method == CostBasisMethod.AVERAGE_COST) {
      return averageCost(parent, parentUnits, targets, parentRate, parentPrecision);
    }
    CostLedger ledger = parent.getCostLedger(idSecurityaccount);
    List<CostLot> lots = ledger == null ? List.of() : ledger.getLots();
    double knownUnits = ledger == null ? 0 : ledger.getUnits();
    double[] lotCosts = lots.stream().mapToDouble(lot -> Math.max(lot.cost, 0)).toArray();
    double[] shares = SpinOffCostDistribution.targetShares(allocations(targets), ids(targets),
        ledger == null ? 0 : ledger.getCost(), parentPrecision);
    double[][] moved = SpinOffCostDistribution.distributeTargets(shares, ids(targets), lotCosts, parentPrecision);

    Map<Integer, Allocation> result = new HashMap<>();
    double total = 0;
    boolean incomplete = lots.stream().anyMatch(lot -> lot.incomplete);
    for (int k = 0; k < targets.size(); k++) {
      Allocation allocation = targetLots(parent, lots, moved[k], targets.get(k), parentUnits, knownUnits,
          parentPrecision);
      result.put(targets.get(k).idTarget(), allocation);
      total += allocation.allocatedCost();
      incomplete |= allocation.incomplete();
    }
    List<CostLot> parentLots = new ArrayList<>();
    for (int i = 0; i < lots.size(); i++) {
      double removed = 0;
      for (double[] part : moved) {
        removed += part[i];
      }
      CostLot lot = lots.get(i);
      parentLots.add(lot.withAmount(lot.units, lot.cost - removed));
    }
    return new GroupAllocation(DataHelper.round(total, parentPrecision), parentLots, result, incomplete);
  }

  /**
   * Average cost: the cost basis C is the share of the entitled units in the pool of all average cost accounts, and
   * each target receives its part of {@code A = round(sum q_k * C)}.
   */
  private static GroupAllocation averageCost(SecurityPositionSummary parent, double parentUnits,
      List<TargetSpec> targets, Double parentRate, int parentPrecision) {
    double poolUnits = parent.averageUnits();
    double base = poolUnits > 0 ? parentUnits / poolUnits * parent.averageCost() : 0;
    double[] shares = SpinOffCostDistribution.targetShares(allocations(targets), ids(targets), base, parentPrecision);
    Map<Integer, Allocation> result = new HashMap<>();
    double total = 0;
    for (int k = 0; k < targets.size(); k++) {
      TargetSpec target = targets.get(k);
      result.put(target.idTarget(),
          new Allocation(shares[k], DataHelper.round(shares[k] * target.fx(), target.childPrecision()), List.of(),
              List.of(), parentRate == null ? 0 : shares[k] * parentRate, poolUnits <= 0));
      total += shares[k];
    }
    return new GroupAllocation(DataHelper.round(total, parentPrecision), List.of(), result, poolUnits <= 0);
  }

  private static double[] allocations(List<TargetSpec> targets) {
    return targets.stream().mapToDouble(TargetSpec::q).toArray();
  }

  private static Integer[] ids(List<TargetSpec> targets) {
    return targets.stream().map(TargetSpec::idTarget).toArray(Integer[]::new);
  }

  /**
   * Builds the lots one target receives from the moved parts of the parent lots. Each lot keeps its origin, its
   * purchase time and the units {@code lot.units / N * n_k}; its main currency amount stays at the rate of the parent
   * lot. Target units the parent lots do not cover become an incomplete lot.
   */
  private static Allocation targetLots(SecurityPositionSummary parent, List<CostLot> lots, double[] moved,
      TargetSpec target, double parentUnits, double knownUnits, int parentPrecision) {
    Transaction child = target.childLeg();
    double allocated = SpinOffCostDistribution.sum(moved, parentPrecision);
    double childCost = DataHelper.round(allocated * target.fx(), target.childPrecision());
    double[] converted = SpinOffCostDistribution.distribute(childCost, moved, null, target.childPrecision());
    String childCurrency = child.getSecurity().getCurrency();
    List<CostLot> childLots = new ArrayList<>();
    double inheritedMain = 0;
    boolean incomplete = false;
    for (int i = 0; i < lots.size(); i++) {
      CostLot lot = lots.get(i);
      Double rate = Objects.equals(parent.mainCurrency, parent.getSecurity().getCurrency()) ? Double.valueOf(1)
          : lot.exchangeRate;
      double movedMain = rate == null ? 0 : moved[i] * rate;
      Double inheritedRate = rate == null || converted[i] == 0 || childCurrency.equals(parent.mainCurrency) ? null
          : movedMain / converted[i];
      inheritedMain += movedMain;
      incomplete |= lot.incomplete;
      Integer origin = lot.originIdTransaction == null ? lot.idTransaction : lot.originIdTransaction;
      childLots.add(new CostLot(child.getId(), origin, lot.transactionTime, inheritedRate,
          parentUnits > 0 ? lot.units / parentUnits * target.childUnits() : 0, converted[i], lot.incomplete, moved[i]));
    }
    double uncovered = target.childUnits() - childLots.stream().mapToDouble(lot -> lot.units).sum();
    if (DataBusinessHelper.round(parentUnits - knownUnits) > 0 && DataBusinessHelper.round(uncovered) > 0) {
      childLots.add(new CostLot(child.getId(), null, child.getTransactionTime(), null, uncovered, 0, true, 0.0));
      incomplete = true;
    }
    return new Allocation(allocated, childCost, List.of(), childLots, inheritedMain, incomplete);
  }
}
