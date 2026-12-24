# GTNet-Preisintegrität — Plausibilitätsprüfung, Verifikation und lokale Konsequenzen

**Code-Stand:** Backend 0.41.0, höchstes Flyway-Skript
`V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`, höchste Test-Migration
`V31__merger_security_action.sql`.

## Ziel

Falsche Kurse dürfen sich nicht über GTNet verbreiten — gleichgültig, ob sie von einem falsch konfigurierten
Konnektor eines Peers stammen (falsches `urlHistoryExtend`, GBp als GBP geliefert, ein nur auf einer Seite
berücksichtigter Split) oder von einem Peer, der sie absichtlich sendet. Der Schutz ist **datenzentriert**: Jede
Instanz weist unplausible Daten beim Eingang zurück, prüft eine Stichprobe des Angenommenen gegen eine Quelle, der sie
vertraut, repariert, was sich als falsch herausstellt, und nimmt keine Daten mehr von einem Peer an, der wiederholt
falsche Kurse liefert. Alle Entscheidungen sind lokal. Es gibt keinen Zentralserver, kein neues Identitätsmaterial und
keine netzwerkweite Reputation.

Drei Fragen werden durchgehend getrennt behandelt:

1. **Darf GT diesen Kurs übernehmen?** — die Eingangsprüfung (§1.2).
2. **Welche Beobachtung belegt, dass ein Lieferant einen falschen Kurs geliefert hat?** — direkte Fehler (§2.1) und
   Verifikation gegen eine vertrauenswürdige Referenz (§2.3).
3. **Welche Daten darf GT deshalb ändern?** — Reparatur eines einzelnen Datums (§2.4) und das Bereinigen der Daten
   eines gesperrten Lieferanten (§2.6).

Die Arbeit wird in drei Stufen ausgeliefert. Jede Stufe ist für sich nützlich:

| Stufe | Inhalt | Protokolländerung |
|---|---|---|
| 1 | Herkunft gespeicherter GTNet-Kurse, Plausibilitätsprüfung auf jedem Schreibpfad, Empfangs-Flags durchgesetzt, nur eigene Daten verlassen eine AC_OPEN-Instanz | keine |
| 2 | Stichproben-Verifikation, Reparatur, Fehlerzählung, Sperre eines Peers, Bereinigung und Nachladen, Admin-Ansicht | keine |
| 3 | Sichtbare Weiterleitung bei Pool-Hubs (Flag `relayed`) und Fehlermeldung an den Lieferanten | ein DTO-Feld, ein Message-Code |

## Entscheidungen

| # | Frage | Entscheidung |
|---|---|---|
| D1 | Was wird geschützt — Akteure oder Daten? | **Daten.** Falsche Werte werden abgewiesen, repariert und bereinigt. Konsequenz für einen Peer ist eine lokale, aufhebbare Sperre der Datenannahme von diesem Peer. |
| D2 | Welcher Quelle wird bei der Verifikation vertraut? | Dem **eigenen Historien-Konnektor** des Instruments. Die Übereinstimmung zweier anderer Peers ist der Ersatz für Instrumente ohne brauchbaren Konnektor. |
| D3 | Wie viele Konnektoren braucht eine Verifikation? | **Einen** — den am Instrument konfigurierten (`Securitycurrency.idConnectorHistory`). GT speichert pro Instrument genau einen Historien- und einen Intraday-Konnektor. |
| D4 | Ist eine Abweichung vom selben Anbieter ein Fehler? | **Ja.** Der Konnektor-Vergleich läuft unabhängig davon, welchen Anbieter der Peer benutzt hat. |
| D5 | Was geschieht mit Daten, die vor ihrer Entdeckung als falsch angenommen wurden? | Zeilen tragen ihren Lieferanten (`id_g_net_source`) und den Erstellungstyp `GTNET_RECEIVED`, sodass sie **repariert, bereinigt und nachgeladen** werden können. |
| D6 | Werden verdächtige Werte zurückgehalten? | **Keine Zwischenablage.** Ein SUSPECT-Wert wird gespeichert und anschliessend immer verifiziert; ein REJECT-Wert wird nicht gespeichert. Echte grosse Kursbewegungen erreichen Bezüger ohne eigenen Konnektor daher am selben Tag. |
| D7 | Wann zählt eine Ablehnung bei der Eingangsprüfung gegen den Lieferanten? | **Nur wenn der Wert ohne jede Referenz falsch ist**: `OHLC_INVALID`, `TIME_INVALID` sowie `NON_POSITIVE` ausserhalb zinsartiger Klassen. Eine Ablehnung, die gegen eine Referenz beurteilt wurde (`UNIT_FACTOR`, `JUMP`, `FX_REFERENCE`), zählt erst, wenn eine vertrauenswürdige Quelle widerspricht, denn die Referenz selbst kann der falsche Wert sein. |
| D8 | Welche Daten dürfen eine Instanz verlassen? | Eine **AC_OPEN**-Instanz liefert und pusht **nur Daten des eigenen Konnektors**. Das Weiterleiten empfangener Kurse ist die Rolle eines **AC_PUSH_OPEN**-Pool-Hubs. Ein empfangener oder verdächtiger Wert wandert daher nie über einen gewöhnlichen Bezüger weiter. |
| D9 | Werden Intraday-Kurse stichprobenartig geprüft? | **Nein.** Sie werden beim Eingang geprüft und vom nächsten Update überschrieben; verifiziert werden nur historische Schlusskurse. |
| D10 | Läuft eine Sperre ab? | **Nein.** Sie endet, wenn der Administrator sie aufhebt. Eine Aufhebung stellt bereinigte Daten nie wieder her, und nur nach der Aufhebung empfangene Lieferungen können zu einer neuen Sperre führen. |
| D11 | Sind die Schwellenwerte einstellbar? | Die Schwellen der Eingangsprüfung sind Code-Konstanten pro Preisklasse (§1.2). Nur die Stichprobenrate und die Sperrschwelle sind globale Parameter. |
| D12 | Kryptografische Identität oder Herkunftssignaturen? | **Nicht Teil dieser Arbeit.** `id_g_net_source`, D8 und das Flag `relayed` halten das Datenmodell dafür bereit. Sie lohnen sich erst, wenn Peers ohne manuelle Handshake-Entscheidung offen zugelassen werden oder Weiterleitungsketten über mehr als einen Hop üblich werden. |
| D13 | Reist die Fehlermeldung (§3.3) als GTNet-Datensatz über die Codes 55 und 56? | **Nein, sie erhält einen eigenen Message-Code.** Ein `IGNetDatasetProvider` sieht nur die Frage und nie den Peer. Die Meldung muss ihrem Melder zugeordnet werden, sonst sind weder das Tageslimit pro Melder noch die Zwei-Melder-Regel (§3.4) möglich. |

---

## Wo GTNet-Kurse heute in eine Instanz gelangen und sie wieder verlassen

### Schreibpfade

Jeder der folgenden Pfade schreibt empfangene Kurse ohne Plausibilitätsprüfung und ohne den Lieferanten
festzuhalten. Stufe 1 ändert jeden von ihnen; die Tabelle ist die vollständige Liste, die die Umsetzung abdecken muss.

| # | Pfad | Code | Schreibt |
|---|---|---|---|
| P1 | Bezüger, Intraday-Antwort | `InstrumentExchangeSet.processResponse` → `updateSecurityFromDTO` / `updateCurrencypairFromDTO` | `securitycurrency.s_*` |
| P2 | AC_OPEN-Server, in einer Intraday-**Anfrage** mitgeschickte Kurse | `OpenLastpriceQueryStrategy.querySecurities` / `queryCurrencypairs` → `updateSecurityFromDTO` | `securitycurrency.s_*` lokaler Instrumente, **ohne `gtNetLastpriceRecv` zu prüfen** |
| P3 | AC_PUSH_OPEN-Server, Anfrage für ein noch nicht im Pool vorhandenes Instrument | `PushOpenLastpriceQueryStrategy.querySecurities` / `queryCurrencypairs` (Block „create new entries if last is not null“) | `gt_net_lastprice` |
| P4 | AC_PUSH_OPEN-Server, Intraday-Push | `LastpricePushHandler.handle` → `GTNetLastpricePoolService.updateSecurityLastpricesFromDTO` / `updateCurrencypairLastpricesFromDTO` | `gt_net_lastprice` |
| P5 | AC_PUSH_OPEN-Server, Kurse des eigenen Konnektors | `GTNetLastpriceService.updatePushPoolIfPushOpen` → `GTNetInstrumentSecurityJpaRepository.updateFromConnectorFetch`, `GTNetLastpricePoolService.updateSecurityLastprices` | `gt_net_lastprice` (vertrauenswürdig, eigene Daten) |
| P6 | Bezüger, historische Antwort | `HistoryquoteThruGTNet.saveGTNetFilledData` → `acceptPeerHistoryquotes` → `HistoryquoteThruConnector.savePrefetchedHistoryQuotesAsFallback` | `historyquote` |
| P7 | Server, historischer Push | `HistoryquotePushHandler.storeHistoryquotesForInstrument` | `historyquote` lokaler Instrumente **ohne `gtNetHistoricalRecv` zu prüfen**, `gt_net_historyquote` für fremde — auch auf einem AC_OPEN-Server, der diese Tabelle nie ausliefert |
| P8 | AC_PUSH_OPEN-Server, historische Anfrage für ein noch nicht im Pool vorhandenes Instrument | `PushOpenHistoryquoteQueryStrategy.createNewSecurityInstruments` / `createNewCurrencypairInstruments` → `storeGtNetHistoryquotes` | `gt_net_historyquote` |
| P9 | Historien-Import nach dem Anlegen eines Wertpapiers | `GTNetSecurityImportTask` (`historyquoteJpaRepository.saveAll(quotes)` nach `GTNetHistoricalImportService.fetchFromPeer`) | `historyquote` |
| P10 | Manuelle historische Anfrage | `GTNetHistoryquoteService.requestHistoryquotesForSecurity` / `requestHistoryquotesForCurrencypair` / `requestHistoryquotes` → `executeHistoryquoteExchange` → `storeReceivedHistoryquotes` | `historyquote`, `gt_net_historyquote` — **es gibt keinen Aufrufer** |

### Lesepfade, die empfangene Daten weitergeben

