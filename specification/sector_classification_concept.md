# Sector Classification and Portfolio X-Ray

**Code baseline:** backend 0.40.3, highest Flyway script `V0_40_3__performance_benchmark.sql`.

`Assetclass.subCategoryNLS` is a single free-text NLS string. Its Javadoc recommends a geographic reading ("probably
best suited for a geographical breakdown", `Assetclass.java:130`), and the user manual follows that recommendation.
The field can carry only one meaning at a time: an asset class labelled *Global Stocks* answers the geographic
question and loses the sector question. A *Global Stocks* holding may be a broad world-equity ETF or an
information-technology ETF, and no evaluation in GT can tell them apart. Nor can GT tell how much of a portfolio sits
in one company when that company is held directly and inside three ETFs.

The codebase already pays for the missing dimension. `grafioschtrader-common/.../gtnet/model/SubCategoryDetector.java`
and `SubCategoryScheme.java` (`REGIONAL | SECTOR | UNKNOWN`) exist because a GTNet import has to guess by keyword
matching whether a foreign instance used its sub-categories geographically or sectorally.

This specification adds two evaluations built on one data model:

- **Sector allocation** — the share of the portfolio in each economic sector, with funds split by their composition.
- **X-Ray** — the share of the portfolio in each company, direct and through funds, with the origin of every amount.

The central rule is **identity before classification**: a fund source answers *which security with which weight* is
held; GT's own equity classification answers *which sector that security belongs to*. The same company therefore gets
the same sector whether it is held directly or inside funds whose providers use different sector systems.

---

## 1. Decisions

| # | Topic | Decision |
|---|-------|----------|
| 1 | Storage | Side tables (§5). Nothing on `security`: the row is globally shared and an ETF has no single sector. |
| 2 | Taxonomy | A Java enum `EconomicSector` with 11 sectors, the residuals `NON_EQUITY` and `UNCLASSIFIED`, and a macro group per sector (§4). Names through NLS keys. No `sector` table, no GICS codes, definitions or hierarchy. |
| 3 | Identity | Every equity GT classifies — a directly held security or a fund constituent — is one row in `equity_issue`, keyed by ISIN, else by an unambiguous MIC + full symbol. It carries exactly one canonical sector (§6). |
| 4 | Fund composition | Stored per fund as weights on `equity_issue` rows plus the non-equity and unidentified remainder (`fund_holding`, §5.3). The sector profile of a fund is computed from it. A provider's aggregated sector list is the fallback and is marked as such. |
| 5 | Numbers | Weights are `double` fractions of the **whole** instrument (`DOUBLE` columns), rounded only for display — `backend/CLAUDE.md`, *Numeric Types*. |
| 6 | Normalisation | A distribution is scaled to 1 only when the source describes the whole instrument and the raw sum lies within 0.99–1.01. Everything a source does not classify stays visible as `NON_EQUITY` or `UNCLASSIFIED`. |
| 7 | Synthetic and inverse funds | The physical holdings of a swap-based fund are never used: they are the substitute basket. Such a fund takes the composition of a proxy — a physical fund on the same index — and the exposure view applies `Security.leverageFactor` (§6.5). |
| 8 | Provider strings | Mapped in `provider_value_map`, keyed by source, dataset and provider key, with the provider's taxonomy family. A small unmapped weight goes to `UNCLASSIFIED` and is listed for the administrator; only a structural change of a source blocks an answer. |
| 9 | Sources | Opt-in per installation in `gt.sector.sources` (§8). Equity classification: manual → FinanceDatabase → Eulerpool profile → issuer constituent sector → Yahoo. Fund composition: issuer file → Eulerpool holdings → manual holdings file → proxy; aggregated fallback Yahoo, Eulerpool sectors (§3.8). |
| 10 | Observations | Every attempt per security and source is stored with outcome and retry state. Publication is atomic, never replaces a newer as-of date with an older one, and a failed refresh keeps the last published state. |
| 11 | Manual data | Administrator for global securities; the owning tenant for its private securities (`Security.idTenantPrivate`). A reason is mandatory. A manual profile is never overwritten by a feed. No tenant-specific override of a global security. |
| 12 | Reports | Sector group in the existing group-by table, with `DIVERSIFIED` for funds without a dominant sector; a sector allocation report with drill-down; an X-Ray report of companies with origin breakdown; a fund overlap matrix (§7). |
| 13 | Denominators | Every report names its denominator. Sector views refer to the securities; the X-Ray and, on request, the sector view include cash accounts. |
| 14 | History | A report for a past `untilDate` uses the latest published classification and composition and says so. |
| 15 | GTNet, export | Sector data is not exchanged over GTNet. Only manual data travels with "export my data" (§5.8). |
| 16 | `subCategoryNLS` | Unchanged; it keeps its geographic meaning. |
| 17 | Delivery | Three stages (§9): sectors with persisted fund composition; X-Ray of companies and overlap; countries. |

---

## 2. Reference implementations

### 2.1 Ghostfolio

Ghostfolio (github.com/ghostfolio/ghostfolio, read at commit `cea3a9e3`, 2026-11-27) shows sector, country and
top-holding allocations on its *Allocations* page. Its *X-Ray* page is a rule engine with the rule groups account
cluster risk, asset class cluster risk, currency cluster risk, economic market cluster risk (developed / emerging),
regional market cluster risk, emergency fund, fees and buying power (`apps/api/src/models/rules/`). No X-Ray rule reads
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

Parqet's X-Ray (help page "Parqet X-Ray: ETFs und Fonds in Einzelaktien aufschlüsseln", updated 2026-10-25; paid plans
only):

- splits every held fund into its holdings and adds them to directly held shares, so each company shows its total;
  clicking a company shows from which holdings it comes;
- lists the 100 largest companies individually and groups the rest into one line; the CSV export has all of them;
- refers the company shares to the total value **including cash**; the sector, industry, region and country views
  refer to **securities only**;
- shows a swap-based ETF with the composition of a physical ETF on the same index;
- shows a fund without data as a whole with a note, states the split percentage of a partly resolved fund, and leaves
  negative positions out;
- does not name its data source.

### 2.3 What GT takes over, and what it does differently

| Reference | GT |
|---|---|
| weighted distribution per instrument; manual override as a separate record | same (§5) |
| keep the stored state when a refresh fails | same, for every failed or invalid refresh (§6.6) |
| 85 % coverage threshold | the boundary between `VALID` and `PARTIAL` (§6.4) |
| company totals with origin, swap ETF via physical proxy, partial-split note | same (§6.5, §7.3) |
| one aggregated sector list per fund from whatever provider answers | constituents classified once by GT; aggregated lists only as a marked fallback (§6) |
| alias maps in code, `Other` bucket | `provider_value_map`, unmapped keys listed (§5.1) |
| remainder of a partial distribution disappears | explicit `NON_EQUITY` and `UNCLASSIFIED` in the denominator |
| negative positions left out | value and signed, leverage-adjusted exposure side by side (§7) |

