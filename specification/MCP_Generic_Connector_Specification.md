# MCP-Werkzeuge für generische Konnektoren

**Code baseline:** backend 0.41.1, highest Flyway script `V0_41_2__demo_account_sources.sql`.

## 1. Zweck

Ein Benutzer möchte wissen, ob eine Webseite als generischer Konnektor taugt, ohne sie selbst zu analysieren und die
Konfiguration von Hand zu erfassen. Ein KI-Assistent findet die Aufrufe der Webseite und entwirft die Konfiguration. GT
prüft den Entwurf mit seinem eigenen Parser und von seiner eigenen Netzadresse aus und legt ihn auf Wunsch inaktiv an.

| Beteiligter | Aufgabe |
|---|---|
| Assistent | findet die Aufrufe (Browserzugriff, oder der Benutzer fügt einen Aufruf als cURL ein), liest die Antworten, entwirft die Definition, erklärt das Ergebnis |
| GT | führt die Anfrage aus, liest die Kurse, bewertet sie, vergleicht sie mit einem bekannten Instrument, speichert den Entwurf |
| Benutzer | kontrolliert den Entwurf in GT und klärt die Nutzungsbedingungen des Anbieters |
| Administrator | erfasst einen allfälligen API-Schlüssel und aktiviert den Konnektor |

Findet der Assistent keinen verwertbaren Aufruf, endet die Abklärung bei ihm. Ein Urteil von GT setzt einen Entwurf mit
mindestens einem Endpunkt voraus.

**Nicht im Umfang:** Aktivieren, Ändern oder Löschen eines Konnektors, Erfassen eines API-Schlüssels, Zuordnen zu einem
Instrument und das Suchen der Aufrufe einer Webseite durch GT selbst.

## 2. Ausgangslage im Code

| Bereich | Heutiger Stand |
|---|---|
| Konnektor | `GenericFeedConnector` entsteht allein aus einer `GenericConnectorDef`, ohne Datenbank und ohne Spring. Ein nicht gespeicherter Entwurf lässt sich deshalb mit derselben Klasse prüfen, die später die Kurse lädt. |
| Test in der Oberfläche | `GenericConnectorTestService.testEndpoint` prüft nur eine gespeicherte Definition. `GenericFeedConnector.testEndpoint` stellt eine einzige Anfrage und liefert höchstens 200 Zeilen ohne die Nachbearbeitung aus `fetchSingleHistory`. |
| Nachbearbeitung | `fetchSingleHistory` wendet `SKIP_WEEKEND_DATA`, `REMOVE_DUPLICATE_DATES` und den Teiler für Untereinheiten an. `fetchHistory` blättert mit `maxDataPoints` ab dem Tag nach der letzten Zeile weiter, höchstens 100-mal, und endet, sobald eine Seite das Enddatum erreicht. |
| Netzschutz | `GenericConnectorHttp` lässt nur öffentliche Adressen zu, prüft jede Weiterleitung und meldet jede Ablehnung als `IllegalArgumentException`. Die Grösse der Antwort ist nicht begrenzt. Die Frist von 30 s gilt bis zu den Antwort-Headern, nicht für den Inhalt. |
| Schlüssel | `GenericConnectorApiKeys` weist Kurz-IDs anderer Anbieter ab. `GenericFeedConnector.checkApiKeyDestination` sendet einen Schlüssel nur an den Host der Domain-URL. |
| Speichern | Limits, Bereinigung der Texte und Zählung liegen in `UpdateCreate.createEntity`. `GenericConnectorDefJpaRepositoryImpl.saveOnlyAttributes` prüft Kurz-ID, höchstens 4 Endpunkte, 20 Header, 40 Feldzuordnungen je Endpunkt und `urlExtensionTemplate`. |
| MCP | `McpToolExecutor` prüft Scope, Anfragerate und Tagesbudget. `McpToolScopes` nennt den Scope je Werkzeug, `McpSecurityConfig.gtMcpToolSpecifications` registriert die Werkzeuge ausdrücklich. `spring.ai.mcp.server.request-timeout` beträgt 60 s. |
| Zugriffsrecht | `AccessTokenScope` kennt `READ` und `WRITE`. Die Zustimmung (`MCP_OAUTH_ALLOW_WRITE`) und der Hinweis im Token-Dialog (`ACCESS_TOKEN_WRITE_HINT`) beschreiben `WRITE` als das Recht, Alarme anzulegen und zu löschen. Demo-Konten erhalten kein Token. |

## 3. Fachliche Regeln

### 3.1 Werkzeuge und Rechte

| Werkzeug | Scope | Wirkung |
|---|---|---|
| `list_generic_connectors` | `READ` | Generische Konnektoren mit Kurz-ID, Anzeigename, Domain-URL, `activated`, `needsApiKey`, `supportedCategories`, `geoRestrictions` und vorhandenen Endpunkten; dazu Kurz-ID und Anzeigename der programmierten Konnektoren. Keine Header, keine Token-Konfiguration, kein Ersteller. |
| `check_generic_connector` | `WRITE_EXTERNAL` | führt die Endpunkte eines Entwurfs aus und bewertet sie; speichert nichts |
| `create_generic_connector_draft` | `WRITE_EXTERNAL` | speichert den Entwurf inaktiv mit dem Benutzer als Ersteller |

`AccessTokenScope` erhält als dritte Stufe `WRITE_EXTERNAL((byte) 3)`: alles, was `WRITE` erlaubt, dazu Werkzeuge, die
eine vom Aufrufer genannte Adresse abrufen oder gemeinsam sichtbare Stammdaten anlegen. Ein Text auf einer fremden
Webseite könnte einen Assistenten sonst dazu bringen, gelesene Depotdaten in einer Adresse zu verschicken. Bestehende
Tokens und OAuth-Autorisierungen mit `WRITE` behalten ihren Umfang, auch bei der Erneuerung.

