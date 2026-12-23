# ISIN Change as a Transfer of the Cost Basis — Specification

**Code baseline:** backend 0.41.0, highest Flyway script
`V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql` (test copy `V31__merger_security_action.sql`).

## 1. Goal

Applying an ISIN change, with or without a (reverse) split, books a sale of the old and a purchase of the new security
per securities account. Nothing is traded on a market, yet the sale realizes a gain or loss against the original cost,
and the new security starts with one purchase at the price and date of the change. The original purchase dates, costs
and exchange rates are lost for every report except the German tax help.

After this change the two bookings remain, but they are a **transfer out** and a **transfer in**:

- the transfer out realizes nothing and hands over the cost basis;
- the transfer in continues the purchases of the old security with their dates, costs and exchange rates, only the
  units are converted;
- the gain or loss accrued up to the change disappears from the old security and shows in the new one, unrealized until
  the new security is sold;
- the bookings are labelled as what they are and can only be removed by reversing the security action.

Example used throughout: old security A, new security B, both in USD, main currency CHF, ratio 5 : 1.

| Booking | Units | Price | Cost USD | USD/CHF | Cost CHF |
|---|---|---|---|---|---|
| Purchase A 1 | 100 | 10 | 1000 | 0.90 | 900 |
| Purchase A 2 | 50 | 16 | 800 | 0.95 | 760 |
| Pair at close 8 (rate 0.92) | 150 A → 30 B | 8 → 40 | 1200 market value | 0.92 | 1104 |

| Result | Booked as sale and purchase | Booked as transfer |
|---|---|---|
| Realized on A | −600 | 0 |
| Cost of the 30 B | 1200 | 1800 |
| Unrealized on B at price 40 | 0 | −600 |

## 2. Decisions

| # | Decision | Choice |
|---|---|---|
| 1 | Number of bookings | Two per securities account. The successor is another security with its own prices, holdings and splits. |
| 2 | Marker of the bookings | Two new values of `SecurityActionRole`. `TransactionType` stays `ACCUMULATE` (4) and `REDUCE` (5). |
| 3 | Why no new `TransactionType` | The holding and cash queries, two stored procedures and about 55 Java classes select unit movements by the values 4 and 5. The legs do move units and must stay in all of them (§5). |
| 4 | Gain accrued before the change | Belongs to the new security in every report that is based on cost. |
| 5 | Reports based on market value over time | Keep the market value at the change as the flow between the two securities (§6.5). |
| 6 | Existing applications | Receive the roles by migration, so past reports change retroactively. |
| 7 | Pairs the user entered | Treated like system pairs once linked. A cash difference between the two bookings is realized (§6.4). |
| 8 | Fraction settled in cash | Remains an ordinary, editable sale of the successor, now against the transferred cost. |
| 9 | Mergers | Unchanged: no role, sale and purchase. The cash part makes a merger partly a real disposal. |
| 10 | Transfers between securities accounts | Unchanged. |
| 11 | German tax help | Its figures do not change. It carries the lots over already. |

## 3. Data model

### 3.1 Role

`grafioschtrader.types.SecurityActionRole` gets two values and two predicates:

```java
SPIN_OFF_SALE((byte) 1), SPIN_OFF_REPURCHASE((byte) 2), SPIN_OFF_CHILD((byte) 3),
EXCHANGE_OUT((byte) 4), EXCHANGE_IN((byte) 5);

public boolean isSpinOff()  { return value <= 3; }
public boolean isExchange() { return value >= 4; }
```

| Role | Transaction type | Security | `con_id_transaction` |
|---|---|---|---|
| `EXCHANGE_OUT` | `REDUCE` | old | the transfer in |
| `EXCHANGE_IN` | `ACCUMULATE` | new | the transfer out |

Both carry `id_security_action_app`. The column `transaction.security_action_role` exists. No table and no column is
added, so `ExportDefinition` and the entity limits are not affected.

Units, price, amounts, cash account and time of the bookings stay as they are. The amounts of a system pair cancel out
on the cash account, so holdings and cash balances need no rebuild.

### 3.2 Migration

The change ships with V0.41.1. The migration is a new script `V0_41_1__isin_change_exchange_legs.sql`, mirrored in the
test migration `V32__isin_change_exchange_legs.sql`. It is created once the GitHub Release of V0.41.0 is published; it
relies on `security_action_app_move` and the merger columns of V0.41.0.

