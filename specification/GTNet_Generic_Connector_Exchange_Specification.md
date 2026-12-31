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
| 2 | Release per connector | New column `gt_net_def_state` (§3). It is independent of `gt_net_send_allowed`: the definition for cash.ch may be passed on although its prices may not. |
| 3 | Who offers, takes over and updates | Only `ROLE_ADMIN`. A definition decides which address the server calls. When anybody else changes the content of an offered connector, the offer ends. |
| 4 | What can be offered | An activated connector without token configuration, whose domain URL names a host. Only endpoints that have delivered data (`ever_used_successfully = 1`) are sent. |
| 5 | Token configuration | `token_config_yaml` is never sent, because it can hold credentials. A connector with one, such as gettex, cannot be offered and is not compared. |
| 6 | API key | Never sent. The definition holds `{apiKey}`; the key lies in `connector_apikey` and is entered by the receiving administrator. The check of an offer never uses it either (§6.3). |
| 7 | Name and description | Not sent. They are free text of a user, which no dataset carries, and descriptions contain HTML links. The receiving administrator enters them in the dialog, which proposes texts. |
| 8 | Passing on | A definition that came from a peer is not offered, as with every dataset. It can be offered once an administrator has changed its content here, because it is then a version of this installation. |
| 9 | Automatic takeover | None. Every takeover and every update is confirmed by an administrator who has seen the definition or the differences. |
| 10 | Identity | Short id and domain URL. A connector whose short id belongs to something else here is refused. It is not renamed, because `PeerConnectorMatcher` recognises a connector by short id, domain URL and URL pattern; a renamed one would never match in the security import. |
| 11 | Stored API key without a connector | Blocks the takeover of its short id, also for an administrator. The key would otherwise go to an address a peer has chosen. |
| 12 | Change of the domain URL | No update. An API key belongs to the short id and would be sent to the new address. |
| 13 | Recognising a change | Comparison of the normalised contents (§4.2). `generic_connector_def.version` is the optimistic lock of one installation, says nothing about another one, and does not change when only a field mapping does. |
| 14 | Endpoints a peer does not offer | Stay unchanged in an update. The peer may use the connector for securities only. The result as a whole has to pass the rules of a draft. |

## 3. Data model

### 3.1 Column

`GenericConnectorDef` gets one field, with a type `GTNetDefinitionState` in `grafioschtrader-common/.../types/`:

| Value | Meaning |
|---|---|
| `OWN((byte) 0)` | Not offered. Default. |
| `OFFERED((byte) 1)` | Offered to other instances. |
| `FROM_PEER((byte) 2)` | The content was taken over or updated from a peer and not changed here since. Cannot be offered. |

```java
@Column(name = "gt_net_def_state")
@JsonProperty(access = JsonProperty.Access.READ_ONLY)
@Schema(description = """
    Whether the definition of this connector is offered to other instances over GTNet, or came from one. Independent of
    gtNetSendAllowed, which concerns the prices. Changed only by the server.""")
private byte gtNetDefState;
```

`READ_ONLY` keeps a posted value out of a new definition, and without a `@Property…Updatable` annotation
`RepositoryHelper.saveOnlyAttributes` does not copy the field in an update.

Migration, appended as a section of its own to `V0_41_4__rebuild_rule_based_calendars.sql` as long as V0.41.4 is not
published, otherwise in the script of the next release, and mirrored in the test copy:

```sql
ALTER TABLE generic_connector_def ADD COLUMN IF NOT EXISTS gt_net_def_state TINYINT(3) NOT NULL DEFAULT 0
  COMMENT 'Definition over GTNet: 0 = own, 1 = offered to other instances, 2 = from a peer' AFTER gt_net_send_allowed;
```

No new table, hence no new `ExportDefinition` and no new limit key. The column is part of the existing export of
`generic_connector_def`, so a restored backup keeps the offers. A takeover counts as the creation of a
`GenericConnectorDef` against its daily limit and `LimitKeyConfig.KEY_GENERIC_CONNECTOR_DEF`.

The exchange kind needs no migration. It is registered with the other values of `GTNetExchangeKindType`, and its label
is the application key `CONNECTOR_DEFINITION` (en "Generic connectors", de "Generische Konnektoren").

