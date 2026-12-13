# Sector Classification and Portfolio Look-through

**Code baseline:** backend 0.40.7.1, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`.

Extend *Look-through* (DE *Durchblick*) for a tenant or a portfolio: count a CFD on a share, an ETF or an index with
the exposure of its underlying (§9.4), and group the countries of the look-through by region (§9.5).

## 1. Decisions

| Topic | Decision |
|---|---|
| Identity | Resolve an equity issue before grouping it by company (§5). Include equities without a GT security. |
| Arithmetic | Use unrounded `double` amounts and signed weights. Apply leverage once. Show each gap as a row (§9.4, §9.5). |
| History | Use the latest composition for all valuation dates. State this in the answer for a past date. |
| Visibility | Use the permissions of the position query and check the composition and proxy chain (§6). |
| Margin instruments | A CFD counts with the signed notional of its underlying, reached through its proxy. Forex stays outside the classification (§9.4). |
| Regions | Group the country rows of the look-through. Keep `Assetclass.subCategoryNLS` independent of them (§9.5). |
| Delivery | Implement the steps of §9 in order, with a separate commit for each step. |

## 2. Questions the reports answer

- How much of a company do I hold directly and how much through each fund?
- What part of my fixed income is sovereign debt, and how much still lacks an issuer classification?
- Do two funds own the same companies, even if they hold different share classes?
- How much of the portfolio can be attributed to a company, a sector or an issuer country?
- How do the largest exposures change when I include cash?
- How much sector exposure do my CFDs add, and how much do my short CFDs hedge?

## 3. Data sources

Use the last published composition. Keep a partial list at its published weights and display the uncovered
amount. Aggregated sector distributions provide sector coverage only. In particular, keep the top ten of Yahoo
`topHoldings` out of the company report. A nested fund stays in the remainder (Q7).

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

Use enum names as NLS keys with one distinction. In sector allocation use `OTHER_ASSETS` (*Other assets* / DE
*Sonstige Anlagen*) for `NON_EQUITY`. Keep *Non-equity* for the company report, where that total includes all bonds.
Provide English and German application texts for labels, tooltips and validation.

Distinguish the kind of report row (`ReportRowType`) from its sector. Use the NLS keys `LEVERAGE_RESIDUAL`,
`OUTSIDE_CLASSIFICATION`, `FUND_REMAINDER` and `LOOK_THROUGH` for the corresponding rows and view.
Industry groups and industries are a later extension and need their own licence-clean list.

## 5. Identity and composition

- Join direct equities on the validated ISIN of `equity_issue`, else the MIC and full symbol of
  `equity_issue_listing`. Preserve the full symbol to distinguish share classes. Several GT securities may share
  one ISIN. Use `id_securitycurrency` only for navigation to a global security. Show the ISIN if the name is missing.
- The canonical equity sector belongs to the issue. Mark a company with different sectors on its share classes and show
  each issue's sector in the detail.
- Use signed net weights from `fund_holding` for valuation and original gross weights for coverage, including both
  sides of offsetting positions. Read `unidentified_gross_weight` separately from `unresolved_gross_weight` in
  `security_sector_profile`. Use the published `security_sector_weight` for sector allocation.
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
endpoint returns the `fund_holding` of a security the caller cannot read, and the reports read only positions the
caller may already see, through the same authorization as the existing position query.

- Represent a private direct equity by a separate `PRIVATE_POSITION` keyed by `id_securitycurrency`, even when two
  names coincide. Use its manual sector profile or `UNCLASSIFIED`.
- In the company report prefer the public issue's sector and use `file_sector` and `file_name` only within the
  readable private composition. Keep unidentified rows out of company totals. Exclude private identifiers from
  provider requests and private texts from shared rows, conflict lists and other tenants' reports and exports.

## 7. Deployment and configuration

- Guard the endpoints with `FeatureConfig.isSector()` and frontend entries with
  `GlobalparameterService.useSector()`. Return 404 and hide the views when `gt.use.sector=false`.
- Keep network sources opt-in beyond the default. Document retrieval, storage, visibility to multiple tenants,
  export and redistribution for any new data in the administrator manual.

## 8. Verification

### 8.1 Checks by step

- **4d** — In `SectorReportIntegrationTest`, a portfolio holds a long CFD on a share with the share as proxy and a short
  CFD on an index with a physical ETF on that index as proxy, both with a value per point of 1. Check that each CFD
  contributes its signed notional to the sectors of its proxy under its own asset class, that the
  `LEVERAGE_RESIDUAL` row holds account value minus notional, that leaves and class totals still sum to the
  denominator, and that a CFD without proxy puts its whole notional into `UNCLASSIFIED`. Check that a Forex position
  stays under `OUTSIDE_CLASSIFICATION` with its account value. In `LookThroughCalculatorTest` and
  `CountryAllocationCalculatorTest`, check that a short notional reduces the net amount of a company and a country,
  and that the rows still sum to the denominator.
- **3b** — Check that every country of the list lands in one region, an unlisted country in *Other countries*, and
  that region rows plus closing rows equal the denominator for both scopes in `CountryAllocationCalculatorTest`.

---

## 9. Stages and implementation steps

| Stage | Content | Steps |
|---|---|---|
| 3 | Regions (§9.5) | 3b |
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
| 4d | CFD exposure through the proxy of its underlying (§9.4). Checks in §8.1. | — |
| 3b | Region tab (§9.5). Checks in §8.1. | Q6 |

### 9.3 State after each step

| Step | State |
|---|---|
| 4d | CFDs on shares, ETFs and indices released in all three views. |
| 3b | Regions released. |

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
- **Company and country views**: a CFD with a direct equity as proxy contributes B to that company, one with a fund as
  proxy contributes B times each holding weight. A short notional reduces the net amount of a company and of a country.
  The overlap of funds leaves CFDs out.

### 9.5 Regions (stage 3)

`CountryAllocationCalculator` already attributes every position to the ISO 3166 alpha-2 code of its issuer country
and closes the rows with `UNKNOWN_COUNTRY`, leverage residual, outside classification and cash;
`LookThroughReport.getCountries` serves it at `/tenantcountries` and `/{idPortfolio}/portfoliocountries`, and the
*Countries* tab of `look-through.component.ts` shows it. A country row carries the part whose country is only a
fund's location of risk.

Add a *Regions* tab after *Countries*. It groups the country rows by the region list of Q6 in the backend, so that
the frontend keeps no country-to-region table: each country belongs to exactly one region, a country missing from
the list goes to a region *Other countries*, and `UNKNOWN_COUNTRY` and the other closing rows stay as they are. A
region row expands to its countries with their amounts and the location-of-risk part. Region and country rows
together with the closing rows sum to the denominator, as in the country view. The endpoints follow the country
endpoints and check `gt.use.sector`.

---

## 10. Open questions

| # | Question | Notes |
|---|----------|-------|
| Q1 | Eulerpool terms for storing holdings | Verify the installation’s permitted storage and display (§7). |
| Q2 | Issuer connectors after iShares, Xtrackers, SPDR, Invesco UCITS, VanEck and Amundi | Invesco US holdings identify a position by CUSIP and ticker without an exchange; an ISIN built from a CUSIP carries the wrong country for a Canadian issuer, so such rows need an issuer-country check before they are linked. UBS refuses automated requests (HTTP 403 from its bot protection) and is out of reach. Vanguard Europe renders only the ten largest positions; its full list comes from an internal GraphQL service that requires the client identifier of the Vanguard website. ProShares funds hold swaps and futures and are covered by a proxy. L&G publishes the full basket of an ETF as CSV at `fundcentres.landg.com/srp/documents-id/<uuid>/Fundholdings.csv`: description, ISIN, trading currency and weight as a fraction, with the trade date and a record count, without sector or country. The file needs no session. Its address appears only in the `static-data` JSON of the product page, which the server renders after the location and investor-type selection; a plain request carrying the cookies `srpperm` and `srpperm-multiaudience-UT-<type>-JR-<country>` receives it. The fund list `/srp/api/fund-centre/48?audience=<id>&language=1` maps a share class ISIN to its product page. The selection is reserved to qualified investors in Switzerland, and the terms allow use for own purposes only. |
| Q3 | Machine-readable replication for Xtrackers and SPDR | Use issuer product data as for iShares. |
| Q4 | Industry level | Needs a licence-clean list (§4). |
| Q5 | Seeding from a sectoral `subCategoryNLS` | A possible extension based on `SubCategoryDetector`. |
| Q6 | Region list for stage 3 | Which regions, and how countries map to them (developed / emerging, continents). |
| Q7 | Further extensions | Which additions below would be useful? |

- A read-only MCP tool returning the sector allocation and look-through DTOs, with the tenant from the token.
- A watchlist column with the canonical sector of a direct equity.
- Recursive funds of funds, multiplying path weights and stopping at cycles with a visible remainder.
- Separate long and short overlap.
- `company_key` from GLEIF outside the US. An LEI has 20 characters and fits the column.
