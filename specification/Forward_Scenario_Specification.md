# Vorwärtsszenarien für Simulationsumgebungen

**Code baseline:** backend 0.40.7, highest Flyway script `V0_40_7__allocation_ranges.sql`.

GitHub-Issue #246.

## 1. Zweck

Eine Simulationsumgebung kann heute nur rückwärts laufen: `AlgoHistoricalReplayService` spielt die Strategie der
Umgebung über tatsächliche Kurse ab dem Eröffnungsdatum ab und liefert genau einen Verlauf. Ein Vorwärtsszenario lässt
dieselbe Strategie über viele erzeugte künftige Marktpfade laufen und zeigt die **Verteilung** der möglichen Ergebnisse:
Wertbänder über die Zeit, Endvermögen, Verlusthäufigkeit und Drawdowns – unter einem ausdrücklich genannten
Marktmodell und reproduzierbar über einen Zufallsstartwert.

Jeder Pfad führt die vollständige unterstützte Strategie aus – strategisches Rebalancing samt Erstkauf,
Mean-Reversion mit Gewinnmitnahme (`AlgoScaleOutModule`) und Nachkauf (`AlgoAverageDownModule`) sowie
Exposure-Signale – während sich Wertschriftenkurse und Devisenkurse innerhalb dieses Pfades entwickeln. Das Ergebnis
eines Pfades folgt allein aus dessen Entscheidungen und Ausführungen.

## 2. Ausgangslage im Code

Was die Umsetzung vorfindet und worauf sie aufsetzt. Vor jeder Stufe gegen den Baum neu prüfen.

| Bereich | Heutiger Stand |
|---|---|
| Historischer Lauf | `AlgoHistoricalReplayService.replay` läuft über eine Zeitachse (`processTimelineDate`, `replayDay`) und bucht jede Ausführung als gewöhnliche Transaktion des Simulations-Mandanten über `AlgoReplayBooking` → `TransactionJpaRepositoryImpl.saveOnlyAttributes` bzw. `updateCreateCashaccountTransfer`. Vor jedem Lauf stellt `restoreOpeningState` den Eröffnungszustand wieder her. |
| Bewertung | `AlgoHistoricalValuationService.value(idTenant, date, ClosingPrices)` liest Positionen aus `hold_securityaccount_security`, Salden aus `hold_cashaccount_balance` und für Margin-Instrumente das Ledger (`SimulationSourceRepository.transactions`). Kurse kommen ausschliesslich aus dem übergebenen `ClosingPrices`. |
| Marktzugang | `AlgoReplayMarketData` implementiert `AlgoMeanReversionDecisionService.MarketData` und `AlgoHistoricalValuationService.ClosingPrices`, erzwingt die Grenze „kein Blick in die Zukunft“ und bietet zusätzlich `signalHistory`, `exactClose`, `splitMap`, `tradingExcluded` und `receivables`. `AlgoExposureSignalService` greift über `state.market.signalHistory` direkt auf die Klasse zu, nicht über ein Interface. |
| Positionszustand der Strategien | `AlgoMeanReversionPositionService.reconcile` rekonstruiert Lebenszyklen aus dem Ledger und aus `algo_execution_state`. |
| Rebalancing | `AlgoRebalancingService.plan(idTenant, algoTop, valuationDate, locale, …)` bewertet den Mandanten über die Datenbank; `RebalancingPlan` ist das Ergebnis. Prüfpunkt-Logik: `isCheckpointDue`, Erstkauf `purchaseInitial` mit `MAX_INITIAL_PURCHASE_DAYS = 5`. |
| Kennzahlen | `AlgoReplayMetrics.of(List<EquityPoint>, List<Trade>[, EquityPoint terminal])` ist rein rechnend, ohne Datenbank. `AlgoReplayRoundTrips` bildet die Round-Trips. |
| Kalender | `AlgoReplayCalendar.runDates` liest `trading_days_plus`; `isSessionDate` und `nextEligibleClose` beantworten Börsentage je Instrument über `trading_days_minus`. Künftige Schliesstage schreibt `CreateStockexchangeTradingDaysMinusByRuleSetTask` bis zum letzten Datum in `trading_days_plus`. |
| Laufsteuerung | `AlgoReplayRunRegistry` (Reservierung je Umgebung, Abbruch, Worker), Executor `AlgoReplayConfig.EXECUTOR` mit `MAX_CONCURRENT_RUNS = 2` und Queue 0. Ein unterbrochener Lauf wird beim Lesen auf `INTERRUPTED` gesetzt (`reconcile`) und nie fortgesetzt. |
| Ergebnis | `algo_simulation_result` hat `UK_AlgoSimulationResult (id_tenant)`: genau ein historischer Lauf je Umgebung. Exportdefinition `DELETE_USE` in `MyDataExportDeleteDefinition`. |
| Laufprotokoll | `algo_simulation_run_log` (`AlgoSimulationRunLogService`) schreibt je Anfrage eine anonyme Zeile mit Startprofil und Ergebnis. |
| Löschen | `SimulationTenantService.deleteSimulationTenant` verweigert das Löschen, solange `SimulationRunActivityService.isActive` gilt, und löscht dann über `SimulationCleanupRepository.deleteTenantData`, das die Exportdefinitionen rückwärts abarbeitet. |
| REST / UI | `TenantResource`: `POST /api/tenant/simulation/{idTenant}/run` mit `SimulationRunRequestDTO` (Formular über `@DynamicFormField`), Abfragen unter `…/run`, `…/run/equity`, `…/run/benchmark`, `…/run/events`, `…/run/cancel`. Frontend: `frontend/src/app/algo/component/algo-simulation-run*.component.ts`, `simulation-run-tab-menu.component.ts`. |
| Limits | `LimitKeyConfig.KEY_SIMULATION_TENANT`, `KEY_ALGO_EVENT_LOG` (200000); Global-Parameter `gt.simulation.max.run.trading.days` (Standard 3000). |

