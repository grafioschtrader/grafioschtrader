package grafioschtrader.instrument;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionAllotment;
import grafioschtrader.entities.SecurityActionApplication;
import grafioschtrader.entities.Transaction;
import grafioschtrader.instrument.SpinOffAllocator.Allocation;
import grafioschtrader.instrument.SpinOffAllocator.GroupAllocation;
import grafioschtrader.instrument.SpinOffAllocator.TargetSpec;
import grafioschtrader.reportviews.DateTransactionCurrencypairMap;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import grafioschtrader.reportviews.transaction.SecurityTransactionSummary;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.SecurityActionApplicationJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CostBasisMethod;
import grafioschtrader.types.SecurityActionRole;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.SpinOffTaxTreatmentDe;
import grafioschtrader.types.TransactionType;

/**
 * Cost the parent of a spin-off hands to its targets. The parent holds lot A of 60 units at 50 (3000) and lot B of 40
 * units at 70 (2800), 5800 in all.
 */
class SpinOffAllocatorTest {
  private static final LocalDate A = LocalDate.of(2008, 5, 2);
  private static final LocalDate B = LocalDate.of(2015, 3, 10);
  private static final LocalDate EX = LocalDate.of(2026, 3, 2);
  private static final LocalDate END = EX.plusDays(10);

  private final Security parent = equity(1, "USD");
  private final Security child = equity(2, "USD");
  private final Security second = equity(3, "USD");
  private final SecurityCalcService calculator = new SecurityCalcService();
  private final TransactionJpaRepository transactions = mock(TransactionJpaRepository.class);
  private final CurrencypairJpaRepository pairs = mock(CurrencypairJpaRepository.class);
  private final Map<String, Integer> precision = new HashMap<>(Map.of("USD", 2, "CHF", 2, "EUR", 2));
  private final DateTransactionCurrencypairMap dates = new DateTransactionCurrencypairMap(END, true);
  private final CostBasisMethods fifo = CostBasisMethods.all(CostBasisMethod.FIFO);
  private final SecurityAction action = new SecurityAction();

  @BeforeEach
  void setup() {
    SecurityActionApplicationJpaRepository apps = mock(SecurityActionApplicationJpaRepository.class);
    SecuritysplitJpaRepository splits = mock(SecuritysplitJpaRepository.class);
    GlobalparametersService parameters = mock(GlobalparametersService.class);
    when(parameters.getCurrencyPrecision()).thenReturn(precision);
    when(parameters.getPrecisionForCurrency("USD")).thenReturn(2);
    when(parameters.getPrecisionForCurrency("CHF")).thenReturn(2);
    for (int id = 1; id <= 3; id++) {
      when(splits.getSecuritysplitMapByIdSecuritycurrency(id)).thenReturn(Map.of());
    }
    ReflectionTestUtils.setField(calculator, "spinOffApplications", apps);
    ReflectionTestUtils.setField(calculator, "spinOffTransactions", transactions);
    ReflectionTestUtils.setField(calculator, "spinOffSplits", splits);
    ReflectionTestUtils.setField(calculator, "spinOffPairs", pairs);
    ReflectionTestUtils.setField(calculator, "globalparametersService", parameters);
    action.setActionType(SecurityActionType.SPIN_OFF);
    action.setSecurityOld(parent);
    action.setActionDate(EX);
    action.setAllotments(List.of(allotment(child, 4, 1, 0.20)));
    SecurityActionApplication application = new SecurityActionApplication();
    application.setIdSecurityActionApp(99);
    application.setSecurityAction(action);
    when(apps.findByIdTenant(1)).thenReturn(List.of(application));
    when(transactions.findByIdTenantAndIdSecurity(1, 1)).thenReturn(List.of(parentA(), parentB()));
    when(transactions.findByIdSecurityActionApp(99)).thenReturn(List.of(saleLeg(), childLeg()));
  }

