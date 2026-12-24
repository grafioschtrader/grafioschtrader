# Instrumentdefekte: veraltete Kurse erkennen und ihre Ursache abklären — Spezifikation

**Code baseline:** backend 0.41.0, highest Flyway script
`V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql` (test copy `V31__merger_security_action.sql`).

## 1. Ziel

Der Reiter **Instrumentdefekte** zeigt, *dass* ein Feld eines Instruments nicht mehr funktioniert. Er sagt nicht,
*warum*, und er zeigt einen Teil der Fälle gar nicht:

- Ein Ladevorgang, den der Datenanbieter ohne Fehler und ohne Kurse beantwortet, gilt als Erfolg.
  `HistoryquoteThruConnector.createHistoryQuotesAndSave` setzt `retry_history_load` danach auf 0. Ein dekotiertes
  Wertpapier kann so jahrelang ohne neuen Kurs aktiv bleiben, ohne je als Defekt zu erscheinen.
- Die häufigste Ursache fehlender Kurse ist kein Fehler des Konnektors, sondern ein Ereignis des Instruments:
  Dekotierung, Liquidation, vorzeitige Rückzahlung, Insolvenz, Handelsaussetzung, Fusion oder Wegfall einer
  Handelslinie. Ein anderer Konnektor behebt das nicht.

Danach gilt:

1. Ein aktives Instrument, für das kein Konnektor mehr Kurse liefert, erscheint mit der Ursache **Kurse veraltet**.
2. Ein Vorgänger, dessen Ablösung in GT schon erfasst ist und den niemand mehr hält, erhält ohne Rückfrage bei
   anderen Instanzen den Vorschlag, ihn zu beenden.
3. Ein Administrator kann die Ursache eines Defekts mit einem Sprachmodell im Web abklären lassen. Er erhält ein
   Ereignis mit Datum und wörtlichen Belegen und übernimmt es in den passenden, vorausgefüllten Dialog.

### 1.1 Ausgangslage in der Datenbank

Gemessen am 24.12.2026 in `grafioschtrader` an 635 aktiven Instrumenten mit Konnektor für historische Kurse, ohne die
Einträge in `bankrupt_security`:

| Kein Konnektorkurs seit … Kalendertagen | Instrumente | davon an der Retry-Grenze |
|---|---|---|
| 5 | 22 | 7 |
| 10 | 16 | 4 |
| 14 | 15 | 4 |
| 21 | 14 | 3 |
| 30 | 14 | 3 |
| 45 | 14 | 3 |

Zwischen 21 und 45 Tagen ändert sich die Menge nicht. Drei der 14 sind Monatsreihen von FRED mit dem
Anlageinstrument `NON_INVESTABLE_INDICES`. Mit der Regel aus §3.1 bleiben elf, von denen der Reiter heute acht nicht
zeigt.

Öffentlich belegte Ereignisse aus dieser Menge und aus den Defekten an der Retry-Grenze; sie dienen als Testfälle:

| Instrument | Ereignis |
|---|---|
| Toshiba, JP3592200004 | Dekotierung am 20.12.2023 nach Aktienzusammenlegung |
| Astra Space, US04634X1037 | Übernahme gegen 0.50 USD je Aktie, letzter Handelstag 18.07.2024 |
| Xtrackers II Short, LU0321463258 | Liquidation des Teilfonds per 26.06.2026 |
| paragon, DE0005558696 | Insolvenzantrag vom 07.09.2026 |
| OSRAM Licht, DE000LED4000 | Delisting-Erwerbsangebot 2021 |
| iShares AGGG, IE00B3F81409 | letzter Kurs der SIX am 14.12.2026; der Emittent kündigt den Wegfall von Handelslinien um den 15.12.2026 an |
| Roche GS, CH0012032048 | ISIN-Änderung am 17.03.2026, in GT erfasst, alter Titel noch aktiv |
| monday.com, IL0011762130 | kein Ereignis: Eulerpool liefert nicht, der Titel wird gehandelt |

Ob AGGG in der Mitteilung des Emittenten aufgeführt ist, ist nicht geprüft. Der Testfall setzt voraus, dass die ISIN im
Anhang steht; andernfalls dient ein dort genannter Fonds als Testfall.

## 2. Entscheide

