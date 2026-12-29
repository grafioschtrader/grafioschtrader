package grafioschtrader.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.DataHelper;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.GeneralNotTranslatedWithArgumentsException;
import grafiosch.service.DailyLimitService;
import grafiosch.types.OperationType;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.dto.SpinOffApplyRequestDto;
import grafioschtrader.dto.SpinOffDecisionDto;
import grafioschtrader.dto.SpinOffPreviewDto;
import grafioschtrader.dto.SpinOffPreviewDto.Account;
import grafioschtrader.dto.SpinOffPreviewDto.AccountTarget;
import grafioschtrader.dto.SpinOffPreviewDto.Candidate;
import grafioschtrader.dto.SpinOffPreviewDto.Decision;
import grafioschtrader.dto.SpinOffPreviewDto.Target;
import grafioschtrader.dto.SpinOffWithholdingDto;
import grafioschtrader.dto.SpinOffWithholdingRowDto;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionAllotment;
import grafioschtrader.entities.SecurityActionApplication;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Transaction;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.SecurityActionApplicationJpaRepository;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.repository.SecurityaccountJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.service.SpinOffLegs.ChildLeg;
import grafioschtrader.service.SpinOffLegs.Rate;
import grafioschtrader.service.SpinOffLegs.TargetInput;
import grafioschtrader.types.SecurityActionRole;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.SpinOffTaxTreatmentDe;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManager;

/**
 * Previews, books and reverses the cash-neutral legs of a spin-off for one tenant. All targets of an account are booked
 * and reversed together: a sale and a repurchase of the parent and one purchase per target.
 */
@Service
public class SpinOffApplyService {
  private final SecurityActionJpaRepository actions;
  private final SecurityActionApplicationJpaRepository applications;
  private final TransactionJpaRepository transactions;
  private final SecurityaccountJpaRepository accounts;
  private final HistoryquoteJpaRepository quotes;
  private final SecuritysplitJpaRepository splits;
  private final GlobalparametersService parameters;
  private final TenantJpaRepository tenants;
  private final EntityManager entityManager;
  private final SpinOffParentRefreshService parentRefresh;
  private final DailyLimitService dailyLimitService;
  private final SecurityActionSupport support;

  public SpinOffApplyService(SecurityActionJpaRepository actions, SecurityActionApplicationJpaRepository applications,
      TransactionJpaRepository transactions, SecurityaccountJpaRepository accounts, HistoryquoteJpaRepository quotes,
      SecuritysplitJpaRepository splits, SecurityActionSupport support, GlobalparametersService parameters,
      TenantJpaRepository tenants, EntityManager entityManager, SpinOffParentRefreshService parentRefresh,
      DailyLimitService dailyLimitService) {
    this.actions = actions;
    this.applications = applications;
    this.transactions = transactions;
    this.accounts = accounts;
    this.quotes = quotes;
    this.splits = splits;
    this.support = support;
    this.parameters = parameters;
    this.tenants = tenants;
    this.entityManager = entityManager;
    this.parentRefresh = parentRefresh;
    this.dailyLimitService = dailyLimitService;
  }

  @Transactional(readOnly = true)
  public SpinOffPreviewDto preview(Integer id, Integer tenant) {
    SecurityAction action = actions.findById(id).filter(a -> a.getActionType() == SecurityActionType.SPIN_OFF)
        .orElseThrow(() -> invalid("gt.security.action.not.found"));
    requireUnapplied(id, tenant);
    support.requireEarlierActionsApplied(action, tenant);
    return buildPlan(action, tenant, false).preview();
  }

