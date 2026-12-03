package grafioschtrader.instrument;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import grafioschtrader.entities.SecurityActionAllotment;
import grafioschtrader.entities.SecurityActionApplication;
import grafioschtrader.entities.Transaction;
import grafioschtrader.instrument.SpinOffAllocator.Allocation;
import grafioschtrader.instrument.SpinOffAllocator.GroupAllocation;
import grafioschtrader.instrument.SpinOffAllocator.TargetSpec;
import grafioschtrader.reportviews.DateTransactionCurrencypairMap;
import grafioschtrader.reportviews.securityaccount.CostLot;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import grafioschtrader.types.CostBasisMethod;
import grafioschtrader.types.SecurityActionRole;

/**
 * One calculation scope for the spin-off applications and lot allocations used by a report. Parent history is loaded at
 * most once per instrument and replayed only up to the ex-date. The allocation of an application is computed once per
 * securities account for all targets together, from the parent state immediately before the ex-date.
 */
public final class SpinOffContext {
  private final SecurityCalcService calculator;
  private final Integer tenant;
  private final Set<Integer> accounts;
  private Map<Integer, SecurityActionApplication> applications;
  private final Map<Integer, List<Transaction>> history = new HashMap<>();
  private final Map<Integer, List<Transaction>> legs = new HashMap<>();
  private final Map<FxKey, Double> rates = new HashMap<>();
  private final Map<Integer, Map<Integer, GroupAllocation>> allocations = new HashMap<>();

  SpinOffContext(SecurityCalcService calculator, Integer tenant, Set<Integer> accounts) {
    this.calculator = calculator;
    this.tenant = tenant;
    this.accounts = accounts;
  }

  /**
   * The allocation a leg reads: for the parent sale the whole cost removed for all targets and the remaining parent
   * lots, for a child purchase what its target receives.
   */
  Allocation allocation(Transaction leg, SecurityPositionSummary inMemoryParent, boolean excludeDivTax,
      DateTransactionCurrencypairMap currencyMap, CostBasisMethods methods, double units) {
    Integer applicationId = leg.getIdSecurityActionApp();
    Integer account = leg.getIdSecurityaccount();
    if (applicationId == null || tenant == null) {
      return missing(leg, methods, units);
    }
    if (applications == null) {
      applications = calculator.spinOffApplications(tenant);
    }
    SecurityActionApplication application = applications.get(applicationId);
    if (application == null || application.getSecurityAction().getAllotments().isEmpty()) {
      return missing(leg, methods, units);
    }
    // Explicit get/put allows an earlier event to fill a different entry during private replay.
    Map<Integer, GroupAllocation> byAccount = allocations.get(applicationId);
    if (byAccount == null) {
      byAccount = resolve(application, inMemoryParent, excludeDivTax, currencyMap, methods);
      allocations.put(applicationId, byAccount);
    }
    GroupAllocation group = byAccount.get(account);
    Allocation result = group == null ? null
        : leg.getSecurityActionRole() == SecurityActionRole.SPIN_OFF_SALE ? group.parentView()
            : group.targets().get(leg.getSecurity().getIdSecuritycurrency());
    return result == null ? missing(leg, methods, units) : result;
  }

