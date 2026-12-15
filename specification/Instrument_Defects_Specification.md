# Instrumentdefekte – defekte Konnektoren und Produktlinks sichtbar machen und beheben

**Code baseline:** backend 0.40.7.1, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`,
highest test migration `V28__sector_classification.sql`.

## 1. Zweck

Datenanbieter verschwinden, und mit ihnen die Konnektoren, die GT auf sie gebaut hat. Gefährdet sind vor allem die
Konnektoren für historische Kurse. Entfernt GT einen Konnektor, setzt die Migration der Release das Konnektorfeld der
betroffenen Instrumente auf `NULL` (`V0_31_8__Remove_connector_ariva_de.sql`,
`V0_33_4__Update_active_to_date_and_remove_stock_world.sql`). Danach weiss niemand mehr, welche Instrumente einen
Ersatz brauchen. Release 0.41.0 entfernt den Konnektor `gt.datafeed.onvista` für historische Kurse von Wertpapieren und
Währungspaaren.

Weitere Fehler lassen sich nur von Hand am Instrument beheben:

- Ein Konnektor hat seine Retry-Grenze erreicht und wird nicht mehr abgefragt, obwohl das Instrument aktiv ist.
- Der Dividendenkalender (Job 43, `PERIODICALLY_DIVIDEND_UPDATE_CHECK`) zeigt ein Ex-Datum für ein Wertpapier ohne
  Dividendenkonnektor.
- Der Produktlink eines Fonds führt beim Emittenten ins Leere (Job 58, `SECURITY_SECTOR_LOAD`). Ab 0.41.0 hängt der
  Durchblick auf die Bestände eines ETF an diesem Link.

GT hält solche Defekte bereits fest und liefert sie über REST (§3). Diese Spezifikation führt einen neuen Reiter
**Instrumentdefekte** ein. Er sammelt alle Instrumente mit einem solchen Fehler und öffnet zum Beheben den normalen
Bearbeitungsdialog. Ist die Instanz im GTNet, schlägt der Reiter Korrekturen vor, die andere Instanzen für dasselbe
Wertpapier verwenden.

| Stufe | Inhalt | DB-Änderung |
|---|---|---|
| 2 | Reiter **Instrumentdefekte** neben der Korrelationsmatrix | nein |
| 3 | Defekter Produktlink aus Job 58 | nein |
| 4 | Korrekturvorschläge aus dem GTNet | nein |

Alle Stufen werden mit Release 0.41.0 ausgeliefert.

## 2. Entscheidungen

| Thema | Entscheidung |
|---|---|
| Ein leerer Konnektor ist kein Defekt | Abgeleitete Instrumente, private Wertpapiere mit manuell erfassten Kursen und Wertpapiere ohne Ausschüttung haben absichtlich keinen Konnektor. Ein entfernter Konnektor gilt deshalb nur dann als Defekt, wenn die entfernende Migration ihn in `securitycurrency_defect` einträgt (§3). |
| Gespeicherte und berechnete Defekte | Was eine Migration oder ein Job feststellt, steht in `securitycurrency_defect`, eine Zeile pro Instrument und Feld. Erreichte Retry-Grenzen und Konnektor-IDs, die die Instanz nicht anbietet, berechnet GT bei jedem Aufruf aus `securitycurrency` und `security`. |
| Instrumente ohne Kursdaten | Ein Instrument in `bankrupt_security` erscheint nie im Reiter. |
| Inaktive Instrumente | Ein Wertpapier mit `active_to_date` vor heute erscheint nicht. Heute ist durchgängig `LocalDate.now(ZoneOffset.UTC)`, wie im Sektor-Lauf (`SectorLoadService`). Währungspaare sind immer aktiv. |
| Sichtbarkeit | Jeder Benutzer sieht alle defekten öffentlichen Instrumente und die privaten Wertpapiere seines Mandanten, auch ein Administrator keine anderen. Jeder Endpunkt mit einer Instrument-ID prüft das zuerst (§3). |
| Beheben | Mit dem normalen Bearbeitungsdialog (`SecurityEditComponent`, `CurrencypairEditComponent`). Für ein fremdes Instrument erstellen Benutzer mit `ROLE_LIMIT_EDIT` und `ROLE_USER` daraus einen Änderungsvorschlag an den Ersteller, wie überall im Dialog. `ROLE_ALL_EDIT` und `ROLE_ADMIN` speichern direkt. |
| Erledigt | Das Speichern des Instruments löscht die gespeicherten Defekte, die es behebt (§3). Der Reiter markiert das Instrument als **Gelöst**; beim nächsten Öffnen erscheint es nicht mehr. |
| Fehlender Dividendenkonnektor | Job 43 schickt seine Nachricht `USER_SECURITY_MISSING_CONNECTOR` weiterhin und trägt zusätzlich den Defekt ein. |
| Defekter Produktlink | Dieselbe Entscheidung, die nach Schritt 5a der Sektor-Spezifikation die Nachricht an den Ersteller auslöst, trägt auch den Defekt ein. Ein einzelnes `NOT_FOUND` ist kein Defekt. |
| GTNet | Vorschläge nur für öffentliche Wertpapiere, nur von Instanzen, die `SECURITY_METADATA` anbieten (dieselbe Einstellung wie die GTNet-Suche im Wertpapierdialog), und nur mit Konnektoren, die diese Instanz selbst aktiviert hat und für das Wertpapier speichern würde. ISIN, Ticker und Währung eines privaten Wertpapiers verlassen die Instanz nie. |
| Übernehmen | Das Kontextmenü eines Vorschlags öffnet den Bearbeitungsdialog mit dem vorgeschlagenen Wert. Gespeichert wird über den normalen Weg, mit dessen Prüfungen und Rechten. |
| Darstellung | Eine TreeTable mit zwei Ebenen (Instrument, Defekt). Die GTNet-Vorschläge eines Defekts stehen in einer Tabelle in dessen aufgeklappter Detailzeile. |
| Kein Benutzerlimit | Benutzer legen keine Zeilen an. Der eindeutige Schlüssel (Instrument, Feld) begrenzt die Tabelle. |

## 3. Ausgangslage im Code

### 3.1 Gespeicherte und berechnete Defekte

- Die Tabelle `securitycurrency_defect` (Entity `SecuritycurrencyDefect`) hält eine Zeile pro Instrument und Feld:
  `field` (Spaltenname), `old_value` (entfernte Konnektor-ID oder defekter Produktlink), `old_url_extend` und
  `detected_time` (UTC). Der Fremdschlüssel auf `securitycurrency` löscht mit `ON DELETE CASCADE`. Die Ursache wird
  nicht gespeichert.
- `DefectField` (`grafioschtrader-server/.../grafioschtrader/defect/`) ordnet den fünf Feldnamen `id_connector_history`,
  `id_connector_intra`, `id_connector_dividend`, `id_connector_split` und `product_link` die `FeedSupport`-Stelle,
  Konnektor-ID, URL-Erweiterung und Retry-Zähler zu. Erkennung, Auflösung und REST lesen nur diese Zuordnung.
- `DefectCause` (`grafioschtrader-common/.../grafioschtrader/types/`) kennt `CONNECTOR_REMOVED`,
  `DIVIDEND_CONNECTOR_MISSING`, `PRODUCT_LINK_BROKEN`, `RETRY_EXHAUSTED` und `CONNECTOR_UNAVAILABLE`, übersetzt unter
  dem Namen der Konstante. Für die Felder gibt es bereits Schlüssel, deren Client-Schlüssel genau `field.toUpperCase()`
  ist: `ID_CONNECTOR_*` und `PRODUCT_LINK`.
- `SecuritycurrencyDefectJpaRepository.recordDefect(id, field, oldValue, oldUrlExtend)` trägt mit `INSERT IGNORE` ein;
  eine vorhandene Zeile behält ihren alten Wert. Die Migration der onvista-Entfernung trägt so vor dem `UPDATE` jedes
  aktive Instrument mit `gt.datafeed.onvista` für historische Kurse ein, und Job 43 jedes Wertpapier, für das er die
  Nachricht `USER_SECURITY_MISSING_CONNECTOR` schickt. Jede spätere Entfernung eines Konnektors folgt demselben Muster.
- `SecuritycurrencyDefectService` liefert gespeicherte und berechnete Defekte zusammen. Berechnet werden
  `RETRY_EXHAUSTED` (Zähler auf oder über einer Grenze grösser als 0) und `CONNECTOR_UNAVAILABLE` (Konnektor-ID nicht
  unter den aktivierten Konnektoren der Instanz für Feld und Instrumentart). Pro Instrument und Feld erscheint ein
  Defekt; gespeichert geht vor `CONNECTOR_UNAVAILABLE` vor `RETRY_EXHAUSTED`. Die Regeln aus §2 zu `bankrupt_security`,
  aktiven Wertpapieren und Sichtbarkeit gelten in jeder Abfrage. `clear(idSecuritycurrency, DefectField)` löscht eine
  gespeicherte Zeile für einen Job, der das Feld wieder funktionierend findet.
- `SecuritycurrencyService.saveOnlyAttributes` setzt die Retry-Zähler der Felder auf 0, deren Konnektor oder
  URL-Erweiterung sich ändert, und ruft danach `resolveAfterSave` auf. Diese löscht die Zeile eines Konnektorfelds, das
  wieder gesetzt ist, die Zeile `id_connector_dividend`, wenn das Wertpapier keinen Dividendenkonnektor haben kann, die
  Zeile `product_link`, sobald der Link vom gespeicherten abweicht, und alle Zeilen eines inaktiven Wertpapiers. Eine
  unbekannte Konnektor-ID lehnt das Speichern in allen vier Feldern mit `gt.connector.subscription.failure` ab.
- Der Datenexport enthält die Zeilen der exportierten Wertpapiere (`TENANT_SECURITY_IDS`).

### 3.2 REST

`SecuritycurrencyDefectResource`, Pfad `/api/securitycurrencydefect`:

| Methode | Pfad | Ergebnis |
|---|---|---|
| GET | `/` | `InstrumentDefectList`: `groups` sortiert nach Name, `gtnetSuggestionsAvailable` |
| GET | `/{idSecuritycurrency}` | `InstrumentDefectGroup` dieses Instruments; ohne Defekte eine leere Liste `defects` |
| DELETE | `/{idSecuritycurrency}/{field}` | Verwirft einen gespeicherten Defekt; HTTP 204, auch wenn die Zeile schon fehlt |

- Jeder Endpunkt mit `idSecuritycurrency` lehnt ein unbekanntes Instrument und ein privates Wertpapier eines anderen
  Mandanten mit `SecurityException` ab, auch für einen Administrator. `DELETE` verlangt zusätzlich das
  Bearbeitungsrecht am Instrument und einen der fünf Feldnamen.
- `InstrumentDefectGroup` trägt `idSecuritycurrency`, `dtype` (`S` oder `C`), `name` (beim Währungspaar `EUR/CHF`),
  `isin`, `currency` (beim Währungspaar die Zielwährung), `idTenantPrivate`, `tickerSymbol` und `defects`.
- `InstrumentDefect` trägt `field`, `cause`, `oldValue` (bei berechneten Ursachen die aktuelle Konnektor-ID),
  `oldUrlExtend`, `detectedTime` (`yyyy-MM-dd HH:mm`, bei berechneten Ursachen `null`), `retryCount` (nur
  `RETRY_EXHAUSTED`) und `dismissible` (gespeicherter Defekt und Bearbeitungsrecht).

### 3.3 Weitere Stellen

- `Securitycurrency` führt `idConnectorHistory`, `urlHistoryExtend`, `retryHistoryLoad`, `idConnectorIntra`,
  `urlIntraExtend` und `retryIntraLoad`. `Security` ergänzt `idConnectorDividend`, `urlDividendExtend`,
  `retryDividendLoad`, `idConnectorSplit`, `urlSplitExtend`, `retrySplitLoad`, `productLink`, `activeToDate` und
  `idTenantPrivate`.
- Die Retry-Grenzen liefert `GlobalparametersService`: `getMaxHistoryRetry()` (`gt.history.retry`),
  `getMaxIntraRetry()`, `getMaxDividendRetry()` und `getMaxSplitRetry()`. Der Wert `-1` schaltet die Grenze für Intraday
  ab (`IntradayThruConnector.isDue`).
- `SecuritycurrencyService.validateConnectorSupports` lehnt ab `gt.force.connector.match >= 1` einen Konnektor ab,
  dessen `supports(...)` für Börse und Anlageklasse des Instruments `false` liefert.
- Der Baumknoten **Watchlist - Korrelationsmatrix** (`WatchlistMainTreeContributor.getRootNodes`, NLS
  `WATCHLIST_CORRELATION_MATRIX`) führt über die Route `AppSettings.WATCHLIST_KEY + '/:id'` direkt auf
  `CorrelationComponent`, die `:id` nicht liest. Die Playwright-Specs `180-correlation-matrix` und
  `185-correlation-notification` öffnen die Korrelationsmatrix über diesen Knoten. Reiter-Hosts ohne eigenen Parameter
  nutzen `SharedTabMenuComponent` (`AlgoOverviewTabMenuComponent`).
- `ConfigurableTreeTableComponent` hat eine gemeinsame Kopfzeile für alle Ebenen, eine aufklappbare Detailzeile
  (`expandable`, `canExpandFn`, `expandedRowTemplate`), das Kontextmenü über `showContextMenu` und
  `contextMenuAppendTo`. Eine Boolean-Spalte zeigt ein Häkchen nur mit `templateName: 'check'`.
- `SecurityEditComponent` und `CurrencypairEditComponent` erhalten das Instrument über das Input
  `securityCurrencypairCallParam` (`SecuritycurrencyEdit`). `SecurityEditComponent.applyMatchedConnectors` setzt beim
  Übernehmen eines GTNet-Treffers erst den Konnektor, dann die URL-Erweiterung, weil `valueChangedOnFeedConnectors` das
  URL-Feld sonst nicht freigibt. Auch ein Änderungsvorschlag schliesst den Dialog mit `ProcessedAction.UPDATED`.
- `GTNetSecurityLookupService.lookupSecurity` fragt die Instanzen aus `findSecurityMetadataSuppliers` ohne die eigene
  ab und verlangt `(isin || tickerSymbol) && currency` (`SecurityGtnetLookupRequest.isValid`). `matchConnectors` setzt
  pro Fähigkeit den ersten lokal bekannten Konnektor samt URL-Erweiterung (`matchedHistoryConnector`,
  `matchedIntraConnector`, `matchedDividendConnector`, `matchedSplitConnector`). `SecurityGtnetLookupDTO` überträgt
  ausserdem `isin`, `currency`, `productLink` und die vier Retry-Zähler der liefernden Instanz.
  `hasAccessibleSecurityMetadataPeers()` zählt dagegen alle Einträge mit `SECURITY_METADATA` und `serverOnline`,
  die eigene Instanz eingeschlossen.
- `SecurityLookupHandler` liefert nur öffentliche Wertpapiere. Findet er nichts über ISIN und Währung, sucht er über
  den Ticker. `mergeOrAddHint` fasst die Hinweise einer Konnektorfamilie zusammen und behält nur die URL-Erweiterung
  des ersten Felds. Für Währungspaare gibt es keine GTNet-Suche.
- `SectorAttemptService.save(SecuritySectorConfig, Attempt, int)` kennt das Wertpapier selbst nicht;
  `SectorProfileService` hält es im laufenden Auftrag.

## 4. Stufe 2 – Reiter Instrumentdefekte

### 4.1 Navigation

- Die Route `AppSettings.WATCHLIST_KEY + '/:id'` des Knotens **Watchlist - Korrelationsmatrix** lädt eine neue
  `WatchlistRootTabMenuComponent` mit `<app-shared-tab-menu>` wie `AlgoOverviewTabMenuComponent`. Ihre Kindrouten:
  **Korrelationsmatrix** (`defaultRoute`, die bisherige `CorrelationComponent`) und **Instrumentdefekte**
  (`InstrumentDefectTreeTableComponent`). Knoten, Knotenname und Pfad bleiben, damit die Specs 180 und 185 weiter über
  den Knoten zur Korrelationsmatrix finden; beide werden nach der Änderung gegen den neuen Standard-Reiter geprüft.
- NLS-Schlüssel, englisch und deutsch, in `grafioschtrader-common/.../message/messages*.properties`:
  `INSTRUMENT_DEFECTS` (*Instrument defects* / *Instrumentdefekte*), `RESOLVED` (*Resolved* / *Gelöst*) und die
  Spaltentitel. Die Ursachen sind schon übersetzt (§3.1). `RESOLVED` und `INSTRUMENT_DEFECTS` sind noch frei.

### 4.2 Darstellung

Eine `configurable-tree-table` (`TreeTableConfigBase`, `ColumnConfig` mit `DataType`, keine rohen Pipes) ohne
Wurzelknoten, mit zwei Ebenen: Instrument und Defekt. Die Kopfzeile gilt für beide Ebenen; jede Spalte hat einen
Datentyp, und eine Ebene lässt die Spalten leer, die sie nicht belegt:

| Spalte | Datentyp | Ebene 1: Instrument | Ebene 2: Defekt |
|---|---|---|---|
| Instrument / Feld | String | Name | Feld (übersetzt, `ID_CONNECTOR_*`, `PRODUCT_LINK`) |
| Kennung / Ursache | String | ISIN bzw. Währungspaar | Ursache (übersetzt) |
| Währung / alter Wert | String | Währung | `oldValue` |
| alte URL-Erweiterung | String | – | `oldUrlExtend` |
| erkannt am | DateTimeString | – | `detectedTime` |
| Retry | NumericInteger | – | `retryCount` |
| privat | Boolean, `templateName: 'check'` | `idTenantPrivate != null` | – |
| Gelöst | Boolean, `templateName: 'check'` | gelöst (§4.3) | – |

- Breiten setzt `ColumnConfig.width` pro Spalte.
- Das Kontextmenü: `[showContextMenu]="true"`, `[contextMenuAppendTo]="'body'"`, die Einträge in `ngOnInit`
  vorbereitet, damit schon der erste Rechtsklick ein Menü zeigt.

### 4.3 Bearbeiten und Gelöst

- Kontextmenü auf Ebene 1 und 2: **Bearbeiten** lädt das Instrument mit
  `SecurityService.getSecurityByIdSecuritycurrency` bzw. `CurrencypairService.getCurrencypairByIdSecuritycurrency`
  und öffnet damit `SecurityEditComponent` bzw. `CurrencypairEditComponent`. Ob der Dialog speichert oder einen
  Änderungsvorschlag erzeugt, entscheidet er wie überall selbst.
- Schliesst der Dialog mit `ProcessedAction.UPDATED`:
  - Hat der Benutzer kein Bearbeitungsrecht am Instrument (`AuditHelper.hasRightsForEditingOrDeleteAuditable` ist
    `false`), war es ein Änderungsvorschlag. Der Reiter meldet *Änderungsvorschlag an den Ersteller gesendet* und lässt
    die Zeile unverändert.
  - Sonst lädt er `GET /{idSecuritycurrency}`. Liefert er keine Defekte mehr, setzt er **Gelöst** und lässt die Zeile
    stehen; sonst ersetzt er die Kinder des Knotens. Beim nächsten Öffnen des Reiters fehlt das gelöste Instrument.
- Kontextmenü auf Ebene 2, nur bei `dismissible`: **Verwerfen** ruft `DELETE` auf und entfernt den Knoten.
- Der Reiter lädt seine Daten nur beim Öffnen und beim Aktualisieren, nicht über die Watchlist-Ereignisse. Nach jeder
  Änderung bekommt das Signal der Knoten eine neue Array-Referenz (`OnPush`, ohne Zone).

## 5. Stufe 3 – Defekter Produktlink aus Job 58

Voraussetzung: Schritt 5a der Sektor-Spezifikation (Nachricht über einen defekten Produktlink) ist umgesetzt.

- `SectorAttemptService` erhält von `SectorProfileService` `productLink` und `activeToDate` des Wertpapiers zum
  Versuch dazu.
- Wo `SectorAttemptService.save` die Nachricht als fällig erkennt (zweites `NOT_FOUND` mit derselben
  `identity_stamp`, Quelle ein Emittenten-Konnektor, Match-Methode `PRODUCT_LINK` oder `ISIN`, abweichender
  `link_notice_stamp`, `activeToDate` nicht vor heute), ruft es zusätzlich
  `recordDefect(idSecuritycurrency, DefectField.PRODUCT_LINK.getColumn(), productLink, null)` auf, sofern
  `productLink` nicht leer ist.
- Ein späteres `VALID` oder `PARTIAL` für dieses Wertpapier löscht die Zeile `product_link` über
  `SecuritycurrencyDefectService.clear(idSecuritycurrency, DefectField.PRODUCT_LINK)`. So verschwindet der Defekt auch
  dann, wenn der Emittent die Seite wiederherstellt.
- Test: `ProductLinkNoticeTest` aus Schritt 5a prüft zusätzlich, dass dieselbe Entscheidung den Defekt einträgt.

## 6. Stufe 4 – Korrekturvorschläge aus dem GTNet

### 6.1 Verfügbarkeit und Endpunkt

- `GTNetSecurityLookupService.hasSecurityMetadataSuppliers()` gilt, wenn `isGNetOperational()` gilt und
  `findSecurityMetadataSuppliers()` ohne die eigene Instanz nicht leer ist. Die Antwort von `GET /` setzt damit
  `gtnetSuggestionsAvailable`, das bis dahin immer `false` ist.
- `GET /api/securitycurrencydefect/{idSecuritycurrency}/suggestions` liefert `List<DefectSuggestion>`:
  `field`, `sourceDomains` (Liste), `connectorId`, `urlExtension`, `productLink`.
  - Nach der Sichtbarkeitsprüfung aus §3.2 gibt es eine leere Liste für Währungspaare, für private Wertpapiere, ohne
    `hasSecurityMetadataSuppliers()` und wenn ISIN und Ticker fehlen oder die Währung fehlt. Erst dann ruft der
    Endpunkt `lookupSecurity` einmal mit ISIN, Währung und Ticker auf und bildet die Vorschläge für alle Defekte des
    Wertpapiers.
- `SecurityLookupHandler.mergeOrAddHint` fasst die Hinweise einer Konnektorfamilie nur noch zusammen, wenn auch ihre
  URL-Erweiterung gleich ist. Sonst überträgt eine Instanz für Intraday, Dividende oder Split die URL-Erweiterung des
  historischen Felds. Das wirkt für Instanzen ab 0.41.0.

### 6.2 Filter

Die reine Klasse `DefectSuggestionFilter` (`grafioschtrader-server/.../grafioschtrader/defect/`) bildet aus den
`SecurityGtnetLookupDTO`, den lokal aktivierten Konnektoren, den Retry-Grenzen und dem Wertpapier die Vorschläge.

- **Identität:** Ein Treffer zählt nur, wenn seine Währung der des Wertpapiers gleicht und, falls das Wertpapier eine
  ISIN hat, auch seine ISIN. Ein Treffer der Ticker-Suche einer Gegenstelle für ein anderes Instrument fällt so weg.
- **Defekte eines Konnektorfelds** (jede Ursache): Vorschlag ist `matched<Stelle>Connector` mit
  `matched<Stelle>UrlExtension` der Stelle des Felds. Er entfällt,
  - wenn der Konnektor lokal nicht aktiviert ist oder die Stelle nicht unterstützt,
  - wenn ihn das Speichern ablehnen würde: Ab `gt.force.connector.match >= 1` prüft der Filter dieselbe Bedingung wie
    `validateConnectorSupports`. Diese Prüfung wird dafür in eine Methode ausgelagert, die beide aufrufen,
  - wenn Konnektor und URL-Erweiterung dem defekten Paar gleichen: dem aktuellen Feld bzw. bei `CONNECTOR_REMOVED`
    `old_value` mit `old_url_extend`,
  - wenn die lokale Grenze grösser als 0 ist und der Retry-Zähler der liefernden Instanz für die Stelle sie erreicht
    hat; dort funktioniert er dann auch nicht. Ein fehlender Zähler gilt als 0.
- **Feld `product_link`:** Vorschlag ist `productLink` der liefernden Instanz, wenn er nicht leer ist und vom
  defekten Link abweicht.
- Beim Vergleich werden URL-Erweiterungen und Links getrimmt, und eine leere Zeichenkette gilt als `null`.
- Gleiche Vorschläge mehrerer Instanzen werden zu einem zusammengefasst; `sourceDomains` sammelt die Instanzen.

### 6.3 Frontend

- Mit `gtnetSuggestionsAvailable` ist ein Defekt-Knoten (Ebene 2) aufklappbar (`expandable`, `canExpandFn`), wenn
  sein Instrument ein öffentliches Wertpapier mit Währung und mit ISIN oder Ticker ist. Die Detailzeile
  (`expandedRowTemplate`) zeigt eine `configurable-table` der Vorschläge dieses Defekts mit den Spalten Quelle,
  Konnektor, URL-Erweiterung bzw. Produktlink. Ohne Vorschlag zeigt sie *Keine Korrektur im GTNet gefunden*.
- Die Vorschläge werden einmal pro Wertpapier geladen. Ein Zustand pro `idSecuritycurrency` (lädt, geladen) verhindert,
  dass das Aufklappen eines zweiten Defekts desselben Wertpapiers GTNet ein zweites Mal fragt.
- Kontextmenü der Vorschlagstabelle: **Übernehmen** lädt das Wertpapier frisch wie in §4.3 und öffnet
  `SecurityEditComponent` mit dem neuen optionalen Input `defectSuggestionPrefill`. `initialize()` wendet ihn nach
  `prepareExistingSecuritycurrency()` an: zuerst den Konnektor, danach die URL-Erweiterung, wie
  `applyMatchedConnectors`; bei `product_link` den Produktlink. Speichern und Gelöst laufen wie in §4.3.

### 6.4 Test

`DefectSuggestionFilterTest` prüft als reiner Test über echte DTO-Objekte:

- Ein lokal nicht aktivierter Konnektor fällt weg.
- Das defekte Paar selbst fällt weg.
- Ein Konnektor mit erschöpftem Retry-Zähler der Gegenstelle fällt weg; ein fehlender Zähler und eine lokale Grenze
  von höchstens 0 schliessen nichts aus.
- Ein Treffer mit abweichender ISIN fällt weg.
- Ein leerer oder gleicher Produktlink fällt weg, ein abweichender wird vorgeschlagen.
- Zwei Instanzen mit demselben Vorschlag ergeben einen Vorschlag mit zwei Quellen.

## 7. Umsetzungsregeln

- Die Stufen werden der Reihe nach umgesetzt. Jede Stufe kompiliert, läuft für sich und wird einzeln committet, mit
  der Commit-Nachricht `Defects step <n>: <summary>` und der Attributionszeile. Committet wird, wenn der Benutzer
  zustimmt. Kein Branch, Arbeit auf `master`.
- Zu Beginn jeder Stufe gilt der Code, nicht dieses Dokument: Namen und Stellen aus §3 werden neu geprüft.
- Fertig heisst: `cd backend && mvn clean install -DskipTests` endet ohne Compiler-`[WARNING]`. Eine Stufe mit
  Frontend-Anteil besteht zusätzlich `cd frontend && npm run build`, `npm run format:check` und
  `npx tsc -p tsconfig.spec.json --noEmit`. `mvn spotless:apply` nur mit `-DspotlessFiles`.
- Tests werden in der Stufe geschrieben und laufen, wenn der Benutzer es verlangt; dann mindestens die Tests der Stufe,
  `NlsBundleGuardTest`, `ExportDefinitionCoverageTest` und bei Frontend-Anteil `npm test`. Kein Mockito.
- Am Ende jeder Stufe werden die *Code baseline* aufgefrischt und die erledigte Stufe aus diesem Dokument entfernt.
  Nach der letzten Stufe übernimmt das gt-user-manual (`update-user-manual`) den Reiter und die Grenzen aus §8; danach
  wird diese Datei gelöscht.

## 8. Grenzen

- Ein Konnektor, den eine frühere Release entfernt hat (ariva, stockworld), erzeugt keinen Defekt, weil seine
  Migration nichts eingetragen hat.
- Ein Retry-Defekt erscheint erst, wenn der Zähler die Grenze erreicht. Bei historischen Kursen dauert das je nach
  `gt.history.retry` mehrere Tage.
- Für Währungspaare gibt es keine GTNet-Vorschläge, weil die GTNet-Suche nur Wertpapiere kennt. Ihre gespeicherten
  Defekte gehen auch nicht in den Datenexport.
- Ein defekter Produktlink erscheint erst nach zwei erfolglosen Ladeversuchen im Abstand des Aktualisierungsintervalls
  von Job 58.
- Ein Wertpapier, dessen Kurse über GTNet kommen, weil sein Konnektor die Grenze erreicht hat, bleibt mit
  `RETRY_EXHAUSTED` sichtbar. Dieser berechnete Defekt lässt sich nicht verwerfen; er verschwindet, wenn jemand den
  Konnektor ersetzt oder leert. Ein gespeicherter `CONNECTOR_REMOVED` lässt sich dagegen verwerfen.
- Eine Gegenstelle vor 0.41.0 überträgt für Intraday, Dividende und Split desselben Konnektors die URL-Erweiterung des
  historischen Felds (§6.1). Ein solcher Vorschlag scheitert beim Speichern an der URL-Prüfung des Konnektors.

## 9. Abnahme

- Nach der Migration zeigt der Reiter jedes aktive Wertpapier und jedes Währungspaar, das vorher onvista für
  historische Kurse nutzte, mit dem Feld `id_connector_history`, der Ursache `CONNECTOR_REMOVED` und der alten
  URL-Erweiterung.
- Setzt ein Administrator dort einen neuen Konnektor, erscheint **Gelöst**, und beim nächsten Öffnen fehlt das
  Instrument.
- Ein Benutzer mit `ROLE_LIMIT_EDIT` sieht ein fremdes defektes Wertpapier; der Dialog erzeugt einen
  Änderungsvorschlag, und der Reiter meldet ihn, ohne **Gelöst** zu setzen.
- Ein Instrument aus **Instrumente ohne Kursdaten** erscheint nie, ein privates Wertpapier eines anderen Mandanten
  ebenfalls nie, auch nicht für einen Administrator.
- Auf einer GTNet-Instanz zeigt ein öffentliches ehemaliges onvista-Wertpapier, das eine andere Instanz mit
  Consorsbank lädt, diesen Vorschlag. **Übernehmen** öffnet den Dialog mit Konnektor und URL-Erweiterung.
