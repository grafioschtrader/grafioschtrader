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

## 2. Decisions

| # | Decision | Choice |
|---|---|---|
| 1 | Who applies the action | The run, without a question. It books every securities account; there is no choice to skip one and no withheld tax. |
| 2 | Which actions | All recorded actions with opening date < action date ≤ end date, whether or not the main client has applied them. |
| 3 | When | At the start of the action date, before every other booking of that day (§4). |
| 4 | Frozen inputs | Terms and prices are captured with the run (§3). An action recorded while a run waits or works does not change it. |
| 5 | Bookings | The same legs as in a real client, built by the same classes. No commission, no tax estimate, no trade for fee tiers or custody credits. |
| 6 | All or nothing | An action is booked for all accounts or not at all. When it cannot be booked, the run continues as today and says so (§9). |
| 7 | Strategy after an ISIN change | Old and new security are one instrument for the strategy, in both directions (§6.1). |
| 8 | Strategy after a merger or spin-off | Successor and children are other companies. They inherit no weight and are held like every position outside the strategy: valued, with dividends, never traded by the rebalancing. A successor or child that the strategy names itself takes part as usual. |
| 9 | Signals across an action | Prices before the action are converted to the basis after it, only for days from the action date on (§6.2). |
| 10 | Round trips | An ISIN change continues the trade. A spin-off splits it. A merger closes it (§7). |
| 11 | Orders around the action date | The old or parent security is not filled on the action date (§4.2). |
| 12 | Leveraged, inverse, CFD and Forex instruments | Never booked. The replay sells them after the opening and does not trade them (`Security.simulationTradingExcluded`). |
| 13 | Database | No new table or column. `algo_event_log.event_type` and `conventions` hold the new keys. |

## 3. Frozen inputs

### 3.1 Snapshot

`AlgoReplayInputs.SNAPSHOT_VERSION` becomes 7. `Snapshot` gets `List<ReplayAction> actions`, with an accessor
`actionsOrEmpty()` for older snapshots:

```java
/** One recorded security action as a run books it. Prices are as traded on the action date. */
public record ReplayAction(Integer id, SecurityActionType type, LocalDate date, Integer idOld, Integer idNew,
    int fromFactor, int toFactor, boolean containedInUnits, Double fractionPrice, Double cashAmount, Double oldPrice,
    Double newPrice, LocalDate newPriceDate, List<ReplayAllotment> allotments, String unavailable) {
}

public record ReplayAllotment(Integer idSecurity, int fromFactor, int toFactor, Double price, LocalDate priceDate,
    double fxToParent) {
}
```

`unavailable` is the message key of the reason why the action cannot be booked, null when everything is present.

### 3.2 Capture

A new service `AlgoReplayActionInputs` is called by `AlgoReplayPreparationService.initializeRun` before
`AlgoReplayInputs.capture`:

1. Start with the securities of `replaySecurities`: opening ledger, strategy, standing orders.
2. Add the old securities of ISIN changes that lead to a security of the set, repeatedly. A strategy may name only the
   successor, while on the opening date only the old security has prices.
3. Follow the actions of the period forward: an action whose old security is in the set adds its successor and its
   children. Repeat until nothing is added, at most `SecurityActionChain.MAX_STEPS` times.
4. Pass the extended set to `AlgoReplayInputs.capture`. Splits, dividends, instrument data and leverage factors of
   successors and children are thereby frozen like those of every other instrument.

The strategy hierarchy, the readiness check and `requireCouponRates` keep working on the original set.

Actions are ordered by date. On the same date an action that delivers the old security of another one comes first
(`SecurityActionChain.leadsTo`).

### 3.3 Prices

The capture uses the price rules of the real application. They are extracted where they are private today, so there is
one implementation of each rule:

| Action | Price | Rule |
|---|---|---|
| ISIN change | `oldPrice` | `SecurityActionService.findPairPrice` with `IsinChangePairPrice` |
| ISIN change | `newPrice` | `SecurityActionTerms.convertPrice(oldPrice)`, `newPriceDate` = date of the first close of the successor from the action date on |
| Spin-off | `oldPrice` | close of the parent on the ex-date × later splits (`SpinOffApplyService.buildPlan`) |
| Spin-off | price of a child | first close within 10 days from the ex-date (`SpinOffApplyService.targetPlan`) |
| Merger | `newPrice` | first close of the successor within `MergerApplyService.PRICE_WINDOW_DAYS` (`firstValidClose`) |

