# GTNet-Preisintegrität — Plausibilitätsprüfung, Verifikation und lokale Konsequenzen

**Code-Stand:** Backend 0.41.0, höchstes Flyway-Skript `V0_41_1__instrument_defect_cause.sql` (unveröffentlicht),
höchste Test-Migration `V32__instrument_defect_cause.sql`.

## Ziel

Falsche Kurse dürfen sich nicht über GTNet verbreiten — gleichgültig, ob sie von einem falsch konfigurierten Konnektor
eines Peers stammen (falsches `urlHistoryExtend`, GBp als GBP geliefert, ein nur auf einer Seite berücksichtigter
Split) oder von einem Peer, der sie absichtlich sendet. Der Schutz ist **datenzentriert**: Jede Instanz weist
unplausible Daten beim Eingang zurück, prüft eine Stichprobe des Angenommenen gegen eine Quelle, der sie vertraut,
repariert, was sich als falsch herausstellt, und nimmt keine Daten mehr von einem Peer an, der wiederholt falsche Kurse
liefert. Alle Entscheidungen sind lokal. Es gibt keinen Zentralserver, kein neues Identitätsmaterial und keine
netzwerkweite Reputation.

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
| D2 | Welcher Quelle wird bei der Verifikation vertraut? | Dem **eigenen Historien-Konnektor** des Instruments. Die Übereinstimmung zweier anderer Peers ist der Ersatz für Instrumente ohne brauchbaren Konnektor. Bestätigen zwei andere Peers den gelieferten Wert gegen den Konnektor, ist eher die lokale `urlHistoryExtend` falsch: Dann ändert GT nichts, zählt keinen Fehler und legt den Fall dem Administrator vor (`REFERENCE_DISPUTED`, §2.3). |
| D3 | Wie viele Konnektoren braucht eine Verifikation? | **Einen** — den am Instrument konfigurierten (`Securitycurrency.idConnectorHistory`). GT speichert pro Instrument genau einen Historien- und einen Intraday-Konnektor. |
| D4 | Ist eine Abweichung vom selben Anbieter ein Fehler? | **Ja.** Der Konnektor-Vergleich läuft unabhängig davon, welchen Anbieter der Peer benutzt hat. |
| D5 | Was geschieht mit Daten, die vor ihrer Entdeckung als falsch angenommen wurden? | Zeilen tragen ihren Lieferanten (`id_g_net_source`) und den Erstellungstyp `GTNET_RECEIVED`, sodass sie **repariert, bereinigt und nachgeladen** werden können. |
| D6 | Werden verdächtige Werte zurückgehalten? | **Keine Zwischenablage.** Ein SUSPECT-Wert wird gespeichert und anschliessend immer verifiziert; ein REJECT-Wert wird nicht gespeichert. Echte grosse Kursbewegungen erreichen Bezüger ohne eigenen Konnektor daher am selben Tag. |
| D7 | Wann zählt eine Ablehnung bei der Eingangsprüfung gegen den Lieferanten? | **Nur wenn der Wert ohne jede Referenz falsch ist**: `OHLC_INVALID`, `TIME_INVALID` sowie `NON_POSITIVE` ausserhalb zinsartiger Klassen. Eine lokale Einschränkung wie `activeFromDate` belegt keinen Fehler. Eine Ablehnung, die gegen eine Referenz beurteilt wurde (`UNIT_FACTOR`, `JUMP`, `FX_REFERENCE`), zählt erst, wenn eine vertrauenswürdige Quelle widerspricht, denn die Referenz selbst kann der falsche Wert sein. |
| D8 | Welche Daten dürfen eine Instanz verlassen? | Eine **AC_OPEN**-Instanz liefert und pusht **nur Kurse, die ihr eigener Konnektor geliefert hat** (`create_type = 0`, intraday `s_id_g_net_source IS NULL`). Aufgefüllte, berechnete, importierte und von Benutzern erfasste Kurse bleiben lokal, weil ein Auffüller den Schlusskurs eines Peers unter anderem Typ weiterträgt. Das Weiterleiten empfangener Kurse ist die Rolle eines **AC_PUSH_OPEN**-Pool-Hubs. |
| D9 | Werden Intraday-Kurse stichprobenartig geprüft? | **Nein.** Sie werden beim Eingang geprüft und vom nächsten Update überschrieben; verifiziert werden nur historische Schlusskurse. |
| D10 | Läuft eine Sperre ab? | **Nein.** Sie endet, wenn der Administrator sie aufhebt. Eine Aufhebung stellt bereinigte Daten nie wieder her, und nur nach der Aufhebung empfangene Lieferungen können zu einer neuen Sperre führen. |
| D11 | Sind die Schwellenwerte einstellbar? | Die Schwellen der Eingangsprüfung sind Code-Konstanten pro Preisklasse (§1.2). Nur die Stichprobenrate und die Sperrschwelle sind globale Parameter. Die Sperrschwelle 0 schaltet die automatische Sperre aus; Fehler werden dann nur festgehalten und repariert. |
| D12 | Kryptografische Identität oder Herkunftssignaturen? | **Nicht Teil dieser Arbeit.** `id_g_net_source`, D8 und das Flag `relayed` halten das Datenmodell dafür bereit. Sie lohnen sich erst, wenn Peers ohne manuelle Handshake-Entscheidung offen zugelassen werden oder Weiterleitungsketten über mehr als einen Hop üblich werden. |
| D13 | Reist die Fehlermeldung (§3.3) als GTNet-Datensatz über die Codes 55 und 56? | **Nein, sie erhält einen eigenen Message-Code.** Ein `IGNetDatasetProvider` sieht nur die Frage und nie den Peer. Die Meldung muss ihrem Melder zugeordnet werden, sonst sind weder das Tageslimit pro Melder noch die Zwei-Melder-Regel (§3.4) möglich. |
| D14 | Ersetzt ein normales Konnektor-Laden vorhandene GTNet-Zeilen? | **Nein.** Es lädt wie heute nur ab der jüngsten Zeile. Falsche Zeilen findet die Verifikation; ein vollständiges Neuladen ersetzt jeden Tag, den der Konnektor liefert. |
| D15 | Bereinigt das Löschen eines Peers seine Kurse? | **Nein.** Löschen ist kein Urteil über die Daten. Die Zeilen behalten die verwaiste Id und bleiben damit nach D8 gesperrt für die Weitergabe. Wer sie entfernen will, startet die Bereinigung (§2.6) vor dem Löschen. |
| D16 | Werden GTNet-Zeilen bei einem Neuladen archiviert? | **Ja, mit Erstellungstyp und Lieferant.** Ein Neuladen löscht zuerst alle Live-Zeilen. Ohne Archiv gingen bei einem gescheiterten Abruf und bei Tagen, die der Konnektor nicht führt, die GTNet-Kurse ersatzlos verloren. |

---

## Wo GTNet-Kurse heute in eine Instanz gelangen und sie wieder verlassen

### Schreibpfade

Jeder der folgenden Pfade schreibt empfangene Kurse ohne Plausibilitätsprüfung und ohne den Lieferanten festzuhalten.
Stufe 1 ändert jeden von ihnen; die Tabelle ist die vollständige Liste, die die Umsetzung abdecken muss.

| # | Pfad | Code | Schreibt |
|---|---|---|---|
| P1 | Bezüger, Intraday-Antwort | `InstrumentExchangeSet.processResponse` → `updateSecurityFromDTO` / `updateCurrencypairFromDTO` | die `s_*`-Felder der geladenen Instanz; in die Datenbank gelangen sie nur, wenn dieselbe Instanz danach gespeichert wird (`capRetryDown`) |
| P2 | AC_OPEN-Server, in einer Intraday-**Anfrage** mitgeschickte Kurse | `OpenLastpriceQueryStrategy.querySecurities` / `queryCurrencypairs` → `updateSecurityFromDTO` | `securitycurrency.s_*` lokaler Instrumente, **ohne `gtNetLastpriceRecv` zu prüfen** |
| P3 | AC_PUSH_OPEN-Server, Anfrage für ein noch nicht im Pool vorhandenes Instrument | `PushOpenLastpriceQueryStrategy.querySecurities` / `queryCurrencypairs` (Block „create new entries if last is not null“) | `gt_net_lastprice` |
| P4 | AC_PUSH_OPEN-Server, Intraday-Push | `LastpricePushHandler.handle` → `GTNetLastpricePoolService.updateSecurityLastpricesFromDTO` / `updateCurrencypairLastpricesFromDTO` | `gt_net_lastprice` |
| P5 | AC_PUSH_OPEN-Server, Kurse des eigenen Konnektors | `GTNetLastpriceService.updatePushPoolIfPushOpen` → `GTNetInstrumentSecurityJpaRepository.updateFromConnectorFetch`, `GTNetLastpricePoolService.updateSecurityLastprices` | `gt_net_lastprice` (vertrauenswürdig, eigene Daten) |
| P6 | Bezüger, historische Antwort | `HistoryquoteThruGTNet.saveGTNetFilledData` → `acceptPeerHistoryquotes` → `HistoryquoteThruConnector.savePrefetchedHistoryQuotesAsFallback` | `historyquote` |
| P7 | Server, historischer Push | `HistoryquotePushHandler.storeHistoryquotesForInstrument` | `historyquote` lokaler Instrumente **ohne `gtNetHistoricalRecv` zu prüfen**, `gt_net_historyquote` für fremde — auch auf einem AC_OPEN-Server, der diese Tabelle nie ausliefert |
| P8 | AC_PUSH_OPEN-Server, historische Anfrage für ein noch nicht im Pool vorhandenes Instrument | `PushOpenHistoryquoteQueryStrategy.createNewSecurityInstruments` / `createNewCurrencypairInstruments` → `storeGtNetHistoryquotes` | `gt_net_historyquote` |
| P9 | Historien-Import nach dem Anlegen eines Wertpapiers | `GTNetSecurityImportTask` (`historyquoteJpaRepository.saveAll(quotes)` nach `GTNetHistoricalImportService.fetchFromPeer`) | `historyquote` |
| P10 | Manuelle historische Anfrage | `GTNetHistoryquoteService.requestHistoryquotesForSecurity` / `requestHistoryquotesForCurrencypair` / `requestHistoryquotes` → `executeHistoryquoteExchange` → `storeReceivedHistoryquotes` | `historyquote`, `gt_net_historyquote` — **es gibt keinen Aufrufer** |
| P11 | AC_PUSH_OPEN-Server fragt vor den Peers den eigenen Pool | `GTNetLastpriceService.queryLocalPushPoolIfPushOpen` → `PushOpenLastpriceQueryStrategy` → `InstrumentExchangeSet.processResponse` | wie P1; über den Block von P3 legt der Aufruf ausserdem Pool-Zeilen aus der eigenen Anfrage an |

### Lesepfade, die empfangene Daten weitergeben

| # | Pfad | Code | Liefert |
|---|---|---|---|
| S1 | AC_OPEN-Intraday-Antwort | `OpenLastpriceQueryStrategy` → `InstrumentPriceDTO.fromSecurity` | lokale `s_*`, gleich welcher Herkunft |
| S2 | AC_OPEN-Intraday-Rückpush an kontaktierte Pool-Hubs | `GTNetLastpriceService.triggerAsyncPushIfOpenMode` → `PushOpenServerContext.getPricesToPushForServer` | jedes Wertpapier des Laufs, auch soeben von einem anderen Hub empfangene Kurse |
| S3 | AC_OPEN-historische Antwort | `OpenHistoryquoteQueryStrategy` (`findByIdSecuritycurrencyInAndDateGreaterThanEqual`) | alle lokalen `historyquote`-Zeilen des Bereichs |
| S4 | Historischer Push an Lieferanten, die Daten wünschen | `GTNetHistoryquoteService.pushConnectorDataToGTNet` → `buildPushPayloadFromConnectorData` → `queryLocalSecurityHistoryquote` / `queryLocalCurrencypairHistoryquote` | alle lokalen Zeilen ab dem gewünschten Datum, nicht nur die des Konnektors |
| S5 | AC_OPEN-Abdeckungsantwort, nach der P9 den Peer mit der längsten Historie wählt | `HistoryquoteCoverageHandler.queryOpenCoverage` → `HistoryquoteJpaRepository.findCoverageBySecuritycurrencyIds` | erstes und letztes Datum sowie Anzahl aller lokalen Zeilen |
| S6 | Jede ausgehende Intraday-**Anfrage** | `InstrumentExchangeSet.getUnfilled*DTOs*` → `InstrumentPriceDTO.fromSecurity` / `fromCurrencypair` | der vorhandene lokale Kurs samt OHLCV, gleich welcher Herkunft; der angefragte Peer speichert ihn über P2 oder P3 |

