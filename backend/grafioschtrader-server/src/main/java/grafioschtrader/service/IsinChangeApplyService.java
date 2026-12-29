package grafioschtrader.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.DataHelper;
import grafiosch.entities.TaskDataChange;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.GeneralNotTranslatedWithArgumentsException;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.dto.IMinMaxDateHistoryquote;
import grafioschtrader.dto.IsinChangeApplyRequestDto;
import grafioschtrader.dto.IsinChangePreviewDto;
import grafioschtrader.dto.IsinChangePreviewDto.Account;
import grafioschtrader.dto.IsinChangePreviewDto.Step;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionApplication;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Transaction;
import grafioschtrader.repository.DividendSplitsHelper;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.SecurityActionApplicationJpaRepository;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.repository.SecurityaccountJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.service.IsinChangeLegs.OwnerUnits;
import grafioschtrader.service.IsinChangePairDetector.PerformedPair;
import grafioschtrader.service.SpinOffLegs.Rate;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.TaskTypeExtended;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManager;

/**
 * Previews, applies and reverses an ISIN change for one tenant. Preview and booking share one plan that only reads, so
 * the tenant confirms exactly what is booked.
 */
@Service
public class IsinChangeApplyService {
  private final SecurityActionJpaRepository actions;
  private final SecurityActionApplicationJpaRepository applications;
  private final TransactionJpaRepository transactions;
  private final SecurityaccountJpaRepository accounts;
  private final HistoryquoteJpaRepository quotes;
  private final SecuritysplitJpaRepository splits;
  private final SecurityActionSupport support;
  private final SecurityActionHintService hintService;
  private final GlobalparametersService parameters;
  private final TaskDataChangeJpaRepository tasks;
  private final TenantJpaRepository tenants;
  private final EntityManager entityManager;

  public IsinChangeApplyService(SecurityActionJpaRepository actions,
      SecurityActionApplicationJpaRepository applications, TransactionJpaRepository transactions,
      SecurityaccountJpaRepository accounts, HistoryquoteJpaRepository quotes, SecuritysplitJpaRepository splits,
      SecurityActionSupport support, SecurityActionHintService hintService, GlobalparametersService parameters,
      TaskDataChangeJpaRepository tasks, TenantJpaRepository tenants, EntityManager entityManager) {
    this.actions = actions;
    this.applications = applications;
    this.transactions = transactions;
    this.accounts = accounts;
    this.quotes = quotes;
    this.splits = splits;
    this.support = support;
    this.hintService = hintService;
    this.parameters = parameters;
    this.tasks = tasks;
    this.tenants = tenants;
    this.entityManager = entityManager;
  }

  /**
   * The proposed bookings of the tenant, one row per securities account that the ISIN change concerns.
   *
   * @param id     the ISIN change
   * @param tenant the tenant
   * @return the preview with its plan version
   */
  @Transactional(readOnly = true)
  public IsinChangePreviewDto preview(Integer id, Integer tenant) {
    SecurityAction action = actions.findById(id).filter(a -> a.getActionType() == SecurityActionType.ISIN_CHANGE)
        .orElseThrow(IsinChangeApplyService::notFound);
    requireUnapplied(id, tenant);
    support.requireEarlierActionsApplied(action, tenant);
    return buildPlan(action, tenant).preview();
  }