A missing price sets `unavailable`. The first close of a child or successor can lie a few days after the action date.
The run uses it from the action date on, as the real application does; it is the only price a run knows in advance, and
it moves no decision, because the security cannot be traded before that close (§5.4).

`SecurityActionService.removeRedundantSuccessorSplits` deletes a split of the successor that only repeats the ratio of
the ISIN change. It runs when the first client applies the action. The capture calls it for each captured ISIN change as
well; without it a run of an action nobody has applied would convert the units twice, because the holdings are built
from the stored splits.

## 4. Order of a day

### 4.1 Action step

`buildSchedules` adds the action dates to the timeline, also those that are no trading days. A new service
`AlgoReplaySecurityActionService` is called at the start of `processTimelineDate`, before the standing orders:

1. `state.dividends.processThrough(date.minusDays(1))`, when earlier days are still open. Entitlements before the action
   belong to the old security.
2. Book each action of the date (§5).
3. Carry the state of the run over to the new security (§7).

The remaining steps of the day are unchanged. Income of the action date is processed afterwards: the entitlement query
counts the units before the ex-date, so a dividend of the old security with this ex-date is still found. A dividend of
the successor of an ISIN change with the ex-date on the action date is assigned to the converted units, unless the old
security has a dividend on the same date.

The run log counts the step as `Step.INCOME`.

### 4.2 Orders of the day before

A decision of the last trading day before the action books its fill immediately, dated on the action date and at the
same time of day as the legs (`FILL_HOUR` is 0). Such a fill would stand before the legs and change the entitled units.

`AlgoReplayBooking.book` therefore refuses a fill of the old or parent security on the date of a captured action with
the new reason `REPLAY_ACTION_PENDING`, added to `REPLAY_REFUSALS`. An action marked `unavailable` refuses nothing. For
the old security of an ISIN change or merger that is booked, later fill dates are refused too; the order is not moved to
the successor. The strategies decide anew on the action date: the initial purchase and the follow-up days of a
checkpoint retry by themselves, exposure signals keep their pending target, mean reversion evaluates every day.

A security standing order on the action date runs after the action step and is not affected.

### 4.3 End of the instrument

An ISIN change or merger usually sets `activeToDate` of the old security to the action date, a fund merger sometimes to
an earlier day. `AlgoReplayState.registerExpiry` does not register the end of a security that has a bookable ISIN change
or merger in the period; the action ends the position. If booking fails, the end is registered with the action date,
and the terminal close of today follows.

An end date before the action therefore no longer sells the position. Between the two dates it is valued at its last
close.

## 5. Bookings

### 5.1 Common rules

- The holdings are read from the ledger of the environment (`source.transactions`) with
  `SpinOffApplyService.entitlement` and the splits of the snapshot: units at the end of the day before the action date,
  per securities account. Without holdings the action step does nothing and writes no row.
- `transactions.throwWhenTransactionLimitReached` is asked for all legs before the first is written. Reaching the limit
  ends the run, as for every other booking.
- One database transaction covers the application, all legs and the rebuild of the holdings.
- A `SecurityActionApplication` of the environment is saved, the legs refer to it. `applied_count` of the shared action
  stays unchanged, like for the copied application of an opening.
- The legs are dated at the start of the action date, `simulationOpening` is false, `idAlgoStrategy` is null, and
  `algoFillId` is `<run>:A:<action>:<securities account>:<leg number>`.
- The cash account comes from `SecurityActionSupport.preferredCashaccount`, exchange rates from
  `SecurityActionSupport.exchangeRate`. A missing rate makes the action unbookable.
- The legs are saved with `TransactionJpaRepository.saveAll`, as the real application does. Afterwards
  `createSecurityHoldingsEntireByTenant` and `createCashaccountBalanceEntireByTenant` rebuild the holdings of the
  environment. The task `REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT` is not used, because the next step of the same day reads
  the holdings.

