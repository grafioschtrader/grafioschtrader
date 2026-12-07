# Holdings and Trading Outside the Active Range of a Security

**Code baseline:** backend 0.40.7, highest Flyway script `V0_40_7__allocation_ranges.sql`.

## 1. Purpose

A security is valued only between `security.active_from_date` and `security.active_to_date`. The period
holdings queries of the performance report (`HoldSecurityaccountSecurity.getPeriodHoldingsByTenant` /
`…ByPortfolio`) nevertheless require a price for **every** held instrument on every trading day
(`countQuotes = countSecurities`). A holding outside the active range therefore removes each of its days from
the report, while the missing-day queries (`getMissingsQuoteDaysBy*`,
`getMissingQuotesForSecurityByTenantAndPeriod`) skip such a holding through
`s.active_from_date <= tdp.trading_date AND tdp.trading_date <= LEAST(s.active_to_date, …)` and never report
those days. The user sees a report without values and a calendar without a red day.

Two cases need different people to act:

| Case | Cause | Who fixes it |
|---|---|---|
| Position still open after `active_to_date` | redemption or sale not booked | the tenant, by booking the redemption or sale |
| Transaction before `active_from_date` or after `active_to_date` | price history of the shared security too short, active range set too narrow, or a wrong transaction date | the administrator, by obtaining the prices from another data provider or correcting the active range; otherwise the tenant, by correcting the transaction date |

An open position after the end removes **every** later day: tenant 80 of the production database holds 450 of
`1 HERO 16-26 /Z` (`active_to_date` 2026-10-28); its tenant-level `hold_daily_total` ends on 2026-10-26.

This specification adds:

- §2 a table of the tenant's own open positions after `active_to_date` in the view *Missing EOD*;
- §3 a tab under *Admin only* listing every security traded or still held outside its active range, the clients
  and transactions concerned, the context menu to correct the security and to inspect its prices, and a notice
  with a fixed text that tells the affected clients what is wrong and what they can do.

Neither part changes how a missing day is defined for the calendar, the date picker or the performance report.

## 2. Open positions after the end — view *Missing EOD*

### 2.1 Backend

**Named query** `HoldSecurityaccountSecurity.getOpenPositionsAfterActiveToByTenant` in
`grafioschtrader-server/src/main/resources/META-INF/jpa-named-queries.properties`:

```sql
SELECT hss.id_securitycurrency AS idSecuritycurrency, hss.id_portfolio AS idPortfolio, p.name AS portfolioName,
  hss.id_securitycash_account AS idSecuritycashAccount, sca.name AS securityaccountName, hss.holdings AS holdings
FROM hold_securityaccount_security hss
JOIN security s ON s.id_securitycurrency = hss.id_securitycurrency
JOIN securitycashaccount sca ON sca.id_securitycash_account = hss.id_securitycash_account
JOIN portfolio p ON p.id_portfolio = hss.id_portfolio
WHERE hss.id_tenant = ?1 AND hss.to_hold_date IS NULL AND hss.holdings <> 0 AND s.active_to_date < ?2
ORDER BY p.name, sca.name
```

- `?1` the tenant of the security context, `?2` the client's today from `ClientClock.today()`, resolved on the
  request thread.
- Instruments of an exchange with `no_market_value = 1` are included: a fixed-term deposit whose last
  `historyquote_period` ends at its maturity blocks the report in the same way.
- A short position (`holdings < 0`) counts as open.

Repository method in `HoldSecurityaccountSecurityJpaRepository`, documented as `backend/CLAUDE.md` requires
for a named query (purpose, both parameters, ordering):

```java
@Query(nativeQuery = true)
List<IOpenPositionAfterActiveTo> getOpenPositionsAfterActiveToByTenant(Integer idTenant, LocalDate today);
```

`IOpenPositionAfterActiveTo` is an interface projection with the six columns above; the result is small, so a
projection is fine here.

**DTO** `grafioschtrader.dto.OpenPositionAfterActiveTo` in `grafioschtrader-common`, with `@Schema` texts:

| Field | Type | Content |
|---|---|---|
| `security` | `Security` | the full entity, so the context menu has currency, exchange and URLs |
| `idPortfolio`, `portfolioName` | `Integer`, `String` | portfolio of the holding |
| `idSecuritycashAccount`, `securityaccountName` | `Integer`, `String` | securities account of the holding |
| `holdings` | `double` | units still held |
| `rowKey` | `String` | `idSecuritycashAccount + "-" + idSecuritycurrency`, set in the constructor; one open hold row exists per account and security, so it identifies the row |

The securities are loaded in one call with `SecurityJpaRepository.findByIdSecuritycurrencyInOrderByName`.

**Endpoint** in `HoldingResource` (`RequestGTMappings.HOLDING_MAP`):

`GET /api/holding/openafteractiveto` → `List<OpenPositionAfterActiveTo>`, empty when nothing is open. It is not
bound to a year, unlike `/missingquotes/{year}`.

### 2.2 Frontend

New child table `TenantOpenPositionAfterActiveToTableComponent` in
`tenant/component/tenant-open-position-after-active-to-table.component.ts`, extending `TableConfigBase`, rows
from a required signal input, columns prepared in the constructor and an `effect` as in
`TenantPerformanceEodMissingTableComponent`:

| Column | Definition |
|---|---|
| Name | `addColumn(DataType.String, 'security.name', 'NAME', …)`, width 250 |
| ISIN | `addColumn(DataType.String, 'security.isin', 'ISIN', …)` |
| Currency | `addColumn(DataType.String, 'security.currency', 'CURRENCY', …)` |
| Active to | `addColumn(DataType.DateString, 'security.activeToDate', 'ACTIVE_TO_DATE', …)` |
| Portfolio | `addColumnFeqH(DataType.String, 'portfolioName', …)` |
| Securities account | `addColumnFeqH(DataType.String, 'securityaccountName', …)` |
| Holdings | `addColumnFeqH(DataType.Numeric, 'holdings', …)` |

`dataKey="rowKey"`, single selection. Default sort `security.name` ascending. Caption `<h5 caption>` with the new
text key `MISSING_DAY_OPEN_AFTER_END`.

`TenantPerformanceEodMissingComponent`:

- reads `HoldingService.getOpenPositionsAfterActiveTo()` once in `ngOnInit`, into a signal
  `openPositionsAfterActiveTo`;
- renders the new table below `tenant-performance-eod-missing-table` only when that list is not empty;
- routes a selection in the new table into the existing `handleChangedSecurity`, so the context menu offers the
  same entries as for the missing-quote table (`TimeSeriesQuotesService.getMenuItems` and the URL links). One
  selected security exists at a time: selecting a row in one table clears the selection of the other.

No day of such a position is marked in the calendar, which is why the caption says so.

### 2.3 Texts (`grafioschtrader-common`, EN and DE)

The column headers use existing keys (`NAME`, `ISIN`, `CURRENCY`, `ACTIVE_TO_DATE`, `PORTFOLIO_NAME`,
`SECURITYACCOUNT_NAME`, `HOLDINGS`). New:

| Key | EN | DE |
|---|---|---|
| `MISSING_DAY_OPEN_AFTER_END` | Still held after the end of the instrument. From the day after "Active to" no day can be valued and the calendar marks none of them. Book the redemption or the sale. | Nach dem Ende des Instruments noch gehalten. Ab dem Tag nach "Aktiv bis" ist kein Tag bewertbar, und der Kalender markiert keinen davon. Buchen Sie die Rückzahlung oder den Verkauf. |

## 3. Admin tab *Trading outside active range*

The tab serves one goal: the administrator resolves every row. A row disappears when the active range of the
security covers all its transactions again and no position stays open after the end — because the administrator
loaded the missing prices from another data provider and widened the active range, or because the client
corrected the transaction date or booked the redemption. The notice of §3.4 brings the client in where only the
client can act.

