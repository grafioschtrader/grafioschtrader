# MCP-Server: Kursalarme von KI-Assistenten anlegen

**Code baseline:** backend 0.40.7, highest Flyway script `V0_40_7__allocation_ranges.sql`.

**Ziel:** Ein Benutzer diktiert in einem KI-Assistenten mit Grafioschtrader-Connector, zum Beispiel in der
Claude-App auf dem iPhone: „Schicke mir eine Nachricht, wenn Nvidia unter 120 USD gefallen ist.“ Der Assistent
sucht das Wertpapier mit `find_instrument` und legt über ein neues MCP-Werkzeug einen eigenständigen Kursalarm an.
Ausgelöst und zugestellt wird er von der bestehenden Alarmauswertung und Alarmzustellung, also als interne
Nachricht, Mail oder Push, je nach Weiterleitungseinstellung des Benutzers.

Dafür braucht es drei Dinge: die Berechtigung `WRITE` für persönliche Token und OAuth, eine Scope-Prüfung im MCP-Server
und die Werkzeuge `create_price_alert`, `list_price_alerts` und `delete_price_alert`. Eine Datenbankmigration ist
nicht nötig: `user_access_token.scope` und `oauth_authorization.scope` speichern `AccessTokenScope` schon als Byte, und
`AccessTokenScope.WRITE` (Wert 2) existiert.

Buchungen über MCP sind nicht Teil dieser Spezifikation.

## 1. Grundlagen

### 1.1 Alarm ohne Freigabe

Ein Alarm ändert keine Finanzdaten. Er erzeugt höchstens Nachrichten an den Benutzer selbst, und die Anzahl begrenzen
die bestehenden Grenzen (§4.4). Ein Werkzeug mit `WRITE` legt den Alarm deshalb direkt an. Eine Freigabe in der
GT-Oberfläche würde den Zweck verhindern, denn der Benutzer legt den Alarm unterwegs an. Die Sicherung liegt in der
Zustimmung zu `WRITE` bei der Ausstellung des Tokens (§2) und darin, dass jeder angelegte Alarm in der Übersicht der
eigenständigen Alarme (`AlgoStandaloneAlertComponent`) sichtbar und löschbar ist.

### 1.2 Was der Alarm bedeutet

Das Werkzeug legt genau das an, was die Oberfläche anlegt: einen eigenständigen Knoten `AlgoSecurity` ohne Elternteil
mit einer Strategie `AlgoStrategy` vom Typ `AS_OBSERVED_SECURITY_ABSOLUTE_PRICE`. Die Schwellen `lowerValue` und
`upperValue` stehen wie beim Formular in `algoRuleStrategyParamMap`, `strategyConfig` bleibt null
(`AlertConfigAdapter`).

`AlgoAlarmEvaluationService.evaluateAbsolutePrice` vergleicht `Security.sLast` in der Währung des Wertpapiers mit den
Schwellen und meldet nur das **Überschreiten** einer Schwelle (`AlgoAlertStateService.observe`):

- Die erste Beobachtung legt nur die Ausgangslage fest (`BASELINE_ESTABLISHED`) und meldet nichts. Liegt der Kurs beim
  Anlegen schon unter der unteren Schwelle, kommt die erste Meldung erst, wenn er darüber steigt und wieder darunter
  fällt.
- Der Alarm bleibt nach einer Meldung aktiv und meldet jedes weitere Überschreiten. Weitere Meldungen am selben Tag
  kann die Tagesdeduplikation der Alarmzustellung unterdrücken.
- Ausgewertet wird nach jedem Intraday-Kursabruf und nach Zeitplan, jeweils mit den Prüfungen auf Börsenzeit und
  Aktualität des Kurses. Ein Wertpapier ohne Intraday-Connector (`Securitycurrency.idConnectorIntra` null) bekommt
  keinen frischen Kurs während des Tages.

Das Werkzeug ändert an dieser Bedeutung nichts. Es meldet dem Assistenten die Fälle, die der Benutzer kennen muss
(§4.1, Felder `alreadyBeyond` und `intradayPrices`), und die Werkzeugbeschreibung weist das Modell an, sie
weiterzugeben.

### 1.3 Mandant

