package grafioschtrader.platformimport.csv;

import grafioschtrader.types.TransactionType;

/**
 * Kind of a line in an account statement whose meaning is given only by its booking text. An import template assigns
 * the beginnings of the texts to these kinds with its {@code bookingText} option. The names are stored with import
 * positions (at most 20 characters) and used in templates, so they must not be renamed.
 */
public enum CsvBookingKind {
  BUY(TransactionType.ACCUMULATE),
  SELL(TransactionType.REDUCE),
  /** Fee or tax that belongs to a purchase or sale. */
  TRADE_FEE(null),
  /** One side of a currency exchange. */
  FX(null),
  DIVIDEND(TransactionType.DIVIDEND),
  DIVIDEND_TAX(null),
  /** Repaid capital, which is booked as a dividend that is not taxable. */
  CAPITAL_REPAYMENT(TransactionType.DIVIDEND),
  FEE(TransactionType.FEE),
  INTEREST(TransactionType.INTEREST_CASHACCOUNT),
  DEPOSIT(TransactionType.DEPOSIT),
  WITHDRAWAL(TransactionType.WITHDRAWAL),
  /** Movement between the account and the bank holding its money, which does not change the balance as a whole. */
  SWEEP(null),
  /** Corporate action the user has to record. */
  MANUAL(null);

  private final TransactionType transactionType;

  CsvBookingKind(TransactionType transactionType) {
    this.transactionType = transactionType;
  }

  /** @return the transaction type of a position of this kind, null when the kind alone does not result in a position */
  public TransactionType getTransactionType() {
    return transactionType;
  }
}