Daraus folgt die zentrale Bedingung dieser Spezifikation: Der historische Lauf ist an Datenbankzeilen des Mandanten
gebunden. Tausend Pfade können nicht je tausend Mal Transaktionen schreiben und `hold_*` neu aufbauen. Ein Pfad braucht
ein **szenariolokales Ledger im Speicher**, hinter denselben Entscheidungs-, Bewertungs- und Buchungsregeln (§4.2).

## 3. Fachliche Regeln

### 3.1 Ursprung und Eingaben

- Der **Projektionsursprung** ist das unveränderliche Eröffnungsdatum der Umgebung (`tenant.simulation_start_date`).
  Ein Ursprung beim letzten abgeschlossenen Schlusskurs braucht eine an diesem Tag eröffnete Umgebung; ein älteres
  Eröffnungsdatum ergibt eine Projektion „wie damals“, die nur damals verfügbare Information nutzt.
- Der **Eröffnungszustand** besteht ausschliesslich aus den Transaktionen mit `simulation_opening = true`. Fills eines
  historischen Laufs und vom Benutzer erfasste Transaktionen der Umgebung fliessen nie ein. Ein Vorwärtsszenario
  startet nie aus dem Endbestand eines historischen Laufs.
- Eingaben des Benutzers: Kalibrierungsbeginn und -ende (Ende ≤ Ursprung), Projektionsende (> Ursprung, darf nach heute
  liegen), Anzahl Pfade, Blocklänge, Zufallsstartwert (leer = vom Server gezogen und gespeichert), optionale
  Drawdown-Schwelle in Prozent.
- Verlangt wird ein positives Eröffnungsvermögen `E[origin] > 0`, sonst sind Verlusthäufigkeit und relative Kennzahlen
  undefiniert.
- Gespeichert werden: wirksame Strategie (Hierarchie-Schnappschuss wie `AlgoHistoricalReplayService.snapshotHierarchy`),
  Eröffnungszustand, die Kalibrierungs- und Aufwärmbeobachtungen selbst, Modell- und Zufallsgenerator-Version,
  Instrument-, Kalender- und Split-Metadaten, Startwert und alle Ausführungs- und Kennzahlkonventionen. Eine
  Wiederholung mit denselben gespeicherten Eingaben liefert dieselben Ergebnisse.

### 3.2 Marktmodell `JOINT_BLOCK_BOOTSTRAP`

Gemeinsamer gleitender Block-Bootstrap täglicher historischer Renditen.

1. Raster `G` = Handelstage der Anwendung (`trading_days_plus`) im Kalibrierungszeitraum. Für jede Reihe `i`
   (Wertschriften des Universums und Devisenkurse, §3.4) und jeden Rastertag `t > G[0]`:
   `r[t,i] = P[t,i] / P[t-1,i] - 1`, wobei `P[t-1,i]` der Schlusskurs des vorherigen Rastertags ist.
2. Gültige Blockanfänge `s` sind die Rastertage, ab denen `L` (Blocklänge) aufeinanderfolgende Renditevektoren
   vollständig vorliegen. Verlangt sind mindestens zwei verschiedene gültige Blockanfänge.
3. Ein Pfad zieht Blockanfänge gleichverteilt mit Zurücklegen, hängt jeden Block in Originalreihenfolge an und kürzt den
   letzten Block auf die Projektionslänge `H` (Anzahl künftiger Rastertage, §3.3).
4. Dieselben gezogenen historischen Tage gelten für **alle** Reihen. Kurse werden ab den tatsächlichen
   Eröffnungskursen aufgezinst: `P[next,i] = P[current,i] * (1 + r[i])`.
5. Keine unabhängige Ziehung je Instrument, kein Mischen einzelner Tage, keine Drift-Korrektur.
6. Geprüft werden positive, endliche Kurse und endliche Renditen; eine Verletzung lehnt den Lauf mit Instrument und
   Datum ab.

**Zufallsgenerator:** `RandomGeneratorFactory.of("L64X128MixRandom")`, dessen Algorithmus durch die JDK-API festgelegt
ist. Der Startwert eines Pfades ist `mix64(masterSeed ^ mix64(pathIndex + 1))` mit dem SplitMix64-Finalizer `mix64`.
Modellversion `JBB-1` und Generatorversion `L64X128MixRandom-1` werden mit dem Lauf gespeichert; eine Änderung an
Ziehung oder Ableitung erhöht die Version.

### 3.3 Kalender

- **Historisches Raster:** Ein Rastertag, an dem die Börse eines Instruments laut `trading_days_minus` geschlossen ist,
  ist ein legitimer Nicht-Handelstag: Der Kurs bleibt stehen, die Rendite dieses Tages ist 0, und die nächste Sitzung
  trägt die ganze Bewegung. Ein Rastertag, an dem die Börse offen ist, aber kein Kurs existiert, ist ein
  **Datenloch**. Datenlöcher in Kalibrierung oder Aufwärmphase lehnen den Lauf ab – mit Instrument und den ersten
  betroffenen Tagen. Es wird nichts aufgefüllt, nichts auf Nachbartage verdichtet, kein Instrument stillschweigend
  weggelassen.
