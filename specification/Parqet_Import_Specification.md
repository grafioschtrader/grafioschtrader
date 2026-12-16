# Import from Parqet — Specification

**Code baseline:** backend 0.41.0, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`.

A user of the portfolio tracker Parqet (parqet.com, a closed web service) exports a Parqet portfolio with
*Activities → Export as CSV* and uploads the file. Parqet offers the export to its paying plans only, and one file
holds the activities of one portfolio. The import creates a new GT portfolio with securities accounts, cash accounts
and bookings in the user's tenant.

The import is a third reader for the import pipeline in `grafioschtrader.ppimport`. `ImportFileReader` recognises
the file, and `ParqetReader` and `ParqetConverter` turn it into `PpClientData`. From there `PpAnalysisService`, the
mapping view, `PpImportPlanner`, `PpImportRates` and `PpImportService` take over, with the endpoints of
`PortfolioPerformanceImportResource`. The work starts once the pipeline reads Ghostfolio files. It reuses from them
`ImportFileReader`, the multipart part `timeZone`, `PpImportMapping.Selection.exclude` and the funding of cash
accounts (`PpClientData.fundCash`). §4 lists the changes the pipeline needs for this file. Rules that this document
does not restate, such as names, limits, dates, closed period, bonds, the dry run and error handling, are those of the
pipeline.

## 1. Decisions

| # | Decision | Choice |
|---|----------|--------|
| 1 | Source | Only the CSV export of activities. The Parqet Connect API is not used: its developer terms forbid using the service to build a competing portfolio tracking service, which GT is. Parqet's own CSV import format for cash holdings and broker-specific formats are not read. |
| 2 | Reading | By column name from the header, case ignored. Columns not listed in §2.2 are ignored. Unknown activity types are counted and not imported, so a file with more columns or types than GT knows is still read. |
| 3 | Structure | One file becomes one GT portfolio. Each distinct `broker` value becomes a securities account, each Parqet cash holding a cash account. Each row is settled in a cash account that the converter chooses by broker and currency (§3.2); the mapping offers no other settlement account. |
| 4 | Cash | Parqet does not link a security booking to a cash holding. A cash account that would become negative is funded before the booking (`PQ FUNDING`), as for Ghostfolio files. Parqet exports no balances, so there is no correction. |
| 5 | Amounts | The amounts of a row are in its `currency`, which becomes the cash account currency. GT books exactly these cash amounts; the quotation in the security currency is derived from them (§5). |
| 6 | Security currency | Parqet often reports a foreign security in the portfolio currency without `originalcurrency`, such as Apple dividends in EUR. The currency of such a holding is therefore open: the mapping accepts a GT security in any currency, and the pipeline then works with the mapped currency (§4.3, §5.2). |
| 7 | Exchange rates | From `fxrate` when `originalcurrency` is the security currency, in the direction confirmed by the real export (§11). Otherwise GT's close of the booking day. |
| 8 | Taxes | A positive `tax` becomes `taxCost` of purchases, sales, dividends and interest. A negative `tax` is a tax credit. It becomes a booking of its own, `FEE` with a negative amount and the note `PQ TAX_REFUND`, as the pipeline books a PP tax refund. GT's transaction dialogs accept no negative `taxCost`, so an imported booking stays editable. |
| 9 | Transfers | `TransferIn` / `TransferOut` of a security are deliveries: `DEPOSIT` + `ACCUMULATE` / `REDUCE` + `WITHDRAWAL` at the same cash amount, as the pipeline books PP deliveries. On a cash holding they are a deposit or a withdrawal. |
| 10 | Bond coupons | `Interest` on a security holding becomes a `DIVIDEND` on that security. GT's `TransactionType.DIVIDEND` covers dividends and interest on a security, so coupons count in the security's return. |
| 11 | Splits | Parqet keeps activities as entered and applies splits itself. The proposal is therefore `ORIGINAL`. `PpSplitDetector` still runs; when the majority of its decided bookings says `ADJUSTED`, that becomes the proposal and the analysis warns. No choice is forced. The real export confirms this (§11). |
| 12 | Not imported | `realizedgains`, `avgholdingperiod`, crypto, commodity and custom holdings without a GT security chosen by the user, and rows of unknown type. The analysis counts them. |
| 13 | Verification | Parqet does not publish the column list of its export. Delivery begins when a real export, anonymised, is available as a fixture (§11). |

## 2. The Parqet file

### 2.1 Recognition and parsing

`ImportFileReader.read` routes content to `ParqetReader` when it is neither a PP file nor JSON, and when its first
record, after a byte-order mark, splits at `;` into column names that include `type`, `amount` and either `date` or
`datetime`. Otherwise it reports `gt.ppimport.unknown.format`. The password part is ignored. The multipart limit of
50 MB applies.

- The charset is resolved with `GenericTransactionImportCSV.resolveCharset(content)`.
- Records are parsed as RFC 4180 with `;` as separator: a field enclosed in `"` may contain `;`, line breaks and
  doubled quotes `""`. A note can span several lines, so the content is never split into lines first.