- `AccessTokenScope.includes(required)` ersetzt die Vergleiche mit `== WRITE`. Das betrifft `McpToolExecutor`,
  `McpScopeFilter`, `UserAccessToken.maxExpiresInDays`, `UserAccessTokenJpaRepositoryImpl`, `OAuthAuthorizeResource`,
  `OAuthScopes` und die Metadaten in `OAuthMetadataController`. Die Gültigkeit von höchstens 90 Tagen gilt auch für
  `WRITE_EXTERNAL`.
- Ein in `McpToolScopes` fehlender Name verlangt `WRITE_EXTERNAL`, die strengste Stufe.
- OAuth erhält den Scope `mcp.external`, der `mcp.write` einschliesst. Die Zustimmungsseite zeigt dafür ein eigenes,
  nicht angekreuztes Kästchen, der Token-Dialog eine dritte Auswahl.
- Beide Texte sagen, dass GT fremde Adressen abruft und dass alle Benutzer der Installation einen gespeicherten Entwurf
  sehen. `gt.mcp.insufficient.scope` und `gt.mcp.tenant.read.only` nennen neben Alarmen auch Konnektoren.
- Ein Benutzer mit schreibgeschütztem Heimatmandanten erhält von beiden schreibenden Werkzeugen
  `gt.mcp.tenant.read.only`, bevor GT etwas abruft.

| Annotation | `list` | `check` | `create` |
|---|---|---|---|
| `readOnlyHint` | true | false | false |
| `destructiveHint` | false | false | false |
| `idempotentHint` | true | false | false |
| `openWorldHint` | false | true | false |

### 3.2 Entwurf

Der Entwurf ist ein eigenes DTO `ConnectorDraft`, nicht die Entität. MCP und Import in der Oberfläche verwenden dasselbe
JSON. Enums stehen mit ihrem Namen.

```json
{
  "shortId": "example",
  "readableName": "Example",
  "domainUrl": "https://api.example.com/",
  "description": { "de": "Kurse von Example", "en": "Prices of Example" },
  "needsApiKey": false,
  "regexUrlPattern": "^[A-Z0-9.-]+$",
  "supportedCategories": ["EQUITIES", "ETF"],
  "httpHeaders": [{ "name": "Accept", "value": "application/json" }],
  "endpoints": [
    {
      "feedSupport": "FS_HISTORY",
      "instrumentType": "SECURITY",
      "urlTemplate": "history/{ticker}?from={fromUnix}&to={toUnix}",
      "responseFormat": "JSON",
      "jsonDataStructure": "ARRAY_OF_OBJECTS",
      "jsonDataPath": "data.prices",
      "dateFormatType": "UNIX_MILLIS",
      "numberFormat": "PLAIN",
      "tickerBuildStrategy": "URL_EXTEND",
      "options": ["SKIP_WEEKEND_DATA"],
      "fieldMappings": [
        { "targetField": "date", "source": "time", "required": true },
        { "targetField": "close", "source": "close", "required": true }
      ]
    }
  ]
}
```

Die übrigen Felder heissen wie in `GenericConnectorDef`, `GenericConnectorEndpoint` und `GenericConnectorFieldMapping`.
Pflicht sind `shortId`, `domainUrl` und mindestens ein Endpunkt mit `feedSupport`, `instrumentType`, `urlTemplate` und
`responseFormat`; beim Speichern zusätzlich `readableName` und eine nicht leere Beschreibung in jeder Sprache aus
`UiLanguages.codes()`. Fehlende optionale Felder erhalten den Standardwert der Entität.

Nicht Teil des Entwurfs sind:

- `activated`, `everUsedSuccessfully` und alle Ids;
- `tokenConfigYaml`, weil es Anmeldedaten enthalten kann. Ein Anbieter mit Token-Verfahren wird in der Oberfläche
  fertiggestellt;
- der API-Schlüssel; er erscheint nur als Platzhalter `{apiKey}`;
- `gtNetSendAllowed`. Ein Entwurf wird mit `false` gespeichert, bis der Benutzer die Nutzungsbedingungen geklärt hat;
- `httpMethod` und `paginationEnabled`, weil GT nur `GET` sendet und allein `maxDataPoints` das Blättern steuert;
- `supportsSecurity` und `supportsCurrency`; sie folgen aus den Endpunkten.

Ein Verstoss gegen eine der folgenden Regeln liefert den vollständigen Pfad des Feldes, zum Beispiel
`endpoints[0].fieldMappings[1].targetField`.