---

## 3. Data sources

### 3.1 What each instrument type needs

GT inventory, measured read-only on the production database on 2026-11-28:

| Instrument (`spec_invest_instrument` / `category_type`) | Active | Sector exposure |
|---|---|---|
| Direct equity (0/0) | 261 | its own canonical sector |
| Equity ETF (1/0) | 116 | the classified composition |
| Bond ETF (1/1) | 37 | 100 % `NON_EQUITY` |
| Commodity ETF / ETC (1/3, 0/3) | 20 | 100 % `NON_EQUITY` |
| Real-estate ETF or fund (1/4, 2/4) | 6 | 100 % `REAL_ESTATE` |
| Inverse / leveraged ETF (`leverage_factor ≠ 1`) | — | a proxy composition; the exposure view multiplies by the leverage factor |
| Mutual fund, pension fund (2/x, 3/5) | 4 | composition where a source or an imported file exists |
| Bonds (0/1), money market (0/2) | 46 | 100 % `NON_EQUITY` |
| Derived instrument (`id_link_securitycurrency` set, not Forex) | 8 | the profile of the linked security |
| CFD (4/x), Forex (5/8), non-investable index (10/x) | 64 | not classified; none of the 19 CFDs carries a link to an underlying |

188 ETFs and funds are active. By issuer: iShares 65, Xtrackers / db 24, UBS 21, ProShares 15, Vanguard 5, SPDR 5,
Lyxor 5, Invesco 5, all others 3 or fewer. 52 ETF and fund positions are held, 27 of them iShares. ISIN domiciles:
IE 81, LU 35, US 29, CH 26. 8 securities are tenant-private.

`Security.productLink` identifies the issuer reliably: of the active ETFs and funds it points to `www.ishares.com`
62 times, `www.ubs.com` 19, `etf.dws.com` / `etf.deutscheam.com` 23, `www.proshares.com` 15, `www.ssga.com` 5,
`www.invesco.com` 4. It is set for 61 of the 64 active iShares funds.

### 3.2 Issuer holdings files

Fund providers publish the full holdings of each ETF as a download. They are the authoritative composition of a
physically replicating fund. Measured on 2026-11-28, all without a key:

| Issuer | Download | Addressed by | Columns |
|---|---|---|---|
| iShares (BlackRock) | `https://www.ishares.com/ch/individual/en/products/{productId}/{slug}/1495092304805.ajax?fileType=csv&fileName={ticker}_holdings&dataType=fund` → CSV | product id from `productLink` | `Ticker, Name, Sector, Asset Class, Market Value, Weight (%), Notional Value, Shares, Price, Location, Exchange, Market Currency` |
| Xtrackers (DWS) | `https://etf.dws.com/etfdata/export/CHE/ENG/excel/product/constituent/{ISIN}/` → XLSX | fund ISIN | `Name, ISIN, Country, Currency, Exchange, Type of Security, Rating, Primary Listing, Industry Classification, Weighting` |
| SPDR (State Street) | `https://www.ssga.com/library-content/products/fund-data/etfs/us/holdings-daily-us-en-{ticker}.xlsx` → XLSX | ticker (US funds) | `Name, Ticker, Identifier, SEDOL, Weight, Sector, Shares Held, Local Currency` |

- **iShares CSV**: first line `Fund Holdings as of,"26/Nov/2026"` (the as-of date), a blank line, then the header;
  thousands separator `’`. Only the English site gives stable keys; `/ch/privatkunden/de/` translates sector names.
  Core MSCI World (`IE00B4L5Y983`): 1 273 rows, weight sum 100.16 %, asset class `Equity` 99.62 %, money market 0.50 %,
  cash collateral 0.04 %. The file has **no constituent ISIN**: a row is identified by `Exchange` + `Ticker`
  (§6.2). The product id (251882 here) is the same on every iShares portal and is read from `productLink` with the
  pattern `/produ(?:kte|cts)/(\d+)/`; `source_ref` (§5.6) overrides it. The product-screener JSON paths
  `.../product-screener/product-screener-v3.jsn?...` answered 404 on the CH and DE portals.
- **Xtrackers XLSX**: strings in `xl/sharedStrings.xml`, the only sheet `sheet2.xml`; constituent ISIN per row.
  For the swap-based ShortDAX (`LU0292106241`, held) and MSCI EM Swap (`LU0292107645`) the file lists the substitute
  basket — Amazon, RTX, Kinder Morgan, Palo Alto Networks — and not the index (§6.5).
- **SPDR XLSX**: fund metadata rows (`Fund Name:`, `Ticker Symbol:`, `Holdings:`, `As of 25-Nov-2026`) before the
  header. The tried UCITS path returned 404; the first release covers US SPDR funds.
- **Not yet probed**: UBS, Vanguard, Amundi / Lyxor, Invesco, ZKB, Swisscanto, ProShares.

### 3.3 Eulerpool

GT already has `EulerpoolFeedConnector` and an Eulerpool key slot. The API addresses instruments by ISIN:

- `GET https://api.eulerpool.com/api/1/etf/holdings/{ISIN}` → `[{etf_symbol, symbol, name, isin, cusip, percent,
  share, value, assetType, updated_at}]`
- `GET .../api/1/etf/sectors/{ISIN}` → `[{symbol, industry, exposure}]`
- `GET .../api/1/equity/profile/{ISIN}` → `{isin, name, country, currency, sector, industry, …}`

Measured on 2026-11-28 **without a key** over GT's active securities:

| | Asked | Answered | Note |
|---|---|---|---|
| ETF / fund holdings | 183 | 65 | equity funds 53/113, held equity funds 10/23 |
| equity profile | 259 | 163 with sector | XNAS 44/72, XNYS 35/55, XETR 37/46, XSWX 11/23 |

- Every unanswered request was HTTP 401, consistently per instrument on repetition: keyless access covers a subset.
  The coverage with the installation's key is still to be measured (§10).
- Every answered holdings list sums to 100 %; 98.2 % of the rows carry an ISIN. `updated_at` is Eulerpool's import
  time, not the fund's as-of date.
- Eulerpool republishes issuer data: for the ShortDAX swap ETF it returns the same substitute basket.
- Sector strings are GICS-style (`Information Technology`, `Consumer Discretionary`, …).

