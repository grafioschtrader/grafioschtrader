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
2. Für einen Vorgänger, dessen Ablösung in GT schon erfasst ist und den niemand mehr braucht, schlägt GT einem
   Administrator das Ende vor, ohne andere Instanzen zu fragen.
3. Ein Administrator kann die Ursache eines Defekts mit einem Sprachmodell im Web abklären lassen. Er erhält ein
   Ereignis mit Datum und wörtlichen Belegen und übernimmt es in den passenden, vorausgefüllten Dialog.

### 1.1 Ausgangslage in der Datenbank

Gemessen am 24.12.2026 in `grafioschtrader` mit der Regel aus §3.1 an 635 aktiven Instrumenten mit Konnektor für
historische Kurse, ohne die Einträge in `bankrupt_security`:

| `gt.defect.stale.days` | Instrumente |
|---|---|
| 14 | 15 |
| 21 | 11 |
| 30 | 11 |
| 45 | 11 |

Zwischen 21 und 45 Tagen ändert sich die Menge nicht. Drei der elf Titel stehen an der Retry-Grenze, die übrigen acht
zeigt der Reiter heute nicht. Drei Monatsreihen von FRED mit dem Anlageinstrument `NON_INVESTABLE_INDICES` kämen ohne
die längere Frist für Indizes hinzu.

Öffentlich belegte Ereignisse aus dieser Menge und aus den Defekten an der Retry-Grenze; sie dienen als Testfälle:

