# Reparaturen aus dem GTNet: Wertpapierzustand und geordnete Wertpapieraktionen

**Code baseline:** backend 0.41.1, highest Flyway script `V0_41_1__instrument_defect_cause.sql` (test copy
`V32__instrument_defect_cause.sql`).

## 1. Ziel

Wer in einer Installation einen Instrumentdefekt repariert hat, soll diese Arbeit den anderen Installationen ersparen.
Der Dialog «Defekte korrigieren» bietet heute neue Konnektoren und das Ende eines Wertpapiers an, die Spalte «Lösung»
nennt zusätzlich fehlende Wertpapieraktionen. Zwei Dinge fehlen:

- **Teil A, Wertpapierzustand:** Ein GTNet-Datensatz fragt viele Wertpapiere mit einer Anfrage ab und liefert auch den
  Handelsplatz, die Ausschüttungshäufigkeit und die Markierung «ohne Kursdaten». Handelsplatz und Konnektor werden nur
  gemeinsam übernommen.
- **Teil B, Wertpapieraktionen mit Transaktionen:** Fusionen und Abspaltungen lassen sich wie ISIN-Änderungen als Kette
  erfassen, und jeder Mandant führt die ihn betreffende Kette in der richtigen Reihenfolge Schritt für Schritt aus.

Ausgetauscht wird der **aktuelle Zustand** eines Wertpapiers und die **Bedingungen** einer Wertpapieraktion, nie ein
Defekt und nie eine Transaktion.

## 2. Ausgangslage im Code

| Baustein | Stand |
|---|---|
| `SecurityActionPeerService` | fragt den Datensatz `security-action` für alle defekten Titel ab, `checkDefective` vor jeder Suche und `checkAll` wöchentlich (Task 59) |
| `ConnectorProposalService.search` | Task 63; fragt je Titel über `DefectSuggestionService.askPeers` die Wertpapier-Suche aller Instanzen ab, prüft Konnektoren und speichert `ConnectorProposalResult` als JSON in `securitycurrency_connector_proposal.result_json`, 30 Tage gültig |
| `PeerListing` | was eine andere Instanz über den Titel sagt: Domain, aktiv bis, letzter Kurs, ersetzt |
| `EndEvaluation` | reine Beurteilung der gemeldeten Enden mit `TOLERANCE_DAYS` = 7 |
| `DefectSolutionKind` | `SECURITY_ACTION`, `END`, `CONNECTOR`, `HINT` in der Reihenfolge der Bevorzugung |
| `PUT /api/security/connectors` | speichert je Titel ein `ConnectorCorrection` (drei Konnektoren, Ende) über das normale Speichern |
| `SecurityGtnetLookupDTO` | enthält MIC und Ausschüttungshäufigkeit, aber keine Markierung ohne Kursdaten; eine Anfrage je Titel und Instanz |
| `SecurityActionHintRecordingService` | erfasst angekreuzte ISIN-Änderungen und die darauf folgenden im Hintergrund; Fusionen und Abspaltungen nur über das Formular |
| `MergerApplyService`, `SpinOffApplyService` | Vorschau mit `planVersion` und Entscheid je Depot; die Fusion kennt `BOOK`, `LINK`, `SKIP`, die Abspaltung `BOOK`, `SKIP` |
| `SecurityActionService.applySecurityAction` | führt eine ISIN-Änderung ohne Vorschau aus und übernimmt eigene Buchungen, die `IsinChangePairDetector` erkennt |
| `SecurityActionSupport.requireEarlierActionsApplied` | verweigert einen Schritt, solange ein früherer Schritt der Kette den Mandanten betrifft und nicht ausgeführt ist |

## 3. Entscheide

