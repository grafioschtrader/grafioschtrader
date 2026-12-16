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
accounts (`PpClientData.fundCash`). Rules that this document does not restate, such as names, limits, dates, closed
period, bonds, deliveries, the dry run and error handling, are those of the pipeline.

## 1. Decisions

| # | Decision | Choice |
|---|----------|--------|
| 1 | Source | Only the CSV export of activities. The Parqet Connect API is not used: its developer terms forbid using the service to build a competing portfolio tracking service, which GT is. Parqet's own CSV import format for cash holdings and broker-specific formats are not read. |
| 2 | Reading | By column name from the header, case ignored. Columns not listed in §2.2 are ignored. Unknown activity types are counted and not imported, so a file with more columns or types than GT knows is still read. |
| 3 | Structure | One file becomes one proposed GT portfolio. Each distinct `broker` value becomes a securities account, each Parqet cash holding a cash account. Security bookings are settled in a cash account per broker and currency (§3.2). |
| 4 | Cash | Parqet does not link a security booking to a cash holding. A settlement account that would become negative is funded before the booking (`PQ FUNDING`), as for Ghostfolio files. Parqet exports no balances, so there is no correction. |
| 5 | Amounts | The amounts of a row are in its `currency`, which becomes the cash account currency. GT books exactly these cash amounts; the quotation in the security currency is derived from them (§5.1). |
| 6 | Exchange rates | From `fxrate` when `originalcurrency` is the security currency, otherwise GT's close of the booking day. |
| 7 | Taxes | `tax` becomes `taxCost` of purchases, sales, dividends and interest. A negative `tax` is a tax credit and becomes a negative `taxCost`. |
| 8 | Transfers | `TransferIn` / `TransferOut` of a security are deliveries: `DEPOSIT` + `ACCUMULATE` / `REDUCE` + `WITHDRAWAL` at the same cash amount, as the pipeline books PP deliveries. On a cash holding they are a deposit or a withdrawal. |
| 9 | Splits | Parqet has no split activity, and its export does not say whether shares before a split were rewritten. The pipeline's rule applies: `PpSplitDetector` proposes, and an undecided security requires the user's choice. |
| 10 | Not imported | `realizedgains`, `avgholdingperiod`, `holdingnickname`, crypto, commodity and custom holdings without a GT security chosen by the user, and rows of unknown type. The analysis counts them. |
| 11 | Verification | Parqet does not publish the column list of its export. Delivery begins when a real export, anonymised, is available as a fixture (§11). |

## 2. The Parqet file

### 2.1 Recognition

`ImportFileReader.read` routes content to `ParqetReader` when it is neither a PP file nor JSON, and when its first
line, after a byte-order mark, splits at `;` into column names that include `type`, `amount` and either `date` or
`datetime`. Otherwise it reports `gt.ppimport.unknown.format`. The password part is ignored. The charset is resolved
with `GenericTransactionImportCSV.resolveCharset(content)`. Fields may be enclosed in `"`, and a trailing `;` on each
line yields an empty last column that is ignored. The multipart limit of 50 MB applies.

`format` is `Parqet CSV`, and `version` is 0.

### 2.2 Columns

These columns are read when present. The left column is the name in Parqet's export, matched with case ignored.

| Column | Meaning | Use |
|--------|---------|-----|
| `datetime` | instant, ISO 8601 UTC (`2024-08-02T07:00:00.001Z`) | date when `date` is missing (§2.4) |
| `date`, `time` | local date `dd.MM.yyyy` and time `HH:mm:ss` | `transactionTime` |
| `type` | activity type | §3.3 |
| `price` | price per share in `currency` | check only (§5.1) |
| `shares` | number of shares | units |
| `amount` | gross value in `currency` (`price × shares`) | §5.1 |
| `tax`, `fee` | taxes and fees in `currency` | §5.1 |
| `broker` | broker key, such as `trade_republic`, may be empty | securities account (§3.2) |
| `assettype` | `Security`, `Crypto`, `Cash`, other | §3.3, §6.1 |
| `identifier` | ISIN, or the symbol of a crypto holding | matching |
| `wkn` | WKN | shown in the mapping |
| `currency` | currency of `price`, `amount`, `tax` and `fee` | cash account currency |
| `originalcurrency`, `fxrate` | trading currency and rate, often empty | §5.1 |
| `holding` | Parqet holding id (`hld_…`) | identity of a holding |
| `holdingname` | name of the holding | name |
| `exchange` | trading venue | shown in the mapping |
| `note`, `notes`, `description` | free text | `Transaction.note` |

A file without `type`, `amount` and a date column is not recognised (§2.1). A row without `currency` is an error
(`gt.pqimport.currency`).

### 2.3 Values

- A number with a comma has the comma as decimal separator, and periods in it are thousands separators. A number
  without a comma has the period as decimal separator. An empty field is 0.
