# Renaming the GTNet Library Layer from `gt_net` / `GTNet` to `g_net` / `GNet`

**Code baseline:** backend 0.40.3, highest Flyway script `V0_40_3__performance_benchmark.sql`; test migrations
`V1`–`V4` in `db/migration/test` (`V21__performance_benchmark.sql` applied in `grafioschtrader_t`); library baseline
up to `V0_10_5__sign_in_methods.sql`.

The peer network is implemented in the reusable libraries `grafiosch-base`, `grafiosch-server-base` and
`frontend/src/app/lib/gnet`, yet its tables, packages, classes and files carry the application prefix `gt`. Every
application built on the libraries — Graflandlord today — therefore inherits tables named `gt_net_*` and classes named
`GTNet*`. The configuration already follows the layer rule of `backend/CLAUDE.md` (`g.gnet.*` global parameters,
`frontend/src/app/lib/gnet`); the persistence and the code do not. This specification renames the library-owned
identifiers to `g_net` / `GNet` without changing the protocol between instances, the name users see, or the
Grafioschtrader-owned part of the network.

## 1. Decisions

| Topic | Decision |
|---|---|
| What is renamed | Identifiers that express layer ownership and are owned by the library: tables, columns, constraint and index names, Java packages, Java types, methods, fields, TypeScript files, classes and component selectors, persisted entity names. |
| Grafioschtrader-owned part | Unchanged. Its tables (`gt_net_lastprice`, `gt_net_historyquote`, `gt_net_instrument*`, `gt_net_security_imp_*`, `gt_net_supplier_detail_hist`, `gt_net_supplier_detail_last`), its classes (`GTNetLastprice`, `GTNetMessageCodeType`, `GTNetSecurityImpHead`, `GTNetSupplierWithDetails`, …), its constraint names, its frontend module `frontend/src/app/gtnet` and the suite `GTNetApplicationPeerTestSuite` keep `gt`, which is the correct application prefix. Only what holds a renamed library identifier changes inside them: foreign-key columns, fields that hold a library key or entity, type references (§2, §5.1). |
| Name users see | «GTNet» stays in texts, manual, videos, NLS values, log messages and Javadoc prose that names the network. The manual paths `admindata/gtnet/**` and the help ids stay. |
| Protocol between instances | Frozen. M2M paths, JSON property names on the wire and message codes are identical before and after (§4). Peers on an older version keep working. |
| REST paths of the own frontend | Unchanged (`/api/gtnet`, `/api/gtnetmessage`, `/api/gtnetmessageanswer`, `/api/gtnetdataexport`, `RequestMappings.GTNET*`). |
| REST JSON of the own frontend | Follows the field rename (`gtNetList` → `gnetList`, `idGtNet` → `idGNet`, …). Frontend models, e2e helpers and REST-reading backend tests follow with it (§4.2). |
| Configuration | Unchanged: deployment property `g.use.gtnet` with its bound field `BaseFeatureConfig.gtnet` / `isGtnet()`, global parameters `g.gnet.*` and `gt.gtnet.*`, cron properties. |
| `UPPER_SNAKE` constants | Constant names unchanged: message codes (`GT_NET_PING`, `GT_NET_FIRST_HANDSHAKE_S`, …), task types (`GTNET_SERVER_STATUS_CHECK`, `TaskTypeExtended.GTNET_SECURITY_IMPORT_POSITIONS`, …), `GTNetMessage.GT_NET_MESSAGE_PARAM`, `GlobalSessionNames.GT_NET_LOG_ENABLED`, the `BaseSettings.GT_NET_*_KEY` path segments. Exceptions are the two entity-name constants of §5.2, whose values are class names. |
| NLS keys | Only keys derived mechanically from a renamed identifier are added (§6). Literal keys (`g.gtnet.*`, `id.gtnet.*`, `GT_NET_*`, `GTNET_*`) stay. |
| GTNet SQL export | The file format gets a new marker. A file written before the rename is refused with its own message; it is not translated (§5.3). |
| Application types under `lib/gnet` | The six Grafioschtrader model types in `frontend/src/app/lib/gnet/model/gtnet.ts` move into the application module and keep their names (§5.2). |
| Delivery | One delivery, in the order of §8. A partial rename leaves entities, JSON and tables disagreeing. |

## 2. Database objects

### 2.1 Tables and columns

The library owns eleven tables — the ten `TABNAME` constants under `grafiosch-base/.../grafiosch/entities` plus the
collection table `GTNetMessage.GT_NET_MESSAGE_PARAM`, whose value follows the table while the constant name stays:

| Old | New |
|---|---|
| `gt_net` | `g_net` |
| `gt_net_config` | `g_net_config` |
| `gt_net_config_entity` | `g_net_config_entity` |
| `gt_net_entity` | `g_net_entity` |
| `gt_net_exchange_log` | `g_net_exchange_log` |
| `gt_net_maintenance_window` | `g_net_maintenance_window` |
| `gt_net_message` | `g_net_message` |
| `gt_net_message_answer` | `g_net_message_answer` |
| `gt_net_message_attempt` | `g_net_message_attempt` |
| `gt_net_message_param` | `g_net_message_param` |
| `gt_net_supplier_detail` | `g_net_supplier_detail` |

Columns, in library and Grafioschtrader tables alike, follow the key they hold:

| Old column | New column | Tables |
|---|---|---|
| `id_gt_net` | `id_g_net` | `g_net`, `g_net_config`, `g_net_entity`, `g_net_exchange_log`, `g_net_maintenance_window`, `g_net_message`, `g_net_message_attempt`, `g_net_supplier_detail`, and GT `gt_net_security_imp_gap` |
| `id_gt_net_entity` | `id_g_net_entity` | `g_net_entity`, `g_net_config_entity` |
| `id_gt_net_exchange_log` | `id_g_net_exchange_log` | `g_net_exchange_log` |
| `id_gt_net_maintenance_window` | `id_g_net_maintenance_window` | `g_net_maintenance_window` |
| `id_gt_net_message` | `id_g_net_message` | `g_net_message`, `g_net_maintenance_window`, `g_net_message_attempt`, `g_net_message_param` |
| `id_source_gt_net_message` | `id_source_g_net_message` | `g_net_message` |
| `id_gt_net_message_answer` | `id_g_net_message_answer` | `g_net_message_answer` |
| `id_gt_net_message_attempt` | `id_g_net_message_attempt` | `g_net_message_attempt` |
| `id_gt_net_supplier_detail` | `id_g_net_supplier_detail` | `g_net_supplier_detail`, and GT `gt_net_supplier_detail_hist`, `gt_net_supplier_detail_last` |

The columns `securitycurrency.gt_net_*` (`gt_net_historical_recv`, `gt_net_lastprice_send`, …), `reply_to` and
`id_entity` keep their names.

### 2.2 Foreign keys

Two rules, applied separately. A foreign key is **dropped and re-created** when its column or its referenced table or
column is renamed. Its **name changes** only when the name means the library. Every re-created key keeps its
referential actions exactly; a bare `ADD CONSTRAINT … FOREIGN KEY` without them changes the delete behaviour. The
complete list, taken from `V1__schema.sql` (generated from the developer database):

| Table (new name) | Old constraint | New constraint | Column → reference | Actions |
|---|---|---|---|---|
| `g_net_config` | `FK_GTNetConfig_GTNet` | `FK_GNetConfig_GNet` | `id_g_net` → `g_net` | `ON DELETE CASCADE` |
| `g_net_config_entity` | `FK_GtNetConfigEntity_GtNetEntity` | `FK_GNetConfigEntity_GNetEntity` | `id_g_net_entity` → `g_net_entity` | `ON DELETE CASCADE ON UPDATE CASCADE` |
| `g_net_entity` | `FK_GtNetEntity_GtNet` | `FK_GNetEntity_GNet` | `id_g_net` → `g_net` | `ON DELETE CASCADE` |
| `g_net_exchange_log` | `FK_GtNetExchangeLog_GtNet` | `FK_GNetExchangeLog_GNet` | `id_g_net` → `g_net` | `ON DELETE CASCADE` |
| `g_net_maintenance_window` | `fk_maintenance_window_gtnet` | `fk_maintenance_window_gnet` | `id_g_net` → `g_net` | `ON DELETE CASCADE` |
| `g_net_maintenance_window` | `fk_maintenance_window_message` | unchanged | `id_g_net_message` → `g_net_message` | `ON DELETE CASCADE` |
| `g_net_message` | `FK_GtNetMessage_GtNet` | `FK_GNetMessage_GNet` | `id_g_net` → `g_net` | `ON DELETE CASCADE` |
| `g_net_message` | `FK_GtNetMessage_GtNetMessage` | `FK_GNetMessage_GNetMessage` | `reply_to` → `g_net_message.id_g_net_message` | `ON DELETE SET NULL` |
| `g_net_message_attempt` | `fk_attempt_gtnet` | `fk_attempt_gnet` | `id_g_net` → `g_net` | `ON DELETE CASCADE` |
| `g_net_message_attempt` | `fk_attempt_message` | unchanged | `id_g_net_message` → `g_net_message` | `ON DELETE CASCADE` |
| `g_net_message_param` | `FK_GTNetMessageParam_GTNetMessage` | `FK_GNetMessageParam_GNetMessage` | `id_g_net_message` → `g_net_message` | `ON DELETE CASCADE` |
| `g_net_supplier_detail` | `FK_GtNetSupplierDetail_GTNet` | `FK_GNetSupplierDetail_GNet` | `id_g_net` → `g_net` | `ON DELETE CASCADE` |
| `g_net_supplier_detail` | `FK_GtNetSupplierDetail_SecurityCurrency` | `FK_GNetSupplierDetail_SecurityCurrency` | `id_entity` → `securitycurrency.id_securitycurrency` | `ON DELETE CASCADE` |
| GT `gt_net_security_imp_gap` | `FK_GTNetSecurityImpGap_GTNet` | `FK_GTNetSecurityImpGap_GNet` | `id_g_net` → `g_net` | `ON DELETE CASCADE` |
| GT `gt_net_supplier_detail_hist` | `fk_supplier_detail_hist` | unchanged | `id_g_net_supplier_detail` → `g_net_supplier_detail` | `ON DELETE CASCADE` |
| GT `gt_net_supplier_detail_last` | `fk_supplier_detail_last` | unchanged | `id_g_net_supplier_detail` → `g_net_supplier_detail` | `ON DELETE CASCADE` |

All other constraints on `gt_net_*` tables belong to Grafioschtrader and reference no library object — among them
`FK_GTNetSecurityImpGap_GTNetSecurityImpPos`, `fk_gt_net_sec_imp_head_tenant`, `fk_gt_net_sec_imp_pos_head`,
`fk_gt_net_sec_imp_pos_security`, `FK_GtNetHistoryquote_Instrument`, `FK_GtNetInstrumentCp_Instrument`,
`FK_GtNetInstrumentSec_Instrument` and `FK_GtNetLastprice_Instrument` — and are not touched.

### 2.3 Indexes

`DROP FOREIGN KEY` leaves the supporting index in place, and the re-created key reuses a matching existing index
instead of creating one under the new constraint name. Indexes are therefore renamed explicitly with
`ALTER TABLE … RENAME INDEX`, including those that support a foreign key:

