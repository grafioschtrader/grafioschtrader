package grafioschtrader.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.TaskDataChange;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.GeneralNotTranslatedWithArgumentsException;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.dto.MergerApplyRequestDto;
import grafioschtrader.dto.MergerApplyRequestDto.AccountDecision;
import grafioschtrader.dto.MergerPreviewDto;
import grafioschtrader.dto.MergerPreviewDto.Account;
import grafioschtrader.dto.MergerPreviewDto.Candidate;
import grafioschtrader.dto.MergerPreviewDto.Decision;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionAllotment;
import grafioschtrader.entities.SecurityActionApplication;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.Transaction;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.SecurityActionApplicationJpaRepository;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.repository.SecurityaccountJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.service.SpinOffLegs.Rate;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.TaskTypeExtended;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManager;

/**
 * Applies a merger to the holdings of one tenant and reverses it. Per entitled securities account the tenant books the
 * sale of the old position at the value of the consideration, the purchase of the successor and the sale of a fraction
 * paid in cash, connects a sale and purchase the user recorded, or skips the account. The bookings are written
 * directly, independent of the closed period, and the holdings of the tenant are rebuilt afterwards.
 */
@Service
public class MergerApplyService {
  /** Days after the action date in which the first valid close of the successor is searched. */
  private static final int PRICE_WINDOW_DAYS = 10;

  private final SecurityActionJpaRepository actions;
  private final SecurityActionApplicationJpaRepository applications;
  private final TransactionJpaRepository transactions;
  private final SecurityaccountJpaRepository accounts;
  private final HistoryquoteJpaRepository quotes;
  private final SecuritysplitJpaRepository splits;
  private final SecurityActionSupport support;
  private final GlobalparametersService parameters;
  private final TaskDataChangeJpaRepository tasks;
  private final TenantJpaRepository tenants;
  private final EntityManager entityManager;

  public MergerApplyService(SecurityActionJpaRepository actions, SecurityActionApplicationJpaRepository applications,
      TransactionJpaRepository transactions, SecurityaccountJpaRepository accounts, HistoryquoteJpaRepository quotes,
      SecuritysplitJpaRepository splits, SecurityActionSupport support, GlobalparametersService parameters,
      TaskDataChangeJpaRepository tasks, TenantJpaRepository tenants, EntityManager entityManager) {
    this.actions = actions;
    this.applications = applications;
    this.transactions = transactions;
    this.accounts = accounts;
    this.quotes = quotes;
    this.splits = splits;
    this.support = support;
    this.parameters = parameters;
    this.tasks = tasks;
    this.tenants = tenants;
    this.entityManager = entityManager;
  }

  /**
   * The proposed bookings of the tenant, one row per entitled securities account.
   *
   * @param id     the merger
   * @param tenant the tenant
   * @return the preview with its plan version
   */
  @Transactional(readOnly = true)
  public MergerPreviewDto preview(Integer id, Integer tenant) {
    SecurityAction action = actions.findById(id).filter(a -> a.getActionType() == SecurityActionType.MERGER)
        .orElseThrow(() -> invalid("gt.security.action.not.found"));
    requireUnapplied(id, tenant);
    return buildPlan(action, tenant, false).preview();
  }

