# Security Actions in the Historical Replay — Specification

**Code baseline:** backend 0.41.0, highest Flyway script `V0_41_1__instrument_defect_cause.sql` (unreleased), highest
test migration `V32__instrument_defect_cause.sql`.

## 1. Goal

The historical replay of a simulation environment (`AlgoHistoricalReplayService`) carries out the recorded security
actions — ISIN change, spin-off and merger — on their action date, for every position the environment holds at that
time. The user applies nothing by hand, and a repeated run gives the same result.

Today a replay knows splits, dividends and the end of an instrument, but no security action:

| Action | Present result of a run that holds the security |
|---|---|
| Spin-off | The price of the parent drops, the shares of the child are missing. The drop counts as a loss and can trigger a signal. |
| ISIN change, old security ends | The position is sold at the last close (`TERMINAL_CLOSE`). The successor is bought only if the strategy names it and a checkpoint asks for it. |
| ISIN change, old security keeps its quotes | The run continues with the old security. The ratio of the change is ignored. |
| Merger | As an instrument that ends: sale at the last close, no cash part, no shares of the successor. Without any close the position stays open. |

None of these cases leaves a hint in the run. Actions dated on or before the opening date are different: they are part
of the opening ledger, which `SimulationTenantService.copyTransactionsUpToDate` copies from the main client.

The size of the error, with the closes stored for GE Aerospace:

| Ex-date | Close before | Close on the ex-date | Child, ratio, first close | Theoretical close | Change of the price | Change including the child |
|---|---|---|---|---|---|---|
| 2023-01-04 | 84.98 | 70.20 | GE HealthCare, 3 : 1, 60.098 | 90.23 | −17.4 % | +6.2 % |
| 2024-04-02 | 175.36 | 136.47 | GE Vernova, 4 : 1, 137.71 (on 2024-04-03) | 170.90 | −22.2 % | −2.5 % |

The bookings of an action carry prices as they were traded on the action date. The orders of a replay carry the stored
closes, which are adjusted for all later splits. Both kinds of booking stand in one ledger, so the price basis of the
replay (§3) is part of this specification and its first stage.

## 2. Decisions

| # | Decision | Choice |
|---|---|---|
| 1 | Who applies the action | The run, without a question. It books every securities account; there is no choice to skip one and no withheld tax. |
| 2 | Which actions | All recorded actions with opening date < action date ≤ end date, whether or not the main client has applied them. |
| 3 | When | At the start of the action date, before every other booking of that day (§5.1). |
| 4 | Frozen inputs | Terms, prices and exchange rates are captured with the run (§4). An action recorded meanwhile has no effect. An action changed or deleted before its booking ends the run (§4.5). |
| 5 | Bookings | The same legs as in a real client, built by the same classes. No commission, no tax estimate, no trade for fee tiers or custody credits. |
| 6 | Bookable or not | Decided once, at capture, for the whole action and all accounts (§4.4). An action that is not bookable leaves the run as it is today, and the run says so (§10). |
| 7 | Shared data | A run changes no split, quote, action or booking outside its environment. |
| 8 | Prices of later days | No decision uses a price of a later day. Until every new security of a spin-off or merger has a close, the strategies pause (§5.3). |
| 9 | Strategy after an ISIN change | Old and new security are one instrument for the strategy, in both directions (§7.1). |
| 10 | Strategy after a merger or spin-off | Successor and children are other companies. They inherit no weight and are held like every position outside the strategy: valued, with dividends, never traded by the rebalancing. A successor or child that the strategy names itself takes part as usual. |
| 11 | Signals across an action | Prices before the action are converted to the basis after it, only for days from the action date on (§7.2). |
| 12 | Round trips | An ISIN change continues the trade. A spin-off splits it. A merger closes it (§8). |
| 13 | Orders across the action date | An order decided before the action and filled on or after it is refused and decided anew (§5.2). |
| 14 | Leveraged, inverse, CFD and Forex instruments | An action that involves one is not booked. The replay sells such positions after the opening and does not trade them (`Security.simulationTradingExcluded`). |
| 15 | Applied count | `applied_count` counts main clients only (§9). |
| 16 | Database | No new table or column. `algo_event_log.event_type` and `algo_simulation_result.conventions` hold the new keys. |

## 3. Price basis of the replay

$S_X(d)$ is the product of the splits of security $X$ dated after day $d$ (`Securitysplit.calcSplitFatorForFromDate`).
A stored close times $S_X(d)$ is the price traded on day $d$.

`AlgoHistoricalValuationService` values a position with units × stored close × `split_price_factor`, that is with the
traded price. The orders of a replay are booked with the stored close and the units of the fill date. Both agree only
when no split follows. Example: 600 units of an inverse Nasdaq ETF sold on 2020-02-07, reverse split 5 : 1 on
2024-04-10. The stored close is 113.90, the traded price was 22.78. The sale brings 68,340 instead of 13,668.

`ClosingPrices` gets the traded price:

```java
/** The close as traded on the given day. Without later splits, as in live monitoring, it equals the stored close. */
default Double tradedClose(Integer idSecuritycurrency, LocalDate asOf) { return close(idSecuritycurrency, asOf); }
```

`AlgoReplayMarketData` overrides it with `close` × $S_X$(`asOf`), using the splits of the snapshot. `close` and
`exactClose` stay the stored close.