| Table (new name) | Old index | New index | Kind |
|---|---|---|---|
| `g_net_entity` | `UQ_gt_net_entity_kind` | `UQ_g_net_entity_kind` | unique |
| `g_net_entity` | `FK_GtNetEntity_GtNet` | `FK_GNetEntity_GNet` | FK support |
| `g_net_exchange_log` | `FK_GtNetExchangeLog_GtNet` | `FK_GNetExchangeLog_GNet` | FK support |
| `g_net_maintenance_window` | `uk_gt_net_maintenance_window` | `uk_g_net_maintenance_window` | unique |
| `g_net_maintenance_window` | `idx_gt_net_maintenance_window_active` | `idx_g_net_maintenance_window_active` | index |
| `g_net_maintenance_window` | `idx_gt_net_maintenance_window_message` | `idx_g_net_maintenance_window_message` | index |
| `g_net_message` | `uk_gt_net_message_source` | `uk_g_net_message_source` | unique |
| `g_net_message` | `FK_GtNetMessage_GtNet` | `FK_GNetMessage_GNet` | FK support |
| `g_net_message` | `FK_GtNetMessage_GtNetMessage` | `FK_GNetMessage_GNetMessage` | FK support |
| `g_net_message_answer` | `Unique_GtNetMessageAnswer` | `Unique_GNetMessageAnswer` | unique |
| `g_net_message_attempt` | `uk_message_gtnet` | `uk_message_gnet` | unique |
| `g_net_message_attempt` | `idx_attempt_gtnet` | `idx_attempt_gnet` | index |
| `g_net_supplier_detail` | `FK_GtNetSupplierDetail` | `FK_GNetSupplierDetail` | FK support (constraint `FK_GtNetSupplierDetail_GTNet`) |
| `g_net_supplier_detail` | `FK_GtNetSupplierDetail_SecurityCurrency` | `FK_GNetSupplierDetail_SecurityCurrency` | FK support |
| GT `gt_net_security_imp_gap` | `FK_GTNetSecurityImpGap_GTNet` | `FK_GTNetSecurityImpGap_GNet` | FK support |

`gt_net.domainRemoteName`, `idx_attempt_message`, `idx_attempt_pending` and the Grafioschtrader indexes keep their
names. Keys on a primary-key column (`FK_GTNetConfig_GTNet`, `FK_GtNetConfigEntity_GtNetEntity`,
`fk_supplier_detail_hist`, `fk_supplier_detail_last`, `FK_GTNetMessageParam_GTNetMessage`) have no extra index.

No Java code refers to a constraint or index by name, and no view, routine or trigger refers to a `gt_net` table
(`gt_ddl.sql` holds only the triggers `security_ins` / `security_upd`), so the names only have to be consistent among
themselves.

## 3. Persisted entity names

Simple class names are stored as data. After the rename these values point at classes that no longer exist:

| Table.column | Library values to map |
|---|---|
| `entity_limit.entity_name`, `entity_limit.relation_entity_name` | `GTNet`, `GTNetConfig`, `GTNetConfigEntity`, `GTNetMessage`, `GTNetMessageAnswer` |
| `user_entity_change_count.entity_name` | the same set |
| `task_data_change.entity` | the same set |
| `propose_request.entity`, `udf_data.entity`, `udf_data_shared.entity`, `udf_metadata_general.entity` | the same set |

The mapping covers every renamed entity class, also those without rows today (`GTNetEntity`, `GTNetExchangeLog`,
`GTNetMaintenanceWindow`, `GTNetMessageAttempt`, `GTNetSupplierDetail`). The three UDF columns are `varchar(20)`;
`GTNetMaintenanceWindow` (22 characters) cannot occur there and its 21-character successor does not fit either, so the
UDF updates map only the names of at most 20 characters. The UDF columns are not widened. Grafioschtrader entity names
(`GTNetSecurityImpHead`, `GTNetSecurityImpPos`, `GTNetSecurityImport`, …) stay. `entity_limit.uk_relation_entity_name`
is a generated column and follows by itself.

Library entity names also appear as literals, and each follows the class: `BaseSettings.GT_NET` and
`BaseSettings.GT_NET_MESSAGE_ANSWER` (§5.2), calls that pass an entity name as a string, and the `entity_limit` inserts
of `migration-baseline/V0_10_0__init.sql`, which the regeneration of §7 rewrites. The frontend resolves an entity's key
field through `GlobalparameterService.getKeyNameByEntityName()`, fed at login from
`ConfigurationWithLogin.entityNameWithKeyNameList`, which the backend builds from the JPA metamodel; the frontend
constants must therefore equal the new simple class names exactly. `LimitKeyConfig` and `FormDefinitionConfig` register
no library GTNet class. `src/test/resources/db/migration/test/V4__seed_entity_limits.sql` seeds only the
Grafioschtrader names and stays.

## 4. Frozen protocol and the own REST contract

### 4.1 What crosses the instance boundary

A peer must be able to talk to a peer of any earlier version. Nothing that crosses the instance boundary changes:

- **Paths:** `RequestMappings.GTNET_M2M_MAP` (`/m2m/gtnet`) and `GTNET_IDENTITY_M2M_MAP` (`/m2m/gtnetidentity`).
- **Message codes:** `MessageEnvelope.messageCode` is a `byte`; the values and the constant names stay (§1).
- **JSON property names on the wire.** The renamed wire fields carry `@JsonProperty("<old name>")`:

  | Class | Field after rename | `@JsonProperty` |
  |---|---|---|
  | `MessageEnvelope` | `idSourceGNetMessage` | `"idSourceGtNetMessage"` |
  | `MessageEnvelope` | `gnetMessageParamMap` | `"gtNetMessageParamMap"` |
  | `MessageEnvelope` | `sourceGNet` | `"sourceGtNet"` |
  | `GTNetPublicDTO` | `idGNet` | `"idGtNet"` |
  | `GTNetPublicDTO` | `gnetEntities` | `"gtNetEntities"` |

  `GTNetEntityPublicDTO`, `GTNetMessageParam` and the payload and parameter classes under `grafiosch/gtnet/model/msg`
  and in `grafioschtrader` contain no field with the term and keep their JSON unchanged. A renamed class needs nothing,
  because no class name is serialized (`grafiosch/gtnet` uses no `@JsonTypeInfo`). Parameter classes are also filled
  reflectively by Java field name (`GTNetJpaRepositoryImpl` around line 1440, `GTNetMessageContext.java:212`); a field
  of such a class is never renamed, `@JsonProperty` would not protect it.
- **Error codes** in `MessageEnvelope.errorMsgCode` and every NLS key a peer is expected to resolve stay.

The conversion between the REST entity `GNet` and `GNetPublicDTO` is Java code (`GTNetPublicDTO(GTNet)`,
`GTNetServerListImporter`), not a JSON round trip, so the different JSON names of the two classes do not meet.

### 4.2 The own REST contract follows the rename

Everything the own frontend and the own tests exchange over `/api/**` uses the new field names: the entities, and
`GTNetWithMessages` (`gnetList`, `gnetMessageCountMap`, `gnetMyEntryId`, `gnetMaintenanceWindowCountMap`,
`gnetMessageAttemptCountMap`), `MsgRequest` (`idGNetTargetDomain`, `gnetMessageParamMap`), `MultiTargetMsgRequest`
(`idGNetTargetDomains`, `gnetMessageParamMap`), `GTNetMessageAttemptView`, `GTNetExchangeLogTreeDTO`,
`ConfigurationWithLogin.gnetLogEnabled`, and the Grafioschtrader classes that hold a library key or entity
(`GTNetSecurityImpGap.idGNet`, `GTNetSupplierDetailHist.idGNetSupplierDetail`,
`GTNetSupplierDetailLast.idGNetSupplierDetail`, `GTNetSupplierWithDetails.gnet`).

The same property text can sit on both sides — `gtNetMessageParamMap` on the envelope and on `MsgRequest`,
`gtNetEntities` on `GNetPublicDTO` and on the entity `GNet`. A JSON literal in a test is classified by the endpoint it
travels to, not by its text:

| Literal travels to / comes from | Rule | Examples |
|---|---|---|
| `/m2m/gtnet`, `/m2m/gtnetidentity` (envelopes and their replies, payloads) | stays | `SyntheticPeer.java:54, 62, 67, 195`; `GTNetPeerHandshakeWireTest.java:84, 122–126, 157–161, 234–253`; `GTNetPeerIdempotencyTest.java:65–77`; `GTNetPeerEnvelopeLimitTest.java:66–105`; `GTNetPeerProtocolTest.java:23`; `GTNetPeerAuthenticatedProtocolTest.java:218` |
| `/api/**` (requests and responses) | follows | `SyntheticPeer.java:168, 173–175`; `GTNetPeerTestSupport.java:104–120`; `GTNetPeerAuthenticatedProtocolTest.java:36, 141, 157, 170–172, 206–208, 226–227, 256–257, 280, 317, 325`; `GTNetPeerDailyRequestLimitTest`, `GTNetPeerFutureDeliveryTest`, `GTNetPeerPingMetadataTest`, `GTNetPeerResponseRuleTest` and the REST reads of `GTNetPeerHandshakeWireTest.java:259–280` and `GTNetPeerIdempotencyTest.java:114–116` |

The Playwright helpers and specs that read the own REST follow in the same way: `frontend/e2e/lib/gtnet.helpers.ts`,
`frontend/e2e/gtnet/peer.helpers.ts`, `frontend/e2e/gtnet-app/peer.helpers.ts`, the specs `lib/040`, `lib/045`,
`lib/065`, `lib/070`, `gtnet/075`–`gtnet/090`, `gtnet-app/070`, `gtnet-app/075`, and the stub response in
`frontend/e2e/335-signal-form-dialogs.spec.ts:190` (`gtNetList`, `gtNetMyEntryId`). `idGtNetSecurityImpHead` in the
application specs belongs to a Grafioschtrader entity and stays.

### 4.3 Wire guard

The two-peer suites need two running instances. A unit-level guard is added first, before any rename:
`grafiosch-server-base/src/test/java/grafiosch/gtnet/GNetWireFormatTest.java` (created under the old package and moved
with it), with fixtures under `src/test/resources/gnet/` recorded on the unrenamed code and never regenerated as part
of this work. It checks both directions with the application `ObjectMapper` configuration:

- **Out:** a fully populated `MessageEnvelope` (with nested `sourceGtNet` and its entities and a non-empty parameter
  map), a server-list payload (`List<GTNetPublicDTO>`) and one instance of every library payload class are serialized
  and compared with the recorded JSON structurally — property paths, values and JSON types.
- **In:** the recorded JSON is deserialized into the renamed classes with `treeToValue`, the same call as
  `GTNetMessageContext.java:193` and `GTNetResponseValidator.java:54`, and every field is asserted, so a rename that
  lost a property on the read side fails.

Grafioschtrader payload classes contain no renamed field; the mixed-version acceptance run of §9 covers them end to
end.

## 5. Code

### 5.1 Backend