  /**
   * Applies an ISIN change for a tenant. First moves all transactions after the action date to the new security, then
   * creates sale and purchase for the position remaining up to and including the action date, and finally schedules a
   * rebuild of the holdings. The plan is built again under the locks and must have the plan version of the confirmed
   * preview.
   * <p>
   * The pair is priced with {@link #findPairPrice}, so it is booked in the share basis the units were traded in even
   * when the old security has been re-based by a later split. Without a closing price on the action date it falls back
   * to the exchange value of the fraction price and then to the last closing price of a history that ended before the
   * action date; the returned application names the source. Splits of the successor that only repeat the corporate
   * event of this ISIN change are removed by {@link #removeRedundantSuccessorSplits}.
   * </p>
   * <p>
   * An ISIN change with a fraction price, typically the merger of two funds, books a third transaction per securities
   * account: the sale of the fractional part of the converted units at that price, see {@link #createPair}.
   * </p>
   * <p>
   * A securities account in which the tenant has already carried out the ISIN change receives no second pair; see
   * {@link IsinChangePairDetector}. A pair the system created in an application whose records were lost is taken over
   * by this application and priced again, see {@link #adoptSystemPair}. A pair the user entered keeps its amounts and
   * is only linked to the application, see {@link #linkUserPair}, so that the German tax help continues its lots
   * instead of realizing a gain; reversing the application removes the link and leaves the pair in place. The returned
   * application carries the number of such accounts.
   * </p>
   * <p>
   * <b>Why direct save() instead of saveOnlyAttributes():</b> after the transactions after the action date, dividends
   * and finance costs included, have moved to the new security, the plausibility checks of
   * {@code TransactionJpaRepositoryImpl} would fail on the intermediate state, for example for a dividend of a security
   * the tenant does not hold yet. The holdings are rebuilt by a task afterwards. The closed period of the tenant is
   * bypassed as well, because an ISIN change is a system action that must succeed regardless of it.
   * </p>
   *
   * @param id      the ISIN change
   * @param tenant  the tenant
   * @param request the plan version of the confirmed preview
   * @return the application with the price of the pairs and the number of accounts that already had one
   */
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public SecurityActionApplication apply(Integer id, Integer tenant, IsinChangeApplyRequestDto request) {
    tenants.lockMonitoringTenant(tenant);
    SecurityAction action = actions.findByIdForUpdate(id)
        .filter(a -> a.getActionType() == SecurityActionType.ISIN_CHANGE).orElseThrow(IsinChangeApplyService::notFound);
    entityManager.refresh(action);
    Optional<SecurityActionApplication> existing = requireUnapplied(id, tenant);
    support.requireEarlierActionsApplied(action, tenant);
    if (request == null || request.planVersion() == null) {
      throw stale(action);
    }
    Plan plan = buildPlan(action, tenant);
    if (!plan.preview().planVersion().equals(request.planVersion())) {
      throw stale(action);
    }
    transactions.throwWhenTransactionLimitReached(tenant, plan.newTransactions(action));

    // The successor may have inherited the corporate event of this ISIN change as a split of its own
    removeRedundantSuccessorSplits(action, plan.terms());

    // The application is saved first, because the transactions refer to it
    SecurityActionApplication application = applications.save(prepareApplication(existing, action, tenant));
    Integer appId = application.getIdSecurityActionApp();
    moveLaterTransactions(action, tenant, plan, appId);

    Transaction[] firstPair = bookPairs(action, plan, tenant, appId);
    application.setIdTransactionSell(firstPair == null ? null : firstPair[0].getIdTransaction());
    application.setIdTransactionBuy(firstPair == null ? null : firstPair[1].getIdTransaction());
    application = applications.save(application);
    support.countApplication(id, tenant, 1);
    entityManager.flush();
    entityManager.refresh(application.getSecurityAction());
    application.setAlreadyPerformedCount(plan.performedPairs().size());
    if (firstPair != null && plan.pairPrice().isPresent()) {
      IsinChangePairPrice price = plan.pairPrice().get();
      application.setPairPrice(price.price(), price.source(), price.quoteDate());
    }
    support.scheduleRebuild(tenant);
    return application;
  }

  /**
   * Moves the transactions after the action date to the new security. The action date itself stays with the old
   * security, because the pair is priced with its close of that very day. A sale that already carried out the ISIN
   * change stays as well, even when it is dated after the action date.
   */
  private void moveLaterTransactions(SecurityAction action, Integer tenant, Plan plan, Integer appId) {
    List<Integer> excluded = plan.performedPairs().stream().map(pair -> pair.sell().getIdTransaction()).toList();
    transactions.recordReassignedTransactions(tenant, action.getSecurityOld().getIdSecuritycurrency(), appId,
        action.getActionDate(), excluded.isEmpty() ? List.of(-1) : excluded);
    transactions.reassignTransactionsToNewSecurity(action.getSecurityNew().getIdSecuritycurrency(), appId);
    entityManager.flush();
    entityManager.clear();
  }