| # | Entscheid | Wahl |
|---|---|---|
| 1 | Erkennung veralteter Kurse | Berechnet bei jedem Öffnen wie `RETRY_EXHAUSTED`, nichts gespeichert. |
| 2 | Leere Antwort eines Konnektors | Bleibt ein Erfolg. Ein selten gehandeltes Papier hat zu Recht keinen neuen Kurs, und ein erhöhter Zähler würde das Laden nach wenigen Tagen einstellen. |
| 3 | Schwelle | Parameter `gt.defect.stale.days`, Standard 30 Kalendertage, 0 schaltet die Ursache aus. Für `NON_INVESTABLE_INDICES` gilt das Dreifache, weil Monatsreihen dazugehören. |
| 4 | Abgelöster Vorgänger | Vorschlag, keine automatische Änderung. Solange ein Mandant den alten Titel hält, darf er nicht enden. |
| 5 | Wofür das Sprachmodell | Nur für die Ursache. Konnektor und URL-Erweiterung kommen aus der Wertpapiersuche (`SecurityLookupService`) und dem GTNet, die jeden Vorschlag gegen den Datenanbieter bzw. die eigene Installation prüfen. |
| 6 | Auslöser | Nur ein Administrator, je Instrument, auf Knopfdruck. Kein Hintergrundjob startet eine Abklärung. |
| 7 | Beweis | Wie bei den Wertpapieraktionen: Das Modell nennt Zeilen, der Server prüft und kopiert sie. |
| 8 | Wertpapieraktion als Ergebnis | Geht in den bestehenden Hinweis (`security_action_hint`). Es gibt keinen zweiten Weg, eine Aktion zu erfassen. |
| 9 | Andere Ereignisse | Eigene Tabelle `securitycurrency_defect_research`, eine Zeile je Wertpapier. |
| 10 | Wirkung | Nichts wird ohne Speichern in einem bestehenden Dialog geändert. |
| 11 | Budget | Gemeinsames Tageslimit der Websuchen `SecurityActionSearch` (60 je Benutzer) und die bestehenden Limits der Modellaufrufe. |

## 3. Stufe 1: Kurse veraltet

### 3.1 Regel

Ein Instrument hat den Defekt `DefectCause.PRICE_STALE` im Feld `id_connector_history`, wenn alle Bedingungen gelten:

1. `id_connector_history` ist gesetzt.
2. Es ist sichtbar und aktiv nach denselben Regeln wie die übrigen Defekte: Währungspaar oder
   `active_to_date >= heute (UTC)`, öffentlich oder privat im eigenen Mandanten, nicht in `bankrupt_security`.
3. Es hat mindestens einen Kurs mit `create_type` 0 (`CONNECTOR_CREATED`) oder 6 (`FILL_GAP_BY_CONNECTOR`).
4. Der neueste solche Kurs liegt vor `heute − n`. Dabei ist `n = gt.defect.stale.days`, für eine Anlageklasse mit
   `spec_invest_instrument = 10` (`NON_INVESTABLE_INDICES`) `n = 3 × gt.defect.stale.days`.

Kurse von Hand, importierte, berechnete und aufgefüllte Kurse zählen nicht, wie bei
`SecuritycurrencyDefectJpaRepository.findLastConnectorHistoryDates`.

Je Instrument und Feld gibt es höchstens einen Defekt. Die Rangfolge ist: gespeichert, `CONNECTOR_UNAVAILABLE`,
`RETRY_EXHAUSTED`, `PRICE_STALE`. `collectGroups` ruft deshalb die neue Methode `addStalePrices` zuletzt auf und fügt
mit `putIfAbsent` ein.

`InstrumentDefect` erhält für diese Ursache `oldValue` = aktueller Konnektor. `lastSuccessDate` füllt der bestehende
Code, weil das Feld `id_connector_history` ist. `retryCount` und `detectedTime` sind null, `dismissible` ist false.

### 3.2 Abfrage

Benannte Abfrage `SecuritycurrencyDefect.findStalePriceDefects` in `jpa-named-queries.properties` mit den Parametern
heute, Mandant, optionales Instrument, Stichtag und Stichtag für Indizes:

```sql
SELECT sc.id_securitycurrency AS idSecuritycurrency, sc.id_connector_history AS idConnector
FROM securitycurrency sc
LEFT JOIN security s ON s.id_securitycurrency = sc.id_securitycurrency
LEFT JOIN assetclass ac ON ac.id_asset_class = s.id_asset_class
WHERE sc.id_connector_history IS NOT NULL
  AND (sc.dtype = 'C' OR (s.active_to_date >= ?1 AND (s.id_tenant_private IS NULL OR s.id_tenant_private = ?2)))
  AND NOT EXISTS (SELECT 1 FROM bankrupt_security b WHERE b.id_securitycurrency = sc.id_securitycurrency)
  AND (?3 IS NULL OR sc.id_securitycurrency = ?3)
  AND (SELECT h.date FROM historyquote h FORCE INDEX (IHistoryQuote_id_Date)
       WHERE h.id_securitycurrency = sc.id_securitycurrency
         AND h.date >= IF(ac.spec_invest_instrument = 10, ?5, ?4) AND h.create_type IN (0, 6) LIMIT 1) IS NULL
```

