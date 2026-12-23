# ISIN Change and Security Transfer with a Preserved Cost Basis — Specification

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

A **security transfer** between two securities accounts of a client is the same case: a sale in the source account and a
purchase in the target account at the closing price, although nothing is sold. It uses the same calculation, and the
accrued gain moves to the target account. Its process stays separate: the dialog, the table `security_transfer` and the
reversal belong to the user, not to a security action. In this document *transfer out* and *transfer in* are the two
legs of either case, *security transfer* is the move between two accounts.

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
| 5 | Two views of the return | Cost based: realized and unrealized result and the chart of the position include the time before the change. Market value based: the performance per period starts for the successor at the market value of the change (§6.6). The chart and the manual say which view they show. |
| 6 | Existing applications | Receive the roles by migration, so past reports change retroactively. |
| 7 | Pairs the user entered | Become a transfer when they are linked to the application and both bookings are on the same day (§3.2). A pair already linked is treated the same way; the German tax help calculates it as an exchange today. A cash difference between the two bookings is realized (§6.5). |
| 8 | Pairs on two different days | Stay an ordinary sale and purchase in every report and for every date. Between the two days the position would otherwise hold its cost twice or not at all, and a report would depend on bookings after its own date. |
| 9 | Fraction settled in cash | Remains an ordinary, editable sale of the successor, now against the transferred cost. |
| 10 | Mergers | Unchanged: no role, sale and purchase, also for a pure exchange of shares. The cash part makes a merger partly a real disposal. |
| 11 | Security transfer | Same calculation, separate process. The accrued gain belongs to the target account. Last stage, which can ship on its own (§9). |
| 12 | Marker of a security transfer | The existing `transaction.id_security_transfer`. It gets no role, because it is no security action, and needs no migration. |
| 13 | Amount of the transferred cost | Results from the chronological calculation of the source in the scope of the report (§6.2). Nothing is stored, so a changed purchase takes effect at once. |
| 14 | Average cost pool | Stays the pool of the report. A report on one account and one on its portfolio can move different amounts, as they show different costs of an ordinary sale today. |
| 15 | Cost basis methods of source and target differ | The method of the source decides which cost leaves, the method of the target how it is kept (§6.8). |
| 16 | Security transfers of the Portfolio Performance import | Unchanged. The import books them without a row in `security_transfer`. |
| 17 | German tax help | The roles change none of its figures. It carries the lots over already. The cash difference of §6.5 appears in the realized gains only; the tax help ignores it, as today. |
| 18 | Margin instruments | Never a transfer. A role on a margin instrument is a data error; the booking stays with `SecurityMarginCalc`. |

## 3. Data model

### 3.1 Role

`grafioschtrader.types.SecurityActionRole` gets two values and two predicates that name their constants, so that a later
role belongs to neither group by accident:

```java
SPIN_OFF_SALE((byte) 1), SPIN_OFF_REPURCHASE((byte) 2), SPIN_OFF_CHILD((byte) 3),
EXCHANGE_OUT((byte) 4), EXCHANGE_IN((byte) 5);

public boolean isSpinOff()  { return this == SPIN_OFF_SALE || this == SPIN_OFF_REPURCHASE || this == SPIN_OFF_CHILD; }
public boolean isExchange() { return this == EXCHANGE_OUT || this == EXCHANGE_IN; }
```

| Role | Transaction type | Security | `con_id_transaction` |
|---|---|---|---|
| `EXCHANGE_OUT` | `REDUCE` | old | the transfer in |
| `EXCHANGE_IN` | `ACCUMULATE` | new | the transfer out |

Both carry `id_security_action_app`. The column `transaction.security_action_role` exists. No table and no column is
added, so `ExportDefinition` and the entity limits are not affected.

Units, price, amounts, cash account and time of the bookings stay as they are. The amounts of a system pair cancel out
on the cash account, so holdings and cash balances need no rebuild.

### 3.2 Which pairs receive the roles

Both roles are set together or not at all. A pair receives them when

- both bookings belong to the client of the application, to the same securities account and to the same day;
- they refer to each other through `con_id_transaction` and carry the same `id_security_action_app`;
- the sale is on the old security, and the purchase on the new one or on a later successor to which
  `security_action_app_move` proves that it was moved;
- both securities have the same currency, which `SecurityActionService` requires for an ISIN change
  (`gt.security.action.successor.currency`), and are no margin instruments.

A linked pair that fails a condition keeps application and link and is calculated as sale and purchase. Its gain stays
in the separate sums for system bookings of the realized gains, as today.

### 3.3 Migration

The change ships with V0.41.1. The migration is a new script `V0_41_1__isin_change_exchange_legs.sql`, mirrored in the
test migration `V32__isin_change_exchange_legs.sql`. It is created once the GitHub Release of V0.41.0 is published; it
relies on `security_action_app_move` and the merger columns of V0.41.0. The script belongs to the stage that activates
the calculation (§9).

```sql
-- SECTION-BEGIN exchange_leg_role
-- Sale and purchase of an applied ISIN change are the transfer of a position: 4 = EXCHANGE_OUT, 5 = EXCHANGE_IN.
UPDATE transaction s
JOIN transaction b ON b.id_transaction = s.con_id_transaction AND b.con_id_transaction = s.id_transaction
  AND b.id_security_action_app = s.id_security_action_app AND b.id_tenant = s.id_tenant
  AND b.id_security_account = s.id_security_account AND b.tt_date = s.tt_date
JOIN security_action_application a ON a.id_security_action_app = s.id_security_action_app
  AND a.id_tenant = s.id_tenant AND a.is_reversed = 0
JOIN security_action sa ON sa.id_security_action = a.id_security_action AND sa.action_type = 0
JOIN security so ON so.id_securitycurrency = s.id_securitycurrency
JOIN security sn ON sn.id_securitycurrency = b.id_securitycurrency AND sn.currency = so.currency
JOIN assetclass ac ON ac.id_asset_class = so.id_asset_class AND ac.spec_invest_instrument NOT IN (4, 5)
SET s.security_action_role = 4, b.security_action_role = 5
WHERE s.transaction_type = 5 AND b.transaction_type = 4 AND s.id_securitycurrency = sa.id_security_old
  AND (b.id_securitycurrency = sa.id_security_new
    OR EXISTS (SELECT 1 FROM security_action_app_move m WHERE m.id_transaction = b.id_transaction))
  AND s.security_action_role IS NULL AND b.security_action_role IS NULL;
-- SECTION-END exchange_leg_role
```

The statement is idempotent. The script also writes the release note of 0.41.1 in English and German, with
`DELETE FROM release_note WHERE version = '0.41.1'` before the inserts. The note mentions the retroactive change of the
realized gains.

### 3.4 Check before the migration

This read-only query is run against the real database before the script is applied. It starts from the active
applications, so that an application without a pair and a pair with a missing or one-sided link appear as well:

