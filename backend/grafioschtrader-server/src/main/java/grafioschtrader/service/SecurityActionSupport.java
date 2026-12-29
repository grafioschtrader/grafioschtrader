package grafioschtrader.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.stereotype.Service;

import grafiosch.entities.TaskDataChange;
import grafiosch.exceptions.DataViolationException;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.ProgressStateType;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionAllotment;
import grafioschtrader.entities.SecurityActionApplication;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.Transaction;
import grafioschtrader.repository.CashaccountJpaRepository;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.SecurityActionApplicationJpaRepository;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.service.SpinOffLegs.Rate;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Lookups and checks shared by the security actions: the rate between two currencies on a day, the cash account a
 * portfolio books into, the tenants that held the old security when the action took effect, and the order in which
 * actions that build on each other are recorded, applied and reversed.
 */
@Service
public class SecurityActionSupport {
  private final CashaccountJpaRepository cashAccounts;
  private final CurrencypairJpaRepository pairs;
  private final TransactionJpaRepository transactions;
  private final SecuritysplitJpaRepository splits;
  private final SecurityActionJpaRepository actions;
  private final SecurityActionApplicationJpaRepository applications;
  private final TenantJpaRepository tenants;
  private final TaskDataChangeJpaRepository tasks;

  public SecurityActionSupport(CashaccountJpaRepository cashAccounts, CurrencypairJpaRepository pairs,
      TransactionJpaRepository transactions, SecuritysplitJpaRepository splits, SecurityActionJpaRepository actions,
      SecurityActionApplicationJpaRepository applications, TenantJpaRepository tenants,
      TaskDataChangeJpaRepository tasks) {
    this.cashAccounts = cashAccounts;
    this.pairs = pairs;
    this.transactions = transactions;
    this.splits = splits;
    this.actions = actions;
    this.applications = applications;
    this.tenants = tenants;
    this.tasks = tasks;
  }

  /**
   * Whether a tenant is a main client. The applied count of an action counts only main clients: the application of a
   * simulation environment is removed by its next run and says nothing about the clients that still have to apply it.
   *
   * @param tenant the tenant
   * @return false for a simulation environment
   */
  boolean isMainClient(Integer tenant) {
    return tenants.findById(tenant).map(t -> t.getIdParentTenant() == null).orElse(true);
  }

  /**
   * Changes the applied count of an action after a tenant applied or reversed it, see {@link #isMainClient}.
   *
   * @param idSecurityAction the action
   * @param tenant           the tenant that applied or reversed it
   * @param delta            1 after applying, -1 after reversing
   */
  void countApplication(Integer idSecurityAction, Integer tenant, int delta) {
    if (isMainClient(tenant)) {
      actions.incrementAppliedCount(idSecurityAction, delta);
    }
  }

  /**
   * Requests the rebuild of the holdings of a tenant after its transactions were written directly. A request that still
   * waits is postponed, so that several steps of a chain lead to one rebuild. One that is running is left alone and
   * does not count, because it may have read the transactions before this step.
   *
   * @param tenant the tenant whose transactions changed
   */
  void scheduleRebuild(Integer tenant) {
    LocalDateTime start = LocalDateTime.now().plusMinutes(1);
    byte waiting = ProgressStateType.PROG_WAITING.getValue();
    boolean postponed = tasks
        .findIdsByTaskAndEntityAndState(TaskTypeExtended.REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT.getValue(), tenant,
            waiting)
        .stream().anyMatch(idTask -> tasks.postpone(idTask, waiting, start) > 0);
    if (!postponed) {
      tasks.save(new TaskDataChange(TaskTypeExtended.REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT,
          TaskDataExecPriority.PRIO_NORMAL, start, tenant, Tenant.class.getSimpleName()));
    }
  }

  /**
   * Refuses to remove or move bookings from which the entitlement of an applied spin-off follows.
   *
   * @param bookings the bookings to remove or move
   */
  void requireNoSpinOffEntitlement(List<Transaction> bookings) {
    if (bookings.stream().anyMatch(transactions::precedesSpinOffEntitlement)) {
      throw new DataViolationException("units", "gt.transaction.spinoff.entitlement.changed", null);
    }
  }