  /**
   * Carries out the decision of every securities account. The plan is built again under the locks and must have the
   * plan version of the confirmed preview. All bookings of all accounts are written in this one transaction.
   *
   * @param id      the merger
   * @param tenant  the tenant
   * @param request the plan version of the confirmed preview and one decision per securities account
   * @return the application with the number of booked and skipped accounts
   */
  @Transactional
  public SecurityActionApplication apply(Integer id, Integer tenant, MergerApplyRequestDto request) {
    tenants.lockMonitoringTenant(tenant);
    SecurityAction action = actions.findByIdForUpdate(id).filter(a -> a.getActionType() == SecurityActionType.MERGER)
        .orElseThrow(() -> invalid("gt.security.action.not.found"));
    entityManager.refresh(action);
    Optional<SecurityActionApplication> existing = requireUnapplied(id, tenant);
    if (request == null || request.decisions() == null) {
      throw stale(action);
    }
    if (request.decisions().isEmpty()) {
      return result(new SecurityActionApplication(), action, 0, 0);
    }
    Plan plan = buildPlan(action, tenant, true);
    if (!Objects.equals(plan.preview().planVersion(), request.planVersion())) {
      throw stale(action);
    }
    Map<Integer, Decision> decisions = validateDecisions(request.decisions(), plan, action);
    long booking = plan.accounts().stream().filter(r -> decisions.get(r.preview().idSecurityaccount()) == Decision.BOOK)
        .mapToLong(r -> legCount(action, r)).sum();
    transactions.throwWhenTransactionLimitReached(tenant, (int) booking);

    SecurityActionApplication application = existing.orElseGet(SecurityActionApplication::new);
    application.setSecurityAction(action);
    application.setIdTenant(tenant);
    application.setAppliedTime(LocalDateTime.now());
    application.setReversed(false);
    application.setIdTransactionSell(null);
    application.setIdTransactionBuy(null);
    applications.save(application);
    int booked = 0;
    for (AccountPlan row : plan.accounts()) {
      Decision decision = decisions.get(row.preview().idSecurityaccount());
      Transaction[] pair = decision == Decision.BOOK ? book(action, tenant, application.getId(), plan, row)
          : decision == Decision.LINK ? link(application.getId(), row) : null;
      if (pair != null) {
        booked++;
        if (application.getIdTransactionSell() == null) {
          application.setIdTransactionSell(pair[0].getIdTransaction());
          application.setIdTransactionBuy(pair[1] == null ? null : pair[1].getIdTransaction());
        }
      }
    }
    applications.save(application);
    actions.incrementAppliedCount(id, 1);
    entityManager.refresh(action);
    scheduleRebuild(tenant);
    return result(application, action, booked, decisions.size() - booked);
  }

  /**
   * Reverses the tenant's application. The bookings the system created are deleted, the fraction included; the
   * bookings of the user that were connected keep their amounts and lose only the connection.
   *
   * @param id     the merger
   * @param tenant the tenant
   */
  @Transactional
  public void reverse(Integer id, Integer tenant) {
    tenants.lockMonitoringTenant(tenant);
    SecurityAction action = actions.findByIdForUpdate(id).orElseThrow(() -> invalid("gt.security.action.not.found"));
    var application = applications.findBySecurityAction_IdSecurityActionAndIdTenant(id, tenant)
        .orElseThrow(() -> invalid("gt.security.action.not.applied"));
    if (application.isReversed()) {
      throw invalid("gt.security.action.already.reversed");
    }
    List<Transaction> tagged = transactions.findByIdSecurityActionApp(application.getId());
    if (tagged.stream().anyMatch(Transaction::isSimulationOpening)) {
      throw new GeneralNotTranslatedWithArgumentsException("gt.simulation.opening.protected", null);
    }
    requireNoDependentAction(action, application, tenant);
    List<Transaction> system = tagged.stream().filter(MergerApplyService::systemCreated).toList();
    requireSuccessorStaysPositive(action, tenant, system);

    application.setIdTransactionSell(null);
    application.setIdTransactionBuy(null);
    application.setReversed(true);
    applications.flush();
    tagged.forEach(t -> t.setConnectedIdTransaction(null));
    tagged.stream().filter(t -> !systemCreated(t)).forEach(t -> t.setIdSecurityActionApp(null));
    transactions.saveAll(tagged);
    transactions.flush();
    transactions.deleteAll(system);
    actions.incrementAppliedCount(id, -1);
    scheduleRebuild(tenant);
  }

  /**
   * Books the legs of one account and connects sale and purchase. The sale is saved first, so that the purchase can
   * refer to it, and receives the id of the purchase afterwards.
   *
   * @return the sale and the purchase, the purchase null for a merger in cash only
   */
  private Transaction[] book(SecurityAction action, Integer tenant, Integer application, Plan plan, AccountPlan row) {
    if (row.saleOnOrAfter()) {
      throw new DataViolationException("action.date", "gt.security.action.merger.book.recorded",
          new Object[] { row.preview().accountName() });
    }
    List<Transaction> legs = MergerLegs.book(action, tenant, application, row.cash(),
        row.preview().idSecurityaccount(), row.preview().units(),
        plan.successorClose() == null ? 0 : plan.successorClose(), row.amounts(), row.oldRate(), row.newRate());
    Transaction sale = transactions.save(legs.get(0));
    if (legs.size() == 1) {
      return new Transaction[] { sale, null };
    }
    Transaction purchase = legs.get(1);
    purchase.setConnectedIdTransaction(sale.getIdTransaction());
    purchase = transactions.save(purchase);
    sale.setConnectedIdTransaction(purchase.getIdTransaction());
    transactions.save(sale);
    if (legs.size() > 2) {
      transactions.save(legs.get(2));
    }
    return new Transaction[] { sale, purchase };
  }