Die GTNet-Datensätze (`security-action`, `equity-sector`, `fund-inventory`, `fund-composition`) enthalten keine Kurse.
Eine Wertpapieraktion eines Peers wird nur als Vorschlag gezeigt und nie selbsttätig erfasst; sie kann die Regeln
dieser Spezifikation daher nicht aussetzen.

### Eigenschaften des heutigen Codes, die die Regeln prägen

- **Der erste Schreibvorgang gewinnt.** P7, P8 und P10 speichern eine historische Zeile nur `if (existing.isEmpty())`.
  Eine falsche Zeile blockiert jede spätere korrekte Lieferung für dieses Datum. Das inkrementelle Laden fordert nur
  Daten nach der jüngsten gespeicherten Zeile an und besucht sie daher auch nie wieder.
- **Der neueste Zeitstempel gewinnt.** P1–P4 übernehmen einen Intraday-Kurs, wenn sein Zeitstempel neuer ist als der
  gespeicherte. Ein Zeitstempel in der Zukunft sperrt daher eine Pool-Zeile oder ein Instrument gegen jedes spätere
  ehrliche Update. Bei einem lokalen Instrument vergleichen P1 und P2 mit `Securitycurrency.getSTimestamp()`, also mit
  der Bewertungszeit `s_quote_time`, wenn der Konnektor eine geliefert hat, sonst mit `s_timestamp`. `setSTimestamp`
  löscht die Bewertungszeit.
- **Fehlende Tagesfelder bleiben stehen.** `updateSecurityFromDTO` überschreibt Open, High, Low und Volumen nur, wenn
  das DTO sie enthält. Ein neuer Kurs 120 steht dann neben dem Tageshoch 105 des Vortags.
- **Eine Antwort wird nicht mit der Anfrage verglichen.** `GTNetHistoricalImportService.fetchFromPeer` fragt genau ein
  Wertpapier an und weist jeden Datensatz der Antwort diesem Wertpapier zu, auch wenn die Antwort eine andere ISIN
  trägt. `InstrumentExchangeSet` und `HistoryquoteExchangeSet` suchen in allen Instrumenten des Laufs statt in denen,
  die dieser Peer gefragt wurde.
- **Ältere Zeiträume werden gekürzt.** `BaseHistoryquoteQueryStrategy.determineBatchFromDate` setzt den Beginn der
  ganzen Sammelabfrage auf heute minus 10 Tage, sobald ein einziger gewünschter Beginn weiter zurückliegt. Ein Import
  über zehn Jahre erhält so nur die letzten zehn Tage, ein einzelner alter Tag eine leere Antwort.
- **Eine leere Sendeliste gibt alles frei.** `OpenLastpriceQueryStrategy`, `OpenHistoryquoteQueryStrategy` und
  `HistoryquoteCoverageHandler.canSend` deuten eine leere Menge `sendableIds` als „alle erlaubt“. Hat kein Instrument
  ein Sende-Flag, sind auch private Wertpapiere abrufbar, denn nur die Ermittlung der Ids schliesst sie aus.
- **Ohne konfigurierten Historien-Konnektor fragt GT nie nach.** Das tägliche Laden und das GTNet-Fallback-Band wählen
  nur Instrumente mit `idConnectorHistory`. „Ohne brauchbaren Konnektor“ meint in dieser Spezifikation deshalb einen
  Konnektor mit erschöpften Versuchen; ein Instrument ganz ohne Konnektor erhält Kurse nur über P7 und P9.
- **GTNet-Zeilen sehen aus wie Konnektor-Zeilen.** P6 erzeugt `new Historyquote()`, dessen Konstruktor
  `HistoryquoteCreateType.CONNECTOR_CREATED` setzt; P7 und P9 ebenso. `HistoryquoteLegacy.copyLiveToLegacy` archiviert
  sie bei einem Konnektorwechsel, und `findLegacyMissingInLive` / `insertLegacyIntoLive` holen sie nach dem Neuladen
  zurück.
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
- der NLS-Schlüssel `GTNET_RECEIVED` in beiden `grafioschtrader-common/.../message/messages*.properties` (EN „Received
  via GTNet“, DE „Über GTNet bezogen“);
- `LastpriceOrigin.ofHistoryquoteCreateType` bildet `GTNET_RECEIVED` weiterhin auf `HISTORY_CLOSE` ab.

**Abfragen, die Erstellungstypen aufzählen.** Eine GTNet-Zeile zählt überall als echter Kurs. Abfragen, die nur
Auffüller ausschliessen (`<> 1`, `NOT IN (1, 6)`, `NOT IN (3, 6)`), stimmen ohne Änderung. Angepasst oder bewusst
belassen werden:

| Stelle | Regel |
|---|---|
| `BenchmarkSeriesLoader.RELIABLE_CREATE_TYPES` | erhält `GTNET_RECEIVED`; sonst verliert der Benchmark-Vergleich eines über GTNet versorgten Instruments seine Kurse |
| `SecuritycurrencyDefect.findStalePriceDefects` | Die Bedingung „Kurs seit dem Stichtag“ wird zu `create_type IN (0, 7)`; ein über GTNet aktuelles Instrument hat keine veralteten Kurse. Die Bedingung „hat früher geliefert“ bleibt bei 0, weil sie den Konnektor beschreibt |
| `SecuritycurrencyDefectJpaRepository.findLastConnectorHistoryDates` (`= 0`) | bleibt: Das Datum „Zuletzt erfolgreich“ beschreibt den Konnektor, und eine GTNet-Zeile belegt nicht, dass er arbeitet |

**Zähler der Historienqualität.** Die Herkunftszähler der Qualitätsansichten summieren `create_type`-Werte explizit
(`deleteUpdateHistoryQuality` mit der Tabelle `historyquote_quality` sowie die Named Queries
`Historyquote.getMissingsDaysCountByIdSecurity` / `getMissingsDaysCountByIdCurrency`). Ohne eigenen Zähler zeigt ein
über GTNet versorgtes Instrument überhaupt keine Herkunft. Eine Spalte `gtnetReceived`
(`SUM(IF(hq.create_type = 7, 1, 0))`) wird entlang derselben Kette ergänzt, die
`V0_33_17__Add_OHL_quality_percentage.sql` für `ohlPercentage` benutzt hat: Tabellenspalte, Prozedur
(`CREATE OR REPLACE PROCEDURE` in der Migration), die beiden genannten Named Queries, die summierenden
`Security.getHistoryquoteQualityConnectorFlat` und `Security.getHistoryquoteQualityStockexchangeFlat`, die Projektionen
`IHistoryquoteQualityFlat`, `IHistoryquoteQualityWithSecurityProp`, `HistoryquoteQualityGroup` und
`SecurityJpaRepository`, die Frontend-Interfaces (`ihistoryquote.quality.ts`, `historyquote.quality.group.ts`),
`historyquote-quality.component.ts` und die Qualitätstabellen, mit dem oben bereits ergänzten NLS-Schlüssel
`GTNET_RECEIVED`.

**Lieferanten-Spalten.** Eine nullbare Spalte `id_g_net_source INT` kommt zu `historyquote`, `historyquote_legacy`,
`gt_net_historyquote` und `gt_net_lastprice`, sowie `s_id_g_net_source INT` zu `securitycurrency`:

| Wert | Bedeutung |
|---|---|
| `NULL` | eigener Konnektor, eigene Berechnung oder eine Zeile von vor dieser Stufe |
| `> 0` | `g_net.id_g_net` des Peers, der den Wert geliefert hat |
| `0` | von einem Peer geliefert, dessen Id in dieser Installation keine Bedeutung mehr hat |

Der Wert 0 hält fest, dass ein Kurs fremd ist, auch wenn sein Lieferant unbekannt wird; mit `NULL` würde ihn S1 wieder
als eigenen Kurs ausliefern. Die Spalten haben **keinen Fremdschlüssel und keinen Index**: `historyquote` umfasst
mehrere Millionen Zeilen, MariaDB fügt eine nullbare Spalte am Ende sofort hinzu, und die einzige Abfrage, die danach
filtert, ist die seltene Bereinigung aus §2.6, die die Tabelle einmal durchläuft. Eine gelöschte `g_net`-Zeile
hinterlässt ihre Id; Auto-Increment-Ids werden im laufenden Betrieb nicht wiederverwendet, sodass eine verwaiste Id
nicht auf einen anderen Peer zeigt. Zwei Wege vergeben Ids neu und brauchen eine eigene Regel:

- **Import der GTNet-Konfiguration.** `GNetConfigTransferService.importGNetConfig` löscht alle `g_net`-Zeilen und fügt
  die Zeilen der Datei mit deren Ids ein. Der Dienst liest deshalb vor dem ersten `DELETE` die Zuordnung Id → Domain,
  wie es `readOwnDomainBeforeImport` für den eigenen Eintrag tut, und bildet nach dem Import über den Domainnamen die
  Zuordnung alte Id → neue Id. Er übergibt sie in derselben Transaktion einer neuen Default-Methode
  `GNetExportTables.peersRenumbered(Map<Integer, Integer>)`, die in der Library nichts tut. `GTNetExportTablesGT`
  schreibt damit die Spalten von `historyquote`, `historyquote_legacy` und `securitycurrency` um, je Tabelle in einem
  einzigen `UPDATE ... CASE`, weil zwei Peers ihre Ids tauschen können. Jede Id ohne Zuordnung, auch eine schon vorher
  verwaiste, wird 0. Die Anweisungen setzen `create_modify_time = create_modify_time` bzw. `s_timestamp = s_timestamp`,
  denn beide Spalten tragen `ON UPDATE current_timestamp()`; sonst sähen alte Kurse frisch aus und die Neuberechnung
  der Fremdwährungsbestände liefe an. Die Pool-Tabellen leert der Import ohnehin.
- **Export der eigenen Daten.** `HISTORYQUOTE_SELECT`, `HISTORYQUOTE_LEGACY_SELECT` und `SECURITYCURRENCY_S_SELECT` /
  `SECURITYCURRENCY_C_SELECT` lesen alle Spalten, und in einer anderen Installation bezeichnet die Id einen anderen
  Peer. `ExportDefinition` erhält eine optionale Liste von Spalten, deren Wert `MySqlExportMyData` als 0 schreibt,
  sofern er nicht `NULL` ist; die Definitionen dieser Tabellen nennen darin die Lieferanten-Spalte.

Entity-Felder: `Historyquote.idGNetSource`, `HistoryquoteLegacy.idGNetSource`, `GTNetHistoryquote.idGNetSource`,
`GTNetLastprice.idGNetSource`, `Securitycurrency.sIdGNetSource` (`Integer`, `@JsonIgnore` auf `Historyquote` und
`Securitycurrency`, die an die Benutzeroberfläche gesendet werden).

- Eine Zeile des eigenen Konnektors (P5, jedes Konnektor-Laden) schreibt `NULL`, auch wenn sie eine von einem Peer
  gelieferte Pool-Zeile überschreibt.
- `s_id_g_net_source` wird von P1, P2 und P11 gesetzt und in `IntradayThruConnector.finish` nur im Zweig `updated` auf
  `NULL` gesetzt. `finish` wird für einzelne und für gebündelte Abrufe durchlaufen; bei einem Misserfolg bleibt die
  Spalte unverändert, weil auch der vorherige Kurs wiederhergestellt wird. Ein berechneter Kurs eines abgeleiteten
  Instruments (`IntradayThruCalculation`) schreibt `NULL`; §1.4 schliesst abgeleitete Instrumente von der Weitergabe
  aus, weil ihre Eingaben von einem Peer stammen können.
- Eine Korrektur durch den Benutzer (`ADD_MODIFIED_USER`) setzt `id_g_net_source` auf `NULL`.

**Zusammenspiel mit dem Archiv.** `rebuildSecurityCurrencypairHisotry` archiviert die Live-Zeilen eines Wertpapiers,
löscht sie, lädt vom Konnektor und ergänzt aus dem Archiv, was fehlt. Eine GTNet-Zeile durchläuft diesen Weg mit ihrem
Typ und ihrem Lieferanten (D16):

- `HistoryquoteLegacy.copyLiveToLegacy` kopiert `id_g_net_source` mit. Steht für das Datum schon eine archivierte Zeile
  vom Typ 7, ersetzt eine Live-Zeile anderen Typs sie; sonst bleibt die archivierte Zeile wie heute.
- `findLegacyMissingInLive` liefert eine archivierte Zeile, wenn live keine Zeile, ein Lückenfüller (6) oder eine
  GTNet-Zeile (7) steht, im letzten Fall nur für eine archivierte Zeile anderen Typs. Eine archivierte Konnektor-Zeile
  überschreibt somit eine GTNet-Zeile, nie umgekehrt.
- `insertLegacyIntoLive` erhält den Lieferanten als Parameter und überschreibt Zeilen vom Typ 6 und 7.
  `id_g_net_source` wird vor `create_type` zugewiesen, weil MariaDB die Zuweisungen von `ON DUPLICATE KEY UPDATE` der
  Reihe nach auswertet.
