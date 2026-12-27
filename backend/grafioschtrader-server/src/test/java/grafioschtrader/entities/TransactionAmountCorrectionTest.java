package grafioschtrader.entities;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.LocalDateTime;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.TransactionType;

/**
 * Tests the automatic adjustment in {@link Transaction#validateCashaccountAmount}, which slightly changes the exchange
 * rate or the quotation when a calculated amount does not fall on a whole cent. The booked amount must keep the sign
 * and the cent value that were validated before the adjustment.
 */
class TransactionAmountCorrectionTest {

  private static final int CURRENCY_FRACTION = 2;
  /** Exchange rate and quotation are stored with a limited precision, so a remainder far below a cent is expected. */
  private static final double TOLERANCE = 0.0001;
  private static final Integer ID_OPENING = 1;

  private Transaction build(SpecialInvestmentInstruments instrument, TransactionType type, Integer idOpening,
      double units, double quotation, Double transactionCost, String securityCurrency, Double exRate,
      double valuePerPoint, double amount) {
    Assetclass assetclass = new Assetclass();
    assetclass.setSpecialInvestmentInstrument(instrument);
    Security security = new Security();
    security.setCurrency(securityCurrency);
    security.setAssetClass(assetclass);
    Transaction transaction = new Transaction(10, new Cashaccount(1, "CHF"), security, amount, units, quotation, type,
        null, transactionCost, null, LocalDateTime.now(), exRate, exRate == null ? null : 3066, null, Boolean.FALSE);
    transaction.setConnectedIdTransaction(idOpening);
    transaction.setAssetInvestmentValue2(valuePerPoint);
    return transaction;
  }

  private Transaction financeCost(double days, double dailyCost, String currency, Double exRate) {
    double amount = -days * dailyCost * (exRate == null ? 1.0 : exRate);
    return build(SpecialInvestmentInstruments.FOREX, TransactionType.FINANCE_COST, ID_OPENING, days, dailyCost, null,
        currency, exRate, 1.0, amount);
  }

  @Test
  @DisplayName("Finance cost in a foreign currency stays a debit")
  void financeCostWithExchangeRate() {
    // 982 * 731.98981 JPY / 177 = 4061.096 CHF
    Transaction transaction = financeCost(982, 731.98981, "JPY", 0.0056497175);
    transaction.validateCashaccountAmount(null, CURRENCY_FRACTION);
    assertThat(transaction.getCashaccountAmount()).isCloseTo(-4061.10, within(TOLERANCE));
    assertThat(transaction.getCurrencyExRate()).isCloseTo(1 / 177.0, within(1e-8));
  }

  @Test
  @DisplayName("Finance cost in the currency of the cash account stays a debit")
  void financeCostWithoutExchangeRate() {
    Transaction transaction = financeCost(3, 4.567, "CHF", null);
    transaction.validateCashaccountAmount(null, CURRENCY_FRACTION);
    assertThat(transaction.getCashaccountAmount()).isCloseTo(-13.70, within(TOLERANCE));
  }

  @Test
  @DisplayName("A negative daily cost stays a credit")
  void financeCredit() {
    Transaction transaction = financeCost(3, -4.567, "CHF", null);
    transaction.validateCashaccountAmount(null, CURRENCY_FRACTION);
    assertThat(transaction.getCashaccountAmount()).isCloseTo(13.70, within(TOLERANCE));
  }

  @Test
  @DisplayName("Opening a margin position books only its costs and leaves the exchange rate alone")
  void openMarginPositionBooksOnlyCosts() {
    double exRate = 0.0059523810;
    Transaction transaction = build(SpecialInvestmentInstruments.FOREX, TransactionType.ACCUMULATE, null, 100000, 168.0,
        500.0, "JPY", exRate, 1.0, -500 * exRate);
    transaction.setSecurityRisk(DataBusinessHelper.round((100000 * 168.0 + 500) * exRate));
    transaction.validateCashaccountAmount(null, CURRENCY_FRACTION);
    assertThat(transaction.getCashaccountAmount()).isEqualTo(-2.98);
    assertThat(transaction.getCurrencyExRate()).isEqualTo(exRate);
  }

  @Test
  @DisplayName("Closing a margin position keeps its quotation when a point is worth more than one unit")
  void closeMarginPositionWithValuePerPoint() {
    Transaction opening = build(SpecialInvestmentInstruments.CFD, TransactionType.ACCUMULATE, null, 3, 100.0, null,
        "CHF", null, 25.0, 0.0);
    // 3 * (101.23457 - 100) * 25 = 92.59275
    Transaction close = build(SpecialInvestmentInstruments.CFD, TransactionType.REDUCE, ID_OPENING, 3, 101.23457, null,
        "CHF", null, 25.0, 92.59275);
    close.validateCashaccountAmount(opening, CURRENCY_FRACTION);
    assertThat(close.getCashaccountAmount()).isCloseTo(92.59, within(TOLERANCE));
    assertThat(close.getQuotation()).isCloseTo(101.23457, within(0.001));
  }

  @Test
  @DisplayName("A purchase is adjusted towards the validated cent")
  void purchaseIsAdjustedTowardsTheCent() {
    Transaction transaction = build(SpecialInvestmentInstruments.DIRECT_INVESTMENT, TransactionType.ACCUMULATE, null, 3,
        4.567, null, "CHF", null, 0.0, -13.701);
    transaction.validateCashaccountAmount(null, CURRENCY_FRACTION);
    assertThat(transaction.getCashaccountAmount()).isCloseTo(-13.70, within(TOLERANCE));
  }

  @Test
  @DisplayName("Editing the opening leaves the amount of a connected finance cost unchanged")
  void editingTheOpeningKeepsFinanceCost() {
    Transaction opening = build(SpecialInvestmentInstruments.FOREX, TransactionType.ACCUMULATE, null, 100000, 168.0,
        null, "CHF", null, 1.0, 0.0);
    Transaction financeCost = financeCost(3, 4.56, "CHF", null);
    financeCost.setCashaccountAmount(financeCost.recalculateCloseMarginPos(opening.getQuotation()));
    financeCost.validateCashaccountAmount(opening, CURRENCY_FRACTION);
    assertThat(financeCost.getCashaccountAmount()).isCloseTo(-13.68, within(TOLERANCE));
  }
}