  /**
   * Reverses the ISIN change of a tenant: releases the pairs the user entered, moves exactly the transactions back that
   * applying had moved, and deletes the pairs the system created.
   *
   * @param id     the ISIN change
   * @param tenant the tenant
   */
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void reverse(Integer id, Integer tenant) {
    tenants.lockMonitoringTenant(tenant);
    SecurityAction action = actions.findByIdForUpdate(id).orElseThrow(IsinChangeApplyService::notFound);
    SecurityActionApplication application = applications.findBySecurityAction_IdSecurityActionAndIdTenant(id, tenant)
        .orElseThrow(() -> new DataViolationException("id.security.action", "gt.security.action.not.applied", null));
    if (application.isReversed()) {
      throw new DataViolationException("id.security.action", "gt.security.action.already.reversed", null);
    }
    Integer appId = application.getIdSecurityActionApp();
    List<Transaction> tagged = transactions.findByIdSecurityActionApp(appId);
    requireReversible(action, application, tagged);

    Integer idOld = action.getSecurityOld().getIdSecuritycurrency();
    transactions.saveAll(releaseUserPairs(tagged, idOld));
    transactions.flush();
    transactions.revertReassignedTransactions(idOld, appId);
    transactions.deleteReassignedTransactionRecords(appId);

    List<Transaction> system = transactions.findByIdSecurityActionApp(appId).stream()
        .filter(t -> IsinChangePairDetector.SYSTEM_CREATED.equals(t.getNote())).toList();
    // The two sides refer to each other, which would block deleting them
    system.forEach(t -> t.setConnectedIdTransaction(null));
    transactions.saveAll(system);
    transactions.flush();
    transactions.deleteAll(system);

    application.setReversed(true);
    application.setIdTransactionSell(null);
    application.setIdTransactionBuy(null);
    applications.save(application);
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
    support.requireNoDependentAction(action, application, application.getIdTenant(),
        "gt.security.action.isin.change.reverse.blocked.action");
    support.requireNoSpinOffEntitlement(tagged);
  }

  /**
   * Determines without writing what applying does: the accounts that receive a pair, the pairs that exist already and
   * the transactions that move. Refuses a tenant without transactions on the old security, with a spin-off of it booked
   * after the action date, or with a simulation opening after it, and pairs that cannot be priced.
   */
  private Plan buildPlan(SecurityAction action, Integer tenant) {
    LocalDate date = action.getActionDate();
    Integer idOld = action.getSecurityOld().getIdSecuritycurrency();
    List<Transaction> oldTrades = transactions.findByIdTenantAndIdSecurity(tenant, idOld);
    requireMovable(oldTrades, date);
    List<Securitysplit> oldSplits = splits.findByIdSecuritycurrencyOrderBySplitDateAsc(idOld);
    List<PerformedPair> pairs = IsinChangePairDetector.detect(action, oldSplits, oldTrades,
        transactions.findByIdTenantAndIdSecurity(tenant, action.getSecurityNew().getIdSecuritycurrency()));
    Set<Integer> performedAccounts = pairs.stream().map(pair -> pair.sell().getIdSecurityaccount())
        .collect(Collectors.toSet());
    Map<Integer, Double> unitsByAccount = SecurityActionService.remainingUnitsByAccount(oldTrades, oldSplits, date,
        performedAccounts);
    Optional<IsinChangePairPrice> pairPrice = findPairPrice(action);
    if (!unitsByAccount.isEmpty() && pairPrice.isEmpty()) {
      throw new DataViolationException("action.date", "gt.security.action.no.pair.price", null);
    }
    SecurityActionTerms terms = SecurityActionTerms.of(action, oldSplits);
    List<BookingAccount> bookings = new ArrayList<>();
    for (Map.Entry<Integer, Double> entry : new TreeMap<>(unitsByAccount).entrySet()) {
      Securityaccount account = accounts.findByIdSecuritycashAccountAndIdTenant(entry.getKey(), tenant);
      if (account != null) {
        bookings.add(bookingAccount(action, terms, account, entry.getValue(), pairPrice.orElseThrow().price()));
      }
    }
    Set<Integer> staying = pairs.stream().map(pair -> pair.sell().getIdTransaction()).collect(Collectors.toSet());
    List<Transaction> moved = oldTrades.stream()
        .filter(t -> t.getTransactionDate().isAfter(date) && !staying.contains(t.getIdTransaction())).toList();
    return new Plan(preview(action, tenant, pairPrice.orElse(null), bookings, pairs, moved, oldSplits), terms,
        pairPrice, bookings, pairs);
  }

