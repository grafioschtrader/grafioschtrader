package grafioschtrader.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.LocalDateTime;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import grafiosch.common.DataHelper;
import grafioschtrader.dto.CashAccountTransfer;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Transaction;
import grafioschtrader.types.TransactionType;

/**
 * Checks that the cash transfer of a security transfer between cash accounts of two currencies passes the validation of
 * {@link CashAccountTransfer} and leaves both cash accounts unchanged. The transfer formerly deposited the unconverted
 * amount of the withdrawal, which the validation rejected for every rate other than 1.
 */
class SecurityTransferCashAmountsTest {

  private static final LocalDateTime TRANSFER_TIME = LocalDateTime.of(2025, 3, 14, 12, 0);

  @Test
  @DisplayName("Same currency: the deposit equals the withdrawal and the transfer has no rate")
  void sameCurrency() {
    SecurityTransferCashAmounts amounts = SecurityTransferCashAmounts.of(120, 45.375, null, null, 2, 2, true);
    assertEquals(5445.0, amounts.sellAmount());
    assertEquals(5445.0, amounts.buyAmount());
    assertNull(amounts.transferRate());
    assertNull(amounts.sellRoundingDiff());
  }

  @Test
  @DisplayName("EUR security from a EUR account into a CHF account")
  void euroIntoSwissFrancs() {
    SecurityTransferCashAmounts amounts = SecurityTransferCashAmounts.of(1000, 50.0, null, 0.9312, 2, 2, false);
    assertEquals(50000.0, amounts.sellAmount());
    assertEquals(46560.0, amounts.buyAmount());
    assertEquals(0.9312, amounts.transferRate());
    assertNull(amounts.sellRoundingDiff());
    assertTransferValidates(amounts, "EUR", "CHF", 2);
  }

  @ParameterizedTest(name = "{0} {1} at {2} {3}: {4} → {5}")
  @CsvSource({ "1000, 50.0, , 0.9312, EUR, CHF, 2, 2", "37, 182.44, 1.0841, 0.9587, USD, CHF, 2, 2",
      "10000, 3456.0, , 0.0059123, JPY, CHF, 0, 2", "250000, 9871.0, , 0.0058917, JPY, CHF, 0, 2",
      "125000, 412.37, 1.0, 168.913, EUR, JPY, 2, 0", "983211, 1234.567, 0.0091234, 1.1734, CHF, EUR, 2, 2" })
  @DisplayName("The withdrawal is reproduced from the deposit and both cash accounts end unchanged")
  void transferValidates(double units, double close, Double sellRate, Double buyRate, String sourceCurrency,
      String targetCurrency, int sourcePrecision, int targetPrecision) {
    SecurityTransferCashAmounts amounts = SecurityTransferCashAmounts.of(units, close, sellRate, buyRate,
        sourcePrecision, targetPrecision, false);
    double sellValue = DataHelper.round(units * close * (sellRate == null ? 1.0 : sellRate), sourcePrecision);
    double buyValue = DataHelper.round(units * close * buyRate, targetPrecision);

    assertEquals(buyValue, amounts.buyAmount(), "the deposit pays exactly the purchase");
    double diff = amounts.sellRoundingDiff() == null ? 0.0 : amounts.sellRoundingDiff();
    assertEquals(DataHelper.round(Math.abs(amounts.sellAmount() - sellValue), sourcePrecision), diff,
        "the withdrawal deviates from the converted sale value only by the accepted rounding difference");
    assertTransferValidates(amounts, sourceCurrency, targetCurrency, sourcePrecision);
  }

  private void assertTransferValidates(SecurityTransferCashAmounts amounts, String sourceCurrency,
      String targetCurrency, int sourcePrecision) {
    Transaction withdrawal = new Transaction(new Cashaccount(1, sourceCurrency), -amounts.sellAmount(),
        TransactionType.WITHDRAWAL, TRANSFER_TIME);
    Transaction deposit = new Transaction(new Cashaccount(2, targetCurrency), amounts.buyAmount(),
        TransactionType.DEPOSIT, TRANSFER_TIME);
    withdrawal.setCurrencyExRate(amounts.transferRate());
    deposit.setCurrencyExRate(amounts.transferRate());
    CashAccountTransfer transfer = new CashAccountTransfer(withdrawal, deposit);
    transfer.setToMinus();
    assertDoesNotThrow(() -> transfer.validateWithdrawalCashaccountAmount(sourcePrecision));
    assertEquals(-amounts.sellAmount(), withdrawal.getCashaccountAmount(), "the withdrawal equals the sale");
  }
}
