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
| 1 | Beide Suchen und der Nachfolge-Vorschlag lesen die aktuelle Konnektorliste | nur Daten (`fxubc_gen`) | generische Währungspaar-Konnektoren (`fxubc_gen`) erscheinen in der Währungspaar-Suche |
| 2 | Ableitungsregel für die URL-Erweiterung pro Endpunkt | ja, eine Spalte | generische Wertpapier-Konnektoren erscheinen dort, wo ein Suchanbieter ein Listing findet (z. B. bxswiss auf XBRN, gettex auf XMUN) |
| 3 | Ausweichfall ohne Listing eines Suchanbieters | nein | Börsen ohne Suchanbieter (OTXB, EQWB, MUNC, MUND) werden erreichbar |

## 2. Entscheidungen

| Thema | Entscheidung |
|---|---|
| Quelle der Konnektorliste | Suchen und Nachfolge-Vorschlag verbinden die injizierten programmierten Konnektoren mit `GenericFeedConnectorFactory.getRegisteredConnectors()`, bei jeder Suche neu gelesen, wie es `SecuritycurrencyDefectService.instanceConnectors()` schon tut |
| Austausch beim Neuladen | `GenericFeedConnectorFactory` baut alle neuen Instanzen fertig auf und tauscht danach ihre Liste mit einer einzigen Zuweisung aus; eine Suche sieht immer entweder die alte oder die neue Menge vollständig |
| Ort der Ableitungsregel | pro Endpunkt (`generic_connector_endpoint`), weil das Wertpapier für Historie und Intraday getrennte URL-Erweiterungen führt (`url_history_extend`, `url_intra_extend`) und ein Endpunkt genau einen `feed_support` hat |
| Platzhalter | `{isin}`, `{ticker}`, `{currency}`, `{mic}`; kein Börsencode aus `mic_provider_map` |
| Groß- und Kleinschreibung | bei `ticker_uppercase` schreibt die Ableitung das ganze Ergebnis groß, wie `buildTicker` es beim Aufbau der Anfrage tut, denn die Probe prüft `regex_url_pattern` vor `buildTicker` |
| Prüfung des Ergebnisses gegen `regex_url_pattern` | wie bei programmierten Konnektoren durch die Probe (`ConnectorProbe.checkUrlExtension`, Status `REGEX_FAILED`); die Ableitung selbst prüft nicht |
| Sperre benutzter Endpunkte | die neue Spalte ist nicht `@LockedWhenUsed`: eine Ableitungsregel ändert keine gespeicherte URL-Erweiterung. Im Frontend bearbeitet weiterhin nur ein Administrator einen benutzten Endpunkt; das Backend lässt das Nachtragen auch dem Ersteller zu, solange ihm die Definition gehört |
| Wirksamkeit einer geänderten Definition | sofort: das Speichern einer aktivierten Definition lädt die generischen Konnektoren serverseitig neu; das Frontend ruft das Neuladen nicht mehr selbst auf |
| Ausweichfall | eigene Stufe; nur bei gültiger ISIN und ohne Listing auf der gewählten Börse; ein Kandidat entsteht nur, wenn mindestens ein Kurs-Konnektor Daten liefert |
| Ticker im Ausweichfall | der Suchdialog verwendet den Ticker aus dem Formular, den der Benutzer selbst eingetragen hat; der Nachfolge-Vorschlag sucht im Ausweichfall ohne Ticker, damit nur ISIN-basierte Konnektoren einen Kandidaten ergeben |
| Kein Suchanbieter für generische Konnektoren | generische Konnektoren liefern nur Kurse, keine Stammdaten; Name, Ticker und Typ kommen weiterhin von den programmierten Suchanbietern |

## 3. Ausgangslage im Code

- `GenericFeedConnectorFactory.registerAll()` legt die Instanzen nach dem Start (`ApplicationReadyEvent`) an, führt
  sie in `registeredConnectors` (ein `ArrayList`) und hängt jede einzeln an `getFeedConnectors()` jedes
  `SecuritycurrencyService`-Beans (`GenericFeedConnectorFactory.java:84-86`). `reload()` ruft `unregisterAll()` und
  danach `registerAll()` auf; zwischen beiden liegen die Datenbankabfrage und der Aufbau aller Instanzen. Eine Liste,
  die in diesem Fenster gelesen wird, enthält keine oder nur einen Teil der generischen Konnektoren.
- `GenericFeedConnectorFactory.getRegisteredConnectors()` liefert eine Kopie von `registeredConnectors`.
  `SecuritycurrencyDefectService.instanceConnectors()` verbindet sie mit den injizierten programmierten Konnektoren
  und bezieht die Fabrik mit `@Lazy`, weil die Fabrik die Instrument-Services erreicht.
- `SecuritycurrencyService.feedConnectorbeans` ist ein von Spring injiziertes `ArrayList`
  (`SecuritycurrencyService.java:91-92`). `SecurityJpaRepositoryImpl` und `CurrencypairJpaRepositoryImpl` geben dieselbe
  Referenz in `postConstruct` an `HistoryquoteThruConnector` und `IntradayThruConnector` weiter.
