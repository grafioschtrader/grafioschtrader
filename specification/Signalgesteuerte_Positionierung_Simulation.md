# Signalgesteuerte Positionierung in der historischen Simulation

**Code baseline:** backend 0.40.3, highest Flyway script `V0_40_4__gnet_library_rename.sql`; highest test migration
`V22__gnet_library_rename.sql`.

## 1. Ziel und Umfang

Die historische Simulation erhält einen Strategietyp, der den Bestand von Wertpapieren anhand eines Kurssignals
zwischen zwei Zielanteilen umschaltet: einem Anteil im Zustand „investiert“ und einem Anteil im Zustand „reduziert“.
Das Signal ist kein fest verdrahteter Indikator, sondern ein Paar boolescher Ausdrücke in der vorhandenen
EvalEx-Ausdruckssprache der Alarme. Damit sind unter anderem diese Szenarien Einstellungen derselben Strategie:

| Szenario | Stichprobe | Einstieg | Ausstieg | Anteil investiert / reduziert |
|---|---|---|---|---|
| SMA 200 täglich | `SAMPLE_DAILY` | `PRICE > SMA(200)` | `PRICE < SMA(200)` | 100 / 0 |
| 10-Monats-SMA am Monatsende | `SAMPLE_MONTH_END` | `PRICE > SMA(10)` | `PRICE < SMA(10)` | 100 / 0 |
| SMA 200 mit Band (Hysterese) | `SAMPLE_DAILY` | `PRICE > SMA(200) * 1.02` | `PRICE < SMA(200) * 0.98` | 100 / 0 |
| Gleitende Durchschnitte kreuzen | `SAMPLE_DAILY` | `SMA(50) > SMA(200)` | `SMA(50) < SMA(200)` | 100 / 0 |
| EMA statt SMA | `SAMPLE_DAILY` | `PRICE > EMA(200)` | `PRICE < EMA(200)` | 100 / 0 |
| Absolutes Momentum 12 Monate | `SAMPLE_MONTH_END` | `PRICE > CLOSE(12)` | `PRICE < CLOSE(12)` | 100 / 0 |
| Halbieren statt Verkaufen | `SAMPLE_DAILY` | `PRICE > SMA(200)` | `PRICE < SMA(200)` | 100 / 50 |
| Wochenschluss gegen 40-Wochen-SMA | `SAMPLE_WEEK_END` | `PRICE > SMA(40)` | `PRICE < SMA(40)` | 100 / 0 |
| Ausbruch mit Volatilitätsfilter | `SAMPLE_DAILY` | `PRICE >= HIGHEST(100) AND VOLA(20) < 30` | `PRICE <= LOWEST(50)` | 100 / 0 |

Jedes Szenario lässt sich auf drei Arten binden: an die eigene Kursreihe jedes gesteuerten Wertpapiers, an ein
gemeinsames Referenzpapier für alle Wertpapiere eines Knotens (z. B. ein Weltindex für ein Aktiendepot), oder je
Anlageklasse an ein eigenes Referenzpapier (je eine Strategie am Anlageklassenknoten).

Ein Szenarienvergleich entsteht über die vorhandenen Mittel: je Szenario ein eigenes AlgoTop mit eigener
Simulationsumgebung, und als Buy-and-hold-Vergleich dieselbe Hierarchie ohne die Signalstrategie. Eine
Übereinstimmung mit den Ergebnissen einer Veröffentlichung wird nicht zugesagt.

Geliefert werden Strategietyp, Konfiguration mit Vorlagen, Prüfung beim Speichern und in der Laufbereitschaft,
Auswertung und Buchung im Replay, Zusammenspiel mit Erstkauf und Rebalancing, Protokoll und Tests. Die Strategie wirkt
nur in der historischen Simulation.

## 2. Entscheidungen

| Thema | Entscheidung |
|---|---|
| Signaldefinition | Zwei boolesche EvalEx-Ausdrücke (Einstieg, Ausstieg) über die Funktionen der Alarm-Ausdrücke mit `IndicatorData.SERIES`. Kein eigener Indikatorcode. |
| Gleichstand, Überschneidung | Ist weder Einstieg noch Ausstieg wahr, bleibt der Zustand. Sind beide wahr, bleibt der Zustand ebenfalls, und der Beginn dieser Lage wird protokolliert. |
| Zielgrösse | Strategischer Zielbetrag des Blatts aus den Hierarchiegewichten, multipliziert mit dem Anteil des Zustands. Frühere Stückzahlen werden nicht gespeichert. |
| Nicht investierter Anteil | Bleibt Cash auf den Konten der Umgebung. Keine Hochgewichtung anderer Blätter, kein Ersatzinstrument. |
| Richtung einer Zustandsorder | Ein Wechsel nach „investiert“ kauft nur ein Defizit, ein Wechsel nach „reduziert“ verkauft nur einen Überhang. |
| Ausführung | Nächster zulässiger Schlusskurs strikt nach dem Entscheidungstag, über den vorhandenen Replay-Buchungsweg. |
| Drift im gleichen Zustand | Korrigiert nur der Rebalancing-Checkpoint, gegen die mit dem Zustandsanteil skalierten Ziele. |
| Ohne Rebalancing-Strategie | Lauffähig. Die Signalstrategie baut dann selbst auf und ab, Drift wird nie korrigiert. |
| Zustand | Lebt nur im Lauf, beginnt bei `UNKNOWN`, wird nicht gespeichert. |
| Speicherung | Neuer Enum-Wert, Konfiguration im vorhandenen `algo_strategy.strategy_config`. Keine Tabelle, keine Migration. |
| Live-Betrieb | Kein Alarm, keine Meldung, kein Auftrag. Der Live-Rebalancing-Bericht behandelt die Blätter wie ohne Signalstrategie. |
| Überlappung | Zwei aktive Signalstrategien oder Signal und Mean Reversion auf demselben Blatt blockieren den Lauf. Keine Vorrangregel zwischen Eltern- und Kindknoten. |
| Kopplung an Erstkauf und Rebalancing | Ausschliesslich über `ExposureScales` (§9.1). Eine künftige Signalart liefert denselben Datensatz und braucht keinen weiteren Eingriff in den Plan. |