### 3.2 Changes of the state

| Event | `OWN` | `OFFERED` | `FROM_PEER` |
|---|---|---|---|
| An administrator offers it (§5.3) | `OFFERED` | – | refused |
| An administrator withdraws the offer | – | `OWN` | – |
| Saved with the same content | unchanged | unchanged | unchanged |
| Content changed by an administrator | `OWN` | `OFFERED`; `OWN` with a new or changed conspicuous place (§5.3) | `OWN` |
| Content changed by another user | `OWN` | `OWN` | `FROM_PEER` |
| Updated from a peer (§6.5) | `FROM_PEER` | `FROM_PEER` | `FROM_PEER` |

`GenericConnectorDefJpaRepositoryImpl.saveOnlyAttributes` applies the rows about saving. It compares the content (§4.2)
of `existingEntity` with that of `entity` before it replaces the collections; a definition without a content counts as
changed. This covers the edit dialog and the drafts of an assistant. A repair by an administrator thus reaches the peers
without a further step. When an offer ends by saving, the client shows a message: the state of the answer is `OWN`, the
one it had loaded was `OFFERED`.

`activate` and `deactivate` leave the state as it is. An inactive connector is not sent, whatever its state.

## 4. Dataset `generic-connector` version 1

### 4.1 Contract

`GenericConnectorDatasetV1` in `grafioschtrader-common/.../gtnet/model/`:

```java
public static final GNetDataset<Query, Answer> DATASET = new GNetDataset<>("generic-connector", 1,
    GTNetExchangeKindType.CONNECTOR_DEFINITION, Query.class, Answer.class);

/** Either one connector, or the page of all offered connectors that follows a short id; both null: the first page. */
record Query(String shortId, String afterShortId) {}
/** nextShortId: value of afterShortId for the next page, null after the last one. */
record Answer(List<Offer> offers, String nextShortId) {}
record Offer(Connector connector, boolean pricesMayBeSent, List<Example> examples) {}
record Example(String instrumentType, List<String> feeds, String isin, String currency, String fromCurrency,
    String toCurrency, String historyExtension, String intraExtension) {}
```

`Connector` has the fields of `ConnectorDraft` with the same names, except `readableName` and `description`: short id,
domain URL, API key needed, rate limit, delay, URL pattern, gap filler, minor unit, categories, geographic
restrictions, headers, and the endpoints with their field mappings.

- **It is a set of records of its own, not `ConnectorDraft`.** The draft is the contract of the MCP tools and changes
  with them.
- **Enum values are strings.** A value added to GT later, such as a new `JsonDataStructure`, then makes one connector
  unusable for an older peer and not the whole answer unreadable.
- **A new field in `Connector` needs a new version**, also an optional one. A receiver ignores a property it does not
  know, and would store a connector that works differently from the one offered.
- **No id, no user, no time, no name, no description and no usage figure** of the supplier is part of the answer.
- `pricesMayBeSent` is `gt_net_send_allowed` of the supplier. It is shown as information and never becomes a setting.

A page holds at most 20 connectors. A definition at the maximum length of all its columns has about 40 000 characters,
so a page stays below the default of `g.gnet.max.response.bytes` (4 MiB). The connectors in use have 1 to 4 kB.

### 4.2 Content and fingerprint

The **content** of a definition is what the exchange compares: all fields of `Connector`, normalised. Normalising is one
pass through the rules of a draft, after which a further pass changes nothing:

```
draft        = StoredConnectorDraft.toDraft(def)
content(def) = sorted(StoredConnectorDraft.toDraft(ConnectorDraftValidator.toDefinition(draft)))
```

- The pass fills in defaults (number format, ticker in upper case, delay, date format), drops the numbers of a rate
  limit type that is not selected, and brings the categories into the order of their enum.
- `sorted` orders endpoints by feed and instrument type, field mappings by target field, headers by name in lower case,
  and the tokens of the geographic restrictions and the endpoint options alphabetically.
- An empty text equals null. White space inside `csvDelimiter`, `currencyPairSeparator`, `currencyPairSuffix` and
  `jsonStatusOkValue` counts.
- `supports_security` and `supports_currency` are not part of it; they follow from the endpoints.

The **fingerprint** is the SHA-256 of the content as JSON. The server calculates it; clients only send it back.

