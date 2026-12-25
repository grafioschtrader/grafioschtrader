package grafioschtrader.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.BaseConstants;
import grafiosch.common.DataHelper;
import grafioschtrader.entities.AlgoAssetclassSecurity;
import grafioschtrader.entities.AlgoEventLog;
import grafioschtrader.entities.AlgoSimulationResult;
import grafioschtrader.entities.AlgoTop;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Securitycashaccount;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.Transaction;
import grafioschtrader.repository.AlgoAssetclassJpaRepository;
import grafioschtrader.repository.AlgoEventLogJpaRepository;
import grafioschtrader.repository.AlgoSecurityJpaRepository;
import grafioschtrader.repository.SimulationSourceRepository;
import grafioschtrader.types.AlgoEventType;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.TransactionType;

/**
 * Everything one historical replay carries from day to day. A field of the orchestrator would be shared between
 * concurrent runs.
 */
class AlgoReplayState {

  final AlgoSimulationResult run;
  final Tenant tenant;
  final AlgoTop algoTop;
  final AlgoReplayMarketData market;
  /**
   * The language every detail resolved on the server is written in. A rationale is a key the client translates, but a
   * detail that carries arguments - a refused evaluation, a dividend audit, a bucket label - cannot be one, so it is
   * resolved in the language of the user who started the run.
   */
  final Locale locale;
  final AlgoReplayAccounts accounts;
  final AlgoReplayIncomeService.Session dividends;
  final AlgoReplayInputs.Snapshot inputs;
  final AlgoReplayTaxes taxes;
  final AlgoReplayCosts costs;
  final AlgoReplayFx fx;
  AlgoReplayFx.Conversion pendingFx;
  AlgoReplayCustodyService.Session custody;
  /** Accrues and charges the interest of overdrawn cash accounts; it does nothing when no account bears interest. */
  AlgoReplayOverdraftInterest.Session overdraftInterest;
  double pendingCustodyCredit;
  /** Buys and sells of the opening ledger in the opening year; they already use up allowances of the first periods. */
  final List<Transaction> openingTrades = new ArrayList<>();
  grafioschtrader.dto.TaxEstimateResult pendingTax;
  final AlgoReplayRoundTrips roundTrips = new AlgoReplayRoundTrips();
  final List<AlgoReplayMetrics.EquityPoint> equity = new ArrayList<>();
  final List<LocalDate> valuationDates = new ArrayList<>();
  /** Sparse pre-order snapshots preserve the equity used by fees before same-day funding transfers. */
  final Map<LocalDate, AlgoHistoricalValuationService.Snapshot> decisionEquity = new LinkedHashMap<>();
  private Supplier<AlgoHistoricalValuationService.Snapshot> currentValuation;
  /** Portfolio of every security and cash account of the environment; both share one id space. */
  private final Map<Integer, Integer> portfolioByAccount = new HashMap<>();
  /** Currency of every portfolio of the environment, the currency a fee model reads portfolioTotal in. */
  private final Map<Integer, String> portfolioCurrency = new HashMap<>();
  /** Currency of every cash account, to convert its balance of the valuation snapshot. */
  private final Map<Integer, String> cashaccountCurrency = new HashMap<>();
  final Map<Integer, Security> securities = new LinkedHashMap<>();
  final AlgoReplayTerminalSchedule terminalSchedule = new AlgoReplayTerminalSchedule();
  /** Dated external flows are consumed in order when the final daily report is calculated. */
  final NavigableMap<LocalDate, Map<String, Double>> externalCashFlows = new TreeMap<>();
  final Integer eventLimit;
  /** Read once: the hierarchy cannot gain or lose its rebalancing strategy while the run is walking its days. */
  final boolean rebalancingConfigured;
  /**
   * Read once at the start, like {@link #rebalancingConfigured}: without an active mean reversion strategy below the
   * AlgoTop the daily strategy evaluation has nothing to decide on and is skipped.
   */
  boolean meanReversionConfigured = true;
  boolean exposureConfigured;
  final List<AlgoExposureSignalService.SeriesState> exposure = new ArrayList<>();
  final Map<Integer, LocalDate> exposureFills = new HashMap<>();
  ExposureScales exposureScales = ExposureScales.NONE;
  /**
   * The environment held no position on its opening date, so its instruments have to be bought before the rebalancing
   * has anything to compare. Read from the opening valuation rather than from the initialization mode, because a copy
   * of a portfolio that happened to hold only cash on that day needs the purchase just as much as a manually funded
   * environment does.
   */
  boolean initialPurchaseRequired;
  LocalDate lastRebalancedOn;
  boolean initialPurchaseSettled;
  int initialPurchaseAttempts;
  /**
   * AlgoAssetclass ids whose purchase the last checkpoint decided but could not pay for in full. They are completed on
   * the following trading days, because money a sale of that checkpoint released only becomes spendable the day after.
   */
  final Set<Integer> rebalanceFollowUpClasses = new HashSet<>();
  /** Trading days spent so far on completing the last checkpoint. */
  int rebalanceFollowUpAttempts;
  boolean eventBudgetExhausted;
  /** Security actions of the period that were not examined yet, ordered by date. */
  final List<AlgoReplayInputs.ReplayAction> openActions = new ArrayList<>();
  /**
   * The run left out a security action or found one missing in its opening ledger. Kept here and not derived from the
   * event rows, because {@link #write} drops rows once the event limit is reached.
   */
  boolean securityActionsIncomplete;
  /**
   * The first day on which every security delivered by a spin-off or merger has a close, null while none was
   * delivered. The valuation of the days before contains a price nobody knew then, so the strategies decide nothing on
   * them.
   */
  private LocalDate decisionsFrom;
  /** Securities a booked action delivered; their units may be fractions of a lot. */
  private final Set<Integer> delivered = new HashSet<>();
  /** An order of the current checkpoint was refused because of a pending security action. */
  boolean checkpointPostponed;
  /** Spin-offs whose undetermined history basis was reported, so that a run states it once per action. */
  final Set<Integer> reportedHistoryBasis = new HashSet<>();
  /** Whether the fill just booked had to be cut down to what its cash account could pay. */
  boolean lastFillWasReduced;
  /** Funding transfers written so far, capped by {@link AlgoReplayBooking#MAX_FUNDING_TRANSFERS}. */
  int fundingTransfers;
  int done;
  /**
   * What the simulation run log records about this run. The worker replaces it with the measurement of the request; a
   * state built elsewhere, for example in a test, counts into a measurement of its own that nothing reads.
   */
  AlgoReplayRunMeasurement measurement = new AlgoReplayRunMeasurement();
  /** {@link System#nanoTime()} of the last progress write, 0 before the first one. */
  long progressWrittenAt;