| Place | Price |
|---|---|
| `AlgoReplayBooking.book`, `sellAtLastClose` | traded close of the fill or price date; `sellAtLastClose` converts it from the price date to the split basis of the event date |
| `AlgoReplayBooking.closeExcluded` | `exactClose` × $S_X$ of the day |
| `AlgoReplayStandingOrderService.securityTransaction` | close within the tolerance × $S_X$ of the execution date |
| `AlgoReplayCustodyService.coverUnits` | traded close |
| `AlgoRebalancingPlanBuilder.UnitValues.of`, instrument without a position | traded close |
| `AlgoReplayState.seedRoundTrips` | traded close of the opening date, because the units are those of the opening date |
| `AlgoMeanReversionFillBudgetService.validate`, prices passed to the valuation | stored basis: fill price ÷ $S_X$ of the fill date, and `close` for all other securities |
| Exchange rates | unchanged; a currency pair has no splits |

`history` and `signalHistory` return the prices in the share basis of the requested day $T$: each stored value ×
$S_X(T)$, volumes ÷ $S_X(T)$. The last close then is the traded price of the decision day, and
`AlgoMeanReversionPositionService.reconcile`, which expresses fill prices in the split basis of the same day, compares
like with like. `volume` keeps reading the stored value.

The returned quotes are new `Historyquote` instances. No setter is called on an object of `cache` or `signalCache`.
`close`, `exactClose` and `volume` read the cached list directly and do not go through `history`.

In `HoldSecurityaccountSecurity.getBuySellTransWithSecuritySplitByIdSecurityaccount` and its variants for one security
a split must sort before a trade with the same time. Replay fills and the legs of a spin-off or merger are booked at
midnight, the time of every split, and the queries order by time only today.

A run without a split between a fill and today gives the same figures as before.

## 4. Frozen inputs

### 4.1 Snapshot

`AlgoReplayInputs.SNAPSHOT_VERSION` becomes 7. `Snapshot` gets `List<ReplayAction> actions` as its last component, with
an accessor `actionsOrEmpty()`; the present canonical constructor stays as a compatibility constructor.
`withAllocation` and `withFees` build a new snapshot and pass the list on.

```java
/** One recorded security action as a run books it. Prices are as traded on the action date. */
public record ReplayAction(Integer id, SecurityActionType type, LocalDate date, Integer idOld, Integer idNew,
    Integer fromFactor, Integer toFactor, boolean containedInUnits, Double fractionPrice, Double cashAmount,
    Double oldPrice, Double newPrice, LocalDate newPriceDate, List<ReplayAllotment> allotments,
    List<ReplayRate> rates, boolean historyConvertible, ReplayReason unavailable) {
}

public record ReplayAllotment(Integer idSecurity, int fromFactor, int toFactor, Double price, LocalDate priceDate) {
}

/** A conversion the legs need, with the day of its rate; no pair and multiplier 1 within one currency. */
public record ReplayRate(String from, String to, LocalDate date, Integer idCurrencypair, Double multiplier) {
}

/** Why an action cannot be booked: message key and its arguments. */
public record ReplayReason(String key, List<String> arguments) {
}
```

For an ISIN change `fromFactor`, `toFactor` and `containedInUnits` are the values of `SecurityActionTerms.of`, which
takes the ratio from the event split or uses 1 : 1 when the action has none. For a merger in cash only `idNew` and both
factors are null.

### 4.2 Scope

A new service `AlgoReplayActionInputs` is called by `AlgoReplayPreparationService.initializeRun` before
`AlgoReplayInputs.capture`:

1. Start with the securities of `replaySecurities`: opening ledger, strategy, standing orders.
2. Add the old securities of ISIN changes that lead to a security of the set, repeatedly. A strategy may name only the
   successor, while on the opening date only the old security has prices.
3. Follow the actions of the period forward: an action whose old security is in the set adds its successor and its
   children. Repeat until nothing is added, at most `SecurityActionChain.MAX_STEPS` times.
4. Add the reference securities of exposure signals (`ExposureSignalConfig.idReferenceSecurity`) with the predecessors
   of their ISIN changes. They serve signals only and are never booked.
5. Pass all of them to `AlgoReplayInputs.capture`. Splits, dividends, life dates and leverage factors are thereby
   frozen like those of every other instrument.

`actions` holds the actions of these securities dated up to the end date. Those after the opening date are booked. Those
up to the opening date serve the conversion of older prices (§7.2) and the check of the opening ledger (§10.1).

`AlgoReplayState` puts the securities of steps 1 to 3 into `securities` in its constructor, through the
`securityLoader`, before the expiries are registered and `incomeService.open` is called. The income session takes its
distributions only once, so a child added later would never pay a dividend. Before the action the entitlement query
finds no units of a child or successor.

The strategy hierarchy, the readiness check and `requireCouponRates` keep working on the original set.

### 4.3 Prices and exchange rates

The capture uses the price rules of the real application. They are extracted where they are private today, so there is
one implementation of each rule:

| Action | Price | Rule |
|---|---|---|
| ISIN change | `oldPrice` | `SecurityActionService.findPairPrice` with `IsinChangePairPrice` |
| ISIN change | `newPrice` | `SecurityActionTerms.convertPrice(oldPrice)`; `newPriceDate` = date of the first close of the successor from the action date on, null when there is none up to the end date |
| Spin-off | `oldPrice` | close of the parent on the ex-date × $S$ (`SpinOffApplyService.buildPlan`) |
| Spin-off | price of a child | first valid close within 10 days from the ex-date × $S$ of the ex-date (`SpinOffApplyService.targetPlan`) |
| Merger | `newPrice` | first valid close of the successor within `MergerApplyService.PRICE_WINDOW_DAYS` × $S$ of the action date (`successorPrice`) |

An ISIN change needs no close of its successor. The successor is then valued at `newPrice` and is not tradable.

