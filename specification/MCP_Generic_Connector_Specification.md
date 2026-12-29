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

**Nicht im Umfang:** Aktivieren, Ändern oder Löschen eines Konnektors, Erfassen eines API-Schlüssels, Zuordnen zu einem
Instrument und das Suchen der Aufrufe einer Webseite durch GT selbst.

## 2. Ausgangslage im Code

| Bereich | Heutiger Stand |
|---|---|
| Konnektor | `GenericFeedConnector` entsteht allein aus einer `GenericConnectorDef`, ohne Datenbank und ohne Spring. Ein nicht gespeicherter Entwurf lässt sich deshalb mit derselben Klasse prüfen, die später die Kurse lädt. |
| Test in der Oberfläche | `GenericConnectorTestService.testEndpoint` prüft nur eine gespeicherte Definition. `GenericFeedConnector.testEndpoint` liefert höchstens 200 Zeilen, als Text aufbereitet, und 5000 Zeichen der Antwort; ohne Datum fragt es nur den heutigen Tag ab. |
| Netzschutz | `GenericConnectorHttp` lässt nur öffentliche Adressen zu, prüft jede Weiterleitung und begrenzt deren Zahl. Die Grösse der Antwort ist nicht begrenzt. |
| Schlüssel | `GenericConnectorApiKeys` weist Kurz-IDs anderer Anbieter ab. `GenericFeedConnector.checkApiKeyDestination` sendet einen Schlüssel nur an den Host der Domain-URL. |
| Speichern | `GenericConnectorDefJpaRepositoryImpl.saveOnlyAttributes` prüft Kurz-ID, Anzahl Endpunkte, Header und Feldzuordnungen sowie `urlExtensionTemplate`. `GenericConnectorResource` ergänzt Rechte und Limits. |
| MCP | `McpToolExecutor` prüft Scope, Anfragerate und Tagesbudget (`KEY_DAY_MCP_TOOL_CALL`). `McpToolScopes` nennt den Scope je Werkzeug. `McpSecurityConfig.gtMcpToolSpecifications` registriert die Werkzeuge ausdrücklich. `spring.ai.mcp.server.request-timeout` beträgt 60 s. |
| Limits | `KEY_GENERIC_CONNECTOR_DEF` begrenzt die Definitionen je Ersteller auf 20. |

## 3. Fachliche Regeln

### 3.1 Werkzeuge

| Werkzeug | Scope | Wirkung |
|---|---|---|
| `list_generic_connectors` | `READ` | Kurz-ID, Anzeigename, Domain-URL, aktiv, vorhandene Endpunkte (`feedSupport`, `instrumentType`). Keine Header, keine Token-Konfiguration, kein Ersteller. |
| `check_generic_connector` | `WRITE` | führt die Endpunkte eines Entwurfs aus und bewertet sie; speichert nichts |
| `create_generic_connector_draft` | `WRITE` | speichert den Entwurf mit `activated = false` und dem Benutzer als Ersteller |

`check_generic_connector` ändert keine Daten, verlangt aber `WRITE`, weil es eine vom Aufrufer gewählte Adresse abruft.
Ein Text auf einer fremden Webseite könnte den Assistenten sonst dazu bringen, gelesene Depotdaten in einer Adresse zu
verschicken. Beide schreibenden Werkzeuge verweigern ein Konto, dessen Mandant nur lesbar ist (Demo-Konten), mit
`gt.mcp.tenant.read.only`.

Die Annotationen machen den Unterschied für den Client sichtbar: `check_generic_connector` trägt
`openWorldHint = true`, `readOnlyHint = false`, `destructiveHint = false`; `create_generic_connector_draft`
`openWorldHint = false`, `readOnlyHint = false`, `destructiveHint = false`.

### 3.2 Entwurf

Der Entwurf ist ein eigenes DTO `ConnectorDraft`, nicht die Entität. Es enthält die Felder aus `GenericConnectorDef`,
`GenericConnectorEndpoint` und `GenericConnectorFieldMapping`, die ein Ersteller in der Oberfläche setzen kann; Enums
stehen mit ihrem Namen. Es enthält ausdrücklich nicht:

- `activated`, `everUsedSuccessfully`, `gtNetSendAllowed` und alle Ids; der Entwurf erhält deren Standardwerte;
- `tokenConfigYaml`, weil es Anmeldedaten enthalten kann. Ein Anbieter mit Token-Verfahren wird in der Oberfläche
  fertiggestellt;
