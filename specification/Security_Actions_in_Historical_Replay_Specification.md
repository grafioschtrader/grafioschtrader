# Security Actions in the Historical Replay — Specification

**Code baseline:** backend 0.41.0, highest Flyway script `V0_41_1__instrument_defect_cause.sql` (unreleased), highest
test migration `V32__instrument_defect_cause.sql`.

## 1. Goal

The historical replay of a simulation environment (`AlgoHistoricalReplayService`) carries out recorded mergers on their
action date, for every position the environment holds at that time, as it does with ISIN changes and spin-offs. The user
applies nothing by hand, and a repeated run gives the same result.

A replay treats the old security of a merger as an instrument that ends: it is sold at the last close, without the cash
part and without shares of the successor. Without any close the position stays open. The run reports this in its event
log (§10.1) and marks its result as incomplete (§10.2), but changes no booking. Mergers dated on or before the opening
date are different: they are part of the opening ledger, which `SimulationTenantService.copyTransactionsUpToDate` copies
from the main client.

## 2. Decisions

| # | Decision | Choice |
|---|---|---|
| 1 | Who applies the action | The run, without a question. It books every securities account; there is no choice to skip one and no withheld tax. |
| 2 | Which actions | All recorded actions with opening date < action date ≤ end date, whether or not the main client has applied them. |
| 3 | When | At the start of the action date, before every other booking of that day (§5.1). |
| 4 | Frozen inputs | The run books the terms, prices and exchange rates captured with it (§4). An action recorded meanwhile has no effect. An action changed or deleted before its booking ends the run (§4.5). |
| 5 | Bookings | The same legs as in a real client, built by the same classes. No commission, no tax estimate, no trade for fee tiers or custody credits. |
| 6 | Bookable or not | Decided once, at capture, for the whole action and all accounts (§4.4). An action that is not bookable changes nothing in the run, and the run says so (§10). |
| 7 | Shared data | A run changes no split, quote, action or booking outside its environment. |
| 8 | Prices of later days | No decision uses a price of a later day. Until the successor of a merger has a close, the strategies pause, as after a spin-off (§5.3). |
| 9 | Strategy after a merger | The successor is another company. It inherits no weight and is held like every position outside the strategy: valued, with dividends, never traded by the rebalancing. A successor that the strategy names itself takes part as usual. |
| 10 | Signals across a merger | Nothing is converted; the old series ends (§7.1). |
| 11 | Round trips | A merger closes the trade (§8). |
| 12 | Orders across the action date | An order decided before the action and filled on or after it is refused and decided anew (§5.2). |
| 13 | Leveraged, inverse, CFD and Forex instruments | An action that involves one is not booked. The replay sells such positions after the opening and does not trade them (`Security.simulationTradingExcluded`). |
| 14 | Applied count | `applied_count` counts main clients only; a run does not change it (§9). |
| 15 | Database | No new table or column. `algo_event_log.event_type` and `algo_simulation_result.conventions` hold the new keys. |

## 3. What the replay provides

### 3.1 Price basis

$S_X(d)$ is the product of the splits of security $X$ dated after day $d$ (`Securitysplit.calcSplitFatorForFromDate`),
in the code `ClosingPrices.splitFactorAfter`. A stored close times $S_X(d)$ is the price traded on day $d$. The
following sections build on these rules of the replay:

- `close`, `exactClose` and `volume` of `AlgoReplayMarketData` return the stored value.
  `AlgoHistoricalValuationService` values a position with units × `close` × `split_price_factor`.
- `tradedClose` is `close` × $S_X$ of the day. Every order is booked with it, because its units are those of the fill
  date.
- `history` and `signalHistory` return new quotes in the share basis of the requested day $T$: each stored price ×
  $S_X(T)$, volumes ÷ $S_X(T)$. The converted series is kept per security and factor.
- The splits come from the snapshot. Only a security that the snapshot does not contain takes them from the database.
- For days from the action date on, `history` and `signalHistory` also convert the quotes from before an ISIN change or
  a spin-off. The old security and the successor of an ISIN change return the same series.
- In the holdings a split sorts before a trade with the same time, so units booked on the split date are not split
  again.

### 3.2 Security actions

`ReplayAction.carriedOut()` names the types a run books; it is true for a bookable ISIN change or spin-off. The
following parts work for every type it names, unless the table says otherwise:

| Part | Behaviour |
|---|---|
| `AlgoReplaySecurityActionBooking` | One database transaction locks the environment and then the action, compares the action with the snapshot, writes the application and the legs and rebuilds the holdings. `bookIsinChange` and `bookSpinOff` build the legs. |
| `AlgoReplaySecurityActionService.process` | Runs at the start of `processTimelineDate`: distributions up to the day before, booking, `AlgoReplayState.carryOver`, one event row per securities account. |
| `buildSchedules` | Puts the dates of the actions on the timeline, also those that are no trading days. |
| `AlgoReplayInstrumentLine` | Names the valid security of an instrument over its ISIN changes (`current`) and the securities it replaced (`predecessors`). `ClosingPrices.current` gives the strategies access to it. A merger has no line. |
| `AlgoReplayState.isDelivered` | A sale of a delivered security that would leave less than one lot sells the complete position. |
| `AlgoReplayState.actionPending` | `AlgoReplayBooking.book` refuses an order of the old security with `REPLAY_ACTION_PENDING` when decision date < action date ≤ fill date. A checkpoint with such a refusal is due again on the next day. |
| `AlgoReplayState.decisionsPaused` | From the action date until the day before the last price date of the delivered securities `replayDay` calls neither exposure signals nor rebalancing nor mean reversion. |
| `AlgoReplayMarketData.deliver` | Values a delivered security at the price of its booking until its first close. `tradedClose` and `exactClose` return null for these days. |
| `AlgoReplayMarketData.awaitedFirstClose` | Keeps a child or the successor of an ISIN change untradable before its first close, in `isTradableOn` and in the search for a fill date. |
| `ClosingPrices.actionPriceFactor` | The factor $g$ of the spin-offs between two days, applied by `history`, `signalHistory` and `AlgoMeanReversionPositionService.reconcile`. An undetermined history basis is not converted; the first signal that reads such prices writes `REPLAY_ACTION_HISTORY_BASIS`. |
| `AlgoReplayMarketData.conversionPending` | Skips the signals of a parent while $g$ contains a price of a later day, also when the run does not hold it. |

## 4. Frozen inputs

### 4.1 Snapshot

`AlgoReplayPreparationService.captureInputs` freezes the recorded actions with the run. `Snapshot.actionsOrEmpty()`
returns them as `AlgoReplayInputs.ReplayAction`, ordered by date and on one date with the spin-off first:

| Component | Content |
|---|---|
| `fromFactor`, `toFactor`, `containedInUnits` | for an ISIN change the values of `SecurityActionTerms.of`, 1 : 1 without a ratio; for a merger the recorded ratio, null for a merger in cash only; for a spin-off null, the ratios are in `allotments` |
| `oldPrice`, `newPrice`, `newPriceDate` | the prices of §4.3 as traded on the action date |
| `allotments` | per child its currency, ratio, price and price date |
| `rates` | the exchange rates of §4.3, each with its currencies, its day and the currency pair |
| `historyConvertible` | false for a spin-off with an undetermined history basis |
| `unavailable` | null, or message key and arguments of the reason why the action cannot be booked (§4.4) |

### 4.2 Scope

`AlgoReplayActionInputs.scope` determines the securities that are captured in addition to those of the opening ledger,
the strategy and the standing orders:

- the old securities of ISIN changes that lead to one of them, whatever the date. A strategy may name only the
  successor, while on the opening date only the old security has prices;
- the successors and children of actions after the opening date, over at most `SecurityActionChain.MAX_STEPS` steps;
- the reference securities of exposure signals with their predecessors. They serve signals only and are never booked.

The snapshot holds the actions of these securities dated up to the end date. Those after the opening date are to be
booked. Those up to the opening date serve the conversion of older prices (§3.1) and the check of the opening ledger
(§10.1); they carry prices, but no rates to settlement accounts and no reason of §4.4 about the instruments.

`AlgoReplayState.securities` contains all of them except the reference securities, before the expiries are registered
and the income session is opened. The session takes its distributions only once, so a child is known to it from the
start; before the action the entitlement query finds no units of a child or successor. The strategy hierarchy, the
readiness check and `requireCouponRates` work on the original set.

### 4.3 Prices and exchange rates

The capture uses the price rules of the services that apply an action to a client:

| Action | Price | Rule |
|---|---|---|
| ISIN change | `oldPrice` | `SecurityActionService.findPairPrice` with `IsinChangePairPrice` |
| ISIN change | `newPrice` | `SecurityActionTerms.convertPrice(oldPrice)`; `newPriceDate` = date of the first close of the successor from the action date on, null when there is none up to the end date |
| Spin-off | `oldPrice` | close of the parent on the ex-date × $S$ (`SpinOffApplyService.buildPlan`) |
| Spin-off | price of a child | first valid close within 10 days from the ex-date × $S$ of the ex-date (`SpinOffApplyService.targetPlan`) |
| Merger | `newPrice` | first valid close of the successor within `MergerApplyService.PRICE_WINDOW_DAYS` × $S$ of the action date (`successorPrice`) |

An ISIN change needs no close of its successor. The successor is then valued at `newPrice` and is not tradable.

The rates are those of the apply services, one entry per currency of a settlement account. The settlement account of a
securities account comes from `SecurityActionSupport.preferredCashaccount`, the rate from
`SecurityActionSupport.exchangeRate`:

| Action | Conversion | Day of the rate |
|---|---|---|
| ISIN change | old security → settlement account | action date |
| Spin-off | child → parent | price date of the child |
| Spin-off | parent → settlement account, child → settlement account | ex-date |
| Merger | old → settlement account, successor → settlement account, successor → old | action date |

Quotes and exchange rates used for ordinary orders and valuations are read from the database during the run
(`AlgoReplayMarketData`). They are not part of this guarantee.

### 4.4 Actions that cannot be booked

The capture sets `unavailable` in these cases, with the first reason found. The decision holds for the whole run.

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

**Chain on one day.** `SpinOffApplyService.entitlement` and `SpinOffContext` read the units before the action date, so
the second step of a chain finds nothing on the same day. Two actions with the same old security on one date are
possible: the spin-off comes first, then the ISIN change or merger. A held second step is reported with the units the
first one delivered.

Actions are ordered by date. An action that cannot be booked does not change a later one; that one then concerns only
the units held in its own old security.

### 4.5 Changes between capture and booking

Preparation and worker run in separate transactions. Before booking, the worker reads the action with
`SecurityActionJpaRepository.findByIdForUpdate` and compares date, type, old security, successor, factors, cash amount,
fraction price and allotments with the snapshot (`AlgoReplaySecurityActionBooking.lockUnchanged`). The lock order is
environment first, action second, as in the apply services.

If the action is missing or differs, the run ends with the status of a failed run and the message
`gt.simulation.run.action.changed` with date and name of the old security. The user starts it again. The legs are built
from the locked entity, the amounts from the snapshot.

## 5. Order of a day

### 5.1 Action step

Mergers join the step of §3.2. Its order stays: distributions of the days before belong to the old security, then every
action of the date is booked (§6), then the state of the run is carried over (§8) and the event rows are written. The
legs are saved with `saveAll` and do not pass the check `transaction.time.notrading`; they keep the action date.

### 5.2 Orders across the action date

The refusal with `REPLAY_ACTION_PENDING` applies to the old security of a merger as well. The order is not moved to the
successor.

From the action date on, `AlgoReplayCalendar.isTradableOn` and the search for a fill date treat the old security of a
booked merger as ended, also when its `activeToDate` lies later, as they do for a replaced security of an ISIN change
(`AlgoReplayMarketData.isReplaced`).

### 5.3 Days without decisions

The first close of a merger successor can lie several days after the action date. The pause of §3.2 then applies until
the day before `newPriceDate`, and the event row names the day the decisions continue.

### 5.4 End of the instrument

A merger usually sets `activeToDate` of the old security to the action date, a fund merger sometimes to an earlier day.
`AlgoReplayState.registerExpiry` does not register the end of a security that has a bookable merger in the period, as
for an ISIN change; the action ends the position. Its action step then runs on the action date, not on the earlier end.
Between an earlier end and the action date the position is valued at its last close.

If the merger is not bookable, the end is registered with the `activeToDate` of the security. A security without an end
stays in the environment and runs on.

### 5.5 Dividends on the action date