```sql
-- SECTION-BEGIN exchange_leg_role
-- Sale and purchase of an applied ISIN change are the transfer of a position: 4 = EXCHANGE_OUT, 5 = EXCHANGE_IN.
UPDATE transaction s
JOIN transaction b ON b.id_transaction = s.con_id_transaction AND b.con_id_transaction = s.id_transaction
  AND b.id_security_action_app = s.id_security_action_app AND b.id_tenant = s.id_tenant
JOIN security_action_application a ON a.id_security_action_app = s.id_security_action_app AND a.is_reversed = 0
JOIN security_action sa ON sa.id_security_action = a.id_security_action AND sa.action_type = 0
SET s.security_action_role = 4, b.security_action_role = 5
WHERE s.transaction_type = 5 AND b.transaction_type = 4 AND s.id_securitycurrency = sa.id_security_old
  AND s.security_action_role IS NULL AND b.security_action_role IS NULL;
-- SECTION-END exchange_leg_role
```

The security of the purchase is deliberately not compared: in a chain A → B → C the transfer in of A → B can have been
moved on to C. The statement is idempotent. The script also inserts the release note of 0.41.1 in English and German,
which mentions the retroactive change of the realized gains.

### 3.3 Check before the migration

Run read-only against the real database before the script is applied. It lists every pair with the figures that decide
whether §6 covers it:

```sql
SELECT s.id_tenant, s.id_transaction, s.tt_date AS out_date, b.tt_date AS in_date, sa.action_date,
  s.units AS units_out, b.units AS units_in, s.note <=> 'System-Created' AS system_pair,
  ROUND(s.cashaccount_amount + b.cashaccount_amount, 2) AS cash_difference,
  s.id_cash_account <> b.id_cash_account AS other_cash_account,
  (SELECT COUNT(*) FROM transaction o WHERE o.id_security_account = s.id_security_account
     AND o.id_securitycurrency = s.id_securitycurrency AND o.tt_date = s.tt_date
     AND o.transaction_type IN (4, 5) AND o.id_transaction <> s.id_transaction) AS same_day_old
FROM transaction s
JOIN transaction b ON b.id_transaction = s.con_id_transaction AND b.con_id_transaction = s.id_transaction
  AND b.id_security_action_app = s.id_security_action_app
JOIN security_action_application a ON a.id_security_action_app = s.id_security_action_app AND a.is_reversed = 0
JOIN security_action sa ON sa.id_security_action = a.id_security_action AND sa.action_type = 0
WHERE s.transaction_type = 5 AND b.transaction_type = 4 AND s.id_securitycurrency = sa.id_security_old
ORDER BY s.id_tenant, s.tt_date;
```

A system pair with a cash difference other than 0 is examined before the migration is released.

## 4. Booking, linking and reversing

| Place | Change |
|---|---|
| `SecurityActionService.createPair` | Sets `EXCHANGE_OUT` on the sale and `EXCHANGE_IN` on the purchase. `sellFraction` sets no role. |
| `SecurityActionService.adoptSystemPair`, `linkUserPair` | Set both roles together with the application. `adoptSystemPair` also sets the mutual link when it is missing, because §6 finds the partner through it. |
| `SecurityActionService.releaseUserPairs` | Clears the roles together with application and link. |
| `SecurityActionService.applySecurityAction` | The check for spin-off bookings after the action date tests `isSpinOff()` instead of a non-null role. Otherwise a pair of an earlier ISIN change would block the next one of a chain. |
| `SecurityActionService.reverseSecurityAction` | Rejects an application whose legs have `simulationOpening` with `gt.simulation.opening.protected`, as `SpinOffApplyService.reverse` does (§7.3). |
| `TransactionJpaRepositoryImpl.assertNotSpinOffLeg` | Renamed `assertNotSecurityActionLeg`. Editing and deleting a leg is refused; the message depends on the role: `gt.transaction.spinoff.leg.protected` or the new `gt.transaction.exchange.leg.protected`. |
| `MergerLegs` | Class comment: a role marks a leg of a spin-off or an ISIN change. |

A linked pair of the user becomes read-only too. To change its amounts the user reverses the ISIN change, edits the pair
and applies again.

### 4.1 Order within a day