- Die Bereinigung (§2.6) löscht auch die archivierten Zeilen des Peers, sonst kämen sie beim nächsten Laden zurück.

Währungspaare haben kein Archiv; ein vollständiges Neuladen ersetzt dort wie heute die ganze Historie.

### 1.2 Die Eingangsprüfung

Eine neue reine Klasse `grafioschtrader.gtnet.pricecheck.GTNetPriceGate` (kein Repository-Zugriff, vollständig per
Unit-Test prüfbar) beurteilt einen Kurs gegen eine Referenz. Ein Spring-Service `GTNetPriceGateService` im selben Paket
lädt die Referenzen gebündelt, ruft die Prüfung auf, wendet die Batch-Regel an und schreibt (Stufe 2) die Prüfzeilen.
Das Paket `grafioschtrader.gtnet.pricecheck` liegt in `grafioschtrader-server`.

```java
public enum GateOutcome { ACCEPT, SUSPECT, REJECT }

/** Liegt in grafioschtrader-common, weil die Entity aus §2.1 es speichert. */
public enum GateReason { NONE, NON_POSITIVE, OHLC_INVALID, TIME_INVALID, UNIT_FACTOR, JUMP, FX_REFERENCE }

public record GateVerdict(GateOutcome outcome, GateReason reason) {}

/** Die Referenz, gegen die ein Kurs beurteilt wird; jede Komponente darf null bzw. false sein. */
public record PriceReference(Double previousClose, LocalDate previousDate, boolean corporateActionBetween,
    Double fxReference) {}

public enum PriceClass { FX_FIAT, FX_CRYPTO, MONEY_MARKET, FIXED_INCOME, INDEX, EQUITY_LIKE, LEVERAGED, UNKNOWN }
```

**Normalisierung der Eingabe.** Die Prüfung läuft nach `Historyquote.resetNonPositiveOhlcvToNull()` (bzw. dem
gleichwertigen Null-zu-NULL-Schritt für Intraday-DTOs), sodass ein Peer, der `0` für ein fehlendes Open/High/Low
sendet, nicht bestraft wird. Ein Datensatz ohne Datum wird verworfen, ebenso ein Intraday-Kurs ohne Zeitstempel oder
letzten Kurs. Keiner davon erzeugt eine Prüfzeile. Ein historischer Datensatz mit Datum, aber ohne endlichen
Schlusskurs beendet den Batch vor diesem Datum (siehe Batch-Regel), ebenso zwei Datensätze desselben Datums mit
verschiedenen Schlusskursen; beides zählt nicht als Fehler. Gleiche Dubletten werden zusammengefasst. Alle Vergleiche
verwenden die rohen `double`-Werte; vor einer Division wird nichts gerundet.

#### Antwort an die Anfrage binden

Vor der Prüfung bleibt von einer Antwort nur, was dieser Peer in dieser Anfrage gefragt wurde. Der Absender hält dazu
je Anfrage die gesendeten Schlüssel (Instrumentart, ISIN und Währung bzw. Währungspaar) mit ihrem Bereich fest. Das
gilt für P1, P6, P9, die Peer-Referenz (§2.3) und das Nachladen (§2.6):

- Ein Instrument, das nicht angefragt war, wird verworfen. Es ändert weder einen Kurs noch den Füllstatus.
- Ein historisches Datum ausserhalb von [fromDate, toDate] wird verworfen.
- Ein Intraday-Kurs, der älter ist als das mitgesendete `minAcceptableTimestamp`, wird verworfen.
- Ein „want to receive“-Eintrag gilt nur für ein angefragtes Instrument.
- Lag der angefragte Beginn mehr als 10 Tage zurück und beginnt die Lieferung erst innerhalb der letzten 10 Tage,
  stammt sie von einem Peer mit der alten Kürzung. Das Instrument bleibt offen für den nächsten Lieferanten und den
  Konnektor. Kann keiner davon liefern, wird die gekürzte Lieferung verwendet.

Verworfenes wird mit WARN und der Peer-Domain protokolliert und zählt nicht als Fehler. Ein Push (P4, P7) hat keine
Anfrage; für ihn gelten die Freigabe des Austauschs, das Empfangs-Flag des Instruments und als oberste Grenze das
aktuelle Datum in der Zeitzone der Börse, bei Währungspaaren und reinen Pool-Instrumenten das UTC-Datum.

#### Regeln

Das Ergebnis eines Kurses ist das stärkste Ergebnis aller Regeln (REJECT > SUSPECT > ACCEPT); der Grund ist der der
ersten Regel, die es erzeugt hat, in der folgenden Reihenfolge.

| Regel | Prüfung | Ergebnis |
|---|---|---|
| R1 `NON_POSITIVE` | `close` / `last` ≤ 0 | REJECT |
| R2 `OHLC_INVALID` | mit jedem vorhandenen Wert: `low ≤ high`, `low ≤ close ≤ high`, `low ≤ open ≤ high`, verglichen mit einer relativen Toleranz von 1e-6 | REJECT |
| R3 `TIME_INVALID` | historisch: `date` nach dem UTC-Datum + 1, also in keiner Zeitzone möglich. Intraday: `timestamp` mehr als 5 Minuten nach `GNetTime` jetzt | REJECT |
| R4 `UNIT_FACTOR` | Referenz verwendbar (siehe unten) und nicht älter als 31 Kalendertage: `ratio = value / previousClose` liegt in [90, 110] oder [1/110, 1/90] | REJECT |
| R5 `JUMP` | Referenz verwendbar und nicht älter als 10 Kalendertage: `j = |ln(ratio)|`; `j ≥ ln(hardFactor)` → REJECT, `j > ln(1 + soft)` → SUSPECT | REJECT / SUSPECT |
| R6 `FX_REFERENCE` | nur `FX_FIAT`, EZB-Kurs vorhanden: `d = |value / fxReference − 1|`; historisch `d > 15 %` → REJECT, `d > 3 %` → SUSPECT; intraday `d > 20 %` → REJECT, `d > 5 %` → SUSPECT | REJECT / SUSPECT |

Die Referenz ist für R4 und R5 **verwendbar**, wenn `previousClose > 0` und `corporateActionBetween` false ist. Ein
Datum vor `Security.activeFromDate` ist kein Verstoss: Das Feld wird lokal erfasst, und
`GTNetSecurityImportTask.applyOptionalProperties` setzt es auf den heutigen Tag, wenn der Peer keines kennt. Der Sprung
wird im Log-Raum gemessen, sodass +25 % und −20 % gleich weit entfernt sind; ein Absturz auf ein Drittel und ein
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

Das spezielle Anlageinstrument hat Vorrang vor der Anlageklasse (ein CFD auf einen Anleihenindex ist `LEVERAGED`). Die
Werte sind Konstanten in `GTNetPriceGate`.

`MONEY_MARKET` und `INDEX` sind die Klassen, in denen zinsartige Reihen vorkommen. Für sie ist eine Ablehnung nach R1
kein Fehler (D7); siehe §2.1.

#### Referenzen

`GTNetPriceGateService` baut die `PriceReference`:

| Kurs | `previousClose` / `previousDate` | `corporateActionBetween` | `fxReference` |
|---|---|---|---|
| Intraday, lokales Instrument (P1, P2) | `Securitycurrency.sLast` / Datum von `getSTimestamp()` | Split oder Spin-off datiert in (previousDate, heute] | EZB-Kurs der letzten 4 Tage |
| Intraday, Pool (P3, P4) | `last` / `timestamp` der bestehenden `gt_net_lastprice`-Zeile | false | EZB-Kurs, wenn der Schlüssel ein Fiat-Paar ist |
| Historischer Batch, lokal (P6, P7, P9) | erster Datensatz: jüngster gespeicherter `historyquote.close` vor dem ersten Datum des Batches; jeder weitere Datensatz: der jüngste Schlusskurs davor, gespeichert oder in diesem Batch **angenommen** | Split oder Spin-off datiert in (previousDate, date] | EZB-Kurs für das Datum des Datensatzes oder der jüngste der 4 Tage davor |
| Historischer Batch, Pool (P7, P8) | jüngster `gt_net_historyquote.close` vor dem ersten Datum, dann die Kette wie oben | false | wie oben, nur Fiat-Paare |

- **Splits und Spin-offs setzen R4 und R5 aus.** Ob eine Referenz vor einem Split schon auf der neuen Basis liegt, ist
  unbekannt (siehe „Die gespeicherte Historie ist split-bereinigt“), daher wird in keiner Richtung ein Faktor
  angewendet. Ein Split ist ein `Securitysplit` aus
  `SecuritysplitJpaRepository.findByIdSecuritycurrencyOrderBySplitDateAsc` mit `previousDate < splitDate ≤ date` — das
  Intervall ist am oberen Ende geschlossen, sodass auch der Ex-Tag selbst erfasst wird; die Prüfung ist ein einfacher
  Datumsvergleich und verwendet nicht die `calcSplitFator*`-Helfer, deren Obergrenze exklusiv ist. Ein Spin-off ist
  eine Aktion des Instruments als Mutter aus `SecurityActionJpaRepository.findSpinOffsOfParent` im selben Intervall.
  ISIN-Änderung und Fusion (`SecurityActionType.ISIN_CHANGE`, `MERGER`) setzen die Regeln nicht aus: Sie führen zu
  einem anderen Instrument und verschieben die Kursbasis innerhalb einer Reihe nicht. In Stufe 2 wird ein solcher
  historischer Datensatz eines lokalen Instruments immer zur Verifikation vorgemerkt.
- **EZB-Kurs**, genau so gewählt wie in `EcbCrossRateConnector.getEodCurrencyHistory`, mit dem Fenster [date − 4, date]
  und dessen jüngster Zeile:
  - Ausgangswährung `EUR` → `EcbExchangeRatesRepository.getRatesByFromToDate(toCurrency, from, to, true)`;
  - Zielwährung `EUR` → `getRatesByFromToDate(fromCurrency, from, to, false)` (das SQL liefert bereits `1 / rate`);
  - sonst → `getCrossCurrencyRateForPeriod(fromCurrency, toCurrency, from, to)`. `ecb_exchange_rates` enthält keine
    `EUR`-Zeile, deshalb würde die Kreuzkurs-Abfrage allein nie ein Euro-Paar finden. Fehlende Zeilen lassen
    `fxReference` null.
- Der jüngste gespeicherte Schlusskurs vor einem Datum braucht eine Repository-Methode, die für einen Batch von
  Instrumenten je Instrument eine Zeile liefert;
  `HistoryquoteJpaRepository.findFirstByIdSecuritycurrencyAndDateLessThanEqualOrderByDateDesc` bedient ein einzelnes
  Instrument und dient als Vorlage.

#### Batch-Regel — den Anfang behalten

Die Regel gilt je Instrument über alle DTOs einer Nachricht. Ein Datensatz für ein Datum, das schon eine Zeile hat,
wird weder geprüft noch gespeichert; Referenz für den nächsten Tag ist der gespeicherte Schlusskurs, nicht der
gelieferte. Sonst machte ein falscher Montag im Push einen gleich falschen Dienstag plausibel, und ein einziges
doppeltes Datum verletzte bei P6 und P9 den Unique Key `IHistoryQuote_id_Date` und verwürfe die ganze Lieferung. Der
übrige Batch (P6–P9) wird nach Datum sortiert und **bis zum ersten abgelehnten Datensatz gespeichert**; der abgelehnte
Datensatz und alles danach werden nicht gespeichert. Ein abgelehnter Datensatz hinterlässt daher nie eine Lücke hinter
angenommenen späteren Daten, und der nächste inkrementelle Lauf fordert dieselben Daten erneut an — von dem
Lieferanten, der zuerst antwortet, oder vom Konnektor (§1.3, P6). Innerhalb des gespeicherten Anfangs wird jeder
Datensatz gegen den vorherigen beurteilt.

#### Behandlung der Ergebnisse beim Eingang

| Ergebnis | Historisch | Intraday |
|---|---|---|
| ACCEPT | gespeichert | übernommen |
| SUSPECT | gespeichert; in Stufe 2 immer zur Verifikation vorgemerkt (§2.2) | übernommen |
| REJECT | nicht gespeichert, ebenso nichts danach im Batch; protokolliert mit WARN samt Peer-Domain, Instrumentschlüssel, Datum, Wert und Grund. Bleibt vom Batch nichts übrig, wird der nächste Lieferant gefragt | nicht übernommen; das Instrument bleibt für diesen Lieferanten ungefüllt, und der nächste Lieferant bzw. der Konnektor wird gefragt |

### 1.3 Anbindung an jeden Schreibpfad