A definition has no content when it holds a token configuration or a draft cannot express it. The rules for the latter
are those of `StoredConnectorDraft.requireChangeable` (`isExpressible`, `headersAllowed`) and of `toDefinition`. They
become a method of their own, without the questions about creator, activation and use, with two changes that apply to
drafts as well:

- `isExpressible` no longer compares `paginationEnabled` with `maxDataPoints`. `GenericFeedConnector.fetchHistory` pages
  by `maxDataPoints` alone and never reads the other field, and a connector in use such as otcx has only the former.
- `ConnectorDraftValidator.headers` refuses a header name that occurs twice, ignoring case. `GenericFeedConnector` sets
  headers one after the other, so the last one would win, and the order would decide.

Content, fingerprint, comparison and merge live in `ConnectorDefinitionExchange`, a public service in
`grafioschtrader.connector.instrument.generic`, since `StoredConnectorDraft` is private to that package. The provider
and the consumer in `grafioschtrader.gtnet` use only this service.

## 5. Supplier

### 5.1 Provider

`GenericConnectorDatasetProvider implements IGNetDatasetProvider<Query, Answer>` in `grafioschtrader-server/.../gtnet/`.
Kind, agreement, limits and size are checked by `GNetDatasetQueryHandler`.

- `entryCount`: always 1. It throws when both fields of the query are set or one is blank, which the handler answers
  with `INVALID_PAYLOAD`.
- `answer`: the offered connectors by short id. `found` is 1 when there is at least one, `transferred` their number. A
  single short id that is unknown or not offered gives an empty answer, without saying which of the two applies.

The conditions are evaluated with every query, not only when the offer is made:

```
gt_net_def_state = OFFERED AND activated = 1 AND the definition has a content (§4.2)
AND domain_url names a host
AND at least one endpoint has ever_used_successfully = 1, and each of these has field mappings
```

A domain URL that is a mere scheme (`https://`) is allowed by `ConnectorDraftValidator.checkHosts` for endpoints on
different hosts. It identifies no provider, so decisions 10 and 12 would have nothing to compare.

The answer is the content without the endpoints that have not delivered data yet.

### 5.2 Example instruments

At most one per instrument type, because `ConnectorTestCase` tries one security and one currency pair and compares the
last price with the last closing price of the same instrument. `feeds` names the feeds this instrument loads through the
connector with a retry counter of 0; the extension of a feed that is not named is null.

- A security is public (`id_tenant_private IS NULL`), not derived, active today, and has an ISIN. For a currency pair
  these conditions do not exist.
- An instrument with both feeds comes before one with the history only, and that before one with the last price only.
- Among equals the one with the lowest id, so that repeated answers are equal.

The connector id at the instruments is `BaseFeedConnector.ID_PREFIX` with the short id. A retry counter of 0 means that
no download has failed since the last success or reset. It makes a good example likely and proves nothing. Without a
suitable instrument the list is empty.

### 5.3 Offering a connector

The state is not a field of the edit dialog. It has its own dialog, because the administrator has to see what leaves
the installation:

| Request | Purpose |
|---|---|
| `GET /generic-connector/{id}/gtnetoffer` | Content and examples as a peer receives them, the fingerprint, the reason when the connector cannot be offered, and the conspicuous places. |
| `POST /generic-connector/{id}/gtnetoffer` | `{offered, fingerprint}`. Offering is refused when the fingerprint is no longer that of the stored definition. Withdrawing needs none and is always possible. |

The preview also shows the endpoints that have not delivered data yet, marked as "sent as soon as it has delivered
data". They are part of the content, so their later use sends nothing the administrator has not seen, and a change of
them by another user ends the offer. Examples can change with the instruments; they consist only of data the security
lookup of `SECURITY_METADATA` gives to peers as well.

A **conspicuous place** is a value that could be a secret written into the definition instead of `{apiKey}`:

- a header other than `Accept`, `Accept-Language`, `Content-Type`, `Origin`, `Referer`, `User-Agent` and
  `X-Requested-With` whose value does not contain `{apiKey}`;
- a query parameter of a URL template with a fixed value whose name contains `key`, `token`, `auth`, `secret`,
  `password`, `pwd` or `sig`, ignoring case.