System legs are booked at 12:00. A trade of the old security in the afternoon of the action date still belongs to the
old security, so the transfer out has to follow every trade of its day, and the transfer in has to precede every trade
of the successor on its day. This also applies to pairs the user entered, whose times are not touched.

`Transaction.CALC_ORDER` therefore becomes: transaction date, day phase, time, `calcRank()`, id. The day phase is −1 for
`EXCHANGE_IN`, 1 for `EXCHANGE_OUT` and 0 for every other booking. For all other bookings the order stays the same,
because the date is the leading part of the time. `getTransactionDate()` already falls back to the time for a booking
that is not saved yet.

The order without the day phase is kept as `Transaction.TIME_ORDER` and used by `GermanTaxLotEngine`. That engine walks
all securities in one sequence and places the pair at its sale; a phase would move the sale of a fraction before the
transfer that provides its units.

## 5. SQL that uses transaction types as numbers

The queries below select by the literal values of `TransactionType`. Because the legs keep the types 4 and 5, a query
that moves units or cash stays correct without a change. A query that means "a trade on the market" has to exclude the
legs.

### 5.1 To change

| Query | Change |
|---|---|
| `Transaction.recordReassignedTransactions` (`jpa-named-queries.properties`) | `t.security_action_role IS NULL` becomes `(t.security_action_role IS NULL OR t.security_action_role IN (4, 5))`. In a chain a transfer in dated after the next action date must move on to the next successor; it is moved today because it has no role. `Transaction.reassignTransactionsToNewSecurity` already keeps the application of a connected booking. |
| `Security.getOutsideActiveRangeDetail` | Additionally returns `t.security_action_role AS securityActionRole`, `NULL` in the second part of the `UNION`. `OutsideActiveRangeNoticeComposer` and `SecurityOutsideActiveRangeService` show the label of §8.1 instead of the type. |
| `FeeModelComparisonService.loadBuySellTransactions` (JPQL) | Adds `AND t.securityActionRole IS NULL`: no bank charges a commission for these bookings. This also removes the spin-off legs. |

### 5.2 Unchanged on purpose

| Query in `jpa-named-queries.properties` | Condition | Reason |
|---|---|---|
| `HoldSecurityaccountSecurity.getBuySellTransWithSecuritySplitByIdSecurityaccount`, `…AndSecurity`, `…AndSecurityMargin` | `>= 4 AND <= 5`, sign by `= 4` | The legs move units. |
| `HoldSecurityaccountSecurity.countConsistencyDefects` | `BETWEEN 4 AND 5`, sign by `= 4` | Counterpart of the queries above. |
| `HoldCashaccountBalance.getCashaccountBalanceByTenant`, `…ByCashaccountAndDate`, `…countConsistencyDefects` | `BETWEEN 4 AND 5` as `accumulateReduce` | The amounts belong to the balance. A system pair adds up to 0; a pair of the user may leave a cash settlement. |
| `Historyquote.getHistoryquoteCurrenciesForBuyAndSellByIdTenantAndMainCurrency` | `>= 4 AND <= 5` | The rate of the day of a leg is still needed for the market value flow (§6.5). |
| `Historyquote.getHistoryquoteCurrenciesForIntrFeeBuySellDivByIdTenantAndMainCurrency` | `>= 2 AND <= 6` | As above. |
| `Security.getPossibleMissingFirstInterestByFrequency` | `= 4`, earliest date; `= 6` for interest | The transfer in is the first day from which the successor can pay interest. Interest before that day is booked on the old security. |
| `ImportTransactionPos.getIdTransactionPosWithPossibleTransactionByIdTransactionPos`, `…Head` | type of the import position equals the type of the booking | An imported bank statement of the ISIN change is recognized as a possible duplicate of the leg. |
| `Transaction.findFxAccountObservations` | `IN (4, 5, 6)` and a currency pair | A system pair of an ISIN change has no currency pair. A pair of the user with one documents a real conversion. |
| `Transaction.revertReassignedTransactions`, `Transaction.deleteReassignedTransactionRecords` | no type | They work on `security_action_app_move`. |