## 3. Ausgangslage im Code

`AlgoHistoricalReplayService.replayDay` (`AlgoHistoricalReplayService.java:844`) bucht Dividenden und Fälligkeiten,
bewertet den Tag, führt dann entweder `purchaseInitial` oder `rebalance` aus und zum Schluss `applyProposals` der
Mean Reversion. Ob Mean Reversion läuft, entscheidet `AlgoMeanReversionScopeEvaluator.hasActiveMeanReversion` einmal
beim Start.

`AlgoReplayBooking.book` (`AlgoReplayBooking.java:106`) bestimmt den Ausführungstag mit
`AlgoReplayCalendar.nextEligibleClose`, der am Tag nach dem Entscheidungstag zu suchen beginnt. Mit
`idAlgoStrategy == null` bucht die Methode selbst, finanziert Käufe über interne Transfers und setzt
`algoFillId = <run>:R:<security>:<fillDate>:<type>`. Mit gesetzter Strategie gibt sie die Transaktion ungespeichert
zurück, weil der Mean-Reversion-Adapter sie bucht. Das Depot eines Verkaufs wählt `AlgoReplayAccounts.resolve`: ist
für das Papier ein Depot etabliert, wird immer dieses verwendet. Ein auf zwei Depots verteilter Bestand lässt sich so
nicht vollständig verkaufen. `processTerminalEvent` umgeht das mit der statischen Methode
`AlgoHistoricalReplayService.terminalHoldings(ledger, security, through, splits)`, die den Bestand je Depot nettet,
und mit `AlgoReplayBooking.terminalClose` auf einem vorgegebenen Depot.

`transaction` trägt `UNIQUE (id_tenant, algo_fill_id)`. Ein Signalverkauf mit dem Präfix `:R:` würde mit einer
Rebalancing-Order desselben Papiers am selben Ausführungstag kollidieren.

`AlgoReplayMarketData.history` liefert das Präfix der aufsteigenden Kursliste bis zum angefragten Tag, höchstens
`OBSERVATION_WINDOW = 1200` Beobachtungen; geladen werden `1200 + Kalendertage des Laufs`. Die Liste enthält jede
Zeile von `historyquote`, auch `FILLED_NON_TRADE_DAY` (1) und `FILL_GAP_BY_CONNECTOR` (6). Kurse in `historyquote`
sind split-bereinigt; ein Verhältnis Kurs zu Durchschnitt ist gegen einen gemeinsamen Faktor des Fensters invariant.

`AlertExpressionSupport` (Server, Paket `grafioschtrader.evalex`) prüft Ausdrücke: Variablen `PRICE`, `PREVCLOSE`,
`OPEN`, `HIGH`, `LOW`, `VOLUME`; Reihenfunktionen `SMA`, `EMA`, `RSI`, `HIGHEST`, `LOWEST`, `ZSCORE`, `MAXDD`, `ATR`,
`CLOSE`, `VOLA` mit einem ganzzahligen Literal 1..999 (`CLOSE` 0..999, `VOLA` 2..999); dazu `RS`, `BETA`
(`BENCHMARK`) und Dividendenfunktionen (`DIVIDENDS`). `IndicatorFunctionSet` rechnet über eine
`IndicatorSeries`. `SmaFunction` liefert das Mittel der letzten `n` Schlusskurse einschliesslich des jüngsten und
verlangt mindestens `n + 1` Beobachtungen (`SmaFunction.computeSma`). Fehlende Daten melden die Funktionen mit
`IndicatorUnavailableException` und einem `IndicatorCellStatus` (`NO_HISTORY`, `INVALID_DATA`, …).

`AlgoRebalancingService.isTactical` (`AlgoRebalancingService.java:860`) macht eine ganze Anlageklasse taktisch, sobald
an ihr oder einem ihrer Blätter eine Strategie hängt, die weder `AS_HOLDING_TOP_REBALANCING` noch ein Alarmtyp ist.
Eine taktische Klasse kauft weder im Erstkauf noch am Checkpoint.

`AlgoAlertScopeResolver.resolveForAlgoTop` bindet Strategien am Top an die Wertpapiere der Watchlist, nicht an die
Blätter der Hierarchie. Für die Signalstrategie gilt eine eigene Auflösung (§5).