- `SecurityLookupService`, `CurrencypairLookupService` und `SuccessorSecurityProposer` bekommen `List<IFeedConnector>`
  per Konstruktor und kopieren sie sofort mit `List.copyOf` (`SecurityLookupService.java:140`,
  `CurrencypairLookupService.java:84`, `SuccessorSecurityProposer.java:68`). Diese Kopie enthält nur die Spring-Beans.
- `GenericFeedConnector.buildSupportedFeed` meldet jeden Wertpapier-Endpunkt mit `FeedIdentifier.SECURITY_URL`, einen
  Währungs-Endpunkt mit `CURRENCY` (Strategie `CURRENCY_PAIR`) oder `CURRENCY_URL` (`GenericFeedConnector.java:1308`).
- `GenericFeedConnector` überschreibt weder `deriveUrlExtension` noch `deriveCurrencyUrlExtension`; die Vorgaben in
  `IFeedConnector` liefern `Optional.empty()`. `SecurityLookupService.connectorAlternatives` bietet einen Konnektor,
  der eine URL-Erweiterung braucht, nur an, wenn eine abgeleitet wird (`SecurityLookupService.java:471`).
- `GenericFeedConnector.buildTicker` schreibt bei `ticker_uppercase` die ganze URL-Erweiterung groß
  (`GenericFeedConnector.java:464-466`). `ConnectorProbe.checkUrlExtension` prüft die URL-Erweiterung vorher über
  `checkAndClearSecuritycurrencyUrlExtend` gegen `regex_url_pattern` (`ConnectorProbe.java:246-259`).
- Die Wertpapier-Suche prüft Konnektoren nur für Listings, die ein Suchanbieter auf der gewählten Börse gefunden hat
  (`SecurityLookupService.lookup`, `collectListings`, `LookupListingMerger.merge`).
- `LookupHints.candidateHints` setzt einen `LookupListing` voraus und meldet `LOOKUP_HINT_BASE_DATA_FAILED`, sobald
  `listing.baseDataResult().status()` nicht `OK` ist.
- `BaseFeedConnector.supports` liefert `true`, sobald `supportedAssetclassCategories` leer ist, ohne
  `geoRestrictions` zu prüfen (`BaseFeedConnector.java:288-290`).
- `BaseFeedConnector.waitForTokenOrGo` setzt bei einer Unterbrechung das Interrupt-Flag und wartet in derselben
  Schleife weiter. `Thread.sleep` wirft danach sofort wieder, sodass der Thread bis zum nächsten Token kreist und bei
  jedem Durchlauf eine Warnung schreibt.
- `GenericConnectorDefJpaRepositoryImpl.validateNoUsedEndpointChanges` verbietet einem Nicht-Administrator, ein
  Feld mit `@LockedWhenUsed` an einem erfolgreich benutzten Endpunkt zu ändern. Danach ersetzt `saveOnlyAttributes`
  die Endpunkte durch die der Anfrage (`GenericConnectorDefJpaRepositoryImpl.java:65-66`). `ever_used_successfully`
  kommt dabei aus der Anfrage, obwohl es ein Einweg-Flag ist, das nur `markEndpointUsedSuccessfully` setzt.
- `HistoryquoteThruConnector` und `IntradayThruConnector` rufen nach dem ersten Erfolg
  `transferOwnershipIfAllEndpointsUsed` auf. Sind alle Endpunkte benutzt, wird `created_by` der Definition `0`, und
  `GenericConnectorResource.hasRightsForEditingEntity` weist danach jeden Nicht-Administrator ab.
- `generic-connector.component.ts` (`canEditEndpoint`) sperrt das Bearbeiten und Löschen eines benutzten Endpunkts
  für Nicht-Administratoren. Nach dem Speichern über die Endpunkt-Ansicht ruft dieselbe Komponente für Administratoren
  `POST /api/genericconnector/reload` auf; `generic-connector-def-edit.component.ts` tut das nicht.
- `GenericConnectorResource` lädt die generischen Konnektoren nach Löschen, Aktivieren und Deaktivieren neu, nicht
  aber nach dem Speichern einer Definition.
- `security-edit.component.ts` übernimmt in `applyGtnetLookupData` jedes Feld nur, wenn es gesetzt ist, ausgenommen
  den Namen, den es immer setzt.

Die heutigen Definitionen (Fixture `testdata/generic-connectors.json`) und was eine Ableitungsregel für sie bedeutet:

| `short_id` | URL-Erweiterung | `regex_url_pattern` | Regel | Börsen (`geo_restrictions`) | Listing eines Suchanbieters |
|---|---|---|---|---|---|
| `bxswiss` | ISIN, z. B. `IE00B1FZS574` | ISIN | `{isin}` | XBRN, EQWB | XBRN über Yahoo; EQWB keines |
| `otcx` | ISIN, z. B. `CH0016290014` | ISIN | `{isin}` | OTXB | keines |
| `gettex` | Ticker + `.GTX`, z. B. `XEON.GTX` | `^[A-Z0-9]+\.GTX$` | `{ticker}.GTX` | XMUN, MUNC, MUND | XMUN über onvista, Consorsbank, EODHD, Yahoo; MUNC/MUND keines |
| `sixgroup` | ISIN + Währung + Börsenziffer, z. B. `CH0012032048CHF4` | ISIN + drei Buchstaben + Ziffer | `{isin}{currency}4` möglich | – | SIX |
| `fuw` | eigene numerische Id | Ziffern mit zwei Bindestrichen | keine möglich | – | – |
| `fxubc_gen` | keine (Währungspaar, `CURRENCY_PAIR`) | – | – | – | – |