  @Test
  void laterSalesUseInheritedLotsInBothCombinedAndChildOnlyViews() {
    Transaction childSale = trade(child, EX.plusDays(1), 10, 50, 21, TransactionType.REDUCE);
    Transaction parentSale = trade(parent, EX.plusDays(1), 50, 70, 20, TransactionType.REDUCE);
    Transaction repurchase = leg(parent, 11, 100, 64, SecurityActionRole.SPIN_OFF_REPURCHASE);
    var scope = calculator.spinOffContext(1, Set.of(1));

    var parentSummary = walk(parent, List.of(parentA(), parentB(), saleLeg(), repurchase, parentSale), scope, fifo);
    var childSummary = walk(child, List.of(childLeg(), childSale), scope, fifo);
    var justChild = walk(child, List.of(childLeg(), childSale), calculator.spinOffContext(1, Set.of(1)), fifo);

    assertThat(parentSummary.transactionPositionList.get(2).transactionGainLoss).isNull();
    assertThat(parentSummary.transactionPositionList.getLast().transactionGainLoss).isEqualTo(1500.0);
    assertThat(childSummary.transactionPositionList.getLast().transactionGainLoss).isEqualTo(100.0);
    assertThat(justChild.transactionPositionList.getLast().transactionGainLoss).isEqualTo(100.0);
    assertThat(justChild.transactionPositionList.getLast().consumedLots).singleElement().satisfies(lot -> {
      assertThat(lot.transactionTime).isEqualTo(A.atStartOfDay());
      assertThat(lot.originIdTransaction).isEqualTo(1);
    });
  }

  @Test
  void parentSaleAndChildPurchaseReportTheMovedLotPartsForTheChart() {
    var parentPosition = walk(parent, List.of(parentA(), parentB(), saleLeg()), calculator.spinOffContext(1, Set.of(1)),
        fifo).securityPositionSummary;
    var childPosition = walk(child, List.of(childLeg()), calculator.spinOffContext(1, Set.of(1)),
        fifo).securityPositionSummary;

    assertThat(parentPosition.transactionSpinOffLots).extracting(lot -> lot.idTransaction, lot -> lot.cost)
        .containsExactly(tuple(1, 600.0), tuple(2, 560.0));
    assertThat(parentPosition.getCostLedger(1).getLots()).extracting(lot -> lot.cost).containsExactly(2400.0, 2240.0);
    assertThat(childPosition.transactionSpinOffLots)
        .extracting(lot -> lot.idTransaction, lot -> lot.originIdTransaction, lot -> lot.cost, lot -> lot.parentCost)
        .containsExactly(tuple(12, 1, 600.0, 600.0), tuple(12, 2, 560.0, 560.0));
    assertThat(childPosition.transactionSpinOffParentCost).isEqualTo(1160.0);
  }

  @Test
  void inheritedLotsAreInterleavedWithExistingChildPurchases() {
    Transaction childPurchase = trade(child, LocalDate.of(2010, 1, 1), 2, 15, 5, TransactionType.ACCUMULATE);
    Transaction sale = trade(child, EX.plusDays(1), 17, 50, 21, TransactionType.REDUCE);

    var summary = walk(child, List.of(childPurchase, childLeg(), sale), calculator.spinOffContext(1, Set.of(1)), fifo);

    assertThat(summary.transactionPositionList.getLast().transactionCostBase).isEqualTo(630.0);
    assertThat(summary.transactionPositionList.getLast().consumedLots).extracting(lot -> lot.idTransaction)
        .containsExactly(12, 5);
  }

  @Test
  void convertsInheritedCostIntoChildCurrency() {
    child.setCurrency("CHF");
    Currencypair pair = new Currencypair("CHF", "USD");
    when(pairs.findByFromCurrencyAndToCurrencyOrToCurrencyAndFromCurrency("USD", "CHF")).thenReturn(List.of(pair));
    when(pairs.getHistoricalClosePriceForDate(pair, EX)).thenReturn(1.25);

    var summary = walk(child, List.of(childLeg()), calculator.spinOffContext(1, Set.of(1)), fifo);

    assertThat(summary.securityPositionSummary.adjustedCostBase).isEqualTo(928.0);
    assertThat(summary.securityPositionSummary.getCostLedger(1).getLots()).extracting(lot -> lot.cost)
        .containsExactly(480.0, 448.0);
  }