| # | Pfad | Code | Liefert |
|---|---|---|---|
| S1 | AC_OPEN-Intraday-Antwort | `OpenLastpriceQueryStrategy` → `InstrumentPriceDTO.fromSecurity` | lokale `s_*`, gleich welcher Herkunft |
| S2 | AC_OPEN-Intraday-Rückpush an kontaktierte Pool-Hubs | `GTNetLastpriceService.triggerAsyncPushIfOpenMode` → `PushOpenServerContext.getPricesToPushForServer` | jedes Wertpapier des Laufs, auch soeben von einem anderen Hub empfangene Kurse |
| S3 | AC_OPEN-historische Antwort | `OpenHistoryquoteQueryStrategy` (`findByIdSecuritycurrencyInAndDateGreaterThanEqual`) | alle lokalen `historyquote`-Zeilen des Bereichs |
| S4 | Historischer Push an Lieferanten, die Daten wünschen | `GTNetHistoryquoteService.pushConnectorDataToGTNet` → `buildPushPayloadFromConnectorData` → `queryLocalSecurityHistoryquote` / `queryLocalCurrencypairHistoryquote` | alle lokalen Zeilen ab dem gewünschten Datum, nicht nur die des Konnektors |
| S5 | AC_OPEN-Abdeckungsantwort, nach der P9 den Peer mit der längsten Historie wählt | `HistoryquoteCoverageHandler.queryOpenCoverage` → `HistoryquoteJpaRepository.findCoverageBySecuritycurrencyIds` | erstes und letztes Datum sowie Anzahl aller lokalen Zeilen |

Die GTNet-Datensätze (`security-action`, `equity-sector`, `fund-inventory`, `fund-composition`) enthalten keine Kurse.
Eine Wertpapieraktion eines Peers wird nur als Vorschlag gezeigt und nie selbsttätig erfasst; sie kann die Regeln
dieser Spezifikation daher nicht aussetzen.

### Eigenschaften des heutigen Codes, die die Regeln prägen

- **Der erste Schreibvorgang gewinnt.** P7, P8 und P10 speichern eine historische Zeile nur
  `if (existing.isEmpty())`. Eine falsche Zeile blockiert jede spätere korrekte Lieferung für dieses Datum. Das
  inkrementelle Laden fordert nur Daten nach der jüngsten gespeicherten Zeile an und besucht sie daher auch nie wieder.
- **Der neueste Zeitstempel gewinnt.** P1–P4 übernehmen einen Intraday-Kurs, wenn sein Zeitstempel neuer ist als der
  gespeicherte. Ein Zeitstempel in der Zukunft sperrt daher eine Pool-Zeile oder ein Instrument gegen jedes spätere
  ehrliche Update. Bei einem lokalen Instrument vergleichen P1 und P2 mit `Securitycurrency.getSTimestamp()`, also mit
  der Bewertungszeit `s_quote_time`, wenn der Konnektor eine geliefert hat, sonst mit `s_timestamp`. `setSTimestamp`
  löscht die Bewertungszeit.
- **GTNet-Zeilen sehen aus wie Konnektor-Zeilen.** P6 erzeugt `new Historyquote()`, dessen Konstruktor
  `HistoryquoteCreateType.CONNECTOR_CREATED` setzt; P7 und P9 ebenso. `HistoryquoteLegacy.copyLiveToLegacy`
  archiviert sie bei einem Konnektorwechsel, und `findLegacyMissingInLive` / `insertLegacyIntoLive` holen sie nach dem
  Neuladen zurück.
- **Die gespeicherte Historie ist split-bereinigt**, nicht roh: Ein in GT erfasster Split führt zu einem Neuladen der
  Historie. Ob ein gespeicherter Schlusskurs vor einem kürzlichen Split bereits auf der neuen Basis liegt, hängt davon
  ab, ob dieses Neuladen schon gelaufen ist.

---

## Stufe 1 — Herkunft, Plausibilitätsprüfung und Eigendaten-Regel

### 1.1 Herkunft gespeicherter GTNet-Kurse

**Erstellungstyp.** `HistoryquoteCreateType` erhält `GTNET_RECEIVED((byte) 7)`. Jede aus GTNet-Daten geschriebene
historische Zeile (P6, P7, P9 und die Reparaturen der Stufe 2) trägt ihn. Dazu gehören:

- das Frontend-Enum `HistoryquoteCreateType` in `frontend/src/app/entities/historyquote.base.ts` erhält
  `GTNET_RECEIVED = 7` (und das bestehende implizite `FILL_GAP_BY_CONNECTOR` wird zum expliziten `= 6`);
- `HistoryquoteTableBase.createTypeIconMap` in `historyquote-table.base.ts` erhält ein Symbol `gtnet` mit der Datei
  `frontend/src/assets/icons/gtnet.svg`;
- der NLS-Schlüssel `GTNET_RECEIVED` in beiden `grafioschtrader-common/.../message/messages*.properties`
  (EN „Received via GTNet“, DE „Über GTNet bezogen“);
- `LastpriceOrigin.ofHistoryquoteCreateType` bildet `GTNET_RECEIVED` weiterhin auf `HISTORY_CLOSE` ab.

**Abfragen, die Erstellungstypen aufzählen.** Eine GTNet-Zeile zählt überall als echter Kurs. Abfragen, die nur Auffüller
ausschliessen (`<> 1`, `NOT IN (1, 6)`, `NOT IN (3, 6)`), stimmen ohne Änderung. Angepasst oder bewusst belassen werden:

| Stelle | Regel |
|---|---|
| `BenchmarkSeriesLoader.RELIABLE_CREATE_TYPES` | erhält `GTNET_RECEIVED`; sonst verliert der Benchmark-Vergleich eines über GTNet versorgten Instruments seine Kurse |
| `SecuritycurrencyDefectJpaRepository.findLastConnectorHistoryDates` (`IN (0, 6)`) | bleibt: Das Datum „Zuletzt erfolgreich“ eines Instrumentdefekts beschreibt den Konnektor, und eine GTNet-Zeile belegt nicht, dass er arbeitet |
| Defektursache `PRICE_STALE` aus `Instrument_Defect_Cause_Specification.md` | Ist sie beim Umsetzen vorhanden, zählt ihre Abfrage den Typ 7 als frischen Kurs mit; ein über GTNet aktuelles Instrument hat keine veralteten Kurse |

**Zähler der Historienqualität.** Die Herkunftszähler der Qualitätsansichten summieren `create_type`-Werte explizit
(`deleteUpdateHistoryQuality` mit der Tabelle `historyquote_quality` sowie die Named Queries
`Historyquote.getMissingsDaysCountByIdSecurity` / `getMissingsDaysCountByIdCurrency`). Ohne eigenen Zähler zeigt ein
über GTNet versorgtes Instrument überhaupt keine Herkunft. Eine Spalte `gtnetReceived`
(`SUM(IF(hq.create_type = 7, 1, 0))`) wird entlang derselben Kette ergänzt, die
`V0_33_17__Add_OHL_quality_percentage.sql` für `ohlPercentage` benutzt hat: Tabellenspalte, Prozedur
(`CREATE OR REPLACE PROCEDURE` in der Migration), beide Named Queries, die Projektionen `IHistoryquoteQualityFlat`,
`IHistoryquoteQualityWithSecurityProp`, `HistoryquoteQualityGroup` und `SecurityJpaRepository`, die Frontend-Interfaces
(`ihistoryquote.quality.ts`, `historyquote.quality.group.ts`) und die Qualitätstabellen, mit dem oben bereits ergänzten
NLS-Schlüssel `GTNET_RECEIVED`.

**Lieferanten-Spalten.** Eine nullbare Spalte `id_g_net_source INT` kommt zu `historyquote`, `gt_net_historyquote` und
`gt_net_lastprice`, sowie `s_id_g_net_source INT` zu `securitycurrency`. Sie enthalten `g_net.id_g_net` des Peers, der
den Wert geliefert hat; `NULL` bedeutet eigener Konnektor oder eigene Berechnung, oder eine Zeile von vor dieser Stufe.
Die Spalten haben **keinen Fremdschlüssel und keinen Index**: `historyquote` umfasst mehrere Millionen Zeilen, MariaDB
fügt eine nullbare Spalte am Ende sofort hinzu, und die einzige Abfrage, die danach filtert, ist die seltene
Bereinigung aus §2.6, die die Tabelle einmal durchläuft. Eine gelöschte `g_net`-Zeile hinterlässt ihre Id;
Auto-Increment-Ids werden im laufenden Betrieb nicht wiederverwendet, sodass eine verwaiste Id nicht auf einen anderen
Peer zeigt. Zwei Wege vergeben Ids neu und brauchen eine eigene Regel:

- **Import der GTNet-Konfiguration.** `GNetConfigTransferService.importGNetConfig` löscht alle `g_net`-Zeilen und fügt die
  Zeilen der Datei mit deren Ids ein. Der Dienst liest deshalb vor dem ersten `DELETE` die Zuordnung Id → Domain, wie es
  `readOwnDomainBeforeImport` für den eigenen Eintrag tut, und bildet nach dem Import über den Domainnamen die Zuordnung
  alte Id → neue Id. Er übergibt sie in derselben Transaktion einer neuen Default-Methode
  `GNetExportTables.peersRenumbered(Map<Integer, Integer>)`, die in der Library nichts tut. `GTNetExportTablesGT` schreibt
  damit `historyquote.id_g_net_source` und `securitycurrency.s_id_g_net_source` um, je Tabelle in einem einzigen
  `UPDATE ... CASE`, weil zwei Peers ihre Ids tauschen können. Ein Peer, der in der Datei fehlt, ergibt `NULL`. Die
  Pool-Tabellen leert der Import ohnehin.
- **Export der eigenen Daten.** `HISTORYQUOTE_SELECT` und `SECURITYCURRENCY_S_SELECT` / `SECURITYCURRENCY_C_SELECT`
  lesen alle Spalten, und in einer anderen Installation bezeichnet die Id einen anderen Peer. `ExportDefinition` erhält
  eine optionale Liste von Spalten, die `MySqlExportMyData` als `NULL` schreibt; die Definitionen dieser beiden Tabellen
  nennen darin die Lieferanten-Spalte.