- **Künftiges Raster:** die Handelstage der Anwendung in `(Ursprung, Projektionsende]`. Liegt das Projektionsende nach
  dem letzten Datum in `trading_days_plus`, wird der Lauf abgelehnt (`gt.simulation.forward.calendar.missing`), weil
  weder Handelstage noch Schliesstage bekannt sind.
- Ist die Börse eines Instruments an einem künftigen Rastertag geschlossen (`AlgoReplayCalendar.isSessionDate` falsch),
  wird die gezogene Rendite dieses Instruments auf seine nächste Sitzung aufgezinst; an diesem Tag gibt es weder einen
  neuen Kurs noch eine Ausführung. Ausführungstage bestimmt `AlgoReplayCalendar.nextEligibleClose` wie im
  historischen Lauf.
- Krypto-Instrumente folgen dem Raster der Anwendung; Wochenendbewegungen sind in der Rendite des nächsten Rastertags
  enthalten.

### 3.4 Währungen

- Devisen werden als konsistenter Satz von Kursen **gegen die Mandantenwährung** geführt, einschliesslich Währungen, die
  nur als Bargeld gehalten werden. Jede solche Währung ist eine Reihe des Bootstraps. Inverse und Kreuzkurse werden aus
  diesem Satz abgeleitet, nie als eigene Reihe simuliert.
- Wertschriften und Bargeld werden mit den datierten Devisenkursen des jeweiligen Pfades umgerechnet. Kursfaktoren und
  instrumentspezifische Bewertungsregeln bleiben in der gemeinsamen Bewertungsschicht (§4.3).
- Finanzierungsüberweisungen zwischen Geldkonten folgen den Regeln des historischen Laufs (`AlgoReplayAccounts.choose`,
  `settlementTarget`, Überweisung am Entscheidungstag, Abhebung durch Runden des negativen Ausdrucks). Die Konvention
  `FUND_BY_INTERNAL_TRANSFER` gilt auch hier.

### 3.5 Fähigkeitsprüfung vor dem Start

Die Zulässigkeit ergibt sich aus dieser Prüfung, nicht aus dem blossen Vorhandensein eines Kurses. Sie läuft in der
Vorbereitung, bevor Arbeit eingeplant wird, und meldet feldbezogen mit den betroffenen Instrumenten und Währungen.
Geprüft werden gesamter Eröffnungsbestand, Strategieuniversum, aktivierte Regeln und Bargeldwährungen.

| Gegenstand | Behandlung |
|---|---|
| Aktien, ETF, Fonds, Krypto mit Hebel 1 | unterstützt |
| Direkte Anleihen (`AlgoReplayInputs.Instrument.directBond`) | abgelehnt: Coupons, Fälligkeit und Zug zum Nennwert hat das Modell nicht |
| Margin-Instrumente (`Security.isMarginInstrument`), Hebel ≠ 1, Derivate mit Verfall | abgelehnt |
| Instrument mit `active_to_date` vor dem Projektionsende | abgelehnt (Delisting und Kapitalmassnahmen sind nicht modelliert) |
| Ausdrucksstrategien (`AS_OBSERVED_SECURITY_EXPRESSION`) und Exposure-Signale (`AS_EXPOSURE_SIGNAL`) | unterstützt, ausser sie verwenden `ATR`, die Variablen `OPEN`, `HIGH`, `LOW`, `VOLUME` oder `DIVYIELD`, `DIVYEARS`, `DIVGROWTH` (`IndicatorFunctionSet`, `ExposureSignalEvaluator`); `RS` und `BETA` nur, wenn die Vergleichsreihe Teil des Bootstraps ist |
| Indikatoren mit Einheit `W` oder `M` (`IndicatorUnit`) | unterstützt; ein erzeugter Tag hat nur einen Schlusskurs, Hoch/Tief einer Woche oder eines Monats werden aus Schlusskursen gebildet |
| Transaktionsgebühren (Gebührenmodell des Wertschriftenkontos, `AlgoReplayFees`, `AlgoReplayCosts`) | unterstützt, wie im historischen Lauf |
| Depotgebühren (`AlgoReplayCustodyService`), Sollzinsen (`AlgoReplayOverdraftInterest`), Daueraufträge (`AlgoReplayStandingOrderService`) im Projektionszeitraum | bis Stufe 6 abgelehnt, danach unterstützt (§5) |
| Dividenden, Coupons, Steuern, Bargeldzinsen | nicht modelliert; Konvention `FORWARD_PRICE_RETURN_NO_DISTRIBUTIONS` |

Das Modell ist ein reines Kursrendite-Modell: split-konsistente Renditen ohne Wiederanlage von Ausschüttungen. In
Gesamtrendite-Reihen enthaltene Ausschüttungen werden nicht zusätzlich gebucht.

### 3.6 Ausführung je Pfad

- Jeder Pfad beginnt mit identischen Positionen, Einstandswerten, Bargeld und initialisiertem Strategiezustand. Danach
  entwickeln sich Bargeld, Positionen, Abkühlzeiten, Nachkäufe, Tranchen und Budgetprüfungen unabhängig.
- Die Laufzeit-Identität eines Strategiezustands umfasst Lauf, Pfad, Strategie, Wertschrift und Positions-Lebenszyklus.
- Eröffnung wie im historischen Lauf: Eine Umgebung ohne Positionen kauft zuerst ein (`ALLOCATION_PLAN` /
  `ALLOCATION_FILL`, Auslöser `INITIAL`, höchstens `MAX_INITIAL_PURCHASE_DAYS` Versuche), eine investierte erreicht
  ihren ersten Prüfpunkt sofort. Danach wird alle `365 / timePeriodPerYear` Tage verglichen;
  `thresholdPercentage` entscheidet nur, welche Linien am Prüfpunkt gehandelt werden.