  /**
   * Books the legs of every account the tenant decided to book and connects the own bookings of every account the
   * tenant decided to link. An own booking keeps its amounts and receives no role, which tells it apart from a leg of
   * the system: reports and the German tax help go on treating it as the purchase or sale it is. The plan is built
   * again under the locks and must have the plan version of the confirmed preview. All legs of all accounts are written
   * in this one transaction.
   */
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public SecurityActionApplication apply(Integer id, Integer tenant, SpinOffApplyRequestDto request) {
    tenants.lockMonitoringTenant(tenant);
    SecurityAction action = actions.findByIdForUpdate(id).orElseThrow(() -> invalid("gt.security.action.not.found"));
    entityManager.refresh(action);
    Optional<SecurityActionApplication> existing = requireUnapplied(id, tenant);
    support.requireEarlierActionsApplied(action, tenant);
    if (request == null || request.decisions() == null) {
      throw stale();
    }
    List<SpinOffDecisionDto> decisions = request.decisions();
    if (decisions.isEmpty()) {
      return result(new SecurityActionApplication(), action, 0, 0);
    }
    Plan plan = buildPlan(action, tenant, true);
    if (!Objects.equals(plan.preview().planVersion(), request.planVersion())) {
      throw stale();
    }
    Map<Integer, SpinOffDecisionDto> accepted = validateDecisions(decisions, plan, action);
    int booked = (int) decisions.stream().filter(d -> d.decision() == Decision.BOOK).count();
    transactions.throwWhenTransactionLimitReached(tenant, (2 + action.getAllotments().size()) * booked);

    SecurityActionApplication application = existing.orElseGet(SecurityActionApplication::new);
    application.setSecurityAction(action);
    application.setIdTenant(tenant);
    application.setAppliedTime(LocalDateTime.now());
    application.setReversed(false);
    application.setIdTransactionSell(null);
    application.setIdTransactionBuy(null);
    applications.save(application);
    int linked = 0;
    for (AccountPlan row : plan.accounts()) {
      SpinOffDecisionDto decision = accepted.get(row.preview().idSecurityaccount());
      if (decision.decision() == Decision.BOOK) {
        transactions.saveAll(legs(action, tenant, application.getId(), plan, row, withheld(decision)));
      } else if (decision.decision() == Decision.LINK) {
        row.linked().forEach(t -> t.setIdSecurityActionApp(application.getId()));
        transactions.saveAll(row.linked());
        linked++;
      }
    }
    support.countApplication(id, tenant, 1);
    entityManager.refresh(action);
    support.scheduleRebuild(tenant);
    return result(application, action, booked + linked, decisions.size() - booked - linked);
  }

  private List<Transaction> legs(SecurityAction action, Integer tenant, Integer application, Plan plan, AccountPlan row,
      Map<Integer, Double> withheld) {
    Account account = row.preview();
    List<ChildLeg> children = new ArrayList<>();
    for (int i = 0; i < plan.targets().size(); i++) {
      TargetPlan target = plan.targets().get(i);
      AccountTarget accountTarget = account.targets().get(i);
      children.add(new ChildLeg(target.security(), accountTarget.units(), target.close(), row.targetRates().get(i),
          accountTarget.amount(), accountTarget.roundingDiff(),
          withheld.getOrDefault(target.security().getIdSecuritycurrency(), 0.0)));
    }
    return SpinOffLegs.book(action, tenant, application, row.cash(), account.idSecurityaccount(), account.parentUnits(),
        plan.preview().parentClose(), plan.salePrice(), account.saleAmount(), account.repurchaseAmount(),
        row.parentRate(), children);
  }

  private static Map<Integer, Double> withheld(SpinOffDecisionDto decision) {
    Map<Integer, Double> result = new HashMap<>();
    if (decision.withholdings() != null) {
      decision.withholdings().forEach(w -> result.put(w.idSecuritycurrency(), w.taxAmount()));
    }
    return result;
  }

  /**
   * Reverses the tenant's application: removes all system legs of all accounts and targets, withheld tax included, and
   * releases the own bookings that were linked, in one transaction.
   */
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void reverse(Integer id, Integer tenant) {
    tenants.lockMonitoringTenant(tenant);
    SecurityAction action = actions.findByIdForUpdate(id).orElseThrow(() -> invalid("gt.security.action.not.found"));
    var application = applications.findBySecurityAction_IdSecurityActionAndIdTenant(id, tenant)
        .orElseThrow(() -> invalid("gt.security.action.not.applied"));
    if (application.isReversed()) {
      throw invalid("gt.security.action.already.reversed");
    }
    List<Transaction> tagged = transactions.findByIdSecurityActionApp(application.getId());
    requireReversible(action, application, tagged);
    List<Transaction> legs = tagged.stream().filter(t -> t.getSecurityActionRole() != null).toList();
    List<Transaction> own = tagged.stream().filter(t -> t.getSecurityActionRole() == null).toList();

    application.setIdTransactionSell(null);
    application.setIdTransactionBuy(null);
    application.setReversed(true);
    applications.flush();
    own.forEach(t -> t.setIdSecurityActionApp(null));
    transactions.saveAll(own);
    transactions.deleteAll(legs);
    support.countApplication(id, tenant, -1);
    support.scheduleRebuild(tenant);
  }

  /**
   * Tells whether an application could be reversed now, for the plan of an administrator. Only the tenant learns what
   * is in the way.
   *
   * @param action      the action
   * @param application an active application of it
   * @return false when {@link #reverse} would refuse it
   */
  public boolean isReversible(SecurityAction action, SecurityActionApplication application) {
    try {
      requireReversible(action, application, transactions.findByIdSecurityActionApp(application.getId()));
      return true;
    } catch (DataViolationException | GeneralNotTranslatedWithArgumentsException _) {
      return false;
    }
  }

  private void requireReversible(SecurityAction action, SecurityActionApplication application,
      List<Transaction> tagged) {
    // The legs of a simulation environment are a copy of the source tenant's opening state, never its own application
    if (tagged.stream().anyMatch(Transaction::isSimulationOpening)) {
      throw new GeneralNotTranslatedWithArgumentsException("gt.simulation.opening.protected", null);
    }
    requireNoDependentBooking(action, application, application.getIdTenant(),
        tagged.stream().filter(t -> t.getSecurityActionRole() != null).toList());
  }