The rates are those the apply services use, one entry per currency of a settlement account. The settlement account of a
securities account comes from `SecurityActionSupport.preferredCashaccount`, the rate from
`SecurityActionSupport.exchangeRate`:

| Action | Conversion | Day of the rate |
|---|---|---|
| ISIN change | old security → settlement account | action date |
| Spin-off | child → parent | price date of the child |
| Spin-off | parent → settlement account, child → settlement account | ex-date |
| Merger | old → settlement account, successor → settlement account, successor → old | action date |

Quotes and exchange rates used for ordinary orders and valuations are read from the database during the run, as today
(`AlgoReplayMarketData`). They are not part of this guarantee.

### 4.4 Actions that cannot be booked

The capture sets `unavailable` in these cases. The decision holds for the whole run.

| Case | Key |
|---|---|
| No price | the keys of the apply services: `gt.security.action.no.pair.price`, `gt.security.action.no.price.on.date`, `gt.security.action.spinoff.no.child.price`, `gt.security.action.merger.no.successor.price` |
| First close of a child or merger successor after the end date | `gt.simulation.action.price.after.end` |
| No exchange rate | `gt.security.action.spinoff.no.fx.rate` |
| A portfolio without a cash account | `gt.security.transfer.no.cashaccount` |
| Reload of the parent pending, or a later spin-off with an undetermined history basis (`requireNotPending`, `requireLaterHistoryDetermined`) | the keys of these checks |
| Old security, successor or a child is excluded from trading | `gt.simulation.action.excluded` |
| A split of the successor after the action date repeats the ratio of the ISIN change (`SecurityActionTerms.isRepeatedBySuccessorSplit`) | `gt.simulation.action.split.repeated` |
| The old security was itself delivered by an action of the same date, or the chain exceeds `MAX_STEPS` | `gt.simulation.action.chain` |
| Coupons are generated, and a delivered bond has no complete coupon terms | `gt.simulation.action.coupon` |

**Repeated split.** The holdings are built from the stored splits of `securitysplit`. A filter in the snapshot alone
would leave units and price factor of the holding wrong. The run does not call
`SecurityActionService.removeRedundantSuccessorSplits`, because it deletes shared splits and rebuilds the holdings of
every client. The split disappears when the ISIN change is applied in a main client, or when the administrator deletes
it. The report of §12 lists these cases.

**Chain on one day.** `SpinOffApplyService.entitlement` and `SpinOffContext` read the units before the action date, so
the second step of a chain finds nothing on the same day. Two actions with the same old security on one date are
possible: the spin-off comes first, then the ISIN change or merger.

Actions are ordered by date. An action that cannot be booked does not change a later one; that one then concerns only
the units held in its own old security.

### 4.5 Changes between capture and booking

Preparation and worker run in separate transactions. Before booking, the worker reads the action with
`SecurityActionJpaRepository.findByIdForUpdate` and compares date, type, old security, successor, factors, cash amount,
fraction price and allotments with the snapshot. The lock order is environment first, action second, as in the apply
services.

If the action is missing or differs, the run ends with the status of a failed run and the message
`gt.simulation.run.action.changed` with date and name of the old security. The user starts it again. The legs are built
from the locked entity, the amounts from the snapshot.

## 5. Order of a day

### 5.1 Action step

`buildSchedules` adds the dates of bookable actions to the timeline, also those that are no trading days. The legs are
saved with `saveAll` and do not pass the check `transaction.time.notrading`; they keep the action date. A new service
`AlgoReplaySecurityActionService` is called at the start of `processTimelineDate`, before the standing orders:

1. `state.dividends.processThrough(date.minusDays(1))`. Entitlements before the action belong to the old security.
2. Book each action of the date (§6).
3. After the commit, carry the state of the run over (§8) and write the event rows.

The remaining steps of the day are unchanged. The step is measured as `Step.INCOME`.

### 5.2 Orders across the action date

`AlgoReplayBooking.book` saves a fill on the decision day and dates it on the next session of the instrument, which can
lie several days later. A fill of the old or parent security could thereby stand in the ledger before the action is
booked.

`book` computes the fill date and refuses the order with the new reason `REPLAY_ACTION_PENDING`, added to
`REPLAY_REFUSALS`, when a bookable action of this old or parent security has decision date < action date ≤ fill date.
Example: decision on Friday, action on Sunday, fill on Tuesday. The order is not moved to the successor.

| Origin of the order | After the refusal |
|---|---|
| Initial purchase | plans again on the next day, within `MAX_INITIAL_PURCHASE_DAYS` |
| Checkpoint | `state.lastRebalancedOn` keeps its previous value when at least one line was refused with this reason, so the checkpoint is due again on the next day. Without this rule a refused sale would wait a whole interval, because `completeCheckpoint` repeats purchases only. |
| Exposure signal | `pending` stays and is completed on a following day |
| Mean reversion | evaluates again on the next day |

From the action date on, `AlgoReplayCalendar.isTradableOn` and the search for a fill date treat the old security of a
booked ISIN change or merger as ended, also when its `activeToDate` lies later. The parent of a spin-off stays
tradable.

Standing orders are not booked through `book` and run after the action step. A standing order dated on the action date
of an ISIN change is booked at 12:00, like the pair (§6.2), so that its units are found.

### 5.3 Days without decisions

The first close of a child or successor can lie up to ten days after the action date. Its price is needed for the legs,
but on the action date nobody knows it. A decision taken in between would size its orders and convert its signals with a
price of a later day.