The remaining named queries with type literals use 0, 1, 2, 3, 6 or 7 and never see a leg:
`Currencypair.getHoldCashaccountOutDatetedCurrencypairs`, the `HoldCashaccountDeposit.*` queries,
`Transaction.getTransactionWhyHistoryquoteYounger`, `Transaction.findFxTransferObservations`, the `Transaction.find*Fees*`
queries, `Dividend.getIdSecurityForPeriodicallyUpdate`,
`Historyquote.getHistoryquoteCurrenciesForDividendsByIdTenantAndMainCurrency` and
`Security.getPossibleMissingDivInterestByFrequency` / `…DividentsByDividendTable`.

Outside that file:

| Place | Condition | Result |
|---|---|---|
| Stored procedures `holdSecuritySplitTransaction`, `holdSecuritySplitMarginTransaction` | `>= 4 AND <= 5`, sign by `= 4` | Unchanged, the legs move units. |
| `TransactionJpaRepository.getSecurityAccountTransactionsByTenant` | `>= 4 AND <= ?2` | Unchanged. `SecurityTransactionCostReport` only keeps bookings with costs, which a system pair does not have. |
| `AlgoTradingRepository.assignMarginCloses` | `IN (4, 5)` by connected booking | Unchanged. The method has no caller; it is meant for the closes of a margin position. |

`jpa-named-queries.properties` of `grafiosch-server-base` contains no query on `transaction`.

## 6. Calculation

### 6.1 Dispatch

`SecurityCalcService.calcTransactions` and `calcSingleSecurityTransaction` branch on `getSecurityActionRole() != null`
into `SecurityGeneralCalc.calcSpinOffPosition`. They now distinguish three cases: no role, `isSpinOff()`, and
`isExchange()` with the new method `SecurityGeneralCalc.calcExchangePosition`. The `switch` over the role in
`calcSpinOffPosition` and in `GermanTaxLotEngine.SpinOffGroupLegs.add` has no default branch and ignores an unknown role
silently, so no exchange leg may reach them.

`SpinOffContext` becomes `SecurityActionContext`, because it now serves both. All callers of
`SecurityCalcService.spinOffContext(...)` already create one context per report run and pass it through; the method is
renamed `securityActionContext(...)`.

Accrued interest a user entered on a bond pair (`assetInvestmentValue1`) stays what it is, a separate income row. The
exchange branch calls `createAccruedInterestPostion` and `simulateAccruedInterest` in the same places as the ordinary
branch.

### 6.2 Transfer out

For a leg with units $u$ (in the split basis of the report) in securities account $k$:

1. Take the cost $C$ and the consumed lots with the method of the account, exactly like a sale: from the ledger through
   `reduceFromLedger`, or for average cost $C = u \cdot \text{averageCost()} / \text{averageUnits()}$.
2. Reduce `adjustedCostBase` by $C$ and `units` by $u$.
3. Realize only the cash difference $D$ of §6.4, which is 0 for a system pair:
   `transactionGainLoss = D` (null when 0), `gainLossSecurity += D`. No percentage.
4. Set `transactionCostBase = C` and `transactionConsumedLots`.
5. Store the result as `TransferredCost(cost, costMC, lots, incomplete)` in the context, keyed by the id of the leg.

Taking the cost by method also covers a pair of the user that does not close the whole position.

### 6.3 Transfer in

The transfer in reads the `TransferredCost` of its connected transfer out from the context. If it is not there yet, the
context replays the old security once and fills the entries of all its transfers out:

- The history is loaded with `TransactionJpaRepository.findByIdTenantAndIdSecurity`, restricted to the accounts of the
  context. The security is the one of the transfer out, not `security_action.id_security_old`; both are the same today,
  but the link of the legs is what defines the transfer.
- The replay runs in `CALC_ORDER` through `calcTransactions` and ends with the last transfer out. It is **not** cut at
  the date of the report: in a pair of the user the purchase can be dated up to ten days before the sale. The split basis
  stays the `untilDate` of the currency map.
- Missing rates of the old security are added like `spinOffParentRates` does it.
- Older roles in that history are resolved by the same context. A chain A → B → C, a spin-off before or after the
  change and a mix of both therefore work by recursion.

With the units $n$ of the leg in the split basis of the successor and $u$ of the transfer out:

- each lot gets `units · n / u`; the last lot takes the rounding remainder so that the lots add up to $n$;
- cost, `transactionTime`, exchange rate and `incomplete` stay unchanged;
- `idTransaction` is the transfer in, `originIdTransaction` the original purchase
  (`lot.originIdTransaction ?? lot.idTransaction`);