  /**
   * Corrects the tax withheld on child legs of the tenant's active application. A positive amount requires the target
   * to be taxed as a distribution; 0 is always allowed, for example after a refund that followed a reclassification.
   * The amount may not exceed the child amount before tax. The legs are written directly like on applying, so the
   * holdings are rebuilt afterwards.
   *
   * @param id           the spin-off
   * @param user         the user of the tenant, whose daily transaction budget is charged
   * @param withholdings the corrected amounts per child leg, in the currency of the cash account
   */
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void correctWithholding(Integer id, User user, List<SpinOffWithholdingDto> withholdings) {
    Integer tenant = user.getIdTenant();
    tenants.lockMonitoringTenant(tenant);
    SecurityAction action = actions.findByIdForUpdate(id).orElseThrow(() -> invalid("gt.security.action.not.found"));
    var application = applications.findBySecurityAction_IdSecurityActionAndIdTenant(id, tenant)
        .filter(a -> !a.isReversed()).orElseThrow(() -> invalid("gt.security.action.not.applied"));
    List<SpinOffWithholdingDto> requested = withholdings == null ? List.of() : withholdings;
    String entityName = Transaction.class.getSimpleName();
    dailyLimitService.check(user, entityName, requested.size());
    Map<Integer, Transaction> children = new HashMap<>();
    transactions.findByIdSecurityActionApp(application.getId()).stream()
        .filter(t -> t.getSecurityActionRole() == SecurityActionRole.SPIN_OFF_CHILD)
        .forEach(t -> children.put(t.getIdTransaction(), t));
    for (SpinOffWithholdingDto withholding : requested) {
      Transaction child = withholding == null ? null : children.get(withholding.idTransaction());
      if (child == null || child.isSimulationOpening()) {
        throw new DataViolationException("tax.cost", "gt.security.action.spinoff.withholding.invalid",
            new Object[] { "" });
      }
      Rate rate = new Rate(child.getIdCurrencypair(),
          child.getCurrencyExRate() == null ? 1.0 : child.getCurrencyExRate());
      int precision = parameters.getPrecisionForCurrency(child.getCashaccount().getCurrency());
      double oldTax = child.getTaxCost() == null ? 0
          : DataHelper.round(child.getTaxCost() * rate.multiplier(), precision);
      double gross = DataHelper.round(child.getCashaccountAmount() + oldTax, precision);
      double tax = requireWithholding(action.findAllotment(child.getSecurity().getIdSecuritycurrency()),
          withholding.taxAmount(), gross);
      child.setCashaccountAmount(DataHelper.round(gross - tax, precision));
      child.setTaxCost(SpinOffLegs.taxCost(tax, rate));
    }
    transactions.saveAll(children.values());
    dailyLimitService.log(user.getIdUser(), entityName, OperationType.UPDATE, requested.size());
    support.scheduleRebuild(tenant);
  }

  /**
   * The child legs of the tenant's active application with the tax withheld on each, for the correction view.
   *
   * @param id     the spin-off
   * @param tenant the tenant
   * @return one row per child leg, ordered by securities account and target
   */
  @Transactional(readOnly = true)
  public List<SpinOffWithholdingRowDto> withholdingRows(Integer id, Integer tenant) {
    SecurityAction action = actions.findById(id).orElseThrow(() -> invalid("gt.security.action.not.found"));
    var application = applications.findBySecurityAction_IdSecurityActionAndIdTenant(id, tenant)
        .filter(a -> !a.isReversed()).orElseThrow(() -> invalid("gt.security.action.not.applied"));
    List<SpinOffWithholdingRowDto> rows = new ArrayList<>();
    transactions.findByIdSecurityActionApp(application.getId()).stream()
        .filter(t -> t.getSecurityActionRole() == SecurityActionRole.SPIN_OFF_CHILD)
        .sorted(Comparator.comparing(Transaction::getIdSecurityaccount).thenComparing(Transaction::getIdTransaction))
        .forEach(child -> {
          var account = accounts.findByIdSecuritycashAccountAndIdTenant(child.getIdSecurityaccount(), tenant);
          SecurityActionAllotment allotment = action.findAllotment(child.getSecurity().getIdSecuritycurrency());
          String currency = child.getCashaccount().getCurrency();
          double rate = child.getCurrencyExRate() == null ? 1.0 : child.getCurrencyExRate();
          double tax = child.getTaxCost() == null ? 0
              : DataHelper.round(child.getTaxCost() * rate, parameters.getPrecisionForCurrency(currency));
          rows.add(new SpinOffWithholdingRowDto(child.getIdTransaction(), child.getSecurity().getName(),
              child.getSecurity().getIsin(), account == null ? "" : account.getName(), currency, tax,
              allotment != null && allotment.getTaxTreatmentDe() == SpinOffTaxTreatmentDe.TAXABLE_DISTRIBUTION));
        });
    return rows;
  }