```sql
SELECT a.id_tenant, a.id_security_action_app, sa.action_date, s.id_security_account, s.id_transaction AS id_out,
  b.id_transaction AS id_in, s.tt_date AS out_date, b.tt_date AS in_date, s.note <=> 'System-Created' AS system_pair,
  ROUND(s.units * s.quotation - IFNULL(s.transaction_cost, 0) - IFNULL(s.tax_cost, 0)
    - b.units * b.quotation - IFNULL(b.transaction_cost, 0) - IFNULL(b.tax_cost, 0), 2) AS cash_difference,
  EXISTS (SELECT 1 FROM transaction o WHERE o.id_security_account = s.id_security_account
    AND o.id_securitycurrency = s.id_securitycurrency AND o.tt_date = s.tt_date
    AND o.transaction_time > s.transaction_time) AS later_same_day,
  CASE WHEN s.id_transaction IS NULL THEN 'NO_PAIR'
    WHEN b.id_transaction IS NULL OR NOT b.con_id_transaction <=> s.id_transaction
      OR NOT b.id_security_action_app <=> s.id_security_action_app OR b.transaction_type <> 4
      OR b.id_tenant <> a.id_tenant OR NOT b.id_security_account <=> s.id_security_account THEN 'BROKEN_LINK'
    WHEN b.id_securitycurrency <> sa.id_security_new AND NOT EXISTS (SELECT 1 FROM security_action_app_move m
      WHERE m.id_transaction = b.id_transaction) THEN 'OTHER_SECURITY'
    WHEN so.currency <> sn.currency THEN 'CURRENCY'
    WHEN ac.spec_invest_instrument IN (4, 5) THEN 'MARGIN'
    WHEN s.tt_date <> b.tt_date THEN 'TWO_DAYS'
    ELSE 'TRANSFER' END AS result
FROM security_action_application a
JOIN security_action sa ON sa.id_security_action = a.id_security_action AND sa.action_type = 0
LEFT JOIN transaction s ON s.id_security_action_app = a.id_security_action_app AND s.transaction_type = 5
  AND s.id_securitycurrency = sa.id_security_old
LEFT JOIN transaction b ON b.id_transaction = s.con_id_transaction
LEFT JOIN security so ON so.id_securitycurrency = s.id_securitycurrency
LEFT JOIN security sn ON sn.id_securitycurrency = b.id_securitycurrency
LEFT JOIN assetclass ac ON ac.id_asset_class = so.id_asset_class
WHERE a.is_reversed = 0
ORDER BY a.id_tenant, sa.action_date, s.id_security_account;
```

| Row | Meaning |
|---|---|
| `TRANSFER`, system pair, `cash_difference` at most 0.01 | Receives the roles. |
| `TRANSFER`, system pair, larger `cash_difference` | The cause is clarified before the script is released, because a system pair is booked without a difference. |
| `TRANSFER`, pair of the user | Receives the roles. `cash_difference` is the amount realized from then on. |
| `TWO_DAYS`, `CURRENCY`, `MARGIN` | Stays sale and purchase. |
| `BROKEN_LINK`, `OTHER_SECURITY` | Stays sale and purchase. Reversing the ISIN change and applying it again books or links the pair anew. |
| `NO_PAIR` | Valid when the client held no units on the action date and the application only moved later bookings. |
| `later_same_day` = 1 | The old security has bookings after the transfer out on that day (§4.2). |

### 3.5 Security transfers

A security transfer consists of four bookings with the same `id_security_transfer`: sale, purchase, and a withdrawal and
a deposit that settle the two cash accounts. The transfer out is its `REDUCE`, the transfer in its `ACCUMULATE`. They
are found through `TransactionJpaRepository.findByIdSecurityTransfer`; `con_id_transaction` links only the two cash
bookings. The security is read from the bookings, because an ISIN change moves them to the successor while
`security_transfer.id_security` keeps the old security.

Bookings made before stage 4 may have been edited one by one. The two legs form a transfer only when there is exactly
one of each and they agree in client, security, day and units at the precision of `DataBusinessHelper.round`.
Otherwise they are calculated as ordinary sale and purchase. This read-only query lists the transfers with a missing,
doubled or deviating booking; it should return no row before stage 4 ships:

```sql
SELECT st.id_tenant, st.id_security_transfer, st.transfer_date
FROM security_transfer st LEFT JOIN transaction t ON t.id_security_transfer = st.id_security_transfer
GROUP BY st.id_security_transfer
HAVING COUNT(t.id_transaction) <> 4
  OR SUM(t.transaction_type = 5 AND t.id_security_account = st.id_securityaccount_source) <> 1
  OR SUM(t.transaction_type = 4 AND t.id_security_account = st.id_securityaccount_target) <> 1
  OR SUM(t.transaction_type = 0) <> 1 OR SUM(t.transaction_type = 1) <> 1
  OR COUNT(DISTINCT t.id_securitycurrency) <> 1 OR COUNT(DISTINCT t.tt_date) <> 1
  OR MAX(t.units) - MIN(t.units) > 0.00000001 OR MIN(t.id_tenant) <> st.id_tenant OR MAX(t.id_tenant) <> st.id_tenant;
```

## 4. Booking, linking and reversing

| Place | Change |
|---|---|
| `SecurityActionService.createPair` | Sets `EXCHANGE_OUT` on the sale and `EXCHANGE_IN` on the purchase under the conditions of §3.2. `sellFraction` sets no role. |
| `SecurityActionService.adoptSystemPair` | Also sets the mutual link, which an adopted pair can lack, and the roles under the conditions of §3.2. |
| `SecurityActionService.linkUserPair` | Sets the roles under the conditions of §3.2. |
| `SecurityActionService.releaseUserPairs` | Clears the roles together with application and link. |
| `SecurityActionService.applySecurityAction` | The check for spin-off bookings after the action date tests `isSpinOff()` instead of a non-null role. Otherwise a pair of an earlier ISIN change would block the next one of a chain. |
| `MergerLegs` | Class comment: a role marks a leg of a spin-off or an ISIN change. |

### 4.1 Recognizing pairs the user entered

`IsinChangePairDetector` finds the sale that closes the position in the old security and a matching purchase of the new
one, both within ten days of the action date. All bookings count for the position, but only a free booking can be part
of a pair:

- no booking with `idSecurityTransfer`. The outgoing leg of a security transfer closes a position too and carries the
  note `System-Created`; paired with an unrelated purchase of the successor it would hand over its cost twice;
- no booking with `simulationOpening`, with a `securityActionRole` or with an application;
- no booking with a `connectedIdTransaction`, except a system pair without application whose two bookings refer to each
  other. `linkUserPair` then never returns without linking;
- a purchase with a deviation below one unit only when at least one converted unit is expected. For 0.2 expected units
  a purchase of 1 is no match.

An account whose recognized sale lies on or before the action date is not left out of `remainingUnitsByAccount`. Units
bought after that sale and still held on the action date receive a system pair of their own. Only a pair whose sale is
dated after the action date takes its account out, because its units are still in the position of the action date.

If several purchases on the day of the sale match, the assignment is not certain. The closest one is linked, so that no
second pair is booked, but the pair receives no roles.