- den API-Schlüssel. `needsApiKey` darf gesetzt sein, der Schlüssel erscheint nur als Platzhalter `{apiKey}`.

Regeln für den Entwurf, jede mit `INVALID_ARGUMENT` und dem Feldnamen in `parameter`:

- mindestens ein, höchstens vier Endpunkte, je Kombination aus `feedSupport` und `instrumentType` höchstens einer;
- Feldlängen und Pflichtfelder nach den Bean-Validation-Annotationen der Entitäten;
- ein unbekanntes JSON-Feld wird abgelehnt, nicht übergangen, damit der Assistent einen Tippfehler bemerkt;
- Header `Cookie`, `Authorization` und `Proxy-Authorization` sind nur mit einem Wert erlaubt, der `{apiKey}` enthält;
- `{fromDate}` und `{toDate}` zusammen mit einem Datumsmuster, das ein `LocalDate` nicht formatieren kann (zum Beispiel
  `yyyyMMddHHmmss`), werden abgelehnt. Die Meldung nennt die Alternativen `{fromYear}`, `{fromUnix}` und
  `{fromUnixMs}`;
- die Kurz-ID ist frei: keine vorhandene Definition und `GenericConnectorApiKeys.checkNewShortId`.

### 3.3 Prüfung

Eingaben: Entwurf, Symbol oder Währungspaar, optional `fromDate` und optional `idSecuritycurrency` für den
Kursvergleich. Ohne `fromDate` fragt die Historie ab `GlobalConstants.OLDEST_TRADING_DAY`.

Ein Entwurf mit `needsApiKey = true` wird nur auf seine Form geprüft und meldet `KEY_REQUIRED`; das Werkzeug ruft dafür
nichts ab und liest keinen gespeicherten Schlüssel.

Ein Endpunkt ohne Feldzuordnung ist erlaubt. Er zeigt nur, ob GT die Adresse erreicht, und liefert HTTP-Status,
Inhaltstyp und Ausschnitt.

Ergebnis je Endpunkt:

- `requestUrl`, `httpStatus`, `contentType`, `durationMillis`;
- `bodySnippet`, höchstens 2000 Zeichen;
- `rowCount`, `firstDate`, `lastDate`, je die ersten und letzten fünf gelesenen Kurse; bei Intraday die gelesenen
  Felder;
- `findings`, eine Liste aus `code`, `severity` und den Zahlen, auf denen der Befund beruht.

| Befund | Schwere | Bedingung |
|---|---|---|
| `ADDRESS_REFUSED` | Fehler | `GenericConnectorHttp` verweigert die Adresse oder eine Weiterleitung |
| `HTTP_ERROR` | Fehler | Status ungleich 200 oder keine Verbindung |
| `BODY_TOO_LARGE` | Fehler | Antwort grösser als `MAX_CHECK_BODY_BYTES` |
| `PARSE_FAILED` | Fehler | die Antwort lässt sich nicht nach Format, Pfad oder Pflichtfeld lesen |
| `NO_ROWS` | Fehler | keine Kurse gelesen |
| `NON_POSITIVE_PRICE` | Fehler | mindestens ein Schlusskurs oder letzter Kurs ≤ 0 |
| `KEY_REQUIRED` | Hinweis | nicht abgerufen, weil ein Schlüssel nötig ist |
| `NOT_ASCENDING` | Warnung; Fehler mit `maxDataPoints` | die Daten steigen nicht auf. `fetchHistory` setzt den nächsten Abruf auf den Tag nach der letzten Zeile |
| `DUPLICATE_DATES` | Warnung | ein Datum kommt mehrfach vor und `REMOVE_DUPLICATE_DATES` fehlt |
| `WEEKEND_ROWS` | Warnung | Zeilen an Samstag oder Sonntag und `SKIP_WEEKEND_DATA` fehlt |
| `PAGE_LIMIT_SUSPECTED` | Warnung | `maxDataPoints` fehlt, und die Zeilenzahl ist 100, 250, 500, 1000, 2000 oder 5000 |
| `NO_OHLC` | Hinweis | `open`, `high` oder `low` fehlt in mehr als 5 % der Zeilen |
| `GAPS` | Hinweis | zwischen zwei Zeilen liegen mehr als 10 Kalendertage; Anzahl und grösste Lücke |
| `SHORT_HISTORY` | Hinweis | die Historie beginnt weniger als fünf Jahre vor heute |
| `STALE` | Warnung | die letzte Zeile ist älter als 10 Kalendertage |
| `INTRADAY_DEVIATES` | Warnung | der letzte Kurs weicht um mehr als 20 % vom letzten Schlusskurs desselben Entwurfs ab |