### 3.1 Rows

**Securities.** One row per security for which at least one of these holds, over tenants of kind
`TenantKindType.MAIN` only (`tenant.tenant_kind_type = 0`); simulation copies repeat the data of their source
tenant, and their owner can do nothing about it there:

- a transaction of the security with `DATE(transaction_time) < active_from_date` or
  `DATE(transaction_time) > active_to_date` (any transaction type; `transaction_time` is local wall-clock time,
  so `DATE()` gives the booking day);
- an open position after the end, with the condition of §2.1.

Holdings outside the range without such a transaction cannot exist except as an open position after the end,
because the hold tables are derived from the transactions.

**Details of the selected security.** One row per affected transaction and per open position, with the client
(tenant name and the nicknames of its writable owners), portfolio, securities account, date, transaction type,
units and price. These are the facts the notice reports, so the administrator sees what the client will read.

### 3.2 Backend

**Named query** `Security.getSecuritiesOutsideActiveRange` (securities):

```sql
SELECT x.id_securitycurrency AS idSecuritycurrency, MIN(x.first_outside) AS firstOutsideDate,
  MAX(x.last_outside) AS lastOutsideDate, SUM(x.cnt_before) AS countTransactionBefore,
  SUM(x.cnt_after) AS countTransactionAfter, SUM(x.cnt_open) AS countOpenPosition,
  COUNT(DISTINCT x.id_tenant) AS countTenant
FROM (
  SELECT t.id_securitycurrency, t.id_tenant, MIN(DATE(t.transaction_time)) AS first_outside,
    MAX(DATE(t.transaction_time)) AS last_outside, SUM(DATE(t.transaction_time) < s.active_from_date) AS cnt_before,
    SUM(DATE(t.transaction_time) > s.active_to_date) AS cnt_after, 0 AS cnt_open
  FROM transaction t
  JOIN security s ON s.id_securitycurrency = t.id_securitycurrency
  JOIN tenant tn ON tn.id_tenant = t.id_tenant AND tn.tenant_kind_type = 0
  WHERE DATE(t.transaction_time) < s.active_from_date OR DATE(t.transaction_time) > s.active_to_date
  GROUP BY t.id_securitycurrency, t.id_tenant
  UNION ALL
  SELECT hss.id_securitycurrency, hss.id_tenant, NULL, NULL, 0, 0, COUNT(*)
  FROM hold_securityaccount_security hss
  JOIN security s ON s.id_securitycurrency = hss.id_securitycurrency
  JOIN tenant tn ON tn.id_tenant = hss.id_tenant AND tn.tenant_kind_type = 0
  WHERE hss.to_hold_date IS NULL AND hss.holdings <> 0 AND s.active_to_date < ?1
  GROUP BY hss.id_securitycurrency, hss.id_tenant
) x
GROUP BY x.id_securitycurrency
```

- `?1` today (`ClientClock.today()`).
- `firstOutsideDate` / `lastOutsideDate` span only the transactions outside the range, so they show the date
  the active range would have to include; both are null for a row that consists of open positions only.

Measured at the code baseline on the production database: 16 ms, 31 rows.

**Named query** `Security.getOutsideActiveRangeDetail` (details of one security):