`SecurityActionApplication` gets the transient `linkedAsTradesCount` next to `alreadyPerformedCount`: the number of
linked pairs that stay sale and purchase. `security-action-treetable.component.ts` shows it after applying with the text
`APPLY_ISIN_CHANGE_LINKED_AS_TRADES`, which names the remedy: reverse the ISIN change, enter both bookings on the same
day and apply again.

### 4.2 Time of the booking

System pairs are booked at 12:00 with the units held at the end of the action date. A purchase of the old security in
the afternoon is therefore part of the units, but follows the transfer out in `Transaction.CALC_ORDER`: the transfer
finds uncovered units, and the units bought stay behind on the old security.

`createPair` and `sellFraction` therefore use the later of 12:00 and the time of the last booking of the old security in
the account on the action date. At the same minute `calcRank()` and the id put the legs behind the bookings of the old
security, and the sale of the fraction behind the transfer in. `CALC_ORDER` stays as it is, for the reports, the units
check and the German tax help alike, so all of them see the same order.

The times of a pair the user entered are not touched. Its sale closes the position at its own time, and a purchase of
the old security later on that day starts a new position.

An existing system pair with a later booking on its day (`later_same_day` in §3.4) keeps its time. Its uncovered units
are marked as incomplete, as today; reversing and applying again corrects it. The same applies to a purchase of the old
security that is entered for that afternoon after the ISIN change was applied.

A dividend of the old security on the action date stays there, because only bookings after the action date move to the
successor.

### 4.3 Reversing an ISIN change

- An application whose legs have `simulationOpening` is refused with `gt.simulation.opening.protected`, as
  `SpinOffApplyService.reverse` does (§7.3).
- The legs of a system pair are recognized by the note `System-Created`, which their protection keeps unchanged. The
  sale of a fraction can be edited, and with a changed note it would stay behind without the units it sold. It is
  therefore recognized without the note: a `REDUCE` with the application, without a connected booking and without a row
  in `security_action_app_move` for this application, on another security than the old one. The rows are read before
  they are deleted.
- Later bookings on the successor that the user entered stay where they are, as today. Until the ISIN change is applied
  again they can lack units; the reports then mark their cost as incomplete.

### 4.4 Protection

`TransactionJpaRepositoryImpl.assertNotSpinOffLeg` is renamed `assertNotSecurityActionLeg`. Editing and deleting a leg
is refused; the message depends on the role: `gt.transaction.spinoff.leg.protected` or the new
`gt.transaction.exchange.leg.protected`. A linked pair of the user becomes read-only too. To change its amounts the user
reverses the ISIN change, edits the pair and applies again. A linked pair without roles stays editable.

The marker that decides about the calculation is set by the server only. `Transaction.idSecurityTransfer` and
`idSecurityActionApp` become `@JsonProperty(access = READ_ONLY)` like `securityActionRole`, and
`prepareTransactionUpdate` takes both from the stored booking, as it does for `simulationOpening`. The services set
them on the entity and are not affected.

### 4.5 Security transfer

| Place | Change |
|---|---|
| `TransactionJpaRepositoryImpl.assertNotSecurityActionLeg` | Also refuses a booking with `idSecurityTransfer`, including the withdrawal and the deposit, with the new message `gt.transaction.security.transfer.protected`. Both callers, editing and deleting, are covered. |
| `TransactionJpaRepository.countTransactionsAfterDate` | Gets the id of the transfer to reverse. Besides ordinary bookings it counts the legs of another transfer in the target account that is dated later, or on the same day with a higher id. A position that has moved on to a third account would otherwise lose the source of its cost. |
| `SecurityActionService.reverseTransfer` and the flag `reversible` | Use this count with the security of the booked transfer in. `reverseTransfer` refuses bookings with `simulationOpening` with `gt.simulation.opening.protected`. |

Creating a transfer, its cash bookings, its amounts and its time stay as they are. `calcRank()` keeps the purchase of a
transfer behind its sale. Units that arrived in an account can be passed on from the following day; the units check
refuses it on the same day.

## 5. SQL that uses transaction types as numbers

The queries below select by the literal values of `TransactionType`. Because the legs keep the types 4 and 5, a query
that moves units or cash stays correct without a change. A query that means "a trade on the market" has to exclude the
legs.

### 5.1 To change

| Query | Change |
|---|---|
| `Transaction.recordReassignedTransactions` (`jpa-named-queries.properties`) | `t.security_action_role IS NULL` becomes `(t.security_action_role IS NULL OR t.security_action_role = 5)`. In a chain a transfer in dated after the next action date must move on to the next successor; it is moved today because it has no role. A transfer out stays with its security. `Transaction.reassignTransactionsToNewSecurity` already keeps the application of a connected booking. |
| `Security.getOutsideActiveRangeDetail` | Additionally returns `t.security_action_role AS securityActionRole`, `NULL` in the second part of the `UNION`. `OutsideActiveRangeNoticeComposer` and `SecurityOutsideActiveRangeService` show the label of §8.1 instead of the type. |
| `FeeModelComparisonService.loadBuySellTransactions` (JPQL) | Adds `AND t.securityActionRole IS NULL`: no bank charges a commission for these bookings. This also removes the spin-off legs and changes the fee comparison of their clients. Stage 4 adds `AND t.idSecurityTransfer IS NULL`. |
| `Transaction.findFxAccountObservations`, `Transaction.findFxTransferObservations` | Stage 4 adds `AND t.idSecurityTransfer IS NULL`. The bookings of a security transfer between currencies carry the closing rate of the day, not a rate of the bank, and would lower the observed exchange markup. |
| `CopyTenantService.copyTransaction` (JPQL) | `ORDER BY t.transactionTime` gets `t.idTransaction` as second key. The copies receive new ids in this order, and the id decides between bookings of the same minute. |

### 5.2 Unchanged on purpose

| Query in `jpa-named-queries.properties` | Condition | Reason |
|---|---|---|
| `HoldSecurityaccountSecurity.getBuySellTransWithSecuritySplitByIdSecurityaccount`, `…AndSecurity`, `…AndSecurityMargin` | `>= 4 AND <= 5`, sign by `= 4` | The legs move units. |
| `HoldSecurityaccountSecurity.countConsistencyDefects` | `BETWEEN 4 AND 5`, sign by `= 4` | Counterpart of the queries above. |
| `HoldCashaccountBalance.getCashaccountBalanceByTenant`, `…ByCashaccountAndDate`, `…countConsistencyDefects` | `BETWEEN 4 AND 5` as `accumulateReduce` | The amounts belong to the balance. A system pair adds up to 0; a pair of the user may leave a cash settlement. |
| `Historyquote.getHistoryquoteCurrenciesForBuyAndSellByIdTenantAndMainCurrency` | `>= 4 AND <= 5` | The rate of the day of a leg is still needed for the market value flow (§6.6). |
| `Historyquote.getHistoryquoteCurrenciesForIntrFeeBuySellDivByIdTenantAndMainCurrency` | `>= 2 AND <= 6` | As above. |
| `Security.getPossibleMissingFirstInterestByFrequency` | `= 4`, earliest date; `= 6` for interest | The transfer in is the first day from which the successor can pay interest. Interest before that day is booked on the old security. |
| `ImportTransactionPos.getIdTransactionPosWithPossibleTransactionByIdTransactionPos`, `…Head` | type of the import position equals the type of the booking | An imported bank statement of the ISIN change is recognized as a possible duplicate of the leg. |
| `Transaction.findFxAccountObservations` | `IN (4, 5, 6)` and a currency pair, for ISIN changes | The types stay; for security transfers see §5.1. A system pair of an ISIN change has no currency pair. A pair of the user with one documents a real conversion. |
| `Transaction.revertReassignedTransactions`, `Transaction.deleteReassignedTransactionRecords` | no type | They work on `security_action_app_move`. |