- Eine an einem Schlusskurs getroffene Entscheidung wird am nächsten zulässigen Schlusskurs ausgeführt, mit den
  konfigurierten Kosten und Mengenregeln. Das gilt auch für tägliche Stop-Bedingungen: Eine Ausführung genau an der
  Schwelle wird nicht versprochen. Der letzte Schlusskurs erzeugt keine Ausführung jenseits des Horizonts; ein Auftrag
  ohne zulässigen Ausführungstag bleibt unausgeführt.
- Risikomindernde Aufträge werden zuerst ausgeführt (Verkäufe vor Käufen, wie `bookingOrder` im historischen Lauf).
  Ausführungen fliessen in Abkühl-, Nachkauf- und Tranchenzustand zurück.
- Bewertet wird ausschliesslich über die Marktsicht des eigenen Pfades.
- Indikatoren werden bis zum Ursprung mit historischen Beobachtungen aufgewärmt. Danach sieht jeder Indikator nur die
  Beobachtungen seines eigenen Pfades bis zum aktuellen Entscheidungszeitpunkt. Spätere tatsächliche Kurse,
  Live-Kurse und Beobachtungen anderer Pfade erreichen weder Entscheidungen noch Kalibrierung.
- Ein Vorwärtslauf erzeugt **keine** `transaction`- oder `hold_*`-Zeilen, keinen Mandanten je Pfad, keine Kurse in
  gemeinsamen Kurstabellen, keine Zeile in `algo_event_log` und keine Benachrichtigung. Hypothetische Alarme und
  Empfehlungen gehen in begrenzte Pfaddiagnosen.

### 3.7 Ergebnisse

Je Pfad werden zuerst die Kennzahlen nach `AlgoReplayMetrics` berechnet, danach aggregiert.

| Ergebnis | Definition |
|---|---|
| Wertbänder | je künftigem Rastertag Median, 5. und 95. Perzentil des Pfadvermögens |
| Endvermögen, Endrendite | Verteilung von `E[end]` und `E[end] / E[origin] - 1`; Endvermögen ist Marktwert ohne unterstellte Liquidation |
| Verlusthäufigkeit | `count(E[end] < E[origin]) / completedPaths` |
| Maximaler Drawdown | Verteilung des pfadweisen maximalen Drawdowns aus dem laufenden Höchststand des eigenen Pfades, nie aus Perzentilkurven |
| Drawdown-Schwelle (optional) | Anteil der Pfade, deren maximaler Drawdown die Schwelle **strikt** überschreitet |
| Handelsanzahl | Verteilung von `Metrics.totalTrades`, dazu gewonnene und verlorene Round-Trips |

- Quantile: sortierte Stichprobe, lineare Interpolation mit Index `(n - 1) * p`.
- Undefinierte Kennzahlen werden gezählt; ein Pfad fällt nur aus der betroffenen Kennzahl heraus.
- Eröffnungskapital ist kein Gewinn.
- Ein abgebrochener, fehlgeschlagener oder unterbrochener Lauf zeigt abgeschlossene / angeforderte Pfade und **nie**
  Aggregate, die wie eine vollständige Verteilung aussehen.

### 3.8 Darstellung

Die Ergebnisansicht trennt Vorwärtsszenarien sichtbar von realisierter Geschichte und vollständige von unvollständigen
Läufen. Sie sagt:

- Perzentilbänder sind Szenariobandbreiten, keine Konfidenzintervalle eines Erwartungswerts;
- Wahrscheinlichkeiten gelten bedingt auf die gewählte historische Stichprobe und das Modell;
- das Resampling erzeugt keine eintägigen Renditevektoren, die in der Stichprobe fehlen, und historische Abhängigkeiten
  müssen nicht fortbestehen;
- mehr Pfade verringern das Stichprobenrauschen, nicht diese Annahmen.

Vor dem Start zeigt der Dialog Ursprung, Abdeckung der Kalibrierung, zulässiges Universum, Kosten und die nicht
modellierten Zahlungsströme.

### 3.9 Lebenszyklus

- Eine Umgebung kann mehrere Vorwärtsläufe besitzen. Eine Wiederholung erzeugt ein eigenes Ergebnis aus denselben
  unveränderlichen Eingaben; sie hängt nichts an und überschreibt keine Verteilung.
- Spätere Änderungen an der Strategie ändern gespeicherte Ergebnisse nicht.
- Fortschritt und Abbruch wie beim historischen Lauf: Fortschritt in abgeschlossenen Pfaden, Abbruch wird zwischen zwei
  Rastertagen eines Pfades und zwischen zwei Pfaden geprüft.
- Ein unterbrochener Lauf wird nicht fortgesetzt; er wird beim Lesen auf `INTERRUPTED` gesetzt, wie
  `AlgoHistoricalReplayService.reconcile` es tut. Ein neuer Lauf ersetzt ihn.
- Auf einer Umgebung läuft zu jeder Zeit höchstens ein Lauf, historisch oder vorwärts (gemeinsame Reservierung in
  `AlgoReplayRunRegistry`).
- Das Löschen einer Umgebung wird während eines aktiven Laufs verweigert, wie heute
  (`gt.simulation.delete.run.active`); danach entfernt es alle Vorwärtsläufe, Eingaben, Zusammenfassungen und
  Diagnosen, ohne gemeinsam genutzte Strategien zu berühren.

## 4. Architektur

### 4.1 Marktzugang