- A trailing `;` yields an empty last column, which is ignored.

`format` is `Parqet CSV`, and `version` is 0.

### 2.2 Columns

These columns are read when present. The left column is the name in Parqet's export, matched with case ignored.

| Column | Meaning | Use |
|--------|---------|-----|
| `datetime` | instant, ISO 8601 UTC (`2024-08-02T07:00:00.001Z`) | date when `date` is missing (§2.4) |
| `date` | local date, `yyyy-MM-dd` or `dd.MM.yyyy` | `transactionTime` |
| `time` | local time, `HH:mm:ss` or `HH:mm`, may be empty | `transactionTime` |
| `type` | activity type | §3.3 |
| `price` | price per share in `currency` | check only (§5.5) |
| `shares` | number of shares | units |
| `amount` | gross value in `currency` (`price × shares`) | §3.3, §5 |
| `tax`, `fee` | taxes and fees in `currency` | §3.3 |
| `broker` | broker key or name, such as `trade_republic` or `DKB`, may be empty | securities account (§3.2) |
| `assettype` | `Security`, `Crypto`, `Cash`, other | §3.3, §6.1 |
| `identifier`, otherwise `isin` | ISIN, or the symbol of a crypto holding | matching |
| `wkn` | WKN | shown in the mapping |
| `currency` | currency of `price`, `amount`, `tax` and `fee` | cash account currency |
| `originalcurrency`, `fxrate` | trading currency and rate, often empty | §5.1 |
| `holding` | Parqet holding id (`hld_…`) | identity of a holding |
| `holdingname`, `holdingnickname` | name and the user's own name of the holding | names (§3.1) |
| `exchange` | trading venue | shown in the mapping |
| `note`, `notes`, `description` | free text | `Transaction.note` |

A row without `currency` is an error (`gt.ppimport.pq.currency`).

### 2.3 Values

- **Numbers.** When a number contains both `,` and `.`, the one that occurs last is the decimal separator and the
  other is a thousands separator (`1.234,56` and `1,234.56` are both 1234.56). A number with only `,` has it as
  decimal separator; a number with only `.` has it as decimal separator. An empty field is 0.
- **Signs.** `price` and `shares` are taken as absolute values. `amount` is absolute except for `Interest` and `Cost`,
  where the sign carries meaning (§3.3). `fee` is absolute except for `Cost`. `tax` keeps its sign everywhere
  (decision 8).
- **Minor units.** A `currency` that is a minor unit known to `MinorCurrencyUnit` is converted to the major currency:
  the amounts are divided by `MinorCurrencyUnit.MINOR_TO_MAJOR_DIVIDER`, and the conversion is counted
  (`gt.ppimport.minor`).