The remaining named queries with type literals use 0, 1, 2, 3, 6 or 7 and never see a leg:
`Currencypair.getHoldCashaccountOutDatetedCurrencypairs`, the `HoldCashaccountDeposit.*` queries,
`Transaction.getTransactionWhyHistoryquoteYounger`, `Transaction.findFxTransferObservations`, the
`Transaction.find*Fees*` queries, `Dividend.getIdSecurityForPeriodicallyUpdate`,
`Historyquote.getHistoryquoteCurrenciesForDividendsByIdTenantAndMainCurrency` and
`Security.getPossibleMissingDivInterestByFrequency` / `…DividentsByDividendTable`.

Outside that file:

| Place | Condition | Result |
|---|---|---|
| Stored procedures `holdSecuritySplitTransaction`, `holdSecuritySplitMarginTransaction` | `>= 4 AND <= 5`, sign by `= 4` | Unchanged, the legs move units. |
| `TransactionJpaRepository.getSecurityAccountTransactionsByTenant` | `>= 4 AND <= ?2` | Unchanged. `SecurityTransactionCostReport` only keeps bookings with costs, which a system pair does not have. |
| `AlgoTradingRepository.assignMarginCloses` | `IN (4, 5)` by connected booking | Unchanged. The method has no caller; it is meant for the closes of a margin position. |

The legs of a security transfer have the types 4 and 5 as well, so the tables apply to them too. Their withdrawal and
deposit (0 and 1) stay in the balance and deposit queries: they settle the two cash accounts and show the market value
moved between two portfolios as money paid out and paid in.

`jpa-named-queries.properties` of `grafiosch-server-base` contains no query on `transaction`.

## 6. Calculation

### 6.1 Dispatch

`SecurityCalcService.calcTransactions` and `calcSingleSecurityTransaction` branch on `getSecurityActionRole() != null`
into `SecurityGeneralCalc.calcSpinOffPosition`, whose `switch` ignores an unknown role and still books its flow. They
distinguish these cases instead:

| Case | Calculation |
|---|---|
| Margin instrument | `SecurityMarginCalc`, whatever the role |
| No role and no valid security transfer (§3.5) | ordinary, as today |
| `isSpinOff()` | `calcSpinOffPosition` |
| `isExchange()` with a valid partner, or valid security transfer | the new `SecurityGeneralCalc.calcExchangePosition` |
| `isExchange()` without a valid partner | ordinary sale or purchase at the booked price, marked as incomplete |

The `switch` in `calcSpinOffPosition` and the one in `GermanTaxLotEngine.SpinOffGroupLegs.add` get a default branch that
throws an exception, so that a later role cannot disappear silently.

`SpinOffContext` becomes `SecurityActionContext`, because it now serves both, and `spinOffContext(...)` becomes
`securityActionContext(...)`. Its method `partnerOf(leg)` finds the other leg, through `con_id_transaction` for an ISIN
change and through `id_security_transfer` for a security transfer. For an ISIN change the partner is valid when it
refers back and has the other role, the same client, securities account and day; for a security transfer §3.5 applies.
The calculation, the realized gains and the counters of §7.1 all use this method, so a pair that is calculated as a sale
also appears as a sale. A report uses one context for all its securities; `calcSingleSecurityTransaction` without a
context creates one per booking and is not used for a report with exchange legs.

Accrued interest a user entered on a bond pair (`assetInvestmentValue1`) stays what it is, a separate income row, and is
part neither of the cost nor of the cash difference. The exchange branch calls `createAccruedInterestPostion` and
`simulateAccruedInterest` in the same places as the ordinary branch.

### 6.2 Order and scope

**One order for all accounts.** The cost that leaves a pool of average cost depends on the purchases before it, in all
accounts of the pool. `AccountPositionGroupSummaryReport`, `HoldingOpenPositionValuation`, `WatchlistReport` and
`calcTransactions` walk the bookings of all accounts together in `CALC_ORDER`. `SecurityPositionReplay.replay` walks
one account after the other and is changed to the same: it merges the bookings of its accounts and their split maps
first. For a security that several accounts with average cost hold, `SecurityPositionSummaryReport` then shows the same
cost as the other reports; every other figure stays the same.

**Scope.** The context gets the kind of its scope: `TENANT`, `PORTFOLIO` or `SECURITIES_ACCOUNT`. Every caller of
`securityActionContext(...)` states it; it cannot be derived from the set of accounts, because a portfolio may have a
single account. The *pool* of an account is, by kind, all accounts of the client, the accounts of its portfolio, or the
account alone. The filter of the accounts to list in `RealizedGainCalculator` is no scope: that report calculates
with `TENANT` and filters afterwards.

**Effective methods.** The context holds the `CostBasisMethods` of the report. A method that the realized gains impose
on all accounts therefore also applies when the history of a source is calculated.

**One result per transfer.** The context stores `TransferredCost(cost, costMC, lots, incomplete, rateEstimated)` by the
id of the transfer out and the pool of its account. Both legs read this entry. Three rules keep it independent of the
order in which a report visits securities and accounts:

- The entry results from the bookings of the pool up to and including the transfer out in `CALC_ORDER`. The report
  itself and a replay for a transfer in walk the same bookings in the same order and arrive at the same amount.
- `allocations` of the spin-offs is keyed by application and pool instead of the application alone, and
  `SpinOffContext.inScope` uses the pool of the leg. A replay with other accounts does not overwrite the allocation of
  the report.
- An entry in calculation is marked. Each request leads to an earlier booking, so a position that moves from X to Y and
  back to X resolves in two different entries. A request for an entry that is still being calculated is a data error:
  both legs are calculated without a partner.

### 6.3 Transfer out

For a leg with units $u$ (in the split basis of the report) in securities account $k$:

1. Take the cost $C$ and the consumed lots with the method of the account, exactly like a sale: from the ledger through
   `reduceFromLedger`, or for average cost $C = u \cdot \text{averageCost()} / \text{averageUnits()}$.
