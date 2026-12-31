# Exchange of Generic Connectors over GTNet

**Code baseline:** backend 0.41.3, highest Flyway script `V0_41_4__rebuild_rule_based_calendars.sql`
(test copy `V35__rebuild_rule_based_calendars.sql`).

## 1. Goal

A generic connector (`generic_connector_def` with its endpoints, field mappings and HTTP headers) describes how prices
are read from one data provider. Today such a definition reaches other installations only as a Flyway seed of a release.
With this change an installation offers selected definitions to its GTNet peers, and an administrator of a peer

- takes over a connector the own installation does not have, and
- updates a connector it has, when a peer has repaired it after a change at the provider.

The second case carries most of the benefit: a provider changes its site, one installation corrects the connector, and
the others take over the correction without waiting for a release.

Only the *definition* is exchanged. Prices keep their own exchange (`LAST_PRICE`, `HISTORICAL_PRICES`) and their own
permission `generic_connector_def.gt_net_send_allowed`.

## 2. Decisions

| # | Decision | Choice |
|---|---|---|
| 1 | Exchange kind | A kind of its own, `GTNetExchangeKindType.CONNECTOR_DEFINITION((byte) 5)`, with the same properties as `DIVIDEND_DATA`: exchanged only as a dataset, opened only by hand, answered only to peers with an agreement. |
| 2 | Release per connector | New column `gt_net_def_offered`, default 0. It is independent of `gt_net_send_allowed`: the definition for cash.ch may be passed on although its prices may not. |
| 3 | Who offers, takes over and updates | Only `ROLE_ADMIN`. A definition decides which address the server calls, and activation is reserved to an administrator already. |
| 4 | What can be offered | An activated connector without token configuration. Only endpoints that have delivered data (`ever_used_successfully = 1`) are sent. |
| 5 | Token configuration | `token_config_yaml` is never sent, because it can hold credentials. A connector with one, such as gettex, cannot be offered and is not compared. |
| 6 | API key | Never sent. The definition holds `{apiKey}`; the key lies in `connector_apikey` and is entered by the receiving administrator. |
| 7 | Automatic takeover | None. Every takeover and every update is confirmed by an administrator who has seen the definition or the differences. |
| 8 | Identity | Short id and domain URL. A connector whose short id belongs to another domain here is refused. It is not renamed, because `PeerConnectorMatcher` recognises a connector by short id, domain URL and URL pattern; a renamed one would never match in the security import. |
| 9 | Change of the domain URL | No update. An API key belongs to the short id and would be sent to the new address. |
| 10 | Recognising a change | Comparison of the contents (§6.2). `generic_connector_def.version` is the optimistic lock of one installation and says nothing about another one. |
| 11 | Endpoints a peer does not offer | Stay unchanged in an update. The peer may use the connector for securities only. |
| 12 | Passing on | A connector taken over can be offered in turn once it is activated and has delivered data here. |

## 3. Data model

`GenericConnectorDef` gets one field:

```java
@Column(name = "gt_net_def_offered")
@Schema(description = """
    Whether the definition of this connector is offered to other instances over GTNet. Independent of
    gtNetSendAllowed, which concerns the prices. Changed only by an administrator through its own endpoint.""")
private boolean gtNetDefOffered;
```

It carries no `@Property…Updatable` annotation, so `RepositoryHelper.saveOnlyAttributes` never takes it from the PUT
request of the edit dialog. For a new definition the whole posted entity is saved; `GenericConnectorDefJpaRepositoryImpl
.saveOnlyAttributes` therefore sets it to `false` when `existingEntity == null`.

Migration, appended as a section of its own to `V0_41_4__rebuild_rule_based_calendars.sql` as long as V0.41.4 is not
published, otherwise in the script of the next release, and mirrored in the test copy:

```sql
ALTER TABLE generic_connector_def ADD COLUMN IF NOT EXISTS gt_net_def_offered TINYINT(1) NOT NULL DEFAULT 0
  COMMENT '1 when the definition of this connector is offered to other instances over GTNet' AFTER gt_net_send_allowed;
```

