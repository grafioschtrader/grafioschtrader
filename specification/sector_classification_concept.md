# Sector Classification and Portfolio Look-through

**Code baseline:** backend 0.40.7.1, highest Flyway script `V0_40_8__yahoo_cboe_bzx_code.sql`.

Extend the sector allocation report with a *Look-through* (DE *Durchblick*) view at tenant and portfolio level.
A holder of one share and three funds containing the same share should be able to see the total exposure, the
contribution of each position, how the funds overlap and which countries their issuers belong to.

## 1. Decisions

| Topic | Decision |
|---|---|
| Scope | Keep the positions and cutoff valuation of `SectorAllocationReport.getAllocation` (§7.0). |
| Identity | Resolve an issue before grouping it by company (§5). Include constituents without a GT security. |
| Arithmetic | Use unrounded `double` amounts and signed weights. Apply leverage once. Show each gap (§7.3). |
| History | Use the latest composition for all valuation dates. State this in the answer for a past date. |
| Visibility | Use the permissions of the position query and check the composition and proxy chain (§6). |
| Countries | Use the issuer's country. Keep `Assetclass.subCategoryNLS` independent of these reports (§11.4). |
| Delivery | Implement the steps of §11 in order, with a separate commit for each step. |

## 2. Questions the reports answer

- How much of a company do I hold directly and how much through each fund?
- Do two funds own the same companies, even if they hold different share classes?
- How much of the portfolio can be attributed to a company, a sector or an issuer country?
- How do the largest exposures change when I include cash?

## 3. Data sources

Use the last published composition. Keep a partial list at its published weights and display the uncovered
amount. Aggregated sector distributions provide sector coverage only. In particular, keep the top ten of Yahoo
`topHoldings` out of the company report. A nested fund stays in the remainder (Q8).

Use FinanceDatabase and Eulerpool equity profiles for the country of an issuer (§11.4). For iShares, read
`countryOfRisk` alongside the identifiers from
`componentsByNameMap.holdings.containersByNameMap.all.dataPointsByNameMap`. Check column lengths before
matching the rows. Keep the distinction between issuer country and location of risk.

## 4. Taxonomy

- Use `grafioschtrader.types.EconomicSector` for weights and `EconomicSector.macroGroup()` for macro totals.
  Neither residual has a macro group. Use the enum names as NLS keys and `economic.sector.ts` for the frontend.
- `NON_EQUITY` takes bonds, cash held by a fund, money market, commodities and derivatives; `UNCLASSIFIED` takes what
  no source classified and every security without a profile. Reports list both last.

Distinguish the kind of report row (`ReportRowType`, §7) from its sector. Use the NLS keys `LEVERAGE_RESIDUAL`,
`OUTSIDE_CLASSIFICATION`, `FUND_REMAINDER` and `LOOK_THROUGH` for the corresponding rows and view.
Industry groups and industries are a later extension and need their own licence-clean list.

## 5. Identity and composition

- Join direct holdings on the validated ISIN of `equity_issue`, else the MIC and full symbol of
  `equity_issue_listing`. Preserve the full symbol to distinguish share classes. Several GT securities may share
  one ISIN. Use `id_securitycurrency` only for navigation to a global security. Show the ISIN if the name is missing.
- The canonical sector belongs to the issue. Mark a company with different sectors on its share classes and show
  each issue's sector in the detail (§7.3).
- Use signed net weights from `fund_holding` for valuation and original gross weights for coverage, including both
  sides of offsetting positions. Read `unidentified_gross_weight` separately from `unresolved_gross_weight` in
  `security_sector_profile`. Use the published `security_sector_weight` for sector allocation.
- For a synthetic or leveraged product use the published economic exposure through its physical proxy. Ignore
  substitute baskets. A proxy to a public direct equity supplies one holding. Show missing proxy compositions
  as uncovered. Use the unlevered composition and apply the held instrument's leverage once (§7).
- Keep `recompute_pending`, `needs_confirmation`, an unknown effective date and any loss of company coverage
  visible. Label compositions of funds with unknown replication as *replication unconfirmed*.
- Preserve manual company keys and splits on merges, export and deletion (§9). Keep automatic compositions and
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

## 7. Reports

### 7.0 Valuation, amounts and rows

All amounts are in the main currency and computed in the backend. Every report of this section uses one valuation
path, whatever the cash option:

1. Use the tenant or portfolio valuation of `SecurityGroupByAssetclassWithCashReport`, as in
   `SectorAllocationReport.getAllocation`. Pass `includeClosedPosition` and `untilDate` unchanged.
   A portfolio with cash only is a valid input.
2. Keep the cutoff rates from `SecurityGroupByBaseReport.cutoffExchangeRates`. A position without a rate has
   `priceMissing = true` and amount 0. Show the count and names from `SectorReportInfoDto.priceMissing`.
3. Separate cash after valuation. *Include cash* changes only the `CASH` row, the denominator and the figures
   derived from it.

For security position `j`:

- Read `V_j` from the unrounded field `SecurityPositionSummary.accountValueSecurityMC`. For a non-margin instrument
  it equals `valueSecurityMC`. For a cash account (`id < 0`) only `accountValueSecurityMC` keeps the balance.
- `L_j = leverageFactor` of the held instrument; `B_j = V_j × L_j` (`securityRiskMC = valueSecurityMC ×
  leverageFactor`, `SecurityPositionGroupSummary.java:142–143`).
- **Margin instruments** (`isMarginInstrument()` for CFD and Forex) contribute `V_j` once without leverage to the
  denominator and to `OUTSIDE_CLASSIFICATION`.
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

