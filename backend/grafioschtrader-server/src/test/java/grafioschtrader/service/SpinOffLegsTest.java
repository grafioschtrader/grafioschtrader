package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.Transaction;
import grafioschtrader.service.SpinOffLegs.ChildLeg;
import grafioschtrader.service.SpinOffLegs.Rate;
import grafioschtrader.service.SpinOffLegs.TargetInput;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.SpecialInvestmentInstruments;

class SpinOffLegsTest {

  /** A target as the test books it; the rates are into the parent currency and into the cash account currency. */
  private record Target(int id, String currency, double ratio, double close, double toParent, double toCash,
      double tax) {
  }

  @Test
  void oneCurrencyBooksMarketValuesAndBalancesExactly() {
    var legs = legs("USD", "USD", 2, 100, 64, 1, new Target(2, "USD", 0.25, 48, 1, 1, 0));
    assertThat(legs).extracting(Transaction::getCashaccountAmount).containsExactly(7600.0, -6400.0, -1200.0);
    assertThat(legs).extracting(Transaction::getQuotation).containsExactly(76.0, 64.0, 48.0);
    assertThat(legs).extracting(Transaction::getUnits).containsExactly(100.0, 100.0, 25.0);
    assertThat(legs.getLast().getCashaccountRoundingDiff()).isNull();
    legs.forEach(t -> t.validateCashaccountAmount(null, 2));
  }

  @Test
  void convertsThreeCurrenciesOnTheActionDate() {
    var legs = legs("USD", "EUR", 2, 100, 64, 0.8, new Target(2, "CHF", 0.25, 48, 1.25, 1, 0));
    assertThat(legs).extracting(Transaction::getCashaccountAmount).containsExactly(6320.0, -5120.0, -1200.0);
    assertThat(legs.getFirst().getQuotation()).isEqualTo(79);
    assertThat(legs).extracting(Transaction::getCurrencyExRate).containsExactly(0.8, 0.8, 1.0);
    assertThat(legs.getLast().getCashaccountRoundingDiff()).isNull();
    legs.forEach(t -> t.validateCashaccountAmount(null, 2));
  }

  @Test
  void recordsWholeCurrencyResidualWithoutDerivingTheChildQuoteFromIt() {
    var legs = legs("USD", "JPY", 0, 1, 100.4, 1, new Target(2, "USD", 0.25, 0.8, 1, 1, 0));
    assertThat(legs.getLast().getQuotation()).isCloseTo(0.8, within(1e-12));
    assertThat(legs.getLast().getCashaccountRoundingDiff()).isEqualTo(-1.0);
    assertThat(legs.stream().mapToDouble(Transaction::getCashaccountAmount).sum()).isZero();
    legs.forEach(t -> t.validateCashaccountAmount(null, 0));
  }

  /**
   * Vivendi: 350 parent units in EUR, Canal+ in GBP, Havas and Louis Hachette in EUR, each 1:1, cash account in CHF.
   * The chain GBP to EUR to CHF gives 1.128, the direct GBP/CHF close 1.13.
   */
  @Test
  @DisplayName("Three targets in two currencies on a CHF account: zero sum, cross rate deviation only on Canal+")
  void threeTargetsKeepTheCrossRateDeviationOnTheirOwnLeg() {
    var legs = legs("EUR", "CHF", 2, 350, 9, 0.94, new Target(10, "GBP", 1, 2.70, 1.20, 1.13, 0),
        new Target(11, "EUR", 1, 1.70, 1, 0.94, 0), new Target(12, "EUR", 1, 1.60, 1, 0.94, 0));

    assertThat(legs).hasSize(5);
    assertThat(legs).extracting(Transaction::getCashaccountAmount).containsExactly(5112.66, -2961.0, -1065.96, -559.3,
        -526.4);
    assertThat(legs.stream().mapToDouble(Transaction::getCashaccountAmount).sum()).isCloseTo(0, within(1e-9));
    // -1065.96 against the direct conversion -350 x 2.70 x 1.13 = -1067.85
    assertThat(legs.get(2).getCashaccountRoundingDiff()).isEqualTo(1.89);
    assertThat(legs.get(3).getCashaccountRoundingDiff()).isNull();
    assertThat(legs.get(4).getCashaccountRoundingDiff()).isNull();
    legs.forEach(t -> t.validateCashaccountAmount(null, 2));
  }

  @Test
  @DisplayName("The rounding residue goes to the largest child amount, whatever the order of the targets")
  void residueGoesToTheLargestChildIndependentOfTheOrder() {
    Target small = new Target(5, "USD", 1.0 / 3, 1.0, 1, 1, 0);
    Target large = new Target(7, "USD", 2.0 / 3, 2.0, 1, 1, 0);
    var forward = SpinOffLegs.amounts(1, 1, List.of(input(small), input(large)), 1, 2);
    var backward = SpinOffLegs.amounts(1, 1, List.of(input(large), input(small)), 1, 2);

    assertThat(forward.sale() + forward.repurchase() + forward.child()[0] + forward.child()[1]).isCloseTo(0,
        within(1e-12));
    assertThat(forward.child()[0]).isEqualTo(backward.child()[1]);
    assertThat(forward.child()[1]).isEqualTo(backward.child()[0]);
  }

  @Test
  @DisplayName("Withheld tax lowers the child amount, is stored in security currency and charges the account")
  void withheldTaxChargesTheAccount() {
    var legs = legs("EUR", "CHF", 2, 350, 9, 0.94, new Target(10, "GBP", 1, 2.70, 1.20, 1.13, 0),
        new Target(11, "EUR", 1, 1.70, 1, 0.94, 23.5), new Target(12, "EUR", 1, 1.60, 1, 0.94, 0));

    assertThat(legs.get(3).getCashaccountAmount()).isEqualTo(-582.8);
    assertThat(legs.get(3).getTaxCost()).isCloseTo(25.0, within(1e-12));
    assertThat(legs.get(2).getTaxCost()).isNull();
    assertThat(legs.stream().mapToDouble(Transaction::getCashaccountAmount).sum()).isCloseTo(-23.5, within(1e-9));
    legs.forEach(t -> t.validateCashaccountAmount(null, 2));
  }

  private static TargetInput input(Target t) {
    return new TargetInput(t.id(), t.ratio(), t.close(), t.toParent(), t.toCash());
  }

  private static List<Transaction> legs(String parentCurrency, String cashCurrency, int precision, double n, double p,
      double parentToCash, Target... targets) {
    SecurityAction action = new SecurityAction();
    action.setSecurityOld(security(1, parentCurrency));
    action.setActionDate(LocalDate.of(2026, 3, 2));
    List<TargetInput> inputs = new ArrayList<>();
    for (Target t : targets) {
      inputs.add(input(t));
    }
    var amounts = SpinOffLegs.amounts(n, p, inputs, parentToCash, precision);
    List<ChildLeg> children = new ArrayList<>();
    for (int i = 0; i < targets.length; i++) {
      Target t = targets[i];
      children.add(new ChildLeg(security(t.id(), t.currency()), n * t.ratio(), t.close(),
          new Rate(t.currency().equals(cashCurrency) ? null : 11, t.toCash()), amounts.child()[i],
          amounts.roundingDiff()[i], t.tax()));
    }
    return SpinOffLegs.book(action, 1, 42, new Cashaccount(1, cashCurrency), 1, n, p,
        SpinOffLegs.theoreticalParentClose(p, inputs), amounts.sale(), amounts.repurchase(),
        new Rate(parentCurrency.equals(cashCurrency) ? null : 10, parentToCash), children);
  }

  private static Security security(int id, String currency) {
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