| Nr. | Entscheid |
|---|---|
| D1 | Der Datensatz heisst `security-state`, Version 1, und gehört zur vorhandenen Austauschart `SECURITY_METADATA`. Ein eigener Schalter brächte dem Administrator nichts, weil die Wertpapier-Suche fast dieselben Angaben schon unter dieser Art liefert. |
| D2 | Reihenfolge der Lösungen: Wertpapieraktion, Ende, ohne Kursdaten, Handelsplatz mit Konnektor, Konnektor, Hinweis. |
| D3 | Nichts wird ohne Häkchen eines Berechtigten übernommen. Ende, Markierung, Handelsplatz und Wertpapieraktion wirken auf alle Mandanten und verlangen einen Administrator. |
| D4 | GT prüft jeden Vorschlag selbst. Eine Meldung ist nie der Beweis, auch nicht zwei gleiche: Eine Installation kann die Kopie einer anderen sein. |
| D5 | Widersprechen sich Instanzen, erscheinen alle Werte mit ihrer Herkunft und keiner ist vorgewählt. |
| D6 | Ein Unterschied ohne Defekt wird nicht gemeldet. Handelsplatz, Häufigkeit und Konnektor dürfen je Installation verschieden sein. |
| D7 | Die Suche braucht keine neue Tabelle und keine Migration; das Ergebnis bleibt im vorhandenen JSON. |
| D8 | Ein Mandant bestätigt jeden Schritt einer Kette einzeln anhand der Vorschau. Jeder Schritt ist eine eigene Datenbank-Transaktion; eine halb ausgeführte Kette ist ein gültiger Zustand. |
| D9 | Einen Widerspruch zwischen erfassten und gemeldeten Aktionen löst GT nicht selbst. Es zeigt die nötigen Schritte und wer sie ausführen muss. |

## 4. Teil A: Datensatz `security-state`

### 4.1 Vertrag

`grafioschtrader-common/.../gtnet/model/SecurityStateDatasetV1`:

```java
public static final GNetDataset<Query, Answer> DATASET = new GNetDataset<>("security-state", 1,
    GTNetExchangeKindType.SECURITY_METADATA, Query.class, Answer.class);

public record Query(List<Listing> listings) {}
public record Listing(String isin, String currency) {}
public record Answer(List<State> states) {}

@JsonInclude(JsonInclude.Include.NON_NULL)
public record State(String isin, String currency, String mic, LocalDate activeToDate, LocalDate lastPriceDate,
    String distributionFrequency, Boolean noPriceData, LocalDate noDataSince, LocalDate noTradingSince,
    Boolean replaced, List<Feed> feeds) {}

@JsonInclude(JsonInclude.Include.NON_NULL)
public record Feed(String use, String family, String urlExtension, String domainUrl, String regexUrlPattern,
    Boolean failing) {}
```

| Feld | Bedeutung |
|---|---|
| `mic` | `Stockexchange.mic` des Titels |
| `lastPriceDate` | jüngster gespeicherter Schlusskurs ohne aufgefüllte Tage (`HistoryquoteCreateType.FILLED_NON_TRADE_DAY`) |
| `distributionFrequency` | Name aus `DistributionFrequency` |
| `noPriceData`, `noDataSince`, `noTradingSince` | Zeile in `bankrupt_security`; ihre Notiz wird nicht übertragen, weil sie Personen oder Instanzen nennen kann |
| `replaced` | für den Titel ist eine ISIN-Änderung oder Fusion erfasst; die Bedingungen liefert `security-action` |
| `feeds` | je Verwendung (`HISTORY`, `INTRADAY`, `DIVIDEND`) höchstens ein Eintrag, Aufbau wie `ConnectorHint` |
| `failing` | der Fehlerzähler der Verwendung hat die Grenze erreicht, ab der GT den Konnektor als Defekt führt |

Schlüssel ist ISIN und Währung. Datenbank-IDs, Namen, Notizen, Mandanten, Bestände und Transaktionen kommen nicht vor.

### 4.2 Lieferant

`SecurityStateDatasetProvider implements IGNetDatasetProvider<Query, Answer>`:

- `entryCount` ist die Zahl der angefragten Paare; damit gilt die Grenze der Austauschart.
- Alle Titel werden mit **einer** Abfrage gelesen, ebenso Markierungen, letzte Kursdaten und erfasste Aktionen. Die
  Einzelabfragen von `SecurityLookupHandler.toDTO` sind für viele Titel ungeeignet.