### 7.1 Report scope

Keep the *Dominant sector* grouping of the securities-account report independent of the look-through view.

### 7.2 Sector allocation

Move `SectorAllocationComponent` into the tab *Sectors* at tenant and portfolio level. Preserve its denominator,
coverage, drill-down and chart. Use horizontal bars for negative amounts, a pie for non-negative amounts and
no chart for a zero total.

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

## 8. Deployment and configuration

- Guard the endpoints with `FeatureConfig.isSector()` and frontend entries with
  `GlobalparameterService.useSector()`. Return 404 and hide the views when `gt.use.sector=false`.
- Link the first-installation hint to the sector panel and to the administrator help for `gt.sector.sources`.
  The default `derived,yahoo` has no holdings provider. Issuer files (`ishares`, `xtrackers`, `spdr`) and
  `eulerpool` holdings are optional. An empty list permits local calculations and file imports.
- Keep network sources opt-in beyond the default. Document retrieval, storage, visibility to multiple tenants,
  export and redistribution for any new data in the administrator manual.

## 9. Company key administration

Add company key assignment and splitting (§7.3) to the classification conflicts view (`SectorConflictTableComponent`,
`ROLE_ADMIN`). Include both issues of a blocked merge. Allow the administrator to withdraw a conflicting manual sector
or company key before retrying the merge. Preserve manual choices when an automatic proposal changes. Recompute
affected funds, proxies and direct positions marked by the resolver.

## 10. Verification

**Pure tests** with fixed inputs, no database:

- the look-through rows of §7.3: the mixed fund closes on 1 000 CHF; with `L = −1` contributions of −1 000 and a
  residual of +2 000 give 1 000 CHF; the example of 1 540 CHF in every import order;
- the overlap: two funds without common issues give 0, never a negative value; a fund with a negative weight is *not
  comparable*; share classes of one company give 100 % company and 0 % issue overlap.

**Acceptance slice** for the implementation: a direct SIX share, a physical world ETF holding the same share, a second
ETF, a mixed fund, a US ETF, a swap ETF with proxy, a CH fund without a source (manual holdings file); plus colliding
tickers, one ISIN on two exchanges, an incomplete top list and a failed refresh.

---

## 11. Stages and implementation steps

| Stage | Content | Steps |
|---|---|---|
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
- **Switch**: check `gt.use.sector` on each new REST endpoint, menu entry, scheduled run and save hook (§8).
- **Migration**: every schema change of any step is appended to `V0_40_8__yahoo_cboe_bzx_code.sql` and to the test
  migration `V28__sector_classification.sql`, idempotent as the root `CLAUDE.md` requires. A database that already ran
  the earlier content gets its checksum repaired. The release carrying the feature requires at least version 0.40.8.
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
  *Code baseline* line, remove the finished step's rows from §11.2 and §11.3, and remove the rules that only that step
  needed. Rules a later step still implements stay. The updated specification is part of the step's commit. After
  step 3a the specification is deleted, the gt-user-manual pass done first.

### 11.2 Steps

| Step | Content | Needs |
|---|---|---|
| 2a | Company rows (§5–§7), overlap, concentration, REST, company key administration (§9), pure tests (§10). | — |
| 2b | Look-through tabs *Sectors*, *Companies*, *Overlap*, company key UI and first-installation hint (§7–§9). | 2a |
| 3a | Countries (§11.4), backend and frontend tab. | 2b, Q7 for the region tab |

### 11.3 State after each step

| Step | State |
|---|---|
| 2a, 2b | Look-through released. |
| 3a | Countries released. |

### 11.4 Countries (stage 3)

The country of a company is the **issuer's country** as a source states it — FinanceDatabase `country`, Eulerpool
profile `country` — stored in `equity_issue.country_code` with `country_source`. Use iShares `countryOfRisk` only
when no other source names a country and mark it as the location of risk. A public direct equity
takes its issue's country, else `Security.issuerCountry`; a fund's countries
come from its constituents — its own `issuerCountry` is the domicile (IE, LU), never its country distribution. A fund
without composition and an issue without country count as *unknown country*, a row separate from the fund domicile.
Country tab first; the region tab follows the decision of Q7.

---

## 12. Open questions

| # | Question | Notes |
|---|----------|-------|
| Q1 | Eulerpool terms for storing holdings | Verify the installation’s permitted storage and display (§8). |
| Q2 | Issuer connectors after iShares, Xtrackers and SPDR | Consider UBS, Vanguard, ProShares and Invesco. |
| Q3 | Machine-readable replication for Xtrackers and SPDR | Use issuer product data as for iShares. |
| Q4 | Industry level | Needs a licence-clean list (§4). |
| Q5 | Single-stock CFDs | Requires an underlying link and a decision on exposure for margin positions. |
| Q6 | Seeding from a sectoral `subCategoryNLS` | A possible extension based on `SubCategoryDetector`. |
| Q7 | Region list for stage 3 | Which regions, and how countries map to them (developed / emerging, continents). |
| Q8 | Further extensions | Which additions below would be useful? |

- A read-only MCP tool returning the DTOs of §7.2 and §7.3 from the same reports, with the tenant from the token.
- A watchlist column with the canonical sector of a direct equity.
- Sectors of bond issuers.
- Recursive funds of funds, multiplying path weights and stopping at cycles with a visible remainder.
- Separate long and short overlap.
- `company_key` from GLEIF outside the US. An LEI has 20 characters and fits the column.