Entity-Felder: `Historyquote.idGNetSource`, `GTNetHistoryquote.idGNetSource`, `GTNetLastprice.idGNetSource`,
`Securitycurrency.sIdGNetSource` (`Integer`, `@JsonIgnore` auf `Historyquote` und `Securitycurrency`, die an die
Benutzeroberfläche gesendet werden).

- Eine Zeile des eigenen Konnektors (P5, jedes Konnektor-Laden) schreibt `NULL`, auch wenn sie eine von einem Peer
  gelieferte Pool-Zeile überschreibt.
- `s_id_g_net_source` wird von P1 und P2 gesetzt und in `IntradayThruConnector.finish` auf `NULL` gesetzt, wenn der
  Konnektor einen Kurs geliefert hat. `finish` wird für einzelne und für gebündelte Abrufe durchlaufen; bei einem
  Misserfolg bleibt die Spalte unverändert, weil auch der vorherige Kurs wiederhergestellt wird. Ein berechneter Kurs
  eines abgeleiteten Instruments (`IntradayThruCalculation`) schreibt `NULL`.
- Eine Korrektur durch den Benutzer (`ADD_MODIFIED_USER`) setzt `id_g_net_source` auf `NULL`.

**Zusammenspiel mit dem Archiv.** `HistoryquoteLegacy.copyLiveToLegacy` schliesst zusätzlich zu `6` auch
`create_type = 7` aus (`... AND create_type NOT IN (6, 7)`), und `findLegacyMissingInLive` / `insertLegacyIntoLive`
behandeln eine Live-Zeile mit Erstellungstyp 7 wie einen Lückenfüller: Eine archivierte Konnektor-Zeile überschreibt
sie. `insertLegacyIntoLive` setzt dabei `id_g_net_source` auf `NULL`, und zwar vor der Zuweisung von `create_type`,
weil MariaDB die Zuweisungen von `ON DUPLICATE KEY UPDATE` der Reihe nach auswertet. GTNet-Zeilen lassen sich jederzeit
neu beschaffen; sie zu archivieren liesse einen falschen Wert jedes Neuladen überleben.

### 1.2 Die Eingangsprüfung

Eine neue reine Klasse `grafioschtrader.gtnet.pricecheck.GTNetPriceGate` (kein Repository-Zugriff, vollständig per
Unit-Test prüfbar) beurteilt einen Kurs gegen eine Referenz. Ein Spring-Service `GTNetPriceGateService` im selben
Paket lädt die Referenzen gebündelt, ruft die Prüfung auf, wendet die Batch-Regel an und schreibt (Stufe 2) die
Prüfzeilen. Das Paket `grafioschtrader.gtnet.pricecheck` liegt in `grafioschtrader-server`.

```java
public enum GateOutcome { ACCEPT, SUSPECT, REJECT }

public enum GateReason { NONE, NON_POSITIVE, OHLC_INVALID, TIME_INVALID, UNIT_FACTOR, JUMP, FX_REFERENCE }

public record GateVerdict(GateOutcome outcome, GateReason reason) {}

/** Die Referenz, gegen die ein Kurs beurteilt wird; jede Komponente darf null bzw. false sein. */
public record PriceReference(Double previousClose, LocalDate previousDate, boolean corporateActionBetween,
    Double fxReference) {}

public enum PriceClass { FX_FIAT, FX_CRYPTO, MONEY_MARKET, FIXED_INCOME, INDEX, EQUITY_LIKE, LEVERAGED, UNKNOWN }
```

**Normalisierung der Eingabe.** Datensätze ohne Datum oder Schlusskurs (intraday: ohne Zeitstempel oder letzten Kurs)
werden wie heute vor der Prüfung verworfen und erzeugen nie eine Prüfzeile — ein fehlender Wert darf kein Datum in
einem Fehlerdatensatz erfinden. Die Prüfung läuft nach `Historyquote.resetNonPositiveOhlcvToNull()` (bzw. dem
gleichwertigen Null-zu-NULL-Schritt für Intraday-DTOs), sodass ein Peer, der `0` für ein fehlendes Open/High/Low
sendet, nicht bestraft wird. Alle Vergleiche verwenden die rohen `double`-Werte; vor einer Division wird nichts
gerundet.

#### Regeln

Das Ergebnis eines Kurses ist das stärkste Ergebnis aller Regeln (REJECT > SUSPECT > ACCEPT); der Grund ist der der
ersten Regel, die es erzeugt hat, in der folgenden Reihenfolge.

| Regel | Prüfung | Ergebnis |
|---|---|---|
| R1 `NON_POSITIVE` | `close` / `last` ≤ 0 oder nicht endlich | REJECT |
| R2 `OHLC_INVALID` | mit jedem vorhandenen Wert: `low ≤ high`, `low ≤ close ≤ high`, `low ≤ open ≤ high`, verglichen mit einer relativen Toleranz von 1e-6 | REJECT |
| R3 `TIME_INVALID` | historisch: `date` nach dem aktuellen Datum in der Zeitzone der Börse des Instruments (`BaseHistoryquoteThru` leitet es bereits ab) oder vor `Security.activeFromDate`; Pool-Instrument: nach dem UTC-Datum + 1. Intraday: `timestamp` mehr als 5 Minuten nach `GNetTime` jetzt | REJECT |
| R4 `UNIT_FACTOR` | Referenz verwendbar (siehe unten) und nicht älter als 31 Kalendertage: `ratio = value / previousClose` liegt in [90, 110] oder [1/110, 1/90] | REJECT |
| R5 `JUMP` | Referenz verwendbar und nicht älter als 10 Kalendertage: `j = |ln(ratio)|`; `j ≥ ln(hardFactor)` → REJECT, `j > ln(1 + soft)` → SUSPECT | REJECT / SUSPECT |
| R6 `FX_REFERENCE` | nur `FX_FIAT`, EZB-Kurs vorhanden: `d = |value / fxReference − 1|`; historisch `d > 15 %` → REJECT, `d > 3 %` → SUSPECT; intraday `d > 20 %` → REJECT, `d > 5 %` → SUSPECT | REJECT / SUSPECT |

Die Referenz ist für R4 und R5 **verwendbar**, wenn `previousClose > 0` und `corporateActionBetween` false ist. Der
Sprung wird im Log-Raum gemessen, sodass +25 % und −20 % gleich weit entfernt sind; ein Absturz auf ein Drittel und ein
Anstieg auf das Dreifache haben beide den Abstand `ln 3`.

#### Preisklasse und Schwellen

`PriceClass` wird einmal pro Instrument bestimmt:

| Klasse | Bestimmung | `soft` | `hardFactor` | Verifikationstoleranz (§2.3) |
|---|---|---|---|---|
| `FX_FIAT` | `Currencypair` und nicht `getIsCryptocurrency()` | 5 % | 1.5 | 0.5 % |
| `FX_CRYPTO` | `Currencypair.getIsCryptocurrency()` (prüft beide Währungen, sodass BTC/USD und USD/BTC dieselbe Klasse erhalten) | 30 % | 4 | 3 % |
| `MONEY_MARKET` | `AssetclassType.MONEY_MARKET` | 3 % | 1.2 | 0.5 % |
| `FIXED_INCOME` | `AssetclassType.FIXED_INCOME`, `CONVERTIBLE_BOND` | 15 % | 3 | 1 % |
| `INDEX` | `SpecialInvestmentInstruments.NON_INVESTABLE_INDICES` | 15 % | 3 | 1 % |
| `LEVERAGED` | `SpecialInvestmentInstruments.CFD`, `ISSUER_RISK_PRODUCT` | 60 % | 10 | 3 % |
| `EQUITY_LIKE` | jedes andere Wertpapier | 25 % | 3 | 1.5 % |
| `UNKNOWN` | Pool-Instrument ohne lokales Gegenstück (nur `gt_net_instrument`) | 30 % | 4 | 2 % |

Das spezielle Anlageinstrument hat Vorrang vor der Anlageklasse (ein CFD auf einen Anleihenindex ist `LEVERAGED`).
Die Werte sind Konstanten in `GTNetPriceGate`.

`MONEY_MARKET` und `INDEX` sind die Klassen, in denen zinsartige Reihen vorkommen. Für sie ist eine Ablehnung nach R1
kein Fehler (D7); siehe §2.1.

#### Referenzen

`GTNetPriceGateService` baut die `PriceReference`:

| Kurs | `previousClose` / `previousDate` | `corporateActionBetween` | `fxReference` |
|---|---|---|---|
| Intraday, lokales Instrument (P1, P2) | `Securitycurrency.sLast` / Datum von `getSTimestamp()` | Split oder Spin-off datiert in (previousDate, heute] | EZB-Kurs der letzten 4 Tage |
| Intraday, Pool (P3, P4) | `last` / `timestamp` der bestehenden `gt_net_lastprice`-Zeile | false | EZB-Kurs, wenn der Schlüssel ein Fiat-Paar ist |
| Historischer Batch, lokal (P6, P7, P9) | erster Datensatz: jüngster gespeicherter `historyquote.close` vor dem ersten Datum des Batches; jeder weitere Datensatz: der vorherige **angenommene** Datensatz des Batches | Split oder Spin-off datiert in (previousDate, date] | EZB-Kurs für das Datum des Datensatzes oder der jüngste der 4 Tage davor |
| Historischer Batch, Pool (P7, P8) | jüngster `gt_net_historyquote.close` vor dem ersten Datum, dann die Kette wie oben | false | wie oben, nur Fiat-Paare |

- **Splits und Spin-offs setzen R4 und R5 aus.** Ob eine Referenz vor einem Split schon auf der neuen Basis liegt,
  ist unbekannt (siehe „Die gespeicherte Historie ist split-bereinigt“), daher wird in keiner Richtung ein Faktor
  angewendet. Ein Split ist ein `Securitysplit` aus `SecuritysplitJpaRepository.findByIdSecuritycurrencyOrderBySplitDateAsc`
  mit `previousDate < splitDate ≤ date` — das Intervall ist am oberen Ende geschlossen, sodass auch der Ex-Tag selbst
  erfasst wird; die Prüfung ist ein einfacher Datumsvergleich und verwendet nicht die `calcSplitFator*`-Helfer, deren
  Obergrenze exklusiv ist. Ein Spin-off ist eine Aktion des Instruments als Mutter aus
  `SecurityActionJpaRepository.findSpinOffsOfParent` im selben Intervall. ISIN-Änderung und Fusion
  (`SecurityActionType.ISIN_CHANGE`, `MERGER`) setzen die Regeln nicht aus: Sie führen zu einem anderen Instrument und
  verschieben die Kursbasis innerhalb einer Reihe nicht. In Stufe 2 wird ein solcher historischer
  Datensatz eines lokalen Instruments immer zur Verifikation vorgemerkt.
