# Historical Replay: Remaining Re-reads per Trading Day

**Code baseline:** backend 0.40.7, highest Flyway script `V0_40_7__allocation_ranges.sql`.

GitHub issue #254.

## 1. Purpose

The historical replay of a simulation environment (`AlgoHistoricalReplayService`) runs every step of a replay day in
its own database transaction (see the Javadoc of `replayDay`). Each step therefore starts with an empty persistence
context and reads instruments, the tenant, cash accounts, currency pairs, holding rows and the ledger again, although
none of them changes between two steps without a booking.

The replay already keeps the ledger in memory (`SimulationLedgerCache`), takes splits from the run snapshot
(`ClosingPrices.splitMap`), shares one valuation per `AlgoReplayCustodyService` `process` call and evaluates mean
reversion only when the hierarchy has an active mean-reversion scope (`AlgoReplayState.meanReversionConfigured`).
What remains is spread over several places, none of them dominant. This specification lists them in the order of
their expected gain. **Each change is kept only if the measurement of §2 shows a clear gain**, and every change must
leave the output of a replay identical (§2.4).

The booking path change of §3.4 is not replay-specific: it shortens every transaction save of every tenant.

## 2. Measurement

### 2.1 Reference run

The environment of tenant 78 (owner tenant 7, AlgoTop 237) had this profile: 14 asset classes, 46 securities,
rebalancing and absolute-price alerts, no mean reversion, 2020-02-06 to 2026-09-21, 1720 trading days, 7 security
accounts with custody fee models of which two value `DAILY`, 5 cash currencies, about 2170 transactions and 917
events at the end. Before the first change, confirm that this environment still exists with this profile; otherwise
pick an environment with daily custody, several currencies and rebalancing, and record its profile in the commit
message of the first change. The baseline numbers are measured anew on backend 0.40.7, because exposure signals,
allocation ranges and the fee reserve added steps to the replay day since the figures of issue #254 were taken.

### 2.2 Coarse attribution: the run log

Every replay request writes one row to `algo_simulation_run_log` (`AlgoSimulationRunLogService`). Its columns
`duration_ms`, `ms_init`, `ms_valuation`, `ms_rebalancing`, `ms_exposure`, `ms_mean_reversion`, `ms_income`,
`ms_finish` come from `AlgoReplayTiming.Step`. A valuation made inside another step is counted in that step: the
custody valuations in `ms_income`, the rebalancing and exposure valuations in `ms_rebalancing` / `ms_exposure`;
`ms_valuation` holds only the observation and liquidation valuations of `AlgoHistoricalReplayService`. Compare the
row before and after a change first; the finer tools below are needed only to explain a difference.

### 2.3 Fine attribution

- **Queries per trading day**: sample `SHOW GLOBAL STATUS` over 20–30 s during a run and divide
  `Com_select + Qcache_hits` by the advance of `algo_simulation_result.trading_days_done`. `Com_select` alone
  undercounts, because MariaDB answers about half of these queries from the query cache and counts them only in
  `Qcache_hits`. `trading_days_done` is written at most once per second (`reportProgress`). `Com_commit` divided the
  same way gives the commits per trading day for §3.5.
- **Exact query attribution**: the general query log, enabled by an administrator for about 10 s during a run
  (`SET GLOBAL general_log_file='gt_replay.log'; SET GLOBAL general_log=ON;` … `OFF`). The application user lacks
  the privilege.
- **CPU profile**: Java Flight Recorder via `jcmd <pid> JFR.start settings=profile duration=60s`, with the backend
  started with `-XX:FlightRecorderOptions:stackdepth=256`. With the default depth of 64 most samples end inside
  Hibernate before any application frame and cannot be attributed.

### 2.4 Result identity

Before and after each change, export `transaction` and `algo_event_log` of the environment in a deterministic order,
plus the metric columns and `MD5(tax_income_summary_json)` of `algo_simulation_result`, and diff them. The diff must
be empty. Changes to `bankrupt_security`, `historyquote` or the hierarchy between the two runs invalidate the
comparison.

## 3. Changes

### 3.1 Reuse a valuation while nothing changed

`AlgoHistoricalValuationService.value(idTenant, date, market, additionalCurrencies)` reads the ledger
(`source.transactions`), `holdings.findOpenPositionsAtDate` and `balances.findCashBalancesAtDate` on every call, and
builds new `References` (§3.2). During one calendar day of a replay it is called by:

| Caller | When |
|---|---|
| `AlgoReplayCustodyService.process(date, true)` | before the orders, once per call for all due accounts |
| `AlgoReplayState.decisionSnapshot()` via `observeEquity` | lazily, when a fee model grades by `equityNow` / `tenantTotal` |
| `AlgoRebalancingService.exposureTargets` | each exposure check (`AlgoExposureSignalService`) |
| `AlgoRebalancingService.evaluate` | each rebalancing checkpoint and initial-purchase attempt |
| `AlgoReplayCustodyService.process(date, false)` | after the orders |