  private static void requireMovable(List<Transaction> oldTrades, LocalDate date) {
    if (oldTrades.isEmpty()) {
      throw new DataViolationException("id.security.action", "gt.security.action.no.holdings", null);
    }
    List<Transaction> later = oldTrades.stream().filter(t -> t.getTransactionDate().isAfter(date)).toList();
    if (later.stream().anyMatch(t -> t.getSecurityActionRole() != null)) {
      throw new DataViolationException("action.date", "gt.security.action.isin.change.spinoff.conflict", null);
    }
    if (later.stream().anyMatch(Transaction::isSimulationOpening)) {
      throw new GeneralNotTranslatedWithArgumentsException("gt.simulation.opening.protected", null);
    }
  }

  private BookingAccount bookingAccount(SecurityAction action, SecurityActionTerms terms, Securityaccount account,
      double units, double price) {
    String currency = action.getSecurityOld().getCurrency();
    Cashaccount cash = support.preferredCashaccount(account.getPortfolio().getIdPortfolio(), currency);
    Rate rate = support.exchangeRate(currency, cash.getCurrency(), action.getActionDate());
    int precision = parameters.getPrecisionForCurrency(cash.getCurrency());
    return new BookingAccount(account, cash, rate, precision, units,
        IsinChangeLegs.amounts(units, price, terms, action.getFractionPrice(), rate.multiplier(), precision));
  }

  /** The rows shown to the tenant, by securities account, and the fingerprint of the plan. */
  private IsinChangePreviewDto preview(SecurityAction action, Integer tenant, IsinChangePairPrice price,
      List<BookingAccount> bookings, List<PerformedPair> pairs, List<Transaction> moved,
      List<Securitysplit> oldSplits) {
    Map<Integer, Long> movedByAccount = moved.stream().filter(t -> t.getIdSecurityaccount() != null)
        .collect(Collectors.groupingBy(Transaction::getIdSecurityaccount, Collectors.counting()));
    Map<Integer, Account> rows = new TreeMap<>();
    for (BookingAccount booking : bookings) {
      Integer id = booking.account().getIdSecuritycashAccount();
      rows.put(id,
          new Account(id, booking.account().getName(), booking.cash().getCurrency(), booking.units(),
              booking.amounts().successorUnits(), booking.amounts().fraction(), booking.amounts().amount(),
              movedByAccount.getOrDefault(id, 0L).intValue(), List.of(), Step.ISIN_CHANGE_BOOK));
    }
    for (PerformedPair pair : pairs) {
      Integer id = pair.sell().getIdSecurityaccount();
      rows.put(id,
          new Account(id, accountName(id, tenant), null,
              SpinOffApplyService.unitsOnDate(pair.sell(), oldSplits, action.getActionDate()), pair.buy().getUnits(), 0,
              null, movedByAccount.getOrDefault(id, 0L).intValue(),
              Stream.of(pair.sell(), pair.buy()).map(SpinOffApplyService::candidate).toList(), stepOf(pair)));
    }
    movedByAccount.forEach((id, count) -> rows.computeIfAbsent(id, _ -> new Account(id, accountName(id, tenant), null,
        0, 0, 0, null, count.intValue(), List.of(), Step.ISIN_CHANGE_MOVE)));
    Security old = action.getSecurityOld();
    Security successor = action.getSecurityNew();
    List<Account> accountRows = List.copyOf(rows.values());
    return new IsinChangePreviewDto(action.getActionDate(), old.getName(), old.getIsin(), old.getCurrency(),
        successor.getName(), successor.getIsin(), action.getFromFactor(), action.getToFactor(),
        action.getFractionPrice(), price == null ? null : price.price(), price == null ? null : price.source(),
        price == null ? null : price.quoteDate(), moved.size(), planVersion(action, price, bookings, pairs, moved),
        accountRows);
  }