| Pfad | Änderung |
|---|---|
| P1 | `InstrumentExchangeSet.processResponse` erhält den Lieferanten (`GNet`) und die Schlüssel der Anfrage und leitet jedes DTO durch `GTNetPriceGateService`, bevor `updateSecurityFromDTO` / `updateCurrencypairFromDTO` laufen, die auch `sIdGNetSource` setzen. Ein abgelehntes DTO wird weder übernommen noch als gefüllt markiert. |
| P2 | `LastpriceQueryStrategy.querySecurities` / `queryCurrencypairs` erhalten den anfragenden Peer als zusätzlichen Parameter (`GNet requester`, von `LastpriceExchangeHandler` aus `context.getRemoteGNet()` übergeben). `OpenLastpriceQueryStrategy` aktualisiert ein lokales Instrument aus der Anfrage nur, wenn `isGtNetLastpriceRecv()` true ist und die Prüfung nicht ablehnt, und setzt `sIdGNetSource`. Private Wertpapiere (`idTenantPrivate`) sind ausgeschlossen. |
| P3 | `PushOpenLastpriceQueryStrategy` legt einen Pool-Eintrag aus einer Anfrage erst nach der Prüfung an (R1–R3, R6 — es gibt noch keine Referenz) und schreibt `idGNetSource = requester`. |
| P4 | `GTNetLastpricePoolService.updateSecurityLastpricesFromDTO` / `updateCurrencypairLastpricesFromDTO` erhalten den pushenden Peer, prüfen jedes DTO gegen die bestehende Pool-Zeile und schreiben `idGNetSource`. |
| P5 | Überspringt Instrumente, deren `sIdGNetSource` nicht `NULL` ist, und schreibt sonst `idGNetSource = NULL`. `updateLastPriceByList` gibt auch Instrumente zurück, deren Abruf übersprungen wurde oder scheiterte und die noch den Kurs eines Peers tragen; er darf nicht als eigener Kurs in den Pool gelangen. Keine Prüfung — das ist der eigene Konnektor der Instanz. |
| P6 | `ISecuritycurrencyService.acceptPeerHistoryquotes(S, List<Historyquote>)` wird zu `acceptPeerHistoryquotes(S, List<HistoryquoteRecordDTO>, GNet)` und liefert ein `AcceptedBatch`: den angenommenen Anfang als `Historyquote`-Zeilen mit `createType = GTNET_RECEIVED` und `idGNetSource`, das erste nicht übernommene Datum und (Stufe 2) die Entwürfe der Prüfzeilen. `SecuritycurrencyService` implementiert die Prüfung für Wertpapiere und Währungspaare; die Überschreibung in `SecurityJpaRepositoryImpl` behält ihren Spin-off-Filter und ruft danach die Basisimplementierung auf. `GTNetHistoryquoteService.requestHistoryquotesFromBaseThru` ruft die Methode nach jeder Antwort auf, bevor `HistoryquoteExchangeSet` ein Instrument als gefüllt markiert: Bei leerem Anfang bleibt es offen, und der nächste Lieferant wird gefragt. `HistoryquoteExchangeResult` trägt die `AcceptedBatch`-Objekte statt der rohen DTOs. Ist der Anfang kürzer als die Lieferung, speichert `HistoryquoteThruGTNet.saveGTNetFilledData` ihn und fügt das Instrument dem Konnektor-Fallback desselben Laufs hinzu, mit einer `SecurityCurrencyMaxHistoryquoteData`-Implementierung (ein kleiner Record), die das letzte gespeicherte Datum trägt. Der Konnektor macht damit direkt nach dem Anfang weiter; die übliche Mindestdifferenz in `BaseHistoryquoteThru.catchUpHistoryquote` gilt auch hier. In `gtNetFallbackForExhaustedConnectors` wartet das Instrument auf den nächsten Lauf. |
| P7 | `HistoryquotePushHandler.storeHistoryquotesForInstrument` speichert in `historyquote` nur für lokale Instrumente mit `isGtNetHistoricalRecv()` ohne `idTenantPrivate`, über `acceptPeerHistoryquotes` und damit auch mit dem Spin-off-Filter — dasselbe Flag, mit dem `OpenHistoryquoteQueryStrategy` seine „want to receive“-Markierung ausgibt. In `gt_net_historyquote` speichert er nur, wenn die eigene HISTORICAL_PRICES-Entität `AC_PUSH_OPEN` ist. Beides über Prüfung und Batch-Regel, mit Erstellungstyp und `idGNetSource` des pushenden Peers. |
| P8 | `PushOpenHistoryquoteQueryStrategy.storeGtNetHistoryquotes` wendet Prüfung und Batch-Regel an und schreibt `idGNetSource = requester` (das Strategie-Interface erhält den Anfragenden wie bei P2). |
| P9 | `GTNetHistoricalImportService.fetchFromPeer` gibt die `HistoryquoteRecordDTO` des angefragten Wertpapiers zurück statt fertiger `Historyquote`-Zeilen. `GTNetSecurityImportTask` leitet sie durch `acceptPeerHistoryquotes(security, records, bestPeer.peer)` und speichert den Anfang. Ist er leer, folgt der Peer mit der nächstbesten Abdeckung, danach `fallbackToConnector`. Ein teilweiser Anfang wird vom regulären täglichen Laden fortgesetzt, wenn das Wertpapier einen Konnektor hat. `selectBestPeer` vergleicht zuerst `recordCount`, dann die Spanne der Tage; heute gewinnt ein Peer mit genau einer Zeile nie, weil seine Spanne 0 ist. |
| P10 | Gelöscht: die drei öffentlichen Anfragemethoden, `executeHistoryquoteExchange`, `pushHistoricalDataToInterestedSuppliers`, `pushHistoricalDataToSupplier`, `storeReceivedHistoryquotes` mit seinen Batch-Helfern und seinem `storeHistoryquotesForInstrument`, sowie jeder danach unreferenzierte private Helfer. `queryLocalSecurityHistoryquote`, `queryLocalCurrencypairHistoryquote` und `sendPushToSupplier` bleiben — S4 benutzt sie. Bei der Umsetzung bestätigen, dass kein Aufrufer hinzugekommen ist. |
| P11 | `queryLocalPushPoolIfPushOpen` ruft statt der Strategie eine neue, nur lesende Methode von `GTNetLastpricePoolService` auf, die zu den angefragten Schlüsseln die Pool-Zeilen samt `idGNetSource` liefert. Sie legt nichts an. Der Lieferant der Pool-Zeile wird zu `sIdGNetSource`; er verlässt die Instanz nicht. Geprüft wurde der Kurs beim Eingang in den Pool. |

P1, P2 und P11 übernehmen einen **vollständigen Innertagesstand**: Vor dem Setzen werden Open, High, Low, Volumen,
Vortagesschluss und Veränderung geleert, wie `IntradayThruConnector.clearDerivedIntradayFields` es vor einem
Konnektor-Abruf tut. Ein Feld, das das DTO nicht enthält, bleibt leer.

`GTNetHistoryquoteService` meldet `GTNetExchangeLogService.logAsConsumer` heute die Zahl der empfangenen Kurszeilen als
aktualisierte Einheiten, während `GNetExchangeLog.getSupplierSuccessRates` durch die Zahl der angefragten Instrumente
teilt. Neu zählt je angefragtem Instrument höchstens ein Erfolg, und zwar nach der Prüfung, wenn mindestens ein Tag
angenommen wurde. Ein Lieferant, dessen Kurse abgelehnt werden, verliert damit an Rang.

### 1.4 Nur eigene Daten von einer AC_OPEN-Instanz

D8 wird auf den Lesepfaden durchgesetzt. Überall gilt zusätzlich: Eine leere Menge `sendableIds` gibt nichts frei. Die
Bedingung `sendableIds.isEmpty() ||` entfällt in S1, S3 und S5, und S2, S4 und S6 verlangen dasselbe Sende-Flag.
Private Wertpapiere sind damit überall ausgeschlossen, weil `findIdsWithGtNet*Send` sie nicht enthält.

| Pfad | Änderung |
|---|---|
| S1 | `OpenLastpriceQueryStrategy` liefert einen lokalen Kurs nur, wenn `sIdGNetSource` `NULL` ist und das Instrument nicht abgeleitet ist (`Security.isDerivedInstrument`). |
| S2 | `PushOpenServerContext.getPricesToPushForServer` überspringt Instrumente nach derselben Bedingung. |
| S3 | `OpenHistoryquoteQueryStrategy` liefert nur Zeilen mit `create_type = 0` und **endet vor der ersten `GTNET_RECEIVED`-Zeile** des angefragten Bereichs. Liesse sie den Tag nur aus, speicherte der Bezüger die Tage danach und fragte den fehlenden nie wieder an. Die „want to receive“-Logik bleibt unverändert. |
| S4 | `queryLocalSecurityHistoryquote` / `queryLocalCurrencypairHistoryquote` wenden dieselbe Regel an. |
| S5 | `HistoryquoteCoverageHandler.queryOpenCoverage` meldet den längsten Abschnitt ohne `GTNET_RECEIVED`-Zeile: erstes und letztes Datum sowie Anzahl der Zeilen vom Typ 0 darin. Eine eigene native Named Query bildet die Abschnitte mit `SUM(create_type = 7) OVER (PARTITION BY id_securitycurrency ORDER BY date)`. P9 fragt genau diesen Bereich an und erhält ihn vollständig. |
| S6 | Eine Anfrage enthält den lokalen Kurs nur unter der Bedingung von S1. Sonst besteht sie nur aus dem Schlüssel, und auch `timestamp` bleibt leer: Der Peer liefert dann seinen Kurs, und `isNewer` verwirft ihn beim Bezüger, wenn er nicht neuer ist. Ein Zeitstempel ohne Kurs würde bei älteren Peers über P2 den gespeicherten Kurs fälschlich als frisch markieren. |

Ein AC_PUSH_OPEN-Hub liefert seinen Pool und seine lokalen Zeilen vom Typ 0 und 7 aus, nicht aber Auffüller und Zeilen
von Benutzern; `queryPushOpenCoverage` zählt dieselben Typen. Weiterleiten ist sein Zweck; Stufe 3 macht es sichtbar.
S4 und S6 gelten für ihn unverändert. In einen fremden Pool gelangen damit nur Kurse, die der Absender selbst geladen
hat.

Die Wochenend- und Feiertagskopien (Typ 1) eines Währungspaars muss der Lieferant nicht mitschicken: Der Bezüger füllt
sie täglich selbst auf (`PriceDividendSplitCalendarUpdateTask` → `allCurrenciesFillEmptyDaysInHistoryquote`).

**Ältere Zeiträume.** Die Sammelabfrage mit gemeinsamem Beginn bedient nur noch Instrumente, deren gewünschter Beginn
höchstens `THRESHOLD_DAYS` zurückliegt. Jedes andere Instrument wird einzeln mit beiden Datumsgrenzen gelesen, über
`findByIdSecuritycurrencyAndDateBetweenOrderByDate` bzw.
`GTNetHistoryquoteJpaRepository.findByInstrumentIdAndDateRange`. Das gilt für beide Strategien. Eine Antwort enthält
höchstens 10 000 Datensätze, damit sie unter `g.gnet.max.payload.bytes` bleibt: Weitere Instrumente entfallen und
bleiben beim Bezüger offen; ein einzelnes Instrument wird nie gekürzt. Für einen Push (S4) gilt dieselbe Grenze.

Die Angaben zur Historie im Konfigurationsabgleich (`GTNetExchangeSyncService.populateSettingsFromSecuritycurrency`)
und in der Wertpapiersuche (`SecurityLookupHandler`) bleiben unverändert. Sie sind Anzeige und Gewichtung; ein
Lieferant, der wenig liefert, fällt über seine Erfolgsquote zurück.

### 1.5 Migration (Stufe 1)

Die Anweisungen werden an das Skript des unveröffentlichten Releases angehängt, heute
`V0_41_1__instrument_defect_cause.sql` und als Testkopie `V32__instrument_defect_cause.sql`, in einem eigenen Block
`-- SECTION-BEGIN` / `-- SECTION-END` wie die vorhandenen. Ist es beim Umsetzen veröffentlicht, beginnen sie das Skript
des nächsten Releases:

```sql
ALTER TABLE historyquote ADD COLUMN IF NOT EXISTS id_g_net_source INT NULL;
ALTER TABLE historyquote_legacy ADD COLUMN IF NOT EXISTS id_g_net_source INT NULL;
ALTER TABLE gt_net_historyquote ADD COLUMN IF NOT EXISTS id_g_net_source INT NULL;
ALTER TABLE gt_net_lastprice ADD COLUMN IF NOT EXISTS id_g_net_source INT NULL;
ALTER TABLE securitycurrency ADD COLUMN IF NOT EXISTS s_id_g_net_source INT NULL;
ALTER TABLE historyquote_quality ADD COLUMN IF NOT EXISTS gtnetReceived INT NULL;
-- dazu CREATE OR REPLACE PROCEDURE deleteUpdateHistoryQuality mit dem neuen Zähler
```