It is a hint and no refusal, since many sites use fixed public values. The dialog marks these places, and offering then
needs an additional confirmation. The hint cannot recognise a secret in a path or under a harmless name; the control is
the look of the administrator at the preview. `Authorization` with a fixed value, `Cookie` and
`Proxy-Authorization` are refused by `ConnectorDraftValidator.checkHeader`, so a connector with one has no content and
cannot be offered.

## 6. Consumer

### 6.1 Reading the offers

`GenericConnectorPeerService` in `grafioschtrader-server/.../gtnet/` asks all suppliers of the dataset through
`GNetDatasetClient`, outside of a transaction, with a `GNetDatasetSession` of 30 seconds and a `GNetDatasetContract`
with one reader. The 30 seconds limit the start of further queries; a running one ends with the timeout of the peer.

It reads page after page until `nextShortId` is null, at most ten pages per peer. It stops with this peer when
`nextShortId` is not greater than the one before. A peer whose pages were not read completely is named as incomplete,
one that failed with its failure code. Neither hinders the others.

Each offer is handled on its own; an empty element is dropped, and a short id that occurs twice at one peer is
`UNUSABLE`.

1. `ConnectorDraftReader.readDraft` turns `Connector` into a `ConnectorDraft` and refuses unknown enum values with the
   path of the field.
2. `ConnectorDraftValidator.toDefinition` applies the rules of a draft: lengths, regular expressions, headers,
   placeholders, one host for all endpoints.
3. The domain URL names a host, and every endpoint has field mappings. A draft may leave these out to look at a response
   only.

Offers of several peers with the same fingerprint form one row that names all these peers. Otherwise they stay separate
rows, ordered by short id, then by the priority of the peer (`GNetConfigEntity.consumerUsage`), then by its domain.
`pricesMayBeSent` and the examples stay with each peer.

### 6.2 State of an offer

An offer is compared with the own connector of the same short id: the common fields and headers, and for each
combination of `feed_support` and `instrument_type` the peer offers, the endpoint with its field mappings.

| State | Condition | Action |
|---|---|---|
| `NEW` | The short id is free. | Take over (§6.4) |
| `IDENTICAL` | Same domain URL, no difference. | none |
| `DIFFERENT` | Same domain URL, at least one difference. | Update (§6.5) |
| `CONFLICT` | As `DIFFERENT`, but the merged definition (§6.5) breaks a rule of a draft. | none |
| `SHORT_ID_TAKEN` | The short id belongs to a connector with another domain URL, to a programmed connector or another provider (`GenericConnectorApiKeys.isReserved`), or a row of `connector_apikey` has it although no connector does. | none |
| `NOT_COMPARABLE` | The own connector has no content. | none |
| `UNUSABLE` | §6.1 refused the offer. | none |

Every state without an action shows its reason. For `SHORT_ID_TAKEN` by a leftover key the text says that this key has
to be deleted first. `checkNewShortId` lets an administrator pass in this case, which is right for the edit dialog where
they choose the address themselves; `GenericConnectorApiKeys` therefore gets a second method that ignores the role. For
`CONFLICT` and `UNUSABLE` the path and the message of the `ConnectorDraftException` are shown.

`IDENTICAL` with an inactive own connector adds the hint that it only needs to be activated.

A difference is `{path, ownValue, offeredValue}`, for example `endpoints[FS_HISTORY/SECURITY].urlTemplate`. It says
nothing about which side is newer. The dialog therefore shows with the differences

- the number of instruments using the connector, and of those with an exhausted retry counter for history or last price;
- which own endpoints the peer does not offer, with the notice that a changed common field or header applies to them
  too;
- for a new `regex_url_pattern`, how many instruments have an extension that does not match it. The pattern of a peer is
  evaluated with `GuardedText.matches`, as in `ConnectorDraftCheckService`;
- for `needs_api_key` turned on, whether a key is stored under this short id. If so it is used from then on; otherwise
  the connector delivers nothing until one is entered.

### 6.3 Check

The administrator can try an offer before saving it. `ConnectorDraftCheckService` gets an entry of its own for this. It
takes the offered definition, the example of one peer, and for an update the stored connector, whose domain URL must be
the same. The existing `check` refuses a short id that is in use and not changeable for the user.