On a day without bookings all of them value the same positions at the same prices. A `DAILY` custody observation
on a weekend or holiday values the positions of the previous trading day at carried prices, but under a different
date; the key below does not reuse that valuation, because doing so would require proving that every
`close(id, date)` equals the previous day's.

**Rule.** Inside a replay, a valuation is memoized per run under the key

```
(date, additionalCurrencies, market.receivables(date), ledgerRowCount, ledgerMaxIdTransaction)
```

- The ledger fingerprint comes from `SimulationSourceRepository.ledgerFingerprint`, the same COUNT/MAX read
  `SimulationLedgerCache.refresh` already performs. Holding and balance rows are rebuilt in the transaction of the
  booking that changes them (`TransactionJpaRepositoryImpl` → `HoldCashaccountBalanceJpaRepositoryImpl`,
  `HoldSecurityaccountSecurityJpaRepositoryImpl`), so an unchanged fingerprint implies unchanged holding rows.
- `receivables(date)` belongs to the key because `AlgoReplayMarketData.receivables` adds earned income to the
  equity without a booking.
- The memo lives in the scope opened by `SimulationLedgerCache.open(idSimTenant)` (`AlgoHistoricalReplayService`),
  is bound to the replay thread and the environment tenant like the ledger cache, and is dropped when the scope
  closes. A valuation of any other tenant or thread, and every call outside a replay, computes as today.
- Bound the memo to a few least-recently-used entries: repeated requests are for the current date. The scope is
  opened before `restoreOpeningState` deletes the previous run's bookings, and that deletion changes the
  fingerprint, so no entry survives the reset.
- The returned `Snapshot` is shared between callers. Its `positions`, `cashBalances`, `fx` and `errors` must be
  immutable copies; check every caller for in-place modification before enabling the memo.
- `valueSeries` (end of run, `CustodyFeeRegenerationService`) is not memoized; it already reads each period once.

Expected gain: the largest remaining share of `hold_*` reads and of the ledger catch-up queries.

### 3.2 Reference data of a valuation once per run

`AlgoHistoricalValuationService.References` loads on every per-day call `tenants.findById`, `source.cashaccounts`
(eager `Portfolio` → `securitycashaccountList` graph) and, in `exchange(currency)`, up to two
`currencies.findByFromCurrencyAndToCurrency` per currency. `valueSeries` already builds one `References` for a whole
series.

**Rule.** Add a default method to `ClosingPrices` that supplies the tenant, the cash accounts and found currency
pairs, returning null outside a replay, as `splitMap` does. `AlgoReplayMarketData` fills them once per run. A currency
pair that is not found is not cached, because the booking path may create it during the run
(`HoldingsHelper.getCurrency` → `createNonExistingCurrencypair`). Implement after §3.1 and measure only the remaining
misses of the memo.

### 3.3 Event budget counter

`AlgoReplayState.write` calls `events.countByIdTenant(idTenant())` before every entry whenever the user has a limit
for `LimitKeyConfig.KEY_ALGO_EVENT_LOG` (`eventLimit != null`), and saves each entry in its own transaction.

**Rule.** Read the count once when the state is opened (after `restoreOpeningState` has deleted the previous trail)
and keep it in `AlgoReplayState`, incremented after each `events.save`. The environment tenant is locked for the run
(`data.lockTenant`), so no other writer can add rows. The per-entry save stays as it is (§4).

### 3.4 Currency pairs and splits on the booking path

Every transaction write rebuilds holding rows, and each rebuild reads tenant-wide data it only partly needs:

| Path | Tenant-wide read | Actually needed |
|---|---|---|
| `HoldCashaccountBalanceJpaRepositoryImpl.replayFrom` (from `adjustCashaccountBalance`, every booking) | `HoldingsHelper.getUsedCurrencypiarsByIdTenant` → named query `Currencypair.getAllCurrencypairsByTenantInPortfolioAndAccounts`, a union over all transactions of the tenant | account currency → tenant currency and account currency → portfolio currency of one cash account |
| `HoldSecurityaccountSecurityJpaRepositoryImpl.rebuildHoldingsForSecurityaccountAndSecurity` (every security booking) | `loadCurrencypairSecuritySplit`: the same union plus `securitysplitJpaRepository.getSecuritysplitMapByIdTenant` | security currency → tenant / portfolio currency, splits of that one security |

**Rule.**

- `replayFrom` starts with an empty `HashMap` instead of `getUsedCurrencypiarsByIdTenant`. `getCurrencypair` already
  goes through `HoldingsHelper.getCurrency`, which looks a missing key up with `findByFromCurrencyAndToCurrency` and
  creates the pair only when none exists, exactly the pairs the union would have returned. At most two point lookups
  replace the union.
- `rebuildHoldingsForSecurityaccountAndSecurity` builds its `CurrencypairSecuritySplit` from an empty map and
  `securitysplitJpaRepository.getSecuritysplitMapByIdSecuritycurrency(idSecuritycurrency)`. Every split lookup of
  that path is keyed by the rebuilt security (`createSecurityHoldingsForSecurityaccountAndSecurity`). The tenant-pair
  lookup in that method (`css.currencypairFromToCurrencyMap.get(...)` on the security currency) changes to
  `HoldingsHelper.getCurrency`, as the portfolio-pair lookup beside it already does.