- Private Titel, abgeleitete Instrumente und unbekannte Paare fehlen in der Antwort ohne Unterschied.
- Einen Konnektor mit API-Schlüssel nennt der Lieferant; der Schlüssel selbst verlässt die Installation nie.

### 4.3 Abfrage

`SecurityStatePeerService.ask(Collection<Security>)` liefert `Map<Integer, List<PeerListing>>` und folgt dem Ablauf von
`SecurityActionPeerService`: ein `GNetDatasetSession` pro Lauf mit höchstens fünf Minuten, `client.batchSize(supplier)`
Titel je Anfrage, Halbierung bei `Scope.SIZE`, Fehler einer Instanz beenden nur deren Teil. Der Aufruf geschieht
ausserhalb einer Transaktion.

`ConnectorProposalService.search` fragt damit einmal vor der Schleife alle Titel ab, gleich nach
`actionPeerService.checkDefective(ids)`. Die Wertpapier-Suche je Titel entfällt, sobald mindestens eine Instanz
`security-state` anbietet; ohne eine solche Instanz bleibt `DefectSuggestionService.askPeers`. Das Aufklappen eines
einzelnen Defekts benutzt weiterhin die Wertpapier-Suche.

`PeerListing` erhält die Felder `mic`, `distributionFrequency`, `noPriceData`, `noDataSince`, `noTradingSince` und
`feeds` mit den hier zugeordneten Konnektoren. Ein älteres gespeichertes Ergebnis liest sie als null und schlägt deshalb
nichts Zusätzliches vor.

Die Zuordnung eines Konnektors steht heute als private Methode `findLocalConnector` in `GTNetSecurityLookupService`. Sie
wird in eine eigene Klasse `PeerConnectorMatcher` herausgelöst, die beide Wege benutzen.

### 4.4 Prüfung der Antwort

Ein Zustand wird ganz verworfen, wenn das Paar nicht angefragt wurde, mehrfach vorkommt oder die Liste der Konnektoren
länger als drei ist. Ein einzelnes Feld gilt als nicht gemeldet, wenn sein Enum-Name unbekannt ist, sein Datum vor
`GlobalConstants.OLDEST_TRADING_DAY` liegt oder `lastPriceDate` in der Zukunft liegt. Ein Konnektor, den diese
Installation nicht hat oder der dort `failing` ist, wird nicht als Adresse verwendet.

### 4.5 Vorschlag «ohne Kursdaten»

Neue Lösungsart `NO_PRICE_DATA`, nur für einen Administrator. Sie wird angeboten, wenn alle Bedingungen gelten:

1. Mindestens eine Instanz meldet `noPriceData`, und keine meldet den Titel als `replaced` oder beendet.
2. Die eigene Suche hat keinen geeigneten historischen Konnektor gefunden, das heisst jede `ConnectorOption` hat ein
   `problem` oder die Liste ist leer, und es gibt keine Option nach 4.6.
3. Der Titel hat gespeicherte Kurse; `BankruptSecurityJpaRepositoryImpl` verlangt einen Ausgangskurs.

| Beurteilung | Bedingung | vorgewählt |
|---|---|---|
| `NO_PRICE_CONFIRMED` | der letzte eigene Kurs und `noDataSince` liegen höchstens `TOLERANCE_DAYS` auseinander | ja |
| `NO_PRICE_LATER_PRICES` | eine andere Instanz nennt einen späteren `lastPriceDate` | nein |
| `NO_PRICE_DIFFERENT_DATES` | `noDataSince` der Instanzen oder der letzte eigene Kurs weichen stärker ab, oder kein Datum gemeldet | nein |

Gespeichert wird ein `BankruptSecurity` über `BankruptSecurityJpaRepository.saveOnlyAttributes` mit dem gewählten
`noDataSince`, dem gemeldeten `noTradingSince`, sofern alle Instanzen dasselbe nennen, und ohne Notiz. Ein Titel, den
niemand hält und der beendet werden kann, bekommt das Ende statt der Markierung (D2).

### 4.6 Vorschlag «Handelsplatz mit Konnektor»

