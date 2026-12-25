# Security Actions in the Historical Replay — Specification

**Code baseline:** backend 0.41.0, highest Flyway script `V0_41_1__instrument_defect_cause.sql` (unreleased), highest
test migration `V32__instrument_defect_cause.sql`.

## 1. Goal

The historical replay of a simulation environment (`AlgoHistoricalReplayService`) carries out recorded ISIN changes and
mergers on their action date, for every position the environment holds at that time, as it does with spin-offs. The user
applies nothing by hand, and a repeated run gives the same result.

A replay knows splits, dividends, spin-offs and the end of an instrument, but books no ISIN change and no merger:

| Action | Present result of a run that holds the security |
|---|---|
| ISIN change, old security ends | The position is sold at the last close (`TERMINAL_CLOSE`). The successor is bought only if the strategy names it and a checkpoint asks for it. |
| ISIN change, old security keeps its quotes | The run continues with the old security. The ratio of the change is ignored. |
| Merger | As an instrument that ends: sale at the last close, no cash part, no shares of the successor. Without any close the position stays open. |

The run reports each of these cases in its event log (§10.1) and marks its result as incomplete (§10.2), but changes no
booking. Actions dated on or before the opening date are different: they are part of the opening ledger, which
`SimulationTenantService.copyTransactionsUpToDate` copies from the main client.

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
| 8 | Prices of later days | No decision uses a price of a later day. Until every new security of a spin-off or merger has a close, the strategies pause (§5.3). |
| 9 | Strategy after an ISIN change | Old and new security are one instrument for the strategy, in both directions (§7.1). |
| 10 | Strategy after a merger or spin-off | Successor and children are other companies. They inherit no weight and are held like every position outside the strategy: valued, with dividends, never traded by the rebalancing. A successor or child that the strategy names itself takes part as usual. |
| 11 | Signals across an action | Prices before the action are converted to the basis after it, only for days from the action date on (§7.2). |
| 12 | Round trips | An ISIN change continues the trade. A spin-off splits it. A merger closes it (§8). |
| 13 | Orders across the action date | An order decided before the action and filled on or after it is refused and decided anew (§5.2). |
| 14 | Leveraged, inverse, CFD and Forex instruments | An action that involves one is not booked. The replay sells such positions after the opening and does not trade them (`Security.simulationTradingExcluded`). |
| 15 | Applied count | `applied_count` counts main clients only; a run does not change it (§9). |
| 16 | Database | No new table or column. `algo_event_log.event_type` and `algo_simulation_result.conventions` hold the new keys. |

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
- In the holdings a split sorts before a trade with the same time, so units booked on the split date are not split
  again.

### 3.2 Security actions

`ReplayAction.carriedOut()` names the types a run books; it is true for a bookable spin-off. The following parts work
for every type it names, unless the table says otherwise:

| Part | Behaviour |
|---|---|
| `AlgoReplaySecurityActionBooking` | One database transaction locks the environment and then the action, compares the action with the snapshot, writes the application and the legs and rebuilds the holdings. `bookSpinOff` builds the legs of a spin-off. |
| `AlgoReplaySecurityActionService.process` | Runs at the start of `processTimelineDate`: distributions up to the day before, booking, `AlgoReplayState.carryOver`, one event row per securities account. |
| `buildSchedules` | Puts the dates of the actions on the timeline, also those that are no trading days. |
| `AlgoReplayState.actionPending` | `AlgoReplayBooking.book` refuses an order of the old security with `REPLAY_ACTION_PENDING` when decision date < action date ≤ fill date. A checkpoint with such a refusal is due again on the next day. |
| `AlgoReplayState.decisionsPaused` | From the action date until the day before the last price date of the delivered securities `replayDay` calls neither exposure signals nor rebalancing nor mean reversion. |
| `AlgoReplayMarketData.deliver` | Values a delivered security at the price of its booking until its first close. `tradedClose` and `exactClose` return null for these days. |
| `AlgoReplayMarketData.awaitedFirstClose` | Keeps a target in `allotments` untradable before its first close, in `isTradableOn` and in the search for a fill date. |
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
booked. Those up to the opening date serve the conversion of older prices (§7.2) and the check of the opening ledger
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

**Repeated split.** The holdings are built from the stored splits of `securitysplit`. A filter in the snapshot alone
would leave units and price factor of the holding wrong. The run does not call
`SecurityActionService.removeRedundantSuccessorSplits`, because it deletes shared splits and rebuilds the holdings of
every client. The split disappears when the ISIN change is applied in a main client, or when the administrator deletes
it. `AlgoReplayActionInputsReportTest` lists these cases.