  /**
   * Validates a withheld amount for the allotment of a target and returns it. It is at least 0, at most the absolute
   * child amount before tax, and above 0 only for a target taxed as a distribution.
   *
   * @param allotment   the allotment of the target, null when the security is no target of the action
   * @param taxAmount   the requested amount
   * @param childAmount the child amount before tax
   */
  private static double requireWithholding(SecurityActionAllotment allotment, Double taxAmount, double childAmount) {
    boolean distribution = allotment != null
        && allotment.getTaxTreatmentDe() == SpinOffTaxTreatmentDe.TAXABLE_DISTRIBUTION;
    boolean valid = allotment != null && taxAmount != null && Double.isFinite(taxAmount) && taxAmount >= 0
        && taxAmount <= Math.abs(childAmount) + 1e-9 && (distribution || taxAmount == 0);
    if (!valid) {
      throw new DataViolationException("tax.cost", "gt.security.action.spinoff.withholding.invalid",
          new Object[] { allotment == null ? "" : allotment.getIsinNew() });
    }
    return taxAmount;
  }

  /**
   * Refuses the reversal while something depends on a child purchase. For each target, a later booking of that target
   * in the same securities account that does not belong to this application blocks it, such as the cash settlement of a
   * fraction. So does another active application of a security action dated on or after the spin-off whose parent, ISIN
   * change successor or one of whose targets is a target of this action. A security action dated before the spin-off,
   * for example an ISIN change that created a target, does not depend on it. The message names the date, the target
   * and, for a booking, the securities account.
   */
  private void requireNoDependentBooking(SecurityAction action, SecurityActionApplication application, Integer tenant,
      List<Transaction> legs) {
    Map<Integer, Security> targets = new HashMap<>();
    action.getAllotments().forEach(a -> targets.put(a.getIdSecurityNew(), a.getSecurityNew()));
    Optional<Transaction> blockingTrade = Optional.empty();
    for (Map.Entry<Integer, Security> target : targets.entrySet()) {
      var childTransactions = transactions.findByIdTenantAndIdSecurity(tenant, target.getKey());
      Optional<Transaction> blocking = legs.stream()
          .filter(leg -> leg.getSecurityActionRole() == SecurityActionRole.SPIN_OFF_CHILD
              && target.getKey().equals(leg.getSecurity().getIdSecuritycurrency()))
          .flatMap(leg -> childTransactions.stream()
              .filter(t -> Objects.equals(leg.getIdSecurityaccount(), t.getIdSecurityaccount())
                  && !Objects.equals(t.getIdSecurityActionApp(), application.getId())
                  && Transaction.CALC_ORDER.compare(t, leg) > 0))
          .min(Comparator.comparing(Transaction::getTransactionDate));
      if (blocking.isPresent() && (blockingTrade.isEmpty()
          || blocking.get().getTransactionDate().isBefore(blockingTrade.get().getTransactionDate()))) {
        blockingTrade = blocking;
      }
    }
    if (blockingTrade.isPresent()) {
      Transaction trade = blockingTrade.get();
      var account = accounts.findByIdSecuritycashAccountAndIdTenant(trade.getIdSecurityaccount(), tenant);
      throw new DataViolationException("action.date", "gt.security.action.spinoff.reverse.blocked", new Object[] {
          trade.getTransactionDate(), trade.getSecurity().getName(), account == null ? "" : account.getName() });
    }
    requireNoDependentAction(action, application, tenant, targets);
  }

  private void requireNoDependentAction(SecurityAction action, SecurityActionApplication application, Integer tenant,
      Map<Integer, Security> targets) {
    record Dependent(LocalDate date, Security target) {
    }
    applications.findByIdTenant(tenant).stream().filter(a -> !a.isReversed() && !a.getId().equals(application.getId()))
        .map(SecurityActionApplication::getSecurityAction)
        .filter(other -> !other.getActionDate().isBefore(action.getActionDate()))
        .flatMap(other -> Stream
            .concat(Stream.of(other.getSecurityOld(), other.getSecurityNew()),
                other.getAllotments().stream().map(SecurityActionAllotment::getSecurityNew))
            .filter(s -> s != null && targets.containsKey(s.getIdSecuritycurrency()))
            .map(s -> new Dependent(other.getActionDate(), s)))
        .min(Comparator.comparing(Dependent::date)).ifPresent(d -> {
          throw new DataViolationException("action.date", "gt.security.action.spinoff.reverse.blocked.action",
              new Object[] { d.date(), d.target().getName() });
        });
  }