2. Units that no purchase covers take their share of the booked value as cost, as an ordinary sale does. This also
   applies to average cost for the units beyond the pool, so that an empty pool causes no division by zero. They form an
   own lot in `TransferredCost` with that cost, the time of the transfer out and `incomplete`.
   Example: 100 units at a booked value of 12 each, 80 of them bought at 10, give $C = 800 + 240 = 1040$ and a lot of 20
   units with a cost of 240.
3. Reduce `adjustedCostBase` by $C$ and `units` by $u$.
4. Realize only the cash difference $D$ of §6.5, which is 0 for a system pair:
   `transactionGainLoss = D` (null when 0), `gainLossSecurity += D`. No percentage.
5. Set `transactionCostBase = C`, `transactionConsumedLots` and the mark for an incomplete cost basis.

### 6.4 Transfer in

The transfer in reads the entry of its transfer out. It is normally the first to ask for it, because a report of the new
security alone never walks the old one. The context then replays the old security:

- The history is loaded once per security with `TransactionJpaRepository.findByIdTenantAndIdSecurity` and restricted to
  the pool. The security is the one of the transfer out, not `security_action.id_security_old`; both are the same today,
  but the link of the legs is what defines the transfer.
- The replay runs through `calcTransactions` into a summary of its own and ends with the booking of the transfer out,
  identified by its id. Both legs are on the same day, so it never reads a booking after the date of the report. The
  split basis is the `untilDate` of the currency map.
- Transfers and spin-offs in that history are resolved by the same context. A chain A → B → C, a spin-off before or
  after the change and a mix of both therefore work by recursion.

With the units $n$ of the leg in the split basis of the successor and $u$ of the transfer out:

- each lot gets `units · n / u`; the last covered lot takes the rounding remainder. Afterwards the units of the lots add
  up to $n$ and their costs to $C$;
- cost, `transactionTime`, exchange rate and `incomplete` stay unchanged;
- `idTransaction` is the transfer in, `originIdTransaction` the original purchase
  (`lot.originIdTransaction ?? lot.idTransaction`), null for the uncovered lot;
- lots with the same `originIdTransaction` are merged: units and cost are added, the rate is weighted by cost, or by
  units when the cost is 0. `SecurityPositionSummary.removeSpinOffCost` and `SecurityPositionSeries.LotKey` identify a
  lot by the pair of both ids, which must be unique;
- lots enter the ledger through `insertByTime`, so FIFO and LIFO follow the original purchase dates. For equal times
  `insertByTime` compares the id of the original purchase, which makes the order independent of the insertion;
- `adjustedCostBase += C`, `units += n`, `transactionCostBase = C`. Under average cost no lots are created.

For the example, sales of 10 B at 50 give:

| Method | Cost | Gain |
|---|---|---|
| Average cost | 600 | −100 |
| FIFO (20 units from purchase 1 at cost 1000) | 500 | 0 |
| LIFO (10 units from purchase 2 at cost 800) | 800 | −300 |

### 6.5 Cash difference of a pair the user entered

A bank may settle a fraction in cash or charge a fee within the pair. $P$ is the proceeds of the transfer out and $B$
the cost of the transfer in, with the same price, tax and cost components as an ordinary sale and purchase
(`securitiesNetPrice` and `transactionTaxCost`), without accrued interest. Both are in the common currency of the
securities; the amounts of the cash accounts are not used, because they can contain an exchange rate and a rounding.

$$D = \text{round}(P - B) \quad \text{to the precision of the security currency}$$

$D$ is realized on the transfer out. The whole cost $C$ goes to the successor, as the German tax help does it. For any
price, realized plus unrealized result of both securities together then equals the money received minus the money paid
plus the market value.

Example: 152 A bought for 1820, sold at 8 with a fee of 5, so $P = 1211$; purchase of 30 B at 40, so $B = 1200$. The
result is $D = 11$, and 30 B with a cost of 1820.

`partnerOf` loads the other leg, so that $D$ is known when only the old security is evaluated.

### 6.6 Flows

`addFlowToCurrencyPosition` adds one amount to `positionFlow` and to `netInvestedSC`, and multiplies it by the rate of
the booking for `netInvestedMC`. A transfer needs three different amounts, so `calcExchangePosition` books the counters
itself.

**Market value flow, `positionFlow`.** The performance per period and the drawdown compare market values of days. A flow
at historical cost would show the accrued gain of years as the return of one day. In the period report the old security
keeps the performance of the days it was held.

**Currency attribution, `netInvestedSC` and `netInvestedMC`.** These move at historical cost, so that the currency
result of the new security refers to the original purchase rates. With $r_{out}$ and $r_{in}$ as the rates of the two
bookings into the main currency:

| Leg | `positionFlow` | `netInvestedSC`, `transactionFlowSC` | `netInvestedMC`, `transactionFlowMC` |
|---|---|---|---|
| Transfer out | $-P$ | $-(C + D)$ | $-(C_{MC} + P \cdot r_{out} - B \cdot r_{in})$ |
| Transfer in | $+B$ | $+C$ | $+C_{MC}$ |

For a system pair $D = 0$ and both rates are equal, so that only the historical cost moves. A pair of the user can carry
two rates of the bank. Example: sale and purchase at 1200 USD each, at 0.90 and 0.95. Then $D = 0$, but the client paid
60 CHF, and the currency result of A is −60 CHF.

A single row gets its currency result as `flowSC · reportRate − flowMC`. `SecurityPositionSummary` gets
`transactionFlowMC` and `SecurityTransactionPosition` the field `flowMC`, for all bookings; for an ordinary booking it
is the flow times the rate of the booking, which gives the result of today. The rate shown in the row remains the one of
the booking. A security in the main currency books no currency flow, as today.

**Historical cost in main currency.** $C_{MC}$ is the sum of `cost · exchangeRate` of the moved lots. For average cost
`SecurityPositionSummary` gets `adjustedCostBaseMC`, `ledgerCostMC` and `averageCostMC()` as their difference, in the
same form as `averageCost()` and changed at the same places as `adjustedCostBase` and `ledgerCost`: purchase, sale,
the two spin-off legs that move cost, and both transfer legs. A hypothetical sale changes nothing.

`SpinOffAllocator.averageCost` fills `Allocation.childInvestedMC` with the rate of the day of the spin-off. The value
has no reader yet and becomes the proportional share of `averageCostMC()`: a cost of 1000 USD bought at 0.80 with 20 %
allocated to the child gives 160 CHF for the child and 640 CHF for the parent. The flows of the spin-off legs stay at
market value.

**Missing exchange rate.** `SecurityCalcService.spinOffParentRates` gives up the main currency when a single rate is
missing. It keeps the known rates instead. A purchase without a rate uses the rate of the day of the transfer out or of
the spin-off, on both sides, and the row is marked with `rateEstimated` (text `EXCHANGE_RATE_ESTIMATED`); the lot itself
keeps the rate null. If this rate is missing too, the amounts in main currency are left out as today. The calculation in
the currency of the security does not depend on it.

Example at a report rate of 0.91:

| | Booked as sale and purchase | Booked as transfer |
|---|---|---|
| A | 600 · 0.91 − 556 = −10 | 0 |
| B | 1200 · 0.91 − 1104 = −12 | 1800 · 0.91 − 1660 = −22 |
| Total | −22 | −22 |

