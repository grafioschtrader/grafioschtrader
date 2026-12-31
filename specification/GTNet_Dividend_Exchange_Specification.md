# Dividends from GTNet Peers — Specification

**Code baseline:** backend 0.41.2, highest Flyway script `V0_41_3__import_template_rights.sql` (test copy
`V34__import_template_rights.sql`).

## 1. Goal

An instance that has no working dividend connector for a security obtains the dividends from a GTNet peer. The own
connector stays the preferred source; a peer only fills the gap.

Dividends become an exchange kind of their own, `DIVIDEND_DATA`, with the dataset `security-dividend`. The
administrator decides about them separately from prices and security metadata, and for every single peer.

Not part of this work:

- pushing dividends to peers, or comparing dividends of a working connector with those of a peer;
- a regular exchange of splits. They travel with the security metadata (`SecurityGtnetLookupDTO.splits`) and are taken
  over in the security search and in the GTNet security import;
- announced dividends whose ex-date lies in the future.

## 2. Decisions

| Topic | Decision | Reason |
|---|---|---|
| Place | Own exchange kind, not a field of the security metadata | The rows per security are many, they grow continuously, and metadata is answered to every connected peer without an agreement |
| Agreement | Required, and the own kind is opened by hand only | Many dividends come from providers with an API key |
| Order of sources | Connector first, peer only without a working one | A connector delivers the complete history of one source |
| Origin | New value `CreateType.PEER_CREATED` | The next connector load can replace the rows, and they are never passed on to a third instance |
| Merging | Rows of a peer are appended after the newest stored ex-date | A long history of a connector that fails now is kept |
| Splits | The receiver calculates the adjusted amount with its own splits and compares it with the one of the peer | Split-adjusted amounts are only right with the splits they were calculated with |
| Missing connector | The defect and the mail about a missing dividend connector stay | A connector is still the better source |

## 3. Exchange kind

`GTNetExchangeKindType` gets `DIVIDEND_DATA((byte) 4)` with the same overrides as `SECTOR_DATA`:
`isSyncable()` false, `supportsPush()` false, `opensOnlyManually()` true. `requiresGrant()` keeps its default true.

The setup table, the edit dialog of the own entry, the data request, the priority per peer (`consumerUsage`), the
limit per request (`maxLimit`) and the exchange log take their kinds from the registered enum, so they need no change
beyond the text of the kind.

## 4. Dataset `security-dividend`, version 1

New class `grafioschtrader.gtnet.model.SecurityDividendDatasetV1` in `grafioschtrader-common`, built like
`SecurityStateDatasetV1`:

```java
public static final GNetDataset<Query, Answer> DATASET = new GNetDataset<>("security-dividend", 1,
    GTNetExchangeKindType.DIVIDEND_DATA, Query.class, Answer.class);

record Query(List<Listing> listings)
record Listing(String isin, String currency, LocalDate after)   // after: null for all dividends
record Answer(List<SecurityDividends> securities)
record SecurityDividends(String isin, String currency, List<Payment> payments)
record Payment(LocalDate exDate, LocalDate payDate, Double amount, Double amountAdjusted, String currency)
```

- `after` is exclusive: only dividends with a later ex-date are wanted.
- `amount` is the amount as paid, `amountAdjusted` the split-adjusted one, as in the entity `Dividend`.
- `Payment.currency` is the currency of the dividend and may differ from the currency of the security.
- Dates use `BaseConstants.STANDARD_DATE_FORMAT`, null fields are left out.
- All records carry `@Schema` descriptions.

## 5. Supplier

New component `grafioschtrader.gtnet.SecurityDividendDatasetProvider` implementing `IGNetDatasetProvider`.
`entryCount` is the number of listings. The accept flag, the agreement, the limit and the size of the answer are
checked by `GNetDatasetQueryHandler`.

A security is part of the answer when all of these hold:

1. it is found by `SecurityJpaRepository.findPublicWithExchangeByIsinIn` with the asked currency and is no derived
   instrument;
2. it has a dividend connector that is registered on this instance and whose `isGtNetSendAllowed()` is true;
3. that connector does not fail: `retryDividendLoad` is below `GlobalparametersService.getMaxDividendRetry()`, or the
   limit is 0. This is the same rule as `failing` in `SecurityStateDatasetProvider`;
4. at least one of its dividends qualifies.

A dividend qualifies when its create type is `CONNECTOR_CREATED`, its ex-date is not in the future and it is later than
`after`. Dividends entered by a user and those obtained from a peer are never sent.

An unknown security, a private one and one without a qualifying dividend are all missing in the answer, so that nobody
learns which case it is.

Per security at most 1000 dividends are sent, the oldest ones first. A receiver that gets a full list continues with the
next query from its newest ex-date.

The dividends of all securities are read with the one query
`DividendJpaRepository.findByIdSecuritycurrencyInAndCreateTypeOrderByIdSecuritycurrencyAscExDateAsc`.

`IFeedConnector.isGtNetSendAllowed()` and `GenericConnectorDef.gtNetSendAllowed` thereby cover dividends as well as
prices. Their Javadoc and `@Schema` descriptions say so, and the text `GT_NET_SEND_ALLOWED` names prices and dividends
in both languages. The lock of the price exchange in `securitycurrency.edit.ts` keeps looking at the price connectors
only.

## 6. Consumer

### 6.1 Securities a peer is asked for

New named query `Dividend.getIdSecurityForPeerUpdate`, documented in `DividendJpaRepository`, with the parameters of
`getIdSecurityForPeriodicallyUpdate`: `?1` is `GlobalConstants.DIVIDEND_FREQUENCY_PLUS_DAY`, `?2` is
`getMaxDividendRetry()`. It returns the securities that

- are public, have an ISIN and are no derived instrument;
- have a distribution frequency other than `DF_NONE`;
- are active today and have no row in `bankrupt_security`;
- have no dividend connector, or one that has used up its attempts (`?2 > 0 AND retry_dividend_load >= ?2`);
- are due: no stored dividend has an ex-date within the last `360 / dist_frequency + ?1` days. A security without any
  dividend is due.

The result is then restricted in Java to `Security.canHaveDividendConnector()` and
`SecurityActionHintService.isEligible(security)`, the latter for a valid ISIN. Both are checked right before the query
is sent, because a security may have become private in the meantime.

For a single security (§6.4) neither being due nor being active is required; every other condition applies.

### 6.2 Asking the peers

New service `grafioschtrader.gtnet.SecurityDividendPeerService`, which uses `GNetDatasetClient` and is called outside of
a transaction.

- One `GNetDatasetSession` of 10 minutes covers the run.
- The peers are asked one after the other in the order of `GNetDatasetClient.suppliers`, each only for the securities
  that are still open.
- The securities are sent in batches of `GNetDatasetClient.batchSize`. A failure of scope `SIZE` halves the batch, any
  other failure is handled as in `SecurityStatePeerService`.
- `after` is the newest stored ex-date of the security from `DividendJpaRepository.findLastExDates`, or null.
- A security is settled as soon as one peer has delivered at least one dividend that was stored. Dividends of two peers
  are not mixed in one run.

### 6.3 Checking and storing an answer

Securities that were not asked for or appear more than once in an answer are ignored.

A payment is usable when

- `exDate` lies between `GlobalConstants.OLDEST_TRADING_DAY` and today (UTC) and is later than `after`;
- `payDate` is null, or not before `OLDEST_TRADING_DAY`;
- `amount` and `amountAdjusted` are finite and greater than 0;
- `currency` is a valid ISO 4217 code.

The adjusted amount is calculated with the splits of this instance:

```
factor         = Securitysplit.calcSplitFatorForFromDate(ownSplits, exDate)
adjusted       = amount / factor
matchesSplits  = |adjusted - amountAdjusted| <= 0.001 * amountAdjusted
```

One unusable payment, or one that does not match the splits, discards the whole answer for this security. The security
stays open for the next peer, and the reason is logged with the domain of the peer and the ISIN. Different splits on
the two instances would otherwise produce a series with a jump in it.

Two sources can state the same dividend with slightly different ex-dates. A payment is therefore left out when its
ex-date is at most 4 days after the newest stored one, the currency is the same and `adjusted` differs from the stored
`amountAdjusted` by at most 1 %.

The remaining payments are stored in one transaction per security:

- `amountAdjusted` is the calculated value `adjusted`, `createType` is `PEER_CREATED`, `createModifyTime` is now;
- the newest stored ex-date is read again within the transaction. If it is no longer the one that was sent as `after`,
  a connector has loaded in the meantime and nothing is stored;
- existing dividends, `retryDividendLoad` and `dividendEarliestNextCheck` stay unchanged.

`DividendSplitsHelper.updateDividendSplitData` is not used, because it sets the create type `CONNECTOR_CREATED`.

### 6.4 Background task

New task `SECURITY_DIVIDEND_PEER_LOAD((byte) 64)` in `TaskTypeExtended`, implemented by
`task.exec.SecurityDividendPeerLoadTask`. It allows no entity and `Security`. `doWork` carries no `@Transactional`,
because every query waits for another server.

- **Without an entity** it processes all securities of §6.1. It is queued by
  `@Scheduled(cron = "${gt.dividend.peer.cron:0 33 6 * * SUN}", zone = BaseConstants.TIME_ZONE)` with priority
  `PRIO_VERY_LOW` when `GlobalparametersJpaRepository.isGNetOperational()` is true. An administrator can also start it
  in the task monitor.
- **With a security** it first calculates `amountAdjusted` of its `PEER_CREATED` dividends again from `amount` and the
  stored splits, and then asks the peers for this security if §6.1 allows it. The first step runs without GTNet, too.

A peer that does not answer is no error of the task. The number of securities asked, settled and discarded because of
their splits is logged.

`gt.dividend.peer.cron` is added to `application.properties` with a comment in the style of
`gt.security.action.peer.cron`. It is `-` in `application-e2e.properties`, `application-e2e-gtnet.properties` and
`application-test.properties`.

### 6.5 Where the task is queued

Both places are in `DividendSplitsHelper`:

- `queueFirstLoad`: a new security without a dividend connector for which `canHaveDividendConnector()` is true gets task
  64 where a security with a connector gets task `SECURITY_DIVIDEND_UPDATE_FOR_SECURITY`, five minutes later, so that
  the splits are stored first. This covers the securities created by `GTNetSecurityImportTask`.
- `queueDividendReload`: after a change of the splits, task 64 is queued for every security for which
  `canHaveDividendConnector()` is true, in addition to the reload by a connector. It adjusts the dividends of a peer to
  the new splits. The second reload a few days after a split remains limited to connectors, since only their providers
  convert the amounts late.

### 6.6 Return to a connector

`DividendJpaRepositoryImpl.updateDividendData` deletes the dividends of the create types `CONNECTOR_CREATED` and
`PEER_CREATED` before it stores those of the connector. A load that fails or delivers nothing deletes nothing, as
today.

## 7. Create type

`CreateType` gets `PEER_CREATED((byte) 2)`, "obtained from a GTNet peer". The column `dividend.create_type` is a number
and needs no migration. The enum `CreateType` in `frontend/src/app/entities/dividend.split.ts` gets the same value.

`CreateType` is also used by `Securitysplit` and `TradingDaysMinus`; neither uses the new value. The splits of a peer
keep `CONNECTOR_CREATED`.

No Flyway script, no new table, no new entry in an `ExportDefinition` and no limit key are needed. The export of the
own data and the copy for the demo accounts take over whole rows of `dividend`.