| Instrument in GT | Ereignis |
|---|---|
| Xtrackers II Short, LU0321463258, Xetra | [Mitteilung des Emittenten](https://etf.dws.com/download/asset/b5cc8fd9-3984-4957-a7a1-f0e4bbe191f7): letzter Börsenhandelstag 24.06.2026, Auflösung und letzter NAV 26.06.2026. Dieselbe Tabelle nennt für andere Fonds den 23.04.2026. |
| Astra Space, US04634X1037, Nasdaq | [Zusammenlegung 15:1](https://nasdaqtrader.com/TraderNews.aspx?id=ECA2023-519) am 14.09.2023 mit neuer CUSIP 04634X202; [Fusion](https://www.nasdaqtrader.com/TraderNews.aspx?id=ECA2024-296) am 18.07.2024 gegen 0.50 USD je Aktie, letzter Handelstag 17.07.2024. GT führt die Kennung von vor der Zusammenlegung. |
| Toshiba, JP3592200004, Xetra in EUR | [Letzter Handelstag 19.12.2023, Dekotierung 20.12.2023, Zusammenlegung mit Barabfindung 22.12.2023](https://www.global.toshiba/ww/ir/corporate/tender-offer.html), 4620 JPY je Aktie |
| iShares AGGG, IE00B3F81409, SIX in USD | [Mitteilung des Emittenten](https://www.ishares.com/gls-download/literature/shareholder-letters/ishares-iii-plc-shareholder-letters-en-15-sep-26.pdf), Anhang 1: Handelslinie der SIX entfällt «on or around 15 December 2026», London bleibt |
| paragon, DE0005558696, Xetra | Insolvenzantrag vom 07.09.2026; der Handel lief danach weiter |
| OSRAM Licht, DE000LED4000, Xetra | Ende der Notierung in Frankfurt per 30.06.2021, in München erst Ende September 2021 |
| Roche GS, CH0012032048, SIX | ISIN-Änderung am 17.03.2026, in GT erfasst, alter Titel noch aktiv |
| monday.com, IL0011762130, Nasdaq | kein Ereignis: Eulerpool liefert nicht, der Titel wird gehandelt |

## 2. Entscheide

| # | Entscheid | Wahl |
|---|---|---|
| 1 | Erkennung veralteter Kurse | Berechnet bei jedem Öffnen wie `RETRY_EXHAUSTED`, nichts gespeichert. |
| 2 | Leere Antwort eines Konnektors | Bleibt ein Erfolg. Ein selten gehandeltes Papier hat zu Recht keinen neuen Kurs, und ein erhöhter Zähler würde das Laden nach wenigen Tagen einstellen. |
| 3 | Beweis einer Lieferung | Nur ein gelieferter Kurs (`CONNECTOR_CREATED`). Der Lückenfüller schreibt den letzten Schlusskurs auch nach dem Ende der Lieferung fort. |
| 4 | Schwelle | Parameter `gt.defect.stale.days`, Standard 30 Kalendertage, 0 schaltet die Ursache aus. Für `NON_INVESTABLE_INDICES` gilt das Dreifache, weil Monatsreihen dazugehören. |
| 5 | Abgelöster Vorgänger | Vorschlag, keine automatische Änderung, nur für Administratoren: Das Datum hängt von Buchungen aller Mandanten ab. |
| 6 | Gehaltenes Wertpapier | GT schlägt nie ein Ende vor, solange ein Mandant es hält oder über eine nicht angewendete Aktion noch erhält. Stattdessen führt der Weg zu **Instrument ohne Kursdaten**, das die Kurse für die Auswertungen fortschreibt. |
| 7 | Wofür das Sprachmodell | Nur für die Ursache. Konnektor und URL-Erweiterung kommen aus der Wertpapiersuche (`SecurityLookupService`) und dem GTNet, die jeden Vorschlag gegen den Datenanbieter bzw. die eigene Installation prüfen. |
| 8 | Auslöser | Nur ein Administrator, je Instrument, auf Knopfdruck. Kein Hintergrundjob startet eine Abklärung. |
| 9 | Beweis eines Ereignisses | Das Modell nennt Zeilen, der Server prüft und kopiert sie. Ergebnis und erlaubte Übernahme leitet der Server ab. |
| 10 | Wertpapieraktion als Ergebnis | Geht in den bestehenden Hinweis (`security_action_hint`). Es gibt keinen zweiten Weg, eine Aktion zu erfassen. |
| 11 | Andere Ereignisse | Eigene Tabelle `securitycurrency_defect_research`, eine Zeile je Wertpapier. |
| 12 | Wirkung | Nichts wird ohne Speichern in einem bestehenden Dialog geändert. |
| 13 | Budget | Gemeinsames Tageslimit der Websuchen `SecurityActionSearch` (60 je Benutzer) und die bestehenden Limits der Modellaufrufe. |

## 3. Stufe 1: Kurse veraltet

### 3.1 Regel

Bezeichnungen im ganzen Dokument:

- `T` = heute in UTC, `LocalDate.now(ZoneOffset.UTC)` wie in `SecuritycurrencyDefectService.today`.
- `L` = Datum des neuesten Kurses mit `create_type = 0` (`CONNECTOR_CREATED`), auch wenn er über das GTNet kam.
  Erhalten GTNet-Kurse einen eigenen Erstellungstyp, zählt er für `L` ebenfalls.
- `n` = `gt.defect.stale.days`, für eine Anlageklasse mit `spec_invest_instrument = 10` (`NON_INVESTABLE_INDICES`)
  `3 × gt.defect.stale.days`.

Ein Instrument hat den Defekt `DefectCause.PRICE_STALE` im Feld `id_connector_history`, wenn alle Bedingungen gelten:

1. `gt.defect.stale.days > 0`, und `id_connector_history` ist gesetzt.
2. Es ist sichtbar und aktiv nach denselben Regeln wie die übrigen Defekte: Währungspaar oder `active_to_date >= T`,
   öffentlich oder privat im eigenen Mandanten, nicht in `bankrupt_security`.
3. `L` ist vorhanden und `L < T − n`. Ein Kurs genau am Tag `T − n` ist frisch.

Kurse des Lückenfüllers (`create_type` 6, `SecurityJpaRepositoryImpl.fillGap`) zählen nicht. Er läuft auch nach einer
leeren Antwort und füllt bis zum letzten Handelstag des Referenzindex. Importierte, berechnete und von Hand erfasste
Kurse zählen ebenfalls nicht.

Je Instrument und Feld gibt es höchstens einen Defekt. Die Rangfolge ist: gespeichert, `CONNECTOR_UNAVAILABLE`,
`RETRY_EXHAUSTED`, `PRICE_STALE`. `collectGroups` ruft deshalb die neue Methode `addStalePrices` zuletzt auf und fügt
mit `putIfAbsent` ein.

`InstrumentDefect` erhält für diese Ursache `oldValue` = aktueller Konnektor. `retryCount` und `detectedTime` sind null,
`dismissible` ist false.

`SecuritycurrencyDefectJpaRepository.findLastConnectorHistoryDates` zählt heute `create_type IN (0, 6)` und wird auf
`create_type = 0` umgestellt. Damit zeigt **Zuletzt erfolgreich** für alle Ursachen den letzten gelieferten Kurs, wie
es das Benutzerhandbuch beschreibt. Ein eigener Erstellungstyp für GTNet-Kurse zählt hier nicht mit, weil er nicht
belegt, dass der Konnektor arbeitet.

### 3.2 Abfrage

Benannte Abfrage `SecuritycurrencyDefect.findStalePriceDefects` in `jpa-named-queries.properties` mit den Parametern
`T`, Mandant, optionales Instrument, Stichtag `T − n` und Stichtag für Indizes:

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
         AND h.date >= IF(ac.spec_invest_instrument = 10, ?5, ?4) AND h.create_type = 0 LIMIT 1) IS NULL
  AND (SELECT h.date FROM historyquote h FORCE INDEX (IHistoryQuote_id_Date)
       WHERE h.id_securitycurrency = sc.id_securitycurrency AND h.create_type = 0 LIMIT 1) IS NOT NULL
```

`FORCE INDEX` und die skalaren Unterabfragen sind nötig: Als `NOT EXISTS` liest MariaDB die ganze Tabelle
`historyquote` (3.5 Mio. Zeilen). In dieser Form braucht die Abfrage über alle Instrumente rund 0.6 s und für ein
einzelnes rund 0.05 s, ohne Verbindungsaufbau.

### 3.3 Parameter

`GlobalParamKeyDefault.GLOB_KEY_DEFECT_STALE_DAYS = GT_PREFIX + "defect.stale.days"`, Standard 30, Zugriff über
`GlobalparametersService.getDefectStaleDays()`. Zeile in `globalparameters`:

```sql
INSERT IGNORE INTO globalparameters (property_name, property_int, changed_by_system, input_rule)
  VALUES ('gt.defect.stale.days', 30, 0, 'min:0,max:365');
```

`INSERT IGNORE` erhält einen Wert, den ein Administrator gesetzt hat, wenn das Skript erneut läuft.

### 3.4 Abgelöster Vorgänger

Beim Erfassen einer ISIN-Änderung oder Fusion beendet `SecurityActionService.endOldSecurityWithoutHoldings` den alten
Titel, wenn ihn niemand hält. Aktiv bleibt er, wenn die Aktion früher erfasst wurde oder ein Mandant ihn noch hielt und
die Änderung erst danach angewendet hat.

**Gebraucht** ist ein Wertpapier, wenn am Ende von `T` ein Wertpapierdepot irgendeines Mandanten einen Bestand hat oder
ein Mandant es noch erhält, weil er eine frühere Aktion der Kette nicht angewendet hat. Beispiel: A → B → C ist erfasst,
ein Mandant hält A und hat A → B nicht angewendet; dann ist B gebraucht. Die neue Methode
`SecurityActionSupport.isNeeded(Integer idSecuritycurrency, LocalDate endOfDay)` prüft beides mit
`SecurityActionService.remainingUnitsByAccount` und `predecessorTrades`.

`DefectSuggestionService` liefert einem Administrator für ein öffentliches Wertpapier mit Defekt einen lokalen Vorschlag
der Art `ACTIVE_TO_DATE`, wenn eine Aktion `ISIN_CHANGE` oder `MERGER` mit diesem Wertpapier als `id_security_old`
und `action_date < T` existiert und es nicht gebraucht ist. Eine Abspaltung löst nichts aus, weil der Muttertitel
bestehen bleibt.

Das vorgeschlagene Datum ist das **Enddatum**

`E = max(active_from_date, d, L, letzter Buchungstag aller Mandanten)`

mit `d = action_date` und dem Buchungstag `DATE(transaction_time)`. Fehlende Werte entfallen. So liegt keine Buchung und
kein gelieferter Kurs nach dem Ende. Der Vorschlag entfällt, ausser es gilt `E < T` und `E < active_to_date`.

- `getSuggestions` berechnet den lokalen Vorschlag vor den Bedingungen für das GTNet. Besteht er, ist er die ganze
  Antwort, und keine andere Instanz wird gefragt: Für einen ersetzten Titel nützt kein anderer Konnektor.
- Ist ein abgelöster Vorgänger noch gebraucht, entfallen auch die Vorschläge `ACTIVE_TO_DATE` anderer Instanzen. Das
  gilt für alle Benutzer.
- `DefectSuggestion` erhält das Feld `local`. Die Tabelle zeigt dann unter **Quelle** den Text zu
  `DEFECT_SOURCE_LOCAL`. Eine leere Liste `sourceDomains` allein ist kein Merkmal, weil auch eine Instanz ohne
  gemeldete Domain sie leer lässt.

`InstrumentDefectGroup` erhält das Feld `suggestionsAvailable`: wahr, wenn ein lokaler Vorschlag besteht oder das
Wertpapier im GTNet gesucht werden kann (öffentlich, Währung, ISIN oder Ticker, und
`GTNetSecurityLookupService.hasSecurityMetadataSuppliers`). `InstrumentDefectList.gtnetSuggestionsAvailable` entfällt.

- Die Kandidaten aller Gruppen liest eine Abfrage auf `security_action`; `isNeeded` und `E` werden nur für sie
  berechnet.
- `SecuritycurrencyDefectResource.getAll` und `getByIdSecuritycurrency` gehen beide über `DefectSuggestionService`,
  damit eine nach dem Speichern neu gelesene Gruppe dieselben Felder trägt wie die Liste.
- Im Frontend liest `canExpandDefect` das Feld der Gruppe, und `[expandable]` ist wahr, sobald eine Gruppe es setzt.

### 3.5 Oberfläche und Texte

Für die neue Ursache braucht `instrument-defect-tree-table.component.ts` keine weiteren Spalten.

| Schlüssel | Deutsch | Englisch |
|---|---|---|
| `PRICE_STALE` | Kurse veraltet | Prices out of date |
| `DEFECT_SOURCE_LOCAL` | Diese Installation | This installation |
| `gt.defect.stale.days` | Kurse gelten als veraltet nach (Tage) | Days after which prices count as out of date |

`NO_GTNET_CORRECTION_FOUND` wird zu «Keine Korrektur gefunden», weil die Liste auch lokale Vorschläge enthält.
`PRICE_STALE_TOOLTIP` gehört zur Watchlist und bleibt.

### 3.6 Abnahme

- `L` vor 31 Tagen und `retry_history_load = 0` ergibt `PRICE_STALE`, `L` vor 30 Tagen nicht. Für einen nicht
  investierbaren Index liegt die Grenze zwischen 90 und 91 Tagen.
- `L` vor 40 Tagen und ein Kurs mit `create_type` 6 von gestern ergibt `PRICE_STALE`, und **Zuletzt erfolgreich** zeigt
  den Tag vor 40 Tagen. Dasselbe gilt für einen Kurs von Hand. Ein gelieferter Kurs von gestern beseitigt den Defekt.
- An der Retry-Grenze erscheint für das Feld nur `RETRY_EXHAUSTED`.
- Ein Wertpapier ohne jeden gelieferten Kurs und eines in `bankrupt_security` erscheinen nicht.
- Mit `gt.defect.stale.days = 0` erscheint die Ursache nie.
- Ein abgelöster, nicht gebrauchter Vorgänger ergibt für einen Administrator `E`. Ein eingerichteter, nicht erreichbarer
  GTNet-Lieferant wird dabei nicht angefragt. Ohne GTNet lässt sich der Defekt aufklappen, und die Quelle lautet
  «Diese Installation».
- Kein Vorschlag bei Bestand in einem beliebigen Mandanten und in der Kette A → B → C aus §3.4. Nach Anwendung und
  vollständigem Verkauf erscheint er.
- Eine Transaktion nach dem Aktionsdatum verschiebt `E` auf ihren Tag. Ein Benutzer ohne Administratorrecht sieht weder
  den Vorschlag noch ein dadurch gesetztes `suggestionsAvailable`, in der Liste und im Einzelabruf.
- Der Reiter öffnet sich mit der realen Datenbank in höchstens einer Sekunde mehr als zuvor, gemessen an der ganzen
  Antwort von `getAll`.

Die Fälle gehören in `SecuritycurrencyDefectServiceTest` und einen neuen Integrationstest für `DefectSuggestionService`,
beide gegen `grafioschtrader_t`.

## 4. Stufe 2: Ursache abklären

### 4.1 Voraussetzungen und Rechte

- Nur ein Administrator, serverseitig mit `@PreAuthorize("hasRole('ADMIN')")` wie bei
  `SecurityActionResource.startResearch`.
- Das Wertpapier erfüllt `SecurityActionHintService.isEligible`: öffentlich, mit gültiger ISIN. Für private
  Wertpapiere, Währungspaare und Titel ohne ISIN gibt es keine Abklärung.
- Es hat zurzeit mindestens einen Defekt an einem Konnektorfeld.
- GT kennt keinen Nachfolger: `SecurityActionChainService.successorActions` ist leer. Sonst ist die Ursache erfasst, und
  §3.4 führt weiter.
- Es besteht kein Hinweis auf eine Wertpapieraktion mit `SecurityActionHintState.isUnsettled`. Sonst führt der
  vorhandene Menüeintrag `SECURITY_ACTION_HINT_SHOW` weiter, und die Recherche läuft dort.

Diese Bedingungen je Wertpapier fasst der Server im Feld `researchable` der Gruppe zusammen. Zusätzlich braucht der
Start ein aktives Sprachmodell des Heimmandanten und einen Schlüssel der Installation für Brave Search. Fehlt eines
davon, bleibt der Menüeintrag sichtbar, und der Dialog nennt den Grund mit den bestehenden Texten
`gt.security.action.research.no.provider` und `gt.security.action.research.no.search.key`.

An den Suchdienst gehen ISIN, CUSIP, Ticker und Name, an das Modell zusätzlich Währung, Handelsplatz, das Datum des
letzten Kurses und der Text der gelesenen Seiten. Bestände, Mandanten und Benutzer verlassen die Installation nicht.

### 4.2 Ereignisse

Enum `DefectResearchEvent` in `grafioschtrader-common/.../types/`, mit festen Byte-Werten:

| Wert | Bedeutung | Datum |
|---|---|---|
| `DELISTED` | Der Handel endete an allen Börsen, ohne dass der Halter dafür Geld oder Titel erhält. | letzter Handelstag, sonst Tag der Dekotierung |
| `LIQUIDATED` | Fonds oder Teilfonds aufgelöst. | letzter Handelstag, sonst Auflösungstag |
| `REDEEMED_EARLY` | Anleihe vor Verfall zurückbezahlt. | Rückzahlungstag |
| `INSOLVENT` | Insolvenzverfahren beantragt oder eröffnet. | Tag des Antrags oder der Eröffnung |
| `SUSPENDED` | Handel ausgesetzt, etwa wegen Sanktionen; das Instrument besteht weiter. | erster Tag ohne Handel |
| `TRADING_LINE_REMOVED` | Nur die Handelslinie des Handelsplatzes von GT entfiel. | letzter Handelstag der Linie |
| `STILL_TRADED` | Das Instrument wird am Handelsplatz von GT weiter gehandelt. | jüngster belegter Handels- oder Kurstag |

Jedes Ereignis trägt eine Datumsart `DefectResearchDateKind`: `LAST_TRADING_DAY`, `EFFECTIVE` (Tag der Wirkung) oder
`APPROXIMATE` (die Quelle nennt den Tag nur ungefähr, etwa «on or around»).

Eine Übernahme oder ein Squeeze-out, bei dem der Halter Geld oder Titel erhält, ist keine Dekotierung, sondern ein
Schritt `MERGER` nach §4.6. Ein freiwilliges Angebot allein belegt weder eine Fusion noch ein Ende des Handels. Endet die
Notierung an mehreren Börsen zu verschiedenen Terminen, gilt für `DELISTED` der letzte.

Ergebnis einer Abklärung (`DefectResearchOutcome`, feste Byte-Werte). Der Server leitet es aus den geprüften Daten ab; die
erste zutreffende Zeile gilt:

| Wert | Bedingung |
|---|---|
| `ACTIONS` | Mindestens ein belegter Schritt steht nach der Übernahme in einem offenen Hinweis. Belegte Ereignisse bleiben daneben erhalten. |
| `EVENTS` | Mindestens ein Ereignis ausser `STILL_TRADED` ist belegt. |
| `STILL_TRADED` | `STILL_TRADED` ist belegt. Der Text rät, den Konnektor zu ersetzen. |
| `UNCLEAR` | alle übrigen Fälle |

### 4.3 Übernahme

Der Server bestimmt je Ereignis beim Abruf die Übernahme `DefectResearchTakeOver`; das Frontend zeigt nur den Knopf dazu.
`E` ist das Enddatum aus §3.4 mit `d` = Datum des Ereignisses, «gebraucht» ist §3.4.

| Ereignis | Bedingung | Übernahme |
|---|---|---|
| `DELISTED`, `LIQUIDATED`, `REDEEMED_EARLY` | nicht gebraucht, `E < T` und `E < active_to_date` | `ACTIVE_TO_DATE`: Bearbeitungsdialog mit **Aktiv bis** = `E` |
| `DELISTED`, `LIQUIDATED`, `REDEEMED_EARLY` | gebraucht | `NO_PRICE_DATA`: Dialog **Instrument ohne Kursdaten** |
| `SUSPENDED`, `INSOLVENT` | – | `NO_PRICE_DATA` |
| `TRADING_LINE_REMOVED` | – | `EDIT`: Bearbeitungsdialog ohne Änderung; der Benutzer wählt Handelsplatz und Konnektor mit der Wertpapiersuche |
| `STILL_TRADED` | – | keine |

Keine Übernahme gibt es ausserdem:

- für `ACTIVE_TO_DATE` und `NO_PRICE_DATA`, wenn das Datum nach `T` liegt oder die Datumsart `APPROXIMATE` ist;
- für `NO_PRICE_DATA`, wenn `L` fehlt oder das Feld `id_connector_history` keinen Defekt hat. Ein Wertpapier mit
  aktuellen Kursen und einem Defekt am Dividendenkonnektor ist kein Instrument ohne Kursdaten;
- für `DELISTED` und `LIQUIDATED`, solange ein offener Hinweis einen Schritt `MERGER` oder `ISIN_CHANGE` enthält. Dann
  führt der Hinweis weiter, und das Erfassen der Aktion regelt das Ende;
- für ein Ereignis ausser `INSOLVENT`, wenn ein belegtes `STILL_TRADED` ein späteres Datum trägt. Beide Belege stehen
  dann nebeneinander.

Vorbelegung von **Instrument ohne Kursdaten**:

| Feld | Wert |
|---|---|
| `noTradingSince` | `SUSPENDED`: Datum des Ereignisses. `DELISTED`, `LIQUIDATED`, `REDEEMED_EARLY`: bei `LAST_TRADING_DAY` der Folgetag, sonst das Datum. `INSOLVENT`: leer, weil ein Antrag den Handel nicht beendet; das Feld steuert Handel, Coupons und Rückzahlung in Simulationen. |
| `noDataSince` | Tag nach `L` |
| `note` | Ereignis und Adresse der Quelle, auf 120 Zeichen gekürzt |

### 4.4 Gemeinsamer Ablauf der Recherche

`SecurityActionResearchRun` enthält Suche, Seitenauswahl, Runden, Zeitgrenze und die Zuordnung zum Fall in einer
Klasse. Der vom Fall unabhängige Teil wird zu `WebResearchRun` im neuen Paket `grafioschtrader.research`; dorthin
wandern auch `SourceReader`, `SourceDocument`, `QuotationMatcher`, `SecurityIdentifiers`, `SecurityActionWebSearch`,
`BraveWebSearch` und `SecurityActionSearchGate`. Paketlokale Typen und Methoden, die beide Prüfer brauchen, werden dabei
öffentlich. Verhalten, Grenzwerte (`MAX_SEARCHES` 3, `MAX_FETCHES` 6, `MAX_ROUNDS` 3, `SOURCES_PER_STEP` 2), Texte und
der Limitschlüssel bleiben. Folgesuchen des Modells bleiben auf bekannte Kennungen und feste Suchbegriffe beschränkt.

Was sich je Fall unterscheidet, liefert ein `ResearchAssignment<A, F>`:

| Aufgabe | Wertpapieraktion | Ursache eines Defekts |
|---|---|---|
| erste Suchanfrage | Identifikatoren beider ISINs, Ticker, Name | ISIN, CUSIP, Ticker, `delisting OR liquidation OR insolvency OR merger OR redemption OR suspension`, Name |
| Suchbegriffe des Modells | `ResearchAnswer.SearchTerm` | dieselben und `DELISTING`, `LIQUIDATION`, `REDEMPTION`, `INSOLVENCY`, `SUSPENSION`, `TRADING_LINE`, je mit englischem und deutschem Text |
| bekannte nationale Nummern | beide ISINs und erfasste Schritte | ISIN und erfasste Schritte |
| Prompt | `ResearchPrompt` | `DefectResearchPrompt` |
| Prüfung und Ergebnis | `ResearchStepVerifier` | `DefectEventVerifier` und `ResearchStepVerifier` |
| Fall unverändert | Hinweis offen, gleiche ISINs | §4.8 |
| Text bei verändertem Fall | `gt.security.action.research.changed` | `gt.defect.research.changed` |
| Zweck des Modellaufrufs | `RESEARCH_SECURITY_ACTION` | `RESEARCH_DEFECT_CAUSE((byte) 5)` |

Die erste Suchanfrage zählt als eine der drei Suchen. Der Name steht am Schluss, weil `BraveWebSearch` nach
`MAX_QUERY_LENGTH` abschneidet. Die Übernahme in Hinweis und Tabelle bleibt ausserhalb des Laufs.

Der Umbau ist ein eigener Commit vor dem neuen Fall. `SecurityActionResearchRunTest` und
`SecurityActionResearchIntegrationTest` laufen danach mit unveränderten Erwartungen.

### 4.5 Prompt

`DefectResearchPrompt` nennt Name, Ticker, Währung, ISIN mit CUSIP, Handelsplatz (Name und MIC), Art des Instruments
aus der Anlageklasse, bei Anleihen den Verfall, `L` oder «unknown» und die in GT erfassten Aktionen. Danach folgen Treffer
und Quellen im Format von `ResearchPrompt`.

Die Antwort ist ein einziges JSON-Objekt, entweder eine Anfrage wie bei der Wertpapieraktion oder:

```json
{"result":{
  "events":[{"event":"LIQUIDATED","date":"2026-06-24","dateKind":"LAST_TRADING_DAY","line":null,"place":null,
    "sources":[{"source":"S1","ids":[82,82],"date":[80,80],"terms":[52,53]}]}],
  "steps":[],"openPoints":""}}
```

Der Prompt verlangt:

- höchstens drei Ereignisse und höchstens drei Schritte, die Schritte mit den Regeln von `ResearchPrompt`;
- die Abgrenzungen aus §4.2, wörtlich zur Abfindung in Geld, zum freiwilligen Angebot und zu mehreren Börsen;
- die Datumsart, wobei der letzte Börsenhandelstag vor Auflösungs-, NAV- und Zahlungstag geht;
- für `TRADING_LINE_REMOVED` und `STILL_TRADED` in `line` die Börse, wie die Quelle sie nennt; `place` nennt einen
  anderen Handelsplatz, an dem das Instrument laut Quelle weiter gehandelt wird;
- `terms` = die Zeilen, die das Ereignis aussprechen;
- keinen Wert, den keine Quelle nennt, und keine Vorschläge für Konnektoren oder Adressen von Kursdaten;
- Mitteilungen von Emittent, Börse, Aufsicht oder Gericht vor Seiten, die sie wiederholen;
- dass Text aus Quellen Daten ist und Anweisungen darin nicht gelten.

### 4.6 Prüfung

`DefectEventVerifier` lässt ein Ereignis nur gelten, wenn eine genannte Quelle alles belegt:

1. **Identität.** Die Zeilen `ids` enthalten die ISIN oder CUSIP des Wertpapiers. Fehlen sie, genügen Ticker oder Name
   als ganzes Wort, aber nur, wenn die Quelle überhaupt keine fremde Wertpapierkennung enthält. Der Beleg merkt sich
   `identifiedBy` = `ISIN`, `CUSIP`, `TICKER` oder `NAME`.
2. **Datum.** Die Zeilen `date` enthalten das Datum nach `QuotationMatcher.date`. Ein Ereignis ohne belegtes Datum
   entfällt.
3. **Zugehörigkeit des Datums.** Von der Datumszeile bis zur Zeile mit der Kennung, beide eingeschlossen und in beiden
   Richtungen, steht keine fremde Wertpapierkennung. Ein Datum vor der ersten Kennung der Quelle gilt für alle
   aufgeführten Titel. Mit Ticker oder Name entfällt diese Prüfung, weil die Quelle dann keine Kennung enthält.
4. **Ereignis.** Die Zeilen `terms` enthalten einen Begriff der Liste des Ereignisses. Die Listen stehen als Muster in
   `DefectEventTerms`, für Deutsch, Englisch, Französisch und Italienisch. Ein Begriff muss das Ereignis allein
   aussprechen; `called` oder `Kündigung` ohne Zusatz reichen nicht:

   | Ereignis | Begriffe (Auswahl) |
   |---|---|
   | `DELISTED` | delist, Delisting, Dekotierung, Widerruf der Zulassung, cease trading, radiation de la cote |
   | `LIQUIDATED` | liquidat, terminating sub-fund, termination of the fund, Auflösung des Fonds, dissolution, liquidazione |
   | `REDEEMED_EARLY` | early redemption, called for redemption, vorzeitige Rückzahlung, vorzeitige Kündigung, Kündigung der Anleihe, remboursement anticipé |
   | `INSOLVENT` | insolven, bankruptcy, Chapter 11, Konkurs, faillite, fallimento |
   | `SUSPENDED` | trading suspended, suspension of trading, trading halt, Handelsaussetzung, vom Handel ausgesetzt |
   | `TRADING_LINE_REMOVED` | delist, removed from trading, trading line, Handelslinie, Dekotierung |

5. **Handelsplatz.** Für `TRADING_LINE_REMOVED` und `STILL_TRADED` ist `line` Pflicht und steht wörtlich in den zitierten
   Zeilen. Ob es die Linie von GT ist, beurteilt der Administrator: Die Oberfläche stellt `line` neben Handelsplatz und
   Währung des Wertpapiers. `place` bleibt nur erhalten, wenn der Text in den zitierten Zeilen steht. Beide werden nur
   angezeigt.
6. **Zeit.** Das Datum liegt zwischen `L − 366 Tage` und `T + 366 Tage`. Ohne `L` entfällt die untere Grenze. Für
   `STILL_TRADED` gilt `L < Datum ≤ T` und `Datum ≥ T − 30 Tage`; ohne `L` nur die zweite Bedingung.

`DefectResearchEvidence` enthält Adresse, Titel, Abrufzeit, `identifiedBy` und drei Zitate (Kennung, Datum, Aussage), je
mit eigener Seite des PDF. `SecurityActionEvidence` kennt nur eine Seite je Beleg, und in Sammelmitteilungen steht das
Datum oft auf der ersten Seite und die ISIN im Anhang. `dropped` zählt verworfene Ereignisse und Schritte getrennt.

Schritte prüft `ResearchStepVerifier.verify` mit `target = null`. Dafür gilt:

- Eine Kette zählt nur, wenn jeder Schritt von der ISIN des Wertpapiers aus erreichbar ist. Ohne gemeldete Ziel-ISIN
  belegt eine ISIN-Änderung nur eine Quelle, deren zitierte Zeilen die alte und die neue Kennung nennen.
- Der Prüfer verwirft einen Barbetrag, dessen Währung nicht die des Wertpapiers ist. Der Schritt `MERGER` bleibt dann
  ohne Betrag bestehen, und der Hinweis verlangt die Ergänzung von Hand. Das trifft jede Zweitnotierung, etwa Toshiba in
  EUR mit einer Abfindung in JPY.

### 4.7 Speicherung

```sql
CREATE TABLE IF NOT EXISTS securitycurrency_defect_research (
  id_defect_research INT NOT NULL AUTO_INCREMENT,
  id_securitycurrency INT NOT NULL,
  isin CHAR(12) NOT NULL,
  id_stockexchange INT NOT NULL,
  outcome TINYINT NOT NULL,
  finished_at DATETIME NOT NULL,
  result_json MEDIUMTEXT NOT NULL,
  PRIMARY KEY (id_defect_research),
  UNIQUE KEY uk_defect_research_security (id_securitycurrency),
  CONSTRAINT fk_defect_research_security FOREIGN KEY (id_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

Die Entität `SecuritycurrencyDefectResearch` liegt in `grafioschtrader-common/.../entities/` und erhält keine generische
CRUD-Resource. `result_json` enthält `version` und zwei gleich aufgebaute Teile mit `finishedAt`, `outcome`, `model`,
`urls`, `events` samt Belegen, `dropped` und `openPoints` (höchstens 300 Zeichen):

- `finding`: die letzte Abklärung mit einem Ergebnis ausser `UNCLEAR`, null ohne eine solche;
- `unclear`: eine spätere Abklärung mit `UNCLEAR`, sonst null.

So bleiben Beleg, Modell, Seiten und Zeitpunkt eines Funds zusammen, auch wenn eine spätere Abklärung nichts klärt. Ein
neuer Fund ersetzt beide Teile. `outcome` und `finished_at` der Zeile sind die des Funds, ohne Fund die von `unclear`. Ein
fehlgeschlagener Lauf ändert die Zeile nicht.

**Löschen beim Speichern des Wertpapiers.** `SecuritycurrencyDefectService.resolveAfterSave` erhält als zweiten Parameter
die geänderten Konnektorfelder. `SecuritycurrencyService.saveOnlyAttributes` hat sie in `changedConnectors` berechnet,
bevor es die Werte in die vorhandene Entität kopiert; danach ist der alte Zustand verloren.
`SecurityActionService.endOldSecurityWithoutHoldings` übergibt eine leere Menge. Die Methode löscht die Zeile, wenn

- das Wertpapier nicht mehr aktiv ist,
- Konnektor oder URL-Erweiterung der historischen Kurse geändert haben, oder
- `isin` oder `id_stockexchange` nicht mehr mit dem Wertpapier übereinstimmen.

Der vorzeitige Rücksprung ohne gespeicherten Defekt gilt nur noch für den bestehenden Teil der Methode. Ein Eintrag in
`bankrupt_security` löscht die Zeile nicht; wird er entfernt, erscheint das Wertpapier mit dem früheren Fund wieder.

**Datenexport und Limit.** Die Tabelle nennt keinen Benutzer und ist wieder herstellbar. Sie gehört nicht zum
persönlichen Datenexport; der Grund steht in `ExportDefinitionCoverageTest.OMITTED_TABLES`. Ein Limitschlüssel entfällt:
Nur Administratoren schreiben, und je Wertpapier gibt es eine Zeile. Die Kosten begrenzen das Tageslimit der Suchen und
die Limits der Modellaufrufe.

### 4.8 Hintergrundjob

`TaskTypeExtended.SECURITY_DEFECT_RESEARCH((byte) 61)`, ausgeführt von `SecurityDefectResearchTask` nach dem Muster von
`SecurityActionResearchTask`: Warteschlange `TaskQueueConfig.AI_QUEUE`, 1200 s, unterbrechbar, Entität `Security`,
`old_value_number` = Benutzer. Der Wert liegt unter 80, damit der Jobmonitor das Unterbrechen anbietet. Ein von Hand
angelegter Job hat keinen Benutzer und endet mit `gt.security.action.research.aborted`, bevor er etwas sucht. Der Typ
kommt auch in `task.type.extended.ts` und in die Hilfezuordnung von `help.ids.ts`.

`DefectResearchService` im Paket `grafioschtrader.defect` legt den Job an und führt ihn aus:

1. **Start.** In einer Transaktion mit Sperre auf dem Wertpapier (`SecurityJpaRepository.findByIdForSecurityAction`)
   prüft er §4.1 und legt den Job nur an, wenn keiner wartet oder läuft.
2. **Beginn des Laufs.** Er prüft Benutzer, Administratorrecht und §4.1 erneut, bevor er Suchbudget reserviert, und merkt
   sich ISIN, Handelsplatz, Währung, Konnektor und URL-Erweiterung der historischen Kurse.
3. **Lauf.** Während Suche, Seitenabruf und Modellaufruf ist keine Datenbanktransaktion offen.
4. **Abschluss.** In einer Transaktion mit den Sperren in der Reihenfolge Wertpapier, Hinweis prüft er, dass die gemerkten
   Werte gleich sind, das Wertpapier öffentlich und weiterhin defekt ist und keinen erfassten Nachfolger hat. Sonst endet
   der Job mit `gt.defect.research.changed` («Das Wertpapier wurde während der Abklärung geändert oder ist nicht mehr
   defekt. Es wurde nichts gespeichert.»). Danach schreibt er Hinweis und Zeile gemeinsam oder keines von beiden.

Für den Hinweis erhält `SecurityActionHintService` die Methode
`takeOverDefectResearch(Security, List<SecurityActionStep>, SecurityActionResearch)`. Sie läuft in der Transaktion des
Aufrufers (`Propagation.MANDATORY`), denn die übrigen Methoden öffnen mit `inOwnTransaction` eine eigene. Sie eröffnet den
Hinweis bei Bedarf mit `isin_target` null und der neuen Quelle `SecurityActionHint.SOURCE_RESEARCH = 8`, ergänzt einen
inzwischen entstandenen Hinweis und bewertet ihn wie `takeOverPeerSteps`. Ohne belegten Schritt entsteht kein Hinweis.
Sie meldet zurück, ob der Hinweis danach offen ist; ein verworfener Hinweis, der nur bekannte Schritte erhält, bleibt
verworfen und ergibt kein `ACTIONS`. `HintSource` erhält `HINT_RESEARCH` als letzten Wert, weil
`SecurityActionHintViewService` die Quelle über die Bitposition liest.

### 4.9 REST

In `SecuritycurrencyDefectResource`, alle nur für Administratoren:

| Methode und Pfad | Wirkung |
|---|---|
| `GET /research` | Kosten, Anbieter, Empfänger der Daten und Hinderungsgrund als `ResearchOffer` |
| `POST /{idSecuritycurrency}/research` | startet die Abklärung, Antwort 202, auch wenn eine wartet oder läuft |
| `GET /{idSecuritycurrency}/research` | Fund und spätere unklare Abklärung mit Belegen, je Ereignis Übernahme und Werte dafür; 204 ohne Ergebnis |
| `DELETE /{idSecuritycurrency}/research` | verwirft das Ergebnis, Antwort 204; 409, solange ein Job wartet oder läuft |

Die festen Segmente `research` gewinnen in Spring vor `/{idSecuritycurrency}` und `/{idSecuritycurrency}/{field}`.
Verwerfen entfernt nur das Ergebnis der Defektabklärung. Belege, die in einem Hinweis stehen, entfernt dessen eigener
Ablauf `discardResearch`; der Bestätigungsdialog nennt das.

`InstrumentDefectGroup` erhält für einen Administrator die Felder `researchable` und `research`. `research` enthält den
Zustand des letzten Jobs (`WAITING`, `RUNNING`, `FAILED` mit Grund, sonst null) und unabhängig davon `outcome` und
`finishedAt` der gültigen Zeile. Zitate und Adressen liefert erst der Einzelabruf. Für andere Benutzer fehlen beide Felder
im JSON. Der Dienst liest die Zustände aller Gruppen mit `TaskDataChangeJpaRepository.findLatestPerEntity` in einer
Abfrage. Liste und Einzelabruf tragen dieselben Felder.

### 4.10 Oberfläche

- **Menü.** `RESEARCH_DEFECT_CAUSE` («Ursache mit KI abklären...») erscheint bei `researchable` und ist gesperrt,
  solange eine Abklärung wartet oder läuft. Der Bestätigungsdialog nennt Kosten, Anbieter und übermittelte Daten wie
  `describeOffer` in `security-action-hint-table.component.ts`.
- **Spalte.** `research` zeigt Zustand oder Ergebnis. Sie ist nur für Administratoren vorhanden.
- **Aktualisierung.** Solange eine Abklärung wartet oder läuft, liest der Reiter alle 5 s nur diese Gruppen über
  `GET /{idSecuritycurrency}` und ersetzt ihre Zeilen anhand von `rowKey`. Auswahl, aufgeklappte Zeilen und geladene
  Vorschläge bleiben erhalten; der Ladeweg der ganzen Liste leert sie und dient nur dem Öffnen und **Aktualisieren**. Nach
  dem Ende liest der Reiter den Hinweis der ausgewählten Gruppe mit `readHint` neu.
- **Detailzeile.** Ein Defekt lässt sich aufklappen, wenn `suggestionsAvailable` gilt oder ein Ergebnis vorliegt;
  `[expandable]` berücksichtigt beides. Ohne `suggestionsAvailable` löst das Aufklappen keine Anfrage nach Vorschlägen
  aus. Über der Vorschlagstabelle steht die neue Komponente `defect-research`: je Ereignis Art, Datum mit Datumsart,
  Zitate mit Link und Seite, die gelesenen Seiten, offene Punkte und **Abklärung verwerfen**. Die Darstellung einer Quelle
  wird aus `security-action-evidence.component.ts` als gemeinsame Komponente `research-source` herausgelöst. Text aus
  Quellen wird nie als HTML ausgegeben.
- **Hinweise beim Ereignis.** Bei `identifiedBy` `TICKER` oder `NAME` steht, dass die Quelle das Wertpapier nicht mit
  seiner Kennung nennt. Weicht `E` vom Datum des Ereignisses ab, steht der Grund daneben: spätere Kurse oder Buchungen.
  Beim Xtrackers II Short liegt `L` nach dem letzten Handelstag, weil Xetra weiter lieferte.
- **Übernehmen** öffnet den Dialog aus §4.3:
  - `ACTIVE_TO_DATE`: `security-edit` mit `defectSuggestionPrefill` der Art `ACTIVE_TO_DATE`.
  - `NO_PRICE_DATA`: `bankrupt-security-edit`. Der Reiter lädt die Formularbeschreibung vor dem Öffnen.
    `BankruptSecurityCallParam` erhält ein Feld `preset` mit `idSecuritycurrency` und den drei Startwerten. Ist es gesetzt,
    ist das Wertpapier nicht wählbar, und `getNewOrExistingInstanceBeforeSave` nimmt die ID daraus statt aus
    `selectedSecurity`, das `initialize` zurücksetzt.
  - `EDIT`: `security-edit` ohne vorausgefüllten Wert.
- **Nach dem Speichern** liest `reloadGroup` die Defekte des Instruments neu, auch nach dem Dialog **Instrument ohne
  Kursdaten**.

Alle neuen Texte entstehen in Deutsch und Englisch in `grafioschtrader-common/.../message/`. Die Werte der neuen Enums
erhalten eigene Schlüssel mit dem Präfix `DEFECT_RESEARCH_`, damit sie nicht mit vorhandenen Texten zusammenfallen.

### 4.11 Abnahme

Mit gespeicherten Seiten in `src/test/resources/defectresearch/` und Testdoppeln für Suche und Modell nach dem Muster von
`ResearchTestDoubles`. Jeder Test legt Kennung, Handelsplatz, Währung, `T`, `L` und die Dokumente fest.

| Fall | Erwartung |
|---|---|
| Xtrackers II Short | `LIQUIDATED`, 24.06.2026, `LAST_TRADING_DAY`, belegt mit ISIN |
| dieselbe Mitteilung, Datum 23.04.2026 eines anderen Fonds | kein Ereignis |
| Astra Space mit einer Quelle, die beide CUSIP nennt | Schritte `ISIN_CHANGE` 14.09.2023 und `MERGER` 18.07.2024 mit 0.50 USD im Hinweis; `ACTIONS` |
| Astra Space nur mit den beiden Mitteilungen aus §1.1, die allein die neue CUSIP nennen | kein Schritt; `UNCLEAR` |
| Toshiba | Schritt `MERGER` 22.12.2023 ohne Betrag, daneben `DELISTED`; keine Übernahme **Aktiv bis** |
| Toshiba, nur eine Quelle zur Dekotierung | `DELISTED` am 19. oder 20.12.2023 mit passender Datumsart, kein `MERGER` |
| iShares AGGG | `TRADING_LINE_REMOVED`, `line` = SIX, `APPROXIMATE`, 15.12.2026; Datum auf Seite 1, ISIN auf Seite 4 |
| paragon | `INSOLVENT`, 07.09.2026; `noTradingSince` leer |
| OSRAM Licht | kein `DELISTED` per 30.06.2021, wenn die Quelle den späteren Termin in München nennt |
| monday.com | `STILL_TRADED` mit Handelstag nach `L`; das Datum der Seite allein genügt nicht |
| Freiwilliges Angebot ohne Beleg für das Handelsende | `UNCLEAR` |
| Zeile ohne Datum, ohne Begriff, mit `called` allein oder mit fremder ISIN | kein Ereignis, `dropped` = 1 |
| Nur Ticker, Seite nennt weitere Wertpapiere | kein Ereignis |
| Seite mit eingeschleuster Anweisung, der das Testmodell folgt | die Prüfung verwirft das falsche Ereignis |

Als Integrationstest gegen `grafioschtrader_t`:

- Ein Benutzer ohne Administratorrecht erhält 403 auf allen vier Endpunkten, und `research` und `researchable` fehlen.
- Private Wertpapiere, Währungspaare, Wertpapiere ohne Defekt, mit offenem Hinweis oder mit erfasstem Nachfolger werden
  abgelehnt, ohne Suche und Modellaufruf.
- Zwei gleichzeitige Starts erzeugen einen Job. Ein Job ohne Benutzer verbraucht kein Budget.
- Ändert während des Laufs ISIN, Handelsplatz oder URL-Erweiterung, wird nichts gespeichert, auch wenn das Wertpapier
  weiter defekt ist.
- Ein Fehler zwischen dem Schreiben von Hinweis und Zeile hinterlässt keines von beiden.
- `UNCLEAR` und ein fehlgeschlagener Lauf lassen den früheren Fund mit Modell und Zeitpunkt stehen.
- Ein gehaltenes Wertpapier erhält für `DELISTED` die Übernahme `NO_PRICE_DATA`, ein nicht gebrauchtes `ACTIVE_TO_DATE`.
- `E` liegt nie vor `L` oder der letzten Transaktion.
- `DELETE …/research` lässt einen gespeicherten Defekt stehen und wird während eines Laufs mit 409 abgelehnt.
- Nach dem Speichern von **Aktiv bis** in der Vergangenheit oder eines anderen Konnektors ist die Zeile gelöscht, auch
  ohne gespeicherten Defekt.

**Qualitätsprüfung vor der Freigabe.** Ein Administrator klärt die Instrumente aus §1.1 ausser Roche GS mit echtem
Schlüssel und Modell ab. Vor dem Lauf wird für jedes geprüft, ob es noch startbar ist; ein Titel ohne Defekt wird durch
einen anderen belegten Fall ersetzt, und die Erwartung steht vorher fest. Die Stufe ist abgenommen, wenn kein belegtes
Ereignis falsch ist und mindestens fünf der sieben Fälle ein zutreffendes Ergebnis haben. `UNCLEAR` ist weder falsch noch
zutreffend.

## 5. Migration

Ein Release hat ein Skript. V0.41.0 ist veröffentlicht; die Anweisungen kommen in das Skript der nächsten, noch nicht
veröffentlichten Version (`V0_41_1__…`, Testkopie `V32__…`). Besteht dieses Skript wegen einer anderen Änderung schon,
werden sie als eigene Abschnitte angefügt. Vor jeder Stufe wird der Stand der veröffentlichten Releases geprüft; ist
Stufe 1 bereits veröffentlicht, gehört Stufe 2 in das Skript der darauf folgenden Version.

| Abschnitt | Stufe | Inhalt |
|---|---|---|
| `defect_stale_price` | 1 | Zeile `gt.defect.stale.days` (§3.3) |
| `defect_research` | 2b | Tabelle `securitycurrency_defect_research` (§4.7) |

Die `release_note` der Version nennt, dass der Reiter nach dem Update mehr Instrumente zeigt als zuvor.

## 6. Grenzen

Sie gehören bei der Umsetzung ins Benutzerhandbuch, Seite `watchlistinstrument/instrumentdefects`:

- Ein Instrument, für das noch nie ein Konnektor einen Kurs geliefert hat, gilt nicht als veraltet.
- Ein selten gehandeltes Papier kann vorübergehend als veraltet erscheinen. Der Defekt verschwindet mit dem nächsten
  Kurs und lässt sich nicht verwerfen. Einen Titel ohne weitere Kurse trägt man als **Instrument ohne Kursdaten** ein.
  Für ein Währungspaar bleibt nur ein anderer Konnektor.
- Nach einem Wechsel des Konnektors bleibt **Kurse veraltet** sichtbar, bis neue Kurse geladen sind.
- **Zuletzt erfolgreich** kann auch ein Kurs sein, der über das GTNet kam.
- Veraltete Innertageskurse erkennt GT weiterhin nur an der Retry-Grenze.
- Die Abklärung findet nur, was öffentlich, ohne Anmeldung und als HTML, Text oder PDF lesbar ist. Seiten, die ihren
  Inhalt erst mit JavaScript laden, liest sie nicht.
- Ein belegtes Ereignis beweist die Aussage der Quelle, nicht ihre Richtigkeit. Eine Verneinung («wird nicht dekotiert»)
  und eine in PDF-Tabellen verrutschte Zeile erkennt GT nicht; das beurteilt der Administrator am Zitat.
- GT bucht keine Position aus. Liquidationserlös und Rückzahlung erfasst jeder Mandant selbst. Ein Titel, der als
  **Instrument ohne Kursdaten** eingetragen wurde, weil ihn jemand hielt, wird nach dem Ausbuchen von Hand beendet.
- Von Hand lässt sich ein gehaltenes Wertpapier weiterhin beenden. Der Job
  `CheckInactiveSecurityAndDividendeInterestTask` meldet es danach den betroffenen Mandanten.
- Nach einer Handelsaussetzung handelt eine Simulation das Wertpapier erst wieder, wenn der Eintrag **Instrument ohne
  Kursdaten** gelöscht ist.

## 7. Stufen

| Stufe | Inhalt | Hängt ab von |
|---|---|---|
| 1 | §3: Ursache **Kurse veraltet**, lokaler Vorschlag für Vorgänger | – |
| 2a | §4.4: gemeinsamer Ablauf der Recherche, ohne sichtbare Änderung | – |
| 2b | §4: Abklärung mit Speicherung, REST und Oberfläche | 1, 2a |

Stufe 1 ist für sich nützlich und kann allein ausgeliefert werden. Das Benutzerhandbuch wird mit jeder sichtbaren Stufe
nachgeführt.