### 6.7 Fraction settled in cash

The fraction stays a `REDUCE` of the successor without role. It follows the transfer in and is charged with the
transferred cost. Example without other units of B: 102 A at 10 and 50 A at 16, cost 1820, converted to 30.4 B; 0.4 B
sold at 41 gives 16.40. The gain is −7.55 under average cost (cost 23.95) and −3.60 under FIFO (cost 20.00).

The sale takes its cost from the whole position in the account by the method of the account. If the account already held
an older purchase of B at 25, FIFO takes the 0.4 B from it, with a cost of 10 and a gain of 6.40.

### 6.8 Security transfer

§6.2 to §6.4 and §6.6 apply with $n = u$. $D$ is 0, and `netInvestedMC` moves by $C_{MC}$ alone. Both are set, not
calculated from the amounts, which are rounded in the currencies of the two cash accounts.

**The cost comes from another account.** A report on the target portfolio does not contain the source account. The
replay of the transfer in uses the pool of the **source** account for the kind of scope, so the cost added in the report
on the target portfolio equals the cost removed in the report on the source portfolio. For a source with FIFO or LIFO
this is its own ledger.

Example: accounts X and Y belong to the same portfolio and use average cost.

| Day | Booking | Units in the portfolio | Cost in the portfolio |
|---|---|---|---|
| 1 | X buys 100 at 10 | 100 | 1000 |
| 2 | Y buys 100 at 30 | 200 | 4000 |
| 3 | X transfers 100 to another portfolio | 100 | 2000 |

The report on the portfolio moves 2000, the report on account X alone 1000. A purchase of Y on day 4 changes neither.

**The methods can differ**, because the method is a setting of the portfolio.

| Source | Target | Result in the target account |
|---|---|---|
| FIFO or LIFO | FIFO or LIFO | The moved lots with their dates, costs and rates. |
| FIFO or LIFO | Average cost | The sum of the cost enters the pool. |
| Average cost | Average cost | The moved share of the pool enters the pool. |
| Average cost | FIFO or LIFO | One lot with the cost $C$, the rate $C_{MC} / C$ and the date of the transfer. The pool knows no single purchases. With a cost of 0 the rate is the one of the day of the transfer. |

**Both legs can be in the same position.** In a report on the whole client the transfer changes neither cost nor units,
and with it neither the realized nor the unrealized result.

Example: the 150 A of §1 are transferred at the close of 8. Nothing is realized in the source account (instead of −600),
and the target account holds 150 A with a cost of 1800. A later sale of 60 A at 12 in the target account gives:

| Source → target | Cost | Gain |
|---|---|---|
| Booked as sale and purchase | 480 | 240 |
| FIFO → FIFO | 600 | 120 |
| LIFO → LIFO | 900 | −180 |
| Average cost → FIFO | 720 | 0 |

## 7. Reports and services

### 7.1 Places that test the role

| Place | Change |
|---|---|
| `RealizedGainCalculator.isSale` | Excludes every booking with a role today. A leg without a valid partner is a sale. `EXCHANGE_OUT` with $D \ne 0$ is an own kind of row: `units` 0, `costBase` 0, `proceeds` and `gainLoss` $D$, no percentage, no consumed lots. A negative $D$ is a charge. It is no system booking, because the money was paid. |
| `RealizedGainCalculator.isSystemBooking` | Remains for mergers, for linked pairs without roles, and until stage 4 for security transfers. |
| `SecurityPositionSeriesReport.spinOff` | Builds the spin-off side of an event for every non-null role; it needs the exchange case of §7.2. |
| `SecurityPeriodPerformanceReport.recordFlow` | Unchanged, it tests `SPIN_OFF_SALE` and `SPIN_OFF_REPURCHASE` explicitly. |
| `GermanTaxLotEngine.buildEvents` | The three non-null tests become `isSpinOff()`. The pair is still recognized by application and link as `EventType.SWAP`. |
| `SimulationTenantService.copyTransactionsUpToDate` | §7.3 |
| `DisposalPositionCollector.accept` | Counts the units of a leg but does not record it as a trade in `tradeCounter`. |
| `CustodyFeeRegenerationService` | A leg is no trade in `tradesByDate`. |
| `CopyTenantService` | Copies the role with the booking and already restores application, link and `security_action_app_move`. |

With stage 4 the same applies to the legs of a security transfer: `RealizedGainCalculator.isSale` skips the transfer
out, and `DisposalPositionCollector` and `CustodyFeeRegenerationService` do not count the legs as trades.
`CopyTenantService` and `GermanTaxLotEngine` (`EventType.MOVE`) already treat the transfer as one event.

Holdings, watchlist, dashboard valuation, transaction list and algorithm gain/loss use the calculation of §6 and need no
change of their own apart from the kind of scope. The dividend report and the Swiss eCH-0196 statement count units
only. `BookingData` of the PDF performance report keeps the booked amounts as contribution, consistent with the period
performance. The performance of a portfolio does not change either, because a security transfer still moves the market
value between the cash accounts.

### 7.2 Chart of a security position

- The record `SecurityPositionSeries.SpinOff` becomes `CostMove` and covers both kinds. `spinOffTransfer` and
  `withParentInvestedMC` supply the main currency amount per original purchase for a transfer in as they do for a
  spin-off child, including the limit `MAX_SPIN_OFF_DEPTH`.
- Transfer out: `invested` loses $C$ and its historical main currency amount, `realized` gains $D$ only. The flow for
  the drawdown stays the market value.
- Transfer in: `purchases` and `invested` gain $C$, in main currency the historical amount. The total performance of the
  new security therefore starts with the result accrued before the change. The new remark
  `SecurityPositionSeriesRemark.INCLUDES_PREDECESSOR` says so, because the figure is no return since the change.
- The transfer out normally closes the phase of the old security. On that closing day `totalResult` and
  `totalPerformance` are null: a value would drop to the realized part and look like a loss. `Phase` gets
  `transferredResultSC` $= P - C - D$, the result handed over, and the new remark `EXCHANGED_TO_SUCCESSOR` explains the
  end.
- `PositionEvent` gets `boolean exchange`. The frontend function `positionEventKind` returns the new marker kind
  `EXCHANGE` for it.

A security transfer uses `CostMove` too. The chart calculates each account on its own, so its context has the scope
`SECURITIES_ACCOUNT`.

- Both accounts in the scope of the chart: `invested`, `purchases`, `realized` and `totalResult` continue without a
  jump. The remark `INTERNAL_TRANSFER`, which explains the restart at the transfer value, is removed.
- Only the source account in the scope: as the transfer out above, with the remark `TRANSFERRED_TO_ACCOUNT`. If another
  account of the scope still holds the security, the phase continues; `purchases` then loses $C$ as well, so that the
  total performance refers to the remaining units.
- Only the target account in the scope: as the transfer in above, with the remark `INCLUDES_SOURCE_ACCOUNT`.