Wie jeder MCP-Zugriff wirkt das Werkzeug nur im Heimatmandanten (`McpCaller.idTenant`). Der Benutzer im
Sicherheitskontext ist der des Tokens, und `User.getActualIdTenant()` ist dort gleich `getIdTenant()`. Deshalb lässt
`AlgoHierarchyWriteGuard.isSimulationContext()` jede MCP-Anfrage als Nicht-Simulation durch. Demo-Konten erhalten
weder ein persönliches Token noch eine OAuth-Autorisierung (`OAuthAuthorizeResource.consent`, `OAuthTokenService`), sie
erreichen die Werkzeuge also nicht.

## 2. Berechtigung `WRITE`

### 2.1 Bedeutung

`AccessTokenScope.WRITE` heisst: lesende und schreibende Werkzeuge. Jedes schreibende Werkzeug legt selbst fest, was
es schreiben darf. Die Javadoc von `AccessTokenScope.WRITE` und die Klassenbeschreibung von `OAuthScopes` werden
entsprechend neu formuliert, denn sie sprechen heute von Vorschlägen, die freigegeben werden müssen.

### 2.2 Persönliche Token

- `UserAccessTokenJpaRepositoryImpl.validateToken` lässt `WRITE` zu, ausser wenn `User.isHomeTenantReadOnly()` gilt.
  In diesem Fall bleibt die bestehende Meldung `g.access.token.scope.not.allowed`.
- Ein Token mit `WRITE` lebt höchstens `UserAccessToken.MAX_WRITE_EXPIRES_IN_DAYS = 90` Tage, ein Token mit `READ`
  weiterhin höchstens `UserAccessToken.MAX_EXPIRES_IN_DAYS` (365). Eine Überschreitung meldet
  `g.access.token.expires.range` mit der Grenze des gewählten Scopes als Argument.
- `UserAccessTokenCreateRequest.scope` wird im Dialog wählbar (`READ`/`WRITE`, Vorgabe `READ`).
  `UserAccessTokenCreateDialogComponent` sendet den gewählten Wert statt des festen `'READ'` und begrenzt
  `expiresInDays` je nach Scope auf 365 oder 90. Bei `WRITE` erklärt ein Hinweis, dass ein Client mit diesem Token
  Kursalarme anlegen und löschen kann. Neuer Bibliotheksschlüssel (EN/DE/FR): `ACCESS_TOKEN_WRITE_HINT`.
- Die Tabelle `UserAccessTokenTableComponent` zeigt den Scope schon übersetzt an (`READ`/`WRITE`). Dort ist nichts zu
  ändern.

### 2.3 OAuth

- `OAuthScopes.toScope` gewährt `WRITE`, wenn die Anfrage `mcp.write` enthält. `mcp.write` schliesst `mcp.read` ein.
  Unbekannte Scopes führen weiterhin zu `invalid_scope`.
- `OAuthMetadataController` nennt in beiden Dokumenten `scopes_supported: ["mcp.read", "mcp.write"]`.
  `McpOAuthEndpoints.getWwwAuthenticate` nennt `scope="mcp.read mcp.write"`. Ein Client nimmt den Scope aus dieser
  Kopfzeile oder aus `scopes_supported` und fordert damit beide an.
- Die Consent-Seite (`McpOAuthAuthorizeComponent`) nennt die angefragte Berechtigung. Bei einer Anfrage mit
  `mcp.write` zeigt sie das Kontrollkästchen „Kursalarme anlegen und löschen erlauben“. Es ist **nicht vorausgewählt**.
  Neue Anwendungsschlüssel (EN/DE): `MCP_CONSENT_SCOPE_READ`, `MCP_CONSENT_ALLOW_WRITE`.
- `OAuthAuthorizeResource.ConsentRequest` erhält das Feld `boolean allowWrite`. Der Server gewährt `WRITE` nur, wenn
  `PendingRequest.scope()` `WRITE` ist, `allowWrite` gesetzt ist und `User.isHomeTenantReadOnly()` nicht gilt. Sonst
  gewährt er `READ`. Der gewährte Scope geht in `CodeGrant.scope` und von dort in `oauth_authorization.scope`. Die
  Antwort an den Client (`scope` im Token-Response, `OAuthScopes.toOAuthScope`) nennt den gewährten, nicht den
  angefragten Scope.
