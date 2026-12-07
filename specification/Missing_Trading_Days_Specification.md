# Missing Trading Days from `hold_daily_total`

**Code baseline:** backend 0.40.7, highest Flyway script `V0_40_7__allocation_ranges.sql`.

GitHub issue #275.

## 1. Purpose

`PerformanceReport.getFirstAndMissingTradingDaysByTenant` / `…ByPortfolio` build `FirstAndMissingTradingDays`, the
set of days the period performance report cannot value. It drives the date picker and `checkInputParam` of the
report, its PDF, and the dashboard card *Last trading days* (`getLastSessionsPerformance` → `lastUsableSessions`).
Two defects:

**Slow.** The set comes from `HoldSecurityaccountSecurity.getMissingsQuoteDaysByTenant` / `…ByPortfolio`, which scan
the whole holding history whatever range is asked for. Database of tenant 7, query cache off:

| Query | DB time |
|---|---|
| `getMissingsQuoteDaysByTenant` | 2.65 s |
| `getMissingsQuoteDaysByPortfolio` (portfolios 6 / 8 / 7 / 51 / 9) | 1.0 / 0.65 / 0.52 / 0.49 / 0.38 s |
| `getZeroBaseDateByTenant` | 0.35 s |
| `getCombinedHolidayOfHoldingsByTenant`, `TradingDaysPlus.getGlobalHolidays` | < 0.05 s |

`firstAndMissingTradingDaysMap` keeps a result for 120 s only, so every first opening of the report and the card pay
it again. `HoldDailyTotalService.getNextRecalcFromDate` runs the same full scan on every task run, although it only
needs the retry window.

**Too few days.** The period holdings query `getPeriodHoldings*` drops every day on which a held instrument has
neither a `historyquote` nor a `historyquote_period` price, or a currency pair of a holding or a cash balance has no
rate (`countQuotes = countSecurities`, `missingFxSecurities = 0`, `missingFxCash = 0`). Every day the report cannot
value therefore has at least one instrument without a price. The missing-day queries (`getMissingsQuoteDays*`,
`getMissingQuotesForSecurityByTenantAndPeriod`) hide part of those instruments through three conditions of their
security branch:

- `s.active_from_date <= tdp.trading_date` and `tdp.trading_date <= s.active_to_date`: a holding outside the active
  range of its security;
- `tdp.trading_date <= se.max_calendar_upd_date`: a session after the last calendar update of the exchange;
- `se.no_market_value = 0`: an instrument of an exchange without market value, whose price comes from
  `historyquote_period`.

Tenant 7 has 179 trading days, holidays of the holdings excluded, that the report cannot value. 137 of them are
reported by the missing-day queries. The other 42 are offered by the date picker although the report refuses them:

| Cause | Days | Example |
|---|---|---|
| after `active_to_date` | 27 | bonds held one to three days beyond maturity until the redemption is booked: 4084 `0.375 Stadler Rail AG 19-26`, active until 2026-11-18, held through 2026-11-19 |
| before `active_from_date` | 13 | 1862 `10.058 Residual Debt African Bank`, bought 2016-04-05, active from 2016-04-19; 4270 `Proshares Short QQQ (new ISIN)`, held from 2024-04-09, active from 2024-04-10 |
| after `max_calendar_upd_date` | 2 | fund 3659 `Migros Bank (CH) Fonds 45 V` on 2026-07-24 and 2026-12-04; the calendar of *Primary exchange Switzerland* ends on 2026-07-17 |

The card then shows one row fewer than asked for, and the row after the gap silently spans two sessions. A
position still open after `active_to_date` makes every later day such a day: the tenant level of
`hold_daily_total` ends on the last day before the end, and the card reports "Nothing was held over these trading
days" (`DASHBOARD_LAST_SESSIONS_NO_HOLDINGS`).

The causes of the holdings outside the active range are listed by
`specification/Security_Active_Range_Deviations_Specification.md`. This specification makes every caller agree with
the report about which days are valued, and makes the view *Missing EOD* name the instrument of every such day.

## 2. Blocked days derived from `hold_daily_total`

### 2.1 Rule

`hold_daily_total` holds a copy of the period holdings query: one row per scope (tenant: `id_portfolio IS NULL`, or
portfolio) and per day the report can value. The blocked days of a scope are therefore

> trading days of `trading_days_plus` − global holidays − combined holidays of the holdings − days with a row

from the first stored day of the scope through yesterday of the client (`ClientClock.today().minusDays(1)`).

Measured for tenant 7 and its portfolios: 0.18–0.19 s instead of 0.4–2.65 s. Every blocked day has at least one
held instrument or currency pair without a price; the 42 days of §1 are the only ones the missing-day queries do
not report.

### 2.2 Stored part and live part