`AlgoStrategyImplementationType` endet bei `AS_OBSERVED_SECURITY_EXPRESSION((byte) 71)`. Der TypeScript-Spiegel
`frontend/src/app/shared/types/algo.strategy.implementation.type.ts` trägt keinen `Corresponds to backend`-Marker und
wird von `enum.mirror.spec.ts` nicht geprüft.

## 4. Strategietyp und Konfiguration

### 4.1 Typ und Bindung

- `AlgoStrategyImplementationType.AS_EXPOSURE_SIGNAL((byte) 72)`. Die Spalte `algo_strategy_impl` ist `tinyint`.
- Der TypeScript-Spiegel erhält `AS_EXPOSURE_SIGNAL = 72` und die Kopfzeile
  `Corresponds to backend: grafioschtrader-common/src/main/java/grafioschtrader/algo/strategy/model/AlgoStrategyImplementationType.java`,
  womit `enum.mirror.spec.ts` das Paar prüft.
- `StrategyHelper` bindet `ExposureSignalConfig` als Top-, Anlageklassen- und Wertpapiermodell,
  `complexConfigClass = null`, `canRepeatSameLevel = false`.
- `StrategyHelper.getFormDefinitionsByAlgoStrategyImpl` setzt für diesen Typ `defaultValues` aus der Vorlage
  `SMA_200_DAILY` und füllt das neue Feld `InputAndShowDefinitionStrategy.presets` (§4.4).

### 4.2 `ExposureSignalConfig`

Paket `grafioschtrader.algo.strategy.model.exposure`, gelesen über `AlertConfigAdapter`, mit Getter und Setter für
jedes Feld. Neue Enums im selben Paket: `ExposureSignalBinding { SIGNAL_OWN, SIGNAL_REFERENCE }` und
`ExposureSampleFrequency { SAMPLE_DAILY, SAMPLE_WEEK_END, SAMPLE_MONTH_END }`.

| Feld | Typ | Regel |
|---|---|---|
| `signalBinding` | `ExposureSignalBinding` | Pflicht |
| `idReferenceSecurity` | `Integer` | Pflicht genau bei `SIGNAL_REFERENCE`, sonst null |
| `sampleFrequency` | `ExposureSampleFrequency` | Pflicht |
| `enterExpression` | `String`, ≤ 500 | Pflicht, boolesch |
| `exitExpression` | `String`, ≤ 500 | Pflicht, boolesch |
| `investedPercentage` | `Double` | 0 < Wert ≤ 100, Vorgabe 100 |
| `reducedPercentage` | `Double` | 0 ≤ Wert < `investedPercentage`, Vorgabe 0 |

`ExposureSignalConfigValidator.executable(ExposureSignalConfig)` prüft alle Regeln dieser Tabelle und §4.3 und wirft
`IllegalArgumentException` mit einem lesbaren Text. Sie ist die einzige Prüfung; Speichern (§10.1) und Bereitschaft
(§10.2) rufen sie.

### 4.3 Ausdrücke

- Prüfung mit `AlertExpressionSupport.validate(text, EnumSet.of(IndicatorData.SERIES))`; Fundamentaldaten,
  Benchmark- und Dividendenfunktionen sind damit ausgeschlossen.
- `AlertExpressionSupport.resultType(text)` muss `IndicatorResultType.BOOLEAN` sein.
- Neue Methode `AlertExpressionSupport.maxObservations(String text)`: grösste Zahl von Stichproben, die ein
  Indikatoraufruf des Ausdrucks verlangt (`n + 1` für `SMA`, `EMA`, `RSI`, `CLOSE`, `VOLA`, `MAXDD`, `ATR`; `n` für
  `HIGHEST`, `LOWEST`, `ZSCORE`; mindestens 2 wegen `PREVCLOSE`). Die Werte folgen den Fensterregeln von
  `IndicatorFunctionSet.window` und den Funktionsklassen.
- Obergrenze der Stichproben je Frequenz, damit der Vorlauf ins Signalfenster passt (§6.3):
  `SAMPLE_DAILY` 1000, `SAMPLE_WEEK_END` 371, `SAMPLE_MONTH_END` 83. Grundlage ist `SIGNAL_WINDOW = 2600` Tageszeilen
  geteilt durch die höchstmögliche Zahl Zeilen je Stichprobe (1, 7, 31, wegen Krypto-Kalendern).

Bindung der Variablen an einem Stichprobentag: `PRICE` ist der Schlusskurs der Stichprobe, `PREVCLOSE` der
Schlusskurs der vorherigen Stichprobe, `OPEN`, `HIGH`, `LOW`, `VOLUME` die Werte der Tageszeile der Stichprobe, sofern
gesetzt. Ein Ausdruck mit einer nicht gebundenen Variablen ergibt an diesem Tag keine Entscheidung
(`EXPOSURE_INVALID_DATA`). Die Funktionen rechnen über die Stichprobenreihe: `SMA(10)` bei `SAMPLE_MONTH_END` ist der
Durchschnitt der letzten zehn Monatsschlüsse einschliesslich des aktuellen.

### 4.4 Vorlagen

