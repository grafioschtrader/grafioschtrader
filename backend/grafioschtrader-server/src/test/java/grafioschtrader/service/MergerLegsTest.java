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
import grafioschtrader.service.SpinOffLegs.Rate;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.TransactionType;

/**
 * Slack into Salesforce with round prices: 100 Slack shares, 26.79 USD and 97 Salesforce shares for 1250 Slack shares,
 * the fraction settled at 240.00 USD, the Salesforce close 240.00 USD.
 */
class MergerLegsTest {

  private static final double SLACK_RATIO = 97.0 / 1250;

  @Test
  @DisplayName("USD account: cash part, purchase at the successor close, sale at the consideration, fraction in cash")
  void bookingsInOneCurrency() {
    var amounts = MergerLegs.amounts(100, 26.79, SLACK_RATIO, 240, 240.0, 1, 1, 1, 2);
    assertThat(amounts.cashPart()).isEqualTo(2679.0);
    assertThat(amounts.purchase()).isEqualTo(-1862.4);
    assertThat(amounts.sale()).isEqualTo(4541.4);
    assertThat(amounts.saleQuote()).isCloseTo(45.414, within(1e-9));
    assertThat(amounts.saleRoundingDiff()).isNull();
    assertThat(amounts.fraction()).isCloseTo(0.76, within(1e-9));
    assertThat(amounts.fractionAmount()).isEqualTo(182.4);

    var legs = legs(amounts, "USD", "USD", "USD", 100, 240, 240.0, 1, 1);
    assertThat(legs).extracting(Transaction::getTransactionType).containsExactly(TransactionType.REDUCE,
        TransactionType.ACCUMULATE, TransactionType.REDUCE);
    assertThat(legs).extracting(Transaction::getCashaccountAmount).containsExactly(4541.4, -1862.4, 182.4);
    assertThat(legs.stream().mapToDouble(Transaction::getCashaccountAmount).sum()).isCloseTo(2861.4, within(1e-9));
    assertThat(legs).allSatisfy(t -> {
      assertThat(t.getIdSecurityActionApp()).isEqualTo(42);
      assertThat(t.getSecurityActionRole()).isNull();
      assertThat(t.getNote()).isEqualTo("System-Created");
      assertThat(t.getTransactionTime()).isEqualTo(LocalDate.of(2021, 7, 21).atStartOfDay());
    });
    legs.forEach(t -> t.validateCashaccountAmount(null, 2));
  }

  @Test
  @DisplayName("CHF account at 0.90: every amount converted with the rate of the action date")
  void bookingsOnAnAccountInAnotherCurrency() {
    var amounts = MergerLegs.amounts(100, 26.79, SLACK_RATIO, 240, 240.0, 0.9, 0.9, 1, 2);
    assertThat(amounts.cashPart()).isEqualTo(2411.1);
    assertThat(amounts.purchase()).isEqualTo(-1676.16);
    assertThat(amounts.sale()).isEqualTo(4087.26);
    assertThat(amounts.saleRoundingDiff()).isNull();
    var legs = legs(amounts, "USD", "USD", "CHF", 100, 240, 240.0, 0.9, 0.9);
    assertThat(legs).extracting(Transaction::getCurrencyExRate).containsExactly(0.9, 0.9, 0.9);
    legs.forEach(t -> t.validateCashaccountAmount(null, 2));
  }

  @Test
  @DisplayName("Three currencies: the sale carries the deviation of the cross rate, the cash part stays exact")
  void threeCurrenciesKeepTheDeviationOnTheSale() {
    var amounts = MergerLegs.amounts(100, 10, 0.5, 100, null, 0.95, 0.88, 0.92, 2);
    assertThat(amounts.saleQuote()).isCloseTo(56.0, within(1e-9));
    assertThat(amounts.cashPart()).isEqualTo(950.0);
    assertThat(amounts.purchase()).isEqualTo(-4400.0);
    assertThat(amounts.sale()).isEqualTo(5350.0);
    // 100 x 56.00 x 0.95 - 5350.00
    assertThat(amounts.saleRoundingDiff()).isEqualTo(-30.0);
    assertThat(amounts.fraction()).isZero();

    var legs = legs(amounts, "EUR", "USD", "CHF", 100, 100, null, 0.95, 0.88);
    assertThat(legs).hasSize(2);
    assertThat(legs.stream().mapToDouble(Transaction::getCashaccountAmount).sum()).isCloseTo(950.0, within(1e-9));
    legs.forEach(t -> t.validateCashaccountAmount(null, 2));
  }

  @Test
  @DisplayName("Cash only: one sale at the cash amount")
  void cashOnlyBooksOneSale() {
    var amounts = MergerLegs.amounts(100, 45, 0, 0, null, 1, 1, 1, 2);
    assertThat(amounts.sale()).isEqualTo(4500.0);
    assertThat(amounts.purchase()).isZero();

    SecurityAction action = action("USD", null, null);
    var legs = MergerLegs.book(action, 1, 42, new Cashaccount(1, "USD"), 7, 100, 0, amounts, new Rate(null, 1),
        new Rate(null, 1));
    assertThat(legs).singleElement().satisfies(sale -> {
      assertThat(sale.getTransactionType()).isEqualTo(TransactionType.REDUCE);
      assertThat(sale.getQuotation()).isEqualTo(45.0);
      assertThat(sale.getCashaccountAmount()).isEqualTo(4500.0);
      sale.validateCashaccountAmount(null, 2);
    });
  }

  private static List<Transaction> legs(MergerLegs.Amounts amounts, String oldCurrency, String newCurrency,
      String cashCurrency, double units, double close, Double fractionPrice, double oldToCash, double newToCash) {
    SecurityAction action = action(oldCurrency, security(2, newCurrency), fractionPrice);
    return MergerLegs.book(action, 1, 42, new Cashaccount(1, cashCurrency), 7, units, close, amounts,
        new Rate(oldCurrency.equals(cashCurrency) ? null : 10, oldToCash),
        new Rate(newCurrency.equals(cashCurrency) ? null : 11, newToCash));
  }

  private static SecurityAction action(String oldCurrency, Security successor, Double fractionPrice) {
    SecurityAction action = new SecurityAction();
    action.setSecurityOld(security(1, oldCurrency));
    action.setSecurityNew(successor);
    action.setFractionPrice(fractionPrice);
    action.setActionDate(LocalDate.of(2021, 7, 21));
    return action;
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