Bestehende Zeilen behalten `create_type` und erhalten `NULL` als Lieferant; vor dem Release empfangene Zeilen lassen
sich nicht von Konnektor-Zeilen unterscheiden und sind nicht pro Peer bereinigbar. `gt_ddl.sql` wird vom Release-Job
neu erzeugt.

### 1.6 Tests (Stufe 1)

- `GTNetPriceGateTest` (reiner Unit-Test, echte Zahlen):
  - ein GBp-Schlusskurs (12 450) nach einer GBP-Historie (124.50) → `UNIT_FACTOR`;
  - ein 10:1-Split am Datum des Datensatzes, einmal mit roher Referenz (1 000 → 100) und einmal mit bereits bereinigter
    Referenz (100 → 100) → R4/R5 ausgesetzt, beide angenommen; ein Split **nach** dem Datensatz → keine Wirkung;
  - eine Aktie bei −70 % (`REJECT`, ln(1/0.3) > ln 3) und bei −60 % (`SUSPECT`);
  - EUR/CHF und CHF/EUR bei einem EZB-Kurs von 0.95 CHF je EUR, sowie ein Paar ohne EUR: 4 % daneben → `SUSPECT`, 20 %
    daneben → `REJECT`;
  - BTC/USD und USD/BTC werden zu `FX_CRYPTO`;
  - `low > high` → `OHLC_INVALID`; ein Zeitstempel 10 Minuten in der Zukunft → `TIME_INVALID`; ein Referenzkurs von `0`
    → R4/R5 nicht angewendet;
  - ein Batch Montag–Mittwoch mit abgelehntem Dienstag → nur Montag gespeichert.
- Weitere Unit-Tests mit echten Zahlen: Montag ist lokal mit 100 belegt, der Push enthält Montag 10 und Dienstag 10 →
  Dienstag wird gegen 100 geprüft und abgelehnt; Dienstag ohne Schlusskurs → nur Montag gespeichert, keine Prüfzeile;
  Peer 2 wurde nur nach B gefragt und liefert A und B → nur B ändert sich.
- Integrationstest gegen die Testdatenbank über die echten Einstiegspunkte (Push-Handler, Exchange-Handler,
  Import-Task), jeweils mit einer gültigen und einer unvollständigen Lieferung: Ein Push für ein lokales Wertpapier
  ohne `gtNetHistoricalRecv` speichert nichts; mit dem Flag tragen die gespeicherten Zeilen `create_type = 7` und die
  Id des Pushenden; ein Neuladen mit scheiterndem Konnektor stellt sie mit Typ und Lieferant wieder her; eine
  AC_OPEN-Antwort enthält sie nicht, und die Abdeckungsantwort zählt sie nicht.
- Integrationstest des Konfigurationsimports: Eine Datei, in der zwei Peers ihre Ids getauscht haben und ein dritter
  fehlt, lässt die Kurse der beiden bei der richtigen Domain und setzt die Quelle des dritten auf 0;
  `create_modify_time` und `s_timestamp` bleiben unverändert.
- Integrationstest der Auslieferung für beide Strategien: derselbe Einzeltag vor sechs Monaten, allein und zusammen mit
  einer Anfrage über die letzten drei Tage, kommt mit Datum und Wert an; ein Bereich über zwei Jahre kommt mit erstem
  Tag, letztem Tag und Anzahl vollständig an; ein GTNet-Freitag und sein vom Wochenend-Auffüller kopierter Samstag
  fehlen in der AC_OPEN-Antwort, und die Tage danach ebenso; ohne ein einziges Sende-Flag ist die Antwort leer.
- Integrationstest der Intraday-Anfrage: Ein von einem Peer bezogener Kurs verlässt die Instanz in der nächsten Anfrage
  nicht.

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
  delivered_value DOUBLE(22,8) NOT NULL,
  reference_value DOUBLE(22,8) NULL,
  reference_source TINYINT NULL,
  gate_reason TINYINT NULL,
  check_state TINYINT NOT NULL,
  created_time DATETIME(3) NOT NULL,
  checked_time DATETIME NULL,
  PRIMARY KEY (id_gt_net_price_check),
  UNIQUE KEY UK_GtNetPriceCheck_Local (id_g_net_source, id_securitycurrency, price_kind, price_date,
    delivered_value),
  UNIQUE KEY UK_GtNetPriceCheck_Pool (id_g_net_source, id_gt_net_instrument, price_kind, price_date,
    delivered_value),
  CONSTRAINT CK_GtNetPriceCheck_Instrument
    CHECK ((id_securitycurrency IS NULL) <> (id_gt_net_instrument IS NULL)),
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
  gesetzt. Hat ein Pool-Instrument ein lokales Gegenstück (`findLocalSecurityMappings` /
  `findLocalCurrencypairMappings`), trägt die Zeile dessen `id_securitycurrency`. Ein Instrument, das intraday im Pool
  und historisch lokal vorkommt, zählt dadurch einmal (§2.5).
- `delivered_value` ist der gelieferte Schluss- bzw. letzte Kurs, gerundet wie die Kursspalten (`DOUBLE(22,8)`). Nur so
  findet ihn die Bedingung aus §2.4 in der gespeicherten Zeile wieder. Er gehört zum Unique Key: Dieselbe Lieferung
  ergibt eine Zeile, ein korrigierter Wert für denselben Tag eine eigene, die wieder geprüft werden kann.
- Zeilen werden mit einer Named Query `INSERT ... ON DUPLICATE KEY UPDATE` geschrieben. Eine vorhandene Zeile bleibt
  unverändert, ausser sie stammt aus der Zeit vor der letzten Aufhebung des Peers (§2.5); dann ersetzt das neue
  Ereignis Zustand, Grund und `created_time`, damit ein nach der Aufhebung wiederholter Fehler zählt.
- `created_time` ist der **Empfangszeitpunkt** der Lieferung; die Fehlerzählung (§2.5) stützt sich darauf.
- `price_time` ist für `LAST`-Zeilen gesetzt. Von ihnen schreibt der Prüf-Service höchstens eine pro Quelle, Instrument
  und Tag; spätere Ereignisse desselben Tages lässt er weg.
- Nur Schluss- bzw. letzter Kurs werden aufbewahrt: Eine Reparatur schreibt immer den vollständigen Datensatz der
  bestätigenden Quelle (§2.4), nie eine rekonstruierte Lieferung. Bei einem direkten Fehler hält die WARN-Zeile des
  Eingangs Open, High, Low und Zeitstempel fest.
- Kurszeilen und ihre `PENDING`-Zeilen werden in derselben Transaktion gespeichert. Zeilen für Abgelehntes werden
  unabhängig davon geschrieben.
- Lehnt P3 oder P8 einen Kurs für ein Instrument ab, das es im Pool noch nicht gibt, entsteht weder ein Pool-Instrument
  noch eine Prüfzeile; die Ablehnung steht nur im Log.

Enums in `grafioschtrader-common`, Paket `grafioschtrader.types` (byte-basiert, Getter/Setter mit dem Enum-Typ gemäss
`backend/CLAUDE.md`), damit die Entity sie kennt; auch `GateReason` aus §1.2 liegt dort:

- `PriceKind`: `HISTORICAL(0)`, `LAST(1)`.
- `ReferenceSource`: `CONNECTOR(0)`, `PEERS(1)`, `GATE(2)`.
- `PriceCheckState`: `PENDING(0)` gespeicherte Zeile, wartet auf Verifikation, `REJECTED(1)` abgelehnt, wartet auf eine
  vertrauenswürdige Quelle, `MATCH(2)`, `DEVIATION(3)`, `BASIS_MISMATCH(4)`, `INCONCLUSIVE(5)`, `FAULT_DIRECT(6)`,
  `REFERENCE_DISPUTED(7)` Konnektor und zwei andere Peers widersprechen sich.
- `gate_reason` speichert `GateReason`.

Ein **Fehler** ist eine Zeile im Zustand `DEVIATION` oder `FAULT_DIRECT`. Beim Eingang wird gemäss D7 geschrieben:

| Prüfergebnis | Historisch, lokales Instrument | Pool-Instrument, intraday |
|---|---|---|
| `OHLC_INVALID`, `TIME_INVALID` | `FAULT_DIRECT` | `FAULT_DIRECT` |
| `NON_POSITIVE` | `FAULT_DIRECT`; `INCONCLUSIVE` für `MONEY_MARKET` / `INDEX` | `FAULT_DIRECT`; `INCONCLUSIVE` für diese Klassen und für `UNKNOWN` |
| `UNIT_FACTOR`, `JUMP`, `FX_REFERENCE` | `REJECTED` | `INCONCLUSIVE` |

Direkt in einem Endzustand geschriebene Zeilen (`FAULT_DIRECT`, `INCONCLUSIVE`) erhalten `checked_time = created_time`.

### 2.2 Was vorgemerkt wird

Beim Eingang lokaler historischer Daten (P6, P7, P9) schreibt der Prüf-Service neben den Ablehnungen aus §2.1:

- jeden neu gespeicherten SUSPECT-Datensatz und jeden Datensatz, dessen R4/R5 durch einen Split oder Spin-off
  ausgesetzt wurden → `PENDING`;
- den jüngsten angenommenen Datensatz eines Batches, für den es keine Referenz gab (erste Historie eines Instruments) →
  `PENDING`. Eine durchgehend um den Faktor 100 verschobene Reihe ist in sich plausibel und besteht jede Regel; dieser
  eine Vergleich deckt sie auf;
- eine **geschichtete Stichprobe** der übrigen neu gespeicherten Datensätze: Mit
  `p = gt.gtnet.check.sample.percent / 100` und `n` Datensätzen ist `k = floor(p × n)`, plus einer mehr mit
  Wahrscheinlichkeit `p × n − floor(p × n)`, höchstens 10. Bei `k = 0` ist die Stichprobe leer. Sonst werden die nach
  Datum sortierten Datensätze an den Grenzen `floor(i × n / k)` für `i = 0 … k` in `k` Abschnitte geteilt, und pro
  Abschnitt wird ein Datensatz gleichverteilt gewählt → `PENDING`. Eine tägliche Lieferung mit einem Datensatz wird mit
  Wahrscheinlichkeit `p` geprüft; ein Import über zehn Jahre erhält zehn über den ganzen Zeitraum verteilte Datensätze.
  Der Zufallsgenerator wird übergeben, damit Tests wiederholbar sind.

Angenommene Pool-Zeilen (P3, P4, P8) werden nicht vorgemerkt: Ein Hub hat für ein fremdes Instrument keine Referenz.
Sie werden durch die Verifikation der Bezüger und in Stufe 3 durch die Fehlermeldung abgedeckt.

Das Schreiben einer Prüfzeile im Zustand `PENDING`, `REJECTED`, `FAULT_DIRECT` oder `DEVIATION` (§3.4) plant den Task
`GTNET_PRICE_VERIFICATION` 60 Minuten im Voraus ein, sofern nicht bereits einer wartet — das Bündelungsmuster von
`HoldDailyTotalMarker`. Ein direkter Fehler erreicht die Zählung somit ohne jede Verifikation. Es kommt keine
Cron-Eigenschaft hinzu, sodass die von `gtcronrandom.sh` geschützte EOD-Kette unberührt bleibt.

### 2.3 Verifikations-Task

`TaskTypeExtended.GTNET_PRICE_VERIFICATION((byte) 62)` mit seinem Frontend-Spiegel in
`frontend/src/app/shared/types/task.type.extended.ts` und dem NLS-Schlüssel in beiden Applikations-Bundles; Ausführer
`grafioschtrader.task.exec.GTNetPriceVerificationTask`. Die Werte bis 61 sind belegt; ab 70 beginnt der Bereich der
inoffiziellen Tasks. Beim Umsetzen gelten die nächsten freien Werte unter 70.

Pro Lauf:

1. **Auswahl.** Offene Zeilen (`PENDING`, `REJECTED`), die älter als 7 Tage sind, werden `INCONCLUSIVE`. Danach die 25
   Instrumente mit den ältesten offenen Zeilen laden, jeweils mit allen ihren offenen Zeilen, und nach Instrument und
   Quelle gruppieren. So bleibt ein Lauf im Rahmen eines normalen Historienladens. Bleiben weitere Instrumente, plant
   sich der Task 5 Minuten im Voraus erneut ein.