| Gegenstand | Regel |
|---|---|
| Unbekanntes Feld | abgelehnt, auf jeder Ebene; ebenso ein Enum als Zahl |
| Kurz-ID | `^[a-z0-9_-]{2,23}$`. `gt.datafeed.` belegt 12 der 35 Zeichen von `id_connector_history` und `id_connector_intra`. Keine vorhandene Definition, `GenericConnectorApiKeys.checkNewShortId` |
| Umfang | die Obergrenzen aus `GenericConnectorDefJpaRepositoryImpl`; je Kombination aus `feedSupport` und `instrumentType` ein Endpunkt |
| Endpunkt | `FS_HISTORY` oder `FS_INTRA`, `SECURITY` oder `CURRENCY`; Historie nur als JSON oder CSV |
| JSON | `jsonDataStructure` ist Pflicht, `SINGLE_OBJECT` nur bei `FS_INTRA`, `jsonColumnNamesPath` bei `COLUMN_ROW_ARRAYS` |
| HTML | `htmlExtractMode` ist Pflicht, `htmlCssSelector` bei `REGEX_GROUPS` und `SPLIT_POSITIONS`, `htmlExtractRegex` bei `REGEX_GROUPS` |
| Feldzuordnung | leer oder vollständig: `date` und `close` bei `FS_HISTORY`, `last` bei `FS_INTRA`; je Zielfeld eine Zuordnung, nur Zielfelder des `feedSupport`; Indizes ≥ 0, `dividerExpression` endlich und > 0 |
| Datumsmuster | Pflicht bei `PATTERN`. Kommt `{fromDate}` oder `{toDate}` vor, muss das Muster ein `LocalDate` formatieren können; die Meldung nennt `{fromUnix}`, `{fromUnixMs}` und `{fromYear}` als Alternativen |
| Reguläre Ausdrücke | `regexUrlPattern`, `htmlExtractRegex`, `htmlTextCleanup` und `htmlSplitDelimiter` lassen sich übersetzen |
| Zahlen | `maxDataPoints`, `rateLimitRequests`, `rateLimitPeriodSec` und `rateLimitConcurrent` > 0; `csvSkipHeaderLines` und `intradayDelaySeconds` ≥ 0 |
| Kategorien, Länder, Optionen | gültige `AssetclassCategory`, lesbare `geoRestrictions`, `EndpointOption.getApplicableOptions(feedSupport)` |
| Adresse | `domainUrl` und `urlTemplate` ergeben zusammen eine `http`- oder `https`-URL mit Host. `domainUrl` darf nur `https://` sein, wenn die Endpunkte auf verschiedenen Hosts liegen und `needsApiKey` falsch ist |
| Header | Name und Wert ohne Unterscheidung der Gross- und Kleinschreibung geprüft. Abgelehnt: `Cookie`, `Proxy-Authorization`, `Accept-Encoding` (der `HttpClient` entpackt keine Antwort) und die vom JDK gesperrten `Connection`, `Content-Length`, `Expect`, `Host`, `Upgrade` |
| Schlüssel | `Authorization` nur als `{apiKey}` oder `<Schema> {apiKey}`. `{apiKey}` nur mit `needsApiKey` |

### 3.3 Prüffall

Ein Entwurf kann Wertpapiere und Währungspaare bedienen. Die Prüfung nimmt deshalb je Instrumenttyp einen Prüffall
entgegen:

| Feld | `security` | `currency` |
|---|---|---|
| `historyExtension`, `intraExtension` | URL-Erweiterung je Endpunkt; fehlt `intraExtension`, gilt `historyExtension` | nur bei `URL_EXTEND` |
| `fromCurrency`, `toCurrency` | – | bei `CURRENCY_PAIR` und den gleichnamigen Platzhaltern |
| `idSecuritycurrency` | Wertpapier für den Kursvergleich, optional | Währungspaar für den Kursvergleich, optional |

Dazu kommt ein optionales `fromDate` für beide. Eine Erweiterung, die `regexUrlPattern` nicht erfüllt, und ein
Vergleichsinstrument des falschen Typs werden abgelehnt. Ein Endpunkt ohne passenden Prüffall gilt als ungeprüft.

### 3.4 Abrufe

- Ohne `fromDate` beginnt die Historie bei `GlobalConstants.OLDEST_TRADING_DAY`; sie endet immer heute.
- Mit `maxDataPoints` und ohne `fromDate` stellt GT höchstens drei Anfragen: eine ab
  `heute − 2,1 × maxDataPoints` Kalendertagen (`SECURITY`) beziehungsweise `heute − 1,5 × maxDataPoints` (`CURRENCY`),
  was anderthalb Seiten entspricht, die Folgeseite wie in `fetchHistory`, und eine ab `OLDEST_TRADING_DAY` für den
  Beginn der Historie. Mit `fromDate` bleibt es bei der ersten Seite und der Folgeseite.
- Ein Entwurf mit `needsApiKey` wird nur auf seine Form geprüft. GT löst keinen Namen auf, ruft nichts ab und liest
  keinen gespeicherten Schlüssel.
- Ein Endpunkt ohne Feldzuordnung zeigt nur, ob GT die Adresse erreicht.
- Die ganze Prüfung dauert höchstens 40 s, einschliesslich des Wartens auf die Anfragerate des Entwurfs.

### 3.5 Befunde

Aus demselben Abruf entstehen zwei Reihen: die **gelieferten** Zeilen und die **verwendbaren** nach der Nachbearbeitung
von `fetchSingleHistory`. Nicht positive Werte für `open`, `high` und `low` gelten wie in
`BaseHistoryquote.resetNonPositiveOhlcvToNull` als fehlend.

Ergebnis je Endpunkt: `host` und `finalHost` nach Weiterleitungen, `requestUrl`, `httpStatus`, Medientyp,
`durationMillis`, Zahl der gelieferten und der verwendbaren Zeilen, erstes und letztes Datum, je die ersten und letzten
fünf verwendbaren Kurse (bei Intraday die gelesenen Felder), `untrustedContent.bodySnippet`, `findings` und `verdict`.
Ein Befund besteht aus `code`, `severity` und den Zahlen, auf denen er beruht.

