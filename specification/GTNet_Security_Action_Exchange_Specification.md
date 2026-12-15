# Security Actions over GTNet in the Instrument Defects

**Code baseline:** backend 0.40.7.1, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`.

Some instrument defects cannot be repaired with another connector. The issuer replaced the instrument: its ISIN
changed, it merged into another fund, or part of it was spun off. The repair is then a security action or the end of
the instrument, and another GTNet instance has often already recorded it. The backend offers both as correction
suggestions of a defective security; this specification shows them in the **Instrument defects** tab of the watchlist
root and lets the user adopt them.

Example: `LU0259321452` (RBS Market Access RICI-Agriculture Index ETF, USD) merged into another ETF. Its last price
is from 2019-11-29, and its active until date is 2036-01-01.

## 1. Decisions

| Topic | Decision |
|---|---|
| Adoption | Only an administrator adopts a security action, through the existing create dialog, prefilled. The checks of `SecurityActionService.createSecurityAction` apply unchanged. |
| Visibility | Every user who sees the defect sees the suggestion. The menu entry for adopting an action is offered only to an administrator. |
| End without action | A peer's past active until date is adopted in the edit dialog of the security by a user with edit rights. |
| Successor | Created on save by the existing path of `createSecurityAction` (provider lookup for the new ISIN, else a copy of the old security), not from the GTNet data. |

## 2. What the backend delivers

`GET` suggestions of `SecuritycurrencyDefectResource.getSuggestions` return `DefectSuggestion` with:

| Field | Content |
|---|---|
| `kind` | `CONNECTOR`, `PRODUCT_LINK`, `SECURITY_ACTION` or `ACTIVE_TO_DATE` (`DefectSuggestionKind`) |
| `field` | column of the defective field; null for the last two kinds |
| `sourceDomains` | the instances offering the suggestion |
| `securityAction` | for `SECURITY_ACTION`: `SecurityActionGtnetDTO` with `actionType`, `actionDate`, `isinOld`, `isinNew`, `currencyNew`, `fromFactor`, `toFactor`, `note`, `allotments` (`isinNew`, `currencyNew`, `fromFactor`, `toFactor`, `costAllocation`, `costAllocationSource`, `taxTreatmentDe`, `costAllocationDe`) |
| `activeToDate` | for `ACTIVE_TO_DATE`: the earlier end, `yyyy-MM-dd` |

`SECURITY_ACTION` suggestions come ordered by action date; `ACTIVE_TO_DATE` suggestions appear only when there is no
`SECURITY_ACTION` suggestion.

## 3. Frontend

### 3.1 Model

`frontend/src/app/securitycurrency/model/instrument-defect.ts`: `DefectSuggestion` gains `kind`, `securityAction`
and `activeToDate`, with interfaces `SecurityActionGtnet` and `SecurityActionAllotmentGtnet` mirroring §2. `field`
becomes `string | null`.

### 3.2 `DefectSuggestionTableComponent`

- A column `kind` with `TranslateValue.NORMAL`.
- The value column shows for `SECURITY_ACTION` the type, the new ISIN (or the delivered ISINs of a spin-off) and the
  ratio, for `ACTIVE_TO_DATE` the date. Build the text in a pure function `describeDefectSuggestion` beside the model,
  covered by a Vitest spec.
- The action date of a `SECURITY_ACTION` appears in a date column.

### 3.3 Applying

| Kind | Menu entry | Shown when | Effect |
|---|---|---|---|
| `CONNECTOR`, `PRODUCT_LINK` | existing **Übernehmen** | as today | as today |
| `SECURITY_ACTION` | `ADOPT_SECURITY_ACTION` | the user is an administrator | opens `SecurityActionCreateDialogComponent` prefilled (§3.4) |
| `ACTIVE_TO_DATE` | existing **Übernehmen** | the user may edit the security | opens `SecurityEditComponent` through `defectSuggestionPrefill` with `activeToDate` set |

A non-administrator sees a `SECURITY_ACTION` row without the menu entry; the row's tooltip is
`SECURITY_ACTION_ADMIN_ONLY`. `SecurityEditComponent.applyDefectSuggestionPrefill` handles `ACTIVE_TO_DATE` by
setting the `activeToDate` control; its other branches keep their test of `field`.

### 3.4 Prefill of the create dialog

`SecurityActionCreateDialogComponent` gains `readonly prefill = input<SecurityActionPrefill | null>(null)`.
`SecurityActionPrefill` carries the old security (`idSecuritycurrency`, name, ISIN — known locally) and the
`SecurityActionGtnet` of the suggestion. On opening the dialog fills:

- `ISIN_CHANGE`: old security, new ISIN, action date, from/to factor, and a note `GTNet: <domains>` followed by the
  peer's note.
- `SPIN_OFF`: `initialType` `SPIN_OFF`, parent, action date, and one allotment row per delivered security with
  ratio, cost allocation and German tax treatment. A delivered ISIN without a local security is entered as the
  dialog does for a new delivered security.

After a successful save the defects tab reloads the suggestions of the selected security; the adopted action is then
no longer suggested.

## 4. Texts

Application keys in `grafioschtrader-common/.../message/messages{,_de}.properties`:

| Key | English | German |
|---|---|---|
| `KIND` (if missing) | Kind | Art |
| `CONNECTOR` | Connector | Konnektor |
| `SECURITY_ACTION` | Security action | Wertpapieraktion |
| `ACTIVE_TO_DATE` | Active until date | Aktiv bis Datum |
| `ADOPT_SECURITY_ACTION` | Adopt security action | Wertpapieraktion übernehmen |
| `SECURITY_ACTION_ADMIN_ONLY` | Only an administrator can adopt a security action | Nur ein Administrator kann eine Wertpapieraktion übernehmen |

`PRODUCT_LINK` exists. Check each key for an existing one with another meaning before adding it
(`node scripts/nls-tool.mjs check`).

## 5. Stages

1. Frontend: §3 and §4.
2. gt-user-manual: the pages **Instrumentdefekte** (both new suggestion kinds, who may adopt them) and
   **ISIN-Änderung** (an old security without holdings on the action date ends on that date).

## 6. Limitations

- A suggestion needs at least one peer that supplies security metadata and recorded the action or the end. Without
  GTNet the administrator records the action by hand.
- Only the lookup of the selected security asks GTNet; the defect list does not show in advance which securities have
  an action recorded elsewhere.
- A chain of ISIN changes is offered one step at a time: after adopting the first, the successor may show the next.
- Deleting an adopted ISIN change does not restore the active until date of the old security.