No new table, hence no new `ExportDefinition` and no new limit key. A takeover counts as the creation of a
`GenericConnectorDef` against its daily limit and `LimitKeyConfig.KEY_GENERIC_CONNECTOR_DEF`.

The exchange kind needs no migration. It is registered with the other values of `GTNetExchangeKindType`, and its label
is the application key `CONNECTOR_DEFINITION` (en "Generic connectors", de "Generische Konnektoren").

## 4. Dataset `generic-connector` version 1

`GenericConnectorDatasetV1` in `grafioschtrader-common/.../gtnet/model/`:

```java
public static final GNetDataset<Query, Answer> DATASET = new GNetDataset<>("generic-connector", 1,
    GTNetExchangeKindType.CONNECTOR_DEFINITION, Query.class, Answer.class);

record Query(List<String> shortIds) {}                 // null: all offered connectors
record Answer(List<Definition> connectors) {}
```

`Definition` holds the fields of `ConnectorDraft` (short id, readable name, domain URL, description per language, API
key needed, rate limit, delay, URL pattern, gap filler, minor unit, categories, geographic restrictions, headers,
endpoints with field mappings) and in addition:

| Field | Meaning |
|---|---|
| `pricesMayBeSent` | `gt_net_send_allowed` of the supplier, shown as information. It is never taken over as a setting. |
| `endpoints[].example` | An instrument the supplier loads through this endpoint, null when there is none to name (§5.2). |

Rules of the contract:

- **It is a set of records of its own, not `ConnectorDraft`.** The draft is the contract of the MCP tools and changes
  with them; a released dataset version never changes.
- **Enum values are strings.** A value added to GT later, such as a new `JsonDataStructure`, then makes one connector
  unusable for an older peer and not the whole answer unreadable.
- **No id, no user, no time and no usage figure** of the supplier is part of the answer.

`example` is either `{isin, currency, urlExtension}` for a security or `{fromCurrency, toCurrency, urlExtension}` for a
currency pair; `urlExtension` is null when the ticker is built from the currencies.

## 5. Supplier

### 5.1 Provider

`GenericConnectorDatasetProvider implements IGNetDatasetProvider<Query, Answer>` in `grafioschtrader-server/.../gtnet/`.
Kind, agreement, limits and size are checked by `GNetDatasetQueryHandler`.

- `entryCount`: the number of short ids, 1 when `shortIds` is null.
- `answer`: the offered connectors, sorted by short id, at most 100. A short id that is unknown or not offered is
  missing in the answer, without saying which of the two applies.

The conditions are evaluated with every query, not only when the switch is set. A connector is sent when

```
gt_net_def_offered = 1 AND activated = 1 AND token_config_yaml IS NULL
AND at least one endpoint has ever_used_successfully = 1
AND StoredConnectorDraft can express every endpoint to be sent and every header
```

The last condition is the present test inside `StoredConnectorDraft.requireChangeable` (`isExpressible`,
`headersAllowed`): GET only, known feeds, no cookie or other refused header. It becomes a method of its own that both
callers use.

### 5.2 Example instruments

One per endpoint, chosen from the instruments using the connector for the feed of the endpoint:

- a security is public (`id_tenant_private IS NULL`), not derived, active, and has an ISIN; a currency pair needs no
  such condition;
- its retry counter of the feed is 0, so its last download worked;
- among these the one with the lowest id, so that repeated answers are equal.

### 5.3 Offering a connector

The switch is not a field of the edit dialog. It has its own dialog, because the administrator has to see what leaves
the installation:

| Request | Purpose |
|---|---|
| `GET /generic-connector/{id}/gtnetoffer` | The `Definition` exactly as a peer receives it, the reason when it cannot be offered, and the conspicuous places. |
| `POST /generic-connector/{id}/gtnetoffer?offered=…&version=…` | Sets the switch. `version` is that of the preview; a definition changed in between is refused. |