### 5.2 ISIN change

The pair and the sale of the fraction come from a new class `IsinChangeLegs`, extracted from
`SecurityActionService.createPair` and `sellFraction` in the shape of `MergerLegs` and `SpinOffLegs`. Both callers use
it. A later change to these bookings, such as a role that marks them as a transfer of the cost basis, then applies to
the replay without further work.

With $N$ old units and the terms of the action:

- sale of $N$ units at `oldPrice`, purchase of `convertUnits(N)` at `newPrice`, both with the same amount;
- with a fraction price, sale of `fractionToSettle(units, fractionPrice)` at that price.

Example: 105 units, ratio 10 : 1, close 4.00, fraction price 41.00. Sale 105 × 4.00 = 420.00, purchase
10.5 × 40.00 = 420.00, fraction 0.5 × 41.00 = 20.50 credited. 10 units remain.

### 5.3 Spin-off and merger

`SpinOffLegs.amounts` and `book` with the decision to book every account and without withheld tax; the legs carry their
roles, so the reports split the cost with the allotments of the action. Fractions of a child stay in the position, as in
the real application.

`MergerLegs.amounts` and `book` with the cash part, the successor and the fraction. The bookings carry no role.

Example of a spin-off: 100 parent units, close 75.00, ratio 3 : 1, child close 75.00. Theoretical close 100.00. Sale
100 × 100.00 = 10,000.00, repurchase 7,500.00, child 33.3333 units for 2,500.00. The cash account does not change.

Example of a merger: 100 old units, 10.00 cash per unit, ratio 2 : 1, successor close 80.00. Cash part 1,000.00,
purchase 50 × 80.00 = 4,000.00, sale 5,000.00 at 50.00 per unit. The cash account gains 1,000.00.

### 5.4 Valuation until the first close

`AlgoReplayMarketData.close` returns null for a security without a close up to the requested day, and a day with such a
position counts as not priced. For a security delivered by a booked action it returns the frozen price from the action
date until the first close, converted to the stored basis: $p / S(A)$, where $S(A)$ is the product of the splits after
the action date $A$ (`Securitysplit.calcSplitFatorForFromDate`).

This price serves the valuation only. `AlgoReplayCalendar.isTradableOn` and the search for a fill date treat the
security as not tradable before `newPriceDate` or `priceDate`.

`AlgoHistoricalValuationService.valueSeries` needs every held instrument in `state.securities`. The action step calls
`state.includeSecurity` for successors and children.

## 6. Strategies

### 6.1 One instrument across an ISIN change

A new class `AlgoReplayInstrumentLine` is built from the captured ISIN changes and answers which security of a line is
valid on a day:

- on the action date and later the new security, before it the old one;
- over several changes accordingly;
- an action that cannot be booked, or that failed in this run, does not switch.

An ISIN change dated on or before the opening date counts as carried out unless the opening ledger still holds the old
security. In that case the line stays with the old security for the whole run, and §9 reports it.

The hierarchy in the database is not changed. The switch happens where the replay already replaces the members of a
class by detached copies: `ClosingPrices` gets

```java
/** The security of the same instrument that is held and traded on the given day; the argument itself by default. */
default Security current(Security security, LocalDate date) { return security; }
```

and the callers of `AlgoReplayAllocation.securities` pass the result through it with their valuation date:
`AlgoRebalancingService.loadBuckets` and `exposureTargets`, `AlgoMeanReversionScopeEvaluator` and
`AlgoMeanReversionFillBudgetService`. Live monitoring keeps the default and does not change.
The old security of a merger has no line; after the merger its member behaves like that of any ended instrument.

- If a class names both securities of a line, their weights and explicit limits are added and the class has one member
  less. The merged member keeps the id of the first one.
- If two classes name the same line, the rules for one instrument in two classes apply. The readiness check sees two
  different instruments, so `AlgoReplayPreparationService.prepare` repeats the check
  `algo.readiness.security.ambiguous` on the lines, blocking under the same conditions as there.