Alle Wertpapier-Endpunkte der Tabelle haben `ticker_uppercase = true`, ausgenommen `fuw`.

## 4. Stufe 1 – aktuelle Konnektorliste

### 4.1 Atomarer Austausch in `GenericFeedConnectorFactory`

```java
private volatile List<GenericFeedConnector> registeredConnectors = List.of();

public synchronized void reload() {
  List<GenericFeedConnector> created = createAll();
  List<GenericFeedConnector> previous = registeredConnectors;
  registeredConnectors = List.copyOf(created);
  for (SecuritycurrencyService<?, ?> service : securitycurrencyServices) {
    service.getFeedConnectors().removeAll(previous);
    service.getFeedConnectors().addAll(created);
  }
}

public List<IFeedConnector> getRegisteredConnectors() {
  return List.copyOf(registeredConnectors);
}
```

- `createAll()` enthält die heutige Schleife aus `registerAll()` ohne das Anhängen: Definitionen lesen, API-Schlüssel
  holen, Instanzen bauen, Fehler einer Definition protokollieren und überspringen.
- `onApplicationReady()` ruft `reload()` auf; `registerAll()` und `unregisterAll()` entfallen.
- `getRegisteredConnectors()` braucht kein `synchronized` mehr, weil es nur die `volatile` Referenz liest.
- Die Listen der Services wechseln in zwei Schritten ohne Datenbankzugriff dazwischen. Die Suchen lesen nicht diese
  Listen, sondern `getRegisteredConnectors()`, und sehen deshalb immer eine vollständige Menge.

### 4.2 Thread-sichere Liste in `SecuritycurrencyService`

`SecuritycurrencyService` hält die Konnektoren in einer `CopyOnWriteArrayList`, weil `HistoryquoteThruConnector`,
`IntradayThruConnector`, `SecurityLookupHandler` und `MonitorPriceData` die Liste lesen, während `reload()` sie ändert:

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

### 4.3 Suchen und Nachfolge-Vorschlag

Die drei Klassen lesen die Liste bei jedem Aufruf über einen `Supplier<List<IFeedConnector>>`:

| Klasse | Spring-Konstruktor erhält | Paket-Konstruktor für Tests erhält |
|---|---|---|
| `SecurityLookupService` | `List<IFeedConnector>` (programmiert) und `@Lazy GenericFeedConnectorFactory` | `Supplier<List<IFeedConnector>>` |
| `CurrencypairLookupService` | ebenso | `Supplier<List<IFeedConnector>>` |
| `SuccessorSecurityProposer` | ebenso | `Supplier<List<IFeedConnector>>` |

Der Spring-Konstruktor bildet den Supplier so:

```java
List<IFeedConnector> programmed = List.copyOf(feedConnectors);
this.feedConnectors = () -> Stream.concat(programmed.stream(),
    genericFeedConnectorFactory.getRegisteredConnectors().stream()).toList();
```

Jede öffentliche Methode nimmt am Anfang **eine** Momentaufnahme (`feedConnectors.get()`) und gibt sie an
`coveringProviders`, `qualifyingConnectors` bzw. `deliversHistoryFrom` weiter. So arbeitet eine Suche durchgehend mit
derselben Liste, auch wenn währenddessen ein `reload()` läuft.

`SuccessorSecurityProposer` muss dieselbe Quelle verwenden wie `SecurityLookupService`. Andernfalls löst
`deliversHistoryFrom` die `idConnector` eines generischen Vorschlags nicht auf und verwirft ihn stillschweigend
(`SuccessorSecurityProposer.java:283`).

### 4.4 `fxubc_gen` in der Währungspaar-Suche

- `fxubc_gen` hat weder `supported_categories` noch `geo_restrictions` und wird nach `BaseFeedConnector.supports`
  auch für Kryptowährungspaare geprüft, für die er nichts liefert. Die Migration aus §5.1 trägt ein:

  ```sql
  UPDATE generic_connector_def SET supported_categories = 'CURRENCY_PAIR'
    WHERE short_id = 'fxubc_gen' AND supported_categories IS NULL;
  ```

  `testdata/generic-connectors.json` bekommt denselben Wert.
- `ConnectorProbe.probeCurrencypairHistory` lädt ab `OLDEST_TRADING_DAY`. Mit `max_data_points = 1040` und einem
  Token-Bucket von einer Anfrage pro Sekunde braucht `fxubc_gen` dafür rund acht aufeinanderfolgende Anfragen. Das
  liegt innerhalb von `PROBE_DEADLINE` (45 s), verlängert aber jede Währungspaar-Suche um diese Zeit.
