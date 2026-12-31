package grafioschtrader.reports;

import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Transaction;
import grafioschtrader.reportviews.securityaccount.PositionAccountUnits;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;

/**
 * Splits the units of the positions of a report over several security accounts by account. The report adds the units of
 * all accounts to one position per security, so the part of an account is the sum of the changes its transactions
 * caused. That reuses the split adjustment of the position calculation instead of repeating it.
 *
 * <p>
 * One instance serves one report run: pass {@link #accept} as position observer to {@link SecurityPositionReplay} and
 * call {@link #assignTo} afterwards.
 * </p>
 */
class PositionAccountUnitsCollector {

  private final Map<Integer, Securityaccount> accountById;
  private final Map<Integer, Double> lastUnitsBySecurity = new HashMap<>();
  private final Map<Integer, Map<Integer, Double>> unitsBySecurityAndAccount = new HashMap<>();

  PositionAccountUnitsCollector(List<Securityaccount> securityaccounts) {
    accountById = securityaccounts.stream()
        .collect(Collectors.toMap(Securityaccount::getIdSecuritycashAccount, Function.identity()));
  }

  /**
   * Credits the change of the position since its previous transaction to the security account of the transaction.
   *
   * @param transaction the transaction that was just processed
   * @param position    the position of its security over all accounts processed so far
   */
  void accept(Transaction transaction, SecurityPositionSummary position) {
    Integer idSecurity = transaction.getSecurity().getIdSecuritycurrency();
    Double unitsBefore = lastUnitsBySecurity.put(idSecurity, position.units);
    unitsBySecurityAndAccount.computeIfAbsent(idSecurity, _ -> new LinkedHashMap<>()).merge(
        transaction.getIdSecurityaccount(), position.units - (unitsBefore == null ? 0.0 : unitsBefore), Double::sum);
  }

  /**
   * Writes the collected accounts onto the positions, ordered by the names of portfolio and security account.
   *
   * @param positions the positions the observed calculation produced
   */
  void assignTo(Collection<SecurityPositionSummary> positions) {
    for (SecurityPositionSummary position : positions) {
      var unitsByAccount = unitsBySecurityAndAccount.get(position.getSecurity().getIdSecuritycurrency());
      if (unitsByAccount != null) {
        position.accountUnits = unitsByAccount.entrySet().stream()
            .map(entry -> accountUnits(accountById.get(entry.getKey()), entry.getValue()))
            .sorted(Comparator.comparing(PositionAccountUnits::portfolioName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(PositionAccountUnits::securityaccountName, String.CASE_INSENSITIVE_ORDER))
            .toList();
      }
    }
  }

  private PositionAccountUnits accountUnits(Securityaccount account, double units) {
    return new PositionAccountUnits(account.getPortfolio().getIdPortfolio(), account.getPortfolio().getName(),
        account.getIdSecuritycashAccount(), account.getName(), DataBusinessHelper.round(units));
  }
}