- **EZB-Kurs**, genau so gewählt wie in `EcbCrossRateConnector.getEodCurrencyHistory`, mit dem Fenster
  [date − 4, date] und dessen jüngster Zeile:
  - Ausgangswährung `EUR` → `EcbExchangeRatesRepository.getRatesByFromToDate(toCurrency, from, to, true)`;
  - Zielwährung `EUR` → `getRatesByFromToDate(fromCurrency, from, to, false)` (das SQL liefert bereits `1 / rate`);
  - sonst → `getCrossCurrencyRateForPeriod(fromCurrency, toCurrency, from, to)`.
  `ecb_exchange_rates` enthält keine `EUR`-Zeile, deshalb würde die Kreuzkurs-Abfrage allein nie ein Euro-Paar finden.
  Fehlende Zeilen lassen `fxReference` null.
- Der jüngste gespeicherte Schlusskurs vor einem Datum braucht eine Repository-Methode, die für einen Batch von
  Instrumenten je Instrument eine Zeile liefert;
  `HistoryquoteJpaRepository.findFirstByIdSecuritycurrencyAndDateLessThanEqualOrderByDateDesc` bedient ein einzelnes
  Instrument und dient als Vorlage.

#### Batch-Regel — den Anfang behalten

Ein historischer Batch (P6–P9) wird nach Datum sortiert und **bis zum ersten abgelehnten Datensatz gespeichert**; der
abgelehnte Datensatz und alles danach werden nicht gespeichert. Ein abgelehnter Datensatz hinterlässt daher nie eine
Lücke hinter angenommenen späteren Daten, und der nächste inkrementelle Lauf fordert dieselben Daten erneut an — von
dem Lieferanten, der zuerst antwortet, oder vom Konnektor (§1.3, P6). Innerhalb des gespeicherten Anfangs wird jeder
Datensatz gegen den vorherigen beurteilt.

#### Behandlung der Ergebnisse beim Eingang

| Ergebnis | Historisch | Intraday |
|---|---|---|
| ACCEPT | gespeichert | übernommen |
| SUSPECT | gespeichert; in Stufe 2 immer zur Verifikation vorgemerkt (§2.2) | übernommen |
| REJECT | nicht gespeichert, ebenso nichts danach im Batch; protokolliert mit WARN samt Peer-Domain, Instrumentschlüssel, Datum, Wert und Grund | nicht übernommen; das Instrument bleibt für diesen Lieferanten ungefüllt, und der nächste Lieferant bzw. der Konnektor wird gefragt |

### 1.3 Anbindung an jeden Schreibpfad

| Pfad | Änderung |
|---|---|
| P1 | `InstrumentExchangeSet.processResponse` erhält den Lieferanten (`GNet`) und leitet jedes DTO durch `GTNetPriceGateService`, bevor `updateSecurityFromDTO` / `updateCurrencypairFromDTO` laufen, die auch `sIdGNetSource` setzen. Ein abgelehntes DTO wird weder übernommen noch als gefüllt markiert. |
| P2 | `LastpriceQueryStrategy.querySecurities` / `queryCurrencypairs` erhalten den anfragenden Peer als zusätzlichen Parameter (`GNet requester`, von `LastpriceExchangeHandler` aus `context.getRemoteGNet()` übergeben). `OpenLastpriceQueryStrategy` aktualisiert ein lokales Instrument aus der Anfrage nur, wenn `isGtNetLastpriceRecv()` true ist und die Prüfung nicht ablehnt, und setzt `sIdGNetSource`. |
| P3 | `PushOpenLastpriceQueryStrategy` legt einen Pool-Eintrag aus einer Anfrage erst nach der Prüfung an (R1–R3, R6 — es gibt noch keine Referenz) und schreibt `idGNetSource = requester`. |
| P4 | `GTNetLastpricePoolService.updateSecurityLastpricesFromDTO` / `updateCurrencypairLastpricesFromDTO` erhalten den pushenden Peer, prüfen jedes DTO gegen die bestehende Pool-Zeile und schreiben `idGNetSource`. |
| P5 | Schreibt `idGNetSource = NULL`. Keine Prüfung — das ist der eigene Konnektor der Instanz. |
| P6 | `ISecuritycurrencyService.acceptPeerHistoryquotes(S, List<Historyquote>)` wird zu `acceptPeerHistoryquotes(S, List<Historyquote>, Integer idGNetSource)` und liefert den angenommenen Anfang zurück. `SecuritycurrencyService` implementiert dort die Prüfung für Wertpapiere und Währungspaare und setzt `createType = GTNET_RECEIVED` und `idGNetSource`; die Überschreibung in `SecurityJpaRepositoryImpl` behält ihren Spin-off-Filter und ruft danach die Basisimplementierung auf. `HistoryquoteExchangeSet.processResponse(response, supplier)` merkt sich den Lieferanten pro empfangenem Instrument (`Map<String, Integer> receivedFrom`), und `HistoryquoteExchangeResult` stellt ihn bereit. Ist der Anfang leer oder kürzer als die Lieferung, speichert `HistoryquoteThruGTNet.saveGTNetFilledData` den Anfang und fügt das Instrument dem Konnektor-Fallback desselben Laufs hinzu, mit einer `SecurityCurrencyMaxHistoryquoteData`-Implementierung (ein kleiner Record), die das letzte gespeicherte Datum trägt, sodass der Konnektor genau nach dem Anfang weitermacht. In `gtNetFallbackForExhaustedConnectors` (kein brauchbarer Konnektor) wartet das Instrument einfach auf den nächsten Lauf. |
| P7 | `HistoryquotePushHandler.storeHistoryquotesForInstrument` speichert in `historyquote` nur für lokale Instrumente mit `isGtNetHistoricalRecv()` — dasselbe Flag, mit dem `OpenHistoryquoteQueryStrategy` seine „want to receive“-Markierung ausgibt. In `gt_net_historyquote` speichert er nur, wenn die eigene HISTORICAL_PRICES-Entität `AC_PUSH_OPEN` ist. Beides über Prüfung und Batch-Regel, mit Erstellungstyp und `idGNetSource` des pushenden Peers. |
| P8 | `PushOpenHistoryquoteQueryStrategy.storeGtNetHistoryquotes` wendet Prüfung und Batch-Regel an und schreibt `idGNetSource = requester` (das Strategie-Interface erhält den Anfragenden wie bei P2). |
| P9 | `GTNetSecurityImportTask` leitet die abgerufenen Kurse vor `saveAll` durch `acceptPeerHistoryquotes(security, quotes, bestPeer.peer.getIdGNet())`. Ein leerer Anfang geht weiter mit `fallbackToConnector`; ein teilweiser Anfang wird vom regulären täglichen Laden fortgesetzt. |
| P10 | Gelöscht: die drei öffentlichen Anfragemethoden, `executeHistoryquoteExchange`, `pushHistoricalDataToInterestedSuppliers`, `pushHistoricalDataToSupplier`, `storeReceivedHistoryquotes` mit seinen Batch-Helfern und seinem `storeHistoryquotesForInstrument`, sowie jeder danach unreferenzierte private Helfer. `queryLocalSecurityHistoryquote`, `queryLocalCurrencypairHistoryquote` und `sendPushToSupplier` bleiben — S4 benutzt sie. Bei der Umsetzung bestätigen, dass kein Aufrufer hinzugekommen ist. |

### 1.4 Nur eigene Daten von einer AC_OPEN-Instanz

D8 wird auf den Lesepfaden durchgesetzt:

| Pfad | Änderung |
|---|---|
| S1 | `OpenLastpriceQueryStrategy` liefert einen lokalen Kurs nur, wenn `sIdGNetSource` `NULL` ist. |
| S2 | `PushOpenServerContext.getPricesToPushForServer` überspringt Instrumente, deren `sIdGNetSource` nicht `NULL` ist. |
| S3 | `OpenHistoryquoteQueryStrategy` entfernt Zeilen mit `createType == GTNET_RECEIVED` aus der ausgelieferten Liste; die „want to receive“-Logik bleibt unverändert. |
| S4 | `queryLocalSecurityHistoryquote` / `queryLocalCurrencypairHistoryquote` entfernen Zeilen mit `createType == GTNET_RECEIVED`. |
| S5 | `HistoryquoteCoverageHandler.queryOpenCoverage` zählt nur Zeilen mit einem anderen Erstellungstyp als `GTNET_RECEIVED`, über eine eigene Variante von `findCoverageBySecuritycurrencyIds`. Sonst wählt P9 einen Peer mit langer, aber bezogener Historie, erhält von ihm nichts und übergeht den Peer, der die Daten selbst lädt. `queryPushOpenCoverage` bleibt unverändert. |

Die Angaben zur Historie im Konfigurationsabgleich (`GTNetExchangeSyncService.populateSettingsFromSecuritycurrency`)
und in der Wertpapiersuche (`SecurityLookupHandler`) bleiben unverändert. Sie sind Anzeige und Gewichtung; ein
Lieferant, der wenig liefert, fällt über seine Erfolgsquote zurück.

Ein AC_PUSH_OPEN-Hub liefert seinen Pool und seine lokalen Zeilen unverändert weiter aus — Weiterleiten ist sein
Zweck; Stufe 3 macht es sichtbar.

### 1.5 Migration (Stufe 1)

V0.41.0 ist veröffentlicht, deshalb gehört die Migration in das Skript des nächsten Releases (`V0_41_1__…`, Testkopie
`V32__…`). Besteht dieses Skript wegen einer anderen Änderung schon und ist es unveröffentlicht, wird es ergänzt:

```sql
ALTER TABLE historyquote ADD COLUMN IF NOT EXISTS id_g_net_source INT NULL;
ALTER TABLE gt_net_historyquote ADD COLUMN IF NOT EXISTS id_g_net_source INT NULL;
ALTER TABLE gt_net_lastprice ADD COLUMN IF NOT EXISTS id_g_net_source INT NULL;
ALTER TABLE securitycurrency ADD COLUMN IF NOT EXISTS s_id_g_net_source INT NULL;
ALTER TABLE historyquote_quality ADD COLUMN IF NOT EXISTS gtnetReceived INT NULL;
-- dazu CREATE OR REPLACE PROCEDURE deleteUpdateHistoryQuality mit dem neuen Zähler
```

Bestehende Zeilen behalten `create_type` und erhalten `NULL` als Lieferant; vor dem Release empfangene Zeilen lassen
sich nicht von Konnektor-Zeilen unterscheiden und sind nicht pro Peer bereinigbar. `gt_ddl.sql` wird vom
Release-Job neu erzeugt.

### 1.6 Tests (Stufe 1)

- `GTNetPriceGateTest` (reiner Unit-Test, echte Zahlen):
  - ein GBp-Schlusskurs (12 450) nach einer GBP-Historie (124.50) → `UNIT_FACTOR`;
  - ein 10:1-Split am Datum des Datensatzes, einmal mit roher Referenz (1 000 → 100) und einmal mit bereits
    bereinigter Referenz (100 → 100) → R4/R5 ausgesetzt, beide angenommen; ein Split **nach** dem Datensatz → keine
    Wirkung;
  - eine Aktie bei −70 % (`REJECT`, ln(1/0.3) > ln 3) und bei −60 % (`SUSPECT`);
  - EUR/CHF und CHF/EUR bei einem EZB-Kurs von 0.95 CHF je EUR, sowie ein Paar ohne EUR: 4 % daneben → `SUSPECT`,
    20 % daneben → `REJECT`;
  - BTC/USD und USD/BTC werden zu `FX_CRYPTO`;
  - `low > high` → `OHLC_INVALID`; ein Zeitstempel 10 Minuten in der Zukunft → `TIME_INVALID`; ein Referenzkurs von
    `0` → R4/R5 nicht angewendet;
  - ein Batch Montag–Mittwoch mit abgelehntem Dienstag → nur Montag gespeichert.
- Integrationstest gegen die Testdatenbank über die echten Einstiegspunkte (Push-Handler, Exchange-Handler,
  Import-Task), jeweils mit einer gültigen und einer unvollständigen Lieferung: Ein Push für ein lokales Wertpapier ohne
  `gtNetHistoricalRecv` speichert nichts; mit dem Flag tragen die gespeicherten Zeilen `create_type = 7` und die Id des
  Pushenden; `copyLiveToLegacy` archiviert sie nicht; eine AC_OPEN-Antwort enthält sie nicht, und die Abdeckungsantwort
  zählt sie nicht.
- Integrationstest des Konfigurationsimports: Eine Datei, in der zwei Peers ihre Ids getauscht haben und ein dritter
  fehlt, lässt die Kurse der beiden bei der richtigen Domain und setzt die Quelle des dritten auf `NULL`.

---

## Stufe 2 — Verifikation, Reparatur, Sperre und Bereinigung

### 2.1 Prüfprotokoll

Tabelle `gt_net_price_check` (Entity `GTNetPriceCheck` in `grafioschtrader-common`):

```sql
CREATE TABLE IF NOT EXISTS gt_net_price_check (
  id_gt_net_price_check INT NOT NULL AUTO_INCREMENT,
  id_g_net_source INT NOT NULL,
  id_securitycurrency INT NULL,
  id_gt_net_instrument INT NULL,
  price_kind TINYINT NOT NULL,
  price_date DATE NOT NULL,
  price_time DATETIME NULL,
  delivered_value DOUBLE NOT NULL,
  reference_value DOUBLE NULL,
  reference_source TINYINT NULL,
  gate_reason TINYINT NULL,
  check_state TINYINT NOT NULL,
  created_time DATETIME NOT NULL,
  checked_time DATETIME NULL,
  PRIMARY KEY (id_gt_net_price_check),
  UNIQUE KEY UK_GtNetPriceCheck_Local (id_g_net_source, id_securitycurrency, price_kind, price_date),
  UNIQUE KEY UK_GtNetPriceCheck_Pool (id_g_net_source, id_gt_net_instrument, price_kind, price_date),
  KEY IX_GtNetPriceCheck_State (check_state),
  KEY IX_GtNetPriceCheck_SourceCreated (id_g_net_source, created_time),
  CONSTRAINT FK_GtNetPriceCheck_GNet FOREIGN KEY (id_g_net_source) REFERENCES g_net (id_g_net) ON DELETE CASCADE,
  CONSTRAINT FK_GtNetPriceCheck_Securitycurrency FOREIGN KEY (id_securitycurrency)
    REFERENCES securitycurrency (id_securitycurrency) ON DELETE CASCADE,
  CONSTRAINT FK_GtNetPriceCheck_GtNetInstrument FOREIGN KEY (id_gt_net_instrument)
    REFERENCES gt_net_instrument (id_gt_net_instrument) ON DELETE CASCADE
);
```

- Genau eine der Spalten `id_securitycurrency` (lokales Instrument) und `id_gt_net_instrument` (Pool-Instrument) ist
  gesetzt. Jeder Unique Key erzwingt daher eine Zeile pro Quelle, Instrument, Kursart und Datum für seine Art von
  Instrument; das `NULL` in der anderen Spalte hält den jeweils anderen Schlüssel heraus. Zeilen werden mit
  `INSERT IGNORE` (Named Query) geschrieben, sodass eine erneute Zustellung oder zwei gleichzeitige Eingänge eine
  einzige Zeile ergeben.
- `created_time` ist der **Empfangszeitpunkt** der Lieferung; die Fehlerzählung (§2.5) stützt sich darauf.
- `price_time` ist für `LAST`-Zeilen gesetzt (Zeitstempel des gelieferten Kurses; eine Zeile pro Quelle, Instrument
  und Tag — spätere Ereignisse desselben Tages werden ignoriert).
- `delivered_value` ist der Schluss- bzw. letzte Kurs wie geliefert. Nur dieser Wert wird aufbewahrt: Eine Reparatur
  schreibt immer den vollständigen Datensatz der bestätigenden Quelle (§2.4), nie eine rekonstruierte Lieferung.

Enums (byte-basiert, Getter/Setter mit dem Enum-Typ gemäss `backend/CLAUDE.md`):

- `PriceKind`: `HISTORICAL(0)`, `LAST(1)`.
- `ReferenceSource`: `CONNECTOR(0)`, `PEERS(1)`, `GATE(2)`.
- `PriceCheckState`: `PENDING(0)` gespeicherte Zeile, wartet auf Verifikation, `REJECTED(1)` abgelehnt, wartet auf
  eine vertrauenswürdige Quelle, `MATCH(2)`, `DEVIATION(3)`, `BASIS_MISMATCH(4)`, `INCONCLUSIVE(5)`,
  `FAULT_DIRECT(6)`.
- `gate_reason` speichert `GateReason`.

Ein **Fehler** ist eine Zeile im Zustand `DEVIATION` oder `FAULT_DIRECT`. Beim Eingang wird gemäss D7 geschrieben:

| Prüfergebnis | Historisch, lokales Instrument | Pool-Instrument, intraday |
|---|---|---|
| `OHLC_INVALID`, `TIME_INVALID` | `FAULT_DIRECT` | `FAULT_DIRECT` |
| `NON_POSITIVE` | `FAULT_DIRECT`; `INCONCLUSIVE` für `MONEY_MARKET` / `INDEX` | `FAULT_DIRECT`; `INCONCLUSIVE` für diese Klassen und für `UNKNOWN` |
| `UNIT_FACTOR`, `JUMP`, `FX_REFERENCE` | `REJECTED` | `INCONCLUSIVE` |

Direkt in einem Endzustand geschriebene Zeilen (`FAULT_DIRECT`, `INCONCLUSIVE`) erhalten
`checked_time = created_time`.

### 2.2 Was vorgemerkt wird

Beim Eingang lokaler historischer Daten (P6, P7, P9) schreibt der Prüf-Service neben den Ablehnungen aus §2.1:

- jeden SUSPECT-Datensatz und jeden Datensatz, dessen R4/R5 durch einen Split oder Spin-off ausgesetzt wurden →
  `PENDING`;
- eine **geschichtete Stichprobe** der angenommenen Datensätze: mit `p = gt.gtnet.check.sample.percent / 100` und `n`
  angenommenen Datensätzen ist `k = floor(p × n)`, plus einer mehr mit Wahrscheinlichkeit `p × n − floor(p × n)`,
  höchstens 10. Die angenommenen Datensätze werden nach Datum in `k` aufeinanderfolgende, gleich grosse Abschnitte
  geteilt, und pro Abschnitt wird ein Datensatz gleichverteilt gewählt (`ThreadLocalRandom`) → `PENDING`. Eine tägliche
  Lieferung mit einem Datensatz wird mit Wahrscheinlichkeit `p` geprüft; ein Import über zehn Jahre erhält zehn über
  den ganzen Zeitraum verteilte Datensätze.

Angenommene Pool-Zeilen (P3, P4, P8) werden nicht vorgemerkt: Ein Hub hat für ein fremdes Instrument keine Referenz.
Sie werden durch die Verifikation der Bezüger und in Stufe 3 durch die Fehlermeldung abgedeckt.

Das Schreiben einer Prüfzeile im Zustand `PENDING`, `REJECTED` oder `FAULT_DIRECT` plant den Task
`GTNET_PRICE_VERIFICATION` 60 Minuten im Voraus ein, sofern nicht bereits einer wartet — das Bündelungsmuster von
`HoldDailyTotalMarker`. Ein direkter Fehler erreicht die Zählung somit ohne jede Verifikation. Es kommt keine
Cron-Eigenschaft hinzu, sodass die von `gtcronrandom.sh` geschützte EOD-Kette unberührt bleibt.

### 2.3 Verifikations-Task

`TaskTypeExtended.GTNET_PRICE_VERIFICATION((byte) 62)` mit seinem Frontend-Spiegel in
`frontend/src/app/shared/types/task.type.extended.ts` und dem NLS-Schlüssel in beiden Applikations-Bundles; Ausführer
`grafioschtrader.task.exec.GTNetPriceVerificationTask`. Die Werte bis 60 sind belegt, und
`Instrument_Defect_Cause_Specification.md` sieht 61 vor; ab 70 beginnt der Bereich der inoffiziellen Tasks. Beim Umsetzen
gelten die nächsten freien Werte unter 70.