2. **Konnektor-Referenz** — wenn das Instrument `idConnectorHistory` hat und `retryHistoryLoad < gt.history.retry`
   gilt: ein Konnektor-Aufruf pro Instrument über [frühestes Zeilendatum − 30 Tage, spätestes Zeilendatum], über
   denselben Einstieg wie jedes Konnektor-Laden (`SecurityJpaRepositoryImpl.getHistoryQuote`, das
   `SpinOffProviderAdjustment.revert` anwendet; für Währungspaare `CurrencypairJpaRepositoryImpl.getHistoryQuote`).
   Dieser Aufruf speichert nichts und ändert weder `retry_history_load` noch `full_load_timestamp`;
   `createHistoryQuotesAndSave` wird nicht verwendet, weil es bei einem Fehler den Zähler erhöht. Der Datensatz des
   Konnektors am Zeilendatum ist die Referenz `c`, sofern er R1 bis R3 besteht.
   - Scheitert der Aufruf, bleiben die Zeilen des Instruments offen, die übrigen Instrumente laufen weiter, und der
     Task plant sich 6 Stunden im Voraus erneut ein. Sind die Zeilen älter als 3 Tage, gilt stattdessen Schritt 3.
   - Hat der Konnektor am Zeilendatum keinen gültigen Datensatz, gilt für diese Zeile Schritt 3.
3. **Peer-Referenz** — andernfalls: die Zeilendaten bei höchstens drei anderen Lieferanten anfragen, über eine neue
   Methode `GTNetHistoryquoteService.fetchRecordsFromPeers` mit den Parametern Instrument, erstes und letztes Datum,
   ausgeschlossene Peer-Ids und Höchstzahl der Peers. Sie verwendet den Anfrageaufbau von
   `requestHistoryquotesFromBaseThru` und die Bindung an die Anfrage (§1.2), speichert nichts und gibt je Lieferant die
   vollständigen Datensätze zurück, die R1 bis R3 bestehen; vor dem jüngsten Spin-off des Instruments gibt sie wie
   `acceptPeerHistoryquotes` nichts zurück. Ausgeschlossen sind die Quelle der Zeile und gesperrte Peers. Jeder Peer
   hat eine Stimme. Höchstens **einer** der angefragten Lieferanten darf ein AC_PUSH_OPEN-Hub sein, weil ein Hub genau
   den zu prüfenden Wert weitergeleitet haben könnte; ein AC_OPEN-Lieferant antwortet nur mit Daten seines eigenen
   Konnektors (D8).
4. **Einordnen** mit der Verifikationstoleranz `tol` des Instruments (§1.2). Zwei Werte stimmen überein, wenn
   `max(a, b) / min(a, b) − 1 ≤ tol` gilt; das Ergebnis hängt damit nicht von der Reihenfolge ab. Gibt es mehrere
   übereinstimmende Peer-Paare, gilt das mit dem kleinsten Abstand, bei Gleichstand das mit den kleineren Ids:

| Referenz | Bedingung | Zustand |
|---|---|---|
| Konnektor | `v` und `c` stimmen überein | `MATCH` |
| Konnektor | andernfalls, und der **Basistest** ist erfüllt | `BASIS_MISMATCH` |
| Konnektor | andernfalls, und zwei andere Peers stimmen mit `v` überein | `REFERENCE_DISPUTED` |
| Konnektor | andernfalls | `DEVIATION` |
| Peers | zwei Peer-Werte stimmen mit `v` überein | `MATCH` |
| Peers | zwei Peer-Werte stimmen untereinander überein und beide nicht mit `v` | `DEVIATION` |
| Peers | alles andere (weniger als zwei Antworten, Peers uneinig) | `INCONCLUSIVE` |

Die Gegenfrage an die Peers für `REFERENCE_DISPUTED` läuft über Schritt 3, einmal pro Instrument und für das jüngste
abweichende Datum; ihr Ergebnis gilt für alle abweichenden Zeilen des Instruments. Sie kostet nur bei einer Abweichung
Anfragen und verhindert, dass drei falsch zugeordnete lokale Konnektoren einen ehrlichen Peer sperren.

**Basistest.** Er erklärt eine Abweichung durch einen Split, den nur eine Seite eingerechnet hat. Verglichen werden nur
Tage im **selben Abschnitt zwischen zwei erfassten Splits** wie das Zeilendatum, denn nur dort ist das Verhältnis
konstant. In diesem Abschnitt gibt es mindestens **5** gemeinsame Handelstage zwischen den Konnektor-Datensätzen und
den gespeicherten `GTNET_RECEIVED`-Zeilen derselben Quelle; ihre Verhältnisse `v_i / c_i` und das der geprüften Zeile
stimmen mit ihrem Median `k` überein; `k` weicht von 1 ab; und `k` oder `1 / k` stimmt mit dem Produkt der Faktoren
(`Securitysplit.getFactor`) der letzten `j` erfassten Splits nach dem Zeilendatum überein, für irgendein `j ≥ 1`. Ein
erfasster Split 100:1 ist damit eine Basisabweichung; ein konstanter Faktor 100 ohne erfassten Split ist eine
`DEVIATION`.

**Ausweitung auf die ganze Lieferung.** Eine `DEVIATION` oder `BASIS_MISMATCH` in der Stichprobe steht fast immer für
mehr als diesen einen Tag. Der Task liest dann beim Konnektor bzw. bei den beiden bestätigenden Peers den Bereich vom
ersten bis zum letzten `GTNET_RECEIVED`-Datum dieser Quelle für das Instrument und vergleicht jede dieser Zeilen. Würde
nur der gezogene Tag ersetzt, entstünde aus einer glatten falschen Reihe eine gezackte. Gezählt wird das Instrument
einmal, unabhängig von der Zahl der Tage; eigene Prüfzeilen erhalten die zusätzlich ersetzten Tage nicht.

### 2.4 Reparatur

Eine Reparatur schreibt den **vollständigen Datensatz der bestätigenden Quelle** und nie mehr als die bestätigten
Daten.

| Zustand | Zeile war | Aktion |
|---|---|---|
| `MATCH` | `PENDING` | keine |
| `MATCH` | `REJECTED` | den bestätigenden Datensatz einfügen, falls das Datum noch fehlt: den Konnektor-Datensatz (`CONNECTOR_CREATED`, Quelle `NULL`) oder den Datensatz des ersten übereinstimmenden Peers (`GTNET_RECEIVED`, dessen Id) |
| `DEVIATION` | `PENDING` | die gespeicherte Zeile und jede andere Zeile der Ausweitung, die nicht übereinstimmt, durch den Referenz-Datensatz ihres Datums ersetzen (Konnektor: `CONNECTOR_CREATED`, Quelle `NULL`; Peers: `GTNET_RECEIVED`, Id des ersten übereinstimmenden Peers) |
| `DEVIATION` | `REJECTED` | den Referenz-Datensatz einfügen, falls das Datum noch fehlt; die Ausweitung wie oben |
| `BASIS_MISMATCH` | beides | die Zeilen der Ausweitung ersetzen, deren Abschnitt den Basistest erfüllt; kein Fehler |
| `INCONCLUSIVE`, `REFERENCE_DISPUTED` | beides | keine |

Ein Tag ohne Referenz-Datensatz bleibt unverändert.

Bedingungen, die die Reparatur gegen spätere Bearbeitungen und wiederholte Läufe absichern:

- **Compare-and-Set.** Vor dem Abruf der Referenz liest der Task `id_history_quote` und `close` der betroffenen Zeilen.
  Eine Ersetzung ist ein einziges
  `UPDATE historyquote ... WHERE id_history_quote = ? AND create_type = 7 AND id_g_net_source = ? AND close = ?` mit
  dem gelesenen Wert; für eine Prüfzeile muss dieser Wert ausserdem `delivered_value` sein. Hat ein Benutzer den Tag
  zwischenzeitlich korrigiert (`ADD_MODIFIED_USER`) oder eine andere Quelle ihn ersetzt, passt keine Zeile, und nichts
  wird geändert. Der Fehler zählt trotzdem, denn die Lieferung war falsch.
- **Einfügen in eine Lücke** verwendet `INSERT IGNORE` gegen den Unique Key `IHistoryQuote_id_Date`.
- Die Zustandsänderung der Prüfzeilen (`... WHERE check_state IN (0, 1)`) und die Datenänderung eines Instruments
  laufen in einer Transaktion, sodass ein zweiter Lauf desselben Tasks nichts mehr zu tun findet.
- Eine Ersetzung nimmt nie Daten von der eigenen Quelle der Zeile.

**Folgedaten.** Ein geändertes Datum steckt auch in kopierten und berechneten Zeilen. `HistoryquoteJpaRepositoryImpl`
zieht sie heute nur nach einer Eingabe des Benutzers nach (`updateHolidaysWeekendHistoryquotes`,
`updateCalculationByChangedHistoryquote`, `afterDelete`). Diese Schritte wandern in einen Service
`HistoryquoteFollowUpService`, den das Repository, die Reparatur und die Bereinigung aufrufen, je Instrument einmal für
alle geänderten Daten:

1. **Kopien.** Der unmittelbar auf das Datum folgende Lauf vom Typ 1 oder 6 erhält den neuen Schlusskurs. Wurde das
   Datum ersatzlos gelöscht, wird der Lauf gelöscht; bei einem Währungspaar füllt `fillMissingPeriodWithHistoryquotes`
   die Lücke aus dem verbliebenen Tag davor.
2. **Abgeleitete Instrumente.** Für jedes Instrument aus `getBySecurityDerivedLinkByIdSecurityLink` werden die
   geänderten Tage neu berechnet bzw. bei einer Löschung entfernt, danach in Abhängigkeitsreihenfolge die Instrumente,
   die darauf aufbauen.
3. **Bestände.** Für ein Wertpapier `HoldDailyTotalMarker.markDirty(idTenant, earliestChangedDate)` für jeden
   unterschiedlichen Mandanten in `hold_securityaccount_security`, der das Wertpapier oder eines der in Schritt 2
   geänderten Instrumente hält. Für ein Währungspaar `markDirty` für jeden Hauptmandanten, dazu die
   Fremdwährungsbestände: Wurden Zeilen ersetzt, wird
   `REBUILD_HOLDING_CASHACCOUNT_DEPOSIT_OUT_DATED_CURRENCY_PAIR_PRICE` eingeplant, der sie über `create_modify_time`
   findet; wurde ein Datum ersatzlos gelöscht, kann die Abfrage dieses Tasks
   (`Currencypair.getHoldCashaccountOutDatetedCurrencypairs`, Inner Join auf `historyquote`) die entfernte Zeile nicht
   sehen, daher wird stattdessen `REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT` für alle Mandanten eingeplant.

Zeilen, die ein Benutzer erfasst hat, bleiben in jedem Schritt unverändert.

### 2.5 Fehlerzählung und Sperre

Nach dem Einordnen zählt der Task pro Quelle die **verschiedenen Instrumente** mit einem Fehler, dessen `created_time`
(Empfangszeitpunkt) innerhalb der letzten 30 Tage und nach der letzten Aufhebung der Quelle liegt. Erreicht die Zahl
`gt.gtnet.fault.suspend.count`, wird die Quelle gesperrt. Beim Wert 0 wird nie automatisch gesperrt.

Tabelle `gt_net_peer_suspension` (Entity `GTNetPeerSuspension` in `grafioschtrader-common`):

```sql
CREATE TABLE IF NOT EXISTS gt_net_peer_suspension (
  id_g_net INT NOT NULL,
  suspended_time DATETIME(3) NOT NULL,
  fault_count INT NOT NULL,
  first_fault_date DATE NOT NULL,
  lifted_time DATETIME(3) NULL,
  PRIMARY KEY (id_g_net),
  CONSTRAINT FK_GtNetPeerSuspension_GNet FOREIGN KEY (id_g_net) REFERENCES g_net (id_g_net) ON DELETE CASCADE
);
```

- Ein Peer ist **gesperrt**, solange seine Zeile mit `lifted_time IS NULL` existiert.
- **Aufheben** setzt `lifted_time = NOW(3)` und ist erst möglich, wenn für den Peer keine Bereinigung mehr wartet oder
  läuft; sonst löschte sie auch Lieferungen, die nach der Aufhebung eintreffen. Die Zählung berücksichtigt danach nur
  Fehler mit `created_time > lifted_time`, sodass vor der Aufhebung empfangene Lieferungen — auch solche, deren Prüfung
  in diesem Moment noch läuft — den Peer nie erneut sperren; eine tatsächlich neue falsche Lieferung tut es.
- Eine neue Sperre eines aufgehobenen Peers aktualisiert die Zeile (`suspended_time`, `fault_count`,
  `first_fault_date`, `lifted_time = NULL`).

Wirkungen einer Sperre, alle im Applikations-Layer (die Library-Tabelle `g_net_config_entity` und ihre
Lieferanten-Abfragen bleiben unverändert):

- `BaseGTNetExchangeService` erhält `excludeSuspended(List<GNet>)`, angewendet überall dort, wo heute `excludeOwnEntry`
  in `GTNetLastpriceService` und `GTNetHistoryquoteService` angewendet wird, sowie in
  `GTNetHistoricalImportService.getEligiblePeers`.
