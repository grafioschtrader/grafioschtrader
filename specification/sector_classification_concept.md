# Sector Classification and Portfolio Look-through

**Code baseline:** backend 0.40.7.1, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`.

Describe in the user manual how the look-through depends on the product link and how GT reports a link the issuer no
longer knows (§3.1). Optionally, record the index an ETF tracks and propose a proxy on the same index (§9.4).

## 1. Decisions

| Topic | Decision |
|---|---|
| Identity | Resolve an equity issue before grouping it by company (§5). Include equities without a GT security. |
| Arithmetic | Use unrounded `double` amounts and signed weights. Apply leverage once. Show each gap as a row. |
| History | Use the latest composition for all valuation dates. State this in the answer for a past date. |
| Visibility | Use the permissions of the position query and check the composition and proxy chain (§6). |
| Delivery | Implement the steps of §9 in order, with a separate commit for each step. Step 6a is optional and is implemented only when the user asks for it. |

## 2. Questions the reports answer

- How much of a company do I hold directly and how much through each fund?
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

### 3.1 Product link the issuer no longer knows

An issuer connector finds a fund through its product link (`IssuerCompositionConnector.reference`): the host of the
link proves the issuer and its path supplies the product number, ISIN or ticker. When the issuer closes or merges the
fund or moves its page, the attempt ends as `SectorOutcome.NOT_FOUND`, and a failed answer keeps the match method of
the reference. `ProductLinkNotice.due` asks for a message on the second `NOT_FOUND` in a row with the same identity
stamp through `PRODUCT_LINK` or `ISIN`, once per identity stamp (`security_sector_attempt.link_notice_stamp`). The
creator of the security, which for a private one is its owner, receives one message per load of type
`USER_SECURITY_PRODUCT_LINK_BROKEN`, internal and external mail by default, and the same decision records the
instrument defect `product_link`. Outages, changed file structures, incomplete files and an `ISSUER_REF` match are
never reported; a usable answer through the link clears the stamp and the defect.

The user manual has to describe this before the file is deleted: the field description of **Product hyperlink** in
the security dialog says that the look-through depends on it, which part of the link each issuer reads (iShares
product number, Xtrackers ISIN, SPDR and VanEck ticker, Invesco, Amundi and L&G the issuer page) and that only HTTPS
links are requested. The sector panel page describes the message, its remedies (correct the **Product hyperlink**,
ask an administrator for an issuer reference, or choose a proxy) and that the fund keeps its last holdings meanwhile.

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

- **6a** — In `BenchmarkIndexTest`, a pure test of the resolution. Check that two SIX texts of the same index, such as
  `SMI Total Return` and `SMI Swiss Market Index`, resolve to one key, that a hedged and a net return variant
  resolve to the key of the base index, that an unmapped text yields no key and is reported as unmapped, and that a
  manual choice wins over the SIX text. In `SectorReportIntegrationTest`, check that the proxy proposal for an ETF
  without holdings lists only securities on the same index that pass `SectorProxyService.validate`.

---

## 9. Stages and implementation steps

| Stage | Content | Steps |
|---|---|---|
| 6 | Optional: tracked index and proxy proposal (§9.4) | 6a |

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
| 6a | Optional. Tracked index of an ETF and proxy proposal on the same index (§9.4). Checks in §8.1. | — |

### 9.3 State after each step

| Step | State |
|---|---|
| 6a | An ETF without holdings is offered the ETFs on the same index as proxy. |

### 9.4 Tracked index and proxy proposal (stage 6, optional)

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
