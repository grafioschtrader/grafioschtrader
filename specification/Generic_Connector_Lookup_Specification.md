# Generische Konnektoren in der Wertpapier- und Währungspaar-Suche

**Code baseline:** backend 0.40.7.1, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`.

## 1. Zweck

Die Suche im Erfassungsdialog eines Wertpapiers (`SecurityLookupService`) und eines Währungspaars
(`CurrencypairLookupService`) schlägt Kurs-, Dividenden- und Split-Konnektoren vor. Dafür prüft sie jeden infrage
kommenden Konnektor mit einer Abfrage (`ConnectorProbe`). Generische Konnektoren (`GenericFeedConnector`, vom
Administrator in `generic_connector_def` definiert) kommen in diesen Vorschlägen nie vor. Ein Benutzer, der ein
Wertpapier an BX Swiss, gettex oder OTC-X erfasst, muss den passenden generischen Konnektor und dessen URL-Erweiterung
deshalb selbst kennen und von Hand eintragen.

Diese Spezifikation nimmt die generischen Konnektoren in beide Suchen auf. Sie gliedert sich in drei Stufen, jede für
sich auslieferbar:

| Stufe | Inhalt | DB-Änderung | Nutzen |
|---|---|---|---|
| 1 | Beide Suchen und der Nachfolge-Vorschlag lesen die aktuelle Konnektorliste | nein | generische Währungspaar-Konnektoren (`fxubc_gen`) erscheinen in der Währungspaar-Suche |
| 2 | Ableitungsregel für die URL-Erweiterung pro Endpunkt | ja, eine Spalte | generische Wertpapier-Konnektoren erscheinen dort, wo ein Suchanbieter ein Listing findet (z. B. bxswiss auf XBRN, gettex auf XMUN) |
| 3 | Ausweichfall ohne Listing eines Suchanbieters | nein | Börsen ohne Suchanbieter (OTXB, EQWB, MUNC, MUND) werden erreichbar |

## 2. Entscheidungen

| Thema | Entscheidung |
|---|---|
| Quelle der Konnektorliste | Die Liste, in die `GenericFeedConnectorFactory` registriert: `ISecuritycurrencyService.getFeedConnectors()` des Wertpapier- bzw. Währungspaar-Repositorys, bei jeder Suche neu gelesen |
| Ort der Ableitungsregel | pro Endpunkt (`generic_connector_endpoint`), weil das Wertpapier für Historie und Intraday getrennte URL-Erweiterungen führt (`url_history_extend`, `url_intra_extend`) und ein Endpunkt genau einen `feed_support` hat |
| Platzhalter | `{isin}`, `{ticker}`, `{currency}`, `{mic}`; kein Börsencode aus `mic_provider_map` |
| Prüfung des Ergebnisses gegen `regex_url_pattern` | wie bei programmierten Konnektoren durch die Probe (`ConnectorProbe.checkUrlExtension`, Status `REGEX_FAILED`); die Ableitung selbst prüft nicht |
| Sperre benutzter Endpunkte | die neue Spalte ist nicht `@LockedWhenUsed`: eine Ableitungsregel ändert keine gespeicherte URL-Erweiterung und darf auch für einen benutzten Endpunkt nachgetragen werden |
| Wirksamkeit einer geänderten Definition | sofort: das Speichern einer aktivierten Definition lädt die generischen Konnektoren neu |
| Ausweichfall | eigene Stufe; nur ohne Listing auf der gewählten Börse; ein Kandidat entsteht nur, wenn mindestens ein Kurs-Konnektor Daten liefert |
| Kein Suchanbieter für generische Konnektoren | generische Konnektoren liefern nur Kurse, keine Stammdaten; Name, Ticker und Typ kommen weiterhin von den programmierten Suchanbietern |

## 3. Ausgangslage im Code

- `GenericFeedConnectorFactory.registerAll()` legt die Instanzen nach dem Start (`ApplicationReadyEvent`) an und hängt
  sie an `getFeedConnectors()` jedes `SecuritycurrencyService`-Beans (`GenericFeedConnectorFactory.java:72`).
  `reload()` entfernt sie und registriert sie neu.
- `SecuritycurrencyService.feedConnectorbeans` ist ein von Spring injiziertes `ArrayList`
  (`SecuritycurrencyService.java:86`). `SecurityJpaRepositoryImpl` und `CurrencypairJpaRepositoryImpl` geben dieselbe
  Referenz in `postConstruct` an `HistoryquoteThruConnector` und `IntradayThruConnector` weiter.
- `SecurityLookupService`, `CurrencypairLookupService` und `SuccessorSecurityProposer` bekommen `List<IFeedConnector>`
  per Konstruktor und kopieren sie sofort mit `List.copyOf` (`SecurityLookupService.java:140`,
  `CurrencypairLookupService.java:84`, `SuccessorSecurityProposer.java:68`). Diese Kopie enthält nur die Spring-Beans.
- `SecurityLookupHandler.findFeedConnectorById` (GTNet) liest bereits `securityJpaRepository.getFeedConnectors()` und
  findet damit auch generische Konnektoren.
- `GenericFeedConnector.buildSupportedFeed` meldet jeden Wertpapier-Endpunkt mit `FeedIdentifier.SECURITY_URL`, einen
  Währungs-Endpunkt mit `CURRENCY` (Strategie `CURRENCY_PAIR`) oder `CURRENCY_URL` (`GenericFeedConnector.java:1308`).
- `GenericFeedConnector` überschreibt weder `deriveUrlExtension` noch `deriveCurrencyUrlExtension`; die Vorgaben in
  `IFeedConnector` liefern `Optional.empty()`. `SecurityLookupService.connectorAlternatives` bietet einen Konnektor,
  der eine URL-Erweiterung braucht, nur an, wenn eine abgeleitet wird (`SecurityLookupService.java:471`).
- Die Wertpapier-Suche prüft Konnektoren nur für Listings, die ein Suchanbieter auf der gewählten Börse gefunden hat
  (`SecurityLookupService.lookup`, `collectListings`, `LookupListingMerger.merge`).
- `GenericConnectorDefJpaRepositoryImpl.validateNoUsedEndpointChanges` verbietet einem Nicht-Administrator, ein
  Feld mit `@LockedWhenUsed` an einem erfolgreich benutzten Endpunkt zu ändern.
- `GenericConnectorResource` lädt die generischen Konnektoren nach Löschen, Aktivieren und Deaktivieren neu, nicht
  aber nach dem Speichern einer Definition.

Die heutigen Definitionen (Fixture `testdata/generic-connectors.json`) und was eine Ableitungsregel für sie bedeutet:

| `short_id` | URL-Erweiterung | Regel | Börsen (`geo_restrictions`) | Listing eines Suchanbieters |
|---|---|---|---|---|
| `bxswiss` | ISIN, z. B. `IE00B1FZS574` | `{isin}` | XBRN, EQWB | XBRN über Yahoo; EQWB keines |
| `otcx` | ISIN, z. B. `CH0016290014` | `{isin}` | OTXB | keines |
| `gettex` | Ticker + `.GTX`, z. B. `XEON.GTX` | `{ticker}.GTX` | XMUN, MUNC, MUND | XMUN über onvista, Consorsbank, EODHD, Yahoo; MUNC/MUND keines |
| `sixgroup` | ISIN + Währung + Börsenziffer, z. B. `CH0012032048CHF4` | `{isin}{currency}4` | – | SIX |
| `fuw` | eigene numerische Id | keine möglich | – | – |
| `fxubc_gen` | keine (Währungspaar, `CURRENCY_PAIR`) | – | – | – |

## 4. Stufe 1 – aktuelle Konnektorliste

### 4.1 Thread-sichere Liste

`SecuritycurrencyService` hält die Konnektoren in einer `CopyOnWriteArrayList`, damit eine Suche die Liste lesen kann,
während `reload()` sie ändert:

```java
protected List<IFeedConnector> feedConnectorbeans = new CopyOnWriteArrayList<>();