- **Currencies.** `ParqetReader` receives the set of accepted currencies from its caller. That caller is
  `PpImportService` or the resource, which build it from `GlobalparametersService.getCurrencies()` without
  `GlobalConstants.CRYPTO_CURRENCY_SUPPORTED`; the reader itself has no security context. A `currency` outside the set
  is an error (`gt.ppimport.pq.currency`).

### 2.4 Dates

`transactionTime` is `date` with `time` (00:00 when `time` is empty), a local wall-clock value like every GT booking
time. Only when the file has no `date` column is `datetime` converted with the zone of the multipart part `timeZone`.
A missing or unknown zone falls back to UTC with a warning (`gt.ppimport.pq.zone`). Rows dated after
`ClientClock.today()` are not imported and are counted.

## 3. Conversion into `PpClientData`

### 3.1 Holdings

A holding is identified by `holding` when the column is filled, otherwise by `assettype` + `identifier` +
`originalcurrency`.

- **Cash holdings.** Each holding with `assettype = Cash` becomes an `Account` with id `cash:<holding>`, currency
  `currency`, and the name `holdingnickname` when it is not blank, otherwise `holdingname`. Users tell several cash
  accounts apart by their nickname.
- **Other holdings.** Each other holding that a row references becomes an `Instrument`:

  | Field | Value |
  |-------|-------|
  | `id` | `holding:<holding>` |
  | `name` | `holdingname` |
  | `isin` | `EquityIdentifiers.validIsin(identifier)`, `""` when that is null |
  | `ticker` | `identifier` when it is no ISIN, otherwise `""` |
  | `wkn` | `wkn` |
  | `feed` | `assettype` |
  | `exchange` | `exchange` |
  | `currency` | `originalcurrency` when filled, otherwise `currency` |
  | `currencyOpen` | `true` when `originalcurrency` is empty (decision 6) |

  Absent strings are `""`, never `null`, as everywhere in `PpClientData`.

### 3.2 Securities accounts and settlement accounts

**Depots.** Each distinct `broker` among rows of non-cash holdings becomes a `Depot` with id `broker:<broker>` and an
empty `reference`.
- A key that is all lower case or contains `_` is shown with `_` replaced by a space and each word capitalised
  (`trade_republic` → `Trade Republic`).
- Any other key is kept as written (`DKB`, `ING`, `Trade Republic`).
- An empty `broker` becomes the depot `broker:` named `Parqet`.

**Settlement accounts.** The converter sets the account of each row itself. For a row of broker `b` in currency `A`
it takes:
1. the cash holding of broker `b` in `A`, when there is exactly one;
2. otherwise the only cash holding in `A` in the file;
3. otherwise a synthetic `Account` with id `settle:<b>:<A>`, named after the depot followed by ` ` and `A`. The depot
   name is cut first so that the suffix fits into `GlobalConstants.FIELD_SIZE_MAX_Securitycashaccount_Name`.

**One portfolio.** `PpClientData.Account` and `Depot` gain an optional `String group`. `ParqetConverter` gives every
account and depot the group `Parqet`. `PpStructure` joins all nodes with the same non-null group into one component,
and the group becomes the proposed portfolio name, with the counter rules of the pipeline. `PpModelConverter` and
the Ghostfolio converter leave `group` null.

`baseCurrency` is the `currency` of most rows. Parqet's cost basis method is not in the export; the portfolio's
method stays `null`, which follows the tenant.

### 3.3 Bookings

One `PpBooking` per imported row. Its id is `row:<record number>:<holding>`, and the report shows the record number.
`type` is matched with case ignored and with `_` and spaces removed, so `TransferIn`, `transfer_in` and `Transfer In`
are the same.

Notation: `taxPaid = max(tax, 0)`, `taxCredit = max(−tax, 0)`. The units of a booking are `FEE` = `fee` and
`TAX` = `taxPaid`. The account is the settlement account of §3.2, or the cash holding itself for rows of a cash
holding.

