package grafioschtrader.service;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.repository.CashaccountJpaRepository;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.service.SpinOffLegs.Rate;

/**
 * Lookups shared by the security actions that book with exchange rates and per securities account, the spin-off and the
 * merger: the rate between two currencies on a day, the cash account a portfolio books into, and the tenants that held
 * the old security when the action took effect.
 */
@Service
public class SecurityActionSupport {
  private final CashaccountJpaRepository cashAccounts;
  private final CurrencypairJpaRepository pairs;
  private final TransactionJpaRepository transactions;
  private final SecuritysplitJpaRepository splits;

  public SecurityActionSupport(CashaccountJpaRepository cashAccounts, CurrencypairJpaRepository pairs,
      TransactionJpaRepository transactions, SecuritysplitJpaRepository splits) {
    this.cashAccounts = cashAccounts;
    this.pairs = pairs;
    this.transactions = transactions;
    this.splits = splits;
  }

  /**
   * The cash account of a portfolio in the preferred currency, otherwise its first cash account.
   *
   * @param portfolio         the portfolio of the securities account
   * @param preferredCurrency the currency to prefer, normally the one of the security
   * @return the cash account
   * @throws DataViolationException when the portfolio has no cash account
   */
  public Cashaccount preferredCashaccount(Integer portfolio, String preferredCurrency) {
    List<Cashaccount> available = cashAccounts.findByPortfolio_IdPortfolio(portfolio);
    return available.stream().filter(cash -> preferredCurrency.equals(cash.getCurrency())).findFirst()
        .or(() -> available.stream().findFirst())
        .orElseThrow(() -> new DataViolationException("action.date", "gt.security.transfer.no.cashaccount", null));
  }

  /**
   * The exchange rate from one currency to another on a day, from the first currency pair of the two currencies that
   * has a valid close on that day.
   *
   * @param from the currency of the amount
   * @param to   the currency the amount is converted to
   * @param date the day of the rate
   * @return the rate with its currency pair, no pair and 1 for the same currency
   * @throws DataViolationException when no pair has a close on that day
   */
  public Rate exchangeRate(String from, String to, LocalDate date) {
    if (from.equals(to)) {
      return new Rate(null, 1);
    }
    var rates = pairs.findByFromCurrencyAndToCurrencyOrToCurrencyAndFromCurrency(from, to);
    for (var pair : rates) {
      Double close = pairs.getHistoricalClosePriceForDate(pair, date);
      if (close != null && close > 0 && Double.isFinite(close)) {
        return new Rate(pair.getId(),
            DataBusinessHelper.divideMultiplyExchangeRate(1, close, from, to, !from.equals(pair.getFromCurrency())));
      }
    }
    throw new DataViolationException("action.date", "gt.security.action.spinoff.no.fx.rate",
        new Object[] { from, to, date });
  }

  /**
   * The tenants that held the old security at the end of the day before the action date, the entitlement of a spin-off
   * or a merger. A tenant whose position was sold out before is not concerned.
   *
   * @param idSecurityOld the old or parent security
   * @param actionDate    the action date
   * @return the ids of the concerned tenants
   */
  public Set<Integer> affectedTenants(Integer idSecurityOld, LocalDate actionDate) {
    List<Securitysplit> oldSplits = splits.findByIdSecuritycurrencyOrderBySplitDateAsc(idSecurityOld);
    double actionFactor = Securitysplit.calcSplitFatorForFromDate(oldSplits, actionDate);
    Map<Account, Double> units = new HashMap<>();
    for (var trade : transactions.findBySecurity_idSecuritycurrencyAndTransactionTimeBefore(idSecurityOld,
        actionDate.atStartOfDay())) {
      int sign = switch (trade.getTransactionType()) {
      case ACCUMULATE -> 1;
      case REDUCE -> -1;
      default -> 0;
      };
      if (sign != 0 && trade.getIdSecurityaccount() != null) {
        double factor = Securitysplit.calcSplitFatorForFromDate(oldSplits, trade.getTransactionDate());
        units.merge(new Account(trade.getIdTenant(), trade.getIdSecurityaccount()),
            sign * trade.getUnits() * factor / actionFactor, Double::sum);
      }
    }
    return units.entrySet().stream().filter(entry -> DataBusinessHelper.round(entry.getValue()) > 0)
        .map(entry -> entry.getKey().tenant()).collect(Collectors.toSet());
  }

  private record Account(Integer tenant, Integer securityaccount) {
  }
}