- Ein Refresh erweitert den Scope einer Familie nie. Eine bestehende Familie mit `READ` bleibt beim Lesen. Wer
  schreiben will, trennt den Connector und verbindet ihn neu.

### 2.4 Scope-Prüfung

Die Prüfung liegt an zwei Stellen.

1. **Filter `McpScopeFilter`** in der Kette von `McpSecurityConfig.mcpFilterChain`, nach
   `AccessTokenAuthenticationFilter`. Er puffert den Body einer POST-Anfrage bis 64 KiB in einem eigenen
   Request-Wrapper, der den Body für den Transport erneut lesbar macht. Er liest `method` und `params.name`. Ist
   `method` `tools/call`, verlangt das Werkzeug nach `McpToolScopes.required(name)` `WRITE` und hat der
   `AccessTokenPrincipal` nur `READ`, antwortet er mit HTTP 403 und
   `WWW-Authenticate: Bearer error="insufficient_scope", scope="mcp.read mcp.write", resource_metadata="…"`. Damit kann
   ein Client, der die Step-up-Autorisierung von MCP kennt, die Berechtigung nachfordern. Einen Body, der kein
   JSON-Objekt ist oder die 64 KiB überschreitet, reicht der Filter unverändert weiter.
2. **`McpToolExecutor.execute`** erhält den Parameter `AccessTokenScope requiredScope`. Ist der Scope des
   `McpCaller` kleiner, endet der Aufruf mit dem neuen Code `McpErrorCode.INSUFFICIENT_SCOPE` und der Meldung
   `gt.mcp.insufficient.scope`, bevor eine Grenze verbraucht wird. Diese Stelle ist die Garantie. Der Filter ist nur
   die Protokollantwort für Clients, die eine Step-up-Autorisierung beherrschen.

`McpToolScopes` steht neben `McpSecurityConfig` und ordnet jedem Werkzeugnamen den Scope zu: `create_price_alert` und
`delete_price_alert` verlangen `WRITE`, alle anderen `READ`. Ein Werkzeugname, der nicht in der Zuordnung steht,
verlangt `WRITE`. `tools/list` zeigt allen Token alle Werkzeuge. Die Beschreibung jedes schreibenden Werkzeugs beginnt
mit „Requires write permission.“

Die Meldung `gt.mcp.insufficient.scope` (EN/DE) sagt dem Benutzer, dass das Token oder der Connector nur lesen darf,
und dass er für Kursalarme ein Token mit Schreibrecht erstellen oder den Connector trennen und mit Schreibrecht neu
verbinden muss.

## 3. Registrierung

Die Alarmwerkzeuge stehen in einer eigenen Bean `GTMcpAlertTools` (Paket `grafioschtrader.mcp`). Die Arbeit macht
`McpAlertToolService`. `McpSecurityConfig.gtMcpToolSpecifications` registriert beide Beans:
`new SyncStatelessMcpToolProvider(List.of(gtMcpReadTools, gtMcpAlertTools))`. Die Werkzeuge von `GTMcpReadTools`
rufen `execute` mit `AccessTokenScope.READ` auf.

## 4. Werkzeuge

### 4.1 `create_price_alert`

| Parameter | Pflicht | Bedeutung |
|---|---|---|
| `idSecuritycurrency` | ja | Id aus `find_instrument` (Art `security`) |
| `currency` | ja | ISO-Code der Währung, in der der Benutzer die Schwelle genannt hat |
| `lowerValue` | eines von beiden | Meldung, wenn der Kurs unter diesen Wert fällt |
| `upperValue` | eines von beiden | Meldung, wenn der Kurs über diesen Wert steigt |

Ablauf in `McpAlertToolService.createPriceAlert`, eine Transaktion:

1. `McpInstrumentAccess.requireVisibleSecurity(caller, idSecuritycurrency, "idSecuritycurrency")`. Eine Id eines
   Währungspaars endet mit `INVALID_ARGUMENT` (Meldung `algo.alert.currencypair.not.supported`).