- `LastpricePushHandler` und `HistoryquotePushHandler` quittieren einen Push eines gesperrten Peers mit einer
  angenommenen Anzahl von 0 und speichern nichts.
- `LastpriceExchangeHandler` und `HistoryquoteExchangeHandler` ignorieren in der Anfrage eines gesperrten Peers
  mitgeschickte Kurse (P2, P3, P8) und beantworten sie trotzdem — das Ausliefern von Daten an den Peer bleibt
  unberührt.
- `GTNetPriceGateService` prüft die Sperre zusätzlich unmittelbar vor dem Speichern und nimmt von einem gesperrten Peer
  nichts an. Eine Antwort, die vor der Sperre angefragt wurde und erst nach der Bereinigung eintrifft, wird damit
  verworfen.
- Die Transaktion der Sperre löscht die Pool-Zeilen des Peers (`gt_net_lastprice`, `gt_net_historyquote` mit seiner
  Id), sodass ein Hub sie ab diesem Moment nicht mehr weitergibt.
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

1. Die Pool-Zeilen des Peers löschen wie bei der Sperre (§2.5); das deckt auch den manuellen Start ab.
2. `DELETE FROM historyquote_legacy WHERE id_g_net_source = ?1`.
3. Die lokalen Instrumente mit Zeilen des Peers ermitteln:
   `SELECT DISTINCT id_securitycurrency FROM historyquote WHERE create_type = 7 AND id_g_net_source = ?1` (Named Query;
   ein Durchlauf über `historyquote`).
4. Pro Instrument:
   1. `id_history_quote` und Datum der Zeilen des Peers lesen;
   2. Ersatz für genau diese Daten über eine neue Methode
      `HistoryquoteThruConnector.fetchReplacements(S instrument, Set<LocalDate> dates)` beschaffen: den Konnektor, wenn
      brauchbar (ein Aufruf über [min, max], derselbe Einstieg wie in §2.3 Schritt 2), für die übrigen Daten die
      anderen, nicht gesperrten Lieferanten über `GTNetHistoryquoteService.fetchRecordsFromPeers`, durch die Prüfung;
      der bereinigte Peer wird nie gefragt;
   3. in einer Transaktion: die gelesenen Zeilen löschen, soweit sie noch vom Peer stammen, für die gelöschten Daten
      den Ersatz mit `INSERT IGNORE` einfügen und die Folgedaten nachziehen (§2.4).

   Scheitert der Abruf beim Konnektor, bleibt das Instrument unberührt, und der Task plant sich 6 Stunden im Voraus
   erneut ein, höchstens bis 7 Tage nach `suspended_time`; danach gilt der Ersatz als nicht beschaffbar. Bei einem
   manuellen Start ohne Sperre, oder wenn der Peer inzwischen gelöscht ist, bleibt das Instrument unberührt und steht in
   der Mail.

   Bewusst wird nicht `rebuildSecurityCurrencypairHisotry` verwendet, dessen Archivschritt die verbleibenden Zeilen
   nach `historyquote_legacy` verschieben und wieder zurückholen würde.
5. **Innertageskurse.** Für jedes Instrument mit `s_id_g_net_source = ?1` tritt der jüngste verbliebene Schlusskurs an
   die Stelle des letzten Kurses, wie es `WatchlistReport.applyLatestHistoryquote` für die Anzeige tut: `s_last` =
   Schlusskurs, `s_timestamp` = dessen Datum um 0 Uhr, die übrigen `s_*`-Felder leer, die Quelle nach der Herkunft
   dieser Zeile. Ohne historische Zeile wird `s_last` leer. Der alte Zeitstempel lässt den nächsten Abruf sofort zu.
6. Die Zusammenfassungs-Mail dieses Laufs senden (§2.7).

Daten, die weder der Konnektor noch ein anderer Peer ersetzen kann, bleiben leer und werden in der Mail mit ihren
genauen Handelstagen aufgeführt; die Historienqualitäts-Ansicht von GT zeigt sie als Lücken.

### 2.7 Admin-Mail

Über `SendMailInternalExternalService.sendMailToMainAdminInternalOrExternal(BaseConstants.SYSTEM_ID_USER, ...)`, nach
dem Muster von `HoldTableConsistencyCheckTask`, mit NLS-Schlüsseln in beiden Applikations-Bundles:

- `gt.gtnet.peer.suspended` — Betreff; Inhalt: Peer-Domain, Anzahl fehlerhafter Instrumente, bis zu 20 Fehlerzeilen
  (Instrument, Datum, gelieferter Wert, Referenzwert, Referenzquelle).
- `gt.gtnet.peer.purged` — Betreff; Inhalt: gelöschte Zeilen pro Tabelle, nachgeladene Instrumente, Daten ohne Ersatz
  pro Instrument, noch offene Instrumente. Nach einem Abbruch beschreibt jede Mail nur ihren eigenen Lauf.
- `gt.gtnet.price.disputed` — Betreff; Inhalt: je Instrument Konnektor, `urlHistoryExtend`, Datum, Wert des Konnektors
  und Wert der Peers, mit dem Hinweis, die Zuordnung des Konnektors zu prüfen. Einmal pro Lauf mit neuen
  `REFERENCE_DISPUTED`-Zeilen.

### 2.8 Admin-Ansicht

REST-Ressource `GTNetPriceCheckResource` (`/api/gtnetpricecheck`, nur `ROLE_ADMIN`):

| Methode | Pfad | Liefert |
|---|---|---|
| GET | `/` | Prüfzeilen der letzten 30 Tage ausser `MATCH`, mit Peer-Domain und Instrumentname |
| GET | `/suspension` | alle Sperrzeilen mit Peer-Domain, aktive zuerst |
| PUT | `/suspension/{idGNet}/lift` | hebt eine aktive Sperre auf; `DataViolationException`, solange eine Bereinigung des Peers wartet oder läuft |

Frontend: ein Reiter „Kursprüfungen“ in `gtnet-exchange-tabmenu.component.ts` mit einer Eltern-Komponente, die zwei
Kind-Tabellen (`TableConfigBase`) enthält: Prüfzeilen (Filter auf Zustand, standardmässig ohne `MATCH`) und Sperren mit
einem Kontextmenü-Eintrag „Sperre aufheben“ (`[contextMenuAppendTo]="'body'"`). Werte werden über `ColumnConfig` /
`DataType` formatiert, Enum-Spalten über die Backend-NLS-Schlüssel der Enum-Konstanten.

### 2.9 Konfiguration und Aufbewahrung

Globale Parameter (Applikations-Layer, Präfix `gt.`, Konstanten und Standardwerte in `GlobalParamKeyDefault`,
Zugriffsmethoden in `GlobalparametersService`, NLS-Beschreibungen in beiden Applikations-Bundles):

| Schlüssel | Typ | Standard | `input_rule` |
|---|---|---|---|
| `gt.gtnet.check.sample.percent` | int | 5 | `min:0,max:100` |
| `gt.gtnet.fault.suspend.count` | int | 3 (0 = nie automatisch sperren) | `min:0,max:50` |

Beide Namen bleiben innerhalb von `globalparameters.property_name VARCHAR(45)`.

Am Ende jedes Laufs löscht der Verifikations-Task Prüfzeilen in einem Endzustand, deren `created_time` älter als 90
Tage ist. Bleibt der Task mangels neuer Prüfzeilen aus, bleiben alte Zeilen liegen; jede Auswertung grenzt den Zeitraum
selbst ein.

### 2.10 Migration, Export und Limits (Stufe 2)

- Die beiden `CREATE TABLE IF NOT EXISTS`-Anweisungen und die beiden `globalparameters`-Zeilen gehören in das
  Flyway-Skript des Releases. Die Parameter werden mit `INSERT IGNORE` angelegt, damit eine erneute Ausführung den Wert
  eines Administrators nicht überschreibt.
- Beide Tabellen sind instanzlokale Betriebsdaten, keine Benutzerdaten: Sie kommen mit dieser Begründung in
  `ExportDefinitionCoverageTest.OMITTED_TABLES`.
- Keine der Tabellen hat einen Schreibpfad für Benutzer (`gt_net_price_check` wird nur vom System geschrieben,
  `gt_net_peer_suspension` nur von einem Administrator geändert), daher ist kein `entity_limit`-Schlüssel nötig. Die
  Checkliste des Skills `new-entity` zur Bestätigung durchgehen.
- Beide Tabellen kommen in `GTNetExportTablesGT.DELETE_ONLY_TABLES`: Der Export der GTNet-Konfiguration enthält sie
  nicht, und ein Import leert sie, weil ihre Zeilen an den Ids der ersetzten Peers hängen. Ein Import hebt damit jede
  Sperre auf. Die Tabelle aus §3.4 wird gleich behandelt. `peersRenumbered` (§1.1) löscht ausserdem wartende
  `GTNET_PEER_DATA_PURGE`-Tasks, denn ihre Entity-Id kann nach dem Import einen anderen Peer bezeichnen.

### 2.11 Tests (Stufe 2)

- Unit-Test der Einordnung aus §2.3 mit aufgezeichneten Reihen: ein übereinstimmender Schlusskurs; ein
  1:10-Basisversatz über sieben gemeinsame Tage mit erfasstem 10:1-Split (`BASIS_MISMATCH`); derselbe Versatz ohne
  erfassten Split, ein konstanter Faktor 100 und ein einziger gemeinsamer Tag (alle `DEVIATION`); zwei Splits im
  Zeitraum, von denen die Quelle nur den älteren eingerechnet hat (`BASIS_MISMATCH` in den Abschnitten davor, `MATCH`
  danach); zwei Peers auf der Seite der Lieferung gegen den Konnektor (`REFERENCE_DISPUTED`); zwei uneinige Peers und
  eine einzelne Peer-Antwort (`INCONCLUSIVE`).
- Integrationstests gegen die Testdatenbank:
  - drei direkte Fehler auf drei Instrumenten eines Peers, ohne jede `PENDING`-Zeile, erzeugen die Sperre und planen
    den Bereinigungs-Task ein;
  - offene Zeilen für 26 Instrumente: Der Task verarbeitet 25 und plant sich erneut ein;
  - 100 gespeicherte Tage mit Faktor 100 und zwei Prüfzeilen: danach 100 Konnektor-Zeilen und genau ein fehlerhaftes
    Instrument;
  - ein gelieferter Schlusskurs 1.123456789 wird trotz der Rundung auf acht Stellen ersetzt;
  - ein ersetzter Freitag eines Währungspaars ändert Samstag und Sonntag, ein ersetzter Tag eines verknüpften
    Instruments den Tag des abgeleiteten; nach einer ersatzlosen Löschung fehlt der abgeleitete Tag;
  - die Bereinigung löscht nur die `GTNET_RECEIVED`-Zeilen dieses Peers, lässt Konnektor-Zeilen derselben Daten
    unberührt, und nach einem Abbruch direkt nach der Transaktion eines Instruments beendet ein erneuter Lauf den Rest
    und meldet die nicht ersetzten Daten;
  - eine Benutzerkorrektur des Tages zwischen Konnektor-Aufruf und Reparatur bleibt erhalten; ein zweiter Lauf des
    Tasks ändert nichts mehr;
  - eine Aufhebung, während die Prüfung einer früheren Lieferung noch offen ist, sperrt den Peer nicht erneut; eine
    neue fehlerhafte Lieferung nach der Aufhebung tut es;
  - derselbe falsche Wert für denselben Tag zählt nach einer Aufhebung erneut;
  - ein Peer, dessen Kurs in `s_last` steht, wird bereinigt: `s_last` ist danach der jüngste verbliebene Schlusskurs;
  - der Push eines gesperrten Peers speichert nichts, ebenso eine Antwort, die nach der Sperre eintrifft.

---

## Stufe 3 — Sichtbare Weiterleitung und Fehlermeldungen

Mit D8 leiten nur noch AC_PUSH_OPEN-Hubs empfangene Kurse weiter. Stufe 3 macht das für ihre Bezüger sichtbar und lässt
Bezüger dem Lieferanten mitteilen, welche seiner Zeilen falsch waren.

### 3.1 Das Flag `relayed`

- `InstrumentPriceDTO` erhält `Boolean relayed`; `HistoryquoteRecordDTO` erhält `Boolean relayed` (pro Datensatz, weil
  eine Antwort eigene und weitergeleitete Tage mischt). Ab dieser Stufe wird das Feld immer als `true` oder `false`
  serialisiert; `null` beim Empfang bedeutet, dass der Lieferant älter als das Feld ist. Ältere Peers ignorieren die
  unbekannte Eigenschaft — Jackson 3 scheitert standardmässig nicht an unbekannten Eigenschaften.