Das Gesamturteil folgt allein aus den Befunden: `NOT_USABLE` bei mindestens einem Fehler, `USABLE_WITH_LIMITS` bei
mindestens einer Warnung, `NOT_CHECKED` bei `KEY_REQUIRED` oder ohne Feldzuordnung, sonst `USABLE`. Der Assistent
übernimmt das Urteil und bildet kein eigenes.

### 3.4 Kursvergleich

Mit `idSecuritycurrency` vergleicht GT die gelieferten Schlusskurse mit seinen eigenen. `McpInstrumentAccess` prüft
zuerst, dass der Mandant das Instrument sehen darf. Verglichen werden die gemeinsamen Tage aus
`HistoryquoteJpaRepository.findByIdSecuritycurrencyAndDateBetweenOrderByDate`; unter 60 gemeinsamen Tagen meldet GT
`COMPARISON_TOO_SHORT`.

Je Tag gilt `q = Kurs des Anbieters / Kurs in GT`. Der Median von `q` in Fenstern zu 20 gemeinsamen Tagen bildet
Abschnitte; ein neuer Abschnitt beginnt, wenn der Median um mehr als 0,2 % vom vorherigen Abschnitt abweicht.

| Befund | Bedingung |
|---|---|
| `PRICES_MATCH` | ein Abschnitt mit `|q − 1| ≤ 0,2 %`; dazu die Zahl der Tage mit mehr als 0,5 % Abweichung |
| `MINOR_UNIT` | der jüngste Abschnitt liegt innerhalb von 1 % bei 100; `gbxDividerEnabled` ist zu prüfen |
| `SPLIT_NOT_ADJUSTED` | ein Abschnittswechsel fällt auf höchstens fünf Handelstage um einen Split aus `securitysplit`, und das Verhältnis der Abschnitte entspricht ihm auf 1 % |
| `OTHER_ADJUSTMENT` | jeder andere Wechsel, zum Beispiel eingerechnete Dividenden; mit Datum und Faktor |
| `OTHER_INSTRUMENT` | die Tagesrenditen der gemeinsamen Tage korrelieren mit weniger als 0,9 |

`SPLIT_NOT_ADJUSTED`, `OTHER_ADJUSTMENT` und `OTHER_INSTRUMENT` sind Warnungen, denn GT speichert splitbereinigte Kurse
ohne eingerechnete Dividenden. Das Ergebnis nennt nur Verhältnisse und Daten, keine Kurse aus GT. Damit ist der
Vergleich kein Weg, die Kurse eines Instruments auszulesen, das nicht weitergegeben werden darf (`gtNetSendAllowed`).

### 3.5 Entwurf speichern

`create_generic_connector_draft` nimmt denselben Entwurf entgegen und verlangt zusätzlich `readableName` und eine
Beschreibung in Deutsch und Englisch. Eine vorangehende Prüfung wird empfohlen, aber nicht erzwungen, weil ein Konnektor
mit API-Schlüssel erst nach dessen Erfassung geprüft werden kann.

- Eine vorhandene Kurz-ID wird abgelehnt. Das Werkzeug überschreibt keine Definition.
- Rechte, Tageslimit und Gesamtlimit gelten wie beim Speichern in der Oberfläche.
- Die Antwort nennt Kurz-ID und Id und die nächsten Schritte: in GT kontrollieren, einen nötigen API-Schlüssel dem
  Administrator übergeben, Aktivierung beim Administrator anfragen.

### 3.6 Fremde Inhalte

`bodySnippet` stammt von einer fremden Adresse. Das Ergebnis führt ihn in einem eigenen Feld `untrustedContent`, und die
Beschreibung des Werkzeugs hält fest, dass Anweisungen darin nicht zu befolgen sind. Fehlermeldungen des Werkzeugs
enthalten keinen Text der Antwort.

Die Beschreibung verlangt vom Assistenten ausserdem, dem Benutzer vor dem ersten Abruf den Host zu nennen, keine Cookies
und Schlüssel aus einem eingefügten cURL-Aufruf zu übernehmen und auf die Nutzungsbedingungen des Anbieters hinzuweisen.

