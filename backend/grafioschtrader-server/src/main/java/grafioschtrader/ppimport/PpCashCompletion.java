package grafioschtrader.ppimport;

import java.time.LocalDate;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

import grafiosch.common.DataHelper;
import grafioschtrader.dto.PpAnalysisResult.CashCompletion;
import grafioschtrader.ppimport.PpClientData.Balance;
import grafioschtrader.ppimport.PpClientData.PpBooking;
import grafioschtrader.ppimport.PpClientData.PpBooking.Kind;

/** Shared end-of-day corrections and funding totals for preview and execution. */
final class PpCashCompletion {
  private final Deque<Balance> remaining = new ArrayDeque<>();
  private final Map<String, Double> balances;
  private final Map<String, String> currencies;
  private final ToIntFunction<String> precision;
  private final String prefix;
  private final Map<String, CashCompletion> totals = new HashMap<>();
  static final CashCompletion EMPTY = new CashCompletion(0, 0, 0, 0, 0, 0);

  PpCashCompletion(PpClientData data, Map<String, Double> balances, Map<String, String> currencies,
      ToIntFunction<String> precision) {
    this.balances = balances;
    this.currencies = currencies;
    this.precision = precision;
    this.prefix = data.notePrefix();
    data.balances().stream().sorted(Comparator.comparing(Balance::date)).forEach(remaining::add);
  }

  CashCompletion summary(String account) {
    return totals.getOrDefault(account, EMPTY);
  }

  private double round(String account, double amount) {
    return DataHelper.round(amount, precision.applyAsInt(currencies.get(account)));
  }

  double funding(String account, double delta) {
    // Both operands already have account precision. Subtract in minor units so cancellation
    // (e.g. 100.01 minus 100.00) cannot turn a one-cent shortfall into a two-cent deposit.
    double factor = Math.pow(10, precision.applyAsInt(currencies.get(account)));
    double available = Math.rint(balances.getOrDefault(account, 0d) * factor);
    double amount = Math.max(0, -available - Math.rint(delta * factor)) / factor;
    if (amount > 0) {
      var c = summary(account);
      totals.put(account, new CashCompletion(c.fundingCount() + 1, round(account, c.fundingSum() + amount),
          c.depositCount(), c.depositSum(), c.withdrawalCount(), c.withdrawalSum()));
    }
    return amount;
  }

  /** The consumer posts each difference before the following balance is evaluated. */
  void before(LocalDate next, Consumer<PpBooking> post) {
    while (!remaining.isEmpty() && (next == null || remaining.peek().date().isBefore(next))) {
      var b = remaining.remove();
      String id = b.account();
      double delta = round(id, b.value() - balances.getOrDefault(id, 0d));
      if (delta == 0)
        continue;
      var c = summary(id);
      totals.put(id,
          new CashCompletion(c.fundingCount(), c.fundingSum(), c.depositCount() + (delta > 0 ? 1 : 0),
              round(id, c.depositSum() + Math.max(delta, 0)), c.withdrawalCount() + (delta < 0 ? 1 : 0),
              round(id, c.withdrawalSum() + Math.max(-delta, 0))));
      post.accept(new PpBooking(id + ":balance:" + b.date(), delta > 0 ? Kind.DEPOSIT : Kind.REMOVAL, id, "", "", "",
          b.date().atTime(23, 59, 59), null, currencies.get(id), Math.abs(delta), 0,
          (prefix + " BALANCE " + b.note()).stripTrailing(), "", List.of(), null));
    }
  }
}