A dividend of the old security with the ex-date on the action date is paid on the units of the day before
(`AlgoReplayDividendService.Session.entitlement`). The successor of a merger gets no entitlement for a dividend with the
ex-date on the action date, unlike that of an ISIN change (`Session.addEntitlement`): its shares did not exist before.

## 6. Bookings

### 6.1 Common rules

- The units come from the ledger of the environment (`source.transactions`) with `SpinOffApplyService.entitlement` and
  the splits of the snapshot: units at the end of the day before the action date, per securities account, in the share
  basis of the action date. Without holdings nothing is booked and no row is written; the old security still ends.
- `transactions.throwWhenTransactionLimitReached` is asked for all legs before the first is written. Reaching the limit
  ends the run, as for every other booking.
- The booking uses the database transaction of §3.2. Any error rolls it back and ends the run.
- A `SecurityActionApplication` of the environment is saved, the legs refer to it. The first pair is entered as
  `idTransactionSell` and `idTransactionBuy`.
- `simulationOpening` is false, `idAlgoStrategy` is null, and `algoFillId` is
  `<run>:A:<action>:<securities account>:<leg number>`.
- The legs are saved with `TransactionJpaRepository.saveAll`. For a merger with a successor, sale and
  purchase are then connected by `connectedIdTransaction` and saved again.
- The row of `AlgoReplaySecurityActionBooking` in the table of sanctioned bypasses in `backend/CLAUDE.md` names every
  type it books.

The run does not call `applySecurityAction` or `MergerApplyService.apply`. They depend on
the signed-in user, raise `applied_count` and schedule tasks.

### 6.2 Merger

`MergerLegs.amounts` and `book` with the cash part, the successor and the fraction. The bookings carry no role. A merger
in cash only has one leg.

Example of a merger: 100 old units, 10.00 cash per unit, ratio 2 : 1, successor close 80.00. Cash part 1,000.00,
purchase 50 × 80.00 = 4,000.00, sale 5,000.00 at 50.00 per unit. The cash account gains 1,000.00.

### 6.3 Valuation until the first close

The successor is delivered at its captured price (`AlgoReplayMarketData.deliver`), and `awaitedFirstClose` keeps it
untradable before `newPriceDate`. A quote of the successor from before the action date does not count as its close.

## 7. Strategies

### 7.1 Members and signals

After the merger the member of the old security behaves like that of any ended instrument. A merger converts nothing;
the old series ends, and a signal on it finds no close of the day.

### 7.2 Positions of a mean reversion strategy

The scope of the old security of a merger is not evaluated from the action date on.

The shares of the successor are unassigned units (`AlgoMeanReversionPositionService.assignmentResolved`). A mean
reversion strategy on the successor itself is blocked while they are held, with the reason it has today for such units.

### 7.3 Standing orders

An order on the old security ends with the action date. Later dates write the failure row of today.

## 8. State of the run

After the commit of the legs, `AlgoReplayState.carryOver` updates what is keyed by security:

| State | Merger |
|---|---|
| `accounts` | the successor gets the account of the old security (`inherit`), if it has none |
| `exposure` | pending targets of the old security are dropped |
| `exposureFills` | entry removed |
| `roundTrips` | the trade of the old security closes at the price `Amounts.saleQuote`; a trade of the successor opens at its price without a strategy; the sale of the fraction reduces it |

Within one currency the sum of all results is the same as with a sale and purchase. With several currencies each trade
is measured in the currency of its instrument.

The decision snapshot of the action date is taken after the action step, so equity, checkpoints and signals see the new
position. A merger changes the equity of the day only by the price movement of the day, the difference between fraction
price and close, and the cash part compared with the last price of the old security.

## 9. Applications, reset and deletion

**Reset.** `restoreOpeningState` already removes everything a run creates: `clearGeneratedTransactionReferences`,
`deleteSecurityActionApplications` and `deleteGeneratedTransactions`. Applications of the opening stay, because opening
bookings refer to them. An action has at most one application per client (`uq_saa_action_tenant`); the two groups cannot
collide, since one is dated up to the opening date and the other after it.

**Applied count and protection.** `applied_count` counts the active applications of main clients
(`SecurityActionSupport.isMainClient`). The application a run writes therefore leaves it unchanged, and reversing it by
hand inside the environment does not lower it. Deleting an action or correcting its terms is refused while any client or
environment has an active application, with `gt.security.action.has.simulations` when only environments have one. An
application written by a run protects the action in the same way, until the environment is deleted or run again.