```sql
SELECT 'T' AS rowKind, t.id_transaction AS idTransaction, t.id_tenant AS idTenant, tn.tenant_name AS tenantName,
  t.transaction_time AS rowTime, t.transaction_type AS transactionType, t.units AS units, t.quotation AS quotation,
  p.name AS portfolioName, sca.name AS securityaccountName
FROM transaction t
JOIN security s ON s.id_securitycurrency = t.id_securitycurrency
JOIN tenant tn ON tn.id_tenant = t.id_tenant AND tn.tenant_kind_type = 0
LEFT JOIN securitycashaccount sca ON sca.id_securitycash_account = t.id_security_account
LEFT JOIN portfolio p ON p.id_portfolio = sca.id_portfolio
WHERE t.id_securitycurrency = ?1
  AND (DATE(t.transaction_time) < s.active_from_date OR DATE(t.transaction_time) > s.active_to_date)
UNION ALL
SELECT 'O', NULL, hss.id_tenant, tn.tenant_name, hss.from_hold_date, NULL, hss.holdings, NULL, p.name, sca.name
FROM hold_securityaccount_security hss
JOIN security s ON s.id_securitycurrency = hss.id_securitycurrency
JOIN tenant tn ON tn.id_tenant = hss.id_tenant AND tn.tenant_kind_type = 0
JOIN securitycashaccount sca ON sca.id_securitycash_account = hss.id_securitycash_account
JOIN portfolio p ON p.id_portfolio = hss.id_portfolio
WHERE hss.id_securitycurrency = ?1 AND hss.to_hold_date IS NULL AND hss.holdings <> 0 AND s.active_to_date < ?2
ORDER BY tenantName, rowTime
```

`?1` the security, `?2` today. A dividend or fee may carry no securities account, hence the outer joins in the
first branch.

Both methods go into `SecurityJpaRepository`, documented as `backend/CLAUDE.md` requires, returning the interface
projections `ISecurityOutsideActiveRange` and `IOutsideActiveRangeDetail`.

**DTOs** in `grafioschtrader-common`, package `grafioschtrader.dto`, every field with a `@Schema` text and every
`LocalDate` with `@JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)`:

`SecurityOutsideActiveRange`

| Field | Type |
|---|---|
| `security` | `Security` |
| `idSecuritycurrency` | `Integer`, the table key |
| `firstOutsideDate`, `lastOutsideDate` | `LocalDate`, nullable |
| `countTransactionBefore`, `countTransactionAfter`, `countOpenPosition`, `countTenant` | `int` |

`OutsideActiveRangeDetail`

| Field | Type | Content |
|---|---|---|
| `kind` | `ActiveRangeDeviationKind` | `BEFORE_START` or `AFTER_END` for a transaction (from its date and the range), `OPEN_AFTER_END` for an open position |
| `idTransaction` | `Integer` | null for an open position |
| `idTenant`, `tenantName` | `Integer`, `String` | the client |
| `nicknames` | `String` | nicknames of `UserJpaRepository.findByIdTenantAndHomeTenantReadOnlyFalse`, comma separated — the users a notice reaches |
| `date` | `LocalDate` | transaction date, or start of the open position |
| `transactionType` | `TransactionType` | null for an open position |
| `units` | `double` | units of the transaction, or holdings of the open position |
| `quotation` | `Double` | price of the transaction, null for an open position |
| `portfolioName`, `securityaccountName` | `String` | |
| `rowKey` | `String` | `"T" + idTransaction`, or `"O" + idTenant + "-" + securityaccountName` |

`ActiveRangeDeviationKind` is a new enum in `grafioschtrader.types`; it is serialised by name and not mirrored in
the frontend, which only translates it.

**Resource** `SecurityOutsideActiveRangeResource` in `grafioschtrader.rest`, class-level
`@PreAuthorize("hasRole('ADMIN')")` as in `AlgoSimulationRunLogResource`, mapped to the new
`RequestGTMappings.SECURITY_OUTSIDE_ACTIVE_RANGE_MAP = RequestMappings.API + "securityoutsideactiverange"`:

| Method | Path | Result |
|---|---|---|
| GET | `/api/securityoutsideactiverange` | `List<SecurityOutsideActiveRange>`, ordered by security name |
| GET | `/api/securityoutsideactiverange/{idSecuritycurrency}` | `List<OutsideActiveRangeDetail>` |
| GET | `/api/securityoutsideactiverange/{idSecuritycurrency}/notice/{idTenant}` | `OutsideActiveRangeNotice` — subject and body as the first writable owner of that tenant would receive them, plus the recipients' nicknames |
| POST | `/api/securityoutsideactiverange/{idSecuritycurrency}/notice` | body `OutsideActiveRangeNoticeRequest`, result `OutsideActiveRangeNoticeResult` |