Backend-Enum `ExposureSignalPreset` mit den Szenarien aus §1 (`SMA_200_DAILY`, `SMA_10_MONTH_END`,
`SMA_200_BAND_2`, `SMA_50_200_CROSS`, `EMA_200_DAILY`, `MOMENTUM_12_MONTH_END`, `SMA_200_HALVE`, `SMA_40_WEEK_END`,
`BREAKOUT_100_VOLA`). `InputAndShowDefinitionStrategy.presets` liefert je Vorlage Schlüssel und Werte von
`sampleFrequency`, `enterExpression`, `exitExpression`, `investedPercentage`, `reducedPercentage`. Eine Vorlage setzt
nie `signalBinding` oder `idReferenceSecurity` und wird nicht gespeichert; gespeichert werden nur die Felder.

## 5. Gesteuerte Wertpapiere

Neue Komponente `AlgoExposureScopeResolver` (Server, `grafioschtrader.service`). Für ein AlgoTop und optional die
`AlgoReplayAllocation` des Laufs liefert sie je aktiver Signalstrategie (`AlgoStrategy.isActivatable()`):

- Strategie am Top: alle Wertpapierblätter aller Anlageklassen des Tops;
- Strategie an einer Anlageklasse: deren Blätter;
- Strategie an einem Wertpapierknoten: dieses Blatt.

Blätter ohne Security und Blätter, die die Allokation des Laufs ausschliesst (`AlgoReplayAllocation.securities`),
gehören nicht dazu. Gezählt wird je Security-Id. Ein reines Aktiensignal entsteht durch den Zuschnitt des Knotens;
es gibt keinen Filter nach Anlageklassentyp.

Beobachtete Reihe: bei `SIGNAL_OWN` jedes gesteuerte Blatt für sich, bei `SIGNAL_REFERENCE` nur
`idReferenceSecurity`, deren Zustand jedes gesteuerte Blatt der Strategie übernimmt. Das Referenzpapier wird nicht
gekauft, muss kein Blatt sein und geht nicht in die Bewertung ein.

## 6. Signalreihe und Stichproben

### 6.1 Reihe

Neue Methode `AlgoReplayMarketData.signalHistory(Integer security, LocalDate through)`: aufsteigende
`Historyquote`-Zeilen bis `through`, ohne `FILLED_NON_TRADE_DAY` und `FILL_GAP_BY_CONNECTOR`, höchstens
`SIGNAL_WINDOW = 2600` Zeilen. Sie lädt aus einem eigenen Cache mit Ladegrenze `SIGNAL_WINDOW + Kalendertage des
Laufs` und wendet dieselbe Präfixregel und dieselbe Horizontprüfung wie `history` an. `history` und
`OBSERVATION_WINDOW` bleiben unverändert. Das Ergebnis wird in `IDateCloseHighLow`-Records kopiert, nicht als Entität
an die Funktionen gereicht.

### 6.2 Stichprobentermine

Eine Stichprobenperiode ist bei `SAMPLE_DAILY` der Tag, bei `SAMPLE_WEEK_END` die ISO-Woche (Montag bis Sonntag), bei
`SAMPLE_MONTH_END` der Kalendermonat. Ihr letzter Sitzungstag kommt aus dem Börsenkalender der beobachteten Reihe:
neue Methode `AlgoReplayCalendar.lastSession(Security security, LocalDate periodStart, LocalDate periodEnd)` mit
derselben Sitzungslogik wie `nextEligibleClose` (Wochenende, `trading_days_minus` der Börse, Krypto täglich).

An jedem Lauftag `D` aus `AlgoReplayCalendar.runDates` gilt je beobachteter Reihe:

- `SAMPLE_DAILY`: Es wird entschieden, wenn `signalHistory` eine Zeile mit Datum genau `D` enthält. Ein Tag ohne
  eigene Sitzung lässt den Zustand stehen und schreibt nichts.
- `SAMPLE_WEEK_END`, `SAMPLE_MONTH_END`: Es wird die jüngste noch nicht ausgewertete Periode entschieden, deren
  letzter Sitzungstag `≤ D` liegt. Trägt die letzte Zeile dieser Periode nicht das Datum des letzten Sitzungstags,
  entsteht keine Entscheidung, sondern eine Zeile `UNAVAILABLE` mit `EXPOSURE_QUOTE_MISSING`; die Periode gilt als
  ausgewertet. Ein Lauf, der vor dem letzten Sitzungstag einer Periode endet, wertet sie nicht aus.

Entscheidungstag ist `D`. Eine Periode, deren letzter Sitzungstag vor dem ersten Lauftag liegt, wird nicht
ausgewertet; rückwirkende Orders entstehen nicht.

Die Stichprobenreihe einer Periode `P` besteht aus dem letzten Eintrag jeder Periode bis einschliesslich `P`, aus der
bis `D` sichtbaren `signalHistory`. Frühere Perioden ohne Zeile am letzten Sitzungstag gehen mit ihrer letzten Zeile
ein; nur die entscheidende Stichprobe verlangt den exakten Sitzungstag.

### 6.3 Vorlauf