From the action date until the day before the last price date of the action, `replayDay` therefore calls neither
exposure signals nor rebalancing nor mean reversion, if the environment holds a security delivered by the action.
`observeEquity` still records the day. When all price dates equal the action date, which is the usual case, nothing
pauses.

- A checkpoint that falls due in this time is evaluated on the first day after it.
- `AlgoReplayCustodyService.coverShortfall` leaves out positions without a close up to the day. A custody fee charged in
  this time is calculated on the frozen price; it is the only amount that depends on it.
- The event row of the action names the day the decisions continue.

An ISIN change never pauses the run, because `newPrice` follows from the old price.

### 5.4 End of the instrument

An ISIN change or merger usually sets `activeToDate` of the old security to the action date, a fund merger sometimes to
an earlier day. `AlgoReplayState.registerExpiry` does not register the end of a security that has a bookable ISIN change
or merger in the period; the action ends the position. Between an earlier end and the action date the position is valued
at its last close.

If the action is not bookable, the end is registered with the `activeToDate` of the security, as today. A security
without an end stays in the environment and runs on.

### 5.5 Dividends on the action date

`AlgoReplayDividendService.Session.entitlement` counts the units before the ex-date. A dividend of the old security with
the ex-date on the action date therefore finds its units after the legs are booked, and is paid on the old security. The
replay moves no booking to the successor.

A dividend of the successor of an ISIN change with the ex-date on the action date finds only units held before. The
session gets a method `addEntitlement(security, exDate, idSecurityaccount, cashaccount, units)`. The action step calls
it with the converted units after the sale of the fraction, unless the old security has a distribution with the same
ex-date. `entitlement` adds these units to the units found, in one claim per account.

Example: 100 units of A and 20 units of B, ratio 2 : 1, dividend 1.00 per A and 2.00 per B on the action date. If both
are recorded, 100 × 1.00 + 20 × 2.00 = 140.00 is paid. If only that of B is recorded, (20 + 50) × 2.00 = 140.00.

Children and merger successors get no such entitlement. Their shares did not exist before the ex-date.

## 6. Bookings

### 6.1 Common rules

- The units come from the ledger of the environment (`source.transactions`) with `SpinOffApplyService.entitlement` and
  the splits of the snapshot: units at the end of the day before the action date, per securities account, in the share
  basis of the action date. Without holdings nothing is booked and no row is written; the line of §7.1 still switches,
  and the old security still ends.
- `transactions.throwWhenTransactionLimitReached` is asked for all legs before the first is written. Reaching the limit
  ends the run, as for every other booking.
- One database transaction covers the lock of §4.5, the application, all legs and the rebuild of the holdings. Any
  error rolls it back and ends the run.
- A `SecurityActionApplication` of the environment is saved, the legs refer to it. The first pair is entered as
  `idTransactionSell` and `idTransactionBuy`.
- `simulationOpening` is false, `idAlgoStrategy` is null except for the fraction of §6.2, and `algoFillId` is
  `<run>:A:<action>:<securities account>:<leg number>`.
- The legs are saved with `TransactionJpaRepository.saveAll`. For ISIN changes and mergers with a successor, sale and
  purchase are then connected by `connectedIdTransaction` and saved again.
- After a flush, `createSecurityHoldingsEntireByTenant` and `createCashaccountBalanceEntireByTenant` rebuild the
  holdings in the same transaction, as `restoreOpeningState` does. The next step of the same day reads them, so the
  scheduled task `REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT` would come too late. The table of sanctioned bypasses in
  `backend/CLAUDE.md` gets a row for it.

The run does not call `applySecurityAction`, `SpinOffApplyService.apply` or `MergerApplyService.apply`. They depend on
the signed-in user, raise `applied_count` and schedule tasks.

### 6.2 ISIN change

The legs come from a new class `IsinChangeLegs`, extracted from `SecurityActionService.createPair` and `sellFraction` in
the shape of `MergerLegs` and `SpinOffLegs`. Both callers use it. A later change to these bookings, such as a role that
marks them as a transfer of the cost basis, then applies to the replay without further work.

With $N$ old units and the terms of the action:

- sale of $N$ units at `oldPrice` and purchase of `convertUnits(N)` at `newPrice`. The amount is converted to the
  currency of the settlement account, rounded once and booked with opposite signs;
- with a fraction price, sale of `fractionToSettle(units, fractionPrice)` at that price, converted in the same way.

`createSecurityTransaction` books units × price without a conversion today. A fraction of 0.5 units at 41.00 USD reaches
a CHF account as 20.50 CHF. With a rate of 0.90 it has to be 18.45 CHF; `IsinChangeLegs` corrects this for real clients
as well.

The legs are booked at 12:00, as in the real application. The event split of an ISIN change often has the same date and
counts from midnight on, so the holding is converted before the sale.

| Case | Sale | Purchase | Fraction |
|---|---|---|---|
| 105 units, 10 : 1, close 4.00, fraction price 41.00 | 105 × 4.00 = 420.00 | 10.5 × 40.00 = 420.00 | 0.5 × 41.00 = 20.50; 10 units remain |
| 105 units, `containedInUnits` | 105 × 4.00 = 420.00 | 105 × 4.00 = 420.00 | none |

**Fraction and strategies.** The fraction is determined once per securities account. If the units of the account belong
to several owners — strategies or no strategy — its sale is split into one leg per owner, in proportion to their
converted units; the last owner takes the rounding remainder. Each leg carries the `idAlgoStrategy` of its owner.
Example: two strategies with 4 units each, 10 : 1. The fraction of 0.8 is sold in two legs of 0.4.