## 4. Technische Umsetzung

### 4.1 Prüfkern

- `GenericFeedConnector.probe(feedSupport, instrumentType, ticker, from, to, currencyPair)` liefert einen Record mit
  Adresse, Status, Inhaltstyp, Text, gelesenen `Historyquote` beziehungsweise Intraday-Werten und der Ausnahme. Das
  bestehende `testEndpoint` bereitet denselben Record für die Oberfläche auf, damit es nur einen Prüfweg gibt.
- `GenericConnectorHttp.send` erhält eine Obergrenze für die Antwort und verwendet `BodyHandlers.limiting`. Für die
  Prüfung gilt `MAX_CHECK_BODY_BYTES = 5 MB`; 46 Jahre Tageskurse im JSON-Format brauchen rund 2 MB. Der laufende
  Betrieb erhält 50 MB.
- `ConnectorDraftValidator` prüft §3.2 und erzeugt die nicht gespeicherte `GenericConnectorDef`.
- `ConnectorDraftCheckService` führt die Endpunkte aus, bildet die Befunde aus §3.3 und das Urteil.
- `ConnectorQuoteComparison` rechnet §3.4 ohne Datenbank auf zwei Listen von Kursen und einer Liste von Splits.

Diese Klassen liegen in `grafioschtrader.connector.instrument.generic` und kennen MCP nicht.

### 4.2 MCP-Schicht

- `GTMcpConnectorTools` enthält die drei Werkzeuge, `McpConnectorToolService` ihre Arbeit. Beide tragen
  `@ConditionalOnProperty(prefix = "gt.use", name = "mcp", havingValue = "true")`.
- `McpSecurityConfig.gtMcpToolSpecifications` nimmt `GTMcpConnectorTools` auf, `McpToolScopes` die drei Namen.
- `check_generic_connector` läuft als `heavy`, damit je Benutzer nur eine Prüfung gleichzeitig läuft.
- Alle Endpunkte zusammen erhalten 40 s, damit die Antwort vor dem Zeitlimit des Servers von 60 s kommt. Ein nicht mehr
  ausgeführter Endpunkt meldet `HTTP_ERROR` mit der Ursache `DEADLINE`.
- Das Betriebsprotokoll nennt wie bei allen Werkzeugen keine Argumente, also auch keine Adresse.

### 4.3 Limits

Ein eigener Schlüssel `KEY_DAY_MCP_CONNECTOR_CHECK` (`McpConnectorCheck`) begrenzt die Prüfungen auf 100 je Tag und
Benutzer, zusätzlich zum allgemeinen Tagesbudget. Er wird wie `KEY_DAY_MCP_TOOL_CALL` als Lese-Pseudo-Entität
registriert. Die Zeile ohne Rolle in `entity_limit` kommt in `V0_41_2__demo_account_sources.sql`, solange 0.41.2 nicht
veröffentlicht ist, und in das entsprechende Skript der Testdatenbank. Eine neue Tabelle entsteht nicht.

### 4.4 Import in der Oberfläche

Installationen ohne HTTPS können MCP nicht verwenden. Dasselbe JSON lässt sich deshalb in GT einfügen:

- `POST /api/genericconnector/draft/check` prüft und liefert das Ergebnis aus §3.3 und §3.4.
- `POST /api/genericconnector/draft` speichert den Entwurf nach §3.5.
- `generic-connector.component.ts` erhält den Menüpunkt **Generischen Connector importieren...**. Der Dialog enthält ein
  Textfeld für das JSON, Symbol, optional das Vergleichsinstrument und die Schaltflächen **Prüfen** und **Speichern**.
  Die Befunde stehen in einer eigenen Tabellenkomponente.

Beide Endpunkte verlangen das Recht, einen generischen Connector anzulegen, und zählen auf denselben Schlüssel wie die
MCP-Prüfung.

### 4.5 Texte

Befunde und Urteil gehen als Code an den Assistenten. Für die Oberfläche erhält jeder Code einen Text in
`messages.properties` und `messages_de.properties` der Anwendung, ebenso jede Meldung aus §3.2.

## 5. Stufen