Only stored rows that are current may be trusted. The split is the one `PeriodHoldingsLoader.load` already makes:

- **stored part**: from the first stored day of the scope (`firstStoredDay`) to the day before `currentBefore` —
  min(`hold_daily_total_state.recalc_from_date`, `HoldDailyTotalJpaRepository.getEarliestChangedQuoteDateByTenant`
  since `quote_checked_time`);
- **live part**: from `currentBefore` through yesterday, the trading days for which the live period holdings query
  (`getPeriodHoldingsByTenant` / `…ByPortfolio`, the method `live` of the loader) returns no row. It agrees with the
  report by construction. Normally it spans a few days; after a booking far back it spans until the task
  `HOLD_DAILY_TOTAL_UPDATE` has caught up, and costs what the report pays for the same range;
- days between the zero base day and the first stored day, if any, are computed live like the live part;
- a scope without a marker or without a stored row keeps today's path through `getMissingsQuoteDays*`.

New public method in `PeriodHoldingsLoader`, so the boundary logic exists once:

```java
/** Trading days from the first stored day of the scope through yesterday that the report cannot value. */
public Set<LocalDate> loadUnvaluedTradingDays(Integer idTenant, Integer idPortfolio, LocalDate today,
    Set<LocalDate> holidays)
```

It returns `null` when the scope has no marker or no stored row, so the caller falls back.
`holidays` is the union of the global holidays and the combined holidays of the holdings, which `PerformanceReport`
already loads.

New repository methods in `HoldDailyTotalJpaRepository` (inline SQL, below the named query threshold):

```java
@Query(value = "SELECT hold_date FROM hold_daily_total WHERE id_tenant = ?1 AND id_portfolio IS NULL "
    + "AND hold_date BETWEEN ?2 AND ?3", nativeQuery = true)
List<LocalDate> getHoldDatesByTenant(Integer idTenant, LocalDate fromDate, LocalDate toDate);

@Query(value = "SELECT hold_date FROM hold_daily_total WHERE id_portfolio = ?1 AND hold_date BETWEEN ?2 AND ?3",
    nativeQuery = true)
List<LocalDate> getHoldDatesByPortfolio(Integer idPortfolio, LocalDate fromDate, LocalDate toDate);
```

The trading days come from `TradingDaysPlusJpaRepository.findByTradingDateBetweenOrderByTradingDateDesc`.

### 2.3 `PerformanceReport`

`getFirstAndMissingTradingDaysByTenant(idTenant, today)` and `getFirstAndMissingTradingDaysByPortfolio(idTenant,
idPortfolio, today)` replace the future of `getMissingsQuoteDays*` by `loadUnvaluedTradingDays`, falling back to
`getMissingsQuoteDays*` when it returns `null`. The holidays are awaited first, because the new method needs them.
`combineFirstAndMissingTradingDays`, the field `missingQuoteDays` of `FirstAndMissingTradingDays`, the cache key
`PortfolioOrTenantKey` and the three callers stay unchanged; `missingQuoteDays` now means "days the report cannot
value", which its users already assume.

### 2.4 `HoldDailyTotalService.getNextRecalcFromDate`

`updateTenant` has just written the tenant rows from `fromDate` to `toDate`. The next marker is the first trading day
in [max(`fromDate`, `today - retryDays`), `toDate`] that is no holiday (global holidays plus
`getCombinedHolidayOfHoldingsByTenant`) and has no tenant row (`getHoldDatesByTenant`), or `toDate + 1` without such a
day. The full scan through `getMissingsQuoteDaysByTenant` disappears from the task.

## 3. Dashboard card *Last trading days*

### 3.1 Bounded search

`lastUsableSessions` walks back from `latestTradingDay` over the blocked days. With an open position after the end it
would walk back to the last valued day, months ago, and present those days as the last trading days. The walk
therefore stops after `LAST_SESSIONS_SEARCH_TRADING_DAYS = 20` trading days beyond the requested count, counted from
`leatestPossibleTradingDay` (the latest trading day that is no holiday of the holdings); a session older than that is
not used. Fewer than two usable sessions in that window give the existing reason `DASHBOARD_LAST_SESSIONS_NO_SESSION`.

### 3.2 Notice of a long gap

`LastSessions` gains

```java
@Schema(description = """
    First trading day after the newest listed session that cannot be valued, when at least three trading days in a
    row up to the latest possible trading day cannot be valued; null otherwise. The card then points the reader to
    the view of missing end-of-day prices instead of silently showing older sessions.""")
@JsonFormat(shape = JsonFormat.Shape.STRING, pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate unvaluedSince
```

set in `getLastSessionsPerformance` from the blocked days between the newest usable session (or the start of the
window) and `leatestPossibleTradingDay`. A single unvalued yesterday, the usual state before the morning price load,
does not set it.