@Autowired(required = false)
void setFeedConnectorbeans(List<IFeedConnector> feedConnectors) {
  this.feedConnectorbeans = new CopyOnWriteArrayList<>(feedConnectors);
}
```

Die Setter-Injektion läuft vor `@PostConstruct`. `HistoryquoteThruConnector` und `IntradayThruConnector` bekommen
damit weiterhin dieselbe Referenz wie `getFeedConnectors()`. Das öffentliche Feld wird `protected`; außerhalb der
Klassenhierarchie greift heute niemand direkt darauf zu.

### 4.2 Suchen und Nachfolge-Vorschlag

Die drei Klassen lesen die Liste bei jedem Aufruf über einen `Supplier<List<IFeedConnector>>`:

| Klasse | Spring-Konstruktor erhält | Paket-Konstruktor für Tests erhält |
|---|---|---|
| `SecurityLookupService` | `SecurityJpaRepository` → `() -> List.copyOf(repo.getFeedConnectors())` | `Supplier<List<IFeedConnector>>` |
| `CurrencypairLookupService` | `CurrencypairJpaRepository` → ebenso | `Supplier<List<IFeedConnector>>` |
| `SuccessorSecurityProposer` | `SecurityJpaRepository` (schon vorhanden) | `Supplier<List<IFeedConnector>>` |

Jede öffentliche Methode nimmt am Anfang **eine** Momentaufnahme (`feedConnectors.get()`) und gibt sie an
`coveringProviders`, `qualifyingConnectors`, `isOwnProvider` bzw. `deliversHistoryFrom` weiter. So arbeitet eine
Suche durchgehend mit derselben Liste, auch wenn währenddessen ein `reload()` läuft.

`SuccessorSecurityProposer` muss dieselbe Quelle verwenden wie `SecurityLookupService`. Andernfalls löst
`deliversHistoryFrom` die `idConnector` eines generischen Vorschlags nicht auf und verwirft ihn stillschweigend
(`SuccessorSecurityProposer.java:283`).

Ergibt der Umbau einen Zyklus in den Spring-Abhängigkeiten, wird das Repository mit `@Lazy` injiziert.

### 4.3 Wirkung

- Währungspaar-Suche: `fxubc_gen` (Strategie `CURRENCY_PAIR`, `FeedIdentifier.CURRENCY`) braucht keine
  URL-Erweiterung und wird sofort geprüft und angeboten, sobald er aktiviert ist.
- Wertpapier-Suche: unverändert, bis Stufe 2 die Ableitung liefert.

### 4.4 Tests

- `SecurityLookupServiceTest`: Ein `GenericFeedConnector` wird nach dem Bau des Service in die Liste des Suppliers
  gelegt und erscheint in den Vorschlägen. Dafür braucht es die Stufe-2-Ableitung oder einen Testkonnektor, der
  `deriveUrlExtension` liefert. Die vorhandenen Tests übergeben `() -> connectors`.
- `CurrencypairLookupService`: Ein `GenericFeedConnector` mit einem `CURRENCY_PAIR`-Endpunkt erscheint unter den
  geprüften Konnektoren. Die Probe läuft gegen einen lokalen HTTP-Stub, wie in `GenericFeedConnectorTest`.

## 5. Stufe 2 – Ableitungsregel pro Endpunkt

### 5.1 Datenbank

```sql
ALTER TABLE generic_connector_endpoint
  ADD COLUMN IF NOT EXISTS url_extension_template VARCHAR(64) NULL AFTER ticker_uppercase;