  private final SimulationSourceRepository source;
  private final AlgoEventLogJpaRepository events;
  private final TransactionTemplate transactionTemplate;
  private final Map<String, Integer> currencyPrecision;

  AlgoReplayState(AlgoSimulationResult run, Tenant tenant, AlgoTop algoTop, AlgoReplayMarketData market,
      boolean initialPurchaseRequired, Locale locale, boolean rebalancingConfigured, Integer eventLimit,
      SimulationSourceRepository source, AlgoAssetclassJpaRepository algoBuckets, AlgoSecurityJpaRepository algoMembers,
      TransactionCostEvalExEstimator costEstimator, TaxEvalExEstimator taxEstimator,
      AlgoReplayIncomeService incomeService, AlgoEventLogJpaRepository events, TransactionTemplate transactionTemplate,
      Map<String, Integer> currencyPrecision, FxMarkupEngine.TierRate fxRates,
      Function<Collection<Integer>, List<Security>> securityLoader) {
    this.run = run;
    this.tenant = tenant;
    this.algoTop = algoTop;
    this.market = market;
    this.initialPurchaseRequired = initialPurchaseRequired;
    this.locale = locale;
    this.rebalancingConfigured = rebalancingConfigured;
    this.eventLimit = eventLimit;
    this.source = source;
    this.events = events;
    this.transactionTemplate = transactionTemplate;
    this.currencyPrecision = currencyPrecision;
    List<Transaction> openingLedger = source.transactions(run.getIdTenant(), run.getOpeningDate().plusDays(1));
    List<Securityaccount> securityaccounts = source.securityaccounts(run.getIdTenant());
    this.inputs = AlgoReplayInputs.read(run.getInputAssumptionsJson());
    market.setInputs(inputs);
    String conventions = run.getConventions() == null ? "" : run.getConventions();
    run.setConventions((conventions.replace("FX_AT_EOD_MID", "").replace("FX_MARKUP_FROM_FEE_MODEL", "").trim() + " "
        + AlgoReplayFx.convention(inputs)).trim());
    this.fx = new AlgoReplayFx(inputs, tenant.getCurrency(), fxRates, warning -> write(AlgoEventType.UNAVAILABLE,
        warning.date(), null, null, null, null, null, null, "REPLAY_FX_NOT_COVERED", warning.details()));
    this.taxes = new AlgoReplayTaxes(inputs, taxEstimator, run.getOpeningDate(), currencyPrecision);
    this.costs = new AlgoReplayCosts(
        (inputs.version() >= 4 ? new AlgoReplayFees(securityaccounts, costEstimator, inputs.feeModels())
            : new AlgoReplayFees(securityaccounts, costEstimator)),
        taxes, inputs);
    openingLedger.forEach(t -> {
      if (t.getSecurity() != null) {
        securities.put(t.getSecurity().getId(), t.getSecurity());
        // Trades before the opening still use up the allowances of the calendar periods the replay starts in.
        if ((t.getTransactionType() == TransactionType.ACCUMULATE || t.getTransactionType() == TransactionType.REDUCE)
            && t.getTransactionDate().getYear() == run.getOpeningDate().getYear()) {
          costs.committedBeforeOpening(t);
          openingTrades.add(t);
        }
      }
    });
    // The successor of a reference security that only a signal observes is no instrument of the run.
    Map<Integer, Security> observedOnly = new HashMap<>();
    market.setInstrumentLine(AlgoReplayInstrumentLine.of(inputs, openingLedger, run.getOpeningDate()),
        id -> securities.containsKey(id) ? securities.get(id)
            : observedOnly.computeIfAbsent(id, key -> securityLoader.apply(List.of(key)).getFirst()));
    seedRoundTrips(openingLedger, market, run.getOpeningDate());
    // A strategic bucket may name an instrument the environment does not hold yet, so the hierarchy is the
    // authoritative source of what a rebalancing line can refer to. It also names where each instrument is to be
    // traded.
    Map<Integer, Integer> byOrigin = new HashMap<>();
    securityaccounts.stream().filter(sa -> sa.getIdOriginSecurityaccount() != null)
        .forEach(sa -> byOrigin.put(sa.getIdOriginSecurityaccount(), sa.getId()));
    Map<Integer, List<Integer>> priorities = new HashMap<>();
    Integer owner = tenant.getIdParentTenant();
    algoBuckets.findByIdTenantAndIdAlgoAssetclassParent(owner, algoTop.getId())
        .forEach(bucket -> algoMembers.findByIdAlgoSecurityParentAndIdTenant(bucket.getId(), owner).forEach(m -> {
          if (m.getSecurity() != null) {
            securities.put(m.getSecurity().getId(), m.getSecurity());
            List<Integer> order = priorityOrder(m, bucket, byOrigin);
            if (!order.isEmpty()) {
              priorities.put(m.getSecurity().getId(), order);
            }
          }
        }));
    // An instrument that only a security standing order buys receives income, expiry and valuation like any other.
    List<Integer> standingOrderSecurities = inputs.securityStandingOrdersOrEmpty().stream()
        .map(AlgoReplayInputs.SecurityStandingOrder::idSecurity).filter(id -> !securities.containsKey(id)).distinct()
        .toList();
    if (!standingOrderSecurities.isEmpty()) {
      securityLoader.apply(standingOrderSecurities).forEach(security -> securities.put(security.getId(), security));
    }
    includeActionSecurities(securityLoader);
    extendPriorities(priorities);
    List<Cashaccount> cashaccounts = source.cashaccounts(run.getIdTenant());
    securityaccounts.forEach(this::registerPortfolio);
    cashaccounts.forEach(account -> {
      registerPortfolio(account);
      cashaccountCurrency.put(account.getId(), account.getCurrency());
    });
    this.accounts = new AlgoReplayAccounts(securityaccounts, cashaccounts, openingLedger, tenant.getCurrency(),
        priorities);
    securities.keySet().forEach(this::registerExpiry);
    this.dividends = incomeService.open(
        new AlgoReplayIncomeBookingService.Context(run.getIdSimulationResult(), run.getIdTenant(), tenant.getCurrency(),
            market, fx),
        securities.values(), run.getOpeningDate(), run.getEndDate(), inputs, taxes, precision(tenant.getCurrency()),
        locale, entry -> write(entry.type(), entry.date(), null, entry.security(), entry.units(), entry.price(),
            entry.amount(), entry.currency(), entry.rationale(), entry.details()));
    market.setReceivables(dividends::receivables);
  }

