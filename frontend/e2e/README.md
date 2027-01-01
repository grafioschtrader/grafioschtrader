# Frontend E2E suites

Application artifacts go to `frontend/test-results`, library artifacts to `frontend/test-results-lib`. Keep these
directories distinct when running the stacks in parallel: Playwright clears its output directory before each run,
which would otherwise delete live traces of the other stack and cause `ENOENT` errors during context cleanup.

## Signal dynamic form dialogs (335-*)

`335-signal-form-dialogs.spec.ts` exercises the shared signal form through application dialogs: the general UDF
editor's grouped validation and fixed-size transfer, the asset-class editor's suggestions and three audit modes,
GTNet fieldsets and numeric/text constraints, file selection and upload retry, invalid calendar input and instrument
lookup in the bankrupt-security editor, connector inclusion/exclusion trees, and the securities-account tri-state
checkbox with mouse and keyboard, once the dialog has focused its first field. Authentication, translations, option lists and form definitions use the real test
backend; fabricated assets/proposals and every write in this spec are intercepted. No database rows are created.
Hidden audit inputs must be absent from the DOM, and every scenario rejects the NG01916 hidden-binding warning.
The account scenario opens a new account under an existing portfolio of `admin` and closes it without saving.
The CSV scenario uses `limit1`'s existing Migros account with a browser-local import head, offers exactly one real
CSV template and checks that its disabled selector still transfers the template id into the multipart upload. Its
upload response is intercepted, so it neither deletes nor creates any existing imported transactions.

Run with `npx playwright test e2e/335-signal-form-dialogs.spec.ts --project=grafioschtrader-e2e --no-deps`.
The shared general-UDF editor also runs in `lib/039-udf-metadata-notification.spec.ts`; its locked field-size draft is
retained until re-enabled and cleared only when a fixed-size type is saved.

## Master-data dialog notification (080-*)

`080-master-data-dialog-notification.spec.ts` opens the trading-platform-plan, asset-class and stock-exchange
dialogs as `alledit`. It holds back real option responses, checks that drafts survive loading, closes a dialog
while a mapping is pending, repeats opening and reopens existing rows. The stock-exchange scenario delivers an
obsolete country-index answer after the newer one, checks index/rule-set exclusion and selects then clears a MIC.
The signal-form MIC scenarios supply browser-local grouped MICs and calendar choices, exercise flags, filtering,
filter reset and the main/secondary toggle, and check defaults when switching away and back. A save intercepted in
the browser verifies the disabled country's transfer and the calendar source. A browser-local existing exchange
retains its draft and saved reference index across delayed options, unchanged country selection and repeated opening.
These scenarios create no database rows. Wait for an option overlay to finish hiding before reopening it; its exit
animation still reports visible briefly. An already selected table row must not be clicked again before editing,
because that would deselect it.
The security-UDF scenario exercises the same category/instrument base with multi-selects. The platform-plan table
scenario creates, renames and deletes its own plan with delayed table responses; it checks retained selection,
main-menu editing and repeated fee-model dialog opening. It deletes leftovers of its own two plan names before
each run. The remaining dialog scenarios save nothing, and existing shared fixtures are preserved. It requires the fixture logins and the
Saxo Trader plan from 045, stock exchanges and US reference indices, plus at least one trading-calendar rule set.
The add-only plan check in 045 waits for rendered rows and tolerates whitespace around the translated name, so a
rerun recognizes the existing fixture instead of creating a duplicate.

The asset-class and stock-exchange table scenarios create, rename and delete their own rows, delay table and
reference-count responses, and verify retained selection, refreshed main menus and delete/field locks for referenced
fixtures. They delete their own leftover names before each run.

The platform-plan table scenario checks visible CRUD and menu behavior. Closing Monaco can still emit
`Calling 'cancelAndSet' on a disposed IntervalTimer`, also reproduced with the table on `Eager`; this existing editor
disposal issue is outside the table notification assertions.

Run it with
`npx playwright test e2e/080-master-data-dialog-notification.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Stock-exchange calendar notification (120-*)

`120-stockexchange-calendar-notification.spec.ts` expands the SIX (`XSWX`) calendar below its OnPush stock-exchange
table as `alledit`. It delays real calendar responses, supersedes an old year request, collapses a calendar during
loading, checks the marking-style menu and verifies that calendar clicks keep the calendar's own menu active.
The copy scenario creates two dedicated exchanges, copies a single year and the full calendar, retries a transport
failure and closes/reopens a dialog while a copy response is pending. It removes its own exchanges and their
calendar rows at startup and in a final cleanup; shared exchange calendars are never changed. The missing-quote
calendar uses response fixtures from `testdata/missing-quote-calendar.json` to check a tenant without holdings and
shared year navigation with holdings but no quote gaps. These responses are delayed and independent of transactions
created later in the roundtrip or quote downloads. The spec runs after `ResourceTestSuite_50` and 115, which
populate the global trading days.

Run it with
`npx playwright test e2e/120-stockexchange-calendar-notification.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Fee-model notification (085-*)

`085-fee-model-notification.spec.ts` opens the fee editor from the Saxo Trader plan and from an `alledit`
securities-account tree node. It holds back real option and estimation responses, checks that drafts survive
option loading, verifies commission and FX results without an extra UI event, delivers an obsolete FX answer
after the newer result, exercises transport failure and recovery, and closes with a request pending before
reopening. It uses the plans and accounts created by 045/055 and persists no changes to their YAML or accounts.

Run it with
`npx playwright test e2e/085-fee-model-notification.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Tenant analysis tables (455-*)

`455-tenant-analysis-tables.spec.ts` covers the fee-comparison and FX-observation child tables
(`FeeModelComparisonTableComponent`, `FxObservationTableComponent`) with controlled HTTP responses from
`tenant-analysis.helpers.ts`. It verifies initial and interactive sorting, translated transaction filters,
recalculation after toggling zero costs, replacement of data and filter options on account changes, translated FX
kinds, small-sample hints and clearing the selected account while tenant-wide transfers remain visible. The spec uses
the real login (`alledit`) and NLS bundles but creates no portfolio, account or transaction, so it depends on no other
spec and needs no cleanup. Run with
`npx playwright test e2e/455-tenant-analysis-tables.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Tenant view notification (460-* and 465-*)

`460-tenant-notification.spec.ts` checks delayed dividend reports, expanded security/cash account tables, applying
the account-selection dialog, fee-comparison summaries and FX rows, regrouping the cash summary, transaction costs
and changing the year of the missing-EOD calendar. `tenant-notification.helpers.ts` holds controlled responses until
the view is ready. The fee scenario also waits for the independent FX response before releasing the comparison;
removing the host's eager strategy without adding notifications leaves those FX rows empty.

`465-tenant-chart-notification.spec.ts` checks a delayed income chart, a year without distributions, switching back
to an aggregate chart, and the holdings chart's empty-treemap hint and subsequent asset-class chart. Both files use
real login and translations as `alledit`, intercept only report reads and create no database records. The holdings
report remains eager because its shared securities-account base and template require a separate conversion.
The holdings test waits for the grand total row before it opens _Show_: the report registers its menu with the menu
bar again when its data arrives, which closes a submenu opened in the same moment, so the menu is reopened until
_Show chart_ stays visible.

Run each file separately with `--project=grafioschtrader-e2e --no-deps` against the verified test stack. They need no
portfolio or transaction fixtures from earlier browser specs.

## Performance-period notification (475-*)

`475-performance-notification.spec.ts` uses controlled valuation responses from `performance-notification.helpers.ts`.
It checks a tenant without holdings, delayed initial date bounds, loading completion, first/last/difference cards,
translated metrics and expanded tree rows, and replacement of year/month columns by week/day columns. Its PDF-dialog
scenario delays real report metadata, selects the transaction section, checks download failure and a successful
browser-local retry, and reopens the dialog. Authentication, translations and form definitions use the real test
backend; no valuation, transaction, PDF request or report-settings write is sent to that backend.

All five performance-period components use the OnPush default. The spec fails with the calculation component's
eager strategy removed but its old plain result/loading fields retained: the loading indicator stays visible after
the held response. For the pre-conversion baseline, the tenant tab hosts also need their original eager strategy;
an eager calculation below the converted OnPush tab hosts already exposes the missing notification.

Run with `npx playwright test e2e/475-performance-notification.spec.ts --project=grafioschtrader-e2e --no-deps`.
The spec creates no database rows and requires no earlier portfolio/transaction fixture.

## Language-model keys (450-*)

`450-ai-providers.spec.ts` drives Settings → Language-model keys as `e2euser`: `TenantAIProviderDialogComponent`,
its table and the edit dialog `TenantAIProviderEditComponent`. All three run with the `OnPush` default, so the spec
waits on what only an asynchronous answer puts on screen — the provider options, the model placeholder of the chosen
provider, the submit button re-enabled after the server rejects the model name, the table and its selection buttons
after a save and a delete. The e2e database allows `anthropic,openai,gemini` (`gt.ai.tenant.providers`), all of which
need a key, so the "no key" path is not reachable here.

The spec owns the Anthropic and OpenAI rows of `e2euser`'s tenant and deletes them through REST at the start. It never
presses "Test key", which would send the fake key to the provider. Two traps: the edit dialog is appended to the body,
so it is found by its key hint, not inside `tenant-ai-provider-edit`; and reloading after a save keeps the row
selected, so a second click on it would deselect it. Run with
`npx playwright test e2e/450-ai-providers.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Personal MCP access tokens (480-*)

`480-mcp-access-token.spec.ts` drives Settings → AI assistants (MCP) as `e2euser`, against the real test backend.
Its two scenarios create the named tokens in `testdata/mcp-access-tokens.json` through
`UserAccessTokenCreateDialogComponent`. They check required/range validation, persisted name/scope/lifetime, the
one-time clear-text display, copying the exact token to the browser clipboard or closing without copying, reopening
with an empty creation form and listing without exposing a token or hash. They also cancel a revocation before
confirming it. The created token must authenticate a real `/api/mcp` `tools/list` request; after revocation the same
request must return HTTP 401. No MCP tool is executed and no outside service is contacted.

Each scenario deletes only this spec's exact token names of its fixture user at the start and in `finally`; it never
removes another test's or user's tokens. The browser clipboard is cleared afterwards. Trace and screenshot recording
are disabled for this file, and assertions avoid printing generated credentials.

The spec skips only when the login's `useFeatures` lacks `MCP`, matching the settings menu's feature gate. For a full
run the test instance must have MCP deployed and the administrator must have opened it with `gt.mcp.use=1`; the spec
does not change that setting. The roundtrip runner opens it before the 100-888 phase, and the MCP classes of
`ResourceTestSuite_50` restore the value they found. It needs only the registered fixture user and home tenant, and no earlier form spec.
The number 480 places it after the existing settings-dialog tests. This spec changes only personal tokens; the four
token/OAuth dialog components use Angular's `OnPush` default.

Run against verified test services with
`npx playwright test e2e/480-mcp-access-token.spec.ts --project=grafioschtrader-e2e --no-deps`.

`485-access-token-notification.spec.ts` and `lib/043-access-token-notification.spec.ts` run the eight shared scenarios in
`lib/access-token.scenarios.ts` against Grafioschtrader and the zoneless reference host. The reference host exposes the
portable dialog through Settings → Personal access tokens; it has no MCP endpoint. These scenarios use real login,
translations and form definitions, but intercept all personal-token/OAuth requests and writes with a fresh page-local
fixture. They exercise delayed client information and form/list loads, save failure and retry, a newer reload replacing
an older one while retaining selection, closing during creation, pending reads cancelled on close, clipboard completion
after the editor has closed, and OAuth revocation with cancellation, delayed reload and an empty result. They create no
real token or authorization. A cancelled creation response does not imply backend rollback: a token already saved by
the server is listed when the management dialog is reopened, without its clear text.

OAuth consent, code exchange and real authorization revocation remain outside these notification scenarios. Real
personal-token persistence and authentication remain covered by 480. Run the notification files with `--no-deps`, using
`--project=grafioschtrader-e2e` for 485 and `--config=playwright.lib.config.ts --project=lib-e2e` for lib/043. Like 480,
the Grafioschtrader file skips when MCP is disabled; the library file needs no MCP deployment.

## Period performance per security (495-*)

`495-security-period-performance.spec.ts` opens the tab "Performance by security" / "Ertrag je Wertpapier" as
`alledit`, beside the period performance of the client and in a portfolio. The trading days (`performanceDates` of
`performance-notification.helpers.ts`) and the calculation are served by `page.route`, so the spec creates no data and
needs no security transaction in `grafioschtrader_t`; it reads only the first portfolio of `alledit` and skips the
portfolio test when there is none. The portfolio is opened through its node in the main tree, because
`PortfolioTabMenuComponent` takes its portfolio from the tree and shows no tab content after a direct URL. It covers the shared start date (stored in the session storage, preset in both
views), the request with the form dates and with `idPortfolio`, the partial total, the remark of a row without gain,
sorting by the time-weighted return and the transaction request of an expanded row, which is aborted on purpose. A
third test opens the charts in the lower display area through the show menu. In the scatter chart it expects two
drawn points and the note on the security left out and clicks the first point; after switching the chart type select
to the treemap it clicks the tile of a second security. Each click expands a row and therefore requests the
transactions of that security, which the spec aborts.

Run with `npx playwright test e2e/495-security-period-performance.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Period performance benchmark (497-*)

`497-performance-benchmark.spec.ts` drives the benchmark of the period performance in the client view as `alledit`.
The trading days and the calculation are served by `page.route` (`performanceDates` and `periodResult` of
`performance-notification.helpers.ts`, extended by a benchmark comparison), so no valuation data is needed; the stored
benchmark goes through the real endpoint `/api/performancebenchmark`. It chooses USD/CHF in the instrument search for
one report and checks the request parameter `idBenchmark`, the comparison fieldset and the two benchmark rows of the
tree, saves the choice as default with the button behind the field (`PUT`), reloads and expects the field to name the
source, hides the benchmark for one report (`idBenchmark=0`) and removes the default again. The spec owns only `tenant.id_benchmark` of
`alledit`: it deletes it through REST at the start and in `finally`, so it reruns against a populated database. Two
traps: the instrument search keeps its own submit button in the DOM after it closed, so the spec scopes the submit of
the view to its form; and the `performance-period-benchmark` host element always exists, so an absent comparison is
asserted on its fieldset.

Run with `npx playwright test e2e/497-performance-benchmark.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Portfolio Performance import (510-*)

`510-portfolio-performance-import.spec.ts` tests file upload, mapping changes, dry run, import and persisted cash
and share balances. It exercises the main and listing menus, verifies that changing a choice invalidates the dry
run, rejects a commit without a receipt and checks server-derived account choices after merging and separating
portfolios. It checks that duplicate listings count once in the new watchlist and an unresolved member is
skipped. It deletes its own transactions in reverse order before removing the accounts, portfolios and watchlist.
The standalone run temporarily supplies 9 January 2024 if the global trading calendar lacks that date.
Set `PP_E2E_DB_PASSWORD` to the test database password to check the hold tables before teardown on a local instance.
Set `PP_BENCHMARK=1` to include a timed dry run with 5,000 deposits. This requires room for 5,000 transaction rows.

## Ghostfolio import (515-*)

`515-ghostfolio-import.spec.ts` uploads a copy of `ghostfolio-basic.json` without the holiday trade.
It checks funding, reconciliations, rollback and committed cash balances. The test removes its own
bookings, accounts and portfolios before and after each run.

## Parqet import (520-*)

`520-parqet-import.spec.ts` uploads `parqet/parqet-import.csv` as `alledit` without its last row, a purchase on
1 January. It checks the recognised format, the two listings with an open currency (OMV, Canal+), the synthetic
settlement account `DKB GBP`, the dry-run balances and funding from `expected-import.json`, and the committed cash
total of the portfolio `PQ 520`. Like 515 it removes its bookings, accounts and portfolio before and after each run,
and `PP_E2E_DB_PASSWORD` adds the hold table check. The analysis, dry run and import count against the daily import
limit of `alledit` (20 requests). Run with
`npx playwright test e2e/520-parqet-import.spec.ts --project=grafioschtrader-e2e --no-deps`.

## MCP OAuth consent notification (500-*)

`500-mcp-oauth-consent-notification.spec.ts` opens the consent page `/oauth/authorize` an MCP client sends the user
to, logged in as `alledit`. The validation and consent endpoints answer from the spec after a held delay: the page
first shows the checking text, then the consent question with client name and host, disables both buttons while a
decision is pending and enables them again after a refused consent; a 404 validation shows the "not enabled" reason.
Every request is held, because the page is loaded a second time after the login redirect. The spec needs no
registered client and creates no authorization. Run with
`npx playwright test e2e/500-mcp-oauth-consent-notification.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Color schemes (507-* and lib/047-*)

`lib/047-theme-switch.spec.ts` switches the library host through `Settings → Theme`: `Dark` sets
`data-theme="dark"`, stores `gt.theme` in `localStorage`, switches the `--gt-*` tokens of the base styles, darkens the
page background and the Optimus menu overlay and
survives a reload; `System` with an emulated dark color scheme yields dark, stays the marked entry and follows a
change of the emulated scheme without a reload.

`507-dark-mode.spec.ts` runs as `alledit` on HP (HPQ) in the `_USA` watchlist of spec 090. It switches the scheme
through the menu, then opens the price chart, draws two shapes, zooms and hides the first legend entry, switches dark
and light and checks that range, legend and shapes are unchanged, the grid color follows the scheme and no request
reaches `/api/userchartshape`; one undo removes exactly the second shape, and the chart PDF is exported while dark.
The last test checks that the watchlist's green cells carry the computed `--gt-gain-color` of each scheme. Drawings
left by an aborted run are counted, not assumed absent; the spec deletes HPQ's drawings through the REST endpoint at
its end and restores the mode `system`. Both specs only read shared data.