- lots with the same `originIdTransaction` are merged: units and cost are added, the rate is weighted by cost.
  `SecurityPositionSummary.removeSpinOffCost` and `SecurityPositionSeries.LotKey` identify a lot by the pair of both
  ids, which must be unique;
- lots enter the ledger through `insertByTime`, so FIFO and LIFO follow the original purchase dates;
- `adjustedCostBase += C`, `units += n`, `transactionCostBase = C`. Under average cost no lots are created.

For the example, sales of 10 B at 50 give:

| Method | Cost | Gain |
|---|---|---|
| Average cost | 600 | −100 |
| FIFO (20 units from purchase 1 at cost 1000) | 500 | 0 |
| LIFO (10 units from purchase 2 at cost 800) | 800 | −300 |

If the connected leg cannot be found, both roles are calculated as ordinary sale and purchase at their booked price, the
purchase is marked `incomplete`, and a warning is logged.

### 6.4 Cash difference of a pair the user entered

A bank may settle a fraction in cash or charge a fee within the pair. With the net proceeds of the transfer out after
costs $P$ and the cost of the transfer in including costs $B$, both in the currency of the securities, which an ISIN
change requires to be equal:

$$D = \text{round}(P - B)$$

$D$ is realized on the transfer out. The whole cost $C$ goes to the successor, as the German tax help does it. For any
price, realized plus unrealized result of both securities together then equals the money received minus the money paid
plus the market value.

Example: 152 A bought for 1820, sold at 8 with a fee of 5, so $P = 1211$; purchase of 30 B at 40, so $B = 1200$. The
result is $D = 11$, and 30 B with a cost of 1820.

The transfer out loads its partner through the context, so that $D$ is known when only the old security is evaluated.

### 6.5 Flows

`addFlowToCurrencyPosition` feeds two counters that must be treated separately here.

**Market value flow, `positionFlow`.** The transfer out books $-P$, the transfer in $+B$. The performance per period and
the drawdown compare market values of days, and a flow at historical cost would show the accrued gain of years as the
return of one day. In the period report the old security keeps the performance of the days it was held.

**Currency attribution, `netInvestedSC` and `netInvestedMC`.** These move at historical cost, so that the currency result
of the new security refers to the original purchase rates:

| Leg | `netInvestedSC`, `transactionFlowSC` | `netInvestedMC` |
|---|---|---|
| Transfer out | $-(C + D)$ | $-(C_{MC} + D \cdot r_{out})$ |
| Transfer in | $+C$ | $+C_{MC}$ |

$C_{MC}$ is the sum of `cost · exchangeRate` of the moved lots. For average cost, `SecurityPositionSummary` gets the
field `averageCostMC`, maintained like `averageCost()`: a purchase adds cost times its rate, a sale and a transfer out
remove the proportional share, `SPIN_OFF_SALE` removes the share of the moved cost, `SPIN_OFF_CHILD` adds
`Allocation.childInvestedMC`. If a rate is missing, the rate on the day of the transfer out is used for that part on both
sides. A security in the main currency books no currency flow, as today.

`SecurityTransactionPosition` derives the currency result of a single row from `flowSC` and the rate of that row. For the
two legs it uses the quotient of `netInvestedMC` and `netInvestedSC` flow from the table instead, for a system pair the
historical rate $C_{MC} / C$, so that the rows still add up to `gainLossCurrencyMC`.

Example at a report rate of 0.91:

| | Booked as sale and purchase | Booked as transfer |
|---|---|---|
| A | 600 · 0.91 − 556 = −10 | 0 |
| B | 1200 · 0.91 − 1104 = −12 | 1800 · 0.91 − 1660 = −22 |
| Total | −22 | −22 |

### 6.6 Fraction settled in cash

The fraction stays a `REDUCE` of the successor without role. It follows the transfer in by the day phase and is charged
with the transferred cost. Example: 102 A at 10 and 50 A at 16, cost 1820, converted to 30.4 B; 0.4 B sold at 41 gives
16.40. The gain is −7.55 under average cost (cost 23.95) and −3.60 under FIFO (cost 20.00).

## 7. Reports and services

### 7.1 Places that test the role