Pro Lauf:

1. Höchstens 500 Zeilen im Zustand `PENDING` oder `REJECTED` laden, älteste zuerst, nach Instrument gruppiert. Zeilen,
   die länger als 7 Tage offen sind, werden `INCONCLUSIVE`. Bleiben nach den 500 weitere offene Zeilen, plant sich der
   Task 5 Minuten im Voraus erneut ein.
2. **Konnektor-Referenz** — wenn das Instrument `idConnectorHistory` hat und
   `retryHistoryLoad < gt.history.retry` gilt: ein Konnektor-Aufruf pro Instrument über
   [frühestes Zeilendatum − 30 Tage, spätestes Zeilendatum], über denselben Einstieg wie jedes Konnektor-Laden
   (`SecurityJpaRepositoryImpl.getHistoryQuote`, das `SpinOffProviderAdjustment.revert` anwendet; für Währungspaare
   `CurrencypairJpaRepositoryImpl.getHistoryQuote`). Dieser Aufruf speichert nichts. Der Datensatz des Konnektors am
   Zeilendatum ist die Referenz `c`.
3. **Peer-Referenz** — andernfalls: das Zeilendatum bei höchstens drei anderen Lieferanten anfragen, über eine neue
   Methode `GTNetHistoryquoteService.fetchClosesFromPeers(S instrument, LocalDate date, Set<Integer> excludedIds,
   int maxPeers)`, die den Anfrageaufbau von `requestHistoryquotesFromBaseThru` wiederverwendet, aber nichts speichert.
   Ausgeschlossen sind die Quelle der Zeile und gesperrte Peers. Höchstens **einer** der angefragten Lieferanten darf
   ein AC_PUSH_OPEN-Hub sein, weil ein Hub genau den zu prüfenden Wert weitergeleitet haben könnte; ein
   AC_OPEN-Lieferant antwortet nur mit Daten seines eigenen Konnektors (D8).
4. Mit der Verifikationstoleranz `tol` des Instruments (§1.2) einordnen:

| Referenz | Bedingung | Zustand |
|---|---|---|
| Konnektor | `|v / c − 1| ≤ tol` | `MATCH` |
| Konnektor | andernfalls, und der **Basistest** ist erfüllt | `BASIS_MISMATCH` |
| Konnektor | andernfalls | `DEVIATION` |
| Peers | zwei Peer-Werte innerhalb `tol` von `v` | `MATCH` |
| Peers | zwei Peer-Werte innerhalb `tol` zueinander und beide ausserhalb `tol` von `v` | `DEVIATION` |
| Peers | alles andere (weniger als zwei Antworten, Peers uneinig) | `INCONCLUSIVE` |

**Basistest.** Im Konnektor-Fenster gibt es mindestens **5** gemeinsame Handelstage zwischen den Konnektor-Datensätzen
und den gespeicherten `GTNET_RECEIVED`-Zeilen derselben Quelle; alle Verhältnisse `v_i / c_i` liegen innerhalb `tol`
um ihren Median `k`; `|k − 1| > tol`; und `k` oder `1 / k` entspricht innerhalb `tol` dem Faktor
`Securitysplit.calcSplitFatorForFromDate(splits, earliestCommonDate)` der für das Instrument erfassten Splits — die
Differenz erklärt sich durch einen Split, den die Quelle nicht angewendet hat. Alles andere, auch ein konstanter
Faktor 100, ist eine `DEVIATION` der einzelnen Zeile.

### 2.4 Reparatur

Eine Reparatur schreibt den **vollständigen Datensatz der bestätigenden Quelle** und nie mehr als die bestätigten
Daten.

| Zustand | Zeile war | Aktion |
|---|---|---|
| `MATCH` | `PENDING` | keine |
| `MATCH` | `REJECTED` | den bestätigenden Datensatz einfügen, falls das Datum noch fehlt: den Konnektor-Datensatz (`CONNECTOR_CREATED`, Quelle `NULL`) oder den Datensatz des ersten übereinstimmenden Peers (`GTNET_RECEIVED`, dessen Id) |
| `DEVIATION` | `PENDING` | die gespeicherte Zeile durch den Referenz-Datensatz ersetzen (Konnektor: `CONNECTOR_CREATED`, Quelle `NULL`; Peers: `GTNET_RECEIVED`, Id des ersten übereinstimmenden Peers) |
| `DEVIATION` | `REJECTED` | den Referenz-Datensatz einfügen, falls das Datum noch fehlt |
| `BASIS_MISMATCH` | beides | die `GTNET_RECEIVED`-Zeilen der Quelle für das Instrument, die vor dem jüngsten erfassten Split liegen, in derselben Transaktion durch die Konnektor-Datensätze dieser Daten ersetzen; kein Fehler |
| `INCONCLUSIVE` | beides | keine |

Bedingungen, die die Reparatur gegen spätere Bearbeitungen und wiederholte Läufe absichern:

- **Compare-and-Set.** Eine Ersetzung ist ein einziges `UPDATE historyquote ... WHERE id_securitycurrency = ? AND
  date = ? AND create_type = 7 AND id_g_net_source = ? AND close = ?` (der gelieferte Wert). Hat ein Benutzer den Tag
  zwischenzeitlich korrigiert (`ADD_MODIFIED_USER`) oder eine andere Quelle ihn ersetzt, passt keine Zeile, und nichts
  wird geändert.
- **Einfügen in eine Lücke** verwendet `INSERT IGNORE` gegen den Unique Key `IHistoryQuote_id_Date`.
- Die Zustandsänderung der Prüfzeile (`... WHERE check_state IN (0, 1)`) und die Datenänderung laufen in einer
  Transaktion, sodass ein zweiter Lauf desselben Tasks nichts mehr zu tun findet.
- Eine Ersetzung nimmt nie Daten von der eigenen Quelle der Zeile.

Jedes geänderte Datum markiert abgeleitete Werte als veraltet (§2.6, Schritt 5).

### 2.5 Fehlerzählung und Sperre

Nach dem Einordnen zählt der Task pro Quelle die **verschiedenen Instrumente** mit einem Fehler, dessen `created_time`
(Empfangszeitpunkt) innerhalb der letzten 30 Tage und nach der letzten Aufhebung der Quelle liegt. Erreicht die Zahl
`gt.gtnet.fault.suspend.count`, wird die Quelle gesperrt.

Tabelle `gt_net_peer_suspension` (Entity `GTNetPeerSuspension` in `grafioschtrader-common`):

```sql
CREATE TABLE IF NOT EXISTS gt_net_peer_suspension (
  id_g_net INT NOT NULL,
  suspended_time DATETIME NOT NULL,
  fault_count INT NOT NULL,
  first_fault_date DATE NOT NULL,
  lifted_time DATETIME NULL,
  PRIMARY KEY (id_g_net),
  CONSTRAINT FK_GtNetPeerSuspension_GNet FOREIGN KEY (id_g_net) REFERENCES g_net (id_g_net) ON DELETE CASCADE
);
```

- Ein Peer ist **gesperrt**, solange seine Zeile mit `lifted_time IS NULL` existiert.
- **Aufheben** setzt `lifted_time = NOW()`. Die Zählung berücksichtigt danach nur Fehler mit
  `created_time > lifted_time`, sodass vor der Aufhebung empfangene Lieferungen — auch solche, deren Prüfung in diesem
  Moment noch läuft — den Peer nie erneut sperren; eine tatsächlich neue falsche Lieferung tut es.
- Eine neue Sperre eines aufgehobenen Peers aktualisiert die Zeile (`suspended_time`, `fault_count`,
  `first_fault_date`, `lifted_time = NULL`).

Wirkungen einer Sperre, alle im Applikations-Layer (die Library-Tabelle `g_net_config_entity` und ihre
Lieferanten-Abfragen bleiben unverändert):

- `BaseGTNetExchangeService` erhält `excludeSuspended(List<GNet>)`, angewendet überall dort, wo heute
  `excludeOwnEntry` in `GTNetLastpriceService` und `GTNetHistoryquoteService` angewendet wird, sowie in
  `GTNetHistoricalImportService.getEligiblePeers`.
- `LastpricePushHandler` und `HistoryquotePushHandler` quittieren einen Push eines gesperrten Peers mit einer
  angenommenen Anzahl von 0 und speichern nichts.
- `LastpriceExchangeHandler` und `HistoryquoteExchangeHandler` ignorieren in der Anfrage eines gesperrten Peers
  mitgeschickte Kurse (P2, P3, P8) und beantworten sie trotzdem — das Ausliefern von Daten an den Peer bleibt
  unberührt.
- Die Sperre plant `GTNET_PEER_DATA_PURGE` für den Peer ein (§2.6) und sendet die Admin-Mail (§2.7).

### 2.6 Bereinigung und Nachladen

`TaskTypeExtended.GTNET_PEER_DATA_PURGE((byte) 63)`, Entity-Id = `id_g_net`, Ausführer
`grafioschtrader.task.exec.GTNetPeerDataPurgeTask`. Wird von einer Sperre eingeplant; ein Administrator kann ihn auch
im bestehenden Task-Formular anlegen (die Entity-Id-Optionen listen die GTNet-Peers auf, task-bezogen wie die übrigen
Anbieter).

Der Task ist **ohne Buchführung wiederanlauffähig**: Jeder Schritt ist entweder ein einfaches Löschen oder arbeitet
Instrument für Instrument und ändert ein Instrument in einer einzigen Transaktion erst, wenn dessen Ersatzdaten
vorliegen. Ein Abbruch lässt jedes Instrument entweder unberührt oder fertig zurück; ein erneuter Lauf fährt mit den
Instrumenten fort, die noch Zeilen des Peers enthalten.

1. `DELETE FROM gt_net_lastprice WHERE id_g_net_source = ?1`.
2. `DELETE FROM gt_net_historyquote WHERE id_g_net_source = ?1`.
3. Die lokalen Instrumente mit Zeilen des Peers ermitteln: `SELECT DISTINCT id_securitycurrency FROM historyquote
   WHERE create_type = 7 AND id_g_net_source = ?1` (Named Query; ein Durchlauf über `historyquote`).
