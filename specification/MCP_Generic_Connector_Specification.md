# Entwurf eines generischen Konnektors speichern und importieren

**Code baseline:** backend 0.41.1, highest Flyway script `V0_41_2__demo_account_sources.sql`.

## 1. Zweck

Ein KI-Assistent findet die Aufrufe einer Webseite, entwirft daraus einen generischen Konnektor und lässt ihn über
`check_generic_connector` von GT prüfen. Danach erfasst der Benutzer die Definition mit allen Endpunkten und
Feldzuordnungen von Hand. Diese Arbeit entfällt, wenn GT den geprüften Entwurf inaktiv speichert: auf Wunsch über den
Assistenten, oder in der Oberfläche für Installationen ohne nutzbaren MCP-Zugang.

**Nicht im Umfang:** Aktivieren, Ändern oder Löschen eines Konnektors, Erfassen eines API-Schlüssels und Zuordnen zu
einem Instrument.

## 2. Ausgangslage im Code

| Bereich | Heutiger Stand |
|---|---|
| Entwurf | `ConnectorDraftReader` liest einen Entwurf (`ConnectorDraft`) und einen Prüffall (`ConnectorTestCase`) aus einer `Map` und weist unbekannte Felder mit Pfad ab. `ConnectorDraftValidator.toDefinition` prüft ihn und erzeugt eine nicht gespeicherte, inaktive `GenericConnectorDef` mit `gtNetSendAllowed = false`. |
| Prüfung | `ConnectorDraftCheckService.check` weist vergebene Kurz-IDs ab, lässt je Benutzer eine Prüfung gleichzeitig zu, belastet das Tagesbudget `ConnectorDraftCheck` und liefert `ConnectorCheckResult` mit Urteil, Befunden als Codes und Kursvergleich. Sie kennt MCP nicht. |
| Beschreibung | Der Entwurf nimmt Texte in den Sprachen aus `UiLanguages.codes()` an, verlangt sie aber nicht. Die Entität verlangt mit `@ValidMultilanguage` alle oder keine. |
| Speichern | Limits, Bereinigung der Texte und Zählung liegen in `UpdateCreate.createEntity`. `GenericConnectorDefJpaRepositoryImpl.saveOnlyAttributes` prüft Kurz-ID, Obergrenzen und `urlExtensionTemplate`. |
| MCP | `GTMcpConnectorTools` und `McpConnectorToolService` enthalten Auflisten und Prüfen. `McpSecurityConfig.describeDraft` setzt das Schema des Entwurfs nur bei `check_generic_connector` ein. |
| Zugriffsrecht | `WRITE_EXTERNAL` (`mcp.external`) besteht. Zustimmungsseite, Token-Dialog und `gt.mcp.insufficient.scope.external` nennen das Speichern bereits. |

## 3. Fachliche Regeln

### 3.1 Entwurf speichern

- Es gelten alle Regeln der Prüfung. Zusätzlich sind `readableName` und eine nicht leere Beschreibung in jeder Sprache
  aus `UiLanguages.codes()` Pflicht.
- Eine vorangehende Prüfung wird empfohlen, aber nicht erzwungen, weil ein Konnektor mit API-Schlüssel erst nach dessen
  Erfassung geprüft werden kann.
- Eine vorhandene Kurz-ID wird abgelehnt, auch wenn zwei Anfragen sie gleichzeitig anlegen: Eine Verletzung von
  `uk_generic_connector_short_id` ergibt dieselbe Meldung.
- Tageslimit `GenericConnectorDef` und Bestandslimit `KEY_GENERIC_CONNECTOR_DEF` gelten wie beim Speichern in der
  Oberfläche. Das Prüfbudget bleibt unberührt.
- Der Konnektor ist inaktiv, gehört dem Benutzer und gibt seine Kurse nicht über GTNet weiter.

### 3.2 Werkzeug `create_generic_connector_draft`

Scope `WRITE_EXTERNAL`, `readOnlyHint` false, `destructiveHint` false, `idempotentHint` false, `openWorldHint` false.
Ein Benutzer mit schreibgeschütztem Heimatmandanten erhält `gt.mcp.tenant.read.only`.

Die Antwort nennt Kurz-ID und Id und die nächsten Schritte: in GT kontrollieren, Nutzungsbedingungen klären und danach
die Weitergabe über GTNet entscheiden, einen nötigen API-Schlüssel dem Administrator übergeben, Aktivierung anfragen.
Die Beschreibung verlangt, dass der Benutzer dem Speichern zugestimmt hat und weiss, dass alle Benutzer der
Installation den Entwurf sehen.

### 3.3 Import in der Oberfläche

- Der Benutzer fügt den Entwurf als JSON ein, prüft ihn auf Wunsch und speichert ihn. **Speichern** ist auch ohne
  Prüfung möglich.
- Jede Änderung am JSON oder am Prüffall verwirft das Ergebnis.
- Die Oberfläche zeigt den Ausschnitt der Antwort (`untrustedContent.bodySnippet`) als Text, nie als HTML.

## 4. Technische Umsetzung

### 4.1 `ConnectorDraftService`