```

Die Anweisung kommt in die höchste noch nicht veröffentlichte Migration. Zur Code-Baseline ist das
`V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`. Ist sie bei der Umsetzung schon veröffentlicht, kommt sie
in eine neue Migration der aktiven Serie. `gt_ddl.sql` wird beim Release neu erzeugt und nicht von Hand geändert.

Datenpflege in derselben Migration (idempotent, nur wo die Spalte noch leer ist):

```sql
UPDATE generic_connector_endpoint e JOIN generic_connector_def d ON d.id_generic_connector = e.id_generic_connector
  SET e.url_extension_template = '{isin}'
  WHERE d.short_id IN ('bxswiss', 'otcx') AND e.instrument_type = 'SECURITY' AND e.url_extension_template IS NULL;
UPDATE generic_connector_endpoint e JOIN generic_connector_def d ON d.id_generic_connector = e.id_generic_connector
  SET e.url_extension_template = '{ticker}.GTX'
  WHERE d.short_id = 'gettex' AND e.instrument_type = 'SECURITY' AND e.url_extension_template IS NULL;
```

`sixgroup` bekommt keine Regel, weil der programmierte SIX-Konnektor dieselben Börsen abdeckt.

### 5.2 Entity und Validierung

`GenericConnectorEndpoint` bekommt:

```java
@Column(name = "url_extension_template")
@Size(max = 64)
@Schema(description = """
    Rule that builds the URL extension of a security from master data found by the security lookup. Placeholders:
    {isin}, {ticker}, {currency}, {mic}; all other characters are copied. Null when the extension cannot be derived.
    Only for SECURITY endpoints with ticker build strategy URL_EXTEND.""")