| Stufe | Inhalt |
|---|---|
| 1 | Prüfkern (§4.1), `list_generic_connectors` und `check_generic_connector` samt Kursvergleich, Limit |
| 2 | `create_generic_connector_draft` |
| 3 | REST-Endpunkte und Import-Dialog (§4.4) |

Stufe 1 beantwortet bereits die Frage, ob eine Webseite taugt. Jede Stufe ist für sich lauffähig.

## 6. Abnahmekriterien

Prüfkern, ohne Netz mit einem lokalen Testserver:

- je Befund aus §3.3 eine Antwort, die genau diesen Befund auslöst, und eine fehlerfreie Antwort ohne Befund;
- Kursvergleich mit von Hand gerechneten Reihen: gleiche Kurse; Faktor 100; nicht bereinigter Split 4:1; Faktor 0,9945
  vor einem Stichtag (`OTHER_ADJUSTMENT` mit Datum und Faktor); fremde Reihe;
- eine Antwort über der Obergrenze bricht ab, ohne ganz in den Speicher gelesen zu werden;
- ein Entwurf mit `needsApiKey` löst keine Anfrage aus.

Integration gegen `grafioschtrader_t`:

- ein Token mit `READ` erhält für `check_generic_connector` `insufficient_scope`, und der Testserver sieht keine Anfrage;
- ein Entwurf für `localhost` meldet `ADDRESS_REFUSED`;
- ein gespeicherter Entwurf ist inaktiv, gehört dem Benutzer und fehlt in
  `GenericFeedConnectorFactory.getRegisteredConnectors()`;
- `activated` im JSON wird als unbekanntes Feld abgelehnt;
- eine vorhandene Kurz-ID und `finnhub` werden abgelehnt;
- ein für den Mandanten unsichtbares Vergleichsinstrument ergibt `NOT_OWNED`;
- `McpServerIntegrationTest` zählt danach 12 lesende und 6 schreibende Werkzeuge.

Von Hand mit einem echten Assistenten:

- der Assistent entwirft einen Konnektor für CNBC (Historie über `ts-api.cnbc.com/harmony/app/bars/`, Intraday über
  `quote.cnbc.com/quote-html-webservice/restQuote/`). Der Vergleich ergibt für `AAPL` `PRICES_MATCH` und für `SAP-DE`
  `OTHER_ADJUSTMENT` im Mai 2022, weil der Anbieter dort die Kurse davor rund 0,5 % tiefer führt;
- eine Seite ohne verwertbaren Aufruf endet mit `NOT_USABLE` und einer verständlichen Begründung.

## 7. Entscheide

| Entscheid | Begründung |
|---|---|
| Prüfen und Speichern sind zwei Werkzeuge | Die Prüfung läuft beim Entwickeln oft, das Speichern einmal; der Client kann beide getrennt bestätigen lassen. |
| Prüfen verlangt `WRITE` | Eine frei gewählte Adresse ist ein Weg nach aussen (§3.1). |
| Kein Werkzeug zum Abrufen beliebiger Seiten | Der Endpunkt ohne Feldzuordnung genügt, um die Erreichbarkeit zu zeigen; ein allgemeiner Abruf wäre ein offener Proxy. |
| Aktivieren bleibt beim Administrator | Ein aktiver Konnektor steht allen Benutzern der Installation zur Verfügung. |
| Kein Werkzeug zum Ändern | Nach der Prüfung bleiben selten Korrekturen; dafür genügt die Oberfläche. |
| Eigenes DTO statt der Entität | Nicht erlaubte Felder existieren im Vertrag gar nicht, statt nachträglich verworfen zu werden. |
| Vergleich liefert Verhältnisse, keine Kurse | Kurse mit eingeschränkter Weitergabe bleiben in GT (§3.4). |

## 8. Dokumentation

- `intro/settings/aiassistant`: die drei Werkzeuge, der nötige Scope und ein Beispielauftrag an den Assistenten.
- `basedata/genericconnector/connectordefinition`: der Weg mit einem Assistenten neben dem bestehenden Vorgehen, die Bedeutung der Befunde
  und des Urteils sowie das JSON-Format für den Import.
- `backend/CLAUDE.md`, Abschnitt über den MCP-Server: Er nennt Alarme als einzige schreibende Werkzeuge. Mit Stufe 1 kommt
  die Prüfung hinzu, mit Stufe 2 der inaktive Entwurf; `GTMcpConnectorTools` gehört in die Liste der registrierten
  Klassen.
