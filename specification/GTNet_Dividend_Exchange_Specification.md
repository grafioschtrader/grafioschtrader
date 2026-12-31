# Dividends from GTNet Peers — Specification

**Code baseline:** backend 0.41.2, highest Flyway script `V0_41_3__import_template_rights.sql` (test copy
`V34__import_template_rights.sql`).

## 1. Goal

An instance that has no working dividend connector for a security obtains the past dividends from its GTNet peers. The
own connector stays the preferred source; a peer only fills the gap.

Dividends become an exchange kind of their own, `DIVIDEND_DATA`, with the dataset `security-dividend`. The
administrator decides about them separately from prices and security metadata, and for every single peer.

A **working** dividend connector is one that is set and has not used up its attempts: `retryDividendLoad` is below
`GlobalparametersService.getMaxDividendRetry()`, or that limit is 0.

Not part of this work:

- pushing dividends to peers, or comparing the dividends of a working connector with those of a peer;
- a regular exchange of splits. They travel with the security metadata (`SecurityGtnetLookupDTO.splits`) and are taken
  over in the security search and in the GTNet security import;
- announced dividends whose ex-date lies in the future.

## 2. Decisions

| Topic | Decision | Reason |
|---|---|---|
| Place | Own exchange kind, not a field of the security metadata | The rows per security are many, they grow continuously, and metadata is answered to every connected peer without an agreement |
| Agreement | Required, and the own kind is opened by hand only | Many dividends come from providers with an API key |
| Reach of the release | An opened kind releases all dividends this instance has obtained itself (create type 0), whichever connector or calendar delivered them | The table does not keep the source of a row, and no connector that delivers dividends can be excluded from sending today |
| Order of sources | Connector first, peers only without a working one. A connector that answers with an empty list is working | A connector delivers one consistent source; its failure is what the attempts count |
| Amount of data | A query always asks for the complete past history | Only securities that are due are asked for, so the answers are small. Gaps before a stored dividend are filled, and no position has to be kept between two queries |
| Several peers | All peers are asked, one series per security is used | The histories of the peers differ in length. Mixing them would combine different sources |
| Own rows | Rows of a connector, the calendar or a user are never changed or deleted by a peer | The own data stays the reference |
| Origin | New value `CreateType.PEER_CREATED` | A connector can replace the rows, and they are never passed on to a third instance |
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
record Listing(String isin, String currency)
record Answer(List<Series> series)
record Series(String isin, String currency, List<Payment> payments)
record Payment(LocalDate exDate, LocalDate payDate, Double amount, Double amountAdjusted, String currency)
```

- A series is complete: it contains every past dividend the supplier may send, ordered by ex-date. There is no
  continuation.
- Several payments on one ex-date are allowed, for example a regular and a special dividend.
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
2. it has a working dividend connector (§1) that is registered on this instance and whose `isGtNetSendAllowed()` is
   true;
3. it has at least one and at most 2000 dividends of the create type `CONNECTOR_CREATED` with an ex-date up to today
   (UTC). These are the payments of the series.

Dividends entered by a user and those obtained from a peer are never sent. An unknown security, a private one and one
without a series are all missing in the answer, so that nobody learns which case it is.

The dividends of all securities are read with one query. It is a new repository method that restricts the create type
and the ex-date in SQL. In `GNetDatasetAnswer`, `found` is the number of series and `transferred` the number of
payments.

`isGtNetSendAllowed()` can be turned off only for generic connectors, and these deliver no dividends. The check is there
for a later dividend connector; the text `GT_NET_SEND_ALLOWED` of the option keeps naming prices only.

## 6. Consumer

### 6.1 Securities the peers are asked for

A security **may use peers** when all of these hold:

- `SecurityActionHintService.isEligible(security)`: it is public and has a valid ISIN;
- `Security.canHaveDividendConnector()`: its kind of instrument pays dividends and its frequency is not `DF_NONE`;
- it has no working dividend connector (§1).

The weekly run selects its securities with the new named query `Dividend.getIdSecurityForPeerUpdate`, documented in
`DividendJpaRepository`. It covers the conditions above as far as SQL can, and additionally requires that the security

- is active today and has no row in `bankrupt_security`;
- is **due**. With `interval = 360 / dist_frequency + GlobalConstants.DIVIDEND_FREQUENCY_PLUS_DAY` days it is due when
  no stored dividend has an ex-date within the last `interval` up to today, or when none has an ex-date more than one
  year ago.

Only ex-dates up to today count, because an announced dividend would otherwise hide a missing one. The second case of
being due covers a security of which only a recent dividend of the calendar is stored: its history is still missing. A
security with the frequency `DF_AD_HOC` (value 99) has an interval of about 14 days and is therefore asked for in most
weeks; its next dividend cannot be foreseen, and the question costs one entry of a query.

The conditions that SQL does not cover are applied in Java right before a query is sent, because a security may have
become private in the meantime.

For a single security (§6.4) neither being due nor being active is required.

### 6.2 Asking the peers

New service `grafioschtrader.gtnet.SecurityDividendPeerService`, which uses `GNetDatasetClient` and is called outside of
a transaction.

- One `GNetDatasetSession` of 10 minutes covers the run.
- The securities are processed in random order in slices of 100. A run that ends early has thereby not always left out
  the same securities.
- For each slice every peer of `GNetDatasetClient.suppliers` is asked, in batches of at most
  `GNetDatasetClient.batchSize`. The peers are determined again for each slice, since an administrator can end an
  agreement during the run.
- A failure of scope `SIZE` halves the batch. A failure of scope `QUERY` leaves out this batch for this peer. After any
  other failure the peer is no longer asked; the session remembers it.
- Then the slice is stored (§6.3), and the next one follows.
- The run ends when the session has expired, which `ask` reports with scope `QUERY` only and is therefore checked with
  `isExpired()`. It is interrupted between two queries with a `TaskInterruptException`. What has been stored stays.

### 6.3 Checking, choosing and storing a series

**Checks without the database.** A series is dropped when it was not asked for, when the answer contains it more than
once, when it is empty or has more than 2000 payments, or when one of its payments is unusable. The other series of the
answer are not affected. A payment is usable when

- `exDate` lies between `GlobalConstants.OLDEST_TRADING_DAY` and today (UTC);
- `payDate` is null, or not before `OLDEST_TRADING_DAY`;
- `amount` and `amountAdjusted` are finite, greater than 0 and still greater than 0 after rounding to the 8 and 10
  decimals of their columns;
- `currency` satisfies `@ValidCurrencyCode` and is written in upper case.

The order of the payments does not matter. Payments that agree in ex-date, amount and currency count once.

**Order of the series.** Of the remaining series for one security, those whose last ex-date is at most 7 days before
the newest last ex-date of all come first; among them the one with the earliest first ex-date; then the order of the
peers, which reflects their priority.

**Storing.** Each security is processed in a transaction of its own, without a network access. Its first statement is
`SecurityJpaRepository.findByIdForSecurityAction`, the lock that the changes of splits use as well. Under the lock the
security must still have the ISIN and the currency that were asked for and may still use peers. Then the splits and the
dividends of the security are read, and the first series in the order above that passes these two checks is used:

1. *Splits.* For every payment

   ```
   factor   = Securitysplit.calcSplitFatorForFromDate(ownSplits, exDate)
   adjusted = amount / factor
   |adjusted - amountAdjusted| <= 0.001 * amountAdjusted
   ```

   Different splits on the two instances would otherwise produce a series with a jump in it.
2. *Own dividends.* The latest payments, at most four, that have a stored dividend of the create type 0 or 5 in the same
   currency within 7 days are compared with the nearest one. The median deviation of `adjusted` from the stored
   `amountAdjusted` is at most 3 %. Without a common payment there is nothing to compare.

The own dividends can be calculated with older splits when the connector failed before a split. The second check then
rejects the series, so that no jump arises between the two parts.

The series that is used is stored as follows. Two dividends are **the same payment** when they have the same currency,
their ex-dates are at most 7 days apart and their adjusted amounts differ by at most 3 %.

1. The stored `PEER_CREATED` dividends from the first to the last ex-date of the series are deleted. Those outside this
   period stay, because an earlier series may have been longer.
2. Each remaining stored dividend takes at most one payment out of the series: first one on the same ex-date, the one
   with the nearest amount if there are several, whatever its amount is; otherwise the nearest one that is the same
   payment.
3. The payments that are left are stored with `adjusted` as `amountAdjusted`, the create type `PEER_CREATED` and the
   current time as `createModifyTime`.

`retryDividendLoad`, `dividendEarliestNextCheck` and the other dividends stay unchanged.
`DividendSplitsHelper.updateDividendSplitData` is not used, because it sets the create type `CONNECTOR_CREATED`.

The limits of 7 days and 3 % are those of `DividendRanking` (`SAME_EVENT_DAYS`, `SAME_AMOUNT_PERCENT`), which become
accessible for this purpose. The rule for the same payment is one method used in §6.3, §6.6 and for the calendar.

A series that fails a check is logged with the domain of the peer, the ISIN and the reason. When storing one security
fails, the error is logged and the run continues.

### 6.4 Background task

New task `SECURITY_DIVIDEND_PEER_LOAD((byte) 64)` in `TaskTypeExtended`, implemented by
`task.exec.SecurityDividendPeerLoadTask`.

- `getAllowedEntities()` returns `List.of("", Security.class.getSimpleName())`, so that an administrator can start it
  for all securities or for one.
- `canBeInterrupted()` is true. `removeAllOtherPendingJobsOfSameTask()` stays false, because the weekly run would
  otherwise delete the waiting tasks of single securities.
- `doWork` carries no `@Transactional`, because every query waits for another server.
- The task belongs to the main queue, which runs one task at a time. It never overlaps with the tasks that load
  dividends from a connector.

**Without an entity** it processes the securities selected in §6.1. It is queued by
`@Scheduled(cron = "${gt.dividend.peer.cron:0 33 6 * * SUN}", zone = BaseConstants.TIME_ZONE)` with priority
`PRIO_VERY_LOW` when `GlobalparametersJpaRepository.isGNetOperational()` is true.

**With a security** it does two things:

1. It calculates `amountAdjusted` of the `PEER_CREATED` dividends of this security again from `amount` and the stored
   splits, under the lock of §6.3. This does not depend on GTNet, the frequency or the connector.
2. It asks the peers when the security may use them (§6.1) and GTNet is operational.

A peer that does not answer is no error of the task. The numbers of securities asked for, stored and rejected are
logged, and whether the run ended early.

`gt.dividend.peer.cron` is added to `application.properties` with a comment in the style of
`gt.security.action.peer.cron`, which says that every peer with an agreement learns the securities asked for. It is `-`
in `application-e2e.properties`, `application-e2e-gtnet.properties` and the `application-test.properties` of
`grafioschtrader-server`.

### 6.5 Where the task is queued for one security

No second task is queued while one for the same security is waiting
(`existsByIdTaskAndIdEntityAndProgressStateType`).

| Place | Rule |
|---|---|
| `DividendSplitsHelper.queueFirstLoad`, used by `GTNetSecurityImportTask` | A security without a dividend connector that may use peers gets task 64, five minutes later. With a connector it gets task 31 as today |
| `SecurityJpaRepositoryImpl.afterSave` | A new security without a dividend connector, and one whose dividend connector was removed, gets task 64 ten minutes later if it may use peers and GTNet is operational. Task 31 is queued only when a dividend connector is set; it fails without one |
| `DividendSplitsHelper.queueDividendReload` | After every change of the splits, task 64 is queued one minute later, also for a security with a connector or with `DF_NONE`. The task finds out whether there is anything to do. The reload by a connector stays as it is |

The delays let a queued split job run first. If the splits arrive later nevertheless, their storage queues task 64 again
through `queueDividendReload`, and a series rejected because of the splits gets its second chance.

### 6.6 Return to a connector

The changes are in `DividendJpaRepositoryImpl.loadAllDividendDataFromConnectorAndUpdate` and apply to the periodic update
and to the load of a single security:

- **Connector delivers dividends.** Those of the create type 0 are replaced as today. The `PEER_CREATED` dividends from
  the first to the last delivered ex-date are deleted, and so are those outside this period that are the same payment as
  a delivered one. The others stay: a connector may deliver a shorter history than the peer.
- **Shortcuts.** The method returns without storing when the number of delivered dividends equals the number of those
  entered by a user, or when both end on the same ex-date. Neither shortcut applies while a `PEER_CREATED` dividend
  exists.
- **Connector delivers nothing, or fails.** Dividends of a peer stay.
- **Attempts.** Every answer without an error sets `retryDividendLoad` to 0, also when the method returns early. The
  security then has a working connector and the peers are no longer asked for it.

`addMissingCalendarDividends` leaves out a dividend of the calendar when a stored dividend has the same ex-date or is
the same payment. The calendar and a peer can state ex-dates that differ by a day.

After an administrator has reset the attempts, `getIdSecurityForPeriodicallyUpdate` selects the security at the next
expected dividend, as for any other security. Saving another connector loads it at once.

## 7. Create type and its consequences

`CreateType` gets `PEER_CREATED((byte) 2)`, "obtained from a GTNet peer". The column `dividend.create_type` is a number
and needs no migration. `CreateType` is also used by `Securitysplit` and `TradingDaysMinus`; neither uses the new value.
The splits of a peer keep `CONNECTOR_CREATED`.

| Place | Change |
|---|---|
| `GTNetSecurityImpPosJpaRepositoryImpl.deleteLinkedSecurity` | Deletes the dividends of the create type 2 like those of type 0. Otherwise `FK_Dividend_Security` prevents an import from being undone. Those of type 5 still prevent it |
| `ConnectorSearchService.rankDividends` | Passes the stored dividends without those of the create type 2 to `DividendRanking`. The peer may have used the very connector that is examined, so its dividends confirm nothing |
| `SecurityLookupHandler`, `dividendCount` | Counts without the create type 2. The metadata goes to every connected peer and would otherwise tell that this instance has dividends of a peer |
| `StateOptionService` | No change. A dividend of a peer does show that a security distributes |
| Reports | No change. Total return, dividend yield, the simulation and the check for missing dividends in the transactions use the dividends of a peer like any other. No transaction is created from them |

No Flyway script, no new table, no new entry in an `ExportDefinition` and no limit key are needed. The export of the own
data and `Tenant.copyDemoDividends` take over the create type.

## 8. User interface

- Text of the exchange kind `DIVIDEND_DATA` and of the task `SECURITY_DIVIDEND_PEER_LOAD` in
  `grafioschtrader-common/src/main/resources/message/messages.properties` and `messages_de.properties`: "Dividends" /
  "Dividenden" and "Load dividends from GTNet peers" / "Dividenden von GTNet-Teilnehmern laden".
- `SECURITY_DIVIDEND_PEER_LOAD = 64` in `frontend/src/app/shared/types/task.type.extended.ts` and its help entry
  `HELP_TASK_DESCRIPTION_SPLIT_DIVIDEND` in `frontend/src/app/shared/help/help.ids.ts`.
- `PEER_CREATED = 2` in the enum `CreateType` of `frontend/src/app/entities/dividend.split.ts`, and the existing icon
  `download` for it in `DividendSplitSvgCreator.createTypeIconMap`. Without an entry the column of the origin stays
  empty.

## 9. Compatibility

- A peer without this version announces no dataset of the kind `DIVIDEND_DATA` and is never asked.
- An older instance drops an unknown kind of a data request (`AbstractDataRequestHandler`) and keeps the row of an
  unknown kind of its peers (`GNetJpaRepositoryImpl`).
- A released version of the dataset never changes; different content becomes version 2.

## 10. Tests

### 10.1 Integration test

`SecurityDividendPeerIntegrationTest` with `@GTIntegrationTestContext` against the test database. Provider, checks and
storage are the real ones, only the transport between the instances is replaced, as in
`SecurityStatePeerIntegrationTest`. A connector of the test takes the place of a provider, as in
`DividendCalendarIntegrationTest`. Every case checks ex-dates, both amounts and the create types.

| Supplier | Expected result |
|---|---|
| Dividends of the create types 0, 2 and 5 and one in the future | Only the past ones of type 0 are sent, two of the same ex-date both |
| Private security, exhausted connector, connector whose `isGtNetSendAllowed()` is false | Missing in the answer |
| 100 securities instead of one | No additional SQL statement per security |

| Receiver | Expected result |
|---|---|
| No dividend stored, split 2 : 1, dividend of 1.00 before it | `amount` 1.00, `amountAdjusted` 0.50, type 2 |
| The split is missing here | Nothing is stored; a series of the next peer that fits is used |
| Split on the ex-date itself | Stored, both sides use the same factor |
| Exhausted connector, one dividend of the calendar on 10 June, the peer has five years up to this day | The older ones are added, the one of 10 June exists once and stays type 0 |
| Same case, the peer states 11 June | No second dividend |
| Regular dividend stored, the peer states a regular and a special one on the same day | Only the special one is added |
| Weekly payments of the same amount, one of them stored | The others are added |
| Stored amounts of type 0 deviate by the factor of a split | The series is not used |
| Two peers, one with two years and one with ten years up to the same day | The longer series is used |
| One payment with a negative amount, a null element, an ISIN that was not asked for | Only the series concerned is dropped |
| The same answer twice | The second run changes neither the number nor the amounts |
| The security becomes private, its ISIN changes, or its connector works again between query and storage | Nothing is stored |

| Later changes | Expected result |
|---|---|
| Split 2 : 1 recorded, removed again, and a reverse split; also with `DF_NONE` and with a working connector | `amountAdjusted` follows, `amount` stays, no query to a peer for the last two |
| Connector delivers March and June; type 2 in March, type 5 in June; periodic and single load; also with equal numbers of delivered and entered dividends | March is type 0, June stays type 5, no type 2, `retryDividendLoad` is 0 |
| Connector delivers from 2020 on, type 2 exists from 2010 on | Type 2 until 2019, type 0 afterwards |
| Connector delivers nothing | Type 2 stays, `retryDividendLoad` is 0, the selection leaves the security out |
| Connector fails | Type 2 stays, `retryDividendLoad` increases |
| Import undone with dividends of type 2, and with one of type 5 | The security is deleted; it is not deleted |
| New security without a connector, and connector removed | One waiting task 64, no task 31 |
| Only dividends of type 2 are stored | The connector search confirms and excludes no connector because of them |

The selection query is tested with: working connector, exhausted connector, no connector, not due, only an announced
dividend, only a recent dividend, marked as bankrupt, `DF_NONE`, `DF_AD_HOC`, a bond held directly and a derived
instrument.

The lock is tested with two real transactions, because a rollback-only test cannot show it.

### 10.2 Peer test

Client-only test `GTNetAppSecurityDividendDatasetTest`, added to `@SelectClasses` of `GTNetApplicationPeerTestSuite`,
since `--gtnet-app` runs only the classes named there. Peer B holds a public security with a dividend it would send. A
closed kind answers `NOT_ACCEPTING`, an open one without an agreement `NO_GRANT`, and an unknown version
`UNSUPPORTED_DATASET_VERSION`. With an agreement the answer contains exactly the values of this dividend. The suite is
run on request only.

### 10.3 Check against real data

Before the weekly run is switched on, the selection query is run read-only against a real database. Its duration and the
number of selected securities are noted, and a sample is checked by hand. The limits of 7 days and 3 % are checked with
the stored dividends of two real instances for the same securities: how many payments they take as the same, and which
of the others are neighbours within 7 days.

## 11. User manual

- `admindata/gtnet/exchange`: a page about dividends next to `historicalprice` and `lastprice`: opening the kind,
  requesting it from a peer, when the peers are asked, and how a connector replaces the dividends of a peer. It says that
  opening the kind releases all dividends this instance has obtained itself, those of the calendar included.
- `admindata/gtnet`: the new kind in the list of what can be exchanged.
- `admindata/taskdatachangemonitor/taskdescription/splitdividend`: the new task.
- The description of the dividend table of the watchlist: the icon for the origin.
- Limitations to state: only past dividends are exchanged; both instances need the same ISIN and currency; nothing is
  taken over when the splits of the two instances lead to different amounts or when the amounts contradict the own ones;
  a connector that answers without any dividend counts as working, so it has to be removed before a peer is asked.

## 12. Acceptance

1. `mvn clean install -DskipTests` ends without a compiler warning, and the integration test of §10.1 passes.
2. Two instances, the kind opened on the supplier, an agreement, and a public security with the same ISIN, currency and
   splits and a frequency other than `DF_NONE`. Without a dividend connector it shows the complete past dividends of the
   peer after the task has run for it, marked as obtained from a peer.
3. The same security with a working connector afterwards has the dividends of the connector for the period it covers.
4. With the kind closed, or without an agreement, no dividend leaves the instance. The metadata names at most the number
   of the dividends this instance has obtained itself or that a user has entered.