Der Vorlauf darf vor dem Eröffnungsdatum liegen. Wirft eine Funktion `NO_HISTORY`, entsteht keine Entscheidung und
einmal je Reihe eine Zeile `UNAVAILABLE` mit `EXPOSURE_HISTORY_SHORT`, bis die Reihe erstmals auswertbar war.
`INVALID_DATA` schreibt `EXPOSURE_INVALID_DATA` am betroffenen Tag. Die Obergrenzen aus §4.3 garantieren, dass ein
abgeschnittenes Fenster nie die Ursache ist, solange das Papier genug Geschichte hat.

## 7. Zustand und Zielanteil

### 7.1 Zustandswechsel

`AlgoReplayState.exposure` hält je Strategie und beobachteter Reihe einen `ExposureRegime` (`UNKNOWN`, `INVESTED`,
`REDUCED`) sowie die Liste offener Restaufträge (§8.3). Jeder Lauf beginnt mit `UNKNOWN`.

Reine Entscheidungsfunktion `ExposureSignalEvaluator.decide(series, config, previous)` ohne Spring-Kontext. Sie
liefert neuen Zustand, Status und die Werte aller Indikatoraufrufe der beiden Ausdrücke:

| Einstieg | Ausstieg | Neuer Zustand |
|---|---|---|
| wahr | falsch | `INVESTED` |
| falsch | wahr | `REDUCED` |
| falsch | falsch | unverändert |
| wahr | wahr | unverändert; Beginn dieser Lage einmal als `UNAVAILABLE` `EXPOSURE_SIGNAL_AMBIGUOUS` |

Verglichen wird mit dem Ergebnis von EvalEx ohne zusätzliche Toleranz. Aus `UNKNOWN` bleibt der Zustand bei
„unverändert“ `UNKNOWN`.

### 7.2 Zielbestand eines Blatts

Neue Methode `AlgoRebalancingService.exposureTargets(Integer idTenant, AlgoTop algoTop, LocalDate date,
ClosingPrices market, Set<Integer> securities)`. Sie verwendet dieselbe Bewertung wie `evaluate`
(`valuation.value(…, targetCurrencies(…))`, `requireAvailable`) und die Allokation des Laufs und liefert je Security:

```text
strategicTarget_i = equity × top% × class% × weight_i / 1_000_000      (Mandantenwährung)
exposure_i        = aktueller Bestand bewertet zum Schlusskurs von date (Mandantenwährung)
unitValue_i       = Wert einer Einheit in Mandantenwährung (UnitValues)
```

`top%`, `class%`, `weight_i` sind die elternrelativen `percentage` von `AlgoTop`, `AlgoAssetclass`, `AlgoSecurity`.
Ein Papier in zwei Anlageklassen ist für gesteuerte Blätter ausgeschlossen (§10.2). Toleranz, Checkpoint-Intervall
und `maxTradedSecuritiesPerAssetclass` wirken hier nicht.

Ziel im Zustand: `target_i = strategicTarget_i × anteil / 100` mit `anteil = investedPercentage` bei `INVESTED`
und `reducedPercentage` bei `REDUCED`.

## 8. Ausführung im Replay

### 8.1 Einhängepunkt

`AlgoHistoricalReplayService` erhält `AlgoExposureSignalService` (Server, Bean). Beim Start setzt `replay` nach
`hasActiveMeanReversion` das Feld `state.exposureConfigured`; die Konfigurationen werden dabei einmal gelesen und im
Zustand gehalten. `replayDay` ruft nach `observeEquity` und vor `purchaseInitial` / `rebalance` die neue Methode
`applyExposureSignals(state, date)`:

1. offene Restaufträge nachziehen (§8.3);
2. jede beobachtete Reihe gemäss §6.2 auswerten;
3. bei Zustandswechsel Orders der betroffenen Blätter bilden: zuerst alle Verkäufe, dann alle Käufe.

Wie `applyProposals` öffnet die Auswertung eine eigene Lese-Transaktion, die vor der ersten Buchung endet.

### 8.2 Orders

Bei einem Wechsel nach `REDUCED` (auch aus `UNKNOWN`) für jedes gesteuerte Blatt mit
`exposure_i > target_i + 1e-8`:

1. Ausführungstag mit `AlgoReplayCalendar.nextEligibleClose` (erfasste Lebensdaten wie in `book`);
2. Bestand je Depot mit `AlgoHistoricalReplayService.terminalHoldings(ledger, security, fillDate, splits)` aus dem
   bisher gebuchten Ledger der Umgebung, also einschliesslich kopierter Eröffnungsbestände, Bestände ohne Strategie-Id
   und bereits gebuchter, später datierter Fills;
3. bei `target_i = 0` jeden Depotbestand vollständig verkaufen, sonst `(exposure_i − target_i) / unitValue_i` Einheiten,
   abgetragen in aufsteigender Depot-Id.

Bei einem Wechsel nach `INVESTED` (auch aus `UNKNOWN`) für jedes gesteuerte Blatt mit
`exposure_i < target_i − 1e-8` einen Kauf über `(target_i − exposure_i) / unitValue_i` Einheiten. Übersteigt die Summe
der Kaufdefizite eines Tages das freie Cash des Bewertungs-Snapshots, werden alle Defizite dieses Tages mit
`freiesCash / ΣDefizit` gekürzt; der gekürzte Teil wird Restauftrag.

