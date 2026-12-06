# Allocation Ranges and Exposure Signals in Portfolio Monitoring — Specification

**Code baseline:** backend 0.40.7, highest Flyway script `V0_40_7__allocation_ranges.sql`.
**GitHub issue:** #257.

## 1. Goal

Every node of a strategy hierarchy (`AlgoTop`, `AlgoAssetclass`, `AlgoSecurity`) carries a target `percentage`
and an allocation range, resolved by `AlgoAllocationRange`. The exposure signal (`AS_EXPOSURE_SIGNAL`) moves a
controlled leaf between the limits of that range instead of between two percentages of its own configuration,
and it is evaluated in portfolio monitoring as well, where it produces a recommendation with a quantity.

The six alert types (absolute price, holding gain/loss, period gain/loss, moving average crossing, RSI
threshold, expression) stay notifications. The exposure signal is the one trading signal of a hierarchy: its
entry and exit expressions already cover price, moving average, momentum, breakout and volatility conditions
over the shared indicator functions.

Out of scope: forward scenarios (#246).

## 2. Delivery

| Stage | Content | Changes replay results? |
|---|---|---|
| 1 | Exposure signal targets the range limits; migration of `investedPercentage` / `reducedPercentage` | No for migrated active configurations |
| 2 | Exposure signal in portfolio monitoring | No (live only) |

Each stage ships on its own; stage 2 needs stage 1. Every stage that claims unchanged replay results proves it
with a reference run compared before and after: transactions, event trail and metrics identical.

## 3. Current behaviour the change lands on

- **Targets and ranges.** `algo_top_asset_security.percentage` (`FLOAT`) is parent-relative: on the `AlgoTop`
  the share of net equity, on a class the share of the investment budget `equity × top.percentage / 100`, on a
  leaf the share of the class target amount. `lower_percentage` / `upper_percentage` (`DOUBLE`, `null` = derived)
  hold the explicit limits. `AlgoAllocationRange` resolves a node to a `Range(target, below, above,
  lowerExplicit, upperExplicit)`; the enum `Role` has `STRATEGIC`, `OWNED` and `SIGNAL`, of which `SIGNAL` is not
  used yet. Derived limits: `AlgoTop` and owned nodes `[0, percentage]`, a strategic class
  `percentage ± thresholdPercentage`, a leaf of a strategic class `percentage ± band` (upper 0 for a leaf
  weighted 0). Explicit limits follow the parent's normalisation factor (`rescaleLimits`, clamped to `[0, 100]`).
- **Roles.** `AlgoRebalancingService.isOwned` (via `carriesEntryStrategy`) makes a class owned when it or one of
  its leaves carries a strategy other than rebalancing, exposure signal or alert; its leaves take the class role.
  `AlgoTopReadinessService.checkRanges` checks explicit limits per role and reports `algo.readiness.range.order`
  (blocking): strategic `lower ≤ percentage ≤ upper`, owned `lower ≤ upper ≤ percentage`. A leaf controlled by an
  exposure signal is checked with the role of its class. `AlgoHierarchyViewService` attaches resolved range and
  role to every node for the tree.
- **Rebalancing.** The top breach compares gross exposure with `equity × top.upper / 100`; a top below an explicit
  lower limit (`belowLower`) triggers the strategic classes below target. `isTriggered` tests the class actual
  against the resolved class range; the allocator gives each leaf the capacity of its own resolved range.
  `RebalancingPlan` carries `cashTargetPercentage`, `cashLowerPercentage`, `cashUpperPercentage`.
- **Exposure signal.** `AlgoExposureSignalService` (replay only) samples an own or reference series
  (`AlgoReplayMarketData.signalHistory`, `SIGNAL_WINDOW = 2600`), decides `INVESTED` / `REDUCED` with
  `ExposureSignalEvaluator`, and in `evaluate` books each controlled leaf itself to
  `strategicTarget × investedPercentage / 100` or `× reducedPercentage / 100` (`percentage(series)`).
  `AlgoRebalancingService.exposureTargets` returns per leaf the strategic target, the exposure and the unit value,
  plus `cash` and `buyable = min(cash, max(0, equity × top.upper / 100 − invested))`; `complete` shares
  `buyable` among the pending purchases, so an `AlgoTop` below 100 % keeps its cash reserve.
- **Exposure scaling.** `scales` puts one fraction per series (`percentage(series) / 100`) on every leaf of the
  series and freezes a leaf in regime `UNKNOWN`, on the change day, while an order is pending and while a fill lies
  after the valuation day; `initialScales` also freezes leaves in `REDUCED` during the initial purchase.
  `scaleMembers` removes frozen members, rescales the others together with their explicit limits and leaves the
  uninvested share in cash; `bucketInputs` resolves the class's explicit limits against the scaled class target
  (explicit limits times the fraction). An exposure signal does not make its class owned. Readiness blocks a leaf
  controlled by two signals or by a signal and a Mean Reversion Dip (`algo.readiness.exposure.overlap`) and checks
  exposure issues only after `readyForRebalancing` is computed.
- **Custody fees in the replay.** `AlgoReplayCustodyService.Session.saveFee` books a custody charge; when the
  overdraft guard refuses it, `coverShortfall` sells from the largest position of the custody account for the
  missing amount (`REPLAY_CUSTODY_COVER_SALE`) and books the charge again.
- **Exposure configuration storage.** `AlertConfigAdapter.read` uses the flat parameters of
  `algo_rule_strategy_param` when any of them has a value, otherwise the whole `algo_strategy.strategy_config`
  JSON; missing keys take the Java defaults (100 / 0). The strategy dialog stores an exposure signal as JSON only.
  `AlgoStrategyJpaRepositoryImpl` forces `alertEnabled = false` on every exposure strategy, and
  `AlgoHierarchyAlertOverviewService` lists alert types only.
- **Live evaluation.** `AlgoAlarmEvaluationService.evaluateIndicatorAlerts` (task every five minutes) calls
  `AlgoRebalancingService.evaluateAll`; a hierarchy is due once per calendar day (`isDueToday`), only when it is
  assigned to monitoring and carries an activatable rebalancing strategy. `evaluateOne` builds the plan for
  `lastCompletedDay()` (yesterday), replaces the stored plan (`persist`), raises `REBALANCE_DRIFT` for every
  actionable line when `plan.trigger()` is `PERIODIC`, and `ALLOCATION_BREACH` for new breaches.
- **Alert state.** `algo_alert_state` (unique key `id_tenant, id_algo_strategy, id_securitycurrency, bound_key`)
  holds crossing sides written by `AlgoAlertStateService.observe`, whose first observation is
  `BASELINE_ESTABLISHED`. `AlgoAlertEvaluationCoordinator.scopes` calls `discard` for every inactive scope of
  every strategy type, and `AlgoAlertScopeResolver` returns scopes for all strategies of a hierarchy.

## 4. Stage 1 — Exposure signal on range limits

### 4.1 Rule

An exposure signal moves each controlled leaf to its **upper** limit in `INVESTED` and to its **lower** limit in
`REDUCED`. The derived range of a signal-controlled leaf is `[0, percentage]`, which equals the default
configuration `investedPercentage = 100`, `reducedPercentage = 0`. The invariant `0 ≤ lower ≤ upper ≤ percentage`
of `Role.SIGNAL` (§4.2) keeps today's `reduced < invested ≤ 100` meaning: a signal can withhold strategic exposure,
never exceed it. `lower == upper` makes the signal inert; readiness reports it as a non-blocking issue
`algo.readiness.exposure.inert`.

### 4.2 Code

- `ExposureSignalConfig` drops `investedPercentage` and `reducedPercentage`; `ExposureSignalConfigValidator` drops
  their check. `ExposureSignalPreset` drops the `reduced` constructor argument and the preset `SMA_200_HALVE`, the
  only one with a reduced share. Presets are never persisted. The NLS keys `SMA_200_HALVE`, `invested.percentage`,
  `reduced.percentage`, `ALGO_F_INVESTED_PERCENTAGE`, `ALGO_F_REDUCED_PERCENTAGE` are removed (EN/DE), and the
  JSON fixture in `AlgoHistoricalReplayIntegrationTest` loses the two keys.
- `AlgoExposureSignalService.initialize` stores the resolved range of every leaf in its `SeriesState`, captured
  once while the hierarchy is locked.
- `AlgoRebalancingService.ExposureTarget` gains `lowerAmount` and `upperAmount`:
  `max(0, equity) × top.target / 100 × class.target / 100 × leaf.limit / 100`, from unscaled class targets.
- `evaluate` sets `desired` to `upperAmount` or `lowerAmount` by regime. The signal books that amount itself, as
  today; it is the only writer for a controlled leaf. Purchases keep sharing `buyable`, so the upper limit of the
  `AlgoTop` still bounds what the signal invests.
- `AlgoAllocationRange` resolves a signal-controlled leaf with `Role.SIGNAL`: derived `[0, percentage]`, explicit
  limits in the order `lower ≤ upper ≤ percentage`. `checkRanges` and `AlgoHierarchyViewService` give every leaf
  that `AlgoExposureScopeResolver` returns this role instead of the role of its class.
- `scales` stores the per-leaf fraction `limit / percentage` (0 when `percentage` is 0) instead of one fraction
  per series, so the rebalancing's effective target after a fill equals the booked amount. The freeze rules of
  `scales` and `initialScales` are unchanged, including the freeze of `REDUCED` leaves during the initial purchase.
- The rebalancing keeps today's band around a controlled leaf's effective weight; the leaf's range only defines
  the regime limits.

### 4.3 Migration

Idempotent Flyway SQL (next free version after `V0_40_7`, derived from `pom.xml` at implementation start), in
this order:

1. **Effective values per exposure strategy** (`algo_strategy.algo_strategy_impl = 72`) exactly as
   `AlertConfigAdapter.read` sees them: if the strategy has any flat parameter with a value in
   `algo_rule_strategy_param`, the flat values (`CAST(param_value AS DOUBLE)`), each missing key defaulting to
   100 / 0; otherwise `CAST(JSON_VALUE(strategy_config, '$.investedPercentage') AS DOUBLE)` and
   `'$.reducedPercentage'`, a missing or JSON-`null` key defaulting to 100 / 0. Values outside
   `0 ≤ reduced < invested ≤ 100` are treated as 100 / 0.
2. **Winning strategy per leaf.** Only activatable strategies take part, as in `AlgoExposureScopeResolver`.
   For every leaf (`algo_top_asset_security.dtype = 'S'`, `percentage IS NOT NULL`) the winner is the strategy on
   the leaf node, else on its bucket, else on its `AlgoTop`, joined through `algo_rule_strategy.id_algo_assetclass_security`.
   A winner left at 100 / 0 still blocks a parent strategy.
3. **Write limits.** `lower_percentage = percentage × reduced / 100` when the winner's `reduced ≠ 0` and
   `lower_percentage IS NULL`; `upper_percentage = percentage × invested / 100` when `invested ≠ 100` and
   `upper_percentage IS NULL`. An explicit limit already set on a controlled leaf is kept and from now on governs
   that side.
4. **Remove the keys** for every exposure strategy, drafts included: delete the two flat parameters and
   `JSON_REMOVE` both keys from `strategy_config`. A draft's reduced and invested shares are dropped; when it is
   activated later its leaves use their ranges. The release notes say so.
5. A second run finds only defaults and writes nothing.

### 4.4 Acceptance

- Reference replay runs identical before and after the migration, one with `reducedPercentage = 50`, one with
  `investedPercentage = 80`.
- An `AlgoExposureSignalService` test: a leaf with target 10 and explicit range `[2, 8]` is booked to 8 % of the
  class target amount when invested and 2 % when reduced — the signal's own booking, not an allocator band.
- Readiness: an explicit upper above `percentage` on a controlled leaf is blocking; `lower == upper` is reported.
- gt-user-manual: the exposure signal page describes the limits as the invested and reduced share.

## 5. Stage 2 — Exposure signal in portfolio monitoring

### 5.1 Rule

For the hierarchy assigned to monitoring that carries an activatable rebalancing strategy, the daily evaluation
decides the regime of every activatable exposure signal from the newest sample available through
`lastCompletedDay()`, with the evaluator of the replay. For every controlled leaf away from its regime limit the
stored plan holds a buy or sell line with the full quantity to that limit, on every evaluation until the leaf is
at the limit. A regime change raises one notification. The first determination of a regime (no stored state,
changed configuration, or newly assigned hierarchy) raises one notification only when it produces such a line;
otherwise it is recorded silently. The user executes the recommendation through the ordinary transaction path;
the evaluation books nothing.

### 5.2 Sampling

`ExposureSignalSampling` gains the shared decision of the sample date: for `SAMPLE_DAILY` the newest session
of the observed instrument with a stored closing quote; for `SAMPLE_WEEK_END` / `SAMPLE_MONTH_END` the last
session of the newest complete period; in both cases not after the given day. The replay calls it with the
simulation day and keeps `firstRunDate` and `lastSample`, so its event trail stays identical (a daily session
without a quote stays silent, a missing weekly or monthly quote stays `EXPOSURE_QUOTE_MISSING`). Monitoring calls it
with `lastCompletedDay()` and history from `AlgoTradingRepository.signalHistory` (the replay's query, same
window), so a server that missed days catches up with the newest sample instead of waiting for the next one.

### 5.3 Regime state

- `algo_alert_state` rows with `bound_key = 'EXPOSURE'`, `id_securitycurrency` = the observed series (own
  instrument or reference), `last_side = 1` for `INVESTED` and `−1` for `REDUCED`, `config_fingerprint` =
  `AlertConfigAdapter.fingerprint` of the signal strategy. Leaf limits are not part of the fingerprint: editing a
  limit is not a regime change.
- New nullable column `algo_alert_state.sample_date DATE` (production migration and test `V1__schema.sql`): the
  sample the stored side was decided on. `hasDueRebalancing` additionally reports a hierarchy as due when an
  observed series has a newer sample than its stored `sample_date`, so a quote loaded after the first daily
  evaluation is still evaluated the same day.
- A small writer in the new `AlgoExposureMonitoringService` stores the row; `AlgoAlertStateService.observe` and
  its crossing classification are not used.
- `AlgoAlertEvaluationCoordinator.scopes` calls `discard` only for scopes whose strategy type is in `TYPES`, so a
  muted exposure signal keeps its regime.
- `EXPOSURE` rows are deleted with `deleteByIdAlgoStrategy` when the hierarchy is unassigned
  (`AlgoMonitoringService.assign`) or the strategy is saved with `activatable = false`; the monitoring service
  deletes rows of a strategy whose `id_securitycurrency` is no longer its observed series.

### 5.4 Plan lines

- `AlgoExposureMonitoringService` returns, per controlled leaf, the regime and the regime limit amount.
  `evaluateOne` passes them to `plan(...)`. A leaf whose exposure differs from its regime limit by more than
  `1e-8` of equity is removed from the class allocation like a frozen member and gets its own line: reason
  `EXPOSURE_SIGNAL_INVESTED` / `EXPOSURE_SIGNAL_REDUCED`, amount = full gap, direction as in `line()` (gross
  exposure; reducing a short buys it back), units through `UnitValues.of`, `REBALANCE_NO_PRICE` without a unit
  value. A leaf at its limit takes part in the class with its effective weight; a leaf in `UNKNOWN` is frozen
  (`REBALANCE_EXPOSURE_FROZEN`).
- `RebalancingPlan.Line` gains `boolean signal`. `trigger()` and `notifyActionable` ignore signal lines, so they
  neither wait for `periodicDue` nor raise `REBALANCE_DRIFT`. The replay never produces signal lines.
- New `AlgoSignalKind.EXPOSURE_SIGNAL` (13), recorded through `AlgoAlarmRecorder` (daily identity) with details
  from `AlgoAlarmDetails`: strategy, observed instrument, regime, sample date and indicator values flattened to
  numeric keys. `AlgoAlarmTextRenderer.arguments` gets its `EXPOSURE_SIGNAL` arm; keys
  `algo.alarm.exposure.signal` and `algo.alarm.exposure.signal.detail` (EN/DE); `AlgoAlarmTextRendererTest`
  covers it. The notification is subject to `AlgoMonitoringService.permitsAlert`.

### 5.5 Enabling

- `AlgoStrategyJpaRepositoryImpl` no longer forces `alertEnabled = false` on exposure strategies. The migration
  sets `alert_enabled = 1` for every existing exposure strategy: the forced 0 was never the user's choice.
- `AlgoHierarchyAlertOverviewService` lists exposure signals beside the alert types, so the user can mute them.
- `AlgoTopReadinessService.check` runs `checkExposureSignal` before computing `readyForRebalancing`: a hierarchy
  with an invalid or overlapping signal is not monitored. `AlgoTopReadinessServiceTest` changes accordingly.
- `algo-strategy-edit.component.ts` drops the hint `EXPOSURE_SIMULATION_ONLY`; the key is removed.

### 5.6 Acceptance

- Integration test against the test database on recorded history: a monitored hierarchy with an exposure signal
  switches to `REDUCED`; the stored plan holds a sell line whose quantity is `(exposure − lowerAmount) / unitValue`;
  one `EXPOSURE_SIGNAL` alarm is recorded; a second evaluation the same day records none; the next day's plan
  still holds the line while the position is unchanged.
- First determination: a notification only when a line results.
- Muting the signal keeps its `EXPOSURE` row across coordinator scans.
- Replay results unchanged.
- gt-user-manual: portfolio monitoring describes exposure signal notifications and recommendations.

## 6. Decisions

| Question | Decision |
|---|---|
| Invariant of a signal-controlled leaf | `lower ≤ upper ≤ target`: a signal can withhold strategic exposure, never exceed it |
| Purchase cap of the signal | `buyable`: the cash, bounded by the upper limit of the `AlgoTop` |
| Alerts as trading signals | No. Alerts stay notifications; the exposure signal is the trading signal and gains monitoring |
| Signal on a bucket or the top | Each controlled leaf is traded to its own limit (unchanged scope resolution) |
| Signal-controlled leaf and its class | The class stays strategic; the signal is the leaf's only writer |
| Mean Reversion Dip and signal on one leaf | Stays forbidden by `algo.readiness.exposure.overlap` |
| Migration of drafts | Only activatable strategies write limits; drafts lose their shares |
| Live regime state | `algo_alert_state` row with `bound_key = 'EXPOSURE'` plus `sample_date`; own writer, not `observe` |
| First live determination | Notifies only when it produces a buy/sell line |
| Lifetime of a live recommendation | Until the leaf reaches its regime limit; the notification fires once |
| Existing exposure strategies | `alert_enabled` set to 1 in stage 2 |