  private Optional<SecurityActionApplication> requireUnapplied(Integer id, Integer tenant) {
    var existing = applications.findBySecurityAction_IdSecurityActionAndIdTenant(id, tenant);
    if (existing.isPresent() && !existing.get().isReversed()) {
      throw invalid("gt.security.action.already.applied");
    }
    return existing;
  }

  /**
   * One target with its price.
   *
   * @param close      the close Z_k in the share basis of the ex-date
   * @param fxToParent the rate from the target currency to the parent currency on the price date
   */
  private record TargetPlan(SecurityActionAllotment allotment, Security security, LocalDate priceDate, double close,
      double fxToParent, List<Securitysplit> splits, List<Transaction> trades) {
  }

  /**
   * One securities account with the values its legs need.
   *
   * @param linked the own bookings that {@code LINK} connects, empty when they were not recognized
   */
  private record AccountPlan(Account preview, Cashaccount cash, Rate parentRate, List<Rate> targetRates,
      List<Transaction> linked) {
  }

  private record Plan(SpinOffPreviewDto preview, List<TargetPlan> targets, double salePrice,
      List<AccountPlan> accounts) {
  }

  private Plan buildPlan(SecurityAction action, Integer tenant, boolean applyingPreview) {
    LocalDate date = action.getActionDate();
    Security parent = action.getSecurityOld();
    Integer parentId = parent.getId();
    parentRefresh.requireNotPending(parentId);
    SpinOffActionService.requireLaterHistoryDetermined(actions, parentId,
        action.getAllotments().stream().map(SecurityActionAllotment::getIdSecurityNew).toList(), date);
    List<Transaction> parentTrades = transactions.findByIdTenantAndIdSecurity(tenant, parentId);
    List<TargetPlan> targets = new ArrayList<>();
    for (SecurityActionAllotment allotment : action.getAllotments()) {
      targets.add(targetPlan(allotment, parent, tenant, date));
    }
    if (Stream.concat(parentTrades.stream(), targets.stream().flatMap(t -> t.trades().stream()))
        .anyMatch(t -> t.isSimulationOpening() && t.getTransactionDate().isAfter(date))) {
      throw new GeneralNotTranslatedWithArgumentsException("gt.simulation.opening.protected", null);
    }
    List<Securitysplit> parentSplits = splits.findByIdSecuritycurrencyOrderBySplitDateAsc(parentId);
    Map<Integer, Double> entitlements = entitlement(parentTrades, parentSplits, date);
    if (entitlements.isEmpty()) {
      throw applyingPreview ? stale() : invalid("gt.security.action.no.holdings");
    }
    double parentClose = parentClose(quotes, parentId, parentSplits, date);
    List<TargetInput> inputs = targets.stream().map(t -> new TargetInput(t.security().getIdSecuritycurrency(),
        t.allotment().getRatio(), t.close(), t.fxToParent(), 0)).toList();
    double salePrice = SpinOffLegs.theoreticalParentClose(parentClose, inputs);
    List<AccountPlan> plans = new ArrayList<>();
    for (var entry : entitlements.entrySet()) {
      plans.add(accountPlan(entry.getKey(), entry.getValue(), tenant, parent, parentClose, parentTrades, parentSplits,
          targets, date));
    }
    List<Target> previewTargets = targets.stream()
        .map(t -> new Target(t.security().getIdSecuritycurrency(), t.security().getIsin(), t.security().getName(),
            t.security().getCurrency(), t.allotment().getFromFactor(), t.allotment().getToFactor(), t.priceDate(),
            t.close(), t.fxToParent(), t.allotment().getCostAllocation(), t.allotment().getTaxTreatmentDe()))
        .toList();
    List<Account> accountRows = plans.stream().map(AccountPlan::preview).toList();
    String planVersion = planVersion(action, parentClose, previewTargets, accountRows);
    return new Plan(
        new SpinOffPreviewDto(date, parentClose, parent.getCurrency(), planVersion, previewTargets, accountRows),
        targets, salePrice, plans);
  }

  /** A close in the share basis of the action date and the day it was quoted. */
  record DatedClose(LocalDate date, double close) {
  }

  /** The close of the parent on the ex-date, in the share basis of that day. */
  static double parentClose(HistoryquoteJpaRepository quotes, Integer parentId, List<Securitysplit> parentSplits,
      LocalDate date) {
    return quotes.findByIdSecuritycurrencyAndDate(parentId, date).filter(SpinOffApplyService::validClose)
        .map(q -> q.getClose() * Securitysplit.calcSplitFatorForFromDate(parentSplits, date))
        .orElseThrow(() -> invalid("gt.security.action.no.price.on.date"));
  }

