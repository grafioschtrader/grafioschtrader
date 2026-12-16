# Import from Ghostfolio — Specification

**Code baseline:** backend 0.41.0, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`.

A user who keeps a portfolio in Ghostfolio (github.com/ghostfolio/ghostfolio, self-hosted or ghostfol.io) exports it
with *My Ghostfolio → Export Data* and uploads the JSON file. The import creates new portfolios with cash accounts,
securities accounts and bookings in the user's tenant.

The import is a second reader for the import pipeline of Portfolio Performance files in `grafioschtrader.ppimport`.
The Ghostfolio reader converts the file into `PpClientData`. From there `PpAnalysisService`, the mapping view,
`PpImportPlanner`, `PpImportRates` and `PpImportService` do the work, with the endpoints of
`PortfolioPerformanceImportResource`. The work starts once that pipeline offers `/dryrun` and `/import`. Rules that
this document does not restate, such as names, limits, dates, closed period, bonds, the dry run and error handling,
are those of that pipeline.

Ghostfolio records no cash movements. Its accounts carry only balances at single dates. The import funds the cash
accounts and reconciles them with those balances (§5). Every booking is then saved through the validating save path
of `TransactionJpaRepositoryImpl`, like a booking entered by hand.

## 1. Decisions

| # | Decision | Choice |
|---|----------|--------|
| 1 | File format | Only the JSON export of Ghostfolio. Ghostfolio's CSV import format (`Date, Code, DataSource, Currency, Price, Quantity, Action, Fee, Note`) has no accounts and no balances, so it is rejected as an unknown format. |
| 2 | Pipeline | Same endpoints, same mapping view, same menu entry. The format is recognised from the content (§2.1). `PpClientData` serves as the model shared by both readers. The shared classes keep their names. |
| 3 | Target | New portfolios, cash accounts and securities accounts in the user's tenant, as for PP files. |
| 4 | Cash | Before any booking that would make a cash account negative, the shortfall is deposited (*funding*). At each Ghostfolio balance date, the difference from the reported balance is deposited or withdrawn (*correction*). The balances on those dates then match Ghostfolio (§5.2). |
| 5 | Exchange rates | Ghostfolio records an activity only in its own currency. When it differs from the cash account currency, the cash amount is computed with GT's close of the pair on the booking day (§5.1). |
| 6 | Dividend fee | The `fee` of a dividend becomes `transactionCost`. Ghostfolio has no tax field. A dividend therefore carries no `taxCost`, and GT's tax reports do not show withholding tax from this import. |
| 7 | Splits | The export writes the stored quantities, which Ghostfolio keeps as booked and adjusts only when it calculates. The proposal is therefore `ORIGINAL`. `PpSplitDetector` still runs; when the majority of its decided bookings says `ADJUSTED`, that becomes the proposal and the analysis warns. No choice is forced (§6.3). |
| 8 | Securities | The importer never creates a security. Matching uses the ISIN where the file has one, otherwise data source and symbol against GT's connector settings (§6.1). |
| 9 | Not imported | `LIABILITY` activities, activities of an unknown type, drafts, activities dated after today, tags, platforms, and the countries, sectors and holdings of custom asset profiles. The analysis counts them. |
| 10 | Dates | An instant at exactly `00:00:00.000Z` stands for its UTC date. Any other instant is converted with the time zone the browser sends (§2.4). |
| 11 | Reader source | Ghostfolio is licensed under AGPL-3.0. GT reads only the documented structure of the export. No Ghostfolio code, type definition or test file is copied; the fixtures are written for GT (§10). |

## 2. The Ghostfolio file

### 2.1 Recognition

Add `grafioschtrader.ppimport.ImportFileReader` with
`read(byte[] content, String password, ZoneId zone)`, returning `ImportDocument(String format, int version,
PpClientData data)`. `PortfolioPerformanceImportResource.analyze` and `PpImportService.execute` call it instead of
`PpFileReader.read` followed by `PpModelConverter.convert`.

- Content whose first non-whitespace byte is `{` goes to `GhostfolioReader`. The reader requires a root object with an
  array `activities`; otherwise `gt.ppimport.unknown.format`.
- Everything else goes to `PpFileReader` as today.
- The password part is ignored for Ghostfolio files.

`GhostfolioReader` parses with Jackson 3 (`tools.jackson.databind.ObjectMapper`, tree model `JsonNode`) and ignores
unknown fields. The multipart limit of 50 MB applies.

`format` is `Ghostfolio <meta.version>`. `version` is the major number of `meta.version`, or 0 when `meta` is missing
or the value is not a release number (`dev`). Ghostfolio's own import does not read `meta`, so a file without it is
accepted. The tested version is 3.105.0. A file with a higher major version is a warning (`gt.ppimport.version`).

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
  (`gt.gfimport.negative`).
- The value of an activity is `quantity × unitPrice` for every type, as Ghostfolio computes it.
- `fee` is in the activity currency.
- The activity currency `C` is the activity's `currency`, otherwise the currency of its asset profile. With neither,
  the activity is an error (`gt.gfimport.currency`).
- When `C` is a minor unit known to `MinorCurrencyUnit` (`GBp`, `GBX`, `ZAc`, `ZAX`), `unitPrice` and `fee` are divided
  by `MinorCurrencyUnit.MINOR_TO_MAJOR_DIVIDER` and `C` becomes the major currency. The conversion is counted in
  `PpClientData.conversions` (warning `gt.ppimport.minor`). Ghostfolio's minor units `ILA` and `USX` are not in
  `MinorCurrencyUnit`.
- A currency that is not among `GlobalparametersService.getCurrencies()` is an error (`gt.gfimport.currency`).

### 2.4 Dates

Ghostfolio writes `date` with `Date.toISOString()`. Its own import files and API entries carry UTC midnight. A date
entered in Ghostfolio's browser dialog is local midnight converted to UTC: `2023-01-02T23:00:00.000Z` is 3 January
for a user in Zürich.

- An instant at exactly `00:00:00.000Z` becomes that UTC date.
- Any other instant is converted into the zone that the upload dialog sends as multipart part `timeZone`
  (`Intl.DateTimeFormat().resolvedOptions().timeZone`), and its local date is taken. An unknown zone id falls back to
  UTC with a warning.
- `transactionTime` is that date at 00:00, a local wall-clock value like every GT booking time.
- The same rule applies to `balances[].date`. The analysis shows the zone it used.

Activities dated after today and activities whose `tags` contain Ghostfolio's draft tag
`0c077abd-eca2-4cbb-818c-6cefbf2d169a` are not imported and are counted (decision 9). An activity or account tagged
*Exclude from Analysis* (`f2e868af-8333-459f-b161-cbc6544c24bd`) is imported; the analysis warns with its count,
because GT includes it in every evaluation.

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

**Balances.** `PpClientData` gains `List<Balance> balances` with `Balance(String account, LocalDate date,
double value, String note)` and the flag `boolean fundCash`. `PpModelConverter` sets an empty list and `false`; the
Ghostfolio converter sets the account balances, without those dated after today, and `true`.

**Bookings.** One `PpBooking` per imported activity. The booking `id` is the Ghostfolio activity `id`, `currency` is
`C`, and the note is the Ghostfolio `comment`, for `FEE` and `INTEREST` prefixed with the profile name.

| Ghostfolio | `Kind` | `account` / `depot` | `shares` | `amount` in `C` | units |
|------------|--------|---------------------|----------|-----------------|-------|
| `BUY` | `PURCHASE` | account / its depot | `quantity` | `quantity × unitPrice + fee` | `FEE` = `fee` |
| `SELL` | `SALE` | account / its depot | `quantity` | `quantity × unitPrice − fee` | `FEE` = `fee` |
| `DIVIDEND` | `DIVIDEND` | account / its depot | `quantity` | `quantity × unitPrice − fee` | `FEE` = `fee` |
| `INTEREST` | `INTEREST` | account | 0 | `quantity × unitPrice − fee` | none |
| `FEE` | `FEE` | account | 0 | `fee + quantity × unitPrice` | none |
| `LIABILITY`, other | not imported, counted in `ignored` | | | | |

`exDate` stays `null`; Ghostfolio has no ex-date. A `FEE` whose amount is 0 is not imported and is counted. The amounts
are still in `C`; §5.1 completes them into the cash account currency before the planner runs.

## 4. Structure and endpoints

### 4.1 Portfolios and accounts

The structure rules of the pipeline apply unchanged: names cut to 25 characters with counters, notes cut to
`BaseConstants.FID_MAX_LETTERS`, one trading platform plan per securities account, cost basis method and currency per
portfolio, the limits of `EntityLimitService.fitsWithinLimit` and `TransactionJpaRepositoryImpl.
throwWhenTransactionLimitReached`. The transaction rows counted for the limit include the funding and correction
deposits and withdrawals of §5.2. Ghostfolio has no retired accounts, so `activeToDate` stays `null`.

### 4.2 Endpoints and DTOs

`/analyze`, `/dryrun` and `/import` at `RequestGTMappings.PPIMPORT_MAP` take the additional optional multipart part
`timeZone` (§2.4). `PpAnalysisResult` and `PpImportReport` keep their shape:

- `format` names Ghostfolio and its version (§2.1);
- the booking counts use the Ghostfolio type with the GT booking type it maps to;
- each account row of a Ghostfolio file shows the number and the sum of its funding and correction bookings (§5.3);
- a balance that depends on a currency pair not yet created is `null` in the analysis and appears in the dry run
  report.

Excluding a security from the import uses `PpImportMapping.Selection` with `exclude = true`. Its bookings are not
planned, and the report lists them as excluded. The mapping validation of the pipeline applies, including the refusal
of a mapped security in another currency, of a margin instrument and of a non-investable index.

## 5. Cash

### 5.1 Amounts in the cash account currency

`S` = currency of the mapped GT security, `A` = cash account currency, `C` = activity currency after §2.3. Rates are
GT closes of the pair on the booking date, `CurrencypairJpaRepositoryImpl.getClosePriceForDate`, loaded by
`PpImportRates`. `PpImportRates.prepare` also collects the pairs *C → S* and *C → A* that this section needs.

For `C ≠ S` the price is converted first. This is a warning (`gt.gfimport.price.converted`):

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
`GlobalConstants.EX_CHANGE_RATE_DAYS_LIMIT_LATEST_PRICE`, is an error (`gt.ppimport.currencypair.no.rate`).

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
correction withdrawals, and the end balance. Funding and correction are a warning (`gt.gfimport.funding`) on every
account that has them. These bookings are part of the deposits and withdrawals of the portfolio in every GT report.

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
code (`BTC-USD`) gets no proposal. The analysis says why. The user maps an existing GT security, such as an exchange
traded product, or excludes the instrument. Custom `MANUAL` profiles of other asset classes, such as real estate, are
handled the same way.

### 6.2 Booking rules

The pipeline's rules for purchases, sales, dividends, interest and fees apply to the completed bookings of §5.1:

- A dividend is booked on the depot of its account. When that depot holds none of the security on the payment date,
  the planner uses the securities account with the largest holding in the same GT portfolio. With none, the analysis
  reports `gt.ppimport.dividend.no.securityaccount`.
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

Unchanged: `PpImportService.execute` reads the file through `ImportFileReader` (§2.1) with the `timeZone` of the
request. It creates missing currency pairs in a separately committed step, runs the completion of §5.1, plans, and
saves inside one `TransactionTemplate`. The dry run rolls everything back except the currency pairs.

## 8. Frontend

- `PpImportUploadDialogComponent` accepts `.portfolio` and `.json`. It sends `timeZone` with every request of the
  file; `PpImportService` (frontend) keeps it with the file and password. The password field stays optional; its help
  text says it is needed only for encrypted PP files.
- The menu text `IMPORT_PORTFOLIO_PERFORMANCE` becomes *Import from Portfolio Performance or Ghostfolio* /
  *Aus Portfolio Performance oder Ghostfolio importieren*. The key stays.
- `PpAnalysisComponent` shows the time zone used (§2.4).
  - The portfolio table shows the platform name of each Ghostfolio account.
  - The account table shows the funding and correction figures of §5.3.
  - The securities table shows `dataSource` and symbol where there is no ISIN, and offers *exclude* in the row context
    menu.
- New texts in `grafioschtrader-common/src/main/resources/message/messages.properties` and `messages_de.properties`:
  `GF_UNASSIGNED`, `gt.gfimport.negative`, `gt.gfimport.currency`, `gt.gfimport.price.converted`,
  `gt.gfimport.funding`, `gt.gfimport.crypto`, `gt.gfimport.draft`, `gt.gfimport.future`, `gt.gfimport.excluded`,
  `gt.gfimport.liability`, `gt.gfimport.zone`.

## 9. What the analysis reports

Errors, in addition to those of the pipeline:

- negative `quantity`, `unitPrice` or `fee`;
- missing or unsupported activity currency (§2.3);
- funding or correction bookings before 2000-01-03 or within the closed period (§5.2);
- missing close for a pair of §5.1.

Warnings, in addition:

- funding and correction per account (§5.3);
- prices converted from another currency (§5.1);
- instruments without proposal because they are cryptocurrencies or custom profiles (§6.1);
- activities and accounts tagged *Exclude from Analysis* (§2.4);
- drafts, activities after today, `LIABILITY` and unknown types, zero fees, with counts (decision 9);
- an unknown time zone id (§2.4) and a file version above the tested one (§2.1).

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
  zones, minor units, drafts, future activities and the counts of decision 9.
- `GhostfolioConverterTest`: accounts, the unassigned account, depots and their references, instrument ids, the
  booking table of §3.
- `PpImportPlannerTest`, extended: funding before a purchase on a day with a later dividend, the correction on a
  balance date with funding before it, an opening balance, a negative balance, an account without balances, the
  completion of §5.1 with `S ≠ A` and with `C ≠ S`, each computed by hand.
- `GhostfolioImportResourceTest` (test database, in the numbered suite after the PP import test): the dry run leaves
  only currency pairs, the import produces `expected-basic.json`, and `scripts/check-hold-tables.mjs` reports no
  difference for the tenant.
- Playwright spec `515-ghostfolio-import.spec.ts`: upload, mapping, dry run and import of `ghostfolio-basic.json`
  after the purchase on 1 January has been removed from a copy. It cleans up at its start and in its teardown through
  REST in reverse order: bookings, then accounts, then portfolios.

## 11. Delivery

One stage of about 1.5–2 weeks. It begins once the dry run and import of PP files are in `master`. The reader,
converter and tests of §2, §3 and §10 do not depend on that and can be written first.

## 12. Limitations visible to the user

These go into the gt-user-manual when the feature ships:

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
- Each import creates new portfolios; importing the same file twice creates them twice.