**Chain on one day.** `SpinOffApplyService.entitlement` and `SpinOffContext` read the units before the action date, so
the second step of a chain finds nothing on the same day. Two actions with the same old security on one date are
possible: the spin-off comes first, then the ISIN change or merger.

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

ISIN changes and mergers join the step of §3.2. Its order stays: distributions of the days before belong to the old
security, then every action of the date is booked (§6), then the state of the run is carried over (§8) and the event
rows are written. The legs are saved with `saveAll` and do not pass the check `transaction.time.notrading`; they keep
the action date.

### 5.2 Orders across the action date

The refusal with `REPLAY_ACTION_PENDING` applies to the old security of an ISIN change or merger as well. The order is
not moved to the successor. A pending exposure target stays and is completed on a following day (§8).

From the action date on, `AlgoReplayCalendar.isTradableOn` and the search for a fill date treat the old security of a
booked ISIN change or merger as ended, also when its `activeToDate` lies later.

Standing orders are not booked through `book` and run after the action step. A standing order dated on the action date
of an ISIN change is booked at 12:00, like the pair (§6.2), so that its units are found.

### 5.3 Days without decisions

The first close of a merger successor can lie several days after the action date. The pause of §3.2 then applies until
the day before `newPriceDate`, and the event row names the day the decisions continue.

An ISIN change never pauses the run, because `newPrice` follows from the old price.

### 5.4 End of the instrument

An ISIN change or merger usually sets `activeToDate` of the old security to the action date, a fund merger sometimes to
an earlier day. `AlgoReplayState.registerExpiry` does not register the end of a security that has a bookable ISIN change
or merger in the period; the action ends the position. Its action step then runs on the action date, not on the earlier
end. Between an earlier end and the action date the position is valued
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
- The booking uses the database transaction of §3.2. Any error rolls it back and ends the run.
- A `SecurityActionApplication` of the environment is saved, the legs refer to it. The first pair is entered as
  `idTransactionSell` and `idTransactionBuy`.
- `simulationOpening` is false, `idAlgoStrategy` is null except for the fraction of §6.2, and `algoFillId` is
  `<run>:A:<action>:<securities account>:<leg number>`.
- The legs are saved with `TransactionJpaRepository.saveAll`. For ISIN changes and mergers with a successor, sale and
  purchase are then connected by `connectedIdTransaction` and saved again.
- The row of `AlgoReplaySecurityActionBooking` in the table of sanctioned bypasses in `backend/CLAUDE.md` names every
  type it books.

The run does not call `applySecurityAction` or `MergerApplyService.apply`. They depend on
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

### 6.3 Merger

`MergerLegs.amounts` and `book` with the cash part, the successor and the fraction. The bookings carry no role. A merger
in cash only has one leg.

Example of a merger: 100 old units, 10.00 cash per unit, ratio 2 : 1, successor close 80.00. Cash part 1,000.00,
purchase 50 × 80.00 = 4,000.00, sale 5,000.00 at 50.00 per unit. The cash account gains 1,000.00.

### 6.4 Valuation until the first close

The successor of an ISIN change is delivered at `newPrice` and that of a merger at its captured price
(`AlgoReplayMarketData.deliver`). `awaitedFirstClose` also reads `newPriceDate`, so that the successor cannot be traded
before that day. Without a `newPriceDate` the successor of an ISIN change keeps `newPrice` to the end of the run and is
never tradable. A quote of the successor from before the action date does not count as its close.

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

For an ISIN change A → B the series before the action date $A$ consists of the quotes of A. Open, high, low and close
are multiplied by $S_A(A) \cdot u / S_B(A)$ in the stored basis, with $u$ = `convertPrice(1)`. The factors of several
actions are multiplied, those of spin-offs included. The result is brought to the share basis of $T$ with $S_B(T)$ of
the current security (§3.1). Volumes are divided by the factors of ISIN changes and splits.

- Actions before the opening date are converted as well, because an indicator looks back beyond the opening.
- A reference security that is never held is converted and switched in the same way.
- An action that cannot be booked for lack of a price is not converted either.
- A missing quote on the action date stays missing. The last converted quote does not count as a close of that day.
- A merger converts nothing; the old series ends.

The converted series are cached per security and number of passed splits and actions, so that a day without an event
costs one map access.

### 7.3 Positions of a mean reversion strategy

`AlgoMeanReversionPositionService.reconcile` derives a position from the fills of one strategy and one security. It
receives the line in addition to the prices and reads the fills of all securities of the line:

- a fill on an earlier member is brought to the split basis of its own security on the action date, then converted with
  `convertUnits` and `convertPrice`, then with the splits of the successor;
- a fill before a spin-off of any member of the line keeps its units, its price is multiplied by $g$;
- the sale of a fraction (§6.2) reduces the position and the initial units. It is no exit, counts neither as a trade nor
  for a cooldown and completes no tranche.