  private String accountName(Integer idSecurityaccount, Integer tenant) {
    Securityaccount account = accounts.findByIdSecuritycashAccountAndIdTenant(idSecurityaccount, tenant);
    return account == null ? "" : account.getName();
  }

  private static Step stepOf(PerformedPair pair) {
    return pair.systemCreated() ? Step.ISIN_CHANGE_TAKE_OVER
        : isConnected(pair) ? Step.ISIN_CHANGE_KEEP : Step.ISIN_CHANGE_LINK;
  }

  private static boolean isConnected(PerformedPair pair) {
    return pair.sell().getConnectedIdTransaction() != null || pair.buy().getConnectedIdTransaction() != null;
  }

  /**
   * Fingerprint of the plan: the terms, the price, per account the units, the cash currency and the rate, and the ids
   * of the pairs and of the transactions to move. A transaction that replaced another one changes it although the
   * number stays the same.
   */
  static String planVersion(SecurityAction action, IsinChangePairPrice price, List<BookingAccount> bookings,
      List<PerformedPair> pairs, List<Transaction> moved) {
    StringBuilder text = new StringBuilder().append(action.getIdSecurityAction()).append('|')
        .append(action.getActionDate()).append('|').append(action.getFromFactor()).append(':')
        .append(action.getToFactor()).append('|').append(action.getFractionPrice()).append('|')
        .append(action.getSecurityNew().getIdSecuritycurrency());
    if (price != null) {
      text.append("|P").append(price.price()).append(',').append(price.source()).append(',').append(price.quoteDate());
    }
    for (BookingAccount b : bookings) {
      text.append("|S").append(b.account().getIdSecuritycashAccount()).append(',').append(b.units()).append(',')
          .append(b.cash().getIdSecuritycashAccount()).append(',').append(b.rate().multiplier()).append(',')
          .append(b.amounts().successorUnits());
    }
    pairs.stream().map(p -> "|L" + p.sell().getIdTransaction() + "," + p.buy().getIdTransaction() + "," + stepOf(p))
        .sorted().forEach(text::append);
    moved.stream().map(Transaction::getIdTransaction).sorted().forEach(id -> text.append("|M").append(id));
    return SecurityActionSupport.fingerprint(text);
  }

  private Optional<SecurityActionApplication> requireUnapplied(Integer id, Integer tenant) {
    var existing = applications.findBySecurityAction_IdSecurityActionAndIdTenant(id, tenant);
    if (existing.isPresent() && !existing.get().isReversed()) {
      throw new DataViolationException("id.security.action", "gt.security.action.already.applied", null);
    }
    return existing;
  }

  private SecurityActionApplication prepareApplication(Optional<SecurityActionApplication> existing,
      SecurityAction action, Integer idTenant) {
    SecurityActionApplication application = existing.orElse(new SecurityActionApplication());
    application.setSecurityAction(action);
    application.setIdTenant(idTenant);
    application.setAppliedTime(LocalDateTime.now());
    application.setReversed(false);
    return application;
  }

  /**
   * Takes over the pairs an earlier application created and books the pairs that are still missing.
   *
   * @return sale and purchase of the first pair taken over or created, null when there is none
   */
  private Transaction[] bookPairs(SecurityAction action, Plan plan, Integer tenant, Integer appId) {
    Transaction[] firstPair = null;
    for (PerformedPair pair : plan.performedPairs()) {
      if (pair.systemCreated()) {
        Transaction[] adopted = adoptSystemPair(pair, action, plan.pairPrice(), appId);
        firstPair = firstPair == null ? adopted : firstPair;
      } else {
        linkUserPair(pair, appId);
      }
    }
    for (BookingAccount booking : plan.bookings()) {
      Transaction[] created = createPair(action, plan, tenant, booking, appId);
      firstPair = firstPair == null ? created : firstPair;
    }
    return firstPair;
  }