  /**
   * What the environment is worth on the day being evaluated, for a fee model that grades its fee by the size of the
   * account. Calculated only if an order needs it, then retained before any funding movement that order makes.
   */
  double equityNow() {
    return currentValuation == null ? 0 : decisionSnapshot().equity();
  }

  /**
   * The fee model variable tenantTotal: what the whole environment is worth, in its currency, on the same valuation
   * {@link #equityNow()} uses. That is the close of the day the order is decided on, the last day before its fill.
   *
   * @return the total, or null before the first valuation, so a rule using it is not evaluated with 0
   */
  Double tenantTotal() {
    return currentValuation == null ? null : decisionSnapshot().equity();
  }

  /**
   * The fee model variable portfolioTotal: what the portfolio of the given security account is worth, in the currency
   * of that portfolio, on the valuation {@link #equityNow()} uses. With a single portfolio that is the whole
   * environment. With several, the portfolio holds the positions of its security accounts and the balances of its cash
   * accounts; dividends receivable are kept per currency only and belong to no portfolio, so they are left out.
   *
   * @param idSecurityaccount the security account the order settles in
   * @return the total, or null when it cannot be valued, so a rule using it is not evaluated with 0
   */
  Double portfolioTotal(Integer idSecurityaccount) {
    Integer idPortfolio = portfolioByAccount.get(idSecurityaccount);
    if (currentValuation == null || idPortfolio == null) {
      return null;
    }
    AlgoHistoricalValuationService.Snapshot snapshot = decisionSnapshot();
    double value = portfolioCurrency.size() == 1 ? snapshot.equity() : portfolioValue(snapshot, idPortfolio);
    String currency = portfolioCurrency.get(idPortfolio);
    if (currency == null || currency.equals(snapshot.currency())) {
      return value;
    }
    Double rate = snapshot.fx().get(currency);
    return rate == null || !(rate > 0) ? null : value / rate;
  }