  /** Connects the sale and purchase the user recorded in one account to the application and to each other. */
  private Transaction[] link(Integer application, AccountPlan row) {
    Transaction sale = row.linkSale();
    Transaction purchase = row.linkPurchase();
    sale.setIdSecurityActionApp(application);
    if (purchase != null) {
      purchase.setIdSecurityActionApp(application);
      purchase.setConnectedIdTransaction(sale.getIdTransaction());
      sale.setConnectedIdTransaction(purchase.getIdTransaction());
      transactions.save(purchase);
    }
    transactions.save(sale);
    return new Transaction[] { sale, purchase };
  }

  private static int legCount(SecurityAction action, AccountPlan row) {
    return action.getSecurityNew() == null ? 1 : row.amounts().fraction() > 0 ? 3 : 2;
  }

  /**
   * Prices the merger and calculates every entitled account. Refuses a tenant that bought the old security on or after
   * the action date and a simulation opening after it on the old security or the successor.
   */
  private Plan buildPlan(SecurityAction action, Integer tenant, boolean applyingPreview) {
    LocalDate date = action.getActionDate();
    Security old = action.getSecurityOld();
    Security successor = action.getSecurityNew();
    Integer oldId = old.getIdSecuritycurrency();
    SpinOffActionService.requireLaterHistoryDetermined(actions, oldId,
        successor == null ? List.of() : List.of(successor.getIdSecuritycurrency()), date);
    List<Transaction> oldTrades = transactions.findByIdTenantAndIdSecurity(tenant, oldId);
    List<Transaction> newTrades = successor == null ? List.of()
        : transactions.findByIdTenantAndIdSecurity(tenant, successor.getIdSecuritycurrency());
    if (Stream.concat(oldTrades.stream(), newTrades.stream())
        .anyMatch(t -> t.isSimulationOpening() && t.getTransactionDate().isAfter(date))) {
      throw new GeneralNotTranslatedWithArgumentsException("gt.simulation.opening.protected", null);
    }
    List<Securitysplit> oldSplits = splits.findByIdSecuritycurrencyOrderBySplitDateAsc(oldId);
    Map<Integer, Double> entitlements = SpinOffApplyService.entitlement(oldTrades, oldSplits, date);
    if (entitlements.isEmpty()) {
      throw applyingPreview ? stale(action) : invalid("gt.security.action.no.holdings");
    }
    if (oldTrades.stream().anyMatch(t -> t.getTransactionType() == TransactionType.ACCUMULATE
        && t.getIdSecurityActionApp() == null && !t.getTransactionDate().isBefore(date))) {
      throw new DataViolationException("action.date", "gt.security.action.merger.trade.after",
          new Object[] { old.getName(), date });
    }
    SuccessorPrice price = successor == null ? null : successorPrice(successor, date);
    Trades trades = new Trades(oldTrades, oldSplits, newTrades,
        successor == null ? List.of() : splits.findByIdSecuritycurrencyOrderBySplitDateAsc(successor.getId()));
    List<AccountPlan> plans = new ArrayList<>();
    for (var entry : entitlements.entrySet()) {
      plans.add(accountPlan(action, entry.getKey(), entry.getValue(), tenant, price, trades));
    }
    List<Account> rows = plans.stream().map(AccountPlan::preview).toList();
    Double close = price == null ? null : price.close();
    MergerPreviewDto preview = new MergerPreviewDto(date, old.getCurrency(), action.getCashAmount(),
        action.getFromFactor(), action.getToFactor(), action.getFractionPrice(),
        successor == null ? null : successor.getIsin(), successor == null ? null : successor.getName(),
        successor == null ? null : successor.getCurrency(), close, price == null ? null : price.date(),
        planVersion(action, price, rows, plans), rows);
    return new Plan(preview, close, plans);
  }