  /**
   * Creates the pair of one securities account and, when the ISIN change carries a fraction price, the sale of the
   * fractional part of the converted units, see {@link IsinChangeLegs}. The purchase takes over all converted units at
   * the value of the old position, so the sale of the fraction realizes its gain or loss and credits the cash
   * settlement, as the bank's statement shows it. All rows are tagged with the application, so that reversing the ISIN
   * change deletes them. It uses direct save(), see {@link #apply}.
   *
   * @return sale and purchase
   */
  private Transaction[] createPair(SecurityAction action, Plan plan, Integer tenant, BookingAccount booking,
      Integer appId) {
    double price = plan.pairPrice().orElseThrow().price();
    IsinChangeLegs.Amounts amounts = booking.amounts();
    List<Transaction> legs = transactions
        .saveAll(
            IsinChangeLegs.book(action, tenant, appId, booking.cash(), booking.account().getIdSecuritycashAccount(),
                booking.units(), price, plan.terms().convertPrice(price), amounts, booking.rate(), IsinChangeLegs
                    .fractionParts(amounts.fraction(), List.of(new OwnerUnits(null, amounts.successorUnits()))),
                booking.precision()));
    IsinChangeLegs.connectPair(legs);
    transactions.saveAll(legs.subList(0, 2));
    return new Transaction[] { legs.get(0), legs.get(1) };
  }

  /**
   * Takes over a pair an earlier application of this ISIN change created and whose records were lost. The pair is
   * tagged with the application, so that reversing it deletes the pair, and it is priced again like a new pair: the
   * sale on the action date with the price of the pair, a sale on another day with the closing price of its day, both
   * in the share basis traded on that day, the purchase with the same amount. Older applications priced it with the
   * split-adjusted close.
   *
   * @param pairPrice the price of a pair on the action date, see {@link #findPairPrice}
   * @return sale and purchase as saved
   */
  private Transaction[] adoptSystemPair(PerformedPair pair, SecurityAction action,
      Optional<IsinChangePairPrice> pairPrice, Integer appId) {
    Transaction sellTx = transactions.findById(pair.sell().getIdTransaction()).orElseThrow();
    Transaction buyTx = transactions.findById(pair.buy().getIdTransaction()).orElseThrow();
    double sellPrice = sellTx.getTransactionDate().equals(action.getActionDate()) ? pairPrice
        .orElseThrow(() -> new DataViolationException("action.date", "gt.security.action.no.pair.price", null)).price()
        : getAsTradedClose(action.getSecurityOld().getIdSecuritycurrency(), sellTx.getTransactionDate(), "action.date",
            "gt.security.action.no.price.on.date");
    String cashCurrency = sellTx.getCashaccount().getCurrency();
    Rate rate = support.exchangeRate(action.getSecurityOld().getCurrency(), cashCurrency, sellTx.getTransactionDate());
    double value = sellTx.getUnits() * sellPrice;
    double amount = DataHelper.round(value * rate.multiplier(), parameters.getPrecisionForCurrency(cashCurrency));
    sellTx.setQuotation(sellPrice);
    sellTx.setCashaccountAmount(amount);
    buyTx.setQuotation(value / buyTx.getUnits());
    buyTx.setCashaccountAmount(-amount);
    for (Transaction leg : List.of(sellTx, buyTx)) {
      leg.setIdCurrencypair(rate.pairId());
      leg.setCurrencyExRate(rate.pairId() == null ? null : rate.multiplier());
      leg.setIdSecurityActionApp(appId);
    }
    return new Transaction[] { transactions.save(sellTx), transactions.save(buyTx) };
  }