  @Test
  @DisplayName("Two targets take 20 % and 10 % from the same parent state, whatever order they were recorded in")
  void twoTargetsTakeTheirSharesFromTheSameParentState() {
    for (List<SecurityActionAllotment> order : List.of(
        List.of(allotment(child, 10, 1, 0.20), allotment(second, 5, 1, 0.10)),
        List.of(allotment(second, 5, 1, 0.10), allotment(child, 10, 1, 0.20)))) {
      action.setAllotments(order);
      Transaction childA = leg(child, 12, 10, 48, SecurityActionRole.SPIN_OFF_CHILD);
      Transaction childB = leg(second, 13, 20, 12, SecurityActionRole.SPIN_OFF_CHILD);
      when(transactions.findByIdSecurityActionApp(99)).thenReturn(List.of(saleLeg(), childA, childB));
      var scope = calculator.spinOffContext(1, Set.of(1));

      var parentPosition = walk(parent, List.of(parentA(), parentB(), saleLeg()), scope, fifo).securityPositionSummary;
      var a = walk(child, List.of(childA), scope, fifo).securityPositionSummary;
      var b = walk(second, List.of(childB), scope, fifo).securityPositionSummary;

      // 30 % of 5800 leaves the parent; target A gets 1160, target B 580, not 10 % of what A left behind
      assertThat(parentPosition.adjustedCostBase).isEqualTo(4060.0);
      assertThat(parentPosition.getCostLedger(1).getLots()).extracting(lot -> lot.cost).containsExactly(2100.0, 1960.0);
      assertThat(a.adjustedCostBase).isEqualTo(1160.0);
      assertThat(b.adjustedCostBase).isEqualTo(580.0);
      assertThat(a.getCostLedger(1).getLots()).extracting(lot -> lot.units, lot -> lot.cost)
          .containsExactly(tuple(6.0, 600.0), tuple(4.0, 560.0));
      assertThat(b.getCostLedger(1).getLots()).extracting(lot -> lot.units, lot -> lot.cost)
          .containsExactly(tuple(12.0, 300.0), tuple(8.0, 280.0));
    }
  }

  @Test
  void purchaseFeesAndRemainderMoveWithTheCostAndUncoveredUnitsAreFlagged() {
    var summary = new SecurityPositionSummary("USD", parent, precision);
    summary.addToLedger(parentA(), 60, 3030, null);
    summary.addToLedger(parentB(), 40, 2800, null);
    var feeAllocation = single(summary, CostBasisMethod.FIFO, 100, 25, 0.2);
    assertThat(feeAllocation.targets().get(2).childLots()).extracting(lot -> lot.cost).containsExactly(606.0, 560.0);

    var zeroCost = trade(parent, EX.minusDays(1), 4, 0, 3, TransactionType.ACCUMULATE);
    summary = new SecurityPositionSummary("USD", parent, precision);
    summary.addToLedger(parentA(), 60, 3000, null);
    summary.addToLedger(parentB(), 40, 2800, null);
    summary.addToLedger(zeroCost, 4, 0, null);
    var group = single(summary, CostBasisMethod.FIFO, 108, 27, 1.0 / 3);
    Allocation allocation = group.targets().get(2);

    assertThat(allocation.allocatedCost()).isEqualTo(1933.33);
    assertThat(allocation.childLots()).extracting(lot -> lot.cost).containsExactly(1000.0, 933.33, 0.0, 0.0);
    assertThat(allocation.childLots().get(2).incomplete).isFalse();
    assertThat(allocation.childLots().getLast()).satisfies(lot -> {
      assertThat(lot.units).isCloseTo(1.0, within(1e-10));
      assertThat(lot.incomplete).isTrue();
    });
    assertThat(group.parentLotsAfter().stream().mapToDouble(lot -> lot.cost).sum()).isCloseTo(3866.67, within(1e-8));
  }