`last-sessions-performance-widget.component.ts` shows `DASHBOARD_LAST_SESSIONS_UNVALUED_SINCE` with the date
(formatted through the GT date helpers, not a raw pipe) below the rows, or below the reason when there are none.

### 3.3 Load group

Once the card reads its days in well under a second, `LastSessionsPerformanceDashboardHandler.loadGroup()` is removed,
so the card loads with the others.

## 4. View *Missing EOD*: the instrument of every blocked day

The calendar of `TenantPerformanceEodMissingComponent` marks red the days of `dateSecurityMissingMap`, filled by
`HoldSecurityaccountSecurityJpaRepositoryImpl.getMissingQuotesWithSecurities` from
`getMissingQuotesForSecurityByTenantAndPeriod`. The query reports every instrument without a price, including those
for which no end-of-day price can be loaded; each entry carries the reason, so the calendar tells a price that is
still to be loaded from a day the tenant or the administrator has to resolve otherwise.

### 4.1 Reason

New enum `grafioschtrader.types.MissingPriceReason` in `grafioschtrader-common`, stored as `byte`:

| Constant | Value | Condition, checked in this order | Remedy |
|---|---|---|---|
| `LOADABLE` | 0 | none of the following; always for a currency pair | load the price |
| `OUTSIDE_ACTIVE_RANGE` | 1 | `tdp.trading_date < s.active_from_date OR tdp.trading_date > s.active_to_date` | book the redemption or sale, correct the transaction date, or the administrator widens the active range |
| `NO_PERIOD_PRICE` | 2 | `se.no_market_value = 1` | enter a period price for the day |
| `CALENDAR_NOT_UPDATED` | 3 | `tdp.trading_date > se.max_calendar_upd_date` | the administrator updates the calendar of the exchange |

### 4.2 Query

The security branch of `HoldSecurityaccountSecurity.getMissingQuotesForSecurityByTenantAndPeriod` uses the price
condition of the period holdings query and no longer filters by the active range, the market value or the calendar:

- `LEFT JOIN historyquote_period hqp ON hqp.id_securitycurrency = s.id_securitycurrency AND tdp.trading_date >=
  hqp.from_date AND (tdp.trading_date <= hqp.to_date OR hqp.to_date IS NULL)`, and `hq.date IS NULL AND
  hqp.id_securitycurrency IS NULL` instead of `hq.date IS NULL`;
- `se.no_market_value = 0`, `s.active_from_date <= tdp.trading_date` and the `LEAST(…)` bound are removed; the
  upper bound is `tdp.trading_date <= NOW() - INTERVAL 1 DAY`;
- `tdm.trading_date_minus IS NULL` stays, so a holiday of the exchange is never reported;
- a third column `reason` is the `CASE` of §4.1; both currency pair branches return `0 AS reason`.

The projection `DateSecurityQuoteMissing` gains `Byte getReason()`. `getMissingsQuoteDays*` keep their conditions;
they are only the fallback of §2.2.

### 4.3 Transfer object

`MissingQuotesWithSecurities` keeps `dateSecurityMissingMap` and `countIdSecurityMissingsMap` for every entry, so
the selection of a day and of a table row works as before, and gains

```java
@Schema(description = """
    Reason per trading day and instrument for every missing price that cannot be loaded from a data provider.
    Instruments of a day that are absent here miss a price that can still be loaded. A day whose instruments all
    appear here can only be valued after the tenant or the administrator resolves the reason.""")
public final Map<LocalDate, Map<Integer, MissingPriceReason>> dateSecurityReasonMap = new HashMap<>();
```

`getMissingQuotesWithSecurities` fills it for every row with `reason <> LOADABLE` and determines yesterday from
`ClientClock.today()` instead of `LocalDate.now()`, so the calendar ends on the same day as the blocked days of §2.

### 4.4 Frontend

- `missing.quotes.with.securities.ts` gains `dateSecurityReasonMap: { [date: string]: { [id: number]:
  MissingPriceReason } }`; new enum file `shared/types/missing.price.reason.ts`.
- `markGroundDays` colours a day `red` when at least one of its instruments has no entry in `dateSecurityReasonMap`,
  `orange` otherwise. Both keep the `select` callback, so clicking an orange day marks its instruments in the table
  like a red day. A day with entries in `dateSecurityReasonMap` gets a `tooltip`: for each such instrument its name
  (from `securities`) and the translated reason.
- `MISSING_DAY_CALENDAR_MARK` names both colours.

The table of open positions after the end (`tenant-open-position-after-active-to-table.component.ts`) stays; its
days are now the orange days with reason `OUTSIDE_ACTIVE_RANGE` after the last day of the instrument.

## 5. Texts (`grafioschtrader-common`, EN and DE)

