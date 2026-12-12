# Sector Classification and Portfolio Look-through

**Code baseline:** backend 0.40.7.1, highest Flyway script `V0_40_8__yahoo_cboe_bzx_code.sql`.

`Assetclass.subCategoryNLS` is a single free-text NLS string. Its `@Schema` description recommends a geographic
reading ("probably best suited for a geographical breakdown", `Assetclass.java:130`), and the user manual follows that
recommendation. The field can carry only one meaning at a time: an asset class labelled *Global Stocks* answers the
geographic question and loses the sector question. A *Global Stocks* holding may be a broad world-equity ETF or an
information-technology ETF, and no evaluation in GT can tell them apart. Nor can GT tell how much of a portfolio sits
in one company when that company is held directly and inside three ETFs.

The codebase already pays for the missing dimension. `grafioschtrader-common/.../gtnet/model/SubCategoryDetector.java`
and `SubCategoryScheme.java` (`REGIONAL | SECTOR | UNKNOWN`) exist because a GTNet import has to guess by keyword
matching whether a foreign instance used its sub-categories geographically or sectorally.

This specification adds two evaluations built on one data model:

- **Sector allocation** — the share of the portfolio in each economic sector, with funds split by their composition.
- **Look-through** (DE *Durchblick*) — the share of the portfolio in each company, direct and through funds, with the
  origin of every amount.

The central rule is **identity before classification**: a fund source answers *which security with which weight* is
held; GT's own equity classification answers *which sector that security belongs to*. The same company therefore gets
the same sector whether it is held directly or inside funds whose providers use different sector systems.

Three further rules carry the design:

- **Every amount is attributed exactly once.** The rows of every report sum to its stated denominator before rounding;
  a gap stays visible as a named residual row and is never closed by scaling.
- **Decision, observation and result are stored apart.** What a person or a rule decided (replication, proxy, issuer
  reference) exists before the first successful download; what a source answered last is kept per source and dataset;
  the published distribution is the result of both.
- **Private data stays private.** A tenant's private security, its manual decisions and its imported files never alter
  a global row and never trigger a network request.

---

## 1. Decisions

| # | Topic | Decision |
|---|-------|----------|
| 1 | Storage | Side tables (§5). Nothing on `security`: the row is globally shared and an ETF has no single sector. |
| 2 | Taxonomy | A Java enum `EconomicSector` with 11 sectors, the residuals `NON_EQUITY` and `UNCLASSIFIED`, and a macro group per sector derived by a method (§4). Names through NLS keys. No `sector` table, no GICS codes, definitions or hierarchy. |
| 3 | Identity | Every public equity GT classifies — a directly held security or a fund constituent — is one row in `equity_issue`, keyed by a validated ISIN and/or any number of listings (MIC + full symbol) in `equity_issue_listing`. It carries exactly one canonical sector (§6.2, §6.3). A private security is never an `equity_issue`. |
| 4 | Fund composition | Stored per fund as weights on `equity_issue` rows plus the non-equity and unidentified remainder (`fund_holding`, §5.6). The sector profile of a fund is computed from it. A provider's aggregated sector list is the fallback and is marked as such. |
| 5 | Numbers | Weights are `double` fractions of the **whole** instrument (`DOUBLE` columns), rounded only for display — `backend/CLAUDE.md`, *Numeric Types*. Single weights may be negative; they are never clipped. |
| 6 | Normalisation | Every answer states the reference of its weights (whole fund or equity sleeve) and whether the list is complete for that reference. Only a complete list whose sum lies within 0.99–1.01 is divided by its sum. A partial list keeps its weights; the gap stays `UNCLASSIFIED` (§6.4). |
| 7 | Replication and leverage | Two separate properties, stored as decisions in `security_sector_config` with their origin. The holdings of a `SYNTHETIC` fund are never used. Holdings of an `UNKNOWN` fund are published and marked *replication unconfirmed* until an administrator confirms. A fund with `leverageFactor ≠ 1` never publishes its own holdings or an aggregated list; it takes an unlevered physical proxy. `leverageFactor` multiplies the attribution in the reports, and a residual row closes the sum (§6.5, §7). |
| 8 | Provider strings | Mapped in `provider_value_map`, keyed by source, dataset and provider key, with the provider's taxonomy family. A small unmapped weight goes to `UNCLASSIFIED` and is listed for the administrator; only a structural change of a source blocks an answer. |
| 9 | Sources | Opt-in per installation in `gt.sector.sources` (§8), default `derived,yahoo`. Yahoo is the one source on by default, as it is in `gt.fundamental.sources`. Equity classification: manual → FinanceDatabase → Eulerpool profile → issuer constituent sector → Yahoo. Fund composition: issuer file → Eulerpool holdings → proxy; aggregated fallback Eulerpool sectors, Yahoo (§3.8). |
| 10 | Publication | The source order of §3.8 is the selection order. A decision table compares the selected answer with the published state (§6.6): dates, content hash, loss of company coverage. Network requests run outside the write transaction; publication re-checks identity, configuration and manual protection under a lock. A failed refresh keeps the last published state with its age. |
| 11 | Manual data | A manual distribution (`MANUAL`) and an imported holdings file (`HOLDINGS_FILE`) are never overwritten by a feed. A public direct equity has no distribution of its own: its manual sector is set on its `equity_issue` and reaches every listing and fund at once. Administrator for global securities; the owning tenant for its private securities (`Security.idTenantPrivate`). A reason is mandatory. No tenant-specific override of a global security. |
| 12 | Private securities | Classified only by `MANUAL`, `HOLDINGS_FILE`, `DERIVED` and `PROXY` to a security the owner can see. Names and sectors of a private holdings file stay on that fund's `fund_holding` rows; they never fill `equity_issue`. A global security never takes a private proxy (§6.7). |
| 13 | Reports | Sector group in the existing group-by table, keyed by a unique dominant bucket with `DIVERSIFIED` for funds without one; a sector allocation report with drill-down; a look-through report of companies with origin breakdown; a fund overlap matrix (§7). |
| 14 | Valuation | One valuation path for every report of this specification, whatever the cash option: the positions of `SecurityPositionSummaryReport` valued with the cutoff exchange-rate policy of `SecurityGroupByAssetclassWithCashReport`, cash accounts of the scope added once. *Include cash* changes only the cash row, the denominator and the figures derived from it (§7). |
| 15 | Margin instruments | CFD and Forex positions are not classified. Their account value enters once, without leverage, as the row *outside the classification*, so every total stays comparable with the group-by table (§7). |
| 16 | History | A report for a past `untilDate` uses the latest published classification and composition and says so in a translated field of the answer. No composition history is stored. |
| 17 | GTNet, export | Sector data is not exchanged over GTNet. Only what a person decided, and the files a tenant imported, travel with "export my data" (§5.11). |
| 18 | `subCategoryNLS` | Unchanged; it keeps its geographic meaning. |
| 19 | Feature switch | The deployment switch `gt.use.sector` (`FeatureTypeGT.SECTOR`), built like `gt.use.algo`, loads nothing visible and runs nothing while it is `false`; the schema exists either way (§8). |
| 20 | Migration | DDL and seed are appended to `V0_40_8__yahoo_cboe_bzx_code.sql`; the test database gets `V28__sector_classification.sql` (§5.12). |
| 21 | Delivery | Three stages in fourteen sequential steps, each committed on its own (§11). |

---

## 2. Reference implementations

### 2.1 Ghostfolio

Ghostfolio (github.com/ghostfolio/ghostfolio, read at commit `cea3a9e3`, 2026-11-27) shows sector, country and
top-holding allocations on its *Allocations* page. Its *X-Ray* page is a rule engine with the rule groups account
cluster risk, asset class cluster risk, currency cluster risk, economic market cluster risk (developed / emerging),
regional market cluster risk, emergency fund, fees and buying power (`apps/api/src/models/rules/`). No rule there reads
sectors; the regional rules read the country distribution from the same pipeline.

- **Model**: `SymbolProfile.sectors`, `.countries`, `.holdings` are JSON arrays of `{name, weight}` with `weight` as a
  fraction (`prisma/schema.prisma`); `SymbolProfileOverrides` holds a manual replacement. The vocabulary is the fixed
  list `SECTORS` in `libs/common/src/lib/config.ts` (Basic Materials, Communication Services, Consumer Cyclical,
  Consumer Defensive, Energy, Financial Services, Healthcare, Industrials, Other, Real Estate, Technology, Utilities);
  per-provider alias maps live in code and unknown strings become `Other` (`apps/api/src/helper/sector.helper.ts`).
- **Sources**: Yahoo `quoteSummary` (`summaryProfile.sector`, `topHoldings.sectorWeightings`, `topHoldings.holdings`);
  Trackinsight's unofficial `data-api/funds/{t}.json` and `/data-api/holdings/{t}.json`, discarded when
  `holdings.weight < 0.85`; Financial Modeling Prep (paid) `stable/etf/sector-weightings` and `stable/etf/holdings`;
  the paid Ghostfolio Premium API. The enhancers run in the order OpenFIGI → Trackinsight → Yahoo
  (`data-enhancer.module.ts`); an empty refresh keeps the stored list.
- **Trackinsight** answered `QQQ`, `SWDA` and `IE00B4L5Y983` on 2026-11-28 with HTTP 202 and an empty body, the
  response of a bot-protection gate. Self-hosted Ghostfolio therefore depends on Yahoo or a paid source.
- **Aggregation** happens in the browser (`allocations-page.component.ts`): each position adds `weight × value` per
  sector, a position without sectors goes to `UNKNOWN`, and the remainder of a distribution summing to less than 1
  appears in no slice.

### 2.2 Parqet

Parqet's *X-Ray* (help page "Parqet X-Ray: ETFs und Fonds in Einzelaktien aufschlüsseln", dated 2026-10-25; paid
plans only):

- splits every held fund into its holdings and adds them to directly held shares, so each company shows its total;
  clicking a company shows from which holdings it comes;
- lists the 100 largest companies individually and groups the rest into one line; the CSV export has all of them;
- refers the company shares to the total value **including cash**; the sector, industry, region and country views
  refer to **securities only**;
- shows a swap-based ETF with the composition of a physical ETF on the same index;
- shows a fund without data as a whole with a note, states the split percentage of a partly resolved fund, and leaves
  negative positions out;
- does not name its data source.

"X-Ray" is the product name of both competitors' pages. GT's view is called *Look-through* (DE *Durchblick*), the
generic term of fund analysis for resolving a fund into its holdings.

### 2.3 What GT takes over, and what it does differently

| Reference | GT |
|---|---|
| weighted distribution per instrument; manual override as a separate record | same (§5) |
| keep the stored state when a refresh fails | same, for every failed or invalid refresh, with its age (§6.6) |
| 85 % coverage threshold | the boundary between the labels `VALID` and `PARTIAL`, measured on gross weights; it does not rank sources (§6.4) |
| company totals with origin, swap ETF via physical proxy, partial-split note | same (§6.5, §7.3) |
| one aggregated sector list per fund from whatever provider answers | constituents classified once by GT; aggregated lists only as a marked fallback (§6) |
| alias maps in code, `Other` bucket | `provider_value_map`, unmapped keys listed (§5.1) |
| remainder of a partial distribution disappears | explicit `NON_EQUITY` and `UNCLASSIFIED` in the denominator |
| negative positions left out | signed attribution `V × leverageFactor × w` with a leverage residual row (§7) |

---

## 3. Data sources

### 3.1 What each instrument type needs

GT inventory, measured read-only on the production database on 2026-11-28:

| Instrument (`spec_invest_instrument` / `category_type`) | Active | Sector exposure |
|---|---|---|
| Direct equity (0/0) | 261 | the canonical sector of its `equity_issue`; a private one its manual profile |
| Equity ETF (1/0) | 116 | the classified composition |
| Bond ETF (1/1) | 37 | 100 % `NON_EQUITY` |
| Commodity ETF / ETC (1/3, 0/3, 6/3) | 20 | 100 % `NON_EQUITY` |
| Real-estate ETF or fund (1/4, 2/4) | 6 | the classified composition where one is accepted, else 100 % `REAL_ESTATE` marked as an estimate |
| Issuer risk product (6/x: certificates, ETCs) | — | by category: an equity-index certificate goes the composition path, in practice through a proxy; a commodity ETC is `NON_EQUITY` through §3.9 |
| Leveraged or inverse ETF (`leverage_factor ≠ 1`) | — | an unlevered physical proxy only (§6.5); the reports multiply by the leverage factor |
| Mutual fund, pension fund (2/x, 3/5) | 4 | composition where a source or an imported file exists |
| Bonds (0/1), money market (0/2) | 46 | 100 % `NON_EQUITY` |
| Derived instrument (`id_link_securitycurrency` set, category not a currency) | 8 | the profile of the linked security when the mapping is 1:1 (§6.5), else an explicit proxy or `UNCLASSIFIED` |
| CFD (4/x), Forex (5/8) | 64 together with the indices | not classified; the account value forms the row *outside the classification* (§7) |
| Non-investable index (10/x) | (above) | not classified; never held |

`SpecialInvestmentInstruments.ISSUER_RISK_PRODUCT` is byte 6. `Assetclass.possibleInstrumentsMap` allows `EQUITIES`
together with `CFD` and `NON_INVESTABLE_INDICES` (`Assetclass.java:56–61`), so the exclusions are checked **before** the
category rule: a security whose `isMarginInstrument()` is true (`Security.java:521`) or whose instrument is
`NON_INVESTABLE_INDICES` is out of scope whatever its category. For all others the category decides the path, not the
instrument type.

188 ETFs and funds are active. By issuer: iShares 65, Xtrackers / db 24, UBS 21, ProShares 15, Vanguard 5, SPDR 5,
Lyxor 5, Invesco 5, all others 3 or fewer. ISIN domiciles: IE 81, LU 35, US 29, CH 26. 8 securities are
tenant-private.

`Security.productLink` identifies the issuer reliably: of the active ETFs and funds it points to `www.ishares.com`
62 times, `www.ubs.com` 19, `etf.dws.com` / `etf.deutscheam.com` 23, `www.proshares.com` 15, `www.ssga.com` 5,
`www.invesco.com` 4. It is set for 61 of the 64 active iShares funds.

`scripts/probe_sector_coverage.py` distinguishes active securities, open positions and distinct funds. It values
positions in one currency at the reference date and counts missing prices and exchange rates separately.

### 3.2 Issuer holdings files