  // 50 savings plan lots of 0.03 USD and 20 %: 0.30 USD move. Each lot's share of 0.006 must not be rounded on its
  // own, else 49 lots hand over 0.01 each and the last one -0.19, which leaves that parent lot at 0.22.
  @Test
  void manySmallLotsHandOverTheRoundedTotalWithoutANegativeLot() {
    var allocation = single(smallLots(), CostBasisMethod.FIFO, 50, 12.5, 0.2);

    assertThat(allocation.allocatedCostTotal()).isEqualTo(0.30);
    List<Double> costs = allocation.targets().get(2).childLots().stream().map(lot -> lot.cost).toList();
    assertThat(costs).allSatisfy(cost -> assertThat(cost).isIn(0.0, 0.01));
    assertThat(costs.stream().mapToDouble(Double::doubleValue).sum()).isCloseTo(0.30, within(1e-9));
    assertThat(costs.subList(0, 30)).containsOnly(0.01);
    assertThat(allocation.parentLotsAfter()).extracting(lot -> lot.cost)
        .allSatisfy(cost -> assertThat(cost).isBetween(0.02 - 1e-9, 0.03 + 1e-9));
  }

  @Test
  @DisplayName("50 lots of 0.03 and two targets of 20 % and 10 %: 0.30 and 0.15, no lot gives more than 0.02")
  void manySmallLotsShareTheirCapacityBetweenTwoTargets() {
    var group = SpinOffAllocator.allocateGroup(smallLots(), 1, CostBasisMethod.FIFO, 50,
        List.of(new TargetSpec(3, 0.10, 1, 10, 2, leg(second, 13, 10, 1, SecurityActionRole.SPIN_OFF_CHILD)),
            new TargetSpec(2, 0.20, 1, 12.5, 2, childLeg())),
        1.0, 2);

    assertThat(group.allocatedCostTotal()).isEqualTo(0.45);
    assertThat(group.targets().get(2).allocatedCost()).isEqualTo(0.30);
    assertThat(group.targets().get(3).allocatedCost()).isEqualTo(0.15);
    assertThat(group.parentLotsAfter()).extracting(lot -> lot.cost)
        .allSatisfy(cost -> assertThat(cost).isBetween(0.01 - 1e-9, 0.03 + 1e-9));
    for (int i = 0; i < 50; i++) {
      double given = group.targets().get(2).childLots().get(i).cost + group.targets().get(3).childLots().get(i).cost;
      assertThat(given).isLessThanOrEqualTo(0.02 + 1e-9);
    }
  }

  @Test
  @DisplayName("Lots bought in a foreign currency keep the parent's main currency amount across both targets")
  void foreignCurrencyLotsKeepTheMainCurrencyAmount() {
    var summary = new SecurityPositionSummary("EUR", parent, precision);
    summary.addToLedger(parentA(), 60, 3000, 0.90);
    summary.addToLedger(parentB(), 40, 2800, 0.80);
    second.setCurrency("CHF");
    var group = SpinOffAllocator
        .allocateGroup(summary, 1, CostBasisMethod.FIFO, 100,
            List.of(new TargetSpec(2, 0.20, 1, 10, 2, leg(child, 12, 10, 48, SecurityActionRole.SPIN_OFF_CHILD)),
                new TargetSpec(3, 0.10, 0.8, 20, 2, leg(second, 13, 20, 12, SecurityActionRole.SPIN_OFF_CHILD))),
            0.85, 2);

    // The parent lots give up 900 of A and 840 of B at 0.90 and 0.80: 1482 EUR in all
    double handedOver = 900 * 0.90 + 840 * 0.80;
    assertThat(group.targets().get(2).childInvestedMC() + group.targets().get(3).childInvestedMC())
        .isCloseTo(handedOver, within(1e-9));
    assertThat(group.targets().get(3).childCost()).isEqualTo(464.0);
    assertThat(group.targets().get(3).childLots()).extracting(lot -> lot.cost).containsExactly(240.0, 224.0);
  }