| `type` | Holding | `Kind` | Depot | `amount` of the booking |
|--------|---------|--------|-------|-------------------------|
| `Buy` | non-cash | `PURCHASE` | broker | `amount + fee + taxPaid` |
| `Sell` | non-cash | `SALE` | broker | `amount − fee − taxPaid` |
| `Dividend` | non-cash | `DIVIDEND` | broker | `amount − fee − taxPaid` |
| `Interest` | non-cash | `DIVIDEND` | broker | `amount − fee − taxPaid` |
| `TransferIn` | non-cash | `INBOUND_DELIVERY` | broker | `amount` (gross) |
| `TransferOut` | non-cash | `OUTBOUND_DELIVERY` | broker | `amount` (gross) |
| `Cost`, `FeesTaxes` | any | `FEE` or `FEE_REFUND` | broker for non-cash | `|total|` (below) |
| `Interest` | cash | `INTEREST` or `INTEREST_CHARGE` | | below |
| `TransferIn`, `Deposit` | cash | `DEPOSIT` | | `amount` |
| `TransferOut`, `Withdrawal` | cash | `REMOVAL` | | `amount` |
| other | | not imported, counted | | |

- **Purchases, sales and dividends** carry the total cash amount, because `PpBooking.grossValue` derives the gross
  value from it by the costs.
- **Deliveries** carry the gross `amount`. `grossValue` returns it unchanged for a delivery, and the planner adds fee
  and tax to the cash amount itself.
- **Bond coupons.** `Interest` on a non-cash holding is a coupon (decision 10). With `shares = 0` the planner takes the
  holding on the payment date. A negative `amount` on a non-cash holding is an error (`gt.ppimport.pq.interest`).
- **Cost.** `total = amount` when `amount ≠ 0`, otherwise `fee + tax`, each with its sign. A positive total is a
  `FEE`, a negative one a `FEE_REFUND`, and a zero total is not imported and is counted. Parqet's own CSV for cash
  holdings writes the cost into `amount` and repeats it in `tax`/`fee`; adding both would book it twice.
- **Interest on cash.** `amount ≥ 0` is `INTEREST` with `amount − fee − taxPaid` and the `TAX` unit, which becomes
  `taxCost`. `INTEREST_CASHACCOUNT` keeps no `transactionCost`, so the fee is netted into the cash amount.
  `amount < 0` (debit interest, custody charge) is `INTEREST_CHARGE` with `|amount| + fee`.
- **Tax credit.** A `taxCredit > 0` on any row adds a second booking `TAX_REFUND` with amount `taxCredit` on the
  same account and time, id `<row id>:tax`. The pipeline books it as `FEE` with a negative amount (decision 8).
- **Flags.** `PpClientData.fundCash` is `true`, and `balances` is empty.
- **Notes.** `PpClientData` gains `String notePrefix`: `PP` for PP files, `GF` for Ghostfolio files, `PQ` here.
  `PpImportService` puts it where it writes `PP` today, followed by the kind, so the notes read
  `PQ INBOUND_DELIVERY`, `PQ OUTBOUND_DELIVERY` and `PQ TAX_REFUND`. The funding note is `PQ FUNDING`.

## 4. Changes to the pipeline

These changes land in `grafioschtrader.ppimport` and its frontend counterpart. They do not change the result for PP
files.

### 4.1 Deliveries settled in the booking's account

A delivery of a PP file has no account and is settled in the depot's reference or chosen settlement account. A
Parqet delivery names its account, which can differ by currency within one depot. Where a delivery's account is
resolved, a non-blank `b.account()` takes precedence over the depot's settlement:
- `PpImportPlanner.trade`;
- `PpLedger.apply` (instead of `references.get(b.depot())`);
- `PpImportRates.prepare` (instead of `layout.settlement.get(b.depot())`);
- `PpLayout.accounts`, where a delivery with an account requires that account instead of a settlement entry.

`PpMappingOptions` offers no settlement choice for a depot whose bookings all name an account.

### 4.2 Dividends on the booking's depot

