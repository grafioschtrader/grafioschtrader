# Instance Extensions that Survive Updates — Concept

**Code baseline:** backend 0.41.0, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`.

## 1. Question and Scope

An instance is installed and updated with the means Grafioschtrader ships: `docker/update.sh` or `gtupdate.sh`. Its
operator wants something the product does not contain, typically **a special report for one customer**. How do the
additional backend and frontend parts get into this instance, and how do they stay there through every update?

Requirements:

1. An update never deletes, overwrites or asks about an extension.
2. The update procedure stays the same: no fork, no merge, no build of a private Grafioschtrader.
3. A new release that no longer fits an extension disables that extension. Grafioschtrader itself starts and runs.
4. A plain report needs neither Java nor Angular.
5. Extension data belongs to the tenant: it is backed up, exported and deleted with it.

Outside the scope: a marketplace, installing extensions through the browser, loading or unloading at run time, changing
existing screens, and the mobile application `gt-mobile`. Price connectors, import templates and user-defined fields
have their own extension mechanisms.

## 2. What an Update Does Today

| | Docker | Classic installation |
|---|---|---|
| Command | `docker/update.sh` | `gtupdate.sh` |
| Backend | pulls `grafioschtrader-backend`, a finished image | `git reset --hard origin/master`, then Maven build on the host |
| Frontend | pulls `grafioschtrader-web`, a finished image | `rm -fr frontend`, then `ng build` on the host; below 3700 MB RAM `gtupfrontend.sh` downloads the prebuilt `latest.tar.gz` |
| Replaced | both images and unedited deployment files | the checkout, `~/grafioschtrader*.jar`, the files below `docroot/basehref` |
| Kept | `.env`, `config/`, volumes, files unknown to the release | `application-production.properties`, everything else in the home directory |
| Lost | changes inside a container | changes in the checkout, additional files in the frontend directory, keys in `application.properties` that the template does not contain (`merger.sh`) |

Two consequences decide the design:

- **Nothing may depend on a build during the update.** Docker hosts and small classic hosts receive a finished
  frontend. Angular code that has to be compiled into the application cannot reach them.
- **An extension must live beside the product** and be picked up when the backend starts.

## 3. Solution

An extension is a directory. The backend reads all extension directories at startup and serves both their data and
their user interface under `/api/ext/<id>/`. This path is already routed to the backend by the Caddy, nginx and Apache
configurations, so no web server is touched.

```text
extensions/                        Docker: docker/extensions   classic: ~/gt-extensions
└── customer-reports/              directory name = extension id
    ├── extension.yaml             id, version, labels, roles, compatibility
    ├── extension.properties       optional settings of this extension
    ├── reports/*.yaml             level 1: SQL reports
    ├── lib/extension.jar          level 2: Java
    ├── db/V1__*.sql               level 2: own tables
    └── web/index.js               level 3: own user interface
```

| Level | Written in | Typical use | User interface |
|---|---|---|---|
| 1 Report file | YAML and SQL | lists and sums from stored data | generic report view |
| 2 Java extension | Java | calculated values, own tables, external systems, endpoints | generic report view |
| 3 Web component | JavaScript/TypeScript, any framework | input screens, special visualisation | own |

The levels combine freely. The generic report view is part of Grafioschtrader and draws parameters, tables and charts
from a description the backend sends. A customer report therefore needs **no frontend component of its own**.

### 3.1 Decisions

| # | Decision | Reason |
|---|---|---|
| 1 | Extensions are loaded once at startup from a directory outside image and checkout | the only form that works for both update paths |
| 2 | Every Java extension gets its own class loader and its own Spring child context | a failing extension cannot stop the start of Grafioschtrader |
| 3 | The report description is the main interface, own user interface the exception | the most frequent request is covered without a frontend build |
| 4 | Extensions are trusted operator code | installation needs file access to the server; there is no sandbox and none is claimed |
| 5 | Extension tables live in the Grafioschtrader schema with a cascading foreign key to `tenant` or `user` | backup and deletion work without a protocol of their own |
| 6 | The infrastructure belongs to the library (`grafiosch-base`, `grafiosch-server-base`, `frontend/src/app/lib`) under the prefix `g.` | every application built on the library can use it |
| 7 | A changed extension takes effect after a backend restart | no unloading of classes, no half-replaced state |

### 3.2 Alternatives

| Alternative | Why not |
|---|---|
| Fork or wrapper project with its own build | every release has to be built by the customer; Docker hosts leave the published images |
| Compiling an overlay during `gtupdate.sh` | does not exist for Docker and for hosts below 3700 MB RAM; a compile error blocks the update |
| Extension JAR on the application class path | an incompatible class prevents the start of the whole application; its resources can shadow those of Grafioschtrader |
| Separate service behind the web server | needs its own authentication, routing, backup and deletion protocol for what is mostly a query |

A separate service remains sensible for a system that exists anyway. The operator adds it in
`docker-compose.override.yml`, which `update.sh` leaves alone, and a level 2 extension talks to it over HTTP.

If several operators need the same function, it belongs in Grafioschtrader itself and not in an extension.

## 4. Extension Directory

### 4.1 Location

New key in `application.properties`:

```properties
# Directory with the extensions of this instance; a missing directory means no extensions
g.extension.dir=${user.home}/gt-extensions
```

- **Classic:** the default applies. `gtupdate.sh` touches neither this directory nor its name pattern.
- **Docker:** `docker-compose.yml` sets `G_EXTENSION_DIR: /extensions` and mounts `./extensions:/extensions:ro`.
- **Tests:** `application-test.properties` and `application-e2e.properties` set the key explicitly, so that extensions of
  the developer never take part in a test.

### 4.2 Manifest `extension.yaml`

```yaml
id: customer-reports
version: 1.2.0
labels: { en: Customer reports, de: Kundenauswertungen }
requires: "0.42"        # lowest Grafioschtrader version
testedWith: "0.42"      # newest version the author has checked
roles: []               # any of these roles; empty = every signed-in user
configuration: ch.example.gt.CustomerReportsConfiguration   # level 2 only
web: true               # level 3 only
```

- `id` matches `^[a-z][a-z0-9-]{1,30}$` and equals the directory name.
- `roles` holds role names as in the JWT. `ROLE_LIMITEDIT` is exclusive: a list with only `ROLE_USER` shuts these
  users out.
- Unknown keys are an error, so that a typing mistake is noticed at once.
- `extension.properties` is available to the Java code through the environment of the child context. Settings do not
  belong in `application.properties`, because `merger.sh` drops keys the template does not know.

### 4.3 Status

`ExtensionRegistry` in `grafiosch-server-base` loads the directories on `ApplicationReadyEvent`, after the Flyway
migrations of Grafioschtrader. Every extension ends in one of these states:

| Status | Meaning | Effect |
|---|---|---|
| `ACTIVE` | loaded, `testedWith` covers the running version | available |
| `UNTESTED` | loaded, the running version is newer than `testedWith` | available, marked for the administrator |
| `PARTIAL` | single reports are faulty | the others are available |
| `FAILED` | manifest, version, migration or loading failed | not available, reason recorded |

Versions are compared by the components that `testedWith` names: `0.42` covers `0.42.3`.

The administrator view (`lib/adminonly`) gets the tab **Extensions** with id, version, status and reason, read from
`GET /api/extensions/status` (`ROLE_ADMIN`). After an update the main administrator learns about `UNTESTED`, `PARTIAL`
and `FAILED` at the next sign-in, through the same route as the note about a new release:
a field in `ConfigurationWithLogin`, filled in `TokenAuthentication.addJwtTokenToHeader`.

## 5. Level 1: Report File

### 5.1 Example

`reports/trading-costs.yaml`, trading costs per securities account and year:

```yaml
id: trading-costs
labels: { en: Trading costs by account, de: Handelskosten nach Depot }
parameters:
  - { name: dateFrom, type: DateString, required: true, default: START_OF_YEAR,
      labels: { en: From, de: Von } }
  - { name: dateTo, type: DateString, required: true, default: TODAY,
      labels: { en: To, de: Bis } }
sections:
  - type: TABLE
    columns:
      - { field: year, type: NumericInteger, labels: { en: Year, de: Jahr } }
      - { field: securityaccount, type: String, labels: { en: Account, de: Depot } }
      - { field: currency, type: String, labels: { en: Currency, de: Währung } }
      - { field: trades, type: NumericInteger, labels: { en: Trades, de: Abschlüsse } }
      - { field: cost, type: Numeric, fractionDigits: 2, labels: { en: Costs, de: Kosten } }
    sql: |
      SELECT YEAR(t.tt_date) AS year, sa.name AS securityaccount, s.currency AS currency,
             COUNT(*) AS trades, SUM(t.transaction_cost) AS cost
      FROM transaction t
      JOIN securitycashaccount sa ON sa.id_securitycash_account = t.id_security_account
      JOIN security s ON s.id_securitycurrency = t.id_securitycurrency
      WHERE t.id_tenant = :idTenant AND t.transaction_type IN (4, 5)
        AND t.tt_date BETWEEN :dateFrom AND :dateTo
      GROUP BY YEAR(t.tt_date), sa.name, s.currency
      ORDER BY year, securityaccount, currency
```

### 5.2 Rules for the SQL

- Exactly one statement per section, beginning with `SELECT` or `WITH`. This check is necessary in addition to the
  read-only transaction, because MariaDB executes DDL such as `CREATE TABLE` inside `START TRANSACTION READ ONLY`.
- `:idTenant` must occur in every statement. The server sets it to the active tenant of the session. `:idUser` and
  `:locale` are available as well. A parameter with one of these three names is refused.
- All values are bound as named parameters, never inserted as text.
- The presence of `:idTenant` protects against forgetting it. Whether the statement separates tenants correctly is the
  responsibility of its author.

### 5.3 Execution

`SqlExtensionReport` uses a connection of its own from the pool: `START TRANSACTION READ ONLY`, then
`SET STATEMENT max_statement_time=<n> FOR <sql>`, finally `ROLLBACK`.

| Key | Default | Meaning |
|---|---|---|
| `g.extension.report.timeout.seconds` | 30 | time limit per statement |
| `g.extension.report.max.rows` | 10000 | row limit per section; a cut result is marked as such |
| `g.extension.report.parallel` | 2 | simultaneous reports of the instance, so that the connection pool stays usable |

### 5.4 Check after an update

At every start the registry runs `EXPLAIN` for each statement with `NULL` as parameter values. A column or table that a
release has renamed is thus found at startup and not by the customer. The affected report is switched off with the
database message as the reason, all others stay available.

Level 1 suits stored data. Holdings at market value, performance and currency-adjusted gains are calculated in Java;
reports about them belong in level 2 and use the existing calculation instead of repeating it in SQL.

## 6. Level 2: Java Extension

### 6.1 Interface

New package `grafiosch.extension` in `grafiosch-base`:

```java
public interface ExtensionReport {
  ReportDescriptor descriptor();
  ReportResult run(ReportContext context, Map<String, Object> parameters);
}
```

- `ReportDescriptor`: id, labels and the parameters as `FieldDescriptorInputAndShow`, the description the dynamic forms
  already use.
- `ReportContext`: `idUser`, `idTenant`, `locale`, `readOnly`.
- `ReportResult`: list of sections, see 7.2.

`SqlExtensionReport` implements the same interface. Endpoint, access check and report view know only
`ExtensionReport`.

### 6.2 Loading

For each extension with a `configuration` the registry

1. creates a `URLClassLoader` over `lib/*.jar` whose parent is the class loader of Grafioschtrader;
2. creates an `AnnotationConfigApplicationContext` with the application context as parent and the configuration class
   as the only registered class, and sets the thread context class loader during `refresh()`;
3. collects the `ExtensionReport` beans;
4. registers the handler methods of `@RestController` beans with `RequestMappingHandlerMapping.registerMapping`, always
   below `/api/ext/<id>/`, using `getBuilderConfiguration()`.

It catches `Throwable`, because a class missing after an update appears as a `LinkageError`. In that case the child
context is closed and the extension is `FAILED`. The same error can also appear at the first call of a method; the
report endpoint catches it there and answers with an ordinary error message.

This has the following properties:

- The start command stays `java -jar`, so existing service files and start scripts need no change.
- Parent-first loading means that an extension cannot replace classes, `application.properties`, message bundles or
  `db/migration` of Grafioschtrader. A library contained in both is used in the version of Grafioschtrader.
- Beans of Grafioschtrader can be injected. Beans of an extension are invisible to Grafioschtrader.
- The registry adds a base configuration with `@EnableTransactionManagement` and `@EnableMethodSecurity` to every child
  context, because these proxies are not inherited from the parent.

### 6.3 What an extension may rely on

| Stable, changed only with notice in the release notes | Without promise |
|---|---|
| package `grafiosch.extension`, directory layout, manifest, report file, section format, web component context | all other classes and beans, table and column names |

Using the second column is allowed and often the point of level 2. The price is a check with every release: compile,
run, raise `testedWith`.

### 6.4 Building

`mvn clean install -DskipTests` in a checkout of the release tag places the plain JARs of all modules in the local Maven
repository; `<attach>false</attach>` in `grafioschtrader-server/pom.xml` keeps the executable JAR out of it. An
extension project declares them with scope `provided` and delivers one finished JAR. Nothing is built on the target host.

A template repository `gt-extension-template` contains one example per level and a workflow that compiles the project
against a given release tag.

### 6.5 Own tables

- Scripts in `db/` run before the child context is created, with a Flyway instance built in the code:

  ```java
  Flyway.configure().dataSource(dataSource).locations("filesystem:" + dir.resolve("db"))
      .table("flyway_schema_history_ext_" + idWithUnderscores)
      .baselineOnMigrate(true).baselineVersion("0").load().migrate();
  ```

  Both baseline settings are needed: without `baselineOnMigrate` Flyway refuses the filled schema, and without version
  `0` it takes `V1` as already applied and skips it. The instance is never a Spring bean, because a bean of type
  `Flyway` would replace the auto-configured migration of Grafioschtrader.
- Tables are named `ext_<id>_<name>`, with hyphens of the id written as underscores.
- A table with tenant data has `id_tenant INT NOT NULL` and a foreign key to `tenant (id_tenant)` with
  `ON DELETE CASCADE`; a table with user data the same to `user (id_user)`. Foreign keys to other tables, triggers on
  them and changes to them are not allowed, as they could block a migration of Grafioschtrader.
- Access uses `JdbcClient`. The Hibernate model of Grafioschtrader is complete before extensions load, so extensions
  define no JPA entities in it.
- Every table a user can write to has a row limit enforced by the extension.

The cascading key covers every deletion path: account, managed client and simulation environment through the deleted
`tenant` row, the demo reset through `MySqlDeleteMyData.deleteCascadeComplement()`, which looks up cascading keys in
`information_schema`. Rebuilding an existing simulation environment (`SimulationTenantService`) keeps its `tenant` row and
therefore also the extension rows of that environment.

`ExtensionExportAddon` implements `IExportMyDataAddon.getZipTextEntries` and adds one `<table>.json` per `ext_` table
with such a key to the personal data export. The data are not part of `gt_data.sql`, because `gt_ddl.sql` does not know
the tables.

Removing the directory leaves the tables in place. Dropping them is a deliberate step of the operator.

## 7. Report View and Endpoints

### 7.1 Endpoints

| Endpoint | Purpose |
|---|---|
| `GET /api/extensions` | active extensions and reports the user may see, labels in the user's language |
| `GET /api/extensions/status` | all extensions with status and reason, `ROLE_ADMIN` |
| `GET /api/ext/<id>/report/<reportId>` | runs a report, parameters in the query string |
| `GET /api/ext/<id>/web/**` | files of the web component |
| `/api/ext/<id>/**` | controllers of a Java extension; `report` and `web` are reserved |

- Reports use `GET`, so they work in a read-only tenant without an exception in `TenantReadOnlyFilter`. Writing
  controllers of an extension are blocked there by the same filter.
- A `HandlerInterceptor` for `/api/ext/**` checks the `roles` of the manifest. Hiding the menu entry is only a
  convenience.
- `web/**` is served without sign-in, because the browser requests modules without the `x-auth-token` header. The rule
  stands in `SecurityConfig.configureGlobalParameters` before the general `/api/**` rule. These files must not contain
  secrets. The path is normalised and has to stay inside `web/`.
- The rate limit of `StatelessAuthenticationFilter` applies to all requests, as everywhere else.

### 7.2 Sections

| Type | Content |
|---|---|
| `TABLE` | columns (field, label, data type, fraction digits) and rows |
| `RECORD` | label and value pairs, for key figures |
| `CHART` | `line` or `bar`, an x column and one or more y columns over rows |
| `TEXT` | plain text, for example a note on the method |

Allowed data types are `String`, `Numeric`, `NumericInteger`, `DateString`, `DateTimeNumeric`, `Boolean` and
`URLString`. Unknown section types are skipped with a visible note. The format carries `schemaVersion: 1`.

### 7.3 Frontend

New directory `frontend/src/app/lib/extension/`:

- **`ExtensionMainTreeContributor`:** one root node "Own reports" with a child per extension and report,
  `getTreeOrder()` 5. `MainTreeService` evaluates `isEnabled()` once and pairs contributors and root nodes by position.
  The list must therefore exist when the tree is built: `log-in.service.ts` stores it in the session storage, like
  `USE_FEATURES`. Without visible extensions `isEnabled()` returns false.
- **`ExtensionReportComponent`:** lazy route `ext/:extensionId/:reportId` below `mainview`. It holds a parameter form
  built with `DynamicFieldModelHelper` and one component per section: `ConfigurableTableComponent` with `ColumnConfig`
  for tables, `loadPlotly()` for charts. Form and table are separate components.
- **CSV download** of each table, because a customer report usually continues in a spreadsheet.
- **Labels** arrive translated from the server: user language, then `en`, then the id. They are not NLS keys. The texts
  of the report view itself are library keys in English, German and French.

Contributor and route are registered in `app.config.ts` and `app.routes.ts` as well as in `grafiosch-host/main.ts`.

`loadPlotly()` currently lies in `frontend/src/app/shared/chart`. It moves to `lib`, since library code must not import
from the application.

## 8. Level 3: Web Component

For screens the report view cannot show, `web/index.js` defines the custom element `gt-ext-<id>`. The host component on
route `ext/:extensionId` loads the module with `import('/api/ext/<id>/web/index.js?v=<version>')`, creates the element
and sets the property `gtContext`:

```ts
interface GtExtensionContext {
  schemaVersion: 1;
  idTenant: number;
  readOnly: boolean;
  locale: string;
  theme: 'light' | 'dark';
  request<T>(method: string, path: string, body?: unknown): Promise<T>;
}
```

- `request` goes through Angular's `HttpClient`. The interceptor adds the token, takes over a renewed one and handles
  expiry, so the extension never deals with the JWT.
- A theme change sets `gtContext` again; a tenant change reloads the page.
- If the module cannot be loaded within ten seconds, the view shows an error instead of an empty area.
- The element runs in the page of Grafioschtrader with the full rights of the signed-in user (decision 4).
- Angular base classes such as `TableCrudSupportMenu` are not available to it. The colours come from the CSS variables
  of the theme.

An iframe is not offered: on the same origin it would not separate anything, and it complicates layout and theme.

## 9. Installation and Update Scripts

| File | Change |
|---|---|
| `docker/docker-compose.yml` | volume `./extensions:/extensions:ro`, `G_EXTENSION_DIR` |
| `docker/install.sh`, `docker/update.sh` | create `extensions/` before `docker compose up`, otherwise Docker creates it as root |
| `docker/gt-portable.sh` (`gt_backup_set`) | copy `extensions/` into the backup set |
| `docker/restore.sh` | offer `extensions/` of the set like `config/`; a set without the directory is valid |
| `.gitignore` | `/docker/extensions/` |
| `docker/test-*.sh` | extensions survive an update; backup and restore include them |
| `docker/README.md`, `util/shellscripts/README.md` | directory, restart command, file permissions |

The backend container runs as uid 1001 and must be able to read the files. An unreadable directory is reported as
`FAILED` with this reason. `gtupdate.sh`, `gtupbackend.sh` and `gtupfrontend.sh` need no change.

Procedure for the operator:

1. Copy the directory to `docker/extensions/` or `~/gt-extensions/`.
2. Restart: `docker compose restart backend` or `sudo systemctl restart grafioschtrader`.
3. Check the status in the administrator view.

Every later update runs as before. The tables of an extension are part of the database dump that `update.sh` writes
before the update.

## 10. Security

- Extensions have the rights of the backend process and the database user. Only someone with file access to the server
  can install one; there is no endpoint for it.
- `extension.properties` can hold secrets. No endpoint returns its content, and the status view shows no values.
- Database messages go to the administrator view and the log. A user sees a neutral message.
- Every endpoint of an extension must take the tenant from the session and never from the request.

## 11. Stages

Each stage is usable on its own. Stage 1 already answers the case of the special report.

### Stage 1 — Report files

- `ExtensionRegistry`, manifest, status, `SqlExtensionReport`, `EXPLAIN` check, the endpoints for list, status and
  report, access check.
- Report view, tree node, administrator tab, note at sign-in.
- Script changes from section 9. No Flyway script is necessary.

Acceptance:

- The report from 5.1 appears after a restart and shows only data of the active tenant, also after switching to a
  managed client and in a read-only tenant.
- A statement with an unknown column switches off only its own report.
- `CREATE TABLE`, `INSERT` and a statement without `:idTenant` are refused; a statement that runs too long is aborted.
- A user without the required role receives 403 when calling the report directly.
- After `update.sh` with stubbed Docker the directory is unchanged and contained in the backup set.

### Stage 2 — Java extensions

- Package `grafiosch.extension`, class loader and child context, controllers, own tables, `ExtensionExportAddon`,
  template repository.

Acceptance:

- An extension compiled against a class that does not exist is `FAILED`; Grafioschtrader and a second extension work.
- A `LinkageError` at the first call results in an error message, and the next request is served.
- `V1` of an extension is executed in a filled schema, and the history of Grafioschtrader stays unchanged.
- Deleting a managed client, a simulation environment and the demo data removes the rows of the extension.

### Stage 3 — Web component

- Delivery of `web/`, host component, `gtContext`.

Acceptance:

- The example element shows data through `request`, follows a theme change and reports a missing module visibly.
- A path with `..` does not leave `web/`.

Stage 3 is built only when a concrete case needs more than the report view.