## HTTP authentication (445-* and lib/005-*)

`445-auth-http-interceptor.spec.ts` and `lib/005-auth-http-interceptor.spec.ts` run the shared scenarios in
`lib/auth-http-interceptor.scenarios.ts` against each host. They cover registration and token verification,
authenticated JSON create/update/delete, login with a stale session token, public metadata reads, a download,
the multipart boundary of an upload, and one toast per failed request including both logout error classes.
The error-class responses are injected through Playwright routing; the other requests reach the test backend.

The registration scenario owns only `auth-http-interceptor@test.local`. Before and after the test it reconciles
and deletes that account through REST, including completing an interrupted verification/tenant setup. Existing
fixture accounts are used for login and read-only administration. The upload deliberately lacks the export marker,
so it exercises the real validation failure without importing or replacing any GTNet data.

Run each file separately with `--no-deps` against its `e2e` stack. For an isolated application stack, set both
`E2E_BACKEND_URL` and `E2E_FRONTEND_URL` and configure that frontend's proxy to target the test backend.

## Public route inputs (015-*)

`015-route-inputs.spec.ts` and `lib/004-route-inputs.spec.ts` share `lib/route-input.scenarios.ts`. They check
registration feedback from query and matrix parameters, clearing that feedback when returning through the registration
page, and the invalid-token redirect from `/tokenverify?token=…`. They create no users, tokens or other records.

## Watchlist indicators (440-*)

`440-watchlist-indicators.spec.ts` uses the `alledit` account, an owned `Indicator E2E` watchlist and the definitions in
`testdata/watchlist-indicators.json`. It removes only its prefixed columns and watchlist at the start and after success,
then exercises the real column editor, numeric/boolean presentation, the watchlist selection, a column shown only in
the expanded row (grouped as a fundamental indicator) and missing-data cells. Existing
USD/CHF and EUR/CHF instruments are only associated with this watchlist, never edited or deleted. Both the backend and
frontend proxy must report `grafioschtrader_t` with profile `e2e`. Run with
`npx playwright test e2e/440-watchlist-indicators.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Dashboard (435-*)

`435-dashboard.spec.ts` exercises the real dashboard catalogue, configuration forms and persistence for the existing
`admin`, `alledit`, `user` and `limit1` accounts from `testdata/users.json`. Admin sees seven widgets; the other roles
see six and cannot add `USER_LIMIT_REQUESTS`, including through a forged REST save. `ALGO_MONITORING` is present
because the `e2e` profile enables the ALGO feature; it declares no settings, so its card has no Configure button and
its saved `config` must stay `{}` — `SETTINGS` in `dashboard.helpers.ts` lists only the configurable types. Both English and German UI
labels are supported. No dashboard responses or role checks are mocked, and assertions do not depend on live prices,
inbox counts or proposal counts.

The twelve scenarios cover numeric settings (`maxRows`, `topN`, `days`), required/min/max validation, closing and
reopening configuration dialogs, save/reload persistence, widths, movement buttons, drag-and-drop, removing and
re-adding a card without losing its settings, cancelling edits, draft/saved reset, isolation between users, atomic
rejection of string-valued numbers, a real revision conflict between two browser sessions, and entering and
cancelling the edit mode through the menu bar, whose commands run outside the OnPush dashboard view. The numeric request
assertions and dialog-unmount assertions protect against the dashboard bugs where edited integers were sent as
strings and a closed dialog prevented later configuration dialogs from opening.

`dashboard.helpers.ts` owns the setup and cleanup: before each scenario and again in teardown it resets only the
participating fixture users' personal dashboards to their role-specific defaults through `/api/userdashboard`, using
the current revision. This deliberately replaces any manual dashboard customization of those four **test** accounts.
A retry therefore recovers from a failed run without deleting accounts, messages, portfolios or other shared data.
The accounts and their tenants must already exist; this spec does not register them or start backend suites.

Before login, the spec checks both the backend URL and the frontend's proxied `/api/gtinfo`: both must report
`grafioschtrader_t` with the `e2e` profile. Run only this spec against the test services:

```bash
cd frontend
npx playwright test e2e/435-dashboard.spec.ts --project=grafioschtrader-e2e --no-deps
```

For an isolated stack, set `E2E_BACKEND_URL` and `E2E_FRONTEND_URL` to its respective URLs and point that frontend's
proxy at the test backend. The URL overrides alone do not change the proxy. The production stack must remain
untouched. Run the spec a second time to verify cleanup and repeatability; the full roundtrip is not required.

## Alert diagnostics (400-*)

`400-alert-diagnostics.spec.ts` checks the Evaluation, Trading decisions and Notifications tabs, missing-data diagnostics,
row selection and explicit retry. It uses the `alledit` fixture login and deterministic intercepted alert
responses, creates no records and sends no messages. It refuses to log in unless `/api/gtinfo` reports
`grafioschtrader_t`. The backend tests cover actual signal transactions, routing and delivery recovery.
Match translated diagnostics by cell role and accessible name: an anchored `getByText` regex also sees the
whitespace around Angular's interpolated text.

Run against the test services with
`npx playwright test e2e/400-alert-diagnostics.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Algo notification (405-*)

`405-algo-notification.spec.ts` checks delayed hierarchy creation, dynamic class and security forms, follow-on
instrument search, strategy schemas, manual allocation rows and portfolio generation. It holds real responses so
the forms must render after HTTP completion. Switching back to a cached strategy while another schema is pending
must retain the selected form. Deterministic intercepted alert responses cover delayed standalone rows, the dormant
hierarchy overview, disabled pending checkboxes, accepted changes and rollback after a rejected change.
The diagnostics case checks that its hidden trading and notification tables are absent initially, render on keyboard
or pointer tab activation, receive refreshes while hidden and reset their deferred state when reopened. Its report
responses are intercepted and it creates no records.

The spec owns the `Algo signals e2e` watchlist and hierarchy and removes them before each case. It borrows Santander
(`ES0113900J37`) from `alledit`'s `Spain` watchlist without changing the security. The standalone cases create no records.
It requires `/api/gtinfo` to identify the `e2e` profile and `grafioschtrader_t`.

Run against the active test services with
`npx playwright test e2e/405-algo-notification.spec.ts --project=grafioschtrader-e2e --no-deps`.

## One-command run

From the repository root, `e2eTest.cmd` (Windows) or `./e2eTest.sh` (Linux/macOS/Git Bash) runs the
whole roundtrip: MailHog check, database recreation, backend startup with the `e2e` profile, the
numbered backend/Playwright phases described below. Flags: no flag = application suite below,
`--lib` = reusable library suite, `--all` = both. Prerequisites and environment overrides are
documented in the header of `scripts/e2e-test.mjs`.

The application roundtrip alternates its data-producing suites at the Playwright numbering boundary:

1. `ResourceTestSuite_1` (all early REST fixtures, deliberately excluding `PortfolioResourceTest`)
2. Playwright specs `005` through `050`, including trading-platform-plan creation in `045`
3. `ResourceTestSuite_25` (`PortfolioResourceTest`, watchlists, and task data)
4. Playwright specs `055` through `095`, including USD/CHF initialization in `095`
5. `ResourceTestSuite_50` (`TradingDaysPlusResourceTest` creates the global trading calendar through next year;
   `TransactionResourceTest` consumes the initialized currency pair)
6. Playwright specs `100` through `888` (`auth.setup.ts` is not repeated)

This ordering lets an integration portfolio consume a plan created by `045`, while everything required by
Playwright `055` is present before that spec starts. It also prevents an integration transfer from creating USD/CHF
on demand while its transaction is being saved. The three JUnit phases remain directly runnable with
`-Dtest=ResourceTestSuite_1`, `-Dtest=ResourceTestSuite_25`, and `-Dtest=ResourceTestSuite_50` when reproducing a
particular phase against the same database state.

The default Playwright configuration contains Grafioschtrader application workflows. These use the full frontend on
port `4200`, `grafioschtrader-server` on port `8080`, database `grafioschtrader_t`, and MailHog/Mailpit.

Tests below `e2e/lib/` belong to the reusable frontend library. They use their own configuration and a small consumer
application so they can move with `src/app/lib` when the library is extracted from Grafioschtrader.

## Numbering convention

The suite runs with `workers: 1` and no explicit ordering list, so the **filename decides the
execution order** — Playwright sorts the paths lexicographically. The numeric prefix is therefore the
only place where the order between specs is expressed, and several specs depend on data created by an
earlier one.

Every spec carries a **three-digit prefix in steps of five**, starting at `005`; `888` is reserved for
the final teardown spec. The gaps are deliberate: a new spec is inserted by picking a free number
between its neighbours (e.g. `042` between `040` and `045`), without renaming anything else. Do not
close the gaps, and do not repeat the number in the `test.describe` title — Playwright already prints
the filename next to it, and a copy in the title only drifts.

Pick the number by **prerequisites**, not by where there happens to be a gap: the spec has to run after
whatever creates the data it needs and before the teardown specs `844` and `888`. Deleting data that
other specs share is only safe in that teardown range; everything else cleans up only what it owns.

## Adding a spec from UI-entered data