  /** Positions and cash of one portfolio in the currency of the snapshot. */
  private double portfolioValue(AlgoHistoricalValuationService.Snapshot snapshot, Integer idPortfolio) {
    double value = 0;
    for (var position : snapshot.positions()) {
      Double rate = snapshot.fx().get(position.security().getCurrency());
      if (rate != null && idPortfolio.equals(portfolioByAccount.get(position.idSecurityaccount()))) {
        value += position.closingValue() * rate;
      }
    }
    for (var balance : snapshot.cashBalances().entrySet()) {
      Double rate = snapshot.fx().get(cashaccountCurrency.get(balance.getKey()));
      if (rate != null && idPortfolio.equals(portfolioByAccount.get(balance.getKey()))) {
        value += balance.getValue() * rate;
      }
    }
    return value;
  }

  /** The valuation the orders of the current day are sized and charged on, taken once before any funding movement. */
  private AlgoHistoricalValuationService.Snapshot decisionSnapshot() {
    return decisionEquity.computeIfAbsent(lastValuationDate(), _ -> currentValuation.get());
  }

  private void registerPortfolio(Securitycashaccount account) {
    if (account.getPortfolio() != null) {
      portfolioByAccount.put(account.getId(), account.getPortfolio().getId());
      portfolioCurrency.put(account.getPortfolio().getId(), account.getPortfolio().getCurrency());
    }
  }

