# Quality of Grafioschtrader's implementation

**Code baseline:** backend 0.41.0, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`.
Every statement about existing behaviour below was verified against that tree.

This is an assessment of code and architecture, not a plan for a feature. Counts are physical lines in the current tree.

## Verdict

| Axis | Score |
|---|---|
| **Overall** | **7.5 / 10** |
| Architecture | 7.5 / 10 |
| Code quality | 6.5 / 10 |
| Backend architecture | 7 / 10 |
| Backend code | 6.5 / 10 |
| Frontend architecture | 8 / 10 |
| Frontend code | 6.5 / 10 |
| Cross-cutting systems (NLS, limits, security, guards) | 8 / 10 |

Grafioschtrader is a well-tended, domain-rich monolith on a current stack (Java 25, Spring Boot 4.2.0, Angular 22.1, Optimus UI 2, TypeScript 6.0) and mid-way through a library extraction that is actually enforced. The architectural intent is well above a typical owner-operated finance application. The frontend shell matches that intent: standalone bootstrap, a lazy feature tree, a JWT interceptor, zoneless change detection, and build-failing ratchets. The backend execution is mixed. The platform layers (write spine, connector SPI, NLS, limits, `grafiosch-host`) are real designs. Newer domains land in services and in pure calculators, and the money paths among them have hand-calculated tests. The older core uses custom JPA implementations as services, JPA entities as REST contracts, and classes of 900–2,200 lines. The new services joined that size band and then outgrew it: sixteen Java production types exceed 1,000 lines.

It is a shared-schema Spring application with a uniform CRUD client, not a hexagonal or DDD system. It is better than most long-lived Spring + Angular finance products of this size on platform engineering, written conventions, and automated guards.

Quality here is judged on whether a hard domain is contained — multi-currency portfolios, splits, margin, cost basis, period holdings, the price-connector set, PDF/CSV import, Swiss and German tax, sector and look-through, spin-off, GTNet, algo replay — not on whether every class is 80 lines. The tree has about 2,230 Java production files and about 1,080 TypeScript sources under `frontend/src/app`.

---

## Architecture — 7.5 / 10

### Library / application split

The five-module Maven stack is a real boundary, not a naming exercise.

| Module | Role | Java sources |
|---|---|---|
| `grafiosch-base` | Framework-agnostic entities, NLS, validation, errors | 232 |
| `grafiosch-server-base` | REST templates, JWT, limits, export/delete, GNet, tasks | 323 |
| `grafioschtrader-common` | Finance entities, report DTOs, search, sector calculators, TA/algo models | 692 |
| `grafioschtrader-server` | Spring Boot app: REST, connectors, holdings, import, tax, algo services | 960 |
| `grafiosch-test-integration` | Library-only host on port 8081 | 20 + tests |

Maven edges match the story: base → server-base → common → server. `grafiosch-test-integration` depends only on the two `grafiosch-*` modules. No `grafioschtrader` import exists in the library sources. The library network type is `GNet`; the application keeps the `GTNet` prefix for instrument exchange and history quotes (`GTNetHistoryquoteService`).

The same split exists on the client. `frontend/src/app/lib` is the reusable layer. `frontend/src/grafiosch-host` is a second Angular application on port 4201 that talks only to the library backend. `frontend/src/gt-mobile` is a third application, Ionic 9, bootstrapped on its own and kept off the desktop component library by `gt-mobile.boundary.spec.ts`. Extension points are DI tokens (`DIALOG_HANDLER`, `AfterLoginHandler`, `MAIN_TREE_CONTRIBUTOR`, `TASK_TYPE_ENUM`, `TASK_EXTENDED_SERVICE`, `PERSONAL_DATA_ZIP_NAME`, `SETTINGS_MENU_EXTENSIONS`, `DASHBOARD_RENDERERS`). NLS ownership, `g.` vs `gt.` prefixes, and entity placement are written rules with automated checks. The host README lists the extraction gaps it does not yet exercise (`fullyearcalendar`, `masterdetail`, `wizard`, `manageclient` beyond the menu bar, most of `udfmeta`). `.github/workflows/angular.yml` builds the `frontend` project only.

### Write spine

`UpdateCreate` (`grafiosch.rest`, 478 lines) is the application service for CUD:

- stamps `idTenant` / `idUser` from the JWT user in `SecurityContextHolder`
- daily CUD via `DailyLimitUpdCreateLogger` and lifetime `entity_limit` via `checkFlatMaxLimitOnCreate`
- field-level updates through `@PropertyAlwaysUpdatable` / `@PropertySelectiveUpdatableOrWhenNull` and `saveOnlyAttributes`
- propose-change when the caller is not the owner of a shared `Auditable`
- tenant mismatch throws `SecurityException` with `BaseConstants.CLIENT_SECURITY_BREACH`

Resources such as `TransactionResource` only plug in the repository. This is a coherent security model, not ad-hoc `@PreAuthorize` on every method.

### Finance domain structure

- `Securitycurrency<S>` uses JOINED inheritance plus a discriminator for instruments vs currency pairs.
- Period-based `Hold*` tables (`HoldSecurityaccountSecurity`, `HoldCashaccountBalance`, `HoldCashaccountDeposit`, `HoldDailyTotal`) are derived state for reports, with `valid_timestamp` for quote freshness.
- Cash and margin have separate calculators: `SecurityGeneralCalc` (average cost, FIFO, LIFO) and `SecurityMarginCalc`. `SecurityCalcService` is the entry both reports and the cost-basis tests call.
- German tax lots are `GermanTaxLotEngine`. Sector weights, fund look-through and country allocation are final calculators in `grafioschtrader-common` (`SectorCalculator`, `LookThroughCalculator`, `CountryAllocationCalculator`). Spin-off units, legs and allocation sit beside `SecurityActionService`.
- Connector SPI: `IFeedConnector` + `BaseFeedConnector`, collected as `List<IFeedConnector>`, with history / intraday strategies `HistoryquoteThruConnector`, `HistoryquoteThruCalculation`, `HistoryquoteThruGTNet` (and the matching `IntradayThru*`). `GenericFeedConnector` (1,449 lines) is the configurable connector beside the named ones.
- Reports (`PerformanceReport`, `WatchlistReport`, `SecurityDividendsReport`) are a calculation layer beside persistence.
- Algo replay, rebalancing, UDF fill, fundamentals and the MCP read tools are Spring services. `AlgoReplayBooking` is the service that turns one replayed order into a ledger transaction. Algo rows are in `MyDataExportDeleteDefinition`.
- Sign-in methods (password, passkey) live in the library, with the dialogs on the signal form.

### Frontend framework

`main.ts` calls `bootstrapApplication(AppComponent, appConfig)`. There is no `AppModule`. `app.routes.ts` lazy-loads the feature tree with 110 `loadComponent` routes and preloads them through `AuthenticatedPreloadingStrategy` after login. Login, register, token verify, the tenant page and the split-layout shell stay eager.

`authInterceptor` (`auth.http.interceptor.ts`) adds `x-auth-token` and the browser time zone to same-origin `/api` requests. Callers opt out with `SKIP_AUTH_HEADERS`. Login reads the token from the response header. Services do not copy it onto each call.

Both hosts run zoneless: neither loads `zone.js` nor calls `provideZoneChangeDetection()`. Angular 22's component default is `OnPush`. `change-detection.ratchet.spec.ts` fails `npm test` on `ChangeDetectionStrategy.Eager` or `Default`. `angular-api.ratchet.spec.ts` requires `inject()` on the table, dialog and master-detail bases and rejects redundant `standalone: true`. `required-query.ratchet.spec.ts` fails the build when a required view child sits under `@if`, `@defer` or `ng-template`.

The table / form stack is the frontend architecture:

```
ShowRecordConfigBase
  TableTreetableTotalBase
    TableConfigBase
      TableEditConfigBase
        TableCrudSupportMenu
          TableCrudSupportMenuSecurity