- Neues Interface `AlgoReplayMarket extends MarketData, ClosingPrices` mit den Methoden, die der Lauf heute auf der
  Klasse aufruft: `history`, `signalHistory`, `exactClose`, `splitMap`, `tradingExcluded`, `receivables`, `allocation`.
  `AlgoReplayMarketData` implementiert es; `AlgoReplayState.market`, `AlgoExposureSignalService` und alle übrigen Leser
  sprechen nur noch das Interface an.
- `AlgoForwardMarketData implements AlgoReplayMarket` für einen Pfad: historische Beobachtungen bis zum Ursprung aus dem
  gespeicherten Kalibrierungs- und Aufwärmdatensatz, danach die erzeugten Beobachtungen des Pfades. Erzeugte
  `Historyquote`-Objekte tragen nur `date` und `close`; `open`, `high`, `low` und `volume` sind `null`. Eine Anfrage
  jenseits des aktuellen Entscheidungstags wirft wie `AlgoReplayMarketData.history` eine `IllegalArgumentException`.
- `AlgoForwardCalibration` baut aus dem Datensatz das Raster und die Renditematrix (§3.2, §3.3) und prüft Abdeckung und
  Endlichkeit. `AlgoJointBlockBootstrap` zieht die Blockfolge eines Pfades und erzeugt dessen Kursmatrix. Beide sind
  rein rechnend.

### 4.2 Ledger-Port

Alles, was heute im Lauf Ledger oder `hold_*` liest oder schreibt, läuft über zwei Ports:

- `AlgoLedgerView` – Positionen je Wertschriftenkonto und Wertschrift (Stück, Split-Faktor, Einstandswert),
  Margin-Lose, Salden je Geldkonto zu einem Datum, Ausführungen je Strategie-Lebenszyklus, verfügbare Mittel wie
  `AlgoReplayBooking.spendable`.
- `AlgoFillSink` – bucht eine Ausführung oder eine Finanzierungsüberweisung.

Implementierungen:

| Port | Historischer Lauf | Vorwärtspfad |
|---|---|---|
| `AlgoLedgerView` | `PersistedLedgerView`: die heutigen Lesepfade (`HoldSecurityaccountSecurityJpaRepository`, `HoldCashaccountBalanceJpaRepository`, `SimulationSourceRepository`, `SimulationLedgerCache`, `algo_execution_state`) | `AlgoScenarioLedger` |
| `AlgoFillSink` | `AlgoReplayBooking` → `TransactionJpaRepositoryImpl` | `AlgoScenarioLedger` |

`AlgoHistoricalValuationService`, `AlgoRebalancingService.plan`, `AlgoMeanReversionPositionService.reconcile` und
`AlgoMeanReversionScopeEvaluator.evaluate` erhalten je eine Variante, die einen `AlgoLedgerView` statt einer
`idTenant` nimmt; die bestehenden Signaturen delegieren mit `PersistedLedgerView`. `AlgoMeanReversionScopeEvaluator`
bleibt die einzige Stelle, die einen Schlusstag in geordnete Vorschläge mit allen angewandten Budgets übersetzt.

`AlgoScenarioLedger` wird je Pfad aus dem Eröffnungsschnappschuss geklont. Es hält die gebuchten Ausführungen als nicht
persistierte `Transaction`-Objekte und leitet Positionen und Salden daraus ab, damit dieselben Rechenwege gelten wie im
persistierten Ledger.

### 4.3 Gemeinsame Berechnungen

Das Szenario-Ledger rechnet keine Formel nach, es ruft dieselbe auf:

- Barbetrag und Rundung einer Transaktion: `Transaction.validateCashaccountAmount` mit der Währungsgenauigkeit des
  Mandanten; Rundung über `DataBusinessHelper.roundStandard` / `DataHelper.round`.
- Kosten: `AlgoReplayCosts` mit dem Gebührenmodell des Kontos (`AlgoReplayFees`).
- Positionen und Einstandswerte, auch Margin-Lose: `SecurityCalcService.calcTransactions`.
- Überziehung, Stückprüfung und Handelsperiode: Die Prüfungen aus `TransactionJpaRepositoryImpl.saveOnlyAttributes`,
  die nicht in der Datenbank stattfinden, werden in eine zustandslose Klasse `TransactionBookingRules` gezogen, die
  sowohl `TransactionJpaRepositoryImpl` als auch `AlgoScenarioLedger` aufrufen. Persistierte Transaktionen laufen
  weiterhin ausschliesslich durch `TransactionJpaRepositoryImpl`.
- Finanzierung: `AlgoReplayAccounts` arbeitet gegen `AlgoLedgerView` statt gegen die Datenbank.

Der Gleichwertigkeitsnachweis ist ein Test (Stufe 3): Dieselbe datierte Kursreihe einmal durch das persistierte und
einmal durch das Szenario-Ledger geführt, liefert dieselben Ausführungen, Salden, Positionen, Kosten und dasselbe
Vermögen je Tag.

### 4.4 Orchestrierung

`AlgoForwardScenarioService` (grafioschtrader-server, `service`):

- `submit(idSimTenant, ForwardRunRequestDTO)`: reserviert die Umgebung in `AlgoReplayRunRegistry`, bereitet in einer
  Transaktion vor (Sperrreihenfolge Heim-Mandant vor Umgebung wie `AlgoHistoricalReplayService.prepare`), prüft §3.1
  und §3.5, schreibt den Lauf und übergibt an den Executor `AlgoReplayConfig.EXECUTOR`. Ein Vorwärtslauf belegt einen
  der zwei Worker-Plätze.
- Vorbereitung: `AlgoTopReadinessService.requireReadyForReplay`, Eröffnungsbewertung über
  `AlgoHistoricalValuationService` auf dem Eröffnungsledger, Erfassung der Eingaben über `AlgoReplayInputs.capture` und
  `AlgoReplayAllocation.capture`, Kalibrierungsdatensatz über `AlgoForwardCalibration`.
