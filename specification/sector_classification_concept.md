# Sector Classification and Portfolio Look-through

**Code baseline:** backend 0.40.7.1, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`.

Extend *Look-through* (DE *Durchblick*) for a tenant or a portfolio: look through bonds to their issuers as equities
are looked through to their issues, group the country and company views first by asset class as the sector allocation
does (§9.5), and count a CFD on a share, an ETF or an index with the exposure of its underlying (§9.4).

## 1. Decisions

| Topic | Decision |
|---|---|
| Identity | Resolve an equity issue before grouping it by company (§5). Include equities without a GT security. |
| Bond issuers | Resolve the issuer of a direct bond and of each bond row of a fund, and group issuers by company (§5, §9.5). |
| Asset classes | Group the country and company views first by the reporting asset class of the sector allocation. A share and a bond of the same company stay in their classes and are never summed (§9.5). |
| Arithmetic | Use unrounded `double` amounts and signed weights. Apply leverage once. Show each gap as a row (§9.4, §9.5). |
| History | Use the latest composition for all valuation dates. State this in the answer for a past date. |
| Visibility | Use the permissions of the position query and check the composition and proxy chain (§6). |
| Margin instruments | A CFD counts with the signed notional of its underlying, reached through its proxy. Forex stays outside the classification (§9.4). |
| Delivery | Implement the steps of §9 in order, with a separate commit for each step. |

## 2. Questions the reports answer

- How much of a company do I hold directly and how much through each fund?
- How much do I own of a company as shares and how much do I lend to it as bonds, each in its own asset class?
- What part of my fixed income is sovereign debt, and how much still lacks an issuer classification?
- In which countries are my equities and my bonds, held directly or through funds?
- Do two funds own the same companies, even if they hold different share classes?
- How much of the portfolio can be attributed to a company, a sector or an issuer country?
- How do the largest exposures change when I include cash?
- How much sector exposure do my CFDs add, and how much do my short CFDs hedge?

## 3. Data sources

Use the last published composition. Keep a partial list at its published weights and display the uncovered
amount. Aggregated sector distributions provide sector coverage only. In particular, keep the top ten of Yahoo
`topHoldings` out of the company report. A nested fund stays in the remainder (Q6).

The holdings files of iShares, Amundi and VanEck name a country for every row, bonds included; the other issuer
files name none. A bond row without country stays in the unknown country of its class.

## 4. Taxonomy

Use the eleven business sectors of `grafioschtrader.types.EconomicSector` for both shares and corporate bonds.
Apply `EconomicSector.macroGroup()` within each asset class. Keep the following categories separate in both
sector and macro mode.

| Category | Allocation rule |
|---|---|
| `SOVEREIGN` | Direct obligations of a state, including those held through a fund. |
| `NON_EQUITY` | Other assets such as fund cash, money market, commodities and derivatives. |
| `UNCLASSIFIED` | Unknown sector, missing profile, ambiguous classification or uncovered weight. |

All three carry a null macro group and appear after the business sectors. Require evidence of a sovereign issuer; a
state guarantee or state ownership of a company alone does not qualify.

Use enum names as NLS keys with one distinction: the label of `NON_EQUITY` is `OTHER_ASSETS` (*Other assets* / DE
*Sonstige Anlagen*) in the sector allocation, the company view and the country view, because bonds are looked
through in every view. Provide English and German application texts for labels, tooltips and validation.

Distinguish the kind of report row (`ReportRowType`) from its sector. Use the NLS keys `LEVERAGE_RESIDUAL`,
`OUTSIDE_CLASSIFICATION`, `FUND_REMAINDER`, `BOND_ISSUER` and `LOOK_THROUGH` for the corresponding rows and view.
Industry groups and industries are a later extension and need their own licence-clean list.

## 5. Identity and composition

- Join direct equities on the validated ISIN of `equity_issue`, else the MIC and full symbol of
  `equity_issue_listing`. Preserve the full symbol to distinguish share classes. Several GT securities may share
  one ISIN. Use `id_securitycurrency` only for navigation to a global security. Show the ISIN if the name is missing.
- The canonical equity sector belongs to the issue. Mark a company with different sectors on its share classes and show
  each issue's sector in the detail.
- A bond issuer (`bond_issuer`) is keyed by `issuer_key`. For a bond ISIN of the US or Canada the key is `C:` and the
  six-character CUSIP issuer number (ISIN characters 3 to 8). This number is also the company key that `V0_41_0`
  gives a US or Canadian equity issue, so such an issuer joins the company of its shares automatically. Every other
  bond is keyed by `N:` and its normalised issuer name: upper case, whitespace collapsed, cut before the first token
  that contains a digit or `%`, so that coupon and maturity drop out. A row with neither a US/CA ISIN nor a name
  stays unidentified.
- Group equity issues and bond issuers with the same `company_key` into one company, but only within one asset class.
  An administrator assigns or withdraws the company key of a bond issuer in the company key administration
  (`CompanyKeyService`), as for an equity issue.
- Use signed net weights from `fund_holding` and `fund_bond_holding` for valuation and original gross weights for
  coverage, including both sides of offsetting positions. Read `unidentified_gross_weight` separately from
  `unresolved_gross_weight` in `security_sector_profile`. Use the published `security_sector_weight` for sector
  allocation.
- For a synthetic or leveraged product use the published economic exposure through its physical proxy. Ignore
  substitute baskets. A proxy to a public direct equity supplies one holding. Show missing proxy compositions
  as uncovered. Use the unlevered composition and apply the held instrument's leverage once.
- Keep `recompute_pending`, `needs_confirmation`, an unknown effective date and any loss of company coverage
  visible. Label compositions of funds with unknown replication as *replication unconfirmed*.
- Preserve manual company keys and splits on merges, export and deletion. Keep automatic compositions and
  observations local to the installation. Do not exchange sector data over GTNet.

## 6. Visibility and private securities

Use `SectorAccessService.canRead(idSecuritycurrency)` throughout each proxy chain. A global security is
readable by every tenant, a private one by its owner tenant.
The composition and the top constituents of a security are shown wherever the security is readable. No
endpoint returns the `fund_holding` or `fund_bond_holding` of a security the caller cannot read, and the reports read
only positions the caller may already see, through the same authorization as the existing position query.

- Represent a private direct equity or direct bond by a separate `PRIVATE_POSITION` keyed by `id_securitycurrency`,
  even when two names coincide. Use its manual sector profile or `UNCLASSIFIED`.
- In the company report prefer the public issue's sector and use `file_sector` and `file_name` only within the
  readable private composition. Keep unidentified rows out of company totals. Exclude private identifiers from
  provider requests and private texts from shared rows, conflict lists and other tenants' reports and exports.
- The bond rows of a private holdings file create no shared `bond_issuer`; they stay unidentified in that fund.

## 7. Deployment and configuration

- Guard the endpoints with `FeatureConfig.isSector()` and frontend entries with
  `GlobalparameterService.useSector()`. Return 404 and hide the views when `gt.use.sector=false`.
- Keep network sources opt-in beyond the default. Document retrieval, storage, visibility to multiple tenants,
  export and redistribution for any new data in the administrator manual.

## 8. Verification

### 8.1 Checks by step

- **3b** — In `SectorCalculatorTest`, check that the bond rows of one issuer aggregate into one bond holding with
  summed net and gross weight in their sleeve, that a US bond ISIN yields the issuer key `C:` plus the CUSIP issuer
  number of the company's shares, that coupon and maturity drop out of a name key, that a row without ISIN and name
  stays unidentified, and that the sleeve sector weights are the same as without the aggregation. In
  `SectorReportIntegrationTest`, check that a direct bond with an assigned issuer and a fund with bond holdings
  survive a recalculation of the fund.
- **3c** — In `CountryAllocationCalculatorTest`, a portfolio holds a Novartis share, a Novartis direct bond, an equity
  fund, a bond fund and a multi-asset fund. Check that the rows are grouped by reporting asset class, that the bond
  fund contributes the countries of its bond issuers under Fixed income, that the multi-asset fund splits by sleeve,
  that the rows of a class sum to its class total, and that the class totals sum to the denominator.
- **3d** — In `LookThroughCalculatorTest`, the same portfolio. Check that the Novartis share appears under Equities
  and the Novartis bond, held directly and through the bond fund, under Fixed income, as two rows that are not summed
  and that each name the other class in their detail; that a US bond issuer joins the company of its shares only within
  Fixed income; and that company and closing rows of every class sum to the class total.
- **4d** — In `SectorReportIntegrationTest`, a portfolio holds a long CFD on a share with the share as proxy and a
  short CFD on an index with a physical ETF on that index as proxy, both with a value per point of 1. Check that each
  CFD contributes its signed notional to the sectors of its proxy under its own asset class, that the
  `LEVERAGE_RESIDUAL` row holds account value minus notional, that leaves and class totals still sum to the
  denominator, and that a CFD without proxy puts its whole notional into `UNCLASSIFIED`. Check that a Forex position
  stays under `OUTSIDE_CLASSIFICATION` with its account value. In `LookThroughCalculatorTest` and
  `CountryAllocationCalculatorTest`, check that a short notional reduces the net amount of a company and a country in
  the CFD's class, and that the rows still sum to the denominator.

---

## 9. Stages and implementation steps

| Stage | Content | Steps |
|---|---|---|
| 3 | Bond issuers and asset classes in the country and company views (§9.5) | 3b, 3c, 3d |
| 4 | Margin instruments (§9.4) | 4d |

The steps are done one after another, each by an agent that starts without the context of the previous one. A step
is complete in itself: it compiles, it leaves the application working with `gt.use.sector=false`, and it is committed
before the next step starts.

### 9.1 Rules for every step

- **Start**: the first row of §9.2 is the next step. Read §1, the sections the step names, and the last commit found
  by `git log --grep "Sector step" -1 --stat`, which shows what the step before delivered. Re-verify every
  `file:line` and method name the step relies on against the tree; this document is a plan, the code is the truth.
- **Branch**: none. Work on `master`.
- **Switch**: check `gt.use.sector` on each new REST endpoint, menu entry, scheduled run and save hook (§7).
- **Migration**: every schema change of any step is appended to
  `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql` and to the test migration
  `V28__sector_classification.sql`, idempotent as the root `CLAUDE.md` requires. A database that already ran the
  earlier content gets its checksum repaired. The feature ships in release 0.41.0.
- **New tables**: follow the `new-entity` skill for the export and delete definition and the limit key.
- **Formatting**: never run `mvn spotless:apply` without `-DspotlessFiles`; keep new lines within 120 characters.
- **Tests**: only the tests the step lists, as pure functions over real objects or as integration tests against
  `grafioschtrader_t` with `@GTIntegrationTestContext`. No Mockito. Tests are written in the step; they run when the
  user asks for it.
- **Done**: `cd backend && mvn clean install -DskipTests` ends with zero compiler `[WARNING]` lines; a step that touches
  the frontend also passes `cd frontend && npm run build` and `npm run format:check`.
- **Commit**: one commit per step, message `Sector step <id>: <summary>`, ending with the attribution line. The
  commit is made when the user agrees. The commit prefix makes the whole feature revertible newest first with
  `git revert`.
- **Specification**: at the end of the step, as the `specification` skill requires for staged delivery: refresh the
  *Code baseline* line, remove the finished step's rows from §9.2 and §9.3, and remove the rules that only that step
  needed. Rules a later step still implements stay. The specification is part of the step's commit. After
  the last step, transfer user-visible behaviour and limitations to the gt-user-manual before deleting this file.

### 9.2 Steps

| Step | Content | Needs |
|---|---|---|
| 3b | Bond issuers of direct bonds and of the bond rows of funds (§9.5). Checks in §8.1. | — |
| 3c | Country view by asset class with the three charts (§9.5). Checks in §8.1. | 3b |
| 3d | Company view by asset class with the three charts (§9.5). Checks in §8.1. | 3b, 3c |
| 4d | CFD exposure through the proxy of its underlying (§9.4). Checks in §8.1. | 3d |

### 9.3 State after each step

| Step | State |
|---|---|
| 3b | Bond issuers stored and administered; the views still show bonds as before. |
| 3c | Countries released by asset class, bond funds with the countries of their issuers. |
| 3d | Companies released by asset class, bonds looked through to their issuers. |
| 4d | CFDs on shares, ETFs and indices released in all three views. |

### 9.4 Margin instruments (stage 4)

`SectorProxyService.excluded` puts every margin instrument (`Security.isMarginInstrument()`: CFD and Forex) outside the
classification, and `SectorReportDataService.load` and `LookThroughDataService.load` skip them. The allocation, the
company report and the country view therefore show such a position once, with its account value, under
`OUTSIDE_CLASSIFICATION` (`PositionKind.MARGIN` in `LookThroughCalculator` and `CountryAllocationCalculator`). The
account value of a margin position is margin plus open result, so a short CFD of CHF 10,000 on a technology ETF appears
as a few hundred francs and its sector risk is not visible.

- **Scope**: a security of `SpecialInvestmentInstruments.CFD` whose asset class category is not `CURRENCY_PAIR`,
  `CURRENCY_CASH` or `CURRENCY_FOREIGN`. `excluded` keeps Forex, `NON_INVESTABLE_INDICES` and the currency categories;
  every caller of it (`SectorAccessService.lockForWrite`, `SectorConfigService`, `SectorPanelService` and both `load`
  methods) then admits such a CFD.
- **Underlying**: a CFD carries no ISIN (`Security.clearUnusedFields`) and no composition of its own. It reaches its
  underlying only through `security_sector_config.id_proxy_securitycurrency`: a public direct equity, an ETF or a
  fund, along the chain of `SectorProxyService.terminal`. `needsProxy` is true for a CFD, `validate` accepts a CFD as
  owner, and no connector or holdings load runs for one. A CFD on an index points at a physical ETF on that index,
  because a `NON_INVESTABLE_INDICES` security has no composition. The sector panel of a CFD offers only the proxy.
  A CFD without proxy puts its whole notional into `UNCLASSIFIED`, as a leveraged product without proxy does.
- **Exposure**: the exposure B of a CFD is its signed notional in the main currency: the sum, over the entries of
  `SecurityPositionSummary.getTransactionsMarginOpenUnitsMap()` that are not `markForRemove`, of
  `openUnits × openTransaction.getValuePerPoint() × price × reportExchangeRate`. `openUnits` is negative for a short,
  because `SecurityBaseCalc.createCalcTransactionPos` negates the units of a margin `REDUCE`. `valueSecurityMC` is
  used instead only if it holds the same amount at the cutoff, after the hypothetical close of the valuation has
  adjusted `openUnitsTimeValuePerPoint`. The leverage factor of the security is not applied again: the notional is
  already the full exposure.
- **Arithmetic**: the account value V stays in the denominator. B is distributed by the weights of the proxy and
  V − B closes as `LEVERAGE_RESIDUAL` of the reporting class. Each calculation takes B per position instead of V × L:
  `SectorAllocationReport.Allocation.addClassified`, `LookThroughCalculator.Position` and
  `CountryAllocationCalculator` receive B from the data services, which set V × L for every other position.
  `PositionKind.MARGIN` remains for the positions still outside the classification.
- **Reporting class**: the category of the CFD's own asset class, as for every position, so an equity CFD lands under
  Equities and a commodity CFD with a proxy to an exchange-traded commodity under Commodities. Coverage counts
  |B| × gross weight.
- **Drill-down**: `SectorAllocationDto.ContributionDto` and the contribution rows of the company and country views
  carry B. The contribution table shows it in a column `EXPOSURE` (*Exposure* / DE *Engagement*).
- **Company and country views**: within the CFD's reporting class, a CFD with a direct equity as proxy contributes B
  to that company, one with a fund as proxy contributes B times each holding weight. A short notional reduces the net
  amount of a company and of a country. The overlap of funds leaves CFDs out.

### 9.5 Bond issuers and asset classes (stage 3)

`SectorCalculator.holdings` turns the bond and convertible rows of a holdings file into sector weights of the sleeves
`FIXED_INCOME` and `CONVERTIBLE_BOND` and drops their name and country; only equity rows become `fund_holding`.
`LookThroughCalculator` closes a direct bond (`PositionKind.DIRECT_NON_EQUITY`) and the bond part of a fund as
`NON_EQUITY`, and `CountryAllocationCalculator.addFund` gives a country only to holdings with an equity issue, so
every bond fund lands in `UNKNOWN_COUNTRY`. Neither view knows an asset class, while `SectorAllocationDto` groups its
rows by reporting asset class: the class of the held instrument, or for a multi-asset fund the class of the sleeve
(`SectorSleeve.resolve`).

**Step 3b — bond issuers.**

- **Schema**, appended to both migrations:
  `bond_issuer (id_bond_issuer INT AUTO_INCREMENT PRIMARY KEY, issuer_key VARCHAR(80) NOT NULL UNIQUE,
  name VARCHAR(100) NULL, company_key VARCHAR(20) NULL, company_key_origin TINYINT NULL, sector TINYINT NULL,
  country_code CHAR(2) NULL, country_kind TINYINT NULL, updated_time TIMESTAMP)`;
  `fund_bond_holding (id_securitycurrency INT NOT NULL, id_bond_issuer INT NOT NULL, sleeve TINYINT NOT NULL,
  weight DOUBLE NOT NULL, gross_weight DOUBLE NOT NULL, PRIMARY KEY (id_securitycurrency, id_bond_issuer, sleeve))`
  with cascading foreign keys to `security` and `bond_issuer`; `security_sector_config.id_bond_issuer INT NULL` for
  the issuer of a direct bond.
- **Connectors**: `RawPosition.name` carries the issuer or security name of a bond row. Xtrackers, Invesco, Amundi,
  VanEck and L&G pass it already; the iShares connector adds the name column of its holdings component to `COLUMNS`
  as an optional column.
- **Publication**: `SectorCalculator.holdings` aggregates each bond or convertible row by issuer key into the
  composition next to the sleeve weights, so the sleeve sector weights do not change. `SectorCalculator.recalculate`
  keeps the bond holdings. The publication writes `fund_bond_holding` together with `fund_holding` and creates missing
  `bond_issuer` rows. An issuer takes the name, the mapped bond sector and the country of its largest absolute row;
  the country resolves through `EquityIdentifiers.countryCode` and the `country` dataset of `provider_value_map` and
  has the kind location of risk. A list of more issuers than `gt.sector.holdings.file.max.rows` keeps the largest and
  leaves the rest unidentified.
- **Direct bond**: a US or Canadian ISIN gives the issuer automatically. For every other direct bond an administrator,
  or the owner of a private bond, chooses the issuer in the sector panel under **Choose issuer**
  (`SECTOR_SET_BOND_ISSUER`, DE *Emittent wählen*) from the existing issuers or by entering a new name. The issuer
  country of the security fills a missing issuer country. A private choice counts against the daily budget of
  `SecuritySectorProfile`, as a manual distribution does.
- **Company key**: an issuer key `C:` sets `company_key` automatically. The company key administration lists bond
  issuers beside equity issues, and an administrator assigns, withdraws or splits their keys as for equities.
- **Lifecycle**: `bond_issuer` and `fund_bond_holding` follow `equity_issue` and `fund_holding` in
  `MyDataExportDeleteDefinition` and `ExportDefinitionCoverageTest`. The sector load deletes an issuer without bond
  holding, without direct bond and without manual company key, as `EquityIssue.deleteUnreferenced` does.

**Step 3c — countries by asset class.**

- `CountryAllocationCalculator` attributes each position to its reporting asset class as `SectorAllocationReport`
  does. Within a class it orders the country rows by descending amount, then `UNKNOWN_COUNTRY` and
  `LEVERAGE_RESIDUAL` of that class. `OUTSIDE_CLASSIFICATION` and `CASH` keep their own classes, as in the sector
  allocation.
- A fund contributes B × w to the issue country of each identified equity holding, as today, and B × w to the country
  of each bond issuer, each in the class of its sleeve. The rest of B goes to `UNKNOWN_COUNTRY` of the held class.
  A direct bond contributes to the country of its issuer, else to the issuer country of the security.
- `CountryAllocationDto` takes the shape of `SectorAllocationDto`: rows with `rowId`, `assetclassType`,
  `percentageOfAssetclass` and their sources, plus `assetclassTotals`. A country row keeps its location-of-risk part.
  The endpoints `/tenantcountries` and `/{idPortfolio}/portfoliocountries` stay.
- The *Countries* tab of `look-through.component.ts` shows the table grouped by asset class and, in the lower display
  area, the three charts of the sector allocation: treemap, sunburst and signed bars.
  `sector-allocation-chart.component.ts` and `model/sector.allocation.chart.ts` are generalised to an asset class →
  leaf hierarchy that both views use; treemap and sunburst are disabled while a leaf is negative or the total is not
  positive, as today.

**Step 3d — companies by asset class.**

- `LookThroughCalculator` groups company rows by reporting asset class. Equity issues and bond issuers both become
  company rows of their class: a company group when a `company_key` joins them, a `LISTING` row for a single equity
  issue and a `BOND_ISSUER` row for a single bond issuer. A company never sums across classes, so a Novartis share
  appears under Equities and a Novartis bond under Fixed income.
- `CompanyRowDto` gains `assetclassType` and `otherClasses`, the amounts of the same company in the other classes, so
  that the detail shows how much of the company is held as shares and how much as bonds. `IssueDto` names whether it
  is an equity issue or a bond issuer.
- Per class, the closing rows `PRIVATE_POSITION`, `NOT_IDENTIFIED` (also a direct bond without issuer),
  `FUND_REMAINDER`, `NON_EQUITY` and `LEVERAGE_RESIDUAL` close the company rows on the class total;
  `OUTSIDE_CLASSIFICATION` and `CASH` keep their own classes. `FundDto.identified` counts equity issues and bond
  issuers, and `nonEquity` keeps only the other assets.
- `ConcentrationDto` is computed per asset class and carried in each class total; `companyCoverage` counts equity
  issues and bond issuers. The overlap of funds stays limited to equity holdings.
- The *Companies* tab shows the table grouped by asset class and the three charts of step 3c. Per class the charts
  show the 15 companies with the largest absolute amount and one node *Other companies* (`OTHER_COMPANIES`) with the
  rest.

---

## 10. Open questions

| # | Question | Notes |
|---|----------|-------|
| Q1 | Eulerpool terms for storing holdings | Verify the installation’s permitted storage and display (§7). |
| Q2 | Issuer connectors after iShares, Xtrackers, SPDR, Invesco UCITS, VanEck, Amundi and L&G | Invesco US holdings identify a position by CUSIP and ticker without an exchange; an ISIN built from a CUSIP carries the wrong country for a Canadian issuer, so such rows need an issuer-country check before they are linked. UBS refuses automated requests (HTTP 403 from its bot protection) and is out of reach. Vanguard Europe renders only the ten largest positions; its full list comes from an internal GraphQL service that requires the client identifier of the Vanguard website. ProShares funds hold swaps and futures and are covered by a proxy. SPDR UCITS funds are not yet covered. |
| Q3 | Machine-readable replication for Xtrackers and SPDR | Use issuer product data as for iShares. |
| Q4 | Industry level | Needs a licence-clean list (§4). |
| Q5 | Seeding from a sectoral `subCategoryNLS` | A possible extension based on `SubCategoryDetector`. |
| Q6 | Further extensions | Which additions below would be useful? |

- A read-only MCP tool returning the sector allocation and look-through DTOs, with the tenant from the token.
- A watchlist column with the canonical sector of a direct equity.
- Recursive funds of funds, multiplying path weights and stopping at cycles with a visible remainder.
- Separate long and short overlap.
- `company_key` from GLEIF outside the US, for equity issues and bond issuers. An LEI has 20 characters and fits the
  column.