Neue Lösungsart `LISTING`, nur für einen Administrator. Der Defekt eines historischen oder Innertag-Konnektors hat oft
seine Ursache im Handelsplatz: Der Titel wird dort nicht mehr gehandelt, und kein Konnektor kann dafür Kurse liefern.

Ablauf in der Suche, wenn eine Instanz einen anderen `mic` als den eigenen meldet und für den eigenen Handelsplatz kein
empfohlener Konnektor gefunden wurde:

1. Der gemeldete MIC wird einem lokalen `Stockexchange` zugeordnet. Ohne eindeutigen Treffer gibt es keinen Vorschlag;
   GT legt keinen Handelsplatz an.
2. Der neue Handelsplatz muss dieselbe Eigenschaft `noMarketValue` haben wie der bisherige. Der Wechsel zwischen beiden
   Arten ist für benutzte Titel gesperrt (`isStockexchangeCategoryLocked`).
3. `SecurityLookupService.deliveringConnectors` läuft mit einer losgelösten Kopie des Titels auf dem neuen Handelsplatz
   und den gemeldeten Adressen als `KnownAddress`.
4. `ConnectorRanking` ordnet das Ergebnis mit den Handelstagen und der Zuverlässigkeit des **neuen** Handelsplatzes. Es
   gelten dieselben Schwellen wie sonst: mehr als `SAME_LISTING_PERCENT` Abweichung von den gespeicherten Kursen
   schliesst einen Konnektor aus.

Die Option enthält Handelsplatz und Konnektoren als eine Einheit: `ListingOption(mic, stockexchangeName, history,
intraday, sourceDomains, problem)`. Ein Handelsplatz ohne liefernden historischen Konnektor wird nicht angeboten, und
der Dialog kann keinen der beiden Teile einzeln übernehmen. Vorgewählt ist die einzige Option, wenn ihr historischer
Konnektor `confirmed` ist und keine Instanz mit funktionierendem historischem Konnektor einen dritten MIC meldet.

Für den Innertag-Konnektor gilt: Findet die Suche einen für den neuen Handelsplatz, wird er mit gesetzt. Findet sie
keinen, bleibt das Feld leer und erscheint nachher als eigener Defekt; der alte Konnektor zeigt auf den alten
Handelsplatz.

Das Speichern lädt die Kursreihe neu, weil sich der historische Konnektor ändert. `historyquote_legacy` bewahrt die
bisherigen Kurse und ergänzt Tage, die der neue Konnektor nicht liefert.

### 4.7 Ausschüttungshäufigkeit

Ein fehlender Dividenden-Konnektor ist nur ein Defekt, solange die Häufigkeit ungleich `DF_NONE` ist
(`SecuritycurrencyDefect.findDistributingWithoutDividendConnector`). In der Zeile des Dividenden-Konnektors erscheint
darum eine weitere Option «Ausschüttungshäufigkeit: …», wenn eine Instanz eine andere Häufigkeit meldet.

- Meldet sie `DF_NONE`, wird die Option nur angeboten, wenn der Titel in den letzten 24 Monaten keine gespeicherte
  Dividende hat und kein geprüfter Konnektor eine liefert. Sie ist dann vorgewählt, falls keine Instanz widerspricht.
- Meldet sie eine andere Ausschüttung, wird die Option angeboten und nie vorgewählt; der Defekt bleibt bestehen, bis ein
  Konnektor gesetzt ist.
- Ein Coupon einer Anleihe folgt derselben Häufigkeit (`SecurityJpaRepository.getPossibleMissingDivInterestByFrequency`
  prüft daran fehlende Zinsen). Für direkte Anleihen gibt es die Option deshalb nicht.

Wer den Titel bearbeiten darf, darf die Option speichern; andere erzeugen einen Änderungsvorschlag.

### 4.8 Speichern

`ConnectorCorrection` erhält die optionalen Teile `listing` (MIC, historischer Konnektor als Pflicht, Innertag-Konnektor
optional), `noPriceData` (`noDataSince`, `noTradingSince`) und `distributionFrequency`. Je Titel ist nur eine dieser
Kombinationen erlaubt: Ende allein, Markierung allein, `listing` mit optionalem Dividendenteil, oder einzelne
Konnektoren mit optionalem Dividendenteil. Alles andere weist die Bean-Validation zurück.