Applying or reversing an action by hand inside an environment stays possible and is removed by the next run.

## 10. What the user sees

### 10.1 Event log

A booked merger writes one row per securities account of the type `AlgoEventType.SECURITY_ACTION` on the old security,
with the rationale `REPLAY_ACTION_MERGER`: units, `Amounts.saleQuote` as price, change of the cash account as amount.
`details` lists what was received in the form of the other two types (`AlgoReplaySecurityActionService.replacedBy`,
`received`), for example `50.5 Successor (2:1), fraction 0.5 at 41.00`, and the day the decisions continue (§5.3).

`AlgoReplaySecurityActionService` writes these rows of the type `UNAVAILABLE`, each on the old security with the units
held:

| Rationale | When |
|---|---|
| `REPLAY_ACTION_NOT_BOOKED` | the action is unavailable (§4.4) and the old security is held on the earlier of its end and the action date; `details` holds the message in the language of the run |
| `REPLAY_ACTION_DEFERRED` | the same for an action that could be booked, as long as the run does not carry out mergers (§13) |
| `REPLAY_ACTION_BEFORE_OPENING` | on the opening date, when the opening ledger seems to lack an action up to that date |

The last row is a hint. A spin-off that the user recorded by hand is recognised by a purchase of each child within ten
days of the ex-date that matches the ratio within one unit; one recorded in another way is reported as well.

### 10.2 Assumptions

| Key in `conventions` | When |
|---|---|
| `REPLAY_SECURITY_ACTIONS_BOOKED` | every run, also one without an action in its period; its text names ISIN changes and spin-offs and has to name mergers as well |
| `REPLAY_SECURITY_ACTIONS_INCOMPLETE` | additionally, when `AlgoReplayState.securityActionsIncomplete` is set; appended by `AlgoReplayResultService.finish` |

The rows about unavailable, deferred and missing actions and `REPLAY_ACTION_HISTORY_BASIS` set the flag. The rows of the
event log are no source for it, because `write` leaves rows out when the event limit is reached.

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

- `AlgoReplayRoundTripsTest`: the merger of §6.2 with a fraction.

**Against the test database** (extends `AlgoHistoricalReplayIntegrationTest`)

- **No look-ahead:** two runs whose prices of the merger successor differ only from the first close on have the same
  orders and signals up to the day before. A run that ends before the first close does not book the merger.
- Merger with cash and shares, merger in cash only, merger of an old security that keeps quotes, and a merger without a
  price of the successor: the last one writes `REPLAY_ACTION_NOT_BOOKED` and the terminal close.
- An order on the old security decided before the action writes `REPLAY_ACTION_PENDING` and changes no units, also
  across a weekend.
- Isolation: splits, tasks and the bookings and holdings of a client that holds the same successor are the same before
  and after a run.
- A merger changed or deleted between preparation and booking ends the run with `gt.simulation.run.action.changed`.
- An error after the legs of the first of two securities accounts leaves neither application nor legs nor event rows
  (`AlgoReplayActionRollbackTest`, which commits its fixture).
- With one main client and two environments that book an action by a run, `applied_count` stays the number of main
  clients that applied it; the terms stay protected while an application exists, also after one is reversed by hand.
- The second run gives the same bookings, connections, events and metrics; ids and time stamps may differ.
- `countConsistencyDefects` of holdings and cash finds nothing after the run. It does not test `split_price_factor`; the
  tests compare units, price factor and market value directly.

**Report on real data.** `AlgoReplayActionInputsReportTest` lists every recorded action of a real database as a run
freezes it, with the value of one old unit before and after the action and the difference in percent. It asserts nothing
and is started only on request. Its output is read before a further type of action is booked: a large difference points
to a wrong ratio or price, which is corrected in the recorded action first.

## 13. Acceptance

Every `REPLAY_ACTION_NOT_BOOKED` of a merger has a reason of §4.4, and the report on real data has no unexplained
difference for a merger.

As long as mergers are not carried out, they refuse no order and suppress no expiry. A held position writes
`REPLAY_ACTION_DEFERRED`, and the run carries `REPLAY_SECURITY_ACTIONS_INCOMPLETE`. The delivery removes
`REPLAY_ACTION_DEFERRED`.