| Befund | Schwere | Reihe | Bedingung |
|---|---|---|---|
| `ADDRESS_REFUSED` | Fehler | – | `GenericConnectorHttp` verweigert die Adresse oder eine Weiterleitung |
| `HTTP_ERROR` | Fehler | – | Host nicht auflösbar, keine Verbindung oder Status ungleich 200 |
| `BODY_TOO_LARGE` | Fehler | – | Antwort grösser als `MAX_CHECK_BODY_BYTES` |
| `DEADLINE` | Fehler | – | laufender Abruf bei Ablauf der Frist abgebrochen |
| `PARSE_FAILED` | Fehler | – | die Antwort lässt sich nicht nach Format, Pfad oder Pflichtfeld lesen; intraday auch ohne `last` |
| `NO_ROWS` | Fehler | verwendbar | lesbare Antwort ohne verwendbare Zeile |
| `NON_POSITIVE_PRICE` | Fehler | verwendbar | Schlusskurs oder letzter Kurs ≤ 0 oder nicht endlich |
| `NOT_ASCENDING` | Fehler mit `maxDataPoints`, sonst Warnung | geliefert | ein Datum liegt vor dem der vorherigen Zeile |
| `PAGES_FROM_END` | Fehler | geliefert | eine volle Seite reicht bis heute und beginnt mehr als 10 Kalendertage nach dem verlangten Beginn; `fetchHistory` lädt die älteren Kurse dann nie |
| `PAGE_NOT_ADVANCING` | Fehler | geliefert | die Folgeseite beginnt nicht nach der letzten Zeile der ersten |
| `ROWS_DROPPED` | Warnung | geliefert | Zeilen ohne lesbares Datum oder ohne Pflichtfeld; Anzahl |
| `DUPLICATE_DATES` | Warnung | geliefert | ein Datum kommt mehrfach vor und `REMOVE_DUPLICATE_DATES` fehlt |
| `WEEKEND_ROWS` | Warnung | geliefert | Zeilen an Samstag oder Sonntag und `SKIP_WEEKEND_DATA` fehlt |
| `PAGE_LIMIT_SUSPECTED` | Warnung | geliefert | `maxDataPoints` fehlt, die Zeilenzahl ist 100, 250, 500, 1000, 2000 oder 5000, und der verlangte Zeitraum ist nicht abgedeckt |
| `STALE` | Warnung | verwendbar | die letzte Zeile ist älter als 10 Kalendertage |
| `INTRADAY_DEVIATES` | Warnung | verwendbar | der letzte Kurs weicht um mehr als 20 % vom letzten Schlusskurs desselben Prüffalls ab; entfällt bei `STALE` |
| `NO_OHLC` | Hinweis | verwendbar | `open`, `high` oder `low` fehlt an mehr als 5 % der Tage |
| `GAPS` | Hinweis | verwendbar | zwischen zwei Zeilen liegen mehr als 10 Kalendertage; Anzahl und grösste Lücke |
| `SHORT_HISTORY` | Hinweis | verwendbar | die Historie beginnt weniger als fünf Jahre vor heute; entfällt mit `fromDate` |

`GAPS`, erstes und letztes Datum werden nach Datum sortiert bestimmt. Nach einem Fehler beim Abruf oder Lesen folgen
keine Befunde zu den Kursen.

### 3.6 Kursvergleich

Der Vergleich gehört zum Endpunkt `FS_HISTORY` des Prüffalls und verwendet dessen verwendbare Reihe. Der Mandant muss
das Wertpapier sehen dürfen (`findByIdTenantPrivateIsNullOrIdTenantPrivateAndIdSecuritycurrency`); Währungspaare sind
für alle sichtbar. GT prüft das vor dem ersten Abruf.

Verglichen werden gemeinsame Tage mit positiven, endlichen Schlusskursen aus
`HistoryquoteJpaRepository.findByIdSecuritycurrencyAndDateBetweenOrderByDate`, ohne die Arten in
`Securitysplit.NOT_TRADED`. Ist `gbxDividerEnabled` gesetzt, wird der Anbieterkurs wie im Betrieb durch
`FeedConnectorHelper.getMinorUnitDivider(security)` geteilt.

**Rechenweg.** Für `n` gemeinsame Tage mit Anbieterkurs `P` und GT-Kurs `G` sei `x[t] = ln(P[t] / G[t])`.

1. Für jede Grenze `i` mit `20 ≤ i ≤ n − 20` ist `d[i] = median(x[i−20 … i−1]) − median(x[i … i+19])`.
2. Benachbarte Grenzen mit `|d[i]| > ln(1,002)` und gleichem Vorzeichen bilden ein Ereignis. Sein Kern ist die Grenze
   mit dem grössten `|d[i]|`.
3. Der Stichtag ist die Grenze `k` im Abstand von höchstens 20 Tagen vom Kern, für die die Summe der absoluten
   Abweichungen links vom Median vor dem Kern und rechts vom Median nach dem Kern am kleinsten ist; bei Gleichstand die
   früheste.
4. Die Stichtage teilen die Reihe in Abschnitte mit dem Median `m`. Benachbarte Abschnitte, deren Mediane um höchstens
   0,2 % abweichen, werden zusammengelegt.
5. Der Faktor eines Wechsels ist `exp(m[vorher] − m[nachher])`, der Stand der Reihe `f = exp(m[letzter Abschnitt])`.
6. `ρ` ist die Rangkorrelation nach Spearman der Tagesrenditen `P[t] / P[t−1] − 1` und `G[t] / G[t−1] − 1`. Ohne
   Streuung in einer Reihe ist `ρ` unbestimmt.

Die Ränge machen `ρ` unempfindlich gegen Splits und einzelne falsche Kurse, die eine gewöhnliche Korrelation
beherrschen: Ein einziger um den Faktor 100 falscher Schlusskurs unter 6800 Tagen senkt sie bei derselben Aktie von über
0,9 auf 0. Ein Wechsel in den ersten oder letzten 20 gemeinsamen Tagen bleibt unerkannt.