For a physical ETF, use the fund provider’s full holdings when the data identifies the constituents (§6.2).

| Issuer | Download | Addressed by | Columns |
|---|---|---|---|
| iShares (BlackRock) | CH product data, `component=holdings` | product id | Parallel arrays by holding |
| Xtrackers (DWS) | XLSX | fund ISIN | `ISIN`, `Exchange`, `Type of Security`, `Weighting` |
| SPDR (State Street) | `https://www.ssga.com/library-content/products/fund-data/etfs/us/holdings-daily-us-en-{ticker}.xlsx` → XLSX | ticker (US funds) | `Name, Ticker, Identifier, SEDOL, Weight, Sector, Shares Held, Local Currency` |

- **Addressing**: the connector builds the download URL itself from a verified issuer identifier — the iShares
  product id, the fund ISIN, the US ticker. From `productLink` only the identifier is read, with a fixed pattern per
  host; the link itself is never requested.
- **iShares** uses the product id from `issuer_ref` or the path pattern `/produ(?:kte|cts)/(\d+)/` on
  `www.ishares.com`. Build the HTTPS URL on `www.blackrock.com` with the fixed path
  `/varnish-api/uk-retail01-product-data/product-data/api/v2/get-product-data` and parameters
  `appType=PRODUCT_PAGE&appSubType=ISHARES&targetSite=ishares-ch&locale=en_CH&portfolioId={id}`,
  `component=holdings` and `userType=individual`. Require the returned `productId` to match.
  Read `componentsByNameMap.holdings.containersByNameMap.all.dataPointsByNameMap`. Each field supplies its
  `value`. Use `asOfDate` (`yyyyMMdd`) and zip `holdingPercent`, `isin` when supplied, `exchange`, `ticker`,
  `assetClass` and `sectorName` by row. Reject unequal column lengths. Use ISIN first, then exchange and ticker.
  `countryOfRisk` gives the location of risk (§11.4). The same endpoint with `component=keyFundFacts` supplies
  `componentsByNameMap.keyFundFacts.containersByNameMap.default.dataPointsByNameMap.productStructure.value`.
  Accept `Physical` and `Synthetic` as connector evidence (§6.5).
- **Xtrackers XLSX** downloads from
  `https://etf.deutsche-am.com/etfdata/export/CHE/ENG/excel/product/constituent/{ISIN}/`.
  Resolve shared strings and sparse cells. Locate the header by column names. `Weighting` is a
  fraction. A missing weight such as `N/A` yields `INSUFFICIENT`. The constituent ISIN identifies the issue.
  `Industry Classification` names an industry and needs a separate mapping before it can supply a sector.
  For the swap-based ShortDAX (`LU0292106241`, held) and MSCI EM Swap (`LU0292107645`) the file lists the substitute
  basket — Amazon, RTX, Kinder Morgan, Palo Alto Networks — and not the index (§6.5).
- **SPDR XLSX**: fund metadata rows (`Fund Name:`, `Ticker Symbol:`, `Holdings:`, `As of 25-Nov-2026`) before the
  header. `Weight` is in percent. A CUSIP in `Identifier` and a ticker without an exchange give no listing key.
  Apply §6.2 to each row. The first release covers US SPDR funds.
- **XLSX dates** are read both as written English text and as an Excel serial number of the 1900 date system.
- **Size limits**: a download is refused above `gt.sector.file.max.bytes` (default 20 MB); an XLSX additionally above
  `gt.sector.file.max.unzipped.bytes` (default 100 MB) of decompressed entries, counted while reading, and above
  `gt.sector.holdings.file.max.rows` rows.
- **Not yet probed**: UBS, Vanguard, Amundi / Lyxor, Invesco, ZKB, Swisscanto, ProShares.

### 3.3 Eulerpool

GT already has `EulerpoolFeedConnector` (also an `IFundamentalFeedConnector`) and an Eulerpool key slot. The API
addresses instruments by ISIN:

- `GET https://api.eulerpool.com/api/1/etf/holdings/{ISIN}` → `[{etf_symbol, symbol, name, isin, cusip, percent,
  share, value, assetType, updated_at}]`
- `GET .../api/1/etf/sectors/{ISIN}` → `[{symbol, industry, exposure}]`
- `GET .../api/1/equity/profile/{ISIN}` → `{isin, name, country, currency, sector, industry, …}`

Measured on 2026-11-28 **without a key** over GT's active securities:

| | Asked | Answered | Note |
|---|---|---|---|
| ETF / fund holdings | 183 | 65 | equity funds 53/113, held equity funds 10/23 |
| equity profile | 259 | 163 with sector | XNAS 44/72, XNYS 35/55, XETR 37/46, XSWX 11/23 |

- Without a key every unanswered request was HTTP 401, consistently per instrument on repetition: keyless access
  covers a subset. A keyless 401 is therefore an answer about **that instrument** — outcome `REFUSED`, the source
  continues with the next security. With a key configured, 401 or 403 is a key problem and stops the source for the
  run, as `FundamentalAnswer.stopsSource()` (`FundamentalAnswer.java:36–39`) does for the fundamental load.
- Require the ISIN of the returned equity profile to match the requested ISIN. A mismatch blocks that observation.
- `percent` and `exposure` are percentages. Apply §6.4 to each list. If `assetType` is absent, require an unambiguous
  equity match by ISIN before treating the row as equity. `updated_at` gives the import time and leaves
  `as_of_date` unknown.
- Eulerpool republishes issuer data, including the substitute basket of the ShortDAX swap ETF.
- Map the profile sector and the fund’s `industry` strings in separate datasets. The latter mix taxonomy families.

### 3.4 Yahoo `quoteSummary`

`GET https://query2.finance.yahoo.com/v10/finance/quoteSummary/{symbol}?modules=assetProfile,topHoldings&crumb={crumb}`

- `assetProfile.sector` / `sectorKey` → the sector of a stock.
- `topHoldings.sectorWeightings[]` → a fund's sector distribution **relative to its equity sleeve**;
  `stockPosition`, `bondPosition`, `cashPosition`, `otherPosition`, `preferredPosition`, `convertiblePosition` split
  the whole fund. `topHoldings.holdings` lists only the ten largest positions.

Measured with `scripts/probe_sector_coverage.py` on 2026-11-28 over all 767 non-currency securities, active and
inactive: 100 of 139 equity and multi-asset funds have `sectorWeightings` (IE 52/56, LU 23/37, US 9/18, CH 9/9);
226 requests ended with HTTP 404. Every `sectorWeightings` list sums to exactly 100 %, also where the fund holds no
shares: 20 of 110 such funds report `stockPosition` below 0.95 — bond ETFs (`CBUS5S.SW`: `bondPosition` 0.991),
commodity ETFs (`BCOM.SW`: `otherPosition` 0.968), swap-based short ETFs (`XSDX.SW`: `otherPosition` 1.0). The keys
differ per dataset: `sectorWeightings` uses `technology`, `financial_services`, `realestate`; `assetProfile.sector`
uses `Technology`, `Financial Services`, `Real Estate`. Yahoo's sector system is Morningstar's, not GICS (§6.3).

`connector/yahoo/YahooFundamentalConnector.java` implements the endpoint with `CrumbManager` cookie and crumb, one
renewal on HTTP 401 and a pause of 600 ms. Its symbol resolution (`symbol(Security)`, `:87–96`) takes the intraday
symbol of a Yahoo intraday connector, else the Yahoo symbol of the user-defined field, else
`FundamentalFeedSupport.derivedYahooSymbol`. The sector connectors call that same method; no other resolution, and
never a symbol search, decides which Yahoo instrument answers for a GT security. The fundamental request asks for the
modules `defaultKeyStatistics,financialData,summaryDetail`; the sector connectors send their own request with
`assetProfile,topHoldings`, so a refused module combination cannot fail the fundamental load. The two loads run on
different days by default (§8).

### 3.5 FinanceDatabase

github.com/JerBouma/FinanceDatabase, MIT licence; its author describes the equity categorisation as a manually
curated classification with eleven sectors. Measured on 2026-11-28: the 85 equity files hold 121 621 rows, 118 561
with a sector, 78.6 % with an ISIN. Of GT's 289 direct equities, 268 match on MIC + symbol or ISIN (XNAS 79/82,
XNYS 56/60, XETR 48/55, XSWX 24/27); Yahoo adds 6. The low overall SIX rate (25/360) comes from the bonds and bond
ETFs listed there. Sector strings are GICS-style.

- GT has no connector for it yet; it is a new download from GitHub and therefore opt-in (§3.10).
- Only `symbol, mic, sector, isin, country, delisted` are read. `summary` contains double-encoded text and embedded
  newlines; the files are parsed with a real CSV reader and `summary` is never ingested.
- The ETF files carry no sector weights; `category_group` / `category` mix asset type, geography and size and are not
  used.
- The installation downloads the files; GT ships none. The repository commit SHA is the `source_version`.

### 3.6 Alpha Vantage `ETF_PROFILE`

Documented endpoint `query?function=ETF_PROFILE&symbol={ticker}&apikey={key}`; GT has an Alpha Vantage connector and
key slot. The `demo` key returned QQQ with `last_updated`, `leveraged`, `sectors[{sector, weight}]` (fractions,
GICS-style upper case, `INFORMATION TECHNOLOGY` 0.528) and `holdings`. The free plan allows 25 requests per day, shared
with the price requests of the same key. Its UCITS coverage is unknown. A connector is a later option.

### 3.7 Other sources

| Source | Status for GT |
|---|---|
| SEC Form N-PORT | Free, structured holdings of US registered funds, published quarterly with a delay in large archives. Inverse funds report swaps, not constituents. A later source for physical US funds; GT already talks to SEC EDGAR (`SecFundamentalConnector`). |
| EODHD fundamentals (`General.GicSector`, `ETF_Data.Holdings`, `Sector_Weights`) | A separate plan from the EOD plan GT uses; the current key returned 403. A connector for installations holding that plan. |
| Financial Modeling Prep | paid; Ghostfolio's ETF source. A possible connector. |
| Finnhub, Twelve Data | US-centred or paid for this data; no gain over FinanceDatabase, Eulerpool and Yahoo. |
| Trackinsight | blocked for automated clients (§2.1). |
| justETF, extraETF | web pages only; no interface. |
| OpenFIGI, GLEIF ISIN→LEI | identity only; GLEIF's relation files could later back `company_key` outside the US. |
| ISIC Rev. 5, NACE Rev. 2.1 | economic-activity classifications, not investment sectors. |
| EFAMA European Fund Classification | fund type, no weights; a later plausibility check against `category_type`. |
| Morningstar, LSEG, FactSet, Bloomberg | licensed feeds; possible connectors for licensed installations. |

### 3.8 Source order

| Purpose | Order |
|---|---|
| Canonical sector of an equity issue | `MANUAL` → `FINDB` → `EULERPOOL` (profile) → sector column of an issuer file or an administrator's holdings file → `YAHOO` (`assetProfile`) |
| Composition of a physical or unconfirmed fund (`EQUITIES`, `MULTI_ASSET`, `REAL_ESTATE`), `leverageFactor = 1` | issuer (`ISHARES`, `XTRACKERS`, `SPDR`) → `EULERPOOL` (holdings) |
| Composition of a synthetic or leveraged fund, or a derived instrument | `PROXY` (§6.5) |
| Aggregated fallback when no composition was accepted, `leverageFactor = 1`, not `SYNTHETIC` | `EULERPOOL` (sectors) → `YAHOO` (`topHoldings`) |
| Category alone decides | `DERIVED` (§3.9), no network request |
| Private security | `MANUAL`, `HOLDINGS_FILE`, `PROXY`, `DERIVED` only (§6.7) |

The order is the selection order of §6.6. A published `MANUAL` or `HOLDINGS_FILE` profile stops every automatic source
for that security. Prefer an issuer’s dated composition and use Eulerpool as an optional fallback for installations
that enable it. A holdings answer with no identifiable issue and no attributable weight is `INSUFFICIENT`. Continue
with the next source. A composition with some identified holdings retains its priority even when `PARTIAL`.
Assess a paid source by the additional percentage points of held value over the same run without that source.

### 3.9 Derived profiles

| `Assetclass.category_type` | Profile |
|---|---|
| `FIXED_INCOME`, `MONEY_MARKET`, `COMMODITIES`, `CONVERTIBLE_BOND`, `CREDIT_DERIVATIVE` | 100 % `NON_EQUITY`, never sent to a network source |
| `REAL_ESTATE` | the composition path of §3.8; when no composition was accepted 100 % `REAL_ESTATE` with `sector_assignment = CATEGORY_ESTIMATE` (§5.5) |
| `CURRENCY_PAIR`, `CURRENCY_CASH`, `CURRENCY_FOREIGN` | none; out of scope |

`EQUITIES` and `MULTI_ASSET` go through §3.8. A security whose category misleads gets a manual profile. The
exclusions of §3.1 (margin instruments, non-investable indices) are applied before this table.

### 3.10 Licensing and source policy

- **Taxonomy.** GICS is licensed by MSCI and S&P. GT ships its own enum of generic sector names (§4) and no company
  assignments; each installation fetches assignments from the sources it enabled.