  /**
   * SHA-256 of the text of a plan, by which applying recognizes that the plan is still the one the tenant confirmed.
   *
   * @param plan everything that feeds the bookings
   * @return the fingerprint as hexadecimal text
   */
  static String fingerprint(CharSequence plan) {
    try {
      return HexFormat.of()
          .formatHex(MessageDigest.getInstance("SHA-256").digest(plan.toString().getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * The refusal to change or delete an action with active applications. Simulation environments do not appear in the
   * applied count, so when only they hold an application, the refusal names them.
   *
   * @param active  the active applications of the action, at least one
   * @param refusal the refusal when a main client is among them
   * @return the exception to throw
   */
  DataViolationException protectedByApplications(List<SecurityActionApplication> active,
      DataViolationException refusal) {
    return active.stream().anyMatch(a -> isMainClient(a.getIdTenant())) ? refusal
        : new DataViolationException("id.security.action", "gt.security.action.has.simulations",
            new Object[] { active.size() });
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
   * or a merger. A tenant whose position was sold out before is not concerned. A tenant that still holds only a
   * predecessor of the old security, because it has not applied an earlier action, is concerned as well.
   *
   * @param idSecurityOld the old or parent security
   * @param actionDate    the action date
   * @return the ids of the concerned tenants
   */
  public Set<Integer> affectedTenants(Integer idSecurityOld, LocalDate actionDate) {
    LocalDate dayBefore = actionDate.minusDays(1);
    Set<Integer> tenants = holders(transactions.findBySecurity_idSecuritycurrencyAndTransactionTimeBefore(idSecurityOld,
        actionDate.atStartOfDay()), splits.findByIdSecuritycurrencyOrderBySplitDateAsc(idSecurityOld), dayBefore);
    predecessorTrades(idSecurityOld, actionDate, dayBefore)
        .forEach(p -> tenants.addAll(holders(p.trades(), p.splits(), p.endOfDay())));
    return tenants;
  }

  /**
   * The tenants that will have to apply an ISIN change, by the rule of {@link SecurityActionService#affectsTenant}.
   * They can be more than the holders of the day before, because a purchase on the day itself and later transactions
   * move to the successor as well.
   *
   * @param idSecurityOld the security that is replaced
   * @param actionDate    the action date
   * @return the ids of the concerned tenants
   */
  Set<Integer> tenantsOfIsinChange(Integer idSecurityOld, LocalDate actionDate) {
    SecurityAction action = new SecurityAction();
    action.setActionType(SecurityActionType.ISIN_CHANGE);
    action.setActionDate(actionDate);
    Set<Integer> tenants = tenantsOf(action, transactions.findBySecurity_idSecuritycurrency(idSecurityOld),
        splits.findByIdSecuritycurrencyOrderBySplitDateAsc(idSecurityOld));
    predecessorTrades(idSecurityOld, actionDate, actionDate)
        .forEach(p -> tenants.addAll(tenantsOf(action, p.trades(), p.splits())));
    return tenants;
  }

  private static Set<Integer> tenantsOf(SecurityAction action, List<Transaction> trades, List<Securitysplit> splits) {
    return trades.stream().collect(Collectors.groupingBy(Transaction::getIdTenant)).entrySet().stream()
        .filter(own -> SecurityActionService.affectsTenant(action, own.getValue(), splits)).map(Map.Entry::getKey)
        .collect(Collectors.toCollection(HashSet::new));
  }

  /**
   * Tells whether any tenant still needs a security: a securities account holds it at the end of the day, or a tenant
   * will receive it because it has not applied an earlier action of the chain and still holds the predecessor.
   *
   * @param idSecuritycurrency the security
   * @param endOfDay           the day at whose end the positions count
   * @return true when the security must not be ended
   */
  public boolean isNeeded(Integer idSecuritycurrency, LocalDate endOfDay) {
    return !SecurityActionService
        .remainingUnitsByAccount(transactions.findBySecurity_idSecuritycurrency(idSecuritycurrency),
            splits.findByIdSecuritycurrencyOrderBySplitDateAsc(idSecuritycurrency), endOfDay, Set.of())
        .isEmpty()
        || predecessorTrades(idSecuritycurrency, endOfDay, endOfDay).stream().anyMatch(PredecessorTrades::isHeld);
  }

  private static Set<Integer> holders(List<Transaction> trades, List<Securitysplit> splits, LocalDate endOfDay) {
    Set<Integer> accounts = SecurityActionService.remainingUnitsByAccount(trades, splits, endOfDay, Set.of()).keySet();
    return trades.stream().filter(t -> accounts.contains(t.getIdSecurityaccount())).map(Transaction::getIdTenant)
        .collect(Collectors.toCollection(HashSet::new));
  }

  /**
   * Transactions on a predecessor of a security of the tenants that have not applied the action leading away from it.
   *
   * @param trades   the transactions of these tenants on the predecessor
   * @param splits   the splits of the predecessor
   * @param endOfDay the day at whose end the position decides whether a tenant will hold the later security: the day
   *                 before the ex-date for a target of a spin-off, whose parent may be sold afterwards, otherwise the
   *                 requested day
   */
  record PredecessorTrades(List<Transaction> trades, List<Securitysplit> splits, LocalDate endOfDay) {
    boolean isHeld() {
      return !SecurityActionService.remainingUnitsByAccount(trades, splits, endOfDay, Set.of()).isEmpty();
    }
  }

  /**
   * Reads the transactions with which tenants will come to a security once they apply the earlier actions of its chain.
   *
   * @param idSecurityOld the old security of an action
   * @param actionDate    the date of this action
   * @param endOfDay      the day at whose end a position in a predecessor counts
   * @return one entry per earlier action, empty when no recorded action leads to the security
   */
  List<PredecessorTrades> predecessorTrades(Integer idSecurityOld, LocalDate actionDate, LocalDate endOfDay) {
    List<PredecessorTrades> result = new ArrayList<>();
    for (SecurityAction earlier : earlierActions(idSecurityOld, actionDate)) {
      Integer idPredecessor = earlier.getSecurityOld().getIdSecuritycurrency();
      Set<Integer> applied = applications
          .findBySecurityAction_IdSecurityActionAndReversedFalse(earlier.getIdSecurityAction()).stream()
          .map(SecurityActionApplication::getIdTenant).collect(Collectors.toSet());
      List<Transaction> trades = transactions.findBySecurity_idSecuritycurrency(idPredecessor).stream()
          .filter(t -> !applied.contains(t.getIdTenant())).toList();
      result.add(new PredecessorTrades(trades, splits.findByIdSecuritycurrencyOrderBySplitDateAsc(idPredecessor),
          earlier.getActionType() == SecurityActionType.SPIN_OFF ? earlier.getActionDate().minusDays(1) : endOfDay));
    }
    return result;
  }

  private List<SecurityAction> earlierActions(Integer idSecurity, LocalDate date) {
    return SecurityActionChain.earlierActions(actions.findAllByOrderByActionDateDesc(), idSecurity, date);
  }

  /**
   * Refuses to apply an action while an earlier action whose successor is its old security concerns the tenant and is
   * not applied, see {@link SecurityActionChain#firstToApply}.
   *
   * @param action the action to apply
   * @param tenant the tenant
   */
  void requireEarlierActionsApplied(SecurityAction action, Integer tenant) {
    List<SecurityAction> earlier = earlierActions(action.getSecurityOld().getIdSecuritycurrency(),
        action.getActionDate());
    if (earlier.isEmpty()) {
      return;
    }
    Set<Integer> applied = applications.findByIdTenant(tenant).stream().filter(a -> !a.isReversed())
        .map(a -> a.getSecurityAction().getIdSecurityAction()).collect(Collectors.toSet());
    SecurityActionChain.firstToApply(earlier, e -> applied.contains(e.getIdSecurityAction()), e -> {
      Integer idPredecessor = e.getSecurityOld().getIdSecuritycurrency();
      return SecurityActionService.affectsTenant(e, transactions.findByIdTenantAndIdSecurity(tenant, idPredecessor),
          splits.findByIdSecuritycurrencyOrderBySplitDateAsc(idPredecessor));
    }).ifPresent(e -> {
      throw new DataViolationException("action.date", "gt.security.action.earlier.not.applied",
          new Object[] { e.getActionDate(), e.getSecurityOld().getName() });
    });
  }

  /**
   * Refuses the reversal of an ISIN change or a merger while another active application of the tenant dated on or after
   * it concerns the old security or the successor, for example a later ISIN change or spin-off of the successor.
   *
   * @param action      the action to reverse
   * @param application its application
   * @param tenant      the tenant
   * @param messageKey  the message, with the date and the security of the dependent action
   */
  void requireNoDependentAction(SecurityAction action, SecurityActionApplication application, Integer tenant,
      String messageKey) {
    record Dependent(LocalDate date, Security security) {
    }
    List<Integer> concerned = Stream.of(action.getSecurityOld(), action.getSecurityNew()).filter(Objects::nonNull)
        .map(Security::getIdSecuritycurrency).toList();
    applications.findByIdTenant(tenant).stream().filter(a -> !a.isReversed() && !a.getId().equals(application.getId()))
        .map(SecurityActionApplication::getSecurityAction)
        .filter(other -> !other.getActionDate().isBefore(action.getActionDate()))
        // A step of the same day that delivered the old security comes before this one and does not depend on it
        .filter(other -> !SecurityActionChain.leadsTo(other, action.getSecurityOld().getIdSecuritycurrency()))
        .flatMap(other -> Stream
            .concat(Stream.of(other.getSecurityOld(), other.getSecurityNew()),
                other.getAllotments().stream().map(SecurityActionAllotment::getSecurityNew))
            .filter(s -> s != null && concerned.contains(s.getIdSecuritycurrency()))
            .map(s -> new Dependent(other.getActionDate(), s)))
        .min(Comparator.comparing(Dependent::date)).ifPresent(d -> {
          throw new DataViolationException("action.date", messageKey,
              new Object[] { d.date(), d.security().getName() });
        });
  }

  /**
   * Refuses to record an action for another instrument than the administrator named: the old security is public and has
   * the old ISIN of the request, when it carries one.
   *
   * @param old     the instrument the request names by its id
   * @param isinOld the old ISIN of the request, null when it carries none
   */
  static void requireNamedOldSecurity(Security old, String isinOld) {
    if (old.getIdTenantPrivate() != null || isinOld != null && !isinOld.equals(old.getIsin())) {
      throw new DataViolationException("isin.old", "gt.security.action.old.mismatch", null);
    }
  }

  /**
   * Refuses a second successor of a security: an ISIN change or a merger ends it, whatever the date. The caller holds
   * the lock on the security, so two concurrent recordings cannot both pass.
   *
   * @param old the security that is replaced
   */
  void requireNoSuccessor(Security old) {
    for (SecurityActionType type : List.of(SecurityActionType.ISIN_CHANGE, SecurityActionType.MERGER)) {
      if (!actions.findBySecurityOld_IdSecuritycurrencyAndActionTypeOrderByActionDateAsc(old.getIdSecuritycurrency(),
          type.getValue()).isEmpty()) {
        throw new DataViolationException("isin.old", "gt.security.action.successor.duplicate",
            new Object[] { old.getName() });
      }
    }
  }

  /**
   * Refuses an ISIN change dated before a recorded spin-off of the old security. The spin-off belongs to the successor
   * then: a tenant that applied the ISIN change holds nothing of the old security on the ex-date and would never
   * receive the target, and a tenant that applied the spin-off could not apply the ISIN change. A spin-off on the date
   * of the ISIN change is entitled by the position of the day before and stays with the old security.
   *
   * @param old        the security that is replaced
   * @param actionDate date of the ISIN change
   */
  void requireNoLaterSpinOff(Security old, LocalDate actionDate) {
    actions.findSpinOffsOfParent(old.getIdSecuritycurrency()).stream()
        .filter(spinOff -> actionDate != null && spinOff.getActionDate().isAfter(actionDate)).findFirst()
        .ifPresent(spinOff -> {
          throw new DataViolationException("action.date", "gt.security.action.isin.change.later.spinoff",
              new Object[] { spinOff.getActionDate(), old.getName() });
        });
  }
}