### 3.4 Yahoo `quoteSummary`

`GET https://query2.finance.yahoo.com/v10/finance/quoteSummary/{symbol}?modules=assetProfile,topHoldings&crumb={crumb}`

- `assetProfile.sector` / `sectorKey` → the sector of a stock.
- `topHoldings.sectorWeightings[]` → a fund's sector distribution **relative to its equity part**;
  `stockPosition`, `bondPosition`, `cashPosition`, `otherPosition`, `preferredPosition`, `convertiblePosition` split
  the whole fund. `topHoldings.holdings` lists only the ten largest positions.

Measured with `scripts/probe_sector_coverage.py` on 2026-11-28 over all 767 non-currency securities, active and
inactive: 100 of 139 equity and multi-asset funds have `sectorWeightings` (IE 52/56, LU 23/37, US 9/18, CH 9/9);
22 of 51 held fund positions; 226 requests ended with HTTP 404. Every `sectorWeightings` list sums to exactly 100 %,
also where the fund holds no shares: 20 of 110 such funds report `stockPosition` below 0.95 — bond ETFs
(`CBUS5S.SW`: `bondPosition` 0.991), commodity ETFs (`BCOM.SW`: `otherPosition` 0.968), swap-based short ETFs
(`XSDX.SW`: `otherPosition` 1.0). The keys differ per dataset: `sectorWeightings` uses `technology`,
`financial_services`, `realestate`; `assetProfile.sector` uses `Technology`, `Financial Services`, `Real Estate`.
Yahoo's sector system is Morningstar's, not GICS (§6.3).

`connector/yahoo/YahooFundamentalConnector.java` already implements the endpoint with `CrumbManager` cookie and crumb,
one renewal on HTTP 401, and the symbol resolution the sector connector reuses.

### 3.5 FinanceDatabase

github.com/JerBouma/FinanceDatabase, MIT licence; its author describes the equity categorisation as a manually
curated classification with eleven sectors. Measured on 2026-11-28: the 85 equity files hold 121 621 rows, 118 561
with a sector, 78.6 % with an ISIN. Of GT's 289 direct equities, 268 match on MIC + symbol or ISIN (XNAS 79/82,
XNYS 56/60, XETR 48/55, XSWX 24/27); Yahoo adds 6. The low overall SIX rate (25/360) comes from the bonds and bond
ETFs listed there. Sector strings are GICS-style.

- Only `symbol, mic, sector, isin, delisted` are read. `summary` contains double-encoded text and embedded newlines;
  the files are parsed with a real CSV reader and `summary` is never ingested.
- The ETF files carry no sector weights; `category_group` / `category` mix asset type, geography and size and are not
  used.
- The installation downloads the files; GT ships none. The repository commit SHA is the `source_version`.

### 3.6 Alpha Vantage `ETF_PROFILE`

Documented endpoint `query?function=ETF_PROFILE&symbol={ticker}&apikey={key}`; GT has an Alpha Vantage connector and
key slot. The `demo` key returned QQQ with `last_updated`, `leveraged`, `sectors[{sector, weight}]` (fractions,
GICS-style upper case, `INFORMATION TECHNOLOGY` 0.528) and `holdings`. The free plan allows 25 requests per day, shared
with the price requests of the same key. Its UCITS coverage is unknown; it is a candidate for a later connector after
the probe of §10.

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
| Canonical sector of an equity issue | `MANUAL` → `FINDB` → `EULERPOOL` (profile) → sector column of an issuer file → `YAHOO` (`assetProfile`) |
| Composition of a physical fund | issuer (`ISHARES`, `XTRACKERS`, `SPDR`) → `EULERPOOL` (holdings) → `HOLDINGS_FILE` (manual import) |
| Composition of a synthetic or inverse fund, or a derived instrument | `PROXY` (§6.5) |
| Aggregated fallback when no composition exists | `EULERPOOL` (sectors) → `YAHOO` (`topHoldings`) |
| Category alone decides | `DERIVED` (§3.9), no network request |

A `MANUAL` profile stops every automatic source for that security. The order of the fund sources is confirmed or
changed by the probe of §10.

### 3.9 Derived profiles

| `Assetclass.category_type` | Profile |
|---|---|
| `FIXED_INCOME`, `MONEY_MARKET`, `COMMODITIES`, `CONVERTIBLE_BOND`, `CREDIT_DERIVATIVE` | 100 % `NON_EQUITY` |
| `REAL_ESTATE` | 100 % `REAL_ESTATE` |
| `CURRENCY_PAIR`, `CURRENCY_CASH`, `CURRENCY_FOREIGN` | none; out of scope |

`EQUITIES` and `MULTI_ASSET` go through §3.8. Securities of the derived categories are never sent to a network source;
a security whose category misleads gets a manual profile.

### 3.10 Licensing and source policy

- **Taxonomy.** GICS is licensed by MSCI and S&P. GT ships its own enum of generic sector names (§4) and no company
  assignments; each installation fetches assignments from the sources it enabled.