- `price`, `shares`, `amount` and `fee` are taken as absolute values; the type decides the direction.
- `tax` keeps its sign (decision 7).
- A `currency` that is a minor unit known to `MinorCurrencyUnit` is converted to the major currency: the amounts are
  divided by `MinorCurrencyUnit.MINOR_TO_MAJOR_DIVIDER`, and the conversion is counted (`gt.ppimport.minor`).
- A currency not in `GlobalparametersService.getCurrencies()` is an error (`gt.pqimport.currency`).

### 2.4 Dates

`transactionTime` is `date` with `time` (00:00 when `time` is missing), a local wall-clock value like every GT booking
time. Only when `date` is missing is `datetime` converted with the zone of the multipart part `timeZone`. Rows dated
after today are not imported and are counted.

## 3. Conversion into `PpClientData`

### 3.1 Holdings

A holding is identified by `holding` when the column is filled, otherwise by `assettype` + `identifier` +
`originalcurrency`.

- Each holding with `assettype = Cash` becomes an `Account` with id `cash:<holding>`, name `holdingname` and currency
  `currency`.
- Each other holding that a row references becomes an `Instrument` with id `holding:<holding>`, name `holdingname`,
  `isin` = `EquityIdentifiers.validIsin(identifier)` when that is not null, `ticker` = `identifier` otherwise, `wkn`,
  `feed` = `assettype`, and currency = `originalcurrency`, otherwise `currency`. This currency is a proposal only
  (§6.1).

### 3.2 Securities accounts and settlement accounts

- Each distinct `broker` among rows of non-cash holdings becomes a `Depot` with id `broker:<broker>`. The name is the
  broker key with `_` replaced by a space and the words capitalised (`trade_republic` → `Trade Republic`). An empty
  `broker` becomes the depot `broker:` named `Parqet`.
- The settlement account of a depot for currency `A` is chosen in this order:
  1. the cash holding of the same broker in `A`, when there is exactly one;
  2. otherwise the only cash holding in `A` in the file;
  3. otherwise a synthetic `Account` with id `settle:<broker>:<A>`, named after the depot and `A`.
- The depot's `reference` is its settlement account in the currency of most of its rows. The user can change the
  settlement account of a depot in the mapping (`PpImportMapping.DepotChoice.settlement`).

`PpClientData.Account` and `Depot` gain an optional `String group`. `PpStructure` joins all nodes with the same non-null
group into one component. `ParqetConverter` gives every account and depot the group `parqet`, so the file proposes
one GT portfolio, named `Parqet` with the counter rules of the pipeline. `PpModelConverter` and the Ghostfolio
converter leave `group` null.

`baseCurrency` is the `currency` of most rows. Parqet's cost basis method is not in the export; the portfolio's
method stays `null`, which follows the tenant.

### 3.3 Bookings

One `PpBooking` per imported row. Its id is `row:<line number>:<holding>`; the report shows the line number. `type`
is matched with case ignored and with `_` and spaces removed, so `TransferIn`, `transfer_in` and `Transfer In` are the
same.

| `type` | Holding | `Kind` | Account | Cash amount in `currency` |
|--------|---------|--------|---------|---------------------------|
| `Buy` | non-cash | `PURCHASE` | settlement | `amount + fee + tax` |
| `Sell` | non-cash | `SALE` | settlement | `amount − fee − tax` |
| `Dividend` | non-cash | `DIVIDEND` | settlement | `amount − fee − tax` |
| `Interest` | non-cash | `INTEREST` | settlement | `amount − fee − tax` |
| `TransferIn` | non-cash | `INBOUND_DELIVERY` | settlement | `amount + fee + tax` |
| `TransferOut` | non-cash | `OUTBOUND_DELIVERY` | settlement | `amount − fee − tax` |
| `Cost`, `FeesTaxes` | any | `FEE` | settlement or the cash holding | `amount + fee + tax` |
| `Interest` | cash | `INTEREST` | the cash holding | `amount − fee − tax` |
| `TransferIn`, `Deposit` | cash | `DEPOSIT` | the cash holding | `amount` |
| `TransferOut`, `Withdrawal` | cash | `REMOVAL` | the cash holding | `amount` |
| other | | not imported, counted | | |

- Units are `shares`. The `FEE` unit is `fee`, the `TAX` unit is `tax`.
- The settlement account is that of the row's broker depot for its `currency` (§3.2).
- `Interest` on a security is interest paid on a bond. GT books it as `INTEREST_CASHACCOUNT` without the security, as
  the pipeline does with PP interest; the analysis counts it among bookings whose security reference is lost.