`PpImportPlanner.trade` books a dividend on `b.depot()` when it is not blank and that depot holds the security on the
ex-date, or on the payment date without one. Otherwise it keeps `dividendDepot(b)`, the depot with the largest
holding in the portfolio. A user who holds the same security with two brokers receives each dividend in the depot it
was paid to.

### 4.3 Open security currency

`PpClientData.Instrument` gains `boolean currencyOpen` and `String exchange`. `PpAnalysisResult.InstrumentMatch`
gains `currencyOpen`, `feed` and `exchange`. For an instrument with `currencyOpen`:

- `PpAnalysisService.match` collects every visible security with the ISIN (§6.1) instead of
  `findByIsinAndCurrency`.
- `PpAnalysisService.resolve` does not compare the currency. The refusals of margin instruments, non-investable
  indices and invisible securities stay.
- The frontend's `pp-mapping-draft.ts` does not filter the candidates by currency.
- After the securities are resolved, the completion of §5.2 sets the instrument's currency to the mapped currency `S`.
  The ledger, `PpSplitDetector`, the ratios of `inspect`, `PpImportRates` and `PpImportPlanner` all read the currency
  from `PpClientData.Instrument`, so they work with `S` without further changes.

### 4.4 Split detection and ratios

`PpSplitDetector.detect` and the ratios of `PpAnalysisService.inspect` skip `DIVIDEND` bookings and deliveries without
value. For a dividend, `grossValue / shares` is the dividend per share, not a price, so comparing it with the close
gives the dividend yield and turns every dividend before a split into an undecided booking.

### 4.5 Smaller changes

- `PpClientData.Account` and `Depot`: `group` (§3.2). `PpStructure` joins equal groups and names the proposal after
  the group.
- `PpClientData` gains `notePrefix` (§3.3) and `Set<String> pending`, the ids of bookings awaiting a rate (§5.2).
  For PP files `notePrefix` is `PP` and `pending` is empty.
- `PpFindingCode` gains `PQ_CURRENCY`, `PQ_FXRATE`, `PQ_PRICE`, `PQ_TAX_CREDIT`, `PQ_HOLDING`, `PQ_DELIVERY_VALUE`,
  `PQ_TYPE`, `PQ_ZONE`, `PQ_INTEREST` and `PQ_RATE_OPEN`. Their keys follow `key()` (`pq.currency`, …), so all texts
  stay under `gt.ppimport.` and resolve through the existing `"gt.ppimport." + key` lookups. They are added to
  `grafioschtrader-common/src/main/resources/message/messages.properties` and `messages_de.properties`.
- `PpDryRunProof` includes `timeZone` in its digest beside file and mapping.
- `PpImportUploadDialogComponent` accepts `.portfolio,.zip,.json,.csv`.
- The texts that name only Portfolio Performance become neutral: `PP_ANALYSIS`, `PP_READ_ONLY`, `gt.ppimport.file` and
  `gt.ppimport.unknown.format`. The menu text `IMPORT_PORTFOLIO_PERFORMANCE` becomes *Import from Portfolio
  Performance, Ghostfolio or Parqet* / *Aus Portfolio Performance, Ghostfolio oder Parqet importieren*. The keys stay.

## 5. Amounts

### 5.1 Rate

`A` = `currency` of the row = currency of its cash account. `S` = currency of the mapped GT security. The cash amount
of §3.3 is booked in `A` as it is, rounded to `GlobalparametersService.getPrecisionForCurrency(A)`. The rate `r`
(*S → A*) is needed only when `S ≠ A`:

1. When `originalcurrency = S` and `fxrate > 0`, `r` is derived from `fxrate` in the direction the real export
   establishes (§11). `ParqetConverter` applies that direction for every row; it does not guess per row.
2. Otherwise `r` is GT's close of *S → A* on the booking day (`CurrencypairJpaRepositoryImpl.getClosePriceForDate`).
   This covers rows without `fxrate`, and rows whose `originalcurrency` is neither `A` nor `S`.

