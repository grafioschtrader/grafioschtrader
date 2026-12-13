# Sector Classification and Portfolio Look-through

**Code baseline:** backend 0.40.7.1, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`.

Extend *Look-through* (DE *Durchblick*) for a tenant or a portfolio. Show the sector allocation first by
`AssetclassType`, then by sector. A holder of an Nvidia share and an Nvidia bond sees Technology under both
Equities and Fixed income, with a separate amount and list of contributing positions in each branch.
Group the countries of the look-through by region (§10.4).

## 1. Decisions

| Topic | Decision |
|---|---|
| Scope | Keep the positions and cutoff valuation of `SectorAllocationReport.getAllocation` (§7.0). |
| Bonds | Use the issuer's sector or *Sovereigns* (DE *Staaten*) for direct and fund holdings (§4, §5.1). |
| Convertibles | A direct convertible bond takes one business sector, never `SOVEREIGN` (§5.1). |
| Mixed funds | Split out known equity and bond weights. Keep the rest under `MULTI_ASSET` (§5.2). |
| Chart | A dedicated bottom-pane chart with treemap (default) and sunburst. Signed bars for negative amounts (§7.2). |
| Table | Flat leaf rows with an asset class column on `ConfigurableTableComponent` (§7.1). |
| Company look-through | Sector concentration counts business sectors of every sleeve, summed per sector (§5.3). |
| Identity | Resolve an equity issue before grouping it by company (§5). Include equities without a GT security. |
| Arithmetic | Use unrounded `double` amounts and signed weights. Apply leverage once. Show each gap as a row (§7.0). |
| History | Use the latest composition for all valuation dates. State this in the answer for a past date. |
| Visibility | Use the permissions of the position query and check the composition and proxy chain (§6). |
| Regions | Group the country rows of the look-through. Keep `Assetclass.subCategoryNLS` independent of them (§10.4). |
| Delivery | Implement the steps of §10 in order, with a separate commit for each step. |

## 2. Questions the reports answer

- How much of a company do I hold directly and how much through each fund?
- How much of my technology exposure comes from shares and how much from bonds in direct holdings and ETFs?
- What part of my fixed income is sovereign debt, and how much still lacks an issuer classification?
- Do two funds own the same companies, even if they hold different share classes?
- How much of the portfolio can be attributed to a company, a sector or an issuer country?
- How do the largest exposures change when I include cash?

## 3. Data sources

Use the last published composition. Keep a partial list at its published weights and display the uncovered
amount. Aggregated sector distributions provide sector coverage only. In particular, keep the top ten of Yahoo
`topHoldings` out of the company report. A nested fund stays in the remainder (Q8).

## 4. Taxonomy

Use the eleven business sectors of `grafioschtrader.types.EconomicSector` for both shares and corporate bonds.
Apply `EconomicSector.macroGroup()` within each asset class. Keep the following categories separate in both
sector and macro mode.

| Category | Allocation rule |
|---|---|
| `SOVEREIGN` | Direct obligations of a state, including those held through a fund. |
| `NON_EQUITY` | Other assets such as fund cash, money market, commodities and derivatives. |
| `UNCLASSIFIED` | Unknown sector, missing profile, ambiguous classification or uncovered weight. |

Give all three a null macro group and list them after the business sectors. Add `SOVEREIGN` to `EconomicSector`,
`SectorGroup` and the mirror `economic.sector.ts`, preserving existing codes. In `RowKey.of` return a `SECTOR`
row for `SOVEREIGN` even in macro mode. Exclude it from equity decisions: add it to `NO_SECTOR` in
`SectorDecisionDialogComponent` and reject it in the server validation of an equity issue's sector. Require evidence
of a sovereign issuer. A state guarantee or state ownership of a company alone does not qualify. The Eulerpool
`sectors` key `Government`, seeded as `NON_EQUITY`, maps to `SOVEREIGN`; the migration updates the seeded row
explicitly, because `INSERT IGNORE` leaves an existing row unchanged.

Use enum names as NLS keys with one distinction. In sector allocation use a separate key for *Other assets*
(DE *Sonstige Anlagen*) for `NON_EQUITY`. Keep *Non-equity* for the company report, where that total includes
all bonds (§5.3). Provide English and German application texts for labels, tooltips and validation.

Distinguish the kind of report row (`ReportRowType`, §7) from its sector. Use the NLS keys `LEVERAGE_RESIDUAL`,
`OUTSIDE_CLASSIFICATION`, `FUND_REMAINDER` and `LOOK_THROUGH` for the corresponding rows and view. Both
`sectorRowLabelKey` (`sector.allocation.display.ts`) and the coverage labels of `SectorAllocationComponent` resolve
`NON_EQUITY` to the *Other assets* key.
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
  as uncovered. Use the unlevered composition and apply the held instrument's leverage once (§7).
- Keep `recompute_pending`, `needs_confirmation`, an unknown effective date and any loss of company coverage
  visible. Label compositions of funds with unknown replication as *replication unconfirmed*.
- Preserve manual company keys and splits on merges, export and deletion. Keep automatic compositions and
  observations local to the installation. Do not exchange sector data over GTNet.

### 5.1 Bonds and bond funds

Use `Security.isBondDirectInvestment()` for direct bonds; it covers `FIXED_INCOME` and `CONVERTIBLE_BOND` with
`DIRECT_INVESTMENT`. Keep the two as distinct asset classes. For a direct `FIXED_INCOME` bond, offer one business
sector or `SOVEREIGN` in the sector panel; for a direct `CONVERTIBLE_BOND`, one business sector only, since it
converts into the shares of a company. Save a weight of 1 in `HELD` through `SectorManualService.saveDistribution`
with the existing reason, permissions and protection. Validate the single choice on the server and exclude
holdings uploads for direct bonds in both `SectorPanelService` and `SectorManualService`. Use `UNCLASSIFIED` for a
direct bond without an assignment. A bond ISIN identifies one debt issue. Never infer its issuer from a similar
name, ticker or ISIN prefix, or create an `equity_issue` for it.

A direct bond is treated like a direct equity wherever the code tests `isStockAndDirectInvestment()` to withhold
fund settings: `SectorPanelService.permissions` grants no replication, issuer reference, proxy or holdings file,
`SectorConfigService.setReplication` rejects a replication, and `SectorProxyService.validate` rejects a proxy unless
the bond is a derived instrument. `SectorPanelDto` carries a `directBond` flag beside `directEquity`, and the panel
offers the single-sector choice instead of the percentage dialog. The choice reuses
`SectorDecisionDialogComponent` in a bond mode with the reason field; its options are the sectors the server accepts
for the bond's asset class.

In `SectorProfileService.phase`, send public bond funds (`ETF`, `MUTUAL_FUND`, `PENSION_FUNDS`) through `FUND`.
Retain the proxy checks and local processing for private instruments, direct bonds and `ISSUER_RISK_PRODUCT` on
`FIXED_INCOME`; the latter two are classified only by a manual distribution or a proxy. Remove `FIXED_INCOME` and
`CONVERTIBLE_BOND` from `DerivedSectorConnector.supports`, which keeps money market, commodities, credit derivatives
and real estate. A security for which no dataset is available no longer reaches a connector: in
`SectorProfileService.refresh`, finish its attempt through `SectorAttemptService.finish` for public securities as
well as private ones, so that `refresh_requested_time` is cleared and `SecuritySectorLoadTask` does not select the
security on every run. Classify a bond ETF by what it holds. Its management company, domicile, maturity and credit
rating supply no business sector.

- Add `BOND` and `CONVERTIBLE_BOND` to `HoldingType`. Map `RawPosition.assetClassKey` and issuer sector keys
  by source and dataset in `provider_value_map`. Start with `IsharesCompositionConnector` (`assetClass`,
  `sectorName`, `holdingPercent`) and `HoldingsFileImport` (`asset_class`, `sector`). Seed provider spellings
  from recorded files. Distinguish a debt-specific sector vocabulary where the same label has another meaning
  for equities. Preserve unmapped keys for administration.
- A new mapping of a sector key queues a refresh of the funds whose last attempt recorded that key as unmapped. In
  `EquityObservationService.saveMapping`, call `SecuritySectorConfigJpaRepository.requestMappingRefresh` for every
  dataset, not only `assetClass` and `exchange`; for sector datasets it runs in addition to the update of the
  equity observations.
- Route bond rows around equity matching in `EquityIssueService.resolveHoldings`. In `SectorCalculator.holdings`
  assign each bond's signed weight to its mapped issuer sector, `SOVEREIGN` or `UNCLASSIFIED`. A reliable
  classification can contribute even without a GT security. A bond labelled only *Corporate* has an unknown
  business sector.
- In `HoldingsFileImport.position`, an `EQUITY` row still requires a valid ISIN or both exchange and ticker. A
  `BOND` or `CONVERTIBLE_BOND` row requires a valid ISIN or a name; a `NON_EQUITY` row such as fund cash requires
  neither. An identifier given on any row is validated as today.
- Accept a protected manual distribution or holdings file and honour the source order and freshness checks of
  `SectorPublicationPolicy`. `assess` accepts a holdings answer with an empty equity list when at least one
  non-zero weight carries a sector other than `UNCLASSIFIED`; a bond file whose sectors are all unmapped is
  `INSUFFICIENT`, so that the next source is tried. `decide` protects a current `HOLDINGS` publication against a
  newer `AGGREGATED` answer by its `compositionKind`, not only by the existence of `fund_holding` rows, which a pure
  bond fund lacks. Keep the last good publication on failed refresh. With no usable source, show the missing share
  explicitly.

### 5.2 Weights of funds

Keep the asset class and sector together from the source row to the report. A *sleeve* is the part of a fund
for which the source identifies the asset class. Use `EQUITIES`, `FIXED_INCOME` and `CONVERTIBLE_BOND` for known
sleeves and `HELD` for the part that uses the held instrument's class. For a `MULTI_ASSET` position use the
known sleeve as the reporting class. Its `HELD` portion stays under `MULTI_ASSET`, including fund cash, nested
funds and gaps in the file. For other positions use `Security.getAssetClass().getCategoryType()`. A bond ETF
and a direct bond therefore share one branch. The investment instrument (ETF, direct investment) remains a
property of the contributing position.

| Source | Attribution to a fraction of the whole position |
|---|---|
| Holdings | Sum signed weights by sleeve and sector. Keep unknown sectors in their known sleeve. |
| Sector split within a sleeve | Multiply the known sleeve weight by each sector fraction exactly once. |
| Asset split alone | Assign each known sleeve to its own `UNCLASSIFIED`. Keep the remaining weight in `HELD`. |
| Whole-fund sectors alone | Retain sector weights in `HELD`, including manual distributions without a split. |

When a mixed fund supplies independent asset and sector totals, give the asset split priority. Assign only
sectors explicitly tied to a sleeve. Leave the balance of each known sleeve in its own `UNCLASSIFIED` row.
Spreading the sector totals proportionally across the classes would invent a relationship between them.
An explicit `SOVEREIGN` weight identifies debt. Count it within the mixed fund's `FIXED_INCOME` share, up to that
share, and reduce the unclassified portion of that share accordingly. A `SOVEREIGN` weight above the `FIXED_INCOME`
share keeps its excess in `HELD`, so the publication still sums to 1 and no weight is invented or dropped.

Add `BOND_SLEEVE` to `WeightBasis` alongside `WHOLE_FUND` and `EQUITY_SLEEVE`. In
`SectorCalculator.aggregated`, apply Yahoo `sectorWeightings` only to `AssetSplit.stock()`. A stock weight of
zero contributes zero equity sectors. Assign the six parts of `AssetSplit` as follows: `stock` to `EQUITIES`,
`bond` to `FIXED_INCOME/UNCLASSIFIED`, `convertible` to `CONVERTIBLE_BOND/UNCLASSIFIED`, `cash` and `other` to
`HELD/NON_EQUITY`, `preferred` and the gap of an incomplete split to `HELD/UNCLASSIFIED`. Keep `bond()` and
`convertible()` visible even without sector data. `YahooCompositionConnector` returns a missing `sectorWeightings`
array as an empty sector list with the asset split when `stockPosition` is zero, instead of `STRUCTURE_CHANGED`.
Use one coherent breakdown per publication. Never add the same exposure from holdings and aggregates.
Keep the existing checks for complete lists and leave partial weights unscaled.

### 5.3 Publication and equity look-through

Extend the primary key of `security_sector_weight` and `SecuritySectorWeightKey` to
`(id_securitycurrency, sleeve, sector)`. Store the signed fraction of the whole position in `weight`. Add
`gross_weight` for the sum of absolute source weights before netting and `sector_assignment` for the origin.
An issuer sector supplied by a bond fund counts as `PROVIDER` even alongside `CANONICAL` equity holdings.
Preserve a zero net weight with a positive gross weight for coverage.

Use the joint key in `SectorCalculation.Distribution`, `SectorProfileStore.replaceWeights`, proxy copies and
`SectorReportDataService.load`. Include sleeve, gross weight and assignment in `SectorContentHash`. Save the
publication atomically and require the sum of signed weights over **all** sleeves to equal 1 within `1e-9`.
`SectorCalculator.balance` removes an entry only when both its net and gross weight are zero.

The primary key change is idempotent: a stored procedure checks `INFORMATION_SCHEMA` for the columns of the primary
key of `security_sector_weight`, and only while `sleeve` is missing from it adds the column with the `HELD` value as
default, drops `FK_SecSectorWeight_Profile`, replaces the primary key with `(id_securitycurrency, sleeve, sector)`
and adds the foreign key again with `ON DELETE CASCADE`.

`unresolved_gross_weight` is the sum of the gross weights of all `(sleeve, UNCLASSIFIED)` entries, computed the
same way in `holdings`, `aggregated`, `manual` and `recalculate`. `unidentified_gross_weight` covers only equity
rows of the `EQUITIES` sleeve that matched no issue; a gap of the list and rows of an unmapped asset class belong to
`HELD/UNCLASSIFIED` and are counted once, through `unresolved_gross_weight`.

- Carry the sleeve in `SectorPanelDto.WeightDto` and accept weights keyed by sleeve and sector in
  `SectorPanelRequest.Distribution`. Treat a sector-only input as an unsplit distribution in `HELD`.
  `SectorPanelWeightTableComponent` shows the sleeve and uses sleeve and sector together as its row key.
- `SectorDistributionDialogComponent` keeps one field per sector, all in `HELD`, for an instrument that is not
  `MULTI_ASSET`. For a `MULTI_ASSET` instrument it lists rows of sleeve, sector and weight that the user adds and
  removes, so the same sector can appear in two sleeves without a fixed grid of every combination. Its sum check
  covers all rows.
- Keep `fund_holding` and `identified_weight` for identified equities. `SectorCalculator.recalculate` receives the
  published weights as well as the holdings. It rebuilds only the `EQUITIES` sleeve from the holdings; the
  unidentified net weight of that sleeve is `equity_weight − identified_weight`. Every entry of another sleeve,
  including its gross weight and assignment, passes through unchanged.
- `Distribution` carries `equityWeight` and `nonEquityWeight` as computed values; `nonEquityWeight()` no longer
  reads the `NON_EQUITY` entry. A sleeve entry resolves `HELD` against the instrument's `AssetclassType`.
  `equity_weight` is the sum of the business-sector and `UNCLASSIFIED` weights that resolve to `EQUITIES`.
  `non_equity_weight` is the sum of everything that resolves to `FIXED_INCOME` or `CONVERTIBLE_BOND`, plus every
  `SOVEREIGN` and `NON_EQUITY` entry. Weights of `HELD` under `MULTI_ASSET` other than `SOVEREIGN` and
  `NON_EQUITY` count toward neither and remain in the fund remainder. `SectorCalculator.manual` receives the
  instrument's `AssetclassType` for this purpose, so the single-sector distribution of a direct bond has equity
  weight 0 and non-equity weight 1.
- In `LookThroughDataService.kind`, a direct investment other than an equity, such as a direct bond, becomes a
  `DIRECT_NON_EQUITY` position. `LookThroughCalculator` adds its exposure once to the non-equity closing row, with
  or without a profile, and neither lists it among the funds nor sets `fundHeld`. Only identified equity holdings
  enter company rankings and `FundOverlapCalculator`.
- `LookThroughDataService.issuerCountry` returns the issuer country for a `DIRECT_NON_EQUITY` position in place of
  today's test for a `FUND` that is a non-derived direct bond, so `CountryAllocationCalculator` still puts a direct
  bond into its issuer country. `LookThroughReport.getOverlap` drops its own filter of direct bonds, because
  `LookThroughDataService.heldFunds` no longer returns them.
- `Position.sectorWeights()` sums the sleeves by sector. The concentration of the company report
  (`ConcentrationDto.largestSector`, sector coverage) therefore counts business sectors from bonds as well as
  equities, consistent with the sector allocation.
- Migrate existing unsplit weights to `HELD` (the default of the new column) and retain protected decisions.
  Initialise their assignment from the profile and gross weight from `abs(weight)` where source rows are
  unavailable. Rebuild identifiable equity sleeves from stored holdings, preserving any ambiguous remainder.
  Refresh automatic bond and mixed-fund profiles, including proxies. Until then treat the old derived all-bond
  `NON_EQUITY` estimate as `UNCLASSIFIED`. Check that manual weights exported via `MyDataExportDeleteDefinition`
  survive re-import (§6).

## 6. Visibility and private securities

Use `SectorAccessService.canRead(idSecuritycurrency)` throughout each proxy chain. A global security is
readable by every tenant, a private one by its owner tenant.
The composition and the top constituents of a security are shown wherever the security is readable. No
endpoint returns the `fund_holding` of a security the caller cannot read, and the reports read only positions the
caller may already see, through the same authorization as the existing position query.

- Represent a private direct equity by a separate `PRIVATE_POSITION` keyed by `id_securitycurrency`, even when two
  names coincide. Use its manual sector profile or `UNCLASSIFIED`.
- Use `SectorAccessService.writable` for bond assignments and fund uploads. Administrators edit public securities,
  the owning tenant its private ones. Keep private bond classifications within the private profile.
- In the company report prefer the public issue's sector and use `file_sector` and `file_name` only within the
  readable private composition. Keep unidentified rows out of company totals. Exclude private identifiers from
  provider requests and private texts from shared rows, conflict lists and other tenants' reports and exports.

## 7. Reports

### 7.0 Valuation, amounts and rows

The backend computes every amount in the reporting currency. Both cash settings use the same valuation.

1. Use the tenant or portfolio valuation of `SecurityGroupByAssetclassWithCashReport`, as in
   `SectorAllocationReport.getAllocation`. Pass `includeClosedPosition` and `untilDate` unchanged.
   A portfolio with cash only is a valid input.
2. Keep the cutoff rates from `SecurityGroupByBaseReport.cutoffExchangeRates`. A position without a rate has
   `priceMissing = true` and amount 0. `SectorReportInfoComponent` shows the count beside the names of
   `SectorReportInfoDto.priceMissing`.
3. Separate cash after valuation. *Include cash* changes only the `CASH` rows for cash accounts, the denominator
   and the figures derived from it. Cash held inside a fund always remains part of that position.

Calculate each security position `j` as follows.

- Read `V_j` from the unrounded field `SecurityPositionSummary.accountValueSecurityMC`. For a non-margin instrument
  it equals `valueSecurityMC`. For a cash account (`id < 0`) only `accountValueSecurityMC` keeps the balance.
- Use the held instrument's `L_j = leverageFactor` and `B_j = V_j × L_j` (`SecurityPositionGroupSummary.java:142–143`).
- **Margin instruments** (`isMarginInstrument()` for CFD and Forex) and every other instrument that
  `SectorProxyService.excluded` keeps out of the sector panel, such as an ETF or issuer risk product on a currency
  pair, contribute `V_j` once without leverage to the denominator and to `OUTSIDE_CLASSIFICATION`. They cannot be
  classified and therefore never appear as `UNCLASSIFIED`.
- Let `w_jak` be the whole-position weight assigned to reporting class `a` and sector `k` (§5.2).
- **Attribution** `A_jak = B_j × w_jak`. A negative leverage attributes the sectors and companies short.
- **Leverage residual** `R_j = V_j − B_j`, one summable amount in the row `LEVERAGE_RESIDUAL`, so that the rows of a
  position sum to `V_j`. Label it as a computed difference.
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

### 7.1 Allocation by asset class

In `SectorAllocationReport`, include `assetclassType` in `RowKey` and its comparator before `rowType`, `sector`
and `macroGroup`. Apply `macroGroups` only at the second level. Keep the original sector in each contribution.
Use `CURRENCY_CASH` and `CURRENCY_FOREIGN` from the valuation for included cash accounts. Keep
`OUTSIDE_CLASSIFICATION` and the single `LEVERAGE_RESIDUAL` under the held instrument's class, even when the
exposure of a mixed fund spans several branches.

Return the same hierarchy for the tenant and portfolio endpoints of `SecurityaccountResource`. Extend
`SectorAllocationDto` and `sector.allocation.ts` with the following fields.

- `rows` contains the leaves. Add `assetclassType`, a stable `rowId` and `percentageOfAssetclass` to each
  `RowDto`. Keep its signed `amount`, `percentage` of the whole report and `contributions`. Each contribution
  names the held position, its weight in that class and sector, amount and source. A single ETF can occur
  in several rows. Use the assignment of the contributing sleeve in `ContributionDto.profile`, with the provider
  taxonomy only for a `PROVIDER` assignment and none for `CANONICAL`. `SectorReportDataService.providerTaxonomies`
  reads the issuer bond datasets beside `sectorWeightings` and `sectors`. Count the account value only once in the
  denominator.
- `assetclassTotals` contains each class with its signed amount `T_a = Σ amounts of its leaves` and percentage
  of the report. For a leaf of amount `A`, return `percentageOfAssetclass = 100 × A / T_a` when `T_a > 0`,
  otherwise `null`. The sum of class totals equals the denominator before rounding. Only leaves enter the
  table footer.
- For coverage, accumulate `abs(B_j) × gross_weight` for every entry with a positive gross weight, also when its
  net amount is zero. A missing profile contributes `abs(B_j)` to unclassified. Show business sectors,
  sovereigns, other assets and unclassified as separate shares of this gross total; `CoverageDto` and
  `sector.allocation.ts` gain a `sovereign` share for this. Use only business sectors as the base for the
  canonical and category-estimate percentages. Exclude cash accounts, outside classification and leverage
  differences.

`SectorAllocationTableComponent` stays on `ConfigurableTableComponent` with one flat row per leaf, sorted by asset
class: asset class, sector or macro group, amount, share of the report and share of the class. Class totals
appear in the chart and its hover, the footer sums the leaves. Use `rowId` for expansion instead of
`dataKey="label"`. Expanding a row lists only that branch's contributions. `sectorContributionRows` keeps each
contribution's original sector, and `SectorContributionTableComponent` shows it as a column in macro mode. To compute
`SectorGroup.dominant` for the separate securities-account report, sum the sleeves by sector first. That report
continues to place each security in one group.

### 7.2 Chart

Replace the pie and the use of `ChartDataService` and `ChartGeneralPurposeComponent` for the sector allocation with
a dedicated `SectorAllocationChartComponent` in the `mainbottom` outlet and a signal service
`SectorAllocationChartService`, following `TenantHoldingsChartComponent` and `TenantHoldingsChartService`.
`SectorAllocationComponent` keeps its *Show chart* action, which opens the new component, and publishes every loaded
allocation to the service, so an open chart follows portfolio, cutoff, cash and macro changes. The component offers
the view in a select of its own dynamic form and stores the choice through `UserSettingsService.saveSingleValue`.
It resizes with `Plots.resize` on `viewSizeChanged$`, so a zoomed treemap or sunburst keeps its level, restyles on a
theme change through `PlotlyHelper.effectOnThemeChange`, and shows a translated text instead of an empty plot when
there is nothing to draw. Use the following views of the same response.

- Default to a [Plotly treemap](https://plotly.com/javascript/reference/treemap/) for space to label sectors
  and compare their sizes. Offer a [sunburst](https://plotly.com/javascript/reference/sunburst/) with asset
  classes on the inner ring and sectors or macro groups on the outer ring. Switch locally without another
  valuation. A rectangular [icicle](https://plotly.com/javascript/reference/icicle/) could show the levels
  in parallel bands if comparing widths becomes a priority.
- Draw **report → asset class → sector or macro group**, including the reconciliation leaves. Supply unique
  string `ids` and `parents` based on enum keys, e.g. `EQUITIES/SECTOR/TECHNOLOGY` and
  `FIXED_INCOME/SECTOR/TECHNOLOGY`. Translate labels only. With `branchvalues: 'total'`, use the unrounded
  denominator, class totals and leaf amounts as `values`; Plotly discards the whole trace when a parent is
  smaller than the sum of its children, which rounded figures can cause. Leave leaves with amount 0 and classes
  with a total of 0 out of the trace, because Plotly divides by the parent value; the table keeps them.
- Set `marker.colors` explicitly for every node from a fixed map of sector and row type, so the same sector has
  one colour in every class instead of inheriting the class colour; asset class nodes take their own neutral
  colours. Set `marker.line.color` to the surface background of the active theme. Show the share of the report
  on each tile or segment. On hover show the full path, amount and currency, share of the report and share of
  the class. Pass the server's `percentage`, `percentageOfAssetclass` and the translated path, formatted as in
  `HoldingsTreemapChart`, through `customdata` into `texttemplate` and `hovertemplate`, so zooming into a class
  keeps the original percentages instead of Plotly's recalculated `percentEntry`.
- If any leaf is negative or the denominator is not positive while amounts remain, draw horizontal bars about
  zero with a separate label for each class and sector. Keep the signs, including negative cash and leverage
  differences, and omit undefined percentages. Offsetting rows with a total of 0 are therefore drawn as bars.
  `sectorAllocationChartKind` returns `null` only for no rows or all amounts 0, `bar` for the cases above, else
  the chosen hierarchical view. Keep all rows in the table.

---

## 8. Deployment and configuration

- Guard the endpoints with `FeatureConfig.isSector()` and frontend entries with
  `GlobalparameterService.useSector()`. Return 404 and hide the views when `gt.use.sector=false`.
- Keep network sources opt-in beyond the default. Document retrieval, storage, visibility to multiple tenants,
  export and redistribution for any new data in the administrator manual.

## 9. Verification

### 9.1 Nvidia share, bond and bond ETF

Use a CHF 1 000 portfolio with CHF 400 in Nvidia shares, CHF 100 in a direct Nvidia bond and CHF 500 in a
bond ETF. The example ETF holds 20 % in Nvidia bonds, 60 % in sovereign debt and 20 % in corporate bonds
with unknown sectors. All leverage factors are 1.

| Asset class | Sector | Contributions in CHF | Amount in CHF | Of report | Of class |
|---|---|---|---:|---:|---:|
| Equities | Technology | Nvidia share 400 | 400 | 40 % | 100 % |
| Fixed income | Technology | Nvidia bond 100 + ETF 100 | 200 | 20 % | 33.33 % |
| Fixed income | Sovereigns | ETF 300 | 300 | 30 % | 50 % |
| Fixed income | Unclassified | ETF 100 | 100 | 10 % | 16.67 % |

The two branches total CHF 400 and CHF 600. Both Technology rows remain independently expandable. Macro mode
shows two Sensitive rows and retains Sovereigns and Unclassified. The company report attributes CHF 400 to
Nvidia equity. The other CHF 600 reconciles as non-equity.

### 9.2 Mixed fund

For CHF 1 000 in `MULTI_ASSET`, use 60 % equities, 30 % bonds and 10 % cash inside the fund. Technology
accounts for 25 % of equities and 20 % of bonds. The remaining equities are Industrials and the remaining
bonds are sovereign. Expect CHF 150 and CHF 450 under Equities, CHF 60 and CHF 240 under Fixed income and
CHF 100 under Multi asset → Other assets. Toggling cash accounts leaves all five amounts unchanged.

With only the equity sector breakdown and the same asset split, expect CHF 300 under Fixed income →
Unclassified. With independent class and sector totals, expect CHF 600 and CHF 300 in the respective
Unclassified rows and the same CHF 100 in fund cash. With no breakdown or split, expect CHF 1 000 under
Multi asset → Unclassified.

### 9.3 Checks by step

- **4a** — Cover direct corporate, sovereign, convertible and unknown bonds, private ownership, manual
  protection, migration twice and export round-trip. Verify the same sector in two sleeves survives publication,
  equity reclassification and proxy copying, that `recalculate` keeps the bond sleeves and counts no gross weight
  twice, and that a zero net weight with a positive gross weight is kept. Check the equity and non-equity weights
  of a manual bond ETF distribution and a direct bond, and that a public direct bond without a profile does not
  stay requested for refresh. Check that a direct bond keeps its issuer country in `CountryAllocationCalculatorTest`
  and appears in no pair of `FundOverlapCalculator`. Use `SectorManualServiceTest`, `SectorCalculatorTest` and
  `SectorExportIntegrationTest`.
- **4b** — Check recorded issuer data and a manual file against §9.1 and §9.2. Include a partial list, a
  zero-stock Yahoo split with and without `sectorWeightings`, an unmapped sector, a bond file with only unmapped
  sectors, a holdings bond publication facing a newer aggregate, a `SOVEREIGN` weight above the bond share, a
  synthetic ETF, a failed refresh and offsetting weights. Use `IssuerCompositionParserTest`, `SectorCalculatorTest`,
  `SectorPublicationPolicyTest` and `SectorProfileServiceTest`.
- **4c** — Verify §9.1 and §9.2 in `SectorReportIntegrationTest` for both scopes. Include cash only, missing
  prices, negative leverage, a currency-pair ETF under outside classification, a zero total with offsetting rows
  and the company reconciliation with a direct bond. Test chart selection and mapping as pure functions in
  Vitest, including omitted zero leaves, sector colours that agree across classes and `customdata` percentages.
  Check the two Technology expansions, switching views, zoom kept across a resize, translated labels and refresh
  of an open chart in the browser.
- **3b** — Check that every country of the list lands in one region, an unlisted country in *Other countries*, and
  that region rows plus closing rows equal the denominator for both scopes in `CountryAllocationCalculatorTest`.

---

## 10. Stages and implementation steps

| Stage | Content | Steps |
|---|---|---|
| 4 | Bond issuer sectors and allocation by asset class | 4a–4c |
| 3 | Regions (§10.4) | 3b |

The steps are done one after another, each by an agent that starts without the context of the previous one. A step
is complete in itself: it compiles, it leaves the application working with `gt.use.sector=false`, and it is committed
before the next step starts.

### 10.1 Rules for every step

- **Start**: the first row of §10.2 is the next step. Read §1, the sections the step names, and the last commit found
  by `git log --grep "Sector step" -1 --stat`, which shows what the step before delivered. Re-verify every
  `file:line` and method name the step relies on against the tree; this document is a plan, the code is the truth.
- **Branch**: none. Work on `master`.
- **Switch**: check `gt.use.sector` on each new REST endpoint, menu entry, scheduled run and save hook (§8).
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
  *Code baseline* line, remove the finished step's rows from §10.2 and §10.3, and remove the rules that only that step
  needed. Rules a later step still implements stay. The specification is part of the step's commit. After
  the last step, transfer user-visible behaviour and limitations to the gt-user-manual before deleting this file.

### 10.2 Steps

| Step | Content | Needs |
|---|---|---|
| 4a | Taxonomy, direct bonds and storage by sleeve (§4–§6). Checks in §9.3. | — |
| 4b | Bond ETF sources, imports and mixed-fund attribution (§5.1–§5.3). Checks in §9.3. | 4a |
| 4c | Allocation, table and Plotly views (§7, §9). | 4b |
| 3b | Region tab (§10.4). Checks in §9.3. | Q7 |

### 10.3 State after each step

| Step | State |
|---|---|
| 4a | Direct bonds have issuer sectors. Published weights retain their sleeves. |
| 4b | Bond ETFs and mixed funds contribute their published sector weights. |
| 4c | Table and chart show matching amounts by asset class and sector. |
| 3b | Regions released. |

### 10.4 Regions (stage 3)

`CountryAllocationCalculator` already attributes every position to the ISO 3166 alpha-2 code of its issuer country
and closes the rows with `UNKNOWN_COUNTRY`, leverage residual, outside classification and cash;
`LookThroughReport.getCountries` serves it at `/tenantcountries` and `/{idPortfolio}/portfoliocountries`, and the
*Countries* tab of `look-through.component.ts` shows it. A country row carries the part whose country is only a
fund's location of risk.

Add a *Regions* tab after *Countries*. It groups the country rows by the region list of Q7 in the backend, so that
the frontend keeps no country-to-region table: each country belongs to exactly one region, a country missing from
the list goes to a region *Other countries*, and `UNKNOWN_COUNTRY` and the other closing rows stay as they are. A
region row expands to its countries with their amounts and the location-of-risk part. Region and country rows
together with the closing rows sum to the denominator, as in the country view. The endpoints follow the country
endpoints and check `gt.use.sector`.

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
- Recursive funds of funds, multiplying path weights and stopping at cycles with a visible remainder.
- Separate long and short overlap.
- `company_key` from GLEIF outside the US. An LEI has 20 characters and fits the column.