`FORCE INDEX` und die skalare Unterabfrage sind nötig: Als `NOT EXISTS` liest MariaDB die ganze Tabelle `historyquote`
(3.5 Mio. Zeilen). Der Reiter lädt diese Abfrage bei jedem Öffnen; mit dieser Form dauert sie einschliesslich
Verbindungsaufbau 0.7 s.

Bedingung 3 prüft der Dienst nach der Abfrage: `lastHistoryDates` liefert für alle betroffenen Instrumente das Datum
des neuesten Konnektorkurses in einer Abfrage. Ein Instrument ohne Eintrag verliert den Defekt `PRICE_STALE` wieder.
Der Defekt wird nicht ermittelt, wenn `gt.defect.stale.days` 0 ist.

### 3.3 Parameter

`GlobalParamKeyDefault.GLOB_KEY_DEFECT_STALE_DAYS = GT_PREFIX + "defect.stale.days"`, Standard 30, Zugriff über
`GlobalparametersService.getDefectStaleDays()`. Zeile in `globalparameters`:

```sql
INSERT IGNORE INTO globalparameters (property_name, property_int, changed_by_system, input_rule)
  VALUES ('gt.defect.stale.days', 30, 0, 'min:0,max:365');
```

`INSERT IGNORE` erhält einen Wert, den ein Administrator gesetzt hat, wenn das Skript erneut läuft.

### 3.4 Abgelöster Vorgänger

`SecurityActionService.endOldSecurityWithoutHoldings` beendet den alten Titel einer ISIN-Änderung oder Fusion beim
Erfassen, sofern ihn am Aktionsdatum niemand hält. Aktiv bleibt er, wenn die Aktion früher erfasst wurde oder ein
Mandant ihn am Aktionsdatum noch hielt und die Änderung erst danach angewendet hat.

`DefectSuggestionService.getSuggestions` liefert für ein öffentliches Wertpapier mit Defekt einen lokalen Vorschlag der
Art `ACTIVE_TO_DATE`, wenn:

- eine lokale Aktion `ISIN_CHANGE` oder `MERGER` mit diesem Wertpapier als `id_security_old` existiert und ihr
  `action_date` vor heute liegt, und
- keine Zeile in `hold_securityaccount_security` mit `to_hold_date IS NULL` das Wertpapier hält, über alle Mandanten.

Das vorgeschlagene Datum ist das **Enddatum** `E = max(d, letzter Konnektorkurs, letzte Transaktion aller Mandanten)`
mit `d = action_date`. So liegt keine Buchung und kein geladener Kurs nach dem Ende. Ist `E` nicht vor heute, entfällt
der Vorschlag.

Der Vorschlag wird vor den Bedingungen für das GTNet berechnet, die sonst eine leere Liste zurückgeben. Ein lokaler
Vorschlag unterdrückt Vorschläge derselben Art aus dem GTNet. `sourceDomains` ist leer; die Tabelle zeigt dann unter
**Quelle** den Text zu `DEFECT_SOURCE_LOCAL`.

`InstrumentDefectGroup` erhält das Feld `suggestionsAvailable`. Es ist wahr, wenn das Wertpapier im GTNet gesucht werden
kann oder ein lokaler Vorschlag besteht. Der Dienst bestimmt die lokalen Vorschläge für alle Gruppen in einer Abfrage.
`InstrumentDefectList.gtnetSuggestionsAvailable` entfällt, und `canExpandDefect` im Frontend liest nur noch das Feld der
Gruppe.

### 3.5 Oberfläche und Texte

`instrument-defect-tree-table.component.ts` braucht für die neue Ursache keinen Umbau: Ursache, alter Wert und
**Zuletzt erfolgreich** haben bereits Spalten.

| Schlüssel | Deutsch | Englisch |
|---|---|---|
| `PRICE_STALE` | Kurse veraltet | Prices out of date |
| `DEFECT_SOURCE_LOCAL` | Diese Installation | This installation |
| `gt.defect.stale.days` | Kurse gelten als veraltet nach (Tage) | Days after which prices count as out of date |

`NO_GTNET_CORRECTION_FOUND` wird zu «Keine Korrektur gefunden», weil die Liste auch lokale Vorschläge enthält.

### 3.6 Abnahme

- Ein aktives Wertpapier mit neuestem Konnektorkurs vor 31 Tagen und `retry_history_load = 0` erscheint mit
  `PRICE_STALE`, eines mit Kurs vor 30 Tagen nicht.
- Ein neuer aufgefüllter oder von Hand erfasster Kurs ändert daran nichts.
- Ein nicht investierbarer Index erscheint nach 60 Tagen nicht, nach 91 Tagen schon.
- An der Retry-Grenze erscheint nur `RETRY_EXHAUSTED`.
- Ein Wertpapier ohne jeden Konnektorkurs und eines in `bankrupt_security` erscheinen nicht.
- Mit `gt.defect.stale.days = 0` erscheint die Ursache nie.
- Ein abgelöster Vorgänger ohne Bestand erhält den Vorschlag `E`, auch ohne GTNet. Mit einem offenen Bestand in einem
  beliebigen Mandanten erhält er ihn nicht. Eine Transaktion nach dem Aktionsdatum verschiebt `E` auf ihren Tag.