The lifecycle thereby continues with its first fill, average price, tranches and cooldowns.

`assignmentResolved` counts the unassigned units over the whole line, converted, and leaves out the pair of the ISIN
change.

The scope of the old security of a merger is not evaluated from the action date on.

The shares of a merger successor are unassigned units. A mean reversion strategy on the successor itself is blocked
while they are held, with the reason it has today for unassigned units.

### 7.4 Standing orders

| Order on | Behaviour |
|---|---|
| Old security of an ISIN change | From the action date on it buys or sells the successor. A fixed number of units is converted with the terms, an amount stays. |
| Successor of an ISIN change | Before the action date it trades the old security, with converted units. |
| Old security of a merger | Ends with the action date. Later dates write the failure row of today. |

`scheduleSecurities` asks the line for the security of each date, so the exchange calendar of the right security
decides. `ScheduledSecurityOrder` carries the current security and the converted units; `executeSecurities` uses them
for price, booking and event row. Units converted into a fraction are rounded down unless the order allows fractional
units. Old security and successor have the same currency, so the currency pair of the order stays valid.

`exposureSignals.requireNoStandingOrders` compares lines instead of single securities.

## 8. State of the run

After the commit of the legs, `AlgoReplayState.carryOver` updates what is keyed by security:

| State | ISIN change | Merger |
|---|---|---|
| `accounts` | successor gets the account of the old security (`inherit`) | successor gets it, if it has none |
| `exposure` | each `SeriesState` that names the old security is replaced by a copy with the successor as `observed`, in `leaves`, `limits` and `pending`; regime, last sample, attempts and flags are kept | pending targets of the old security are dropped |
| `exposureFills` | re-keyed | entry removed |
| `roundTrips` | see below | see below |

`SeriesState.leaves` and `limits` are immutable copies, therefore the series is replaced.

`AlgoReplayRoundTrips` collects units and proceeds per strategy and security until the units are zero. The units are
kept in the split basis of the last day (`useUnitBasis`). The legs of an action reach it only through `carryOver`:

- **ISIN change:** the proceeds move to the successor and are added to those it already has. The units are converted:
  $U_B \mathrel{+}= U_A / S_A(A) \cdot$ `convertUnits(1)` $\cdot\, S_B(A)$. Nothing closes. The fraction is an ordinary
  sale of the successor by its owner.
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

**Applied count and protection.** `applied_count` counts the active applications of main clients
(`SecurityActionSupport.isMainClient`). The application a run writes therefore leaves it unchanged, and reversing it by
hand inside the environment does not lower it. Deleting an action or correcting its terms is refused while any client or
environment has an active application, with `gt.security.action.has.simulations` when only environments have one. An
application written by a run protects the action in the same way, until the environment is deleted or run again.

Applying or reversing an action by hand inside an environment stays possible and is removed by the next run.

## 10. What the user sees

### 10.1 Event log

A booked action writes one row per securities account of the type `AlgoEventType.SECURITY_ACTION` on the old security:
units, price of the old unit (`oldPrice`, for a merger `Amounts.saleQuote`), change
of the cash account as amount. `details` lists what was received, for example
`10.5 GE AEROSPACE (10:1), fraction 0.5 at 41.00`, and the day the decisions continue (§5.3).

These rationales are added; a spin-off writes the same row with `REPLAY_ACTION_SPIN_OFF`:

| Rationale | Event type | When |
|---|---|---|
| `REPLAY_ACTION_ISIN_CHANGE`, `REPLAY_ACTION_MERGER` | `SECURITY_ACTION` | booked |

`AlgoReplaySecurityActionService` writes these rows of the type `UNAVAILABLE`, each on the old security with the units
held:

| Rationale | When |
|---|---|
| `REPLAY_ACTION_NOT_BOOKED` | the action is unavailable (§4.4) and the old security is held on the earlier of its end and the action date; `details` holds the message in the language of the run |
| `REPLAY_ACTION_DEFERRED` | the same for an action that could be booked, as long as the run does not carry out its type (§13) |
| `REPLAY_ACTION_BEFORE_OPENING` | on the opening date, when the opening ledger seems to lack an action up to that date |

The last row is a hint. A spin-off that the user recorded by hand is recognised by a purchase of each child within ten
days of the ex-date that matches the ratio within one unit; one recorded in another way is reported as well.

### 10.2 Assumptions

| Key in `conventions` | When |
|---|---|
| `REPLAY_SECURITY_ACTIONS_BOOKED` | every run, also one without an action in its period; its text names spin-offs only and has to name the types that are booked |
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