## 8. User interface

- Text of the exchange kind `DIVIDEND_DATA` and of the task `SECURITY_DIVIDEND_PEER_LOAD` in
  `grafioschtrader-common/src/main/resources/message/messages.properties` and `messages_de.properties`: "Dividends" /
  "Dividenden" and "Load dividends from GTNet peers" / "Dividenden von GTNet-Teilnehmern laden".
- `SECURITY_DIVIDEND_PEER_LOAD = 64` in `frontend/src/app/shared/types/task.type.extended.ts` and its help entry
  `HELP_TASK_DESCRIPTION_SPLIT_DIVIDEND` in `frontend/src/app/shared/help/help.ids.ts`.

## 9. Compatibility

- A peer without this version announces no dataset of the kind `DIVIDEND_DATA` and is never asked.
- An older instance drops an unknown kind of a data request (`AbstractDataRequestHandler`) and keeps the row of an
  unknown kind of its peers (`GNetJpaRepositoryImpl`).
- A released version of the dataset never changes; different content becomes version 2.

## 10. Tests

Integration test `SecurityDividendPeerIntegrationTest` against the test database. Provider, checks and storage are the
real ones, only the transport between the instances is replaced, as in `SecurityStatePeerIntegrationTest`:

| Case | Expected result |
|---|---|
| Supplier with dividends of the create types 0, 2 and 5 and one in the future | Only the past ones of type 0 are sent |
| Private security, failing connector, connector with `gtNetSendAllowed` false | Missing in the answer |
| 100 securities instead of one | No additional SQL statements per security |
| Security without dividends, 2 : 1 split, dividend of 1.00 before it | Stored with `amount` 1.00 and `amountAdjusted` 0.50 |
| The receiver does not know this split | Nothing is stored, the next peer is asked |
| Stored history up to 2026-03-10, the peer states the same amount on 2026-03-11 and a new one on 2026-06-10 | Only the dividend of 2026-06-10 is added, the older rows are unchanged |
| A split is recorded after the dividends of a peer were stored | The task with this security halves `amountAdjusted` for 2 : 1, `amount` stays |
| The connector delivers again | Its dividends replace those of types 0 and 2, those of type 5 stay |
| Selection query: working connector, exhausted connector, no connector, not due, marked as bankrupt, `DF_NONE` | Only the exhausted and the missing connector are selected |

Client-only peer test `GTNetAppSecurityDividendDatasetTest` next to `GTNetAppEquitySectorDatasetTest`: a closed kind
answers `NOT_ACCEPTING`, an open one without an agreement `NO_GRANT`, one with an agreement answers, and an unknown
version answers `UNSUPPORTED_DATASET_VERSION`. It belongs to the `--gtnet-app` suite, which is run on request only.

Before the regular load is switched on, the selection query of §6.1 is run read-only against a real database. Its
duration and the number of selected securities are noted, and a sample of the selected securities is checked by hand.

## 11. User manual

- `admindata/gtnet/exchange`: a page about dividends next to `historicalprice` and `lastprice`: opening the kind,
  requesting it from a peer, when a peer is asked, and that a connector always replaces the dividends of a peer.
- `admindata/gtnet`: the new kind in the list of what can be exchanged.
- `admindata/taskdatachangemonitor/taskdescription/splitdividend`: the new task.
- Limitations to state: only past dividends are exchanged; nothing is taken over when the splits of the two instances
  differ; both instances need the same ISIN and currency.

## 12. Acceptance

1. `mvn clean install -DskipTests` ends without a compiler warning, and the integration test of §10 passes.
2. Two instances with an agreement for `DIVIDEND_DATA`: a security without a dividend connector shows the dividends of
   the peer after the task has run for it.
3. The same security with a working connector afterwards has only dividends of the create type 0 and, if there were any,
   5.
4. With the kind closed, or without an agreement, no dividend leaves the instance.