`OutsideActiveRangeNoticeRequest`: `idTenants` (`@NotEmpty List<Integer>`) and `note` (`@Size(max = 1000)`,
optional). `OutsideActiveRangeNoticeResult`: `sentUsers` (`int`) and `failedTenantNames` (`List<String>`).

The service `SecurityOutsideActiveRangeService` in `grafioschtrader-server` (`grafioschtrader.service`) builds the
details and the notices. It reads the details of the security again on every send and rejects the request with a
`DataViolationException` (message key `gt.outside.active.range.not.affected`) when a requested tenant has no row
for it — before any message goes out. A client who has meanwhile resolved the problem therefore receives no
notice.

### 3.3 Frontend

**Registration** — the library tab host `AdminOnlyTabMenuComponent` takes application tabs through
`ADMIN_ONLY_TABS`:

- `AppSettings.SECURITY_OUTSIDE_ACTIVE_RANGE_KEY = 'securityoutsideactiverange'`;
- a further `{ provide: ADMIN_ONLY_TABS, useValue: { label: 'SECURITY_OUTSIDE_ACTIVE_RANGE', route:
  AppSettings.SECURITY_OUTSIDE_ACTIVE_RANGE_KEY, icon: '', order: 50 }, multi: true }` in `app.config.ts`,
  after the simulation run log (order 40);
- a child route under `BaseSettings.ADMIN_ONLY_KEY` in `app.routes.ts` with `loadComponent` and
  `canActivate: [adminGuard]`.

**Components** in `securitycurrency/component/`, following `TenantPerformanceEodMissingComponent` (parent with
two coordinated children) and `GTNetExchangeSecuritiesComponent` (instrument editor):

- `SecurityOutsideActiveRangeComponent` (`security-outside-active-range.component.ts`) — the route target. It
  implements `IGlobalMenuAttach`, holds the rows, the selected security, its details and the selected detail as
  signals, loads the details when a security is selected, and hosts `<security-edit>` and the notice dialog.
- `SecurityOutsideActiveRangeTableComponent` — securities, extends `TableConfigBase`:

  | Column | Definition |
  |---|---|
  | Name | `addColumn(DataType.String, 'security.name', 'NAME', …)`, width 250, `FilterType.likeDataType` |
  | ISIN | `addColumn(DataType.String, 'security.isin', 'ISIN', …)`, `FilterType.likeDataType` |
  | Currency | `addColumn(DataType.String, 'security.currency', 'CURRENCY', …)` |
  | Active from | `addColumn(DataType.DateString, 'security.activeFromDate', 'ACTIVE_FROM_DATE', …)` |
  | Active to | `addColumn(DataType.DateString, 'security.activeToDate', 'ACTIVE_TO_DATE', …)` |
  | First outside | `addColumnFeqH(DataType.DateString, 'firstOutsideDate', …)` |
  | Last outside | `addColumnFeqH(DataType.DateString, 'lastOutsideDate', …)` |
  | Before start | `addColumnFeqH(DataType.NumericInteger, 'countTransactionBefore', …)` |
  | After end | `addColumnFeqH(DataType.NumericInteger, 'countTransactionAfter', …)` |
  | Open after end | `addColumnFeqH(DataType.NumericInteger, 'countOpenPosition', …)` |
  | Clients | `addColumnFeqH(DataType.NumericInteger, 'countTenant', …)` |

  `dataKey="idSecuritycurrency"`, single selection, default sort `security.name` ascending.