- Mean reversion compares the watchlist and the scope of a strategy with the security the hierarchy names, and holdings
  and prices with the current one. `Context.security` carries the current security.
- `exposureTargets` and the state of the exposure signals are keyed by the current security. The action step renames
  the keys (§7).

### 6.2 Prices for signals

Two read paths serve signals: `AlgoReplayMarketData.history` for mean reversion and `signalHistory` for exposure
signals. Both return a converted series when an action lies between an observation $t$ and the requested day:
$t < A \le$ requested day. Before the action date a decision sees the prices as they were.

| Action | Series before $A$ | Factor on open, high, low, close |
|---|---|---|
| ISIN change A → B | closes of A | $S_A(A) \cdot u / S_B(A)$ with $u$ = `convertPrice(1)` |
| Spin-off | closes of the parent | $g = P / (P + \sum_k r_k Z_k f_k)$ |

$P$ is the parent close on the ex-date, $r_k$ the units of child $k$ per parent unit, $Z_k$ its price and $f_k$ its rate
to the parent currency; the denominator is `SpinOffLegs.theoreticalParentClose`. The factors of several actions are
multiplied. Volumes are divided by the factor of an ISIN change and unchanged for a spin-off. From the action date on
the factor is 1, so the last close, which is the decision price, always is the stored one.

For GE Aerospace $g$ is 70.20 / 90.23 = 0.778 in 2023 and 136.47 / 170.90 = 0.799 in 2024. The closes of 2022 are
multiplied by 0.778 × 0.799 = 0.621 when a signal looks back from May 2024.

`history` also answers `close`, `exactClose` and `volume`. These keep reading the raw list. The converted lists are
cached per security and number of passed actions, so that a day without an action costs one map access.

A reference security of an exposure signal is converted and switched in the same way. A merger converts nothing; the old
series ends.

### 6.3 Positions of a mean reversion strategy

`AlgoMeanReversionPositionService.reconcile` derives a position from the fills of one strategy and one security. The
legs of an action belong to no strategy, so the method receives the line of the security and reads the fills of all its
members:

- a fill on an earlier member counts with units × conversion of the change and price ÷ conversion, in addition to the
  splits of its own security up to the action date;
- a fill before a spin-off keeps its units, its price is multiplied by $g$;
- the lifecycle therefore continues with its first fill, average price, tranches and cooldowns.

`assignmentResolved` counts the unassigned units over the whole line and leaves out the pair of the ISIN change; the
legs of a spin-off on the parent cancel out by themselves.

The sale of a fraction reduces the position. It is assigned to the strategy that holds the units of the account, to the
one with the most units if there are several. This is the one booking of an action with `idAlgoStrategy`.

The shares of a child are unassigned units. A mean reversion strategy on the child itself is blocked while they are
held, with the reason it has today for unassigned units.

### 6.4 Standing orders

| Order on | Behaviour |
|---|---|
| Old security of an ISIN change | From the action date on it buys or sells the successor. A fixed number of units is converted with the terms, an amount stays. |
| Successor of an ISIN change | Before the action date it trades the old security, with converted units. |
| Old security of a merger | Ends with the action date. Later dates write the failure row of today. |
| Parent of a spin-off | Unchanged. |

`scheduleSecurities` asks the line for the security of each date, so the exchange calendar of the right security
decides. `exposureSignals.requireNoStandingOrders` compares lines instead of single securities.

## 7. State of the run

After booking, `AlgoReplayState.carryOver(action)` updates what is keyed by security:

| State | ISIN change | Spin-off | Merger |
|---|---|---|---|
| `accounts.established` | successor gets the account of the old security | child gets the account of the parent, if it has none | successor as child |
| priority accounts | taken over, unless the successor has its own | – | – |
| `exposure` leaves, limits, pending, `exposureFills` | renamed | – | pending targets of the old security are dropped |
| `terminalSchedule` | successor registered | children registered | successor registered |
| `roundTrips` | see below | see below | see below |

`AlgoReplayRoundTrips` collects units and proceeds per strategy and security until the units are zero:

- **ISIN change:** units and proceeds move to the successor, units converted. Nothing closes. The fraction is an
  ordinary sale of the successor.
- **Spin-off:** the value of the child shares is added to the proceeds of the parent, and a trade of the child opens at
  the same value. Several strategies on the parent share it by units. The trade of the child belongs to no strategy.
- **Merger:** the trade of the old security closes at the sale price $q$ of `MergerLegs`. A trade of the successor opens
  at its price without a strategy.

The sum of all results is the same as with a sale and purchase; the number of trades is not inflated by an ISIN change.

The decision snapshot of the action date is taken after the action step, so equity, checkpoints and signals see the new
position. An action changes the equity of the day only by the price movement of the day, the difference between fraction
price and close, and the cash part compared with the last price of the old security.

## 8. Reset and deletion

`restoreOpeningState` already removes everything a run creates: `clearGeneratedTransactionReferences`,
`deleteSecurityActionApplications` and `deleteGeneratedTransactions`. Applications of the opening stay, because opening
bookings refer to them. An action has at most one application per client (`uq_saa_action_tenant`); the two groups cannot
collide, since one is dated up to the opening date and the other after it.

`SecurityActionService.deleteSecurityAction` refuses an action with an active application, and those of a run count as
well. As `applied_count` leaves them out, an administrator would see zero applications and a refusal. When only
simulation environments hold an application, the refusal therefore uses the new key
`gt.security.action.has.simulations` with the number of environments. Deleting these environments releases the action.

Applying or reversing an action by hand inside an environment stays possible and is removed by the next run, as today.

## 9. What the user sees

### 9.1 Event log

`AlgoEventType` gets `SECURITY_ACTION`, also in `frontend/src/app/algo/model/simulation.run.ts`. One row per securities
account and action, on the old or parent security: units, `oldPrice` as price, the change of the cash account as amount.
`details` lists what was received, for example `10.5 GE AEROSPACE (10:1), fraction 0.5 at 41.00`.

| Rationale | Event type | When |
|---|---|---|
| `REPLAY_ACTION_ISIN_CHANGE`, `REPLAY_ACTION_SPIN_OFF`, `REPLAY_ACTION_MERGER` | `SECURITY_ACTION` | booked |
| `REPLAY_ACTION_NOT_BOOKED` | `UNAVAILABLE` | price or exchange rate missing; `details` holds the resolved message |
| `REPLAY_ACTION_BEFORE_OPENING` | `UNAVAILABLE`, on the opening date | the opening ledger holds the old or parent security, although an action up to the opening date would have converted it; the main client had not applied it when the environment was created |
| `REPLAY_ACTION_PENDING` | `UNAVAILABLE` | order refused by §4.2 |

An opening position is checked for the third row with `SecurityActionService.affectsTenant` and the applications of the
environment. For an ISIN change copied without its application, holding no units of the old security counts as carried
out. For a spin-off without roles in the opening ledger, purchases of the child that match the ratio count as carried
out (`SpinOffApplyService.manuallyRecordedTarget`).

### 9.2 Assumptions

`AlgoHistoricalReplayService.CONVENTIONS` gets `REPLAY_SECURITY_ACTIONS_BOOKED`. A run with at least one row
`REPLAY_ACTION_NOT_BOOKED` or `REPLAY_ACTION_BEFORE_OPENING` additionally gets `REPLAY_SECURITY_ACTIONS_INCOMPLETE`,
written by `AlgoReplayResultService.finish`. The comparison of environments shows both without a change, and a run
without either key is recognizable as calculated before this feature.

All keys are application keys, in `message/messages.properties` and `messages_de.properties` of
`grafioschtrader-common`.

## 10. Limits

- Reports, holdings and performance of the environment read ordinary bookings and need no change. The cost basis after
  an ISIN change restarts at the market price as long as the real application does the same.
- The benchmark of `ReplayBenchmarkService` is a price series and is not converted.
- Withheld tax and the tax estimate of a run do not cover security actions.
- An environment keeps the opening ledger of the day it was created. An action up to the opening date that is applied in
  the main client afterwards does not reach it; the environment has to be created again.