When `originalcurrency` is filled, `ParqetConverter` already adds the `GROSS_VALUE` unit of §5.2 for rule 1, because
`S = originalcurrency` is known before the mapping. The pipeline's rate-deviation check applies to such a rate:
8 % or more from GT's close is an error.

### 5.2 Completion

`ParqetRateCompletion` adds the `GROSS_VALUE` unit to every security booking with `S ≠ A` that has none yet, and
values the deliveries without value (§5.3). It returns a new `PpClientData` in which every `currencyOpen` instrument
carries its mapped `S`.

```
GROSS_VALUE unit:
  amount   = gross value in A    (amount column)
  currency = A
  fxAmount = amount / r          (S, not rounded, so amount / fxAmount reproduces r in PpImportPlanner.rate)
  fx       = S
  rate     = r
```

It runs at two points with two sources of closes:

| Step | Source of `S` | Source of closes | When |
|------|---------------|------------------|------|
| `PpAnalysisService.analyze` | the securities resolved by `match` (`mapped`) | `CurrencypairJpaRepository.findByFromCurrencyAndToCurrency` and `getClosePriceForDate`, existing pairs only | after `match`. The ledger, the split detection and the ratios are computed again on the completed data, and the result reports these second values. |
| `PpImportService.prepare` | `securities` | `PpImportRates.Rates.closes()` after `rates.prepare` | before `PpImportPlanner.plan` |

**Pending bookings.** In the analysis a pair may not exist yet. A booking that needs it keeps no `GROSS_VALUE` unit.
The completion lists it in `PpClientData.pending`, and `PpLedger` reports `PQ_RATE_OPEN` as a warning for it instead
of the blocking `QUOTATION`. Its account shows no balance. The dry run creates the pair first and completes every
booking. A pending booking without a close in the dry run is an error (`gt.ppimport.currencypair.no.rate`).

Before the completion, the first analysis pass sees each open instrument in its proposed currency `A`, so its
bookings already have a gross value and raise no `QUOTATION`.

### 5.3 Deliveries without value

A `TransferIn` or `TransferOut` with `amount = 0` has no value in Parqet. The completion values it from GT's close
`c` of the security on that day, or the last close within 10 calendar days before it
(`HistoryquoteJpaRepository.findFirstByIdSecuritycurrencyAndDateLessThanEqualOrderByDateDesc`). `historyquote.close`
is split-adjusted, so the units are brought to today's basis:

```
F        = Securitysplit.calcSplitFatorForFromDate(splits, date)
units_GT = PpImportPlanner.units(b)        (bond and split choices applied)
value_S  = units_GT × F × c
amount   = value_S × r                     (gross value in A)
```

With `ADJUSTED`, `units_GT = shares / F`, so `value_S = shares × c`. With a bond recorded as `NOMINAL`, `units_GT` is
`shares / 100` against a percentage close. The analysis warns (`PQ_DELIVERY_VALUE`). Without a close, or for a
security whose stock exchange has no market value (`Stockexchange.isNoMarketValue()`, prices only in
`historyquote_period`), it is an error. The `DEPOSIT` / `WITHDRAWAL` carries the resulting cash amount, so the cash
account stays unchanged.

### 5.4 Funding

The planner funds every cash account, synthetic or from a cash holding, under the rule of `PpClientData.fundCash`:
before a leg that would make the running balance negative, it inserts a `DEPOSIT` of the shortfall, rounded up to the
next minor unit, with the note `PQ FUNDING`. The analysis shows per account the number and sum of funding deposits,
and a warning on each account that has them.

### 5.5 Price check

A security booking whose `price × shares` deviates by more than 1 % from `amount` is a warning (`PQ_PRICE`), because
`amount` then is not the gross value §3.3 assumes. When `price / 100 × shares` matches `amount` within 1 %, the row
is a bond quoted in percent: it raises no warning, and its instrument shows the hint that the bond handling of the
pipeline (*units divided by 100*) applies.