- A `Cost` row of a non-cash holding keeps the depot.
- `PpClientData.fundCash` is `true`, and `balances` is empty.
- The note prefix of the pipeline's notes is `PQ` (`PQ FUNDING`, `PQ TRANSFER_IN`, `PQ TRANSFER_OUT`).
  `PpClientData` gains `String notePrefix`: `PP` for PP files, `GF` for Ghostfolio files, `PQ` here.

## 4. Endpoints and frontend

The endpoints, DTOs and the mapping view are those of the pipeline. Additions:

- `PpAnalysisResult` shows per instrument `assettype`, WKN, `exchange` and the proposed currency, and per depot the
  broker key.
- `PpImportUploadDialogComponent` accepts `.csv` in addition to `.portfolio` and `.json`.
- The menu text `IMPORT_PORTFOLIO_PERFORMANCE` becomes *Import from Portfolio Performance, Ghostfolio or Parqet* /
  *Aus Portfolio Performance, Ghostfolio oder Parqet importieren*. The key stays.
- New texts in `grafioschtrader-common/src/main/resources/message/messages.properties` and `messages_de.properties`:
  `gt.pqimport.currency`, `gt.pqimport.type`, `gt.pqimport.fxrate`, `gt.pqimport.price`, `gt.pqimport.tax.credit`,
  `gt.pqimport.holding`, `gt.pqimport.delivery.value`.

## 5. Amounts

### 5.1 Cash amount and quotation

`A` = `currency` of the row = currency of its cash account, `S` = currency of the mapped GT security. The cash amount
of §3.3 is booked in `A` as it is, rounded to `GlobalparametersService.getPrecisionForCurrency(A)`.

The rate `r` (*S → A*) is needed only when `S ≠ A`:

1. When `originalcurrency = S` and `fxrate > 0`, `r` is `fxrate` or `1 / fxrate`, whichever lies closer to GT's close
   of *S → A* on the booking day. Parqet does not document the direction of `fxrate`. Without a GT close, `fxrate` is
   taken as *A per S* and the analysis warns (`gt.pqimport.fxrate`).
2. Otherwise `r` = GT's close of *S → A* on the booking day (`CurrencypairJpaRepositoryImpl.getClosePriceForDate`,
   loaded by `PpImportRates`).

`ParqetRateCompletion.complete(PpClientData data, PpLayout layout, PpImportRates.Rates rates)` runs before
`PpImportPlanner.plan`. For a security booking with `S ≠ A` it adds the `GROSS_VALUE` unit:

```
amount   = amount column (A)
fxAmount = amount / r          (S)
fx       = S
rate     = r
```

The planner then derives `quotation = fxAmount / units` and converts fee and tax with `r`, as for a PP booking with a
foreign gross value. Its rate-deviation check applies to a rate from `fxrate`: 8 % or more from GT's close is an
error.

A booking with `price × shares` deviating by more than 1 % from `amount` is a warning (`gt.pqimport.price`), because
`amount` then is not the gross value this section assumes.

In the analysis the step uses only pairs that exist. A booking that needs a pair not yet created keeps its rate open,
as for Ghostfolio files.

### 5.2 Deliveries

A `TransferIn` or `TransferOut` with `amount = 0` has no value in Parqet. Its quotation is GT's close of the security
on that day, or the last close within 10 calendar days before it, and the analysis warns
(`gt.pqimport.delivery.value`). Without a close it is an error. The `DEPOSIT` / `WITHDRAWAL` carries the resulting cash
amount, so the cash account stays unchanged.

### 5.3 Funding

The planner funds every cash account, synthetic or from a cash holding, under the rule of `PpClientData.fundCash`:
before a leg that would make the running balance negative, it inserts a `DEPOSIT` of the shortfall, rounded up to the
next minor unit, with the note `PQ FUNDING`. The analysis shows per account the number and sum of funding deposits,
and a warning on each account that has them.

## 6. Securities

### 6.1 Matching

The export gives the ISIN but not the currency of the security. Candidates:

1. With ISIN, the GT securities visible to the user with that ISIN (`SecurityJpaRepository.findByIsin`).
   - Exactly one is proposed automatically.
   - Of several, the one whose currency equals the instrument's proposed currency (§3.1) is proposed; the others are
     hints.
2. Without ISIN, `findByTickerSymbolAndCurrency(identifier, currency)` as a hint.
3. Otherwise the user searches in the instrument search dialog or creates the security with the pipeline's prefill
   (ISIN, proposed currency, `holdingname`).

The mapping refuses, as for every file, a margin instrument, a non-investable index and a security the user cannot see.
It does not refuse a security whose currency differs from the proposed one, because Parqet does not state the security
currency; §5.1 converts with the rate of *S → A*.

A holding with `assettype` `Crypto`, or another value than `Security` and `Cash`, gets no proposal
(`gt.pqimport.holding`). GT keeps cryptocurrencies as currency pairs, on which no booking can be made. The user maps an
existing GT security, such as an exchange traded product, or excludes the holding.

