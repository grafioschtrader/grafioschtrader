# Import from Portfolio Performance — Specification

**Code baseline:** backend 0.41.0, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`.

A user who keeps a portfolio in the desktop application Portfolio Performance (PP,
github.com/portfolio-performance/portfolio) uploads its `.portfolio` file and receives the same accounts, securities
accounts and bookings in GT. The import creates new portfolios in the user's tenant. It replays every booking through
the validating save path of `TransactionJpaRepositoryImpl`. Purchases, sales, dividends, interest, fees, deposits,
withdrawals and cash transfers are then indistinguishable from bookings entered by hand. Standalone taxes, deliveries
and securities transfers have no exact GT counterpart; they are booked by the rules of decisions 7–9 and remain visible
differences (§12).

The work is split into three stages (§11). Stage 1 reads and analyses a file without writing anything. Stage 2
imports the structure and the bookings. Stage 3 adds watchlists and the prices of securities without a history
connector.

## 1. Decisions

| # | Decision | Choice |
|---|----------|--------|
| 1 | File formats | Binary PP files only: protobuf with the `PPPBV1` signature, the same inside a ZIP container, and the password-encrypted format with protobuf content. A file in XML form is rejected with the advice to save it in PP as a binary file. The XML form with relative XPath references cannot be read without XStream and PP's class model. |
| 2 | Target | The import creates **new** portfolios, cash accounts and securities accounts in the user's tenant. It never writes into an existing portfolio or account and changes shared data only by creating missing currency pairs (§6.9). |
| 3 | Workflow | Stateless: **analyse** (no writes) → the user completes the mapping in the browser → **dry run** (the full import in a database transaction that is rolled back) → **import** (the same code, committed as one database transaction). Each step uploads the file again. |
| 4 | Persisted state | None. No new table and no stored file. The decrypted content and the password live only in memory for the duration of one request. The import runs inside the request (§7.3). |
| 5 | Securities | The importer never creates a security. Each PP security that a booking references is mapped to an existing GT security, or the user creates it through the existing security dialog, prefilled from PP and supported by the security lookup (§5.2). |
| 6 | Splits | GT stores the units of a booking as booked and applies `securitysplit` at read time. PP lets the user rewrite historical units when recording a split. The analysis detects per security which of the two the file contains (§5.4). When it cannot decide, the user must choose before the dry run is offered. There is no silent default. |
| 7 | Standalone taxes | `TAX` becomes `FEE` with a positive amount, `TAX_REFUND` becomes `FEE` with a negative amount (a credit). The note starts with `PP TAX` / `PP TAX_REFUND`. GT has no standalone tax booking, so these amounts do not appear in GT's tax reports. |
| 8 | Deliveries | `INBOUND_DELIVERY` becomes an `ACCUMULATE` preceded by a `DEPOSIT` of the same cash amount into the same cash account; `OUTBOUND_DELIVERY` becomes a `REDUCE` followed by a `WITHDRAWAL`. The cash balance is unchanged, the deposits and withdrawals of the portfolio contain the delivery value. |
| 9 | Securities transfers | A `SECURITY_TRANSFER` is booked cash-neutrally on both sides at the cost basis of the transferred units: `REDUCE` + `WITHDRAWAL` in the source, `DEPOSIT` + `ACCUMULATE` in the target (§6.6). No gain is realized and the cost basis moves to the target. No `SecurityTransfer` row is created, because `SecurityActionService.createTransfer` requires a quote on the exact transfer date, rejects a transfer on a day with another booking of the security in the source account, chooses the cash account itself and realizes the gain at the closing price. |
| 10 | Bonds | PP has no percentage quotation and no accrued interest. A security whose GT asset class is a bond is imported only after the user has confirmed per security whether PP's shares are nominal values that must be divided by 100 (§6.7). |
| 11 | Booking dates and rates | A booking that GT's save path would reject because of its date (§6.8), the tenant's closed period (§6.8) or an exchange rate outside GT's tolerance (§6.9) is an error of the analysis and blocks the import. Nothing is moved to another day and no tolerance exists only for the import. |
| 12 | Not imported | Investment plans, taxonomies, dashboards, settings, bookmarks, attributes and PP's exchange-rate series. The analysis lists what the file contains of them. |
| 13 | Reader source | GT owns its `.proto` file, which declares only the messages, fields and enum values the importer reads, with the field and enum numbers of PP's format. PP's `client.proto` (Eclipse Public License 1.0) is not copied into GT (Apache License 2.0). Unknown fields are skipped by protobuf, so additions in newer PP versions do not break the reader. |

## 2. The PP file

### 2.1 Container detection

`PpFileReader.read(byte[] content, String password)` inspects the first bytes:

| First bytes | Container | Handling |
|-------------|-----------|----------|
| `PK\x03\x04` | ZIP | Entry `data.portfolio` → protobuf; entry `data.xml` → rejected as XML |
| `PPPBV1` (6 bytes) | protobuf | Skip the signature, parse `PClient` |
| `PORTFOLIO` (9 bytes ASCII) | encrypted | §2.2 |
| `<?xml` or `<client` | XML | Rejected, message `gt.ppimport.xml.not.supported` |
| anything else | — | Rejected, message `gt.ppimport.unknown.format` |

Limits against hostile input: the upload is bounded by `spring.servlet.multipart.max-file-size` (50 MB). A ZIP entry is
read only up to 256 MB uncompressed; a larger entry rejects the file. Protobuf parsing uses a `CodedInputStream` with
the default recursion limit.

### 2.2 Encrypted files

After the 9-byte signature follow one method byte (0 = AES-128, 1 = AES-256) and a 16-byte IV. The key is derived with
`PBKDF2WithHmacSHA1` from the password the user enters in the upload dialog, with the iteration count and the fixed
16-byte salt of PP's `ClientFactory`. The cipher is `AES/CBC/PKCS5Padding`. The decrypted payload starts with a 4-byte
content type (1 = XML, 2 = protobuf) and a 4-byte version, followed by a ZIP stream with the entry `data`; the reader
strips a `PPPBV1` signature at its start when present. Content type 1 is rejected like any XML file. A padding failure
means a wrong password and yields `gt.ppimport.wrong.password`; it is not counted as a failed login.

The password travels in the multipart request (`password` part, never a URL parameter), is never logged and is
cleared from the byte array after the key derivation.

### 2.3 Values

`PpModelConverter` turns the parsed `PClient` into immutable records (`PpClientData`) with GT units:

| PP field | Scale | GT value |
|----------|-------|----------|
| `amount`, unit `amount`, unit `fxAmount` | long × 10⁻² (`Values.Amount`), for every currency | `double` money |
| `shares` | long × 10⁻⁸ (`Values.Share`) | `double` units |
| price `close` | long × 10⁻⁸ (`Values.Quote`) | `double` quotation |
| `fxRateToBase` (`PDecimalValue`: scale, precision, bytes) | unscaled big-endian integer × 10⁻ˢᶜᵃˡᵉ | `double`, converted inside the converter, no `BigDecimal` beyond it |
| `date` (`google.protobuf.Timestamp`) | seconds since epoch | `LocalDateTime` read in UTC; GT's `transaction_time` is a wall-clock time |
| `exDate` (`PLocalDateTime`) | epoch day + second of day | `LocalDate` |
| security event `date`, price `date` | epoch day | `LocalDate` |

Currency codes of the minor units that `MinorCurrencyUnit` knows (`GBX`, `GBp` → `GBP`; `ZAX`, `ZAc` → `ZAR`) are
converted before the mapping: amounts, quotations, fees and taxes are divided by 100 and the code becomes the major
currency. `ValidCurrencyCode` would reject the minor code. The analysis lists each conversion.

`PClient.version` is reported in the analysis. A version above the highest one covered by the test fixtures (§10)
produces a warning. A file whose `transactions` list is empty while it holds accounts or securities produces a warning
and imports nothing, because a future format that moves the bookings to another field would read that way.

### 2.4 Fields the reader uses

- `PClient`: `version`, `baseCurrency`, `securities`, `accounts`, `portfolios`, `transactions`, `watchlists`, and the
  sizes of `plans`, `taxonomies`, `dashboards` for the analysis.
- `PSecurity`: `uuid`, `name`, `currencyCode`, `targetCurrencyCode`, `isin`, `wkn`, `tickerSymbol`, `isRetired`,
  `prices`, `events`, `feed`.
- `PHistoricalPrice`: `date`, `close` (stage 3). `high`, `low` and `volume` exist only on `PFullHistoricalPrice`
  (`latest`), which the reader does not use.
- `PSecurityEvent`: `type` (`STOCK_SPLIT`, `NOTE`, `DIVIDEND_PAYMENT`), `date`, `details`.
- `PAccount`: `uuid`, `name`, `currencyCode`, `note`, `isRetired`.
- `PPortfolio`: `uuid`, `name`, `note`, `isRetired`, `referenceAccount` (account uuid).
- `PTransaction`: `uuid`, `type`, `account`, `portfolio`, `otherAccount`, `otherPortfolio`, `otherUuid`, `date`,
  `currencyCode`, `amount`, `shares`, `note`, `security`, `units`, `exDate`.
- `PTransactionUnit`: `type` (`GROSS_VALUE`, `TAX`, `FEE`), `amount`, `currencyCode`, `fxAmount`, `fxCurrencyCode`,
  `fxRateToBase`.
- `PWatchlist`: `name`, `securities` (stage 3).

`PTransaction.type` has one enum for both sides: `PURCHASE`, `SALE`, `INBOUND_DELIVERY`, `OUTBOUND_DELIVERY`,
`SECURITY_TRANSFER`, `CASH_TRANSFER`, `DEPOSIT`, `REMOVAL`, `DIVIDEND`, `INTEREST`, `INTEREST_CHARGE`, `TAX`,
`TAX_REFUND`, `FEE`, `FEE_REFUND`. The names in GT's `.proto` are GT's own; binding are the enum numbers of PP's
format. PP keeps `amount` positive; the direction follows from the type. A purchase or sale carries `portfolio` and
`account`; its two sides are linked by `otherUuid`. The converter groups linked records into one `PpBooking`, so a
purchase is processed once whether the file holds it as one record with both references or as two linked records, and
its units are taken from one record only. `CASH_TRANSFER` uses `otherAccount`, `SECURITY_TRANSFER` uses
`otherPortfolio`, and both are grouped the same way.

Stage 1 confirms against the fixture files of §10, before the converter is finished: the enum numbers, the record
layout of a purchase and of the two transfers (one or two records, which one carries the units), the iteration count
and salt of the encryption, the `PPPBV1` signature inside the `data` entry, that `date` holds the wall-clock time as
UTC, and how PP stores the target amount of a cash transfer between two currencies.

## 3. Structure mapping

### 3.1 Portfolios

GT's security transaction dialog offers only the cash accounts of the securities account's portfolio
(`portfolio.cashaccountList` in `transaction-security-edit.component.ts`); the server does not check it. The import keeps
the bookings within that rule so that the existing dialog can edit them afterwards. The analysis builds an undirected
graph whose nodes are PP accounts and PP portfolios, with an edge for each `referenceAccount` and for each purchase or
sale. Dividends, deliveries, cash transfers and securities transfers create no edges: a dividend names only an account,
a delivery only a portfolio, and an edge from a dividend to every portfolio that ever held the security would pull
separate portfolios together. Each connected component becomes one proposed GT portfolio; a component of a single
account becomes a portfolio without securities account.

The user may rename a proposed portfolio and merge components. Splitting a component is not offered. Per portfolio
the user chooses:

- the currency, default `PClient.baseCurrency` (the currency PP calculates performance in), with the currency held by
  most of its accounts shown beside it;
- the cost basis method, default `null`, which follows the method of the tenant now and later; `AVERAGE_COST`, `FIFO`
  or `LIFO` fix it (`Portfolio.costBasisMethod`).

`Portfolio.taxWithholding` stays `null`.

### 3.2 Names and notes

| Entity | Length | Unique key |
|--------|--------|------------|
| `portfolio.name` | 25 | `idtenant_name (id_tenant, name)` |
| `securitycashaccount.name` (cash and securities accounts) | 25 | `idPortfolio_dType_name (id_portfolio, dtype, name)` |
| `watchlist.name` (stage 3) | 25 | `idtenant_name (id_tenant, name)` |

A name is cut so that a counter ` 2`, ` 3`, … fits into 25 characters when it collides: portfolio and watchlist names
against the tenant's existing names and the other names of the import, account names against the other accounts of the
same GT portfolio and type. Notes of accounts and bookings are cut to `BaseConstants.FID_MAX_LETTERS`.

### 3.3 Cash accounts

Each PP account becomes a `Cashaccount` with name, currency and note, saved through
`CashaccountJpaRepositoryImpl.saveOnlyAttributes`.

`borrowingRate` stays `null` (no overdraft) unless the balance the planner (§6.1) computes for the account becomes
negative on any date; then it is set to `0.0` and the analysis says so. Without this, `checkOverdraftAllowed` would
reject PP histories that are briefly overdrawn.

A retired PP account (`isRetired`) receives `activeToDate` = the date of its last booking. It is set after all
bookings are saved, because `checkTransactionDateAgainstActiveToDate` rejects bookings after that date. A retired
account without bookings keeps `activeToDate = null`; the analysis lists it.

`AccountPositionGroupSummaryReport` attaches the securities result of a currency to the cash account whose
`connectIdSecurityaccount` names the securities account; without one, the first cash account of that currency takes
the whole result. When a GT portfolio has more than one cash account in a currency, the mapping offers per securities
account and currency the choice of one of them for `connectIdSecurityaccount`. Without a choice the analysis warns
and does not block.

### 3.4 Securities accounts

Each PP portfolio becomes a `Securityaccount` in the GT portfolio of its component. `Securityaccount.tradingPlatformPlan`
is mandatory; the user chooses one per securities account from the trading platform plans of the instance (shared
master data). An instance without any plan fails the analysis with a message. Retired portfolios are handled as in
§3.3.

### 3.5 Limits

`PortfolioJpaRepositoryImpl`, `CashaccountJpaRepositoryImpl` and `SecurityaccountJpaRepositoryImpl.saveOnlyAttributes`
do not check limits; the generic create path (`UpdateCreate.createEntity`) does. `PpImportService` therefore checks
before the first write, and the analysis reports beforehand, with
`EntityLimitService.fitsWithinLimit(user, limitKey, null, additional)`:

| Key | `additional` |
|-----|--------------|
| `LimitKeyConfig.KEY_PORTFOLIO` | portfolios to create |
| `KEY_CASH_ACCOUNT` | cash accounts to create |
| `KEY_SECURITY_ACCOUNT` | securities accounts to create |
| `KEY_WATCHLIST` (stage 3) | watchlists to create |

Transactions are checked with `TransactionJpaRepositoryImpl.throwWhenTransactionLimitReached(idTenant, rows)`, where
`rows` counts GT transaction rows, not PP bookings: one per purchase, sale, dividend, interest, fee, tax, deposit and
withdrawal, two per delivery and per cash transfer, four per securities transfer. The default of `KEY_TRANSACTION` is
5,000. No new entity is introduced, so no `ExportDefinition` and no new limit key are needed.

## 4. Endpoints

`PortfolioPerformanceImportResource` in `grafioschtrader.rest`, mapped to the new constants
`RequestGTMappings.PPIMPORT = "ppimport"` and `PPIMPORT_MAP = RequestMappings.API + PPIMPORT`, beside
`SECURITYLOOKUP_MAP`. The services of §5–§7 live in a new package `grafioschtrader.ppimport` of
`grafioschtrader-server`. All three endpoints take `multipart/form-data` with the parts `file`, `password` (optional)
and, for the last two, `mapping` (JSON of `PpImportMapping`).

| Method | Path | Result | Writes |
|--------|------|--------|--------|
| POST | `/analyze` | `PpAnalysisResult` | nothing |
| POST | `/dryrun` | `PpImportReport` | currency pairs only (§6.9); everything else rolled back |
| POST | `/import` | `PpImportReport` | everything, one transaction |

DTOs live in `grafioschtrader-common/.../grafioschtrader/dto/` with `@Schema` descriptions:

- `PpAnalysisResult`: format and version, `baseCurrency`, counts per PP booking type with the GT booking type it maps
  to, proposed portfolios with their accounts and securities accounts, per account the computed end balance and the
  negative-balance flag, per security the match candidates (§5.1), the split finding (§5.4) and the bond factor
  (§6.7), the currency pairs to create (§6.9), errors and warnings (§9), the content that will not be imported
  (decision 12), and the limit shortfalls (§3.5). Option lists the mapping needs (split handling, bond handling) are
  part of the result, so the frontend mirrors no enum.
- `PpImportMapping`: a proposed portfolio is addressed by the sorted set of the PP uuids of its accounts and
  portfolios, a securities account by the uuid of its PP portfolio, a security by its PP uuid — never by a list index,
  which shifts when the file is read again. Per portfolio: name, currency, cost basis method, optional merge target;
  per PP portfolio: `idTradingPlatformPlan` and, when it has no reference account, the PP account that carries its
  deliveries and transfers (§6.5); per securities account and currency with several cash accounts: the
  `connectIdSecurityaccount` choice (§3.3); per PP security: `idSecuritycurrency`, split handling `ORIGINAL` /
  `ADJUSTED`, and for bonds the bond handling (§6.7).
- `PpImportReport`: per booking the PP uuid, date, PP type, security name, the GT booking type(s), status and, on
  failure, the translated message; for an import the created portfolio ids.

The resource recomputes the analysis from the uploaded file and validates the mapping against it: every uuid must
occur in the file; every referenced security must be resolved; every securities account must have a trading platform
plan; every undecided split and every bond must carry a choice; and every mapped security id must be visible to the
user, checked with `SecurityJpaRepository.findByIdTenantPrivateIsNullOrIdTenantPrivateAndIdSecuritycurrency`, which
reads the security and its visibility in one query. A mapped security of a
booked PP security is refused when its currency differs from the PP security's currency, when it is a margin instrument
(`Security.isMarginInstrument()`) or when its asset class is a non-investable index
(`SpecialInvestmentInstruments.NON_INVESTABLE_INDICES`).

## 5. Securities

### 5.1 Matching

Only PP securities referenced by a booking are mapped (stage 3 adds watchlist members). Candidates, in this order:

1. `SecurityJpaRepository.findByIsinAndCurrency(isin, currencyCode)` — at most one security because of the unique key
  `(isin, currency)`; proposed automatically.
2. `SecurityJpaRepository.findByIsin(isin)` in another currency — shown as a hint only. GT computes amounts in the
   security currency, so a listing in another currency cannot replace the PP security.
3. Without ISIN, `findByTickerSymbolAndCurrency(tickerSymbol, currencyCode)` — shown as a hint, never assigned
   automatically.
4. Otherwise no proposal; the user searches by name in the existing instrument search dialog.

A tenant-private security of another tenant is neither shown nor assigned. Its unique key also prevents the user from
creating the same ISIN and currency; the analysis says so. A PP security with `targetCurrencyCode` set is a currency
reference in PP and gets no proposal; the user maps it deliberately or leaves its bookings out of the import. The WKN is
shown in the mapping table and in the search field of the dialog; GT has no field for it.

### 5.2 Creating a missing security

The mapping view opens the existing security edit dialog (`shared/securitycurrency/security-edit.component.ts`) in
creation mode. It gets a new input `securityPrefill` (ISIN, currency, name, ticker), applied after
`prepareExistingSecuritycurrency()` in the same way as `defectSuggestionPrefill`, while
`securityCurrencypairCallParam` stays `null`. Passing an unsaved prefilled `Security` as the call parameter would put
the dialog into edit mode: ISIN and currency locked, the proposal mode for `ROLE_LIMIT_EDIT`, and `UPDATED` instead of
`CREATED` on save. The user chooses stock exchange and asset class; the existing lookup
(`SecurityLookupService.lookup` in the backend, enabled only with an ISIN) proposes the data and connectors as for any
new security. The security is saved through the normal dialog and its validation, and the mapping refers to its new
id. Nothing in the import path creates a security.

### 5.3 Active period and first quote

`TransactionJpaRepositoryImpl` does not check bookings against `Security.activeFromDate` / `activeToDate`. The analysis
warns about bookings before the security's first history quote (the holding has no value until then), bookings outside
its active period, and an open position after its `activeToDate`, which GT reports later as an integrity problem.

### 5.4 Split detection

`Securitysplit.calcSplitFatorForFromDate(splits, date)` gives for a booking the factor `F` by which GT multiplies its
units because of later splits. `historyquote.close` is split-adjusted, i.e. on today's unit basis. `PpSplitDetector`
evaluates every PP booking with shares of a security that has GT splits after the booking date:

```
p = gross value in security currency / PP shares      (implied price of the booking)
c = GT historyquote.close of the booking date, or of the last earlier date within 10 calendar days
    (the adjusted close, not getAsTradedClose = close × F)