- `BaseFeedConnector.waitForTokenOrGo` beendet das Warten bei einer Unterbrechung: Interrupt-Flag setzen und
  `IllegalStateException("Interrupted while waiting for rate-limit token")` werfen. `ConnectorProbe` behandelt das wie
  jeden anderen Abbruch (`REQUEST_FAILED`); der Kursabgleich protokolliert ihn wie einen Verbindungsfehler.

### 4.5 Wirkung

- Währungspaar-Suche: `fxubc_gen` (Strategie `CURRENCY_PAIR`, `FeedIdentifier.CURRENCY`) braucht keine
  URL-Erweiterung und wird für Fiat-Paare geprüft und angeboten, sobald er aktiviert ist.
- Wertpapier-Suche: unverändert, bis Stufe 2 die Ableitung liefert.

### 4.6 Tests

- `SecurityLookupServiceTest`: Die vorhandenen Tests übergeben `() -> connectors`. Ein neuer Test legt einen
  Konnektor erst nach dem Bau des Service in die Liste des Suppliers und findet ihn in den Vorschlägen.
- `CurrencypairLookupServiceTest` (neu): Ein `GenericFeedConnector` aus einer im Test gebauten `GenericConnectorDef`
  mit einem `CURRENCY_PAIR`-Endpunkt erscheint unter den geprüften Konnektoren eines Fiat-Paars und nicht unter denen
  eines Kryptowährungspaars. Die Probe läuft gegen `FixtureHttpServer`
  (`grafioschtrader-server/src/test/java/grafioschtrader/connector/securitysearch/FixtureHttpServer.java`), dessen
  `baseUrl()` die URL-Vorlage des Endpunkts bildet.

## 5. Stufe 2 – Ableitungsregel pro Endpunkt

### 5.1 Datenbank

```sql
ALTER TABLE generic_connector_endpoint
  ADD COLUMN IF NOT EXISTS url_extension_template VARCHAR(64) NULL AFTER ticker_uppercase;
```

Die Anweisung kommt in die höchste noch nicht veröffentlichte Migration. Zur Code-Baseline ist das
`V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`. Ist sie bei der Umsetzung schon veröffentlicht, kommt sie
in eine neue Migration der aktiven Serie. `gt_ddl.sql` wird beim Release neu erzeugt und nicht von Hand geändert. Die
Datenänderung für `fxubc_gen` aus §4.4 steht in derselben Migration.

Datenpflege in derselben Migration (idempotent, nur wo die Spalte noch leer ist und die Validierung aus §5.2 die Regel
zuließe):

```sql
UPDATE generic_connector_endpoint e JOIN generic_connector_def d ON d.id_generic_connector = e.id_generic_connector
  SET e.url_extension_template = '{isin}'
  WHERE d.short_id IN ('bxswiss', 'otcx') AND e.instrument_type = 'SECURITY' AND e.ticker_build_strategy = 1
    AND e.url_extension_template IS NULL;
UPDATE generic_connector_endpoint e JOIN generic_connector_def d ON d.id_generic_connector = e.id_generic_connector
  SET e.url_extension_template = '{ticker}.GTX'
  WHERE d.short_id = 'gettex' AND e.instrument_type = 'SECURITY' AND e.ticker_build_strategy = 1
    AND e.url_extension_template IS NULL;
```

`ticker_build_strategy = 1` ist `TickerBuildStrategy.URL_EXTEND`. `sixgroup` bekommt keine Regel, weil der
programmierte SIX-Konnektor dieselben Börsen abdeckt.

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

Kein `@LockedWhenUsed`. `GenericConnectorDefJpaRepositoryImpl.saveOnlyAttributes` bekommt nach
`validateCollectionSizes` zwei Schritte:

1. `normalizeUrlExtensionTemplates(entity)`: Für jeden Endpunkt wird ein leerer oder nur aus Leerzeichen bestehender
   Wert `null`, jeder andere wird mit `strip()` gekürzt. `UpdateCreate` normalisiert Zeichenketten nur an
   `GenericConnectorDef` selbst, nicht an den Endpunkten.
2. `validateUrlExtensionTemplates(entity)` für jeden Endpunkt mit gesetzter Regel:
   - erlaubt nur bei `instrument_type = 'SECURITY'` und `TickerBuildStrategy.URL_EXTEND`, sonst
     `DataViolationException("url.extension.template", "gt.connector.url.extension.template.not.applicable", null)`;
   - `GenericUrlExtensionTemplate.isValid(template)` muss gelten, sonst
     `DataViolationException("url.extension.template", "gt.connector.url.extension.template.invalid",
     new Object[] { template })`.

`GenericUrlExtensionTemplate.isValid` verlangt, dass die ganze Regel auf

```
^(?:[A-Za-z0-9._~:=^-]|\{(?:isin|ticker|currency|mic)\})+$
```

passt und mindestens einen Platzhalter enthält. Damit sind Leerzeichen, Steuerzeichen, Zeichen mit Bedeutung in
einer URL (`/`, `?`, `#`, `&`, `%`), unbekannte Platzhalter (`{name}`), offene, verschachtelte oder einzelne Klammern
(`{isin`, `isin}`, `{{isin}}`) und eine Regel ohne Platzhalter ausgeschlossen.