  /**
   * Links a pair the user entered to the application, the way a pair of the system is linked: both carry the
   * application and point to each other. Amounts, prices and the note stay as entered. A pair of which one side is
   * already linked to another transaction, such as a margin position, stays untouched.
   */
  private void linkUserPair(PerformedPair pair, Integer appId) {
    Transaction sellTx = transactions.findById(pair.sell().getIdTransaction()).orElseThrow();
    Transaction buyTx = transactions.findById(pair.buy().getIdTransaction()).orElseThrow();
    if (sellTx.getConnectedIdTransaction() == null && buyTx.getConnectedIdTransaction() == null) {
      sellTx.setIdSecurityActionApp(appId);
      sellTx.setConnectedIdTransaction(buyTx.getIdTransaction());
      buyTx.setIdSecurityActionApp(appId);
      buyTx.setConnectedIdTransaction(sellTx.getIdTransaction());
      transactions.saveAll(List.of(sellTx, buyTx));
    }
  }

  /**
   * Clears application and link of the user's pairs among the transactions of an application.
   *
   * @param appTransactions the transactions carrying the application
   * @param idOldSecurity   the old security of the ISIN change
   * @return the released transactions, sale and purchase of every user pair
   */
  static List<Transaction> releaseUserPairs(List<Transaction> appTransactions, Integer idOldSecurity) {
    Map<Integer, Transaction> byId = appTransactions.stream()
        .collect(Collectors.toMap(Transaction::getIdTransaction, t -> t));
    List<Transaction> unlinked = new ArrayList<>();
    for (Transaction sellTx : appTransactions) {
      Transaction buyTx = sellTx.getConnectedIdTransaction() == null ? null
          : byId.get(sellTx.getConnectedIdTransaction());
      if (sellTx.getTransactionType() == TransactionType.REDUCE && buyTx != null
          && !IsinChangePairDetector.SYSTEM_CREATED.equals(sellTx.getNote())
          && idOldSecurity.equals(sellTx.getSecurity().getIdSecuritycurrency())) {
        for (Transaction t : List.of(sellTx, buyTx)) {
          t.setIdSecurityActionApp(null);
          t.setConnectedIdTransaction(null);
          unlinked.add(t);
        }
      }
    }
    return unlinked;
  }

  /**
   * Determines the price of one old unit at which the ISIN change books its pair, see {@link IsinChangePairPrice}.
   *
   * @param action the ISIN change with old and new security
   * @return the price and its source, empty when the old security has no usable quote and the action no fraction price
   *         in the currency of the old security
   */
  Optional<IsinChangePairPrice> findPairPrice(SecurityAction action) {
    Integer idSecurityOld = action.getSecurityOld().getIdSecuritycurrency();
    LocalDate actionDate = action.getActionDate();
    Historyquote latestQuote = quotes
        .findFirstByIdSecuritycurrencyAndDateLessThanEqualOrderByDateDesc(idSecurityOld, actionDate).orElse(null);
    List<Securitysplit> oldSplits = splits.findByIdSecuritycurrencyOrderBySplitDateAsc(idSecurityOld);
    return IsinChangePairPrice.resolve(action, SecurityActionTerms.of(action, oldSplits), latestQuote,
        quotes.existsByIdSecuritycurrencyAndDateGreaterThan(idSecurityOld, actionDate),
        Securitysplit.calcSplitFatorForFromDate(oldSplits, actionDate), IsinChangePairPrice.sameCurrency(action));
  }

  /**
   * Returns the closing price of a security on the given date, expressed in the share basis that was actually traded on
   * that day.
   * <p>
   * A {@link Historyquote} always holds the connector's current basis: after a split the whole history is reloaded and
   * every older quote is re-based to the new number of shares. {@code transaction.units} on the other hand are never
   * rewritten and stay as traded. {@link Securitysplit#calcSplitFatorForFromDate} returns the product of all splits
   * after the date, which is exactly the factor that bridges the two — the same value that
   * {@code hold_securityaccount_security.split_price_factor} stores. Without it a system SELL/BUY pair generated after
   * a reverse split would be booked at a multiple of the price that belongs to the untouched units.
   * </p>
   *
   * @param idSecuritycurrency the security whose closing price is read
   * @param date               the day of the quote, normally the action or transfer date
   * @param fieldKey           NLS field key of the date property for the error when no quote exists on that day
   * @param messageKey         NLS message key for the error when no quote exists on that day
   * @return the closing price converted to the traded share basis, rounded to
   *         {@code BaseConstants.FID_MAX_FRACTION_DIGITS}
   */
  double getAsTradedClose(Integer idSecuritycurrency, LocalDate date, String fieldKey, String messageKey) {
    double close = quotes.findByIdSecuritycurrencyAndDate(idSecuritycurrency, date).map(Historyquote::getClose)
        .orElseThrow(() -> new DataViolationException(fieldKey, messageKey, null));
    return DataBusinessHelper.round(close * Securitysplit
        .calcSplitFatorForFromDate(splits.findByIdSecuritycurrencyOrderBySplitDateAsc(idSecuritycurrency), date));
  }