r = p / c
r within ±15 % of F and not within ±15 % of 1  → PP shares are the booked units   (ORIGINAL)
r within ±15 % of 1 and not within ±15 % of F  → PP shares are split-adjusted     (ADJUSTED)
otherwise, no c, or 0.87 ≤ F ≤ 1.15             → undecided
```

The finding per security is the verdict of the majority of decided bookings, with the counts of each verdict and the
undecided ones; it is the proposal the user confirms or changes. When no booking is decided, there is no proposal, and
the user must choose `ORIGINAL` or `ADJUSTED` before the dry run is offered. A PP `STOCK_SPLIT` event does not decide
it: it does not tell whether the historical shares were rewritten.

With `ADJUSTED` the planner books `units = PP shares / F` and derives the quotation from those units, for purchases,
sales, deliveries, transfers and dividends.

A PP `STOCK_SPLIT` event without a GT split on the same date is a warning: the holding in GT will be wrong until the
split is recorded on the GT security, which is shared data maintained outside the import. Splits, ISIN changes and
spin-offs on the shared GT security remain manual work; the analysis is run again afterwards.

## 6. Bookings

### 6.1 Planner

`PpImportPlanner.plan(PpClientData, PpImportMapping, gtContext)` is a pure function that returns the ordered list of
`PpPlannedBooking` (GT transactions with references to the accounts to create). It is unit-tested without a database.
It keeps per cash account the running balance of the GT `cashaccountAmount` values with the signs of §6.2, after the
negation of fees (for §3.3), and per securities account and security the running holding in GT's stored units with the
lots needed for the cost basis (for §6.4 and §6.6).

Order: by `transaction_time`. `checkOverdraftAllowed` sees the balance of the day as written so far plus the new
booking, so within the same time every cash account receives its inflows before its outflows: `DEPOSIT`, cash
transfers, `INBOUND_DELIVERY`, `PURCHASE`, `DIVIDEND`, `INTEREST`, `SALE`, `OUTBOUND_DELIVERY`, securities transfers,
fees and taxes, `INTEREST_CHARGE`, `REMOVAL`. A cash transfer occupies one position: `updateCreateCashaccountTransfer`
saves both sides in one call. The units check (`SecurityGeneralUnitsCheck`) orders the bookings of a securities account
by `Transaction.CALC_ORDER` itself; the planner's order satisfies both.

### 6.2 Amounts of security bookings

Notation: `S` = security currency, `A` = cash account currency, `units` = PP shares after §5.4 and §6.7. `feeA` /
`taxA` = the sum of the `amount` of the `FEE` / `TAX` units, which PP holds in the transaction currency `A`.

| Case | `grossA` | `grossS` |
|------|----------|----------|
| `GROSS_VALUE` unit present (`S` ≠ `A`) | unit `amount` | unit `fxAmount` |
| purchase, `S` = `A` | `amount − feeA − taxA` | `grossA` |
| sale, dividend, `S` = `A` | `amount + feeA + taxA` | `grossA` |

```
rate            = grossA / grossS            (only when S ≠ A; GT pair S → A, rate multiplies S into A)
quotation       = grossS / units
transactionCost = feeA / rate   (feeA when S = A)
taxCost         = taxA / rate   (taxA when S = A)
```

GT keeps the costs of a security booking in `S` and converts them with the booking's rate, so a fee or tax that PP
recorded in a third currency is converted from its `A` amount with `rate`, not with its own `fxRateToBase`; that way
the recomputed cash amount ties out to the amount PP booked. `cashaccountAmount` is `−amount` for a purchase and
`+amount` for a sale or dividend, rounded to the precision of `A` (`GlobalparametersService.getPrecisionForCurrency`,
0 for JPY).

Every security booking gets `acceptableRoundingStep` = one minor unit of `A` at that precision, because
`Transaction.validateCashaccountAmount` recomputes `cashaccountAmount` from units, quotation, costs and rate. With
`GlobalConstants.AUTO_CORRECT_TO_AMOUNT` the save can afterwards adjust quotation or rate so that the unrounded amount
ties out; tests compare the stored values after that correction. A larger difference fails the booking.

The table `transaction` requires `units <> 0` for every booking with a security (`s_units`) and `quotation > 0`,
for dividends `quotation <> 0` (`s_quotation`). A PP booking that would produce zero units or a zero quotation is an
error of the analysis.

### 6.3 Mapping per booking type

| PP | GT | Rule |
|----|----|------|
| `PURCHASE` | `ACCUMULATE` | §6.2 |
| `SALE` | `REDUCE` | §6.2 |
| `DIVIDEND` | `DIVIDEND` | §6.2, `exDate` from PP, securities account and units from §6.4 |
| `INTEREST` | `INTEREST_CASHACCOUNT` | `cashaccountAmount` = PP `amount` (the cash moved); `TAX` units → `taxCost`, which does not enter the cash amount |
| `INTEREST_CHARGE` | `INTEREST_CASHACCOUNT` | negative amount; the sign is preserved for this type |
| `DEPOSIT` / `REMOVAL` | `DEPOSIT` / `WITHDRAWAL` | amount |
| `FEE` | `FEE` | positive amount (`processAndSaveTransaction` negates a fee unconditionally) |
| `FEE_REFUND` | `FEE` | negative amount, which credits the account |
| `TAX` / `TAX_REFUND` | `FEE` | as `FEE` / `FEE_REFUND`, note prefix `PP TAX` / `PP TAX_REFUND` (decision 7) |
| `CASH_TRANSFER` | `CashAccountTransfer` | §6.5 |
| `SECURITY_TRANSFER` | `REDUCE` + `WITHDRAWAL`, `DEPOSIT` + `ACCUMULATE` | §6.6 |
| `INBOUND_DELIVERY` | `DEPOSIT` + `ACCUMULATE` | §6.5 |
| `OUTBOUND_DELIVERY` | `REDUCE` + `WITHDRAWAL` | §6.5 |

`FEE` and `INTEREST_CASHACCOUNT` never carry a security: `Transaction.clearAccountTransaction` does not clear it, and a
security would bring in the checks of `s_units`, `s_quotation` and `checkCurrencypair`. A `FEE` keeps
`idSecurityaccount` when the PP booking names a portfolio (custody fee). The analysis counts PP interest, fees and taxes
that reference a security, whose security reference is lost. The PP note is copied into `Transaction.note`, behind any
prefix (§3.2).

### 6.4 Dividends

A PP dividend names only the account. The planner looks at the securities accounts of the GT portfolio of that cash
account and takes the one with the largest holding of the security on the ex-date (the payment date without
`exDate`). With none, it takes the securities account of the PP portfolio whose reference account is the dividend's
account. Otherwise the analysis reports `gt.ppimport.dividend.no.securityaccount`; the user merges the components and
analyses again.

Units: the PP shares after §5.4. When PP holds 0 shares, the planner takes the holding on the ex-date on today's unit
basis, `Σ units_i × F(t_i)` over the earlier bookings, and divides it by `F(transactionTime)`, because
`SecurityGeneralUnitsCheck.checkUnitsIntegrity` multiplies the dividend's units with the split factor of its booking
date. A zero holding on the ex-date falls back to the holding on the payment date; zero there as well is an error of
the analysis. `checkDividendUnits` accepts a dividend when the running holding reached the required units at any point
before the booking, so the planner's holding check is the stricter one.

### 6.5 Cash transfers and deliveries

**Cash transfer.** The withdrawal amount comes from the source side, the deposit amount from the target side, each in
its account currency; the deposit amount is positive. Between two currencies both sides carry the `idCurrencypair` of
the pair *withdrawal currency → deposit currency* and the rate

```
currencyExRate = depositAmount / (|withdrawalAmount| − transactionCost)   rounded to BaseConstants.FID_MAX_FRACTION_DIGITS
```

`CashAccountTransfer.validateWithdrawalCashaccountAmount` knows no rounding tolerance, so the analysis reports a transfer
whose amounts do not reproduce within the withdrawal currency's precision. Transfers across GT portfolios are allowed.
They are saved with `updateCreateCashaccountTransfer`.

**Delivery.** A delivery has no account in PP. Its cash account is the mapped reference account of the PP portfolio,
or the account the user chose for that portfolio in the mapping; it must lie in the same GT portfolio. The security
booking is computed as a purchase or sale with the delivery value as gross value and the delivery's fee and tax units.
The `DEPOSIT` before an `ACCUMULATE` (or the `WITHDRAWAL` after a `REDUCE`) carries exactly the `cashaccountAmount` of
the security booking, at the same time, with the note `PP INBOUND_DELIVERY` / `PP OUTBOUND_DELIVERY` on both.

### 6.6 Securities transfers

The quotation of both sides is the cost basis per unit of the transferred units in the source securities account, as
GT computes it for that position with the cost basis method in effect for the source portfolio (the portfolio's
method, else the tenant's), including purchase costs. The planner computes it from its lots (§6.1); `PpImportPlannerTest`
checks it against `RealizedGainCalculator` so that the `REDUCE` realizes no gain. Transfer value and fees recorded in
PP are not used.

| Account | Bookings, in this order | Amount |
|---------|-------------------------|--------|
| source securities account + its cash account | `REDUCE`, then `WITHDRAWAL` | `units × quotation` |
| target securities account + its cash account | `DEPOSIT`, then `ACCUMULATE` | the same |

The cash account of each side is that of §6.5 for its PP portfolio. When both sides use the same cash account, both
inflows (`REDUCE`, `DEPOSIT`) precede both outflows. Each cash account is unchanged; no amount moves between the two.
The notes are `PP SECURITY_TRANSFER`. Units and transfer date are those of PP; the transfer may share its day with any
other booking of the security. A securities transfer between two currencies of the cash accounts uses the pair
*S → A* of each side.

### 6.7 Bonds

`Transaction.getSeucritiesNetPrice` is `quotation × units`; GT does not divide by 100. When PP's shares are nominal
values and its price a percentage, GT would book a hundredfold amount. For every security booking the analysis shows
the ratio of PP's amount to `units × quotation` as GT would compute it. For a security whose GT asset class is
`AssetclassType.FIXED_INCOME` or `CONVERTIBLE_BOND`, the mapping requires a choice: *units as in PP* or *units divided
by 100*. Without a choice its bookings are not imported. Accrued interest stays in the quotation; it is not moved to
`assetInvestmentValue1`.

### 6.8 Dates and closed period

| Rule | Applies to | Source |
|------|------------|--------|
| `transactionTime` ≥ `GlobalConstants.OLDEST_TRADING_DAY` (2000-01-03) | every booking | `@AfterEqual` on `Transaction.transactionTime` |
| `exDate` ≥ 2000-01-03 | dividends | `@AfterEqual` on `Transaction.exDate` |
| date in `trading_days_plus` (no 1 January, no 25 December, not after its last day) | purchases, sales, dividends | `checkTradingDayAndUnitsIntegrity`, `transaction.time.notrading` |
| date after the effective `closedUntil` | every booking | `checkTransactionDateAgainstClosedUntil`; a new portfolio has none, so the tenant's `closedUntil` applies |

The analysis checks every rule and reports each violation as an error. The bean constraints are checked by Hibernate
only at flush time with a `ConstraintViolationException`, which would leave the dry run's persistence context unusable,
so they must never reach the save.

### 6.9 Currency pairs and exchange rates

The import needs these directed pairs, each only when the two currencies differ:

- *S → A* of every security booking;
- *withdrawal currency → deposit currency* of every cash transfer;
- *portfolio currency → account currency*, which `CashaccountJpaRepositoryImpl.saveOnlyAttributes` creates for every
  cash account with `loadAsync = true`;
- *account currency → tenant currency*, *account currency → portfolio currency*, *S → tenant currency* and
  *S → portfolio currency*, which the hold tables look up through `HoldingsHelper.getCurrency` and create synchronously.

`currencypair` holds both directions under its unique key `(from_currency, to_currency)`, and `checkCurrencypair` finds
the pair only in the direction *S → A*; a missing pair ends in a `NullPointerException` there. All missing pairs are
therefore created with `CurrencypairJpaRepositoryImpl.findOrCreateCurrencypairByFromAndToCurrency(from, to, false)`
in a separately committed step at the start of the dry run, before the rolled-back transaction. With `false` the
history and the last price are loaded before the dry run starts, and no asynchronous load runs against data the dry run
rolls back. A pair that still has no last price afterwards is an error (`gt.ppimport.currencypair.no.rate`):
`DataBusinessHelper.calcDepositOnTransactionsOfCashaccount` reads `getSLast()` for bookings without a historical rate.
Currency pairs are shared data; when the user abandons the import they stay, like pairs created by any other booking.

`checkCurrencypair` rejects a rate that deviates by at least `GlobalConstants.ACCEPTESD_PERCENTAGE_EXCHANGE_RATE_DIFF`
(8 %) from GT's close of the pair on that day, and skips the check when no close exists. The analysis runs after the
pairs exist and computes the deviation of every rate of §6.2, §6.5 and §6.6; each deviation of 8 % or more is an error,
and each booking whose pair has no close on that day is a warning, because a later edit of the booking would check it.

## 7. Dry run and import

### 7.1 Execution

`PpImportService.execute(content, password, mapping, boolean dryRun)` runs inside a `TransactionTemplate`. It checks
the limits of §3.5, locks the tenant with `TenantJpaRepository.lockMonitoringTenant`, creates portfolios, accounts and
securities accounts, saves the planned bookings in planner order, then sets the `activeToDate` of retired accounts and
securities accounts. `PortfolioJpaRepositoryImpl.saveOnlyAttributes` queues a
`CURRENCY_CHANGED_ON_TENANT_OR_PORTFOLIO` task for every new portfolio; it is rolled back with the dry run and is a
harmless follow-up task after the import.

Security bookings and single cash bookings go through `TransactionJpaRepositoryImpl.saveOnlyAttributesFormImport`,
cash transfers through `updateCreateCashaccountTransfer`. No booking is written with `transactionJpaRepository.save`,
so every hold table is maintained by the existing code and no rebuild has to be scheduled.

### 7.2 Errors

The checks of §5, §6.2, §6.7, §6.8 and §6.9 run in the analysis, so the save path normally fails only on the units and
overdraft checks.

- **Dry run:** the transaction is marked rollback-only at the end. A `DataViolationException` from
  `saveOnlyAttributesFormImport` is recorded and the booking is skipped; this method is not transactional and validates
  before it persists, so the surrounding transaction stays usable. A later `units.less.zero`, `dividend.units.exceeds`
  or `gt.cashaccount.overdraft.not.allowed` on an account or securities account whose earlier booking already failed in
  this run is marked as consequential; every other error is an error of its own. The dry run stops at 200 errors, and
  stops at once on an error from `updateCreateCashaccountTransfer` — a `@Transactional` method that marks the surrounding
  transaction rollback-only and may have flushed its withdrawal before the deposit failed — and on an exception raised
  by the database during a flush.
- **Import:** the first failing booking rolls back everything and its message is returned. The frontend offers the
  import only after a dry run without errors on the same file and mapping.

### 7.3 Duration

The import runs inside the request; no task, because a task would have to store the decrypted content (decision 4).
Stage 2 measures a file with 5,000 GT transaction rows on the test database and records the duration in the test. When
it exceeds the request timeout of the reverse proxy, a task variant is specified separately; it would hold only the
decrypted protobuf bytes until it ends, and it would pass `idTenant` and the user explicitly, because
`EntityLimitService.resolveForCurrentUser` reads the user from the `SecurityContextHolder`.

## 8. Frontend

- **Entry:** a context menu entry `'IMPORT_PORTFOLIO_PERFORMANCE' + BaseSettings.DIALOG_MENU_SUFFIX` on the
  `PortfolioRoot` node of `portfolio-main-tree.contributor.ts`, after `CREATE|PORTFOLIO`. Its command checks the
  portfolio limit with `BusinessHelper.isLimitCheckOk` like the entry before it, and loads the dialog with a dynamic
  `import()`, because the contributor is loaded eagerly.
- **Upload:** a new dialog `PpImportUploadDialogComponent` extending `SimpleDynamicFormBase` on `<signal-dynamic-form>`,
  with a file field accepting `.portfolio` and `.zip` and a password field. `UploadFileDialogComponent` does not fit: it
  needs an entity id and discards the response. The multipart request leaves `Content-Type` to the browser; on failure
  the dialog calls `this.form().enableSubmit()`.
- **State:** a `@Service()` holds the `File`, the password and the analysis in memory for the session. The mapping route
  without a file in that service (after a reload) returns to the upload.
- **Mapping view** (lazy route, folder `ppimport`): a parent component holding the analysis and the actions *dry run*
  and *import*, and child components:
  - portfolios: an editable table (`TableEditConfigBase`, batch mode) with name (25), currency (options from
    `GlobalparameterGTService.getCurrencies()`), cost basis method (nullable, options from the backend) and merge
    target;
  - securities accounts: an editable table with trading platform plan (`EditInputType.Select`, numeric key converted
    with `Number`), delivery account and the `connectIdSecurityaccount` choice;
  - securities: an editable table with candidate, split handling with the detector's counts, and bond handling; the
    actions *search security* (`SecuritycurrencySearchAndSetDialogComponent`) and *create security* (§5.2) are entries
    of the row context menu, because batch mode renders no custom cell template;
  - errors and warnings: a read-only table on `TableConfigBase` with `<configurable-table>`.

  Every table binds `[contextMenuAppendTo]="'body'"`; the editable ones implement `IGlobalMenuAttach` with
  `ActivePanelService` and the `consumedGT` guard. All proposals and option lists come from `PpAnalysisResult`; the
  frontend holds only the user's choices.
- **Report:** a table component for `PpImportReport`. After a successful import the dialog emits a data change with a
  `Portfolio`; `PortfolioMainTreeContributor.shouldRefreshOnDataChange`, which reacts only to `Cashaccount` today, also
  accepts `Portfolio`.
- **Types:** `PpAnalysisResult`, `PpImportMapping` and `PpImportReport` are TypeScript interfaces registered in
  `src/report-response.ratchet.spec.ts`. A new help id goes into `AppHelpIds`.
- **Texts:** keys in `grafioschtrader-common/src/main/resources/message/messages.properties` and
  `messages_de.properties`, among them `IMPORT_PORTFOLIO_PERFORMANCE` and the error keys
  `gt.ppimport.xml.not.supported`, `gt.ppimport.unknown.format`, `gt.ppimport.wrong.password`,
  `gt.ppimport.dividend.no.securityaccount`, `gt.ppimport.currencypair.no.rate`.

## 9. What the analysis reports

Errors (the import is not offered):

- bookings before 2000-01-03, purchases, sales and dividends on 1 January, 25 December or after the last day of
  `trading_days_plus`, bookings on or before the effective `closedUntil` (§6.8);
- exchange rates deviating by 8 % or more from GT's close, currency pairs without a last price (§6.9);
- bookings with zero units or zero quotation (§6.2), dividends without securities account or holding (§6.4);
- cash transfers whose amounts do not reproduce (§6.5);
- missing choices: unresolved securities, undecided splits, bonds without bond handling, securities accounts without
  trading platform plan;
- limit shortfalls (§3.5).

Warnings:

- accounts whose balance becomes negative (overdraft is allowed on them, §3.3);
- portfolios with several cash accounts in one currency without `connectIdSecurityaccount` choice (§3.3);
- bookings before the first GT history quote, outside the active period, open positions after `activeToDate` (§5.3);
- PP split events without a GT split (§5.4);
- currency pairs without a close on a booking's day (§6.9) and the currency pairs that will be created;
- minor-unit currencies converted (§2.3);
- standalone taxes booked as fees, interest, fees and taxes whose security reference is lost (§6.3), deliveries and
  securities transfers booked with deposits and withdrawals (§6.5, §6.6);
- content that is not imported (decision 12), with counts; retired accounts without bookings (§3.3);
- a file version above the tested one, an empty booking list (§2.3).

## 10. Tests

### 10.1 Files from the PP project

Two sets of files of the PP repository serve as fixtures. They live in
`grafioschtrader-server/src/test/resources/testdata/portfolioperformance/pp/`, unmodified or only re-saved by PP,
together with PP's `LICENSE` (Eclipse Public License 1.0) and a `SOURCE.md` that names the upstream path and commit
(`b58ecc6f500a250f5c66ccbce44fcefa0993d534` at the time of writing). Nothing outside this folder is taken from PP.

- **File versions** (`name.abuchen.portfolio.tests/src/fileversions/`): `client52`, `client53` and `client69`, each as
  `.xml`, `.binary.portfolio` and `.binary+pwd.portfolio` (password `123456`, from PP's
  `ReadingHistoricClientFilesTest`), plus `client52.xml+pwd.portfolio` and `client53.xml+pwd.portfolio`. They are tiny
  (one security, one dividend in `client69`), but they cover the containers and file versions: `PpFileReaderTest`
  reads every binary variant, decrypts the encrypted ones, rejects the XML ones (plain and encrypted) and confirms the
  format details of §2.4 that concern the signature and the encryption.
- **Demo portfolio** (`name.abuchen.portfolio.ui/.../ui/parts/kommer.xml`, the sample PP offers on its welcome page):
  18 purchases, 81 dividends, 5 deposits, 4 inbound and 3 outbound deliveries, one `STOCK_SPLIT` event, prices, EUR,
  USD and GBP, ETFs, shares, Bitcoin without ISIN and three indices. The raw file is XML whose names contain message
  placeholders that PP resolves only when it opens the sample from the welcome page. It is therefore opened there and
  saved by PP as `kommer.binary.portfolio` and `kommer.binary+pwd.portfolio`; `SOURCE.md` records the PP version used.
  `PpImportResourceTest` imports it end to end: deliveries (§6.5), the split finding (§5.4), foreign currencies
  (§6.2), the hint without ISIN (§5.1), and the refusal of the indices as non-investable (§4) when the user maps them.
  Its `expected-kommer.json` is written from the result after each value has been checked by hand against PP.

The PP files `Issue4446FIFOTransferWithSameDayPurchase.xml`, `Issue672CapitalGainsIfSecurityIsTransferred.xml` and
`IssueCurrencyGainsRoundingError.xml` (`name.abuchen.portfolio.tests/src/issues/`) model the securities transfer on a
day with a purchase and the rounding of currency gains. They are re-saved as binary files in the same folder and
extend `PpImportPlannerTest` (§6.6, §6.2).

### 10.2 Own fixture

None of the PP files contains a cash transfer between two currencies, a standalone tax, a fee refund, an interest
charge, a minor-unit currency or a bond in percent. These come from an own fixture in
`grafioschtrader-server/src/test/resources/testdata/portfolioperformance/`, created in PP from an invented portfolio
with:

- two accounts in different currencies and two accounts in the same currency within one component, two portfolios;
- purchases and sales in a foreign currency with fees and taxes, a fee in a third currency;
- a split recorded once with adjusted and once with original units;
- a dividend with withholding tax and an ex-date before the payment date;
- an interest charge, a fee refund, a standalone tax;
- a cash transfer between two currencies, an inbound delivery;
- a securities transfer on a day with a purchase of the same security;
- an instrument in `GBX`, a bond recorded with nominal value and percentage price;
- a booking on 1 January and one before 2000-01-03;
- a retired account and a watchlist.

The same portfolio is saved three times: plain binary, binary in ZIP, and encrypted with AES-256 and a password
documented in the test. `expected.json` beside them holds the expected GT result: units per security and securities
account as GT stores them, and balance per account with the signs of §6.2. PP's statement of assets serves as a second
control only where the unit basis is the same; after a split PP shows adjusted units and GT the booked ones.

### 10.3 Test classes

- `PpFileReaderTest` — the three containers of the own fixture and the file versions of §10.1, a wrong password, an
  XML file, an oversized ZIP entry.
- `PpModelConverterTest` — scaling, minor-unit currencies, grouping of linked records, dates.
- `PpSplitDetectorTest` — `F = 2` with original and with adjusted units against an adjusted GT close, overlapping bands,
  a missing close.
- `PpImportPlannerTest` — worked examples computed by hand from the fixture: purchase and sale with fee and tax in the
  same and in a foreign currency, a dividend with ex-date before the payment date and with zero PP shares, a securities
  transfer at cost checked against `RealizedGainCalculator`, a standalone tax, a fee refund, a day with deposit and
  withdrawal in planner order, the dividend resolution of §6.4, the negative-balance detection.
- `PpImportResourceTest` (test database, inside the numbered suite after the securities of the fixture exist) — the dry
  run leaves no tenant row behind, only the currency pairs of §6.9; the import produces `expected.json`;
  `scripts/check-hold-tables.mjs` reports no difference for the tenant; the booking on 1 January and the one before
  2000-01-03 are analysis errors and nothing is written; a second import of the same file creates the portfolios a
  second time.
- Playwright spec `510-portfolio-performance-import.spec.ts` for upload, mapping, dry run and import. It cleans up at
  its start and in its teardown through REST, in reverse order: transfers and other bookings, then cash and securities
  accounts, then portfolios (and in stage 3 watchlists), because GT does not delete a portfolio that still has accounts.

## 11. Stages

| Stage | Content | Size |
|-------|---------|------|
| 1 | `.proto` and code generation, `PpFileReader`, `PpModelConverter`, `PpSplitDetector`, `/analyze`, upload dialog and a read-only analysis view; the PP files of §10.1 in place and the format details of §2.4 confirmed against them | about 1 week |
| 2 | Mapping view, security dialog prefill, `PpImportPlanner`, `PpImportService`, `/dryrun`, `/import`, report; tests of §10 | about 3 weeks |
| 3 | Watchlists and prices, see below | about 3–4 days |

### 11.1 Stage 1

Stage 1 reads a file and reports what an import would do. It writes nothing to the database, creates no currency
pair and offers no import.

**Build.** `protobuf-java` and `io.github.ascopes:protobuf-maven-plugin` in `grafioschtrader-server`. The generated
sources stay under `target/generated-sources`, outside Spotless. The backend build must still end with zero compiler
warnings under `<showDeprecation>`. The plugin downloads a platform-specific `protoc` from Maven Central; the Docker,
ARM64 and offline builds are checked for it.

**Backend.**

- GT's `.proto` (decision 13), `PpFileReader` (§2.1, §2.2), `PpModelConverter` (§2.3, §2.4) and `PpSplitDetector`
  (§5.4).
- `PortfolioPerformanceImportResource` with `/analyze` only (§4), and a `PpAnalysisService` that builds
  `PpAnalysisResult`. Stage 1 fills the parts that need no mapping: format and version, `baseCurrency`, counts per PP
  booking type with the GT booking type, the proposed portfolios of §3.1 with their accounts and securities accounts,
  per account the end balance with the signs of §6.2 and the negative-balance flag, per security the candidates of
  §5.1 and the split finding of §5.4, the currency pairs that are missing (listed, not created), the content that is
  not imported, the limit shortfalls of §3.5, and every error and warning of §9 that does not depend on a choice of
  the user. The database is only read.
- Not in stage 1: `PpImportMapping`, the option lists of the mapping, `PpImportPlanner`, `PpImportService`, `/dryrun`,
  `/import`, `PpImportReport`, the creation of currency pairs (§6.9) and the checks that need a mapped security (bond
  factor of §6.7, exchange-rate deviation of §6.9, active period and first quote of §5.3). The date rules of §6.8 need
  no mapping and are checked in stage 1.
- NLS keys of §8 that stage 1 uses, in `messages.properties` and `messages_de.properties` of `grafioschtrader-common`.

**Frontend.**

- The menu entry, the upload dialog and the state service of §8.
- A read-only analysis view (lazy route, folder `ppimport`): a parent component with the summary and child tables on
  `TableConfigBase` for the proposed portfolios with their accounts, the securities with candidates and split finding,
  and the errors and warnings. No editable table and no action that saves.
- `PpAnalysisResult` as TypeScript interfaces, registered in `src/report-response.ratchet.spec.ts`, and the help id in
  `AppHelpIds`.

**Fixtures and tests.**

- The PP file versions of §10.1 (`client52`, `client53`, `client69`) are taken from the pinned PP commit into
  `testdata/portfolioperformance/pp/`, with PP's `LICENSE` and `SOURCE.md`.
- The own fixture (§10.2) and the binary files of the demo portfolio and of the three issue files (§10.1) are saved
  by hand in PP and added to the folders of §10 when they exist. Tests that need them are written once they are in
  place; stage 1 does not wait for them.
- `PpFileReaderTest`, `PpModelConverterTest` and `PpSplitDetectorTest` (§10.3), as far as the available files allow.
  The format details of §2.4 that the PP file versions confirm (signature, encryption, file versions) are confirmed in
  stage 1; the others (record layout of a purchase and of the transfers, cash transfer between two currencies, time
  of `date`) stay open until the own fixture exists.
- No change to the numbered `ResourceTestSuite_*` and no Playwright spec in stage 1.

**Delivery rules.**

- Work on `master` without a branch; commit, do not push. Commit only the files of the stage, with explicit paths
  (`git commit -- <paths>`): the working tree may hold unrelated uncommitted changes.
- Do not run Spotless in the backend, neither bare nor limited to modules; most backend sources are not yet
  formatted and a run rewrites hundreds of files. Keep lines at 120 characters by hand. In the frontend, format only
  the changed files with `npx prettier --write <files>`.
- Checks: `cd backend && mvn clean install -DskipTests` without `[WARNING]` compiler lines, the new unit tests,
  `cd frontend && npm test`, `npx tsc -p tsconfig.spec.json --noEmit` and the builds of both hosts. The e2e roundtrip
  and the numbered resource suites are not run. A backend started for a manual check runs with the `e2e` profile
  after its target database has been verified through `/api/gtinfo`.

**Completion.** When stage 1 is committed, this specification is updated as the `specification` skill prescribes for
staged delivery: the code baseline is refreshed, the stage 1 row and this section are removed, the format details of
§2.4 confirmed in stage 1 are stated as facts and the open ones remain, and every reference to a class that now exists
is checked against its actual name and package. The user manual is not changed before stage 2, because stage 1 imports
nothing.

### 11.2 Stage 3

**Watchlists.** One new `Watchlist` per PP watchlist, created with an empty `securitycurrencyList` (a newly
constructed watchlist has `null` there), name rules of §3.2, members restricted to mapped securities and deduplicated
when two PP securities map to the same GT security (primary key `(id_watchlist, id_securitycurrency)`). Members are
added with `WatchlistJpaRepositoryImpl.addSecuritycurrenciesToWatchlist`, which checks `KEY_WATCHLIST_LENGTH` and
`KEY_SECURITIES_CURRENCIES`; the analysis checks them beforehand together with `KEY_WATCHLIST`. The watchlist tree
contributor reloads its watchlists on `ProcessedAction.CREATED`.

**Prices.** PP prices are written for a mapped security only when it has no history connector, is not a
derived instrument (`Security.isDerivedInstrument()`), its stock exchange is not `isNoMarketValue()`, and the user may
edit its history (`UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete`, the check of
`HistoryquoteJpaRepositoryImpl.getUserAndCheckSecurityAccess`). Other securities are listed as skipped in analysis and
report. A price is written only for a day in the security's active period without a GT quote, not on a weekend, before
today and with `close > 0`, with `HistoryquoteCreateType.MANUAL_IMPORTED`. PP prices are as traded; GT's are
split-adjusted, so `close = PP close / F(day)`. Each security counts once against the daily limit of `Security`, as an
upload through `HistoryquoteImport` does.

## 12. Limitations visible to the user

These go into the gt-user-manual when the feature ships:

- Only binary PP files are read; an XML file must first be saved in PP as a binary file.
- Investment plans, taxonomies, dashboards and PP settings are not imported. The WKN is not stored.
- Bookings before 2000-01-03, purchases, sales and dividends on 1 January or 25 December, and bookings within the
  tenant's closed period are not imported; the analysis lists them.
- An exchange rate deviating by 8 % or more from GT's rate of that day is not imported.
- Standalone taxes appear as fees and are missing from GT's tax reports.
- Deliveries and securities transfers increase deposits and withdrawals by their value. A securities transfer moves the
  units at cost basis; the holding period in the target starts at the transfer date, and it is not a GT securities
  transfer that can be reversed as one.
- Bonds quoted in percent need the confirmation that the units are divided by 100; accrued interest stays in the price.
- `GBX`, `GBp`, `ZAX` and `ZAc` are converted into the major currency.
- Securities must exist in GT or be created during the mapping; PP's own price feeds are not taken over. A split
  recorded in PP must also exist on the GT security.
- New portfolios have no withholding tax assignment (`taxWithholding`). Several cash accounts of one currency need the
  assignment to a securities account, otherwise the report attaches the securities result to the first of them.
- Each import creates new portfolios; importing the same file twice creates the portfolios twice.