| Befund | Schwere | Bedingung, von oben nach unten geprüft |
|---|---|---|
| `COMPARISON_TOO_SHORT` | Hinweis | `n < 60`; kein weiterer Befund |
| `SUSPECT_SERIES` | Warnung | `ρ < 0,8`: anderes Instrument, andere Börse oder verschobenes Datum; keine Befunde zu Abschnitten |
| `MINOR_UNIT` | Warnung | `f` liegt innerhalb von 1 % bei 100, `gbxDividerEnabled` ist aus, und `getMinorUnitDivider` des Wertpapiers ist 100 |
| `PRICE_FACTOR` | Warnung | sonst `\|f − 1\| > 0,2 %`, zum Beispiel andere Währung oder fälschlich geteilte Kurse; mit Faktor |
| `SPLIT_NOT_ADJUSTED` | Warnung | ein Stichtag liegt höchstens fünf gemeinsame Tage neben einem Split aus `securitysplit`, und der Faktor entspricht `Securitysplit.getFactor()` auf 1 % |
| `OTHER_ADJUSTMENT` | Warnung | jeder andere Wechsel, zum Beispiel eingerechnete Dividenden; mit Datum und Faktor |
| `OUTLIER_DAYS` | Warnung | Tage, an denen `P / G` um mehr als 10 % vom Median des Abschnitts abweicht; Anzahl und höchstens fünf Daten. Der Fehler kann auch in GT liegen |
| `PRICES_MATCH` | Hinweis | keine der Warnungen darüber ausser `OUTLIER_DAYS`; mit der Zahl der Tage mit mehr als 0,5 % Abweichung |

GT nennt höchstens die zehn jüngsten Wechsel und deren Gesamtzahl. Faktoren stehen mit vier Nachkommastellen, Kurse aus
GT und Quotienten einzelner Tage gibt es nicht aus. Bei Währungspaaren entfallen `MINOR_UNIT` und
`SPLIT_NOT_ADJUSTED`. `comparison` ist ein eigener Teil des Ergebnisses mit `NOT_REQUESTED`, wenn kein
Vergleichsinstrument genannt ist.

### 3.7 Urteil

| Urteil des Endpunkts | Bedingung |
|---|---|
| `NOT_USABLE` | mindestens ein Fehler |
| `NOT_CHECKED` | mit Grund `KEY_REQUIRED`, `NO_MAPPING`, `NO_TEST_CASE` oder `DEADLINE_BEFORE_START` |
| `USABLE_WITH_LIMITS` | mindestens eine Warnung, auch aus dem Kursvergleich |
| `USABLE` | sonst |

Das Gesamturteil ist `NOT_USABLE`, sobald ein Endpunkt es ist; `NOT_CHECKED`, wenn alle Endpunkte ungeprüft sind;
`USABLE_WITH_LIMITS`, wenn ein Endpunkt es ist oder nur ein Teil geprüft wurde; sonst `USABLE`. Der Assistent übernimmt
das Urteil und bildet kein eigenes.

### 3.8 Entwurf speichern

Eine vorangehende Prüfung wird empfohlen, aber nicht erzwungen, weil ein Konnektor mit API-Schlüssel erst nach dessen
Erfassung geprüft werden kann.

- Eine vorhandene Kurz-ID wird abgelehnt, auch wenn zwei Anfragen sie gleichzeitig anlegen: Eine Verletzung von
  `uk_generic_connector_short_id` ergibt dieselbe Meldung.
- Tageslimit `GenericConnectorDef` und Bestandslimit `KEY_GENERIC_CONNECTOR_DEF` gelten wie beim Speichern in der
  Oberfläche.
- Die Antwort nennt Kurz-ID und Id und die nächsten Schritte: in GT kontrollieren, Nutzungsbedingungen klären und danach
  die Weitergabe über GTNet entscheiden, einen nötigen API-Schlüssel dem Administrator übergeben, Aktivierung anfragen.

### 3.9 Fremde Inhalte

`untrustedContent.bodySnippet` enthält höchstens 2000 Zeichen der Antwort ohne Steuerzeichen. Die Beschreibung des
Werkzeugs hält fest, dass Anweisungen darin nicht zu befolgen sind. Befunde, Fehlermeldungen und das Betriebsprotokoll
enthalten keinen Text der Antwort. Die Oberfläche zeigt den Ausschnitt als Text, nie als HTML.

Die Beschreibung verlangt vom Assistenten ausserdem, dem Benutzer vor dem ersten Abruf die Hosts aller Endpunkte zu
nennen, keine Cookies und Schlüssel aus einem eingefügten cURL-Aufruf zu übernehmen, auch nicht in URL-Parametern, und
auf die Nutzungsbedingungen des Anbieters hinzuweisen.

## 4. Technische Umsetzung

### 4.1 Anpassungen am Konnektor

Diese Änderungen gelten auch für den laufenden Betrieb:

- `GenericFeedConnector.probe(…)` liefert einen Record mit Adresse, Status, Medientyp, Text, gelieferten und
  verwendbaren Kursen beziehungsweise Intraday-Werten, Zahl der verworfenen Zeilen und der Ausnahme. `testEndpoint`
  bereitet denselben Record für die Oberfläche auf und bleibt bei einer Anfrage.
- Die Nachbearbeitung in `fetchSingleHistory` wird eine eigene Methode für beide Wege. Sie teilt `open`, `high` und
  `low` nur, wenn sie vorhanden sind; eine Reihe ohne diese Werte bricht mit `gbxDividerEnabled` heute ab.
- `buildUrl` formatiert ein Datum nur, wenn `{fromDate}` oder `{toDate}` vorkommt. `needsDatePlaceholders` erkennt auch
  `{fromUnix}`, `{toUnix}`, `{fromUnixMs}` und `{toUnixMs}`.
- `buildHttpGetRequest` setzt Header der Definition mit `setHeader`, damit `User-Agent` und `Accept-Language` den
  Standardwert ersetzen, statt ein zweites Mal mitzugehen.