  void observeEquity(LocalDate date, Supplier<AlgoHistoricalValuationService.Snapshot> valuation) {
    if (valuationDates.isEmpty() || !valuationDates.getLast().equals(date))
      valuationDates.add(date);
    currentValuation = valuation;
  }

  LocalDate lastValuationDate() {
    return valuationDates.isEmpty() ? run.getOpeningDate() : valuationDates.getLast();
  }

  /**
   * The environment accounts an instrument is to be traded at, best first. The member's own priority wins; a member
   * without one inherits the priority of its asset class. The hierarchy names accounts of the parent tenant, which are
   * translated to their environment copies; an account whose source no longer exists is left out.
   *
   * @param member   the instrument node
   * @param bucket   its asset class node
   * @param byOrigin environment account id by the id of the parent account it was copied from
   * @return the environment account ids in priority order, empty when neither node names one
   */
  static List<Integer> priorityOrder(AlgoAssetclassSecurity member, AlgoAssetclassSecurity bucket,
      Map<Integer, Integer> byOrigin) {
    AlgoAssetclassSecurity source = member.getIdSecurityaccount1() != null ? member : bucket;
    List<Integer> order = new ArrayList<>();
    for (Integer idParentAccount : new Integer[] { source.getIdSecurityaccount1(), source.getIdSecurityaccount2() }) {
      Integer idEnvironmentAccount = idParentAccount == null ? null : byOrigin.get(idParentAccount);
      if (idEnvironmentAccount != null && !order.contains(idEnvironmentAccount)) {
        order.add(idEnvironmentAccount);
      }
    }
    return order;
  }

  Integer idTenant() {
    return run.getIdTenant();
  }

  /**
   * Lets the round trips of the run continue the positions held on the opening day, each entered at its traded close
   * of that day, because its units are those of that day, and compares every lifecycle in the split basis of the
   * captured splits. Margin lots are left out: they are individually connected positions rather than a net holding of
   * an instrument, and the round trips never see their fills either. A position without an opening price is not entered
   * and cannot close a round trip, as before.
   */
  private void seedRoundTrips(List<Transaction> openingLedger, AlgoReplayMarketData market, LocalDate openingDate) {
    Map<Integer, List<Securitysplit>> splitMap = new HashMap<>();
    inputs.instruments().forEach((id, instrument) -> splitMap.put(id,
        instrument.splits().stream()
            .map(split -> new Securitysplit(id, split.date(), split.from(), split.to(), CreateType.ADD_MODIFIED_USER))
            .toList()));
    roundTrips.useUnitBasis((security,
        date) -> Securitysplit.calcSplitFatorForFromDateAndToDate(security, date, null, splitMap).fromToDateFactor);
    record Lifecycle(Integer idAlgoStrategy, Integer idSecuritycurrency) {
    }
    Map<Lifecycle, Double> held = new LinkedHashMap<>();
    for (Transaction t : openingLedger) {
      if (t.getSecurity() == null || t.getSecurity().isMarginInstrument()
          || t.getTransactionType() != TransactionType.ACCUMULATE && t.getTransactionType() != TransactionType.REDUCE) {
        continue;
      }
      Integer id = t.getSecurity().getId();
      double toOpeningBasis = Securitysplit.calcSplitFatorForFromDateAndToDate(id, t.getTransactionDate(),
          openingDate.plusDays(1), splitMap).fromToDateFactor;
      held.merge(new Lifecycle(t.getIdAlgoStrategy(), id),
          t.getUnits() * toOpeningBasis * (t.getTransactionType() == TransactionType.ACCUMULATE ? 1 : -1), Double::sum);
    }
    held.forEach((lifecycle, units) -> {
      Double price = market.tradedClose(lifecycle.idSecuritycurrency(), openingDate);
      if (price != null && Double.isFinite(price) && price > 0) {
        roundTrips.open(lifecycle.idAlgoStrategy(), lifecycle.idSecuritycurrency(), units, price, openingDate);
      }
    });
  }