  @Test
  void averageCostAllocatesTheAccountsProportionalShareOfTheScope() {
    var pooled = new SecurityPositionSummary("USD", parent, precision);
    pooled.units = 15;
    pooled.adjustedCostBase = 300;
    var separate = new SecurityPositionSummary("USD", parent, precision);
    separate.units = 5;
    separate.adjustedCostBase = 50;
    assertThat(average(pooled, 5)).isEqualTo(20);
    assertThat(average(pooled, 10)).isEqualTo(40);
    assertThat(average(separate, 5)).isEqualTo(10);
  }

  private double average(SecurityPositionSummary parent, double units) {
    return single(parent, CostBasisMethod.AVERAGE_COST, units, units / 4, 0.20).targets().get(2).allocatedCost();
  }

  private GroupAllocation single(SecurityPositionSummary summary, CostBasisMethod method, double parentUnits,
      double childUnits, double q) {
    return SpinOffAllocator.allocateGroup(summary, 1, method, parentUnits,
        List.of(new TargetSpec(2, q, 1, childUnits, 2, childLeg())), 1.0, 2);
  }

  private SecurityPositionSummary smallLots() {
    var summary = new SecurityPositionSummary("USD", parent, precision);
    for (int i = 0; i < 50; i++) {
      summary.addToLedger(trade(parent, A.plusDays(i), 1, 0.03, 100 + i, TransactionType.ACCUMULATE), 1, 0.03, null);
    }
    return summary;
  }

  private SecurityTransactionSummary walk(Security security, List<Transaction> txs, SpinOffContext context,
      CostBasisMethods methods) {
    var summary = new SecurityTransactionSummary(security, null, precision);
    calculator.calcTransactions(security, false, summary, Map.of(), new ArrayList<>(txs), END, dates, methods, context);
    return summary;
  }

  private static SecurityActionAllotment allotment(Security target, int from, int to, double q) {
    SecurityActionAllotment allotment = new SecurityActionAllotment();
    allotment.setSecurityNew(target);
    allotment.setIsinNew("US000000000" + target.getIdSecuritycurrency());
    allotment.setFromFactor(from);
    allotment.setToFactor(to);
    allotment.setCostAllocation(q);
    allotment.setTaxTreatmentDe(SpinOffTaxTreatmentDe.COST_SPLIT);
    return allotment;
  }

  private Transaction parentA() {
    return trade(parent, A, 60, 50, 1, TransactionType.ACCUMULATE);
  }

  private Transaction parentB() {
    return trade(parent, B, 40, 70, 2, TransactionType.ACCUMULATE);
  }

  private Transaction saleLeg() {
    return leg(parent, 10, 100, 76, SecurityActionRole.SPIN_OFF_SALE);
  }

  private Transaction childLeg() {
    return leg(child, 12, 25, 48, SecurityActionRole.SPIN_OFF_CHILD);
  }

  private static Transaction leg(Security security, int id, double units, double quote, SecurityActionRole role) {
    var transaction = trade(security, EX, units, quote, id,
        role == SecurityActionRole.SPIN_OFF_SALE ? TransactionType.REDUCE : TransactionType.ACCUMULATE);
    transaction.setIdSecurityActionApp(99);
    transaction.setSecurityActionRole(role);
    return transaction;
  }

  private static Transaction trade(Security security, LocalDate on, double units, double quote, int id,
      TransactionType type) {
    Transaction t = new Transaction(1, new Cashaccount(1, security.getCurrency()), security, units, quote, type, null,
        null, null, on.atStartOfDay(), null);
    t.setIdTransaction(id);
    t.setIdTenant(1);
    return t;
  }

  private static Security equity(int id, String currency) {
    Security s = new Security();
    s.setIdSecuritycurrency(id);
    s.setCurrency(currency);
    Assetclass a = new Assetclass();
    a.setCategoryType(AssetclassType.EQUITIES);
    a.setSpecialInvestmentInstrument(SpecialInvestmentInstruments.DIRECT_INVESTMENT);
    s.setAssetClass(a);
    return s;
  }
}
