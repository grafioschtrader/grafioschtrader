# Exposure Signal in Portfolio Monitoring — Specification

**Code baseline:** backend 0.40.7, highest Flyway script `V0_40_7__allocation_ranges.sql`.
**GitHub issue:** #257.

## 1. Goal

The exposure signal (`AS_EXPOSURE_SIGNAL`) moves each controlled leaf between the lower and the upper limit of its
allocation range, so far only in the historical replay. It is evaluated in portfolio monitoring as well, where it
produces a recommendation with a quantity. The replay results do not change.

The six alert types (absolute price, holding gain/loss, period gain/loss, moving average crossing, RSI
threshold, expression) stay notifications. The exposure signal is the one trading signal of a hierarchy: its
entry and exit expressions already cover price, moving average, momentum, breakout and volatility conditions
over the shared indicator functions.

Out of scope: forward scenarios (#246).

## 2. Current behaviour the change lands on

- **Targets and ranges.** `algo_top_asset_security.percentage` (`FLOAT`) is parent-relative: on the `AlgoTop`
  the share of net equity, on a class the share of the investment budget `equity × top.percentage / 100`, on a
  leaf the share of the class target amount. `lower_percentage` / `upper_percentage` (`DOUBLE`, `null` = derived)
  hold the explicit limits. `AlgoAllocationRange` resolves a node to a `Range(target, below, above,
  lowerExplicit, upperExplicit)` with the role `STRATEGIC`, `OWNED` or `SIGNAL`. Derived limits: `AlgoTop`, owned
  nodes and signal-controlled leaves `[0, percentage]` (`signalLeafRange`), a strategic class
  `percentage ± thresholdPercentage`, a leaf of a strategic class `percentage ± band` (upper 0 for a leaf weighted
  0). Explicit limits follow the parent's normalisation factor (`rescaleLimits`, clamped to `[0, 100]`).
- **Roles.** `AlgoRebalancingService.isOwned` (via `carriesEntryStrategy`) makes a class owned when it or one of
  its leaves carries a strategy other than rebalancing, exposure signal or alert; its leaves take the class role.
  `AlgoExposureScopeResolver.controlledLeaves` gives a leaf under an activatable exposure signal (on the leaf, its
  class or the `AlgoTop`) the role `SIGNAL`; `AlgoTopReadinessService.checkRanges` and `AlgoHierarchyViewService`
  use it. `checkRanges` reports `algo.readiness.range.order` (blocking): strategic `lower ≤ percentage ≤ upper`,
  owned and signal `lower ≤ upper ≤ percentage`. `checkExposureSignal` reports a controlled leaf with
  `lower == upper` as `algo.readiness.exposure.inert` (not blocking).
- **Rebalancing.** The top breach compares gross exposure with `equity × top.upper / 100`; a top below an explicit
  lower limit (`belowLower`) triggers the strategic classes below target. `isTriggered` tests the class actual
  against the resolved class range; the allocator gives each leaf the capacity of its own resolved range.
  `bucketInputs` hands signal-controlled leaves to the allocator as copies without explicit limits
  (`withoutSignalLimits`): their limits are regime targets, and the rebalancing keeps the derived band around the
  effective weight. `RebalancingPlan` carries `cashTargetPercentage`, `cashLowerPercentage`, `cashUpperPercentage`.
- **Exposure signal.** `AlgoExposureSignalService` (replay only) samples an own or reference series
  (`AlgoReplayMarketData.signalHistory`, `SIGNAL_WINDOW = 2600`), decides `INVESTED` / `REDUCED` with
  `ExposureSignalEvaluator`, and in `evaluate` books each controlled leaf itself to `desired(target, regime)`:
  `ExposureTarget.upperAmount` when invested, `lowerAmount` when reduced. `AlgoRebalancingService.exposureTargets`
  computes both as `max(0, equity) × top / 100 × class / 100 × leaf limit / 100` (a derived upper is the strategic
  target itself, a derived lower 0), plus `cash` and `buyable = min(cash, max(0, equity × top.upper / 100 −
  invested))`; `complete` shares `buyable` among the pending purchases, so an `AlgoTop` below 100 % keeps its cash
  reserve.
- **Exposure scaling.** `SeriesState.limits` holds per instrument the signal range as fractions of its weight
  (`LeafLimits`, derived exactly 0 and 1). `scales` puts the fraction of the current regime on every leaf of the
  series and freezes a leaf in regime `UNKNOWN`, on the change day, while an order is pending and while a fill lies
  after the valuation day; `initialScales` also freezes leaves in `REDUCED` during the initial purchase.
  `scaleMembers` removes frozen members, rescales the others together with their explicit limits and leaves the
  uninvested share in cash. An exposure signal does not make its class owned. Readiness blocks a leaf controlled by
  two signals or by a signal and a Mean Reversion Dip (`algo.readiness.exposure.overlap`) and checks exposure issues
  only after `readyForRebalancing` is computed.
- **Custody fees in the replay.** `AlgoReplayCustodyService.Session.saveFee` books a custody charge; when the
  overdraft guard refuses it, `coverShortfall` sells from the largest position of the custody account for the
  missing amount (`REPLAY_CUSTODY_COVER_SALE`) and books the charge again.
- **Exposure configuration storage.** `ExposureSignalConfig` holds signal binding, reference security, sample
  frequency and the entry and exit expressions. `AlertConfigAdapter.read` uses the flat parameters of
  `algo_rule_strategy_param` when any of them has a value, otherwise the whole `algo_strategy.strategy_config`
  JSON. The strategy dialog stores an exposure signal as JSON only. `AlgoStrategyJpaRepositoryImpl` forces
  `alertEnabled = false` on every exposure strategy, and `AlgoHierarchyAlertOverviewService` lists alert types only.
- **Live evaluation.** `AlgoAlarmEvaluationService.evaluateIndicatorAlerts` (task every five minutes) calls
  `AlgoRebalancingService.evaluateAll`; a hierarchy is due once per calendar day (`isDueToday`), only when it is
  assigned to monitoring and carries an activatable rebalancing strategy. `evaluateOne` builds the plan for
  `lastCompletedDay()` (yesterday), replaces the stored plan (`persist`), raises `REBALANCE_DRIFT` for every
  actionable line when `plan.trigger()` is `PERIODIC`, and `ALLOCATION_BREACH` for new breaches.
- **Alert state.** `algo_alert_state` (unique key `id_tenant, id_algo_strategy, id_securitycurrency, bound_key`)
  holds crossing sides written by `AlgoAlertStateService.observe`, whose first observation is
  `BASELINE_ESTABLISHED`. `AlgoAlertEvaluationCoordinator.scopes` calls `discard` for every inactive scope of
  every strategy type, and `AlgoAlertScopeResolver` returns scopes for all strategies of a hierarchy.

## 3. Exposure signal in portfolio monitoring

### 3.1 Rule

For the hierarchy assigned to monitoring that carries an activatable rebalancing strategy, the daily evaluation
decides the regime of every activatable exposure signal from the newest sample available through
`lastCompletedDay()`, with the evaluator of the replay. For every controlled leaf away from its regime limit the
stored plan holds a buy or sell line with the full quantity to that limit, on every evaluation until the leaf is
at the limit. A regime change raises one notification. The first determination of a regime (no stored state,
changed configuration, or newly assigned hierarchy) raises one notification only when it produces such a line;
otherwise it is recorded silently. The user executes the recommendation through the ordinary transaction path;
the evaluation books nothing.

### 3.2 Sampling

`ExposureSignalSampling` gains the shared decision of the sample date: for `SAMPLE_DAILY` the newest session
of the observed instrument with a stored closing quote; for `SAMPLE_WEEK_END` / `SAMPLE_MONTH_END` the last
session of the newest complete period; in both cases not after the given day. The replay calls it with the
simulation day and keeps `firstRunDate` and `lastSample`, so its event trail stays identical (a daily session
without a quote stays silent, a missing weekly or monthly quote stays `EXPOSURE_QUOTE_MISSING`). Monitoring calls it
with `lastCompletedDay()` and history from `AlgoTradingRepository.signalHistory` (the replay's query, same
window), so a server that missed days catches up with the newest sample instead of waiting for the next one.

### 3.3 Regime state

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

### 3.4 Plan lines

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

### 3.5 Enabling

- `AlgoStrategyJpaRepositoryImpl` no longer forces `alertEnabled = false` on exposure strategies. The migration
  sets `alert_enabled = 1` for every existing exposure strategy: the forced 0 was never the user's choice.
- `AlgoHierarchyAlertOverviewService` lists exposure signals beside the alert types, so the user can mute them.
- `AlgoTopReadinessService.check` runs `checkExposureSignal` before computing `readyForRebalancing`: a hierarchy
  with an invalid or overlapping signal is not monitored. `AlgoTopReadinessServiceTest` changes accordingly.
- `algo-strategy-edit.component.ts` drops the hint `EXPOSURE_SIMULATION_ONLY`; the key is removed.

### 3.6 Acceptance

- Integration test against the test database on recorded history: a monitored hierarchy with an exposure signal
  switches to `REDUCED`; the stored plan holds a sell line whose quantity is `(exposure − lowerAmount) / unitValue`;
  one `EXPOSURE_SIGNAL` alarm is recorded; a second evaluation the same day records none; the next day's plan
  still holds the line while the position is unchanged.
- First determination: a notification only when a line results.
- Muting the signal keeps its `EXPOSURE` row across coordinator scans.
- Replay results unchanged.
- gt-user-manual: portfolio monitoring describes exposure signal notifications and recommendations.

## 4. Decisions

| Question | Decision |
|---|---|
| Alerts as trading signals | No. Alerts stay notifications; the exposure signal is the trading signal and gains monitoring |
| Signal on a bucket or the top | Each controlled leaf gets its own line to its own limit (unchanged scope resolution) |
| Mean Reversion Dip and signal on one leaf | Stays forbidden by `algo.readiness.exposure.overlap` |
| Live regime state | `algo_alert_state` row with `bound_key = 'EXPOSURE'` plus `sample_date`; own writer, not `observe` |
| First live determination | Notifies only when it produces a buy/sell line |
| Lifetime of a live recommendation | Until the leaf reaches its regime limit; the notification fires once |
| Existing exposure strategies | `alert_enabled` set to 1 by the migration |