Gebucht wird über die neue Methode `AlgoReplayBooking.bookExposure(state, security, idAlgoStrategy, signalId,
PositionHolding holding, units, type, decisionDate)`. Sie teilt sich Preis-, Kosten-, Steuer-, FX- und
Leistbarkeitslogik mit `book`, bucht selbst über `TransactionJpaRepositoryImpl.saveOnlyAttributes`, finanziert Käufe
wie der Rebalancing-Pfad und verkauft bei gesetztem `holding` auf dessen Depot und Geldkonto. Sie setzt:

```text
idAlgoStrategy = Strategie
algoSignalId   = <run>:E:<idAlgoStrategy>:<beobachtete Security>:<Stichprobendatum>:<INVESTED|REDUCED>
algoFillId     = <run>:E:<idAlgoStrategy>:<idSecurity>:<idSecurityaccount>:<fillDate>:<type>
```

Die gemeinsame `algoSignalId` aller Blätter eines Referenzsignals ist die Signalidentität. Ausgeschlossene
Instrumente (`REPLAY_INSTRUMENT_EXCLUDED`), Margin-Instrumente (`REPLAY_MARGIN_UNSUPPORTED`) und Tage ausserhalb der
Lebensdaten (`tradableOn`) bleiben verwehrt. Ein Fehler bei einem Blatt verhindert die Orders der übrigen nicht. Nach
der Buchung werden wie in `bookProposalFill` `costs`, `fx`, `custody`, `taxes`, `accounts.remember` und
`roundTrips.add(idAlgoStrategy, …)` nachgeführt.

### 8.3 Restaufträge

Ein Kauf, den Leistbarkeit, Kürzung oder ein verwehrter Tag nicht voll ausführt, und ein Verkauf, der verweigert
wurde, bleiben als Restauftrag mit dem am Entscheidungstag eingefrorenen `target_i` in Mandantenwährung stehen. An
jedem folgenden Lauftag wird das Defizit beziehungsweise der Überhang gegen dieses Ziel neu bewertet und erneut
gebucht, höchstens an fünf Lauftagen (wie `MAX_REBALANCE_FOLLOW_UP_DAYS`). Danach entsteht eine Zeile `UNAVAILABLE`
mit `EXPOSURE_TARGET_INCOMPLETE` und dem Restbetrag. Ein Zustandswechsel derselben Reihe verwirft ihre Restaufträge;
bereits gebuchte Fills bleiben. Ein späterer Stichprobentag im gleichen Zustand erzeugt keine neue Order. Restaufträge
am Laufende erscheinen als `EXPOSURE_TARGET_INCOMPLETE` am Enddatum.

## 9. Zusammenspiel mit Erstkauf und Rebalancing

### 9.1 `ExposureScales`

Record `ExposureScales(Map<Integer, Double> scale, Set<Integer> frozen)` mit `ExposureScales.NONE`. Am Lauftag `D`
baut `AlgoExposureSignalService` ihn für jedes gesteuerte Blatt:

- `frozen`: Zustand `UNKNOWN`, Zustandswechsel an `D`, ein Fill mit Ausführungstag nach `D` aus einer Signalorder
  oder ein offener Restauftrag;
- sonst `scale = anteil / 100` des Zustands.

Nicht gesteuerte Blätter fehlen in beiden und behalten Skala 1.

### 9.2 Änderungen in `AlgoRebalancingService`

- `plan(…, market)`, `followUpPlan` und `initialPlan` erhalten den Parameter `ExposureScales`; alle bestehenden
  Aufrufer ausserhalb des Replays übergeben `ExposureScales.NONE`, das Verhalten bleibt dort unverändert.
- Je Anlageklasse mit Zielprozent `c` und Mitgliedern mit Gewicht `w_i` werden eingefrorene Mitglieder aus Ziel und
  Ist-Exposure der Klasse genommen und erhalten eine Zeile `REBALANCE_HOLD` mit `REBALANCE_EXPOSURE_FROZEN`. Für die
  übrigen Mitglieder `A` gilt:

  ```text
  t_i  = c × w_i / 100
  c'   = Σ_{i∈A} t_i × scale_i               effektives Klassenziel
  w'_i = t_i × scale_i / c' × 100             Gewicht im Allokator (bei c' = 0: Klassenziel 0)
  ```

  `bucketInputs`, `fundingSales`, `allocateClass` und `securityLines` rechnen mit `c'` und `w'_i`.
  `requireWeightsComplete` prüft weiterhin die rohen Gewichte. Das Topbudget bleibt unverändert, deshalb bleibt der
  nicht investierte Anteil Cash und andere Klassen werden nicht hochgerechnet.
- `isTactical` zählt `AS_EXPOSURE_SIGNAL` nicht als Einstiegsstrategie. Eine Signalstrategie an einem einzelnen Blatt
  schliesst damit die übrigen Blätter der Klasse nicht vom Aufbau aus.

`purchaseInitial`, `rebalance` und `completeCheckpoint` übergeben die `ExposureScales` des Tages. Damit kauft der
Erstkauf ein gesteuertes Blatt nur im Zustand `INVESTED` bis zum skalierten Ziel; ein Blatt in `UNKNOWN` bleibt
unangetastet, sein Anteil bleibt Cash. Der Checkpoint korrigiert Drift gesteuerter Blätter gegen das skalierte Ziel
mit Toleranz, Band und Höchstzahl gehandelter Papiere wie bei jedem anderen Blatt.