2. `currency` muss gleich `Security.currency` sein. Sonst endet der Aufruf mit `INVALID_ARGUMENT` und der Meldung
   `gt.mcp.alert.currency.mismatch`, mit dem Extrafeld `securityCurrency`. Es gibt keine Umrechnung: Eine Schwelle in
   USD gehört auf das Listing in USD, und `find_instrument` liefert jedes Listing mit seiner Währung.
3. `Security.activeToDate` vor `caller.today()` endet mit `DOMAIN_ERROR` und der Meldung
   `gt.mcp.alert.security.inactive`.
4. Kein Wert, ein Wert ≤ 0 oder `lowerValue ≥ upperValue` endet mit `INVALID_ARGUMENT`, bevor etwas gespeichert wird.
   Es gelten dieselben Regeln wie bei `AbsoluteValuePriceAlert` (`@AtLeastOneNotNull`, `@Min(0)`, `@NumberRange`).
5. Tageslimit wie beim REST-Pfad: `DailyLimitService.check(user, "AlgoStrategy", 1)`.
6. Knoten: `AlgoSecurityJpaRepository.getAlgoSecurityStrategyImplTypeByIdSecuritycurrency(idSecuritycurrency)`. Diese
   Methode findet den eigenständigen Knoten oder legt ihn an, mit `AlgoHierarchyWriteGuard`, der Lebenszeitgrenze
   `KEY_ALGO_SECURITY` und dem Lebenszyklus der Alarmbereiche.
7. Gleicher Alarm: Hat der Knoten schon eine Strategie `AS_OBSERVED_SECURITY_ABSOLUTE_PRICE` mit denselben Werten für
   `lowerValue` und `upperValue` (beide null oder gleich), gibt das Werkzeug diese zurück, mit `created: false`. Ist
   diese Strategie mit `alertEnabled = false` gespeichert, bleibt sie so, und das Ergebnis nennt `alertEnabled: false`.
   So erzeugt ein wiederholter Aufruf des Modells keinen zweiten Alarm.
8. Sonst eine neue `AlgoStrategy` mit `idAlgoAssetclassSecurity` des Knotens, `idTenant = caller.idTenant()`,
   `algoStrategyImplementations = AS_OBSERVED_SECURITY_ABSOLUTE_PRICE` und den gesetzten Schwellen in
   `algoRuleStrategyParamMap`. Gespeichert wird über `AlgoStrategyJpaRepositoryImpl.saveOnlyAttributes(strategy, null,
   Set.of(PropertyAlwaysUpdatable.class, PropertyOnlyCreation.class))`. Damit gelten `KEY_ALGO_STRATEGY`,
   `validatePlacement` und die Prüfung der Konfiguration über `AlertConfigAdapter` wie in der Oberfläche.
9. `DailyLimitService.log(idUser, "AlgoStrategy", OperationType.ADD, 1)`, und für einen neu angelegten Knoten ebenso
   mit `"AlgoSecurity"`.

Ergebnis (`McpToolResults.PriceAlert`):

| Feld | Inhalt |
|---|---|
| `idAlgoStrategy` | Id des Alarms, für `delete_price_alert` |
| `created` | false, wenn ein gleicher Alarm schon bestand |
| `alertEnabled` | ob der Alarm Meldungen erzeugt |
| `security` | `idSecuritycurrency`, `name`, `isin`, `tickerSymbol`, `currency`, `stockexchangeMic`, wie `McpToolResults.InstrumentItem` |
| `lowerValue`, `upperValue` | die Schwellen, null wenn nicht gesetzt |
| `lastPrice`, `lastPriceTime` | `Security.sLast` und `sTimestamp`, null ohne Kurs |
| `alreadyBeyond` | `lastPrice < lowerValue` oder `lastPrice > upperValue` |
| `intradayPrices` | `idConnectorIntra` ist gesetzt |
| `notification` | `channels` (`MessageTargetType` der Einstellung für `USER_ALGO_ALARM_TRIGGERED`, sonst der Vorgabewert), `push` (`MailSendForwardDefaultBase.effectivePush`), `pushDevices` (`WebPushSubscriptionJpaRepository.countByIdUser`) |

`notification` nimmt dieselben Werte, die `AlgoAlarmDeliveryService` bei der Zustellung liest. Es ist eine Methode von
`AlgoAlarmDeliveryService`, nicht eine zweite Kopie der Regel.