Most specs start as data typed or imported through the running application rather than as a
hand-written fixture. The full workflow — bring `grafioschtrader_t` into a usable state, enter the data
through the UI, export it read-only into a fixture, place the new test in the execution order, then
write the test that replays it — is documented in the wiki under
[Extending the tests from UI-entered data](https://github.com/grafioschtrader/grafioschtrader/wiki/Testing#extending-the-tests-from-ui-entered-data).

Three rules from it are worth repeating here, because getting them wrong is silent:

- A fixture exported this way belongs in `backend/grafioschtrader-server/src/test/resources/testdata/`,
  **never** in `testdata/generated/` — that directory is wiped and rebuilt from the _production_
  database, so anything hand-authored there disappears.
- Reference rows by natural key (ISIN + currency, MIC, nickname, account name), never by id. Ids differ
  between databases.
- Carry the `e2e` routing tag as the last field and filter on `'e'` in the spec, so the same file can
  also feed a JUnit test filtering on `'i'`. `220-create-trading-calendar-rule-set.spec.ts` and
  `TradingCalendarRuleSetResourceTest` are the worked example of one file with both consumers.

## Watchlist specs (090-* create / 844-* teardown)

`470-watchlist-notification.spec.ts` creates its own `Watchlist OnPush e2e` through the tree dialog for `alledit`
and `admin`, removes leftovers before each scenario and deletes it after success. It borrows Banco Santander by
ISIN from the shared securities without editing that instrument. Held responses verify the search, price refresh,
UDF tab and nested dividend/split tables without another view event; deterministic quotation and dividend/split
values are browser-only responses. The spec also covers menu-bar dialog opening, the position caption, filter
restoration across tabs, removing a filter through the settings dialog, expanded instrument information and the
price-problem form's checkbox validation. Run it individually against the existing e2e services:
`npx playwright test e2e/470-watchlist-notification.spec.ts --project=grafioschtrader-e2e --no-deps`.

Use `watchlistTable(page)` from `watchlist.helpers.ts` to locate the watchlist table and its context-menu
container. It is scoped to the shared watchlist view without depending on the sizing class (`data-container-full`).
Other views still use `data-container`; do not replace that selector across the entire suite.

`090-create-watchlist.spec.ts` creates every Playwright-owned watchlist before the currency-pair and
security workflows run. `844-delete-watchlist.spec.ts` removes the watchlists whose fixture row has
`delete=true`; it runs before the portfolio teardown in `888`. Both read the hand-authored JSON fixture
`backend/grafioschtrader-server/src/test/resources/testdata/watchlists.json`. Rows tagged `e` belong to
Playwright; `i` is reserved for the backend integration tests. `instrumentE2E` can override that ownership for the
instruments when one layer creates the watchlist and the other populates it. Each row can list securities by
ISIN/currency or exact name/currency and currency pairs by from/to currency. A `main=true` row is selected for
performance calculations and becomes the tenant's `id_watchlist_performance`. An existing watchlist is accepted by
090 and an already missing cleanup row is accepted by 844, so both specs can be rerun against the same database.

The eight `alledit` watchlists (`Hauptliste`, `currencypair`, `Spain`, `Switzerland`, `Derived`, `Festgeld`, `_USA`,
and `_Switzerland`) are retained; `Hauptliste` is the tenant's performance watchlist, while later workflows populate
and reuse the other lists. Spec 090 also creates `_USA`, `_Switzerland`, `_Switzerland Bond`, and
`_Schwellenländer Bond` for `admin`. For both German-language users it searches the existing-instrument dialog by
localized subcategory (`Aktien USA`, `Aktien Schweiz`, `Anleihen Schweiz`, and `Anleihen Schwellenländer`), selects
every remaining result, and verifies that the resulting watchlists contain only that subcategory. Because the search
omits instruments already in a watchlist, completed and partially completed runs are safe to repeat. The retained `limit2`
watchlist `Hauptliste` is also selected for performance calculations. After 155 creates the shared derived securities,
`170-add-forex-to-performance-watchlist.spec.ts` searches for Name=`Forex` and adds the two exact fixture results to
that list.

`WatchlistResourceTest` creates and selects `limit1`'s `Hauptliste`, but its `instrumentE2E='e'` leaves the contents to
170 because Repsol and Telefónica are created later by spec 100. The spec searches separately for ISIN
`ES0173516115` and `ES0178430E18`, requires one exact ISIN/currency result, and adds both through the existing-instrument
dialog. Both search modes retain existing rows and add only missing instruments, so 170 is safe to rerun. Specs 095,
100, 135, 155, and 160 consume their `alledit` watchlists but do not create them.

## Currency-pair creation spec (095-*)

`095-create-currencypair.spec.ts` creates the rows tagged `e2e='e'` in
`backend/grafioschtrader-server/src/test/resources/testdata/currencypair.csv` and adds them to `alledit`'s retained
`currencypair` watchlist. A rerun accepts an existing watchlist row; if the pair exists globally but is absent from
the watchlist, the spec adds it through the existing-instrument dialog. Creation involves two sequential writes:
`POST /api/currencypair`, followed by `PUT /api/watchlist/{id}/addSecuritycurrency`. The existing-instrument search
advances through its result pages so a populated database cannot hide the matching pair on a later page. The spec explicitly awaits the
second response before waiting for the dialog to close and the row to refresh. A failed creation POST also ends
the wait and reports its HTTP status and response body, so server errors are not misreported as dialog timeouts.
If the response reports a missing compiler-generated class such as `BaseFeedConnector$1`, stop the backend,
run `cd backend && mvn clean install -DskipTests`, and restart it with the `e2e` profile. Eclipse and Maven share
`target/classes`; avoid IDE rebuilds while the backend is running, since they can replace classes or remove
compiler-generated companions that the running JVM still needs.

## Security creation spec (100-*)

`100-create-security.spec.ts` recreates the Spanish rows tagged `e2e='e'` in
`backend/grafioschtrader-server/src/test/resources/testdata/generated/securities.json`. The fixture is generated by
`scripts/export-securities.mjs` from `backend/nv.bat`; it uses natural stock-exchange and asset-class keys plus REST
enum names, and carries the history, intraday, dividend, and split connector settings. Database IDs, retry counters,
timestamps, prices, and GTNet runtime state are intentionally excluded.

The spec adds only securities missing from the retained `Spain` watchlist, so it is repeatable against a populated
test database. The same JSON file supplies the `e2e='i'` Austrian and Australian rows to `SecurityResourceTest`.

## Security lookup spec (105-*)

`105-security-lookup.spec.ts` opens the security form from its own empty `Lookup OnPush e2e` watchlist as `alledit`.
It intercepts only `/api/securitylookup/lookup`, so provider availability does not influence the test. Switching
between two listings must replace the listing hints and connector rows, reject a failed connector, disable the
dividend feed for a non-distributing listing, and apply the independently chosen name to the unsaved security form.
These checks cover the three OnPush child tables of the lookup dialog.

The spec deletes its own watchlist before and after the run; it never saves a security. It needs the Spanish direct
investment asset class and Madrid exchange from the preceding master-data specs. Run with
`npx playwright test e2e/105-security-lookup.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Instrument editor notification spec (110-*)

`110-instrument-editor-notification.spec.ts` opens unsaved currency-pair, security and derived-instrument drafts
from its own `Instrument OnPush e2e` watchlist as `alledit`. It holds real helper responses to verify cancellation
when closing, reopening before an older response arrives, and preserving the newer draft. A failed helper request
must show a toast and allow reopening. The remaining scenarios cover split and price-period add/edit/delete,
translated table headers, a late instrument limit, delayed bond-form metadata with a manually overridden coupon,
and repeated addition/removal of formula-driven instrument controls.

The test requires the Spanish equity, Austrian bond and fixed-deposit asset classes plus the Madrid and Private
Papers exchanges. It deletes its own empty watchlist before each scenario and in teardown; no instrument, split,
price period, price-download task or transaction is persisted. Run against the verified test services with
`npx playwright test e2e/110-instrument-editor-notification.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Global trading calendar spec (115-*)

The fresh E2E schema deliberately leaves `trading_days_plus` empty, and backend transaction validation rejects every
date that is absent from that table. The calendar is therefore split between two suites:

- `TradingDaysPlusResourceTest`, the first class of `ResourceTestSuite_50`, creates the years 2000 through next year
  through the REST resource. Every spec from 100 on that books, imports or replays dated data relies only on these
  years, so a failure of the calendar UI no longer cascades into them.
- `115-create-global-trading-calendar.spec.ts` first verifies that those years are complete — it fails with a
  pointer to `ResourceTestSuite_50` when they are not — and then enters the years from the year after next through
  2030 (`GlobalConstants.YOUNGEST_TRADING_CALENDAR_DAY`) through the UI. Once no such year is left, the UI scenario
  is skipped with a note to raise that boundary.

Every trading-calendar request of the UI scenario fails the test as soon as it ends without a response (for example
a refused connection to the dev server), instead of waiting for the test timeout.

The spec is rerunnable: it accepts already complete UI years unchanged, and if an earlier attempt left only some of
them, it removes those partial rows through the REST resource before recreating the UI years through the UI.
An additional read-only scenario always runs, including on an already complete calendar: it delays the initial
response, supersedes a year request and toggles an existing day twice without saving, checking the save button and
year-selection lock.

## Instrument statistics and price-quality notification (125-_, 130-_)

`125-instrument-statistics-notification.spec.ts` expands a row of the `Spain` watchlist from 100 on the quote data feed
tab as `alledit` and opens the return and statistics panel. It holds the statistics request and answers it with fixed
figures, so the three OnPush tables must appear only after the response, with translated headers, the main-currency
suffix and red negative values.

`130-historyquote-quality-notification.spec.ts` opens the completeness view of historical prices with intercepted
responses only. It checks the delayed group tree and its total row, switches the grouping and back while the older
request is still pending so that its late answer cannot replace the newer tree, then selects an instrument group,
waits for the delayed security list and verifies the show menu of the selected security in the context menu.

Neither spec writes to the database. Run them with
`npx playwright test e2e/125-instrument-statistics-notification.spec.ts --project=grafioschtrader-e2e --no-deps` and
`npx playwright test e2e/130-historyquote-quality-notification.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Security transaction spec (175-*)

`175-create-security-transactions.spec.ts` recreates the ordered security transaction groups tagged `e2e='e'` in
`backend/grafioschtrader-server/src/test/resources/testdata/transaction_securities.json`. A group identifier selects
one complete scenario and keeps its user, watchlist, portfolio, account, and security natural keys together; IDs are
resolved through the UI and REST representation.

The first group, `Forex1`, belongs to `limit2` and uses the `Forex USD/CHF -> CHF` derived security on `Hauptliste`.
It creates an opening margin purchase, a connected finance-cost transaction, and the connected closing sale. The
finance-cost quotation is deliberately negative (`-6.67`), which the current transaction calculation persists as a
positive CHF 400.20 cash-account amount. The spec runs after 155 creates the derived security and 170 adds it to the
watchlist.

At startup the spec deletes only rows matching the group's security, cash account, transaction type, and date, with
the connected rows removed before their opening transaction. It then recreates all rows through the watchlist and
margin-transaction dialogs and verifies their values and parent-child links through REST, making an isolated rerun
safe after either a completed or partially failed run.

With the backend and frontend from an earlier run still active, execute only this spec with
`npx playwright test e2e/175-create-security-transactions.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Correlation matrix and notification (180-_, 185-_)

`180-correlation-matrix.spec.ts` deletes its own named `E2E Corr Matrix` / `E2E Corr Limit` set through REST at the
start of each test, then recreates its data through the forms. It renders a six-instrument matrix and a rolling
Plotly chart, and checks the twenty-instrument limit. It needs the existing fixture login, CH/US instruments and
their overlapping historical prices. Removing only its own sets also recovers a partially populated matrix after a
failed search. The search dialog leaves initial focus to `SecuritycurrencySearchBase`, avoiding Optimus UI's delayed
focus stealing a name entry into the ISIN field; the test checks the entered name and the empty ISIN.

`185-correlation-notification.spec.ts` covers the OnPush master, matrix table, set editor and chart with fresh
browser-local set/limit/calculation/save/rolling responses. It supersedes a delayed calculation, clears an empty
set, reports a rejected calculation with one toast and the load-failure text that the next set's matrix replaces,
changes selection during a pending save, reopens the editor with rebuilt rolling options, and switches
between chart modes, pending results, missing closes and no data. No correlation set, instrument, quote or
transaction is persisted, so it needs only the existing fixture login and no database cleanup. The search case
checks that the OnPush search dialog shows a delayed search result below the converted matrix host, adds the selected
instrument and updates its tenant-limit line from two to three instruments.

Run each file separately with `npx playwright test e2e/180-correlation-matrix.spec.ts --project=grafioschtrader-e2e --no-deps`
or `npx playwright test e2e/185-correlation-notification.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Bootstrap without zone.js (010-\*)

`010-bootstrap.spec.ts` checks the start of Grafioschtrader, which runs zoneless like the library host of
`lib/003-bootstrap.spec.ts`. Both specs trigger an unhandled timer error and a rejected promise and require that Angular's
`ErrorHandler` logs both errors. As `alledit` the application spec reloads the main view and requires that `window.Zone` is undefined, that the
menu bar, the portfolio branch and the dashboard render, and that no Angular `NG0…` error is logged. With every `/api/`
request refused, the bilingual overlay must replace the login form until the retry succeeds. A login answer turned into
a forced password change must show the dialog without a close button; saving the unchanged fixture password adopts
the replacement JWT and opens the dashboard without another sign-in. Both hosts check the stored token and use it
to read the current user from the backend. The fixture password stays unchanged, so the test is rerunnable. Run it with
`npx playwright test e2e/010-bootstrap.spec.ts --project=grafioschtrader-e2e --no-deps`.

As `limit2`, the application bootstrap spec rapidly switches from the base-data root (the proposal tab host) to its
stock-exchange child. The last selection must win. It also opens and reloads the rule-set child URL directly, which
must retain its selected tab instead of being replaced by the host's default. These navigation checks save no data.

The library bootstrap spec also holds back the real user-form-definition request. The login form must wait for that
response, then render its required fields without logging initialization errors from the checked `FormBase` accessors.

## Connector API key specs (020-_, 025-_ and lib/038-*)

`020-connector-api-key.spec.ts` creates the connector API keys as the admin user, through the
Connector-API-Key admin view. It replaces the former Flyway migration `V3__seed_connector_apikey`,
which injected the rows directly, so the keys are now stored the way the application stores them
(`ConnectorApiKey.setApiKey()` encrypts with Jasypt) and the create workflow itself is covered.

Its testdata is `backend/grafioschtrader-server/src/test/resources/local-seed/connector_apikey.csv`,
pipe-delimited `idProvider|apiKey|subscriptionType` with the keys in **plaintext** — the dialog
submits a plain value that the backend encrypts. `local-seed/` is git-ignored for that reason. A
maintainer exports their own keys from their database with:

```bash
mvn -pl grafioschtrader-server test -Dtest=ConnectorApiKeyCsvExportTest -Dgt.export.apikeys=true
```

Without the file both tests skip — the normal state for contributors and CI; the API-key connector
tests then skip in turn via `assumeTrue(isActivated())`. The spec deletes every existing row before
creating, because the create dialog only offers providers that are not configured yet; that also
makes it re-runnable against a polluted database. Its low number (`020`) places it before
every spec that needs the keys — and, since the startup price update was removed from the
`e2e` profile, before `210-schedule-batch-jobs.spec.ts` schedules that update.

`025-connector-api-key-notification.spec.ts` and `lib/038-connector-api-key-notification.spec.ts` run the five shared
scenarios in `lib/connector-api-key.scenarios.ts` against Grafioschtrader and the zoneless library host. They cover delayed
provider metadata and key lists, translated display values, provider exclusions, subscription options delivered as
names/numbers/identifier objects, required validation, provider switching, repeated dialog openings, long keys,
create/edit/cancel/delete and selection refresh after a delayed reload. Client-side navigation must cancel pending
metadata/list requests before the view opens again.

Every test starts with a fresh, page-local in-memory fixture. All `/api/connectorapikey` requests, including provider
metadata and writes, are intercepted; no existing credentials are read or overwritten and no external provider is called.
These are browser notification/interaction tests, independent of the local CSV. Encryption and database persistence stay
the responsibility of `020` and the backend tests.

Run either spec against its verified test services with `--no-deps`:
`npx playwright test e2e/025-connector-api-key-notification.spec.ts --project=grafioschtrader-e2e --no-deps` or
`npx playwright test e2e/lib/038-connector-api-key-notification.spec.ts --config=playwright.lib.config.ts --project=lib-e2e --no-deps`.

## Managed-client specs (190-_, 195-_)

The application `loginAsFixtureUser` helper waits for the labelled portfolio root, not just the tree shell.
If `/api/portfolio/tenant` fails with `net::ERR_CONNECTION_REFUSED`, it reloads once to recover the empty branch;
HTTP errors, other transport errors and a failed second load still fail the test. Spec `190` aborts one such
request during the advisor login to exercise this recovery before switching tenants and checking CRUD access.
Managed clients and portfolios are reused when already present, so the spec can run against a populated test database.

## Batch-job scheduling spec (210-*)

`210-schedule-batch-jobs.spec.ts` schedules the batch jobs tagged `e2e='e'` in the hand-maintained,
headered `backend/grafioschtrader-server/src/test/resources/testdata/taskdatachange.csv`. It uses the
admin user's create dialog in the batch processing monitor rather than writing directly to the
database. The fixture currently contains `PRICE_AND_SPLIT_DIV_CALENDAR_UPDATE_THRU` (`id_task = 30`)
and `CREATE_STOCK_EXCHANGE_CALENDAR_BY_RULE_SET` (`id_task = 53`).

The job used to be queued by `ExecuteStartupTask` when the backend came up, for `now + 5 min` with
`PRIO_HIGH`. That is the wrong moment for a test run: the roundtrip boots the backend, then runs
the numbered backend and early Playwright phases before reaching spec 210, so the five minutes were long over before the
first spec logged in. The price update consequently ran **without** the connector API keys of `020`
and competed with every spec for database, CPU and connectors — which made the suite look as if it
were waiting for `id_task = 30`. `application-e2e.properties` therefore sets
`gt.startup.price.update.task=false`; the `@ConditionalOnProperty` on `ExecuteStartupTask` defaults
to enabled, so production is untouched.

`210` runs after everything the jobs work on has been created — API keys (020), currency pairs (095),
instruments (100, 155), generic connectors (200) and rule sets (from the backend fixture). The CSV
schedules task 30 for `now + 10 min` and task 53 one minute later. `BackgroundWorker` is single-threaded
and polls every 15 seconds, so the rule-set calendar rebuild runs only after the price update. Task 53
leaves the optional entity empty, which requests a full rebuild of every rule-based exchange.

The spec preserves CSV row order, validates that task 53 follows task 30 with a later delay, and does
not wait for execution because a full price update takes far longer than the whole suite. At the start
it deletes every non-running row for all fixture task types through the UI, so it can be rerun against
the same `grafioschtrader_t`; a job already in `PROG_RUNNING` is skipped because
`hasRightsForDeleteEntity()` removes its delete entry. Run only this spec against existing services
with `npx playwright test e2e/210-schedule-batch-jobs.spec.ts --project=grafioschtrader-e2e --no-deps`.

Note that specs create further `task_data_change` rows indirectly through backend save hooks — for
example `SECURITY_LOAD_HISTORICAL_INTRA_PRICE_DATA` when `100` saves an instrument with a history
connector, or `LOAD_EMPTY_CURRENCYPAIR_HISTORYQUOTES` for a new currency pair in `095`. Those are
caused by the tests themselves and are left as they are.

## Generic connector spec (200-*)

`200-create-generic-connector.spec.ts` creates the generic feed connectors as user `alledit` and
activates them as the admin user. Its testdata is the nested JSON file
`backend/grafioschtrader-server/src/test/resources/testdata/generic-connectors.json`,
exported from the developer database by `scripts/export-generic-connectors.mjs` (invoked by
`backend/nv.bat`). Property names match the Jackson/REST serialization of the backend entities, so
future JUnit tests can deserialize the same file with Jackson; the per-connector `e2e` tag partitions
rows between the Playwright ('e') and JUnit ('i') sides like the CSV testdata files.

The connector dialog scrolls internally (`big-dialog`), and the scroll Playwright performs before a click closes an
open `p-multiSelect` overlay. `pickMultiSelect` therefore reopens the overlay and repeats the click until the option
reports `aria-selected="true"`; a single click on an option is not reliable in this dialog.

Editable rows become visible before their delayed autofocus runs. `addEditableTableRow` waits for the first input
to receive focus before filling any cells, so that autofocus cannot redirect typing into the wrong field. The spec
resumes existing connectors by adding missing endpoints, field mappings and headers; it does not treat a partially
created definition as a completed connector.

`205-generic-connector-dialog-notification.spec.ts` opens the two connector edit dialogs with `OnPush`. It delays
stock-exchange options and the token schema, checks that drafts and YAML diagnostics survive their arrival, closes
with options pending, and repeats opening. Geographic selections are checked through inclusion/exclusion overlay
closing and reopening, category propagation and clearing the inclusion. This guards against the widget's cyclic
parent references entering the signal form model; no connector is saved in this scenario. It exercises rate-limit and JSON/CSV/HTML dependencies, Monaco EOF
markers and schema completion, asynchronous server validation and an obsolete validation response. Existing endpoint
values are checked again after canceling an edit. The master-view scenario delays the initial list, saves and deletes
an HTTP header, changes selection while a save is pending and edits an endpoint twice. It owns the two
`e2e_notify_a` / `e2e_notify_b` definitions, removes leftovers before creating them and deletes them in final cleanup;
shared 200 fixtures are only read. The test-dialog scenario supplies deterministic HTTP answers without contacting
external price providers, verifies changed columns and empty results, retries after a 503 and closes/reopens while
an old answer is held. Run it with
`npx playwright test e2e/205-generic-connector-dialog-notification.spec.ts --project=grafioschtrader-e2e --no-deps`.

On the first blur of an empty required field, the error row changes the centered connector dialog's position. Blur
the initially focused `shortId` before clicking a header control, so the button stays under the pointer throughout
the click.

`225-calendar-rule-set-notification.spec.ts` complements the alias-only scenario of 220 with real YAML CRUD as
`alledit`. It owns and cleans up its two `E2E OnPush calendar rules` names before creating a rule set without a MIC.
Real schema, option, table and preview responses are held back to verify draft preservation, persistent YAML,
retained selection and refreshed menus. Preview checks use unsaved rules on seeded SIX (`XSWX`), compare the next
weekday after 2 January independently, release an obsolete year/YAML response last, exercise request failure and
recovery, and close with a response pending. It also checks active tabs after browser back/forward navigation.
Run it with
`npx playwright test e2e/225-calendar-rule-set-notification.spec.ts --project=grafioschtrader-e2e --no-deps`.

The trading calendar rule sets of 220 have a related trap: their table offers _Create_ only while no rule set is
selected, so `createRuleSet` opens the context menu on the table caption, never on a row.

## Import template group spec (035-*)

`035-import-template-group.spec.ts` creates the import template group `Grafioschtrader` as user
`alledit` and adds one import template per file in
`backend/grafioschtrader-server/src/test/resources/testdata/import_template/` through the template
edit dialog (not the drag-and-drop upload zone). The `.tmpl` filenames encode the dialog metadata as
`{category}-{format}-{yyyyMMdd}-{language}.tmpl` — the same convention the backend upload endpoint
parses — and each file body ends with a `templatePurpose=` line that provides the purpose field.
The file content itself is pasted verbatim into the `templateAsTxt` textarea. The spec also proves that
`alledit` cannot see the instance-wide platform command, then logs in as `admin` and marks `Grafioschtrader`
as the template set offered by this installation. A rerun accepts that platform already being selected.

## Import-template notification (040-*)

`040-import-template-notification.spec.ts` uses the existing `alledit` login and Grafioschtrader template set.
It delays language options while editing a draft, closes and reopens during a pending response, supersedes a
pending template check, displays failed and successful parsed results, creates/edits/deletes a browser-local template,
retries after an HTTP error and replaces
an in-flight PDF transformation. The HTTP check and transformation responses are local browser fixtures;
no template, document or transaction is persisted. Closing waits for the dialog to be removed before reopening.
Run with `npx playwright test e2e/040-import-template-notification.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Tenant edit spec (050-*)

`050-edit-tenant.spec.ts` exercises Grafioschtrader's `TenantEditComponent` through the dynamic tenant dialog. It
reads complete `tenantEdit` targets (tenant name, dividend-tax exclusion, country and GT-template opt-in) such as the
one on the `limit2` object in
`backend/grafioschtrader-server/src/test/resources/testdata/users.json`, saves the tenant name, dividend-tax exclusion,
country and `useGtImportTemplates` checkbox, then logs in again and verifies that every value persisted. The test
selects Switzerland in the filterable country dropdown (`p-select#country`) by its English/German label; the PUT body
is still asserted as ISO code `CH`. Partial `tenantEdit` targets containing
only country and the opt-in are reserved for the backend integration test
and are deliberately ignored by this UI workflow.

The spec runs after `035-import-template-group.spec.ts`, which configures the instance-wide platform, and before the
portfolio workflow. Updating to the same fixture state is safe, so `050` can be rerun against an already populated
`grafioschtrader_t` without cleanup.

## Portfolio specs (055-* create / 888-* teardown)

`055-create-portfolio.spec.ts` creates portfolios with their cash accounts, securities accounts and
trading periods; `888-delete-portfolio.spec.ts` removes them again at the end of the run. Both read
the same hand-authored fixture
`backend/grafioschtrader-server/src/test/resources/testdata/portfolios.json` — it belongs in
`testdata/` and **not** in `testdata/generated/`, which `nv.bat` empties on every run. JSON rather
than CSV because a portfolio is a nested structure (accounts, and trading periods below a securities
account) and because the login nickname then lives in the fixture instead of being duplicated as a
constant in two specs.

The `delete` flag per portfolio is the teardown definition: `true` makes `888` remove the portfolio
completely (cash accounts → securities accounts → portfolio), `false` generates no test at all there
and keeps the portfolio in `grafioschtrader_t`. `888` processes the portfolios in reverse fixture
order and tolerates an already missing row or node, so a partially failed `055` does not turn the
teardown red as well. `055` accepts existing portfolios and accounts by natural key and creates only missing rows,
so reruns preserve transactions created by later specs. Its dialog checks reopen every portfolio and cash account,
hold back the real currency-options response, and verify that it arrives without erasing unsaved name edits.
The portfolio is selected before opening its context menu; clicking a node already selected by the context menu
can deselect it without navigating to the cash-account summary.

`060-cashaccount-server-validation.spec.ts` opens the first cash account of the first fixture portfolio in the
signal-form cash account dialog and answers its save with an intercepted 400 `ValidationError` naming `name`. The
message must appear at the name field, the submit button stays disabled while the rejected value is unchanged, and
editing the name withdraws the message and enables saving again. The dialog is closed unsaved, so the spec changes no
data and runs repeatedly; it needs the accounts of `055`.

`065-cost-basis-method.spec.ts` sets the cost basis method of the tenant and the override of the first fixture
portfolio through their edit dialogs: the tenant offers average cost, FIFO and LIFO in that order, the portfolio
additionally the empty option that follows the tenant and is saved as `null`. It resets both values through REST at
the start and leaves them on their defaults, because every later spec calculates with average cost; it needs the
portfolio of `055`.

The fixture spans three users with different locales: `e2euser` (en-US, registered by `auth.setup.ts`)
owns `Test Portfolio`; `alledit` and `limit2` (de-CH, seeded by `ResourceTestSuite_1`) own the remaining
portfolios. Both `alledit` and `limit2` have a `CornèrTrader`, so all fixture resolution includes the
login nickname as well as the portfolio and account names. The specs match every menu text bilingually
through the `RX` block in `portfolio.helpers.ts` and scope tree navigation to the owning portfolio's
`<p-treenode>` subtree.

`tradingPlatformPlan` holds a case-insensitive **substring** of the option label, because the plan
names are translated: `Saxo Trader` (identical in DE and EN) and `CornèrTrader` (from `CornèrTrader
Transaktionsbetrag` / `CornèrTrader Transactions value`). `TradingPlatformPlanResourceTest` creates the generated
rows tagged `e2e='i'`; `045` creates those tagged `e2e='e'`. Only after both producers finish does
`ResourceTestSuite_25` create the integration-owned portfolios, so either ownership tag can supply their plan.
`null` takes the first non-empty option.

`tradingPeriods` are **added** to the two rows the dialog pre-fills for a new securities account
(Equities/Direct investment and Equities/ETF); they do not replace them. The values are the
`SpecialInvestmentInstruments` and `AssetclassType` enum names, which are the option values of the
two selects and hence language independent; a `null` `categoryType` picks the empty option and means
"all asset classes". The trading period table is an `EditableTableComponent` in row-edit mode whose
`+` button sits outside `<editable-table>`, so `addEditableTableRow()` from
`generic-connector.helpers.ts` does not apply — `addTradingPeriod()` in `portfolio.helpers.ts` is its
counterpart. Its date picker arrives pre-filled with the oldest trading day (`2000-01-03`); the
helper only types when the fixture asks for a different date, and then key by key, because Optimus UI
ignores values injected with `fill()`.

The two `limit1` portfolios are integration-owned exports from `grafioschtrader_t`: `Migros` and `Swissquote`, each
with one securities account, its four trading periods, and EUR/CHF cash accounts. `PortfolioResourceTest` creates and
verifies this structure in `ResourceTestSuite_25`.

## Bank-account transaction spec (245-*)

`245-bank-account-transactions.spec.ts` recreates the bank-account-only transactions of every fixture user
through the single-account and account-transfer dialogs. Its input is the optional `transactions`
array below each portfolio in `testdata/portfolios.json`. A `single` entry names its cash account and
transaction type; a `transfer` entry names the debit account and the destination portfolio/account,
because the destination may belong to another portfolio. Exchange rates and expected rounded debit
amounts are stored only for cross-currency transfers.

Rows tagged `e2e='i'` are instead consumed by `TransactionResourceTest` in `ResourceTestSuite_50`. The `limit1` export
adds the EUR deposits in `Migros` and `Swissquote` plus each portfolio's connected EUR-to-CHF transfer, preserving the
source dates, amounts, and exchange rates.

The fixture contains ten `alledit` operations (fourteen persisted rows) and one `limit2` deposit. The spec groups them
by nickname, logs into each tenant, resolves duplicate portfolio names within that owner, and derives the expected row
count from the operations. It creates missing operations through the UI and verifies standalone rows and both sides
of every transfer. Exact matches are retained because deleting the first deposit from a non-borrowing account is
correctly rejected as a temporary overdraft. A transfer is persisted atomically, so reconciliation also recovers a
run that stopped after any standalone operation. Unrelated transactions are untouched, and the spec can be rerun
independently against an already populated
`grafioschtrader_t` without a full `e2eTest` database reset.

With the backend and frontend from an earlier run still active, execute only this spec with
`npx playwright test e2e/245-bank-account-transactions.spec.ts --project=grafioschtrader-e2e --no-deps`.
The `--no-deps` flag avoids rerunning the create-only user-registration setup against the populated database.

## Transaction notification spec (250-*)

`250-transaction-notification.spec.ts` checks delayed tenant transaction rows, CSV download failure and retry,
the locked-period warning after delayed portfolio loading across repeated cash-dialog openings, connected-transfer
lookups with retained accounts and amounts, and receipt
selection and download failure/retry for both cash and margin instruments. The receipt case fails against the
old dialog with only `Eager` removed: its delayed rows never reach the table.

Authentication and translations use the real test backend. Transactions, portfolio options, receipt summaries and
downloads are intercepted; the spec creates no database rows. It uses the Spain watchlist and Banco Santander
instrument from 090/100 to open the receipt dialog, without requiring transactions from 255/260. It enters the
tenant transaction view through the tab to exercise its navigation; explicit child URLs are also retained by the host.
Menu selection tolerates the watchlist's row-selection toggle on reopening. Download button names include the
projected icon; date assertions use the fixture user's locale.

Run it individually with
`npx playwright test e2e/250-transaction-notification.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Cash-security buy/sell spec (255-*)

`255-cash-security-transactions.spec.ts` drives `TransactionSecurityEditComponent` for an ordinary cash equity and
`CalcExRateDialogComponent` for settlement in another currency. Its hand-authored fixture is
`testdata/cash-security-transactions.json`: `alledit`, Spain watchlist, Banco Santander (`ES0113900J37`, EUR),
CornèrTrader securities account `CT` and cash account `CT CHF`. The default equity/direct-investment trading period
from 055 permits the trade. The spec follows 100, 115 and **245**, whose 2008 deposit funds the purchase.

It buys ten shares and sells four, leaving six for 260. EUR 105 including purchase costs settles at CHF -99.75 with
EUR/CHF 0.95; the partial sale settles at CHF 43.32. The test checks asynchronously populated instrument/account
options, holding quantities, calculated amounts, the exchange-rate calculator, and a real server-rejected oversell.
Before correcting the quantity, it asserts the error toast and re-enabled submit button without another UI action.
REST verification checks the persisted amounts, dates and dated holdings.

Ownership is the fixture note plus instrument ISIN/currency, cash-account name, type and date. At startup only its
sale and purchase are deleted through REST, which also adjusts `hold_*`. When a dividend or another transaction
already depends on the purchase, 255 accepts the exact purchase and saves it again through the table's edit dialog;
it never deletes 260's dividend. The sale is recreated on every run. Missing prerequisites fail explicitly.

The `de-CH` user requires bilingual menu/toast matches. Numeric widgets need `pressSequentially`, and readback strips
the displayed currency prefix. The prefilled datetime is set through the picker controls and read back; `fill()` can
leave its model unchanged. The exchange-rate dialog is found among body dialogs by its enabled cash-amount input.
Watchlist refreshes can replace the selected row; the helper closes and retries a menu missing its transaction action.

Run only this spec with
`npx playwright test e2e/255-cash-security-transactions.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Security-dividend spec (260-*)

`260-security-dividend.spec.ts` consumes the same `testdata/cash-security-transactions.json` fixture and the six-share
holding produced by 255. It opens the dividend path of `TransactionSecurityEditComponent`, sets payment date and
ex-date, checks the asynchronous account/holding option, enters dividend, tax and fee, and verifies CHF 4.99 net.
A quantity exceeding even the original purchase is rejected by the real server; the dialog must remain usable,
show the toast and re-enable Save before the test corrects the quantity. Successful persistence is verified through
REST, including ex-date, taxable-interest flag and the unchanged six-share holding.
The server adjusts the persisted exchange rate to the rounded settlement: CHF 4.99 / EUR 5.25, rather than retaining
the entered 0.95 exactly. The assertion checks this effective rate as well as the rounded amount.

260 deletes only its own marked dividend at startup through REST. The purchase and sale remain owned by 255 and
are asserted as prerequisites. The widget, body-dialog and selection traps described for 255 apply here too.
No accrued-interest scenario is included; this fixture is an equity, not a bond.

Run only this spec with
`npx playwright test e2e/260-security-dividend.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Cost basis method of a sale (285-*)

`285-cost-basis-method-sale.spec.ts` reads the Santander purchase and partial sale of `255` under FIFO. Through REST
the sale names the purchase as its only consumed lot, with the four units sold and their share of the purchase cost
including tax and fees; under average cost it names none. In the watchlist `Spain` only the sale row of the
transaction table offers the expansion, and the expanded row lists that purchase. The spec owns nothing but the cost
basis method of the tenant `alledit`: it sets it to average cost at the start and again at the end, because every
other spec calculates with average cost. It needs the trades of `255`.

Run only this spec with
`npx playwright test e2e/285-cost-basis-method-sale.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Realized gains (320-*)

`320-realized-gains.spec.ts` checks the tab `REALIZED_GAINS` against the report the backend calculates for the same
cost basis method. `alledit` owns the Santander sale of `255`: a partial sale from one purchase consumes the same cost
under every method, so the year row (sale count, net gain) must stay the same under average cost, FIFO and LIFO, while
the selection of the form changes the caption, and the expanded sale row names the method. `limit1` owns the security
transfer of `315`: its year counts the transfer as system booking and not as sale. The columns of the year table are
addressed by position behind the expand toggle (`YEAR_COLUMN` in `realized-gains.helpers.ts`). The spec creates and
changes no data and needs the trades of `255` and the transfer of `315`.

Run only this spec with
`npx playwright test e2e/320-realized-gains.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Tax help Germany (325-*)

`325-german-tax-help.spec.ts` covers the area `GERMAN_TAX_HELP` below the realized gains, which only a client that
reports in euro with the country Germany sees: `limit1`. Its portfolios with accounts are set to no withholding through
REST, so the report asks for the assignment, lists each portfolio as not assigned and shows as many sums without amount
as the backend report has incomplete sums. After the assignment to domestic withholding the request is gone. Every
withholding is restored in `finally`. `limit2` (CHF, Switzerland) and `user` (USD, United States) get a rejection from
the endpoint and no area on the tab.

Run only this spec with
`npx playwright test e2e/325-german-tax-help.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Account-dialog notification spec (265-*)

`265-account-dialog-notification.spec.ts` reopens the CornèrTrader securities account `CT` of `alledit`, using
`cash-security-transactions.json` to identify the account used by 255/260. Those trades must already exist.
It checks the existing trading periods and selected platform plan, holds back the real transaction-summary
response, then verifies that the delete button for the equity/direct-investment period disappears when the
response arrives without a further UI event. It saves nothing and is repeatable against a populated database.

Run only this spec with
`npx playwright test e2e/265-account-dialog-notification.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Standing-order spec (270-*)

`270-standing-orders.spec.ts` recreates the two standing orders of `alledit` from the optional
`standingOrders` array below the CornèrTrader portfolio in `testdata/portfolios.json`. It creates a foreign-currency
cash fee for `CT USD` and an amount-based accumulation order for the iShares Core SPI ETF in security account `CT`.
The ETF is selected through the instrument search by ISIN; account and security IDs remain database-independent.

At the start, the spec deletes matching orders through REST when they have no generated transactions. Historical
orders with generated transactions are retained and their fixture values are verified. Their transaction history
is never detached or deleted for a rerun, and unrelated orders remain untouched.

With the backend and frontend still active, execute only this spec with
`npx playwright test e2e/270-standing-orders.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Standing-order notification (275-*)

`275-standing-order-notification.spec.ts` checks delayed capability/order loading, cancelled and reopened cash and
security dialogs, dependent schedule/investment fields, and saving a dedicated future cash order. That order is
identified by its note and removed at startup and in `finally`; its future validity prevents scheduled execution.
The expansion case uses display-only transaction/failure responses from `testdata/standing-order-notification.json`
with runtime account/order IDs. It persists no failure or transaction. Run 275 individually with
`--project=grafioschtrader-e2e --no-deps`.

## Direct document-import spec (290-*)

`290-import-transactions.spec.ts` discovers its scenarios below
`backend/grafioschtrader-server/src/test/resources/testdata/import_transaction/<test-type>/<nickname>/<security-account>/`.
The `e2e` test type is selected by this Playwright spec; the next two path segments identify the fixture user and the
securities account. A securities-account name must be unique within that user because the directory contract does not
contain a portfolio name.

Every document must use `yyyyMMdd_<type>.pdf`. The filename supplies the natural key used for startup cleanup and
verification: account ID, transaction date, and transaction type. Supported type names are `Buy`/`Accumulate`,
`Sell`/`Reduce`, and `Dividend`; add an explicit mapping before introducing another type. Each PDF must create exactly
one transaction, and all transactions with those natural keys belong to the scenario.

For every discovered account directory, the spec logs in as its nickname, selects the account through the main tree,
enables **Use Grafioschtrader import templates**, and puts all PDFs into one browser `DataTransfer` before dispatching a
real drop on the account drop zone. It verifies the direct-import response and the persisted transactions. Before the
drop it deletes matching transactions, then the positions of any failed computer-generated import head before
deleting that head, making successful and partial
runs repeatable against the same `grafioschtrader_t`.

The first scenario is `e2e/user/Swissquote`: its buy and dividend receipts both use the Grafioschtrader templates
created and configured instance-wide by `035-import-template-group.spec.ts`. `TenantResourceTest` opts the integration
user `user` into those templates from `users.json`; `050` separately exercises the same checkbox through the UI for
the complete `limit2` fixture. With the backend and frontend still active, execute only this spec with
`npx playwright test e2e/290-import-transactions.spec.ts --project=grafioschtrader-e2e --no-deps`.

## CSV transaction-import spec (295-*)

`295-import-transactions-csv.spec.ts` replays transaction exports found beside an `imp_trans_head.csv` fixture below
`testdata/import_transaction/e2e/<nickname>/<security-account>/`. The pipe-delimited import-head row contains
`loginNickname|portfolioName|securityAccountName|name|note|useGtPlatform|e2e`; it deliberately uses natural keys and
never carries the source database's `id_trans_head`. The first scenario represents `imp_trans_head` 1027 for
`limit1`'s `Migros` portfolio and securities account, with the Grafioschtrader import platform enabled.

At startup the spec deletes only transactions matching the export's account/date/type/ISIN keys, removes a prior
same-named import head, and recreates the head through REST. It then opens the account's transaction-import tab,
uploads `gt_transactions_Migros.csv` through the CSV dialog with the German Grafioschtrader export template, verifies
all 18 positions, selects them with the table header checkbox, and executes **Create transactions** from the UI menu.
The final checks require two purchases and sixteen dividends with the exact exported natural keys. This startup
reconciliation makes an interrupted or successful run repeatable against the same `grafioschtrader_t`.

With the backend and frontend still active, execute only this spec with
`npx playwright test e2e/295-import-transactions-csv.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Transaction-import notification (300-*)

`300-import-notification.spec.ts` navigates to `limit1`'s Migros securities account. It supplies fresh browser-local
import heads and positions, expands a position, delays cash-account options, checks assignment and retained
selection, and changes the selected import head while a previous position response is pending. It also exercises
the GTNet head-selection dialog's delayed options, preserved draft, mode-dependent validation and re-enabled
submit button after two rejected saves. All import/GTNet writes are intercepted; it creates no database rows
and needs no database cleanup. Shared account fixtures remain unchanged. Run with
`npx playwright test e2e/300-import-notification.spec.ts --project=grafioschtrader-e2e --no-deps`.

## ISIN-change specs (305-* and 310-*)

`305-create-security-action.spec.ts` reads the Playwright row from `testdata/isin_change.csv`, logs in as `admin`, and
creates the exported 4:1 ISIN change through `SecurityActionCreateDialogComponent`. The old instrument is selected by ISIN,
so neither security ID is fixed in the fixture. The spec verifies the persisted tree representation and the exact
sender (`S`) notification returned from `mail_send_recv`. An identical action left by a successful or interrupted run
is retained and validated, including when it has application history that the backend protects from deletion.

`310-apply-security-action.spec.ts` consumes the action created by 305 as `user`, applies it through the Security Action
TreeTable, and verifies the active application, applied count, and exact receiver (`R`) notification. A previous active
application is reversed at startup and then applied again, making 310 independently repeatable against the populated
database. The two mail assertions use `/api/mailsendrecv`, the authenticated REST projection of `mail_send_recv`, and
check the subject, body, direction, and conversation link copied from the source database.

Run the affected specs in order with `--no-deps`:

```
npx playwright test e2e/305-create-security-action.spec.ts --project=grafioschtrader-e2e --no-deps
npx playwright test e2e/310-apply-security-action.spec.ts --project=grafioschtrader-e2e --no-deps
```

## Spin-off specs (307 and 312)

`307-create-spin-off.spec.ts` reads the rows tagged `e` from `testdata/spin_off.json` and records each spin-off as
`admin` through `SecurityActionCreateDialogComponent`: General Electric → GE HealthCare (ex-date 2023-01-04, 3:1,
20.87 %), General Electric → GE Vernova (ex-date 2024-04-02, 4:1, 20.26 %) and Vivendi → Canal+ (GBP, cost split),
Havas (EUR, taxable distribution) and Louis Hachette Group (EUR, cost split), all three 1:1 on the ex-date 2024-12-16
with allocations in proportion to the opening prices of that day. A row has the parent, the ex-date and
its `targets`, each with ratio, allocation, source and German treatment; each target becomes a row of the allotment
table below the form. The parent is always chosen in the security search dialog. GE HealthCare is a `LOOKUP` target,
a new table row with ISIN and trading currency, which the server looks up at the data providers and creates with the
action; GE Vernova is an `EXISTING` target added from the search dialog. The lookup needs network access and can take
a while, which is why the test allows 180 seconds.

The securities reach `grafioschtrader_t` on three paths. General Electric is created by `SecurityResourceTest`
(`ResourceTestSuite_1`) from the hand-written `testdata/spin-off-securities.json` with Yahoo connectors, skipping it
when its ISIN and currency already exist; in production its intraday connector needs an API key, so nv.bat leaves it
out. GE Vernova comes with its history from `V2__testdata.sql`; its first close is on 2024-04-03, one day after the
ex-date. Vivendi (Euronext Paris), Canal+ (London, GBP, quoted in pence and divided by the connector), Havas
(Euronext Amsterdam) and Louis Hachette Group (Euronext Growth Paris) are created by `SecurityResourceTest` from
`testdata/spin-off-securities.json` with Yahoo connectors as well; they are all `EXISTING` targets. The Vivendi preview
converts Canal+ into EUR, so it needs the pair EUR/GBP, which spec 095 creates from `testdata/currencypair.csv`. GE HealthCare has production connectors that need an API key, so nv.bat never exports it and spec 307 creates
it through the lookup.

At startup an unapplied spin-off left by an earlier run is deleted through `DELETE /api/securityaction/{id}`, so every
run exercises the dialog again; an applied one is kept and only verified. Recording or deleting a spin-off enqueues the
parent refresh `SPIN_OFF_PARENT_REFRESH`, which drops or restores Yahoo's provider splits of the ex-dates, decides the
history basis of each spin-off and reloads the history of General Electric. The spec verifies the persisted tree
representation (type, and per allotment ratio, allocation, source, German tax treatment and persisted target) and the
visible tree row.

`312-apply-spin-off.spec.ts` (tenant `user`) reads `testdata/spin_off_apply.json`: portfolio and securities account
_Swissquote_, cash account _SQ USD_, 300 General Electric bought on 2022-12-01 with a note that identifies the purchase,
and per spin-off the expected parent units and the units of every target. A second row books 350 Vivendi on
2024-11-04 on _SQ EUR_ after a set-up deposit of 6000 EUR with the same note, since that account holds no money, and
enters 25 EUR withheld tax on Havas in the expanded account row of the preview; the legs then add up to -25 EUR. It first reverses active applications of
the tenant, newest first, and deletes the purchase and then the deposit, which the entitlement protection allows
only after the reversals.
It books the purchase through `POST /api/transaction` at the stored close of that day, polls the preview of both actions until the
parent refresh has finished and the history bases are decided, and applies GE HealthCare (300 → 100) and GE Vernova
(300 → 75, target close from a later day) through `SpinOffApplyDialogComponent`, applying with the plan version of
the preview. It checks a sale and a repurchase of the parent per application, one purchase per target and the final
units 300 / 100 / 75. `user` is chosen because no later spec asserts figures of this tenant.

The preview answers 400 (`gt.security.action.spinoff.refresh.pending`) until the parent refresh enqueued by 307 has
run. The refresh itself takes seconds, but the single-threaded background worker reaches it only after the jobs ahead
of it; in a full roundtrip the price update of all instruments scheduled by 210 becomes due about when 307 and 312 run
and holds the queue for several minutes. The poll therefore allows eight minutes. A run against an idle backend passes
the poll at once.

```
npx playwright test e2e/307-create-spin-off.spec.ts --project=grafioschtrader-e2e --no-deps
npx playwright test e2e/312-apply-spin-off.spec.ts --project=grafioschtrader-e2e --no-deps
```

## Merger specs (308 and 313)

`308-create-merger.spec.ts` reads the Playwright rows of `testdata/merger-securities.json` and creates missing
instruments as administrator by ISIN and currency. Slack has no price feed. Salesforce loads its history from Yahoo
(CRM). The administrator enters the terms of `testdata/merger.json` in the security action dialog. The test checks
the conversion of 0.0776 into 1250 : 97, the cash amount and the German tax treatment in the tree. It also changes
the merger to cash only and restores the original terms. A reversal keeps the application history, which prevents
deletion. A repeat run edits the same merger when possible and verifies an active merger without changing it.

`313-apply-merger.spec.ts` reverses any previous application for `user` and deletes only the purchase identified by
the fixture note before buying 100 Slack shares on Swissquote. It waits for a successor close, confirms the booking
in the preview and verifies seven Salesforce shares, USD 2,679 cash and USD 182.40 for the fraction at the fixture
settlement price. It then reverses the merger through the context menu and checks that the original purchase remains.

```
npx playwright test e2e/308-create-merger.spec.ts --project=grafioschtrader-e2e --no-deps
npx playwright test e2e/313-apply-merger.spec.ts --project=grafioschtrader-e2e --no-deps
```

## Security-transfer spec (315-*)

`315-security-transfer.spec.ts` reads the Playwright row from `testdata/security-transfer.csv`, logs in with the
fixture nickname (`limit1`), and transfers the complete Repsol position from the fixture's Migros securities account
to its Swissquote account through `SecurityTransferCreateDialogComponent`. The pipe-delimited fixture contains only natural
keys and exported business values:
`nickname|sourcePortfolio|sourceAccount|targetPortfolio|targetAccount|securityName|isin|currency|transferDate|units|quotation|note|e2e`.
Database, tenant, account, security, and generated transaction IDs are always resolved at runtime.

The spec depends on `295-import-transactions-csv.spec.ts`, which creates the 1,000-unit source holding. At startup 315
first logs in as `alledit` and creates the fixture's exact Repsol closing price through `/api/historyquote` when the
asynchronous history connector has not supplied it. It then logs in as `limit1`, reverses an exact transfer left by an
earlier run through `/api/securityaction/transfer/{id}`, and waits for the scheduled holdings rebuild before reopening
the form. It verifies the disabled source context, fills every editable form value from the CSV, and checks the
persisted transfer plus source and target holdings. This makes the spec repeatable against the same populated
`grafioschtrader_t`, including after an interrupted run and independently of connector timing.

With the backend and frontend still active, execute only this spec with
`npx playwright test e2e/315-security-transfer.spec.ts --project=grafioschtrader-e2e --no-deps`.

## UDF metadata spec (330-*)

`330-udf-metadata.spec.ts` exercises both metadata creation dialogs using the hand-authored
`testdata/udf-metadata.json` fixture. The source business values come from production security UDF rows `2`, `3`,
`4`, `81`, `82`, and `162`, general UDF row `148` (`Currencypair` / `Ausblick`), and `grafioschtrader_t` general row
`5887` (`Currencypair` / `FX möglich`). Database IDs are deliberately not stored: `admin` recreates security rows `2`
and `3` and general row `148`, while `alledit` recreates security rows `162`, `2`, `81`, `82`, and `4` plus the
currency-pair definition using nickname and metadata values as natural keys.

Before creating a row, the spec uses the authenticated UDF REST endpoint to delete matching user-owned leftovers from
an interrupted or earlier run. It explicitly excludes `idUser = 0`, so system UDF definitions are neither created nor
deleted. Each row is then created through `UDFMetadataGeneralEditComponent` or
`UDFMetadataSecurityEditComponent`, checked in the table, and compared with the complete persisted REST payload. The
created user-owned definitions are retained in `grafioschtrader_t` for later tests; rerunning `330-*` replaces them at
the start.

Five notification cases also cover cancelling and saving edits in both metadata tables, delayed table reloads,
data-type/field-size dependencies, closing while fill-source options or a rule test are pending, discarding obsolete
test results and changing the special-type preference of a system field. The two saved-edit cases recreate their own
fixture row at startup and restore its original help text before finishing. The special-type case restores the
user's original preference in `finally`; it never modifies or deletes a system definition. Template tests calculate
URLs locally and do not fetch the sites or call a language model.

`lib/039-udf-metadata-notification.spec.ts` checks the general table's delayed load and the edit form's dependent
fields over repeated openings in the zoneless library host. Its second test presses the close button while an empty
required field holds the focus and expects the first click to close the dialog (`provideDialogCloseKeepsFocus`). It
holds the button for 150 ms like a person, because the zoneless host renders the field message one frame after an
instant mouseup, and it presses only once the dialog height is stable: the opening animation and the form
initialisation move the button by themselves. It saves no data. Run it with
`npx playwright test e2e/lib/039-udf-metadata-notification.spec.ts --config=playwright.lib.config.ts --project=lib-e2e --no-deps`.

With the backend and frontend still active, execute only this spec with
`npx playwright test e2e/330-udf-metadata.spec.ts --project=grafioschtrader-e2e --no-deps`.

## UDF fill by language model notification (340-*)

`340-udf-fill-llm-notification.spec.ts` covers the language-model parts of the security UDF metadata: the proposals
dialog of an LLM field, the rule-proposal dialog of a saved manual field and the value-suggestion test in the edit
dialog. It adds two fabricated own fields (`E2E LLM proposals`, `E2E rule proposal`, ids 990001/990002) to the table
response, offers rule proposal and value suggestion in the `fillsources` response and answers every language-model
endpoint itself after a held delay. Each test checks that the dialog renders the delayed answer: proposals and the
reload after a decision, the preview examples and the proposed rule with its test result, and the suggestion results
one by one. It needs no provider key, depends on no other spec and writes nothing to the database. Run with
`npx playwright test e2e/340-udf-fill-llm-notification.spec.ts --project=grafioschtrader-e2e --no-deps`.

## UDF data spec (345-*)

`345-udf-data.spec.ts` consumes the user-owned definitions created by `330-*` and recreates the values exported from
`grafioschtrader_t` in `testdata/udf_data.json`. The fixture uses nickname, watchlist name, ISIN plus currency, or a
currency pair's from/to codes instead of database IDs. UDF values are keyed by their metadata description because
`330-*` receives new `id_udf_metadata` values on every fresh database.

The spec opens `_USA` for `admin` and `alledit` and `currencypair` for `alledit`, selects each exact instrument row,
and chooses **Edit additional field...** from its context menu. It derives the runtime `f<id>` field names from the
rendered labels, fills the security or currency-pair form, and verifies both the save response and a subsequent
authenticated `GET /api/udfdata/{entity}/{idEntity}`. Existing rows are updated through the same UI, so rerunning the
spec reconciles interrupted or completed runs without deleting shared instruments or watchlists.

With the backend and frontend still active, execute only this spec with
`npx playwright test e2e/345-udf-data.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Advanced security search spec (350-*)

`350-advanced-security-search.spec.ts` drives the **Advanced search +** block of the add-existing-instrument dialog
against the values that `330-*` and `345-*` stored for `admin`: the Yes/No field _CFD möglich_. The link field _Short
Volume Link_ must not be offered. The expected securities are derived from `testdata/udf_data.json` (rows tagged `e`),
not hard-coded. The
dialog is opened on admin's `Hauptliste` of the integration suite, which holds none of those securities, because the
dialog leaves out instruments that a watchlist already contains.

Five tests cover a Yes/No criterion with its own result column, the absence of every link field from the field select, a
criterion combined with a fixed criterion by AND, the blocked search button while a started criterion is incomplete
together with the exclusion of the ISIN, and removing a criterion. Numeric and text criteria are covered by the backend
test `AdvancedSecuritySearchTest`, because the Playwright fixtures hold no such values for `admin`. The spec only reads: it never presses **Add**, creates nothing and can be repeated at any
time. Two traps: choosing a field hides the **ISIN** field like every other criterion, so an ISIN can only be typed
while no field is chosen; and the options of the field select load with the dialog, so the spec waits for the option
text before choosing it.

With the backend and frontend still active, execute only this spec with
`npx playwright test e2e/350-advanced-security-search.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Security-split spec (360-*)

`360-security-splits.spec.ts` restores the split history exported from Apple (`US0378331005`, USD) in admin's
`_USA` watchlist. Its pipe-delimited fixture is
`backend/grafioschtrader-server/src/test/resources/testdata/security_split.csv`, with columns
`nickname|watchlist|securityName|isin|currency|splitDate|fromFactor|toFactor|e2e`. The four exported rows cover the
1:2 splits in 2000 and 2005, the 1:7 split in 2014, and the 1:4 split in 2020. The security and watchlist are selected
by natural keys; database IDs are resolved from the split request made when the edit dialog opens.

The spec deliberately exercises two complete saves. It first opens Apple, deletes every split through the Splits tab,
saves the security, and verifies that the REST collection is empty. It then reopens Apple, enters every CSV row through
the split form, saves again, and verifies the exact persisted dates, factors, and user-modified creation type. Because
every run starts by deleting the current split collection and finishes by restoring the fixture, completed and
partially interrupted runs converge on the same state without deleting the shared Apple security.

With the backend and frontend still active, execute only this spec with
`npx playwright test e2e/360-security-splits.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Time-series chart spec (365-*)

`365-time-series-chart.spec.ts` exercises `TimeSeriesChartComponent` as the German-locale `alledit` user with HPQ and
DIS from `_USA` and Nestlé (`NESN`) from `_Switzerland`. All three are shared securities with deep history from
`V2__testdata.sql`; the watchlists are populated by `090-*` and are only read here. The assertions cover manual and
preset date ranges, checkboxes, volume, line/candlestick/OHLC rendering, and edited SMA, EMA, and RSI periods. They
inspect Plotly trace and layout state plus the indicator request bodies, not the financial values of seeded quotes.

The comparison flow adds DIS and NESN to HPQ, verifies the single-instrument controls and indicators become
unavailable, and switches the three traces between USD and CHF. The drawing flow creates a line, rectangle, and circle,
then covers erase, undo, redo, reload, and confirmed delete-all through the real `userchartshape` REST calls. It deletes
only `alledit`'s HPQ shape row at the start and leaves it absent at the end, so interrupted and completed runs are
repeatable without changing shared securities, quotes, or watchlists. The last scenario opens the SMA definition
dialog from the menu bar instead of the chart's context menu; the menu bar lies outside the OnPush chart, so the dialog
only appears when its visibility notifies the chart.

With the backend and frontend still active, execute only this spec with
`npx playwright test e2e/365-time-series-chart.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Route-resource cancellation (490-*)

`490-route-resources.spec.ts` reads the two retained `alledit` portfolios from `portfolios.json`. It holds the first
cash-account summary, switches the portfolio through the tree, verifies that the first browser request was aborted and
that only the newer portfolio's account rows appear. It creates and changes no records. Run the single spec with
`--project=grafioschtrader-e2e --no-deps` against the verified application test stack.

The second case in `145-historyquote-legacy-notification.spec.ts` rejects one combined live-quote read. It checks that
the service and resource together show exactly one error toast, then reopens the live view and verifies recovery.

## Entity-limit spec (385-*)

`385-create-entity-limits.spec.ts` shares the headered, pipe-delimited
`backend/grafioschtrader-server/src/test/resources/testdata/limit_entity.csv` fixture with
`EntityLimitRoleResourceTest`. Its columns are
`limitType|entityName|relationEntityName|countScope|ownerScope|roleName|limitValue|validUntil|e2e`; enum and role names
are natural keys, nullable key parts and `validUntil` may be empty, and the final routing value is either `i` for the
integration suite or `e2e` for Playwright. The current split is 27 integration rows and six Playwright rows, 33 in
total, mirroring the production `ROLE_LIMITEDIT` limits; both the spec and `EntityLimitRoleResourceTest` assert these
counts. The Playwright share includes the two nested GTNet MAX keys so the browser path covers relation and scope
qualifiers as well as daily keys.

The test database migration seeds only the mandatory role-less `limit_type = 0` MAX defaults. The Suite 25 test
creates the `i` rows through REST; spec 385 deletes only its six matching role/key rows at startup and recreates them
through the entity-limit administration dialog as `admin`. It resolves the role id at runtime and verifies both the
table and the persisted REST payload, so a completed or interrupted run is repeatable against the same
`grafioschtrader_t`. The table check addresses cells by position through the `COL` map in the spec; a column added
to or moved in `EntityLimitTableComponent` must be mirrored there, otherwise the row is not found although the POST
succeeded.

With the backend and frontend still active, execute only this spec with
`npx playwright test e2e/385-create-entity-limits.spec.ts --project=grafioschtrader-e2e --no-deps`.

`390-entity-limit-notification.spec.ts` runs the shared `lib/entity-limit.scenarios.ts` cases against GT;
`lib/037-entity-limit-notification.spec.ts` runs the same cases against the zoneless library host. They cover delayed
table loading, translated filters and clearing them when hidden, the disabled delete action of mandatory defaults,
role choices excluding already configured scopes, create/edit/cancel/delete, delayed reloads, closing during option
loading and the user-scoped dialog opened from user administration. The user-scoped case saves no data.

The persistence case owns only `DAY_CUD|UserAccessToken|||` for `ROLE_LIMITEDIT`, outside spec 385's fixture. It
deletes that exact key/role pair at the start and through the UI at the end; an interrupted run is repeatable.
No mandatory default or user override is changed. Limit and role ids are resolved from the API in each database.

Run the application wrapper with
`npx playwright test e2e/390-entity-limit-notification.spec.ts --project=grafioschtrader-e2e --no-deps`, and the library
wrapper separately with
`npx playwright test e2e/lib/037-entity-limit-notification.spec.ts --config=playwright.lib.config.ts --project=lib-e2e --no-deps`.

`lib/042-user-admin-notification.spec.ts` checks user administration in the zoneless library host: the table after a
held response, the nested limit table of a user with limits and no limit proposal, and two openings each of the
owner-change and the user edit dialog for the `ROLE_LIMITEDIT` user, closed with the X. Its second test holds the own
change requests and expects the table to show every returned row; a fresh `grafiosch_t` returns none. It saves no data.
Run it with
`npx playwright test e2e/lib/042-user-admin-notification.spec.ts --config=playwright.lib.config.ts --project=lib-e2e --no-deps`.

`lib/044-feature-change-relogin.spec.ts` switches `g.gnet.use` off through the REST API, logs in as `admin`, switches
it on, logs out through the menu bar and logs in again **without reloading the page**, so the same
`GlobalparameterService` serves both sessions. The GTNet branch of the main tree must appear after the second login;
it stayed hidden while `clearValues()` kept the feature set of the first. The original value of `g.gnet.use` is
restored in `finally`. Run it with
`npx playwright test e2e/lib/044-feature-change-relogin.spec.ts --config=playwright.lib.config.ts --project=lib-e2e --no-deps`.

`lib/046-collapse-tree-icon.spec.ts` toggles the navigation tree with the first entry of the menu bar and checks that
its icon points the other way. The second test collapses the tree by dragging the gutter, where no event inside the
menu bar marks it for check: the icon follows only because the menu bar republishes the top menu. Clicking the entry
afterwards restores the tree. Run it with
`npx playwright test e2e/lib/046-collapse-tree-icon.spec.ts --config=playwright.lib.config.ts --project=lib-e2e --no-deps`.

## Simulation-opening spec (395-*)

`395-simulation-opening.spec.ts` covers the three ways a simulation environment establishes its opening ledger.
It has no CSV fixture. As `alledit` it creates, through REST, one watchlist and one AlgoTop both named `Opening e2e`,
gives the watchlist a member taken from an existing watchlist, weights the AlgoTop with one asset class at 100% (the
readiness check refuses an environment whose weightings below the strategy do not add up to 100%; an asset class
without a security is allowed and stays uninvested), and then drives the strategy node's _Create simulation
environment_ dialog. The five tests cover copy-portfolio (including switching into the environment and checking that
only the linked watchlist came along), manual cash (asserting the single opening `DEPOSIT` in the created tenant), the
liquidation preview, two environments of one strategy with different immutable dates, and deletion leaving the shared
strategy behind. Everything it created is removed before and after each test, so an interrupted run does not break the
retry.

Full liquidation _creation_ is deliberately not driven here — it needs a historical close for every held instrument,
which is background-loaded — and lives in `SimulationTenantIntegrationTest` instead.

Five things bite in this dialog:

- **The date picker and `p-inputNumber` ignore `fill()`.** Optimus' `DatePicker.onUserInput` returns early without a
  preceding keydown and `InputNumber.onUserInput` never updates the model at all, so both must be typed with
  `pressSequentially` and read back. The date is mandatory, so a `fill()` there hangs the run on a disabled submit
  button; the cash balance is optional, so a `fill()` there fails _silently_ and books a zero opening ledger.
- **Both components carry their id on the host element.** `#simulationStartDate input` and
  `[id^="cashBalance_"] input` are the real controls — `input#simulationStartDate` matches nothing, and `toBeHidden()`
  against it would pass on absence.
- **The picker's display format has a two-digit year** (`dd.mm.y`, so `24.07.26`), like the history-quote specs.
- **The dialog assigns `tenantName` and `initializationMode` through `afterNextRender`**; typing before
  that lands is overwritten, so `openCreateDialog` waits for both values first.
- **Every mode creates on the second submit.** The first one only fetches the preview of the accounts, balances and
  warnings; `submitAndExpectCreation` therefore waits for `/api/tenant/simulation/preview` before submitting again.

Prerequisites: the `ALGO` feature must be enabled for the instance, and 055 must have left portfolios with cash
accounts, because manual mode needs at least one cash-balance field.

With the backend and frontend still active, execute only this spec with
`npx playwright test e2e/395-simulation-opening.spec.ts --project=grafioschtrader-e2e --no-deps`.

## History quote spec (135-*)

`135-historyquote-table.spec.ts` covers the end-of-day price views of `Nestlé AG` (CH0038863350): it
uses the `Switzerland` watchlist created by 090 and adds the instrument through the "Add existing instrument"
search dialog by ISIN, then deletes an interior quote and recreates it with exactly the same
values through the create dialog.

The instrument is not created by the spec — it is **seeded with its price history**. `nv.bat` dumps
the CH/US securities that have a future `active_to_date` and no API-key connector into
`V2__testdata.sql` _together with their `historyquote` rows_, and Nestlé is one of them (~6700
quotes from 2000 onwards). The data is therefore present as soon as Flyway has run.

A security created through the UI from `generated/securities.json` would not work here: saving it
only enqueues a background price import, and there is no guarantee that `BackgroundWorker` has run
it by the time this spec looks at the table — it can be many minutes before the first quote appears,
and from `210` on the full price update competes for the same worker. Earlier revisions of this spec
used `Banco Santander` from the `Spain` watchlist and consequently skipped almost every run.

Nestlé is shared data (`id_tenant_private` NULL, created by the system user), so `alledit` is not
its owner. It may still edit and delete the quotes directly because `ROLE_ALLEDIT` short-circuits
the ownership check in `UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete` and
`AuditHelper.hasRightsForEditingOrDeleteAuditable` — no propose-change flow.

The deleted row is a weekday **older than today and older than the newest stored quote**. Keeping the
newest stored date intact is essential: connector catch-up starts after that date, so deleting the latest
quote lets a background update recreate it before the dialog saves, causing a duplicate-key error.
The backend also rejects today and weekends (`checkDatePastMinus1Day`), and the dialog sets
`maxDate = yesterday`. Assertions target the selected date, since catch-up may append newer rows during the test.
The exact OHLCV values are taken from the table's own REST response, not from the formatted cells,
and typed back key by key — both the Optimus UI date picker and `p-inputNumber` ignore values injected
with `fill()`.

The last test sends a digit and the decimal point within one browser task, which is what a busy browser does to fast
typing, and checks that the point survives (`InputNumberRefreshDirective`). It saves nothing.

Delete-then-recreate makes the spec repeatable. The recreated
row comes back with create type `ADD_MODIFIED_USER` instead of `CONNECTOR_CREATED`, so its icon in
the `T` column changes — harmless for the flow. Because the OHLCV values are written back unchanged,
the shared Nestlé series also stays intact for `180-correlation-matrix.spec.ts`, which uses it. A `finally`
block restores the original OHLCV values through REST if a failed UI flow leaves the target row missing.
Write-response matchers accept error statuses and assert the status/body separately, so a backend rejection
is reported directly instead of appearing as a response timeout.

The instrument is added only when missing, so the spec can be re-run against the same `grafioschtrader_t`
without a reset.

## History quote bulk-tools spec (140-*)

`140-historyquote-bulk-tools.spec.ts` logs in as `admin`, opens the `_Schwellenländer Bond` watchlist populated by
090, and exercises the two bulk tools of `HistoryquoteTableComponent` on the seeded CRE18 bond. It first opens
"Delete imported and/or linear filled", verifies that both displayed dates are the unchanged bounds returned by the
backend, and executes the deletion. The resulting series must contain neither `MANUAL_IMPORTED` nor
`FILLED_CLOSED_LINEAR_TRADING_DAY` rows and must retain exactly the two `ADD_MODIFIED_USER` quotes dated 2024-12-31
and 2025-04-14.

The spec then opens "Linear filling missing EOD" and normally accepts its proposed date. When that date is Saturday or
Sunday, it enters the preceding Friday instead. After filling, the newest quote must be no later than the chosen date
and no more than four calendar days older, allowing for weekends and holidays of CRE18's exchange.

The delete step is the cleanup at the start of every normal rerun. If a previous run stopped after deletion but before
filling, the absence of deletable quote types is accepted and the test resumes with the fill step. This makes the spec
repeatable without resetting `grafioschtrader_t`.

With the backend and frontend still active, execute only this spec with
`npx playwright test e2e/140-historyquote-bulk-tools.spec.ts --project=grafioschtrader-e2e --no-deps`.

## History quote notification spec (145-*)

`145-historyquote-legacy-notification.spec.ts` opens the EOD table of Nestlé from the `Switzerland` watchlist of 135 as
`alledit`. It holds the real quote response, so the rows must appear only after its delivery, and raises the archive
count of the response to check the translated menu entry with that count. It then switches to the archive view, whose
rows are intercepted, opens and closes the apply-split dialog and the edit dialog of an archived row, and returns to the
live view. Nothing is written to the database. Run it with
`npx playwright test e2e/145-historyquote-legacy-notification.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Seasonality notification spec (150-*)

`150-seasonality-notification.spec.ts` opens the seasonality heat map of Nestlé from the `Switzerland` watchlist of 135
as `alledit`. The seasonal returns are intercepted with fixed figures. The first monthly response is held, so the
progress bar and then the 14 columns must follow its delivery; the capability flags of the response disable the
main-currency toggle. Switching to quarterly and back to monthly while the quarterly request is still pending must keep
the monthly table when the quarterly answer arrives late. The view reads through an `httpResource`, so the spec also
covers its error reporting: a rejected request shows one toast and the load-failure text, the closed toast does not
return, and the failed retry shows a new one. Every rejection carries its own text, because the toast outlet hides a
message identical to one still open, and the retry is selected with `selectOption` alone, because
`selectDynamicFormOptionByText` dispatches a second `change` and with it a second request. An `ErrorWithLogout` and an
`ErrorWithLogoutAdmin` answer — the former is what an expired token produces — each show one toast and log out.
Nothing is written to the database. Run it with
`npx playwright test e2e/150-seasonality-notification.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Derived instrument spec (155-*)

`155-create-derived-security.spec.ts` uses the `Derived` watchlist created by 090 for user `alledit` and
adds three **derived instruments** through the watchlist context menu entry "Add new derived security".
A derived instrument has no price connector: its prices are calculated from the base instrument
(formula variable `o`, stored in `security.id_link_securitycurrency`) and, when a pricing formula is
present, from further instruments bound to the variables `p`..`s` in `security_derived_link`. This is
the only spec that covers that dialog, the search-and-assign sub-dialog behind its input buttons, and
those two tables.

Its `DERIVED` entries are in
`backend/grafioschtrader-server/src/test/resources/testdata/security-creations.json`. The generalized fixture groups
security creations by login nickname and watchlist and discriminates the workflows with `creationType`; 160 consumes
the `STANDARD_WITH_PERIODS` entries. It is hand-authored, so it belongs in `testdata/` and **not** in
`testdata/generated/`, which `nv.bat` empties on every run. JSON rather than CSV because the linked instruments and
history-quote periods form nested structures. The three derived instruments mirror the production database:

| name                    | base (`o`)               | formula                | additional                  |
| ----------------------- | ------------------------ | ---------------------- | --------------------------- |
| `Gold 100 Gramm in CHF` | security `Gold Feinunze` | `o * 3.2150746569 * p` | `p` = currency pair USD/CHF |
| `Forex EUR/CHF -> CHF`  | currency pair EUR/CHF    | —                      | —                           |
| `Forex USD/CHF -> CHF`  | currency pair USD/CHF    | —                      | —                           |

Linked instruments are referenced **by name, never by id**. `Gold Feinunze` and the pair `EUR/CHF` are
seeded by `V2__testdata.sql`, but `USD/CHF` is not: `nv.bat` drops every currency pair whose connector
needs an API key, and the production USD/CHF pair uses one. That pair is recreated by
`095-create-currencypair.spec.ts` from `currencypair.csv` and therefore gets a different id — which is
also why this spec has to run after `095`.

Two ordering traps are worth knowing when changing the spec. Assigning a _security_ as base instrument
calls `transferBusinessObjectToForm()` and overwrites name, currency, asset class, stock exchange and
both dates with the base's values; assigning a _currency pair_ sets the currency to its **from**
currency and restricts the asset class dropdown to `CURRENCY_PAIR` as long as no formula is entered.
The base data is therefore filled after the instrument pickers, and always explicitly. Typing the
formula spawns one `additionalInstrumentName_<var>` input button per variable, so the formula has to
precede the additional pickers.

Two automation quirks are handled explicitly. The **first click** on one of the input buttons after the
derived dialog opened is swallowed — the button becomes `document.activeElement` but the `(click)`
handler does not run and no DynamicDialog is created; a DOM probe showed the body unchanged after
click #1 and the `P-DYNAMICDIALOG` appended after click #2, so `pickInstrument` clicks, verifies and
repeats. And `leverageFactor` is **not** filled: `SecurityEditSupport.hideShowSomeFields()` shows that
field only for the asset classes ETF and ISSUER_RISK_PRODUCT, so for these instruments the form
default 1.0 applies — which is what production has. The spec also needs a taller viewport than the
720px default; the search dialog otherwise overflows and its assign button cannot be scrolled into view.

The spec asserts the `POST /api/security` response rather than only the new watchlist row, because a
missing base link or a missing `security_derived_link` entry would otherwise pass unnoticed. Instruments
already present in the watchlist are skipped, so the spec is re-runnable against the same
`grafioschtrader_t` without a reset — necessary because derived instruments are shared data and
`security` has no unique index on the name.

## Fixed-deposit security spec (160-*)

`160-create-fixed-deposit-security.spec.ts` recreates production security `3721`, `Festgeld 2019`, as user `alledit`
in the `Festgeld` watchlist created by 090. The `STANDARD_WITH_PERIODS` fixture entry uses only natural runtime keys:
CHF, asset class `Festgeld`, stock exchange `Private Papers`, active dates 2019-01-03 through 2019-12-30, denomination
100 and distribution frequency `DF_NONE`. The source ID is retained only as provenance and is never used for lookup.

`Private Papers` has `no_market_value=true`, so the ordinary security dialog exposes the manual-price-period tab. The
spec enters the three user-created change points (88 on 2019-04-03, 94 on 2019-04-28 and 99 on 2019-12-18). The backend
derives the initial system period at denomination 100, closes every period on the day before the next change, and
extends the final one to the security's active-to date. The assertions cover the security save, the three persisted
user rows, and all eight start/end date-close points representing the complete four-period result.

The workflow reconciles interrupted runs without deleting shared data. It first accepts an exact name/currency row in
the watchlist; if absent, it searches for an exact existing security and adds that row before falling back to creation.
The edit dialog then replaces all user-created periods with the fixture values and saves the base values again. This
makes both a completed rerun and a security left outside the watchlist converge on the same database state.

## Bankrupt security spec (165-*)

`165-bankrupt-security.spec.ts` marks the seeded Alfa bond `CH0385518086` / CHF (`2.875 Alfa Holding Issuance
(Ireland) 17-22`) through `BankruptSecurityEditComponent`. The field values come from
`backend/grafioschtrader-server/src/test/resources/testdata/bankrupt-security.json` (the `e2e='e'` row, copied from
the production marker: both dates `2023-03-20`, note `Russland Sanktionen`). The bond and its closing prices are
already in `V2__testdata.sql`. A security this spec created itself would have no quote, and the backend rejects a
marker without one.

The spec logs in as `alledit`, opens Base data → Instrument without price data, and deletes an existing marker for
that ISIN before creating it. It cancels an edit, reopens the dialog with the original values and saves changed dates
and notes. Holding the real table reload verifies that the OnPush table shows the changed row after the response
arrives. It then deletes the row and creates it once more with the fixture values, so a run that stopped halfway can
be repeated. The marker is left in place. CRE18 (`CH0398677754`) is not used: `140-historyquote-bulk-tools` owns that
bond.

Two further cases leave the view while its form definition is pending and close the search and edit dialogs while
search options are pending. A late response must neither reopen an abandoned edit dialog nor replace a new draft.
These cases save no data.

Creation types the dates into empty inputs; editing chooses the adjacent date through the calendar overlay. Replacing
an already populated date with keyboard input currently makes the Optimus date mask discard the text, including with
`Eager` change detection. Plain Playwright `fill()` also does not drive that mask correctly.

With the backend on the `e2e` profile (`grafioschtrader_t`) and the frontend dev server already running:

`npx playwright test e2e/165-bankrupt-security.spec.ts --project=grafioschtrader-e2e --no-deps`

## Tax data spec (235-*)

`235-taxdata.spec.ts` covers the tax data administration view (Administrative data -> Tax data) as the
admin user, in three tests that mirror the lifecycle: create the tax country `Switzerland` and the
tax year `2025` and upload both Kursliste files, delete the uploads, the year and the country again,
then recreate everything. The create-country dialog uses a filterable Optimus dropdown (`p-select#countryCode`);
the spec picks Switzerland by its English/German label. Only the admin sees the context menu at all (`AuditHelper.hasAdminRole`)
and every mutating endpoint of `TaxDataResource` calls `checkAdmin()`.

Its fixtures are `backend/grafioschtrader-server/src/test/resources/ictax/kursliste_2025.zip` (~37 MB)
and `kursliste_2025_diff.zip`. They are git-ignored like `local-seed/`, because they are redistributed
ICTax data, so the whole file skips without them — the normal state for contributors and CI. The
upload is the only place in the suite that uses `setInputFiles`; `spring.servlet.multipart.max-file-size`
is 50 MB, which the full Kursliste just fits into. The backend stores each zip under
`gt.taxdata.storage.path` (default `~/.grafioschtrader/taxdata/<country>/<year>/`) and parses the
contained XML completely before filtering by the ISINs held in GT, so the record count depends on the
seeded securities — currently 228 of them for the full file and 2 for the diff.

Every context menu is opened with a plain right-click on the row and **without** selecting it first,
which is how a user reaches it. That is deliberate: `ConfigurableTreeTableComponent.onRowContextMenu`
used to update only the selection without emitting `nodeSelect`, so `TaxDataTreetableComponent` kept
the previously left-clicked node and opened the menu of the wrong tree level, and the menu did not
exist at all before the first left-click. Should either regress, this spec picks the wrong entries
and fails.

Deletion has no confirmation dialog on any of the three levels. The spec deletes a leftover country
including its years and uploads before creating, so it is re-runnable against the same
`grafioschtrader_t` without a reset; the file nodes are removed first so their stored zips go with
them.

The first test also expands the tax year and checks the official exchange rates that the Kursliste
carries beside the securities: the year-end rate of `USD` must read `0.79225` and the denomination of
`JPY` must be `100`, because the tax authority quotes the yen per 100 units. Those rates are imported
in full, independently of the ISIN filter, so their count does not follow the record count of the
upload. The check is repeated after the diff upload, since a differential Kursliste carries no
exchange rates at all and must not remove the ones already imported.

`nodeRow` addresses the name cell through the tree toggler it contains (`td:has(p-treetabletoggler)`)
rather than by column position. The expansion toggle of a tax year is a leading cell, and while it was
being introduced it shifted the name out of the first column and broke every selector of this spec at
once.

## Tax dialog notification (240-_, 280-_)

`240-tax-data-notification.spec.ts` delays the tree, country options, model YAML, schema and event-kind options.
It checks dialog sessions, draft preservation and a real preview using `testdata/tax-model-notification.yaml`:
1% of a CHF 1,000 clean value must display CHF 10. It also exercises transport failure/retry and closes the editor
while a preview is pending, without saving a model. The exchange-rate case needs the optional 2025 Kursliste import
from 235 and cancels an edit without changing the published USD rate; the other cases need no Kursliste files.

`280-tax-dialog-notification.spec.ts` opens tax export and correction dialogs through the dividends report. It
overlays only the report's Swiss-country and available-year metadata, preserving saved tenant settings. The export
case checks canton options, drafts and old dialog responses; no statement is downloaded. The correction case saves
an owned comment through the table and deletes only comments carrying its note prefix at startup and in `finally`.
Existing corrections remain untouched. Run 240 and 280 individually with `--project=grafioschtrader-e2e --no-deps`.

## GTNet exchange-flag spec (370-*)

`370-gtnet-exchange-flags.spec.ts` covers `gtnet-exchange-securities` and `gtnet-exchange-currencypairs`: the
four checkbox columns `gtNetLastpriceRecv`, `gtNetHistoricalRecv`, `gtNetLastpriceSend` and
`gtNetHistoricalSend`, the header toggle strip that flips a whole column, and the batch save through
`POST /api/security/gtnetexchange/batch` resp. `/api/currencypair/gtnetexchange/batch`. The flags are columns of
`securitycurrency`, not rows of a join table, so no GTNet own entry and no peer is needed; the menu is gated
only by `useGtnet()`. It logs in as `admin`, reads no fixture and works with whatever instruments `100` and
`095` left behind.

Two things it has to take care of, and one it must not do:

- **Nothing else resets the flags.** Neither `844` nor `888` touches them, so the spec clears all four on every
  security and currency pair **at the start** of its run and again at the end. Without that a rerun would read
  the previous run's state, and a later spec reading `gtNetLastpriceSend` would see stale data.
- **The cells carry no id.** Both the row cells and the header strip are unlabelled `p-checkbox` elements, so
  they are addressed by column position in the order above. In the securities table the two `*Lastprice*` cells
  of a security whose `activeToDate` has passed are disabled, and the header toggle skips them.
- **It must never run against an operational peer.** Leaving the page after a successful save calls
  `POST /api/security/gtnetexchange/triggersync` from `ngOnDestroy`, which enqueues `GTNET_EXCHANGE_SYNC`. On an
  instance without an own GTNet entry that task finds nothing to do; on an operational peer it would start a real
  exchange.

With the backend and frontend still active, execute only this spec with
`npx playwright test e2e/370-gtnet-exchange-flags.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Connector GTNet permission spec (372-*)

`372-connector-gtnet-send.spec.ts` withdraws the option `gtNetSendAllowed` of the generic connector `fuw` in its edit
dialog. It checks that sending is switched off for the instruments using the connector, that the batch endpoint refuses
to switch it on again, and that the exchange table and the security dialog lock both send options. It needs the
connector of `200` and a seeded security using `fuw` for history and last price, sets its starting state itself and
restores the permission and the flags at the end.

## Connector offer spec (374-*)

`374-generic-connector-gtnet-offer.spec.ts` offers the definition of the generic connector `fuw` over GTNet, withdraws
it, and checks that a change by a user who is not an administrator ends the offer. It needs the connector of `200` with
an endpoint that has delivered data, and `g.use.gnet=true`, but no peer. Background price updates decide which
endpoints have delivered data, so the spec fixes the list of unused endpoints in the preview. It sets its starting
state itself and restores it at the end.

## GTNet security-import spec (375-*)

`375-gtnet-security-import.spec.ts` covers the tenant-private import staging area: the
`gtnet-security-import-edit-head` dialog (`input#name`, `textarea#note`), the inline row editor of the position
table, and its CSV upload. Like `370` it needs neither an own GTNet entry nor a peer.

The head is a non-modal `dynamic-form` whose CRUD entries sit in the context menu of the surrounding
`.data-container`, and the positions are an `editable-table` with **per-row** persistence — the pencil opens a
row, the check posts it to `/api/gtnetsecurityimppos`. A row without an ISIN _and_ without a ticker symbol is
refused by `onRowEditSave` before any request goes out. The CSV upload reuses the shared `upload-file-dialog`,
so the file input is `input[type=file]#fileToUpload` and its submit button is labelled `UPLOAD`, not `SAVE`.
The inline controls expose their column through `data-field`; after a new row is saved, the component replaces the
temporary-keyed row with the server response so Optimus does not reuse its editor bindings for the next append.
The editor schedules focus and text selection after rendering the controls. Wait for the ISIN input to be focused
before filling the row; visibility alone allows that callback to steal focus during the ticker fill. The spec checks
all three saved values (ISIN, ticker and currency) through the API.

Two further tests cover the gaps an import leaves at a linked security: an administrator opens the offers of the
missing connector from the gap, another user sees the gap without this menu item. Only an import with a peer stores
gaps, so the spec adds the linked security and its gaps to the answer with the positions, and it answers the request
for the offers itself.

Volumes stay far inside the limits seeded in `V4__seed_entity_limits.sql` (200 `GTNetSecurityImpHead` per
tenant, 200 `GTNetSecurityImpPos` per head). The spec owns exactly one import set, addressed by its name, and
deletes it with its positions both before the first test and after the last, so an interrupted run is
repeatable against the same `grafioschtrader_t`.

With the backend and frontend still active, execute only this spec with
`npx playwright test e2e/375-gtnet-security-import.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Propose data-change spec (380-*)

`380-propose-data-change.spec.ts` covers the complete approval workflow for shared entities. Its hand-authored
`backend/grafioschtrader-server/src/test/resources/testdata/propose_data_change.json` fixture identifies users,
watchlists, entities and referenced rule sets only by natural keys and carries the baseline and proposed values of
every changed field. The shape is deliberately an array so proposal scenarios share the same loader and three-stage
workflow while entity-specific drivers open and verify the correct editor.

The current scenario uses Repsol (`ES0173516115` / EUR) in `limit1`'s `Hauptliste`, which is created and populated by
the earlier watchlist and security specs. `limit1` changes the intraday connector from Finanzen Net to Yahoo USA
Finance and proposes `REP.MC`; `alledit`, the creator of that shared security, accepts the request; then `limit1`
checks the accepted state and response note in "Your data change requests". The spec verifies the proposal fields and
the persisted Security through REST in addition to driving all three user actions through the UI.

The second scenario uses the JUnit-created Vienna Stock Exchange (`XVIE`) and its `Wiener Boerse (XVIE)` trading
calendar rule set. The backend fixture deliberately creates XVIE with a random user, so the spec resolves the owner at
runtime and selects whichever of `limit1` and `limit2` is not the owner to propose assigning the previously empty
rule-set field; `alledit` accepts it, and the selected proposer checks the accepted request. The rule-set database id
is resolved from the select options at runtime and is never stored in the fixture. The spec explicitly waits for the
proposal note and button before editing, so an ownership regression fails as a proposal-mode precondition instead of
timing out on a hidden textarea.
Opening the stock-exchange view expands the base-data root through its toggler only when necessary. Selecting that
root opens the proposal view, so a double-click would introduce a competing navigation. The helper waits for the
exchange child URL before looking for rows. The bootstrap navigation test separately checks rapid tree selections
and preservation of explicit tab URLs.

At startup each scenario deletes only its matching leftover proposal and restores its entity as `alledit`; for XVIE,
both possible proposer accounts are cleaned before selecting the non-owner. It also removes only non-running
connector-refresh tasks for the Security or rule-set calendar rebuild tasks for XVIE as `admin`; restoring XVIE
through the Stockexchange REST endpoint removes any derived rule calendar rows. Consequently both manually entered
accepted requests and an interrupted prior run are safe to retry without resetting `grafioschtrader_t`. After the
last assertion, the spec deletes its accepted request, restores the entity baseline, and removes its queued refresh
task, with REST assertions confirming each cleanup. XVIE and `Wiener Boerse` are seeded by the numbered backend suite,
so spec 380 must remain after that prerequisite.

With the backend and frontend still active, execute only this spec with
`npx playwright test e2e/380-propose-data-change.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Import-template proposal spec (382-*)

`382-import-template-proposal.spec.ts` checks that the rights on an import template follow from its template group.
`limit2` proposes a template for the group `E2E template rights` of `limit1`, sees the message that nothing exists yet
and no new row; `limit1` reviews and accepts it; `limit2` finds the request accepted. The spec needs only the registered
users. It empties the group at the start and keeps it, because a user with limits may create few groups per day.

Run with `npx playwright test e2e/382-import-template-proposal.spec.ts --project=grafioschtrader-e2e --no-deps`.

## Reusable library suite

Start the services in separate terminals:

```bash
# backend/ — the standalone Grafiosch server on port 8081
mvn -pl grafiosch-test-integration spring-boot:run -Dspring-boot.run.profiles=e2e

# backend/ — register the users.json users tagged e2e='i' (the browser suite logs in as them)
mvn test -pl grafiosch-test-integration -Dtest=ResourceTestSuite

# frontend/ — the standalone Grafiosch frontend on port 4201
npm run start:grafiosch

# frontend/ (after MailHog/Mailpit is listening on SMTP 1025 and HTTP 8025)
npm run e2e:lib
```

The suite fails before opening a browser unless `/api/integration-info` reports profile `e2e` and database
`grafiosch_t`. Override endpoints with `LIB_E2E_BACKEND_URL`, `LIB_E2E_FRONTEND_URL`, and `LIB_E2E_MAIL_API_URL`.

Keep application workflows such as portfolio management and sharing in the default suite, even when a workflow also
asserts that an email was sent. Put a test in `e2e/lib/` only when it can run using the standalone backend and host.

`e2e/lib/034-editable-table-notification.spec.ts` adds an unsaved forwarding row through the table's context menu,
checks that its populated select receives focus, cancels the row and repeats. It verifies the table's own row
state and the two-way data binding without writing a forwarding setting. Run it individually with
`npx playwright test e2e/lib/034-editable-table-notification.spec.ts --config=playwright.lib.config.ts --project=lib-e2e --no-deps`.

### The library owns the helpers

`e2e/lib/helpers.ts` holds the flows both suites share — the user JSON reader, the generic pipe-CSV parser, the
credential files, `login` / `loginAs` / `loginAsFixtureUser`, the MailHog decoding and the whole browser registration
including the token from the verification mail. `e2e/helpers.ts` is a thin wrapper that only configures the three
things that differ (which
`users.json`, which `.auth` directory, which post-login URL) and re-exports the shared helpers.

**The dependency only points that way.** `e2e/lib` must never import from `e2e/`, otherwise it cannot move with
`src/app/lib` when the library is extracted. The one screen the library cannot supply is the tenant page — `TenantBase`
is extended per application — so `registerAndSetupTenant` takes it as a callback, filled by `setupGtTenant` here and by
`setupGrafioschTenant` in `e2e/lib/auth.setup.ts`.

### GTNet specs of the library suite (040-_, 045-_, 060-_, 065-_, 070-*)

The complete library GTNet UI is routed by `grafiosch-host`, and since the M2M endpoint and the GTNet
data export moved into `grafiosch-server-base` the standalone backend serves all of it. Five specs drive
the forms that need no second instance; the two-sided approval flows and the two forms whose row only a
handshake or a data-request accept can create (`gnet-config-edit`, `gnet-config-entity-edit`) belong to
the two-peer suite.

**`050` and `055` are deliberately unused.** They were meant for `gnet-config-edit` and
`gnet-config-entity-edit`, and neither form can be opened on a single instance. A `g_net_config` row is
written only by a handshake — `FirstHandshakeRequestHandler`, and the two handshake-accept branches of
`GNetJpaRepositoryImpl` — and the setup table disables that menu entry with
`disabled: !selectedEntity?.gnetConfig`. A `g_net_config_entity` row is written only by a data-request
accept — `AbstractDataRequestHandler` and `updateEntityForReceive` — and the nested entity table renders
only when `hasConfigEntity(row)`. Both forms therefore belong to the two-peer suite, where a real
handshake and a real data-request accept produce the rows they edit. The two numbers are **not reserved**:
a future library spec may take them.

| Spec                       | Form under test                                                                                      |
| -------------------------- | ---------------------------------------------------------------------------------------------------- |
| `040-gtnet-own-entry`      | `gnet-edit`, own entry: the base settings and the batch table over the registered exchange kinds     |
| `045-gtnet-remote-entry`   | `gnet-edit`, remote entry (only `domainRemoteName`), and the edit/delete rights of the two row kinds |
| `060-gtnet-message-answer` | `gnet-message-answer-edit`, including a condition composed through the variable picker               |
| `065-gtnet-export-import`  | `GT_NET_EXPORT` / `GT_NET_IMPORT` of the setup table's _View_ menu, as a round trip                  |
| `070-gtnet-teardown`       | deletes the peers and auto-answer rules of the four above; the own entry is preserved                |

**`GTNET_OWN_URL` is mandatory.** An own entry is recognised as this instance only when its URL answers the
challenge of `GNetInstanceIdentity`, which the instance sends to that very URL; otherwise
`g.gnet.my.entry.id` is never written. The very first `g_net` insert additionally probes the URL through
`BaseDataClient.getActuatorInfo`, so the host has to hairpin to its own address. `scripts/e2e-test.mjs` resolves the first private IPv4 that accepts a TCP connection on the backend
port and exports the variable; the specs throw when it is missing. **The local firewall has to allow the host
to connect to its own LAN address on port 8081.**

Two consequences of that address being permanent:

- `040` creates the own entry on the first run and _edits_ it afterwards, so the suite is rerunnable without a
  database reset. But `domainRemoteName` is `@PropertyOnlyCreation` and disabled on update: if the host's
  address changes, the entry can be repaired through neither the UI nor REST and `040` fails saying so. The
  escalation is dropping and recreating `grafiosch_t` — the only reset that also clears `g.gnet.my.entry.id`.
- `070` never deletes the own entry; `deleteGNet` refuses it with `g.gtnet.cannot.delete.own.entry`.

`045` registers its peer as `http://192.0.2.10:8082` — RFC 5737 TEST-NET-1, which can never be a local
interface, so the identity cannot be stolen by it. No reachability probe fires for it, because
`saveOnlyAttributes` only probes while `gnetJpaRepository.count() == 0`.

All five log in as `admin`, which is tagged `e2e: "i"` and therefore created by the backend `ResourceTestSuite`
— run that against `grafiosch_t` first, as `e2eTest --lib` does. `020-nickname-lang-edit` switches that user to
`de-CH`, so a full run renders German and a lone spec against a fresh database renders English; every text
selector matches both plus the raw NLS key.

Also note that the exchange kinds the batch table of `040` shows come from `IntegrationExchangeKindType` in
`grafiosch-test-integration`, not from Grafioschtrader: registering exchange kinds is an application
obligation, and a host with an empty `ExchangeKindTypeRegistry` renders no batch table at all.

To run one of them by hand against the already-running library stack:

```bash
# frontend/ — resolve the address once, then run the single spec
node ../scripts/gtnet-peer-address.mjs 8081
GTNET_OWN_URL=http://<that address> npx playwright test e2e/lib/040-gtnet-own-entry.spec.ts --config=playwright.lib.config.ts --no-deps
```

Recovery after a failure: delete only the rows that spec owns — `DELETE /api/gtnet/<id>` for a peer,
`DELETE /api/gtnetmessageanswer/<id>` for a rule — and rerun. Drop `grafiosch_t` only when the own entry ended
up with the wrong `domainRemoteName`.

### Two-peer GTNet suite (075-099)

`e2eTest.cmd --gtnet-lib` / `./e2eTest.sh --gtnet-lib` owns an isolated topology: library backends on
8081 and 8082, databases `grafiosch_t` and `grafiosch_t1`, and standalone frontends on 4201 and 4202. `--gtnet`
runs this suite and then the application-peer suite below, one after the other because both claim port 8082.
Neither runs the default or the single-peer library suite, and `--all` retains its existing main-plus-library
meaning. Both automatic workers and all GTNet crons are disabled during deterministic phases. After those
phases, peer B is restarted once with `g.background.worker.enabled=true` for `099-worker-pickup`.

The global setup registers `admin`, `alledit` and `limited` independently through each peer's public UI,
verifies each mail through MailHog/Mailpit, creates each tenant, and assigns the intended roles through user
administration. The specs then use separate browser contexts and login sessions:

| Spec                        | Coverage                                                                    |
| --------------------------- | --------------------------------------------------------------------------- |
| `075-peer-bootstrap`        | own and reciprocal peer entries on both databases                           |
| `080-handshake-rejection`   | explicit first-handshake rejection                                          |
| `085-handshake-token`       | accepted handshake, bidirectional authorization, public token secrecy       |
| `086-data-request-approval` | two-sided data-request approval from the message tree of the answering peer |
| `087-config-ui`             | handshake-created `GNetConfig.connectionTimeout`                            |
| `089-config-entity-ui`      | backend-provided kind names and data-request-created config entity          |
| `090-admin-message-ui`      | multi-target, admin-only message send                                       |
| `095-exchange-log-ui`       | registry-driven tabs and exchange-log table                                 |
| `099-worker-pickup`         | queued task pickup after the single worker-enabled restart                  |

For a focused rerun, keep all four services running with the profiles and databases above, export
`GTNET_PEER_A_OWN_URL` and `GTNET_PEER_B_OWN_URL` using `scripts/gtnet-peer-address.mjs`, and set
`GTNET_SKIP_BOOTSTRAP=true` when the users already exist. For example:

```bash
GTNET_PEER_A_FRONTEND_URL=http://localhost:4201 \
GTNET_PEER_B_FRONTEND_URL=http://localhost:4202 \
GTNET_PEER_A_BACKEND_URL=http://localhost:8081 \
GTNET_PEER_B_BACKEND_URL=http://localhost:8082 \
GTNET_PEER_A_OWN_URL=http://<address>:8081 \
GTNET_PEER_B_OWN_URL=http://<address>:8082 \
GTNET_SKIP_BOOTSTRAP=true \
npx playwright test e2e/gtnet/087-config-ui.spec.ts --config=playwright.gtnet.config.ts
```

The client-only JUnit suite runs against those same processes and starts no Spring context:

```bash
# backend/
mvn test -pl grafiosch-test-integration -Dtest=GNetLibraryPeerTestSuite
```

Every focused test must reconcile only the remote rows, answer or delete pending request-response messages,
and preserve the own entry. Recreate both databases when an own address is wrong or the graph can no longer be
untangled.

### Two-peer GTNet application suite (070-080)

`e2eTest.cmd --gtnet-app` / `./e2eTest.sh --gtnet-app` owns the second isolated topology: Grafioschtrader
backends on 8080 and 8082, databases `grafioschtrader_t` and `grafioschtrader_t1`, and frontends on 4200 and 4202. It exists for the payload codes 60-95, which reach the registries only after `GTStartUp` has run, so a
library peer cannot carry them.

Both peers start with `spring-boot:test-run` and the profile chain `e2e,e2e-gtnet` - peer B adds `e2e-peer`.
`application-e2e-gtnet.properties` is what makes them deterministic: it disables the AJP connector, without
which a second application JVM cannot bind 9090 at all, switches off the background worker, and pins every
price, calendar and GTNet cron to `-`. The one-time database grant is
`GRANT ALL PRIVILEGES ON grafioschtrader_t1.* TO 'grafioschtrader_t1'@'localhost';`.

| Spec                           | Coverage                                                           |
| ------------------------------ | ------------------------------------------------------------------ |
| `070-peer-bootstrap`           | own and reciprocal entries plus the handshake on both databases    |
| `075-exchange-kind-approval`   | exchange-kind approval and the `GTNET_EXCHANGE_SYNC` row it queues |
| `080-generic-connector-offers` | peer B offers a generic connector, peer A takes it over            |

Almost all payload coverage is JUnit rather than browser, because two full application peers are expensive:

```bash
# backend/
mvn test -pl grafioschtrader-server -Dtest=GTNetApplicationPeerTestSuite
```

That suite is client-only as well and drives the programmatic codes through a synthetic peer, which is the
only way to reach them: `getAvailableMessageCodes()` offers core codes only, so no payload code is sendable
from the message dialog, and the frontend message-code enum stops at 93, so 85/86 and 94/95 have no UI
representation at all. Its instruments come from
`backend/grafioschtrader-server/src/test/resources/testdata/gtnet_peer_instruments.json`, addressed by ISIN
plus currency because the ids differ between the two databases.

For a focused rerun, keep all four services running and export the same peer variables as above, with the
application ports:

```bash
GTNET_PEER_A_FRONTEND_URL=http://localhost:4200 \
GTNET_PEER_B_FRONTEND_URL=http://localhost:4202 \
GTNET_PEER_A_BACKEND_URL=http://localhost:8080 \
GTNET_PEER_B_BACKEND_URL=http://localhost:8082 \
GTNET_PEER_A_OWN_URL=http://<address>:8080 \
GTNET_PEER_B_OWN_URL=http://<address>:8082 \
GTNET_SKIP_BOOTSTRAP=true \
npx playwright test e2e/gtnet-app/075-exchange-kind-approval.spec.ts --config=playwright.gtnet-app.config.ts
```

### Task monitor and table/form notification (lib/035-_, lib/036-_ and 215-*)

`035-task-monitor-notification.spec.ts` uses the batch processing monitor of `grafiosch-host` as `admin` to check the
change notification of the library building blocks: a column toggled in the column visibility dialog disappears and
reappears while the dialog is still open, the active border moves when the main tree is clicked, and the task create
dialog shows its required messages and enables submit only for a valid form. It saves nothing; the column choice it
toggles is restored before the test ends and repaired at the start. Library tasks carry no entity configuration, so
the create dialog shows only the task and the start time, which is prefilled. When selecting a replacement start time,
the test picks an enabled day in the next month; a fixed mid-month date can exceed the allowed 32-day window at the start
of the current month. The monitor table has no selector of its
own (a routed component), the admin's locale may be German after `020-nickname-lang-edit`, and a sort badge follows
the header text. Run with
`npx playwright test --config=playwright.lib.config.ts e2e/lib/035-task-monitor-notification.spec.ts --project=lib-e2e --no-deps`.

`215-task-monitor-notification.spec.ts` and `lib/036-task-monitor-queues.spec.ts` run the shared scenarios in
`lib/task-monitor.scenarios.ts` in Grafioschtrader and the zoneless library host. They delay constraints and row responses,
switch queues before responses arrive, follow browser back/forward navigation, and leave/reopen the monitor while
requests are pending. They also check the persisted task filter, an empty intersection between queue and filter (which
must issue no unfiltered request), repeated create/copy dialogs, optional/required entities, numeric IDs, task-scoped ID
options, create/delete reloads, failed-task details and protected actions for system/running tasks. Grafioschtrader also
checks cancellation of the additional security-tooltip request when the queue changes.

Each test starts with a fresh page-local fixture intercepting all task endpoints, including writes, plus the security
tooltip endpoint. These tests exercise browser behavior without enqueuing, interrupting or deleting real jobs; they do
not test backend persistence or job execution. The original `lib/035` continues to use the real test services and saves
no job. Run the new specs with `--no-deps`, using `--project=grafioschtrader-e2e` for `215`, or
`--config=playwright.lib.config.ts --project=lib-e2e` for `lib/036`.

### Password recovery and credential-session replacement

`lib/025-password-reset.spec.ts` creates only the `reset-e2e` account from the library users fixture. It reconciles
that account and removes only its earlier MailHog messages at the start, recovers the password through a real email,
checks fragment removal and password confirmation, and verifies the password dialog's replacement JWT without a new
sign-in. Its `finally` block deletes its own account and tenant. The `e-reset` fixture tag keeps this account out of
the ordinary registration setup. Run it with `--config=playwright.lib.config.ts --project=lib-e2e --no-deps`.
`005-password-reset.spec.ts` checks the public recovery route in the GT host and writes no data. `lib/030-password-edit`
expects the changed-password session to stay signed in and checks the replacement token before probing the new password.

### Second factor (TOTP) and passkeys

`lib/026-totp-sign-in.spec.ts` owns the `totp-e2e` account (fixture tag `e-totp`, kept out of the registration setup).
It enables an authenticator app through Settings → Sign-in security, computes the codes itself from the secret of the
setup answer (RFC 6238 in the spec, no library), and checks the code prompt of the login page, a refused code, a code
of the app, a recovery code typed in lower case, the notice mail about the codes left and the disabling. Enrolment
spends the code of the previous time step, so the current step stays free for the sign-in without waiting; the spec
waits only when fewer than twelve seconds of the step are left. The account is deleted at the start and in `finally`.
A run that stopped with the factor enabled leaves an account no password alone can enter: the cleanup then signs in
as the fixture `admin` and removes the factor through `DELETE /api/useradmin/{id}/secondfactor` before deleting the
account. Run it with `--config=playwright.lib.config.ts --project=lib-e2e --no-deps`.

`lib/027-passkey-sign-in.spec.ts` owns the `passkey-e2e` account (fixture tag `e-passkey`). It sets
`g.public.base.url` to `http://localhost:8081` as the fixture `admin`, so the relying party id is `localhost`; the page
origin `http://localhost:4201` is accepted through `g.webauthn.additional.origins` in the library host's
`application.properties`. A virtual authenticator of the Chrome DevTools protocol (`WebAuthn.addVirtualAuthenticator`,
ctap2, internal, resident key, user verification) creates and signs the credential. The spec registers a passkey in the
sign-in security dialog, signs in from the login page without e-mail address, checks the return to the address stored in
`returnAfterLogin` - the session entry the OAuth authorize page of GT writes - and deletes the passkey. The account is
deleted at the start and in `finally`, where the previous public address is restored as well.

`030-sign-in-security-dialog.spec.ts` opens the dialog from the settings menu of the GT host, checks the passkey section
(table, or the hint while `grafioschtrader_t` has no usable public address) and the TOTP section, enters the proof
step, cancels, closes it with the X and opens it again. It writes no data. The dialogs of this application do not close on
Escape, so both specs use the close button.

Under the `e2e` profile Flyway validates checksums. When a test migration that `grafioschtrader_t` already recorded
receives another fence, apply the fence by hand and update the version's `checksum` in `flyway_schema_history` to the
value Flyway reports as "Resolved locally"; the `test` profile and the library host do not validate.

### Users of the library suite

Same `e2e` property convention as this suite, against
`backend/grafiosch-test-integration/src/test/resources/testdata/users.json`: objects tagged `i` are registered at REST
level by the backend `ResourceTestSuite`, objects tagged `e` through the browser by `e2e/lib/auth.setup.ts`. Nothing seeds
users with JDBC any more, so **the backend suite has to run before the browser suite** — `e2eTest.cmd --lib` does that
for you. Specs address users by nickname, never by id.

The numbering convention above applies here as well. `010-mail.spec.ts` covers reusable mail, `020-nickname-lang-edit`
updates the profile targets stored in `users.json`, `025-password-reset` covers mailbox recovery and session renewal,
`026-totp-sign-in` covers the authenticator-app second factor, `027-passkey-sign-in` passkeys, `030-password-edit`
changes the configured user's password, and
`035-task-monitor-notification` checks the change notification of tables and forms.

The setup is **re-runnable**: a user that can already sign in is left alone, and one without a tenant only gets the
tenant step, so the suite can be executed repeatedly against a populated `grafiosch_t`. Note that the login probe it
uses must send `timezoneOffset` — `StatelessLoginFilter` answers 403 without it, which looks exactly like a wrong
password.

`playwright.lib.config.ts` raises the viewport to 1280x1024. The library's dialogs are `position: fixed`, so a control
below the fold can never be scrolled into view and every click on it fails as "element is not stable" — in Playwright's
720px default the send button of the mail dialog sits at y=751.

## Strategy activation specs (410-_, 415-_, 425-*)

The three specs share one shape and differ only in the rule set they activate. Each of them logs in as `alledit`,
creates one watchlist and one AlgoTop under its own name, borrows an existing instrument by ISIN from another
watchlist of the tenant, generates the hierarchy with `/api/algotop/createfromwatchlist`, writes a strategy
configuration on its security node through `/api/algostrategy` and then tries to activate
deliberately defective variations of it. None of them books a trade, creates an instrument or sends a message, and
each deletes its own two objects at the start of the run as well as at the end, so an interrupted run does not break
the retry. The configuration is written through REST rather than through the YAML editor because a rejected
activation has to be observed as an HTTP status rather than as a toast - the editor path is covered once, in 425.
The dip strategy is valid only at security level; attaching it to the AlgoTop would fail hierarchy validation before
any of the configuration checks under test.

| Spec                                  | Rule set                                             | Owner name         | Fixture                                 |
| ------------------------------------- | ---------------------------------------------------- | ------------------ | --------------------------------------- |
| `410-dip-strategy-activation.spec.ts` | Buy after a dip, one take-profit, one hard stop      | `Dip strategy e2e` | `testdata/mean-reversion-strategy.json` |
| `415-scale-out-plan.spec.ts`          | Exit in tranches, the last one closing the remainder | `Scale-out e2e`    | `testdata/scale-out-strategy.json`      |
| `425-average-down.spec.ts`            | Answer a falling price by buying more, bounded       | `Average-down e2e` | `testdata/average-down-strategy.json`   |

The rule they all probe is the same: a strategy may only become `activatable` when the engine can execute every part
of it, while a draft (`activatable: false`) may describe anything. 410 refuses two enabled downside variants, an
intraday timeframe and an unknown configuration key, and additionally checks that the buy dialog offers the active
strategy as an assignment. 415 refuses a duplicate tranche identifier, a remainder tranche that is not the last one,
a tranche with neither fraction nor remainder, fractions of the initial position adding beyond the whole position, an
enabled plan without tranches or without a sizing basis, and both mismatches between trigger type and indicator
rules - and it accepts the same overflowing fractions once the basis is `current_position`. 425 refuses custom
addition steps, disabled cost reconciliation, zero maximum additions, a zero step, two enabled downside variants and
an indicator step without indicator confirmation.

425 additionally covers the YAML editor, which has two traps: Monaco's value cannot be typed or filled, so the text
is set on the model through Monaco's own API and the **last** model in the list is the one the open dialog owns; and
the editor renders YAML while the backend stores JSON, so the edited object is dumped with `js-yaml` on the way in.
The tree node is addressed with `.last()` because the owner name belongs to both the watchlist and the AlgoTop, and
the hierarchy branch carrying the strategy rows is the second occurrence.

The fixture files are shared with the backend decision and module tests. They hold configuration only, no database
identity.

Prerequisites: the `ALGO` feature must be enabled for the instance, and a watchlist holding at least one instrument
with an ISIN must exist - 090 together with 100 provide it.

For isolated services, set `E2E_BACKEND_URL` and `E2E_FRONTEND_URL`; both default to the usual 8080/4200 pair, and
the backend must report `grafioschtrader_t`. With the backend and frontend still active, execute only the affected
spec with `npx playwright test e2e/<spec> --project=grafioschtrader-e2e --no-deps`.

## Historical replay spec (430-*)

`430-historical-replay.spec.ts` drives the replay of a simulation environment from that environment's tree node. As
`alledit` it creates, through REST, one watchlist and one AlgoTop both named `Replay e2e` plus a simulation
environment `Replay e2e run`, opened with **manual cash** on purpose. The AlgoTop carries one asset class at 100% and
no security, which satisfies the readiness check and keeps the environment uninvested: a cash-only ledger is the one case whose
replayed result is known without a single price, so the run must complete with no trades, no drawdown and no Sharpe
ratio. What a replay does with prices belongs to 410-425 and to the pure backend tests; this spec covers the workflow

- the "Start replay…" menu entry of the environment node, confirmation before the start dialog at both the tree and
  replay-panel entries, cancellation without submitting a run, the start dialog that only collects the inputs, the
  background job, the replay panel the tree navigates to once the run is accepted (status and the two optional
  estimates in its "Run" card), the conventions the run records (`NEXT_CLOSE_FILL`, `NO_TRANSACTION_COST`) and the
  `RUN_START` / `RUN_END` audit trail. The tests also check that repeating a
  replay replaces the previous result instead of appending to it, and that an end date on or before the opening date is
  refused.

The completed replay also opens its frozen-settings tab with the real response held. Its two hierarchy rows and
used weights must appear after release without another click. The hierarchy uses `gridcell` roles, and numeric cell
text includes interpolation whitespace; use a whitespace-tolerant numeric assertion.

Four things bite here:

- **The replay panel appends its context menu to the body**, outside any `p-contextmenu` element, so
  `openStartMenu` looks the entry up in the visible `[role="menu"]` instead of using `openTreeContextMenu`.
- **The replay is started from the main tenant, never from inside a switched-in simulation.** The backend books the
  fills as the owner of the environment, so the menu entry is deliberately absent while a simulation is entered.
- **The end date must be typed with `pressSequentially` in the de-CH short form** and read back - the same picker
  trap as in 395.
- **The run is asynchronous**, and it finishes in well under a second over two weeks of trading days. Its status is
  therefore polled through the REST endpoint; an assertion on a rendered "running" state would lose the race.

Everything it created is removed before and after each test. Prerequisites: the `ALGO` feature must be enabled, and
055 must have left a portfolio with a cash account, because the opening balance needs one.

With the backend and frontend still active, execute only this spec with
`npx playwright test e2e/430-historical-replay.spec.ts --project=grafioschtrader-e2e --no-deps`.

## YAML validation (420-*)

`420-yaml-validation.spec.ts` uses the `alledit` fixture login, creates its own plan and inactive connector, and checks invalid REST writes, editor diagnostics and previews without saves. It cleans only its named records at the start and end. Run against verified test services with `--project=grafioschtrader-e2e --no-deps`; no other data-producing specs are required beyond the registered user and tenant.

## Shared additional fields (355-*)

`355-udf-sharing.spec.ts` covers both general and instrument fields. An owner shares a manual field or a template field, another user
adopts it through the shared-fields tab, and the owner deletes it. Template adoption also checks the read-only rule
details. The subscriber sees the orphaned field and claims
ownership. The two tabs are clicked, and each table is addressed by its component selector. Only this spec's fields
and subscriptions are deleted, both before the scenario and in teardown, so it can be repeated against an existing
`grafioschtrader_t`. Run only this spec with `npx playwright test e2e/355-udf-sharing.spec.ts --project=grafioschtrader-e2e --no-deps`.