  /** The first valid close of the successor in the ten days from the action date, in the share basis of that day. */
  private SuccessorPrice successorPrice(Security successor, LocalDate date) {
    Integer id = successor.getIdSecuritycurrency();
    List<Securitysplit> successorSplits = splits.findByIdSecuritycurrencyOrderBySplitDateAsc(id);
    Historyquote quote = firstValidClose(quotes, id, date)
        .orElseThrow(() -> new DataViolationException("action.date", "gt.security.action.merger.no.successor.price",
            new Object[] { successor.getIsin() + " " + successor.getName(), date }));
    return new SuccessorPrice(quote.getDate(),
        quote.getClose() * Securitysplit.calcSplitFatorForFromDate(successorSplits, date));
  }

  /**
   * The first valid close of a security in the ten days from a date.
   *
   * @param quotes the history quote repository
   * @param id     the security
   * @param date   the first day searched
   * @return the quote, empty when there is none in the window
   */
  static Optional<Historyquote> firstValidClose(HistoryquoteJpaRepository quotes, Integer id, LocalDate date) {
    return quotes.findByIdSecuritycurrencyAndDateBetweenOrderByDate(id, date, date.plusDays(PRICE_WINDOW_DAYS))
        .stream().filter(SpinOffApplyService::validClose).findFirst();
  }

  /** Computes the amounts, the recognized own bookings and the proposed decision of one securities account. */
  private AccountPlan accountPlan(SecurityAction action, Integer accountId, double units, Integer tenant,
      SuccessorPrice price, Trades trades) {
    var account = accounts.findByIdSecuritycashAccountAndIdTenant(accountId, tenant);
    if (account == null) {
      throw invalid("gt.security.action.no.holdings");
    }
    LocalDate date = action.getActionDate();
    Security old = action.getSecurityOld();
    Security successor = action.getSecurityNew();
    Cashaccount cash = support.preferredCashaccount(account.getPortfolio().getId(), old.getCurrency());
    String currency = cash.getCurrency();
    Rate oldRate = support.exchangeRate(old.getCurrency(), currency, date);
    Rate newRate = successor == null ? new Rate(null, 1)
        : support.exchangeRate(successor.getCurrency(), currency, date);
    double fxNewToOld = successor == null ? 1
        : support.exchangeRate(successor.getCurrency(), old.getCurrency(), date).multiplier();
    double ratio = successor == null ? 0 : action.getToFactor() / (double) action.getFromFactor();
    double cashAmount = action.getCashAmount() == null ? 0 : action.getCashAmount();
    var amounts = MergerLegs.amounts(units, cashAmount, ratio, price == null ? 0 : price.close(),
        action.getFractionPrice(), oldRate.multiplier(), newRate.multiplier(), fxNewToOld,
        parameters.getPrecisionForCurrency(currency));
    List<Transaction> oldWindow = SpinOffApplyService.candidates(trades.old(), accountId, date);
    List<Transaction> newWindow = SpinOffApplyService.candidates(trades.successor(), accountId, date);
    Recognized recognized = recognize(oldWindow, newWindow, units, ratio, trades, date);
    boolean saleOnOrAfter = saleOnOrAfter(trades.old(), accountId, date);
    Decision decision = proposal(recognized, successor != null, saleOnOrAfter);
    List<Candidate> candidates = Stream.concat(oldWindow.stream(), newWindow.stream()).sorted(Transaction.CALC_ORDER)
        .map(MergerApplyService::candidate).toList();
    Account preview = new Account(accountId, account.getName(), currency, units, amounts.successorUnits(),
        amounts.fraction(), amounts.cashPart(), amounts.sale(), amounts.purchase(), amounts.fractionAmount(),
        amounts.saleRoundingDiff(), idOf(recognized.sale()), idOf(recognized.purchase()), candidates, decision);
    return new AccountPlan(preview, cash, oldRate, newRate, fxNewToOld, amounts, recognized.sale(),
        recognized.purchase(), saleOnOrAfter);
  }