```

Together with `dynamic-form` and `SimpleEntityEditBase`, a new CRUD entity is mechanical: service + table + edit dialog + NLS keys. Column formatting, translated enums, column persistence, CSV export and propose-change menus come from the bases. Feature folders (`transaction/`, `watchlist/`, `taxdata/`, `imptransaction/`, `algo/`, `sector/`, …) match the domain.

Forty-two components render `<signal-dynamic-form>`, including login, password reset, the passkey dialog, cash account, security account, asset class, stock exchange, GNet, UDF metadata, the generic connector, spin-off and merger dialogs, sector and look-through, and the German tax help. `signal-form.ratchet.spec.ts` freezes 97 existing reactive-form owners, including `transaction-security-edit.component.ts` and `register.component.ts`, and rejects a new one. `UntypedFormGroup` remains the implementation behind `<dynamic-form>`.

Almost every component is standalone. There are no feature NgModules. State is backend-plus-session: JWT in `sessionStorage`, `UserSettingsService`, `ActivePanelService`, `DataChangedService`. UI state uses signals. There is no NgRx and no signal store.

### i18n

Backend properties are the only source of UI text. The client loads them with ngx-translate from `GET /api/globalparameters/properties/{language}`. There are no frontend translation files. A failed mandatory load blocks bootstrap. Module ownership, EN/DE parity, UTF-8 without BOM, placeholder dialects and mapping collisions fail `mvn test` (`NlsBundleGuardTest`, `NlsMappingCollisionTest`, `NlsModuleOwnershipTest`, `NlsModulePrecedenceTest`) and `node scripts/nls-tool.mjs check`. This is one of the strongest parts of the stack.

### What keeps architecture at 7.5

**Custom `*JpaRepositoryImpl` classes are the service layer for the old core.** Seventy of them exist. Controllers are thin. The finance of transactions, holdings and import lives in repository implementations. Newer areas are services, and several of those services are now larger than the repository implementations they were meant to replace.

| Class | Lines |
|---|---|
| `GNetJpaRepositoryImpl` | 2,223 |
| `AlgoRebalancingService` | 1,743 |
| `AlgoHistoricalReplayService` | 1,692 |
| `GenericFeedConnector` | 1,449 |
| `GermanTaxLotEngine` | 1,406 |
| `SecurityJpaRepositoryImpl` | 1,397 |
| `ImportTransactionPosJpaRepositoryImpl` | 1,230 |
| `SecurityActionService` | 1,223 |
| `PerformanceReport` | 1,175 |
| `Transaction` (entity) | 1,102 |
| `GTNetHistoryquoteService` | 1,099 |
| `TransactionJpaRepositoryImpl` | 1,039 |

Sixteen production types exceed 1,000 lines. Past this table that includes `WatchlistReport` (1,070), `SimulationTenantService` (1,040), the `HoldSecurityaccountSecurity` repository interface (1,027, named queries) and `AlgoReplayBooking` (1,024). `HoldSecurityaccountSecurityJpaRepositoryImpl` is 933. `TransactionJpaRepositoryImpl` injects `CashaccountJpaRepository` and `ImportTransactionPosJpaRepository` with `@Lazy` to break a cycle.

**`grafioschtrader-common` is not a portable domain jar.** Its POM depends on `grafiosch-server-base` (Spring Security, JPA, OpenAPI). The module README says a Java frontend could import it. The sector and look-through calculators live here anyway, which is why their tests need no Spring context.

**Tenant isolation is a convention, not an ORM filter.** Shared MariaDB schema + `id_tenant` on `TenantBaseID`. Writes go through `UpdateCreate.checkAndSetEntityWithTenant`. Reads must use `findBy…AndIdTenant` or a post-load compare. Root `CLAUDE.md` says "Database-per-tenant model (configurable via user registration)". The code is shared-schema multi-tenancy. A missing predicate is a cross-tenant read. There is no Hibernate `@Filter`.

**JPA entities are the REST contract.** Jackson, Bean Validation groups (`Transaction.SecurityTransaction` / `Transaction.CashTransaction`), `@Schema`, and dynamic-form metadata (`@DynamicFormPropertySupport`) live on the same classes. Convenient and consistent; it couples persistence to the API.

**Screens that are not a table-plus-dialog are large specials:**

| File | Lines |
|---|---|
| `time.series.chart.component.ts` | 1,913 |
| `watchlist.table.ts` | 1,765 |
| `dynamic.field.helper.ts` | 1,704 |
| `transaction-security-edit.component.ts` | 1,594 |
| `configurable-table.component.ts` | 1,584 |

Three further framework and edit files are past 1,100 lines: `editable-table.component.ts` (1,438), `security-edit.component.ts` (1,204), `configurable-tree-table.component.ts` (1,149). Several important views hand-roll `<p-table>` and mix form controls with a table (`securityaccount.table.html`, `portfolio.cashaccount.table.html`, `tenant.summaries.cashaccount.table.html`, `tenant.dividends.html`, the UDF metadata tables). Optimus UI 2 keeps the `p-table` selector. The split that `frontend/CLAUDE.md` requires is the same one these screens miss.

**`grafiosch-host` is a real second build and is absent from CI.** Its README states that `ng build grafiosch-host`, `npm run e2e:lib` and `node scripts/nls-tool.mjs check` are run by hand.

---

## Code quality — 6.5 / 10

### Strengths

Domain rules are careful: cash-amount vs imported `cashaccountRoundingDiff`, closed-until, margin open/close units, split-adjusted history, trading-period checks, currency precision per ISO code (`GlobalparametersService.getPrecisionForCurrency`), and cost-basis methods that keep the same total gain while consuming different lots.

Conventions are written and enforced: Eclipse / TypeScript formatter profiles, NLS placement, SQL in the repository interface or `jpa-named-queries.properties`, enum getters on `byte` columns, idempotent Flyway patterns, `new-entity` checklist (export definition + `entity_limit`). Guard tests fail the build rather than the UI. On the client, ratchets fail `npm test` for eager change detection, constructor injection on the framework bases, a new reactive-form owner, a redundant `standalone` flag, a mobile import of Optimus UI, report models that are classes rather than JSON interfaces, view queries hidden under `@if` / `@defer`, and definite-assignment violations (`resource-initialization.ratchet.spec.ts`).

Hard parts are documented where it matters: holdings impact scenarios on `HoldSecurityaccountSecurityJpaRepositoryImpl`, the proposal path on `UpdateCreate`, the connector README, the grafiosch-host leak table, and the class comment on `AlgoReplayBooking` that states it uses the same overdraft and FX rules as the ordinary write path. Some class Javadoc is long and templated; the useful comments outweigh the fluff.

The stack is current: Java 25 unnamed `_`, Angular `@if` / `@for`, Optimus UI 2, JUnit 6, Playwright with ordered, self-cleaning specs, Vitest on pure functions.

Production `TODO` / `FIXME` comments are rare: two in Java main sources (`Transaction.setSecuritycurrency`, an unused path on `SecurityResource`) and a handful in the client.

`grafioschtrader-common` has 26 unit tests. The ones that check a calculated result include `MoneyWeightedReturnTest`, `ReturnSeriesTest`, `PerformancePeriodTest`, `MoneyDrawdownTest`, `PercentageRoundingTest`, `BondAccruedInterestTest`, `CouponDayCountTest`, `SecurityBondTermsTest`, `RebalancingPercentageOutputTest`, `BenchmarkComparisonTest`, `BenchmarkRiskTest`, `SecurityPositionSeriesTest`, `LookThroughCalculatorTest`, `SectorCalculatorTest` and `CountryAllocationCalculatorTest`.

The same standard now covers two server-side money paths without a Spring context. `SecurityGeneralCalcCostBasisTest` builds real domain objects and asserts a hand-calculated sale cost, the lots consumed and the cost that remains, for average cost, FIFO and LIFO. `GermanTaxLotEngineTest` does the same for the German tax help. Spin-off units, legs and allocation have small tests of their own (`SpinOffUnitsTest`, `SpinOffLegsTest`, `SpinOffAllocationTest`, `SpinOffAllocatorTest`).

### Weaknesses

**Size.** The unit of change is a 1,000-line type, and the band is wider than the old core. `AlgoRebalancingService` is 1,743 lines, `AlgoHistoricalReplayService` is 1,692, `GermanTaxLotEngine` is 1,406, `SecurityJpaRepositoryImpl` is 1,397. `Transaction` the entity is 1,102 lines and is also a calculator (cash-amount validation, `getSeucritiesNetPrice`, margin helpers). On the client, `time.series.chart.component.ts` is 1,913 and `dynamic.field.helper.ts` is 1,704. `AlgoReplayBooking` (1,024) is a real split of the replay write, and both pieces are large.

**Public typos frozen into APIs.** These cannot be renamed cheaply — they are types, methods, columns, paths and frontend fields:

| Identifier | Where |
|---|---|
| `HisotryqouteLinearFilledSummary` | DTO |
| `FinanzenConnetorBase` | connector base |
| `GTSecuritiyCurrencyExchange` | DTO |
| `hodlings` | `HoldSecurityaccountSecurity` field and column mapping |
| `getSeucritiesNetPrice` | `Transaction` |
| `/{idSecuritycurreny}/fillgapes` | `SecurityResource` and `security.service.ts` |
| `error-message.compoent.ts` | dynamic-form |
| `grafoschtrader.validation` | test package of `ISINValidatorTest` |

**Mixed styles from organic growth.** Filenames are mid-migration (`algo-strategy-edit.component.ts` vs `algo.top.data.view.component.ts`, and `gnet` beside `gtnet` on the client). Some domains have a `@Service`; others put the same job in `*JpaRepositoryImpl`. Forms have two stacks: `<signal-dynamic-form>` for the 42 components above, `<dynamic-form>` plus `UntypedFormGroup` for the 97 frozen owners. Date math uses `moment` in 47 TypeScript files.

**Frontend policy vs reality.** `frontend/CLAUDE.md` keeps business logic in the backend. `TransactionSecurityEditComponent` computes position totals and margin `valuePerPoint`. The TypeScript `Security` class mirrors connector eligibility (`canHaveDividendConnector`). Useful for UX; it is duplicated domain. The component has no Vitest spec.

**Test pyramid is wider at the top and at the guard layer. The new money paths are tested; margin and the holdings replay are not.**

| Layer | What exists |
|---|---|
| Guards | NLS parity/ownership/mapping/UTF-8; `EntityLimitSeedGuardTest`; `ExportDefinitionCoverageTest`; the frontend ratchets and `enum.mirror.spec.ts` |
| REST integration | Ordered `ResourceTestSuite_1` / `_25` / `_50`; library `ResourceTestSuite` |
| Connector / import / tax | Many `*FeedConnectorTest` classes; PDF/CSV readers; ICTax; receipt/CSV round-trip; `GermanTaxHelpResourceTest` |
| Domain unit (returns, bonds, periods, sector, look-through, benchmarks) | 26 tests in `grafioschtrader-common`, listed above |
| Domain unit (cost basis, German tax lots, spin-off) | `SecurityGeneralCalcCostBasisTest`, `GermanTaxLotEngineTest`, the `SpinOff*Test` classes. Hand-calculated amounts, real domain objects, no Spring context |
| Domain unit (margin, holdings replay, FX) | Thin. `SecurityMarginCalc` has no suite. `CurrencyGainLossAttributionTest` walks the prod database. `CostBasisMethodComparisonTest` asserts lot invariants on that same database and writes a CSV; it is not a build-suite test |
| Frontend unit | 95 Vitest files: 81 under `frontend/src/app`, 6 under `gt-mobile`, 8 at `frontend/src`. Policy: no TestBed. `getValueByPath`, the auth interceptor and the signal-form schema have specs. The security-transaction calculator does not |
| Playwright | 123 Grafioschtrader specs plus 25 `e2e/lib` specs |

`CompareHoldingWithOtherSummaryTest` and `AccountPositionGroupSummaryReportTest` are `@Disabled` and use `@ActiveProfiles("prod")`. Integration tests must run as suites — a standalone `TransactionResourceTest` fails because earlier suites did not seed its data. `grafiosch-host` and `npm run e2e:lib` are outside GitHub Actions.

---

## How this compares

| Peer | Standing |
|---|---|
| Typical long-lived Spring MVC finance app | Above average. Fewer god-controllers, current stack, written rules, a reference host, automated NLS, limits and frontend ratchets. Same scars: spelling in type names, 1,000-line classes, business logic next to `EntityManager`. |
| Clean hexagonal / Spring Modulith shop | Below. No application-service ring around transactions and holdings, entities are the API, no tenant filter, `common` depends on the server library. |
| Typical Angular 22 enterprise app | Level on the shell: lazy routes, zoneless, an HTTP interceptor, `inject()`, OnPush by default. Behind on a store and on component size. Ahead on an extractable `lib/`, a single i18n catalog, a uniform CRUD language, signal-form adoption on 42 components guarded by a ratchet, and Playwright discipline. |
| Typical open-source portfolio tracker | Well above. Multi-tenant security, propose-change, connector SPI, export-my-data, entity limits, two test stacks, a mobile client that is forbidden to import the desktop UI library, and hand-calculated tests for cost basis, German tax lots, sector and look-through. |

---

## Highest-leverage structural moves

These are observations, not a delivery plan.

1. Extract write-side services from `TransactionJpaRepositoryImpl` and the `Hold*` implementations, and unit-test margin and holdings replay the way `SecurityGeneralCalcCostBasisTest` tests average cost, FIFO and LIFO. Split `AlgoRebalancingService`, `AlgoHistoricalReplayService` and `GermanTaxLotEngine`. A hand-calculated test leaves a 1,400-line class as one unit of change.
2. Make a missing `idTenant` hard to ship — a Hibernate `@Filter` or one query helper that is visible at the call site. Correct the "database-per-tenant" sentence in root `CLAUDE.md` to the shared-schema model.
3. Stop extending the public typo surface, even if the existing types stay.
4. Build `grafiosch-host` in CI, and give the host a route for each library area its README lists as unexercised.
5. Split `dynamic.field.helper.ts` and `time.series.chart.component.ts` the same way, and cover the security-transaction calculator in `TransactionSecurityEditComponent` with Vitest. The framework every screen depends on has specs for path lookup and the signal-form schema; the calculator does not.

---

## One-sentence summary

A mature, opinionated finance product whose new money paths (cost basis, German tax lots, sector, look-through, spin-off) are calculated in named types and checked against hand-worked figures, and whose unit of change is nevertheless a class of one to two thousand lines: 7.5 for architecture because the library split, write spine, connector SPI, i18n, lazy zoneless client and interceptor are real designs, while transactions and holdings remain repository implementations; 6.5 for code because those designs and tests sit next to sixteen production types over 1,000 lines.
