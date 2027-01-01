# Backend CLAUDE.md

This file provides backend-specific guidance to Claude Code when working with the Java/Spring Boot backend modules.

## Unused Lambda Parameters / Bindings — Use the Unnamed Variable `_`

The project targets **Java 25**, so the unnamed variable `_` (JEP 456) is available. When a lambda
parameter, `catch` parameter, or record-deconstruction binding is required syntactically but never
read, name it `_` instead of a throwaway identifier (`k`, `p`, `y`, `msg`, ...). The IDE flags the
throwaway names as *"The value of the ... is not used"* warnings; `_` silences them and documents
intent.

```java
// WRONG — unused parameter triggers a warning
map.computeIfAbsent(key, k -> new ArrayList<>());
case HandlerResult.AwaitingManualResponse(var msg) -> { ... }   // msg never used

// CORRECT — unnamed variable
map.computeIfAbsent(key, _ -> new ArrayList<>());
case HandlerResult.AwaitingManualResponse(var _) -> { ... }
```

Unlike a normal identifier, `_` may appear more than once in the same scope, so multiple unused
parameters are fine — e.g. `(_, _) -> ...`. Give any parameter you actually read a real name.

## NLS / Message Properties Placement

**IMPORTANT**: Message properties must be placed in the module where the code using them resides.

| Module | Message Properties Location |
|--------|----------------------------|
| `grafiosch-base` | `grafiosch-base/src/main/resources/i18n/messages.properties` |
| `grafiosch-server-base` | `grafiosch-base/src/main/resources/i18n/messages.properties` (shared with grafiosch-base) |
| `grafioschtrader-common` | `grafioschtrader-common/src/main/resources/message/messages.properties` |
| `grafioschtrader-server` | `grafioschtrader-common/src/main/resources/message/messages.properties` (shared with grafioschtrader-common) |

### Rules

1. **Match code location**: If you add code to `grafiosch-base` or `grafiosch-server-base`, add messages to `grafiosch-base/src/main/resources/i18n/messages*.properties`
2. **Match code location**: If you add code to `grafioschtrader-common` or `grafioschtrader-server`, add messages to `grafioschtrader-common/src/main/resources/message/messages*.properties`
3. **Always update every language of the bundle**: `messages.properties` (English) and `messages_de.properties` (German); a library key in `grafiosch-base` also needs `messages_fr.properties` (French, typographic `’` as apostrophe), in the same commit
4. **UTF-8 encoding**: Ensure files are saved with UTF-8 encoding (see main CLAUDE.md for details)

### Example

Adding validation to `grafiosch-server-base`:
```properties
# In grafiosch-base/src/main/resources/i18n/messages.properties
my.validation.error=Value is invalid: {0}

# In grafiosch-base/src/main/resources/i18n/messages_de.properties
my.validation.error=Wert ist ungültig: {0}
```

## NLS Key Naming Conventions

### Key Categories

| Category | Key Format | Example | Used By |
|----------|-----------|---------|---------|
| Field labels | `word.word` (dot-separated lowercase) | `transaction.type=Transaction type` | `DataViolationException` field param |
| Error messages | `gt.domain.desc` or `domain.desc` | `gt.cashaccount.amount.calc=...` | `DataViolationException` messageKey, `GeneralNotTranslatedWithArgumentsException`, `SecurityException` |
| Enum translations | `ENUM_CONSTANT` (exact Java name) | `ACCUMULATE=Buy` | Frontend `TranslateValue.NORMAL` |
| Global param descriptions | `gt.param` or `g.param` | `gt.max.portfolio=...` | GlobalParameters display |

### DataViolationException Field Parameter Rule (CRITICAL)

The `field` parameter in `DataViolationException(field, messageKey, args)` must be a **backend property key** in `dot.separated.lowercase` format. It is **NOT** a Java camelCase field name — it is translated server-side via `messageSource.getMessage(field, null, locale)` in `RestHelper.createValidationError()`.

```java
// WRONG — camelCase Java field name, won't resolve to a translated label
throw new DataViolationException("referenceDate", "algo.no.positions.at.date", new Object[] { date });

// CORRECT — dot-separated property key that exists in messages.properties
throw new DataViolationException("reference.date", "algo.no.positions.at.date", new Object[] { date });
```

Before using a field name, verify the key exists in the matching module's `messages.properties` (see placement table above). If the key does not exist, create it in both EN and DE property files.

### Bean Validation Field NLS Keys (`@Valid` / `@Size` / `@NotNull`)

Entity fields with Bean Validation annotations (`@Size`, `@NotNull`, `@Min`, `@Max`, etc.) also need backend NLS keys in `dot.separated.lowercase` format. When `@Valid` validation fails on a REST request body, `RestErrorHandler.restValidError()` converts the camelCase Java field name to dot-separated format via `RestHelper.camelCaseToDotSeparated()` and translates it via `messageSource.getMessage()`.

**Example**: The entity field `readableName` with `@Size(min = 1, max = 100)` needs:
```properties
# In messages.properties
readable.name=Display name

# In messages_de.properties
readable.name=Anzeigename
```

If no NLS key exists, the dot-separated field name (e.g., `readable.name`) is used as fallback — functional but not user-friendly.

### No-Duplicate Rule

Each property key must appear **exactly once** within the same `.properties` file. Before adding a key, search all five backend properties files to avoid collisions:
- `grafiosch-base/src/main/resources/i18n/messages.properties`
- `grafiosch-base/src/main/resources/i18n/messages_de.properties`
- `grafiosch-base/src/main/resources/i18n/messages_fr.properties`
- `grafioschtrader-common/src/main/resources/message/messages.properties`
- `grafioschtrader-common/src/main/resources/message/messages_de.properties`

### Backend-Frontend Key Correspondence