- **Issuer files** carry restrictions on copying and reuse (BlackRock's site terms; State Street: "may not be
  reproduced, copied or transmitted … without SSGA's express written consent"). **Eulerpool, Yahoo and Alpha Vantage**
  have their own terms. Every source is therefore listed in `gt.sector.sources`. The default `derived,yahoo` enables
  one network source, Yahoo, because GT already asks Yahoo `quoteSummary` for fundamentals by default
  (`gt.fundamental.sources=sec,yahoo,finnhub,eulerpool`) on the same terms; every other source is opt-in. `findb` is
  opt-in like the issuers and Eulerpool: the MIT licence allows storing the files, but it is no reason to download
  them unasked.
- For each source the admin documentation (gt-user-manual) states: retrieval, whether constituents are stored, display
  to several tenants, export, redistribution. Constituent data is stored as weights on `equity_issue` rows, not as the
  downloaded file, and never leaves the installation: no GTNet exchange, no export of automatic data.
- Parser tests run against trimmed, synthetic fixtures in the documented formats, not against stored provider files.

---

## 4. Taxonomy

`grafioschtrader.types.EconomicSector`, byte values stored in `TINYINT` columns. The constructor takes **only** the
byte value, `ENERGY((byte) 1)`: `frontend/src/enum.mirror.spec.ts` reads a constant with the pattern `JAVA_CONSTANT`
(`:37`), which accepts a single numeric argument. The macro group comes from a method `SectorMacroGroup macroGroup()`
with a `switch` over the constants; `NON_EQUITY` and `UNCLASSIFIED` return `null`. The NLS key of a constant is its
name in `messages.properties` / `messages_de.properties` of `grafioschtrader-common`. `REAL_ESTATE` already exists there
with the right texts and is reused; adding it a second time fails `NlsBundleGuardTest`. The frontend mirror
`frontend/src/app/shared/types/economic.sector.ts` carries the `Corresponds to backend:` marker.

| Constant | Value | Macro group | EN | DE |
|---|---|---|---|---|
| `ENERGY` | 1 | SENSITIVE | Energy | Energie |
| `MATERIALS` | 2 | CYCLICAL | Materials | Grundstoffe |
| `INDUSTRIALS` | 3 | SENSITIVE | Industrials | Industrie |
| `CONSUMER_CYCLICAL` | 4 | CYCLICAL | Consumer cyclical | Zyklische Konsumgüter |
| `CONSUMER_DEFENSIVE` | 5 | DEFENSIVE | Consumer defensive | Nichtzyklische Konsumgüter |
| `HEALTH_CARE` | 6 | DEFENSIVE | Health care | Gesundheit |
| `FINANCIALS` | 7 | CYCLICAL | Financials | Finanzen |
| `TECHNOLOGY` | 8 | SENSITIVE | Technology | Technologie |
| `COMMUNICATION` | 9 | SENSITIVE | Communication | Kommunikation |
| `UTILITIES` | 10 | DEFENSIVE | Utilities | Versorger |
| `REAL_ESTATE` | 11 | CYCLICAL | Real estate | Immobilien |
| `NON_EQUITY` | 90 | — | Non-equity | Keine Aktien |
| `UNCLASSIFIED` | 99 | — | Unclassified | Nicht klassifiziert |

- `SectorMacroGroup`: `CYCLICAL`, `DEFENSIVE`, `SENSITIVE`, with NLS keys `CYCLICAL`, `DEFENSIVE`, `SENSITIVE`.
- `NON_EQUITY` takes bonds, cash held by a fund, money market, commodities and derivatives; `UNCLASSIFIED` takes what
  no source classified and every security without a profile. Reports list both last.
- `SectorGroup` is the report-only key of the group-by table (§7.1): the eleven sectors in the order above, then
  `DIVERSIFIED`, `NON_EQUITY`, `UNCLASSIFIED`. Its declaration order is its sort order. `DIVERSIFIED` (NLS key
  `DIVERSIFIED`) is no `EconomicSector` constant.
- `ReportRowType` (§7) names the kinds of report rows: `SECTOR`, `MACRO_GROUP`, `NON_EQUITY`, `UNCLASSIFIED`,
  `COMPANY`, `LISTING`, `PRIVATE_POSITION`, `FUND_REMAINDER`, `LEVERAGE_RESIDUAL`, `OUTSIDE_CLASSIFICATION`, `CASH`.
  NLS keys: `LEVERAGE_RESIDUAL` (EN *Leverage offset*, DE *Hebelausgleich*), `OUTSIDE_CLASSIFICATION` (EN *Outside the
  classification*, DE *Ausserhalb der Klassifikation*), `FUND_REMAINDER` (EN *Not broken down*, DE *Nicht
  aufgeschlüsselt*), `LOOK_THROUGH` (EN *Look-through*, DE *Durchblick*).
- Industry groups and industries are a later extension and need their own licence-clean list.

---

## 5. Schema

Nine new tables, entities in `grafioschtrader-common/.../entities/`. Nothing on `security`. Every table is created with
`ENGINE=InnoDB DEFAULT CHARSET=utf8mb4`, like `task_daily_claim`. All enum columns are `TINYINT` without display
width: `TINYINT(1)` is returned as `Boolean` by the MariaDB driver in a Spring Data projection. Entity getters and
setters of enum columns use the enum type, and every `LocalDate` that reaches JSON carries
`@JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)` (`backend/CLAUDE.md`).

| Table | Holds | Kind |
|---|---|---|
| `provider_value_map` | provider strings → GT values | administrator configuration |
| `equity_issue` | identity and canonical sector of a public equity | global data |
| `equity_issue_listing` | the listings (MIC + symbol) of an issue | global data |
| `equity_issue_observation` | the last answer per source and dataset about an issue | observation |
| `security_sector_config` | replication, proxy, issuer reference, pending refresh of a security | decision |
| `security_sector_profile` | the published state of a security | result |
| `fund_holding` | the published composition of a fund | result |
| `security_sector_weight` | the published sector distribution | result |
| `security_sector_attempt` | the last attempt per security, source and dataset | observation |

### 5.1 `provider_value_map`

```sql
CREATE TABLE IF NOT EXISTS provider_value_map (
  source       TINYINT     NOT NULL,  -- SectorSource
  dataset      VARCHAR(30) NOT NULL,  -- 'sector', 'assetClass', 'exchange', 'sectorWeightings', 'assetProfile', ...
  provider_key VARCHAR(80) NOT NULL,
  target       VARCHAR(30) NOT NULL,  -- EconomicSector name, HoldingType name, or MIC for dataset 'exchange'
  taxonomy     TINYINT     NULL,      -- SectorTaxonomy: GICS_STYLE, MORNINGSTAR_STYLE, ICB_STYLE, UNKNOWN
  PRIMARY KEY (source, dataset, provider_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

- `sector` rows map provider sector strings to `EconomicSector`; the dataset is part of the key because Yahoo spells
  `financial-services`, `financial_services` and `Financial Services` in three datasets.
- `assetClass` rows map position types of the files (`Equity`, `Cash`, `Money Market`, `Futures`, `FX`,
  `Cash Collateral and Margins`, `Equities`, …) to `HoldingType`: `EQUITY`, `NON_EQUITY` or `FUND`. There is no type
  that drops a row: every row with a weight lands in a bucket.
- `exchange` rows map exchange names of the files (`NASDAQ`, `New York Stock Exchange Inc.`, `SIX Swiss Exchange`,
  …) to a MIC, which with the ticker identifies an iShares constituent (§6.2).
- `scripts/sector_probe/provider_keys.csv` lists the source, dataset, key, target and taxonomy for the seed.
  Resolve blank targets against the provider vocabulary before seeding. Leave ambiguous keys and placeholders
  such as `-` unmapped until their meaning is known. They follow the unmapped-key rule in §6.4.
- A new or changed row takes effect without a download: `sector` rows re-map the stored observations (§6.3);
  `assetClass` and `exchange` rows enqueue the funds whose last attempt listed the key as unmapped or unresolved
  (§5.8), since an unidentified position has no `fund_holding` row to recompute.

### 5.2 `equity_issue` — identity and canonical sector

```sql
CREATE TABLE IF NOT EXISTS equity_issue (
  id_equity_issue     INT          NOT NULL AUTO_INCREMENT PRIMARY KEY,
  isin                CHAR(12)     NULL,
  name                VARCHAR(120) NULL,      -- from a public source; NULL until one names the issue
  company_key         VARCHAR(20)  NULL,      -- groups share classes of one company (§7.3)
  company_key_origin  TINYINT      NULL,      -- CompanyKeyOrigin: CUSIP_ISSUER, MANUAL, MANUAL_SPLIT
  country_code        CHAR(2)      NULL,
  country_source      TINYINT      NULL,      -- SectorSource that supplied country_code
  id_securitycurrency INT          NULL,      -- one global GT security of the same ISIN, when there is one
  sector              TINYINT      NULL,      -- EconomicSector
  sector_source       TINYINT      NULL,
  sector_check        TINYINT      NOT NULL DEFAULT 0,  -- SectorCheck: UNCHECKED, AGREED, CONFLICT
  sector_as_of        DATE         NULL,
  classify_due        DATE         NULL,      -- next network classification; NULL = not needed
  manual_reason       VARCHAR(255) NULL,
  manual_id_user      INT          NULL,
  merge_blocked       TINYINT      NOT NULL DEFAULT 0,
  updated_time        DATETIME     NOT NULL,
  UNIQUE KEY UK_EquityIssue_Isin (isin),
  UNIQUE KEY UK_EquityIssue_Security (id_securitycurrency),
  KEY IDX_EquityIssue_Company (company_key),
  CONSTRAINT FK_EquityIssue_Security FOREIGN KEY (id_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE SET NULL,
  CONSTRAINT FK_EquityIssue_User FOREIGN KEY (manual_id_user) REFERENCES user (id_user) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

- A constituent gets an identity without becoming a tradable GT security, so no price requests arise for it.
- An issue has an ISIN, or at least one row in `equity_issue_listing`, or both. The service never writes an issue
  with neither; a position that offers neither stays unidentified (§6.2). An ISIN is stored only when it passes the
  check of `ISINValidator` (`grafioschtrader-common/.../validation/ISINValidator.java`).
- `security` is unique only on `(isin, currency)`, so several GT securities can share one ISIN. `id_securitycurrency`
  points to one global one of them, for navigation. It is not the join of the look-through: direct holdings join on
  ISIN, else on a listing (§7.3). A private security never gets an issue: `Security.clearUnusedFields()` removes ISIN
  and ticker of a private security on every save (`Security.java:703–712`, called from
  `SecuritycurrencyService.java:295`).
- `name` is filled by FinanceDatabase, Eulerpool, an issuer file or an administrator's holdings file; a private
  holdings file never writes it (§6.7). A report shows the ISIN where `name` is `NULL`.
- **Canonical sector per issue.** Two share classes of one company may carry different sectors; the model guarantees
  equality per issue only. Grouping by `company_key` (§7.3) shows the sectors of the grouped issues in the detail and
  marks a mixed group.
- **Merge.** When an ISIN becomes known for an issue that has only listings and an issue with that ISIN exists, the two
  are merged in one transaction: listings, `fund_holding` rows (weights of the same fund added), observations and the
  `id_securitycurrency` move to the ISIN row; the listing row is deleted. A manual sector or company key of either row
  is kept; when both carry different manual values the merge is not done, both rows get `merge_blocked = 1` and appear
  in the administrator's conflict list (§9) until one decision is withdrawn. After the merge the funds, proxies and
  direct positions that reference either row are recomputed (§6.6, *Recomputation*). Without an ISIN row the listing
  row takes the ISIN in place.
- An issue that no `fund_holding` references, that has no `id_securitycurrency` and no manual sector or company key is
  deleted: by the load task, and at once by every write path that replaces or deletes a composition (§5.11), so the
  table stays bounded when the schedule is switched off.

### 5.3 `equity_issue_listing` and `equity_issue_observation`

```sql
CREATE TABLE IF NOT EXISTS equity_issue_listing (
  mic             CHAR(4)     NOT NULL,
  symbol          VARCHAR(30) NOT NULL,   -- normalised full symbol (§6.2)
  id_equity_issue INT         NOT NULL,
  raw_symbol      VARCHAR(30) NOT NULL,   -- as the source delivered it
  source          TINYINT     NOT NULL,   -- SectorSource that created the listing
  blocked         TINYINT     NOT NULL DEFAULT 0,
  PRIMARY KEY (mic, symbol),
  KEY IDX_EquityIssueListing_Issue (id_equity_issue),
  CONSTRAINT FK_EquityIssueListing_Issue FOREIGN KEY (id_equity_issue)
    REFERENCES equity_issue (id_equity_issue) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS equity_issue_observation (
  id_equity_issue INT          NOT NULL,
  source          TINYINT      NOT NULL,  -- SectorSource
  dataset         VARCHAR(30)  NOT NULL,
  raw_key         VARCHAR(80)  NULL,      -- the provider's sector string
  sector          TINYINT      NULL,      -- its mapping at the time of the answer; NULL = unmapped
  country_code    CHAR(2)      NULL,
  as_of_date      DATE         NULL,
  attempt_time    DATETIME     NOT NULL,
  outcome         TINYINT      NOT NULL,  -- SectorOutcome
  http_status     SMALLINT     NULL,
  PRIMARY KEY (id_equity_issue, source, dataset),
  CONSTRAINT FK_EquityIssueObs_Issue FOREIGN KEY (id_equity_issue)
    REFERENCES equity_issue (id_equity_issue) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

- One issue has as many listings as the sources report: the same ISIN on XSWX and XETR, and the iShares ticker on its
  exchange. After a merge the listing points to the ISIN row, so a later file without ISIN finds the same issue
  instead of creating a second one.
- `blocked = 1` marks a listing whose symbol was reused by another company or whose ISIN contradicts another source;
  a blocked listing identifies nothing until the administrator resolves it.
- An observation row is written for every answer about an issue, also by a fund file's sector column (source
  `ISHARES`, `XTRACKERS`, `SPDR`, or `HOLDINGS_FILE` of an administrator). It keeps the competing raw key with its
  source and date for the conflict list, and it lets a new `provider_value_map` row re-classify an issue that has no
  GT security without a download.

### 5.4 `security_sector_config` — decisions per security

```sql
CREATE TABLE IF NOT EXISTS security_sector_config (
  id_securitycurrency       INT          NOT NULL PRIMARY KEY,
  replication               TINYINT      NOT NULL,  -- Replication: PHYSICAL, SYNTHETIC, UNKNOWN
  replication_origin        TINYINT      NOT NULL,  -- DecisionOrigin: CONNECTOR, NAME_RULE, ADMIN, DEFAULT
  id_proxy_securitycurrency INT          NULL,
  proxy_origin              TINYINT      NULL,      -- DecisionOrigin: DERIVED_LINK, ADMIN
  issuer_source             TINYINT      NULL,      -- SectorSource of the issuer reference
  issuer_ref                VARCHAR(80)  NULL,      -- verified issuer id, e.g. iShares product id 251882
  identity_stamp            CHAR(64)     NOT NULL,  -- SHA-256 over the identity fields (§6.6)
  needs_confirmation        TINYINT      NOT NULL DEFAULT 0,
  refresh_requested_time    DATETIME     NULL,
  id_user                   INT          NULL,
  updated_time              DATETIME     NOT NULL,
  CONSTRAINT FK_SecSectorConfig_Security FOREIGN KEY (id_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE CASCADE,
  CONSTRAINT FK_SecSectorConfig_Proxy FOREIGN KEY (id_proxy_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE SET NULL,
  CONSTRAINT FK_SecSectorConfig_User FOREIGN KEY (id_user) REFERENCES user (id_user) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

- The row is written when a security enters the scope of §8, before any download, so a proxy or a confirmed
  replication can be set for a fund that never had a successful answer.
- `replication_origin` ranks the decision: `ADMIN` over `CONNECTOR` over `NAME_RULE` over `DEFAULT` (`UNKNOWN`). A
  lower origin never overwrites a higher one.
- `issuer_ref` holds only the identifier; the connector builds the URL (§3.2). It is validated per source when saved
  (iShares: digits; Xtrackers: an ISIN; SPDR: a ticker).
- `refresh_requested_time` is set by *Refresh now* and by the save triggers of §8; it is cleared only when the security
  reached a final outcome (§6.6). A request is therefore never lost when it arrives while a run is active.

### 5.5 `security_sector_profile` — the published state per security

```sql
CREATE TABLE IF NOT EXISTS security_sector_profile (
  id_securitycurrency       INT          NOT NULL PRIMARY KEY,
  source                    TINYINT      NOT NULL,  -- SectorSource of the composition
  composition_kind          TINYINT      NOT NULL,  -- CompositionKind: HOLDINGS, AGGREGATED, MANUAL, CATEGORY, ISSUE
  sector_assignment         TINYINT      NOT NULL,  -- SectorAssignment: CANONICAL, PROVIDER, MANUAL, CATEGORY_ESTIMATE
  id_composition_securitycurrency INT    NULL,      -- the proxy target whose composition is published
  id_equity_issue           INT          NULL,      -- a public direct equity: its issue (composition_kind ISSUE)
  quality                   TINYINT      NOT NULL,  -- SectorQuality: VALID, PARTIAL
  as_of_date                DATE         NULL,      -- the fund's effective date; NULL when the source names none
  published_date            DATE         NULL,      -- the provider's publication date, when stated
  fetched_time              DATETIME     NOT NULL,  -- time of the download the composition comes from
  computed_time             DATETIME     NOT NULL,  -- time of the last recomputation of the weights
  content_hash              CHAR(64)     NOT NULL,  -- SHA-256, §6.6
  raw_weight_sum            DOUBLE       NULL,      -- before any scaling
  gross_weight              DOUBLE       NULL,      -- G = Σ |w_i|
  equity_weight             DOUBLE       NULL,
  identified_weight         DOUBLE       NULL,      -- I: equity weight resolved to equity_issue rows
  non_equity_weight         DOUBLE       NULL,      -- N
  unresolved_gross_weight   DOUBLE       NULL,      -- U: Σ |w_i| of rows without a sector
  source_version            VARCHAR(40)  NULL,
  recompute_pending         TINYINT      NOT NULL DEFAULT 0,
  manual_reason             VARCHAR(255) NULL,
  manual_id_user            INT          NULL,
  CONSTRAINT FK_SecSectorProfile_Security FOREIGN KEY (id_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE CASCADE,
  CONSTRAINT FK_SecSectorProfile_Target FOREIGN KEY (id_composition_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE CASCADE,
  CONSTRAINT FK_SecSectorProfile_Issue FOREIGN KEY (id_equity_issue)
    REFERENCES equity_issue (id_equity_issue) ON DELETE CASCADE,
  CONSTRAINT FK_SecSectorProfile_User FOREIGN KEY (manual_id_user) REFERENCES user (id_user) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

- `composition_kind` says where the composition comes from, `sector_assignment` how its sectors were assigned:
  `CANONICAL` from `equity_issue`, `PROVIDER` from a provider's aggregated list in that provider's taxonomy, `MANUAL`
  from a person's distribution, `CATEGORY_ESTIMATE` from the asset class alone (§3.9). `source = PROXY` keeps the
  original source of the target in the target's own profile; the panel shows both.
- When a proxy target is deleted, `ON DELETE CASCADE` removes the copied profile with its child rows at once — a copied
  composition never outlives its target. When a target becomes unusable without being deleted (made private, a
  leverage factor other than 1, replication `SYNTHETIC`), the save path of §8 deletes the dependent profiles in the
  same transaction.
- A public direct equity's profile has `composition_kind = ISSUE`, one weight row with the issue's sector (or
  `UNCLASSIFIED`) and no `fund_holding` row; it is recomputed whenever the issue's sector changes.
- The row is the last **successful** state. The last attempt per source lives in `security_sector_attempt`.

### 5.6 `fund_holding` — the composition of a fund

```sql
CREATE TABLE IF NOT EXISTS fund_holding (
  id_securitycurrency INT          NOT NULL,     -- the fund
  id_equity_issue     INT          NOT NULL,
  weight              DOUBLE       NOT NULL,     -- net fraction of the whole fund, may be negative
  gross_weight        DOUBLE       NOT NULL,     -- Σ |w| of the source rows merged into this row
  file_name           VARCHAR(120) NULL,         -- name from a private holdings file (§6.7)
  file_sector         TINYINT      NULL,         -- sector from a private holdings file (§6.7)
  PRIMARY KEY (id_securitycurrency, id_equity_issue),
  KEY IDX_FundHolding_Issue (id_equity_issue),
  CONSTRAINT FK_FundHolding_Profile FOREIGN KEY (id_securitycurrency)
    REFERENCES security_sector_profile (id_securitycurrency) ON DELETE CASCADE,
  CONSTRAINT FK_FundHolding_Issue FOREIGN KEY (id_equity_issue) REFERENCES equity_issue (id_equity_issue)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

Only identified equity positions are rows. Non-equity and unidentified weight are kept as totals in the profile
(§5.5). `gross_weight` keeps the size of opposite source rows that net out in `weight`, so the quality of §6.4 can be
recomputed after a later classification. 150 funds with 500 positions are 75 000 rows.

### 5.7 `security_sector_weight` — the published sector distribution

```sql
CREATE TABLE IF NOT EXISTS security_sector_weight (
  id_securitycurrency INT     NOT NULL,
  sector              TINYINT NOT NULL,  -- EconomicSector
  weight              DOUBLE  NOT NULL,  -- fraction; rows of one security sum to 1
  PRIMARY KEY (id_securitycurrency, sector),
  CONSTRAINT FK_SecSectorWeight_Profile FOREIGN KEY (id_securitycurrency)
    REFERENCES security_sector_profile (id_securitycurrency) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

The save path checks the invariant: one profile per security, at most one row per `EconomicSector`, rows summing to 1
within `1e-9`.

### 5.8 `security_sector_attempt` — last attempt per security, source and dataset

```sql
CREATE TABLE IF NOT EXISTS security_sector_attempt (
  id_securitycurrency INT          NOT NULL,
  source              TINYINT      NOT NULL,
  dataset             VARCHAR(30)  NOT NULL,  -- 'holdings', 'sectors', 'topHoldings', 'file', ...
  attempt_time        DATETIME     NOT NULL,
  identity_stamp      CHAR(64)     NOT NULL,  -- the stamp the request was made for
  outcome             TINYINT      NOT NULL,  -- SectorOutcome
  http_status         SMALLINT     NULL,
  reason              VARCHAR(255) NULL,
  as_of_date          DATE         NULL,
  unmapped            JSON         NULL,      -- [{dataset, key, weight}] of the answer
  unresolved          JSON         NULL,      -- [{exchange, ticker, weight}] of positions without identity
  raw_weights         JSON         NULL,      -- aggregated answers only, exactly as delivered
  retry_count         TINYINT      NOT NULL DEFAULT 0,
  next_due            DATE         NULL,
  PRIMARY KEY (id_securitycurrency, source, dataset),
  CONSTRAINT FK_SecSectorAttempt_Security FOREIGN KEY (id_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

Eulerpool holdings and Eulerpool sectors are two datasets of one source and keep two rows. The diagnosis needs the
last attempt per dataset and the last success (§5.5); no history of attempts is kept.

### 5.9 Enums

- `SectorSource`: `MANUAL(0)`, `DERIVED(1)`, `FINDB(2)`, `YAHOO(3)`, `ISHARES(4)`, `XTRACKERS(5)`, `SPDR(6)`,
  `EULERPOOL(7)`, `HOLDINGS_FILE(8)`, `PROXY(9)`; further sources take the next values.
- `SectorOutcome`: `VALID`, `PARTIAL`, `NOT_FOUND`, `REFUSED`, `INSUFFICIENT`, `INVALID`, `STRUCTURE_CHANGED`,
  `TRANSIENT_FAILURE`, `SKIPPED`, `STALE`, `SUPERSEDED`. `REFUSED` is a per-instrument refusal (§3.3); `INSUFFICIENT`
  an answer that cannot be turned into whole-fund weights (§6.4); `SUPERSEDED` an answer discarded because the
  identity or the configuration changed while it was requested (§6.6).
- `CompositionKind`, `SectorAssignment`, `SectorQuality`, `SectorTaxonomy`, `Replication`, `DecisionOrigin`,
  `CompanyKeyOrigin`, `SectorCheck`, `HoldingType` as above; `WeightBasis`: `WHOLE_FUND`, `EQUITY_SLEEVE`;
  `SectorGroup` and `ReportRowType` as in §4.

### 5.10 Visibility

One server-side rule, `SectorAccessService.canRead(idSecuritycurrency)`, governs the sector panel, the reports, the
exports and every link of a proxy chain: a global security is readable by every tenant, a private one by its owner
tenant. The composition and the top constituents of a security are shown wherever the security is readable. No
endpoint returns the `fund_holding` of a security the caller cannot read, and the reports read only positions the
caller may already see, through the same authorization as the existing position query.

### 5.11 Export, deletion and limits

- **Exported** with "export my data", for the securities of `BANKRUPT_SECURITY_SELECT` in `MyDataExportDeleteDefinition`
  (`:347`; the securities in the tenant's watchlists, transactions, algo and import data, and its private securities):
  - `security_sector_config` rows that carry a decision (`replication_origin = ADMIN`, a proxy, an issuer reference).
    The `SELECT` exports `id_proxy_securitycurrency` only when the target lies in the same export scope and is readable
    by the tenant, else `NULL`; `id_user` only when it is the exporting user, else `NULL`.
  - `security_sector_profile` rows with `source` `MANUAL` or `HOLDINGS_FILE`, their `security_sector_weight` and
    `fund_holding` rows, the `equity_issue` rows those holdings reference and their `equity_issue_listing` rows.
    `manual_id_user` is exported only when it is the exporting user, else `NULL`. A profile of `source = PROXY` is not
    exported: the decision travels in the config row and the composition is derived again after a restore.
  - Not exported: automatic profiles, attempts, observations, `retry_count`, `next_due`, `raw_weights`.
  - The tables stand in the export array parents first — `equity_issue`, `equity_issue_listing`,
    `security_sector_config`, `security_sector_profile`, `fund_holding`, `security_sector_weight` — and none of them is
    in `ExportDefinitionCoverageTest.OMITTED_TABLES`: `omittedTablesAreGenuine` forbids a table in both.
  - `MySqlExportMyData` switches `foreign_key_checks` off for the whole script (`MySqlExportMyData.java:67`), so the
    restore test of §10 checks for orphaned references explicitly.
- **`equity_issue` and `equity_issue_listing` are export-only** (`EXPORT_USE`, not `DELETE_USE`): their rows are global
  and are written with ISIN and listings, so a reader can match them without the id.
- **Deleted** with the account: the config, profile, weight, holding and attempt rows of the tenant's private
  securities follow `security` through `ON DELETE CASCADE`, which removes the names and sectors of its private files
  (`fund_holding.file_name`, `file_sector`). The issues they leave unreferenced are removed in the same request
  (§5.2). `manual_id_user` and `id_user` are `ON DELETE SET NULL`, which
  `ExportDefinitionCoverageTest.restrictingKeysAreResolved()` accepts.
- **Omitted**, listed in `OMITTED_TABLES` with their reasons: `provider_value_map` (administrator configuration),
  `equity_issue_observation` and `security_sector_attempt` (automatic observations, rebuilt by the next load).
- **Tenant transfer**: copying the sector rows of a private security together with the security is a separate
  dependency of the tenant transfer and is specified there.
- **Limits**: administrator writes need no tenant key. The tenant write paths are the manual distribution and the
  holdings import of its own private security. Neither runs through `UpdateCreate`, so each calls
  `DailyLimitService.check` / `.log` at its write site. `DailyLimitService.check` enforces only a configured budget
  (`DailyLimitService.java:61–70`), so both budgets are seeded:
  - pseudo entity `SectorHoldingsRow`, unit one imported row, `DAY_CUD` default 10 000: the import checks the row
    count of the file **before** writing and logs the same count on success, so a second file that would exceed the
    budget is rejected whole;
  - entity `SecuritySectorProfile`, unit one manual distribution, `DAY_CUD` default 50.
  Both names are registered in `LimitKeyConfig.registerPseudoEntityNames()` (`LimitKeyConfig.java:403`) like
  `ImportTransactionHead`, and seeded following the `new-entity` skill. The stock is bounded too: at most
  `gt.sector.holdings.file.max.rows` (default 5 000) rows per file, at most `gt.sector.holdings.file.max.new.issues`
  (default 2 000) new issues per import, and at most `gt.sector.holdings.tenant.max.rows` (default 20 000)
  `fund_holding` rows over all private securities of one tenant.

### 5.12 Migration

The DDL and seed are appended to `V0_40_8__yahoo_cboe_bzx_code.sql`, the Flyway version 0.40.8, which is contained in
no release tag (`V0.40.7.1` is the latest). Its file name stays as it is even though the description no longer covers
the content: Flyway validates the description of applied versioned migrations. Appending changes the checksum of a
script that already ran, so every database that applied it gets its checksum repaired. The release that ships the
feature carries at least version 0.40.8.

The test database receives the same DDL as its own per-feature migration in `src/test/resources/db/migration/test`,
numbered above the highest version **ever used** there (`application-test.properties:24–28`), not above the highest
file present: `V23__allocation_ranges.sql` to `V27__algo_strategy_notify_once.sql` were deleted with the release
commit `f98323655e`, so today the file is `V28__sector_classification.sql`.

All statements follow the idempotency rules of the root `CLAUDE.md`: `CREATE TABLE IF NOT EXISTS`, drop-before-add for
keys, `INSERT IGNORE` for seed rows (`provider_value_map`, the `globalparameters` of §8, the limit seeds of §5.11).
Tables are created parents first: `equity_issue`, `equity_issue_listing`, `equity_issue_observation`,
`security_sector_config`, `security_sector_profile`, then `fund_holding`, `security_sector_weight`,
`security_sector_attempt`.

---

## 6. Resolution

### 6.1 Connector contracts

Package `grafioschtrader.connector.sector`, shaped like `connector/fundamental/IFundamentalFeedConnector` and
`FundamentalAnswer`.

```java
/** Answers which securities with which weights a fund holds, or a fund's aggregated sector list. */
public interface IFundCompositionConnector {
  SectorSource getSectorSource();
  boolean isAvailable();                       // listed in gt.sector.sources, key present where needed
  boolean supports(Security fund, SecuritySectorConfig config);
  CompositionAnswer load(Security fund, SecuritySectorConfig config) throws Exception;
  Duration getPause();
}

/** Answers the sector of one equity issue. */
public interface IEquitySectorConnector {
  SectorSource getSectorSource();
  boolean isAvailable();
  ClassificationAnswer classify(EquityIssueKey key) throws Exception;
  Duration getPause();
}

public sealed interface CompositionContent permits HoldingsContent, AggregatedContent { }

/** Single positions, each row a fraction of the stated basis. */
public record HoldingsContent(List<RawPosition> positions) implements CompositionContent { }

/** Sector weights of the stated basis plus the split of the whole fund, NULL where the source states nothing. */
public record AggregatedContent(List<RawSectorWeight> sectors, AssetSplit assetSplit) implements CompositionContent { }

public record AssetSplit(Double stock, Double bond, Double cash, Double other, Double preferred,
    Double convertible, boolean complete) { }

public record CompositionAnswer(SectorOutcome outcome, CompositionContent content, WeightUnit unit,
    WeightBasis basis, boolean complete, LocalDate asOfDate, LocalDate publishedDate, Replication replication,
    SectorMatchMethod matchMethod, String sourceVersion, String reason, int httpStatus) { }

public record RawPosition(String isin, String exchange, String ticker, String name, String countryCode,
    String assetClassKey, String sectorKey, double weight) { }  // weight in the answer's unit

public record RawSectorWeight(String dataset, String providerKey, double weight) { }

public record ClassificationAnswer(SectorOutcome outcome, String dataset, String providerKey, String name,
    String countryCode, LocalDate asOfDate, String reason, int httpStatus) { }
```

- `basis` states what the weights refer to: `WHOLE_FUND` (issuer file, Eulerpool holdings and sectors) or
  `EQUITY_SLEEVE` (Yahoo `sectorWeightings`). `complete` states whether the list covers its basis in full: an issuer
  file and Eulerpool holdings are complete, a top-ten list is not; Yahoo `sectorWeightings` is declared complete
  because Yahoo always delivers the full equity sleeve (§3.4), and the band check of §6.4 tests that declaration.
- `unit` is `PERCENT` or `FRACTION`; an answer whose unit or basis cannot be determined is `STRUCTURE_CHANGED`.
- `replication` is set only by a connector that reads the replication method from the issuer's product data, else
  `UNKNOWN`.
- `getPause()` spaces successive requests to one provider by 600 ms for FinanceDatabase, 650 ms for Yahoo and
  Eulerpool and 1 200 ms for iShares, Xtrackers and SPDR. Apply the pause between the two iShares requests too.

| Class | Source | Notes |
|---|---|---|
| `DerivedSectorConnector` | `DERIVED` | §3.9; no network. |
| `IsharesCompositionConnector` | `ISHARES` | CH holdings and product structure by product id (§3.2). |
| `XtrackersCompositionConnector` | `XTRACKERS` | Fund ISIN; XLSX read with `java.util.zip` and StAX — the build has no Apache POI. |
| `SpdrCompositionConnector` | `SPDR` | US ticker; XLSX; as-of from the `As of` cell. |
| `EulerpoolCompositionConnector` | `EULERPOOL` | `etf/holdings/{ISIN}` (dataset `holdings`), fallback `etf/sectors/{ISIN}` (dataset `sectors`, `AggregatedContent`); the key of `EulerpoolFeedConnector` when present. |
| `YahooCompositionConnector` | `YAHOO` | `topHoldings` as `AggregatedContent` with basis `EQUITY_SLEEVE` and the `AssetSplit`; own request, symbol of §3.4. |
| `HoldingsFileImport` | `HOLDINGS_FILE` | A CSV uploaded in the sector panel (§9), format below; same parser path, validation and publication as a connector; capped as in §5.11. |
| `FinanceDatabaseSectorConnector` | `FINDB` | Downloads `database/equities/<EXCHANGE>.csv` for the exchanges present into `gt.sector.findb.dir` when the repository commit SHA changed; index by ISIN and by MIC + **full** symbol. Ambiguous keys (two rows, different sectors) are not used. |
| `EulerpoolSectorConnector`, `YahooSectorConnector` | `EULERPOOL`, `YAHOO` | Equity profile / `assetProfile`. |

An issuer connector supports a fund only when the issuer is proven: the host of `productLink` (`www.ishares.com`,
`etf.dws.com`, `etf.deutscheam.com`, `etf.deutsche-am.com`, `www.ssga.com`) or an `issuer_ref`. An ISIN prefix or
the security name alone cannot identify an issuer. No connector supports a private security (§6.7).

**Holdings file format.** UTF-8, separator `;`, header `as_of;isin;exchange;ticker;name;weight;asset_class;sector`.
`as_of` is ISO `yyyy-MM-dd` and the same in every row; `weight` is in percent with `.` as decimal separator; a row needs
`weight`, `asset_class` and either `isin` or `exchange` + `ticker`; `asset_class` and `sector` take the keys of
`provider_value_map` for source `HOLDINGS_FILE`. Every error is reported with its line number, and a file with any
error is rejected whole: the previous composition stays published unchanged.

### 6.2 Identity

For every `RawPosition` whose `assetClassKey` maps to `EQUITY`:

1. **ISIN**, when it passes `ISINValidator` → the `equity_issue` with that ISIN, else a new one. The listing of the row
   (exchange → MIC, ticker), when present, is attached to that issue.
2. Without ISIN: the MIC from `provider_value_map` dataset `exchange` plus the normalised full ticker → an unblocked
   `equity_issue_listing` with exactly that key; else the FinanceDatabase row with exactly that MIC and symbol, whose
   ISIN then applies (step 1); else a new issue with that listing.
3. Several candidates, a blocked listing, or an ISIN that contradicts the issue the listing points to: the position
   stays unidentified, counts into `UNCLASSIFIED`, and is listed in `security_sector_attempt.unresolved`.
4. A position with neither a valid ISIN nor a mapped exchange and ticker stays unidentified the same way; no issue is
   created for it.
5. An `equity_issue` whose ISIN equals that of a global GT security gets `id_securitycurrency` (one of them, §5.2);
   every public direct equity GT holds gets its `equity_issue` this way too.

**Ticker normalisation** is one fixed function shared by the connectors, the FinanceDatabase index and the probe: upper
case, `/` and `-` become `.`, nothing is cut at the first dot (`BRK.A` and `BRK.B` stay distinct). An exchange suffix
is removed only by a documented rule of the source that delivers it. For FinanceDatabase use the MIC-specific
suffix list in `scripts/sector_probe/identity.py` before normalising separators.

**Order independence.** Importing two files — one with ISINs, one with listings only — gives the same issues, the
same `fund_holding` rows and the same report amounts in both orders, and re-importing the first file afterwards
changes nothing.

### 6.3 Canonical sector of an equity issue

- The sources of §3.8 are asked in order until one answer maps through `provider_value_map` dataset `sector`; that
  answer sets the sector. A manual sector wins over all. Each answer is written to `equity_issue_observation`.
- **Check.** The applied sector is compared with the other observations already stored for the issue — a fund file's
  sector column, an earlier answer of another source. No extra request is made for the comparison. With no other
  observation `sector_check = UNCHECKED`; with agreement `AGREED`; with a different mapped sector `CONFLICT`, and the
  issue appears in the administrator's conflict list (§9) while the higher-ranked sector applies. Between sources of
  the same rank the order of §3.8 decides.
- Taxonomy families differ — GICS puts Alphabet and Meta in Communication Services, ICB in Technology, Morningstar
  puts Uber in Technology where GICS has Industrials — so a translated name never proves the same assignment. Because
  every constituent is classified through `equity_issue`, the same company carries the same sector in every fund that
  holds it. A provider's own sector column is used only for an issue no higher source classifies.
- A new or changed `provider_value_map` row of dataset `sector` re-maps the stored observations without a download,
  so an issue without a GT security receives the new label too.
- **Scheduling.** `classify_due` is set for a new issue to today, for a classified issue to today +
  `gt.sector.refresh.equity.days`, after a `TRANSIENT_FAILURE` to the next run, after `NOT_FOUND` or `REFUSED` to
  today + `gt.sector.refresh.equity.days`. Network classification is capped per run by
  `gt.sector.classify.max.per.run` (default 500): due issues without a sector first, then due classified ones, each
  ordered by their largest weight in a held fund. What the cap leaves stays due and is taken first by the next run.
  FinanceDatabase is offline and uncapped.
- An issue referenced only by private securities is classified by offline sources only (FinanceDatabase): a private
  holdings file never causes a network request (§6.7).

### 6.4 From an answer to the published distribution

All weights are first converted once into fractions. A missing value is `null`, distinct from a reported 0; a
non-finite number, an undeterminable unit or basis rejects the answer as `STRUCTURE_CHANGED`.

**Completeness rule.** Only a list that its answer declares complete is divided by its sum, and only when that sum lies
in the band `0.99 ≤ S ≤ 1.01`; every delivered key, mapped or not, counts into `S`. A complete list outside the band
is `INVALID`. A partial list keeps its weights as delivered. The asset split of an aggregated answer is checked by the
same rule on its own. After scaling, the published component with the largest magnitude takes the remainder
`1 − Σ others`, so the stored `double` rows sum to 1 within `1e-12`.

**Holdings** (`HoldingsContent`, basis `WHOLE_FUND`). With `I` = identified equity weight, `N` = non-equity weight:

- `sector_k = Σ w_i` over identified positions whose issue has sector `k` — the canonical sector, else for a private
  file `fund_holding.file_sector` (§6.7);
- `NON_EQUITY = N`; `UNCLASSIFIED = 1 − Σ_k sector_k − N`;
- `sector_assignment = CANONICAL`; `fund_holding` holds the identified positions with their net and gross weights;
- a position of type `FUND` counts into `UNCLASSIFIED`; resolving it recursively is a later extension (Q8).

**Aggregated** (`AggregatedContent`). With `s_k` the sector weights after the completeness rule and `p_*` the asset
split:

- basis `WHOLE_FUND` (Eulerpool sectors): `sector_k = s_k`; the gap to 1 goes to `UNCLASSIFIED`.
- basis `EQUITY_SLEEVE` (Yahoo): `sector_k = p_stock × s_k`. With `p_stock = 0` the sector list is ignored and no
  division takes place. `NON_EQUITY = p_bond + p_cash + p_conv + p_pref + p_other` over the stated parts;
  `UNCLASSIFIED = 1 − Σ_k sector_k − NON_EQUITY`. Yahoo's `otherPosition` is `NON_EQUITY`: for the funds measured in
  §3.4 it is commodities or swaps.
- With `p_stock` missing, an equity-sleeve list proves no whole-fund weight, not even when it sums to 1: the answer is
  `INSUFFICIENT`, nothing of it is published, and the next source is asked.
- `sector_assignment = PROVIDER`; no `fund_holding` rows.

| Input (percent) | Sectors | `NON_EQUITY` | `UNCLASSIFIED` |
|---|---:|---:|---:|
| Stock 60, bonds 40, partial sleeve list 50 / 30 | 30 + 18 | 40 | 12 |
| Same fund, complete sleeve list 50 / 30 / 20 with an unmapped third key | 30 + 18 | 40 | 12 |
| Same fund, complete sleeve list 50 / 50 | 30 + 30 | 40 | 0 |
| Stock 0, bonds 100, sleeve list 50 / 50 all the same | 0 | 100 | 0 |

**Balance.** The published rows are signed and sum to 1. For complete holdings, explicitly reported unknown positions
enter `UNCLASSIFIED` with their sign; a negative `UNCLASSIFIED` is accepted there when it comes from reported negative
rows. A negative remainder below `−1e-9` that no reported row explains — a partial list, an aggregated answer — is
`INVALID` and is never floored at 0: positions overlap or a non-equity weight was counted twice. A 130/30 fund with
+130 % known and −30 % unknown shares sums to 1 and is accepted.

**Quality**, measured before netting: `G = Σ |w_i|` over all rows, `U = Σ |w_i|` over the rows without a sector
(unidentified, unmapped, `FUND`). `VALID` when `G > 0` and `U / G ≤ 0.15`, else `PARTIAL`. The 130/30 example misses
`30 / 160 = 18.75 %` and is `PARTIAL`; +20 % and −20 % unknown rows cannot fake full coverage. For an aggregated answer
`U` is the `UNCLASSIFIED` weight. The label describes the row; it never ranks answers (§6.6). After a later
classification the label is recomputed from `fund_holding.gross_weight` and the profile's
`unresolved_gross_weight`.

**Unmapped keys** — an unknown sector or asset-class string — put their weight into `UNCLASSIFIED` and are recorded in
`security_sector_attempt.unmapped`. A missing column, a renamed header or an undeterminable unit is
`STRUCTURE_CHANGED`: nothing of that answer is published.

**As-of date**: the fund's effective date as the source names it, else `NULL`. A provider's import time (Eulerpool
`updated_at`) is never an as-of date; the time of the request is `fetched_time`. An as-of date older than
`gt.sector.max.age.days` (default 120) is `STALE` and not published. A `NULL` as-of date is not stale; the reports
show it as unknown.

### 6.5 Replication, leverage and derived instruments

| Case | Rule |
|---|---|
| `PHYSICAL`, `leverageFactor = 1` | own holdings, else aggregated list |
| `UNKNOWN`, `leverageFactor = 1` | own holdings, published and marked *replication unconfirmed*; the fund is listed in the administrator's confirmation list (§9), largest held value first |
| `SYNTHETIC` | own holdings never: the Xtrackers and Eulerpool files of a swap ETF list the substitute basket. The confirmed, unlevered physical proxy; an aggregated list only when the administrator confirmed that it describes the economic target; else 100 % `UNCLASSIFIED` with a note |
| `leverageFactor ≠ 1` | own holdings and aggregated lists never — their basis may already be levered. The confirmed, unlevered physical proxy, else 100 % `UNCLASSIFIED` with a note. The reports apply the product's leverage (§7) |
| Derived instrument, 1:1 | automatic proxy (below) |
| Derived instrument, otherwise | explicit administrator proxy, else `UNCLASSIFIED` |
| Target is a direct equity | the target's issue with weight 1: one `fund_holding` row, `composition_kind = ISSUE` |

- **Replication origin.** `SYNTHETIC` comes from a connector that reads the replication method (`CONNECTOR`), or from
  the name containing `swap` or `synthetic`, case-insensitive (`NAME_RULE`). The administrator confirms or corrects it
  in the sector panel (`ADMIN`); an administrator's decision outranks every rule (§5.4).
- **Proxy conditions.** A proxy target is used only when it is readable under the rule of §5.10 by everyone who can
  read the fund (a global fund only takes a global target), its replication is `PHYSICAL` by `CONNECTOR` or `ADMIN`
  origin, its `leverageFactor` is 1, and the chain of proxies has no cycle. Every link of a chain is checked by these
  conditions. The chain is followed to the first physical profile; the published weights, `fund_holding`,
  `sector_assignment`, `as_of_date` and `quality` are those of that target, and `id_composition_securitycurrency`
  names it. Changes of the target propagate in the same transaction.
- **Derived instruments.** `Security.isDerivedInstrument()` is only `idLinkSecuritycurrency != null`
  (`Security.java:542`), also for an instrument computed by a formula over further links in `security_derived_link`
  (`ThruCalculationHelper.createIdSecurityToVarNameMap`, `:245`, maps the first link to `o` and the others to `p` …
  `s`). Taking only `o` would lose the other components, and formula coefficients are no portfolio weights. The
  automatic proxy is therefore set only when the mapping is 1:1: no `security_derived_link` rows, no formula or the
  formula `o`, and a linked security that is not a currency pair. Every other derived instrument needs an
  administrator's proxy or stays `UNCLASSIFIED`.
- **Sign.** The composition is always unlevered; the leverage of the held instrument is the only leverage in the
  reports. The sign is never guessed from the name: a short product whose stored `leverageFactor` is 1 shows a warning
  in the sector panel that its exposure looks long.

### 6.6 Publication

`SectorProfileService.refresh(Security)`:

1. Skip when the published profile is `MANUAL` or `HOLDINGS_FILE`, or the security is private (§6.7). Removing a manual
   profile or file starts a refresh.
2. **Fetch, without a write transaction.** Read the config and its `identity_stamp`. Walk the sources of §3.8 that are
   available and support the security, one attempt per source and dataset, and keep the answers in memory.
3. **Select.** The first answer in source order that is acceptable is the candidate: holdings with a determinable
   unit, a band-checked sum and an as-of date that is `NULL` or not stale — `VALID` or `PARTIAL` alike. Aggregated lists
   are considered only when no holdings answer was acceptable. `INVALID`, `INSUFFICIENT`, `STRUCTURE_CHANGED`, `STALE`
   answers are skipped, and so is an answer whose as-of date is older than the published one: the walk continues with
   the next source. The smallest `UNCLASSIFIED` never decides between sources.
4. **Compare with the published state:**

| Situation | Behaviour |
|---|---|
| Candidate has the same content hash, newer as-of date | Take over as-of date, source, quality, `source_version`, `fetched_time`, `published_date`; the child rows are not rewritten. |
| Candidate has the same content hash, same date | Update `fetched_time` only. |
| Candidate undated, published state dated | Keep the dated state. When it is older than `gt.sector.max.age.days`, publish the undated candidate and show the published date as unknown. |
| Both undated, or the same as-of date, different content | The source rank decides; within the same source the new content is a correction and replaces the old. |
| Published holdings resolve companies; the candidate is only aggregated, or resolves no company | Keep the published holdings while their as-of date is not stale; record the attempt; when they become stale, publish the candidate and show the loss of company coverage in the panel and the reports. |
| No acceptable answer | Keep the published state with its age and the failure in the panel. A failed attempt never changes `fetched_time`. |
| A manual profile was removed and no source answers | The manual profile is gone at once; the security stays without a profile (`UNCLASSIFIED`) until a source answers. |

5. **Publish, in one transaction per security**: lock the config row (`SELECT … FOR UPDATE`), re-read it and the
   published profile, and discard the candidate as `SUPERSEDED` when the `identity_stamp` changed, a manual profile or
   file was published meanwhile, or the replication or proxy decision changed. Otherwise create the new `equity_issue`
   and listing rows, delete the old child rows, replace the profile, write holdings and weights. A failure at one
   security leaves the others published; a failure inside the transaction leaves the old state complete.
6. Clear `refresh_requested_time` when the security reached a final outcome: published, unchanged, or every source
   answered `NOT_FOUND`, `REFUSED` or `INVALID`.

**Content hash** — SHA-256 over the `fund_holding` rows sorted by ISIN, else by the smallest listing key, each with its
net weight after merging rows of one issue, followed by the sector weights sorted by sector value. A changed
`provider_value_map` entry or a new canonical sector changes it.

**Recomputation.** A changed sector, merge or company key of an issue recomputes, without network, the weights,
`quality`, `content_hash` and `computed_time` of every profile that references the issue — funds through
`IDX_FundHolding_Issue`, direct equities through `id_equity_issue`, and the proxies that copy them — one transaction per
profile. `fetched_time` keeps the time of the download. Before the first recomputation the affected profiles get
`recompute_pending = 1` in the transaction that changed the issue; each recomputation clears its flag, and every run of
§8 first completes the flags left by an interrupted run. A report never shows the old and the new sector of one issue
next to each other without marking the profile as pending.

**Identity.** `identity_stamp` is the SHA-256 over ISIN, currency, stock exchange (MIC), ticker, `productLink`,
`issuer_ref`, `idLinkSecuritycurrency`, formula, the `security_derived_link` rows, and the intraday connector and its
symbol. `SecurityJpaRepositoryImpl.afterSave` (`:1084`) recomputes it next to `deleteFundamentalsWhenIdentityChanged`
(`:1153`), the existing model for discarding identity-dependent data. When it changes: the automatic profile, the
attempts and the dependent proxy profiles are deleted, a manual profile or file and the proxy decision stay published
with `needs_confirmation = 1` and a note in the panel and the reports, and the security is enqueued. A late answer
requested for the old identity is `SUPERSEDED` in step 5.

**Retries.** `retry_count` rises on `TRANSIENT_FAILURE` and returns to 0 on every other outcome. It orders and reports,
it never blocks. `next_due` is the next run after `TRANSIENT_FAILURE`, and the refresh period of §8 after `NOT_FOUND`
or `REFUSED`, so a missing profile is asked weekly while a known gap is not asked again every week. A keyless
Eulerpool 401 is `REFUSED` for that instrument; with a key, 401 or 403 stops the source for the rest of the run and
does not raise `retry_count` (§3.3). *Refresh now*, a new `issuer_ref` and a new proxy reset the count and set
`refresh_requested_time`; they bypass `next_due` and the age gate of §8.

### 6.7 Private securities

- A private direct equity has no ISIN or ticker after `clearUnusedFields()` (§5.2) and never becomes an
  `equity_issue`. Its sector comes from a manual profile of its owner; without one it is `UNCLASSIFIED`. In the
  look-through it is its own row of type `PRIVATE_POSITION`, keyed by its `id_securitycurrency`, never merged with
  another row by name.
- A private fund takes `MANUAL`, `HOLDINGS_FILE`, `DERIVED` or a `PROXY` to a global security or to another private
  security of the same tenant. No network connector supports it.
- A private holdings file links its rows to global issues **only through a valid ISIN**. A new ISIN creates an issue
  with that ISIN alone: no name, no sector, no country, no listing from the file. The file's name and sector stay on
  that fund's `fund_holding` row (`file_name`, `file_sector`); `file_sector` applies only within that fund and only while
  the issue has no canonical sector. A row without a valid ISIN stays unidentified in that fund.
- The file's texts never reach a global row, the administrator's public conflict list or another tenant's report and
  export. Deleting the tenant removes them with the private security (§5.11).
- An administrator's holdings file of a **global** fund is a public source: its names fill a `NULL` issue name, its
  sector column becomes an observation of source `HOLDINGS_FILE` (§6.3), and its listings are attached.
- A published `HOLDINGS_FILE` keeps its `fund_holding` weights fixed until the next import or its removal, while its
  sector weights follow every change of a public issue's sector (*Recomputation*, §6.6).

---

## 7. Reports

### 7.0 Valuation, amounts and rows

All amounts are in the main currency and computed in the backend. Every report of this section uses one valuation
path, whatever the cash option:

1. The position list of `SecurityPositionSummaryReport` for the tenant, or for one portfolio through the variant that
   passes `idPortfolio` to `createGroupsAndCalcGrandTotal` (`SecurityPositionSummaryReport.java:309–310, 338–343`), with
   `includeClosedPosition` and `untilDate` meaning the same as there.
2. The cash accounts of that scope added once through `addCashaccountAsASecurity(tenant, positions, currencyMap,
   idPortfolio)` (`SecurityGroupByBaseReport.java:190`). A portfolio with cash only is a valid input.
3. Exchange rates by the cutoff policy of `SecurityGroupByAssetclassWithCashReport.reportExchangeRates`
   (`:87`: rates up to the cutoff, also on non-trading days, non-finite or non-positive rates dropped). The policy is
   moved into a protected method of `SecurityGroupByBaseReport` that both reports call. `ReportHelper.getReportExchangeRate`
   (`ReportHelper.java:143–164`) throws on a missing historical rate and is not used here, so switching *include cash*
   can never change how a security is valued.
4. A position whose rate is missing keeps `priceMissing = true` (`SecuritycurrencyPositionSummary.java:36`) and the
   amount 0; every answer carries the number and the names of such positions.
5. Then securities and cash are separated. *Include cash* changes only the `CASH` row, the denominator and the figures
   derived from it.

For security position `j`:

- `V_j = accountValueSecurityMC`, read from the field, not the getter: `getAccountValueSecurityMC()` rounds
  (`SecurityPositionSummary.java:429–431`), and every sum and check of this section runs before rounding. For a
  non-margin instrument `V_j` equals `valueSecurityMC` (`SecurityPositionSummary.java:734–737`); for the cash
  pseudo-securities (`id < 0`) `valueSecurityMC` is set to 0 afterwards (`:749–753`) and only `accountValueSecurityMC`
  keeps the balance.
- `L_j = leverageFactor` of the held instrument; `B_j = V_j × L_j` (`securityRiskMC = valueSecurityMC ×
  leverageFactor`, `SecurityPositionGroupSummary.java:142–143`).
- **Margin instruments** (`isMarginInstrument()`: CFD, Forex): their account value and their position value differ
  (`SecurityPositionSummary.java:727–737`). They are not classified; `V_j` enters once, without leverage, as the row
  `OUTSIDE_CLASSIFICATION`, in the denominator and in the rows alike.
- `w_jk` = the published weight of sector `k`.
- **Attribution** `A_jk = B_j × w_jk`. A negative leverage attributes the sectors and companies short.
- **Leverage residual** `R_j = V_j − B_j`, one summable amount in the row `LEVERAGE_RESIDUAL`, so that the rows of a
  position sum to `V_j`. It is a computed difference, labelled as such, not a measured collateral holding.
- A closed position with `V_j = 0` contributes no row, no source and no rank.

Every answer carries `percentage` in percentage points as `amount × 100 / denominator`, like
`SecurityPositionSummary.shareOfTotalPercentage`. A percentage may be negative or above 100 — GT already reports
200 % and −100 % for securities of 10 000 and a CFD of −5 000 (`SecurityPositionShareOfTotalTest.java:22–39`). With a
denominator ≤ 0 the amounts stay and the percentages are `null`, as in `calcShareOfTotalPercentages`. Stored weights
stay fractions.

Every row carries a `rowType` (`ReportRowType`, §4) separate from its optional `sector` or issue, because cash, the
leverage residual, a fund remainder, a macro group and a company are different kinds of row.

Every answer carries the as-of range of the profiles used and, beside the range, the number and value of positions
with an undated or stale profile, with *replication unconfirmed*, and with `needs_confirmation`. For a past `untilDate`
it carries a translated note that today's classification and composition were used — a field of the answer, resolved
through NLS, so every client shows the same sentence.

### 7.1 Sector group in the existing group-by table (stage 1)

- **Group key** `SectorGroup` (§4), on the gross shares `|w_k| / Σ_k |w_k|` of the profile, with `UNCLASSIFIED` as one
  of the buckets: the bucket with the largest share is the group when it is **unique** and its share is at least
  `gt.sector.dominant.min` (default 0.5); otherwise `DIVERSIFIED`. Without a profile the group is `UNCLASSIFIED`.
  Examples: a technology ETF is `TECHNOLOGY`; a world ETF with 27 % technology is `DIVERSIFIED`; 50 % technology and
  50 % energy is `DIVERSIFIED`; 10 % technology and 90 % unclassified is `UNCLASSIFIED`; a mixed fund with 60 % bonds
  is `NON_EQUITY`.
- **Backend**: `SecurityGroupBySectorReport extends SecurityGroupByBaseReport<SectorGroup>` overriding
  `getGroupValue(Security)` (`SecurityGroupByBaseReport.java:222`) with a map of group keys preloaded per run.
  `createAndCalcGrandTotal` sorts group keys through `Comparable` (`:124–126`), so the enum keeps the order of §4 —
  a `String` key would sort `DIVERSIFIED` between the sectors. Like the base grouping, it adds no cash
  pseudo-securities. `SecurityaccountResource.getDynamicGroupReport` creates the base class itself
  (`SecurityaccountResource.java:478–481`) and cannot carry the map; the resource creates a new
  `SecurityGroupBySectorReport` per request and autowires it, as `getAssetclassSubCategoryReport()` does (`:484–487`),
  so the preloaded map is isolated per request.
- **Per row**: `securityaccount.base.table.ts` groups the flat list through `getGroupValue(security)` (lines 247 and
  252) and keys the group through `getGroupValueFromGroupRow` (line 275); `translateGroupValues` translates
  `groupField`. Sector is not a property of `Security`, so `SecurityPositionSummary` gets a field `sectorGroup` that
  the report fills, and the group strategy gets `getGroupValueOfPosition(summary)` — defaulting to
  `getGroupValue(summary.security)` — which the calls of lines 247 and 252 use. The report fills `sectorGroup` and the
  group key from the same lookup, so both are the same NLS key. Nothing report-specific is written into `Security`.
- **REST**: segment `sector` at tenant, portfolio and security-account scope next to the `subcategorynls` endpoints in
  `rest/SecurityaccountResource.java`.
- **Frontend**: `SecurityaccountSectorGroup extends SecurityaccountGroupBaseDynamic<string>`, constant `GROUP_BY_SECTOR`
  in `securityaccount/model/security.account.group.ts`, an entry in the `groupMapping` of `securityaccountTable.ts`, the
  NLS key. The menu entry reads *Dominant sector*, so it is not mistaken for the split allocation of §7.2.

### 7.2 Sector allocation report (stage 1)

- Rows: `amount_k = Σ_j A_jk` per sector (including `NON_EQUITY` and `UNCLASSIFIED`), `LEVERAGE_RESIDUAL = Σ_j R_j`,
  `OUTSIDE_CLASSIFICATION`, and with *include cash* the `CASH` row with the balances.
- Denominator: the securities `Σ_j V_j` (default), or with *include cash* the securities plus the cash accounts. All
  rows sum to the chosen denominator before rounding, and the securities total equals the securities part of
  `SecurityGroupByAssetclassWithCashReport` for the same scope and date. The sector rows are not the groups of §7.1:
  the group-by table puts a position in one group, the allocation splits it.
- Grouping: eleven sectors, or the three macro groups.
- **Drill-down**: per sector the contributing positions with `V_j`, `L_j`, `w_jk` and `A_jk`, the composition kind and
  sector assignment of each (`CANONICAL`, `PROVIDER` with the provider's taxonomy, `MANUAL`, `CATEGORY_ESTIMATE`),
  and the marks *replication unconfirmed* and *proxy* with the target's name.
- **Coverage line**, weighted by the gross contributions `|B_j × w_jk|`, with cash, the leverage residual and the
  margin row shown separately and outside the weighting: (a) the share with an economic sector; (b) within (a), the
  share assigned canonically; (c) within (a), the share from a category estimate; (d) `NON_EQUITY`; (e) `UNCLASSIFIED`.
- **Chart**: pie chart of the displayed rows while every one of them, including cash and the residual, is
  non-negative; a horizontal bar chart as soon as one is negative; no chart when the total is 0.
- **Backend**: `SectorAllocationReport` returning `{rows[{rowType, sector, amount, percentage, contributions[]}],
  denominator, coverage, asOfFrom, asOfTo, undatedOrStale, unconfirmed, priceMissing, historyNote}`. **REST**:
  `GET /api/securityaccount/tenantsectorallocation` and `/{idPortfolio}/portfoliosectorallocation` with
  `includeClosedPosition`, `untilDate`, `includeCash`, `macroGroups`.
- **Frontend**: parent with `<signal-dynamic-form>` for the parameters — a new `<dynamic-form>` fails
  `frontend/src/signal-form.ratchet.spec.ts`, which allows only the files of its fixed `REACTIVE_FORM_FILES` inventory
  (`:11`, checked at `:301`) — and a child table extending `TableConfigBase` with row expansion for the drill-down
  (`frontend/CLAUDE.md`); values through `ColumnConfig` / `DataType`; chart through `ChartDataService.sentToChart` →
  `shared/chart/component/chart.general.purpose.component.ts`. The as-of figures and the history note appear below
  the table.

### 7.3 Look-through of companies (stage 2)

For every security position `j` with `B_j = V_j × L_j` and, for a fund, `I_f = Σ fund_holding.weight`,
`N_f = non_equity_weight` of its published profile, the following amounts are disjoint and sum to `V_j`:

| Row | Amount | Example, fund of 1 000 CHF |
|---|---:|---:|
| Identified issues, also those without a sector | `B_f × w_{f,c}` each, together `B_f × I_f` | 500 |
| `FUND_REMAINDER` of this fund | `B_f × (1 − I_f − N_f)` | 100 |
| `NON_EQUITY` of this fund | `B_f × N_f` | 400 |
| `LEVERAGE_RESIDUAL` | `V_f − B_f` | 0 |
| **Sum** | **`V_f`** | **1 000** |

The example fund holds 500 CHF identified shares, 100 CHF unidentified shares and 400 CHF bonds. With `L = −1` the
same fund gives −500, −100 and −400 as contributions and +2 000 as residual, together again 1 000 CHF. A fund with
only an aggregated profile has `I_f = 0`; its `N_f` is still shown. A fund without a profile is 1 000 CHF of
`FUND_REMAINDER`. A public direct equity is `B_j` on its issue plus its residual; a private direct equity is a
`PRIVATE_POSITION` row; a direct equity without a usable identity is its own `FUND_REMAINDER`-like row labelled
*not identified*. A margin position is `OUTSIDE_CLASSIFICATION`, cash is `CASH`.

For each `equity_issue` `c`, grouped by `company_key` where set:

- direct: `D_c = Σ B_j` over positions whose security has the issue's ISIN, else one of its listings — every GT
  security of that ISIN counts, not only the one `id_securitycurrency` points to;
- through fund `f`: `F_{c,f} = B_f × w_{f,c}` (`fund_holding`);
- total `T_c = D_c + Σ_f F_{c,f}`, percentage of the chosen denominator (securities, or securities plus cash — the
  default here, as companies are a share of the whole portfolio).

A known ISIN without a sector counts as identified here and as `UNCLASSIFIED` in the sector view; the two coverages
are computed separately.

- **Rows**: companies by `T_c` descending with ISIN, canonical sector, country, logo (`instrument_logo` by ISIN through
  `uk_instrument_logo_isin`, which also covers constituents that are no GT security), number of sources; the expansion
  shows `D_c`, every `F_{c,f}` and, for a grouped company, each ISIN with its sector — a group whose issues carry
  different sectors is marked. A fund with a fund remainder appears as a non-summed header row over its identified
  part and its remainder. The closing rows are the fund remainders, `NON_EQUITY`, `LEVERAGE_RESIDUAL`,
  `OUTSIDE_CLASSIFICATION` and `CASH`. All summed rows together equal the denominator, checked before rounding.
- **Ranking**: the top ten, the largest company and the overlap use the same company grouping. Ranks count only
  companies with a positive net total `T_c`; companies with a negative net total are listed in their own block *net
  short* below.
- **Company key**: for ISINs with prefix `US` or `CA`, characters 3–8 (the CUSIP issuer number), so Alphabet A
  (`US02079K3059`) and C (`US02079K1079`) join. It is a proposal with `company_key_origin = CUSIP_ISSUER`; the
  administrator can set a key (`MANUAL`) or split a proposed group (`MANUAL_SPLIT`, key `NULL`). Without a key every
  share class is its own row, and such rows are labelled *listing* (`rowType = LISTING`), not *company*, so the figure
  *largest company* does not claim more than it knows.
- **Overlap matrix** of the held funds with a composition, measured on the compositions before the product leverage:
  `Overlap(A, B) = Σ_c min(w_{A,c}, w_{B,c})` over companies, after summing each fund's weights per company first —
  a fund holding class A and another holding class C of the same confirmed company overlap fully at company level.
  The cell shows `min(I_A, I_B)`, the bound the overlap cannot exceed, and the five largest common companies. A fund
  with a negative `fund_holding` weight is *not comparable* in this stage; a pair where either fund has `I = 0` shows
  *no comparable data*, never 0 %.
- **Concentration figures** above the table, on the same denominator as the table and never scaled up to the
  identified part: share of the ten largest companies, the largest company with its number of sources, the largest
  sector, coverage (a) sector and (b) companies identified. An aggregated sector profile raises (a), never (b).
- **First installation.** With the default sources `derived,yahoo` no source delivers single holdings: the sector view
  can be well filled while the look-through shows direct equities and fund remainders only. The look-through then
  shows a hint, with links, to the holdings import of the sector panel and to the holdings sources an administrator
  can enable (§8). *0 % identified* is shown as missing data, never as *no overlap*.
- **Acceptance example**: share A for 1 000 CHF, ETF 1 for 6 000 CHF holding A at 5 %, ETF 2 for 3 000 CHF holding A at
  8 %. Row A: 1 000 direct, 300 from ETF 1, 240 from ETF 2, total 1 540 CHF = 15.4 % of the securities; with 1 000 CHF
  cash and *include cash*, 14.0 %. The origin rows stay the same, the sum of all rows equals the denominator, and the
  result does not depend on the order in which the funds were imported.

**REST**: `GET /api/securityaccount/tenantlookthrough`, `/{idPortfolio}/portfoliolookthrough`, and
`.../lookthroughoverlap`. **Frontend**: one view *Look-through* (DE *Durchblick*) with the tabs *Sectors* (§7.2),
*Companies*, *Overlap*; *Countries* follows in stage 3.

---

## 8. Task and configuration

- **Feature switch** `gt.use.sector`, built exactly like `gt.use.algo`:
  - `application.yaml` gets `gt.use.sector: false` next to `algo` and `alert`; `FeatureConfig`
    (`@ConfigurationProperties(prefix = "gt.use")`) gets the field `sector` with `isSector()`, and
    `getEnabledFeatures()` adds `FeatureTypeGT.SECTOR` when it is `true`. The default stays `false` until stage 1 is
    complete; the release that ships stage 1 sets it to `true`.
  - Frontend: `FeatureType.SECTOR` in `frontend/src/app/lib/login/model/configuration-with-login.ts` (compared by name
    through `prepareUseFeatures`) and `GlobalparameterService.useSector()`.
  - While it is `false`: the menu entries of §7, the group-by entry *Dominant sector*, the sector panel and the admin
    views of §9 are hidden; the sector REST endpoints answer 404; `SecuritySectorLoadTask` returns at once without a
    request; `SecurityJpaRepositoryImpl.afterSave` enqueues nothing and computes no identity stamp. The tables exist and
    stay empty; their export definitions export nothing.
  - The switch is independent of `gt.sector.sources`: the switch decides whether the feature exists in a deployment,
    the source list which network sources it may ask.
- `TaskTypeExtended.SECURITY_SECTOR_LOAD = (byte) 58`, the next free value after `UDF_USER_SUGGEST_VALUES (57)` (70–79
  are reserved for unofficial tasks), with the mirror in `frontend/src/app/shared/types/task.type.extended.ts` and the
  NLS key in EN and DE in the same commit.
- `task/exec/SecuritySectorLoadTask.java` like `FundamentalDataLoadTask`: `@Scheduled(cron =
  "${gt.sector.load.cron:0 43 4 * * SUN}", zone = BaseConstants.TIME_ZONE)`, `TaskDataExecPriority.PRIO_VERY_LOW`,
  `getAllowedEntities() = ["", "Security"]`. A run that finds another sector load running ends at once, as
  `FundamentalDataLoadTask.anotherRunIsRunning` (`:102–106`) — which ends a single-security request without trace when
  it arrives during the weekly run. Here the request is kept in `security_sector_config.refresh_requested_time`, and
  every run, full or single, also processes every security with that time set (§5.4).
- **Steps** of a run: pending recomputations (§6.6); derived profiles; fund compositions of due securities; network
  classification of due issues (§6.3); recomputation of the affected profiles; removal of unreferenced issues (§5.2).
- **Failure**: the task ends as failed when a source that was asked had at least one attempt and no usable outcome, or
  was stopped by a refused key — the condition of `FundamentalDataLoadTask` (`usable == 0 && failed > 0`, or
  `stopReason`). A source without a candidate leaves the task green; per-instrument `REFUSED` answers count as answers.
- The task is weekly and is not one of the daily jobs that enqueue through `DailyRunGuard`; `DailyRunCatchUp` does not
  make up a missed run, and the refresh gate below picks up whatever the missed run left due.
- **Enqueue on change**: saving a security whose identity stamp (§6.6), asset class or `leverageFactor` changed, or
  setting a proxy, a replication or an issuer reference, sets `refresh_requested_time` and enqueues
  `SECURITY_SECTOR_LOAD` with that security as `idEntity`, in `SecurityJpaRepositoryImpl.afterSave` next to the
  existing `TaskDataChange` entries. A security moved to a bond asset class does not keep its equity composition until
  the next refresh window; one that became unusable as a proxy target invalidates its dependants at once (§5.5).
- **Scope**: active on the reference date and in a watchlist or with a transaction — the predicate of the fundamental
  load, not its query. `SecurityFundamental.findScopeIds` is limited to direct equities and is not reused. The
  instruments are every type the model classifies: direct equities, ETFs, mutual funds, pension funds and issuer risk
  products, plus the proxies they reference, also when a proxy is not held itself.
- **Refresh gate**: a security is due when it has no profile and its `next_due` has passed, when
  `refresh_requested_time` is set, or when its profile is older than its period. Three `globalparameters` rows
  (`property_int`, `input_rule = 'min:1,max:3650'`), each with a constant in `GlobalParamKeyDefault`, an accessor in
  `GlobalparametersJpaRepositoryCustom` and an NLS key, as `backend/CLAUDE.md`, *Globalparameters*, requires:
  - `gt.sector.refresh.fund.holdings.days` (default 7) — funds whose published composition kind is `HOLDINGS`, or that
    have a holdings source that supports them;
  - `gt.sector.refresh.fund.other.days` (default 30) — every other fund and issuer risk product;
  - `gt.sector.refresh.equity.days` (default 180) — equity issues, also constituents without a direct position.
- **Properties** in `application.properties`:
  - `gt.sector.load.cron` — `-` disables the schedule. `util/shellscripts/gtcronrandom.sh` randomizes a single
    weekly key today (`WEEKLY_KEY="gt.fundamental.load.cron"`, Saturday 03:00–04:59 UTC); `randomize_weekly` is
    generalised to a list of weekly keys, each with its shipped default and its day, and `gt.sector.load.cron` is
    added with a Sunday window. The default in the script mirrors the one in `application.properties`.
  - `gt.sector.sources=derived,yahoo` — the full set is `derived, findb, yahoo, eulerpool, ishares, xtrackers, spdr`.
    The list governs network sources only: with an empty list no external request is made, scheduled or manual, while
    derived profiles, manual distributions, holdings imports, recomputations and the removal of unreferenced issues
    keep working.
  - `gt.sector.findb.dir`, `gt.sector.max.age.days=120`, `gt.sector.classify.max.per.run=500`,
    `gt.sector.dominant.min=0.5`, `gt.sector.holdings.file.max.rows=5000`,
    `gt.sector.holdings.file.max.new.issues=2000`, `gt.sector.holdings.tenant.max.rows=20000`,
    `gt.sector.file.max.bytes=20971520`, `gt.sector.file.max.unzipped.bytes=104857600`. `gt.sector.dominant.min` is a
    fraction and stays a property: `globalparameters` has no double column.

---

## 9. Administration and editing UI

1. **Provider mapping** (`ROLE_ADMIN`) — `provider_value_map` rows and every unmapped `(source, dataset, key)` and
   unresolved exchange from `security_sector_attempt`, with affected securities and summed weight; assigning
   re-maps the observations or re-queues the funds (§5.1).
2. **Classification conflicts** (`ROLE_ADMIN`) — `equity_issue` rows with `sector_check = CONFLICT`, each with the
   competing source, raw key and date from `equity_issue_observation`, and the actions confirm or set manually with a
   reason; issues with `merge_blocked = 1` and blocked listings with the conflicting decisions. Setting or splitting a
   company key happens here too. Observations that come only from private files never appear here.
3. **Replication confirmation** (`ROLE_ADMIN`) — funds with replication `UNKNOWN` whose holdings are published, sorted
   by held market value over all tenants, with the name rule's verdict and the actions *physical*, *synthetic*, choose
   proxy.
4. **Sector panel of a security**, for securities the caller can read (§5.10) — published profile (source, composition
   kind, sector assignment, proxy target and its original source, replication with origin, quality, as-of, published,
   fetched, computed, coverage, weights, top constituents), the last outcome per source and dataset, the marks
   *replication unconfirmed* and *needs confirmation*, and the warning of §6.5 for a short product with leverage
   factor 1. Actions:
   - administrator, any global security: set the issuer reference, confirm replication, choose a proxy, refresh now;
   - administrator for a global security, the owning tenant for its private security: enter a manual distribution
     with a mandatory reason, import a holdings file (§6.1), remove the manual profile or the imported file (which
     starts a refresh), confirm after an identity change;
   - the owning tenant for its private security: choose a proxy under the conditions of §6.5;
   - for a public direct equity the panel edits the sector of its `equity_issue` (administrator), which applies to
     every listing and fund at once; there is no separate distribution.
   A manual profile and an imported file record `manual_id_user`, `fetched_time` and the reason; the panel shows them.

---

## 10. Verification

**Pure tests** with fixed inputs, no database:

- the four mixed-fund cases of §6.4 (48 / 40 / 12 twice, 60 / 40 / 0, 0 / 100 / 0); an equity-sleeve list without
  `p_stock` is `INSUFFICIENT`;
- the 130/30 fund: accepted, sum 1, quality `PARTIAL` at 18.75 %; +20 % / −20 % unknown rows are `PARTIAL`;
- a complete list of 100.5 % is scaled once; a complete list outside the band is `INVALID`; a negative remainder of a
  partial list is `INVALID`;
- an issuer `PARTIAL` answer is selected before a Yahoo `VALID` one; an older first source is skipped in favour of a
  newer second one; every row of the decision table of §6.6;
- the dominant-group examples of §7.1;
- the look-through rows of §7.3: the mixed fund closes on 1 000 CHF; with `L = −1` contributions of −1 000 and a
  residual of +2 000 give 1 000 CHF; the example of 1 540 CHF in every import order;
- the overlap: two funds without common issues give 0, never a negative value; a fund with a negative weight is *not
  comparable*; share classes of one company give 100 % company and 0 % issue overlap.

**Integration tests** against the MariaDB test database with `@GTIntegrationTestContext`
(`grafioschtrader-server/src/test/java/grafioschtrader/rest/GTIntegrationTestContext.java`) and synthetic provider
files:

- a direct equity, a local holdings import and an aggregated profile give one reconciled sector view; a historical
  foreign-currency position values the same with and without *include cash*; a second portfolio and a cash-only
  portfolio check the scope;
- two listings that later receive an ISIN merge in both import orders, and re-importing the first file creates no
  second issue; conflicting manual decisions block the merge;
- a private security without identifiers keeps its manual profile local; two tenants: tenant A imports a private file
  with an ISIN tenant B holds and a different name — B's report, the public conflict list and B's export stay
  unchanged; after deleting A, its texts are gone and B's public classification stays;
- an interrupted publication leaves no partial composition; a manual decision saved during a download wins; the next
  run completes pending recomputations;
- two valid files together exceed the daily row budget and the second is rejected whole;
- export, restore into an empty test database and account deletion pass the two-tenant case with no orphaned
  reference.

**Acceptance slice** for the implementation: a direct SIX share, a physical world ETF holding the same share, a second
ETF, a mixed fund, a US ETF, a swap ETF with proxy, a CH fund without a source (manual holdings file); plus colliding
tickers, one ISIN on two exchanges, an incomplete top list and a failed refresh.

---

## 11. Stages and implementation steps

| Stage | Content | Steps |
|---|---|---|
| 1 | Sectors with persisted fund composition: §4–§6, §7.0–§7.2, §8, §9 | 1a–1k |
| 2 | Look-through of companies, company key, overlap matrix, concentration figures (§7.3) | 2a, 2b |
| 3 | Countries (§11.4) | 3a |

The steps are done one after another, each by an agent that starts without the context of the previous one. A step
is complete in itself: it compiles, it leaves the application working with `gt.use.sector=false`, and it is committed
before the next step starts.

### 11.1 Rules for every step

- **Start**: the first row of §11.2 is the next step. Read §1, the sections the step names, and the last commit found
  by `git log --grep "Sector step" -1 --stat`, which shows what the step before delivered. Re-verify every
  `file:line` and method name the step relies on against the tree; this document is a plan, the code is the truth.
- **Branch**: none. Work on `master`.
- **Switch**: `gt.use.sector` stays `false` in `application.yaml` until step 1k. Every new REST endpoint, menu entry,
  scheduled run and save hook checks it from the moment it is written (§8).
- **Migration**: every schema change of any step is appended to `V0_40_8__yahoo_cboe_bzx_code.sql` and to the test
  migration `V28__sector_classification.sql`, idempotent as the root `CLAUDE.md` requires. A database that already ran
  the earlier content gets its checksum repaired.
- **Formatting**: never run `mvn spotless:apply` without `-DspotlessFiles`; keep new lines within 120 characters.
- **Tests**: only the tests the step lists, as pure functions over real objects or as integration tests against
  `grafioschtrader_t` with `@GTIntegrationTestContext`. No Mockito. Tests are written in the step; they run when the
  user asks for it.
- **Done**: `cd backend && mvn clean install -DskipTests` ends with zero compiler `[WARNING]` lines; a step that touches
  the frontend also passes `cd frontend && npm run build` and `npm run format:check`.
- **Commit**: one commit per step, message `Sector step <id>: <summary>`, ending with the attribution line. The
  commit is made when the user agrees. The commit prefix makes the whole feature revertible newest first with
  `git revert`; a revert of 1a additionally drops the new tables in every database that applied them and repairs the
  checksum of `V0_40_8`.
- **Specification**: at the end of the step, as the `specification` skill requires for staged delivery: refresh the
  *Code baseline* line, remove the finished step's rows from §11.2 and §11.3, and remove the rules that only that step
  needed. Rules a later step still implements stay. The updated specification is part of the step's commit. After
  step 3a the specification is deleted, the gt-user-manual pass done first.

### 11.2 Steps

Step 1a introduces the switch on both sides (§8), the enums of §4 and §5.9, `economic.sector.ts` and the NLS keys.
It creates the nine tables with their seeds in `V0_40_8` and `V28` (§5.12), the entities and repository interfaces.
Apply the `new-entity` skill to export definitions, `OMITTED_TABLES`, limit names and seeds (§5.11).

| Step | Content | Needs |
|---|---|---|
| 1a | Foundation with the feature disabled (§4, §5, §8) | Provider keys of §5.1 |
| 1b | Calculation core as pure functions in `grafioschtrader-common`: the records of §6.1, answer → published weights (§6.4: completeness rule, holdings, aggregated, balance, quality), content hash (§6.6), dominant group (§7.1). Pure tests of §10: the four mixed-fund cases, 130/30, band, negative remainder, `INSUFFICIENT`, dominant-group examples. | 1a |
| 1c | Identity and equity classification: identity resolver with ticker normalisation (§6.2), merge and its blocking (§5.2), listings and observations (§5.3), canonical sector with check and scheduling (§6.3), re-mapping on a new `provider_value_map` row (§5.1); connectors `FinanceDatabaseSectorConnector`, `EulerpoolSectorConnector`, `YahooSectorConnector`. Integration tests: merge in both import orders with re-import, conflicting manual decisions block the merge. | 1b |
| 1d | Publication: `security_sector_config` creation and identity stamp in `SecurityJpaRepositoryImpl.afterSave` (§5.4, §6.6), `SectorProfileService.refresh` with fetch outside the transaction, selection, decision table, locked publication, recomputation with `recompute_pending`, retries (§6.6); public direct equities (`composition_kind = ISSUE`, §5.5); connectors `DerivedSectorConnector`, `YahooCompositionConnector`, `EulerpoolCompositionConnector` (§6.1). Pure tests of the decision table; integration tests: interrupted publication leaves no partial state, a manual decision saved during a download wins. | 1c |
| 1e | Replication, proxies, derived instruments (§6.5), private securities (§6.7), manual distribution, holdings file import with format, error lines, size limits and daily budget (§6.1, §5.11), invalidation of dependent proxy profiles (§5.5). Integration tests: two-tenant private file case, two files exceeding the daily row budget. | 1d |
| 1f | Task and configuration (§8): `TaskTypeExtended.SECURITY_SECTOR_LOAD` with frontend mirror and NLS, `SecuritySectorLoadTask`, the three `globalparameters`, the properties, enqueue on change, `gtcronrandom.sh`. Integration test: the next run completes pending recomputations. | 1e |
| 1g | Report backend (§7.0–§7.2): the cutoff exchange-rate policy moved into `SecurityGroupByBaseReport`, `SecurityGroupBySectorReport` per request, `SecurityPositionSummary.sectorGroup`, `SectorAllocationReport`, the REST endpoints. Integration tests: reconciled sector view of a direct equity, a holdings import and an aggregated profile; the same valuation with and without *include cash*; second portfolio and cash-only portfolio. | 1f |
| 1h | Report frontend (§7.1, §7.2): group strategy `getGroupValueOfPosition`, `SecurityaccountSectorGroup` and menu entry *Dominant sector*, allocation view with `<signal-dynamic-form>`, drill-down table and chart, all behind `useSector()`. | 1g |
| 1i | Sector panel and administration (§9): REST endpoints with `SectorAccessService` (§5.10) and the four views in the frontend. | 1h |
| 1j | iShares, Xtrackers and SPDR connectors (§3.2, §3.8, §6.1) and parser tests on synthetic fixtures | 1i |
| 1k | Release of stage 1: export, restore and account deletion in the two-tenant case without orphaned references (§10); gt-user-manual pages through the `update-user-manual` skill, including the admin documentation per source (§3.10); `gt.use.sector: true`. | 1j |
| 2a | Look-through backend (§7.3): row arithmetic as pure functions with the tests of §10 (mixed fund, `L = −1`, 1 540 CHF in every order, overlap cases), company key administration, overlap, concentration figures, REST endpoints. | 1k |
| 2b | Look-through frontend: the view *Look-through* with the tabs *Sectors*, *Companies*, *Overlap*, the first-installation hint. | 2a |
| 3a | Countries (§11.4), backend and frontend tab. | 2b, Q7 for the region tab |

### 11.3 State after each step

| Step | State |
|---|---|
| 1a | Empty tables, entities, enums, switch off; the application behaves as before. |
| 1b | Tested calculation core, not yet called by any service. |
| 1c | Equity issues can be created, merged and classified by a service call; no fund is published yet. |
| 1d | `refresh(Security)` publishes profiles of equities and of funds with Yahoo or Eulerpool data. |
| 1e | Every instrument type of §3.1 resolves; manual data and files can be written through the service. |
| 1f | The weekly run fills the tables when the switch is on. |
| 1g | The sector reports answer over REST. |
| 1h | Users see the dominant-sector grouping and the allocation view when the switch is on. |
| 1i | Administrators and owners maintain the data in the UI. |
| 1j | Issuer files are the first composition source. |
| 1k | Stage 1 released and documented, switch on. |
| 2a, 2b | Look-through released. |
| 3a | Countries released. |

### 11.4 Countries (stage 3)

The country of a company is the **issuer's country** as a source states it — FinanceDatabase `country`, Eulerpool
profile `country` — stored in `equity_issue.country_code` with `country_source`. Use iShares `countryOfRisk` only
when no other source names a country and mark it as the location of risk. A public direct equity
takes its issue's country, else `Security.issuerCountry` (filled for 286 of 289 direct equities); a fund's countries
come from its constituents — its own `issuerCountry` is the domicile (IE, LU), never its country distribution. A fund
without composition and an issue without country count as *unknown country*, a row separate from the fund domicile.
Country tab first; the region tab follows the decision of Q7.

---

## 12. Open questions

| # | Question | Notes |
|---|----------|-------|
| Q1 | Eulerpool terms for storing holdings | Verify the installation’s permitted storage and display (§3.10). |
| Q2 | Which issuer connectors after iShares, Xtrackers and SPDR? | By holdings: UBS (21 active, `productLink` on www.ubs.com 19), Vanguard (5), ProShares (15, all proxies), Invesco. |
| Q3 | Machine-readable replication for Xtrackers and SPDR | Use issuer product data as in §3.2 for iShares. |
| Q4 | Industry level | Needs a licence-clean list (§4). |
| Q5 | CFDs on a single stock | No CFD carries an underlying link today; a link and a decision how a margin position's exposure enters the reports would let them leave `OUTSIDE_CLASSIFICATION`. |
| Q6 | Seeding from `subCategoryNLS` where an installation used it sectorally | `SubCategoryDetector` could drive it; not part of this work. |
| Q7 | Region list for stage 3 | Which regions, and how countries map to them (developed / emerging, continents). |
| Q8 | Later extensions | A read-only MCP tool returning the DTOs of §7.2 and §7.3 from the same report classes, tenant from the token; a watchlist column with the canonical sector of a direct equity; sectors of bond issuers; recursive funds of funds (multiplying path weights, stopping at cycles with a visible remainder); separate long and short overlap; `company_key` from GLEIF outside the US (an LEI has 20 characters and fits the column). |