| Key | EN | DE |
|---|---|---|
| `DASHBOARD_LAST_SESSIONS_UNVALUED_SINCE` | No trading day since {{date}} can be valued. The view "Missing EOD" shows why. | Seit dem {{date}} ist kein Handelstag bewertbar. Die Ansicht "Fehlende Tagesendkurse" zeigt den Grund. |
| `OUTSIDE_ACTIVE_RANGE` | Held outside the active period of the instrument; no price can be loaded for this day | Ausserhalb des aktiven Zeitraums des Instruments gehalten; für diesen Tag kann kein Kurs geladen werden |
| `NO_PERIOD_PRICE` | Instrument without market value; no period price covers this day | Instrument ohne Marktwert; kein Periodenkurs deckt diesen Tag ab |
| `CALENDAR_NOT_UPDATED` | The trading calendar of the exchange is not updated up to this day | Der Handelskalender der Börse ist nicht bis zu diesem Tag nachgeführt |

`MISSING_DAY_CALENDAR_MARK` (EN / DE):

> If you click on a coloured day, its instruments are coloured in the table. Red: a price can still be loaded.
> Orange: no price can be loaded; the tooltip names the reason.
>
> Beim Anklicken eines eingefärbten Tages werden seine Instrumente in der Tabelle eingefärbt. Rot: Ein Kurs kann
> noch geladen werden. Orange: Es kann kein Kurs geladen werden; der Tooltip nennt den Grund.

`MISSING_DAY_OPEN_AFTER_END` (EN / DE):

> Still held after the end of the instrument. From the day after "Active until date" no day can be valued; the
> calendar marks these days orange. Book the redemption or the sale.
>
> Nach dem Ende des Instruments noch gehalten. Ab dem Tag nach "Aktiv bis Datum" ist kein Tag bewertbar; der
> Kalender markiert diese Tage orange. Buchen Sie die Rückzahlung oder den Verkauf.

## 6. Verification

- Before switching, compare the old set (`getMissingsQuoteDays*` plus holidays) and the new one for every tenant and
  portfolio of the database with a read-only script under `scripts/`. Tenant 7 is the measure; the other tenants
  are exercise data with long gaps and serve as additional cases. Allowed differences are days the live
  `getPeriodHoldings*` cannot value either; any other difference is a defect.
- The same script checks that, per tenant and year from the first stored day through yesterday, the blocked days of
  §2 equal the keys of `dateSecurityMissingMap` minus the holidays. A blocked day without an entry is a condition of
  the report that §4.2 does not cover.
- Extend `PeriodHoldingsLoaderIntegrationTest` (real test database): a quote back-filled before `recalc_from_date`
  reopens its day in `loadUnvaluedTradingDays` before the task runs again; a day after `currentBefore` is decided by
  the live query.
- `HoldingsNamedQueryGuardTest`: `theMissingDayQueriesStopAtYesterday` keeps the `LEAST(…)` bound for
  `getMissingsQuoteDays*` and requires `tdp.trading_date <= NOW() - INTERVAL 1 DAY` in the security branch of
  `getMissingQuotesForSecurityByTenantAndPeriod`; `theMissingDayQueriesReportBothCurrencyPairs` stays.

## 7. User manual

- *Dashboard → Last trading days*: the bounded search and the notice of §3.2.
- *Period performance → Date From*: a day is also blocked when a holding lies outside the active range of its
  security, an instrument without market value has no period price, or the calendar of an exchange is not updated.
- *Period performance → Missing End-of-Day Quotes*: red and orange days, the reasons of §4.1 and who resolves them.

## 8. Decisions

| Decision | Reason |
|---|---|
| The blocked days come from the gaps of `hold_daily_total` | the stored rows are the report's own result, so the date picker, the PDF and the card can no longer disagree with it, and reading them is an order of magnitude faster |
| The live part uses the live period holdings query, not an extended missing-days query | it agrees with the report by construction; an extended query would have to repeat every condition of the report |
| A scope without stored rows keeps the old query | a tenant the task has never computed must not lose its blocked days |
| The card searches at most 20 trading days beyond the requested count | older sessions are not "last trading days"; the notice explains the gap instead |
| The notice needs three unvalued trading days in a row | yesterday without prices before the morning load is normal and must not raise it |
| The view *Missing EOD* names the instrument of every blocked day, with a reason | a blocked day always has an instrument without a price; a day without a named instrument would leave the user without anything to act on |
| Orange for a day whose prices cannot be loaded | the remedy is a booking, a correction of the security or a calendar update, not a price load; red keeps meaning "a price is still to come" |
| `getMissingsQuoteDays*` keep their conditions | they only serve as fallback for a scope without stored rows; changing them would change the date picker before §2 replaces them |