The backend `.properties` files are the **single source of every user interface text** (GitHub issue #214). The frontend has no translation files at all; it loads `GET /api/globalparameters/properties/{language}` as ngx-translate's only source. Adding a key here is therefore how a frontend text is created.

`grafiosch.nls.NlsKeyMapper` translates the stored key into the key the client uses. The rules are ordered:

| # | Stored key | Client key | Meaning |
|---|-----------|-----------|---------|
| 1 | `c.required`, `c.webUrl` | `required`, `webUrl` | **Client-only key.** The `c.` prefix is stripped. Use it for dynamic-form validator messages and the `login.failure` / `login.ipaddress.locked` codes — anything the browser resolves and the server never does. |
| 2 | `g.…`, `gt.…`, `UDF_…` | unchanged | Configuration parameters and metadata keep their dotted form. |
| 3 | `GT_FILTER.gtIS` | `{GT_FILTER: {gtIS: …}}` | The only allow-listed nested namespace; split on the first dot only. |
| 4 | `readable.name`, `name`, `MY_KEY` | `READABLE_NAME`, `NAME`, `MY_KEY` | Everything else: upper-case, dots to underscores. Idempotent, so an `UPPER_SNAKE` key passes through unchanged. |

Rule 1 exists because shape alone is not enough: `webUrl` is simultaneously the Bean Validation message of `@WebUrl` (a server-resolved label, client key `WEBURL`) and a dynamic-form validator key with different text (`c.webUrl` → `webUrl`).

The pass-through prefixes and nested namespaces are declared per module in `META-INF/grafiosch/nls-mapping.properties`; `NlsMappingRegistry` unions every copy on the class path. Deliberately not wired to `BaseConstants.PREFIXES_PARAM`, which is filled from a `@PostConstruct` and would give the guards a different mapping than the running server.

**Basename order matters**: `MessageConfig` sets `("classpath:message/messages", "classpath:i18n/messages")`. The first basename wins, so the application can relabel a library text (`id.user.redirect`). Reversing it is a regression that `NlsModulePrecedenceTest` catches.

**Which module owns a key** is decided by the layer of the consuming code, including frontend code: a text used from `src/app/lib/**` must live in `grafiosch-base`, or a standalone grafiosch server renders it as a raw key. `node scripts/nls-tool.mjs check` verifies this.

### Guards

These run with `mvn test` and fail the build rather than letting a broken text reach a user:

| Test | Checks |
|------|--------|
| `NlsBundleGuardTest` / `NlsBaseBundleGuardTest` | `NlsBundleGuard.checkBundle` per bundle and translation language (library: DE and FR, application: DE): key parity with English, duplicate keys, legal key characters, UTF-8 without BOM, placeholder dialect, and that an EN-equal value is listed in the allow list of that language (`nls-en-reuse.txt` for German, `nls-en-reuse-fr.txt` for French) |
| `NlsMappingCollisionTest` | no two keys map to the same client key, in either language |
| `NlsModuleOwnershipTest` | no key is defined in both modules unless intended |
| `NlsModulePrecedenceTest` | the application bundle overrides the library bundle |
| `NlsKeyMapperTest` | the four mapping rules, including locale-independent upper-casing |

Placeholder dialects must not mix on one key: ngx-translate `{{name}}` for client-resolved texts, `MessageFormat` `{0}` for server-resolved ones — and in the latter every `'` must be doubled.

To edit texts without restarting the server, set `g.nls.cache.seconds` to a small value in a development profile.

## Configuration Prefix Convention (`g.` vs `gt.`)

**IMPORTANT**: Configuration and naming keys are prefixed by the **module layer that owns them**, so that the reusable grafiosch library stays independent of the grafioschtrader application.

| Owning layer | Prefix | Constant |
|--------------|--------|----------|
| `grafiosch-base` / `grafiosch-server-base` (generic library) | `g.` | `BaseConstants.G_PREFIX` |
| `grafioschtrader-common` / `grafioschtrader-server` / `frontend` (application) | `gt.` | `GlobalConstants.GT_PREFIX` |

The library defines `g.`-prefixed **defaults**; the application may override them and adds its own `gt.` keys.

**A library default that an application must be able to override does not belong in `grafiosch-application.properties`.**
Applications import that file with `spring.config.import`, and Spring Boot gives an imported file precedence over the
file that imports it, so the application's own `application.properties` cannot override a value defined there. Put such a
default into the `@Value("${g.key:default}")` fallback instead (example: `g.languages` in `UiLanguagesConfiguration`).

### Applies to

- `globalparameters` property names (the `property_name` primary key)
- NLS / message keys in `messages*.properties`
- `@Value("${...}")` and `@ConfigurationProperties(prefix = "...")` property names (and their entries in `application*.properties`)

Limit keys are **not** affected: since GitHub issue #206 they are rows of `entity_limit` keyed by
entity name, not `globalparameters` rows, so they carry no `g.` / `gt.` prefix. The former
`g.max.*` / `gt.max.*` / `g.limit.day.*` / `gt.limit.day.*` keys were deleted by the migration that
introduced the table.

### Rule when adding a new key

Pick the prefix by the module that owns the **code** reading/defining the key — not by where the value happens to be configured. A key read by `grafiosch-server-base` must be `g.`, even if grafioschtrader is the only current consumer.

### Enforced by

Two guard tests, because nothing else notices a wrongly prefixed key:

- `NlsBaseBundleGuardTest.baseBundleCarriesNoApplicationPrefix` — no `gt.` key in `grafiosch-base/…/i18n/messages*.properties`.
- `NlsModuleOwnershipTest.applicationBundleCarriesNoLibraryPrefix` — no `g.` key in `grafioschtrader-common/…/message/messages*.properties`.

Deployment properties have no such guard; `grafiosch-base` declares only `g.` in its
`META-INF/grafiosch/nls-mapping.properties`, so a `gt.` key added to the library would map one way in the
full application and another way in a library-only deployment.

### Exception — connector IDs stay `gt.`

The `gt.datafeed.` connector ID prefix (`BaseFeedConnector.ID_PREFIX`) is **not** subject to this rule and must **not** be renamed. Connectors live entirely in the application layer (`grafioschtrader-server`), so `gt.datafeed.` is the correct application prefix, and it is persisted in `securitycurrency.id_connector_history` / `id_connector_intra` and in `globalparameters` connector defaults (see the "should not be changed, otherwise the persistence must also be adjusted" comment in `BaseFeedConnector`).

### Sweep completed in V0.36.9 (issue #75)

Nine library-owned deployment properties were renamed: `g.jwt.secret`, `g.main.user.admin.mail`,
`g.allowed.users`, `g.demo.account.pattern.de` / `.en`, `g.purge.cron.expression`, `g.purge.task.data`,
`g.gnet.log.aggregation.cron`, `g.gnet.future.message.cron`. Two things exist only because of that rename
and may be deleted one release later:

- `grafiosch.config.LegacyGtPropertyEnvironmentPostProcessor` (+ its `META-INF/spring.factories` entry) —
  accepts the legacy `gt.` names, for Docker hosts whose `docker-compose.yml` is never refreshed by
  `docker/update.sh`.
- `util/shellscripts/gt_to_g_rename.sh` — migrates the property files of a classic installation before
  `merger.sh` runs, wired into `gtupdate.sh` and `docker/update.sh`.

Their mapping tables must stay identical.

## SQL Statement Placement

### Repository Interface Pattern

Place SQL statements almost without exception in the repository **interface**, not in the implementation class.

**Preferred approach:**
```java
// In the repository interface (e.g., SecurityJpaRepository.java)
@Transactional
@Modifying
@Query(nativeQuery = true)
void resetRetryHistoryByConnector(Date activeOnDate, String connectorId);
```

**Avoid:**
```java
// In the implementation class (e.g., SecurityJpaRepositoryImpl.java)
StringBuilder query = new StringBuilder();
query.append("UPDATE securitycurrency sc ...");
entityManager.createNativeQuery(query.toString()).executeUpdate();
```

### Named Queries for Long SQL

SQL statements with more than approximately **150 characters** should be placed in the file:
```
grafioschtrader-server/src/main/resources/META-INF/jpa-named-queries.properties
```

**Format:**
```properties
EntityName.methodName=SELECT ... FROM ... WHERE ...
```

**Example:**
```properties
Security.resetRetryHistoryByConnector=UPDATE securitycurrency sc JOIN security s ON sc.id_securitycurrency = s.id_securitycurrency SET sc.retry_history_load = 0 WHERE sc.id_connector_history IS NOT NULL AND s.active_to_date >= ?1 AND sc.retry_history_load > 0 AND (?2 IS NULL OR sc.id_connector_history = ?2)
```

The corresponding repository method uses positional parameters (`?1`, `?2`) and is automatically linked by naming convention:
```java
@Transactional
@Modifying
@Query(nativeQuery = true)
void resetRetryHistoryByConnector(Date activeOnDate, String connectorId);
```

### When Implementation Classes May Use SQL

Rarely, implementation classes may contain SQL when:
- Dynamic query building is absolutely necessary (e.g., complex search criteria)
- The query structure changes based on runtime conditions that cannot be handled with standard JPA techniques

Even then, prefer using JPA Criteria API or Specification pattern over raw SQL strings.

## Repository Structure

- **`*JpaRepository`** (interface): Spring Data JPA repository extending `JpaRepository`. Contains `@Query` annotated methods.
- **`*JpaRepositoryCustom`** (interface): Custom method signatures for complex operations.
- **`*JpaRepositoryImpl`** (class): Implementation of custom methods. Should delegate SQL operations to the main repository interface.

## gt_ddl.sql - Do NOT Edit

**IMPORTANT**: The file `grafioschtrader-server/src/main/resources/db/migration/gt_ddl.sql` is **auto-generated** and must **never be manually edited**.

- It contains the current DDL (Data Definition Language) for the entire Grafioschtrader database schema, including tables, stored procedures, and other database objects.
- Before a new software version is released, a job regenerates this file and also updates the artifact versions in the backend.
- It serves as the **basis for importing exported data** into a fresh database.
- Not all tables in `gt_ddl.sql` are mapped as JPA entities (e.g., `historyquote_quality` has no corresponding entity class).
- Schema changes must be done exclusively via **Flyway migration files** (`V*__*.sql`), never by editing `gt_ddl.sql` directly.

## Enum-Backed Entity Fields

**IMPORTANT**: When a JPA entity field is stored as `byte` / `Byte` in the database but represents an enum, the **getters and setters must use the enum type**, not the raw `byte`. Exposing `byte` in the getter causes Jackson to serialize a raw number to the frontend, which leads to deserialization errors and broken UI selects.

### Correct Pattern

The field is `private byte`, but the getter returns the enum and the setter accepts the enum:

```java
@Column(name = "transaction_type")
private byte transactionType;

// Getter returns the ENUM type
public TransactionType getTransactionType() {
  return TransactionType.getTransactionTypeByValue(this.transactionType);
}

// Setter accepts the ENUM type
public void setTransactionType(TransactionType transactionType) {
  this.transactionType = transactionType.getValue();
}
```

For **nullable** `Byte` wrapper fields, handle `null` in both directions:

```java
@Column(name = "category_type")
private Byte categoryType;

public AssetclassType getCategoryType() {
  return categoryType == null ? null : AssetclassType.getAssetClassTypeByValue(categoryType);
}

public void setCategoryType(AssetclassType assetClassType) {
  this.categoryType = assetClassType == null ? null : assetClassType.getValue();
}
```

### Wrong — Do NOT Do This

```java
// WRONG: Exposes raw byte — frontend receives a number instead of an enum name
public byte getTransactionType() {
  return this.transactionType;
}

public void setTransactionType(byte transactionType) {
  this.transactionType = transactionType;
}
```

### Enum Class Requirements

Each enum used in this pattern must provide:
1. A constructor that accepts `byte` and stores it
2. A `getValue()` method returning the `byte`/`Byte`
3. A static lookup method (e.g., `getByValue(byte)`) for the getter conversion

## Enums Mirrored in the Frontend — Update Both Sides in One Change

**IMPORTANT**: A few backend enums have a hand-maintained TypeScript mirror, because the frontend builds
its dropdown options from the enum object rather than from a REST endpoint. Adding, removing, renaming or
renumbering a constant **must** happen on both sides in the same change.

Forgetting the mirror is silent: the value can never be produced by the form (the option key is the
constant name), it cannot be filtered for, and a reverse lookup such as `TaskType[54]` renders
`undefined` in tables. Nothing fails to compile and no request errors — the entry is simply absent from
the dropdown.

### Current pairs

| Backend enum | Frontend mirror |
|--------------|-----------------|
| `grafiosch-base/.../grafiosch/types/TaskTypeBase.java` | `frontend/src/app/lib/taskdatamonitor/types/task.type.base.ts` |
| `grafioschtrader-common/.../grafioschtrader/types/TaskTypeExtended.java` | `frontend/src/app/shared/types/task.type.extended.ts` |

### Checklist when adding a task type (or any mirrored constant)

1. Add the constant to the Java enum, respecting the value bands (library 1–29, application 30–79,
   non-user-creatable system tasks 80+ — see GitHub issue #205). Within the application band, 70–79 is reserved
   for **unofficial** administrator tasks: their `ITask` bean and any `EntityIdOptionsProvider` carry
   `@ConditionalOnExpression(UnofficialTaskScope.ENABLED_EXPRESSION)`, true only when `gt.unofficial.tasks.users` lists
   at least one e-mail address (default empty). The task monitor offers only task types listed in `taskTypeQueue`, i.e.
   those with a registered implementation, so a switched-off unofficial task is invisible even to administrators. Such
   a task offers and accepts only data of the tenants of the listed users (`UnofficialTaskScope.allows`). First one:
   `UNOFFICIAL_REGENERATE_CUSTODY_FEES`.
2. Add the **same name with the same numeric value** to the TypeScript mirror.
3. Add the `UPPER_SNAKE_CASE` NLS key — identical to the constant name — to `messages.properties` **and**
   `messages_de.properties` of the module that owns the enum (see the placement table above).

### The guard

Each mirror declares its counterpart in its file comment:

```ts
 * Corresponds to backend: grafioschtrader-common/src/main/java/grafioschtrader/types/TaskTypeExtended.java
```

`frontend/src/enum.mirror.spec.ts` finds every file carrying that marker, parses both enums and fails
`npm test` on any missing, extra or renumbered constant. The path is relative to `backend/`. **When you
create a new mirrored enum, add the marker line** — that is the only thing needed to enrol it.

## LocalDate Serialization — @JsonFormat Required

**CRITICAL**: The global Jackson setting `WRITE_DATES_AS_TIMESTAMPS: true` (in `application.yaml`) causes `java.time.LocalDate` to serialize as a JSON array `[2024, 1, 15]` instead of a string `"2024-01-15"`. The frontend's `moment()` cannot parse this array format, resulting in **"Invalid date"** in the UI.

This affects **both DTOs and JPA entities** when they are returned from custom `@RestController` endpoints (e.g., `StandingOrderResource`, any class extending `UpdateCreateDeleteWithTenantResource`). Only Spring Data REST auto-exposed repositories (`@RepositoryRestResource`) apply string formatting automatically — custom controllers use standard Jackson serialization.

**Note**: `JacksonConfig.java` handles `LocalDateTime` deserialization globally (flexible parsing of epoch millis, ISO-8601, zoned formats), but `LocalDate` still needs per-field annotation.

**Rule**: Every `LocalDate` field in any class serialized to JSON — whether a DTO or a JPA entity — **must** have `@JsonFormat`. Without this annotation, the frontend will show "Invalid date".

**Preferred style**: Use the short form (no `shape` parameter) with `BaseConstants` constants — never hardcode date format strings:

```java
import grafiosch.BaseConstants;

// LocalDate — use STANDARD_DATE_FORMAT ("yyyy-MM-dd")
@JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)
private LocalDate transactionDate;

// LocalDateTime — use STANDARD_LOCAL_DATE_TIME ("yyyy-MM-dd HH:mm") or STANDARD_LOCAL_DATE_TIME_SECOND ("yyyy-MM-dd HH:mm:ss")
@JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME)
private LocalDateTime createdAt;
```

**Available constants in `BaseConstants`** (grafiosch-base module):

| Constant | Value | Used for |
|----------|-------|----------|
| `STANDARD_DATE_FORMAT` | `"yyyy-MM-dd"` | `LocalDate` |
| `STANDARD_DATE_TIME_FORMAT` | `"yyyy-MM-dd'T'HH:mm:ss'Z'"` | timestamps with Z |
| `STANDARD_LOCAL_DATE_TIME_ISO` | `"yyyy-MM-dd'T'HH:mm:ss"` | business wall-clock times (`transactionTime`) |
| `STANDARD_LOCAL_DATE_TIME` | `"yyyy-MM-dd HH:mm"` | `LocalDateTime` (no seconds) |
| `STANDARD_LOCAL_DATE_TIME_SECOND` | `"yyyy-MM-dd HH:mm:ss"` | `LocalDateTime` (with seconds) |

**`'Z'` only on instants the server records in UTC.** The literal `'Z'` performs no conversion — it merely
declares the value to be UTC, and the browser then shifts it by its own offset. That is right for system
timestamps (`Auditable`, `sTimestamp`, GTNet), which the application writes in UTC. It is wrong for a time the
user entered from a statement: the frontend sends that as local time without a zone, so a `'Z'` on the way back
moved it by the UTC offset on every display and again on every save. Such business times use
`STANDARD_LOCAL_DATE_TIME_ISO` and a `DATETIME` column (never `TIMESTAMP`, which depends on the host zone).

**Client calendar versus server clock.** For request-time decisions about the user's today (report cutoffs,
completed-day validation), use `grafiosch.common.ClientClock.today()`. It reads the browser's `x-time-zone`
header, with UTC fallback for absent or invalid zones. Resolve that date on the request thread and pass it
into asynchronous loaders; `RequestContextHolder` is not propagated to `CompletableFuture` workers. Include
the resolved day in caches whose results depend on today. Do not use the offset stored at login for date
calculations: it becomes stale after a daylight-saving change. Scheduled jobs, daily limits and other
server policies retain the UTC day. Both application hosts pin their JVM and database sessions to UTC.

## Numeric Types — `double`, Never `BigDecimal`

Money, quantities, prices, rates, percentages and factors are `double` / `Double` **everywhere** — entity
fields, DTOs, records, service signatures, report views — and their columns are `double`, never `DECIMAL`.
`BigDecimal` and `BigInteger` are not used in GT: they are slower, and their exactness buys nothing here
because every amount is rounded to the standard money precision before it is stored or shown. The released
schema contains not one `DECIMAL` column; keep it that way.

**Rounding** goes through the existing helpers — `DataBusinessHelper.roundStandard(double)` and
`DataHelper.round(double, int)` (`grafioschtrader-common/.../common/DataBusinessHelper.java`,
`grafiosch-base/.../common/DataHelper.java`) — never `BigDecimal.setScale`.

**The one admissible use** is adapting to a third-party API that demands it, and only inside the method
that touches that library:

- EvalEx — `expression.with(name, BigDecimal.valueOf(value))` and `EvaluationValue.getNumberValue()`.
  Reference shape: `AlgoAlarmEvaluationService:387` and `TransactionCostEvalExEstimator:215`, which take
  `double` arguments and convert only at the `with(...)` call; `TaxEvalExEstimator` converts the result
  back with `doubleValue()` immediately and sums in `double`.
- Jackson DTOs that mirror a provider's JSON (`FrankfurterApiFeedConnector`, `CoinMarketCapFeedConnector`)
  — converted to `double` as the value leaves the connector.
- `DataTypeJava.BigDecimal` in the dynamic-form type mapping, which exists to map foreign types.

A `BigDecimal` must never reach an entity field, a DTO, a record component or a service signature.

**Consequence for form annotations**: `@Digits(integer, fraction)` makes Hibernate derive a SQL *scale*,
which is invalid on a floating point column and fails at startup with *"scale has no meaning for SQL
floating point types"*. Since GT has no decimal columns, `@Digits` is effectively unusable — put numeric
precision on `@DynamicFormField(integerLimit = …, fractionLimit = …)` instead (see *Dynamic Form
Definitions* below). `@DecimalMin` / `@DecimalMax` are fine on `Double`.

## New Entity or Table — Export/Delete Definition and Entity Limit

**IMPORTANT**: A new entity owes two things that **no compiler checks**. Both are about
what the REST API permits, not about what the UI offers — `ROLE_LIMIT_EDIT`, the role every
self-registered user holds, may call almost every `/api/**` write endpoint.

**1. It must appear in an `ExportDefinition` array**, or its rows are missing from "export my data"
and survive the deletion of the user's account. With a `RESTRICT` foreign key to `tenant` / `user`
the account deletion aborts instead; without one the rows are orphaned forever. Two arrays are merged
at startup by `ExportDeleteHelper.addExportDefinitions(...)` (`GTStartUp`): library tables in
`grafiosch/exportdelete/ExportDeleteHelper.exportDefinitions`, application tables in
`grafioschtrader/exportdelete/MyDataExportDeleteDefinition.exportDefinitions`.
`ExportDefinitionCoverageTest` (`grafioschtrader-server`, test database) fails for a table that is in
no array and not in its omission list, and for every non-cascading foreign key to `user` / `tenant`
that no definition resolves (owner column → `DELETE_USE`, `created_by` →
`CHANGE_USER_ID_FOR_CREATED_BY`, any other column → a `DELETE_USE` statement naming table and column).

| Entity kind | `TENANT_USER` | usage flags |
|-------------|---------------|-------------|
| tenant-private (`TenantBaseID`) | `ID_TENANT` | `EXPORT_USE \| DELETE_USE` |
| user-private (`UserBaseID`) | `ID_USER` | `EXPORT_USE \| DELETE_USE` |
| child reached only through its parent | `NONE` + join SQL | `EXPORT_USE \| DELETE_USE` |
| shared reference data | `NONE` | `EXPORT_USE \| CHANGE_USER_ID_FOR_CREATED_BY` |
| derived / rebuilt on import | — | omit, with the reason in `ExportDefinitionCoverageTest.OMITTED_TABLES` |

The array position is the foreign-key order in both directions: `MySqlExportMyData` walks it forward
(parent first, so the re-import holds), `MySqlDeleteMyData` walks it backwards (children first).

**2. Every user-writable entity must be bounded by a limit key.** Limits live in the `entity_limit`
table (GitHub issue #206). `LimitType.MAX` caps how many rows may exist and is **registered
explicitly** in `grafioschtrader/config/LimitKeyConfig.java`; `LimitType.DAY_CUD` / `DAY_READ` cap
operations per user per day and are **derived** — every concrete `BaseID` entity that is neither
`TenantBaseID` nor `AdminEntity`, so an ordinary shared entity needs no registration, only a seed
row. A key with no row resolves as *unlimited*.

A `TenantBaseID`, or a resource that does not extend `UpdateCreate`, never reaches
`checkDailyLimitOnCRUDOperations` and must call `DailyLimitService.check` / `.log` at its own write
site. A `MAX` default must be seeded with the same literal in the production migration **and** in
`src/test/resources/db/migration/test/V4__seed_entity_limits.sql`, or `EntityLimitSeedGuardTest`
fails the build.

**The full checklist — including scopes, pseudo entity names, NLS keys and the runtime
`IExportMyDataAddon` escape hatch — is the `new-entity` skill (`.agents/skills/new-entity/SKILL.md`).
Read it whenever an entity or table is added.**

## Globalparameters: Adding New Entries

When inserting a new row into the `globalparameters` table via a Flyway migration, always consider whether the value needs **validation rules**. The `input_rule` column stores a DSL string that the UI enforces when an admin edits the parameter.

### Supported Rules

| Rule | Syntax | Example |
|------|--------|---------|
| Minimum value | `min:N` | `min:5` |
| Maximum value | `max:N` | `max:40` |
| Allowed values | `enum:N1,N2,N3` | `enum:1,7,12,365` |
| Regex pattern | `pattern:REGEX` | `pattern:^[A-Z]{3}=[0-8](,[A-Z]{3}=[0-8])*$` |

Rules can be combined with commas: `min:5,max:40`.

### Flyway INSERT Pattern

```sql
DELETE FROM globalparameters WHERE property_name = 'g.my.param';
INSERT INTO globalparameters (property_name, property_int, changed_by_system, input_rule)
  VALUES ('g.my.param', 30, 0, 'min:5,max:40');
```

### Backend Constant + Accessor Pattern

Each globalparameter also needs:

1. **Constants** in `GlobalParamKeyBaseDefault` (or `GlobalParamKeyDefault`):
   ```java
   public static final String GLOB_KEY_MY_PARAM = PREFIX + "my.param";
   public static final int DEFAULT_MY_PARAM = 30;
   ```

2. **Accessor method** in `GlobalparametersJpaRepositoryCustom` + `Impl`:
   ```java
   int getMyParam();
   // Impl:
   return globalparametersJpaRepository.findById(GlobalParamKeyBaseDefault.GLOB_KEY_MY_PARAM)
       .map(Globalparameters::getPropertyInt).orElse(GlobalParamKeyBaseDefault.DEFAULT_MY_PARAM);
   ```

3. **NLS keys** in `grafiosch-base/src/main/resources/i18n/messages.properties` and `messages_de.properties` matching the property name (e.g., `g.gnet.connection.timeout=GTNet connection timeout (seconds)`).

### Selection out of a Fixed Set of Names

A parameter whose value is a comma-separated selection (data sources such as `gt.sector.sources`) gets no pattern:
`input_rule` holds 100 characters. Register its names in `GlobalparameterListConfig`; the global settings then offer a
multiple selection and saving refuses other names. Every name needs an NLS key in upper case. An empty value means
"nothing selected" and must never fall back to the default, only a missing row does
(`GlobalparametersService.selectedNames`). Read the value on each use, so that a change applies without a restart.

## Select/Dropdown Options — Backend Is the Authority

**IMPORTANT**: All option lists used in frontend dropdown/select controls **must be defined and served by the backend**. The frontend must **never** hardcode option lists that need validation. This ensures:

1. **Backend validation**: The backend can reject invalid values that bypass the UI (e.g. direct API calls)
2. **Single source of truth**: Option lists are maintained in one place
3. **Consistency**: Frontend and backend always agree on valid values

### Pattern

1. **Define the options in the backend** — either as a static list, an enum, or from a database query. Use `ValueKeyHtmlSelectOptions` (from `grafiosch-base`) as the DTO.

2. **Expose via a REST endpoint** returning `List<ValueKeyHtmlSelectOptions>`:
   ```java
   @GetMapping(value = "/options", produces = APPLICATION_JSON_VALUE)
   public ResponseEntity<List<ValueKeyHtmlSelectOptions>> getOptions() {
     return new ResponseEntity<>(OPTIONS_LIST, HttpStatus.OK);
   }
   ```

3. **Validate on save/submit** — check incoming values against the valid set:
   ```java
   if (!VALID_CODES.contains(request.getCode())) {
     throw new DataViolationException("field.name", "gt.error.invalid.code", null);
   }
   ```

4. **Frontend fetches options** from the endpoint and populates `configObject.fieldName.valueKeyHtmlOptions`.

### Existing examples

- **Currencies**: `GlobalparametersGTResource.getCurrencies()` → frontend `GlobalparameterGTService.getCurrencies()`
- **Asset subcategories**: `AssetclassResource.getSubcategoryForLanguage()` → frontend `AssetclassService.getSubcategoryForLanguage()`
- **Swiss cantons**: `TaxDataResource.getCantons()` → frontend `TaxDataService.getCantons()`

## Validation Placement — `saveOnlyAttributes`, Not Resource

**IMPORTANT**: Custom pre-persist validation for an entity (cross-field checks, referential integrity beyond a foreign-key constraint, tenant limits, "locked-when-used" rules, etc.) belongs in `*JpaRepositoryImpl.saveOnlyAttributes(...)`, **not** in the `*Resource` class.

### Why

- All CUD paths (REST create/update, bulk import, programmatic save) funnel through `saveOnlyAttributes`. Validation there cannot be bypassed by alternative entry points.
- A Resource override of `create()` / `update()` only protects the REST path. Anything that calls the repository directly (imports, scheduled jobs, internal services) silently skips it.
- Keeps Resources thin and uniform with `UpdateCreateDeleteAuditResource` / similar base classes — overriding `create`/`update` purely to inject validation is an anti-pattern here.

### Pattern

```java
@Override
public MyEntity saveOnlyAttributes(MyEntity entity, MyEntity existingEntity,
    Set<Class<? extends Annotation>> updatePropertyLevelClasses) throws Exception {
  validateMyRules(entity, existingEntity);
  return RepositoryHelper.saveOnlyAttributes(myJpaRepository, entity, existingEntity,
      updatePropertyLevelClasses);
}

private void validateMyRules(MyEntity entity, MyEntity existingEntity) {
  if (badCondition) {
    throw new DataViolationException("field.dotted.key", "gt.my.error.key", new Object[] { /* args */ });
  }
}
```

Field key and message key conventions follow the **DataViolationException Field Parameter Rule** section above.

### Examples

- `StandingOrderJpaRepositoryImpl.validateStandingOrder(...)` — valid_from/valid_to ordering, transaction-type-per-subclass, units-xor-amount, day/month-required-per-repeat-unit.
- `AlgoAssetclassJpaRepositoryImpl.validateMutualExclusivity(...)` — name XOR assetclass.
- `SecurityaccountJpaRepositoryImpl` — trading-period overlap, transaction-conflict checks.
- `RiskFreeRateMappingJpaRepositoryImpl.validateCurrencyMatch(...)` — posted currency must match the underlying security's ISO currency.

The **Transaction Processing** section below is the canonical, fully-elaborated case of this rule.

## Transaction Processing — Always Route Through TransactionJpaRepositoryImpl

**IMPORTANT**: When creating or saving `Transaction` entities programmatically, **never** call `transactionJpaRepository.save()` directly. Instead, use the methods on `TransactionJpaRepositoryCustom` / `TransactionJpaRepositoryImpl`:

- **Security transactions** (ACCUMULATE, REDUCE, DIVIDEND, FINANCE_COST): Use `saveOnlyAttributes(transaction, existingEntity, updatePropertyLevelClasses)`.
- **Cash account transfers** (WITHDRAWAL + DEPOSIT pair): Use `updateCreateCashaccountTransfer(cashAccountTransfer, cashAccountTransferExisting)`.
- **Bulk imports**: Use `saveOnlyAttributesFormImport(transaction, existingEntity)`.

These methods enforce critical business rules that `JpaRepository.save()` bypasses:
- **closedUntil check** — rejects transactions dated within a closed period
- **Trading period validation** — ensures the instrument type is allowed in the security account at the transaction date
- **Overdraft check** — prevents negative cash account balances when borrowing is not enabled
- **Units integrity** — validates that selling does not exceed held units
- **Holdings adjustment** — updates `hold_securityaccount_security` and `hold_cashaccount_balance` / `hold_cashaccount_deposit` tables
- **Currency pair validation** — verifies exchange rates against historical data
- **Cash account amount validation** — recalculates and verifies the cash account impact

System security actions use direct saves so the action date can fall within a tenant's closed period. The table below lists the sanctioned bypasses and their holdings compensation.

### If you must bypass it, schedule a rebuild

The `hold_*` tables are only maintained by `TransactionJpaRepositoryImpl`. Nothing else reconciles them: `REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT` is **not** on a cron — `ExecuteStartupTask` only enqueues it when the `task_data_change` table is empty, i.e. on a fresh database restored from an export. A bypassing write therefore corrupts the hold tables permanently unless it compensates.

Any code path that writes the `transaction` table without going through `saveOnlyAttributes` / `saveOnlyAttributesFormImport` / `updateCreateCashaccountTransfer` / `deleteSingleDoubleTransaction` **must** enqueue a rebuild for the affected tenant:

```java
taskDataChangeJpaRepository.save(new TaskDataChange(TaskTypeExtended.REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT,
    TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now().plusMinutes(1), idTenant,
    Tenant.class.getSimpleName()));
```

Schedule it, do not call the rebuild inline: it has to run after the current transaction has committed so that it sees the rows that were just written.

A caller without a user in the security context, such as a background task, needs no bypass: it deletes through `deleteSingleDoubleTransactionOfTenant(idTenant, idTransaction)`, which has the same guards and holdings maintenance as `deleteSingleDoubleTransaction`, and `saveOnlyAttributes` already takes the tenant from the transaction.

The daily total value in `hold_daily_total` (GitHub issue #270) is derived from the hold tables and follows them through `HoldDailyTotalMarker`, which is called where they are written — `HoldCashaccountBalanceJpaRepositoryImpl.adjustCashaccountBalance` for every transaction path, and the full rebuild, currency change, split rebuild and changed-exchange-rate deposit tasks. A bypass that schedules the rebuild above is therefore covered without further work; a new path writing the hold tables in some other way must call `HoldDailyTotalMarker.markDirty(idTenant, fromDate)` (or `markDirtyInFull`) itself.

Sanctioned bypasses and why they are safe:

| Path | Why it bypasses | Compensation |
|------|-----------------|--------------|
| `IsinChangeApplyService.apply` / `reverse` | bulk reassign + system SELL/BUY pair or link of the user's own, must ignore closedUntil | `SecurityActionSupport.scheduleRebuild` in the booking transaction |
| `SpinOffApplyService.apply` / `reverse` | validates the entitlement and books or removes the three cash-neutral legs as one system action, or links the user's own bookings (only `id_security_action_app`, no role), independent of closedUntil | `SecurityActionSupport.scheduleRebuild` in the booking transaction |
| `MergerApplyService.apply` / `reverse` | books sale, purchase and fraction of a merger dated on the action day, or links the user's own pair, independent of closedUntil | `SecurityActionSupport.scheduleRebuild` in the booking transaction |
| `AlgoReplaySecurityActionBooking.bookIsinChange` / `bookSpinOff` / `bookMerger` | books the legs of an ISIN change, a spin-off or a merger into a simulation environment during a replay, on the action date even when it is no trading day | rebuilds the security and cash holdings of the environment in the booking transaction, because the next step of the replay day reads them |
| `SecurityActionService.reverseTransfer` | must break the `connected_id_transaction` cycle before deleting | schedules the rebuild |
| `TransferDividendToTransactionTest` (unofficial task) | bulk generation from the dividend table | schedules the rebuild |
| `TransactionJpaRepositoryImpl.updateTaxableInterest` / `applyExDatesFromTaxData` | only `taxable_interest` / `ex_date` change | none needed — neither column feeds a hold table |

`SecurityActionSupport.scheduleRebuild` postpones a rebuild of the tenant that still waits instead of adding a second one,
so the steps of a chain lead to one rebuild. A running one never counts, it may have read the transactions before.

`scripts/check-hold-tables.mjs` verifies the three hold tables against the `transaction` table read-only and is the way to confirm a new bypass did not desynchronise anything.

## Interface Projections Are Slow in Hot Loops

A Spring Data interface projection is a JDK proxy: every getter call runs through AOP interceptors and
reflection. For a value read once per row that does not matter. For rows that a calculation reads many times
(price series of indicators, alerts, simulations) it dominates: the watchlist indicator tab took 6.4 s instead
of 1 s for 115 securities until `HistoryquoteJpaRepository.IndicatorQuote` became a record filled from
`Object[]` rows. Return `List<Object[]>` from such a native query and copy each row once into a record (or use
entities), never hand the projection itself to the calculation.

## Common Annotations for Native Queries

```java
@Transactional      // Required for modifying queries
@Modifying          // Indicates UPDATE/DELETE operation
@Query(nativeQuery = true)  // Uses SQL from jpa-named-queries.properties
```

## Dynamic Form Definitions — Entity Annotations Drive the Frontend Form

To avoid duplicating field constraints (max length, required, ranges, regex) in the Angular forms,
input forms can be generated entirely from the entity's annotations. The backend is the single
source of truth.

### How to expose an entity's edit form

1. **Mark each input field with `@DynamicFormField`** (`grafiosch.common.DynamicFormField`):
   - `uiOrder` — comma list of `dialogId.position` tokens. `"1.3"` = position 3 of dialog 1;
     `"1.4,2.1"` = position 4 of dialog 1 **and** position 1 of dialog 2. A bare number is a
     position in dialog 1. The serving endpoint filters by dialog id and sorts by position.
   - `helps` — optional `DynamicFormPropertyHelps` (EMAIL, PASSWORD, SELECT_OPTIONS, PERCENTAGE).
   - `labelKey` — optional explicit NLS key; omit to let the frontend derive it (HeqF).
   The presence of the annotation selects the field; the **constraints still come from the standard
   Bean Validation annotations** on the same field.

2. **Declare the constraints with Bean Validation** — these now propagate to the frontend:
   `@NotNull`/`@NotBlank` (required), `@Size` (string length), `@Min`/`@Max`,
   `@DecimalMin`/`@DecimalMax` (numeric bounds), `@Pattern` (regex), `@AfterEqual` (minimum date),
   `@Future` (future date). Inherited fields are included —
   `DynamicModelHelper.getFormDefinitionOfEntityClass()` walks the whole class hierarchy.
   - **Numeric precision**: `@Digits(integer, fraction)` is honoured **only on integer columns**. On a
     `Double`/`Float` column Hibernate derives a SQL *scale* from `@Digits` and startup fails with
     *"scale has no meaning for SQL floating point types"* — and since GT has no decimal columns at all
     (see *Numeric Types — `double`, Never `BigDecimal`*), every fractional field is affected. Put the
     precision on the form annotation instead:
     `@DynamicFormField(uiOrder = "…", integerLimit = 3, fractionLimit = 4)`.

3. **Register the entity in the allow-list** so it can be requested by name. Add it in the
   application layer (e.g. `grafioschtrader.config.FormDefinitionConfig`) via
   `FormDefinitionRegistry.register(MyEntity.class)`. The endpoint never reflects an arbitrary
   client-supplied class name — only registered entities are served. Keep the registration in the
   `grafioschtrader-*` layer so `grafiosch-base` stays free of application references.

### Endpoint

`GET /globalparameters/formdefinition/{entityName}?dialog={n}` (default `dialog=1`) returns a
`ClassDescriptorInputAndShow` whose ordered `FieldDescriptorInputAndShowExtendedEntity` list the
frontend turns into a form. Class-level `@DateRange` is included as a cross-field constraint.

### Reference implementation

`Cashaccount` / `Securitycashaccount` (annotated fields) + `CashaccountEditComponent`
(`getEntityFormDefinition('Cashaccount')` → `createFieldsFromClassDescriptorInputAndShow`).

## GTNet Datasets — Exchanging Further Data with Peers

New data between installations travels as a **dataset**: a named, versioned question with a typed answer over the message
codes 55 and 56. Do not add a message code, a handler or sending code for it. `security-action` is the reference
(`SecurityActionDatasetV1`, `SecurityActionDatasetProvider`, `SecurityActionPeerService`), `equity-sector` the one
with a kind and an agreement of its own (`EquitySectorDatasetV1`, `EquitySectorDatasetProvider`,
`GTNetSectorExchangeService`), `fund-inventory` with `fund-composition` the one for a large payload: the peers first
state what they have, and the composition is requested only where no local source supplies usable holdings
(`GTNetFundExchangeService`, `SharedFundCompositions`). An offer of a peer enters the load as a
`PeerCompositionConnector`, which is no bean and belongs to one `SectorLoadRun`, so parallel loads never share it. Rank,
dates and replacement rules stay in `SectorPublicationPolicy`, the checks of a received composition in
`PeerCompositionValidator`. Its equities carry identifiers and no sector, its bond issuers only their key, so that data
of a peer never changes an issue or issuer another fund uses. Sector data leaves an installation field by field, each
only if its own source is in `gt.sector.gtnet.share.sources` (`SectorShareSources`); a new field therefore needs a
stored source, as `equity_issue.name_source` is for the name.

`security-state` states what an installation has stored for many securities at once: exchange, connectors, distribution
frequency, end and the mark without price data. The search for defect corrections asks for it
(`SecurityStateDatasetProvider`, `SecurityStatePeerService`). A statement is never a proof there: the consumer tests it
with its own connectors, and "no answer" stays distinct from "not known".

`security-dividend` carries the complete past dividends of a security, with a kind and an agreement of its own
(`SecurityDividendDatasetProvider`, `SecurityDividendPeerService`). Its rows are stored as `CreateType.PEER_CREATED`,
only without a working dividend connector (`Security.hasWorkingDividendConnector`), and never change an own row. A
dividend of a peer is never sent, counted in the metadata or used to confirm a connector. `DividendMatcher` decides
whether two sources mean the same payment; do not compare ex-dates alone.

`generic-connector` carries the definition of a generic connector an administrator has offered
(`GenericConnectorDatasetProvider`, `GenericConnectorPeerService`), with a kind and an agreement of its own. Name,
description, token configuration and API key never travel. `ConnectorDefinitionExchange` builds the normalised content
from the same `ConnectorDraft` the MCP tools use, and its fingerprint decides whether an offer still stands. A new field
of `ConnectorDraft` therefore also needs its place in `GenericConnectorDatasetV1`, or a second version of it when a peer
must not ignore the field; without it an update from a peer resets the field silently.

1. Define the payload records and one `GNetDataset` constant (name, version, exchange kind). Reuse an existing kind unless
   an administrator should be able to share the data separately; a new kind keeps `requiresGrant() = true`.
2. Supply it with a bean implementing `IGNetDatasetProvider`. It is registered and announced at startup and sees only the
   query, never the peer. It bounds its own rows per entry.
3. Ask with `GNetDatasetClient` and one `GNetDatasetSession` per run. `ask` never throws because of a peer, and a failure
   never deletes data of an earlier answer.

Rules for every payload:

- **Natural keys only** (ISIN and currency, MIC and symbol, ISO codes). A database id never travels.
- **Nothing private.** A private entry is neither sent nor asked for, and is answered like an unknown one.
- **Own data only.** What came from a peer is never passed on.
- **Enums as `String`** in the payload records. A typed enum makes Jackson reject the whole answer of a newer peer.
- **No free text of a user**; a note may name persons or peers.
- **The consumer checks everything**, including the size of lists, and prefers a usable local source.
- An additional optional property keeps the version. A changed meaning, a removed or a new mandatory property is a new
  version with its own payload records and a second provider.

## MCP Server for AI Assistants — Tools, Switches and OAuth

The MCP server (`grafioschtrader.mcp`, GitHub issues #284 and #330) reads, and its only writes are standalone
security alerts (price, position, price change) and their deletion — an alert sends messages and never books. It can
also try the draft of a generic connector, which stores nothing, and save it as an inactive connector, and check and save import templates and
trading calendar rules with the rights the user has in the dialogs. Bookings and every other change of portfolio data
stay out of reach of an assistant.

- **Every tool has a scope in `McpToolScopes`** (`READ` / `WRITE` / `WRITE_EXTERNAL`; a name missing from the map
  requires the last). The scopes are levels, each includes the ones before (`AccessTokenScope.includes`).
  `WRITE_EXTERNAL` (OAuth `mcp.external`) is for a tool that calls an address the client names or saves data every user
  of the installation sees. `McpScopeFilter` refuses a call the token's scope does not include with HTTP 403 `insufficient_scope` before the tool runs, and
  `McpToolExecutor.execute(name, requiredScope, …)` checks again before any limit is spent. A new tool needs its
  entry there. A token above READ lives at most 90 days (`UserAccessToken.MAX_WRITE_EXPIRES_IN_DAYS`); OAuth grants
  WRITE and WRITE_EXTERNAL only when their consent checkboxes are ticked (`OAuthAuthorizeResource.grantedScope`),
  never for a read-only home tenant.
- **Alert tools go through `McpAlertToolService`**, which locks the tenant (`lockMonitoringTenant`) and runs its
  create methods under READ COMMITTED, so two identical concurrent calls return one alert. Each call counts against
  the `AlgoSecurity` / `AlgoStrategy` daily limit like a UI save.
- **`check_generic_connector` only translates**; the check itself is `ConnectorDraftCheckService` in
  `grafioschtrader.connector.instrument.generic`, which knows no MCP. A draft arrives as `Map` and goes through the
  strict `ConnectorDraftReader`, because a typed parameter would lose unknown fields silently;
  `McpSecurityConfig.describeDraft` publishes the schema of `ConnectorDraft` and `ConnectorTestCase`. A new field of
  `GenericConnectorDef` / `GenericConnectorEndpoint` that a draft may set therefore needs an entry in `ConnectorDraft`
  and in `ConnectorDraftValidator`. Provider text leaves the check only as `untrustedContent.bodySnippet`, never in a
  finding or the log. Each check spends the daily budget `ConnectorDraftCheck`; a draft with an API key sends nothing.
- **`create_generic_connector_draft` saves through `ConnectorDraftService`**, with the limits of the user interface. The
  connector stays inactive and `gtNetSendAllowed` false. `get_` / `update_generic_connector_draft` read and replace it
  only while `StoredConnectorDraft.requireChangeable` allows it: own, inactive, never delivered a price, and without a
  setting `ConnectorDraft` cannot express. A new field of a draft therefore also needs its entry in
  `StoredConnectorDraft.toDraft`, otherwise an update resets it. No tool activates or deletes a connector.
- **The trading calendar rule tools only translate**; `grafioschtrader.calendar` knows no MCP.
  `TradingCalendarRuleSetCheckService` compares a draft with the closing days the client says an exchange published, GT
  opens no address. Its `checkHash` covers the draft, the published years, the version of the stored set, the changed
  closing days and the affected exchanges. `TradingCalendarRuleSetSaveService` repeats the check after it has locked the
  set with all sets it will extend, and refuses another hash, so nothing is saved the user did not agree to. A new field
  of a rule needs its text in `tradingcalendar/guide-rules.md`; `CalendarRuleGuideTest` fails without it.
- **Tools are registered explicitly.** `spring.ai.mcp.server.tool-callback-converter=false` also disables the
  `@McpTool` spec factory, and the annotation scanner is off, so a tool exists only if it is a method of
  `GTMcpReadTools`, `GTMcpAlertTools`, `GTMcpConnectorTools`, `GTMcpImportTemplateTools`, `GTMcpCalendarRuleTools` or
  `GTMcpHelpTools` — `McpSecurityConfig.gtMcpToolSpecifications` builds the list with `SyncStatelessMcpToolProvider`. No other bean may become a public tool. The stateless endpoint path is
  `spring.ai.mcp.server.streamable-http.mcp-endpoint`, not a `stateless.*` property.
- **The help tools read only the documentation index** (`grafioschtrader.mcp.help`), the `helpindex.json` per language
  that the gt-user-manual build publishes (`layouts/home.helpindex.json` there; its format is a contract with every
  installed version). `read_help` returns a page of that index and never fetches an address a client names. After a
  change of `HelpSearchIndex`, run `HelpSearchIndexTest` with `-Dhelp.index.dir=<public directory of a manual build>`.
- **Every tool runs through `McpToolExecutor`** (rate buckets, one heavy report per user, daily budget `McpToolCall`)
  and resolves every instrument id through `McpInstrumentAccess`. A token always reads the user's home tenant; never
  take a tenant from a tool argument. Tool errors are tool results with a `McpErrorCode`, not HTTP errors.
- **Two switches.** `gt.use.mcp` (application.yaml, default true) only loads the code and derives
  `g.use.accesstoken`. The administrator opens the server with the global parameter `gt.mcp.use` and sets
  `g.public.base.url`; both are read per request (`McpAvailability`, the library asks through
  `AccessTokenAvailability`). A test that needs the server open uses `McpTestSwitch`, which writes the rows with JDBC
  and evicts the `Globalparameters` second-level cache.
- **OAuth is GT's own small authorization server** in `grafioschtrader.mcp.oauth`, not Spring Authorization Server:
  that one lacks refresh for public clients, `resource` (RFC 8707), `iss` (RFC 9207) and Client ID Metadata
  Documents, puts the metadata of a path issuer in the wrong place, and opens `client_credentials`, introspection,
  JWKS and DPoP by default. Clients register only by Client ID Metadata Document; there is no dynamic client
  registration. Do not add `spring-security-oauth2-authorization-server`.
- **Tokens are stored as SHA-256 hashes** in `user_access_token` and are never exported (`DELETE_USE` only).

## Sign-in Methods — Credentials, Sessions and Second Factor

Password reset, passkeys and the authenticator app (TOTP) live in the library (GitHub issue #301). Every account keeps
its password; passkey and TOTP are additions.

- **Every credential write goes through `CredentialChangeService`**: locked fresh user, READ COMMITTED,
  `UserJpaRepository.incrementAuthVersion`, pending `user_password_reset` invalidated, notice through
  `SecurityNoticeService` (AFTER_COMMIT). Never save the security-context user. The JWT claim `av` carries
  `user.auth_version`, so the increment ends every other session; the own-account resource returns the replacement
  token after commit with `JwtTokenHandler.createTokenForUser(user, minutes, overrideIdTenant, authVersion)` so a
  switched tenant survives. Renaming a passkey and spending a code do not change the version.
- **A reset by mail leaves TOTP, recovery codes and passkeys alone** — only an administrator removes a lost second
  factor (`DELETE /api/useradmin/{idUser}/secondfactor`, never for the own account).
- **Wrong proofs count in `ProofAttemptService` per user**, never toward the address block of
  `LoginAttemptServiceIpAddress`; a missing code is a question, an undecryptable secret an operating fault, neither
  counts. A code is spent by a conditional `UPDATE`; only a changed row is a valid code.
- **WebAuthn goes through `Webauthn4JRelyingPartyOperations` from own REST resources**, not the `http.webAuthn()` DSL,
  whose filters keep the challenge in the `HttpSession`. User verification is forced to `REQUIRED`. The relying
  party comes from `g.public.base.url` (DNS name only); `g.webauthn.additional.origins` accepts only origins on the
  same host, for the Angular dev servers.
- **Challenge store, proof counters and request buckets are in memory** and assume one JVM per database.

## Web Push — Sending, Keys and Subscriptions

Web Push to the `gt-mobile` PWA (GitHub issue #328) lives in the library package `grafiosch.webpush`; only the alarm
delivery is application code.

- **No web push library and no BouncyCastle.** RFC 8291 encryption (`WebPushCrypto`) and the VAPID token of RFC 8292
  (`VapidJwt`) use JDK crypto and the Nimbus library already on the class path.
- **The VAPID private key lives in `web_push_vapid_key`, encrypted with the Jasypt encryptor**, never in
  `globalparameters`: `nv.bat` dumps the `g.` rows into the test data and the library baseline, and
  `GET /api/globalparameters` returns them all. A key that cannot be decrypted pauses push (`KEY_UNAVAILABLE`) and
  keeps key and subscriptions; only the administrator endpoint `DELETE /api/webpush/admin/vapidkey` rotates it.
- **Push is a nullable flag beside `MessageTargetType`** (`mail_setting_forward.push_notification`), not a further
  enum value; resolve it only through `MailSendForwardDefaultBase.effectivePush`. Alarms are pushed by the durable
  `AlgoAlarmDeliveryService` (per-device progress, retry of pending devices only, topic per alarm, no push after
  24 h); all other messages by `WebPushAsyncSender` from `SendMailInternalExternalService`, fire and forget.
- **A subscription is removed only by `404`/`410`, the user, a password reset by mail
  (`CredentialChangeService`) or a key rotation** — never by a transient failure. A sign-in only confirms a
  subscription; only an explicit activation on the device creates or takes one over. Demo accounts are refused.
- **Endpoints must pass `WebPushEndpointPolicy`** (allow-list `g.webpush.allowed.hosts`, host normalised), the guard
  against server-side request forgery. Tests replace only the network call with `RecordingWebPushTransport` from
  the shared test fixture, installed with `@TestBean`.
