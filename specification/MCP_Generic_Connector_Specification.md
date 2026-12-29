# Entwurf eines generischen Konnektors in der Oberfläche importieren

**Code baseline:** backend 0.41.1, highest Flyway script `V0_41_2__demo_account_sources.sql`.

## 1. Zweck

Ein KI-Assistent kann den Entwurf eines generischen Konnektors über MCP prüfen und inaktiv speichern. In einer
Installation ohne nutzbaren MCP-Zugang muss der Benutzer den Entwurf mit allen Endpunkten und Feldzuordnungen von Hand
erfassen. Ein Import-Dialog nimmt dasselbe JSON entgegen, prüft es auf Wunsch und speichert es.

**Nicht im Umfang:** Aktivieren, Ändern oder Löschen eines Konnektors, Erfassen eines API-Schlüssels und Zuordnen zu
einem Instrument.

## 2. Ausgangslage im Code

| Bereich | Heutiger Stand |
|---|---|
| Entwurf | `ConnectorDraftReader` liest einen Entwurf (`ConnectorDraft`) und einen Prüffall (`ConnectorTestCase`) aus einer `Map` und weist unbekannte Felder mit Pfad ab. |
| Prüfung | `ConnectorDraftCheckService.check` lässt je Benutzer eine Prüfung gleichzeitig zu, belastet das Tagesbudget `ConnectorDraftCheck` und liefert `ConnectorCheckResult` mit Urteil, Befunden als Codes und Kursvergleich. Sie kennt MCP nicht. |
| Speichern | `ConnectorDraftService.save` legt den Entwurf inaktiv und mit `gtNetSendAllowed = false` an und wendet Tageslimit und Bestandslimit an. Er kennt MCP nicht. |
| Fehler | Beide Dienste werfen `ConnectorDraftException` (Grund, Pfad, NLS-Schlüssel, Argumente), `LimitEntityTransactionException` oder `DataViolationException`. |

## 3. Fachliche Regeln

- Der Benutzer fügt den Entwurf als JSON ein, prüft ihn auf Wunsch und speichert ihn. **Speichern** ist auch ohne
  Prüfung möglich.
- Jede Änderung am JSON oder am Prüffall verwirft das Ergebnis.
- Die Oberfläche zeigt den Ausschnitt der Antwort (`untrustedContent.bodySnippet`) als Text, nie als HTML.
- Vor dem Speichern weist der Dialog darauf hin, dass alle Benutzer der Installation den Entwurf sehen.

## 4. Technische Umsetzung

- `POST /api/genericconnector/draft/check` und `POST /api/genericconnector/draft`. Beide rufen
  `DemoAccountService.assertNotDemo` auf; einen schreibgeschützten Mandanten weist `TenantReadOnlyFilter` ab.
  Ablehnungen und erschöpfte Limits ergeben HTTP 400 mit übersetzter Meldung und Pfad.
- `generic-connector.component.ts` erhält den Menüpunkt **Generischen Konnektor importieren...**, der auch ohne
  ausgewählten Konnektor verfügbar ist.
- Der Dialog verwendet `<signal-dynamic-form>` mit einem Textfeld für das JSON, den Feldern des Prüffalls und
  `fromDate`. Das Vergleichsinstrument wird über `SecuritycurrencySearchAndSetDialogComponent` gewählt.
- Das Ergebnis steht in einer eigenen Tabellenkomponente. Jeder Wert von `FindingCode`, `NotCheckedReason`, `Verdict`
  und `ComparisonStatus` erhält einen Text in den Nachrichtendateien der Anwendung (EN, DE).

## 5. Abnahmekriterien

- beide REST-Endpunkte arbeiten mit `gt.use.mcp=false`; ein Demo-Konto wird abgewiesen;
- Prüfungen über MCP und REST belasten dasselbe Budget, und je Benutzer läuft nur eine gleichzeitig;
- ein importierter Entwurf ist nach dem Speichern ausgewählt, inaktiv und gehört dem Benutzer;
- der Dialog verwirft das Ergebnis nach jeder Änderung.

## 6. Entscheide

| Entscheid | Begründung |
|---|---|
| Dasselbe JSON wie bei MCP | Ein Entwurf aus einem beliebigen Chat lässt sich ohne Umwandlung einfügen. |
| Prüfen ist freiwillig | Ein Konnektor mit API-Schlüssel kann erst nach dessen Erfassung geprüft werden. |

## 7. Dokumentation

`basedata/genericconnector` im Benutzerhandbuch (DE, EN): der Import, die Bedeutung der Befunde und des Urteils.