## 10. Gültigkeit

### 10.1 Speichern

`AlgoStrategyJpaRepositoryImpl.saveOnlyAttributes` erhält einen Zweig für `AS_EXPOSURE_SIGNAL`: bei
`isActivatable()` `ExposureSignalConfigValidator.executable`, sonst nur das Lesen über `AlertConfigAdapter`, damit
inaktive Entwürfe unvollständig sein dürfen. Fehler werden wie die übrigen Zweige als `strategy.config` /
`algo.strategy.config.invalid` gemeldet. `alertEnabled` wird für diesen Typ immer `false` gespeichert.

### 10.2 Bereitschaft

`AlgoTopReadinessService.check` erhält `checkExposureSignal`; blockierende Befunde verhindern Simulation und Lauf über
`requireReadyForReplay`.

| Code | Blockierend | Bedingung |
|---|---|---|
| `algo.readiness.exposure.config` | ja | Aktive Strategie, deren Konfiguration `executable` nicht besteht. |
| `algo.readiness.exposure.reference` | ja | `SIGNAL_REFERENCE` mit unbekannter Security, einem Währungspaar, einer für den Eigentümer nicht sichtbaren privaten Security, oder einer Security ohne Börse und ohne Krypto-Kalender. |
| `algo.readiness.exposure.overlap` | ja | Zwei aktive Signalstrategien steuern dasselbe Blatt, oder ein gesteuertes Blatt trägt eine aktive `AS_OBSERVED_SECURITY_MEAN_REVERSION_DIP`. |
| `algo.readiness.security.ambiguous` | ja für gesteuerte Blätter | Vorhandener Code; ein gesteuertes Papier in zwei Anlageklassen blockiert wie bei Mean Reversion. |
| `algo.readiness.exposure.weight` | nein | Ein gesteuertes Blatt hat Gewicht 0; es wird nur verkauft, nie gekauft. |

### 10.3 Laufstart

`AlgoHistoricalReplayService.prepare` lehnt nach `requireCouponRates` einen Lauf ab, wenn ein
Wertpapier-Dauerauftrag der Umgebung (`StandingOrderSecurity`, `validTo` nach dem Eröffnungsdatum) ein gesteuertes
Blatt kauft oder verkauft: `DataViolationException("id.algo.top", "gt.simulation.exposure.standing.order",
{Name des Papiers})`. Geld-Daueraufträge bleiben zulässig.

## 11. Live-Betrieb

`AlgoAlertEvaluationCoordinator.TYPES` erhält den Typ nicht, `AlgoAlarmEvaluationService` keinen Zweig. Der Live-
Rebalancing-Bericht übergibt `ExposureScales.NONE`. Alarme auf denselben Papieren, auch
`AS_OBSERVED_SECURITY_MA_CROSSING`, bleiben zulässig und handeln nicht.

## 12. Protokoll und Ergebnis

| Zeile | Wann | Inhalt |
|---|---|---|
| `DECISION` | je Zustandswechsel einer Reihe, auch aus `UNKNOWN` | `idAlgoStrategy`, `idSecuritycurrency` = beobachtete Security, `price` = Stichprobenkurs, Grund `EXPOSURE_SIGNAL_INVESTED` oder `EXPOSURE_SIGNAL_REDUCED` |
| `FILL` | je gebuchte Signalorder | wie `bookProposalFill`, Grund wie die Entscheidung |
| `UNAVAILABLE` | verweigerte Order, fehlende Daten, Restauftrag aufgegeben | Gründe aus `AlgoReplayBooking.rationaleOf` sowie `EXPOSURE_QUOTE_MISSING`, `EXPOSURE_HISTORY_SHORT`, `EXPOSURE_INVALID_DATA`, `EXPOSURE_SIGNAL_AMBIGUOUS`, `EXPOSURE_TARGET_INCOMPLETE` |
| `UNAVAILABLE` | Laufende, wenn eine Reihe nie über `UNKNOWN` hinauskam | `EXPOSURE_NEVER_DETERMINED` |

Die Details einer `DECISION` nennen in `Locale.ROOT`: Frequenz, Stichprobendatum, `PRICE`, jeden Indikatoraufruf der
beiden Ausdrücke mit seinem Wert auf vier Nachkommastellen (z. B. `SMA(200)=4123.5512`), die beiden Ausdrücke und die
Zahl der gesteuerten Blätter. Die Zahl der `DECISION`-Zeilen mit diesen Gründen ist die Zahl der Zustandswechsel; zehn
Verkäufe aus einem Referenzsignal sind ein Wechsel und zehn `FILL`-Zeilen.

Ein Lauf mit aktiver Signalstrategie hängt an `run.conventions` den Schlüssel `REPLAY_EXPOSURE_SIGNAL`
(„Signalorders zum nächsten Schlusskurs, nicht investierter Anteil bleibt Cash“). Die Konfiguration selbst ist über
den vorhandenen Hierarchie-Snapshot des Laufs festgehalten.

## 13. Oberfläche

- `algo-strategy-edit.component.ts` zeigt `ExposureSignalConfig` über das dynamische Formular und darüber eine
  Auswahl der Vorlagen aus `InputAndShowDefinitionStrategy.presets`, die nur Formularfelder setzt. Ein Hinweis
  kennzeichnet die Strategie als nur in der historischen Simulation wirksam.