| Place | Change |
|---|---|
| `RealizedGainCalculator.isSale` | `EXCHANGE_OUT` is a row only when $D \ne 0$, with `units` 0, `costBase` 0 and `proceeds` $D$. It is no system booking, because the money was paid. |
| `RealizedGainCalculator.isSystemBooking` | Remains for transfers between accounts and mergers. An ISIN change no longer adds to `systemBookingCount` and `systemNetMC`. |
| `SecurityPositionSeriesReport.spinOff` | Builds the spin-off side of an event for every non-null role; it needs the exchange case of §7.2. |
| `SecurityPeriodPerformanceReport.recordFlow` | Unchanged, it tests `SPIN_OFF_SALE` and `SPIN_OFF_REPURCHASE` explicitly. |
| `GermanTaxLotEngine.buildEvents` | The three non-null tests become `isSpinOff()`. The pair is still recognized by application and link as `EventType.SWAP`. |
| `SimulationTenantService.copyTransactionsUpToDate` | §7.3 |
| `DisposalPositionCollector.accept` | Counts the units of a leg but does not record it as a trade in `tradeCounter`. |
| `CustodyFeeRegenerationService` | A leg is no trade in `tradesByDate`. |
| `CopyTenantService` | Copies the role with the booking and already restores application and link. Covered by a test. |

Holdings, watchlist, dashboard valuation, transaction list and algorithm gain/loss use the calculation of §6 and need no
change of their own. The dividend report and the Swiss eCH-0196 statement count units only. `BookingData` of the PDF
performance report keeps the booked amounts as contribution, consistent with the period performance.

### 7.2 Chart of a security position

- The record `SecurityPositionSeries.SpinOff` becomes `CostMove` and covers both kinds. `spinOffTransfer` and
  `withParentInvestedMC` supply the main currency amount per original purchase for a transfer in as they do for a
  spin-off child, including the limit `MAX_SPIN_OFF_DEPTH`.
- Transfer out: `invested` loses $C$ and its historical main currency amount, `realized` gains $D$ only. The flow for the
  drawdown stays the market value.
- Transfer in: `purchases` and `invested` gain $C$, in main currency the historical amount. The total performance of the
  new security therefore starts with the result accrued before the change.
- The transfer out normally closes the phase of the old security. On that closing day `totalResult` and
  `totalPerformance` are null: a value would drop to the realized part and look like a loss. `Phase` gets
  `transferredResultSC` $= P - C - D$, the result handed over, and the new remark
  `SecurityPositionSeriesRemark.EXCHANGED_TO_SUCCESSOR` explains the end.
- `PositionEvent` gets `boolean exchange`. The frontend function `positionEventKind` returns the new marker kind
  `EXCHANGE` for it.

### 7.3 Simulation environments

`copyTransactionsUpToDate` copies the application of a booking with a role into the simulation tenant. With exchange
legs this also happens for ISIN changes, so the opening cost basis equals the source tenant. Two rules are added:

- When the cutoff lies between the two legs of a pair of the user, the copied leg has no partner. It loses role and
  application and becomes an ordinary booking; `dropSpinOffRole` is renamed `dropSecurityActionRole`.
- The copied application cannot be reversed (§4).

### 7.4 Interfaces

- MCP: `SecurityTransactionRow` and `CashaccountTransactionRow` get `securityActionRole`; the tool descriptions in
  `GTMcpReadTools` say that `EXCHANGE_OUT` and `EXCHANGE_IN` are no market trades.
- CSV export and PDF receipts keep the words for buy and sell, because they are the import format of GT. Imported into
  another tenant, the pair is an ordinary sale and purchase until the ISIN change is applied there and links it.

## 8. User interface

### 8.1 Label

`Transaction` gets a read-only JSON property (`@JsonProperty(access = READ_ONLY)`):

```java
/** Name shown as the type of the booking: the role of a security action leg, otherwise the transaction type. */
public String getDisplayType() {
  return securityActionRole == null ? getTransactionType().name() : getSecurityActionRole().name();
}
```

The column of the type shows it, with `addColumn(DataType.String, …displayType, 'TRANSACTION_TYPE', …)` and
`TranslateValue.NORMAL`, in `transaction.table.ts`, `transaction-cashaccount-table.component.ts`,
`transaction.security.field.definition.ts` and `tenant-transaction-cost-extended.component.ts`. Spin-off legs then use
their existing texts as well. `TransactionsRenderer` of the PDF report uses the same name. The program logic of the
frontend keeps reading `transactionType`.

