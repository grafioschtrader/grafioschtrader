package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.Transaction;
import grafioschtrader.service.IsinChangeLegs.OwnerUnits;
import grafioschtrader.service.SpinOffLegs.Rate;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.TransactionType;

/**
 * An ISIN change 10 : 1 of 105 units with an old close of 4.00 USD; the fraction of 0.5 successor units is settled at
 * 41.00 USD.
 */
class IsinChangeLegsTest {

  private static final SecurityActionTerms TEN_TO_ONE = new SecurityActionTerms(10, 1, null, false);
  private static final SecurityActionTerms CONTAINED = new SecurityActionTerms(10, 1, null, true);

  @Test
  @DisplayName("105 units 10 : 1: 420.00 against 420.00 for 10.5 units, the fraction pays 20.50 and 10 units remain")
  void convertsAndSettlesTheFraction() {
    var legs = legs(TEN_TO_ONE, "USD", 1, List.of(new OwnerUnits(null, 10.5)));

    assertThat(legs).extracting(Transaction::getTransactionType).containsExactly(TransactionType.REDUCE,
        TransactionType.ACCUMULATE, TransactionType.REDUCE);
    assertThat(legs).extracting(Transaction::getUnits).containsExactly(105.0, 10.5, 0.5);
    assertThat(legs).extracting(Transaction::getQuotation).containsExactly(4.0, 40.0, 41.0);
    assertThat(legs).extracting(Transaction::getCashaccountAmount).containsExactly(420.0, -420.0, 20.5);
    assertThat(legs).allSatisfy(leg -> {
      assertThat(leg.getTransactionTime()).isEqualTo(LocalDate.of(2021, 8, 2).atTime(12, 0));
      assertThat(leg.getIdSecurityActionApp()).isEqualTo(42);
      assertThat(leg.getSecurityActionRole()).isNull();
      assertThat(leg.getNote()).isEqualTo(IsinChangePairDetector.SYSTEM_CREATED);
      leg.validateCashaccountAmount(null, 2);
    });
  }

  @Test
  @DisplayName("A split on the action date has converted the units already: 105 against 105 units, no fraction")
  void takesOverUnitsThatContainTheConversion() {
    var legs = legs(CONTAINED, "USD", 1, List.of(new OwnerUnits(null, 105)));

    assertThat(legs).extracting(Transaction::getUnits).containsExactly(105.0, 105.0);
    assertThat(legs).extracting(Transaction::getCashaccountAmount).containsExactly(420.0, -420.0);
  }

  @Test
  @DisplayName("CHF account at 0.90: the fraction of 0.5 units at 41.00 USD arrives as 18.45 CHF")
  void convertsIntoTheCurrencyOfTheCashAccount() {
    var legs = legs(TEN_TO_ONE, "CHF", 0.9, List.of(new OwnerUnits(null, 10.5)));

    assertThat(legs).extracting(Transaction::getCashaccountAmount).containsExactly(378.0, -378.0, 18.45);
    assertThat(legs).allSatisfy(leg -> {
      assertThat(leg.getCurrencyExRate()).isEqualTo(0.9);
      assertThat(leg.getIdCurrencypair()).isEqualTo(9);
      leg.validateCashaccountAmount(null, 2);
    });
  }

  @Test
  @DisplayName("Two strategies with 4 units each: the fraction of 0.8 is sold in two legs of 0.4")
  void sellsTheFractionPerOwner() {
    assertThat(IsinChangeLegs.fractionParts(0.8, List.of(new OwnerUnits(7, 0.4), new OwnerUnits(8, 0.4))))
        .containsExactly(new OwnerUnits(7, 0.4), new OwnerUnits(8, 0.4));

    var parts = IsinChangeLegs.fractionParts(0.5,
        List.of(new OwnerUnits(7, 1), new OwnerUnits(8, 1), new OwnerUnits(null, 1), new OwnerUnits(9, 0)));
    assertThat(parts).extracting(OwnerUnits::idAlgoStrategy).containsExactly(7, 8, null);
    assertThat(parts.stream().mapToDouble(OwnerUnits::units).sum()).isCloseTo(0.5, within(1e-12));
  }

  private static List<Transaction> legs(SecurityActionTerms terms, String cashCurrency, double fx,
      List<OwnerUnits> owners) {
    SecurityAction action = new SecurityAction();
    action.setActionDate(LocalDate.of(2021, 8, 2));
    action.setSecurityOld(security(1));
    action.setSecurityNew(security(2));
    action.setFractionPrice(41.0);
    Cashaccount cash = new Cashaccount();
    cash.setCurrency(cashCurrency);
    var amounts = IsinChangeLegs.amounts(105, 4, terms, 41.0, fx, 2);
    return IsinChangeLegs.book(action, 5, 42, cash, 11, 105, 4, terms.convertPrice(4), amounts,
        new Rate(fx == 1 ? null : 9, fx), IsinChangeLegs.fractionParts(amounts.fraction(), owners), 2);
  }

  private static Security security(int id) {
    Security security = new Security();
    security.setIdSecuritycurrency(id);
    security.setCurrency("USD");
    Assetclass assetclass = new Assetclass();
    assetclass.setSpecialInvestmentInstrument(SpecialInvestmentInstruments.DIRECT_INVESTMENT);
    security.setAssetClass(assetclass);
    return security;
  }
}