**Remaining fractions.** Without a fraction price a position can hold 10.5 units. `AlgoReplayBooking.book` rounds orders
down to whole lots. For a security delivered by an action, a sale that would leave less than one lot sells the complete
position.

### 6.3 Spin-off and merger

`SpinOffLegs.amounts` and `book` with the decision to book every account and without withheld tax; the legs carry their
roles, so the reports split the cost with the allotments of the action. Fractions of a child stay in the position, as in
the real application.

`MergerLegs.amounts` and `book` with the cash part, the successor and the fraction. The bookings carry no role. A merger
in cash only has one leg.

Example of a spin-off: 100 parent units, close 75.00, ratio 3 : 1, child close 75.00. Theoretical close 100.00. Sale
100 × 100.00 = 10,000.00, repurchase 7,500.00, child 33.3333 units for 2,500.00. The cash account does not change.

Example of a merger: 100 old units, 10.00 cash per unit, ratio 2 : 1, successor close 80.00. Cash part 1,000.00,
purchase 50 × 80.00 = 4,000.00, sale 5,000.00 at 50.00 per unit. The cash account gains 1,000.00.

### 6.4 Valuation until the first close

`AlgoReplayMarketData.close` returns null for a security without a close up to the requested day, and a day with such a
position counts as not priced. For a security delivered by a booked action it returns the frozen price $p$ from the
action date until the first close, in the stored basis: $p / S(A)$ with the action date $A$. A quote of the successor
from before the action date does not count as its close.

This price serves the valuation only. `AlgoReplayCalendar.isTradableOn` and the search for a fill date treat the
security as not tradable before `newPriceDate` or `priceDate`, and `exactClose` and `tradedClose` return null for these
days.

The equity recorded on these days contains the price of a later day. No order is derived from it (§5.3).

## 7. Strategies

### 7.1 One instrument across an ISIN change

A new class `AlgoReplayInstrumentLine` is built from the captured ISIN changes and answers which security of a line is
valid on a day:

- on the action date and later the new security, before it the old one;
- over several changes accordingly;
- an action that cannot be booked does not switch.

An ISIN change dated on or before the opening date counts as carried out unless the opening ledger still holds the old
security. In that case the line stays with the old security for the whole run, and §10.1 reports it.

The line does not depend on holdings. It is fixed at capture and does not change during the run. The old security of a
merger has no line; after the merger its member behaves like that of any ended instrument.

The hierarchy in the database is not changed. `ClosingPrices` gets

```java
/** The security of the same instrument that is held and traded on the given day; the argument itself by default. */
default Security current(Security security, LocalDate date) { return security; }
```

Two securities have to be told apart: the **configured** one, which the hierarchy names, and the **current** one.
Live monitoring keeps the default, where both are the same.

| Place | Configured | Current |
|---|---|---|
| Members after `AlgoReplayAllocation.securities` in `loadBuckets`, `exposureTargets`, `AlgoMeanReversionScopeEvaluator`, `AlgoMeanReversionFillBudgetService` | weights, limits, node id | the security of the detached copy, exposure, unit value, eligibility |
| `AlgoMeanReversionScopeEvaluator.evaluate` | scope of the strategy, watchlist | exclusion, history, session, currency, position, assignment, proposal |
| `AlgoMeanReversionDecisionService.Context` | new component `scopeSecurity` | `security` |
| `AlgoMeanReversionFillBudgetService.validate` | search of the active scope | allocation, valuation, fill |
| `AlgoReplayMeanReversionExecutor` | strategy id | calendar, fill, round trip, events |
| `AlgoMeanReversionSimulationAdapter.fill` | – | check against `Context.security`, position |
| `AlgoExposureSignalService.initialize`, `requireNoStandingOrders` | scope, limits | leaves and observed security on the opening date |
| Priority accounts of `AlgoReplayState` | hierarchy node | entered for every security of the line |

**Two members of one line.** If a class names both securities of a line, both copies carry the same security.
`classMembers`, `exposureTargets` and `leafLimits` already add weights and limits of several rows with one security.
Mean reversion refuses such a security (`MEAN_REVERSION_AMBIGUOUS_ALLOCATION`), and one instrument may have only one
exposure strategy. The readiness check sees two different instruments; `AlgoReplayPreparationService.prepare` therefore
repeats the checks `algo.readiness.security.ambiguous` and `algo.readiness.exposure.overlap` on the lines, blocking
under the same conditions as there.

### 7.2 Prices for signals

`history` serves mean reversion, `signalHistory` exposure signals. For a requested day $T$ both return one series with
one quote per day:

- **Security of the day.** The quote comes from the security of the line valid on that day. Before the first quote of
  the old security the successor's own earlier quotes are used, if it has any.
- **Conversion.** Every quote of day $t$ is converted for all actions with $t < A \le T$. Before the action date a
  decision sees the prices as they were.
- **Window.** The series is cut to `OBSERVATION_WINDOW` or `SIGNAL_WINDOW` after it is put together.

| Action | Series before $A$ | Factor on open, high, low, close in the stored basis |
|---|---|---|
| ISIN change A → B | quotes of A | $S_A(A) \cdot u / S_B(A)$ with $u$ = `convertPrice(1)` |
| Spin-off | quotes of the parent | $g = P / (P + \sum_k r_k Z_k f_k)$ |

$P$ is the parent close on the ex-date, $r_k$ the units of child $k$ per parent unit, $Z_k$ its price and $f_k$ its rate
to the parent currency; the denominator is `SpinOffLegs.theoreticalParentClose`. The factors of several actions are
multiplied. The result is brought to the share basis of $T$ with $S_B(T)$ of the current security (§3). Volumes are
divided by the factors of ISIN changes and splits and unchanged for a spin-off.