- `idReferenceSecurity` ist eine Security-Id; die Bereitschaftsmeldung nennt den Namen, wenn die Id aufgelöst wird.
- Die Ereignisliste des Simulationslaufs zeigt die neuen Gründe ohne eigene Ansicht.

NLS in `grafioschtrader-common/src/main/resources/message/messages{,_de}.properties` (geprüft frei):
`AS_EXPOSURE_SIGNAL`, `SIGNAL_OWN`, `SIGNAL_REFERENCE`, `SAMPLE_DAILY`, `SAMPLE_WEEK_END`, `SAMPLE_MONTH_END`, die
Vorlagennamen, die Feldnamen `signal.binding`, `id.reference.security`, `sample.frequency`, `enter.expression`,
`exit.expression`, `invested.percentage`, `reduced.percentage`, die Gründe aus §12, `REBALANCE_EXPOSURE_FROZEN`,
`REPLAY_EXPOSURE_SIGNAL`, die Codes aus §10.2 und `gt.simulation.exposure.standing.order`.

## 14. Tests

Reine Rechentests ohne Spring-Kontext:

- `SAMPLE_DAILY`, `SMA(3)`, Schlüsse 100, 100, 100, 90, 120 mit Einstieg `PRICE > SMA(3)` und Ausstieg
  `PRICE < SMA(3)`: am dritten Tag keine Entscheidung (`NO_HISTORY`), am vierten `REDUCED` bei 96.6667, am fünften
  `INVESTED` bei 103.3333.
- Gleichstand lässt `INVESTED` und `UNKNOWN` stehen; beide Ausdrücke wahr lässt den Zustand stehen und meldet
  `EXPOSURE_SIGNAL_AMBIGUOUS` einmal.
- Band-Vorlage: ein Kurs zwischen `SMA × 0.98` und `SMA × 1.02` ändert keinen Zustand.
- `SAMPLE_MONTH_END`: Unterschreitung innerhalb des Monats und Erholung bis zum letzten Sitzungstag erzeugt keine
  Entscheidung; ein Monatsende am Börsenfeiertag wird am letzten Sitzungstag davor gesampelt; ein fehlender Kurs am
  letzten Sitzungstag schreibt `EXPOSURE_QUOTE_MISSING`; ein Lauf, der mitten im Monat endet, wertet ihn nicht aus.
- `SMA(10)` aus Monatsschlüssen und `SMA(200)` aus Tageskursen derselben Reihe ergeben unabhängig berechnete Werte.
- `maxObservations` und die Frequenzgrenzen: `SMA(83)` bei `SAMPLE_MONTH_END` wird abgelehnt, `SMA(82)` angenommen.
- `ExposureScales` im Plan: Klasse mit zwei Blättern zu 50/50, ein Blatt Skala 0 → effektives Klassenziel halbiert,
  das andere Blatt behält sein Ziel, das Topbudget bleibt; ein eingefrorenes Blatt wird weder gekauft noch verkauft.

Replay-Tests auf dem Buchungsweg, gegen die Testdatenbank mit `@ActiveProfiles("test")`:

- Referenzsignal fällt unter den SMA, zwei gesteuerte ETFs liegen darüber: beide werden verkauft, mit gemeinsamer
  `algoSignalId`, je am eigenen nächsten Schlusskurs.
- Kopierte Eröffnungsbestände auf zwei Depots ohne Strategie-Id werden vollständig geschlossen.
- Wechsel nach `INVESTED` bei Cash-Eröffnung kauft auf das strategische Ziel ohne vorherige Kreuzung; der folgende
  Checkpoint im Zustand `REDUCED` kauft das Blatt nicht zurück und verteilt seinen Anteil nicht.
- Ein Kauf, dessen Geld erst aus einem Verkauf desselben Tages stammt, wird am nächsten Lauftag nachgezogen; ein
  Gegensignal verwirft den Rest.
- Signalstrategie an einem Blatt einer gemischten Klasse: die übrigen Blätter werden im Erstkauf normal gekauft.
- Überlappung mit Mean Reversion, doppelte Signalstrategie und Wertpapier-Dauerauftrag blockieren vor dem Lauf.
- Zweiter Lauf derselben Konfiguration ergibt identische Entscheidungen und Fills.
- `AS_OBSERVED_SECURITY_MA_CROSSING` erzeugt im Replay weiterhin keine Transaktion.

## 15. Abgrenzung

Keine Live-Order, kein Broker-Auftrag, keine Short-Position, keine Hebelprodukte. Kein Geldmarkt-ETF für den nicht
investierten Anteil. Keine Parameteroptimierung und keine relative Rangfolge zwischen Blättern (z. B. „die drei
stärksten Anlageklassen“); eine solche Signalart liefert später `ExposureScales` und nutzt §8 und §9 unverändert.
Kein Kopieren eines AlgoTops für Szenarien. `MaCrossingAlert`, `ExpressionAlert`, `AlgoMeanReversionDecisionService`
und das Verhalten von `SmaFunction` für Alarme und Watchlist-Spalten bleiben, wie sie sind.