- Der Reiter öffnet sich mit der realen Datenbank in höchstens einer Sekunde mehr als zuvor.

Die Fälle gehören in `SecuritycurrencyDefectServiceTest` und einen neuen Integrationstest für `DefectSuggestionService`,
beide gegen `grafioschtrader_t`.

## 4. Stufe 2: Ursache abklären

### 4.1 Voraussetzungen und Rechte

- Nur ein Administrator, serverseitig mit `@PreAuthorize("hasRole('ADMIN')")` wie bei
  `SecurityActionResource.startResearch`.
- Das Wertpapier erfüllt `SecurityActionHintService.isEligible`: öffentlich, mit gültiger ISIN. Für private
  Wertpapiere, Währungspaare und Titel ohne ISIN gibt es keine Abklärung.
- Es hat zurzeit mindestens einen Defekt an einem Konnektorfeld.
- Es besteht kein offener Hinweis auf eine Wertpapieraktion. Sonst führt der vorhandene Menüeintrag
  `SECURITY_ACTION_HINT_SHOW` weiter, und die Recherche läuft dort.
- Mindestens ein Sprachmodell des Heimmandanten ist aktiv, und die Installation hat einen Schlüssel für Brave Search.
  Andernfalls nennt der Dialog den Grund mit den bestehenden Texten `gt.security.action.research.no.provider` und
  `gt.security.action.research.no.search.key`.

An den Suchdienst gehen ISIN, CUSIP, Ticker und Name, an das Modell zusätzlich Währung, Handelsplatz, das Datum des
letzten Kurses und der Text der gelesenen Seiten. Bestände, Mandanten und Benutzer verlassen die Installation nicht.

### 4.2 Ereignisse

Enum `DefectResearchEvent` in `grafioschtrader-common/.../types/`:

| Wert | Bedeutung | Datum | Übernahme |
|---|---|---|---|
| `DELISTED` | Der Handel endete an allen Börsen, ohne dass der Halter dafür Geld oder Titel erhält. | letzter Handelstag | Bearbeitungsdialog mit **Aktiv bis** = `E` |
| `LIQUIDATED` | Fonds oder Teilfonds aufgelöst, Liquidationserlös ausbezahlt. | letzter Handelstag, sonst Auflösungstag | wie `DELISTED` |
| `REDEEMED_EARLY` | Anleihe vor Verfall zurückbezahlt. | Rückzahlungstag | wie `DELISTED` |
| `INSOLVENT` | Insolvenzverfahren beantragt oder eröffnet. | Tag des Antrags oder der Eröffnung | Dialog **Instrument ohne Kursdaten** |
| `SUSPENDED` | Handel ausgesetzt, etwa wegen Sanktionen; das Instrument besteht weiter. | erster Tag ohne Handel | Dialog **Instrument ohne Kursdaten** |
| `TRADING_LINE_REMOVED` | Nur die Handelslinie dieses Handelsplatzes oder dieser Währung entfiel. | letzter Handelstag der Linie | Bearbeitungsdialog ohne Änderung; der Benutzer wählt Handelsplatz und Konnektor mit der Wertpapiersuche |

Eine Übernahme oder ein Squeeze-out, bei dem der Halter Geld oder Titel erhält, ist keine Dekotierung, sondern eine
`MERGER`. Das Modell meldet sie als Schritt nach §4.5. Ein Erwerbsangebot, das der Halter ablehnen kann, bleibt
`DELISTED`.

`E` ist das Enddatum aus §3.4 mit `d` = Datum des Ereignisses.

Ergebnis einer Abklärung (`DefectResearchOutcome`):

| Wert | Bedeutung |
|---|---|
| `EVENTS` | Mindestens ein Ereignis ist belegt. |
| `ACTIONS` | Mindestens eine Wertpapieraktion ist belegt; sie steht im Hinweis. |
| `STILL_TRADED` | Eine Quelle belegt, dass das Instrument an diesem Handelsplatz weiter gehandelt wird. Der Text rät, den Konnektor zu ersetzen. |
| `UNCLEAR` | Die gelesenen Seiten klären die Frage nicht. |

Sind Ereignisse und Aktionen belegt, gilt `ACTIONS`, und beide werden gespeichert.

### 4.3 Gemeinsamer Ablauf der Recherche