- `SecurityOutsideActiveRangeDetailTableComponent` — details of the selected security, extends `TableConfigBase`,
  shown below the securities once one is selected:

  | Column | Definition |
  |---|---|
  | Client | `addColumnFeqH(DataType.String, 'tenantName', …)` (`TENANT_NAME`) |
  | Users | `addColumn(DataType.String, 'nicknames', 'NICKNAME', …)` |
  | Kind | `addColumnFeqH(DataType.String, 'kind', …)`, `translateValues: TranslateValue.NORMAL` |
  | Date | `addColumn(DataType.DateString, 'date', 'TRANSACTION_DATE', …)` |
  | Transaction type | `addColumnFeqH(DataType.String, 'transactionType', …)`, `translateValues: TranslateValue.NORMAL` |
  | Units | `addColumnFeqH(DataType.Numeric, 'units', …)` |
  | Price | `addColumnFeqH(DataType.Numeric, 'quotation', …)` |
  | Portfolio | `addColumnFeqH(DataType.String, 'portfolioName', …)` |
  | Securities account | `addColumnFeqH(DataType.String, 'securityaccountName', …)` |

  `dataKey="rowKey"`, single selection, default sort `tenantName`, then `date`.

Both tables use the template bindings `frontend/CLAUDE.md` requires, including `[contextMenuEnabled]="true"`,
`[contextMenuAppendTo]="'body'"` and `[showContextMenu]="isActivated()"`.

**Context menu**, built by the parent and published through `ActivePanelService.activatePanel` so the main menu bar
shows it as well:

1. `EDIT_RECORD|SECURITY` + `BaseSettings.DIALOG_MENU_SUFFIX` → `<security-edit>` with the selected security,
   exactly as `GTNetExchangeSecuritiesComponent.editSecurity`; after a close with a change the list is read again,
   so a security whose range now covers its trading drops out;
2. `NOTIFY_CLIENTS` + `DIALOG_MENU_SUFFIX` → notice dialog for every client of the selected security;
3. only with a selected detail row: `NOTIFY_CLIENT` + `DIALOG_MENU_SUFFIX` → notice dialog for the client of that
   row;
4. `TimeSeriesQuotesService.getMenuItems(id, security.currency, true, { noMarketValue:
   security.stockexchange?.noMarketValue ?? false, noTransactionReceipts: true })` — *Line chart*, *Add to line
   chart*, *Position chart*, *Daily closing prices as table*, *Seasonality*, opened in the lower display area of
   the split layout like everywhere else. The position chart shows the administrator's own client; it is kept
   because the shared menu builder offers it.

**Notice dialog** `SecurityOutsideActiveRangeNoticeComponent`, following the dialog conventions of
`frontend/CLAUDE.md`: it lists the recipients (client and nicknames), shows subject and body of the first
recipient from the preview endpoint as read-only text with preserved line breaks, and offers one optional textarea
`note` (key `NOTE`, at most 1000 characters). *Send* posts the request; afterwards
`MessageToastService.showMessageI18n` reports `OUTSIDE_ACTIVE_RANGE_NOTICE_SENT`, and
`OUTSIDE_ACTIVE_RANGE_NOTICE_FAILED` when `failedTenantNames` is not empty.

`SecurityOutsideActiveRangeService` (frontend, `securitycurrency/service/`) declares a response type for each of
the four calls and uses `catchError(this.handleError.bind(this))`.

### 3.4 Notice

**Content.** One message per recipient user, composed by the backend in the recipient's language
(`Locale.forLanguageTag(user.getLocaleStr())`) from fixed texts; the administrator adds at most a note. In this
order, each part only when it applies:

1. the security: name, ISIN, currency and the period with price data (`active_from_date` to `active_to_date`);
2. transactions outside that period: the explanation, then one line per transaction with date, transaction type,
   units, price, portfolio and securities account, then what happens next — the administrator checks whether the
   prices can be obtained from another data provider; a wrong transaction date is corrected by the client;
3. open positions after the end: the explanation with the end date, one line per position with holdings, portfolio
   and securities account, then the request to book the redemption or the sale;
4. the consequence for the period performance;
5. the note of the administrator, under its own heading.

Dates are formatted with `DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)`, numbers with
`NumberFormat.getNumberInstance(locale)`, the transaction type with its enum key (`ACCUMULATE`, `REDUCE`, …)
through the `MessageSource`. Values are inserted as already formatted strings, so no `MessageFormat` number
pattern is involved.