Der Server liest das gespeicherte Suchergebnis und akzeptiert Handelsplatz, Markierung und Häufigkeit nur, wenn sie dort
als Option stehen und das Ergebnis noch gültig ist. Er prüft vor dem Speichern erneut, was sich seither ändern konnte:
Rechte, ISIN, Währung und bisheriger Handelsplatz des Titels.

### 4.9 Oberfläche

- `DefectSolutionKind` und die Spalte «Lösung» erhalten `NO_PRICE_DATA` («Als ohne Kursdaten markieren») und `LISTING`
  («Handelsplatz {{mic}} mit neuem Konnektor»).
- Der Dialog zeigt für beide je eine Zeile vor den Konnektoren des Titels, nach dem Muster der Endzeile (`toEndRow`,
  `toCorrectionRows` in `connector-proposal.ts`). Ist eine solche Zeile gewählt, sind die betroffenen Konnektorzeilen
  nicht wählbar und zeigen `CONNECTOR_NOT_NEEDED`.
- Die Regel, welche Zeilen sich ausschliessen, liefert der Server je Zeile als Liste der ersetzten Felder. Das Frontend
  wertet nur diese Liste aus.
- Alle neuen Texte stehen in `grafioschtrader-common`, deutsch und englisch.

## 5. Teil B: Wertpapieraktionen mit Transaktionen

### 5.1 Bedingungen über das GTNet

Der Datensatz `security-action` bleibt unverändert. Er liefert Datum, Verhältnis, Barbetrag, Bruchteilskurs und die
Aufteilung der Anschaffungskosten. `SecurityActionStep` kürzt Verhältnisse beim Erzeugen, darum gelten 100 zu 10 und 10
zu 1 als dieselben Bedingungen.

Die steuerliche Behandlung in Deutschland (`mergerTaxTreatmentDe`, `taxTreatmentDe`, `costAllocationDe`) reist nicht,
weil jede Installation sie selbst festlegt. Eine Fusion mit Nachfolger wird mit `UNDETERMINED` vorbelegt, eine reine
Barabfindung ohne Behandlung. Bei einer Abspaltung ist sie Pflicht (`SpinOffActionService.validateDistribution`); der
Administrator wählt sie im Dialog. Quelle der Aufteilung und Notiz sind freie Texte und reisen ebenfalls nicht.

### 5.2 Kette erfassen

`SecurityActionChainService.consecutiveIsinChanges` wird zu `consecutiveSteps` erweitert. Der Weg beginnt beim nächsten
fehlenden Schritt eines Falls im Zustand `READY` und nimmt einen Schritt auf, wenn er vollständig ist:

| Schritt | vollständig, wenn |
|---|---|
| `ISIN_CHANGE` | Nachfolger, Währung und Verhältnis bekannt, Währung unverändert |
| `MERGER` | Barbetrag ohne Verhältnis, oder Nachfolger mit Währung und Verhältnis |
| `SPIN_OFF` | jedes Ziel mit ISIN, Währung, Verhältnis und Aufteilung; die steuerliche Behandlung darf fehlen |
| `SPLIT`, `REVERSE_SPLIT`, `NAME_CHANGE` | nie; der Weg endet davor und der Fall bleibt in der Liste |

Schritte liegen in der Reihenfolge ihres Datums. Eine Abspaltung ändert den Titel nicht, der Weg läuft danach beim
selben Titel weiter; eine Fusion nur gegen Bargeld beendet ihn. Ein Datum nach heute, eine offene
`SecurityActionQuestion` oder ein privater Nachfolger beendet den Weg vor diesem Schritt.

`SecurityActionHintRecordingService.recordIsinChange` wird zu `recordStep` und verzweigt nach der Art des Schritts:

- Fusion: `MergerActionService.lookUpSuccessor` und danach `record`,
- Abspaltung: je Ziel `SpinOffActionService.previewChild` und danach `record`,