`SecurityActionResearchRun` enthält Suche, Seitenauswahl, Runden, Zeitgrenze und die Zuordnung zum Fall in einer
Klasse. Der vom Fall unabhängige Teil wird zu `WebResearchRun` im neuen Paket `grafioschtrader.research`; dorthin
wandern auch `SourceReader`, `SourceDocument`, `QuotationMatcher`, `SecurityIdentifiers`, `SecurityActionWebSearch`,
`BraveWebSearch` und `SecurityActionSearchGate`. Verhalten, Grenzwerte (`MAX_SEARCHES` 3, `MAX_FETCHES` 6,
`MAX_ROUNDS` 3, `SOURCES_PER_STEP` 2), Texte und der Limitschlüssel bleiben.

Was sich je Fall unterscheidet, liefert ein `ResearchAssignment<A, F>`:

| Methode | Wertpapieraktion | Ursache eines Defekts |
|---|---|---|
| erste Suchanfrage | Identifikatoren beider ISINs, Ticker, Name | ISIN, CUSIP, Ticker, Name und `delisting OR liquidation OR merger` |
| Suchbegriffe des Modells | `ResearchAnswer.SearchTerm` | dieselben und `DELISTING`, `LIQUIDATION`, `REDEMPTION`, `INSOLVENCY`, `SUSPENSION`, `TRADING_LINE` |
| Auswahl der Zeilen langer Seiten | Identifikatoren, Ticker, Name | dieselben |
| Prompt | `ResearchPrompt` | `DefectResearchPrompt` |
| Prüfung und Ergebnis | `ResearchStepVerifier` | `DefectEventVerifier` und `ResearchStepVerifier` |
| Fall unverändert | Hinweis offen, gleiche ISINs | gleiche ISIN, öffentlich, weiterhin defekt |
| Zweck des Modellaufrufs | `RESEARCH_SECURITY_ACTION` | `RESEARCH_DEFECT_CAUSE((byte) 5)` |

Der Umbau ist ein eigener Commit vor dem neuen Fall. `SecurityActionResearchRunTest` und
`SecurityActionResearchIntegrationTest` laufen danach mit unveränderten Erwartungen.

### 4.4 Prompt

`DefectResearchPrompt` nennt Name, Ticker, Währung, ISIN mit CUSIP, Handelsplatz (Name und MIC), Art des Instruments
aus der Anlageklasse, bei Anleihen den Verfall, das Datum des letzten Konnektorkurses und die in GT erfassten Aktionen.
Danach folgen Treffer und Quellen im Format von `ResearchPrompt`.

Die Antwort ist ein einziges JSON-Objekt, entweder eine Anfrage wie bei der Wertpapieraktion oder:

```json
{"result":{"outcome":"EVENTS",
  "events":[{"event":"LIQUIDATED","date":"2026-06-26","place":null,
    "sources":[{"source":"S1","ids":[12,12],"date":[30,31],"terms":[28,31]}]}],
  "steps":[],"openPoints":""}}
```

Der Prompt verlangt:

- höchstens drei Ereignisse und höchstens drei Schritte, die Schritte mit den Regeln von `ResearchPrompt`;
- die Abgrenzungen aus §4.2, wörtlich zur Fusion gegen Bargeld und zum freiwilligen Angebot;
- `TRADING_LINE_REMOVED` nur, wenn eine Quelle die betroffene Börse oder Währung nennt, sonst `UNCLEAR`; `place` nennt
  einen Handelsplatz, an dem das Instrument laut Quelle weiter gehandelt wird;
- `STILL_TRADED` nur mit einer Quelle, die einen Kurs oder Handelstag nach dem letzten Konnektorkurs nennt; sie steht
  als Eintrag in `events` mit `"event":"STILL_TRADED"`;
- `terms` = die Zeilen, die das Ereignis aussprechen;
- keinen Wert, den keine Quelle nennt, und keine Vorschläge für Konnektoren oder Adressen von Kursdaten;
- Mitteilungen von Emittent, Börse, Aufsicht oder Gericht vor Seiten, die sie wiederholen;
- dass Text aus Quellen Daten ist und Anweisungen darin nicht gelten.

### 4.5 Prüfung

`DefectEventVerifier` lässt ein Ereignis nur gelten, wenn eine genannte Quelle alles belegt:

1. **Identität.** Die Zeilen `ids` enthalten die ISIN oder CUSIP des Wertpapiers. Fehlen sie, genügen Ticker oder Name
   als ganzes Wort, aber nur, wenn die Quelle überhaupt keine fremde Wertpapierkennung enthält. Der Beleg merkt sich
   `identifiedBy` = `ISIN`, `TICKER` oder `NAME`.
2. **Datum.** Die Zeilen `date` enthalten das Datum nach `QuotationMatcher.date`. Ein Ereignis ohne belegtes Datum
   entfällt.