Außerdem übernimmt `saveOnlyAttributes` bei einer Änderung vor dem Ersetzen der Endpunkte `ever_used_successfully`
jedes vorhandenen Endpunkts aus `existingEntity` (Zuordnung über `idEndpoint`); ein neuer Endpunkt beginnt mit
`false`. Das gilt für jeden Benutzer, auch für den Administrator.

NLS-Schlüssel in `grafioschtrader-common/.../message/messages.properties` und `messages_de.properties`:

| Schlüssel | EN | DE |
|---|---|---|
| `url.extension.template` | URL extension rule | Regel URL-Erweiterung |
| `gt.connector.url.extension.template.not.applicable` | A URL extension rule applies only to security endpoints that use the URL extension as ticker. | Eine Regel für die URL-Erweiterung gilt nur für Wertpapier-Endpunkte, die die URL-Erweiterung als Ticker verwenden. |
| `gt.connector.url.extension.template.invalid` | The URL extension rule {0} may contain only the placeholders isin, ticker, currency and mic, each in curly braces, besides letters, digits and the characters . _ ~ : = ^ -, and needs at least one placeholder. | Die Regel {0} für die URL-Erweiterung darf neben Buchstaben, Ziffern und den Zeichen . _ ~ : = ^ - nur die Platzhalter isin, ticker, currency und mic enthalten, jeweils in geschweiften Klammern, und braucht mindestens einen Platzhalter. |
| `URL_EXTENSION_TEMPLATE_HELP` | Builds the URL extension from the master data found by the security lookup. Placeholders: {isin}, {ticker}, {currency}, {mic}. Example: {ticker}.GTX | Bildet die URL-Erweiterung aus den Stammdaten, die die Wertpapier-Suche findet. Platzhalter: {isin}, {ticker}, {currency}, {mic}. Beispiel: {ticker}.GTX |

Die beiden `gt.connector…`-Meldungen werden serverseitig mit `MessageFormat` aufgelöst. Sie nennen die Platzhalter
deshalb ohne geschweifte Klammern und enthalten kein Hochkomma. `URL_EXTENSION_TEMPLATE_HELP` löst nur der Client auf;
geschweifte Klammern ohne Ziffer stören dort weder ngx-translate noch `NlsBundleGuard`. Vor dem Eintragen wird gegen
alle fünf Bundles geprüft, dass es keine Kollision gibt. `url.extension.template` wird für den Client zu
`URL_EXTENSION_TEMPLATE` und dient auch als Label im Formular.

### 5.3 Ableitung

`GenericFeedConnector` überschreibt `deriveUrlExtension(SecurityBaseDataDto baseData, FeedSupport feedSupport)`:

1. Endpunkt mit `instrument_type = 'SECURITY'` und passendem `feed_support` suchen. Gibt es keinen oder hat er keine
   Regel, `Optional.empty()`.
2. `GenericUrlExtensionTemplate.apply(template, baseData)` aufrufen. Werte: `{isin}` → `baseData.isin()`,
   `{ticker}` → `baseData.tickerSymbol()`, `{currency}` → `baseData.currency()`, `{mic}` → `baseData.mic()`, jeweils
   mit `strip()`. Fehlt der Wert eines Platzhalters, der in der Regel vorkommt, oder ist er leer, liefert `apply`
   `Optional.empty()`.
3. Hat der Endpunkt `ticker_uppercase`, wird das Ergebnis mit `toUpperCase(Locale.ROOT)` großgeschrieben, wie
   `buildTicker` es mit der gespeicherten URL-Erweiterung tut. So passt `xeon` aus einem Formular als `XEON.GTX` auf
   `^[A-Z0-9]+\.GTX$`.

`GenericUrlExtensionTemplate` ist eine finale Klasse mit den statischen, rein funktionalen Methoden `apply` und
`isValid`, damit Validierung und Ableitung dieselbe Platzhalterliste verwenden.

`SecurityLookupService.deriveUrlExtension` ruft die Methode mit den Stammdaten in der dort festgelegten Reihenfolge
auf. Einen „eigenen“ Suchanbieter hat ein generischer Konnektor nicht (`isOwnProvider` liefert `false`). Die
zusammengeführten Stammdaten kommen deshalb zuerst, danach die der einzelnen Anbieter. Liefert der Ticker des ersten
Anbieters keine Kursdaten, hilft ein anderer Anbieter nicht weiter, weil nur die erste erfolgreiche Ableitung geprüft
wird. Das ist dasselbe Verhalten wie bei Stock Analysis.

### 5.4 Neu laden nach dem Speichern

`GenericConnectorResource` überschreibt `create` und `update` aus `UpdateCreateResource` (geerbt über
`UpdateCreateDeleteAuditResource`). Die Überschreibungen wiederholen die Parameter-Annotationen der Basismethoden
(`@Valid @RequestBody`), rufen die Basismethode auf und rufen `genericFeedConnectorFactory.reload()` auf, wenn die
gespeicherte Definition `isActivated()` ist, wie es `deleteResource` schon tut. Das gilt für Administratoren und
Ersteller gleichermaßen.

`generic-connector.component.ts` ruft nach dem Speichern `reloadConnectors()` nicht mehr auf; der serverseitige Aufruf
deckt beide Bearbeitungsdialoge und direkte REST-Aufrufe ab.