  /**
   * Removes the splits of an ISIN-change successor that duplicate the conversion the action itself expresses.
   * <p>
   * The successor usually keeps the ticker symbol of its predecessor, so the split connector delivers the very
   * corporate event that caused the ISIN change as a split of the new security as well. Its own price history starts at
   * the change, therefore a split dated at or before the oldest quote never shaped that history and only converts the
   * generated BUY a second time. The same holds for a split dated a few days after the action date that has the ratio
   * of the ISIN change. The {@link SecurityActionTerms} are the authority for the conversion.
   * </p>
   * <p>
   * Only the successor of an ISIN change is treated this way. For an ordinary security whose connector delivers a
   * shorter history than the tenant's transactions reach back, an old split legitimately still applies.
   * </p>
   *
   * @param action the ISIN change
   * @param terms  its conversion
   */
  private void removeRedundantSuccessorSplits(SecurityAction action, SecurityActionTerms terms) {
    Integer idSecuritycurrency = action.getSecurityNew().getIdSecuritycurrency();
    LocalDate oldestQuoteDate = quotes.getMinMaxDateByIdSecuritycurrencyIds(List.of(idSecuritycurrency)).stream()
        .findFirst().map(IMinMaxDateHistoryquote::getMinDate).orElse(null);
    List<Securitysplit> redundant = splits.findByIdSecuritycurrencyOrderBySplitDateAsc(idSecuritycurrency).stream()
        // Without a history yet, the split import filter in SecuritysplitJpaRepositoryImpl catches older splits later
        .filter(ss -> oldestQuoteDate != null && !ss.getSplitDate().isAfter(oldestQuoteDate)
            || terms.isRepeatedBySuccessorSplit(action, ss))
        .toList();
    if (!redundant.isEmpty()) {
      splits.deleteAll(redundant);
      DividendSplitsHelper.queueDividendReload(action.getSecurityNew(), List.of(), tasks);
      hintService.refresh(List.of(idSecuritycurrency));
      // The split affected every tenant holding the successor, not only the one applying the ISIN change.
      tasks.save(new TaskDataChange(TaskTypeExtended.HOLDINGS_SECURITY_REBUILD, TaskDataExecPriority.PRIO_NORMAL,
          LocalDateTime.now().plusMinutes(1), idSecuritycurrency, Security.class.getSimpleName()));
    }
  }

  private static DataViolationException notFound() {
    return new DataViolationException("id.security.action", "gt.security.action.not.found", null);
  }

  private static DataViolationException stale(SecurityAction action) {
    return new DataViolationException("action.date", "gt.security.action.isin.change.preview.stale",
        new Object[] { action.getIsinOld(), action.getActionDate() });
  }

  /** A securities account that receives a new pair, with its cash account, rate and amounts. */
  record BookingAccount(Securityaccount account, Cashaccount cash, Rate rate, int precision, double units,
      IsinChangeLegs.Amounts amounts) {
  }

  private record Plan(IsinChangePreviewDto preview, SecurityActionTerms terms, Optional<IsinChangePairPrice> pairPrice,
      List<BookingAccount> bookings, List<PerformedPair> performedPairs) {

    /** Sale and purchase per account, and the sale of a fraction settled in cash. */
    int newTransactions(SecurityAction action) {
      return bookings.size() * (action.getFractionPrice() == null ? 2 : 3);
    }
  }
}
