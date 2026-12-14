# Sector Classification and Portfolio Look-through

**Code baseline:** backend 0.40.7.1, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`.

Extend *Look-through* (DE *Durchblick*) for a tenant or a portfolio. Group the company view by asset class
and include bond issuers alongside equity issues, and add per company the total across all classes as its issuer
risk (§9.5). Count a CFD on a share, an ETF or an index with the exposure of its underlying (§9.4). Tell the creator
of a fund when its issuer no longer knows the product of its product link (§9.6). Optionally, record the index an ETF
tracks and propose a proxy on the same index (§9.7).

## 1. Decisions

| Topic | Decision |
|---|---|
| Identity | Resolve an equity issue before grouping it by company (§5). Include equities without a GT security. |
| Bond issuers | Group the issuers of direct bonds and the bond holdings of funds by company (§5, §9.5). |
| Asset classes | Use the reporting asset classes of the sector and country views. A share and a bond of the same company stay in their classes and are never summed there. A second grouping of the company view adds them per company across all classes, because a default costs both (§9.5). |
| Arithmetic | Use unrounded `double` amounts and signed weights. Apply leverage once. Show each gap as a row (§9.4, §9.5). |
| History | Use the latest composition for all valuation dates. State this in the answer for a past date. |
| Visibility | Use the permissions of the position query and check the composition and proxy chain (§6). |
| Margin instruments | A CFD counts with the signed notional of its underlying, reached through its proxy. Forex stays outside the classification (§9.4). |
| Delivery | Implement the steps of §9 in order, with a separate commit for each step. Step 6a is optional and is implemented only when the user asks for it. |

## 2. Questions the reports answer

- How much of a company do I hold directly and how much through each fund?
- How much do I own of a company as shares and how much do I lend to it as bonds, each in its own asset class?
- How much would I lose in total if one company or state defaulted, counting its shares and bonds together?
- What part of my fixed income is sovereign debt, and how much still lacks an issuer classification?
- Do two funds own the same companies, even if they hold different share classes?
- How much of the portfolio can be attributed to a company, a sector or an issuer country?
- How do the largest exposures change when I include cash?
- How much sector exposure do my CFDs add, and how much do my short CFDs hedge?
- Which of my funds lost their holdings because the product page of the issuer no longer exists?

## 3. Data sources

Use the last published composition. Keep a partial list at its published weights and display the uncovered
amount. Aggregated sector distributions provide sector coverage only. In particular, keep the top ten of Yahoo
`topHoldings` out of the company report. A nested fund stays in the remainder (Q6).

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
*Sonstige Anlagen*) in the sector allocation and the company view. Provide English and German application texts
for labels, tooltips and validation.

Distinguish the kind of report row (`ReportRowType`) from its sector. Use the NLS keys `LEVERAGE_RESIDUAL`,
`OUTSIDE_CLASSIFICATION`, `FUND_REMAINDER`, `BOND_ISSUER` and `LOOK_THROUGH` for the corresponding rows and view.
Industry groups and industries are a later extension and need their own licence-clean list.

## 5. Identity and composition

- Join direct equities on the validated ISIN of `equity_issue`, else the MIC and full symbol of
  `equity_issue_listing`. Preserve the full symbol to distinguish share classes. Several GT securities may share
  one ISIN. Use `id_securitycurrency` only for navigation to a global security. Show the ISIN if the name is missing.
- The canonical equity sector belongs to the issue. Mark a company with different sectors on its share classes and show
  each issue's sector in the detail.
- Read the issuer of a direct bond from `security_sector_config.id_bond_issuer` and those of a fund from
  `fund_bond_holding` by sleeve. Group equity issues and bond issuers with the same `company_key` into one
  company within each reporting asset class. Use `bond_issuer.country_kind` to distinguish a location of risk
  from an issuer country.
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

- **3d** — In `LookThroughCalculatorTest`, a portfolio holds a Novartis share, a Novartis direct bond, an equity
  fund, a bond fund and a multi-asset fund. Check that the Novartis share appears under Equities
  and the Novartis bond, held directly and through the bond fund, under Fixed income, as two rows that are not summed
  and that each name the other class in their detail; that a US bond issuer joins the company of its shares only within
  Fixed income; and that company and closing rows of every class sum to the class total. In the grouping by company,
  check that Novartis is one row whose amount is the sum of both rows and whose class amounts name each part, that a
  bond issuer without company key stays a row of its own and is counted as unreviewed, that a sovereign issuer
  appears as a row, that company and closing rows sum to the denominator, and that the concentration across classes
  counts Novartis once.
- **4d** — In `SectorReportIntegrationTest`, a portfolio holds a long CFD on a share with the share as proxy and a
  short CFD on an index with a physical ETF on that index as proxy, both with a value per point of 1. Check that each
  CFD contributes its signed notional to the sectors of its proxy under its own asset class, that the
  `LEVERAGE_RESIDUAL` row holds account value minus notional, that leaves and class totals still sum to the
  denominator, and that a CFD without proxy puts its whole notional into `UNCLASSIFIED`. Check that a Forex position
  stays under `OUTSIDE_CLASSIFICATION` with its account value. In `LookThroughCalculatorTest` and
  `CountryAllocationCalculatorTest`, check that a short notional reduces the net amount of a company and a country in
  the CFD's class, and that the rows still sum to the denominator.
- **5a** — In `ProductLinkNoticeTest`, a pure test of the decision over two consecutive attempt rows of one fund.
  Check that a second `NOT_FOUND` with the same identity stamp and the match method `PRODUCT_LINK` or `ISIN` asks for a
  message, that the first one does not, that `TRANSIENT_FAILURE`, `STRUCTURE_CHANGED`, `INSUFFICIENT` and an
  `ISSUER_REF` match never do, that a changed identity stamp starts the count again, that no second message follows
  for the same stamp, and that a valid answer in between clears the notice. Check that the messages of one run are
  grouped into one per user.
- **6a** — In `BenchmarkIndexTest`, a pure test of the resolution. Check that two SIX texts of the same index, such as
  `SMI Total Return` and `SMI Swiss Market Index`, resolve to one key, that a hedged and a net return variant
  resolve to the key of the base index, that an unmapped text yields no key and is reported as unmapped, and that a
  manual choice wins over the SIX text. In `SectorReportIntegrationTest`, check that the proxy proposal for an ETF
  without holdings lists only securities on the same index that pass `SectorProxyService.validate`.

---

## 9. Stages and implementation steps

| Stage | Content | Steps |
|---|---|---|
| 3 | Asset classes and bond issuers in the company view (§9.5) | 3d |
| 4 | Margin instruments (§9.4) | 4d |
| 5 | Message about a product link the issuer no longer knows (§9.6) | 5a |
| 6 | Optional: tracked index and proxy proposal (§9.7) | 6a |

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
| 3d | Company view by asset class and as total per company, each with the three charts (§9.5). Checks in §8.1. | — |
| 4d | CFD exposure through the proxy of its underlying (§9.4). Checks in §8.1. | 3d |
| 5a | Message to the creator about a product link the issuer no longer knows (§9.6). Checks in §8.1. | — |
| 6a | Optional. Tracked index of an ETF and proxy proposal on the same index (§9.7). Checks in §8.1. | — |

### 9.3 State after each step

| Step | State |
|---|---|
| 3d | Companies released by asset class and as totals across classes, bonds looked through to their issuers. |
| 4d | CFDs on shares, ETFs and indices released in all three views. |
| 5a | The creator of a fund learns that its product link no longer leads to holdings. |
| 6a | An ETF without holdings is offered the ETFs on the same index as proxy. |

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

Use `SectorSleeve.reportingClass` as in the sector and country views. It resolves the class of the held instrument
or, for a multi-asset fund, the class of each sleeve. `LookThroughCalculator` closes a direct bond
(`PositionKind.DIRECT_NON_EQUITY`) and the bond part of a fund as `NON_EQUITY`. Request bond holdings in
`LookThroughReport.getLookThrough` through `LookThroughDataService.load` and keep the overlap equity-only.

Use the signed weights in `fund_bond_holding` for identified debt. For each debt sleeve, subtract the identified
weights from the corresponding totals in `security_sector_weight` to obtain the unidentified remainder. Use
the same subtraction on gross weights for coverage. The profile's `unidentified_gross_weight` covers equities.
A private direct bond remains a separate position. Its free-text issuer name in
`security_sector_config.private_bond_issuer_name` belongs only to the owning tenant.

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
- The *Companies* tab shows the table grouped by asset class and uses the shared treemap, sunburst and signed
  bars in `sector-allocation-chart.component.ts` and `model/sector.allocation.chart.ts`. Per class the charts
  show the 15 companies with the largest absolute amount and one node *Other companies* (`OTHER_COMPANIES`) with the
  rest.

**Step 3d — total per company across asset classes.**

A default costs the holder the shares and the bonds of a company together, so the *Companies* tab offers a second
grouping beside the grouping by asset class: *Grouping* (`LOOK_THROUGH_GROUPING`, DE *Gliederung*) with the values
*By asset class* (`BY_ASSETCLASS`, DE *Nach Anlageklasse*) and *Total per company* (`BY_COMPANY`, DE *Total je
Unternehmen*). It is a switch of the tab, not a further tab, and it needs no further request.

- `LookThroughCalculator` derives the totals after the rows per class, so both groupings come from the same amounts.
  `LookThroughDto` carries them in `companyTotals`: per company the `company_key`, or the issue or issuer of a row
  without one, the name, the summed signed amount, its percentage of the denominator and the amount per reporting
  asset class. The rows are ordered like `companies`, with the net short block at the end.
- A state is an issuer like a company: a bond issuer with the sector `SOVEREIGN` becomes a row of its own.
- The closing rows of all classes are added per row type, so that company and closing rows sum to the denominator.
  `OUTSIDE_CLASSIFICATION` and `CASH` stay closing rows.
- A second `ConcentrationDto` is computed over the totals, so a company held as share and as bond counts once in the
  ten largest. The concentration per class stays in the class totals.
- Bonds are often issued by a financing subsidiary under a name of its own. Only an issuer key `C:` that matches the
  CUSIP issuer number of the shares joins them automatically; every other subsidiary stays a row of its own until an
  administrator assigns its company key. The grouping therefore names the number and the amount of bond issuers
  without company key (`UNREVIEWED_ISSUERS`, DE *Emittenten ohne Unternehmenszuordnung*) above the table, because
  they make the total of a company too small.
- The amount is the market value, the possible loss. GT estimates no recovery rate.
- A fund contributes only its holdings: the assets of a fund are separate from its provider, so the provider is no
  issuer of the fund units.
- The table shows one row per company with the class amounts in the detail, beside the contributions of the
  instruments and funds. The charts use the hierarchy company → asset class: the treemap shows Novartis as one area
  divided into share and bond, the bars stack the class amounts of each company. The 15 largest companies and
  *Other companies* apply as in the grouping by asset class.

### 9.6 Message about a broken product link (stage 5)

An issuer connector finds a fund through its product link (`IssuerCompositionConnector.reference`): the host of the
link proves the issuer and its path supplies the product number, ISIN or ticker. When the issuer closes or merges the
fund or moves its page, the request answers HTTP 404 or an answer without the product, recorded as
`SectorOutcome.NOT_FOUND` in `security_sector_attempt`. The fund keeps its last usable profile, and only the sector
panel shows the failure under the last attempt per source. Nobody is told. Only the creator, or for a private fund
its owner, can correct the link, so the message goes to them.

**Step 5a — message to the creator.**

- **Match method on failure**: `SectorResponse.fundFailure` and the `Rejection` path of `IssuerCompositionConnector`
  keep the `SectorMatchMethod` of the reference in the `CompositionAnswer`, so a failed attempt knows whether it came
  from the product link.
- **Decision** in `SectorAttemptService.save`, before the row is overwritten: a message is due when the new outcome is
  `NOT_FOUND`, the source is an issuer connector, the match method is `PRODUCT_LINK` or `ISIN` (the link proved the
  issuer and the ISIN of the security addressed the product), the previous outcome of the same row was also
  `NOT_FOUND` with the same `identity_stamp`, and `link_notice_stamp` differs from that stamp. `NOT_FOUND` is
  retried only after the refresh interval, so the two attempts lie at least that interval apart and a short outage of
  the issuer never triggers a message. An `ISSUER_REF` match is the administrator's choice and is not reported.
  Outages, changed file structures and incomplete files (`TRANSIENT_FAILURE`, `STRUCTURE_CHANGED`, `INSUFFICIENT`)
  are faults of the issuer or of GT, never of the link, and are not reported either.
- **Schema**, appended to both migrations: `security_sector_attempt.link_notice_stamp CHAR(64) NULL`, the identity
  stamp of the last message. A changed product link changes the identity stamp (`SectorConfigService`), so a new
  link that fails again is reported again. A `VALID` or `PARTIAL` outcome clears the column.
- **Recipient**: `created_by` of the security, which for a private security is its owner. A security whose
  `active_to_date` has passed is not reported.
- **Sending**: the load collects the due messages and sends them after the run, one message per user in the user's
  language through `SendMailInternalExternalService.sendMailInternAndOrExternal`, as
  `PeriodicallyDividendUpdCheckTask` does for missing dividend connectors. A new `MessageGTComType`
  `USER_SECURITY_PRODUCT_LINK_BROKEN` gets the next free value of the user band and a default in
  `MailSendForwardDefault` like `USER_SECURITY_MISSING_CONNECTOR` (internal and external mail). Each line names the
  security, its ISIN, the product link, the source and the reason, followed once by the remedies: correct the
  **Product hyperlink**, ask an administrator for an issuer reference, or choose a proxy. Subject, lines and the label
  of the message type are English and German keys of the application bundle.
- **Manual**: the field description of **Product hyperlink** in the security dialog says that the look-through
  depends on it, which part of the link each issuer reads (iShares product number, Xtrackers ISIN, SPDR and VanEck
  ticker, Invesco, Amundi and L&G the issuer page) and that only HTTPS links are requested. The sector panel page
  describes the message.

### 9.7 Tracked index and proxy proposal (stage 6, optional)

Many ETFs track the same index, and an ETF of an issuer without connector reaches holdings only through a proxy that
someone has to find by hand. The fund data of SIX that `SixSecuritySearch` already requests
(`sheldon/fund_details/v2/{ISIN}{currency}4/fund/info.json`) names the tracked index in `underlying` and its provider
in `indexProvider`. Of the 179 active public ETFs of one installation, SIX named the index of 122: 110 of the 118
listed at SIX and 12 of those listed at Xetra that SIX lists as well. ETFs listed only on US exchanges are missing.
The texts differ between issuers (`SMI Total Return` and `SMI Swiss Market Index`), carry return and hedging variants
(`MSCI Japan 100% Hedged to CHF Net TR Index`), are cut at about 60 characters or hold codes such as `BXMU INDEX`
and `N/A`. They are therefore never compared directly but resolved to a key of a list that GT ships.

**Step 6a — tracked index and proxy proposal.**

- **List**: `benchmark_index (id_benchmark_index INT AUTO_INCREMENT PRIMARY KEY, index_key VARCHAR(30) NOT NULL
  UNIQUE, name VARCHAR(100) NOT NULL, index_provider VARCHAR(40) NULL)`, seeded and extended by the migrations of
  later releases. One entry stands for one composition: return variants, currency and currency hedging share the
  entry of the base index. A variant with another composition is an entry of its own: ESG screens, capping, equal
  weighting, an investable market index (`MSCI Emerging Markets` and `MSCI Emerging Markets IMI` differ).
- **Assignment**: `security_sector_config.id_benchmark_index INT NULL` with `benchmark_origin TINYINT NULL`, a
  `DecisionOrigin`: `CONNECTOR` for the SIX text, `ADMIN` for a manual choice. A manual choice wins over the SIX
  text.
- **Resolution**: a new `SectorSource` `SIX` and a dataset `benchmark` in `provider_value_map` map a SIX text to an
  `index_key`; the migration seeds the texts known at release, so every installation receives them with the update.
  An unmapped text appears in the list of unmapped provider keys of the sector mapping administration. The sector
  load asks SIX once per ETF whose index is unknown and again when the fund is reloaded; `N/A` and empty texts are
  ignored.
- **Manual choice**: the sector panel of an ETF offers **Choose index** (`SECTOR_SET_BENCHMARK`, DE *Index wählen*)
  with the list from a backend endpoint, under the same rights as **Choose proxy**. The same choice is offered in the
  security dialog when `gt.use.sector` is on.
- **Proposal**: for an ETF without holdings, **Choose proxy** first lists the securities with the same
  `id_benchmark_index` that pass `SectorProxyService.validate` and have published holdings. A proxy is proposed, never
  set automatically, because a wrong text mapping would otherwise carry foreign companies into the look-through
  unnoticed. An administrator list shows the ETFs without holdings for which such a candidate exists. An inverse or
  leveraged owner keeps its leverage factor, which the proxy rules already apply once.
- **Lifecycle**: `benchmark_index` is reference data shipped with GT and omitted from the export with that reason in
  `ExportDefinitionCoverageTest`; the assignment follows `security_sector_config`. Only the key is stored, no SIX data.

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
- Counterparty risk beyond issuers: the issuing bank of a structured product and the bank of a cash account, added to
  the total per company.
- `company_key` from GLEIF outside the US, for equity issues and bond issuers. An LEI has 20 characters and fits the
  column.
