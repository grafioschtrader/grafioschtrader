# Import from Ghostfolio — Specification

**Code baseline:** backend 0.41.0, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`.

A user who keeps a portfolio in Ghostfolio (github.com/ghostfolio/ghostfolio, self-hosted or ghostfol.io) exports it
with *My Ghostfolio → Export Data* and uploads the JSON file. The import creates new portfolios with cash accounts,
securities accounts and bookings in the user's tenant.

The import is a second reader for the import pipeline of Portfolio Performance files in `grafioschtrader.ppimport`.
The Ghostfolio reader converts the file into `PpClientData`. From there `PpAnalysisService`, the mapping view,
`PpImportPlanner`, `PpImportRates` and `PpImportService` do the work, with the endpoints `/analyze`, `/dryrun` and
`/import` of `PortfolioPerformanceImportResource`. Rules that this document does not restate, such as names, limits, dates, closed
period, bonds, the dry run, its single-use receipt (`PpDryRunProof`), the daily allowance for analyses and dry runs
(`LimitKeyConfig.KEY_DAY_PP_IMPORT_REQUEST`, charged by `PpRequestBudget`) and error handling, are those of that
pipeline.

Ghostfolio records no cash movements. Its accounts carry only balances at single dates. The import funds the cash
accounts and reconciles them with those balances (§5). Every booking is then saved through the validating save path
of `TransactionJpaRepositoryImpl`, like a booking entered by hand.

## 1. Decisions

| # | Decision | Choice |
|---|----------|--------|
| 1 | File format | Only the JSON export of Ghostfolio. Ghostfolio's CSV import format (`Date, Code, DataSource, Currency, Price, Quantity, Action, Fee, Note`) has no accounts and no balances, so it is rejected as an unknown format. |
| 2 | Pipeline | Same endpoints, same mapping view, same menu entry. The format is recognised from the content (§2.1). `PpClientData` serves as the model shared by both readers. The shared classes keep their names. `PpClientData` carries the enums of PP's wire format, `PpWire.Entry.Kind` for bookings and `PpWire.Cost.Kind` for their units; the Ghostfolio converter produces those values. |
| 3 | Target | New portfolios, cash accounts and securities accounts in the user's tenant, as for PP files. |
| 4 | Cash | Before any booking that would make a cash account negative, the shortfall is deposited (*funding*). At each Ghostfolio balance date, the difference from the reported balance is deposited or withdrawn (*correction*). The balances on those dates then match Ghostfolio (§5.2). |
| 5 | Exchange rates | Ghostfolio records an activity only in its own currency. When it differs from the cash account currency, the cash amount is computed with GT's close of the pair on the booking day (§5.1). |
| 6 | Dividend fee | The `fee` of a dividend becomes `transactionCost`. Ghostfolio has no tax field. A dividend therefore carries no `taxCost`, and GT's tax reports do not show withholding tax from this import. |
| 7 | Splits | The export writes the stored quantities, which Ghostfolio keeps as booked and adjusts only when it calculates. The proposal is therefore `ORIGINAL`. `PpSplitDetector` still runs; when the majority of its decided bookings says `ADJUSTED`, that becomes the proposal and the analysis warns. No choice is forced (§6.3). |
| 8 | Securities | The importer never creates a security. Matching uses the ISIN where the file has one, otherwise data source and symbol against GT's connector settings (§6.1). |
| 9 | Not imported | `LIABILITY` activities, activities of an unknown type, drafts, activities dated after today, tags, platforms, and the countries, sectors and holdings of custom asset profiles. The analysis counts them. |
| 10 | Dates | An instant at exactly `00:00:00.000Z` stands for its UTC date. Any other instant is converted with the browser's time zone, `ClientClock.zone()` (§2.4). |
| 11 | Reader source | Ghostfolio is licensed under AGPL-3.0. GT reads only the documented structure of the export. No Ghostfolio code, type definition or test file is copied; the fixtures are written for GT (§10). |
| 12 | Excluding a security | Offered only for files whose cash the import funds (`PpClientData.fundCash()`), i.e. Ghostfolio files (§4.2). Funding and correction (§5.2) keep the cash accounts consistent without the excluded bookings. In a PP file every booked security stays mandatory: an excluded purchase would leave the cash balance too high and later sales without units. |
| 13 | Execution | Inside the request, like a PP import. Background execution of imports is not part of this work; when it is added, it holds the uploaded bytes of either format together with the zone resolved at admission. |

## 2. The Ghostfolio file

### 2.1 Recognition

Add `grafioschtrader.ppimport.ImportFileReader` with
`read(byte[] content, String password, ZoneId zone)`, returning `ImportDocument(String format, int version,
PpClientData data)`. `PortfolioPerformanceImportResource.analyze` and `PpImportService.execute` call it instead of
`PpFileReader.read` followed by `PpModelConverter.convert`. Both pass `ClientClock.zone()`, resolved on the request
thread (§2.4).

- Content whose first non-whitespace byte is `{` goes to `GhostfolioReader`. The reader requires a root object with an
  array `activities`; otherwise it throws `PpFileReader.invalid("unknown.format")`.
- Everything else goes to `PpFileReader` as today.
- The password part is ignored for Ghostfolio files.

`GhostfolioReader` parses with Jackson 3 (`tools.jackson.databind.ObjectMapper`, tree model `JsonNode`) and ignores
unknown fields. The multipart limit of 50 MB applies.

`format` is `Ghostfolio <meta.version>`. `version` is the major number of `meta.version`, or 0 when `meta` is missing
or the value is not a release number (`dev`). Ghostfolio's own import does not read `meta`, so a file without it is
accepted. The tested version is 3.105.0. A file with a higher major version is the warning `PpFindingCode.VERSION`.

### 2.2 Fields read

| Element | Fields |
|---------|--------|
| `accounts[]` | `id`, `name`, `currency`, `comment`, `platformId`, `tags`, `balances[]` with `date`, `value`, `comment` |
| `activities[]` | `id`, `accountId`, `type`, `date`, `dataSource`, `symbol`, `currency`, `quantity`, `unitPrice`, `fee`, `comment`, `tags` |
| `assetProfiles[]` | `dataSource`, `symbol`, `name`, `currency`, `isin`, `assetClass`, `assetSubClass` |
| `platforms[]` | `id`, `name` |
| `user.settings` | `currency` |

The export lists in `assetProfiles` only the custom profiles the user created in Ghostfolio, mostly with data source
`MANUAL`. An activity on a provider symbol, such as `YAHOO`/`MSFT`, has no profile in the file: no name, no ISIN and no
profile currency.

### 2.3 Values

- `quantity`, `unitPrice` and `fee` are non-negative in Ghostfolio. A negative value is an error of the analysis
  (`GF_NEGATIVE`).
- The value of an activity is `quantity × unitPrice` for every type, as Ghostfolio computes it.
- `fee` is in the activity currency.
- The activity currency `C` is the activity's `currency`, otherwise the currency of its asset profile. With neither,
  the activity is an error (`GF_CURRENCY`).
- When `C` is a minor unit known to `MinorCurrencyUnit` (`GBp`, `GBX`, `ZAc`, `ZAX`), `unitPrice` and `fee` are divided
  by `MinorCurrencyUnit.MINOR_TO_MAJOR_DIVIDER` and `C` becomes the major currency. The conversion is counted in
  `PpClientData.conversions` (warning `PpFindingCode.MINOR`). Ghostfolio's minor units `ILA` and `USX` are not in
  `MinorCurrencyUnit`.
- A currency that is not among `GlobalparametersService.getCurrencies()` is an error (`GF_CURRENCY`).

The converter cannot throw for these cases, because the analysis must list every offending activity. It collects them
in `PpClientData.rejections` (§3); `PpAnalysisService` reports each as an error, and `PpImportService` refuses a file
with rejections.

### 2.4 Dates

Ghostfolio writes `date` with `Date.toISOString()`. Its own import files and API entries carry UTC midnight. A date
entered in Ghostfolio's browser dialog is local midnight converted to UTC: `2023-01-02T23:00:00.000Z` is 3 January
for a user in Zürich.

- An instant at exactly `00:00:00.000Z` becomes that UTC date.
- Any other instant is converted into `ClientClock.zone()`, and its local date is taken. That is the zone of the
  header `BaseConstants.TIME_ZONE_HEADER` (`x-time-zone`), which `authInterceptor` adds to every API request with
  `Intl.DateTimeFormat().resolvedOptions().timeZone`. Without a valid header `ClientClock` returns UTC. The resource
  then reports the warning `GF_ZONE` when the file contains instants other than UTC midnight.
- `transactionTime` is that date at 00:00, a local wall-clock value like every GT booking time.
- The same rule applies to `balances[].date`. The analysis shows the zone it used (§4.2).
- The zone decides the booking dates, so it is part of the dry-run receipt: `PpDryRunProof.issue` and `consume` take
  the zone id as a further argument and include it in the digest. An import is accepted only with the zone of its
  dry run.

Activities dated after today (`ClientClock.today()`) and activities whose `tags` contain Ghostfolio's draft tag
`0c077abd-eca2-4cbb-818c-6cefbf2d169a` are not imported and are counted (decision 9). An activity or account tagged
*Exclude from Analysis* (`f2e868af-8333-459f-b161-cbc6544c24bd`) is imported; the analysis warns with its count,
because GT includes it in every evaluation (`GF_EXCLUDED`).

## 3. Conversion into `PpClientData`

`GhostfolioConverter.convert(JsonNode root, ZoneId zone)` builds `PpClientData`.

**Base currency.** `baseCurrency` is `user.settings.currency`, otherwise the currency held by most accounts.

**Accounts.** Each Ghostfolio account becomes an `Account` with `id`, `name`, `currency` and `comment` as note.
Activities with `accountId = null` go to one synthetic account with id `ghostfolio:unassigned`, named after the
NLS key `GF_UNASSIGNED` in the user's language and held in the base currency. It exists only when such activities
occur.

**Securities accounts.** A Ghostfolio account with at least one `BUY`, `SELL` or `DIVIDEND` also becomes a `Depot`
with id `<accountId>:depot`, the account name, and `reference` = the account id. The reference links depot and account
in `PpStructure`, so each Ghostfolio account forms one proposed GT portfolio. The user merges portfolios in the
mapping view; the platform name of each account is shown there as a hint for grouping.

**Securities.** Each distinct pair `dataSource` + `symbol` that an investment activity references becomes an
`Instrument`:

| Field | Value |
|-------|-------|
| `id` | `<dataSource>:<symbol>` |
| `name` | profile `name`, otherwise `symbol` |
| `currency` | profile `currency` after §2.3, otherwise the `C` of its first activity |
| `isin` | profile `isin`, otherwise `null` |
| `ticker` | `symbol` |
| `feed` | `dataSource` |

The custom profiles of `FEE` and `INTEREST` activities become no instrument; their `name` goes into the booking's note.

**New components of `PpClientData`.** `PpModelConverter` sets the empty or false value of each:

| Component | Type | Ghostfolio value |
|-----------|------|------------------|
| `balances` | `List<Balance>`, `Balance(String account, LocalDate date, double value, String note)` | the account balances, without those dated after today |
| `fundCash` | `boolean` | `true` |
| `rejections` | `List<Rejection>`, `Rejection(PpFindingCode code, String subject)` | activities with negative values or without a supported currency (§2.3), subject = activity id |
| `platforms` | `Map<String, String>`, account id → platform name | from `accounts[].platformId` and `platforms[]` |

**Counts.** Activities and content that are not imported go into the existing `PpClientData.ignored` map, which the
analysis already reports as `PpFindingCode.IGNORED` with the label `gt.ppimport.<category>`. New categories: `drafts`,
`future`, `liabilities`, `unknowntypes`, `zerofees`, `tags` and `profiledata` (countries, sectors and holdings of custom
profiles).

**Bookings.** One `PpBooking` per imported activity. The booking `id` is the Ghostfolio activity `id`, `currency` is
`C`, and the note is the Ghostfolio `comment`, for `FEE` and `INTEREST` prefixed with the profile name.

| Ghostfolio | `Kind` | `account` / `depot` | `shares` | `amount` in `C` | units |
|------------|--------|---------------------|----------|-----------------|-------|
| `BUY` | `PURCHASE` | account / its depot | `quantity` | `quantity × unitPrice + fee` | `FEE` = `fee` |
| `SELL` | `SALE` | account / its depot | `quantity` | `quantity × unitPrice − fee` | `FEE` = `fee` |
| `DIVIDEND` | `DIVIDEND` | account / its depot | `quantity` | `quantity × unitPrice − fee` | `FEE` = `fee` |
| `INTEREST` | `INTEREST` | account | 0 | `quantity × unitPrice − fee` | none |
| `FEE` | `FEE` | account | 0 | `fee + quantity × unitPrice` | none |
| `LIABILITY`, other | not imported, counted in `ignored` (`liabilities`, `unknowntypes`) | | | | |

`exDate` stays `null`; Ghostfolio has no ex-date. A `FEE` whose amount is 0 is not imported and is counted
(`zerofees`). The amounts are still in `C`; §5.1 completes them into the cash account currency before the planner
runs.

## 4. Structure and endpoints

### 4.1 Portfolios and accounts

The structure rules of the pipeline apply unchanged: names cut to 25 characters with counters, notes cut to
`BaseConstants.FID_MAX_LETTERS`, one trading platform plan per securities account, cost basis method and currency per
portfolio, the limits of `EntityLimitService.fitsWithinLimit` and `TransactionJpaRepositoryImpl.
throwWhenTransactionLimitReached`. The transaction rows counted for the limit include the funding and correction
deposits and withdrawals of §5.2. Ghostfolio has no retired accounts, so `activeToDate` stays `null`.

### 4.2 Endpoints and DTOs

`/analyze`, `/dryrun` and `/import` at `RequestGTMappings.PPIMPORT_MAP` keep their multipart parts; the zone comes
from the request header (§2.4). `format` names Ghostfolio and its version (§2.1), and the booking counts use the
Ghostfolio type with the GT booking type it maps to. The DTOs gain these components, each `null` or `false` for a PP
file:

| DTO | Component | Content |
|-----|-----------|---------|
| `PpAnalysisResult` | `String zone` | the zone id used for the dates (§2.4) |
| `PpAnalysisResult.AccountRow` | `String platform` | the Ghostfolio platform name of the account, a grouping hint |
| `PpAnalysisResult.AccountRow` | `CashCompletion completion` | `CashCompletion(int fundingCount, double fundingSum, int depositCount, double depositSum, int withdrawalCount, double withdrawalSum)` of §5.3 |
| `PpAnalysisResult.InstrumentMatch` | `String feed` | the Ghostfolio `dataSource`, shown beside the symbol where there is no ISIN |
| `PpAnalysisResult.InstrumentMatch` | `boolean excludable` | `true` for every instrument of a file with `fundCash` |
| `PpImportMapping.Selection` | `Boolean exclude` | `true` leaves the security and its bookings out |
| `PpRowStatus` | `EXCLUDED` | report status of a booking of an excluded security |

`AccountRow.balance` of a cash account is `null` in the analysis when it depends on a currency pair that does not exist
yet; the dry run report shows it. The TypeScript interfaces in `frontend/src/app/ppimport/model/pp-analysis-result.ts`
follow the DTOs and stay registered in `src/report-response.ratchet.spec.ts`.

`exclude = true` is valid only when `data.fundCash()` is true (decision 12); for a PP file the mapping validation of
`PpAnalysisService` and `PpImportService` rejects it. An excluded security needs no `idSecuritycurrency`, split or bond
choice. `PpLayout` drops its bookings before `PpImportPlanner.plan`, and the report lists them with
`PpRowStatus.EXCLUDED`. The receipt digests the mapping, so a changed exclusion needs a new dry run. Otherwise the
mapping validation of the pipeline applies, including the refusal of a mapped security in another currency, of a
margin instrument and of a non-investable index.

## 5. Cash

### 5.1 Amounts in the cash account currency

`S` = currency of the mapped GT security, `A` = cash account currency, `C` = activity currency after §2.3. Rates are
GT closes of the pair on the booking date, `CurrencypairJpaRepositoryImpl.getClosePriceForDate`, loaded by
`PpImportRates`. `PpImportRates.prepare` also collects the pairs *C → S* and *C → A* that this section needs.

For `C ≠ S` the price is converted first. This is the warning `GF_PRICE_CONVERTED`:

```
unitPrice_S = unitPrice × close(C → S)
fee_S       = fee × close(C → S)
```

`GhostfolioCashCompletion.complete(PpClientData data, PpLayout layout, PpImportRates.Rates rates)` rewrites every booking whose
currency is not `A` into `A`, before `PpImportPlanner.plan`:

```
r          = close(S → A)                      (1 when S = A)
grossA     = round(quantity × unitPrice_S × r, precision(A))
feeA       = round(fee_S × r, precision(A))
PURCHASE   amount = grossA + feeA
SALE       amount = grossA − feeA
DIVIDEND   amount = grossA − feeA
GROSS_VALUE unit:  amount = grossA, fxAmount = quantity × unitPrice_S, fx = S, rate = r   (only when S ≠ A)
FEE unit:          amount = feeA
INTEREST, FEE      amount = round(amount_C × close(C → A), precision(A))
```

`precision(A)` is `GlobalparametersService.getPrecisionForCurrency(A)`. The planner then computes
`quotation = unitPrice_S` and `transactionCost = fee_S` from these units, as for a PP booking with a foreign gross
value. It also adds `acceptableRoundingStep`. The rates are GT's own closes, so the pipeline's deviation check passes;
a booking whose pair has no close on that day, and no last price within
`GlobalConstants.EX_CHANGE_RATE_DAYS_LIMIT_LATEST_PRICE`, is an error with the message key
`gt.ppimport.currencypair.no.rate`.

In the analysis the step uses only pairs that exist. A booking that needs a pair not yet created keeps its amount
open, and its cash account shows no balance (§4.2). The dry run creates the pairs first, as for PP files, and
completes every booking.

### 5.2 Funding and correction

`PpImportPlanner` handles both when `data.fundCash()` is true. It already keeps the running balance per cash account
in planner order.

**Funding.** Before a leg that would make the running balance of a cash account negative, the planner inserts a
`DEPOSIT` of the shortfall into that account. It is rounded up to the next minor unit of `A`, carries the same
`transactionTime` and the note `GF FUNDING`. Because deposits come first in the planner order of one time,
`checkOverdraftAllowed` sees the funded balance. The funding deposit belongs to the planned booking it precedes.

**Correction.** For each `Balance` of an account, in date order, the planner computes after the last booking of that
date:

```
difference = round(balance.value − running balance, precision(A))
difference > 0  → DEPOSIT    of difference
difference < 0  → WITHDRAWAL of |difference|
difference = 0  → nothing
```

- The correction is a planned booking of its own. Its `transactionTime` is the balance date at 23:59:59, its source id
  is `<accountId>:balance:<date>`, and its note is `GF BALANCE` followed by the balance comment.
- A balance before the first booking of its account becomes the opening deposit.
- Funding deposits before a balance date are absorbed by its correction.
- After the last balance date only funding applies.
- An account without balances is only funded.
- A negative reported balance makes the account negative after its correction. The account then receives
  `borrowingRate = 0.0`, as for an overdrawn PP account, and the analysis says so.

The date rules of the pipeline apply to funding and correction bookings: dated before 2000-01-03 or within the
tenant's closed period, they are errors of the analysis. A balance dated before the first booking but within the
closed period is an error as well; nothing is moved to another day.

### 5.3 What the user sees

Per cash account, the analysis and the report show the number and sum of funding deposits, correction deposits and
correction withdrawals, and the end balance (`AccountRow.completion`, §4.2). Funding and correction are the warning
`GF_FUNDING` on every account that has them. These bookings are part of the deposits and withdrawals of the portfolio in every GT report.

## 6. Securities and bookings

### 6.1 Matching

Only instruments referenced by an imported booking are mapped. Candidates, in this order:

1. With ISIN: `SecurityJpaRepository.findByIsinAndCurrency(isin, currency)`, proposed automatically; `findByIsin` in
   another currency only as a hint.
2. With a data source that GT has a connector for: GT securities whose history or intraday connector is that connector
   and whose `urlHistoryExtend` or `urlIntraExtend` equals the symbol, case ignored, in the instrument's currency. One
   match is proposed automatically, several are shown as hints.

   | Ghostfolio `dataSource` | GT connector id |
   |-------------------------|-----------------|
   | `YAHOO` | `BaseFeedConnector.ID_PREFIX + "yahoo"` |
   | `EOD_HISTORICAL_DATA` | `ID_PREFIX + "eodhistoricaldata"` |
   | `ALPHA_VANTAGE` | `ID_PREFIX + "alphavantage"` |
   | `COINGECKO`, `FINANCIAL_MODELING_PREP`, `GOOGLE_SHEETS`, `RAPID_API`, `GHOSTFOLIO`, `MANUAL` | none |

   Add the named query `Security.findByConnectorSymbol` in `jpa-named-queries.properties` with parameters connector
   id, symbol and currency. It reads `security` joined with `securitycurrency`, restricted to securities visible to the
   tenant (`id_tenant_private IS NULL OR id_tenant_private = :idTenant`). Document it in `SecurityJpaRepository`.
3. The symbol up to its first `.` (Yahoo `NESN.SW` → `NESN`) with `findByTickerSymbolAndCurrency`, as a hint.
4. Otherwise no proposal; the user searches in the existing instrument search dialog or creates the security with the
   prefill of the pipeline (ISIN where known, currency, name, ticker = symbol).

GT keeps cryptocurrencies as currency pairs, on which no booking can be made (`Currencypair`). An instrument with
data source `COINGECKO`, an asset subclass `CRYPTOCURRENCY`, or a Yahoo symbol ending in `-` followed by a currency
code (`BTC-USD`) gets no proposal. The analysis says why (`GF_CRYPTO`). The user maps an existing GT security, such as an exchange
traded product, or excludes the instrument. Custom `MANUAL` profiles of other asset classes, such as real estate, are
handled the same way.

### 6.2 Booking rules

The pipeline's rules for purchases, sales, dividends, interest and fees apply to the completed bookings of §5.1:

- A dividend is booked by the pipeline's rule in `PpImportPlanner.dividendDepot`: the securities account of the same
  GT portfolio with the largest holding on the payment date, the one whose settlement account is the dividend's
  account when no securities account holds any. With one Ghostfolio account per portfolio this is the account's own
  depot. With none, the analysis reports `PpFindingCode.DIVIDEND_NO_SECURITYACCOUNT`.
- A dividend with `quantity = 0` takes the holding on the payment date.
- `FEE` and `INTEREST_CASHACCOUNT` carry no security and no securities account.
- A purchase or sale with zero units is an error.
- The bond rule (units as recorded or divided by 100) applies to securities whose GT asset class is
  `AssetclassType.FIXED_INCOME` or `CONVERTIBLE_BOND`.
- The date rules apply: `OLDEST_TRADING_DAY`, `trading_days_plus` for purchases, sales and dividends, and the effective
  `closedUntil`. Ghostfolio accepts any calendar day, so a purchase on 1 January is common there and an error here.

Ghostfolio does not detect duplicate activities within one file. They are imported as they are.

### 6.3 Splits

For a security with GT splits after the booking date, `PpSplitDetector` compares the implied price of each booking
with GT's adjusted close, as for PP files. The proposal is the majority of its decided bookings, otherwise `ORIGINAL`
(decision 7). With `ADJUSTED` the planner divides the units by the split factor. The export contains no splits. When
GT lacks a split that occurred, a later sale of more units than GT holds fails in the dry run with `units.less.zero`;
the split is then recorded on the GT security and the file analysed again.

## 7. Dry run and import

`PpImportService.execute` reads the file through `ImportFileReader` (§2.1) with `ClientClock.zone()` of the request
and passes the zone id to `PpDryRunProof` (§2.4). It creates missing currency pairs in a separately committed step,
runs the completion of §5.1, plans, and saves inside one `TransactionTemplate`. The dry run rolls everything back
except the currency pairs. Analyses and dry runs of Ghostfolio files count against the same daily allowance as PP
files.

## 8. Frontend

- `PpImportUploadDialogComponent` accepts `.portfolio,.zip,.json` (`DynamicFieldHelper.createFileUpload`). The
  password field stays optional; its help text says it is needed only for encrypted PP files.
- The menu text `IMPORT_PORTFOLIO_PERFORMANCE` becomes *Import from Portfolio Performance or Ghostfolio* /
  *Aus Portfolio Performance oder Ghostfolio importieren*. The key stays.
- `PpAnalysisComponent` shows the zone of `PpAnalysisResult.zone` (§2.4).
  - The account rows show the platform name and the funding and correction figures of `AccountRow.completion`.
  - The security mapping (`PpMappingTableComponent`) shows `feed` and symbol where there is no ISIN. Its row context
    menu offers *exclude* for an instrument with `excludable`; an excluded row needs no further choice.
  - The report table translates `PpRowStatus.EXCLUDED`.
- New `PpFindingCode` values: `GF_NEGATIVE`, `GF_CURRENCY`, `GF_PRICE_CONVERTED`, `GF_FUNDING`, `GF_CRYPTO`,
  `GF_EXCLUDED`, `GF_ZONE`. Their message keys follow `PpFindingCode.key()`: `gt.ppimport.gf.negative` and so on.
- New texts in `grafioschtrader-common/src/main/resources/message/messages.properties` and `messages_de.properties`:
  the keys of the new finding codes, the `ignored` categories of §3 (`gt.ppimport.drafts`, …), `GF_UNASSIGNED`,
  `EXCLUDED`, and the column headers of the new fields, derived from their names.

## 9. What the analysis reports

Errors, in addition to those of the pipeline:

- negative `quantity`, `unitPrice` or `fee`;
- missing or unsupported activity currency (§2.3);
- `exclude` in the mapping of a PP file (§4.2);
- funding or correction bookings before 2000-01-03 or within the closed period (§5.2);
- missing close for a pair of §5.1.

Warnings, in addition:

- funding and correction per account (§5.3);
- prices converted from another currency (§5.1);
- instruments without proposal because they are cryptocurrencies or custom profiles (§6.1);
- activities and accounts tagged *Exclude from Analysis* (§2.4);
- drafts, activities after today, `LIABILITY` and unknown types, zero fees, with counts (decision 9);
- a missing or invalid time zone header (§2.4) and a file version above the tested one (§2.1).

## 10. Tests

Fixtures in `grafioschtrader-server/src/test/resources/testdata/ghostfolio/`, written for GT:

- `ghostfolio-basic.json`:
  - two accounts in EUR and USD on one platform and an activity without account;
  - purchases and sales with fees, a dividend with fee, interest, a fee on a custom profile;
  - a purchase in `GBp`, a purchase on an ISIN custom profile;
  - balances before, between and after the bookings, one of them negative;
  - a draft, an activity in 2050, a `LIABILITY`;
  - a purchase on 1 January.
- `ghostfolio-dates.json`: the same purchase once at `T00:00:00.000Z` and once at `T23:00:00.000Z` of the previous
  day, read with `Europe/Zurich` and `America/New_York`.
- `ghostfolio-export.json`: a real export created by the user from an invented portfolio in a Ghostfolio 3.105.0
  instance, with the version recorded in a `SOURCE.md` beside it. It checks that the reader accepts what Ghostfolio
  actually writes.
- `expected-basic.json`: units per security and securities account as GT stores them, and balance per account,
  including the funding and correction bookings. The values are computed by hand.

Test classes:

- `GhostfolioReaderTest`: recognition against PP files and Ghostfolio CSV, missing `meta`, the date rule with both
  zones, minor units, rejections, drafts, future activities and the counts of decision 9.
- `GhostfolioConverterTest`: accounts, the unassigned account, depots and their references, instrument ids, the
  booking table of §3.
- `PpImportPlannerTest`, extended: funding before a purchase on a day with a later dividend, the correction on a
  balance date with funding before it, an opening balance, a negative balance, an account without balances, the
  completion of §5.1 with `S ≠ A` and with `C ≠ S`, each computed by hand.
- `GhostfolioImportResourceTest` (test database, in `ResourceTestSuite_50` after `PpImportResourceTest`): the dry run
  leaves only currency pairs, the import produces `expected-basic.json`, and `scripts/check-hold-tables.mjs` reports
  no difference for the tenant. An import with a time zone header other than that of its dry run is refused; an
  excluded security leaves its bookings out; `exclude` in the mapping of a PP file is refused. The test reuses the
  raised daily allowance that the test migration `V29__pp_import_daily_budget.sql` grants the shared fixture user.
- Playwright spec `515-ghostfolio-import.spec.ts`: upload, mapping, dry run and import of `ghostfolio-basic.json`
  after the purchase on 1 January has been removed from a copy. It cleans up at its start and in its teardown through
  REST in reverse order: bookings, then accounts, then portfolios.

## 11. Delivery

One stage of about 1.5–2 weeks, before the background execution of imports (decision 13). The reader, converter and
their tests (§2, §3, §10) come first, then the cash completion and the planner extension (§5), then the endpoints,
receipt and frontend (§4, §7, §8).

## 12. Limitations visible to the user

These go into the gt-user-manual when the feature ships, as a section or subpage under the page *Import from
Portfolio Performance*, which keeps its title and is reached by the same help link:

- Only the JSON export of Ghostfolio is read, not its CSV format.
- Ghostfolio records no deposits, withdrawals or transfers. GT adds deposits where an account would become negative
  and corrects the balance at each balance date of Ghostfolio. These bookings appear as deposits and withdrawals in
  GT's reports, and the cash balance between two balance dates may differ from Ghostfolio's.
- Amounts in a currency other than the cash account's are converted with GT's exchange rate of the booking day, not
  with the rate Ghostfolio used.
- The fee of a dividend is booked as a fee. Withholding tax recorded there does not appear in GT's tax reports.
- Liabilities, drafts, future activities, tags and the country, sector and holding data of custom profiles are not
  imported.
- Cryptocurrencies cannot be held directly in GT. Their activities are imported only on a GT security chosen by the
  user, for example an exchange traded product.
- Purchases, sales and dividends on 1 January, 25 December or before 2000-01-03 are not imported; the analysis lists
  them.
- Dates entered in Ghostfolio's browser dialog are converted with the time zone of the browser that uploads the file.
- A security can be left out of a Ghostfolio import; its activities are then missing, and the funding covers the cash.
  In a Portfolio Performance file every security with bookings must be mapped.
- Analyses and import checks of Ghostfolio files count against the same daily allowance as those of Portfolio
  Performance files.
- Each import creates new portfolios; importing the same file twice creates them twice.