Beschreibung für das Modell (Englisch, Teil des Vertrags):

```text
Requires write permission. Creates a standalone price alert on a security: the user is notified when the last price
crosses lowerValue downwards or upperValue upwards. Resolve the security with find_instrument first and pick the
listing whose currency is the currency the user named; pass that currency code. Thresholds are prices in the
security's currency, no conversion takes place. The alert fires on a crossing only: if alreadyBeyond is true the
price is already past the bound and no message follows until it crosses again - tell the user. If intradayPrices is
false, prices are only updated once a day - tell the user. Report the notification channels from notification. An
identical existing alert is returned with created false instead of creating a duplicate. The alert stays active after
it fired and can be removed with delete_price_alert.
```

Annotationen: `readOnlyHint = false`, `destructiveHint = false`, `idempotentHint = true`, `openWorldHint = false`.

### 4.2 `list_price_alerts`

Kein Pflichtparameter. Optional `idSecuritycurrency` zum Einschränken. Liefert die Strategien
`AS_OBSERVED_SECURITY_ABSOLUTE_PRICE` der eigenständigen Knoten des Heimatmandanten
(`AlgoSecurityJpaRepository.findByIdTenantAndIdAlgoSecurityParentIsNull`), je Alarm dieselben Felder wie §4.1 ohne
`created` und `notification`, sortiert nach Wertpapiername. Alarme anderer Typen und Alarme in Strategiehierarchien
erscheinen nicht. Die Liste umfasst höchstens die Lebenszeitgrenze `KEY_ALGO_STRATEGY` und braucht deshalb kein
Paging. Scope `READ`.

### 4.3 `delete_price_alert`

Parameter `idAlgoStrategy`. Das Werkzeug löscht nur eine Strategie, die alle drei Bedingungen erfüllt:

- sie gehört dem Heimatmandanten;
- ihr Typ ist `AS_OBSERVED_SECURITY_ABSOLUTE_PRICE`;
- ihr Knoten ist ein `AlgoSecurity` mit `idAlgoSecurityParent` null, also kein Teil einer Strategiehierarchie.

Jeder andere Fall endet mit `NOT_OWNED`, ohne zu verraten, was die Id ist. Gelöscht wird über
`AlgoStrategyJpaRepositoryImpl.delEntityWithTenant`, danach folgt `DailyLimitService.log(…, OperationType.DELETE, 1)`.
Der Knoten bleibt wie beim Löschen in der Oberfläche bestehen. Ergebnis: `{ "deleted": true, "idAlgoStrategy": … }`.
Annotationen: `readOnlyHint = false`, `destructiveHint = true`, `idempotentHint = false`. Scope `WRITE`.

### 4.4 Grenzen

Ein Aufruf passiert diese Grenzen in dieser Reihenfolge:

1. die Grenzen jedes MCP-Werkzeugs: Request-Bucket und Tagesbudget `KEY_DAY_MCP_TOOL_CALL` über
   `McpToolCallLimitService`;
2. das Tageslimit der Änderungen pro Entität (`DailyLimitService`), gleich wie beim REST-Pfad;
3. die Lebenszeitgrenzen `KEY_ALGO_SECURITY` und `KEY_ALGO_STRATEGY` in den Repository-Implementierungen.

Es gibt keinen neuen Grenzschlüssel.

## 5. Oberfläche

- Token-Dialog und Consent-Seite wie in §2.2 und §2.3 beschrieben.
- Die Übersicht der eigenständigen Alarme zeigt Alarme, die über MCP angelegt wurden, wie jeden anderen Alarm. Dort
  ist nichts zu ändern.

## 6. Texte

| Schlüssel | Bündel | Sprachen |
|---|---|---|
| `gt.mcp.insufficient.scope` | `grafioschtrader-common/.../message/messages*.properties` | EN, DE |
| `gt.mcp.alert.currency.mismatch` (Argumente: genannte Währung, Währung des Wertpapiers) | dto. | EN, DE |
| `gt.mcp.alert.security.inactive` (Argument: Name) | dto. | EN, DE |
| `MCP_CONSENT_SCOPE_READ`, `MCP_CONSENT_ALLOW_WRITE` | dto. | EN, DE |
| `ACCESS_TOKEN_WRITE_HINT` | `grafiosch-base/.../i18n/messages*.properties` | EN, DE, FR |