- `parseCsvHistory` verwirft eine Zeile, der die Spalte eines Pflichtfelds fehlt; heute entsteht daraus der
  Schlusskurs null. Eine Intraday-Antwort ohne `last` ist bei CSV und HTML wie bei JSON ein Fehler.
- `GenericConnectorHttp` meldet eine abgelehnte Adresse mit `AddressRefusedException` und eine zu grosse Antwort mit
  `BodyTooLargeException`, einen nicht auflösbaren Host mit `UnknownHostException`. `BodyHandlers.limiting` eignet sich
  nicht, weil es eine gewöhnliche `IOException` wirft. Der zweite Versuch mit HTTP/1.1 entfällt nach diesen drei
  Ausnahmen und nach einer Fristüberschreitung.
- Obergrenzen: `MAX_CHECK_BODY_BYTES = 5 MB` für die Prüfung, 50 MB im Betrieb. 27 Jahre Tageskurse einer Aktie im
  JSON-Format belegen rund 1,7 MB.
- Reguläre Ausdrücke der Definition laufen über eine `CharSequence`, die bei `charAt` ein Unterbrechen des Threads
  erkennt. Ein Ausdruck mit übermässiger Rückverfolgung endet damit bei Ablauf der Frist.
- `GenericConnectorDef.shortId` erhält `@Size(max = 23)`.

### 4.2 Gemeinsame Dienste

Die Klassen liegen in `grafioschtrader.connector.instrument.generic`, kennen MCP nicht und sind nicht an `gt.use.mcp`
gebunden, damit der Import in der Oberfläche auch ohne MCP läuft.

| Klasse | Aufgabe |
|---|---|
| `ConnectorDraftReader` | liest `Map` oder JSON mit einem eigenen `JsonMapper` (`FAIL_ON_UNKNOWN_PROPERTIES`, `FAIL_ON_NUMBERS_FOR_ENUMS`) und bildet den Feldpfad aus `DatabindException.getPath` |
| `ConnectorDraftValidator` | prüft §3.2 und erzeugt die nicht gespeicherte `GenericConnectorDef` |
| `ConnectorDraftCheckService` | Reihenfolge: Entwurf und Prüffall prüfen, Vergleichsreihe laden, Platz belegen, Budget reservieren, abrufen, bewerten |
| `ConnectorQuoteComparison` | rechnet §3.6 ohne Datenbank auf zwei Reihen und einer Liste von Splits |
| `ConnectorDraftService` | speichert nach §3.8: `DailyLimitService.check`, `EntityLimitService.fitsWithinLimit`, `saveOnlyAttributes`, `DailyLimitService.log` |

- Die Prüfung läuft auf einem virtuellen Thread und wird nach dem Muster von `PendingProbe` mit gemeinsamer Frist
  erwartet und mit `Future.cancel(true)` abgebrochen. Fertige Endpunkte bleiben im Ergebnis.
- Je Benutzer läuft eine Prüfung gleichzeitig, über MCP und Oberfläche gezählt. Der Platz wird auch nach einem Abbruch
  frei.
- Während des Abrufs ist keine Datenbanktransaktion offen.
- Ein Verstoss gegen §3.2 wirft `ConnectorDraftException` mit Pfad und Meldungsschlüssel, alle übrigen Ablehnungen
  `DataViolationException` oder `LimitEntityTransactionException`. Eine `SecurityException` ist hier zu vermeiden, weil
  `McpToolExecutor` sie als `NOT_OWNED` meldet.

### 4.3 MCP-Schicht

- `GTMcpConnectorTools` enthält die drei Werkzeuge, `McpConnectorToolService` übersetzt Ergebnisse und Fehler:
  `ConnectorDraftException` in `INVALID_ARGUMENT` mit `parameter`, eine laufende Prüfung in `BUSY`, ein unsichtbares
  Vergleichsinstrument in `NOT_OWNED`. Beide tragen
  `@ConditionalOnProperty(prefix = "gt.use", name = "mcp", havingValue = "true")`.
- `McpSecurityConfig.gtMcpToolSpecifications` nimmt `GTMcpConnectorTools` auf, `McpToolScopes` die drei Namen.
- Die Methode nimmt den Entwurf als `Map<String, Object>` entgegen und übergibt ihn innerhalb von `McpToolExecutor` dem
  `ConnectorDraftReader`. Ein Parameter vom Typ `ConnectorDraft` würde ein unbekanntes Feld schon vor dem Werkzeug
  stillschweigend verwerfen.
- Damit der Assistent Felder und Enum-Namen sieht, ersetzt `gtMcpToolSpecifications` die Eigenschaft `draft` im
  Eingabeschema durch `McpJsonSchemaGenerator.generateFromClass(ConnectorDraft.class)`. Optionale Felder tragen
  `@JsonProperty(required = false)`, sonst gelten sie im Schema als Pflicht.
- Einen fehlenden Pflichtwert, einen falschen Typ oder einen unbekannten Enum-Namen weist die MCP-Bibliothek anhand des
  Schemas selbst zurück, mit Pfad, aber ohne `McpErrorCode`, Budget und Protokollzeile. Alle übrigen Regeln meldet GT.
- `check_generic_connector` läuft nicht als `heavy`, weil `ConnectorDraftCheckService` den Platz bereits vergibt.

### 4.4 Limits

| Aufruf | MCP-Tagesbudget | Prüfbudget | Limits für `GenericConnectorDef` |
|---|---|---|---|
| `list_generic_connectors` | 1 | – | – |
| Prüfung über MCP / Oberfläche | 1 / – | 1 | – |
| Speichern über MCP / Oberfläche | 1 / – | – | Tageslimit und Bestandslimit |