  /**
   * Adds the instruments the recorded security actions connect with those of the run: predecessors by ISIN change,
   * successors and spin-off targets. They must be known before the income session opens, which reads its distributions
   * once. A reference security that only a signal observes stays outside.
   */
  private void includeActionSecurities(Function<Collection<Integer>, List<Security>> securityLoader) {
    Set<Integer> connected = AlgoReplayActionInputs.connected(securities.keySet(),
        inputs.actionsOrEmpty().stream().map(AlgoReplayActionInputs.Link::of).toList(), run.getOpeningDate());
    connected.removeAll(securities.keySet());
    if (!connected.isEmpty()) {
      securityLoader.apply(connected).forEach(security -> securities.put(security.getId(), security));
    }
    inputs.actionsOrEmpty().stream().filter(
        action -> action.date().isAfter(run.getOpeningDate()) && securities.containsKey(action.idOld()))
        .forEach(openActions::add);
  }

  /** The hierarchy names one security of an instrument; its accounts hold for those of the whole line. */
  private void extendPriorities(Map<Integer, List<Integer>> priorities) {
    Map<Integer, List<Integer>> byLine = new HashMap<>();
    priorities.forEach((id, order) -> byLine.putIfAbsent(market.line().key(id), order));
    for (Integer id : securities.keySet()) {
      List<Integer> order = byLine.get(market.line().key(id));
      if (order != null) {
        priorities.putIfAbsent(id, order);
      }
    }
  }

  /**
   * Whether a security action the run carries out lies between the decision on an order of its old security and the
   * fill.
   */
  boolean actionPending(Integer idSecurity, LocalDate decisionDate, LocalDate fillDate) {
    return openActions.stream().anyMatch(action -> action.carriedOut() && action.idOld().equals(idSecurity)
        && action.date().isAfter(decisionDate) && !action.date().isAfter(fillDate));
  }

  /** Whether the strategies decide nothing on this day, see {@link #decisionsFrom}. */
  boolean decisionsPaused(LocalDate date) {
    return decisionsFrom != null && date.isBefore(decisionsFrom);
  }

  /**
   * Continues what the run keeps per security after the legs of a spin-off were committed: the accounts and the open
   * round trips of the parent, and the valuation of the targets until their first close.
   *
   * @param action      the spin-off
   * @param parentUnits the entitled units of all securities accounts
   */
  void carryOver(AlgoReplayInputs.ReplayAction action, double parentUnits) {
    LocalDate date = action.date();
    roundTrips.spinOff(action.idOld(), action.deliveredValue(securities.get(action.idOld()).getCurrency()), date);
    for (AlgoReplayInputs.ReplayAllotment target : action.allotments()) {
      roundTrips.open(null, target.idSecurity(), parentUnits * target.ratio(), target.price(), date);
      accounts.inherit(action.idOld(), target.idSecurity());
      delivered.add(target.idSecurity());
      market.deliver(target.idSecurity(), date, target.priceDate(), target.price());
    }
    pauseDecisionsUntil(action.lastPriceDate());
  }

  /**
   * Continues what the run keeps per security on the successor of an ISIN change: the accounts and the open round
   * trips. The strategies need no pause, because the price of the successor follows from the old one.
   *
   * @param action    the ISIN change
   * @param fractions the sold fractions of all securities accounts by owner
   */
  void carryOver(AlgoReplayInputs.ReplayAction action, List<IsinChangeLegs.OwnerUnits> fractions) {
    LocalDate date = action.date();
    roundTrips.isinChange(action.idOld(), action.idNew(), AlgoReplayInstrumentLine.terms(action).convertUnits(1), date);
    fractions.forEach(fraction -> roundTrips.add(fraction.idAlgoStrategy(), action.idNew(), TransactionType.REDUCE,
        fraction.units(), action.fractionPrice(), null, null, null, date));
    accounts.inherit(action.idOld(), action.idNew());
    delivered.add(action.idNew());
  }