- **Issuer files** carry restrictions on copying and reuse (BlackRock's site terms; State Street: "may not be
  reproduced, copied or transmitted … without SSGA's express written consent"). **Eulerpool, Yahoo and Alpha Vantage**
  have their own terms. Every source is therefore opt-in in `gt.sector.sources`; the default enables only `derived`,
  `findb` and `yahoo`, the sources GT already uses elsewhere on the same terms.
- For each source the admin documentation (gt-user-manual) states: retrieval, whether constituents are stored, display
  to several tenants, export, redistribution. Constituent data is stored as weights on `equity_issue` rows, not as the
  downloaded file, and never leaves the installation: no GTNet exchange, no export.
- Parser tests run against trimmed, synthetic fixtures in the documented formats, not against stored provider files.

---

## 4. Taxonomy

`grafioschtrader.types.EconomicSector`, byte values stored in `TINYINT` columns. The NLS key of a constant is its name
in `messages.properties` / `messages_de.properties` of `grafioschtrader-common`; `REAL_ESTATE` already exists there with
the right texts. The frontend mirror `frontend/src/app/shared/types/economic.sector.ts` carries the
`Corresponds to backend:` marker so `enum.mirror.spec.ts` guards it.

| Constant | Value | Macro group | EN | DE |
|---|---|---|---|---|
| `ENERGY` | 1 | SENSITIVE | Energy | Energie |
| `MATERIALS` | 2 | CYCLICAL | Materials | Rohstoffe und Materialien |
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
- `NON_EQUITY` takes bonds, cash, money market, commodities and derivatives; `UNCLASSIFIED` takes what no source
  classified and every security without a profile. Reports list both last.
- The report-only group key `DIVERSIFIED` (NLS key `DIVERSIFIED`) is used by the sector group of §7.1 and is not an
  enum constant.
- Industry groups and industries are a later extension and need their own licence-clean list.

---

## 5. Schema

Six new tables, entities in `grafioschtrader-common/.../entities/`. Nothing on `security`. All enum columns are
`TINYINT` without display width: `TINYINT(1)` is returned as `Boolean` by the MariaDB driver in a Spring Data
projection.

### 5.1 `provider_value_map`

```sql
CREATE TABLE IF NOT EXISTS provider_value_map (
  source       TINYINT     NOT NULL,  -- SectorSource
  dataset      VARCHAR(30) NOT NULL,  -- 'sector', 'assetClass', 'exchange', 'sectorWeightings', 'assetProfile', ...
  provider_key VARCHAR(80) NOT NULL,
  target       VARCHAR(30) NOT NULL,  -- EconomicSector name, HoldingType name, or MIC for dataset 'exchange'
  taxonomy     TINYINT     NULL,      -- SectorTaxonomy: GICS_STYLE, MORNINGSTAR_STYLE, ICB_STYLE, UNKNOWN
  PRIMARY KEY (source, dataset, provider_key)
);
```

- `sector` rows map provider sector strings to `EconomicSector`; the dataset is part of the key because Yahoo spells
  `financial-services`, `financial_services` and `Financial Services` in three datasets.
- `assetClass` rows map position types of the files (`Equity`, `Cash`, `Money Market`, `Futures`, `FX`,
  `Cash Collateral and Margins`, `Equities`, …) to `HoldingType` (`EQUITY`, `NON_EQUITY`, `FUND`, `IGNORE`).
- `exchange` rows map exchange names of the files (`NASDAQ`, `New York Stock Exchange Inc.`, `SIX Swiss Exchange`,
  …) to a MIC, which with the ticker identifies an iShares constituent (§6.2).
- The seed holds every key the probe of §10 reports.

### 5.2 `equity_issue` — identity and canonical sector

```sql
CREATE TABLE IF NOT EXISTS equity_issue (
  id_equity_issue     INT          NOT NULL AUTO_INCREMENT PRIMARY KEY,
  isin                CHAR(12)     NULL,
  listing_key         VARCHAR(30)  NULL,      -- 'MIC:SYMBOL' when no ISIN is known
  name                VARCHAR(120) NOT NULL,
  company_key         VARCHAR(20)  NULL,      -- groups share classes of one company (§7.3)
  country_code        CHAR(2)      NULL,
  id_securitycurrency INT          NULL,      -- the GT security of the same ISIN, when there is one
  sector              TINYINT      NULL,      -- EconomicSector
  sector_source       TINYINT      NULL,
  sector_dataset      VARCHAR(30)  NULL,
  sector_raw_key      VARCHAR(80)  NULL,
  sector_as_of        DATE         NULL,
  sector_conflict     TINYINT      NOT NULL DEFAULT 0,
  manual_reason       VARCHAR(255) NULL,
  manual_id_user      INT          NULL,
  updated_time        DATETIME     NOT NULL,
  UNIQUE KEY UK_EquityIssue_Isin (isin),
  UNIQUE KEY UK_EquityIssue_Listing (listing_key),
  UNIQUE KEY UK_EquityIssue_Security (id_securitycurrency),
  CONSTRAINT FK_EquityIssue_Security FOREIGN KEY (id_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE SET NULL,
  CONSTRAINT FK_EquityIssue_User FOREIGN KEY (manual_id_user) REFERENCES user (id_user) ON DELETE SET NULL
);
```

A constituent gets an identity without becoming a tradable GT security, so no price requests arise for it.

### 5.3 `fund_holding` — the composition of a fund

```sql
CREATE TABLE IF NOT EXISTS fund_holding (
  id_securitycurrency INT    NOT NULL,          -- the fund
  id_equity_issue     INT    NOT NULL,
  weight              DOUBLE NOT NULL,          -- fraction of the whole fund
  PRIMARY KEY (id_securitycurrency, id_equity_issue),
  KEY IDX_FundHolding_Issue (id_equity_issue),
  CONSTRAINT FK_FundHolding_Profile FOREIGN KEY (id_securitycurrency)
    REFERENCES security_sector_profile (id_securitycurrency) ON DELETE CASCADE,
  CONSTRAINT FK_FundHolding_Issue FOREIGN KEY (id_equity_issue) REFERENCES equity_issue (id_equity_issue)
);
```

Only identified equity positions are rows. Non-equity and unidentified weight are kept as totals in the profile
(§5.4). 150 funds with 500 positions are 75 000 rows.

### 5.4 `security_sector_profile` — the published state per security

```sql
CREATE TABLE IF NOT EXISTS security_sector_profile (
  id_securitycurrency       INT          NOT NULL PRIMARY KEY,
  source                    TINYINT      NOT NULL,  -- SectorSource
  basis                     TINYINT      NOT NULL,  -- SectorBasis: CANONICAL, PROVIDER
  replication               TINYINT      NOT NULL,  -- Replication: PHYSICAL, SYNTHETIC, UNKNOWN
  id_proxy_securitycurrency INT          NULL,
  match_method              TINYINT      NOT NULL,  -- SectorMatchMethod
  quality                   TINYINT      NOT NULL,  -- SectorQuality: VALID, PARTIAL
  as_of_date                DATE         NULL,      -- the provider's effective date
  published_date            DATE         NULL,      -- the provider's publication date, when stated
  fetched_time              DATETIME     NOT NULL,
  content_hash              CHAR(64)     NULL,      -- SHA-256 of the normalised composition
  raw_weight_sum            DOUBLE       NULL,      -- before any scaling
  equity_weight             DOUBLE       NULL,
  identified_weight         DOUBLE       NULL,      -- equity weight resolved to equity_issue rows
  non_equity_weight         DOUBLE       NULL,
  source_version            VARCHAR(40)  NULL,
  manual_reason             VARCHAR(255) NULL,
  manual_id_user            INT          NULL,
  CONSTRAINT FK_SecSectorProfile_Security FOREIGN KEY (id_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE CASCADE,
  CONSTRAINT FK_SecSectorProfile_Proxy FOREIGN KEY (id_proxy_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE SET NULL,
  CONSTRAINT FK_SecSectorProfile_User FOREIGN KEY (manual_id_user) REFERENCES user (id_user) ON DELETE SET NULL
);
```

`basis = CANONICAL` means the sector weights were computed from `fund_holding` and `equity_issue` (or the security is
itself an equity issue); `PROVIDER` means they come from a provider's aggregated sector list in that provider's
taxonomy.

### 5.5 `security_sector_weight` — the published sector distribution

```sql
CREATE TABLE IF NOT EXISTS security_sector_weight (
  id_securitycurrency INT     NOT NULL,
  sector              TINYINT NOT NULL,  -- EconomicSector
  weight              DOUBLE  NOT NULL,  -- fraction; rows of one security sum to 1
  PRIMARY KEY (id_securitycurrency, sector),
  CONSTRAINT FK_SecSectorWeight_Profile FOREIGN KEY (id_securitycurrency)
    REFERENCES security_sector_profile (id_securitycurrency) ON DELETE CASCADE
);
```

### 5.6 `security_sector_source` — reference, last attempt and retries per security and source

```sql
CREATE TABLE IF NOT EXISTS security_sector_source (
  id_securitycurrency INT          NOT NULL,
  source              TINYINT      NOT NULL,
  source_ref          VARCHAR(255) NULL,  -- override of the product reference, e.g. an iShares product URL
  attempt_time        DATETIME     NULL,
  outcome             TINYINT      NULL,  -- SectorOutcome
  http_status         SMALLINT     NULL,
  reason              VARCHAR(255) NULL,
  as_of_date          DATE         NULL,
  unmapped            JSON         NULL,  -- [{dataset, key, weight}] of the last answer
  raw_weights         JSON         NULL,  -- aggregated answers only, exactly as delivered
  retry_count         TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (id_securitycurrency, source),
  CONSTRAINT FK_SecSectorSource_Security FOREIGN KEY (id_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE CASCADE
);
```

`SectorOutcome`: `VALID`, `PARTIAL`, `NOT_FOUND`, `INVALID`, `STRUCTURE_CHANGED`, `TRANSIENT_FAILURE`, `SKIPPED`,
`STALE`. The row exists from the first attempt, so a never-classified security has its retry state too.

### 5.7 Enums

- `SectorSource`: `MANUAL(0)`, `DERIVED(1)`, `FINDB(2)`, `YAHOO(3)`, `ISHARES(4)`, `XTRACKERS(5)`, `SPDR(6)`,
  `EULERPOOL(7)`, `HOLDINGS_FILE(8)`, `PROXY(9)`; further sources take the next values.
- `SectorMatchMethod`: `MANUAL`, `ASSET_CLASS`, `ISIN`, `MIC_SYMBOL`, `CONNECTOR_SYMBOL`, `SYMBOL_SEARCH`, `PRODUCT_REF`,
  `PROXY`.
- `SectorBasis`, `SectorQuality`, `SectorTaxonomy`, `Replication`, `HoldingType`, `SectorOutcome` as above.

### 5.8 Export, deletion and limits

- **Exported** with "export my data", scoped like `BANKRUPT_SECURITY_SELECT` in `MyDataExportDeleteDefinition` (the
  securities in the tenant's watchlists, transactions, algo and import data, and its private securities):
  `security_sector_profile` and `security_sector_weight` rows with `source` `MANUAL` or `PROXY`, and
  `security_sector_source` rows with a `source_ref`. These are decisions a person made; everything else is rebuilt.
- **Deleted** with the account: the same rows of the tenant's private securities follow `security` through
  `ON DELETE CASCADE`. `manual_id_user` is `ON DELETE SET NULL`, which `ExportDefinitionCoverageTest
  .restrictingKeysAreResolved()` requires.
- **Omitted**, each listed in `ExportDefinitionCoverageTest.OMITTED_TABLES` with its reason: `provider_value_map`
  (administrator configuration), `equity_issue` and `fund_holding` (derived from the sources; manual classifications of
  an issue are global administrator data), the automatic rows of the profile tables (derived).
- **Limits**: administrator writes need no key. A tenant writes only the profile of its own private securities — one
  profile per security, at most 13 weight rows — so the existing `entity_limit` row of `Security` bounds it; the daily
  CUD budget is derived as for every shared entity (`new-entity` skill).

### 5.9 Migration

`V0_40_3` is released (tag `V0.40.3`), so the DDL and seed go into the migration of the next version, currently
`V0_40_4__sector_classification.sql`, or into the still unreleased migration of that version if one exists by then.
All statements follow the idempotency rules of the root `CLAUDE.md`: `CREATE TABLE IF NOT EXISTS`, drop-before-add for
keys, `INSERT IGNORE` for seed rows (`provider_value_map`, the `globalparameters` of §8). Tables are created parents
first: `equity_issue`, `security_sector_profile`, then `fund_holding`, `security_sector_weight`,
`security_sector_source`.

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
  boolean supports(Security fund, SecuritySectorSource sourceRow);
  CompositionAnswer load(Security fund, SecuritySectorSource sourceRow) throws Exception;
  Duration getPause();
}

/** Answers the sector of one equity issue. */
public interface IEquitySectorConnector {
  SectorSource getSectorSource();
  boolean isAvailable();
  Optional<ClassificationAnswer> classify(EquityIssueKey key) throws Exception;
  Duration getPause();
}

public record CompositionAnswer(CompositionKind kind,             // HOLDINGS, AGGREGATED
    List<RawPosition> positions, LocalDate asOfDate, LocalDate publishedDate, boolean complete,
    WeightUnit unit, Replication replication, SectorMatchMethod matchMethod, String sourceVersion,
    String reason, int httpStatus) { }

public record RawPosition(String isin, String exchange, String ticker, String name, String countryCode,
    String assetClassKey, String sectorKey, double weight) { }  // weight in the answer's unit

public record ClassificationAnswer(String dataset, String providerKey, LocalDate asOfDate, String countryCode) { }
```

`complete` is `true` when the positions describe the whole fund (issuer file, Eulerpool holdings); a top-ten list or
an aggregated list relative to the equity part is not complete. `unit` is `PERCENT` or `FRACTION`; an answer whose unit
cannot be determined is `STRUCTURE_CHANGED`.

| Class | Source | Notes |
|---|---|---|
| `DerivedSectorConnector` | `DERIVED` | §3.9; no network. |
| `IsharesCompositionConnector` | `ISHARES` | Product id from `productLink` or `source_ref`; English CH portal; as-of from the first line. |
| `XtrackersCompositionConnector` | `XTRACKERS` | Fund ISIN; XLSX read with `java.util.zip` and StAX — the build has no Apache POI. |
| `SpdrCompositionConnector` | `SPDR` | US ticker; XLSX; as-of from the `As of` cell. |
| `EulerpoolCompositionConnector` | `EULERPOOL` | `etf/holdings/{ISIN}`, fallback `etf/sectors/{ISIN}` as `AGGREGATED`; the key of `EulerpoolFeedConnector` when present. |
| `YahooCompositionConnector` | `YAHOO` | `topHoldings` as `AGGREGATED`, §6.4. |
| `HoldingsFileImport` | `HOLDINGS_FILE` | A CSV uploaded in the sector panel (§9): `as_of;isin;name;weight;asset_class;sector`, weight in percent. Same parser path, validation and publication as a connector. |
| `FinanceDatabaseSectorConnector` | `FINDB` | Downloads `database/equities/<EXCHANGE>.csv` for the exchanges present into `gt.sector.findb.dir` when the repository commit SHA changed; index by ISIN and by MIC + **full** symbol. Ambiguous keys (two rows, different sectors) are not used. |
| `EulerpoolSectorConnector`, `YahooSectorConnector` | `EULERPOOL`, `YAHOO` | Equity profile / `assetProfile`. |

An issuer connector supports a fund only when the issuer is proven: the host of `productLink` (`www.ishares.com`,
`etf.dws.com`, `etf.deutscheam.com`, `www.ssga.com`) or a `source_ref`. An ISIN prefix or the security name does not
identify an issuer.

### 6.2 Identity

For every `RawPosition` of type `EQUITY` (via `provider_value_map` dataset `assetClass`):

1. **ISIN** → the `equity_issue` with that ISIN, else a new one.
2. Without ISIN: the MIC from `provider_value_map` dataset `exchange` plus the full ticker → the FinanceDatabase row
   with exactly that MIC and symbol, whose ISIN then applies; else an `equity_issue` with `listing_key = 'MIC:TICKER'`.
3. Several candidates, or an ISIN that contradicts the FinanceDatabase row of the same listing: the position stays
   unidentified and counts into `UNCLASSIFIED`.
4. An `equity_issue` whose ISIN equals that of a GT security gets `id_securitycurrency`; every direct equity GT holds
   gets its `equity_issue` this way too.

### 6.3 Canonical sector of an equity issue

- The sources of §3.8 are asked in order until one maps through `provider_value_map` dataset `sector`. A manual
  sector wins over all.
- When the two highest-ranked available sources map to different sectors, `sector_conflict = 1` and the issue appears
  in the administrator's conflict list (§9); the higher-ranked sector applies meanwhile.
- Taxonomy families differ — GICS puts Alphabet and Meta in Communication Services, ICB in Technology, Morningstar
  puts Uber in Technology where GICS has Industrials — so a translated name never proves the same assignment. Because
  every constituent is classified through `equity_issue`, the same company carries the same sector in every fund that
  holds it. A provider's own sector column is used only for an issue no higher source classifies.
- A changed sector of an issue recomputes, without network, every fund profile whose `fund_holding` references it
  (`IDX_FundHolding_Issue`).
- Network classification of new issues is capped per run by `gt.sector.classify.max.per.run` (default 500), largest
  fund weight first; FinanceDatabase is offline and uncapped.

### 6.4 From an answer to the published distribution

All weights as fractions `w_i` of the whole fund, `S = Σ w_i` over all positions.

- **Complete holdings** (`HOLDINGS`, `complete = true`): accepted when `0.99 ≤ S ≤ 1.01`, each weight scaled by `1/S`;
  outside the band `INVALID`. With `E` = equity weight, `I` = identified equity weight, `N` = non-equity weight:
  - `sector_k = Σ w_i` over identified positions whose issue has sector `k`,
  - `NON_EQUITY = N`, `UNCLASSIFIED = 1 − Σ_k sector_k − N`,
  - `basis = CANONICAL`; `fund_holding` holds the identified positions.
- **Aggregated, Yahoo**: with `s_k` the `sectorWeightings`, `Σs` their sum, and the `topHoldings` positions:
  `sector_k = s_k / Σs × p_stock`, `NON_EQUITY = p_bond + p_cash + p_conv + p_pref`,
  `UNCLASSIFIED = 1 − Σ sector_k − NON_EQUITY` (floored at 0). Without `p_stock`, an `EQUITIES` fund takes `p_stock = 1`
  only when `0.99 ≤ Σs ≤ 1.01`. `basis = PROVIDER`; no `fund_holding` rows.
- **Aggregated, Eulerpool sectors**: `exposure` in percent of the whole fund; the gap to 100 goes to `UNCLASSIFIED`.
- **Unmapped keys** — an unknown sector or asset-class string — put their weight into `UNCLASSIFIED` and are recorded in
  `security_sector_source.unmapped`. A missing column, a renamed header or an undeterminable unit is
  `STRUCTURE_CHANGED`: nothing of that answer is published.
- **Quality**: `VALID` when `UNCLASSIFIED ≤ 0.15`, else `PARTIAL`.
- **Staleness**: `as_of_date` older than `gt.sector.max.age.days` (default 120) is `STALE` and not published.
- **Example** — mixed fund, 60 % equity, 40 % bonds, sectors known for 80 % of the equity part: 48 % in sectors, 12 %
  `UNCLASSIFIED`, 40 % `NON_EQUITY`. Dividing by the sum of the delivered sectors would invent 12 percentage points.

### 6.5 Synthetic, inverse and derived instruments

- `replication` comes from the issuer's product data where a connector reads it; otherwise a fund whose name contains
  `Swap` or whose `leverageFactor ≠ 1` is `SYNTHETIC` until the administrator confirms `PHYSICAL` in the sector panel.
- Physical holdings of a `SYNTHETIC` fund are never published; the Xtrackers and Eulerpool files of a swap ETF list the
  substitute basket.
- A synthetic or inverse fund gets `source = PROXY` with `id_proxy_securitycurrency` set by the administrator to a
  physical fund on the same index (ProShares Short QQQ → a physical NASDAQ-100 ETF). Its weights, `fund_holding` and
  basis are those of the proxy; `as_of_date` is the proxy's. Changes of the proxy propagate.
- A derived instrument (`Security.idLinkSecuritycurrency` set, `isDerivedInstrument()`) gets `PROXY` automatically with
  the linked security as proxy.
- Value and exposure differ only in the report (§7): the composition is unlevered; `securityRiskMC` carries the
  leverage.
- A fund of funds: a position of type `FUND` counts into `UNCLASSIFIED` in this work; resolving it recursively
  (multiplying path weights, stopping at cycles with a visible remainder) is a later extension.

### 6.6 Publication

`SectorProfileService.refresh(Security)`:

1. Skip when the published profile is `MANUAL`.
2. Walk the sources of §3.8 that are available and support the security; write each attempt to
   `security_sector_source` (`retry_count + 1` on `TRANSIENT_FAILURE`, 0 on any other outcome).
3. The first `VALID` composition wins. Without one, the `VALID` aggregated answer wins; without that, the `PARTIAL`
   answer with the smallest `UNCLASSIFIED`, but only when the published profile is missing, `DERIVED` or `PARTIAL`.
4. An answer is not published when its `as_of_date` is older than the published one, or when its `content_hash`
   equals the published one (then only `fetched_time` is updated).
5. Publication replaces `security_sector_profile`, `security_sector_weight` and `fund_holding` of the security in one
   transaction.
6. Without a usable answer the published state stays; the reports show its age.

A source answering HTTP 401 or 403 is not asked again in the same run, as in `FundamentalAnswer.stopsSource()`.

---

## 7. Reports

All amounts in the main currency, computed in the backend. For position `j`: `V_j = valueSecurityMC`,
`E_j = securityRiskMC = V_j × leverageFactor` (`SecurityPositionGroupSummary.java:128–131`), `w_jk` the published weight
of sector `k`.

### 7.1 Sector group in the existing group-by table (stage 1)

- **Group key**: the sector with the largest weight among the eleven sectors when that weight is at least
  `gt.sector.dominant.min` (default 0.5); otherwise `DIVERSIFIED` when the profile has sectors, the larger residual when
  it has none, `UNCLASSIFIED` without a profile. A world ETF with 27 % technology is `DIVERSIFIED`, a technology ETF is
  `TECHNOLOGY`.
- **Backend**: `SecurityGroupBySectorReport extends SecurityGroupByBaseReport<String>` overriding
  `getGroupValue(Security)` (`SecurityGroupByBaseReport.java:214`) with a map of group keys preloaded per run. The key is
  the language-neutral constant name; `SecurityaccountGroupBaseDynamic` already translates `groupField` through the
  translation service.
- **Per row**: `securityaccount.base.table.ts` asks the group strategy with `securityPositionSummary.security`. Sector is
  not a property of `Security`, so `SecurityPositionSummary` gets a field `sectorGroup` that the report fills, and the
  group strategy gets `getGroupValueOfPosition(summary)` — defaulting to `getGroupValue(summary.security)` — which the
  two calls in `securityaccount.base.table.ts` use. Nothing report-specific is written into the `Security` entity.
- **REST**: segment `sector` at tenant, portfolio and security-account scope next to the `subcategorynls` endpoints in
  `rest/SecurityaccountResource.java`, through `getDynamicGroupReport`.
- **Frontend**: `SecurityaccountSectorGroup extends SecurityaccountGroupBaseDynamic<string>`, constant `GROUP_BY_SECTOR`
  in `securityaccount/model/security.account.group.ts`, an entry in the `groupMapping` of `securityaccountTable.ts`, the
  NLS key.

### 7.2 Sector allocation report (stage 1)

- `value_k = Σ_j V_j × w_jk`, `exposure_k = Σ_j E_j × w_jk`.
- Denominator: the securities, `Σ_j V_j` (default), or with the option *include cash* the securities plus the cash
  accounts, cash being its own row. `Σ_k value_k` equals the chosen total, so the report reconciles with the group-by
  table.
- Grouping: eleven sectors, or the three macro groups.
- **Drill-down**: per sector the contributing positions with `V_j`, `w_jk` and `V_j × w_jk`, and the basis of each
  (`CANONICAL` or `PROVIDER` with the provider's taxonomy).
- **Coverage line**: (a) the value share with an economic sector, (b) the value share classified canonically, (c) the
  value share of `NON_EQUITY`, cash and `UNCLASSIFIED`. With signed exposures the coverage is weighted by `|E_j|` and
  labelled so.
- **Chart**: pie chart of `value_k`; a horizontal bar chart (value and exposure grouped) as soon as one `exposure_k` is
  negative.
- **Backend**: `SectorAllocationReport` returning `{rows[{sector, value, exposure, percentage, contributions[]}],
  denominator, coverage}`. **REST**: `GET /securityaccount/tenantsectorallocation` and
  `/{idPortfolio}/portfoliosectorallocation` with `includeClosedPosition`, `untilDate`, `includeCash`, `macroGroups`.
  The `@Schema` text states that a past `untilDate` uses today's classification and composition.
- **Frontend**: parent with `dynamic-form {nonModal: true}` for the parameters, child table extending
  `TableConfigBase` with row expansion for the drill-down (`frontend/CLAUDE.md`); values through `ColumnConfig` /
  `DataType`; chart through `ChartDataService.sentToChart` →
  `shared/chart/component/chart.general.purpose.component.ts`. The as-of dates and the history note appear below the
  table.

### 7.3 X-Ray of companies (stage 2)

For each `equity_issue` `c`, grouped by `company_key` where set:

- direct: `D_c = Σ V_j` over positions whose security is the issue's `id_securitycurrency`;
- through fund `f`: `F_{c,f} = V_f × w_{f,c}` (`fund_holding`), exposure `E_f × w_{f,c}`;
- total `T_c = D_c + Σ_f F_{c,f}`, percentage of the chosen denominator (securities, or securities plus cash — the
  default here, as companies are a share of the whole portfolio).

Rows: companies by `T_c` descending with ISIN, canonical sector, country, logo (`instrument_logo` through the
security when one exists), number of sources; expansion shows `D_c` and every `F_{c,f}`. Closing rows: per fund the
part not broken down `V_f × (1 − identified_weight)`, then `NON_EQUITY`, cash. A fund with only an aggregated profile
appears as a whole with a note; a partly resolved fund shows its resolved percentage.

- **Company key**: for ISINs with prefix `US` or `CA`, characters 3–8 (the CUSIP issuer number), so Alphabet A
  (`US02079K3059`) and C (`US02079K1079`) join; elsewhere only a manual company key. Without a key every share class is
  its own row.
- **Overlap matrix** of the held funds with a composition: `Overlap(A, B) = Σ_c min(w_{A,c}, w_{B,c})` over issues,
  with the five largest common companies per cell.
- **Concentration figures** above the table: share of the ten largest companies, the largest company with its number
  of sources, the largest sector, coverage (a) sector and (b) companies identified. An aggregated sector profile raises
  (a), never (b).
- **Acceptance example**: share A for 1 000 CHF, ETF 1 for 6 000 CHF holding A at 5 %, ETF 2 for 3 000 CHF holding A at
  8 %. Row A: 1 000 direct, 300 from ETF 1, 240 from ETF 2, total 1 540 CHF = 15.4 % of the securities; with 1 000 CHF
  cash and *include cash*, 14.0 %. The origin rows stay the same, and the result does not depend on the order in which
  the funds were imported.

**REST**: `GET /securityaccount/tenantxray`, `/{idPortfolio}/portfolioxray`, and `.../xrayoverlap`. **Frontend**: one
X-Ray view with the tabs *Sectors* (§7.2), *Companies*, *Overlap*; *Countries* follows in stage 3.

---

## 8. Task and configuration

- `TaskTypeExtended.SECURITY_SECTOR_LOAD = (byte) 58`, the next free value after `UDF_USER_SUGGEST_VALUES (57)`, with
  the mirror in `frontend/src/app/shared/types/task.type.extended.ts` and the NLS key in EN and DE in the same commit.
- `task/exec/SecuritySectorLoadTask.java` like `FundamentalDataLoadTask`: `@Scheduled(cron =
  "${gt.sector.load.cron:0 43 4 * * SUN}")`, `TaskDataExecPriority.PRIO_VERY_LOW`, `getAllowedEntities() = ["",
  "Security"]`. Steps: derived profiles; fund compositions; classification of new equity issues (§6.3); recomputation of
  the affected profiles. The task ends as failed when an asked source delivered no usable answer at all.
- **Scope**: active securities in a watchlist or with a transaction, as the fundamental load, plus the proxies they
  reference.
- **Refresh gate per source**: a source is asked for a security when its own `retry_count < 3`; three failures of one
  source never block another. A security is due when the profile is missing or older than
  `gt.sector.refresh.fund.days` (default 7 for funds with a composition source, 30 otherwise) or
  `gt.sector.refresh.equity.days` (default 180). Both are `globalparameters` rows, `input_rule = 'min:1,max:3650'`.
  Saving a `source_ref` or a proxy resets the row's `retry_count`.
- **Properties** in `application.properties`:
  - `gt.sector.load.cron` — `-` disables the schedule; added to `util/shellscripts/gtcronrandom.sh` like
    `gt.fundamental.load.cron`.
  - `gt.sector.sources=derived,findb,yahoo` — the full set is `derived, findb, yahoo, eulerpool, ishares, xtrackers,
    spdr`; empty disables every sector request, scheduled or manual.
  - `gt.sector.findb.dir`, `gt.sector.max.age.days=120`, `gt.sector.classify.max.per.run=500`,
    `gt.sector.dominant.min=0.5`.

---

## 9. Administration and editing UI

1. **Provider mapping** (`ROLE_ADMIN`) — `provider_value_map` rows and every unmapped `(source, dataset, key)` from
   `security_sector_source.unmapped`, with affected securities and summed weight; assigning re-queues them.
2. **Classification conflicts** (`ROLE_ADMIN`) — `equity_issue` rows with `sector_conflict = 1`, the competing sources,
   and the actions confirm or set manually with a reason. Setting a company key happens here too.
3. **Sector panel of a security** — published profile (source, basis, replication, quality, as-of, published, fetched,
   coverage, weights, top constituents) and the last outcome per source. Actions:
   - administrator, any security: set `source_ref`, confirm replication, choose a proxy, refresh now;
   - administrator for a global security, the owning tenant for its private security: enter a manual distribution
     with a mandatory reason, import a holdings file (§6.1), remove the manual profile (which starts a refresh).
   A manual profile records `manual_id_user` and `fetched_time`; the panel shows both with the reason.

---

## 10. Verification before implementation

`scripts/probe_sector_coverage.py` measures the sources against the production database, read-only. Before §5–§9 are
built it is extended to:

- index FinanceDatabase by the **full** symbol plus MIC (not the part before the first dot, which merges `BRK.A` and
  `BRK.B`), count ambiguous keys and ISIN conflicts instead of keeping the first row, and download the files of one
  recorded commit SHA instead of reusing whatever is cached;
- ask Yahoo also for a stratified sample of equities FinanceDatabase already resolved, to measure disagreement;
- add passes for Eulerpool with the installation's key (holdings, sectors, equity profile), iShares with product ids
  from `productLink`, Xtrackers and SPDR;
- report, per source: securities and market value of open positions newly resolved, raw weight sum and `UNCLASSIFIED`
  before scaling, identified-constituent share, ambiguous identities, replication detected, as-of age, requests per run;
- report the share of constituents that `equity_issue` classifies canonically (FinanceDatabase by ISIN) and the
  disagreement between canonical sectors and the provider's own sector column;
- compare two profiles of the same fund with `½ × Σ_k |w_a,k − w_b,k|`, residuals included, split by domicile and
  replication;
- list every distinct provider key per source and dataset (the seed of `provider_value_map`), every unresolved security
  and every ambiguous identity as CSV;
- check by hand a sample of 30 securities across SIX, Xetra, NYSE, NASDAQ and every instrument type.

**Acceptance slice** for the implementation: a direct SIX share, a physical world ETF holding the same share, a second
ETF, a mixed fund, a US ETF, a swap ETF with proxy, a CH fund without a source (manual holdings file); plus colliding
tickers, one ISIN on two exchanges, an incomplete top list and a failed refresh. The example of §7.3 must give the same
amounts in every import order.

A paid source enters the recommendation only with its gain over the free sources in percentage points of the held
portfolio value.

---

## 11. Stages

| Stage | Content |
|---|---|
| 1 | §4–§6 complete, including `equity_issue` and `fund_holding`; sector group (§7.1); sector allocation report with drill-down (§7.2); task, configuration, panels (§8, §9). |
| 2 | X-Ray of companies, company key, overlap matrix, concentration figures (§7.3). |
| 3 | Countries: `equity_issue.country_code` and `Security.issuerCountry` (filled for 286 of 289 direct equities) aggregated into a country and region tab. |

---

## 12. Open questions

| # | Question | Notes |
|---|----------|-------|
| Q1 | Eulerpool coverage with the installation's key, and its terms for storing holdings | Keyless: 65 of 183 funds (§3.3). Decides whether Eulerpool precedes the issuer files. |
| Q2 | Which issuer connectors after iShares, Xtrackers and SPDR? | By holdings: UBS (21 active, `productLink` on www.ubs.com 19), Vanguard (5, 3 held), ProShares (15, all proxies), Invesco. |
| Q3 | A machine-readable replication method per issuer | Where an issuer's product data states it, the connector reads it and the name rule of §6.5 is no longer needed for that issuer. Not yet probed. |
| Q4 | Industry level | Needs a licence-clean list (§4). |
| Q5 | CFDs on a single stock | No CFD carries an underlying link today; a link would let them use `PROXY`. |
| Q6 | Seeding from `subCategoryNLS` where an installation used it sectorally | `SubCategoryDetector` could drive it; not part of this work. |