For GE Aerospace $g$ is 70.20 / 90.23 = 0.778 in 2023 and 136.47 / 170.90 = 0.799 in 2024. The closes of 2022 are
multiplied by 0.778 × 0.799 = 0.621 when a signal looks back from May 2024.

- Actions before the opening date are converted as well, because an indicator looks back beyond the opening.
- A reference security that is never held is converted and switched in the same way.
- **History basis.** GT stores the quotes of a parent unadjusted when the `history_basis` of the spin-off is `ADJUSTED`
  or `UNADJUSTED` (`SpinOffProviderAdjustment`). With `UNDETERMINED` the stored quotes may already be adjusted;
  `historyConvertible` is then false, $g$ is not applied, and the run is marked incomplete (§10.2). The booking does not
  depend on it.
- An action that cannot be booked for lack of a price is not converted either.
- A missing quote on the action date stays missing. The last converted quote does not count as a close of that day.
- A merger converts nothing; the old series ends.

The converted series are cached per security and number of passed splits and actions, so that a day without an event
costs one map access.

### 7.3 Positions of a mean reversion strategy

`AlgoMeanReversionPositionService.reconcile` derives a position from the fills of one strategy and one security. It
receives the line and the captured actions and reads the fills of all securities of the line:

- a fill on an earlier member is brought to the split basis of its own security on the action date, then converted with
  `convertUnits` and `convertPrice`, then with the splits of the successor;
- a fill before a spin-off keeps its units, its price is multiplied by $g$;
- the sale of a fraction (§6.2) reduces the position and the initial units. It is no exit, counts neither as a trade nor
  for a cooldown and completes no tranche.

The lifecycle thereby continues with its first fill, average price, tranches and cooldowns.

`assignmentResolved` counts the unassigned units over the whole line, converted, and leaves out the pair of the ISIN
change. The legs of a spin-off on the parent cancel out by themselves.

The scope of the old security of a merger is not evaluated from the action date on.

The shares of a child are unassigned units. A mean reversion strategy on the child itself is blocked while they are
held, with the reason it has today for unassigned units.

### 7.4 Standing orders

| Order on | Behaviour |
|---|---|
| Old security of an ISIN change | From the action date on it buys or sells the successor. A fixed number of units is converted with the terms, an amount stays. |
| Successor of an ISIN change | Before the action date it trades the old security, with converted units. |
| Old security of a merger | Ends with the action date. Later dates write the failure row of today. |
| Parent of a spin-off | Unchanged. |

`scheduleSecurities` asks the line for the security of each date, so the exchange calendar of the right security
decides. `ScheduledSecurityOrder` carries the current security and the converted units; `executeSecurities` uses them for
price, booking and event row. Units converted into a fraction are rounded down unless the order allows fractional units.
Old security and successor have the same currency, so the currency pair of the order stays valid.

`exposureSignals.requireNoStandingOrders` compares lines instead of single securities.

## 8. State of the run

After the commit of the legs, `AlgoReplayState.carryOver(action)` updates what is keyed by security:

| State | ISIN change | Spin-off | Merger |
|---|---|---|---|
| `accounts.established` | successor gets the account of the old security | child gets the account of the parent, if it has none | successor as child |
| `exposure` | each `SeriesState` that names the old security is replaced by a copy with the successor as `observed`, in `leaves`, `limits` and `pending`; regime, last sample, attempts and flags are kept | – | pending targets of the old security are dropped |
| `exposureFills` | re-keyed | – | entry removed |
| `roundTrips` | see below | see below | see below |

`SeriesState.leaves` and `limits` are immutable copies, therefore the series is replaced.

`AlgoReplayRoundTrips` collects units and proceeds per strategy and security until the units are zero. The units are
kept in the split basis of the last day (`useUnitBasis`). The legs of an action reach it only through `carryOver`:

- **ISIN change:** the proceeds move to the successor and are added to those it already has. The units are converted:
  $U_B \mathrel{+}= U_A / S_A(A) \cdot$ `convertUnits(1)` $\cdot\, S_B(A)$. Nothing closes. The fraction is an ordinary
  sale of the successor by its owner.
- **Spin-off:** the value of the child shares in the parent currency, $n \cdot r_k Z_k f_k$, is added to the proceeds of
  the parent, and a trade of the child opens at $n \cdot r_k Z_k$ in its own currency. Several strategies on the parent
  share the value by units. The trade of the child belongs to no strategy.
- **Merger:** the trade of the old security closes at the price `Amounts.saleQuote`. A trade of the successor opens at
  its price without a strategy; the sale of the fraction reduces it.

Example of the units: 100 A, ratio 10 : 1, later split of B 1 : 2. On the action date 10 B are held, that is 20 units in
the basis of the last day. A later sale of 20 B closes exactly one trade.

Within one currency the sum of all results is the same as with a sale and purchase. With several currencies each trade
is measured in the currency of its instrument, as today.

The decision snapshot of the action date is taken after the action step, so equity, checkpoints and signals see the new
position. An action changes the equity of the day only by the price movement of the day, the difference between fraction
price and close, and the cash part compared with the last price of the old security.

## 9. Applications, reset and deletion

**Reset.** `restoreOpeningState` already removes everything a run creates: `clearGeneratedTransactionReferences`,
`deleteSecurityActionApplications` and `deleteGeneratedTransactions`. Applications of the opening stay, because opening
bookings refer to them. An action has at most one application per client (`uq_saa_action_tenant`); the two groups cannot
collide, since one is dated up to the opening date and the other after it.