**Delivery.** For each requested tenant the recipients are its writable owners
(`UserJpaRepository.findByIdTenantAndHomeTenantReadOnlyFalse`). Each message goes out through
`SendMailInternalExternalService.sendMailInternAndOrExternal(idAdmin, idUserTo, subject, body,
MessageComType.USER_ADMIN_PERSONAL_TO_USER)`: it honours the recipient's forwarding settings, whose default for
this type is internal and external mail, and the internal copy appears in the administrator's sent messages. A
failure for one tenant is logged and reported in `failedTenantNames`; the others are still sent.

### 3.5 Texts (`grafioschtrader-common`, EN and DE)

Existing keys used as headers: `NAME`, `ISIN`, `CURRENCY`, `ACTIVE_FROM_DATE`, `ACTIVE_TO_DATE`, `TENANT_NAME`,
`NICKNAME`, `TRANSACTION_DATE`, `TRANSACTION_TYPE`, `UNITS`, `PORTFOLIO_NAME`, `SECURITYACCOUNT_NAME`, `NOTE`.

User interface (client-resolved, `{{…}}` placeholders):

| Key | EN | DE |
|---|---|---|
| `SECURITY_OUTSIDE_ACTIVE_RANGE` | Trading outside active range | Handel ausserhalb aktivem Zeitraum |
| `FIRST_OUTSIDE_DATE` | First outside | Erstmals ausserhalb |
| `LAST_OUTSIDE_DATE` | Last outside | Letztmals ausserhalb |
| `COUNT_TRANSACTION_BEFORE` | Before start | Vor Beginn |
| `COUNT_TRANSACTION_AFTER` | After end | Nach Ende |
| `COUNT_OPEN_POSITION` | Open after end | Offen nach Ende |
| `COUNT_TENANT` | Clients | Mandanten |
| `KIND` | Kind | Art |
| `QUOTATION` | Price | Kurs |
| `BEFORE_START` | Transaction before start | Transaktion vor Beginn |
| `AFTER_END` | Transaction after end | Transaktion nach Ende |
| `OPEN_AFTER_END` | Open after end | Offen nach Ende |
| `NOTIFY_CLIENTS` | Send notice to all clients | Hinweis an alle Mandanten senden |
| `NOTIFY_CLIENT` | Send notice to this client | Hinweis an diesen Mandanten senden |
| `OUTSIDE_ACTIVE_RANGE_NOTICE` | Notice about missing price data | Hinweis zu fehlenden Kursdaten |
| `NOTICE_RECIPIENTS` | Recipients | Empfänger |
| `OUTSIDE_ACTIVE_RANGE_NOTICE_SENT` | {{sent}} messages sent | {{sent}} Nachrichten gesendet |
| `OUTSIDE_ACTIVE_RANGE_NOTICE_FAILED` | Not delivered to: {{names}} | Nicht zugestellt an: {{names}} |

Plus `_TOOLTIP` keys for the four counts, saying what is counted. `KIND` and `QUOTATION` are absent at the code
baseline; check again for a key of the same meaning before adding them.

Notice (server-resolved, `MessageFormat`, every `'` doubled):