  /**
   * Finds the own bookings of one account that record the merger: a sale of all entitled old units on or after the
   * action date and, for a merger with a successor, a purchase of the successor units on the same day, within one unit
   * for a fraction paid in cash. Neither may come from a security transfer, be connected to another booking or carry
   * the note of a system booking, because reversing the merger would otherwise delete or disconnect it.
   */
  static Recognized recognize(List<Transaction> oldWindow, List<Transaction> newWindow, double units, double ratio,
      Trades trades, LocalDate date) {
    Optional<Transaction> sale = oldWindow.stream()
        .filter(t -> t.getTransactionType() == TransactionType.REDUCE && linkable(t)
            && !t.getTransactionDate().isBefore(date)
            && DataBusinessHelper.round(SpinOffApplyService.unitsOnDate(t, trades.oldSplits(), date) - units) == 0)
        .findFirst();
    if (ratio == 0) {
      return new Recognized(sale.orElse(null), null, false);
    }
    double successorUnits = units * ratio;
    Transaction purchase = sale.isEmpty() ? null
        : purchase(newWindow, successorUnits, trades, date, sale.get().getTransactionDate());
    return new Recognized(sale.orElse(null), purchase,
        purchase != null || purchase(newWindow, successorUnits, trades, date, null) != null);
  }

  /**
   * A purchase of the successor units, within one unit for a fraction paid in cash.
   *
   * @param saleDay the day the purchase must be on, null for any day of the window
   */
  private static Transaction purchase(List<Transaction> newWindow, double successorUnits, Trades trades,
      LocalDate date, LocalDate saleDay) {
    return newWindow.stream()
        .filter(t -> t.getTransactionType() == TransactionType.ACCUMULATE && linkable(t)
            && (saleDay == null || saleDay.equals(t.getTransactionDate()))
            && Math.abs(SpinOffApplyService.unitsOnDate(t, trades.successorSplits(), date) - successorUnits) <= 1)
        .findFirst().orElse(null);
  }

  private static boolean linkable(Transaction t) {
    return t.getIdSecurityTransfer() == null && t.getUnits() != null && t.getConnectedIdTransaction() == null
        && !IsinChangePairDetector.SYSTEM_CREATED.equals(t.getNote());
  }

  /** Whether the old security was sold in an account on or after the action date, in whatever way. */
  static boolean saleOnOrAfter(List<Transaction> oldTrades, Integer accountId, LocalDate date) {
    return oldTrades.stream().anyMatch(t -> accountId.equals(t.getIdSecurityaccount())
        && t.getTransactionType() == TransactionType.REDUCE && !t.getTransactionDate().isBefore(date));
  }

  /**
   * The proposed decision of one account: {@code LINK} when the own sale and, with a successor, the own purchase were
   * recognized; {@code SKIP} when only one of them was, or when the old security was sold on or after the action date
   * in some other way; {@code BOOK} otherwise.
   */
  static Decision proposal(Recognized recognized, boolean withSuccessor, boolean saleOnOrAfter) {
    if (recognized.sale() != null && (!withSuccessor || recognized.purchase() != null)) {
      return Decision.LINK;
    }
    return recognized.sale() != null || recognized.purchaseFound() || saleOnOrAfter ? Decision.SKIP : Decision.BOOK;
  }