beide innerhalb von `SecurityActionHintService.recordFromCase`. Nachfolger und Ziele, die hier fehlen, sucht der
vorhandene `SuccessorSecurityProposer` bei den Datenanbietern vor der Transaktion. Findet er nichts, scheitert dieser
Schritt mit seinem Grund, und alle früheren bleiben erfasst. Eine Fusion oder Abspaltung kopiert nie den alten Titel,
weil der Nachfolger ein anderes Unternehmen sein kann.

Die Aufgabe `SECURITY_ACTION_RECORD_ISIN_CHANGE` behält ihren Zahlenwert und bekommt den Namen
`SECURITY_ACTION_RECORD_STEP`, im TypeScript-Gegenstück und in den Texten im selben Commit. Die Angabe `Seen` in der
Aufgabe erhält zusätzlich die gewählten steuerlichen Behandlungen. Eine wartende Aufgabe im bisherigen Format ohne
diesen Teil bleibt lesbar.

### 5.3 Dialog für den Administrator

`security-action-hint-record-dialog.component.ts` zeigt eine Zeile je Schritt statt je ISIN-Änderung: Art, Datum, alter
und neuer Titel, Verhältnis, Barbetrag, Herkunft und die steuerliche Behandlung als Auswahl.

- Ein Schritt ist nur zusammen mit allen Schritten davor wählbar, wie heute bei den ISIN-Änderungen.
- Eine Abspaltung ohne Behandlung ist erst wählbar, wenn der Administrator je Ziel eine wählt. Bei einer Fusion darf sie
  leer bleiben.
- Bevor er speichert, sieht der Administrator je Schritt, wie viele Mandanten den Titel an diesem Tag hielten
  (`SecurityActionSupport.affectedTenants`), ohne deren Namen.

### 5.4 Drei Fälle je Mandant

| Fall | Erkennung | Verhalten |
|---|---|---|
| nichts gehalten | `SecurityActionService.affectsTenant` ist falsch | der Mandant sieht die Aktion nicht und muss nichts buchen |
| gehalten, noch nicht gebucht | Bestand am Vortag, keine eigenen Buchungen erkannt | Vorschau mit `BOOK`; gebucht wird nach der Bestätigung |
| selbst gebucht | ISIN-Änderung: `IsinChangePairDetector.detect`; Fusion: `MergerApplyService.recognize`; Abspaltung: 5.5 | Vorschau mit `LINK`; GT verknüpft die eigenen Buchungen und ändert deren Beträge nicht |

Hat kein Mandant den Titel gehalten, endet er mit dem Erfassen (`endOldSecurityWithoutHoldings`), und die Kette ist für
die Installation erledigt. Das ist der häufigste Fall bei defekten Titeln.

### 5.5 Eigene Buchungen einer Abspaltung verknüpfen

`SpinOffPreviewDto.Decision` erhält `LINK`. `SpinOffApplyService` erkennt je Depot die eigenen Buchungen, wenn für
**jedes** Ziel genau ein Kauf (`ACCUMULATE`) in `candidates(...)` vorkommt, der

- am Ex-Tag oder in den zehn Tagen danach liegt,
- die Stückzahl des Anspruchs trifft, höchstens eine Einheit weniger für einen bar abgegoltenen Bruchteil,
- weder mit einer anderen Buchung verbunden ist noch zu einer Wertpapieraktion oder einem Depotübertrag gehört.

Dazu darf je Depot ein Verkauf und Rückkauf der Muttergesellschaft gehören, wenn beide am selben Tag mit gleicher
Stückzahl gebucht sind. Fehlt ein Ziel oder passt mehr als ein Kauf, wird `SKIP` vorgeschlagen und der Mandant
entscheidet.

`LINK` setzt nur `id_security_action_app`; `security_action_role` bleibt leer und unterscheidet die eigenen Buchungen
von denen des Systems. `SpinOffApplyService.reverse` löscht wie bisher nur Buchungen mit Rolle und entfernt bei den
übrigen die Verknüpfung. Die Vorschau weist darauf hin, dass die Anschaffungskosten der Muttergesellschaft unverändert
bleiben, wenn nur die Käufe der Ziele gebucht sind.