## 7. Tests

Backend-Integrationstests gegen `grafioschtrader_t`, ohne Mocks. Jede Klasse legt ihren eigenen Benutzer an und
räumt ihn am Anfang und am Ende ab, nach dem Muster von `DemoAccountOAuthTest`. Sie hängen also nicht von einer
Suite-Reihenfolge ab.

**`McpPriceAlertToolTest`** (`grafioschtrader-server`, Paket `grafioschtrader.mcp`), HTTP gegen `/api/mcp` mit einem
persönlichen Token, MCP über `McpTestSwitch` geöffnet:

| Fall | Erwartung |
|---|---|
| `create_price_alert` mit `lowerValue` 120 und der Währung des Wertpapiers, `WRITE`-Token | eine Zeile in `algo_security` ohne Elternteil, eine in `algo_strategy` mit Typ `AS_OBSERVED_SECURITY_ABSOLUTE_PRICE`; `AlertConfigAdapter.read` liefert `lowerValue = 120`, `upperValue = null`; `created: true` |
| derselbe Aufruf noch einmal | `created: false`, dieselbe `idAlgoStrategy`, weiterhin genau eine Strategie |
| andere Währung als das Wertpapier | `INVALID_ARGUMENT`, `securityCurrency` gesetzt, keine neue Zeile |
| `lowerValue` 130, `upperValue` 120 | `INVALID_ARGUMENT`, keine neue Zeile |
| private Wertpapier-Id eines anderen Mandanten | `NOT_OWNED`, keine neue Zeile, `user.security_breach_count` unverändert |
| Id eines Währungspaars | `INVALID_ARGUMENT` |
| `READ`-Token ruft `create_price_alert` | HTTP 403, `WWW-Authenticate` enthält `error="insufficient_scope"` und `mcp.write` |
| `READ`-Token ruft `list_price_alerts` | Liste mit dem angelegten Alarm |
| `delete_price_alert` mit der Id einer Strategie in einer `AlgoTop`-Hierarchie desselben Mandanten | `NOT_OWNED`, die Strategie besteht weiter |
| `delete_price_alert` mit der eigenen Id | die Strategie ist weg, der Knoten besteht weiter |
| `alreadyBeyond` | bei `sLast` unter `lowerValue` true, darüber false |

Der Fall mit 403 prüft den Filter. Ein zweiter Fall ruft `McpToolExecutor.execute` mit einem `READ`-Caller direkt auf
und erwartet `INSUFFICIENT_SCOPE`. So ist auch die Garantie hinter dem Filter abgedeckt.

**Token und OAuth** (Erweiterung von `UserAccessTokenResourceTest` in der Bibliothekssuite und von `OAuthBoundariesTest`):

- `WRITE` mit 91 Tagen wird abgewiesen, mit 90 Tagen angenommen;
- `WRITE` für einen Benutzer mit Heimatmandant nur zum Lesen wird abgewiesen;
- Consent mit `mcp.write` und `allowWrite = false` ergibt eine Familie mit `READ` und `scope: mcp.read` im
  Token-Response;
- mit `allowWrite = true` ergibt er `WRITE`;
- ein Refresh einer Familie mit `READ` ergibt nie `WRITE`;
- beide Metadaten-Dokumente nennen `mcp.read` und `mcp.write`.

Die Auswertung (Ausgangslage, Überschreiten nach unten) ist schon durch `AlgoAlertConditionsTest` abgedeckt und
braucht keinen neuen Test.

## 8. Abnahme

Auf einem Host mit öffentlichem HTTPS, `gt.mcp.use = 1` und gesetztem `gt.mcp.public.base.url`, mit einem iPhone,
auf dem `gt-mobile` auf dem Home-Bildschirm liegt und Push aktiviert ist:

1. In der Claude-App den Grafioschtrader-Connector trennen und neu verbinden. Auf der Consent-Seite „Kursalarme
   anlegen und löschen erlauben“ anhaken.