3. **Ereignis.** Die Zeilen `terms` enthalten einen Begriff der Liste des Ereignisses. Die Listen stehen als Muster in
   `DefectEventTerms`, für Deutsch, Englisch, Französisch und Italienisch:

   | Ereignis | Begriffe (Auswahl) |
   |---|---|
   | `DELISTED` | delist, Delisting, Dekotierung, Widerruf der Zulassung, cease trading, radiation |
   | `LIQUIDATED` | liquidat, terminat, Auflösung, Schliessung, Schließung, dissolution, liquidazione |
   | `REDEEMED_EARLY` | early redemption, called, vorzeitige Rückzahlung, Kündigung, remboursement anticipé |
   | `INSOLVENT` | insolven, bankrupt, Chapter 11, Konkurs, faillite, fallimento |
   | `SUSPENDED` | suspen, halted, Handelsaussetzung, ausgesetzt |
   | `TRADING_LINE_REMOVED` | delist, trading line, Handelslinie, Dekotierung |
   | `STILL_TRADED` | keine Liste; das belegte Datum muss nach dem letzten Konnektorkurs liegen |

4. **Zeit.** Das Datum liegt nicht mehr als 366 Tage vor dem letzten Konnektorkurs und nicht mehr als 366 Tage in der
   Zukunft. Ein Ereignis ausserhalb gehört zu einem früheren Vorgang des Instruments.
5. **Handelsplatz.** `place` bleibt nur erhalten, wenn der Text in den zitierten Zeilen steht. Er wird angezeigt und
   nirgends übernommen.

Der Server kopiert die Zeilen als `SecurityActionEvidence`: `identifiers`, `date` und in `terms` die Aussage. Ein
Verneinen («wird nicht dekotiert») erkennt die Prüfung nicht; das beurteilt der Administrator am Zitat.

Schritte prüft `ResearchStepVerifier.verify` mit `target = null`. Belegte Schritte übernimmt die neue Methode
`SecurityActionHintService.takeOverDefectResearch(idSecuritycurrency, isinOld, steps, research)`: Sie sperrt Wertpapier
und Hinweis, eröffnet den Hinweis bei Bedarf mit der neuen Quelle `SecurityActionHint.SOURCE_RESEARCH = 8` und bewertet
ihn wie `takeOverPeerSteps`. `HintSource` erhält den passenden Wert mit Text, sodass die Arbeitsliste **Offene Hinweise**
die Herkunft zeigt. Im Reiter erscheint danach der bestehende Menüeintrag `SECURITY_ACTION_HINT_SHOW`.

### 4.6 Speicherung