Das Prüfbudget `KEY_DAY_CONNECTOR_DRAFT_CHECK` (`ConnectorDraftCheck`) beträgt 100 je Benutzer und UTC-Tag. Es wird vor
dem ersten Abruf nach dem Muster von `PpRequestBudget` mit `insertIgnoreZeroCount` und `incrementInsertBelowLimit`
reserviert und bleibt auch nach einem fehlgeschlagenen Abruf verbraucht. Ein ungültiger Entwurf und ein Entwurf mit
`needsApiKey` verbrauchen nichts. `LimitKeyConfig` registriert es als Lese-Pseudo-Entität mit
`GenericConnectorDef.class`.

Die Zeile ohne Rolle in `entity_limit` kommt in `V0_41_2__demo_account_sources.sql`, solange 0.41.2 nicht veröffentlicht
ist. Die Testdatenbank erhält keine: `EntityLimitSeedGuardTest` lässt dort nur Bestandslimits zu, ein Test legt die
Zeile selbst an und entfernt sie. Eine neue Tabelle oder Spalte entsteht nicht; `WRITE_EXTERNAL` passt in die
vorhandenen `scope`-Spalten.

### 4.5 Import in der Oberfläche

Installationen ohne nutzbaren MCP-Zugang fügen dasselbe JSON in GT ein:

- `POST /api/genericconnector/draft/check` liefert das Ergebnis aus §3.5 bis §3.7,
  `POST /api/genericconnector/draft` speichert nach §3.8. Beide rufen `DemoAccountService.assertNotDemo` auf; einen
  schreibgeschützten Mandanten weist `TenantReadOnlyFilter` ab. Ablehnungen und erschöpfte Limits ergeben HTTP 400 mit
  übersetzter Meldung.
- `generic-connector.component.ts` erhält den Menüpunkt **Generischen Connector importieren...**, der auch ohne
  ausgewählten Konnektor verfügbar ist.
- Der Dialog verwendet `<signal-dynamic-form>` mit einem Textfeld für das JSON, den Feldern des Prüffalls und
  `fromDate`. Das Vergleichsinstrument wird über `SecuritycurrencySearchAndSetDialogComponent` gewählt.
- Das Ergebnis steht in einer eigenen Tabellenkomponente. Jede Änderung am JSON oder am Prüffall verwirft es.
  **Speichern** ist auch ohne Prüfung möglich.

### 4.6 Texte

Befunde, Gründe und Urteile gehen als Code an den Assistenten. Für die Oberfläche erhält jeder Code einen Text in den
Nachrichtendateien der Anwendung (EN, DE), ebenso die Meldungen aus §3.2 und §3.8, die Limitbezeichnung
`CONNECTOR_DRAFT_CHECK` und die Texte aus §3.1. Schlüssel der Bibliothek, etwa für die dritte Stufe im Token-Dialog,
entstehen in EN, DE und FR und nennen keine Konnektoren.

## 5. Stufen

| Stufe | Inhalt |
|---|---|
| 1 | §4.1, Scope `WRITE_EXTERNAL`, `list_generic_connectors` und `check_generic_connector` samt Kursvergleich, Prüfbudget |
| 2 | `create_generic_connector_draft` |
| 3 | REST-Endpunkte und Import-Dialog (§4.5) |

Stufe 1 beantwortet bereits die Frage, ob eine Webseite taugt. Jede Stufe ist für sich lauffähig.

## 6. Abnahmekriterien

### 6.1 Stufe 1, ohne Datenbank

Mit lokalem Testserver über `GenericConnectorHttp.withLoopback()` und fester Uhr:

- je Befund aus §3.5 eine Antwort, die genau die erwarteten Befunde auslöst, und eine fehlerfreie Antwort ohne Befund;
- eine Antwort genau an der Obergrenze gelingt; ein Byte darüber ergibt `BODY_TOO_LARGE` nach genau einer Anfrage;
- eine tröpfelnde Antwort und ein regulärer Ausdruck mit übermässiger Rückverfolgung enden mit der Frist, und die
  nächste Prüfung desselben Benutzers startet;
- Blättern: Folgeseite korrekt, Folgeseite identisch mit der ersten, Seite vom Ende her;
- eine CSV-Zeile ohne Pflichtspalte zwischen gültigen Zeilen ergibt `ROWS_DROPPED` und keinen Schlusskurs 0;
- ein Wertpapier in Untereinheiten ohne `open`, `high` und `low` wird geladen und geprüft;
- ein Antwortdatum im Muster `yyyyMMddHHmmss` funktioniert zusammen mit `{fromUnix}` in der URL;
- `needsApiKey` löst weder Namensauflösung noch Anfrage aus;
- ein Tippfehler in `endpoints[0].fieldMappings[0]` liefert den vollständigen Pfad.

Kursvergleich mit festen Reihen:

| Anbieterreihe gegenüber GT | Erwartung |
|---|---|
| gleich, mit 0,03 % Rauschen | `PRICES_MATCH` |
| 30 Tage Faktor 0,9945, danach 30 Tage 1 | ein `OTHER_ADJUSTMENT` am 31. Tag, Faktor 0,9945 ± 0,001 |
| Faktor 4 vor einem Split 1:4, Stichtag an jeder Stelle eines 20er-Fensters | ein `SPLIT_NOT_ADJUSTED` am Splittag |
| durchgehend Faktor 1,08, 10 oder 0,01 | `PRICE_FACTOR` |
| durchgehend Faktor 100, Wertpapier in London, ohne und mit `gbxDividerEnabled` | `MINOR_UNIT`, dann `PRICES_MATCH` |
| um einen Handelstag verschoben; fremde Aktie | nur `SUSPECT_SERIES` |
| ein Tag Faktor 100 | `OUTLIER_DAYS` und `PRICES_MATCH` |
| beide Reihen konstant und gleich | `PRICES_MATCH`, `ρ` unbestimmt |
| 59 gemeinsame Tage und ein in GT aufgefüllter Tag | `COMPARISON_TOO_SHORT` |