- Ausführung: Pfade **nacheinander** in Indexreihenfolge auf dem einen Worker-Thread. Jeder Pfad läuft dieselbe
  Tagesfolge wie `replayDay` – Bewertung, Exposure-Signale, Erstkauf oder Rebalancing, Mean-Reversion-Vorschläge –
  gegen `AlgoForwardMarketData` und `AlgoScenarioLedger`, ohne Datenbanktransaktionen. Die Tagessteuerung wird dafür
  aus `AlgoHistoricalReplayService` in eine Klasse `AlgoReplayDayEngine` gezogen, die beide Läufe benutzen.
- Speicher: Je Pfad bleiben Kennzahlen und die tägliche Vermögensreihe; die Matrix Pfade × Tage liegt im Speicher
  (`double`), bis die Bänder exakt berechnet sind. Marktpfade und Ereignisse werden nach dem Pfad verworfen.
- Abschluss: Bänder, Verteilungen und Pfadzusammenfassungen werden in einer Transaktion geschrieben; Status
  `COMPLETED` nur, wenn alle angeforderten Pfade fertig sind.
- Diagnose eines Pfades: `GET …/forward-run/{idForwardRun}/path/{pathIndex}` erzeugt den Pfad aus den gespeicherten
  Eingaben neu (synchron, ein Pfad) und liefert Vermögensreihe und Entscheidungen, höchstens
  `AlgoHistoricalReplayService.EVENT_WINDOW_HALF * 2` Einträge.
- Das Laufprotokoll erhält eine Zeile je Anfrage; `algo_simulation_run_log` bekommt die Spalten `run_kind` (`TINYINT`,
  Enum `AlgoSimulationRunKind` mit `HISTORICAL = 0`, `FORWARD = 1`) und `path_count` (`INT NULL`).

### 4.5 Persistenz

Neue Tabellen, angehängt an die höchste noch nicht veröffentlichte Migration bzw. an `V<pom-Version>` (Regel aus
`CLAUDE.md`), idempotent geschrieben:

`algo_forward_run`

| Spalte | Typ | Inhalt |
|---|---|---|
| `id_forward_run` | `INT` PK | |
| `id_tenant` | `INT` FK → `tenant` `ON DELETE CASCADE` | Simulationsumgebung |
| `id_algo_top` | `INT` | Strategie zum Startzeitpunkt |
| `status` | `TINYINT` | `AlgoSimulationRunStatus` |
| `origin_date`, `calibration_start`, `calibration_end`, `projection_end` | `DATE` | |
| `path_count`, `paths_done`, `block_length`, `trading_days` | `INT` | |
| `seed` | `BIGINT` | |
| `drawdown_threshold` | `DOUBLE NULL` | |
| `model_version`, `prng_version` | `VARCHAR(30)` | `JBB-1`, `L64X128MixRandom-1` |
| `conventions` | `VARCHAR(1000)` | Leerzeichen-getrennte NLS-Schlüssel |
| `hierarchy_snapshot`, `opening_state_json`, `input_assumptions_json` | `LONGTEXT` | unveränderliche Eingaben |
| `calibration_data` | `LONGBLOB` | gezippte Beobachtungen des Kalibrierungs- und Aufwärmdatensatzes |
| `calibration_sha256` | `CHAR(64)` | Inhaltskennung des entpackten Datensatzes |
| `bands_json`, `distribution_json` | `LONGTEXT NULL` | Ergebnis, nur bei `COMPLETED` |
| `terminal_loss_frequency`, `threshold_exceed_frequency` | `DOUBLE NULL` | |
| `started_at`, `finished_at` | `DATETIME` | |
| `failure_message` | `VARCHAR(…)` | |

`algo_forward_path` (`id_forward_run` FK `ON DELETE CASCADE`, `path_index`, eindeutig über beide): `terminal_equity`,
`total_return`, `annualized_return`, `max_drawdown`, `max_drawdown_duration_days`, `sharpe_ratio`, `total_trades`,
`winning_trades`, `losing_trades` – alle Beträge `DOUBLE`, undefinierte Werte `NULL`.

Pflichten aus dem `new-entity`-Skill:

- Entitäten in `grafioschtrader-common/.../entities/` (Anwendungsdomäne).
- Exportdefinition für beide Tabellen nur `DELETE_USE` (Simulationsausgabe wird nicht exportiert, sondern durch erneutes
  Laufen wiederhergestellt), `algo_forward_path` über Join auf `algo_forward_run`. Damit räumt
  `SimulationCleanupRepository.deleteTenantData` sie beim Löschen der Umgebung mit ab.
- Limit `LimitKeyConfig.KEY_ALGO_FORWARD_RUN = LimitKey.max("AlgoForwardRun", OwnerScope.TENANT)`, Standard 10 Läufe je
  Umgebung, gleiches Literal in der Produktionsmigration und in `V4__seed_entity_limits.sql`. Pfadzeilen sind über
  `gt.simulation.forward.max.paths` begrenzt.
- Global-Parameter (mit `input_rule`, Konstanten in `GlobalParamKeyDefault`, Zugriff in
  `GlobalparametersJpaRepositoryCustom`, NLS-Schlüssel EN und DE):
  - `gt.simulation.forward.max.paths` – Standard 2000, `min:100,max:10000`;
  - `gt.simulation.forward.max.path.days` – Obergrenze für Pfade × künftige Handelstage, Standard 2000000,
    `min:100000,max:10000000`;
  - `gt.simulation.forward.max.calibration.days` – Standard 5000, `min:500,max:10000`.