**Applied count.** `applied_count` counts the active applications of main clients. Applications of a run and copied
applications of an opening are left out today, but applying or reversing by hand inside an environment changes the
count: reversing an application written by a run would lower it by a client that still has the action applied.
`SecurityActionService`, `SpinOffApplyService` and `MergerApplyService` therefore change the count only for clients
without `id_parent_tenant`.

**Protection.** Deleting and correcting an action is refused while any client or environment has an active application.
`MergerActionService.correct` tests `appliedCount > 0` and changes to
`findBySecurityAction_IdSecurityActionAndReversedFalse`, which `SpinOffActionService.correct` already uses. When only
simulation environments hold an application, the refusal uses the new key `gt.security.action.has.simulations` with the
number of environments. Deleting these environments releases the action.

Applying or reversing an action by hand inside an environment stays possible and is removed by the next run, as today.

## 10. What the user sees

### 10.1 Event log

`AlgoEventType` gets `SECURITY_ACTION`, also in `frontend/src/app/algo/model/simulation.run.ts`; the application bundle
already has its text. One row per securities account and action, on the old or parent security: units, price of the old
unit (`oldPrice`, for a merger `Amounts.saleQuote`), change of the cash account as amount. `details` lists what was
received, for example `10.5 GE AEROSPACE (10:1), fraction 0.5 at 41.00`, and the day the decisions continue (§5.3).

| Rationale | Event type | When |
|---|---|---|
| `REPLAY_ACTION_ISIN_CHANGE`, `REPLAY_ACTION_SPIN_OFF`, `REPLAY_ACTION_MERGER` | `SECURITY_ACTION` | booked |
| `REPLAY_ACTION_NOT_BOOKED` | `UNAVAILABLE` | the action is unavailable (§4.4) and the old security is held on the earlier of its end and the action date; `details` holds the message in the language of the run |
| `REPLAY_ACTION_HISTORY_BASIS` | `UNAVAILABLE` | a signal uses prices before a spin-off with an undetermined history basis (§7.2) |
| `REPLAY_ACTION_BEFORE_OPENING` | `UNAVAILABLE`, on the opening date | the opening ledger seems to lack an action up to the opening date |
| `REPLAY_ACTION_PENDING` | `UNAVAILABLE` | order refused by §5.2 |

The opening ledger lacks an action when the environment has no active application of it and

- for an ISIN change or merger still holds units of the old security at the end of the opening date;
- for a spin-off held parent units at the end of the day before the ex-date (`entitlement`), and the same securities
  account has no purchase of the child within ten days of the ex-date that matches the ratio within one unit
  (`manuallyRecordedTarget`).

The purchases are taken from the opening ledger directly. `SpinOffApplyService.candidates` leaves out opening bookings.
The row is a hint: a spin-off that the user recorded in another way is reported as well.

### 10.2 Assumptions

| Key in `conventions` | When |
|---|---|
| `REPLAY_SECURITY_ACTIONS_BOOKED` | every run, also one without an action in its period; appended by `initializeRun` |
| `REPLAY_SECURITY_ACTIONS_INCOMPLETE` | additionally, when a case of `REPLAY_ACTION_NOT_BOOKED`, `REPLAY_ACTION_HISTORY_BASIS` or `REPLAY_ACTION_BEFORE_OPENING` occurred; appended by `AlgoReplayResultService.finish` |
| `REPLAY_TRADED_PRICES` | every run from stage 1 on (§3) |

Completeness is a flag of `AlgoReplayState`, set where the case occurs. The rows of the event log are no source for it,
because `write` leaves rows out when the event limit is reached.

A stored result without `REPLAY_SECURITY_ACTIONS_BOOKED` was calculated before this feature. The comparison of
environments shows the keys without a change.

All keys are application keys, in `message/messages.properties` and `messages_de.properties` of
`grafioschtrader-common`.

## 11. Limits

- Reports, holdings and performance of the environment read ordinary bookings and need no change. The cost basis after
  an ISIN change restarts at the market price as long as the real application does the same.
- The targets of the rebalancing are shares of the net equity, which contains positions outside the strategy
  (`AlgoRebalancingPlanBuilder`). After a spin-off the classes are below their targets by the share of the child. The
  plan then asks for purchases that the cash may not cover; they are reduced or refused with `REPLAY_NOT_FUNDED`, as for
  every other position outside the strategy.
- The benchmark of `ReplayBenchmarkService` is a price series and is not converted. Compared with the parent of a
  spin-off as benchmark, the run contains the child and the benchmark does not.
- Withheld tax and the tax estimate of a run do not cover security actions.
- An environment keeps the opening ledger of the day it was created. An action up to the opening date that is applied in
  the main client afterwards does not reach it; the environment has to be created again.
- A captured price is a stored close. An error in the price history of the action date affects the run as it affects
  the real application.

## 12. Tests

**Calculation, without database**

- `AlgoReplayMarketDataTest`, price basis: stored close 113.90 with a later split 5 : 1 gives the traded price 22.78;
  `history` for a day before and after the split; the cached quotes are unchanged after queries in any order of days.
- `AlgoReplayMarketDataTest`, actions: the factor of an ISIN change 10 : 1 with a later split of the successor, and with
  the event split already contained in the closes of the old security; overlapping quotes of both securities; the two
  spin-offs of §1 with 0.778, 0.799 and 0.621; raw prices for a requested day before the action date; an undetermined
  history basis; the frozen price until the first close.
- `AlgoReplayInstrumentLineTest`: line of three securities, day before, on and after each action; an unbookable action
  does not switch; a security outside every line returns itself.