### 5.5 Frontend

- `frontend/src/app/entities/generic.connector.endpoint.ts`: Feld `urlExtensionTemplate: string | null`.
- `generic-connector-endpoint-edit.component.ts`:
  - `EndpointFormModel` bekommt `urlExtensionTemplate: string | null`.
  - Eingabefeld `DynamicFieldHelper.createFieldInputStringHeqF('urlExtensionTemplate', 64, false)` direkt nach
    `tickerUppercase`, mit `labelHelpText: 'URL_EXTENSION_TEMPLATE_HELP'`.
  - Sperrregel im Muster der vorhandenen `disabled(...)`-Regeln:

    ```ts
    disabled(p.urlExtensionTemplate, {
      when: ({ valueOf }) =>
        !valueOf(p.feedSupportInstrumentType)?.endsWith('|SECURITY') ||
        valueOf(p.tickerBuildStrategy) !== TickerBuildStrategy.URL_EXTEND
    });
    ```

    So ist das Feld auch gesperrt, solange Kombination oder Strategie noch leer sind. Ein gesperrtes Feld wird beim
    Speichern auf `null` gesetzt.
- `generic-connector-endpoint-panel.component.ts`: `urlExtensionTemplate` im Fieldset `TICKER_SETTINGS` nach
  `tickerUppercase` anzeigen.
- `canEditEndpoint` bleibt unverändert: Einen benutzten Endpunkt bearbeitet im Frontend nur ein Administrator.

### 5.6 Fixture und Export

- `scripts/export-generic-connectors.mjs`: `'urlExtensionTemplate', url_extension_template` in die
  `JSON_OBJECT(...)`-Abfrage der Endpunkte und `urlExtensionTemplate: e.urlExtensionTemplate ?? null` in die
  anschließende Abbildung der Endpunkte aufnehmen. `backend/nv.bat` erzeugt damit
  `testdata/generated/generic-connectors.json` neu.
- `testdata/generic-connectors.json`: die Regeln aus §5.1 bei `bxswiss`, `otcx` und `gettex` und
  `supportedCategories: "CURRENCY_PAIR"` bei `fxubc_gen` eintragen.
- `frontend/e2e/generic-connector.helpers.ts`: `urlExtensionTemplate: string | null` in `GenericConnectorEndpointData`.
  `frontend/e2e/200-create-generic-connector.spec.ts` (`createEndpoint`) füllt das Feld, wenn es gesetzt und nicht
  gesperrt ist.
- „Meine Daten exportieren“ und `ExportDefinitionCoverageTest` brauchen nichts: Die Tabelle steht schon in einer
  Export-Definition, und eine Spalte ändert daran nichts.

### 5.7 Tests

- `GenericUrlExtensionTemplateTest`: `apply` mit allen vier Platzhaltern, fehlendem Ticker (→ leer), festem Text neben
  Platzhaltern (`{ticker}.GTX` → `XEON.GTX`); `isValid` lehnt `{name}`, `{isin`, `isin}`, `{{isin}}`, `{ticker} ` mit
  Leerzeichen, `{isin}/x` und eine Regel ohne Platzhalter ab.
- `SecurityLookupServiceTest`: Ein Stub-Suchanbieter findet ein Listing auf XBRN mit ISIN. Ein `GenericFeedConnector`
  aus einer im Test gebauten Definition mit `{isin}` für XBRN wird gegen `FixtureHttpServer` geprüft und erscheint
  unter den History-Vorschlägen mit der ISIN als URL-Erweiterung. Ein Konnektor mit `{ticker}.GTX` und
  `ticker_uppercase` leitet aus dem Ticker `xeon` die Erweiterung `XEON.GTX` ab und besteht die Prüfung gegen
  `regex_url_pattern`; ohne `ticker_uppercase` erscheint er mit `REGEX_FAILED`.
- `GenericConnectorResourceTest` (neu, in `ResourceTestSuite_1` nach `SecurityResourceTest`): Der Test legt als
  Nicht-Administrator eine eigene Definition mit zwei Wertpapier-Endpunkten an und löscht sie am Ende wieder; ein
  Rest aus einem früheren Lauf wird am Anfang über seinen `short_id` entfernt.
  - Eine Regel an einem Währungs-Endpunkt wird mit `gt.connector.url.extension.template.not.applicable` abgelehnt.
  - Ein Endpunkt wird per JDBC auf `ever_used_successfully = 1` gesetzt, der andere bleibt unbenutzt, sodass die
    Definition dem Ersteller gehört. Der Ersteller trägt die Regel am benutzten Endpunkt nach; die Anfrage sendet
    `everUsedSuccessfully: false`, und das Flag bleibt danach in der Datenbank `1`.

## 6. Stufe 3 – Ausweichfall ohne Listing eines Suchanbieters

### 6.1 Regel

`SecurityLookupService.lookup` bildet einen Ausweich-Kandidaten, wenn alle diese Bedingungen gelten:

- nach `LookupListingMerger.merge` gibt es keinen Kandidaten;
- `query.hasValidIsin()`, und Währung und MIC der Anfrage sind gesetzt;
- die Börse ist bekannt und nicht `isNoMarketValue()`.