### 7.3 Simulation environments

`copyTransactionsUpToDate` copies the application of a booking with a role into the simulation tenant;
`copySpinOffApplication` does not look at the type of the action. With exchange legs this also happens for ISIN changes,
so the opening cost basis equals the source tenant. The method is renamed `copySecurityActionApplication`.

- Both legs are on the same day, so the cutoff never separates them. A leg whose partner is missing for another reason
  loses role and application and becomes an ordinary booking; `dropSpinOffRole` is renamed `dropSecurityActionRole`.
- The copied application cannot be reversed (§4.3).

For a security transfer the copy clears `idSecurityTransfer` today, which would turn the legs into a sale and a
purchase. With stage 4 the row of `security_transfer` is copied into the simulation tenant with the mapped accounts and
bookings, as `CopyTenantService.copySecurityTransfer` does it, and the copied bookings refer to it.
`AlgoReplayRepository.deleteSecurityTransfers` keeps the transfers that opening bookings refer to, like
`deleteSecurityActionApplications` does for the applications.

### 7.4 Interfaces

- MCP: `SecurityTransactionRow` and `CashaccountTransactionRow` get `displayType` (§8.1); the tool descriptions in
  `GTMcpReadTools` say that `EXCHANGE_OUT`, `EXCHANGE_IN`, `SECURITY_TRANSFER_OUT` and `SECURITY_TRANSFER_IN` are no
  market trades.
- CSV export and PDF receipts keep the words for buy and sell and get no `displayType`, because they are the import
  format of GT. Imported into another tenant, the pair is an ordinary sale and purchase until the ISIN change is applied
  there and links it.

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
their existing texts as well. `TransactionsRenderer` of the PDF report uses the same name; the cash bookings of a
security transfer keep their present text there. The program logic of the frontend keeps reading `transactionType`.

`time.series.chart.component.ts` groups its markers by `displayType`, so the two legs get their own legend entry. In the
mobile application `mobile.instrument.transactions.ts` takes its label from `displayType`, and
`mobile.instrument.chart.ts` draws no buy or sell marker for a leg.

With stage 4 `getDisplayType()` returns `SECURITY_TRANSFER_OUT` for `REDUCE` and `SECURITY_TRANSFER_IN` for
`ACCUMULATE` with an `idSecurityTransfer`. It decides by the type, because `SecruityTransactionsReport` removes the
security from the rows of the transaction list. The withdrawal and the deposit keep their type.

The cash account list keeps both rows. Their amounts are part of the running balance, and the label explains them.

### 8.2 Actions

`transactionMenuPermissions`, `handleEditTransaction`, `handleDeleteTransaction` and `getMenuItemsOnTransaction` already
block every booking with a role. Only the type of `Transaction.securityActionRole` in `entities/transaction.ts` is
extended by the two values.

With stage 4 `idSecurityTransfer` is added to the frontend entity. `transactionMenuPermissions` then refuses `edit`,
`delete`, `transfer` and `taxableInterest` for all four bookings, and `standingOrder` for the two legs. The menu of the
withdrawal and the deposit stays, so that a standing order can be created from them; it takes over no transfer id.

### 8.3 Texts

Application bundle, English and German:

| Key | English | German |
|---|---|---|
| `EXCHANGE_OUT` | Transfer out (ISIN change) | Ausbuchung (ISIN-Änderung) |
| `EXCHANGE_IN` | Transfer in (ISIN change) | Einbuchung (ISIN-Änderung) |
| `gt.transaction.exchange.leg.protected` | This booking belongs to an ISIN change. Reverse the ISIN change under security actions to change or remove the booking. | Diese Buchung gehört zu einer ISIN-Änderung. Machen Sie die ISIN-Änderung unter Wertpapieraktion rückgängig, um die Buchung zu ändern oder zu entfernen. |
| `APPLY_ISIN_CHANGE_LINKED_AS_TRADES` | {{count}} pair(s) you entered remain a sale and a purchase, because both bookings are not on the same day or several purchases match. To carry the cost over, reverse the ISIN change, enter both bookings on the same day and apply it again. | {{count}} selbst erfasste Paar(e) bleiben Verkauf und Kauf, weil beide Buchungen nicht am selben Tag liegen oder mehrere Käufe passen. Um den Einstand zu übernehmen, machen Sie die ISIN-Änderung rückgängig, erfassen beide Buchungen am selben Tag und wenden sie erneut an. |
| `EXCHANGED_TO_SUCCESSOR` | The position was transferred to the successor. Its result up to that day continues there. | Die Position wurde auf das Nachfolgepapier übertragen. Das bis dahin aufgelaufene Ergebnis wird dort weitergeführt. |
| `INCLUDES_PREDECESSOR` | Purchases, result and performance include the time before the ISIN change. | Käufe, Ergebnis und Performance schliessen die Zeit vor der ISIN-Änderung ein. |
| `EXCHANGE_RATE_ESTIMATED` | An exchange rate of a purchase is missing. The rate of the day of the transfer was used instead. | Ein Wechselkurs eines Kaufs fehlt. Stattdessen wurde der Kurs vom Tag der Übertragung verwendet. |
| `SECURITY_TRANSFER_OUT` | Transfer out (security transfer) | Ausbuchung (Wertpapiertransfer) |
| `SECURITY_TRANSFER_IN` | Transfer in (security transfer) | Einbuchung (Wertpapiertransfer) |
| `gt.transaction.security.transfer.protected` | This booking belongs to a security transfer. Reverse the transfer under security actions to change or remove the booking. | Diese Buchung gehört zu einem Wertpapiertransfer. Machen Sie den Transfer unter Wertpapieraktion rückgängig, um die Buchung zu ändern oder zu entfernen. |
| `TRANSFERRED_TO_ACCOUNT` | Units were transferred to another securities account. Their result up to that day continues there. | Stücke wurden in ein anderes Depot übertragen. Ihr bis dahin aufgelaufenes Ergebnis wird dort weitergeführt. |
| `INCLUDES_SOURCE_ACCOUNT` | Purchases, result and performance include the time in the previous securities account. | Käufe, Ergebnis und Performance schliessen die Zeit im vorherigen Depot ein. |

The existing texts `REALIZED_GAINS_TOOLTIP` and `SYSTEM_BOOKING_TOOLTIP` name the ISIN change as a system booking. With
stage 3 they name the merger and the linked pair on two days instead, and with stage 4 they lose the security transfer.
`INTERNAL_TRANSFER` is removed with stage 4.

## 9. Delivery

All stages belong to V0.41.1. The roles are written only when every reader understands them. Stages 1 to 3 cover the
ISIN change and leave security transfers as they are. Stage 4 reuses their calculation and can move to a later release
without affecting them.