4. Pro Instrument:
   1. die genauen Daten der Zeilen des Peers lesen;
   2. Ersatz für genau diese Daten über eine neue Methode `HistoryquoteThruConnector.fetchReplacements(S instrument,
      Set<LocalDate> dates)` beschaffen: den Konnektor, wenn brauchbar (ein Aufruf über [min, max], derselbe Einstieg
      wie in §2.3 Schritt 2, nur die gewünschten Daten behalten), sonst die anderen, nicht gesperrten Lieferanten über
      `GTNetHistoryquoteService` mit einem expliziten Datumsbereich, durch die Prüfung, nur die gewünschten Daten
      behalten; der bereinigte Peer wird nie gefragt;
   3. in einer Transaktion: die Zeilen des Peers für das Instrument löschen, den Ersatz mit `INSERT IGNORE` einfügen
      und abgeleitete Werte als veraltet markieren (Schritt 5).
   Bewusst wird nicht `rebuildSecurityCurrencypairHisotry` verwendet, dessen Archivschritt die verbleibenden Zeilen
   nach `historyquote_legacy` verschieben und wieder zurückholen würde.
5. **Abgeleitete Werte.** Für ein Wertpapier `HoldDailyTotalMarker.markDirty(idTenant, earliestChangedDate)` für jeden
   unterschiedlichen Mandanten in `hold_securityaccount_security` dieses Wertpapiers. Für ein Währungspaar `markDirty`
   für jeden Hauptmandanten, dazu die Fremdwährungsbestände: Wurden Zeilen ersetzt, wird
   `REBUILD_HOLDING_CASHACCOUNT_DEPOSIT_OUT_DATED_CURRENCY_PAIR_PRICE` eingeplant, der sie über `create_modify_time`
   findet; wurde ein Datum ersatzlos gelöscht, kann die Abfrage dieses Tasks
   (`Currencypair.getHoldCashaccountOutDatetedCurrencypairs`, Inner Join auf `historyquote`) die entfernte Zeile nicht
   sehen, daher wird stattdessen `REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT` für alle Mandanten eingeplant. Dieselbe Regel
   gilt für die Reparaturen aus §2.4.
6. Die Zusammenfassungs-Mail senden (§2.7).

Daten, die weder der Konnektor noch ein anderer Peer ersetzen kann, bleiben leer und werden in der Mail mit ihren
genauen Handelstagen aufgeführt; die Historienqualitäts-Ansicht von GT zeigt sie als Lücken.

### 2.7 Admin-Mail

Über `SendMailInternalExternalService.sendMailToMainAdminInternalOrExternal(BaseConstants.SYSTEM_ID_USER, ...)`, nach
dem Muster von `HoldTableConsistencyCheckTask`, mit NLS-Schlüsseln in beiden Applikations-Bundles:

- `gt.gtnet.peer.suspended` — Betreff; Inhalt: Peer-Domain, Anzahl fehlerhafter Instrumente, bis zu 20 Fehlerzeilen
  (Instrument, Datum, gelieferter Wert, Referenzwert, Referenzquelle).
- `gt.gtnet.peer.purged` — Betreff; Inhalt: gelöschte Zeilen pro Tabelle, nachgeladene Instrumente, Daten ohne Ersatz
  pro Instrument.

### 2.8 Admin-Ansicht

REST-Ressource `GTNetPriceCheckResource` (`/api/gtnetpricecheck`, nur `ROLE_ADMIN`):

| Methode | Pfad | Liefert |
|---|---|---|
| GET | `/` | Prüfzeilen der letzten 30 Tage ausser `MATCH`, mit Peer-Domain und Instrumentname |
| GET | `/suspension` | alle Sperrzeilen mit Peer-Domain, aktive zuerst |
| PUT | `/suspension/{idGNet}/lift` | hebt eine aktive Sperre auf |

Frontend: ein Reiter „Kursprüfungen“ in `gtnet-exchange-tabmenu.component.ts` mit einer Eltern-Komponente, die zwei
Kind-Tabellen (`TableConfigBase`) enthält: Prüfzeilen (Filter auf Zustand, standardmässig ohne `MATCH`) und Sperren
mit einem Kontextmenü-Eintrag „Sperre aufheben“ (`[contextMenuAppendTo]="'body'"`). Werte werden über `ColumnConfig` /
`DataType` formatiert, Enum-Spalten über die Backend-NLS-Schlüssel der Enum-Konstanten.

### 2.9 Konfiguration und Aufbewahrung

Globale Parameter (Applikations-Layer, Präfix `gt.`, Konstanten und Standardwerte in `GlobalParamKeyDefault`,
Zugriffsmethoden in `GlobalparametersService`, NLS-Beschreibungen in beiden Applikations-Bundles):

| Schlüssel | Typ | Standard | `input_rule` |
|---|---|---|---|
| `gt.gtnet.check.sample.percent` | int | 5 | `min:0,max:100` |
| `gt.gtnet.fault.suspend.count` | int | 3 | `min:1,max:50` |

Beide Namen bleiben innerhalb von `globalparameters.property_name VARCHAR(45)`.

Am Ende jedes Laufs löscht der Verifikations-Task Prüfzeilen in einem Endzustand, deren `created_time` älter als
90 Tage ist.

### 2.10 Migration, Export und Limits (Stufe 2)

- Die beiden `CREATE TABLE IF NOT EXISTS`-Anweisungen und die beiden `globalparameters`-Zeilen (Muster
  `DELETE ...; INSERT ...`) gehören in das Flyway-Skript des Releases.
- Beide Tabellen sind instanzlokale Betriebsdaten, keine Benutzerdaten: Sie kommen mit dieser Begründung in
  `ExportDefinitionCoverageTest.OMITTED_TABLES`.
- Keine der Tabellen hat einen Schreibpfad für Benutzer (`gt_net_price_check` wird nur vom System geschrieben,
  `gt_net_peer_suspension` nur von einem Administrator geändert), daher ist kein `entity_limit`-Schlüssel nötig. Die
  Checkliste des Skills `new-entity` zur Bestätigung durchgehen.
- Beide Tabellen kommen in `GTNetExportTablesGT.DELETE_ONLY_TABLES`: Der Export der GTNet-Konfiguration enthält sie nicht,
  und ein Import leert sie, weil ihre Zeilen an den Ids der ersetzten Peers hängen. Ein Import hebt damit jede Sperre
  auf. Die Tabelle aus §3.4 wird gleich behandelt.

### 2.11 Tests (Stufe 2)

- Unit-Test der Einordnung aus §2.3 mit aufgezeichneten Reihen: ein übereinstimmender Schlusskurs; ein
  1:10-Basisversatz über sieben gemeinsame Tage mit erfasstem 10:1-Split (`BASIS_MISMATCH`); derselbe Versatz ohne
  erfassten Split, ein konstanter Faktor 100 und ein einziger gemeinsamer Tag (alle `DEVIATION`); zwei uneinige Peers
  und eine einzelne Peer-Antwort (`INCONCLUSIVE`).
- Integrationstests gegen die Testdatenbank:
  - drei direkte Fehler auf drei Instrumenten eines Peers, ohne jede `PENDING`-Zeile, erzeugen die Sperre und planen
    den Bereinigungs-Task ein;
  - 501 offene Zeilen: Der Task verarbeitet 500 und plant sich erneut ein;
  - die Bereinigung löscht nur die `GTNET_RECEIVED`-Zeilen dieses Peers, lässt Konnektor-Zeilen derselben Daten
    unberührt, und nach einem Abbruch direkt nach der Transaktion eines Instruments beendet ein erneuter Lauf den Rest
    und meldet die nicht ersetzten Daten;
  - eine Benutzerkorrektur des Tages zwischen Konnektor-Aufruf und Reparatur bleibt erhalten; ein zweiter Lauf des
    Tasks ändert nichts mehr;
  - eine Aufhebung, während die Prüfung einer früheren Lieferung noch offen ist, sperrt den Peer nicht erneut; eine
    neue fehlerhafte Lieferung nach der Aufhebung tut es;
  - der Push eines gesperrten Peers speichert nichts.

---

## Stufe 3 — Sichtbare Weiterleitung und Fehlermeldungen

Mit D8 leiten nur noch AC_PUSH_OPEN-Hubs empfangene Kurse weiter. Stufe 3 macht das für ihre Bezüger sichtbar und
lässt Bezüger dem Lieferanten mitteilen, welche seiner Zeilen falsch waren.

### 3.1 Das Flag `relayed`

- `InstrumentPriceDTO` erhält `Boolean relayed`; `HistoryquoteRecordDTO` erhält `Boolean relayed` (pro Datensatz,
  weil eine Antwort eigene und weitergeleitete Tage mischt). Ab dieser Stufe wird das Feld immer als `true` oder
  `false` serialisiert; `null` beim Empfang bedeutet, dass der Lieferant älter als das Feld ist. Ältere Peers
  ignorieren die unbekannte Eigenschaft — Jackson 3 scheitert standardmässig nicht an unbekannten Eigenschaften; die
  Zwei-Peer-Suite bestätigt das.
- Ein Hub setzt `relayed = true`, wenn der ausgelieferte Wert einen Lieferanten hat: eine Pool-Zeile mit
  `id_g_net_source` ungleich null oder eine lokale `historyquote`-Zeile mit `create_type = 7`.
- `gt_net_price_check` erhält `relayed TINYINT(1) NOT NULL DEFAULT 0`; der Bezüger übernimmt das Flag der Lieferung in
  seine Prüfzeilen (`null` zählt als `false`).
- `fetchClosesFromPeers` (§2.3) ignoriert Datensätze mit `relayed = true`. Die Grenze von einem AC_PUSH_OPEN-Lieferanten
  pro Vergleich bleibt nur für Lieferanten bestehen, die `null` senden.

### 3.2 Getrennte Zählung für weitergeleitete Fehler

Fehler auf weitergeleiteten Daten zählen in einer eigenen Zählung mit der Schwelle
`3 × gt.gtnet.fault.suspend.count`. Ein Peer wird gesperrt, wenn eine der beiden Zählungen ihre Schwelle erreicht. Ein
Hub mit ehrlichen Quellen arbeitet weiter, während er seinen Pool anhand der unten beschriebenen Meldungen bereinigt;
ein Peer, der seine eigenen falschen Werte als weitergeleitet markiert, gewinnt nur eine höhere Schwelle, keine
Immunität.