- Endpoints whose feed is not in `feeds` of the example are left out of the check and reported as `NO_TEST_CASE`. An
  extension of the history is thus never tried for the last price.
- When a public security with the same ISIN and currency, or the same currency pair, exists here, its id is set too, so
  that the closing prices are compared.
- When a row names several peers, the dialog says whose example is used.
- Time limit, one check per user at a time, `ConnectorCheckBudget` and `GenericConnectorHttp.publicAddressesOnly` apply
  unchanged.

A connector with an API key is not called (`NotCheckedReason.KEY_REQUIRED`), and the dialog says so. The check is
optional and its verdict blocks nothing; a verdict `NOT_USABLE` needs an additional confirmation before saving.

### 6.4 Taking over a new connector

The administrator enters the name and the description in every language of `UiLanguages.codes()`. The dialog proposes
the short id as name and "Prices from {host}" / "Kurse von {host}" as description. `ConnectorDraftService.save` then
stores the draft: inactive, `gt_net_send_allowed = 0`, unused endpoints, created by the administrator. The state
`FROM_PEER` is set in the same transaction. The check of the leftover key (§6.2) is repeated before saving.

After saving, the dialog names the existing separate steps in their order: activate the connector, then enter the API
key when it needs one. The list of the API keys contains activated connectors only
(`FeedConnectorApiKeyService.getFeedSubscriptionType`).

The dialog shows whether the supplier shares the prices of this provider. In both cases it adds that this installation
does not share them until an administrator allows it at the connector.

### 6.5 Updating an existing connector

`ConnectorDraftService.update` accepts only an inactive, unused connector of the same user. The update from a peer is a
method of its own, `updateFromPeer(ConnectorDraft offered, Integer idGenericConnector, String ownFingerprint, User
user)`, in one transaction:

1. Read the stored connector with `PESSIMISTIC_WRITE` as the first query of the transaction. Refuse the update when its
   fingerprint differs from `ownFingerprint`, the one the differences were shown for, or when the state of the offer is
   not `DIFFERENT`.
2. Merge as a draft: the common fields and headers of the offer, its endpoints, the other endpoints of the stored
   connector, and name and description of the stored connector.
3. `ConnectorDraftValidator.toSavableDefinition` checks the merged draft as a whole. This refuses, for example, an offer
   that turns `needs_api_key` off while an own endpoint the peer does not offer contains `{apiKey}`.
4. `keepEndpointIds` gives the endpoints the ids of the stored ones of the same kind, and `gt_net_send_allowed` is
   copied from the stored connector. Without the latter `saveOnlyAttributes` would switch off sending for every
   instrument that uses the connector.
5. `GenericConnectorDefJpaRepository.saveOnlyAttributes`. For an administrator it applies no usage lock,
   `keepEverUsedSuccessfully` keeps the flag of the existing endpoints, and for an activated connector the update level
   `PropertyAlwaysUpdatable` covers every field an update changes. Then the state becomes `FROM_PEER`.
6. When the connector is activated, reset the retry counters of its instruments with
   `CurrencypairJpaRepository.resetRetryCountersByConnector(id)` and
   `SecurityJpaRepository.resetRetryCountersByConnector(id, LocalDate.now())`, where `id` is
   `BaseFeedConnector.ID_PREFIX` with the short id; null would mean every connector. Instruments that gave up while the
   provider could not be read would otherwise stay without prices despite the repair. Both feeds are reset, also when
   the offer changes only one.
7. Count the operation against the daily limit.

An error in any step leaves everything as it was, and the update can be repeated.

After the commit the resource calls `GenericFeedConnectorFactory.reload()` for an activated connector, as it does after
the edit dialog. `reload` logs a definition it cannot register and skips it; when the connector is missing in
`getRegisteredConnectors()` afterwards, the answer says that the update is saved but the connector could not be loaded.
The existing `/reload` repeats this step.

URL extensions of the instruments are not converted. They are corrected with the existing bulk correction of connectors.

### 6.6 REST

All under `RequestGTMappings.GENERIC_CONNECTOR_MAP`, all with `checkAdmin()` of `GenericConnectorResource`, which
demands `ROLE_ADMIN` and refuses `ROLE_ALL_EDIT`:

| Request | Body / answer |
|---|---|
| `GET /gtnet?shortId=` | Rows with state, reason, peers, definition, differences, usage figures, own fingerprint; peers that failed or were read incompletely. Optionally for one short id. |
| `POST /gtnet/check` | Definition, example, optional id of the own connector → `ConnectorCheckResult` |
| `POST /gtnet` | Definition, name, descriptions → saved, inactive connector |
| `PUT /gtnet/{id}` | Definition, own fingerprint → updated connector |

The client sends back the definition it has shown, so what is saved is what was confirmed, also when the peer changes
its offer meanwhile. The server applies §6.1 and §6.2 to it again. It takes no ids of endpoints or field mappings from
the client. That a definition came from a peer is not verified; an administrator could enter the same one by hand.

## 7. User interface

In the view of the generic connectors (`generic-connector.component.ts`), only for `ROLE_ADMIN` and only when GTNet is
in use on this installation (`GlobalparameterService.useGtnet()`):

- **Menu `OFFER_OVER_GTNET`** for the selected connector opens the preview of §5.3. When the connector cannot be
  offered, the dialog gives the reason. For an offered connector the menu item withdraws the offer.
- **Menu `CONNECTORS_FROM_GTNET`** opens the dialog with the offers: a table with short id, domain, feeds, API key
  needed, state and peers. A selected row shows the definition, or for `DIFFERENT` the table of differences. Check and
  the acting button, take over or update, belong to the selected row. The footer holds no cancel button; the cross
  closes the dialog.
- `generic-connector-def-detail` shows the state next to `gtNetSendAllowed`. Its label is "Definition over GTNet" /
  "Definition über GTNet" with the values "own" / "eigene", "offered" / "angeboten" and "from a peer" / "von einem
  Peer", so that it cannot be confused with "Prices may be sent via GTNet" / "Kurse dürfen über GTNet gesendet werden".

Tables and forms, including the one for name and description, are separate components.

An empty table has different reasons, which the dialog tells apart:

| Situation | Text |
|---|---|
| No peer could be asked | An agreement for "Generic connectors" with a peer that supports this exchange is needed. |
| All peers answered without an offer | The peers offer no connector at present. |
| Peers failed or were read incompletely | Their names with the reason, also beside a filled table. |

All new texts are application keys in English and German.

## 8. Limitations

These belong into the user manual:

- A connector with a token configuration or with endpoints on several hosts cannot be exchanged.
- Name and description are not exchanged.
- A connector that was taken over or updated from a peer cannot be offered until an administrator has changed it.
- A provider that moves to another domain needs a new connector or a release.
- A connector with an API key cannot be tried before saving.
- An update has no undo. The differences show the old values before saving.
- An update does not correct prices that are stored already, and does not convert URL extensions of the instruments.
- The marking of conspicuous places does not find every secret.
- Whether the terms of use of a provider allow reading its prices is for every installation to decide.

## 9. Stages

### Stage 1: Offer, take over and update

§3 to §7. Taking over and updating ship together, because most providers in use already come with GT and the exchange
shows its value with the first repair.

### Stage 2: From the security import to the missing connector

`GTNetSecurityImportTask.collectConnectorGaps` records a `GTNetSecurityImpGap` with the short id of the connector when
no own connector matches the hint of a peer. The import links or creates the security nevertheless, only without this
connector, and later runs read positions without a security only (`findByIdGtNetSecurityImpHeadAndSecurityIsNull`).

- **Show the gaps of linked positions too.** `gtnet-security-import-table` shows them only while a position has no
  security. They appear below `securitycurrency-extended-info`. `GTNetSecurityImpPosJpaRepositoryImpl` leaves out a gap
  `HISTORY_CONNECTOR` or `INTRADAY_CONNECTOR` when the linked security has a connector for this feed by now.
- **Menu item `CONNECTORS_FROM_GTNET`** in `gtnet-security-imp-gap-table` for an administrator, for these two codes
  only: `ConnectorDraft.Feed` knows no dividends and splits. It opens the dialog of §7 for the short id in
  `gap_message`.
- **After taking over or updating and activating**: a position without a security is imported again. For a linked one
  the administrator assigns the connector in the existing `security-edit` dialog of the same view.