| Stage | Content | Accepted when |
|---|---|---|
| 1 Groundwork | Values and predicates of the role, dispatch of §6.1 and the `isSpinOff()` tests of §7.1, common order and scope of §6.2, §4.1 without the roles, §4.3, the JSON protection of §4.4, §5.1, comparison of §10. | No booking has a new role. The comparison shows no difference except the average cost of a security held in several accounts in `SecurityPositionSummaryReport`. The fee comparison changes for clients with spin-offs. |
| 2 Calculation | §6.3 to §6.7, realized gains, disposal and custody counters, §7.2, §7.3. | The tests of §10 pass on bookings that receive their roles in the test. The comparison shows no difference to stage 1. |
| 3 Activation | Booking the roles (§4, §4.2), protection of the legs, migration, §7.4, §8, manual. | §3.4 returns no unexplained row. The comparison shows only the shift described in §10. |
| 4 Security transfer | §3.5, §4.5, §6.8 and the parts of §5, §7 and §8 marked with stage 4, manual. | The figures of the whole client do not change through a transfer; source and target portfolio agree on the cost moved; the bookings are protected. |

The figures of past security transfers change retroactively with stage 4, without a migration. The release note mentions
it.

### 9.1 User manual

The manual describes the present behaviour in several places, which change with stage 3, in German and English:

- `basedata/securityaction/securityisinrename`: steps of applying, price of the pair, pairs the user entered (same day,
  read-only after linking, cash difference), pairs on two days, German tax help.
- `basedata/securityaction/merger`: a merger still realizes the gain, also for a pure exchange of shares.
- `reportportfolio/costbasismethod`: the limitation that an ISIN change combines all purchases into one applies only to
  pairs on two days.
- `reportportfolio/realizedgains`: an ISIN change is no system booking any more; the cash difference is a row of its
  own, which the German tax help does not contain.
- `reportportfolio/securityperiodperformance`: old and new security remain two rows, each with its own days. The chart
  of the position and the unrealized result of the successor include the time before the change.

With stage 4:

- `basedata/securityaction/securitytransfer`: cost basis, differing methods, protected bookings, reversal in the order
  of later transfers first.
- `reportportfolio/costbasismethod`: the limitation that a transfer starts anew becomes the case average cost to FIFO or
  LIFO. A report on one account and one on the portfolio can move different amounts under average cost.
- `reportportfolio/realizedgains`: the section on system bookings then covers mergers and linked pairs on two days.
- `tenantportfolio/portfolioperformance`: transfers imported from Portfolio Performance remain sale and purchase.

## 10. Tests

The expected figures are calculated by hand from the examples of this document.

**Calculation, on domain objects** (next to `SecurityGeneralCalcCostBasisTest` and `SpinOffAllocatorTest`)

- Average cost, FIFO and LIFO with ratio 5 : 1: cost, lots with original dates and rates, the three sales of §6.4. After
  every conversion the units and costs of the lots add up to the leg.
- Currency attribution of §6.6: A is 0, B is −22, for average cost and FIFO; the rows add up to the position. With the
  rates 0.90 and 0.95 the currency result of A is −60 CHF, $D$ is 0 and the realized gains have no row.
- Fraction of §6.7 with and without an older purchase of B; cash difference of §6.5 with $D = 11$ and with a negative
  $D$.
- Uncovered units of §6.3 under FIFO and average cost, including an empty pool.
- Two parent lots with the same origin are merged and survive a later spin-off of B; a lot with a cost of 0 keeps a
  rate.
- Spin-off under average cost before the change: 160 CHF and 640 CHF.
- A missing rate of one purchase marks the row and keeps the known rates of the others.

**Recognition of pairs** (`IsinChangePairDetectorTest`)

- A security transfer of A and an unrelated purchase of B within the ten days form no pair, and the four bookings of the
  transfer survive applying and reversing the ISIN change.
- 0.2 expected units do not match a purchase of 1. Two matching purchases on one day are linked without roles.
- Units bought after the recognized sale and before the end of the action date receive a pair of their own.

**Against the test database** (extends `IsinChangeIntegrationTest`)

- The chain A → B → C with an account on each cost basis method: C carries the lots of A. Reversing both steps restores
  the figures of A.
- A transfer in of the user dated after the action date of the next step moves on to C and is moved back
  (`Transaction.recordReassignedTransactions`).
- ISIN change after a spin-off, and spin-off after an ISIN change.
- A purchase of A at 15:00 on the action date before applying is transferred in the cost reports and in the German tax
  report; the pair and the sale of the fraction are booked at 15:00.
- A pair of the user on 30 December and 3 January is calculated as sale and purchase for a report on 31 December and for
  one after both days; the application reports it.
- Two accounts with average cost in one portfolio: all reports show the same transferred cost, whatever the order of the
  accounts and securities.
- Editing and deleting a leg is refused; the fraction can be edited. After a change of its note the reversal still
  deletes it. A role, application or transfer id sent by the client has no effect.
- `countConsistencyDefects` of holdings and cash finds nothing after applying and after reversing.
- The migration statement sets the roles of a pair booked without them, leaves a merger, a reassigned booking, a
  one-sided link and a pair on two days alone, and changes nothing when repeated. Reversing and applying again
  afterwards gives the same pairs.
- Copy of a tenant and simulation environment have the same cost basis as the source.
- The German tax report of a tenant with an ISIN change is identical with and without the roles.

**Security transfer**, against the test database

- The four combinations of methods of §6.8 with the sale of 60 units, evaluated for the target portfolio alone. The
  realized gains with an imposed method give 120 for FIFO, −180 for LIFO and 0 for average cost; the filter of the
  accounts does not change them.
- The two accounts of §6.8: 2000 in the reports on the source and on the target portfolio and 1000 in the report on
  account X, with the target visited first and last, and after a purchase of Y on day 4. The report on the whole client
  is the same with and without the transfer.
- X to Y to Z on two days, and X to Y and back to X. Passing units on that arrived on the same day is refused.
- A partial transfer; the dialog moves all units, the service accepts fewer.
- A transfer before an ISIN change, one after it, and one after a spin-off in the source portfolio.
- Between cash accounts in different currencies nothing is realized.
- Each of the four bookings refuses to be edited or deleted. Reversing X to Y is refused while Y to Z exists, and
  restores the figures of X afterwards. A standing order from the withdrawal carries no transfer id.
- A simulation environment has the same opening cost basis, also after its replay is reset.
- The German tax report is unchanged.

**Playwright**: `310-apply-security-action.spec.ts` additionally checks the two labels in the transaction list and that
the context menu offers no action on them. `315-security-transfer.spec.ts` does the same for the security transfer.

**Comparison before and after.** A test with a double opt-in like `ConnectorApiKeyCsvExportTest` writes one row per
client, security, scope and cost basis method into a CSV file: units, cost, realized and unrealized result, currency
result, main currency amount and number of lots. Closed positions are included, the estimated disposal costs are off,
and the date and the rates are fixed. It runs against a copy of the real database before and after each stage. For
stage 3 the sum of realized and unrealized result over the old and the new security must stay equal in the currency of
the security, and in main currency the sum of security and currency result. Each side is compared with its expected
shift as well, because a missing cost on both sides cancels out in the sum. For stage 4 the sums cover all portfolios of
a client within one report.