`time.series.chart.component.ts` groups its markers by `displayType`, so the two legs get their own legend entry.

The cash account list keeps both rows. Their amounts are part of the running balance, and the label explains them.

### 8.2 Actions

`transactionMenuPermissions`, `handleEditTransaction`, `handleDeleteTransaction` and `getMenuItemsOnTransaction` already
block every booking with a role. Only the type of `Transaction.securityActionRole` in `entities/transaction.ts` is
extended by the two values.

### 8.3 Texts

Application bundle, English and German:

| Key | English | German |
|---|---|---|
| `EXCHANGE_OUT` | Transfer out (ISIN change) | Ausbuchung (ISIN-Änderung) |
| `EXCHANGE_IN` | Transfer in (ISIN change) | Einbuchung (ISIN-Änderung) |
| `gt.transaction.exchange.leg.protected` | This booking belongs to an ISIN change. Reverse the ISIN change under security actions to change or remove the booking. | Diese Buchung gehört zu einer ISIN-Änderung. Machen Sie die ISIN-Änderung unter Wertpapieraktion rückgängig, um die Buchung zu ändern oder zu entfernen. |
| `EXCHANGED_TO_SUCCESSOR` | The position was transferred to the successor. Its result up to that day continues there. | Die Position wurde auf das Nachfolgepapier übertragen. Das bis dahin aufgelaufene Ergebnis wird dort weitergeführt. |

## 9. Delivery

All stages belong to V0.41.1. The migration ships with stage 1; the figures change with stage 2.

| Stage | Content | Accepted when |
|---|---|---|
| 1 | Roles, migration, §4, §5, §8, the `isSpinOff()` tests of §7.1. `isExchange()` still runs the ordinary calculation. | Every report shows the same figures as before; the legs are labelled and cannot be edited or deleted. |
| 2 | §6, realized gains, disposal and custody counters, simulation. | Tests of §10 for the calculation pass. |
| 3 | §7.2, MCP, manual. | The chart of the successor starts with the accrued result; the manual describes the behaviour. |

### 9.1 User manual

The manual describes the present behaviour in several places, which change with stage 3, in German and English:

- `basedata/securityaction/securityisinrename`: steps of applying, price of the pair, pairs the user entered (read-only
  after linking, cash difference), German tax help.
- `reportportfolio/costbasismethod`: the limitation that an ISIN change combines all purchases into one.
- `reportportfolio/realizedgains`: an ISIN change is no system booking any more.
- `reportportfolio/securityperiodperformance`: old and new security remain two rows, each with its own days.

## 10. Tests

The expected figures are calculated by hand from the examples of this document.

**Calculation, on domain objects** (next to `SecurityGeneralCalcCostBasisTest` and `SpinOffAllocatorTest`)

- Average cost, FIFO and LIFO with ratio 5 : 1: cost, lots with original dates and rates, the three sales of §6.3.
- Currency attribution of §6.5: A is 0, B is −22, for average cost and FIFO; the rows add up to the position.
- Fraction of §6.6 and cash difference of §6.4.
- A purchase of A after 12:00 on the action date is transferred; a sale of B before 12:00 on that day has cost.
- Two parent lots with the same origin are merged and survive a later spin-off of B.

**Against the test database** (extends `IsinChangeIntegrationTest`)

- The chain A → B → C with an account on each cost basis method: C carries the lots of A. Reversing both steps restores
  the figures of A.
- A transfer in of the user dated after the action date of the next step moves on to C and is moved back
  (`Transaction.recordReassignedTransactions`).
- ISIN change after a spin-off, and spin-off after an ISIN change.
- Editing and deleting a leg is refused; the fraction can be edited.
- `countConsistencyDefects` of holdings and cash finds nothing after applying and after reversing.
- The migration statement sets the roles of a pair booked without them, leaves a merger and a reassigned booking alone,
  and changes nothing when repeated.
- Copy of a tenant and simulation environment have the same cost basis as the source.
- The German tax report of a tenant with an ISIN change is identical with and without the roles.

**Playwright**: `310-apply-security-action.spec.ts` additionally checks the two labels in the transaction list and that
the context menu offers no action on them.

**Before release**: compare for the affected tenants, before and after, the sum of realized and unrealized result over
the old and the new security together. It must be equal in the currency of the security; in main currency the sum of
security and currency result must be equal.