  /**
   * Computes the group allocation of every securities account of an application. Each group starts from the parent sale
   * of the account, whose units are the entitled parent units N. A target without a child booking in the account, or
   * without an exchange rate from the parent currency, takes no part and leaves the group incomplete.
   */
  private Map<Integer, GroupAllocation> resolve(SecurityActionApplication application,
      SecurityPositionSummary inMemoryParent, boolean excludeDivTax, DateTransactionCurrencypairMap currencyMap,
      CostBasisMethods methods) {
    var action = application.getSecurityAction();
    var parent = action.getSecurityOld();
    LocalDate date = action.getActionDate();
    List<Transaction> actionLegs = legs.computeIfAbsent(application.getId(), calculator::spinOffLegs);
    String main = currencyMap == null ? null : currencyMap.getMainCurrency();
    SecurityPositionSummary state = inMemoryParent;
    if (state == null) {
      List<Transaction> before = history.computeIfAbsent(parent.getId(), id -> calculator.spinOffHistory(tenant, id))
          .stream().filter(t -> inScope(t) && t.getTransactionDate().isBefore(date)).toList();
      state = calculator.spinOffParentState(parent, before, excludeDivTax, currencyMap, methods, this);
    }
    Map<Integer, GroupAllocation> result = new HashMap<>();
    int parentPrecision = calculator.spinOffPrecision(parent.getCurrency());
    Double parentRate = main == null ? null : rate(parent.getCurrency(), main, date);
    double parentFactor = calculator.spinOffSplitFactor(parent.getId(), date, currencyMap);
    for (Transaction sale : actionLegs) {
      if (sale.getSecurityActionRole() == SecurityActionRole.SPIN_OFF_SALE && inScope(sale)) {
        Integer account = sale.getIdSecurityaccount();
        List<TargetSpec> targets = targetSpecs(action.getAllotments(), actionLegs, account, date, currencyMap,
            parent.getCurrency());
        GroupAllocation group = SpinOffAllocator.allocateGroup(state, account, methods.forAccount(account),
            sale.getUnits() * parentFactor, targets, parentRate, parentPrecision);
        boolean partial = targets.size() < action.getAllotments().size();
        result.put(account,
            partial ? new GroupAllocation(group.allocatedCostTotal(), group.parentLotsAfter(), group.targets(), true)
                : group);
      }
    }
    return result;
  }

  /** The targets of an account that take part in its group: those with a child booking and an exchange rate. */
  private List<TargetSpec> targetSpecs(List<SecurityActionAllotment> allotments, List<Transaction> actionLegs,
      Integer account, LocalDate date, DateTransactionCurrencypairMap currencyMap, String parentCurrency) {
    List<TargetSpec> targets = new ArrayList<>();
    for (SecurityActionAllotment allotment : allotments) {
      Integer target = allotment.getIdSecurityNew();
      Transaction childLeg = actionLegs.stream()
          .filter(t -> t.getSecurityActionRole() == SecurityActionRole.SPIN_OFF_CHILD
              && account.equals(t.getIdSecurityaccount()) && target.equals(t.getSecurity().getIdSecuritycurrency()))
          .findFirst().orElse(null);
      String childCurrency = allotment.getSecurityNew().getCurrency();
      double fx = rate(parentCurrency, childCurrency, date);
      if (childLeg != null && fx > 0) {
        targets.add(new TargetSpec(target, allotment.getCostAllocation(), fx,
            childLeg.getUnits() * calculator.spinOffSplitFactor(target, date, currencyMap),
            calculator.spinOffPrecision(childCurrency), childLeg));
      }
    }
    return targets;
  }

  private boolean inScope(Transaction t) {
    return accounts == null || accounts.contains(t.getIdSecurityaccount());
  }

  record FxKey(String from, String to, LocalDate date) {
  }

  /**
   * Closing rate of a currency pair on a day, 1 for the same currency and 0 when the pair has no close that day. Rates
   * are cached for the lifetime of the context.
   */
  public double rate(String from, String to, LocalDate date) {
    return from.equals(to) ? 1 : rates.computeIfAbsent(new FxKey(from, to, date), calculator::spinOffRate);
  }

  private Allocation missing(Transaction leg, CostBasisMethods methods, double units) {
    List<CostLot> inherited = leg.getSecurityActionRole() == SecurityActionRole.SPIN_OFF_CHILD
        && methods.forAccount(leg.getIdSecurityaccount()) != CostBasisMethod.AVERAGE_COST
            ? List.of(new CostLot(leg.getId(), null, leg.getTransactionTime(), null, units, 0, true))
            : List.of();
    return new Allocation(0, 0, List.of(), inherited, 0, true);
  }
}