### 6.2 Splits and bonds

Splits follow decision 9. A bond, whose GT asset class is `AssetclassType.FIXED_INCOME` or `CONVERTIBLE_BOND`,
requires the pipeline's choice of units as recorded or divided by 100. Parqet's `price` of a bond is checked against
`amount` (§5.1), which shows whether the price is a percentage.

## 7. Dry run and import

Unchanged. `PpImportService.execute` reads through `ImportFileReader`, creates the missing currency pairs, runs
`ParqetRateCompletion`, plans, and saves in one `TransactionTemplate`.

## 8. What the analysis reports

Errors, in addition to those of the pipeline:

- a row without `currency` or with an unsupported currency (§2.3);
- a rate from `fxrate` deviating by 8 % or more from GT's close (§5.1);
- a valueless delivery without a GT close (§5.2).

Warnings, in addition:

- funding per account (§5.3);
- `fxrate` direction not checkable, `price × shares` not matching `amount` (§5.1);
- negative `tax` booked as a tax credit (decision 7);
- valueless deliveries valued at GT's close (§5.2);
- holdings without proposal: crypto, commodity, custom (§6.1);
- rows of unknown type, rows after today, ignored columns, with counts (decision 10).

## 9. Tests

Fixtures in `grafioschtrader-server/src/test/resources/testdata/parqet/`:

- `parqet-export.csv`: the real export of §11, anonymised. Names of holdings stay, because matching needs them; amounts
  may be scaled by one factor. A `SOURCE.md` beside it records when it was exported and what was changed.
- `parqet-basic.csv`, written for GT with the columns of §2.2 in another order and in different case:
  - two brokers, one with an empty key, and a cash holding with deposit, withdrawal, interest and cost;
  - purchases and sales in EUR of a USD security with `originalcurrency`/`fxrate`, and without them;
  - a sale with negative tax, a dividend with withholding tax;
  - a `TransferIn` with and without value, a `TransferOut`;
  - a crypto holding, a row of unknown type, a row in 2050;
  - a purchase on 1 January.
- `expected-basic.json`: units per security and securities account, and balance per account including funding,
  computed by hand.

Test classes:

- `ParqetReaderTest`: recognition against PP, Ghostfolio and other CSV files, header case, quoting, trailing `;`,
  number formats, charsets with and without BOM, dates with and without `date`.
- `ParqetConverterTest`: holdings, depots, the settlement order of §3.2, the group, the type table of §3.3.
- `PpImportPlannerTest`, extended: a purchase settled in a synthetic account with funding, the rate from `fxrate` in
  both directions, a sale with tax credit, a valueless delivery.
- `ParqetImportResourceTest` (test database, in the numbered suite after the Ghostfolio import test): the dry run
  leaves only currency pairs, the import produces `expected-basic.json`, `scripts/check-hold-tables.mjs` reports no
  difference for the tenant, and `parqet-export.csv` passes the analysis without unknown types.
- Playwright spec `520-parqet-import.spec.ts`: upload, mapping, dry run and import of a copy of `parqet-basic.csv`
  without the row on 1 January, self-cleaning in reverse order through REST.

## 10. Limitations visible to the user

These go into the gt-user-manual when the feature ships:

- Only Parqet's CSV export of activities is read; one file is one Parqet portfolio.
- Parqet does not record which cash account pays for a purchase. GT settles security bookings in a cash account per
  broker and currency and adds deposits where it would become negative. These appear as deposits in GT's reports.
- Amounts are booked in the currency of the export. When the security is traded in another currency, GT derives the
  price from Parqet's exchange rate or from its own rate of that day.
- Deliveries in and out of a depot increase deposits and withdrawals by their value; a delivery without value in
  Parqet is valued at GT's closing price.
- Realized gains are computed by GT with the cost basis method of the tenant and may differ from Parqet's.
- Cryptocurrencies, commodities and custom holdings cannot be held directly in GT; they are imported only on a GT
  security chosen by the user.
- The share basis after a split has to be confirmed for every security that GT cannot decide.
- Purchases, sales and dividends on 1 January, 25 December or before 2000-01-03 are not imported; the analysis lists
  them.
- Each import creates a new portfolio; importing the same file twice creates it twice.

## 11. Delivery

One stage of about 1.5 weeks, after the pipeline reads Ghostfolio files. It begins when a real Parqet export is
available, obtained for example from a Parqet user with a paid plan, and anonymised as in §9. Before the reader is
written, the export is checked against §2.2 and §3.3:

- the column names;
- the spelling of every `type` value, including those of cash holdings;
- the sign of `amount`, `tax` and `fee` per type;
- the direction of `fxrate`;
- whether `price` is in `currency` or in `originalcurrency`.

Where the file differs, the reader follows the file and the specification is updated before the stage begins.