  /** The first valid close of a target within ten days from the ex-date, in the share basis of the ex-date. */
  static DatedClose childClose(HistoryquoteJpaRepository quotes, Security child, List<Securitysplit> childSplits,
      LocalDate date) {
    return quotes
        .findByIdSecuritycurrencyAndDateBetweenOrderByDate(child.getIdSecuritycurrency(), date, date.plusDays(10))
        .stream().filter(SpinOffApplyService::validClose).findFirst()
        .map(
            q -> new DatedClose(q.getDate(), q.getClose() * Securitysplit.calcSplitFatorForFromDate(childSplits, date)))
        .orElseThrow(() -> new DataViolationException("action.date", "gt.security.action.spinoff.no.child.price",
            new Object[] { child.getIsin() + " " + child.getName() }));
  }

  /** Prices one target with {@link #childClose} and the rate to the parent on the day of that close. */
  private TargetPlan targetPlan(SecurityActionAllotment allotment, Security parent, Integer tenant, LocalDate date) {
    Security child = allotment.getSecurityNew();
    Integer childId = child.getIdSecuritycurrency();
    List<Securitysplit> childSplits = splits.findByIdSecuritycurrencyOrderBySplitDateAsc(childId);
    DatedClose childPrice = childClose(quotes, child, childSplits, date);
    double fxToParent = support.exchangeRate(child.getCurrency(), parent.getCurrency(), childPrice.date()).multiplier();
    return new TargetPlan(allotment, child, childPrice.date(), childPrice.close(), fxToParent, childSplits,
        transactions.findByIdTenantAndIdSecurity(tenant, childId));
  }

  /** Computes the legs and the proposed decision of one securities account. */
  private AccountPlan accountPlan(Integer accountId, double n, Integer tenant, Security parent, double parentClose,
      List<Transaction> parentTrades, List<Securitysplit> parentSplits, List<TargetPlan> targets, LocalDate date) {
    var account = accounts.findByIdSecuritycashAccountAndIdTenant(accountId, tenant);
    if (account == null) {
      throw invalid("gt.security.action.no.holdings");
    }
    Cashaccount cash = support.preferredCashaccount(account.getPortfolio().getId(), parent.getCurrency());
    String currency = cash.getCurrency();
    Rate parentRate = support.exchangeRate(parent.getCurrency(), currency, date);
    int precision = parameters.getPrecisionForCurrency(currency);
    List<Rate> targetRates = new ArrayList<>();
    List<TargetInput> inputs = new ArrayList<>();
    for (TargetPlan target : targets) {
      Rate rate = support.exchangeRate(target.security().getCurrency(), currency, date);
      targetRates.add(rate);
      inputs.add(new TargetInput(target.security().getIdSecuritycurrency(), target.allotment().getRatio(),
          target.close(), target.fxToParent(), rate.multiplier()));
    }
    var amounts = SpinOffLegs.amounts(n, parentClose, inputs, parentRate.multiplier(), precision);
    List<Transaction> parentWindow = candidates(parentTrades, accountId, date);
    boolean recorded = manuallyRecordedParent(parentWindow, n, parentSplits, date);
    List<Transaction> linked = new ArrayList<>();
    List<AccountTarget> accountTargets = new ArrayList<>();
    for (int i = 0; i < targets.size(); i++) {
      TargetPlan target = targets.get(i);
      double units = n * target.allotment().getRatio();
      List<Transaction> window = candidates(target.trades(), accountId, date);
      boolean targetRecorded = manuallyRecordedTarget(window, units, target.splits(), date);
      recorded |= targetRecorded;
      ownPurchase(window, units, target.splits(), date).ifPresent(linked::add);
      accountTargets.add(new AccountTarget(target.security().getIdSecuritycurrency(), units, units - Math.floor(units),
          targetRates.get(i).multiplier(), amounts.child()[i], amounts.roundingDiff()[i], targetRecorded,
          window.stream().map(SpinOffApplyService::candidate).toList()));
    }
    if (linked.size() == targets.size()) {
      linked.addAll(ownParentPair(parentWindow, n, parentSplits, date));
    } else {
      linked.clear();
    }
    Decision decision = !linked.isEmpty() ? Decision.LINK : recorded ? Decision.SKIP : Decision.BOOK;
    return new AccountPlan(
        new Account(accountId, account.getName(), currency, n, parentRate.multiplier(), amounts.sale(),
            amounts.repurchase(), accountTargets, parentWindow.stream().map(SpinOffApplyService::candidate).toList(),
            linked.stream().map(SpinOffApplyService::candidate).toList(), decision),
        cash, parentRate, targetRates, linked);
  }

