# From the Security Import to the Missing Generic Connector

**Code baseline:** backend 0.41.3, highest Flyway script `V0_41_4__rebuild_rule_based_calendars.sql`
(test copy `V35__rebuild_rule_based_calendars.sql`).

## 1. Goal

The GTNet security import creates or links a security with the data of a peer. When the peer reads its prices through a
generic connector this installation does not have, or has in another version, the security ends up without that
connector. An administrator can get the connector from the peers in the view of the generic connectors
(`generic-connector-peer-offers-dialog`), but the import does not lead them there: it does not even show the gap once a
security is linked.

With this change the import shows which connector is missing, and an administrator opens the offers for exactly this
connector from there.

## 2. Current behaviour

- `GTNetSecurityImportTask.collectConnectorGaps` records a `GTNetSecurityImpGap` when no own connector matches the hint
  of a peer. `gap_message` holds the connector family, which is the short id for a generic connector.
- The import links or creates the security nevertheless. Later runs read only positions without a security
  (`GTNetSecurityImpPosJpaRepository.findByIdGtNetSecurityImpHeadAndSecurityIsNull`).
- `GTNetSecurityImpPosJpaRepositoryImpl` loads the gaps of all positions of an import set.
  `gtnet-security-import-table` shows them only while a position has no security; otherwise the expanded row shows
  `securitycurrency-extended-info` alone.
- `GET /genericconnector/gtnet?shortId=` asks the peers for a single connector. The frontend asks without this
  parameter only.
- `PeerConnectorMatcher.isSame` demands the same domain URL, the same URL pattern and an endpoint for the feed,
  whichever instrument type that endpoint has.

## 3. Backend

- **Outdated gaps.** `GTNetSecurityImpPosJpaRepositoryImpl` leaves out a gap `HISTORY_CONNECTOR` or `INTRADAY_CONNECTOR`
  when the linked security has a connector for this feed by now. The stored gap stays, because it says what the import
  found.
- **Endpoint for securities.** `PeerConnectorMatcher.isSame` additionally demands an endpoint with the instrument type
  `SECURITY`. The matcher serves securities only; a connector that offers this feed for currency pairs alone matches
  today although it cannot load the security.

No column and no migration is needed.

## 4. User interface

- **Gaps of linked positions.** In `gtnet-security-import-table` the gaps appear below `securitycurrency-extended-info`
  when the position has a security, and alone as today when it has none.
- **Menu item `CONNECTORS_FROM_GTNET`** in `gtnet-security-imp-gap-table`, only for `ROLE_ADMIN`, only while GTNet is in
  use (`GlobalparameterService.useGtnet()`) and only for the codes `HISTORY_CONNECTOR` and `INTRADAY_CONNECTOR`, because
  a generic connector knows no dividends and splits. The table gets a row selection and a context menu for it and
  registers with `ActivePanelService`; the click must not reach the surrounding import table (`consumedGT`).
- **The offers of one connector.** The menu item opens `generic-connector-peer-offers-dialog` with a new optional input
  for the short id from `gap_message`. The service method passes it on as `shortId`, and a single offer is selected at
  once. Without the input the dialog behaves as in the view of the generic connectors.
- **No offer.** A programmed connector is never offered, and its family looks like a short id. With a short id the
  empty dialog therefore says that no peer offers this connector, instead of the general text.
- **After saving.** A new connector is inactive and has to be activated in the view of the generic connectors. The
  import then continues in the existing way: a position without a security is imported again; for a linked one the
  administrator assigns the connector in the `security-edit` dialog of the same view. After the dialog closes, the
  import table loads its positions again.

An offer in the state `DIFFERENT` is usually caused by another URL pattern, which `PeerConnectorMatcher` demands to be
equal. The update of the own connector resolves the gap for further imports.

All new texts are application keys in English and German.

## 5. Limitations

These belong into the user manual, page "Exchange over GTNet" of the generic connector and the page of the GTNet
security import:

- The import does not assign a connector to securities it has already linked.
- Only an administrator can open the offers; another user sees which connector is missing.
- Gaps for dividends and splits have no action.

## 6. Tests

Real objects and the test database.

| Test | Proves |
|---|---|
| Outdated gaps, integration | A linked security without a history connector: the gap `HISTORY_CONNECTOR` is returned. The same security with one: it is not, while a gap `INTRADAY_CONNECTOR` still is. The stored rows are unchanged. |
| Endpoint for securities, unit | A connector with an endpoint `FS_HISTORY` for `CURRENCY` only does not match the hint for a security; with one for `SECURITY` it does. |
| Playwright, answers of `/genericconnector/gtnet` intercepted | From the gap of a linked position the dialog opens and asks with the short id. A user who is not an administrator sees the gap without the menu item. |

## 7. Acceptance

- After an import with a missing generic connector, an administrator reaches its offer from the position without
  typing its short id, takes it over, activates it, assigns it to the security and loads prices.
- The gap disappears from the view as soon as the security has a connector for this feed.
- A user who is not an administrator can still see which connector is missing.
