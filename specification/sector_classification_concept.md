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
| Arithmetic | Use unrounded `double` amounts and signed weights. Apply leverage once. Show each gap as a row (§7.0). |
| History | Use the latest composition for all valuation dates. State this in the answer for a past date. |
| Visibility | Use the permissions of the position query and check the composition and proxy chain (§6). |
| Countries | Use the issuer's country. Keep `Assetclass.subCategoryNLS` independent of these reports (§10.4). |
| Delivery | Implement the steps of §10 in order, with a separate commit for each step. |

## 2. Questions the reports answer

- How much of a company do I hold directly and how much through each fund?
- Do two funds own the same companies, even if they hold different share classes?
- How much of the portfolio can be attributed to a company, a sector or an issuer country?
- How do the largest exposures change when I include cash?

## 3. Data sources

Use the last published composition. Keep a partial list at its published weights and display the uncovered
amount. Aggregated sector distributions provide sector coverage only. In particular, keep the top ten of Yahoo
`topHoldings` out of the company report. A nested fund stays in the remainder (Q8).

Use FinanceDatabase and Eulerpool equity profiles for the country of an issuer (§10.4). For iShares, read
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
  each issue's sector in the detail.
- Use signed net weights from `fund_holding` for valuation and original gross weights for coverage, including both
  sides of offsetting positions. Read `unidentified_gross_weight` separately from `unresolved_gross_weight` in
  `security_sector_profile`. Use the published `security_sector_weight` for sector allocation.
- For a synthetic or leveraged product use the published economic exposure through its physical proxy. Ignore
  substitute baskets. A proxy to a public direct equity supplies one holding. Show missing proxy compositions
  as uncovered. Use the unlevered composition and apply the held instrument's leverage once (§7).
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

---

## 8. Deployment and configuration

- Guard the endpoints with `FeatureConfig.isSector()` and frontend entries with
  `GlobalparameterService.useSector()`. Return 404 and hide the views when `gt.use.sector=false`.
- Keep network sources opt-in beyond the default. Document retrieval, storage, visibility to multiple tenants,
  export and redistribution for any new data in the administrator manual.

## 9. Verification

**Acceptance slice** for the implementation: a direct SIX share, a physical world ETF holding the same share, a second
ETF, a mixed fund, a US ETF, a swap ETF with proxy, a CH fund without a source (manual holdings file); plus colliding
tickers, one ISIN on two exchanges, an incomplete top list and a failed refresh.

---

## 10. Stages and implementation steps

| Stage | Content | Steps |
|---|---|---|
| 3 | Countries (§10.4) | 3a |

The steps are done one after another, each by an agent that starts without the context of the previous one. A step
is complete in itself: it compiles, it leaves the application working with `gt.use.sector=false`, and it is committed
before the next step starts.

### 10.1 Rules for every step

- **Start**: the first row of §10.2 is the next step. Read §1, the sections the step names, and the last commit found
  by `git log --grep "Sector step" -1 --stat`, which shows what the step before delivered. Re-verify every
  `file:line` and method name the step relies on against the tree; this document is a plan, the code is the truth.
- **Branch**: none. Work on `master`.
- **Switch**: check `gt.use.sector` on each new REST endpoint, menu entry, scheduled run and save hook (§8).
- **Migration**: every schema change of any step is appended to `V0_40_8__yahoo_cboe_bzx_code.sql` and to the test
  migration `V28__sector_classification.sql`, idempotent as the root `CLAUDE.md` requires. A database that already ran
  the earlier content gets its checksum repaired. The feature ships in release 0.41.0; the script keeps its
  version 0.40.8, which sorts below the release.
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
  *Code baseline* line, remove the finished step's rows from §10.2 and §10.3, and remove the rules that only that step
  needed. Rules a later step still implements stay. The updated specification is part of the step's commit. After
  step 3a the specification is deleted, the gt-user-manual pass done first.

### 10.2 Steps

| Step | Content | Needs |
|---|---|---|
| 3a | Countries (§10.4), backend and frontend tab. | Q7 for the region tab |

### 10.3 State after each step

| Step | State |
|---|---|
| 3a | Countries released. |

### 10.4 Countries (stage 3)

The country of a company is the **issuer's country** as a source states it — FinanceDatabase `country`, Eulerpool
profile `country` — stored in `equity_issue.country_code` with `country_source`. Use iShares `countryOfRisk` only
when no other source names a country and mark it as the location of risk. A public direct equity
takes its issue's country, else `Security.issuerCountry`; a fund's countries
come from its constituents — its own `issuerCountry` is the domicile (IE, LU), never its country distribution. A fund
without composition and an issue without country count as *unknown country*, a row separate from the fund domicile.
Country tab first; the region tab follows the decision of Q7.

---

## 11. Open questions

| # | Question | Notes |
|---|----------|-------|
| Q1 | Eulerpool terms for storing holdings | Verify the installation’s permitted storage and display (§8). |
| Q2 | Issuer connectors after iShares, Xtrackers, SPDR, Invesco UCITS, VanEck and Amundi | Invesco US holdings identify a position by CUSIP and ticker without an exchange; an ISIN built from a CUSIP carries the wrong country for a Canadian issuer, so such rows need an issuer-country check before they are linked. UBS refuses automated requests (HTTP 403 from its bot protection) and is out of reach. Vanguard Europe renders only the ten largest positions; its full list comes from an internal GraphQL service that requires the client identifier of the Vanguard website. ProShares funds hold swaps and futures and are covered by a proxy. |
| Q3 | Machine-readable replication for Xtrackers and SPDR | Use issuer product data as for iShares. |
| Q4 | Industry level | Needs a licence-clean list (§4). |
| Q5 | Single-stock CFDs | Requires an underlying link and a decision on exposure for margin positions. |
| Q6 | Seeding from a sectoral `subCategoryNLS` | A possible extension based on `SubCategoryDetector`. |
| Q7 | Region list for stage 3 | Which regions, and how countries map to them (developed / emerging, continents). |
| Q8 | Further extensions | Which additions below would be useful? |

- A read-only MCP tool returning the sector allocation and look-through DTOs, with the tenant from the token.
- A watchlist column with the canonical sector of a direct equity.
- Sectors of bond issuers.
- Recursive funds of funds, multiplying path weights and stopping at cycles with a visible remainder.
- Separate long and short overlap.
- `company_key` from GLEIF outside the US. An LEI has 20 characters and fits the column.