  /**
   * SHA-256 over everything that feeds the amounts: the terms of the action, the successor close with its date, and per
   * account the entitled units, the cash currency, the three rates and the recognized own bookings.
   */
  static String planVersion(SecurityAction action, SuccessorPrice price, List<Account> rows, List<AccountPlan> plans) {
    StringBuilder text = new StringBuilder().append(action.getIdSecurityAction()).append('|')
        .append(action.getActionDate()).append('|').append(action.getCashAmount()).append('|')
        .append(action.getFromFactor()).append(':').append(action.getToFactor()).append('|')
        .append(action.getFractionPrice()).append('|')
        .append(action.getSecurityNew() == null ? null : action.getSecurityNew().getIdSecuritycurrency());
    if (price != null) {
      text.append("|Z").append(price.date()).append(',').append(price.close());
    }
    for (int i = 0; i < rows.size(); i++) {
      Account row = rows.get(i);
      AccountPlan plan = plans.get(i);
      text.append("|S").append(row.idSecurityaccount()).append(',').append(row.units()).append(',')
          .append(row.cashCurrency()).append(',').append(plan.oldRate().multiplier()).append(',')
          .append(plan.newRate().multiplier()).append(',').append(plan.fxNewToOld()).append(',')
          .append(row.linkSale()).append(',').append(row.linkPurchase()).append(',').append(row.decision());
    }
    try {
      return HexFormat.of()
          .formatHex(MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * Checks that there is exactly one decision per account of the plan and that LINK names an account whose own sale
   * and, with a successor, own purchase were recognized.
   */
  private Map<Integer, Decision> validateDecisions(List<AccountDecision> decisions, Plan plan, SecurityAction action) {
    Map<Integer, Decision> byAccount = new HashMap<>();
    for (AccountDecision decision : decisions) {
      if (decision == null || decision.decision() == null
          || byAccount.putIfAbsent(decision.idSecurityaccount(), decision.decision()) != null) {
        throw stale(action);
      }
    }
    if (byAccount.size() != plan.accounts().size()) {
      throw stale(action);
    }
    for (AccountPlan row : plan.accounts()) {
      Decision decision = byAccount.get(row.preview().idSecurityaccount());
      if (decision == null) {
        throw stale(action);
      }
      if (decision == Decision.LINK
          && (row.linkSale() == null || action.getSecurityNew() != null && row.linkPurchase() == null)) {
        throw new DataViolationException("action.date", "gt.security.action.merger.link.invalid",
            new Object[] { row.preview().accountName() });
      }
    }
    return byAccount;
  }

  /**
   * Refuses the reversal while another active application of the tenant dated on or after the merger concerns the old
   * security or the successor, for example a later ISIN change or spin-off of the successor.
   */
  private void requireNoDependentAction(SecurityAction action, SecurityActionApplication application, Integer tenant) {
    record Dependent(LocalDate date, Security security) {
    }
    List<Integer> concerned = Stream.of(action.getSecurityOld(), action.getSecurityNew()).filter(Objects::nonNull)
        .map(Security::getIdSecuritycurrency).toList();
    applications.findByIdTenant(tenant).stream().filter(a -> !a.isReversed() && !a.getId().equals(application.getId()))
        .map(SecurityActionApplication::getSecurityAction)
        .filter(other -> !other.getActionDate().isBefore(action.getActionDate()))
        .flatMap(other -> Stream
            .concat(Stream.of(other.getSecurityOld(), other.getSecurityNew()),
                other.getAllotments().stream().map(SecurityActionAllotment::getSecurityNew))
            .filter(s -> s != null && concerned.contains(s.getIdSecuritycurrency()))
            .map(s -> new Dependent(other.getActionDate(), s)))
        .min(Comparator.comparing(Dependent::date)).ifPresent(d -> {
          throw new DataViolationException("action.date", "gt.security.action.merger.reverse.blocked.action",
              new Object[] { d.date(), d.security().getName() });
        });
  }

  /**
   * Refuses the reversal when a booking of the successor on or after the action date in an account the merger booked
   * into would leave fewer than zero successor units once the system purchase and fraction are gone.
   */
  private void requireSuccessorStaysPositive(SecurityAction action, Integer tenant, List<Transaction> system) {
    Security successor = action.getSecurityNew();
    if (successor == null) {
      return;
    }
    Integer successorId = successor.getIdSecuritycurrency();
    List<Integer> bookedAccounts = system.stream()
        .filter(t -> t.getTransactionType() == TransactionType.ACCUMULATE
            && successorId.equals(t.getSecurity().getIdSecuritycurrency()))
        .map(Transaction::getIdSecurityaccount).distinct().toList();
    if (bookedAccounts.isEmpty()) {
      return;
    }
    List<Securitysplit> successorSplits = splits.findByIdSecuritycurrencyOrderBySplitDateAsc(successorId);
    List<Transaction> remaining = transactions.findByIdTenantAndIdSecurity(tenant, successorId).stream()
        .filter(t -> system.stream().noneMatch(s -> Objects.equals(s.getIdTransaction(), t.getIdTransaction())))
        .sorted(Transaction.CALC_ORDER).toList();
    for (Integer accountId : bookedAccounts) {
      firstNegative(remaining, accountId, successorSplits, action.getActionDate()).ifPresent(t -> {
        var account = accounts.findByIdSecuritycashAccountAndIdTenant(accountId, tenant);
        throw new DataViolationException("action.date", "gt.security.action.merger.reverse.dependent",
            new Object[] { t.getTransactionDate(), successor.getName(), account == null ? "" : account.getName() });
      });
    }
  }

  /**
   * The first booking of a security in one account, on or after a date, after which the units of the account fall below
   * zero. The units are compared in the share basis of the date.
   *
   * @param ordered the bookings of the security in calculation order
   */
  static Optional<Transaction> firstNegative(List<Transaction> ordered, Integer accountId, List<Securitysplit> splits,
      LocalDate date) {
    double units = 0;
    for (Transaction t : ordered) {
      if (!accountId.equals(t.getIdSecurityaccount())) {
        continue;
      }
      int sign = t.getTransactionType() == TransactionType.ACCUMULATE ? 1
          : t.getTransactionType() == TransactionType.REDUCE ? -1 : 0;
      units += sign * SpinOffApplyService.unitsOnDate(t, splits, date);
      if (sign < 0 && !t.getTransactionDate().isBefore(date) && DataBusinessHelper.round(units) < 0) {
        return Optional.of(t);
      }
    }
    return Optional.empty();
  }

  private Optional<SecurityActionApplication> requireUnapplied(Integer id, Integer tenant) {
    var existing = applications.findBySecurityAction_IdSecurityActionAndIdTenant(id, tenant);
    if (existing.isPresent() && !existing.get().isReversed()) {
      throw invalid("gt.security.action.already.applied");
    }
    return existing;
  }

  private static boolean systemCreated(Transaction t) {
    return IsinChangePairDetector.SYSTEM_CREATED.equals(t.getNote());
  }

  private static Integer idOf(Transaction t) {
    return t == null ? null : t.getIdTransaction();
  }

  private static Candidate candidate(Transaction trade) {
    return new Candidate(trade.getIdTransaction(), trade.getTransactionTime(),
        trade.getSecurity().getIdSecuritycurrency(), trade.getTransactionType(), trade.getUnits(),
        trade.getQuotation());
  }

  private SecurityActionApplication result(SecurityActionApplication application, SecurityAction action, int booked,
      int skipped) {
    application.setSecurityAction(action);
    application.setBookedAccounts(booked);
    application.setSkippedAccounts(skipped);
    application.setAlreadyPerformedCount(skipped);
    return application;
  }

  private void scheduleRebuild(Integer tenant) {
    tasks.save(new TaskDataChange(TaskTypeExtended.REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT,
        TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now().plusMinutes(1), tenant, Tenant.class.getSimpleName()));
  }

  private static DataViolationException stale(SecurityAction action) {
    return new DataViolationException("action.date", "gt.security.action.merger.preview.stale",
        new Object[] { action.getIsinOld(), action.getActionDate() });
  }

  private static DataViolationException invalid(String key) {
    return new DataViolationException("action.date", key, null);
  }

  /** The successor's close in the share basis of the action date and the day it was traded. */
  record SuccessorPrice(LocalDate date, double close) {
  }

  /** The tenant's bookings and the splits of the old security and the successor. */
  record Trades(List<Transaction> old, List<Securitysplit> oldSplits, List<Transaction> successor,
      List<Securitysplit> successorSplits) {
  }

  /**
   * The own bookings recognized in one account.
   *
   * @param sale          the sale of all entitled old units, null when none was recognized
   * @param purchase      the purchase of the successor on the day of the sale, null when none was recognized
   * @param purchaseFound whether a purchase of the successor units was recognized, with or without a sale
   */
  record Recognized(Transaction sale, Transaction purchase, boolean purchaseFound) {
  }

  private record AccountPlan(Account preview, Cashaccount cash, Rate oldRate, Rate newRate, double fxNewToOld,
      MergerLegs.Amounts amounts, Transaction linkSale, Transaction linkPurchase, boolean saleOnOrAfter) {
  }

  private record Plan(MergerPreviewDto preview, Double successorClose, List<AccountPlan> accounts) {
  }
}
