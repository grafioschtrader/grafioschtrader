# Security Actions over GTNet in the Instrument Defects

**Code baseline:** backend 0.40.7.1, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`.

Some instrument defects cannot be repaired with another connector. The issuer replaced the instrument: its ISIN
changed, it merged into another fund, or part of it was spun off. The repair is then a security action or the end of
the instrument, and another GTNet instance has often already recorded it. The **Instrument defects** tab of the
watchlist root offers both as correction suggestions of a defective security. This specification covers the user
manual for that behaviour.

Example: `LU0259321452` (RBS Market Access RICI-Agriculture Index ETF, USD) merged into another ETF. Its last price
is from 2019-11-29, and its active until date is 2036-01-01.

## 1. Behaviour to document

Verify each statement against the code before writing it down; the sources are
`DefectSuggestionTableComponent`, `InstrumentDefectTreeTableComponent`, `SecurityActionCreateDialogComponent`,
`DefectSuggestionFilter` and `SecurityActionService.createSecurityAction`.

| Topic | Behaviour |
|---|---|
| Where | The suggestions of a security appear in the expanded row of each of its defects. A security action or an earlier end concerns the security as a whole and is listed with every defect of it, together with the field-specific suggestions of that defect. |
| Columns | Kind of correction (connector, product link, security action, active until date), source instances, description of a security action (type, old and new ISIN or delivered ISINs, ratio other than 1:1), date (action date or earlier end), connector, URL extension, product link. |
| Security action | Only an administrator sees **Wertpapieraktion übernehmen**. It opens the create dialog of security actions, filled with the local security, the date, the ratio and the new ISIN of an ISIN change or the delivered securities of a spin-off, and a note `GTNet: <instances>` followed by the note of the first instance. The administrator checks and saves it like an own entry. Other users see the suggestion but cannot adopt it. |
| Earlier end | Offered only when no instance recorded a security action, and only for an end before today and before the own end. **Übernehmen** opens the edit dialog of the security with the active until date set; a user without edit rights creates a change request as for every other correction. |
| After saving | The defects of the security are read again and GTNet is asked anew, so an adopted action is no longer offered. |
| ISIN change | An old security that no account holds on the action date ends on that date when the ISIN change is saved; one that is still held keeps its active until date. |

Limitations the manual states:

- A suggestion needs at least one instance that supplies security metadata and recorded the action or the end. Without
  GTNet the administrator records the action by hand.
- GTNet is asked only when a defect is expanded; the defect list does not show in advance which securities have an
  action recorded elsewhere.
- A chain of ISIN changes is offered one step at a time: after adopting the first, the successor may show the next.
- Deleting an adopted ISIN change does not restore the active until date of the old security.

## 2. Stage

1. gt-user-manual: the pages **Instrumentdefekte** (the two new kinds of suggestion, the columns, who may adopt them)
   and **ISIN-Änderung** (an old security without holdings on the action date ends on that date), German and English.