2. Diktieren: „Schicke mir eine Nachricht, wenn Nvidia unter 120 USD gefallen ist.“ Der Assistent nennt das gewählte
   Listing in USD, die Schwelle, die Kanäle und, falls zutreffend, dass der Kurs schon darunter liegt.
3. Der Alarm erscheint in der Übersicht der eigenständigen Alarme.
4. Eine Schwelle knapp über dem aktuellen Kurs eines liquiden Wertpapiers mit Intraday-Connector anlegen lassen. Beim
   nächsten Überschreiten nach unten kommt die Push-Nachricht auf dem iPhone an.
5. „Lösche den Nvidia-Alarm“: Der Assistent ruft `list_price_alerts` und `delete_price_alert` auf, und der Alarm
   verschwindet aus der Übersicht.
6. Mit einem Connector, der nur lesen darf, endet Schritt 2 mit der Meldung von `gt.mcp.insufficient.scope`.

## 9. Benutzerhandbuch

Die Seite zum KI-Assistenten (`shared/content/intro/settings/aiassistant`, GT-Passage) beschreibt:

- die Berechtigung „Schreiben“ beim Token und auf der Consent-Seite;
- dass eine bestehende Verbindung nur lesen darf, bis sie neu verbunden wird;
- die drei Alarmwerkzeuge mit dem diktierten Beispiel.

Die Seite zu den Alarmen (`content/algoalert/alert`) ergänzt, dass ein Alarm auch über einen KI-Assistenten angelegt
werden kann. Beide Seiten nennen dieselben Einschränkungen:

- Gemeldet wird nur das Überschreiten einer Schwelle, nicht ein Kurs, der beim Anlegen schon jenseits der Schwelle liegt.
- Die Schwelle gilt in der Währung des Listings.
- Ohne Intraday-Connector gibt es nur einen Kurs pro Tag.
- Währungspaare können keinen Kursalarm tragen.

## 10. Entscheidungen

| Entscheidung | Wahl | Grund |
|---|---|---|
| Freigabe eines Alarms | keine, direkt angelegt | ein Alarm ändert keine Finanzdaten und ist in der Übersicht sichtbar und löschbar; eine Freigabe in der Oberfläche würde den Einsatz unterwegs verhindern |
| Umfang von `WRITE` | nur die Werkzeuge, die die Zuordnung `McpToolScopes` als schreibend führt; diese Spezifikation fügt zwei hinzu | jedes schreibende Werkzeug legt selbst fest, was es schreibt |
| Lebensdauer eines `WRITE`-Tokens | höchstens 90 Tage | gleich lang wie eine OAuth-Familie; ein Schreibrecht soll nicht ein Jahr unbemerkt bestehen |
| Consent bei `mcp.write` | Kontrollkästchen, nicht vorausgewählt | Clients fordern alle angekündigten Scopes an; Schreiben braucht eine bewusste Zustimmung |
| Scope-Prüfung | Filter mit HTTP 403 `insufficient_scope` und zusätzlich Prüfung in `McpToolExecutor` | der Filter erlaubt die Step-up-Autorisierung, der Executor garantiert die Regel auch für Anfragen, die der Filter nicht liest |
| Unbekanntes Werkzeug in `McpToolScopes` | verlangt `WRITE` | ein vergessener Eintrag darf kein Schreibrecht öffnen |
| Währung | Pflichtparameter, muss der Währung des Wertpapiers entsprechen | „120 USD“ auf ein Listing in CHF oder EUR wäre ein falscher Alarm ohne Fehlermeldung |
| Gleicher Alarm | wird zurückgegeben statt doppelt angelegt | Modelle wiederholen Aufrufe |
| Bedeutung „unter 120 gefallen“ | Überschreiten mit Ausgangslage, wie in der Oberfläche | eine eigene Bedeutung nur für MCP würde zwei Arten von Alarmen schaffen; der Assistent meldet `alreadyBeyond` |
| Leerer Knoten nach dem Löschen | bleibt bestehen | gleiches Verhalten wie in der Übersicht |
| Bestehende Verbindungen mit `READ` | bleiben beim Lesen, auch beim Refresh | ein Schreibrecht entsteht nur durch eine neue Zustimmung |