  /**
   * SHA-256 over everything that feeds the amounts: the action, its allotments with target, ratio, allocation and
   * treatment, the parent close, every target close with its date and rate, and per account the entitled units, the
   * cash currency, the rates and the own bookings that can be linked.
   */
  static String planVersion(SecurityAction action, double parentClose, List<Target> targets, List<Account> rows) {
    StringBuilder text = new StringBuilder().append(action.getIdSecurityAction()).append('|').append(parentClose);
    for (SecurityActionAllotment a : action.getAllotments()) {
      text.append("|A").append(a.getIdSecurityActionAllotment()).append(',').append(a.getIdSecurityNew()).append(',')
          .append(a.getFromFactor()).append(':').append(a.getToFactor()).append(',').append(a.getCostAllocation())
          .append(',').append(a.getTaxTreatmentDe());
    }
    for (Target t : targets) {
      text.append("|T").append(t.idSecuritycurrency()).append(',').append(t.priceDate()).append(',').append(t.close())
          .append(',').append(t.fxToParent());
    }
    for (Account row : rows) {
      text.append("|S").append(row.idSecurityaccount()).append(',').append(row.parentUnits()).append(',')
          .append(row.cashCurrency()).append(',').append(row.parentRate());
      row.targets().forEach(t -> text.append(',').append(t.rate()));
      row.linked().forEach(t -> text.append(",L").append(t.idTransaction()));
    }
    return SecurityActionSupport.fingerprint(text);
  }

  static Map<Integer, Double> entitlement(List<Transaction> parentTrades, List<Securitysplit> splits, LocalDate date) {
    Map<Integer, Double> units = new TreeMap<>();
    for (Transaction trade : parentTrades) {
      int sign = switch (trade.getTransactionType()) {
      case ACCUMULATE -> 1;
      case REDUCE -> -1;
      default -> 0;
      };
      if (sign != 0 && trade.getIdSecurityaccount() != null && trade.getTransactionDate().isBefore(date)) {
        units.merge(trade.getIdSecurityaccount(), sign * unitsOnDate(trade, splits, date), Double::sum);
      }
    }
    units.values().removeIf(n -> DataBusinessHelper.round(n) <= 0);
    return units;
  }

  static double unitsOnDate(Transaction tx, List<Securitysplit> splits, LocalDate date) {
    return tx.getUnits() * Securitysplit.calcSplitFatorForFromDate(splits, tx.getTransactionDate())
        / Securitysplit.calcSplitFatorForFromDate(splits, date);
  }

  static List<Transaction> candidates(List<Transaction> trades, Integer account, LocalDate date) {
    return trades.stream()
        .filter(t -> account.equals(t.getIdSecurityaccount()) && t.getIdSecurityActionApp() == null
            && !t.isSimulationOpening() && !t.getTransactionDate().isBefore(date.minusDays(10))
            && !t.getTransactionDate().isAfter(date.plusDays(10)))
        .sorted(Transaction.CALC_ORDER).toList();
  }

  /**
   * Tells whether the tenant appears to have recorded the allotment of one target by an own booking: a purchase of the
   * target over the allotted units, within one unit for a settled fraction, as an import of the bank's delivery
   * statement creates it. The candidates come from the window around the action date and exclude system bookings.
   */
  static boolean manuallyRecordedTarget(List<Transaction> child, double units, List<Securitysplit> childSplits,
      LocalDate date) {
    return child.stream()
        .anyMatch(t -> t.getIdSecurityTransfer() == null && t.getUnits() != null
            && t.getTransactionType() == TransactionType.ACCUMULATE
            && Math.abs(unitsOnDate(t, childSplits, date) - units) <= 1);
  }

  /**
   * The own purchase by which the tenant recorded the allotment of one target. It is dated on the ex-date or in the ten
   * days after it and has exactly the allotted units, or their whole part when a fraction was settled in cash.
   *
   * @param window      the own bookings of the target around the ex-date, see {@link #candidates}
   * @param units       the allotted units
   * @param childSplits the splits of the target
   * @param date        the ex-date
   * @return the purchase, empty when none or more than one fits
   */
  static Optional<Transaction> ownPurchase(List<Transaction> window, double units, List<Securitysplit> childSplits,
      LocalDate date) {
    double whole = Math.floor(DataBusinessHelper.round(units));
    List<Transaction> matching = window.stream().filter(t -> t.getTransactionType() == TransactionType.ACCUMULATE
        && linkable(t) && !t.getTransactionDate().isBefore(date)).filter(t -> {
          double bought = unitsOnDate(t, childSplits, date);
          return DataBusinessHelper.round(bought - units) == 0 || DataBusinessHelper.round(bought - whole) == 0;
        }).toList();
    return matching.size() == 1 ? Optional.of(matching.getFirst()) : Optional.empty();
  }

  /**
   * The own sale and repurchase of the whole parent position on one day, by which some banks show a spin-off.
   *
   * @return sale and repurchase, empty when there is no such day or the bookings of a day are ambiguous
   */
  static List<Transaction> ownParentPair(List<Transaction> window, double n, List<Securitysplit> parentSplits,
      LocalDate date) {
    Map<LocalDate, List<Transaction>> byDay = window.stream()
        .filter(t -> linkable(t) && DataBusinessHelper.round(unitsOnDate(t, parentSplits, date) - n) == 0)
        .filter(t -> t.getTransactionType() == TransactionType.REDUCE
            || t.getTransactionType() == TransactionType.ACCUMULATE)
        .collect(Collectors.groupingBy(Transaction::getTransactionDate, TreeMap::new, Collectors.toList()));
    return byDay.values().stream()
        .filter(day -> day.size() == 2 && day.get(0).getTransactionType() != day.get(1).getTransactionType())
        .findFirst().orElse(List.of());
  }