Liegt in `grafioschtrader.connector.instrument.generic` und kennt MCP nicht. Ablauf: `DailyLimitService.check`,
`EntityLimitService.fitsWithinLimit`, `saveOnlyAttributes`, `DailyLimitService.log`. Die Prüfung der Kurz-ID aus
`ConnectorDraftCheckService.checkShortId` wird von beiden Diensten verwendet. Ein Verstoss wirft
`ConnectorDraftException`, eine erschöpfte Limite `LimitEntityTransactionException` oder `DataViolationException`. Eine
`SecurityException` ist zu vermeiden, weil `McpToolExecutor` sie als `NOT_OWNED` meldet.

### 4.2 MCP-Schicht

`McpToolScopes` erhält den Namen, `McpSecurityConfig` setzt das Schema des Entwurfs auch beim neuen Werkzeug ein.
Fehler übersetzt `McpConnectorToolService` wie bei der Prüfung.

### 4.3 REST und Dialog

- `POST /api/genericconnector/draft/check` und `POST /api/genericconnector/draft`. Beide rufen
  `DemoAccountService.assertNotDemo` auf; einen schreibgeschützten Mandanten weist `TenantReadOnlyFilter` ab.
  Ablehnungen und erschöpfte Limits ergeben HTTP 400 mit übersetzter Meldung.
- `generic-connector.component.ts` erhält den Menüpunkt **Generischen Konnektor importieren...**, der auch ohne
  ausgewählten Konnektor verfügbar ist.
- Der Dialog verwendet `<signal-dynamic-form>` mit einem Textfeld für das JSON, den Feldern des Prüffalls und
  `fromDate`. Das Vergleichsinstrument wird über `SecuritycurrencySearchAndSetDialogComponent` gewählt.
- Das Ergebnis steht in einer eigenen Tabellenkomponente. Jeder Wert von `FindingCode`, `NotCheckedReason`, `Verdict`
  und `ComparisonStatus` erhält einen Text in den Nachrichtendateien der Anwendung (EN, DE).

## 5. Stufen

| Stufe | Inhalt |
|---|---|
| 1 | `ConnectorDraftService` und `create_generic_connector_draft` |
| 2 | REST-Endpunkte und Import-Dialog |

Jede Stufe ist für sich lauffähig.

## 6. Abnahmekriterien

### 6.1 Stufe 1, gegen `grafioschtrader_t`

- ein gespeicherter Entwurf ist nach erneutem Laden inaktiv, gehört dem Benutzer, hat `gtNetSendAllowed = false` und
  fehlt nach `GenericFeedConnectorFactory.reload()` in `getRegisteredConnectors()`;
- eine vorhandene Kurz-ID, `finnhub` und eine fehlende Beschreibung in einer Sprache werden mit Pfad abgelehnt;
- zwei gleichzeitige Anlagen derselben Kurz-ID ergeben eine Definition und eine verständliche Ablehnung;
- das erreichte Bestandslimit ergibt `DOMAIN_ERROR`; das Speichern bleibt möglich, wenn das Prüfbudget verbraucht ist;
- `McpServerIntegrationTest` zählt 12 Werkzeuge mit `READ`, 4 mit `WRITE` und 2 mit `WRITE_EXTERNAL`.

### 6.2 Stufe 2

- beide REST-Endpunkte arbeiten mit `gt.use.mcp=false`; ein Demo-Konto wird abgewiesen;
- Prüfungen über MCP und REST belasten dasselbe Budget, und je Benutzer läuft nur eine gleichzeitig;
- der Dialog verwirft das Ergebnis nach jeder Änderung.

### 6.3 Von Hand mit einem echten Assistenten

- ein Anbieter mit offener JSON-Schnittstelle führt von der Kursseite bis zum aktivierten Konnektor;
- ein Anbieter, der Anfragen von GT abweist, endet mit `NOT_USABLE` und `HTTP_ERROR`, und der Assistent erklärt, warum
  die Seite im Browser trotzdem funktioniert.

## 7. Entscheide

| Entscheid | Begründung |
|---|---|
| Prüfen und Speichern sind zwei Werkzeuge | Die Prüfung läuft beim Entwickeln oft, das Speichern einmal; der Client kann beide getrennt bestätigen lassen. |
| Aktivieren bleibt beim Administrator | Ein aktiver Konnektor steht allen Benutzern der Installation zur Verfügung. |
| Kein Werkzeug zum Ändern | Nach der Prüfung bleiben selten Korrekturen; dafür genügt die Oberfläche. |
| `gtNetSendAllowed = false` für Entwürfe | Die Nutzungsbedingungen sind beim Speichern noch nicht geklärt; vor der ersten Nutzung kann der Ersteller den Wert ändern. |

## 8. Dokumentation

- `shared/content/intro/settings/aiassistant` im Benutzerhandbuch, Teil von GT (DE, EN): das Speichern; der letzte Satz
  des Abschnitts über die Prüfung verweist heute auf die Erfassung von Hand.
- `basedata/genericconnector`: der Import, die Bedeutung der Befunde und des Urteils.
- `backend/CLAUDE.md`, Abschnitt über den MCP-Server: der inaktive Entwurf als weiterer schreibender Zugriff.