  /**
   * Continues what the run keeps per security after the legs of a merger were committed. The trades of the old security
   * close; the successor is a new position outside the strategies, valued at its captured price until its first close.
   *
   * @param action         the merger
   * @param saleQuote      the price per old unit of the sale
   * @param successorUnits the delivered units of all securities accounts, sold fractions included
   * @param soldFraction   the fractions settled in cash
   */
  void carryOverMerger(AlgoReplayInputs.ReplayAction action, double saleQuote, double successorUnits,
      double soldFraction) {
    LocalDate date = action.date();
    roundTrips.merger(action.idOld(), saleQuote, date);
    if (action.idNew() == null) {
      return;
    }
    roundTrips.open(null, action.idNew(), successorUnits, action.newPrice(), date);
    if (soldFraction > 0) {
      roundTrips.add(null, action.idNew(), TransactionType.REDUCE, soldFraction, action.fractionPrice(), null, null,
          null, date);
    }
    accounts.inherit(action.idOld(), action.idNew());
    delivered.add(action.idNew());
    market.deliver(action.idNew(), date, action.newPriceDate(), action.newPrice());
    pauseDecisionsUntil(action.lastPriceDate());
  }

  private void pauseDecisionsUntil(LocalDate firstClose) {
    if (decisionsFrom == null || decisionsFrom.isBefore(firstClose)) {
      decisionsFrom = firstClose;
    }
  }

  /** Whether a booked action delivered the security, so that a position can hold a fraction of a lot. */
  boolean isDelivered(Integer idSecurity) {
    return delivered.contains(idSecurity);
  }

  /**
   * The units of a security one securities account holds before a day, in the share basis of that day.
   *
   * @param idAlgoStrategy counts only the units of this strategy, null counts all
   */
  double heldUnits(Integer idSecurity, Integer idAlgoStrategy, Integer idSecurityaccount, LocalDate date) {
    List<Transaction> ledger = source.transactions(idTenant(), date);
    Map<Integer, Double> units = idAlgoStrategy == null
        ? SpinOffApplyService.entitlement(tradesOf(ledger, idSecurity, null), splitsOf(idSecurity), date)
        : strategyUnits(ledger, idSecurity, idAlgoStrategy, date);
    return units.getOrDefault(idSecurityaccount, 0.0);
  }

  /**
   * The units of a security one strategy holds before a day, per securities account and in the share basis of that day.
   * The pair of an ISIN change names no strategy, so units bought before it are followed from the replaced security.
   *
   * @param ledger         the bookings of the environment, later ones are ignored
   * @param idSecurity     the security held on that day
   * @param idAlgoStrategy the strategy
   * @param date           the day
   */
  Map<Integer, Double> strategyUnits(List<Transaction> ledger, Integer idSecurity, Integer idAlgoStrategy,
      LocalDate date) {
    List<Transaction> trades = tradesOf(ledger, idSecurity, idAlgoStrategy);
    AlgoReplayInputs.ReplayAction change = market.line().deliveredBy(idSecurity);
    if (change != null && change.date().isBefore(date)) {
      double ratio = AlgoReplayInstrumentLine.terms(change).convertUnits(1);
      strategyUnits(ledger, change.idOld(), idAlgoStrategy, change.date())
          .forEach((idSecurityaccount, units) -> trades.add(carried(idSecurityaccount, units * ratio, change.date())));
    }
    return SpinOffApplyService.entitlement(trades, splitsOf(idSecurity), date);
  }

  private static List<Transaction> tradesOf(List<Transaction> ledger, Integer idSecurity, Integer idAlgoStrategy) {
    return ledger.stream()
        .filter(t -> t.getSecurity() != null && idSecurity.equals(t.getSecurity().getId())
            && (idAlgoStrategy == null || idAlgoStrategy.equals(t.getIdAlgoStrategy())))
        .collect(Collectors.toCollection(ArrayList::new));
  }

  /** The converted units of an ISIN change as a purchase that is only counted and never stored. */
  private static Transaction carried(Integer idSecurityaccount, double units, LocalDate date) {
    Transaction carried = new Transaction();
    carried.setIdSecurityaccount(idSecurityaccount);
    carried.setTransactionType(TransactionType.ACCUMULATE);
    carried.setUnits(units);
    carried.setTransactionTime(date.atStartOfDay());
    return carried;
  }