### 5.6 Vorschau der ISIN-Änderung

`GET /api/securityaction/{id}/isinchange/preview` liefert je Depot Stückzahl, neue Stückzahl, Bruchteil, Kurs mit Quelle
und Datum (`findPairPrice`), erkannte eigene Buchungen, die Zahl der Transaktionen nach dem Aktionstag, die zum neuen
Titel wechseln, und eine `planVersion`. `POST /{id}/apply` prüft eine mitgegebene `planVersion` unter der Sperre und
antwortet bei einer Abweichung mit demselben Konflikt wie Fusion und Abspaltung. Ohne `planVersion` verhält sich der
Aufruf unverändert.

Berechnung und Ausführung benutzen dieselbe Plan-Methode. Heute rechnet `applySecurityAction` und schreibt in einem Zug;
die Berechnung wird dafür in einen eigenen Schritt ohne Schreibzugriff herausgelöst.

### 5.7 Kette ausführen

`GET /api/securityaction/pending` liefert dem Mandanten seine offenen Ketten: zusammenhängende Aktionen, die ihn
betreffen und nicht ausgeführt sind, je Kette nach Datum geordnet. Die Zusammengehörigkeit folgt `SecurityActionChain`,
die Betroffenheit `affectedActionIds`.

Der Dialog «Wertpapieraktionen ausführen» führt durch eine Kette:

1. Er zeigt alle Schritte und für den ersten die Vorschau.
2. Nach der Bestätigung bucht GT diesen Schritt und berechnet die Vorschau des nächsten aus dem neuen Bestand. Eine
   Vorschau späterer Schritte vorab gibt es nicht, weil deren Stückzahl vom vorigen abhängt.
3. Der Mandant kann nach jedem Schritt aufhören. Der Dialog setzt beim nächsten Öffnen dort fort.
4. Scheitert ein Schritt, bleiben die früheren gebucht und der Grund steht beim Schritt.

`requireEarlierActionsApplied` bleibt die Prüfung auf dem Server; der Dialog ordnet nur. Rückgängig gemacht wird in
umgekehrter Reihenfolge mit den vorhandenen Aufrufen (`requireNoDependentAction`). Die Buchung setzt je Schritt den
Auftrag `REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT` ab; ist derselbe Auftrag für den Mandanten schon wartend, wird keiner
hinzugefügt. Die nächste Vorschau liest die Transaktionen und nicht die Bestandstabellen, sie muss deshalb nicht auf den
Neuaufbau warten.

Eine Mail an die betroffenen Mandanten geht pro Kette einmal ab, nicht pro erfasstem Schritt.

### 5.8 Widerspruch zu erfassten Aktionen

Bei den Fragen `LATER_SPIN_OFF` und `RECORDED_DIFFERENTLY` zeigt der Fall einen Plan statt einer Schaltfläche. `GET
/api/securityaction/hints/{id}/resolution` liefert geordnete Schritte mit Verantwortung und Fortschritt.

Beispiel: Ein Titel wechselte 2021 mit einem Reverse Split 8 zu 1 die ISIN und spaltete 2023 und 2024 je eine
Gesellschaft ab. Erfasst sind ein Split auf dem alten Titel und beide Abspaltungen ebenfalls auf dem alten Titel; fünf
Mandanten haben die erste ausgeführt.

| Schritt | Wer | erledigt, wenn |
|---|---|---|
| Ausführung der Abspaltung 2023 rückgängig machen | fünf Mandanten | keine aktive `SecurityActionApplication` |
| Abspaltungen 2023 und 2024 löschen | Administrator | Aktionen fehlen |
| ISIN-Änderung 2021 erfassen | Administrator | Aktion erfasst |
| Abspaltungen beim neuen Titel erfassen | Administrator | Aktionen erfasst |
| Kette ausführen | alle betroffenen Mandanten | keine offene Aktion |

- Der Plan nennt Anzahlen, keine Mandanten.
- Er wird bei jedem Aufruf aus dem Bestand berechnet und nicht gespeichert.
- Der erfasste Split auf dem alten Titel gehört zur ISIN-Änderung (`SecurityActionTerms`) und wird nicht doppelt
  angewendet.