## 6. Securities

### 6.1 Matching

The export gives the ISIN but, for an open instrument, not the currency of the security. Candidates:

1. **With ISIN**, the GT securities visible to the user with that ISIN (`SecurityJpaRepository.findByIsin`, filtered
   by visibility).
   - For an open instrument, exactly one is proposed automatically. Of several, the one in the instrument's
     proposed currency (§3.1) is proposed, the others are hints.
   - For an instrument with `originalcurrency`, the pipeline's rule applies: the listing in that currency is
     proposed, others are hints.
2. **Without ISIN**, `SecurityJpaRepository.findByTickerSymbol(identifier)` filtered by currency and visibility, as
   hints. `findByTickerSymbolAndCurrency` returns a single row and fails when two listings share ticker and currency.
3. **Otherwise** the user searches in the instrument search dialog or creates the security with the pipeline's prefill
   (ISIN, proposed currency, `holdingname`).

The mapping refuses, as for every file, a margin instrument, a non-investable index and a security the user cannot see.
For an open instrument it does not refuse a security in another currency (§4.3).

A holding with `assettype` `Crypto`, or another value than `Security` and `Cash`, gets no proposal (`PQ_HOLDING`).
GT keeps cryptocurrencies as currency pairs, on which no booking can be made. The user maps an existing GT security,
such as an exchange traded product, or excludes the holding.

### 6.2 Splits and bonds

Splits follow decision 11. A bond, whose GT asset class is `AssetclassType.FIXED_INCOME` or `CONVERTIBLE_BOND`,
requires the pipeline's choice of units as recorded or divided by 100; §5.5 gives the hint.

## 7. Dry run and import

`PpImportService.execute` reads through `ImportFileReader` with the `timeZone` of the request. It resolves the
securities, creates the missing currency pairs, runs `ParqetRateCompletion` (§5.2), plans, and saves in one
`TransactionTemplate`.

## 8. What the analysis reports

Errors, in addition to those of the pipeline:

- a row without `currency` or with an unsupported currency (§2.3);
- negative interest on a security (§3.3);
- a rate from `fxrate` deviating by 8 % or more from GT's close (§5.1);
- a pair without a close on a booking's day in the dry run (§5.2);
- a delivery without value and without a GT close, or on a security without market value (§5.3).

Warnings, in addition:

- bookings whose rate depends on a pair not yet created (§5.2);
- funding per account (§5.4);
- `price × shares` not matching `amount` (§5.5);
- tax credits booked as fee credits (decision 8);
- deliveries valued at GT's close (§5.3);
- holdings without proposal: crypto, commodity, custom (§6.1);
- a missing or unknown time zone (§2.4);
- rows of unknown type, rows after today and zero costs, with counts (decision 12).

## 9. Tests

Fixtures in `grafioschtrader-server/src/test/resources/testdata/parqet/`:

- `parqet-export.csv`: the real export of §11, anonymised. Names of holdings stay, because matching needs them; amounts
  may be scaled by one factor. A `SOURCE.md` beside it records when it was exported and what was changed.
- `parqet-basic.csv`, written for GT with the columns of §2.2 in another order and in different case:
  - two brokers, `trade_republic` and `DKB`, and one with an empty key;
  - the same security held at two brokers, with a dividend at each;
  - a cash holding with nickname, deposit, withdrawal, interest, debit interest and cost; a `Cost` row with `amount`
    equal to `tax + fee`, and a fee refund with negative `fee`;
  - purchases and sales in EUR of a USD security with `originalcurrency`/`fxrate`, and dividends of the same security
    in EUR without them (open currency);
  - a sale with negative tax, a dividend with withholding tax, a bond coupon, a bond quoted in percent;
  - a `TransferIn` with value and fee, one without value before a split, a `TransferOut` in a second currency of the
    same broker;
  - a crypto holding, a row of unknown type, a row in 2050;
  - a note with a line break and a `;`, a number with thousands separators in both notations;
  - a purchase on 1 January.
