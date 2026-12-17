# Import from Ghostfolio — Specification

**Code baseline:** backend 0.41.0, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`.

A user who keeps a portfolio in Ghostfolio (github.com/ghostfolio/ghostfolio, self-hosted or ghostfol.io) exports it
with *My Ghostfolio → Export Data* and uploads the JSON file. The import creates new portfolios with cash accounts,
securities accounts and bookings in the user's tenant.

The import is a second reader for the import pipeline of Portfolio Performance files in `grafioschtrader.ppimport`.
The Ghostfolio reader converts the file into `PpClientData`. From there `PpAnalysisService`, the mapping view,
`PpImportPlanner`, `PpImportRates` and `PpImportService` do the work, with the endpoints `/analyze`, `/dryrun` and
`/import` of `PortfolioPerformanceImportResource`. Rules that this document does not restate, such as names, limits,
dates, closed period, bonds, the dry run, its single-use receipt (`PpDryRunProof`), the daily allowance for analyses
and dry runs (`LimitKeyConfig.KEY_DAY_PP_IMPORT_REQUEST`, charged by `PpRequestBudget`) and error handling, are those
of that pipeline.

Ghostfolio records no cash movements. Its accounts carry only balances at single dates. The import funds the cash
accounts and reconciles them with those balances (§6). Every booking is then saved through the validating save path
of `TransactionJpaRepositoryImpl`, like a booking entered by hand.

Ghostfolio is the first export of a portfolio tracker that the pipeline reads: a file with securities bookings but
without cash movements of its own. §2 defines the building blocks that every such reader shares, so that a further
reader supplies only the rules of its file.

## 1. Decisions

| # | Decision | Choice |
|---|----------|--------|
| 1 | File format | Only the JSON export of Ghostfolio. Ghostfolio's CSV import format (`Date, Code, DataSource, Currency, Price, Quantity, Action, Fee, Note`) has no accounts and no balances, so it is rejected as an unknown format. |
| 2 | Pipeline | Same endpoints, same mapping view, same menu entry. The format is recognised from the content (§3.1). `PpClientData` serves as the model shared by all readers and uses enums of its own; only `PpFileReader` and `PpModelConverter` know PP's wire format (§2.1). The shared classes keep their names. |
| 3 | Target | New portfolios, cash accounts and securities accounts in the user's tenant, as for PP files. |
| 4 | Cash | Before any booking that would make a cash account negative, the shortfall is deposited (*funding*). At each Ghostfolio balance date, the difference from the reported balance is deposited or withdrawn (*correction*). The balances on those dates then match Ghostfolio (§6.2). |
| 5 | Exchange rates | Ghostfolio records an activity only in its own currency. When it differs from the cash account currency, the cash amount is computed with GT's close of the pair on the booking day (§2.5, §6.1). |
| 6 | Dividend fee | The `fee` of a dividend becomes `transactionCost`. Ghostfolio has no tax field. A dividend therefore carries no `taxCost`, and GT's tax reports do not show withholding tax from this import. |
| 7 | Splits | The export writes the stored quantities, which Ghostfolio keeps as booked and adjusts only when it calculates. The proposal is therefore `ORIGINAL`. `PpSplitDetector` still runs; when the majority of its decided bookings says `ADJUSTED`, that becomes the proposal and the analysis warns. No choice is forced (§7.3). |
| 8 | Securities | The importer never creates a security. Matching uses the ISIN where the file has one, otherwise data source and symbol against GT's connector settings (§7.1). |
| 9 | Not imported | `LIABILITY` activities, activities of an unknown type, drafts, activities dated after today, tags, platforms, and the countries, sectors and holdings of custom asset profiles. The analysis counts them. |
| 10 | Dates | An instant at exactly `00:00:00.000Z` stands for its UTC date. Any other instant is converted with the browser's time zone (§3.4). |
| 11 | Reader source | Ghostfolio is licensed under AGPL-3.0. GT reads only the documented structure of the export. No Ghostfolio code, type definition or test file is copied; the fixtures are written for GT (§11). |
| 12 | Excluding a security | Offered only for files whose cash the import funds (`PpClientData.fundCash()`), i.e. Ghostfolio files (§5.2). Funding and correction (§6.2) keep the cash accounts consistent without the excluded bookings. In a PP file every booked security stays mandatory: an excluded purchase would leave the cash balance too high and later sales without units. |
| 13 | Execution | Inside the request, like a PP import. Background execution of imports is not part of this work; when it is added, it holds the uploaded bytes of either format together with the `ImportContext` built at admission (§2.2). |

## 2. Shared building blocks

Each building block exists once in `grafioschtrader.ppimport`. For a PP file none of them changes a result.

| Building block | Section |
|----------------|---------|
| Model enums independent of PP's wire format | §2.1 |
| `ImportFileReader`, `ImportContext`, zone in the receipt | §2.2 |
| Components of `PpClientData` and counts in `ignored` | §2.3 |
| Format-neutral finding codes | §2.4 |
| Currency completion with pending bookings | §2.5 |
| Dividend on the booking's securities account | §2.6 |
| Format-neutral texts | §2.7 |
| Exclusion of a security and the new DTO components | §5.2 |
| Funding and correction of cash accounts | §6.2 |

### 2.1 Model enums

`PpClientData` declares its own enums with the names and values of the wire format:

| Enum | Values |
|------|--------|
| `PpBooking.Kind` | `PURCHASE`, `SALE`, `INBOUND_DELIVERY`, `OUTBOUND_DELIVERY`, `SECURITY_TRANSFER`, `CASH_TRANSFER`, `DEPOSIT`, `REMOVAL`, `DIVIDEND`, `INTEREST`, `INTEREST_CHARGE`, `TAX`, `TAX_REFUND`, `FEE`, `FEE_REFUND` |
| `Unit.Kind` | `GROSS_VALUE`, `TAX`, `FEE` |
| `Event.Kind` | `STOCK_SPLIT`, `NOTE`, `DIVIDEND_PAYMENT` |

`PpModelConverter` maps the values of `PpWire.Entry.Kind`, `PpWire.Cost.Kind` and `PpWire.Event.Kind` by name. Apart
from it, only `PpFileReader` refers to `PpWire`; `PpClientData`, `PpAnalysisService`, `PpImportPlanner`,
`PpImportRates`, `PpImportService`, `PpLayout`, `PpLedger` and `PpStructure` use the model enums. The change alters no
result, and the tests of `grafioschtrader.ppimport` change only their imports.

### 2.2 Reading and context

`ImportFileReader.read(byte[] content, String password, ImportContext context)` returns `ImportDocument(String
format, int version, PpClientData data)`. `PortfolioPerformanceImportResource.analyze` and `PpImportService.execute`
call it instead of `PpFileReader.read` followed by `PpModelConverter.convert`. It recognises the format (§3.1) and
hands the context to the converter.

`ImportContext(ZoneId zone, boolean zoneGiven, LocalDate today, Set<String> currencies, Locale locale)` is built on
the request thread:

| Component | Source |
|-----------|--------|
| `zone` | `ClientClock.zone()`: the zone of the header `BaseConstants.TIME_ZONE_HEADER` (`x-time-zone`), which `authInterceptor` adds to every API request, otherwise UTC |
| `zoneGiven` | `ClientClock.hasZone()`, a new method that is true when the header holds a valid zone id |
| `today` | `ClientClock.today()` |
| `currencies` | the keys of `GlobalparametersService.getCurrencies()`, the set `PpImportService` already passes to `PpLayout` |
| `locale` | `User.createAndGetJavaLocale()` |

Readers and converters therefore need no security context.

The zone decides booking dates, so it is part of the dry-run receipt: `PpDryRunProof.issue` and `consume` take the
zone id as a further argument and include it in the digest beside file and mapping. An import is accepted only with
the zone of its dry run.

### 2.3 Components of `PpClientData`

`PpClientData` gains these components. `PpModelConverter` sets the value in the last column.

| Component | Type | Meaning | PP file |
|-----------|------|---------|---------|
| `fundCash` | `boolean` | The file records no cash movements of its own. The pipeline completes the currencies (§2.5), funds and corrects the cash accounts (§6.2) and offers exclusion (§5.2). | `false` |
| `balances` | `List<Balance>`, `Balance(String account, LocalDate date, double value, String note)` | balances reported by the file, used for the correction | empty |
| `rejections` | `List<Rejection>`, `Rejection(PpFindingCode code, String subject)` | rows the converter cannot convert, subject = the row's id in the file | empty |
| `notePrefix` | `String` | prefix of the notes the pipeline writes | `PP` |
| `pending` | `Set<String>` | ids of bookings awaiting a rate (§2.5) | empty |

- A converter collects rejections instead of throwing, so the analysis lists every offending row.
  `PpAnalysisService` reports each as an error, and `PpImportService` refuses a file with rejections.
- `PpImportService.transaction` writes `notePrefix` where it writes `PP` today, followed by the kind
  (`GF TAX_REFUND`). `PpStructure` names an unnamed portfolio after it instead of `PP`. The funding note is
  `<notePrefix> FUNDING`, the correction note `<notePrefix> BALANCE` (§6.2).
- Absent strings are `""`, never `null`, as `PpModelConverter` receives them from protobuf.
- Rows that a reader does not import go into the existing map `PpClientData.ignored`, reported as
  `PpFindingCode.IGNORED` with the label `gt.ppimport.<category>`. Shared categories are `unknowntypes` (rows of an
  unknown type), `future` (rows dated after `ImportContext.today`) and `zerofees` (fees or costs of 0). A reader adds
  categories for content only its format has.

### 2.4 Finding codes

`PpFindingCode` gains format-neutral codes:

| Code | Level | Case |
|------|-------|------|
| `CURRENCY` | error | a row without currency, or with one outside `ImportContext.currencies` |
| `ZONE` | warning | `zoneGiven` is false and the file contains instants that need a zone |
| `RATE_OPEN` | warning | a booking whose rate depends on a currency pair not yet created (§2.5) |
| `PRICE_CONVERTED` | warning | a booking whose quotation in the security currency is derived with a rate (§2.5) |
| `FUNDING` | warning | a cash account with funding or correction bookings (§6.2) |
| `NO_PROPOSAL` | warning | an instrument that the reader cannot match in principle, such as a cryptocurrency or a custom profile |

A code carries a format prefix only when no other format knows its case; Ghostfolio adds `GF_NEGATIVE` and
`GF_EXCLUDED`. The message keys follow `PpFindingCode.key()`: `gt.ppimport.currency`, `gt.ppimport.no.proposal`,
`gt.ppimport.gf.negative` and so on; none of them exists yet.

### 2.5 Currency completion

`PpCurrencyCompletion.complete(PpClientData data, Map<String, Security> securities, Map<Rate, Double> closes)` returns
a new `PpClientData` for a file with `fundCash`; for any other file it returns `data` unchanged. Notation: `X` =
`PpBooking.currency` as the reader wrote it, `S` = currency of the mapped GT security, `A` = currency of the booking's
account, `close(P → Q)` = GT's close of the pair on the booking date, or the last price within
`GlobalConstants.EX_CHANGE_RATE_DAYS_LIMIT_LATEST_PRICE`, and `precision(A)` =
`GlobalparametersService.getPrecisionForCurrency(A)`.

A security booking (purchase, sale, dividend, delivery) without a `GROSS_VALUE` unit is completed as follows; its
gross value `gross_X` and its `FEE` and `TAX` units `costs_X` are in `X`:

```
X = A ≠ S:   r = close(S → A)   grossA = gross_X                  grossS = grossA / r      costs stay
X = S ≠ A:   r = close(S → A)   grossS = gross_X                  grossA = round(grossS × r)   costs × r
otherwise:   k = close(X → S)   r = close(S → A)   grossS = gross_X × k   grossA = round(grossS × r)   costs × k × r
X = A = S:   nothing
amount            = grossA combined with the costs in A, as PpBooking.grossValue reverses it
GROSS_VALUE unit:   amount = grossA, currency = A, fxAmount = grossS (not rounded), fx = S, rate = r   (only S ≠ A)
```

- `r` is 1 when `S = A`. Converted costs are rounded to `precision(A)`. The planner then derives `quotation` and `transactionCost` from the
  units, as for a PP booking with a foreign gross value, and adds `acceptableRoundingStep`.
- A booking that the reader already gave a `GROSS_VALUE` unit, because the file states its rate, stays unchanged. The
  pipeline's deviation check (`PpFindingCode.DEVIATION`) applies to that rate.
- A cash booking (interest, fee, deposit, withdrawal and their refunds) with `X ≠ A` gets
  `amount = round(amount × close(X → A), precision(A))`.
- Each booking with `X ≠ S` raises `PRICE_CONVERTED`.

The step runs at two points:

| Point | Securities | Closes |
|-------|------------|--------|
| `PpAnalysisService.analyze`, after `match` | those resolved by `match` | existing pairs only, `CurrencypairJpaRepository.findByFromCurrencyAndToCurrency` and `getClosePriceForDate` |
| `Run.prepare` of `PpImportService`, before `PpImportPlanner.plan` | the mapped securities | `PpImportRates.Rates.closes()` after `rates.prepare`, which also collects the pairs `X → S`, `S → A` and `X → A` |

In the analysis the ledger, the split detection and the ratios are computed again on the completed data, and the
result reports these second values. Before the completion, the first pass values a booking of a `fundCash` file by its
own gross value in `X`, so it raises no `QUOTATION`.

**Pending bookings.** In the analysis a pair may not exist yet. A booking that needs it keeps no `GROSS_VALUE` unit,
the completion lists it in `pending`, and `PpLedger` reports `RATE_OPEN` for it instead of the blocking `QUOTATION`.
Its account shows no balance. The dry run creates the pairs first and completes every booking; a booking without a
close then is an error with the message key `gt.ppimport.currencypair.no.rate`.

### 2.6 Dividend on the booking's securities account

`PpImportPlanner.trade` books a dividend on `b.depot()` when it is not blank and that securities account holds the
security on the ex-date, or on the payment date without one. Otherwise it keeps `dividendDepot(b)`: the securities
account of the same GT portfolio with the largest holding, the one whose settlement account is the dividend's account
when none holds any. A user who merges two Ghostfolio accounts into one GT portfolio thus receives each dividend in
the securities account of its own Ghostfolio account. PP dividends are account bookings whose `Entry.depot` is empty,
so PP results stay unchanged.

### 2.7 Format-neutral texts

`PP_ANALYSIS`, `PP_READ_ONLY`, `pp.file` and `gt.ppimport.unknown.format` name only Portfolio Performance. Their texts
become neutral (*Import analysis*, *Analyse an export file. No accounts or bookings will be saved.*, *Import file*,
*Unknown or invalid file format.*), in English and German; the keys stay.

## 3. The Ghostfolio file

### 3.1 Recognition

`ImportFileReader` (§2.2) routes the content:

- Content whose first non-whitespace byte is `{` goes to `GhostfolioReader`. The reader requires a root object with an
  array `activities`; otherwise it throws `PpFileReader.invalid("unknown.format")`.
- Everything else goes to `PpFileReader` as today.
- The password part is ignored for Ghostfolio files.

`GhostfolioReader` parses with Jackson 3 (`tools.jackson.databind.ObjectMapper`, tree model `JsonNode`) and ignores
unknown fields. The multipart limit of 50 MB applies.

`format` is `Ghostfolio <meta.version>`. `version` is the major number of `meta.version`, or 0 when `meta` is missing
or the value is not a release number (`dev`). Ghostfolio's own import does not read `meta`, so a file without it is
accepted. The tested version is 3.105.0. A file with a higher major version is the warning `PpFindingCode.VERSION`.

### 3.2 Fields read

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

### 3.3 Values

- `quantity`, `unitPrice` and `fee` are non-negative in Ghostfolio. A negative value is the rejection `GF_NEGATIVE`.
- The value of an activity is `quantity × unitPrice` for every type, as Ghostfolio computes it.
- `fee` is in the activity currency.
- The activity currency `C` is the activity's `currency`, otherwise the currency of its asset profile. With neither,
  the activity is the rejection `CURRENCY`.
- When `C` is a minor unit known to `MinorCurrencyUnit` (`GBp`, `GBX`, `ZAc`, `ZAX`), `unitPrice` and `fee` are divided
  by `MinorCurrencyUnit.MINOR_TO_MAJOR_DIVIDER` and `C` becomes the major currency. The conversion is counted in
  `PpClientData.conversions` (warning `PpFindingCode.MINOR`). Ghostfolio's minor units `ILA` and `USX` are not in
  `MinorCurrencyUnit`.
- A currency outside `ImportContext.currencies` is the rejection `CURRENCY`.

Rejections are collected in `PpClientData.rejections` (§2.3).

### 3.4 Dates

Ghostfolio writes `date` with `Date.toISOString()`. Its own import files and API entries carry UTC midnight. A date
entered in Ghostfolio's browser dialog is local midnight converted to UTC: `2023-01-02T23:00:00.000Z` is 3 January
for a user in Zürich.

- An instant at exactly `00:00:00.000Z` becomes that UTC date.
- Any other instant is converted into `ImportContext.zone`, and its local date is taken. Without a valid zone header
  that zone is UTC, and the analysis warns with `ZONE` when the file contains such instants.
- `transactionTime` is that date at 00:00, a local wall-clock value like every GT booking time.
- The same rule applies to `balances[].date`. The analysis shows the zone it used (§5.2).

Activities dated after `ImportContext.today` are counted as `future`; activities whose `tags` contain Ghostfolio's
draft tag `0c077abd-eca2-4cbb-818c-6cefbf2d169a` are counted as `drafts` (decision 9). Neither is imported. An activity
or account tagged *Exclude from Analysis* (`f2e868af-8333-459f-b161-cbc6544c24bd`) is imported; the analysis warns
with its count (`GF_EXCLUDED`), because GT includes it in every evaluation.

## 4. Conversion into `PpClientData`

`GhostfolioConverter.convert(JsonNode root, ImportContext context)` builds `PpClientData` with `fundCash = true`,
`notePrefix = GF` and the account balances, without those dated after today, as `balances`.

**Base currency.** `baseCurrency` is `user.settings.currency`, otherwise the currency held by most accounts.

**Accounts.** Each Ghostfolio account becomes an `Account` with `id`, `name`, `currency` and `comment` as note.
Activities with `accountId = null` go to one synthetic account with id `ghostfolio:unassigned`, named after the
NLS key `GF_UNASSIGNED` in `ImportContext.locale` and held in the base currency. It exists only when such activities
occur.

**Securities accounts.** A Ghostfolio account with at least one `BUY`, `SELL` or `DIVIDEND` also becomes a `Depot`
with id `<accountId>:depot`, the account name, and `reference` = the account id. The reference links depot and account
in `PpStructure`, so each Ghostfolio account forms one proposed GT portfolio. The user merges portfolios in the
mapping view; the platform name of each account is shown there as a hint for grouping. `PpClientData` gains
`Map<String, String> platforms` (account id → platform name, from `accounts[].platformId` and `platforms[]`), empty
for other files.

**Securities.** Each distinct pair `dataSource` + `symbol` that an investment activity references becomes an
`Instrument`:

| Field | Value |
|-------|-------|
| `id` | `<dataSource>:<symbol>` |
| `name` | profile `name`, otherwise `symbol` |
| `currency` | profile `currency` after §3.3, otherwise the `C` of its first activity |
| `isin` | profile `isin`, otherwise `""` |
| `ticker` | `symbol` |
| `feed` | `dataSource` |

The custom profiles of `FEE` and `INTEREST` activities become no instrument; their `name` goes into the booking's note.

**Counts.** Besides the shared categories of §2.3, the converter counts `drafts`, `liabilities`, `tags` and
`profiledata` (countries, sectors and holdings of custom profiles).

**Bookings.** One `PpBooking` per imported activity. The booking `id` is the Ghostfolio activity `id`, `currency` is
`C`, and the note is the Ghostfolio `comment`, for `FEE` and `INTEREST` prefixed with the profile name.

| Ghostfolio | `Kind` | `account` / `depot` | `shares` | `amount` in `C` | units |
|------------|--------|---------------------|----------|-----------------|-------|
| `BUY` | `PURCHASE` | account / its depot | `quantity` | `quantity × unitPrice + fee` | `FEE` = `fee` |
| `SELL` | `SALE` | account / its depot | `quantity` | `quantity × unitPrice − fee` | `FEE` = `fee` |
| `DIVIDEND` | `DIVIDEND` | account / its depot | `quantity` | `quantity × unitPrice − fee` | `FEE` = `fee` |
| `INTEREST` | `INTEREST` | account | 0 | `quantity × unitPrice − fee` | none |
| `FEE` | `FEE` | account | 0 | `fee + quantity × unitPrice` | none |
| `LIABILITY`, other | not imported, counted as `liabilities` or `unknowntypes` | | | | |

`exDate` stays `null`; Ghostfolio has no ex-date. A `FEE` whose amount is 0 is not imported and is counted as
`zerofees`. The amounts are still in `C`; the completion of §2.5 brings them into the cash account currency (§6.1).

## 5. Structure and endpoints

### 5.1 Portfolios and accounts

The structure rules of the pipeline apply unchanged: names cut to 25 characters with counters, notes cut to
`BaseConstants.FID_MAX_LETTERS`, one trading platform plan per securities account, cost basis method and currency per
portfolio, the limits of `EntityLimitService.fitsWithinLimit` and `TransactionJpaRepositoryImpl.
throwWhenTransactionLimitReached`. The transaction rows counted for the limit include the funding and correction
deposits and withdrawals of §6.2. Ghostfolio has no retired accounts, so `activeToDate` stays `null`.

### 5.2 Endpoints and DTOs

`/analyze`, `/dryrun` and `/import` at `RequestGTMappings.PPIMPORT_MAP` keep their multipart parts; the zone comes
from the request header (§2.2). `format` names Ghostfolio and its version (§3.1), and the booking counts use the
Ghostfolio type with the GT booking type it maps to. The DTOs gain these components, each `null` or `false` for a PP
file:

| DTO | Component | Content |
|-----|-----------|---------|
| `PpAnalysisResult` | `String zone` | the zone id used for the dates (§3.4) |
| `PpAnalysisResult.AccountRow` | `String platform` | the Ghostfolio platform name of the account, a grouping hint |
| `PpAnalysisResult.AccountRow` | `CashCompletion completion` | `CashCompletion(int fundingCount, double fundingSum, int depositCount, double depositSum, int withdrawalCount, double withdrawalSum)` of §6.3 |
| `PpAnalysisResult.InstrumentMatch` | `String feed` | the data source of the file, shown beside the symbol where there is no ISIN |
| `PpAnalysisResult.InstrumentMatch` | `boolean excludable` | `true` for every instrument of a file with `fundCash` |
| `PpImportMapping.Selection` | `Boolean exclude` | `true` leaves the security and its bookings out |
| `PpRowStatus` | `EXCLUDED` | report status of a booking of an excluded security |

`AccountRow.balance` of a cash account is `null` in the analysis when one of its bookings is pending (§2.5); the dry
run report shows it. The TypeScript interfaces in `frontend/src/app/ppimport/model/pp-analysis-result.ts` follow the
DTOs and stay registered in `src/report-response.ratchet.spec.ts`.

`exclude = true` is valid only when `data.fundCash()` is true (decision 12); for a PP file the mapping validation of
`PpAnalysisService` and `PpImportService` rejects it. An excluded security needs no `idSecuritycurrency`, split or bond
choice. `PpLayout` drops its bookings before `PpImportPlanner.plan`, and the report lists them with
`PpRowStatus.EXCLUDED`. The receipt digests the mapping, so a changed exclusion needs a new dry run. Otherwise the
mapping validation of the pipeline applies, including the refusal of a mapped security in another currency, of a
margin instrument and of a non-investable index.

## 6. Cash

### 6.1 Amounts in the cash account currency

A Ghostfolio booking is written in the activity currency, so `X` of §2.5 is `C`. The completion brings each booking
into the cash account currency `A`:

- `C = A`: the cash amount is Ghostfolio's value, and the quotation in `S` is derived with `close(S → A)`.
- `C = S ≠ A`: the cash amount is converted with `close(S → A)`.
- otherwise the price is first converted into `S` with `close(C → S)`, then the cash amount with `close(S → A)`.

`INTEREST` and `FEE` in a currency other than `A` are converted with `close(C → A)`. Every booking with `C ≠ S` raises
`PRICE_CONVERTED`. The rates are GT's own closes, so the pipeline's deviation check passes.

### 6.2 Funding and correction

`PpImportPlanner` handles both when `data.fundCash()` is true. It already keeps the running balance per cash account
in planner order.

**Funding.** Before a leg that would make the running balance of a cash account negative, the planner inserts a
`DEPOSIT` of the shortfall into that account. It is rounded up to the next minor unit of `A`, carries the same
`transactionTime` and the note `<notePrefix> FUNDING`, here `GF FUNDING`. Because deposits come first in the planner
order of one time, `checkOverdraftAllowed` sees the funded balance. The funding deposit belongs to the planned booking
it precedes.

**Correction.** For each `Balance` of an account, in date order, the planner computes after the last booking of that
date:

```
difference = round(balance.value − running balance, precision(A))
difference > 0  → DEPOSIT    of difference
difference < 0  → WITHDRAWAL of |difference|
difference = 0  → nothing
```

- The correction is a planned booking of its own. Its `transactionTime` is the balance date at 23:59:59, its source id
  is `<accountId>:balance:<date>`, and its note is `<notePrefix> BALANCE` followed by the balance note.
- A balance before the first booking of its account becomes the opening deposit.
- Funding deposits before a balance date are absorbed by its correction.
- After the last balance date only funding applies.
- An account without balances is only funded.
- A negative reported balance makes the account negative after its correction. The account then receives
  `borrowingRate = 0.0`, as for an overdrawn PP account, and the analysis says so.

The date rules of the pipeline apply to funding and correction bookings: dated before 2000-01-03 or within the
tenant's closed period, they are errors of the analysis. A balance dated before the first booking but within the
closed period is an error as well; nothing is moved to another day.

### 6.3 What the user sees

Per cash account, the analysis and the report show the number and sum of funding deposits, correction deposits and
correction withdrawals, and the end balance (`AccountRow.completion`, §5.2). Funding and correction are the warning
`FUNDING` on every account that has them. These bookings are part of the deposits and withdrawals of the portfolio in
every GT report.

## 7. Securities and bookings

### 7.1 Matching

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
code (`BTC-USD`) gets no proposal, and the analysis says why (`NO_PROPOSAL`). The user maps an existing GT security,
such as an exchange traded product, or excludes the instrument. Custom `MANUAL` profiles of other asset classes, such
as real estate, are handled the same way.

### 7.2 Booking rules

The pipeline's rules for purchases, sales, dividends, interest and fees apply to the completed bookings of §6.1:

- A dividend is booked on the securities account of its Ghostfolio account by the rule of §2.6. With no securities
  account in the portfolio, the analysis reports `PpFindingCode.DIVIDEND_NO_SECURITYACCOUNT`.
- A dividend with `quantity = 0` takes the holding on the payment date.
- `FEE` and `INTEREST_CASHACCOUNT` carry no security and no securities account.
- A purchase or sale with zero units is an error.
- The bond rule (units as recorded or divided by 100) applies to securities whose GT asset class is
  `AssetclassType.FIXED_INCOME` or `CONVERTIBLE_BOND`.
- The date rules apply: `OLDEST_TRADING_DAY`, `trading_days_plus` for purchases, sales and dividends, and the effective
  `closedUntil`. Ghostfolio accepts any calendar day, so a purchase on 1 January is common there and an error here.

Ghostfolio does not detect duplicate activities within one file. They are imported as they are.

### 7.3 Splits

For a security with GT splits after the booking date, `PpSplitDetector` compares the implied price of each booking
with GT's adjusted close, as for PP files. The proposal is the majority of its decided bookings, otherwise `ORIGINAL`
(decision 7). With `ADJUSTED` the planner divides the units by the split factor. The export contains no splits. When
GT lacks a split that occurred, a later sale of more units than GT holds fails in the dry run with `units.less.zero`;
the split is then recorded on the GT security and the file analysed again.

## 8. Dry run and import

`PpImportService.execute` reads the file through `ImportFileReader` with the `ImportContext` of the request and passes
the zone id to `PpDryRunProof` (§2.2). It creates missing currency pairs in a separately committed step, runs the
completion of §2.5, plans, and saves inside one `TransactionTemplate`. The dry run rolls everything back except the
currency pairs. Analyses and dry runs of Ghostfolio files count against the same daily allowance as PP files.

## 9. Frontend

- `PpImportUploadDialogComponent` accepts `.portfolio,.zip,.json` (`DynamicFieldHelper.createFileUpload`). The
  password field stays optional; its help text says it is needed only for encrypted PP files.
- The menu text `IMPORT_PORTFOLIO_PERFORMANCE` becomes *Import from Portfolio Performance or Ghostfolio* /
  *Aus Portfolio Performance oder Ghostfolio importieren*. The key stays.
- `PpAnalysisComponent` shows the zone of `PpAnalysisResult.zone` (§3.4).
  - The account rows show the platform name and the funding and correction figures of `AccountRow.completion`.
  - The security mapping (`PpMappingTableComponent`) shows `feed` and symbol where there is no ISIN. Its row context
    menu offers *exclude* for an instrument with `excludable`; an excluded row needs no further choice.
  - The report table translates `PpRowStatus.EXCLUDED`.
- New texts in `grafioschtrader-common/src/main/resources/message/messages.properties` and `messages_de.properties`:
  the keys of the finding codes of §2.4, the `ignored` categories of §2.3 and §4 (`gt.ppimport.unknowntypes`, …),
  `GF_UNASSIGNED`, `EXCLUDED`, the column headers of the new fields, derived from their names, and the neutral texts of
  §2.7.

## 10. What the analysis reports

Errors, in addition to those of the pipeline:

- negative `quantity`, `unitPrice` or `fee` (`GF_NEGATIVE`);
- missing or unsupported activity currency (`CURRENCY`);
- `exclude` in the mapping of a PP file (§5.2);
- funding or correction bookings before 2000-01-03 or within the closed period (§6.2);
- in the dry run, a missing close for a pair of §2.5.

Warnings, in addition:

- funding and correction per account (`FUNDING`);
- prices converted from another currency (`PRICE_CONVERTED`);
- bookings whose rate depends on a pair not yet created (`RATE_OPEN`);
- instruments without proposal because they are cryptocurrencies or custom profiles (`NO_PROPOSAL`);
- activities and accounts tagged *Exclude from Analysis* (`GF_EXCLUDED`);
- drafts, activities after today, `LIABILITY` and unknown types, zero fees, with counts (decision 9);
- a missing or invalid time zone header (`ZONE`) and a file version above the tested one (§3.1).

## 11. Tests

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

- The existing tests of `grafioschtrader.ppimport` stay green after the enum change of §2.1, with no change other
  than their imports.
- `GhostfolioReaderTest`: recognition against PP files and Ghostfolio CSV, missing `meta`, the date rule with both
  zones and without a zone header, minor units, rejections, drafts, future activities and the counts of decision 9.
- `GhostfolioConverterTest`: accounts, the unassigned account, depots and their references, instrument ids, the
  booking table of §4.
- `PpCurrencyCompletionTest`: each row of the completion table of §2.5 with values computed by hand, a booking with
  its own `GROSS_VALUE` unit left unchanged, a cash booking with `X ≠ A`, a pending booking, and a PP file returned
  unchanged.
- `PpImportPlannerTest`, extended: funding before a purchase on a day with a later dividend, the correction on a
  balance date with funding before it, an opening balance, a negative balance, an account without balances, and
  dividends of one security held in two securities accounts of one portfolio (§2.6), each computed by hand.
- `GhostfolioImportResourceTest` (test database, in `ResourceTestSuite_50` after `PpImportResourceTest`): the dry run
  leaves only currency pairs, the import produces `expected-basic.json`, and `scripts/check-hold-tables.mjs` reports
  no difference for the tenant. An import with a time zone header other than that of its dry run is refused; an
  excluded security leaves its bookings out; `exclude` in the mapping of a PP file is refused. The test reuses the
  raised daily allowance that the test migration `V29__pp_import_daily_budget.sql` grants the shared fixture user.
- Playwright spec `515-ghostfolio-import.spec.ts`: upload, mapping, dry run and import of `ghostfolio-basic.json`
  after the purchase on 1 January has been removed from a copy. It cleans up at its start and in its teardown through
  REST in reverse order: bookings, then accounts, then portfolios.

## 12. Delivery

One stage of about two weeks, before the background execution of imports (decision 13):

1. The shared building blocks of §2.1 to §2.4, §2.6 and §2.7 on the PP pipeline, proven by its existing tests.
2. Reader and converter with their tests (§3, §4, §11).
3. The currency completion, funding and correction (§2.5, §6).
4. Endpoints, receipt and frontend (§5, §8, §9).

## 13. Limitations visible to the user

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
- Purchases, sales and dividends on 1 January, 25 December or before 2000-01-03 block the import; the analysis lists
  them, and they are corrected in Ghostfolio before the file is exported again.
- Dates entered in Ghostfolio's browser dialog are converted with the time zone of the browser that uploads the file.
- A security can be left out of a Ghostfolio import; its activities are then missing, and the funding covers the cash.
  In a Portfolio Performance file every security with bookings must be mapped.
- Analyses and import checks of Ghostfolio files count against the same daily allowance as those of Portfolio
  Performance files.
- Each import creates new portfolios; importing the same file twice creates them twice.