| Old | New |
|---|---|
| package `grafiosch.gtnet` (`grafiosch-base`, `grafiosch-server-base`) and its sub-packages | `grafiosch.gnet` |
| package `grafiosch.integration.gtnet` (`grafiosch-test-integration`), test package `grafiosch.gtnet` | `grafiosch.integration.gnet`, `grafiosch.gnet` |
| test-fixture package `grafiosch.test.gtnet` | `grafiosch.test.gnet` |
| every Java identifier in the three library modules that contains `GTNet`, `GtNet` or `gtNet` **at any position** — types, methods, fields, parameters, locals (105 main and test files named `GTNet*` in `grafiosch-base` / `grafiosch-server-base`, 16 in `grafiosch-test-integration`, plus infix names) | `GNet` / `gnet` per the field rule below |

Infix names fall under the same rule: `AbstractGTNetMessageHandler` → `AbstractGNetMessageHandler`,
`DefaultGTNetResponseResolverConfig` → `DefaultGNetResponseResolverConfig`,
`GNetExchangeLogAggregationAndDelGTNetMessagesTask` → `GNetExchangeLogAggregationAndDelGNetMessagesTask`,
`MessageCodesGTNetwork` → `MessageCodesGNetwork`, `GTNetLibraryPeerTestSuite` → `GNetLibraryPeerTestSuite`, and the
methods of `GlobalparametersJpaRepositoryCustom` (`saveGTNetMyEntryID`, `getGTNetMyEntryID`, `isGTNetEnabled`,
`isGTNetOperational`, `getGTNetConnectionTimeout`, `isGTNetLogEnabled`, `getGTNetLogAggregationConfig`,
`getGTNetMessageDeletionConfig`) → `…GNet…`, with their callers in both applications. Types that already start with
`GNet` keep that prefix; the replacement `GTNet` → `GNet` does not touch them. Identifiers spelled `gtnet` in lower
case (`BaseFeatureConfig.gtnet`, `isGtnet()`) are bound to configuration and stay (§1).

Field names follow one rule that avoids a JavaBeans trap: a property whose name **starts** with the term is spelled
`gnet…` (`gnet`, `gnetEntities`, `gnetMessageParamMap`, `gnetList`), a property that contains it later is spelled
`…GNet…` (`idGNet`, `idSourceGNetMessage`, `idGNetTargetDomain`). A field `gNet` would produce the accessor
`getGNet()`, which Jackson maps to the property `gnet` while the JavaBeans introspector and Spring data binding see
`GNet`.

Grafioschtrader classes keep their names; their imports, type references, columns and fields that hold a library key
or entity change (§4.2).

The rename also reaches every string an IDE refactoring does not:

- `@Table`, `@Column`, `@JoinColumn`, `@CollectionTable`, `@UniqueConstraint`, `@Index` names (§2);
- property paths in strings: `mappedBy = "gtNetEntity"` (`GTNetEntity.java:91`) becomes `"gnetEntity"`, and every
  JPQL path, Criteria attribute name or reflective property access naming a renamed field; Hibernate rejects a stale
  `mappedBy` only at startup, so both hosts are started in §9;
- JPQL in `@Query` strings and named queries, which reference entity names (`SELECT g FROM GTNet g`);
- the keys of the 16 GTNet named queries in `grafiosch-server-base/src/main/resources/META-INF/jpa-named-queries.properties`
  and the library-entity keys in `grafioschtrader-server/.../jpa-named-queries.properties` (`GTNetMessage.*`,
  `GTNetMessageAttempt.*`); a key present in both files stays textually identical in both. Keys of Grafioschtrader
  entities (`GTNetSupplierDetailHist.findOhlPercentagesByEntityKindAndInstrumentIds`) stay; the table and column names
  inside their native SQL follow, and so does the column label `AS idGtNet` → `AS idGNet`;
- native SQL outside the properties files: `GTNetSupplierDetailJpaRepository` (`DELETE FROM gt_net_supplier_detail
  WHERE id_gt_net = ?1` and the `SELECT DISTINCT id_entity` query), and the `JdbcTemplate` strings in
  `GTNetJpaRepositoryImpl` that hard-code columns beside `TABNAME` (`WHERE \`id_gt_net\` = ?` at line 2099,
  `SELECT \`id_gt_net\`, \`domain_remote_name\`` and `row.get("id_gt_net")` at lines 2149–2150); without them the import
  no longer restores `g.gnet.my.entry.id`;
- `logging.level.grafiosch.gtnet*` entries in any properties file;
- `ExportDefinitionCoverageTest.OMITTED_TABLES` (library entries only) and the fixture table of
  `MySqlInsertStatementGeneratorTest`;
- executable strings: `scripts/e2e-test.mjs:794` (`-Dtest=GTNetLibraryPeerTestSuite` → `GNetLibraryPeerTestSuite`;
  line 817 `GTNetApplicationPeerTestSuite` stays);
- Javadoc and comments naming a renamed identifier. Prose naming the network «GTNet» stays.

### 5.2 Frontend library

| Old | New |
|---|---|
| `frontend/src/app/lib/gnet/**/gtnet*.ts`, `*.html`, `*.scss` (34 files) | `gnet*` |
| classes and interfaces `GTNet*` in `lib` (`GTNetSetupTableComponent`, `GTNetService`, `GTNet`, `GTNetConfig`, `GTNetCallParam`, …) | `GNet*` |
| component selectors `gtnet-admin-messages`, `gtnet-config-edit`, `gtnet-config-entity-edit`, `gtnet-config-entity-table`, `gtnet-edit`, `gtnet-exchange-log-tabmenu`, `gtnet-exchange-log`, `gtnet-expanded`, `gtnet-maintenance-window-table`, `gtnet-message-answer-edit`, `gtnet-message-answer-table`, `gtnet-message-attempt-table`, `gtnet-message-edit`, `gtnet-message-treetable`, `gtnet-tabmenu` | `gnet-*` |
| model fields `idGtNet`, `gtNetEntities`, `gtNetList`, `idGTNetTargetDomain(s)`, `gtNetLogEnabled`, … | as in §4.2 |
| entity-name constants `BaseSettings.GT_NET = 'GTNet'`, `GT_NET_MESSAGE_ANSWER = 'GTNetMessageAnswer'` | `G_NET = 'GNet'`, `G_NET_MESSAGE_ANSWER = 'GNetMessageAnswer'` |