| Key | EN | DE |
|---|---|---|
| `gt.outside.active.range.notice.subject` | Price data does not cover your holding in {0} | Kursdaten decken Ihren Bestand in {0} nicht ab |
| `gt.outside.active.range.notice.security` | Security: {0}, ISIN {1}, currency {2}. Price data exists from {3} to {4}. | Wertpapier: {0}, ISIN {1}, Währung {2}. Kursdaten gibt es vom {3} bis {4}. |
| `gt.outside.active.range.notice.transactions` | You have transactions that are not covered by price data. Their transaction date lies outside the period in which this security was traded: | Sie haben Transaktionen, die nicht durch Kursdaten abgedeckt sind. Das Transaktionsdatum liegt ausserhalb der Periode, in der dieses Wertpapier gehandelt wurde: |
| `gt.outside.active.range.notice.transaction.line` | - {0}: {1}, {2} units at {3}, portfolio {4}, securities account {5} | - {0}: {1}, {2} Stück zu {3}, Portfolio {4}, Wertpapierkonto {5} |
| `gt.outside.active.range.notice.transactions.remedy` | The administrator checks whether the missing prices can be obtained from another data provider. If the transaction date is wrong, please correct it in the transaction. | Der Administrator prüft, ob die fehlenden Kurse von einem anderen Datenlieferanten bezogen werden können. Ist das Transaktionsdatum falsch, korrigieren Sie es bitte in der Transaktion. |
| `gt.outside.active.range.notice.open` | Your position is still open although the security ended on {0}: | Ihre Position ist noch offen, obwohl das Wertpapier am {0} endete: |
| `gt.outside.active.range.notice.open.line` | - {0} units, portfolio {1}, securities account {2} | - {0} Stück, Portfolio {1}, Wertpapierkonto {2} |
| `gt.outside.active.range.notice.open.remedy` | Please book the redemption or the sale. | Bitte buchen Sie die Rückzahlung oder den Verkauf. |
| `gt.outside.active.range.notice.consequence` | Until this is resolved, the period performance cannot value the affected days. | Bis dahin kann die Periodenperformance die betroffenen Tage nicht bewerten. |
| `gt.outside.active.range.notice.note` | Note from the administrator: | Bemerkung des Administrators: |
| `gt.outside.active.range.not.affected` | The client has no transaction or open position outside the active range of this security. | Der Mandant hat keine Transaktion und keine offene Position ausserhalb des aktiven Zeitraums dieses Wertpapiers. |

Help id `HELP_SECURITY_OUTSIDE_ACTIVE_RANGE: 'admindata/securityoutsideactiverange'` in
`shared/help/help.ids.ts`.

## 4. Decisions

| Decision | Reason |
|---|---|
| The tenant table lists only open positions after the end | a past holding outside the range is closed and usually needs a change of the shared security, which the administrator owns |
| The administrator sees clients, nicknames, portfolios and accounts, but no e-mail address | the administrator has to address the right client and see what the notice will say; the message system delivers without exposing the address |
| The notice text is fixed, with an optional note | every client receives the same correct explanation in their own language; the note covers the individual case |
| Recipients are the writable owners of the tenant | read-only viewers cannot correct a transaction |
| Delivery as a personal administrator message | the recipient's forwarding settings for that type apply, and the internal copy documents the notice without a new table |
| Simulation copies are excluded | they duplicate their source tenant |
| All transaction types count | a dividend or fee booked after maturity points to the same wrong range or booking date as a sale |
| Open positions also appear in the admin view | the administrator can tell whether extending `active_to_date` would be a wrong fix for a missing redemption |
| No new entity, table or Flyway script | both views are read-only projections of existing tables, and the notice uses the existing message system |

## 5. Tests

- REST integration test in `grafioschtrader-server`: all four endpoints of `SecurityOutsideActiveRangeResource`
  return 403 for a user without `ROLE_ADMIN`; the list returns 200 for the administrator.
- Unit test of the notice composition with the real application and library message bundles: for a German and an
  English recipient, a transaction before the start and an open position after the end produce the security line,
  the localised transaction date and type, both remedies and the note, and no raw key.
- Before release, compare the endpoints with the queries of §2.1 and §3.2 run directly against the production
  database; the result for tenant 80 must contain `1 HERO 16-26 /Z` with 450 units.

## 6. User manual

- *Period performance → Missing End-of-Day Quotes*: describe the table of §2 and that its days are not marked in
  the calendar.
- New page *Administrative data → Trading outside active range* (`admindata/securityoutsideactiverange`): the
  two tables, the meaning of the counts, the notice and its recipients, and when correcting the security is right
  (prices available from another data provider, a too late `active_from_date`) and when the client has to act (a
  wrong transaction date, a redemption still to be booked).