- A captured price is a stored close. An error in the price history of the action date affects the run as it affects
  the real application.

## 11. Tests

**Calculation, without database**

- `AlgoReplayInstrumentLineTest`: line of three securities, day before, on and after each action; an unbookable action
  does not switch; a security outside every line returns itself.
- `AlgoReplayMarketDataTest`: the factor of an ISIN change 10 : 1 with a later split of the successor, and with the
  event split already contained in the closes of the old security; the two spin-offs of §1 with 0.778, 0.799 and 0.621;
  raw prices for a requested day before the action date; the last close is never converted; the frozen price until the
  first close.
- `AlgoReplayRoundTripsTest`: purchase 1,000, ISIN change, sale 1,200 is one trade with 200. The spin-off of §5.3 with a
  parent bought for 9,000: parent sold for 7,500 and child for 2,500 give two trades with the sum 1,000. The merger of
  §5.3.
- `AlgoReplayAllocationTest`: old and new security in one class with 30 and 20 percent become one member with 50.
- `IsinChangeLegsTest`: the example of §5.2 and the case without fraction price.

**Against the test database** (extends `AlgoHistoricalReplayIntegrationTest`)

- ISIN change with ended old security: no `TERMINAL_CLOSE`, units and cash as in §5.2, equity of the action date equals
  the converted position. The same with an end date five days before the action.
- ISIN change with a strategy that names only the successor: the initial purchase buys the old security, the checkpoint
  after the change trades the successor.
- Spin-off with the first close of the child one day later: every day is priced, and the equity curve has no drop beyond
  the price movement. An exposure signal on a moving average does not change its regime through the action.
- Merger with cash and shares, merger in cash only, and a merger without a price of the successor: the last one writes
  `REPLAY_ACTION_NOT_BOOKED` and the terminal close.
- ISIN change followed by a spin-off of the successor in one run.
- Mean reversion: a position opened before an ISIN change keeps lifecycle and average price in the new basis and is
  closed completely afterwards.
- An order decided on the day before writes `REPLAY_ACTION_PENDING` and changes no units.
- Dividends of old and new security with the ex-date on the action date are paid once.
- The second run gives the same transactions, events and metrics. `applied_count` is unchanged.
- The transaction limit reached inside an action leaves no leg of it.
- `countConsistencyDefects` of holdings and cash finds nothing after the run.
- An unapplied action before the opening date writes `REPLAY_ACTION_BEFORE_OPENING`.

**Report on real data.** A read-only test class with the profile `prod` in the style of the existing comparison reports
lists every recorded action: captured prices, reason if unavailable, value of one old unit before and after the action,
and the difference in percent. It asserts nothing and serves to find actions whose ratio or price is wrong before any
run books them.

**Playwright.** `430-historical-replay.spec.ts` checks that the result lists the assumption
`REPLAY_SECURITY_ACTIONS_BOOKED`.

## 12. Stages

Each stage can ship on its own.

| Stage | Content | Accepted when |
|---|---|---|
| 1 Capture and notice | §3 without the deletion of repeated splits, §9, the report on real data. Nothing is booked; every action on a held security writes `REPLAY_ACTION_NOT_BOOKED`, and the run carries `REPLAY_SECURITY_ACTIONS_INCOMPLETE` instead of `REPLAY_SECURITY_ACTIONS_BOOKED`. | The figures of a run are identical to before. The report has no unexplained difference. |
| 2 Spin-off | §4.1, §4.2, §5.1, §5.3, §5.4, §8, the spin-off parts of §6.2, §6.3 and §7. | The equity curve of the spin-off test has no artificial drop. |
| 3 ISIN change | The deletion of repeated splits in §3.3, §4.3, §5.2, §6.1, §6.4 and the remaining parts of §6 and §7. | The tests with ended and continuing old security agree in equity. |
| 4 Merger | The merger parts of §4.3, §5.3, §6.4 and §7. | No action type writes `REPLAY_ACTION_NOT_BOOKED` without a missing price or rate. |

The spin-off comes first, because it is the case that produces a wrong loss. An ended security is sold at its last close
today, which keeps the equity correct on the day and only changes what is held afterwards.