`frontend/src/app/lib/gnet/model/gtnet.ts` also holds six Grafioschtrader types: `GTNetExchangeFields` (the
`securitycurrency.gt_net_*` flags), `GTNetSupplierDetailHist`, `GTNetSupplierDetailLast`,
`GTNetSupplierDetailWithSettings`, `GTNetSupplierWithDetails` and `GTSecuritiyCurrencyExchange`. They mirror
`grafioschtrader-common` classes, are used only by `frontend/src/app/gtnet`, and move to
`frontend/src/app/gtnet/model/gtnet-supplier.ts` under their current names. Their fields keep their names except those
that hold a library key or entity (`GTNetSupplierWithDetails.gnet`, `idGNetSupplierDetail`).

The path-segment constants `BaseSettings.GT_NET_KEY`, `GT_NET_SETUP_KEY`, `GT_NET_MESSAGE_ANSWER_KEY`,
`GT_NET_ADMIN_MESSAGES_KEY`, `GT_NET_CONFIG_KEY`, `GT_NET_CONFIG_ENTITY_KEY`, `GT_NET_MESSAGE_KEY` and
`GT_NET_EXCHANGE_LOG_KEY` stay with their values, because they are REST and route paths. Help ids (`HELP_GT_NET_*`)
stay too. `GTNetSetupTableComponent` has no selector; its lazy imports in `frontend/src/app/app.routes.ts:662` and
`frontend/src/grafiosch-host/main.ts:37` and `:159` follow the file rename. The Grafioschtrader module
`frontend/src/app/gtnet` and its selectors (`gtnet-exchange-checkboxes`, `gtnet-security-import-table`,
`gtnet-import-head-select-dialog`, …) keep their names.

Strings that name library files or backend paths follow:

- Playwright specs under `frontend/e2e` that locate a renamed selector (`gtnet-edit .p-dialog`,
  `gtnet-config-entity-table configurable-table`, `gtnet-expanded p-accordion-header`, `gtnet-message-treetable`);
- the dialog inventory in `frontend/src/signal-form.ratchet.spec.ts:54–57` (`gtnet-config-edit`,
  `gtnet-config-entity-edit`, `gtnet-message-answer-edit`, `gtnet-message-edit`);
- the mirror markers read by `frontend/src/enum.mirror.spec.ts`: in `gtnet.message.ts:98` the backend path
  `grafiosch-base/src/main/java/grafiosch/gtnet/GNetCoreMessageCode.java` becomes `…/grafiosch/gnet/…`; the
  Grafioschtrader path and `Mirrored enum: GTNetMessageCodeType` stay. The package reference
  `grafiosch.gtnet.MessageCategory` in `gtnet.protocol.ts:37` follows.

### 5.3 GTNet SQL export and import

The administrative export (`GTNetDataExportResource`, `/api/gtnetdataexport/export` and `/import`) writes real table
and column names, so a file written before the rename addresses objects that no longer exist. The file format moves to
a new marker, and an old file is refused:

- `GTNetExportTables.BASE_EXPORT_HEADER` becomes `"-- GTNET_EXPORT_V2_BASE"`, `GTNetExportTablesGT.EXPORT_HEADER`
  becomes `"-- GTNET_EXPORT_V2"`. The Javadoc of `GTNetExportTablesGT` (lines 27–29) states that a file of the previous
  format is refused.
- `importGTNetConfig` checks for a `-- GTNET_EXPORT_V1` first line before the header check and rejects it with the new
  key `g.gtnet.import.outdated.format` (English and German in `grafiosch-base` `messages*.properties`, e.g. «This file
  was exported by an earlier version and can no longer be imported. Export the data again.»). Any other mismatch keeps
  `g.gtnet.import.invalid.header`.
- `validateImportStatement` no longer tests `statement.contains("gt_net")`. It extracts the backtick-quoted table name
  after `DELETE FROM`, `INSERT INTO` or `UPDATE` — the generator `MySqlInsertStatementGenerator` always quotes it — and
  accepts the statement only when that table is in the active `deleteOnlyTables()` / `exportAndDeleteTables()` of the
  `GTNetExportTables` bean (or the library default list). A Grafioschtrader file thereby accepts its `gt_net_*`
  application tables and the `g_net*` library tables, and nothing else.
- `frontend/e2e/lib/065-gtnet-export-import.spec.ts:65` expects `-- GTNET_EXPORT_V2_BASE`; its refusal test (line 109)
  uploads a statement on `g_net_message_attempt`. A second refusal case uploads a `-- GTNET_EXPORT_V1_BASE` file and
  expects the new message.

## 6. NLS keys

A key is added only when it is derived from a renamed identifier; literal keys stay (§1). The derivations are not the
same on both sides and must be computed per consumer:

| Consumer | Rule | `idGNet` | `idGNetTargetDomains` | `gnetEntities` |
|---|---|---|---|---|
| Backend Bean Validation / `DataViolationException` field keys, `RestHelper.camelCaseToDotSeparated()` (`RestHelper.java:129–130`, splits only lower→upper) | stored key | `id.gnet` | `id.gnet.target.domains` | `gnet.entities` |
| Frontend HeqF / FeqH, `AppHelper.toUpperCaseWithUnderscore()` (`app.helper.ts:140–145`, also splits an upper-case run before upper+lower) | requested key | `ID_G_NET` | `ID_G_NET_TARGET_DOMAINS` | `GNET_ENTITIES` |

`NlsKeyMapper.map()` (`NlsKeyMapper.java:74`) turns a stored `id.gnet` into the client key `ID_GNET`, not `ID_G_NET`,
so one dotted entry cannot serve both sides for these fields. A field label needed by both gets two entries, a dotted
one for the backend and an upper-case one for the frontend. The general helpers stay unchanged.

At the code baseline no label is derived from a renamed library field: the library tables and dialogs use literal keys,
the FeqH columns on `gtNet*` fields (`gtnet-exchange-base.component.ts:101–104`) belong to the Grafioschtrader flags
`securitycurrency.gt_net_*`, and the keys `id.gtnet.message` and `id.gtnet.target.domains` are literals passed to
`DataViolationException` (`GTNetMessageJpaRepositoryImpl.java:181`, `GTNetJpaRepositoryImpl.java:1893`) and stay. The
table above applies to any derived use that appears during the rename.

Entity-name constants produce derived keys today and change them:

- `TableCrudSupportMenu` derives `entityNameUpper = toUpperCaseWithUnderscore(entityName)` (`table.crud.support.menu.ts:99`)
  for its menu, confirmation and `i18nRecord` texts. `gtnet.setup.table.component.ts:302` and
  `gtnet-admin-messages.component.ts:156` pass `BaseSettings.GT_NET` and ask for `GT_NET` today, `G_NET` afterwards;
  `gtnet-message-answer-table.component.ts:74` asks for `GT_NET_MESSAGE_ANSWER` today, `G_NET_MESSAGE_ANSWER` afterwards.
- `gtnet-edit.component.ts:136` passes `BaseSettings.GT_NET.toUpperCase()` as `i18nRecord`. It is changed to
  `AppHelper.toUpperCaseWithUnderscore(BaseSettings.G_NET)` and thereby asks for `G_NET`, like the table.
- `gtnet-message-answer-edit.component.ts:110` derives through `toUpperCaseWithUnderscore(BaseSettings.G_NET_MESSAGE_ANSWER)`
  and asks for `G_NET_MESSAGE_ANSWER`.

New keys `G_NET` and `G_NET_MESSAGE_ANSWER` are added to `backend/grafiosch-base/src/main/resources/i18n/messages.properties`
and `messages_de.properties` with the German and English values of `GT_NET` and `GT_NET_MESSAGE_ANSWER`, so the
interface still reads «GTNet». The old keys stay, because literals still request them:
`gtnet-tabmenu.component.ts:32` (`'GT_NET'`) and the template header in `gtnet-message-answer-edit.component.ts:83`
(`'GT_NET_MESSAGE_ANSWER'`). `G_NET`, whose English and German texts are identical like those of `GT_NET`, gets an
entry in `nls-en-reuse.txt`. `node scripts/nls-tool.mjs check` does not see derived keys, so every GTNet view and dialog
is opened in both hosts and checked for raw keys (§9).

## 7. Database migrations

**Grafioschtrader.** One production migration named after the release that ships it, created once the pom carries that
version: `V<next>__gnet_library_rename.sql` in `grafioschtrader-server/src/main/resources/db/migration/`. It is the only
place where Grafioschtrader's schema changes. Applied scripts — `B0_38_0__baseline.sql`, `V0_27_0__gtnetfirst.sql`,
`V0_28_1__add_param_to_gtnet.sql`, `V0_33_10__More_GTNet_changes.sql` and the other historical GTNet scripts — stay
byte-identical; a search-and-replace across `db/migration` would change applied checksums and also turn `gt_network` in
`V0_18_0__gtnetwork.sql` into `g_network`. The migration is idempotent per the root `CLAUDE.md`:

1. Drop every foreign key of §2.2 inside a procedure that finds them in `INFORMATION_SCHEMA.KEY_COLUMN_USAGE` by table
   and column (or referenced table and column), under the old or the new table and column names. Lookup by column
   instead of by name also catches installations whose constraints were created by historical scripts under other
   names.
2. Rename each table inside a procedure that checks `INFORMATION_SCHEMA.TABLES` for the old name.
3. Rename each column with `CHANGE COLUMN` inside a procedure that checks `INFORMATION_SCHEMA.COLUMNS`, keeping its type,
   nullability, default and `AUTO_INCREMENT`.
4. Rename every index of §2.3 with `ALTER TABLE … RENAME INDEX` inside a procedure that checks
   `INFORMATION_SCHEMA.STATISTICS` for the old name and the absence of the new one (MariaDB ≥ 10.5.2).
5. Re-create the foreign keys of §2.2 under their new names with their exact referential actions, each preceded by
   `DROP FOREIGN KEY IF EXISTS` of the new name.
6. Map the persisted entity names of §3 with `UPDATE … SET col = 'GNet…' WHERE col = 'GTNet…'`.

The same SQL goes into the test location as `src/test/resources/db/migration/test/V22__gnet_library_rename.sql`, numbered
above the highest version applied in `grafioschtrader_t`; `nv.bat` removes it at the release cut when it regenerates
`V1__schema.sql`, `V2__testdata.sql` and `gt_ddl.sql`. `gt_ddl.sql` is generated and never edited by hand.
`V3__null_instance_specific_globalparameters.sql` names `gt_net` and `GTNet*` classes only in comments, which follow.