Die Stammdaten des Ausweich-Kandidaten:

```java
new SecurityBaseDataDto(QUERY_ONLY_SOURCE, query.isin(), query.isin(), query.currency(), query.mic(), null,
    fallbackTicker, null, null, null, null, null, null, null, null, null, Map.of())
```

mit `static final String QUERY_ONLY_SOURCE = "query"`. `providerInstrumentId` ist die ISIN, weil die Tabelle der
Kandidaten im Suchdialog Zeilen über `dataKey="providerInstrumentId"` auswählt und aufklappt.

`fallbackTicker` hängt vom Aufrufer ab. `lookup` bekommt dafür einen Parameter `boolean tickerInFallback`:

| Aufrufer | `tickerInFallback` | `fallbackTicker` |
|---|---|---|
| `SecurityLookupResource` (Suchdialog) | `true` | `query.ticker()`, der Ticker des Formulars, kann `null` sein |
| `SuccessorSecurityProposer` (ISIN-Wechsel und Spin-off) | `false` | `null` |

Der Ticker der Anfrage dient den Suchanbietern weiterhin als Suchbegriff; der Parameter wirkt nur auf den
Ausweichfall. Der Nachfolge-Vorschlag übergibt den Ticker des Vorgängers, für den keine Bestätigung vorliegt, dass er
zur neuen ISIN gehört. Ohne Ticker ergeben im Nachfolge-Vorschlag nur Konnektoren einen Kandidaten, die die neue ISIN
selbst als Schlüssel verwenden (`otcx`, `bxswiss`, DivvyDiary).

Auf diesen Stammdaten läuft `connectorAlternatives` mit leerer Liste `providerBaseData`. Geprüft werden alle
Konnektoren, die ihre URL-Erweiterung allein aus ISIN, Währung, MIC und gegebenenfalls Ticker ableiten oder keine
brauchen: generische mit passender Regel, DivvyDiary und programmierte Konnektoren mit Ableitung aus Ticker und MIC.

Vor dem Start der Proben bestimmt der Ausweichfall die Kurs-Konnektoren: alle qualifizierenden Konnektoren in
`FS_HISTORY` und `FS_INTRA`, die keine URL-Erweiterung brauchen oder eine ableiten. Gibt es keinen, endet der
Ausweichfall ohne eine einzige Anfrage. Dafür werden Qualifikation und Ableitung aus `connectorAlternatives` in eine
Methode `plannedProbes(...)` gezogen, die die Paare aus Konnektor und URL-Erweiterung je Feed liefert, ohne Proben zu
starten; `connectorAlternatives` startet danach genau diese.

Der Kandidat wird nur zurückgegeben, wenn mindestens ein Konnektor in `FS_HISTORY` oder `FS_INTRA` den Status
`ConnectorProbeStatus.OK` hat. Sonst bleibt die Antwort leer.

### 6.2 Kandidat und Hinweise

Eine Methode `createQueryOnlyCandidate` baut den `SecurityLookupCandidateDto`:

| Feld | Wert |
|---|---|
| `providerId`, `providerIds` | `QUERY_ONLY_SOURCE` bzw. `List.of(QUERY_ONLY_SOURCE)` |
| `providerInstrumentId` | ISIN der Anfrage |
| `providerInstrumentType`, `name`, `reportedCategoryType`, `reportedSii` | `null` |
| `baseDataStatus` | `SecuritySearchStatus.NO_MATCH`, weil kein Anbieter Stammdaten geliefert hat |
| `baseDataDetail` | `null` |
| `instrumentTypeMismatch` | `false` |
| `productLink`, `stockexchangeLink` | über `ProductLinkResolver.resolve` und `StockexchangeLinkResolver.resolve` wie in `createCandidate` (für XBRN und OTXB aus der ISIN) |
| `distributesNothing` | `distributesNothing(baseData, alternatives.get(FeedSupport.FS_DIVIDEND))` wie in `createCandidate` |
| `fieldSources` | `currency` → `QUERY_ONLY_SOURCE`, `tickerSymbol` → `QUERY_ONLY_SOURCE`, wenn gesetzt; `productLink` und `stockexchangeLink` → `DERIVED_SOURCE`, wenn abgeleitet. ISIN und MIC stehen wie bei jedem Kandidaten nicht darin |

Die Hinweise erzeugt eine neue Methode `LookupHints.queryOnlyHints(SecurityBaseDataDto baseData, String mic,
CandidateContext context)`: `LOOKUP_HINT_QUERY_ONLY` (Schweregrad `WARNING`, Feld `providerId`, Parameter `mic`)
und die Hinweise aus `addMissingFieldHints`, gemeinsam nach Schweregrad sortiert. `LOOKUP_HINT_BASE_DATA_FAILED`
entfällt, weil `LOOKUP_HINT_QUERY_ONLY` dasselbe genauer sagt.

| Schlüssel | EN | DE |
|---|---|---|
| `LOOKUP_HINT_QUERY_ONLY` | No data provider lists the instrument on {{mic}}. The connectors were probed with ISIN, currency and the ticker of the form only; name and master data must be entered by hand. | Kein Datenanbieter führt das Instrument an {{mic}}. Die Konnektoren wurden nur mit ISIN, Währung und dem Ticker des Formulars geprüft; Name und Stammdaten sind von Hand zu erfassen. |