- GT löscht, verschiebt und bucht in diesem Zusammenhang nichts ohne den jeweiligen Schritt der genannten Person.

## 6. Abgrenzung

- Transaktionen, Bestände, Depots, Mandanten und private Titel verlassen eine Installation nie.
- Splits überträgt kein Datensatz dieser Spezifikation; sie kommen von den Datenanbietern.
- Kein Vorschlag legt einen Handelsplatz, eine Anlageklasse oder einen Konnektor an.
- Währung und ISIN eines Titels ändert nur eine Wertpapieraktion.
- Die Übertragung der Anschaffungskosten bei einer ISIN-Änderung regelt `ISIN_Change_Cost_Basis_Specification.md`. Die
  Vorschau in 5.6 zeigt die Buchungen, die zum Zeitpunkt der Umsetzung gelten.

## 7. Umsetzung

| Schritt | Inhalt | Schema |
|---|---|---|
| A1 | Vertrag, Lieferant, Abfrage, `PeerConnectorMatcher`, erweitertes `PeerListing` | keines |
| A2 | Lösungsarten, Speichern, Dialog | keines |
| B1 | Kette erfassen, Dialog für den Administrator | keines |
| B2 | Vorschau der ISIN-Änderung, `LINK` der Abspaltung, Ketten-Dialog | keines |
| B3 | Plan bei Widerspruch | keines |

Jeder Schritt ist für sich lieferbar. Das Benutzerhandbuch wird mit A2, B1, B2 und B3 nachgeführt: Seite
Instrumentdefekte und Seite Wertpapieraktionen.

## 8. Tests

Reine Regeln als Unit-Test, alles mit Datenbank unter dem Profil `test` gegen `grafioschtrader_t`, ohne Mocks.

**Teil A**

- Lieferant: privater Titel fehlt; Notiz der Markierung kommt im JSON nicht vor; ein beendeter und ein ersetzter Titel
  tragen die erwarteten Werte; viele Titel lösen eine gleichbleibende Zahl von SQL-Anweisungen aus.
- Antwort einer fremden Instanz: unbekannter Enum-Name, nicht angefragtes Paar, Datum in der Zukunft, zu viele
  Konnektoren.
- Handelsplatz: ohne liefernden Konnektor kein Vorschlag; Wechsel zu `noMarketValue` abgewiesen; zwei widersprechende
  MIC ohne Vorwahl; Speichern eines Handelsplatzes, der nicht im Suchergebnis steht, abgewiesen.
- Markierung: späterer Kurs einer Instanz verhindert die Vorwahl; ein Titel ohne Kurs wird nicht angeboten.
- Häufigkeit: `DF_NONE` trotz gespeicherter Dividende im letzten Jahr wird nicht angeboten.
- Rechte: Ein Nicht-Administrator erhält weder die Zeilen noch den Zugriff beim Speichern.
- Zwei Instanzen: `GTNetAppSecurityStateDatasetTest` neben `GTNetAppSecurityActionDatasetTest`.

**Teil B**

- Kette aus ISIN-Änderung, Abspaltung und Fusion in einem Auftrag erfassen; scheitert die Suche eines Ziels, bleiben die
  früheren Schritte erfasst.
- Ein Mandant mit Bestand beim ersten Titel führt drei Schritte aus; Stückzahlen und Beträge sind von Hand gerechnet,
  `scripts/check-hold-tables.mjs` meldet danach keine Abweichung.
- Ein Mandant mit eigenen Buchungen verknüpft jede der drei Arten; Beträge vor und nach dem Verknüpfen sind gleich, das
  Rückgängigmachen lässt die eigenen Buchungen stehen.
- Eine Transaktion zwischen Vorschau und Bestätigung führt zum Konflikt statt zur Buchung.
- Plan bei Widerspruch nach dem Beispiel in 5.8, vor und nach jedem Schritt.
- Eine Abspaltung ohne gewählte steuerliche Behandlung wird abgewiesen, auch wenn der Aufruf nicht aus dem Dialog kommt.