- `AlgoReplayMarketDataTest`: the factor of an ISIN change 10 : 1 with a later split of the successor, and with the
  event split already contained in the closes of the old security; overlapping quotes of both securities; an ISIN change
  followed by a spin-off of the successor.
- `AlgoReplayInstrumentLineTest`: line of three securities, day before, on and after each action; an unbookable action
  does not switch; a security outside every line returns itself.
- `AlgoReplayRoundTripsTest`: purchase 1,000, ISIN change, sale 1,200 is one trade with 200; the units of §8. The merger
  of §6.3 with a fraction.
- `IsinChangeLegsTest`: both cases of §6.2, the CHF account with 18.45, and the fraction of two strategies.
- `AlgoReplayDividendServiceTest`: both cases of §5.5 with 140.00, and a purchase on the ex-date without entitlement.

**Against the test database** (extends `AlgoHistoricalReplayIntegrationTest`)

- ISIN change with ended old security: no `TERMINAL_CLOSE`, units and cash as in §6.2, equity of the action date equals
  the converted position. The same with an end date five days before the action, with an event split on the action date,
  and with a successor that never gets a close.
- ISIN change with a strategy that names only the successor, starting in cash: the initial purchase buys the old
  security, the checkpoint after the change trades the successor. The same change without a holding.
- **No look-ahead:** two runs whose prices of the merger successor differ only from the first close on have the same
  orders and signals up to the day before. A run that ends before the first close does not book the merger.
- Merger with cash and shares, merger in cash only, merger of an old security that keeps quotes, and a merger without a
  price of the successor: the last one writes `REPLAY_ACTION_NOT_BOOKED` and the terminal close.
- ISIN change followed by a spin-off of the successor on a later day. Both on the same day write
  `REPLAY_ACTION_NOT_BOOKED` for the spin-off.
- Mean reversion: a position opened before an ISIN change is increased afterwards, keeps lifecycle and average price in
  the new basis and is closed completely.
- A pending exposure target is carried over an ISIN change and executed exactly once.
- An order on the old security decided before the action writes `REPLAY_ACTION_PENDING` and changes no units, also
  across a weekend.
- Isolation: with a second client that holds the same successor, splits, tasks and holdings of that client are the same
  before and after preparation, cancellation and repetition of a run.
- An action changed or deleted between preparation and booking ends the run with `gt.simulation.run.action.changed`.
- An error after the legs of the first of two securities accounts leaves neither application nor legs nor event rows.
- With one main client and two environments that book an action by a run, `applied_count` stays the number of main
  clients that applied it; the terms stay protected while an application exists, also after one is reversed by hand.
- The second run gives the same bookings, connections, events and metrics; ids and time stamps may differ.
- `countConsistencyDefects` of holdings and cash finds nothing after the run. It does not test `split_price_factor`; the
  tests compare units, price factor and market value directly.

**Report on real data.** `AlgoReplayActionInputsReportTest` lists every recorded action of a real database as a run
freezes it, with the value of one old unit before and after the action and the difference in percent. It asserts nothing
and is started only on request. Its output is read before a further type of action is booked: a large difference points
to a wrong ratio or price, which is corrected in the recorded action first.

## 13. Stages

Each stage can ship on its own.

| Stage | Content | Accepted when |
|---|---|---|
| 1 ISIN change | §5.5, §6.2, §7.1, the ISIN change parts of §5.4, §6.4, §7.2 to §7.4 and §8 | The report on real data has no unexplained difference. The tests with ended and continuing old security agree in equity. |
| 2 Merger | §6.3 and the merger parts of §5.3, §5.4, §6.4, §7.3, §7.4 and §8 | Every `REPLAY_ACTION_NOT_BOOKED` has a reason of §4.4. |

As long as a type is not carried out, it refuses no order, suppresses no expiry, switches no line and converts no price.
A held position writes `REPLAY_ACTION_DEFERRED`, and the run carries `REPLAY_SECURITY_ACTIONS_INCOMPLETE`. Stage 2
removes `REPLAY_ACTION_DEFERRED`.

**Prerequisite of stage 1: complete splits in a chain of ISIN changes.** For about half of the ISIN changes recorded in
a real database `newPrice` differs from the first close of the successor by the ratio of a split. Two causes lie outside
the replay and affect the application in a real client in the same way:

- `SecuritysplitJpaRepositoryImpl.keepEventSplits` leaves out a split of the connector that belongs to a recorded ISIN
  change and is not stored, also when no active application contains the conversion. The quotes loaded for the same
  security are adjusted for that split. The split may be left out only while an active application exists.
- The comparison of a stored split with the ratio of the action is exact. A split stored as 500 : 133 is not recognised
  as 15 : 4. The comparison needs a tolerance.