A **conspicuous place** is a value that could be a secret written into the definition instead of `{apiKey}`:

- a header other than `Accept`, `Accept-Language`, `Content-Type`, `Origin`, `Referer`, `User-Agent` and
  `X-Requested-With` whose value does not contain `{apiKey}`;
- a query parameter of a URL template with a fixed value whose name contains `key`, `token`, `auth`, `secret`,
  `password`, `pwd` or `sig`, ignoring case.

It is a hint and no refusal, since many sites use fixed public values. The dialog marks these places, and offering then
needs an additional confirmation.

When an offered connector is saved and has a conspicuous place that was not there before, `saveOnlyAttributes` sets
`gt_net_def_offered` to 0 in the same transaction and the client shows a message. Any other change is offered at once,
because a repair is meant to reach the peers.

## 6. Consumer

### 6.1 Reading the offers

`GenericConnectorPeerService` in `grafioschtrader-server/.../gtnet/` asks all suppliers of the dataset through
`GNetDatasetClient`, outside of a transaction, with a `GNetDatasetSession` of 30 seconds. A peer that does not answer is
named in the result and does not hinder the others.

Each `Definition` is handled on its own:

1. Languages the installation does not know (`UiLanguages.codes()`) are dropped; a missing one is filled with the
   English text, otherwise with the first one given. `toSavableDefinition` demands every language.
2. It is converted by `ConnectorDraftReader.readDraft` into a `ConnectorDraft`, which refuses unknown enum values with
   the path of the field.
3. `ConnectorDraftValidator.toSavableDefinition` applies the rules of a draft: lengths, regular expressions, headers,
   placeholders, one host for all endpoints.

Definitions of several peers with the same short id and the same content (§6.2) form one offer that names all these
peers. Different contents stay different offers, ordered by the priority of the peers (`GNetConfigEntity
.consumerUsage`), which is the order of `GNetDatasetClient.suppliers`.

### 6.2 Comparison

The compared content is the domain URL, the technical fields of the definition, the headers and, for each combination
of `feed_support` and `instrument_type` the peer offers, the endpoint with its field mappings. Headers are compared as
a set of name and value with the name ignoring case, field mappings by target field. Blank and null are equal.

Not compared and not changed by an update: readable name, description, `gt_net_send_allowed`, `gt_net_def_offered`,
`activated`, the creator, and endpoints the peer does not offer.

| State | Condition | Action |
|---|---|---|
| `NEW` | The short id is free. | Take over (§6.4) |
| `IDENTICAL` | Same domain URL, same content. | none |
| `DIFFERENT` | Same domain URL, other content. | Update (§6.5) |
| `SHORT_ID_TAKEN` | The short id belongs to a connector with another domain URL, or `GenericConnectorApiKeys.checkNewShortId` refuses it. | none |
| `NOT_COMPARABLE` | The own connector has a token configuration or cannot be expressed as a draft. | none |
| `UNUSABLE` | Step 2 or 3 of §6.1 refused the definition; the message of the `ConnectorDraftException` is shown. | none |

`DIFFERENT` does not say which side is newer. The dialog shows the differences, the peers, and whether the own
endpoints are working at present: number of instruments using the connector and number of those with an exhausted retry
counter for history or last price.

### 6.3 Check

The administrator can try an offer before saving it. `ConnectorDraftCheckService` runs the check with the examples of
the definition as `ConnectorTestCase`; when a public security with the same ISIN and currency, or the same currency
pair, exists here, its id is set too, so that the closing prices are compared.

`check` refuses a short id that is in use and not changeable for the user. An update needs an entry of its own that
takes the stored connector as given, demands the same domain URL and checks the definition an update would save. Time
limit, one check per user at a time and `ConnectorCheckBudget` apply unchanged.

A connector with an API key is not called by a check (`NotCheckedReason.KEY_REQUIRED`). The check is optional and its
verdict blocks nothing; a verdict `NOT_USABLE` needs an additional confirmation before saving.