`LookupHints.queryHints` bekommt weiterhin `candidates.isEmpty()` der endgültigen Liste. Hat ein Anbieter das
Instrument nur an einer anderen Börse gefunden und liefert der Ausweichfall einen Kandidaten, bleibt
`LOOKUP_HINT_OTHER_MIC` eine Warnung.

Die Spalte `providerIds` zeigt `query` unübersetzt wie die übrigen Anbieter-Ids; der Hinweis erklärt die Herkunft.

### 6.3 Frontend

- `security-edit.component.ts`, `applyGtnetLookupData`: Der Name wird wie die übrigen Felder nur übernommen, wenn er
  gesetzt ist (`if (dto.name)`). Ein vor der Suche eingetragener Name bleibt so beim Ausweich-Kandidaten erhalten.
- `preselectNameCandidate` wählt beim einzigen, namenlosen Ausweich-Kandidaten diesen vor; das ist harmlos, weil die
  Übernahme einen fehlenden Namen jetzt überspringt.

### 6.4 Folgen

- `SuccessorSecurityProposer` übernimmt einen Ausweich-Kandidaten wie jeden anderen. Für den fehlenden Namen fällt
  `chooseName` beim ISIN-Wechsel auf den Namen des Vorgängers mit Nachfolge-Zusatz und beim Spin-off auf die neue ISIN
  zurück.
- Die Probedauer bleibt durch `PROBE_DEADLINE` begrenzt. Der Ausweichfall verlängert eine Suche ohne Treffer um
  höchstens diese Frist und um nichts, wenn kein Kurs-Konnektor infrage kommt.

### 6.5 Tests

`SecurityLookupServiceTest` mit Stub-Suchanbietern, die auf OTXB nichts finden, und `GenericFeedConnector`-Instanzen
gegen `FixtureHttpServer`:

- ein generischer Konnektor mit `{isin}` für OTXB liefert Kurse → genau ein Kandidat mit `providerId = "query"`,
  `providerInstrumentId` = ISIN, `baseDataStatus = NO_MATCH`, der ISIN als URL-Erweiterung und dem Hinweis
  `LOOKUP_HINT_QUERY_ONLY`, aber ohne `LOOKUP_HINT_BASE_DATA_FAILED`;
- derselbe Konnektor liefert keine Kurse → keine Kandidaten;
- ein Konnektor mit `{ticker}.GTX` für MUNC liefert Kurse: mit `tickerInFallback = true` und Ticker ein Kandidat,
  mit `tickerInFallback = false` keiner;
- ungültige ISIN, Börse mit `noMarketValue` oder kein ableitbarer Kurs-Konnektor → kein Ausweichfall und keine
  Anfrage an den `FixtureHttpServer` (`requests()` bleibt leer).

## 7. Nicht Teil dieser Spezifikation

- Platzhalter für einen Börsencode je MIC (`mic_provider_map`).
- Ableitung für generische Konnektoren mit anbieterspezifischen Ids wie `fuw`.
- Ein Suchanbieter auf Basis eines generischen Konnektors, also Stammdaten aus einer Administrator-Definition.
- `deriveCurrencyUrlExtension` für generische Währungs-Endpunkte mit `CURRENCY_URL`. Die heutigen Definitionen
  verwenden für Währungspaare nur `CURRENCY_PAIR`.
- Ein Bearbeitungsmodus, in dem ein Nicht-Administrator im Frontend einen benutzten Endpunkt öffnet und nur die
  Felder ohne `@LockedWhenUsed` ändert.

## 8. Abnahme

- Stufe 1: Ein aktivierter `fxubc_gen` erscheint in der Währungspaar-Suche eines Fiat-Paars, auch wenn er erst nach
  dem Start aktiviert wurde, und nicht in der eines Kryptowährungspaars. Eine Suche, die während `reload()` läuft,
  sieht alle generischen Konnektoren der alten oder der neuen Menge.
- Stufe 2: Für ein ETF auf XBRN, das Yahoo findet, schlägt die Suche `bxswiss` mit der ISIN als URL-Erweiterung vor.
  Für eine Aktie auf XMUN mit Ticker schlägt sie `gettex` mit `{ticker}.GTX` in Großbuchstaben vor, sofern gettex
  Kurse liefert. Eine im Administrator-Dialog geänderte Regel wirkt ohne Neustart und ohne manuelles Neuladen.
- Stufe 3: Für eine Aktie auf OTXB liefert die Suche einen Kandidaten mit `otcx` und dem Hinweis
  `LOOKUP_HINT_QUERY_ONLY`; ein vorher eingetragener Name bleibt beim Übernehmen stehen. Für eine ISIN, die kein
  Konnektor kennt, bleibt das Ergebnis leer.
- Nach der letzten Stufe beschreibt das gt-user-manual die Ableitungsregel auf der Seite der generischen Konnektoren
  und den Ausweichfall auf der Seite der Wertpapier-Suche. Danach wird diese Spezifikation gelöscht.