private String urlExtensionTemplate;
```

Kein `@LockedWhenUsed`. Die Prüfung steht in `GenericConnectorDefJpaRepositoryImpl.saveOnlyAttributes`, als neue
Methode `validateUrlExtensionTemplates(entity)` nach `validateCollectionSizes`:

- erlaubt nur bei `instrument_type = 'SECURITY'` und `TickerBuildStrategy.URL_EXTEND`, sonst
  `DataViolationException("url.extension.template", "gt.connector.url.extension.template.not.applicable", null)`;
- jeder Ausdruck `{…}` muss einer der vier Platzhalter sein und mindestens einer muss vorkommen, sonst
  `DataViolationException("url.extension.template", "gt.connector.url.extension.template.invalid",
  new Object[] { template })`;
- ein leerer oder nur aus Leerzeichen bestehender Wert wird als `null` gespeichert.

NLS-Schlüssel in `grafioschtrader-common/.../message/messages.properties` und `messages_de.properties`:

| Schlüssel | EN | DE |
|---|---|---|
| `url.extension.template` | URL extension rule | Regel URL-Erweiterung |
| `gt.connector.url.extension.template.not.applicable` | A URL extension rule applies only to security endpoints that use the URL extension as ticker. | Eine Regel für die URL-Erweiterung gilt nur für Wertpapier-Endpunkte, die die URL-Erweiterung als Ticker verwenden. |
| `gt.connector.url.extension.template.invalid` | The URL extension rule {0} may contain only the placeholders isin, ticker, currency and mic, each in curly braces, and needs at least one. | Die Regel {0} für die URL-Erweiterung darf nur die Platzhalter isin, ticker, currency und mic enthalten, jeweils in geschweiften Klammern, und braucht mindestens einen. |

Die beiden Meldungen werden serverseitig mit `MessageFormat` aufgelöst. Sie nennen die Platzhalter deshalb ohne
geschweifte Klammern und enthalten kein Hochkomma. Vor dem Eintragen wird gegen alle fünf Bundles geprüft, dass es
keine Kollision gibt. `url.extension.template` wird für den Client zu `URL_EXTENSION_TEMPLATE` und dient auch als Label im
Formular.

### 5.3 Ableitung

`GenericFeedConnector` überschreibt `deriveUrlExtension(SecurityBaseDataDto baseData, FeedSupport feedSupport)`:

1. Endpunkt mit `instrument_type = 'SECURITY'` und passendem `feed_support` suchen. Gibt es keinen oder hat er keine
   Regel, `Optional.empty()`.
2. Werte: `{isin}` → `baseData.isin()`, `{ticker}` → `baseData.tickerSymbol()`, `{currency}` → `baseData.currency()`,
   `{mic}` → `baseData.mic()`, jeweils mit `strip()`.
3. Fehlt der Wert eines Platzhalters, der in der Regel vorkommt, oder ist er leer, `Optional.empty()`.
4. Sonst die ersetzte Zeichenkette. Groß- und Kleinschreibung bleibt; `ticker_uppercase` wirkt weiterhin beim Aufbau
   der Anfrage (`buildTicker`).

Die Ersetzung steht in einer statischen, rein funktionalen Methode `GenericUrlExtensionTemplate.apply(String template,
SecurityBaseDataDto baseData)`. Dieselbe Klasse prüft auch die Syntax (`validate(String template)`), damit
Validierung und Ableitung dieselbe Platzhalterliste verwenden.

`SecurityLookupService.deriveUrlExtension` ruft die Methode mit den Stammdaten in der dort festgelegten Reihenfolge
auf. Einen „eigenen“ Suchanbieter hat ein generischer Konnektor nicht (`isOwnProvider` liefert `false`). Die
zusammengeführten Stammdaten kommen deshalb zuerst, danach die der einzelnen Anbieter. Liefert der Ticker des ersten
Anbieters keine Kursdaten, hilft ein anderer Anbieter nicht weiter, weil nur die erste erfolgreiche Ableitung geprüft
wird. Das ist dasselbe Verhalten wie bei Stock Analysis.

### 5.4 Neu laden nach dem Speichern

`GenericConnectorResource` lädt nach erfolgreichem Anlegen oder Ändern einer **aktivierten** Definition die
Konnektoren neu (`genericFeedConnectorFactory.reload()`), wie es `deleteResource` schon tut. Dafür überschreibt
`GenericConnectorResource` die Methoden `create` und `update` aus `UpdateCreateResource` (geerbt über
`UpdateCreateDeleteAuditResource` → `UpdateCreateDeleteAudit`): Sie rufen die Basismethode auf und laden neu, wenn die gespeicherte Definition
`isActivated()` ist. Ohne das wirkt eine neue Regel erst nach dem nächsten Aktivieren oder Neustart.

### 5.5 Frontend

- `frontend/src/app/entities/generic.connector.endpoint.ts`: Feld `urlExtensionTemplate: string | null`.
- `generic-connector-endpoint-edit.component.ts`: Eingabefeld
  `DynamicFieldHelper.createFieldInputStringHeqF('urlExtensionTemplate', 64, false)` direkt nach `tickerUppercase`.
  Gesperrt, wenn `instrumentType` nicht `SECURITY` ist oder `tickerBuildStrategy` `CURRENCY_PAIR` ist, nach dem Muster
  der vorhandenen `disabled(...)`-Regeln für `currencyPairSuffix`. Ein gesperrtes Feld wird beim Speichern auf `null`
  gesetzt.
- `generic-connector-endpoint-panel.component.ts`: die Regel in der Endpunkt-Übersicht anzeigen, wo die übrigen
  Ticker-Einstellungen stehen.
- Eine Hilfe am Feld nennt die vier Platzhalter und ein Beispiel (`{ticker}.GTX`). Der Text kommt als NLS-Schlüssel
  in beide Sprachen.

### 5.6 Fixture und Export

- `scripts/export-generic-connectors.mjs`: `'urlExtensionTemplate', url_extension_template` in die Endpunkt-Abfrage
  aufnehmen. `backend/nv.bat` erzeugt damit `testdata/generated/generic-connectors.json` neu.
- `testdata/generic-connectors.json`: die Regeln aus §5.1 bei `bxswiss`, `otcx` und `gettex` eintragen.
  `frontend/e2e/generic-connector.helpers.ts` übergibt das Feld beim Anlegen.
- „Meine Daten exportieren“ und `ExportDefinitionCoverageTest` brauchen nichts: Die Tabelle steht schon in einer
  Export-Definition, und eine Spalte ändert daran nichts.

### 5.7 Tests

- `GenericUrlExtensionTemplate`: `apply` mit allen vier Platzhaltern, fehlendem Ticker (→ leer), festem Text neben
  Platzhaltern (`{ticker}.GTX` → `XEON.GTX`); `validate` lehnt `{name}`, `{isin` und eine Regel ohne Platzhalter ab.
- `SecurityLookupServiceTest`: Ein Stub-Suchanbieter findet ein Listing auf XBRN mit ISIN. Ein `GenericFeedConnector`
  mit `{isin}` für XBRN wird gegen einen lokalen HTTP-Stub geprüft und erscheint unter den History-Vorschlägen mit
  der ISIN als URL-Erweiterung. Ein Konnektor, dessen Ergebnis `regex_url_pattern` verletzt, erscheint mit
  `REGEX_FAILED`.
- REST-Integrationstest gegen die Testdatenbank, eingeordnet in die vorhandene Suite für generische Konnektoren:
  Speichern einer Regel an einem Währungs-Endpunkt wird mit `gt.connector.url.extension.template.not.applicable`
  abgelehnt. Ein Nicht-Administrator kann die Regel an einem benutzten Endpunkt nachtragen.

## 6. Stufe 3 – Ausweichfall ohne Listing eines Suchanbieters

### 6.1 Regel

`SecurityLookupService.lookup` bildet einen Ausweich-Kandidaten, wenn alle diese Bedingungen gelten:

- nach `LookupListingMerger.merge` gibt es keinen Kandidaten;
- ISIN, Währung und MIC der Anfrage sind gesetzt;
- die Börse ist bekannt und nicht `isNoMarketValue()`.

Die Stammdaten des Ausweich-Kandidaten:

```java
new SecurityBaseDataDto(QUERY_ONLY_SOURCE, null, query.isin(), query.currency(), query.mic(), null, query.ticker(),
    null, null, null, null, null, null, null, null, null, Map.of())
```

mit `static final String QUERY_ONLY_SOURCE = "query"`. Der Ticker ist der, den der Benutzer im Formular eingetragen
hat, und kann `null` sein.

Auf diesen Stammdaten läuft `connectorAlternatives` mit leerer Liste `providerBaseData`. Es werden also alle
Konnektoren geprüft, die ihre URL-Erweiterung allein aus ISIN, Währung, MIC und eingegebenem Ticker ableiten oder
keine brauchen. Das sind generische mit passender Regel, DivvyDiary und programmierte Konnektoren mit Ableitung aus
Ticker und MIC.

Der Kandidat wird nur zurückgegeben, wenn mindestens ein Konnektor in `FS_HISTORY` oder `FS_INTRA` den Status
`ConnectorProbeStatus.OK` hat. Sonst bleibt die Antwort leer wie heute.

### 6.2 Kandidat und Hinweise

- `providerId` und `providerIds` = `QUERY_ONLY_SOURCE`; alle Felder aus §6.1 haben diese Quelle in `fieldSources`.
- `instrumentTypeMismatch = false`, `reportedCategoryType` und `reportedSii` `null`.
- Börsen-Hyperlink über `StockexchangeLinkResolver.resolve` wie bei jedem Kandidaten (für XBRN und OTXB aus der ISIN).
- Neuer Hinweis `LOOKUP_HINT_QUERY_ONLY`, Schweregrad `WARNING`, Feld `providerId`, mit Parameter `mic`, zusätzlich zu
  den Hinweisen aus `LookupHints.candidateHints`:

| Schlüssel | EN | DE |
|---|---|---|
| `LOOKUP_HINT_QUERY_ONLY` | No data provider lists the instrument on {{mic}}. The connectors were probed with ISIN, currency and the ticker of the form only; name and master data must be entered by hand. | Kein Datenanbieter führt das Instrument an {{mic}}. Die Konnektoren wurden nur mit ISIN, Währung und dem Ticker des Formulars geprüft; Name und Stammdaten sind von Hand zu erfassen. |

- `LookupHints.queryHints` bekommt weiterhin `candidates.isEmpty()` der endgültigen Liste. Hat ein Anbieter das
  Instrument nur an einer anderen Börse gefunden und liefert der Ausweichfall einen Kandidaten, bleibt
  `LOOKUP_HINT_OTHER_MIC` eine Warnung.

### 6.3 Folgen

- `SuccessorSecurityProposer` übernimmt den Ausweich-Kandidaten wie jeden anderen. Er bekommt den Ticker des
  Vorgängers als Anfrage-Ticker, und für einen fehlenden Namen hat `chooseName` schon einen Rückfall.
- Die Probedauer bleibt durch `PROBE_DEADLINE` begrenzt. Der Ausweichfall verlängert eine Suche ohne Treffer um
  höchstens diese Frist.

### 6.4 Tests

`SecurityLookupServiceTest` mit Stub-Suchanbietern, die auf OTXB nichts finden:

- ein generischer Konnektor mit `{isin}` für OTXB liefert über den HTTP-Stub Kurse → genau ein Kandidat mit
  `providerId = "query"`, der ISIN als URL-Erweiterung und dem Hinweis `LOOKUP_HINT_QUERY_ONLY`;
- derselbe Konnektor liefert keine Kurse → keine Kandidaten;
- Börse mit `noMarketValue` → kein Ausweichfall, keine Probe.

## 7. Nicht Teil dieser Spezifikation

- Platzhalter für einen Börsencode je MIC (`mic_provider_map`).
- Ableitung für generische Konnektoren mit anbieterspezifischen Ids wie `fuw`.
- Ein Suchanbieter auf Basis eines generischen Konnektors, also Stammdaten aus einer Administrator-Definition.
- `deriveCurrencyUrlExtension` für generische Währungs-Endpunkte mit `CURRENCY_URL`. Die heutigen Definitionen
  verwenden für Währungspaare nur `CURRENCY_PAIR`.

## 8. Abnahme

- Stufe 1: Ein aktivierter `fxubc_gen` erscheint in der Währungspaar-Suche, auch wenn er erst nach dem Start aktiviert
  wurde. Eine Suche, die während `reload()` läuft, endet ohne `ConcurrentModificationException`.
- Stufe 2: Für ein ETF auf XBRN, das Yahoo findet, schlägt die Suche `bxswiss` mit der ISIN als URL-Erweiterung vor.
  Für eine Aktie auf XMUN mit Ticker schlägt sie `gettex` mit `{ticker}.GTX` vor, sofern gettex Kurse liefert. Eine
  im Administrator-Dialog geänderte Regel wirkt ohne Neustart.
- Stufe 3: Für eine Aktie auf OTXB liefert die Suche einen Kandidaten mit `otcx` und dem Hinweis
  `LOOKUP_HINT_QUERY_ONLY`. Für eine ISIN, die kein Konnektor kennt, bleibt das Ergebnis leer.
- Nach der letzten Stufe beschreibt das gt-user-manual die Ableitungsregel auf der Seite der generischen Konnektoren
  und den Ausweichfall auf der Seite der Wertpapier-Suche. Danach wird diese Spezifikation gelöscht.
