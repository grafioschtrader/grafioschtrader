# Import from Portfolio Performance — Specification

**Code baseline:** backend 0.40.7.1, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`.

A user who keeps a portfolio in the desktop application Portfolio Performance (PP,
github.com/portfolio-performance/portfolio) uploads its `.portfolio` file and receives the same accounts, securities
accounts and bookings in GT. The import creates new portfolios in the user's tenant. It replays every booking through
the validating save path of `TransactionJpaRepositoryImpl`, so the result is indistinguishable from bookings entered
by hand.

The work is split into three stages (§11). Stage 1 reads and analyses a file without writing anything. Stage 2
imports the structure and the bookings. Stage 3 adds watchlists and the prices of securities without a history
connector.

## 1. Decisions

| # | Decision | Choice |
|---|----------|--------|
| 1 | File formats | Binary PP files only: protobuf with the `PPPBV1` signature, the same inside a ZIP container, and the password-encrypted format with protobuf content. A file in XML form is rejected with the advice to save it in PP as a binary file ("Save as" → binary format). The XML form with relative XPath references cannot be read without XStream and PP's class model. |
| 2 | Target | The import creates **new** portfolios, cash accounts and securities accounts in the user's tenant. It never writes into an existing portfolio or account and never changes shared data except by creating missing currency pairs (§6.6). |
| 3 | Workflow | Stateless: **analyse** (no writes) → the user completes the mapping in the browser → **dry run** (the full import in a database transaction that is rolled back) → **import** (the same code, committed as one database transaction). Each step uploads the file again. |
| 4 | Persisted state | None. No new table and no stored file. The decrypted content and the password live only in memory for the duration of one request. |
| 5 | Securities | The importer never creates a security. Each PP security that a booking references is mapped to an existing GT security, or the user creates it through the existing security dialog, prefilled from PP and supported by the security lookup (§5.2). |
| 6 | Splits | GT stores the units of a booking as booked and applies `securitysplit` at read time. PP lets the user rewrite historical units when recording a split. The analysis detects per security which of the two the file contains (§5.4), and the user confirms it. |
| 7 | Standalone taxes | `TAX` becomes `FEE` with a positive amount, `TAX_REFUND` becomes `FEE` with a negative amount (a credit). The note starts with `PP TAX` / `PP TAX_REFUND`. GT has no standalone tax booking, so these amounts do not appear in GT's tax reports. |
| 8 | Deliveries | `INBOUND_DELIVERY` becomes an `ACCUMULATE` preceded by a `DEPOSIT` of the same cash amount into the same cash account; `OUTBOUND_DELIVERY` becomes a `REDUCE` followed by a `WITHDRAWAL`. The cash balance is unchanged, the deposits and withdrawals of the portfolio contain the delivery value. |
| 9 | Securities transfer | `SECURITY_TRANSFER` is booked through `SecurityActionService.createTransfer`, so it is a reversible GT securities transfer at GT's closing price of the transfer date, with the four transactions GT creates for it. The transfer value PP recorded is not used. |
| 10 | Not imported | Investment plans, taxonomies, dashboards, settings, bookmarks, attributes and PP's exchange-rate series. The analysis lists what the file contains of them. |
| 11 | Reader source | GT owns its `.proto` file, which declares only the messages and fields the importer reads, with the field numbers of PP's format. PP's `client.proto` (Eclipse Public License 1.0) is not copied into GT (Apache License 2.0). Unknown fields are skipped by protobuf, so additions in newer PP versions do not break the reader. |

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
`PBKDF2WithHmacSHA1`, 65,536 iterations and the fixed 16-byte salt from PP's `ClientFactory`, from the password the
user enters in the upload dialog. The cipher is `AES/CBC/PKCS5Padding`. The decrypted payload starts with a 4-byte
content type (1 = XML, 2 = protobuf) and a 4-byte version, followed by a ZIP stream with the entry `data`. Content
type 1 is rejected like any XML file. A padding failure means a wrong password and yields
`gt.ppimport.wrong.password`; it is not counted as a failed login.

The password travels in the multipart request (`password` part, never a URL parameter), is never logged and is
cleared from the byte array after the key derivation.

### 2.3 Values

`PpModelConverter` turns the parsed `PClient` into immutable records (`PpClientData`) with GT units:

| PP field | Scale | GT value |
|----------|-------|----------|
| `amount`, unit `amount`, unit `fxAmount` | long × 10⁻² (`Values.Amount`) | `double` money |
| `shares` | long × 10⁻⁸ (`Values.Share`) | `double` units |
| price `close`, `high`, `low` | long × 10⁻⁸ (`Values.Quote`) | `double` quotation |
| `fxRateToBase` (`PDecimalValue`: scale, precision, bytes) | unscaled big-endian integer × 10⁻ˢᶜᵃˡᵉ | `double`, converted inside the converter, no `BigDecimal` beyond it |
| `date` (`google.protobuf.Timestamp`) | seconds since epoch | `LocalDateTime` read in UTC; GT's `transaction_time` is a wall-clock time |
| `exDate` (`PLocalDateTime`) | epoch day + second of day | `LocalDate` |
| security event `date`, price `date` | epoch day | `LocalDate` |

`PClient.version` is reported in the analysis. A version above the highest one covered by the test fixtures (§10)
produces a warning, not a rejection.

### 2.4 Fields the reader uses

- `PClient`: `version`, `baseCurrency`, `securities`, `accounts`, `portfolios`, `transactions`, `watchlists`, and the
  sizes of `plans`, `taxonomies`, `dashboards` for the analysis.
- `PSecurity`: `uuid`, `name`, `currencyCode`, `isin`, `wkn`, `tickerSymbol`, `isRetired`, `prices`, `events`, `feed`.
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
`TAX_REFUND`, `FEE`, `FEE_REFUND`. A purchase or sale carries `portfolio` and `account`; its two sides are linked by
`otherUuid`. The converter groups linked records into one `PpBooking`, so a purchase is processed once whether the file
holds it as one record with both references or as two linked records. `CASH_TRANSFER` uses `otherAccount`,
`SECURITY_TRANSFER` uses `otherPortfolio`, and both are grouped the same way.

Stage 1 confirms three format details against the fixture files of §10 before the converter is finished: the record
layout of a purchase (one or two records), whether the `data` entry of an encrypted file carries the `PPPBV1`
signature (the reader strips it when present), and that `date` holds the wall-clock time as UTC.

## 3. Structure mapping

### 3.1 Portfolios

GT requires the cash account of a security booking to belong to the portfolio of its securities account: the security
transaction dialog offers only `portfolio.cashaccountList` of the selected securities account
(`transaction-security-edit.component.ts`). PP has no such rule. The analysis therefore builds an undirected graph whose
nodes are PP accounts and PP portfolios, with an edge for each `referenceAccount` and for each booking that names both a
portfolio and an account (purchase, sale, and the dividend resolution of §6.4). Each connected component becomes one
proposed GT portfolio. Cash and securities transfers do not create edges: GT books them across portfolios.

The user may rename a proposed portfolio and merge components. Splitting a component is not offered, because it would
break the rule above. Per portfolio the user chooses the currency (default: the currency held by most of its accounts,
else `PClient.baseCurrency`) and the cost basis method (`Portfolio.costBasisMethod`).

### 3.2 Cash accounts

Each PP account becomes a `Cashaccount` with name, currency and note, saved through
`CashaccountJpaRepositoryImpl.saveOnlyAttributes`. A name that already exists in the tenant gets the suffix ` (PP)`.

`borrowingRate` stays `null` (no overdraft) unless the balance the planner (§6.1) computes for the account becomes
negative on any date; then it is set to `0.0` and the analysis says so. Without this, `checkOverdraftAllowed` would
reject PP histories that are briefly overdrawn.

A retired PP account (`isRetired`) receives `activeToDate` = the date of its last booking. It is set after all
bookings are saved, because `checkTransactionDateAgainstActiveToDate` rejects bookings after that date.

### 3.3 Securities accounts

Each PP portfolio becomes a `Securityaccount` in the GT portfolio of its component. `Securityaccount.tradingPlatformPlan`
is mandatory; the user chooses one per securities account from the existing plans. Retired portfolios are handled as in
§3.2.

### 3.4 Limits

The analysis compares the rows the import would create with the limits resolved by `EntityLimitService` for
`LimitKeyConfig.KEY_PORTFOLIO`, `KEY_CASH_ACCOUNT`, `KEY_SECURITY_ACCOUNT`, `KEY_TRANSACTION` and (stage 3)
`KEY_WATCHLIST`. It reports a shortfall per key. The import calls
`TransactionJpaRepositoryImpl.throwWhenTransactionLimitReached(idTenant, rows)` with the planned number of GT
transactions before the first write. No new entity is introduced, so no `ExportDefinition` and no new limit key are
needed.

## 4. Endpoints

`PortfolioPerformanceImportResource` in `grafioschtrader.rest`, mapped to a new constant `RequestGTMappings.PPIMPORT_MAP`
(`RequestMappings.API + "ppimport"`, beside `SECURITYLOOKUP_MAP`). The services of §5–§7 live in a new package
`grafioschtrader.ppimport` of `grafioschtrader-server`. All three take `multipart/form-data` with the parts `file`, `password` (optional) and, for the last
two, `mapping` (JSON of `PpImportMapping`).

| Method | Path | Result | Writes |
|--------|------|--------|--------|
| POST | `/analyze` | `PpAnalysisResult` | nothing |
| POST | `/dryrun` | `PpImportReport` | currency pairs only (§6.6); everything else rolled back |
| POST | `/import` | `PpImportReport` | everything, one transaction |

DTOs live in `grafioschtrader-common/.../grafioschtrader/dto/` with `@Schema` descriptions:

- `PpAnalysisResult`: format and version, `baseCurrency`, counts per PP booking type with the GT booking type it maps
  to, proposed portfolios with their accounts and securities accounts, per account the computed end balance and the
  negative-balance flag, per security the match candidates (§5.1) and the split finding (§5.4), warnings (§9), the
  content that will not be imported (decision 10), and the limit shortfalls (§3.4).
- `PpImportMapping`: per proposed portfolio its name, currency, cost basis method and an optional merge target; per
  PP portfolio the `idTradingPlatformPlan` and, when it has no reference account, the PP account that delivers its
  deliveries (§6.3); per PP security the `idSecuritycurrency` and the split handling `ORIGINAL` / `ADJUSTED`.
- `PpImportReport`: per booking the PP uuid, date, PP type, security name, the GT booking type(s), status and, on
  failure, the translated message of the `DataViolationException`; for an import the created portfolio ids.

The resource validates the mapping against the analysis it recomputes from the uploaded file: every referenced security
must be resolved, every securities account must have a trading platform plan, and every security id must exist and be
visible to the user. A security whose asset class is a margin instrument (`Security.isMarginInstrument()`) is refused,
because PP has no such bookings.

## 5. Securities

### 5.1 Matching

Only PP securities referenced by a booking are mapped (stage 3 adds watchlist members). Candidates, in this order:

1. `SecurityJpaRepository.findByIsinAndCurrency(isin, currencyCode)` — proposed automatically when exactly one row is
   found.
2. `SecurityJpaRepository.findByIsin(isin)` in another currency — shown as a hint only. GT computes amounts in the
   security currency, so a listing in another currency cannot replace the PP security.
3. No ISIN — no proposal; the user searches by name or ticker in the existing instrument search dialog.

### 5.2 Creating a missing security

The mapping view opens the existing security edit dialog with ISIN, currency, name and ticker taken from PP. The user
chooses stock exchange and asset class; `SecurityLookupService.lookup(isin, currency, mic, ticker, idAssetClass, …)`
proposes the data and the connectors as for any new security. The security is saved through the normal dialog and its
validation, and the mapping refers to its new id. Nothing in the import path creates a security.

### 5.3 First quote

A booking dated before the first history quote of its GT security is not rejected by GT, but the holding has no value
until that date. The analysis lists such securities as a warning.

### 5.4 Split detection

`Securitysplit.calcSplitFatorForFromDate(splits, date)` gives for a booking the factor `F` by which GT multiplies its
units because of later splits. History quotes in GT are split-adjusted. `PpSplitDetector` evaluates every PP booking
with shares of a security that has GT splits after the booking date:

```
p = gross value in security currency / PP shares      (implied price of the booking)
c = GT close of the booking date (or the last earlier one)
r = p / c
r within ±15 % of F  → PP shares are the booked units      (ORIGINAL)
r within ±15 % of 1  → PP shares are split-adjusted        (ADJUSTED)
otherwise, or 0.87 ≤ F ≤ 1.15 → undecided
```

The finding per security is the verdict of the majority of decided bookings, with the counts of each verdict and the
undecided ones. When no booking is decided, the proposal is `ADJUSTED` if PP holds a `STOCK_SPLIT` event after the
booking, otherwise `ORIGINAL`. The user confirms or changes the proposal per security.

With `ADJUSTED` the planner books `units = PP shares / F` and derives the quotation from those units, for purchases,
sales, deliveries, transfers and dividends.

A PP `STOCK_SPLIT` event without a GT split on the same date is a warning: the holding in GT will be wrong until the
split is recorded on the GT security, which is shared data maintained outside the import. The analysis is run again
afterwards.

## 6. Bookings

### 6.1 Planner

`PpImportPlanner.plan(PpClientData, PpImportMapping, gtContext)` is a pure function that returns the ordered list of
`PpPlannedBooking` (GT transactions with references to the accounts to create). It is unit-tested without a database.
It also computes the running balance per account (for §3.2) and the running holding per securities account and
security (for §6.4).

Order: by `transaction_time`, and within the same time by this priority, so that a booking finds the cash and units it
needs: `DEPOSIT`, incoming side of a cash transfer, `INBOUND_DELIVERY`, `PURCHASE`, `DIVIDEND`, `INTEREST`, `SALE`,
`OUTBOUND_DELIVERY`, securities transfer, fees and taxes, `INTEREST_CHARGE`, outgoing side of a cash transfer, `REMOVAL`.

### 6.2 Mapping per booking type

Notation: `S` = security currency, `A` = cash account currency, `units` = PP shares after §5.4. `grossS` = gross value
in `S`: the `fxAmount` of the `GROSS_VALUE` unit when present, otherwise the booking amount net of fees and taxes when
`S` = `A`. `feeS` / `taxS` = the sum of the `FEE` / `TAX` units in `S` (their `fxAmount`, otherwise `amount / rate`).
`rate` = `grossA / grossS`, set as `currencyExRate` only when `S` ≠ `A`, with `idCurrencypair` from §6.6.

| PP | GT | Rule |
|----|----|------|
| `PURCHASE` | `ACCUMULATE` | `quotation = grossS / units`, `transactionCost = feeS`, `taxCost = taxS`, `cashaccountAmount = −amount` |
| `SALE` | `REDUCE` | same, `cashaccountAmount = +amount` |
| `DIVIDEND` | `DIVIDEND` | `quotation = grossS / units`, `taxCost`, `transactionCost`, `exDate` from PP; securities account from §6.4; with PP shares 0 the units are the holding of §6.1 on that date |
| `INTEREST` | `INTEREST_CASHACCOUNT` | positive amount, `TAX` units → `taxCost` |
| `INTEREST_CHARGE` | `INTEREST_CASHACCOUNT` | negative amount (sign is preserved for this type) |
| `DEPOSIT` / `REMOVAL` | `DEPOSIT` / `WITHDRAWAL` | amount |
| `FEE` | `FEE` | positive amount (`processAndSaveTransaction` negates a fee unconditionally) |
| `FEE_REFUND` | `FEE` | negative amount, which credits the account |
| `TAX` / `TAX_REFUND` | `FEE` | as `FEE` / `FEE_REFUND`, note prefix `PP TAX` / `PP TAX_REFUND` (decision 7) |
| `CASH_TRANSFER` | `CashAccountTransfer` | withdrawal and deposit amounts from the two sides, each in its account currency; saved with `updateCreateCashaccountTransfer`; across portfolios allowed |
| `SECURITY_TRANSFER` | `SecurityTransfer` | `SecurityActionService.createTransfer` with source and target securities account, security, date and units (decision 9) |
| `INBOUND_DELIVERY` | `DEPOSIT` + `ACCUMULATE` | §6.3 |
| `OUTBOUND_DELIVERY` | `REDUCE` + `WITHDRAWAL` | §6.3 |

The PP note is copied into `Transaction.note`, behind any prefix, cut to `BaseConstants.FID_MAX_LETTERS`. Every
security booking gets `acceptableRoundingStep` = one minor unit of `A`, because PP stores amounts in whole cents while
GT recomputes `cashaccountAmount` from units, quotation, costs and rate in `Transaction.validateCashaccountAmount`. A
larger difference fails the booking.

### 6.3 Deliveries

A delivery has no account in PP. Its cash account is the mapped reference account of the PP portfolio, or the account
the user chose for that portfolio in the mapping. The security booking is computed as for a purchase or sale with the
delivery value as `grossS` and the delivery's fee and tax units. The `DEPOSIT` before an `ACCUMULATE` (or the
`WITHDRAWAL` after a `REDUCE`) carries exactly the `cashaccountAmount` of the security booking, at the same time, with
the note `PP INBOUND_DELIVERY` / `PP OUTBOUND_DELIVERY` on both.

### 6.4 Securities account of a dividend

A PP dividend names only the account. The planner looks at the securities accounts of the GT portfolio of that cash
account and takes the one that holds the security on the dividend date (§6.1). With several, it takes the largest
holding. With none, it takes the securities account of the PP portfolio whose reference account is the dividend's
account. Otherwise the booking fails with `gt.ppimport.dividend.no.securityaccount`.

### 6.5 Save paths

Security bookings and single cash bookings go through `TransactionJpaRepositoryImpl.saveOnlyAttributesFormImport`,
cash transfers through `updateCreateCashaccountTransfer`, securities transfers through
`SecurityActionService.createTransfer`. No booking is written with `transactionJpaRepository.save`, so every hold
table is maintained by the existing code and no rebuild has to be scheduled.

### 6.6 Currency pairs

Every pair `S`/`A` and every pair of the two currencies of a cash transfer that does not exist yet is created with
`CurrencypairJpaRepositoryImpl.findOrCreateCurrencypairByFromAndToCurrency(from, to, true)` in a separate committed
step at the start of the dry run, before the rolled-back transaction. Currency pairs are shared data; when the user
abandons the import they stay, like pairs created by any other booking.

## 7. Dry run and import

`PpImportService.execute(content, password, mapping, boolean dryRun)` runs inside a `TransactionTemplate`. It locks
the tenant with `TenantJpaRepository.lockMonitoringTenant`, creates portfolios, accounts and securities accounts, saves
the planned bookings in planner order, then sets the `activeToDate` of retired accounts.

- **Dry run:** the transaction is marked rollback-only at the end. A `DataViolationException` of a booking is recorded
  in the report and the booking is skipped; later bookings that fail because of it are marked as consequential. The
  dry run stops at 200 errors and stops at once on an exception raised by the database during a flush, because the
  persistence context is unusable afterwards.
- **Import:** the first failing booking rolls back everything and its message is returned. The frontend offers the
  import only after a dry run without errors on the same file and mapping.

Before stage 2 is delivered, every method reached from the save paths of §6.5 is checked for `REQUIRES_NEW` and
asynchronous work that could commit or read data of the rolled-back transaction. `catchUpSecurityCurrencypairHisotry`
of `SecurityJpaRepositoryImpl` / `CurrencypairJpaRepositoryImpl` runs in `REQUIRES_NEW`; it writes only shared history
quotes, which are harmless when the dry run is rolled back.

The import of a file with 5,000 bookings is measured on the test database. When it does not finish within the request
timeout of the reverse proxy, the import moves into a task with progress, and the request returns at once.

## 8. Frontend

- **Entry:** a context menu entry `IMPORT_PORTFOLIO_PERFORMANCE…` on the `PortfolioRoot` node of
  `portfolio-main-tree.contributor.ts`, next to `CREATE|PORTFOLIO`, shown only when the portfolio limit is not reached.
- **Upload:** a dialog on `<signal-dynamic-form>` with the file and an optional password field. It calls `/analyze` and
  opens the mapping view. The `File` object stays in the browser and is sent again for the dry run and the import.
- **Mapping view** (lazy route, module `ppimport`): a parent component with the form for portfolio names, currencies
  and cost basis methods, and separate child table components (`TableEditConfigBase`) for the securities accounts
  (trading platform plan, delivery account), the securities (candidate, "create security", split handling with the
  detector's counts), and the warnings. Each table binds `[contextMenuAppendTo]="'body'"`. All proposals come from
  `PpAnalysisResult`; the frontend holds only the user's choices.
- **Report:** a table component for `PpImportReport`; after a successful import the tree is refreshed.
- **Texts:** keys in `grafioschtrader-common/src/main/resources/message/messages.properties` and
  `messages_de.properties`, among them the error keys `gt.ppimport.xml.not.supported`, `gt.ppimport.unknown.format`,
  `gt.ppimport.wrong.password`, `gt.ppimport.dividend.no.securityaccount`.

## 9. Warnings the analysis reports

- Accounts whose balance becomes negative (overdraft is allowed on them, §3.2).
- Securities with bookings before their first GT history quote (§5.3).
- PP split events without a GT split, and undecided split findings (§5.4).
- Securities whose GT asset class is a bond: PP has no accrued interest, so it stays inside the quotation.
- Standalone taxes booked as fees (decision 7), deliveries booked with a deposit or withdrawal (decision 8), securities
  transfers at GT's closing price (decision 9).
- Content that is not imported (decision 10), with counts.
- A file version above the tested one (§2.3).

## 10. Tests

Fixtures in `grafioschtrader-server/src/test/resources/testdata/portfolioperformance/`, created in PP from an invented
portfolio with: two accounts in different currencies, two portfolios, purchases and sales in a foreign currency with
fees and taxes, a split recorded once with adjusted and once with original units, a dividend with withholding tax, an
interest charge, a fee refund, a standalone tax, a cash transfer between currencies, a securities transfer, an inbound
delivery, a retired account and a watchlist. The same portfolio is saved three times: plain binary, binary in ZIP, and
encrypted with AES-256 and a password documented in the test. The expected end values (units per security and
securities account, balance per account) are written down from PP's statement of assets into an `expected.json` next
to them.

- `PpFileReaderTest` — the three containers, a wrong password, an XML file, an oversized ZIP entry.
- `PpModelConverterTest` — scaling, grouping of linked records, dates.
- `PpSplitDetectorTest` — `ORIGINAL`, `ADJUSTED` and undecided findings from constructed quotes and splits.
- `PpImportPlannerTest` — the GT values of each booking type against amounts computed by hand from the fixture,
  ordering at equal times, the dividend resolution of §6.4, the negative-balance detection.
- `PpImportResourceTest` (test database, inside the numbered suite after the securities of the fixture exist) — the dry
  run leaves no tenant row behind; the import produces the units and balances of `expected.json`;
  `scripts/check-hold-tables.mjs` reports no difference for the tenant afterwards.
- One Playwright spec for upload, mapping, dry run and import, self-cleaning by deleting the portfolios it created.

## 11. Stages

| Stage | Content | Size |
|-------|---------|------|
| 1 | `.proto` and code generation (`protobuf-java`, `io.github.ascopes:protobuf-maven-plugin` in `grafioschtrader-server`), `PpFileReader`, `PpModelConverter`, `PpSplitDetector`, `/analyze`, upload dialog and a read-only analysis view; the format details of §2.4 confirmed | about 1 week |
| 2 | Mapping view, `PpImportPlanner`, `PpImportService`, `/dryrun`, `/import`, report; tests of §10 | about 3 weeks |
| 3 | Watchlists through `WatchlistJpaRepositoryImpl.addSecuritycurrenciesToWatchlist` (one new watchlist per PP watchlist, members restricted to mapped securities); PP prices for mapped securities without a history connector, written with the rules of `HistoryquoteImport` (only dates without a GT quote, within the security's active period) | about 3–4 days |

## 12. Limitations visible to the user

These go into the gt-user-manual when the feature ships:

- Only binary PP files are read; an XML file must first be saved in PP as a binary file.
- Investment plans, taxonomies, dashboards and PP settings are not imported.
- Standalone taxes appear as fees and are missing from GT's tax reports.
- Deliveries increase deposits and withdrawals by the delivery value.
- Securities transfers are valued at GT's closing price of the transfer date.
- Securities must exist in GT or be created during the mapping; PP's own price feeds are not taken over.
- A split recorded in PP must also exist on the GT security.
- Each import creates new portfolios; importing the same file twice creates the portfolios twice.