### 6.4 Taking over a new connector

`ConnectorDraftService.save` stores the draft: inactive, `gt_net_send_allowed = 0`, `gt_net_def_offered = 0`, unused
endpoints, created by the administrator. Entering the API key and the activation remain the existing separate steps. The
dialog names them after saving, and shows `pricesMayBeSent = false` as the notice that the supplier does not pass on the
prices of this provider.

### 6.5 Updating an existing connector

`ConnectorDraftService.update` accepts only an inactive, unused connector of the same user. The update from a peer is a
method of its own, `updateFromPeer(ConnectorDraft draft, Integer idGenericConnector, Integer version, User user)`, in one
transaction:

1. Lock the stored connector (`PESSIMISTIC_WRITE`), compare `version` with the one the differences were shown for, and
   refuse the update when it has changed. Check the state again; it must be `DIFFERENT`.
2. Merge: technical fields and headers of the draft; endpoints of the draft with the ids of the stored ones of the same
   kind (`keepEndpointIds`); all other stored endpoints unchanged; the settings named in §6.2 from the stored
   connector. `supports_security` and `supports_currency` follow from the merged endpoints.
3. `GenericConnectorDefJpaRepository.saveOnlyAttributes`. For an administrator it applies no usage lock,
   `keepEverUsedSuccessfully` keeps the flag of the existing endpoints, and for an activated connector the update level
   `PropertyAlwaysUpdatable` covers every field an update changes.
4. Count the operation against the daily limit.

After the commit, when the connector is activated:

5. `GenericFeedConnectorFactory.reload()`.
6. Reset the retry counters of its instruments with `SecurityJpaRepository.resetRetryCountersByConnector` and
   `CurrencypairJpaRepository.resetRetryCountersByConnector`. Instruments that gave up while the provider could not be
   read would otherwise stay without prices despite the repair. The two methods are called directly:
   `ResetConnectorRetryCountersTask` looks only among the programmed connectors and treats an id it does not find as
   "all connectors".

**URL extensions.** An update can bring a new `regex_url_pattern`, for example because the provider now uses another
identifier. The extensions of the instruments are not converted. The dialog states how many instruments have an
extension that does not match the new pattern; they are corrected with the existing bulk correction of connectors.

**API key.** When the update turns `needs_api_key` on, the connector delivers nothing until a key is entered. The
dialog says so among the differences.

### 6.6 REST

All under `RequestGTMappings.GENERIC_CONNECTOR_MAP`, all with `checkAdmin()` of `GenericConnectorResource`:

| Request | Body / answer |
|---|---|
| `GET /gtnet` | Offers with state, peers, definition, differences, usage figures; peers without an answer |
| `POST /gtnet/check` | Definition, optional id of the own connector → `ConnectorCheckResult` |
| `POST /gtnet` | Definition → saved, inactive connector |
| `PUT /gtnet/{id}` | Definition, version → updated connector |

The client sends back the definition it has shown, so what is saved is what was confirmed, also when the peer changes
its offer meanwhile. The server validates it again; an administrator could enter the same definition by hand.

A difference is `{path, ownValue, offeredValue}` with the paths of `ConnectorDraft`, for example
`endpoints[FS_HISTORY/SECURITY].urlTemplate`.

## 7. User interface

In the view of the generic connectors (`generic-connector.component.ts`), only for `ROLE_ADMIN`:

- **Menu `OFFER_OVER_GTNET`** for the selected connector opens the preview of §5.3. When the connector cannot be
  offered, the dialog gives the reason. For an offered connector the menu item withdraws the offer.
- **Menu `CONNECTORS_FROM_GTNET`** opens the dialog with the offers: a table with name, short id, domain, feeds, API key
  needed, state and peers. A selected row shows the definition, or for `DIFFERENT` the table of differences. Check and
  the acting button, take over or update, belong to the selected row. The dialog has no cancel button.