- Blocklänge: 5 bis 250 Handelstage, Prüfung im DTO und in der Vorbereitung.

### 4.6 REST

In `TenantResource`, über die bestehende Besitzprüfung der Umgebung:

| Methode | Pfad | Zweck |
|---|---|---|
| `POST` | `/api/tenant/simulation/{idTenant}/forward-run` | `ForwardRunRequestDTO` → Lauf mit Status `RUNNING` |
| `GET` | `/api/tenant/simulation/{idTenant}/forward-runs` | Liste der Läufe (ohne Ergebnis-JSON) |
| `GET` | `/api/tenant/simulation/{idTenant}/forward-run/{idForwardRun}` | Status, Fortschritt, Ergebnis |
| `GET` | `/api/tenant/simulation/{idTenant}/forward-run/{idForwardRun}/path/{pathIndex}` | Diagnose eines Pfades (§4.4) |
| `POST` | `/api/tenant/simulation/{idTenant}/forward-run/{idForwardRun}/cancel` | Abbruch |
| `DELETE` | `/api/tenant/simulation/{idTenant}/forward-run/{idForwardRun}` | Löschen eines abgeschlossenen Laufs |
| `GET` | `/api/tenant/simulation/forward-run/models` | Modellkennungen und Grenzen als `ValueKeyHtmlSelectOptions` bzw. Grenzwerte |

`POST …/run` bleibt rein historisch. `ForwardRunRequestDTO` trägt `@DynamicFormField`, `@NotNull`, `@Min`/`@Max` und
`@JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)` auf jedem `LocalDate` und wird in `FormDefinitionConfig`
registriert. Fehlermeldungen sind `DataViolationException` mit punktgetrennten Feldschlüsseln (`calibration.start`,
`projection.end`, `path.count`, `block.length`, `seed`, `drawdown.threshold`).

### 4.7 Frontend

- Der Startdialog (`algo-simulation-run-start-dynamic-dialog.component.ts`) erhält die Wahl historisch / vorwärts und
  zeigt bei „vorwärts“ das Formular aus `getEntityFormDefinition('ForwardRunRequestDTO')` und die Vorschau aus §3.8.
- Neuer Tab in `simulation-run-tab-menu.component.ts` „Vorwärtsszenarien“ mit Tabelle der Läufe
  (`ColumnConfig` / `DataType`, kein Formular in derselben Komponente) und einer Ergebniskomponente: Bänderdiagramm
  (Median, 5./95. Perzentil, Plotly wie `algo-simulation-run-benchmark.component.ts`), Histogramme von Endrendite und
  maximalem Drawdown, Kennzahlentabelle mit Anzahl undefinierter Werte, Hinweistext aus §3.8.
- Kontextmenü mit `appendTo body`; Menüeinträge nur, wenn das Backend die Aktion erlaubt.
- Alle Texte als Schlüssel im Anwendungs-Bundle (`grafioschtrader-common/.../message/messages*.properties`, EN und DE).

## 5. Stufen

Jede Stufe: Ausgangslage neu prüfen → Änderungen → genannte Tests → Abnahme. Eine Stufe verlässt diese Spezifikation
erst, wenn ihre Tests grün sind.

### Stufe 1 – Marktmodell und Kalibrierung

- **Änderungen:** `AlgoForwardCalibration`, `AlgoJointBlockBootstrap`, Pfad-Startwertableitung (§3.2), Abbildung auf
  das künftige Raster samt Aufzinsung über geschlossene Börsentage (§3.3), Devisensatz gegen Mandantenwährung mit
  abgeleiteten Kreuzkursen (§3.4). Keine Persistenz, keine REST.
- **Tests (rein, ohne Spring):** gleiche Blockdaten für alle Reihen; Aufzinsung ab Eröffnungskurs; Ablehnung bei
  Datenloch, nicht endlicher Rendite und weniger als zwei Blockanfängen; Reproduzierbarkeit je Startwert und
  Pfadindex; Kreuzkurs = Quotient der beiden Kurse gegen Mandantenwährung; geschlossene Börse verschiebt die Rendite
  auf die nächste Sitzung.
- **Abnahme:** handprüfbare Fixtures mit drei Reihen und Blocklänge 2 ergeben die vorausberechnete Kursmatrix.

### Stufe 2 – Marktinterface

- **Änderungen:** `AlgoReplayMarket` (§4.1); `AlgoReplayState`, `AlgoExposureSignalService` und alle Leser auf das
  Interface umstellen; `AlgoForwardMarketData` mit Horizontgrenze.
- **Tests:** bestehende Replay-Tests unverändert grün; Test, dass `AlgoForwardMarketData` keine Beobachtung nach dem
  Entscheidungstag und keine eines anderen Pfades liefert und die Aufwärmbeobachtungen nahtlos in die erzeugten
  übergehen.
- **Abnahme:** Ausgabe eines historischen Laufs bitgleich zu vorher (Ereignisse, Kennzahlen, Vermögensreihe).

### Stufe 3 – Ledger-Port und Szenario-Ledger

- **Änderungen:** `AlgoLedgerView`, `AlgoFillSink`, `PersistedLedgerView`, `AlgoScenarioLedger`,
  `TransactionBookingRules`; Varianten von Bewertung, Rebalancing-Plan, Positionsabgleich und Scope-Evaluator mit
  `AlgoLedgerView`; `AlgoReplayAccounts` gegen den Port; `AlgoReplayDayEngine`.
- **Tests:** Gleichwertigkeitstest §4.3 mit `@ActiveProfiles("test")` gegen `grafioschtrader_t` für Long- und
  Short-Positionen, Kosten, Währungsrundung, Finanzierungsüberweisung, Budgets, einmalige Tranchen und Nachkäufe;
  bestehende Replay-Tests grün.