- Ein Hub setzt `relayed = true`, wenn der ausgelieferte Wert einen Lieferanten hat: eine Pool-Zeile mit
  `id_g_net_source` ungleich null oder eine lokale `historyquote`-Zeile mit `create_type = 7`.
- `gt_net_price_check` erhält `relayed TINYINT(1) NOT NULL DEFAULT 0`; der Bezüger übernimmt das Flag der Lieferung in
  seine Prüfzeilen (`null` zählt als `false`). `acceptPeerHistoryquotes` erhält die DTOs und sieht das Flag deshalb pro
  Datum.
- Eine Pool-Zeile stammt immer aus eigenen Daten ihres Lieferanten (§1.4); der Pool speichert das Flag nicht.
- `fetchRecordsFromPeers` (§2.3) ignoriert Datensätze mit `relayed = true`. Die Grenze von einem
  AC_PUSH_OPEN-Lieferanten pro Vergleich bleibt nur für Lieferanten bestehen, die `null` senden.

### 3.2 Getrennte Zählung für weitergeleitete Fehler

Fehler auf weitergeleiteten Daten zählen in einer eigenen Zählung mit der Schwelle `3 × gt.gtnet.fault.suspend.count`;
der Wert 0 schaltet auch sie aus. Ein Peer wird gesperrt, wenn eine der beiden Zählungen ihre Schwelle erreicht. Ein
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

Payload `PriceFaultNoticeMsg` (`grafioschtrader-common`, `gtnet.model.msg`), höchstens `MAX_ENTRIES = 200` Einträge.
Die Enums reisen als `String`, weil Jackson sonst die ganze Meldung eines neueren Peers mit einem unbekannten Wert
abweist; der Empfänger verwirft nur den Eintrag, dessen Wert er nicht kennt:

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

Der Verifikations-Task sendet einmal pro Lauf und pro Peer eine Meldung mit den noch nicht gemeldeten `DEVIATION`- und
`FAULT_DIRECT`-Zeilen dieses Peers — weitergeleitet oder nicht, damit auch ein Peer mit defektem Konnektor davon
erfährt. `gt_net_price_check` erhält dafür `notified_time DATETIME NULL`, gesetzt nach der Quittung. Mehr als 200
Zeilen und nicht zugestellte Meldungen folgen in späteren Läufen; gemeldet werden nur Zeilen, die höchstens 7 Tage alt
sind, sodass auch ein Peer ohne diesen Code nicht dauerhaft angefragt wird. Die Quittung bestätigt den Empfang, nicht
die Übernahme; eine doppelt zugestellte Meldung ist unschädlich (§3.4).

### 3.4 Behandlung einer empfangenen Meldung

Tabelle `gt_net_price_fault_notice` (Entity `GTNetPriceFaultNotice`, instanzlokal, wie die Tabellen der Stufe 2 vom
Benutzerexport ausgenommen):

```sql
CREATE TABLE IF NOT EXISTS gt_net_price_fault_notice (
  id_gt_net_price_fault_notice INT NOT NULL AUTO_INCREMENT,
  id_g_net_reporter INT NOT NULL,
  id_g_net_source INT NOT NULL,
  id_securitycurrency INT NULL,
  id_gt_net_instrument INT NULL,
  price_kind TINYINT NOT NULL,
  price_date DATE NOT NULL,
  price_time DATETIME NOT NULL,
  served_value DOUBLE(22,8) NOT NULL,
  received_time DATETIME(3) NOT NULL,
  PRIMARY KEY (id_gt_net_price_fault_notice),
  UNIQUE KEY UK_GtNetPriceFaultNotice_Local (id_g_net_reporter, id_securitycurrency, price_kind, price_date,
    price_time, id_g_net_source, served_value),
  UNIQUE KEY UK_GtNetPriceFaultNotice_Pool (id_g_net_reporter, id_gt_net_instrument, price_kind, price_date,
    price_time, id_g_net_source, served_value),
  CONSTRAINT CK_GtNetPriceFaultNotice_Instrument
    CHECK ((id_securitycurrency IS NULL) <> (id_gt_net_instrument IS NULL)),
  KEY IX_GtNetPriceFaultNotice_Received (id_g_net_reporter, received_time),
  CONSTRAINT FK_GtNetPriceFaultNotice_Reporter FOREIGN KEY (id_g_net_reporter) REFERENCES g_net (id_g_net)
    ON DELETE CASCADE
);
```

Eine Zeile beschreibt den Kurs, den diese Instanz **gespeichert** hat, nicht den Wortlaut der Meldung: `served_value`,
`id_g_net_source` und `price_time` stammen aus der gefundenen Kurszeile. `price_time` ist für `LAST` der Zeitstempel
des Kurses, für `HISTORICAL` das Datum um 0 Uhr. Zwei leicht verschieden gerundete Meldungen zum selben Kurs treffen
sich dadurch, und derselbe Wert eines anderen Lieferanten oder Zeitpunkts bleibt getrennt.

`PriceFaultNoticeHandler` (Applikations-Layer):

1. **Umfang.** Ein `HISTORICAL`-Eintrag setzt einen angenommenen `HISTORICAL_PRICES`-Austausch mit dem Melder voraus,
   ein `LAST`-Eintrag einen `LAST_PRICE`-Austausch (`AbstractGNetMessageHandler.hasExchangeGrant`). Eine Meldung mit
   mehr als `MAX_ENTRIES` Einträgen wird quittiert und verworfen, ebenso ab der elften Meldung eines Melders pro
   UTC-Tag, gezählt über seine gespeicherten `g_net_message`-Zeilen mit Code 65. Das begrenzt auch Einträge, die keine
   Hinweiszeile hinterlassen.
2. **Die ausgelieferte Zeile finden**: `gt_net_historyquote` / lokale `historyquote` für das Datum, `gt_net_lastprice`
   / `securitycurrency` für den Zeitstempel, deren Wert innerhalb einer relativen Toleranz von 1e-6 `deliveredValue`
   entspricht. Kein Treffer — die Zeile ist weg oder wurde durch einen neueren Wert ersetzt — → den Eintrag ignorieren;
   ein korrigierter Wert wird nie angetastet.
3. **Eigene Daten** (Zeile ohne Lieferant) → nur protokollieren. Der eigene Konnektor ist die vertrauenswürdige Quelle
   der Instanz.
4. **Den Hinweis speichern** mit `INSERT IGNORE`. Eine wiederholte Meldung desselben Melders zum selben Kurs zählt
   einmal und löst die folgenden Schritte nicht aus.
5. **Lokale `historyquote`-Zeile** mit Lieferant `S` → zusätzlich eine `PENDING`-Prüfzeile für `S` schreiben, damit die
   Instanz das Datum im nächsten Lauf von `GTNET_PRICE_VERIFICATION` mit ihrem eigenen Konnektor oder ihren Peers prüft
   (§2.3); die Reparatur folgt §2.4. Gibt es für den Wert schon eine Zeile im Zustand `MATCH` oder `INCONCLUSIVE`, wird
   sie wieder `PENDING`.
6. **Pool-Zeile** mit Lieferant `S` → bei einem einzelnen Hinweis wird nichts gelöscht. Liegen innerhalb von 30 Tagen
   Hinweise von **zwei verschiedenen Meldern** zu derselben Kurszeile vor (Instrument, Art, Datum, Zeitstempel,
   Lieferant und Wert), wird die Pool-Zeile mit genau diesen Bedingungen gelöscht. Nur wenn dieses `DELETE` eine Zeile
   trifft, wird in derselben Transaktion eine Prüfzeile `DEVIATION` für `S` geschrieben; zwei gleichzeitige Meldungen
   ergeben so einen Fehler. `created_time` ist der Zeitpunkt des ersten Hinweises. Eine Lieferung von vor einer
   Aufhebung kann dabei nicht zählen, weil die Sperre alle Pool-Zeilen des Lieferanten gelöscht hat.

Ein einzelner Peer kann daher weder den Pool eines Hubs leeren noch einem Lieferanten allein einen Fehler anrechnen.
Hinweise, die älter als 30 Tage sind, löscht der Verifikations-Task zusammen mit den Prüfzeilen aus §2.9.

### 3.5 Tests (Stufe 3)

- Zwei-Peer-Szenario ohne Spring-Kontext in der bestehenden Suite `--gtnet-app`: Peer A pusht einen korrekten
  Schlusskurs für ein fremdes Instrument in den Pool von Peer B (setzt die Referenz), danach einen Schlusskurs mit
  Faktor 100 (von der Prüfung abgelehnt), danach einen plausiblen, aber falschen Schlusskurs (angenommen); die
  Meldungen zweier Bezüger lassen B die Pool-Zeile löschen, die Meldung eines einzelnen Bezügers nicht. Die Bezüger
  sind zwei `SyntheticPeer` mit eigener Freigabe, wie in `GTNetAppHistoryquoteExchangeTest`.
- Ausgelieferte Datensätze tragen `relayed = true` für Pool-Zeilen und `false` für die Zeilen des eigenen Konnektors
  des Hubs; ein Lieferant ohne das Feld wird als `null` behandelt.
- Test der Zwei-Melder-Regel gegen die Testdatenbank: eine wiederholte Meldung desselben Melders; zwei Meldungen mit
  `100` und `100.0000001` zum selben Kurs (zählen zusammen); derselbe Wert zuerst von `S1`, dann von `S2` geliefert und
  je einmal gemeldet (nichts wird gelöscht).
- Ein Test liest mit dem von Spring konfigurierten `ObjectMapper` ein DTO mit einer unbekannten Eigenschaft und eine
  Meldung mit einem unbekannten Enum-Namen. Zwei gleich alte Instanzen belegen die Verträglichkeit mit älteren Peers
  nicht.

---

## Akzeptierte Einschränkungen

- Abweichungen unterhalb der Verifikationstoleranz und Intraday-Abweichungen unterhalb der Soft-Schwelle werden nicht
  erkannt.
- Intraday-Kurse werden nicht stichprobenartig geprüft (D9). Ein falscher Intraday-Wert in `securitycurrency` bleibt
  bis zum nächsten Update oder bis zur Bereinigung seines Lieferanten bestehen.
- Eine falsche historische Zeile, die die Prüfung angenommen hat, wird nur gefunden, wenn sie in die Stichprobe fällt.
  Die Stichprobe ist Abschreckung und Messung, keine Garantie.
- Die Verifikation über Peers kann von einem Betreiber, der zwei zugelassene Peers kontrolliert, überstimmt werden. Die
  Verifikation über den eigenen Konnektor nicht. Die manuelle Annahme von Handshakes und Datenanfragen bleibt die
  Abwehr gegen diesen Fall. Zwei Peers, die denselben falschen Anbieter benutzen, bestätigen einander ebenfalls.
- Beim Import über GTNet kann auch die Zuordnung des Konnektors (`urlHistoryExtend`) vom selben Peer stammen wie die
  Kurse. Zeigt sie auf das falsche Papier, stimmen Konnektor und Lieferung überein, und die Verifikation findet nichts.
- Ein Tag, den der Lieferant nur als aufgefüllten, importierten oder vom Benutzer erfassten Kurs kennt, fehlt in seiner
  Lieferung und bleibt beim Bezüger eine Lücke, die die Historienqualität anzeigt.
- Wird ein gesperrter Peer gelöscht und neu aufgenommen, ist die Sperre weg; die Aufnahme ist wieder eine Entscheidung
  des Administrators.
- Bis Stufe 3 sammelt ein Pool-Hub die Fehler seiner Quellen bei seinen Bezügern.
- Ein Import der GTNet-Konfiguration hebt alle Sperren auf und löscht die Prüfzeilen (§2.10).
- Vor Stufe 1 empfangene Zeilen tragen `CONNECTOR_CREATED` ohne Lieferant und sind nicht pro Peer bereinigbar.
- Eine echte Kursbewegung jenseits des harten Faktors bei einem Instrument ohne Konnektor und ohne zwei
  übereinstimmende Peers bleibt abgelehnt, und die Historie des Instruments endet am Vortag. Mit brauchbarem Konnektor
  lädt derselbe Lauf den Tag und die folgenden von dort. Der Benutzer kann den Kurs als `ADD_MODIFIED_USER` erfassen.
- Reihen, die null erreichen oder durchqueren (Zinssätze), können nicht über GTNet bezogen werden; solche Instrumente
  brauchen einen eigenen Konnektor.
- Die Pool-Daten eines Hubs für fremde Instrumente werden nur indirekt über seine Bezüger verifiziert.

## Ausserbetriebnahme

Bevor diese Spezifikation gelöscht wird, erhält die GTNet-Seite des gt-user-manual einen Abschnitt über die
Kursprüfungen, den Reiter „Kursprüfungen“, Sperre und Aufhebung, die Regel, dass eine AC_OPEN-Instanz nur Daten ihres
eigenen Konnektors weitergibt, sowie die obigen Einschränkungen (Skill `update-user-manual`).