- `AlgoReplayRoundTripsTest`: purchase 1,000, ISIN change, sale 1,200 is one trade with 200; the units of §8. The
  spin-off of §6.3 with a parent bought for 9,000: parent sold for 7,500 and child for 2,500 give two trades with the
  sum 1,000. The merger of §6.3 with a fraction.
- `IsinChangeLegsTest`: both cases of §6.2, the CHF account with 18.45, and the fraction of two strategies.
- `AlgoReplayDividendServiceTest`: both cases of §5.5 with 140.00, and a purchase on the ex-date without entitlement.
- `AlgoReplayInputs`: a snapshot with an action of each type passes `withAllocation`, `withFees`, `write` and `read`
  unchanged.

**Against the test database** (extends `AlgoHistoricalReplayIntegrationTest`)

- Price basis: a purchase before a split in the run is booked at the traded price, and the equity of the fill day and of
  the split day shows no jump. The same for an opening position, a standing order and a terminal close.
- ISIN change with ended old security: no `TERMINAL_CLOSE`, units and cash as in §6.2, equity of the action date equals
  the converted position. The same with an end date five days before the action, with an event split on the action date,
  and with a successor that never gets a close.
- ISIN change with a strategy that names only the successor, starting in cash: the initial purchase buys the old
  security, the checkpoint after the change trades the successor. The same change without a holding.
- Spin-off with the first close of the child one day later: every day is priced, and the equity curve has no drop beyond
  the price movement. An exposure signal on a moving average does not change its regime through the action. A dividend of
  the child 30 days later is paid. The child is never sold, although its value lowers the share of the classes.
- **No look-ahead:** two runs whose child prices differ only from the first close on have the same orders and signals up
  to the day before. A run that ends before the first close does not book the action.
- Merger with cash and shares, merger in cash only, merger of an old security that keeps quotes, and a merger without a
  price of the successor: the last one writes `REPLAY_ACTION_NOT_BOOKED` and the terminal close.
- ISIN change followed by a spin-off of the successor on a later day. Both on the same day write
  `REPLAY_ACTION_NOT_BOOKED` for the spin-off.
- Mean reversion: a position opened before an ISIN change is increased afterwards, keeps lifecycle and average price in
  the new basis and is closed completely.
- A pending exposure target is carried over an ISIN change and executed exactly once.
- An order decided before the action writes `REPLAY_ACTION_PENDING` and changes no units, also across a weekend; a
  refused sale of a checkpoint is repeated on the next day.
- Isolation: with a second client that holds the same successor, splits, tasks and holdings of that client are the same
  before and after preparation, cancellation and repetition of a run.
- An action changed or deleted between preparation and booking ends the run with `gt.simulation.run.action.changed`.
- An error after the legs of the first of two securities accounts leaves neither application nor legs nor event rows.
- Applying, reversing, running again and deleting the environment, with one main client and two environments:
  `applied_count` always is the number of main clients, and terms stay protected while an application exists.
- With an exhausted event limit the run still carries `REPLAY_SECURITY_ACTIONS_INCOMPLETE`.
- The second run gives the same bookings, connections, events and metrics; ids and time stamps may differ.
- `countConsistencyDefects` of holdings and cash finds nothing after the run. It does not test `split_price_factor`; the
  tests compare units, price factor and market value directly.
- An unapplied action before the opening date writes `REPLAY_ACTION_BEFORE_OPENING`; a spin-off recorded by hand in the
  opening ledger does not.

**Report on real data.** A read-only test class with the profile `prod` in the style of
`PeriodPerformanceStoredVsLiveReportTest`, started only on request, lists every recorded action: captured prices with
their days, all exchange rates, the fraction price, reason if unavailable, `history_basis`, `history_factor` and $g$,
value of one old unit before and after the action, and the difference in percent. It asserts nothing and serves to find
actions whose ratio or price is wrong before any run books them.

**Playwright.** `430-historical-replay.spec.ts` checks that the result lists the assumption
`REPLAY_SECURITY_ACTIONS_BOOKED`.

## 13. Stages

Each stage can ship on its own.

| Stage | Content | Accepted when |
|---|---|---|
| 1 Price basis | §3 | Runs without a split after a fill have the same figures as before. The split tests show no jump. |
| 2 Capture and notice | §4, the applied count and protection of §9, §10, the report on real data | The figures of a run are identical to stage 1, also with an additional reference security. The report has no unexplained difference. |
| 3 Spin-off | §5.1 to §5.3, §6.1, §6.3, §6.4, the spin-off parts of §7.2, §7.3 and §8 | The equity curve of the spin-off test has no artificial drop, and the test without look-ahead passes. |
| 4 ISIN change | §5.4, §5.5, §6.2, §7.1, §7.4 and the remaining parts of §7 and §8 | The tests with ended and continuing old security agree in equity. |
| 5 Merger | The merger parts of §5.4, §6.3, §7.4 and §8 | Every `REPLAY_ACTION_NOT_BOOKED` has a reason of §4.4. |

An action type whose stage is not delivered refuses no order, suppresses no expiry, switches no line and converts no
price. A held position writes `REPLAY_ACTION_DEFERRED`, and the run carries `REPLAY_SECURITY_ACTIONS_INCOMPLETE`.
`REPLAY_SECURITY_ACTIONS_BOOKED` is appended from stage 3 on. Stage 5 removes `REPLAY_ACTION_DEFERRED`.

The price basis comes first, because it changes the figures of existing environments with a later split and every other
stage builds on it. The spin-off follows, because it produces a wrong loss. An ended security is sold at its last close
today, which keeps the equity correct on the day and only changes what is held afterwards.