- `DIFFERENT` is usually caused by another URL pattern, which `PeerConnectorMatcher` demands to be equal; the update
  resolves it.
- A programmed connector is never offered; the dialog then says that no peer offers this connector.
- `PeerConnectorMatcher.isSame` additionally demands an endpoint with the instrument type `SECURITY`. It is used for
  securities only, and a connector that serves this feed for currency pairs alone matches today.

## 10. Tests

Real objects and the test database; only the transport between the instances is replaced, as in
`SecurityDividendPeerIntegrationTest`.

| Test | Proves |
|---|---|
| Content, unit, with `testdata/generic-connectors.json` | `bxswiss`, `fuw`, `fxubc_gen` and `otcx` have a content that a second pass leaves unchanged. `gettex` (token configuration) and `sixgroup` (no field mapping for the date) have none. |
| Comparison, unit | Other order of headers and mappings, a leftover number of an unselected rate limit: identical. Changed URL template: exactly one difference with its path. Additional own endpoint: identical. Header name given twice: refused. |
| Provider, integration | Not sent: a connector that is `OWN`, `FROM_PEER`, inactive, unused, or has a token configuration. An unused endpoint is missing in the answer. Name and description appear nowhere. A private security never appears as example. With 21 offers the second page holds the last one. |
| State, integration | An administrator changes a mapping: still `OFFERED`. A user with `ROLE_ALL_EDIT` does: `OWN`. An administrator changes the value of a conspicuous header: `OWN`. A posted state is ignored. |
| Offering, integration | A field mapping changed after the preview: refused, although the version of the connector is the same. |
| Round trip, integration | An offer with two of four endpoints in use, taken over under a free short id: exactly these two exist, compared again it is `IDENTICAL`; it is inactive, `FROM_PEER`, and its prices are not released. |
| Leftover API key, integration | A key without a connector blocks the takeover for an administrator. |
| Update of an activated connector, integration | URL and mapping are new; name, description, `gt_net_send_allowed` with the setting of its instruments, activation, used flag, the endpoint id and the endpoint not offered are kept. Exhausted retry counters of its instruments are 0, those of another connector unchanged. |
| Merge, integration | An offer without API key against an own endpoint with `{apiKey}` is `CONFLICT`; the PUT is refused and changes neither definition nor retry counters. |
| Refusals, integration | Another domain URL; an own field mapping changed in another transaction since the differences were shown; `ROLE_ALL_EDIT` for every request of §5.3 and §6.6. |
| Unknown enum value, unit | The connector is `UNUSABLE` with the path of the field; the others of the same answer stay usable. |
| Conspicuous places, unit | Fixed value in `X-Api-Key` and in `?token=`: reported. `{apiKey}` and `User-Agent`: not reported. |
| Check, integration, with a local HTTP server | An example with the history only: the endpoint for the last price is not called and reported as `NO_TEST_CASE`. |
| Two peers, `GTNetAppGenericConnectorDatasetTest` | `NOT_ACCEPTING` when closed, `NO_GRANT` with an agreement for prices only, answer with an agreement for `CONNECTOR_DEFINITION`. Belongs into `@SelectClasses` of `GTNetApplicationPeerTestSuite`. |

A Playwright spec covers offering a connector with its preview. The offers dialog needs a second instance; its spec lies
in `frontend/e2e/gtnet-app` and has to be named in `runGTNetAppSuite` of `scripts/e2e-test.mjs`, which starts these
files one by one.

The new column has to be added to `scripts/export-generic-connectors.mjs` only if a fixture is to offer a connector;
otherwise its default applies.

## 11. Acceptance

- Installation B takes over a connector it does not have from installation A, checks it with the example of A, activates
  it and loads prices with it.
- A repairs an offered connector; B sees it as `DIFFERENT` with the changed fields, updates it, and instruments that had
  given up load prices again with the next run.
- B does not offer this connector to C, neither after the update nor after it has delivered data. After an administrator
  of B has changed it, B can offer it.
- No answer contains a stored API key, a token configuration, a name, a description, an inactive connector or one that
  is not offered.
- Nobody but an administrator can cause a changed definition to reach a peer.
- Without an action of an administrator nothing changes on either side: the kind is closed and no connector is offered.