### 6.2 Stufe 1, gegen `grafioschtrader_t`

- ein Token mit `READ` oder `WRITE` erhält für `check_generic_connector` `insufficient_scope`, auch mit einem Entwurf
  über den 64 KiB, die `McpScopeFilter` untersucht; der Testserver sieht keine Anfrage;
- `WRITE` legt weiterhin Alarme an; die Erneuerung einer Autorisierung mit `WRITE` ergibt wieder `WRITE`;
- ein schreibgeschützter Heimatmandant erhält `gt.mcp.tenant.read.only` vor jedem Abruf;
- ein Entwurf für `localhost` meldet `ADDRESS_REFUSED`;
- `activated` im JSON wird als unbekanntes Feld abgelehnt; `tools/list` zeigt Felder und Enum-Namen des Entwurfs;
- ein für den Mandanten unsichtbares Wertpapier ergibt `NOT_OWNED`, ein Währungspaar wird verglichen;
- `McpServerIntegrationTest` zählt 12 Werkzeuge mit `READ`, 4 mit `WRITE` und 1 mit `WRITE_EXTERNAL`.

### 6.3 Stufe 2

- ein gespeicherter Entwurf ist nach erneutem Laden inaktiv, gehört dem Benutzer, hat `gtNetSendAllowed = false` und
  fehlt nach `GenericFeedConnectorFactory.reload()` in `getRegisteredConnectors()`;
- eine vorhandene Kurz-ID, `finnhub` und eine Kurz-ID mit 24 Zeichen werden abgelehnt;
- zwei gleichzeitige Anlagen derselben Kurz-ID ergeben eine Definition und eine verständliche Ablehnung;
- das erreichte Bestandslimit ergibt `DOMAIN_ERROR`;
- `McpServerIntegrationTest` zählt 2 Werkzeuge mit `WRITE_EXTERNAL`.

### 6.4 Stufe 3

- beide REST-Endpunkte arbeiten mit `gt.use.mcp=false`; ein Demo-Konto wird abgewiesen;
- nach 99 Prüfungen, abwechselnd über MCP und REST, startet genau eine weitere, und das Speichern bleibt möglich;
- der Dialog verwirft das Ergebnis nach jeder Änderung.

### 6.5 Von Hand mit einem echten Assistenten

- ein Anbieter mit offener JSON-Schnittstelle führt von der Kursseite bis zum aktivierten Konnektor;
- ein Anbieter, der Anfragen von GT abweist, endet mit `NOT_USABLE` und `HTTP_ERROR`, und der Assistent erklärt, warum
  die Seite im Browser trotzdem funktioniert.

## 7. Entscheide

| Entscheid | Begründung |
|---|---|
| Prüfen und Speichern sind zwei Werkzeuge | Die Prüfung läuft beim Entwickeln oft, das Speichern einmal; der Client kann beide getrennt bestätigen lassen. |
| Eigene Stufe `WRITE_EXTERNAL` statt `WRITE` | Wer bisher Schreibrecht erteilte, stimmte Alarmen zu, nicht dem Abruf fremder Adressen. |
| Ausschnitt der Antwort auch ohne Feldzuordnung | Der Assistent sieht damit, was GT erhält, etwa eine Sperrseite statt der Kurse. Missbrauch begrenzen Scope, Prüfbudget, 2000 Zeichen und die Beschränkung auf öffentliche Adressen. |
| Weiterleitung auf einen anderen Host ist erlaubt | Der Betrieb folgt ihr ebenfalls; `finalHost` macht sie sichtbar. |
| Aktivieren bleibt beim Administrator | Ein aktiver Konnektor steht allen Benutzern der Installation zur Verfügung. |
| Kein Werkzeug zum Ändern | Nach der Prüfung bleiben selten Korrekturen; dafür genügt die Oberfläche. |
| Eigenes DTO statt der Entität | Nicht erlaubte Felder existieren im Vertrag gar nicht. |
| Vergleich auch mit Instrumenten, deren Kurse nicht über GTNet gehen | `gtNetSendAllowed` regelt den Austausch zwischen Installationen. Der Benutzer sieht das Instrument und seinen Kurs ohnehin, auch über andere MCP-Werkzeuge. |
| `gtNetSendAllowed = false` für Entwürfe | Die Nutzungsbedingungen sind beim Speichern noch nicht geklärt; vor der ersten Nutzung kann der Ersteller den Wert ändern. |
| Rangkorrelation statt gewöhnlicher Korrelation | Einzelne falsche Kurse und Splits verfälschen sie nicht (§3.6). |

## 8. Dokumentation

- `shared/content/intro/settings/aiassistant` im Benutzerhandbuch (DE, EN, FR; auch von Graflandlord verwendet): das neue
  Zugriffsrecht. Die drei Werkzeuge und ein Beispielauftrag gehören in den Teil von GT.
- `basedata/genericconnector/connectordefinition`: der Weg mit einem Assistenten, der Import, Bedeutung der Befunde und
  des Urteils, die Grenze der Kurz-ID.
- `backend/CLAUDE.md`, Abschnitt über den MCP-Server: Er nennt Alarme als einzige schreibende Werkzeuge und zwei Scopes.
  Mit Stufe 1 kommen `WRITE_EXTERNAL` und die Prüfung hinzu, mit Stufe 2 der inaktive Entwurf; `GTMcpConnectorTools`
  gehört in die Liste der registrierten Klassen.