### 3.3 Kurs-Fehlermeldung

Neuer Message-Code `GTNetMessageCodeType.GT_NET_PRICE_FAULT_NOTICE_SEL_C((byte) 65)`, eine Einweg-Nachricht, die mit
`GNetCoreMessageCode.GT_NET_ACK_S` beantwortet wird: Der Handler gibt `HandlerResult.NoResponseNeeded` zurück. Der Code
wird in `GTProtocolDescriptors.all()` als `request(...).transientSend().responses(GNetCoreMessageCode.GT_NET_ACK_S)`
registriert, weil der Absender keine `g_net_message`-Zeile führt, und beim Start von `GNetProtocolStartupValidator`
geprüft. Der Absender baut den Umschlag mit `MessageEnvelope.forExchange`; Zeitstempel kommen aus `GNetTime.now()`. Die
Beschriftung des Codes steht in beiden Applikations-Bundles, die Aufbewahrung der empfangenen Nachricht in
`GTNetMessageRetentionConfig`. Die Meldung wird wie jede Anfrage dem täglichen Anfragelimit des Absenders angerechnet
(`GNetRequestBudgetService`).

Payload `PriceFaultNoticeMsg` (`grafioschtrader-common`, `gtnet.model.msg`), höchstens `MAX_ENTRIES = 200` Einträge. Die
Enums reisen als `String`, weil Jackson sonst die ganze Meldung eines neueren Peers mit einem unbekannten Wert abweist;
der Empfänger verwirft nur den Eintrag, dessen Wert er nicht kennt:

```java
public class PriceFaultNoticeMsg {
  public static final int MAX_ENTRIES = 200;
  public List<PriceFaultEntry> entries;
}

public class PriceFaultEntry {
  public String isin;               // Wertpapier; null für ein Währungspaar
  public String currency;           // Währung des Wertpapiers oder Ausgangswährung
  public String toCurrency;         // nur Währungspaar
  public String priceKind;          // PriceKind
  public LocalDate date;            // HISTORICAL; @JsonFormat(STANDARD_DATE_FORMAT)
  public LocalDateTime timestamp;   // LAST; GNetTime UTC
  public double deliveredValue;
  public Double referenceValue;     // null bei einem direkten Fehler
  public String referenceSource;    // ReferenceSource
  public String gateReason;         // GateReason, gesetzt bei einem direkten Fehler
}
```

Der Verifikations-Task sendet einmal pro Lauf und pro Peer eine Meldung mit allen neuen `DEVIATION`- und
`FAULT_DIRECT`-Zeilen dieses Peers — weitergeleitet oder nicht, damit auch ein Peer mit defektem Konnektor davon
erfährt.

### 3.4 Behandlung einer empfangenen Meldung

Tabelle `gt_net_price_fault_notice` (Entity `GTNetPriceFaultNotice`, instanzlokal, wie die Tabellen der Stufe 2 vom
Benutzerexport ausgenommen):

```sql
CREATE TABLE IF NOT EXISTS gt_net_price_fault_notice (
  id_gt_net_price_fault_notice INT NOT NULL AUTO_INCREMENT,
  id_g_net_reporter INT NOT NULL,
  id_g_net_source INT NULL,
  id_securitycurrency INT NULL,
  id_gt_net_instrument INT NULL,
  price_kind TINYINT NOT NULL,
  price_date DATE NOT NULL,
  price_time DATETIME NULL,
  delivered_value DOUBLE NOT NULL,
  received_time DATETIME NOT NULL,
  PRIMARY KEY (id_gt_net_price_fault_notice),
  UNIQUE KEY UK_GtNetPriceFaultNotice_Local (id_g_net_reporter, id_securitycurrency, price_kind, price_date,
    delivered_value),
  UNIQUE KEY UK_GtNetPriceFaultNotice_Pool (id_g_net_reporter, id_gt_net_instrument, price_kind, price_date,
    delivered_value),
  KEY IX_GtNetPriceFaultNotice_Received (id_g_net_reporter, received_time),
  CONSTRAINT FK_GtNetPriceFaultNotice_Reporter FOREIGN KEY (id_g_net_reporter) REFERENCES g_net (id_g_net)
    ON DELETE CASCADE
);
```

`PriceFaultNoticeHandler` (Applikations-Layer):

1. **Umfang.** Ein `HISTORICAL`-Eintrag setzt einen angenommenen `HISTORICAL_PRICES`-Austausch mit dem Melder voraus,
   ein `LAST`-Eintrag einen `LAST_PRICE`-Austausch
   (`AbstractGNetMessageHandler.hasExchangeGrant`). Pro Melder werden höchstens 200 Einträge pro UTC-Tag verarbeitet
   (gezählt über `received_time`); weitere Einträge werden quittiert und verworfen.
2. **Die ausgelieferte Zeile finden**: `gt_net_historyquote` / lokale `historyquote` für das Datum,
   `gt_net_lastprice` für den Zeitstempel, deren Wert innerhalb einer relativen Toleranz von 1e-6 `deliveredValue`
   entspricht. Kein Treffer — die Zeile ist weg oder wurde durch einen neueren Wert ersetzt — → den Eintrag
   ignorieren; ein korrigierter Wert wird nie angetastet.
3. **Eigene Daten** (Zeile ohne Lieferant) → nur protokollieren. Der eigene Konnektor ist die vertrauenswürdige Quelle
   der Instanz.
4. **Den Hinweis speichern** mit `INSERT IGNORE` (Melder, Instrument, Art, Datum, Wert, `id_g_net_source` der Zeile).
   Eine wiederholte Meldung desselben Melders zum selben Wert zählt einmal.
5. **Lokale `historyquote`-Zeile** mit Lieferant `S` → zusätzlich eine `PENDING`-Prüfzeile für `S` schreiben, damit
   die Instanz das Datum im nächsten Lauf von `GTNET_PRICE_VERIFICATION` mit ihrem eigenen Konnektor oder ihren Peers
   prüft (§2.3); die Reparatur folgt §2.4.
6. **Pool-Zeile** mit Lieferant `S` → bei einem einzelnen Hinweis wird nichts gelöscht. Liegen innerhalb von 30 Tagen
   Hinweise von **zwei verschiedenen Meldern** zum selben Instrument, zur selben Art, zum selben Datum und Wert vor,
   wird die Pool-Zeile gelöscht, sofern sie noch diesen Wert enthält, und eine Prüfzeile `DEVIATION` für `S` mit
   `created_time` = Zeitpunkt des ersten Hinweises geschrieben.

Ein einzelner Peer kann daher weder den Pool eines Hubs leeren noch einem Lieferanten allein einen Fehler anrechnen.
Hinweise, die älter als 30 Tage sind, löscht der Verifikations-Task zusammen mit den Prüfzeilen aus §2.9.

### 3.5 Tests (Stufe 3)

- Zwei-Peer-Szenario ohne Spring-Kontext in der bestehenden Suite `--gtnet-app`: Peer A pusht einen korrekten
  Schlusskurs für ein fremdes Instrument in den Pool von Peer B (setzt die Referenz), danach einen Schlusskurs mit
  Faktor 100 (von der Prüfung abgelehnt), danach einen plausiblen, aber falschen Schlusskurs (angenommen); die
  Meldungen zweier Bezüger lassen B die Pool-Zeile löschen, die Meldung eines einzelnen Bezügers nicht.
- Ausgelieferte Datensätze tragen `relayed = true` für Pool-Zeilen und `false` für die Zeilen des eigenen Konnektors
  des Hubs; ein Lieferant ohne das Feld wird als `null` behandelt.
- Unit-Test der Zwei-Melder-Regel, einschliesslich einer wiederholten Meldung desselben Melders.

---

## Akzeptierte Einschränkungen

- Abweichungen unterhalb der Verifikationstoleranz und Intraday-Abweichungen unterhalb der Soft-Schwelle werden nicht
  erkannt.
- Intraday-Kurse werden nicht stichprobenartig geprüft (D9). Ein falscher Intraday-Wert in `securitycurrency` bleibt
  bis zum nächsten Update bestehen; die Bereinigung berührt ihn nicht.
- Eine falsche historische Zeile, die die Prüfung angenommen hat, wird nur gefunden, wenn sie in die Stichprobe
  fällt. Die Stichprobe ist Abschreckung und Messung, keine Garantie.
- Die Verifikation über Peers kann von einem Betreiber, der zwei zugelassene Peers kontrolliert, überstimmt werden.
  Die Verifikation über den eigenen Konnektor nicht. Die manuelle Annahme von Handshakes und Datenanfragen bleibt die
  Abwehr gegen diesen Fall.
- Bis Stufe 3 sammelt ein Pool-Hub die Fehler seiner Quellen bei seinen Bezügern.
- Ein Import der GTNet-Konfiguration hebt alle Sperren auf und löscht die Prüfzeilen (§2.10).
- Vor Stufe 1 empfangene Zeilen tragen `CONNECTOR_CREATED` ohne Lieferant und sind nicht pro Peer bereinigbar.
- Eine echte Kursbewegung jenseits des harten Faktors bei einem Instrument ohne Konnektor und ohne zwei
  übereinstimmende Peers bleibt abgelehnt, und die Historie des Instruments endet am Vortag; der Benutzer kann den Kurs
  als `ADD_MODIFIED_USER` erfassen.
- Reihen, die null erreichen oder durchqueren (Zinssätze), können nicht über GTNet bezogen werden; solche Instrumente
  brauchen einen eigenen Konnektor.
- Die Pool-Daten eines Hubs für fremde Instrumente werden nur indirekt über seine Bezüger verifiziert.

## Ausserbetriebnahme

Bevor diese Spezifikation gelöscht wird, erhält die GTNet-Seite des gt-user-manual einen Abschnitt über die
Kursprüfungen, den Reiter „Kursprüfungen“, Sperre und Aufhebung, die Regel, dass eine AC_OPEN-Instanz nur Daten ihres
eigenen Konnektors weitergibt, sowie die obigen Einschränkungen (Skill `update-user-manual`).