  /** Whether an own booking is free to be connected to a security action. */
  static boolean linkable(Transaction t) {
    return t.getIdSecurityTransfer() == null && t.getUnits() != null && t.getConnectedIdTransaction() == null
        && !IsinChangePairDetector.SYSTEM_CREATED.equals(t.getNote());
  }

  /**
   * Tells whether the tenant appears to have recorded the parent side of the spin-off by own bookings: a sale of the
   * entitled parent units followed by their repurchase.
   */
  static boolean manuallyRecordedParent(List<Transaction> parent, double n, List<Securitysplit> parentSplits,
      LocalDate date) {
    List<Transaction> matchingParent = parent.stream().filter(trade -> trade.getIdSecurityTransfer() == null
        && trade.getUnits() != null && DataBusinessHelper.round(unitsOnDate(trade, parentSplits, date) - n) == 0)
        .toList();
    Optional<LocalDateTime> sale = matchingParent.stream().filter(t -> t.getTransactionType() == TransactionType.REDUCE)
        .map(Transaction::getTransactionTime).min(Comparator.naturalOrder());
    return sale.isPresent() && matchingParent.stream().anyMatch(
        t -> t.getTransactionType() == TransactionType.ACCUMULATE && !t.getTransactionTime().isBefore(sale.get()));
  }

  static Candidate candidate(Transaction trade) {
    return new Candidate(trade.getId(), trade.getTransactionTime(), trade.getSecurity().getIdSecuritycurrency(),
        trade.getTransactionType(), trade.getUnits(), trade.getQuotation());
  }

  static boolean validClose(Historyquote quote) {
    return quote.getClose() > 0 && Double.isFinite(quote.getClose());
  }

  /**
   * Checks that there is exactly one decision per account of the plan and that every withheld amount belongs to a
   * target taxed as a distribution and stays within its child amount. Withheld amounts come only with {@code BOOK}, and
   * {@code LINK} only for an account whose own bookings were recognized.
   */
  private Map<Integer, SpinOffDecisionDto> validateDecisions(List<SpinOffDecisionDto> decisions, Plan plan,
      SecurityAction action) {
    Map<Integer, SpinOffDecisionDto> byAccount = new HashMap<>();
    for (SpinOffDecisionDto decision : decisions) {
      if (decision == null || decision.decision() == null
          || byAccount.putIfAbsent(decision.idSecurityaccount(), decision) != null) {
        throw stale();
      }
    }
    if (byAccount.size() != plan.accounts().size()) {
      throw stale();
    }
    for (AccountPlan row : plan.accounts()) {
      var decision = byAccount.get(row.preview().idSecurityaccount());
      if (decision == null) {
        throw stale();
      }
      if (decision.decision() == Decision.LINK && row.linked().isEmpty()) {
        throw new DataViolationException("action.date", "gt.security.action.spinoff.link.invalid",
            new Object[] { row.preview().accountName() });
      }
      validateWithholdings(decision, row.preview(), action);
    }
    return byAccount;
  }

  private static void validateWithholdings(SpinOffDecisionDto decision, Account row, SecurityAction action) {
    if (decision.withholdings() == null || decision.withholdings().isEmpty()) {
      return;
    }
    Map<Integer, AccountTarget> targets = new HashMap<>();
    row.targets().forEach(t -> targets.put(t.idSecuritycurrency(), t));
    Set<Integer> seen = new HashSet<>();
    for (SpinOffDecisionDto.Withholding w : decision.withholdings()) {
      AccountTarget target = w == null ? null : targets.get(w.idSecuritycurrency());
      SecurityActionAllotment allotment = target == null ? null : action.findAllotment(w.idSecuritycurrency());
      if (decision.decision() != Decision.BOOK || allotment == null || !seen.add(w.idSecuritycurrency())) {
        throw new DataViolationException("tax.cost", "gt.security.action.spinoff.withholding.invalid",
            new Object[] { allotment == null ? "" : allotment.getIsinNew() });
      }
      requireWithholding(allotment, w.taxAmount(), target.amount());
    }
  }

  private SecurityActionApplication result(SecurityActionApplication application, SecurityAction action, int booked,
      int skipped) {
    application.setSecurityAction(action);
    application.setBookedAccounts(booked);
    application.setSkippedAccounts(skipped);
    application.setAlreadyPerformedCount(skipped);
    return application;
  }

  private static DataViolationException stale() {
    return invalid("gt.security.action.spinoff.preview.stale");
  }

  private static DataViolationException invalid(String key) {
    return new DataViolationException("action.date", key, null);
  }
}
