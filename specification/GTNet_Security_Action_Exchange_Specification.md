# Security Actions over GTNet and in the Instrument Defects

**Code baseline:** backend 0.40.7.1, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`.

Some instrument defects cannot be repaired with another connector. The issuer replaced the instrument: its ISIN
changed, it merged into another fund, or part of it was spun off. The repair is then a security action
(`security_action`) or the end of the instrument (`security.active_to_date`), not a connector setting. Another GTNet
instance has often already recorded that action. This specification lets an instance learn about it through the
existing security metadata lookup and offers it in the **Instrument defects** tab of the watchlist root.

Example: `LU0259321452` (RBS Market Access RICI-Agriculture Index ETF, USD) merged into another ETF. Its last price
is from 2019-11-29, the SIX history connector has exhausted its retries, and its active until date is 2036-01-01.
Four tenants traded it between 2009 and 2010 and hold no units. The correct repair is an ISIN change dated on the
merger, or at least an active until date in 2019.

## 1. Decisions

| Topic | Decision |
|---|---|
| Transport | Security actions travel inside the response of the security metadata lookup (`GT_NET_SECURITY_LOOKUP_SEL_C` / `_RESPONSE_S`). No new exchange kind and no new message code: a peer that supplies `SECURITY_METADATA` supplies the actions of the same public securities. |
| Batch lookup | `GT_NET_SECURITY_BATCH_LOOKUP_*` (the GTNet security import) carries no actions. |
| Direction | Pull only. A peer never pushes an action, and nothing is adopted automatically. |
| Identity | Instruments are matched by ISIN and currency, never by id. An action is identified by type, old ISIN and action date. |
| Adoption | Only an administrator adopts an action, through the existing create dialog, prefilled. The local checks of `SecurityActionService.createSecurityAction` apply unchanged. |
| Visibility | Every user who sees the defect sees the hint. The menu entry for adopting an action is offered only to an administrator. |
| End without action | A peer's past active until date is offered as a correction of the local active until date, opened in the edit dialog of the security. |
| Ending the old security | An ISIN change ends the old security when no tenant holds units of it on the action date. |

## 2. Wire format

### 2.1 `SecurityGtnetLookupDTO`

New field, serialized only when not empty:

```java
@Schema(description = "Security actions this instance recorded for the security as old or parent security")
@JsonInclude(JsonInclude.Include.NON_EMPTY)
private List<SecurityActionGtnetDTO> securityActions;
```

The DTO already carries `activeToDate`; §4.2 relies on it.

### 2.2 `SecurityActionGtnetDTO` (new, `grafioschtrader.gtnet.model` next to `SecurityGtnetLookupDTO`)

| Field | Type | Source in `SecurityAction` |
|---|---|---|
| `actionType` | `SecurityActionType` | `getActionType()` |
| `actionDate` | `LocalDate`, `@JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)` | `actionDate` |
| `isinOld` | `String` | `isinOld` |
| `isinNew` | `String` | `isinNew`; null for a spin-off |
| `currencyNew` | `String` | `securityNew.currency`; null for a spin-off |
| `fromFactor`, `toFactor` | `Integer` | `fromFactor`, `toFactor` |
| `note` | `String` | `note` |
| `allotments` | `List<SecurityActionAllotmentGtnetDTO>` | spin-off only |

`SecurityActionAllotmentGtnetDTO`: `isinNew`, `currencyNew` (from `securityNew`), `fromFactor`, `toFactor`,
`costAllocation`, `costAllocationSource`, `taxTreatmentDe`, `costAllocationDe`.

Not transferred: ids, `affectedCount`, `appliedCount`, `createdBy`, `creationTime`, and the history basis fields
(`providerSplitFactor`, `historyBasis*`, `historyFactor`, `historyConnector`, `historyUrlExtend`,
`historyBasisApplied`). Those describe the local connector and are recomputed on adoption.

### 2.3 Supplier side — `SecurityLookupHandler.toDTO`

For each security in the response, add the actions in which it is the old security (`ISIN_CHANGE`) or the parent
(`SPIN_OFF`), ordered by `actionDate`. A new repository method on `SecurityActionJpaRepository` reads them by
`id_security_old` for all securities of the response in one query. Leave out an action whose new security,
or any allotment's new security, is a private security (`id_tenant_private IS NOT NULL`).

### 2.4 Compatibility

- A requester on an older version ignores `securityActions`. Add a test that deserializes a
  `SecurityLookupResponseMsg` holding the new field with the `ObjectMapper` that `GTNetSecurityLookupService` uses
  and asserts that it succeeds. If it fails, the field must be gated by the protocol version of the peer.
- A response from an older supplier has no field; the requester treats it as an empty list.

## 3. Requester side

`GTNetSecurityLookupService.lookupSecurity` already collects the DTOs of all peers with `sourceDomain`. Nothing
changes there; the actions arrive inside each hit.

## 4. Instrument defects

### 4.1 Where the hint appears

`DefectSuggestionService.getSuggestions` (opened for one selected security) already runs one GTNet lookup. It now
evaluates two further suggestion kinds besides the connector and product link suggestions, for the same securities
(public, with currency and ISIN or ticker). They do not depend on a particular defect field: a security with any
defect qualifies.

The defect list itself makes no GTNet request. `gtnetSuggestionsAvailable` keeps its meaning.

### 4.2 Suggestion kinds

`DefectSuggestion` gains a kind (`DefectSuggestionKind`: `CONNECTOR`, `PRODUCT_LINK`, `SECURITY_ACTION`,
`ACTIVE_TO_DATE`) and, for the new kinds, the fields `securityAction` (`SecurityActionGtnetDTO`) and `activeToDate`.
The existing `field` stays set for the first two kinds and is null for the new ones.

Rules in `DefectSuggestionFilter`:

1. **`SECURITY_ACTION`** — for each action of a matching hit (`sameSecurity`) that has no local counterpart.
   A local counterpart is a `security_action` with the same type, the same `isin_old` and the same `action_date`.
   Identical actions of several peers are merged into one suggestion with all `sourceDomains`, as connector
   suggestions are. Actions that differ only in date or new ISIN stay separate suggestions.
2. **`ACTIVE_TO_DATE`** — when a hit's `activeToDate` lies before today and before the local active until date,
   and no `SECURITY_ACTION` suggestion exists for the security. Several peers with different dates give several
   suggestions.

### 4.3 Applying

| Kind | Who | Effect |
|---|---|---|
| `SECURITY_ACTION`, `ISIN_CHANGE` | administrator | opens `SecurityActionCreateDialogComponent` with old security, new ISIN, action date, factors and a note naming the source domains |
| `SECURITY_ACTION`, `SPIN_OFF` | administrator | opens the same dialog with `initialType = 'SPIN_OFF'`, parent, date and the allotments |
| `ACTIVE_TO_DATE` | user with edit rights on the security | opens the edit dialog of the security through `defectSuggestionPrefill` with `activeToDate` set |

The create dialog needs an input carrying the prefill (a `SecurityActionPrefill` built from
`SecurityActionGtnetDTO`). The successor is created on save by the existing path of `createSecurityAction`
(provider lookup for the new ISIN, else a copy of the old security). A non-administrator sees the suggestion row
without the apply entry, with the text `SECURITY_ACTION_ADMIN_ONLY`.

After an action is adopted, the next suggestion request finds the local counterpart (§4.2 rule 1) and drops it.

## 5. Ending the old security of an ISIN change

`SecurityActionService.endUntradedOldSecurity` today ends the old security only when it has no transaction at all.
Replace that condition: end it when no tenant holds units of the old security at the end of the action date.
Compute the units from the transactions `createSecurityAction` already loads for the old security, with
`remainingUnitsByAccount(transactions, actionDate, …)`, the method `applySecurityAction` books the pairs from; the old
security ends when that map is empty. `LU0259321452` then ends on adoption although four
tenants traded it.

The end date stays the action date, never before `activeFromDate`; an earlier end is kept.

## 6. Texts

New application keys in `grafioschtrader-common/.../message/messages{,_de}.properties`:

| Key | English | German |
|---|---|---|
| `SECURITY_ACTION_SUGGESTED` | Security action recorded elsewhere | Wertpapieraktion anderswo erfasst |
| `ACTIVE_TO_DATE_SUGGESTED` | Earlier active until date | Früheres Aktiv bis Datum |
| `ADOPT_SECURITY_ACTION` | Adopt security action | Wertpapieraktion übernehmen |
| `SECURITY_ACTION_ADMIN_ONLY` | Only an administrator can adopt a security action | Nur ein Administrator kann eine Wertpapieraktion übernehmen |

The enum constants of `DefectSuggestionKind` need their keys as well.

## 7. Tests

- `DefectSuggestionFilterTest`: the two new kinds — action without and with local counterpart, merge of identical
  actions from two domains, two differing actions, past and future peer active until date, no `ACTIVE_TO_DATE` when a
  `SECURITY_ACTION` exists.
- `SecurityLookupHandler`: an action of a public old security is in the DTO; one with a private new security is not.
  Against the test database, like `SecurityLookupHandlerRejectionTest`.
- The compatibility test of §2.4.
- `SecurityActionService`: the old security ends when all tenants sold before the action date and stays active when
  one tenant still holds units. Against the test database.

## 8. Stages

1. Backend: §2, §3, §4.2, §5, the tests of §7.
2. Frontend: the two kinds in `DefectSuggestionTableComponent`, the prefill of the create dialog, §4.3, the texts.
3. gt-user-manual: the pages **Instrumentdefekte** and **ISIN-Änderung**.

## 9. Limitations

- The hint needs at least one peer that supplies security metadata and recorded the action. Without GTNet the
  administrator records the action by hand as before.
- Only the security lookup of the selected instrument asks GTNet; the defect list does not show in advance which
  instruments have a recorded action elsewhere.
- A chain of ISIN changes is offered one step at a time: after adopting the first, the successor may show the next.