  /** The captured splits of an instrument as entities, empty for one the run did not capture. */
  List<Securitysplit> splitsOf(Integer idSecurity) {
    return inputs.splitsOf(idSecurity);
  }

  /** A newly encountered strategy instrument also receives its captured expiry event. */
  void includeSecurity(Security security) {
    if (securities.putIfAbsent(security.getId(), security) == null) {
      registerExpiry(security.getId());
    }
  }

  private void registerExpiry(Integer security) {
    if (market.endedOn(security) != null) {
      // The ISIN change or merger ends the position, also when the old security stops trading some days before it.
      return;
    }
    var instrument = inputs.instruments().get(security);
    // An issuer that failed before the end of the instrument's life neither repays it at maturity nor lets it be
    // closed on the market, so the position stays held and valued at its last price.
    if (instrument != null && (instrument.activeToDate() == null || instrument.tradingEndDate() == null
        || instrument.tradingEndDate().isAfter(instrument.activeToDate()))) {
      terminalSchedule.register(security, instrument.activeToDate());
    }
  }

  void addExternalCashFlow(LocalDate date, String currency, double amount) {
    externalCashFlows.computeIfAbsent(date, _ -> new LinkedHashMap<>()).merge(currency, amount, Double::sum);
  }

  double consumeExternalCashFlow(LocalDate date, Map<String, Double> fx) {
    var throughDate = externalCashFlows.headMap(date, true);
    double flow = throughDate.values().stream().flatMap(amounts -> amounts.entrySet().stream())
        .mapToDouble(entry -> entry.getValue() * fx.get(entry.getKey())).sum();
    throughDate.clear();
    return flow;
  }

  void write(AlgoEventType type, LocalDate date, Integer idAlgoStrategy, Integer idSecurity, Double units, Double price,
      Double amount, String currency, String rationale) {
    write(type, date, idAlgoStrategy, idSecurity, units, price, amount, currency, rationale, null);
  }

  void write(AlgoEventType type, LocalDate date, Integer idAlgoStrategy, Integer idSecurity, Double units, Double price,
      Double amount, String currency, String rationale, String details) {
    if (eventBudgetExhausted) {
      return;
    }
    if (eventLimit != null && events.countByIdTenant(idTenant()) >= eventLimit) {
      eventBudgetExhausted = true;
      return;
    }
    AlgoEventLog entry = new AlgoEventLog();
    entry.setIdSimulationResult(run.getIdSimulationResult());
    entry.setIdTenant(idTenant());
    entry.setIdAlgoStrategy(idAlgoStrategy);
    entry.setIdSecuritycurrency(idSecurity);
    entry.setEventDate(date);
    entry.setEventType(type);
    entry.setUnits(round(units, BaseConstants.FID_MAX_FRACTION_DIGITS));
    entry.setPrice(round(price, BaseConstants.FID_MAX_FRACTION_DIGITS));
    entry.setAmount(round(amount, precision(currency)));
    entry.setCurrency(currency);
    entry.setRationale(truncate(rationale, 255));
    entry.setDetails(truncate(details, 1000));
    transactionTemplate.executeWithoutResult(_ -> events.save(entry));
    measurement.eventsWritten++;
  }

  /** The two rows that bound the trail carry no instrument and no amount, only what the run was asked to do. */
  void writeMarker(AlgoEventType type, LocalDate date, String details) {
    write(type, date, null, null, null, null, null, null, null, details);
  }

  private static String truncate(String value, int length) {
    return value == null || value.length() <= length ? value : value.substring(0, length);
  }

  int precision(String currency) {
    return currency == null ? BaseConstants.FID_STANDARD_FRACTION_DIGITS
        : currencyPrecision.getOrDefault(currency, BaseConstants.FID_STANDARD_FRACTION_DIGITS);
  }

  private static Double round(Double value, int precision) {
    return value == null ? null : DataHelper.round(value, precision);
  }
}