- `generic-connector-def-detail` shows `gtNetDefOffered` next to `gtNetSendAllowed`. Its label is "Definition offered
  via GTNet" / "Definition wird über GTNet angeboten", so that it cannot be confused with "Prices may be sent via
  GTNet" / "Kurse dürfen über GTNet gesendet werden".

Tables and forms are separate components. Both menu items appear only when GTNet is in use on this installation. When no
peer offers the dataset, the offers dialog says that an agreement for "Generic connectors" is needed.

All new texts are application keys in English and German.

## 8. Limitations

These belong into the user manual:

- A connector with a token configuration cannot be exchanged.
- A provider that moves to another domain needs a new connector or a release.
- An update has no undo. The differences show the old values before saving.
- URL extensions of the instruments are not converted.
- Whether the terms of use of a provider allow reading its prices is for every installation to decide.

## 9. Stages

### Stage 1: Offer, take over and update

§3 to §7. Taking over and updating ship together, because most providers in use already come with GT and the exchange
shows its value with the first repair.

### Stage 2: From the security import to the missing connector

`GTNetSecurityImportTask.collectConnectorGaps` records a `GTNetSecurityImpGap` with the connector family when no own
connector matches the hint of a peer. For the four connector codes of `GapCodeType`, `gtnet-security-imp-gap-table` gets
the menu item `CONNECTORS_FROM_GTNET` for an administrator. It opens the dialog of §7 limited to the short id in
`gap_message`, using `Query.shortIds`.

- State `NEW`: take over, activate, import the position again.
- State `DIFFERENT`: the usual cause is another URL pattern, which `PeerConnectorMatcher` demands to be equal; the
  update resolves the gap.
- A programmed connector has no offer; the dialog then says that no peer offers this connector.

## 10. Tests

Real objects and the test database; only the transport between the instances is replaced, as in
`SecurityDividendPeerIntegrationTest`.

| Test | Proves |
|---|---|
| Provider, integration | Not sent: a connector that is not offered, inactive, unused, or has a token configuration. An unused endpoint is missing in the answer. A private security never appears as example. |
| Round trip, integration | A connector that uses every field, sent and taken over under a free short id, equals the original in the compared content; it is inactive, not offered, and its prices are not released. |
| Comparison, unit | Other order of headers and mappings: identical. Changed URL template: exactly one difference with its path. Additional own endpoint: identical. |
| Update of an activated connector, integration | URL and mapping are new; name, both GTNet switches, activation, used flag, the endpoint id and the endpoint not offered are kept. Exhausted retry counters of its instruments are 0, those of another connector unchanged. |
| Refusals, integration | Another domain URL, an outdated version, a user without `ROLE_ADMIN`. |
| Unknown enum value, unit | The connector is `UNUSABLE` with the path of the field; the others of the same answer stay usable. |
| Conspicuous places, unit | Fixed value in `X-Api-Key` and in `?token=`: reported. `{apiKey}` and `User-Agent`: not reported. A save that adds one withdraws the offer. |
| Two peers, `GTNetAppGenericConnectorDatasetTest` | `NOT_ACCEPTING` when closed, `NO_GRANT` with an agreement for prices only, answer with an agreement for `CONNECTOR_DEFINITION`. Belongs to `--gtnet-app`. |

A Playwright spec covers offering a connector with its preview. The offers dialog needs a second instance and belongs to
the Playwright part of the two-peer application suite (`frontend/e2e/gtnet-app`).

The new column has to be added to `scripts/export-generic-connectors.mjs` only if a fixture is to offer a connector;
otherwise its default applies.

## 11. Acceptance

- Installation B takes over a connector it does not have from installation A, checks it with the example of A, activates
  it and loads prices with it.
- A repairs an offered connector; B sees it as `DIFFERENT` with the changed fields, updates it, and instruments that had
  given up load prices again with the next run.
- No answer contains an API key, a token configuration, an inactive connector or one that is not offered.
- Without an action of an administrator nothing changes on either side: the kind is closed and no connector is offered.