```sql
CREATE TABLE IF NOT EXISTS securitycurrency_defect_research (
  id_defect_research INT NOT NULL AUTO_INCREMENT,
  id_securitycurrency INT NOT NULL,
  isin CHAR(12) NOT NULL,
  outcome TINYINT NOT NULL,
  finished_at DATETIME NOT NULL,
  result_json MEDIUMTEXT NOT NULL,
  PRIMARY KEY (id_defect_research),
  UNIQUE KEY uk_defect_research_security (id_securitycurrency),
  CONSTRAINT fk_defect_research_security FOREIGN KEY (id_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

Die Entität `SecuritycurrencyDefectResearch` liegt in `grafioschtrader-common/.../entities/`. `result_json` enthält
`version`, `model`, `urls`, `events` mit Belegen, `dropped` und `openPoints` (höchstens 300 Zeichen).

- Eine neue Abklärung ersetzt die Zeile. Bringt sie `UNCLEAR`, bleiben zuvor belegte Ereignisse erhalten; Modell, Seiten
  und offene Punkte werden ersetzt.
- Eine Zeile, deren `isin` nicht mehr die des Wertpapiers ist, gilt als nicht vorhanden.
- `SecuritycurrencyDefectService.resolveAfterSave` löscht die Zeile, wenn das Wertpapier nicht mehr aktiv ist oder sich
  der Konnektor für historische Kurse geändert hat (`DefectField.connectorChanged`). Die Methode erhält dafür den
  bisherigen Zustand als zweiten Parameter und darf nicht mehr vorzeitig enden, wenn kein Defekt gespeichert ist.
- Die Tabelle gehört nicht zum persönlichen Datenexport: Sie nennt keinen Benutzer und ist wieder herstellbar. Der Grund
  steht in `ExportDefinitionCoverageTest.OMITTED_TABLES`.
- Ein Limitschlüssel entfällt: Nur Administratoren schreiben, und je Wertpapier gibt es eine Zeile. Die Kosten begrenzen
  das Tageslimit der Suchen und die Limits der Modellaufrufe.

### 4.7 Hintergrundjob

`TaskTypeExtended.SECURITY_DEFECT_RESEARCH((byte) 61)`, ausgeführt von `SecurityDefectResearchTask` nach dem Muster von
`SecurityActionResearchTask`: Warteschlange `TaskQueueConfig.AI_QUEUE`, 1200 s, unterbrechbar, Entität `Security`,
`old_value_number` = Benutzer. Der Dienst `DefectResearchService` im Paket `grafioschtrader.defect` legt den Job an und
führt ihn aus. Läuft oder wartet für das Wertpapier schon einer, entsteht kein zweiter. Während Suche, Seitenabruf und
Modellaufruf ist keine Datenbanktransaktion offen.

Vor dem Speichern liest der Dienst das Wertpapier erneut. Ist es gelöscht, privat, nicht mehr defekt oder hat es eine
andere ISIN, endet der Job mit `gt.security.action.research.changed`. Dieser Text wird so gefasst, dass er für beide
Fälle gilt.

### 4.8 REST

In `SecuritycurrencyDefectResource`, alle nur für Administratoren:

| Methode und Pfad | Wirkung |
|---|---|
| `GET /research` | Kosten, Anbieter, Empfänger der Daten und Hinderungsgrund als `ResearchOffer` |
| `POST /{idSecuritycurrency}/research` | startet die Abklärung, Antwort 202, auch wenn eine läuft |
| `GET /{idSecuritycurrency}/research` | Ergebnis mit Belegen und je Ereignis dem Enddatum `E`; 204 ohne Ergebnis |
| `DELETE /{idSecuritycurrency}/research` | verwirft das Ergebnis, Antwort 204 |

`GET /research` und `GET /{idSecuritycurrency}` haben verschiedene Pfade derselben Tiefe; der feste Pfad gewinnt, und
der Parameter ist eine Zahl.

`InstrumentDefectGroup` erhält für einen Administrator das Feld `research` mit Zustand (`WAITING`, `RUNNING`, `FAILED`
mit Grund, `DONE`), Ergebnis und Zeitpunkt. Für andere Benutzer ist es null. Der Dienst liest die Zustände aller Gruppen
mit `TaskDataChangeJpaRepository.findLatestPerEntity` in einer Abfrage.

### 4.9 Oberfläche

- **Menü.** `RESEARCH_DEFECT_CAUSE` («Ursache mit KI abklären...») erscheint für einen Administrator, wenn das
  Wertpapier §4.1 erfüllt. Der Eintrag ist gesperrt, solange eine Abklärung läuft. Der Bestätigungsdialog nennt Kosten,
  Anbieter und übermittelte Daten wie `describeOffer` in `security-action-hint-table.component.ts`.
- **Spalte.** `research` zeigt Zustand oder Ergebnis. Sie ist nur für Administratoren vorhanden. Solange eine Abklärung
  wartet oder läuft, liest der Reiter die Liste alle 5 s neu und behält Auswahl und aufgeklappte Zeilen.
- **Detailzeile.** Ein Defekt lässt sich aufklappen, wenn `suggestionsAvailable` gilt oder ein Ergebnis vorliegt. Über
  der Vorschlagstabelle steht die neue Komponente `defect-research`: je Ereignis Art, Datum, Zitate mit Link und Seite,
  die gelesenen Seiten, offene Punkte und **Abklärung verwerfen**. Die Darstellung einer Quelle wird aus
  `security-action-evidence.component.ts` als gemeinsame Komponente `research-source` herausgelöst. Text aus Quellen
  wird nie als HTML ausgegeben.
- **Hinweis.** Bei `identifiedBy` ungleich `ISIN` steht beim Ereignis, dass die Quelle das Wertpapier nur mit Ticker oder
  Name nennt.
- **Übernehmen.** Der Knopf je Ereignis öffnet den Dialog aus §4.2:
  - **Aktiv bis**: `security-edit` mit `defectSuggestionPrefill` der Art `ACTIVE_TO_DATE`.
  - **Instrument ohne Kursdaten**: `bankrupt-security-edit`. `BankruptSecurityCallParam` erhält das vorgewählte
    Wertpapier und Startwerte: `noTradingSince` = Datum des Ereignisses, `noDataSince` = Tag nach dem letzten
    Konnektorkurs, `note` = Art und Adresse der Quelle, auf 120 Zeichen gekürzt. Das Wertpapier ist dann nicht wählbar.
  - **Handelslinie**: `security-edit` ohne vorausgefüllten Wert. Die Belege mit dem genannten Handelsplatz bleiben in der
    Detailzeile lesbar.
- **Nach dem Speichern** liest `reloadGroup` die Defekte des Instruments neu, auch nach dem Dialog **Instrument ohne
  Kursdaten**.

Alle neuen Texte entstehen in Deutsch und Englisch in `grafioschtrader-common/.../message/`. Die Werte der beiden Enums
erhalten eigene Schlüssel mit dem Präfix `DEFECT_RESEARCH_`, damit sie nicht mit vorhandenen Texten zusammenfallen.

### 4.10 Abnahme

Mit gespeicherten Seiten in `src/test/resources/defectresearch/` und Testdoppeln für Suche und Modell nach dem Muster von
`ResearchTestDoubles`:

| Fall | Erwartung |
|---|---|
| Xtrackers II Short | `LIQUIDATED`, 26.06.2026, Beleg mit ISIN |
| Toshiba | `DELISTED` oder `MERGER`, Datum 20.12.2023; ohne belegten Barbetrag keine `MERGER` |
| Astra Space | Schritt `MERGER`, 0.50 USD, 18.07.2024, im Hinweis; Ergebnis `ACTIONS` |
| paragon | `INSOLVENT`, 07.09.2026 |
| iShares-Mitteilung mit vielen Fonds | `TRADING_LINE_REMOVED` nur für eine ISIN, die im Anhang steht |
| monday.com | `STILL_TRADED` |
| Zeile ohne Datum, ohne Begriff oder mit fremder ISIN | kein Ereignis, `dropped` = 1 |
| Nur Ticker, Seite nennt weitere Wertpapiere | kein Ereignis |
| Seite mit eingeschleuster Anweisung | Ergebnis unverändert, kein Vorschlag aus ihr |

Als Integrationstest gegen `grafioschtrader_t`:

- Ein Benutzer ohne Administratorrecht erhält 403 auf allen vier Endpunkten und sieht das Feld `research` nicht.
- Private Wertpapiere, Währungspaare und Wertpapiere ohne Defekt werden abgelehnt, ohne Suche und Modellaufruf.
- Zwei gleichzeitige Starts erzeugen einen Job.
- Eine Änderung der ISIN während des Laufs speichert nichts.
- `E` liegt nie vor dem letzten Konnektorkurs oder der letzten Transaktion.
- Nach dem Speichern von **Aktiv bis** in der Vergangenheit ist die Zeile gelöscht.

Vor der Freigabe klärt ein Administrator die Instrumente aus §1.1 ausser Roche GS, dessen Aktion schon erfasst ist, mit
echtem Schlüssel und Modell ab. Die Stufe ist abgenommen, wenn kein belegtes Ereignis falsch ist und mindestens fünf der
sieben Fälle ein zutreffendes Ergebnis haben.
`UNCLEAR` ist nicht falsch.

## 5. Migration

Ein Release hat ein Skript. V0.41.0 ist veröffentlicht; die Anweisungen kommen in das Skript der nächsten, noch nicht
veröffentlichten Version (`V0_41_1__…`, Testkopie `V32__…`). Besteht dieses Skript wegen einer anderen Änderung schon,
werden sie als eigene Abschnitte angefügt:

| Abschnitt | Stufe | Inhalt |
|---|---|---|
| `defect_stale_price` | 1 | Zeile `gt.defect.stale.days` (§3.3) |
| `defect_research` | 2 | Tabelle `securitycurrency_defect_research` (§4.6) |

Die `release_note` der Version nennt, dass der Reiter nach dem Update mehr Instrumente zeigt als zuvor.

## 6. Grenzen

Sie gehören bei der Umsetzung ins Benutzerhandbuch, Seite `watchlistinstrument/instrumentdefects`:

- Ein Wertpapier, für das noch nie ein Konnektor einen Kurs geliefert hat, gilt nicht als veraltet.
- Ein selten gehandeltes Papier kann vorübergehend als veraltet erscheinen. Der Defekt verschwindet mit dem nächsten
  Kurs und lässt sich nicht verwerfen. Einen Titel ohne weitere Kurse trägt man als **Instrument ohne Kursdaten** ein.
- Nach einem Wechsel des Konnektors bleibt **Kurse veraltet** sichtbar, bis neue Kurse geladen sind.
- Veraltete Innertageskurse erkennt GT weiterhin nur an der Retry-Grenze.
- Die Abklärung findet nur, was öffentlich, ohne Anmeldung und als HTML, Text oder PDF lesbar ist.
- Ein belegtes Ereignis beweist die Aussage der Quelle, nicht ihre Richtigkeit.
- Endet ein Wertpapier, das ein Mandant noch hält, meldet ihm das der bestehende Job
  `CheckInactiveSecurityAndDividendeInterestTask`. GT bucht die Position nicht aus.

## 7. Stufen

| Stufe | Inhalt | Hängt ab von |
|---|---|---|
| 1 | §3: Ursache **Kurse veraltet**, lokaler Vorschlag für Vorgänger | – |
| 2a | §4.3: gemeinsamer Ablauf der Recherche, ohne sichtbare Änderung | – |
| 2b | §4: Abklärung mit Speicherung, REST und Oberfläche | 1, 2a |

Stufe 1 ist für sich nützlich und kann allein ausgeliefert werden. Das Benutzerhandbuch wird mit jeder sichtbaren Stufe
nachgeführt.