**Library hosts.** `grafiosch` and `grafiosch_t` are rebuilt from the snapshot in
`grafiosch-test-integration/migration-baseline/` and get no rename migration. After the Grafioschtrader migration has
run on the developer database, `migration-baseline/V0_10_0__init.sql` is regenerated with `backend/g.bat`
(`scripts/export-grafiosch-baseline.mjs` derives the table list from the renamed `TABNAME` constants and reads
`GTNetMessage.GT_NET_MESSAGE_PARAM` from the entity source); the regeneration also rewrites its `entity_limit` inserts.
The hand-written `V0_10_1__portable_e2e_compat.sql` and `V0_10_2__gtnet_message_attempt_outcomes.sql` reference
`gt_net` tables and are edited to the new names; the file name of `V0_10_2` stays, because renaming an applied
migration fails Flyway validation. `scripts/export-grafiosch-baseline.mjs` and `scripts/gtnet-peer-address.mjs` mention
`gt_net` in code or comments and follow.

**Graflandlord.** Its `V0_10_0__init.sql` arrives through `sync-graflandlord.mjs`. Its database holds no data yet and is
dropped and recreated from the new baseline; `V0_10_1__Landlord_DDL.sql` references `gt_net` and is edited in
graflandlord.

User data exports ("export my data") contain no GTNet library table — all of them are in `OMITTED_TABLES` — so no such
file needs a translation on import. The administrative GTNet export is governed by §5.3.

## 8. Order of work

1. `GNetWireFormatTest` with its fixtures, on the unrenamed code (§4.3).
2. Production and test migration (§7); entity mappings (`@Table`, `@Column`, …) to the new names.
3. Java packages, types, methods and fields with the IDE refactoring; `@JsonProperty` on the wire fields of §4.1;
   `mappedBy`, JPQL, named queries, native and `JdbcTemplate` SQL, properties, executable strings and literals by search
   (§5.1); export marker and import validation (§5.3).
4. REST-reading backend tests and Playwright helpers (§4.2).
5. Frontend library files, classes, selectors and fields; move of the six application types; `BaseSettings.G_NET`;
   Playwright selectors, ratchet inventory and mirror markers (§5.2).
6. Derived NLS keys (§6).
7. Baseline regeneration and the hand-written baseline files (§7).
8. Documentation that names renamed identifiers: `CLAUDE.md`, `backend/CLAUDE.md`, `frontend/CLAUDE.md`, the skills
   under `.agents/skills/`, the specifications in `specification/` (`GTNetInstanceIdentity`,
   `GTNetProtocolStartupValidator`, …), and the operator and test guides `docker/README.md:839`
   (`SELECT id_gt_net, domain_remote_name FROM gt_net`), `frontend/e2e/README.md:1720–1723, 1821`
   (`gt_net_config`, `gtNetConfig`, `GTNetLibraryPeerTestSuite`; line 1849 `GTNetApplicationPeerTestSuite` stays) and
   `backend/grafiosch-test-integration/migration-baseline/README.md:104, 168–174`. The sentence in
   `docker/README.md:571` that "export my data" contains no GTNet table stays true and only its table name follows.

## 9. Acceptance

- `mvn clean install -DskipTests` ends without compiler warnings; `mvn test` passes for `grafiosch-base`,
  `grafiosch-server-base`, `grafiosch-test-integration` and `grafioschtrader-server`, including `GNetWireFormatTest`,
  `ExportDefinitionCoverageTest`, `EntityLimitSeedGuardTest` and the NLS guards.
- `npm run build`, `npx ng build grafiosch-host`, `npx tsc -p tsconfig.spec.json --noEmit` and `npm test` pass (the
  first builds only the project `frontend`; Vitest does not type-check the specs).
- Both hosts start against their e2e databases without a Hibernate mapping error.
- `grep -rIn "gt_net\|GTNet\|GtNet\|gtNet"` over `grafiosch-base`, `grafiosch-server-base`, `grafiosch-test-integration`
  and `frontend/src/app/lib` finds only: wire properties in `@JsonProperty`, M2M and REST paths, the literal JSON of
  §4.2 that travels to `/m2m/**`, NLS keys of §1, help ids, the constant name `GT_NET_MESSAGE_PARAM`, the export
  markers, and prose naming the network «GTNet». `GT_NET_*` and `GTNET_*` constants are outside the pattern. The search
  does not cover `grafioschtrader-server`, `frontend/src/app/gtnet`, `frontend/e2e`, `scripts/` or the READMEs; a hit
  there is an error only when it is a renamed library identifier.
- On a copy of the developer database the migration runs twice without error. Afterwards `information_schema` lists no
  library table, column, foreign key or index with an old name; the foreign keys of §2.2 exist with their listed
  referential actions and no duplicate index exists on the same columns; row counts, ids, tokens, `reply_to` links,
  message attempts and `g.gnet.my.entry.id` are unchanged; no row of §3 holds an old library entity name.
- GTNet SQL export and import round-trip in both hosts; a file with a `-- GTNET_EXPORT_V1` marker is refused with
  `g.gtnet.import.outdated.format`.
- Every GTNet view and dialog — server list, entity configuration, messages, admin messages, automatic answers,
  maintenance windows, exchange log, message attempts, supplier details — opens in the Grafioschtrader frontend (4200)
  and the library host (4201) without a raw NLS key, and the entity limits view shows the GTNet entities with their
  labels.
- The two-peer suites `--gtnet-lib` and `--gtnet-app` pass (run on request, per the root `CLAUDE.md`).
- Mixed versions: a peer started from the released 0.40.3 jar completes handshake, ping, settings update, server-list
  update and an admin message with a renamed peer in both directions.