- **Abnahme:** historischer Lauf bitgleich zu vorher; Szenario-Ledger und persistiertes Ledger stimmen auf allen
  Fixtures Tag für Tag überein.

### Stufe 4 – Vorwärtslauf im Backend

- **Änderungen:** Entitäten, Migration, Exportdefinitionen, Limit, Global-Parameter, `AlgoForwardScenarioService`,
  REST (§4.6), Fähigkeitsprüfung (§3.5), Kennzahlen und Aggregation (§3.7), Laufprotokoll-Spalten, NLS-Schlüssel.
- **Tests:** reine Tests für Quantile `(n - 1) * p`, Verlusthäufigkeit, Schwellenanteil (strikt), pfadweisen Drawdown,
  Pfade ohne Handel und undefinierte Kennzahlen; Integrationstests für Berechtigung (fremde Umgebung), Limits,
  Ablehnungen der Fähigkeitsprüfung, Abbruch (keine Aggregate), `INTERRUPTED` nach verlorenem Worker,
  Reproduzierbarkeit zweier Läufe mit gleichem Startwert, Unberührtheit von `transaction`, `hold_*`, `historyquote`,
  `algo_event_log` und `algo_simulation_result`, Löschen der Umgebung entfernt alle Vorwärtsdaten;
  `ExportDefinitionCoverageTest` und `EntityLimitSeedGuardTest` grün.
- **Abnahme:** ein Lauf über eine Fixture-Umgebung liefert handgeprüfte Bänder und Verteilungen.

### Stufe 5 – Oberfläche und Handbuch

- **Änderungen:** §4.7; gt-user-manual-Abschnitt zu Vorwärtsszenarien mit Modell, Annahmen, Grenzen aus §3.5 und
  Lesart aus §3.8 (`update-user-manual`-Skill).
- **Tests:** `npm test` für reine Hilfsfunktionen der Ergebnisaufbereitung; ein Playwright-Spec im Bereich vor den
  Teardown-Specs, der einen Lauf startet, das Ergebnis prüft und den Lauf wieder löscht (selbstreinigend).
- **Abnahme:** Lauf von der Oberfläche aus startbar, abbrechbar, löschbar; unvollständige Läufe sichtbar als solche.

### Stufe 6 – Weitere Zahlungsströme

- **Änderungen:** Depotgebühren (`AlgoReplayCustodyService`), Sollzinsen (`AlgoReplayOverdraftInterest`) und
  Daueraufträge (`AlgoReplayStandingOrderService`) gegen `AlgoLedgerView` / `AlgoFillSink` umstellen und im
  Vorwärtspfad ausführen; externe Zahlungsströme gehen wie im historischen Lauf als `externalCashFlow` in die
  Kennzahlen. Die Ablehnungen aus §3.5 entfallen.
- **Tests:** Gleichwertigkeit persistiert / Szenario für Gebühren, Zinsen und Daueraufträge; Verlusthäufigkeit
  berücksichtigt Einzahlungen nicht als Gewinn.
- **Abnahme:** eine Umgebung mit Depotgebührenmodell und monatlichem Dauerauftrag läuft vorwärts und rückwärts mit
  denselben Buchungsregeln.

## 6. Entscheidungen

| Frage | Entscheidung | Grund |
|---|---|---|
| Ledger je Pfad | Szenario-Ledger im Speicher hinter Ports; gemeinsame Rechenwege | Datenbank-Buchungen je Pfad sind um Grössenordnungen zu langsam und verändern die Umgebung |
| Fortsetzen unterbrochener Läufe | nein, `INTERRUPTED` und neu starten | gleiche Regel wie der historische Lauf; spart Wiederanlauflogik und Doppelzählungsschutz |
| Parallelität | ein Worker je Lauf, Pfade nacheinander | Reproduzierbarkeit ohne Aggregationsreihenfolge, Ressourcen über `MAX_CONCURRENT_RUNS` begrenzt |
| Gleichzeitige Läufe auf einer Umgebung | höchstens einer, historisch oder vorwärts | eine Reservierung in `AlgoReplayRunRegistry`, keine zweite Sperrlogik |
| Löschen während eines Laufs | verweigert | bestehendes Verhalten von `deleteSimulationTenant` |
| Feiertage im historischen Raster | Nicht-Handelstag mit Rendite 0, kein Datenloch | sonst wäre jedes Portfolio mit zwei Börsen unzulässig |
| Ausschüttungen | nicht modelliert, Konvention ausgewiesen | Bootstrap auf Kursrenditen; zukünftige Ausschüttungen hätten keine Datengrundlage |
| Ergebnis-Ablage | eigene Tabellen, nicht `algo_simulation_result` | dort gilt ein Lauf je Umgebung (`UK_AlgoSimulationResult`) |

## 7. Nicht im Umfang

- Start aus dem Endbestand eines historischen Laufs.
- Korrelierte geometrische Brownsche Bewegung; sie kann später dieselbe Generator-Schnittstelle implementieren.
- Explizite Stresspfade; sie blieben von Monte-Carlo-Verteilungen unterscheidbar, trügen keine unterstellte
  Eintrittswahrscheinlichkeit und flössen nicht in Bootstrap-Bänder ein.
- Der visuelle Rete.js-Editor für Einstiegs-, Gewinn-, Verlust-, Risiko-, Abkühl- und Universumsknoten mit
  YAML-Synchronisation.
- Direkte Anleihen, Margin-Instrumente und Derivate im Vorwärtspfad.