- The full rebuilds (`createCashaccountBalanceEntireByTenant`, `createSecurityHoldingsEntireByTenant`) keep the
  tenant-wide reads; there the map serves many rows.
- `HoldCashaccountDepositJpaRepositoryImpl.adjustCashaccountDepositOrWithdrawal` also loads the union and every
  foreign-exchange rate of the tenant (`getCashaccountForeignExChangeRateByIdTenant`) per deposit or withdrawal.
  Measure it with a normal request mix; narrowing the rate map is a separate change.

Verify with a normal user booking as well as the replay: the holding tables of a tenant must equal those of a full
rebuild (`createSecurityHoldingsEntireByTenant`, `createCashaccountBalanceEntireByTenant`) after a sequence of
bookings in foreign-currency accounts and a security with a split.

### 3.5 Commits per trading day

`COMMIT` was the largest share of database time. Use `Com_commit` (§2.3) and the general query log to list which
steps open a transaction on a day without bookings: custody (`process` before and after the orders), dividends and
terminal events, the observation valuation, exposure check, rebalancing check, and each event row. A step that only
reads and runs `@Transactional(readOnly = true)` can join a read-only transaction the day already holds only if no
step inside it can throw a refusal; the Javadoc of `replayDay` explains why a refusal must not mark a shared
transaction rollback-only and why an order must not run while the day holds the tenant row lock. The outcome of this
item is a list of steps that can share or skip a transaction, each with its reason; implement only those whose
refusal paths are proven absent.

### 3.6 JDBC statement preparation

The CPU profile shows `ClientParser.parameterParts` and `ClientPreparedStatement.<init>` for every statement. The
datasource URL in `application.properties` sets no statement caching, and no `hibernate.jdbc.batch_size` is set.
Evaluate MariaDB Connector/J `cachePrepStmts` / `useServerPrepStmts` and Hibernate `hibernate.jdbc.batch_size` with
`hibernate.order_inserts`. This is an application-wide setting: measure a normal request mix as well as the replay.

### 3.7 MariaDB query cache

Every replay write invalidates the cached results of the touched tables, and the query cache serializes under write
load. Compare a run with `query_cache_type=OFF`. This is a server setting decided per installation; document the
result, change nothing in the repository.

### 3.8 Second-level cache for `Security`

`Security` is not `@Cacheable`, while `Assetclass` and `Stockexchange` are. Hibernate loads securities by id wherever
they are not fetch-joined (hierarchy members, holding rows). Weigh the gain against the frequent `securitycurrency`
updates of the price feeds, which would evict the entries constantly; adopt only if the replay gain survives a run
during an intraday price update.

### 3.9 Parsed tax expressions

`TaxEvalExEstimator.expression` constructs `new Expression(text, EVALEX)` and resolves `getUsedVariables()` on every
estimate, which parses the rule text each time. EvalEx 3.8 exposes `getAbstractSyntaxTree()` and
`evaluateSubtree(ASTNode)`. Cache the parsed tree and the used variable names per rule text, per run or per thread
(`Expression` is not thread-safe), and evaluate a fresh `Expression` against the cached tree. Confirm first that a
shared `ASTNode` is not mutated during evaluation.

## 4. Decisions

| Topic | Decision |
|---|---|
| Order | §3.1 → §3.2 → §3.3 → §3.4, then §3.5–§3.9 as investigations; §3.4 may go first because it is independent of the replay and benefits every tenant |
| Acceptance | a change is kept only with an empty identity diff (§2.4) and a measured gain in the run log (§2.2) |
| Event entries | the counter is kept in memory; entries are not buffered into one `saveAll` per day. About 900 events over 1720 days make the gain small, and a buffer would lose the entries of a day whose run fails |
| Memo scope | bound to the `SimulationLedgerCache` scope, never shared across runs, threads or tenants |
| Missing currency pairs | never cached in a run (§3.2) and looked up on demand on the booking path (§3.4) |
| Server settings | §3.7 is documented, not changed in the repository |

## 5. Verification

- For every change: the reference run before and after, the identity diff with zero differences (§2.4), the run log
  row (§2.2), and SELECTs per trading day (§2.3).
- Unit tests without a Spring context: `SimulationLedgerCacheTest`, `AlgoReplayMarketDataTest`,
  `AlgoReplayCustodyServiceTest`, `AlgoHistoricalValuationServiceTest`, `AlgoReplayStateTest` and the other
  `AlgoReplay*Test` classes in `grafioschtrader-server/src/test/java/grafioschtrader/service/`.
- `AlgoHistoricalReplayIntegrationTest` (`@GTIntegrationTestContext`, isolated fixture) for §3.1 and §3.3.
- §3.4: a regression test against the test database that books into a foreign-currency cash account and a security
  with a split, then compares the incrementally maintained holding rows with a full rebuild.