- `expected-basic.json`: units per security and securities account, and balance per account including funding,
  computed by hand.

Test classes:

- `ParqetReaderTest`: recognition against PP, Ghostfolio and other CSV files, header case, RFC 4180 quoting across
  lines, trailing `;`, number formats, both date formats, charsets with and without BOM, `datetime` with and without a
  zone.
- `ParqetConverterTest`: holdings and names, depots and broker names, the settlement order and the name cut of §3.2,
  the group, the type table of §3.3 including `Cost`, interest signs and tax credits.
- `PpImportPlannerTest`, extended: a purchase settled in a synthetic account with funding, a delivery settled in its
  own account in a second currency (§4.1), dividends of one security at two depots (§4.2), a sale with tax credit, a
  delivery with fee whose cash amount counts the fee once.
- `ParqetRateCompletionTest`: an open instrument mapped to a USD security with closes present and missing, a valueless
  delivery before a split with `ORIGINAL` and with `ADJUSTED`, a valueless bond delivery.
- `PpSplitDetectorTest`, extended: dividends before a split do not count as undecided (§4.4).
- `ParqetImportResourceTest` (test database, in the numbered suite after the Ghostfolio import test): the dry run
  leaves only currency pairs, the import produces `expected-basic.json`, `scripts/check-hold-tables.mjs` reports no
  difference for the tenant, and `parqet-export.csv` passes the analysis without unknown types.
- Playwright spec `520-parqet-import.spec.ts`: upload, mapping, dry run and import of a copy of `parqet-basic.csv`
  without the row on 1 January, self-cleaning in reverse order through REST.

## 10. Limitations visible to the user

These go into the gt-user-manual when the feature ships:

- Only Parqet's CSV export of activities is read; one file is one Parqet portfolio. The export contains no holdings
  snapshots and not every custom holding, such as real estate.
- Parqet does not record which cash account pays for a purchase. GT settles security bookings in the cash holding of
  the broker and currency, or in a cash account it creates for them, and adds deposits where it would become negative.
  These appear as deposits in GT's reports.
- Amounts are booked in the currency of the export. When the security is traded in another currency, GT derives the
  price from Parqet's exchange rate or from its own rate of that day.
- Tax credits appear as fee credits and are missing from GT's tax reports. A fee on interest is netted into the
  interest amount.
- Deliveries in and out of a depot increase deposits and withdrawals by their value; a delivery without value in
  Parqet is valued at GT's closing price.
- Realized gains are computed by GT with the cost basis method of the tenant and may differ from Parqet's.
- Cryptocurrencies, commodities and custom holdings cannot be held directly in GT; they are imported only on a GT
  security chosen by the user.
- Bookings before 2000-01-03, and purchases, sales, dividends and deliveries on a day outside GT's trading calendar
  (weekends, 1 January, 25 December), block the import. The analysis lists them, and they are corrected in Parqet
  before the file is exported again.
- Each import creates a new portfolio; importing the same file twice creates it twice.

## 11. Delivery

One stage of about two weeks, after the pipeline reads Ghostfolio files. It begins when a real Parqet export is
available, obtained for example from a Parqet user with a paid plan, and anonymised as in §9. The export should
contain a split security, a cash holding used as reference account, a `Cost` activity and a foreign security. Before
the reader is written, it is checked against §2 and §3:

- the column names, `identifier` or `isin`, and the date format of `date`;
- the spelling of every `type` value, including those of cash holdings;
- the sign of `amount`, `tax` and `fee` per type, and how `Cost` fills `amount`, `tax` and `fee`;
- the sign of debit interest;
- the direction of `fxrate`, and whether `price` is in `currency` or in `originalcurrency`;
- whether the shares before a split are written as entered (decision 11);
- whether a security booking settled through a cash holding used as reference account also produces a cash row,
  which would count the payment twice.

Where the file differs, the reader follows the file and the specification is updated before the stage begins.
