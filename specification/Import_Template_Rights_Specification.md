# Rechte an Importvorlagen nach Vorlagengruppe — Spezifikation

**Code baseline:** backend 0.41.2, highest Flyway script `V0_41_2__demo_account_sources.sql` (test copy
`V33__demo_account_sources.sql`).

## 1. Ziel

Eine Importvorlage (`imp_trans_template`) wirkt auf die Importe aller Benutzer, die ihre Vorlagengruppe
(`imp_trans_platform`) verwenden. Wer sie erstellen, ändern oder löschen darf, richtet sich deshalb nach dem
Eigentümer der **Vorlagengruppe**, nicht nach dem Ersteller der einzelnen Vorlage.

Nach der Umsetzung gilt:

- In einer eigenen Vorlagengruppe erstellt, ändert und löscht ein Benutzer Vorlagen direkt.
- In einer fremden Vorlagengruppe führen Erstellen und Ändern zu einem Datenänderungswunsch, Löschen ist nicht
  möglich.
- Das Hochladen von `.tmpl`-Dateien folgt denselben Regeln wie der Dialog.
- Die mitgelieferten Vorlagengruppen gehören auf jeder Installation dem Hauptadministrator.

## 2. Rechte

Eigentümer einer Vorlagengruppe ist der Benutzer in `imp_trans_platform.created_by`.

| Aktion auf einer Vorlage | Administrator, Privilegierter Benutzer | Benutzer mit oder ohne Limits, eigene Gruppe | Benutzer mit oder ohne Limits, fremde Gruppe |
|---|---|---|---|
| Lesen, prüfen, exportieren | ja | ja | ja |
| Erstellen | direkt | direkt | Datenänderungswunsch |
| Ändern | direkt | direkt | Datenänderungswunsch, auch bei einer selbst erstellten Vorlage |
| Löschen | ja | ja | nein |
| Datei hochladen, Vorlage existiert | direkt | direkt | Datenänderungswunsch (Ändern) |
| Datei hochladen, Vorlage ist neu | direkt | direkt | Datenänderungswunsch (Erstellen) |

Über einen Datenänderungswunsch entscheiden der Eigentümer der Vorlagengruppe, ein Administrator oder ein
Privilegierter Benutzer.

Die selbst erstellte Vorlage in einer fremden Gruppe ist bewusst eingeschlossen: Sonst könnte ein Benutzer eine
bewilligte Vorlage danach ohne Zustimmung ändern.

Die Rechte an der Vorlagengruppe selbst bleiben unverändert. Jeder Benutzer darf im Rahmen seiner Limiten eine eigene
Vorlagengruppe anlegen und seine Vorlagen dort ohne Zustimmung verwenden.

## 3. Heutiges Verhalten, auf dem die Änderung aufsetzt

- `ImportTransactionTemplateResource` erbt von `UpdateCreateDeleteAuditResource`. `UpdateCreate.updateEntity` prüft das
  Recht am `created_by` der Vorlage und erzeugt für andere Benutzer einen `ProposeChangeEntity`.
- `UpdateCreate.createEntity` speichert eine neue Vorlage für jeden Benutzer direkt, auch in einer fremden Gruppe.
  Erkennen mehrere PDF-Vorlagen denselben Beleg, wählt `ParseFormInputPDFasTXT` jene mit dem neuesten `valid_since` vor
  dem Transaktionsdatum. Eine neue Vorlage kann eine bestehende also verdrängen.
- `ImportTransactionTemplateJpaRepositoryImpl.saveImportedTemplate` speichert neue Dateien direkt. Dateien zu einer
  Vorlage eines anderen Benutzers lehnt es ab und zählt sie in `notOwner`.
- Die Syntax einer Vorlage prüft `ImportTransactionTemplateJpaRepositoryImpl.saveOnlyAttributes`. Bei einem
  Datenänderungswunsch läuft diese Prüfung erst beim Annehmen.
- `propose_change_entity.id_entity` ist `NOT NULL`. `ProposeChangeEntityJpaRepositoryImpl.getProposeChangeEntityWithEntity`
  löscht einen Wunsch, dessen Datensatz es nicht findet.
- `HistoryquoteResourceBase` leitet die Rechte an einem Kurs bereits vom übergeordneten Instrument ab. Dieses Muster
  gilt auch für die Vorlagen.

## 4. Stufe 1 — Eigentümer der mitgelieferten Vorlagengruppen

### 4.1 Ausgangslage

Registriert sich der Hauptadministrator (`g.main.user.admin.mail`), legt `UserServiceImpl.createUser` die Aufgabe
`MOVE_CREATED_BY_USER_TO_OTHER_USER` an. Sie läuft frühestens fünf Minuten später und ruft die Prozedur
`moveCreatedByUserToOtherUser` auf. Diese setzt in allen Tabellen mit einer Spalte `created_by`, ausser jenen mit dem
Präfix `user`, den Wert 1 auf die ID des Hauptadministrators. Er wird so Eigentümer der mitgelieferten geteilten Daten.
Die Anmeldung selbst ändert keine Eigentümer.

Die Aufgabe verschiebt nur Datensätze der ID 1. `V0_10_0__init.sql` und `B0_38_0__baseline.sql` legen die Gruppen 1 bis
5 (Swissquote, Migros Bank, E-Trading (Postfinance), CornèrTrader, Strateo) aber mit `created_by = 7` an. Diese fünf
Gruppen erhält der Hauptadministrator nur, wenn er selbst die ID 7 hat. Sonst gehören sie dem Benutzer, der später die
ID 7 bekommt.

### 4.2 Regel

Die Gruppen 1 bis 5 gehen an den Eigentümer der übrigen mitgelieferten Daten, wenn die ID 7 nicht existiert oder weder
Administrator noch Privilegierter Benutzer ist. Diesen Eigentümer bestimmt die Migration in dieser Reihenfolge:

1. Eigentümer der mitgelieferten Gruppe 6 (DEGIRO). Vor der Registrierung des Hauptadministrators ist das die ID 1, und
   die Aufgabe aus §4.1 verschiebt die fünf Gruppen danach mit. Nach der Registrierung ist es der Hauptadministrator.
2. Fehlt die Gruppe 6, der Administrator mit der kleinsten ID.
3. Gibt es noch keinen Administrator, die ID 1.

Die feste ID 1 genügt nicht: Auf einer bestehenden Installation läuft die Aufgabe kein zweites Mal, und die ID 1 kann
dort ein beliebiger Benutzer sein.

Eine Gruppe gilt nur als mitgeliefert, wenn ihr Erstellungsdatum vor dem 1. Februar 2021 liegt, bei der Gruppe 6 vor dem
1. März 2021. Das trifft auf die Werte beider Skripte zu, die sich um eine Stunde unterscheiden, und schliesst später
von Hand erstellte Gruppen aus.

### 4.3 Migration

Neues Skript `V0_41_3__import_template_rights.sql`, sofern die nächste Version 0.41.3 heisst. Existiert für diese
Version bereits ein nicht veröffentlichtes Skript, wird der Abschnitt dort angehängt.

```sql
SET @id_shipped_owner = COALESCE(
  (SELECT created_by FROM imp_trans_platform
    WHERE id_trans_imp_platform = 6 AND creation_time < '2021-03-01 00:00:00'),
  (SELECT MIN(ur.id_user) FROM user_role ur JOIN role r ON r.id_role = ur.id_role
    WHERE r.rolename = 'ROLE_ADMIN'),
  1);

UPDATE imp_trans_platform p
   SET p.created_by = @id_shipped_owner
 WHERE p.id_trans_imp_platform BETWEEN 1 AND 5
   AND p.created_by = 7
   AND p.creation_time < '2021-02-01 00:00:00'
   AND NOT EXISTS (SELECT 1
                     FROM user_role ur
                     JOIN role r ON r.id_role = ur.id_role
                    WHERE ur.id_user = 7
                      AND r.rolename IN ('ROLE_ADMIN', 'ROLE_ALLEDIT'));
```

Ein zweiter Lauf ändert nichts mehr. Die beiden veröffentlichten Skripte bleiben unverändert. Der Abschnitt wird in die
entsprechende Testmigration `V34__import_template_rights.sql` übernommen.

### 4.4 Meldung nach dem Hochladen

In `messages_de.properties` fehlt im Text `UPLOAD_TEMPLATES_SUCCESS` das Wort «keine»: «Nicht Besitzer daher keine
Speicherung». Die Korrektur gehört zu dieser Stufe; Stufe 3 ersetzt den Text.

### 4.5 Abnahme

- Neue Datenbank ohne Benutzer: Alle sieben mitgelieferten Gruppen gehören der ID 1.
- Danach registriert sich der Hauptadministrator als dritter Benutzer: Nach der Aufgabe gehören ihm alle sieben Gruppen.
- Bestehende Datenbank mit ID 7 als Administrator: Keine Zeile ändert sich.
- Bestehende Datenbank mit Hauptadministrator ID 3 und ID 7 als Benutzer mit Limits: Die Gruppen 1 bis 5 gehören der
  ID 3.

## 5. Stufe 2 — Rechte aus der Vorlagengruppe

### 5.1 Ändern und löschen

`UpdateCreate` erhält die Methode

```java
protected Auditable getRightsEntity(T entity)
```

mit dem Standardwert `(Auditable) entity`. `updateEntity` übergibt ihr Ergebnis als `parentEntity` an
`checkProposeChangeAndSave`. Damit bestimmt sie auch den Empfänger des Wunsches (`id_owner_entity`).

`ImportTransactionTemplateResource` überschreibt:

- `getRightsEntity`: lädt die gespeicherte Vorlage und liefert deren Vorlagengruppe aus der Datenbank. Der Wert
  `idTransactionImportPlatform` aus der Anfrage wird dafür nicht verwendet.
- `hasRightsForEditingEntity`: `UserAccessHelper.hasRightsForEditingOrDeleteOnEntity(user, parentEntity)`.
- `hasRightsForDeleteEntity`: `UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete(user, Vorlagengruppe)`.

Die Vorlagengruppe einer bestehenden Vorlage ist unveränderlich. Weicht `idTransactionImportPlatform` in einem `PUT` vom
gespeicherten Wert ab, lehnt der Server die Anfrage mit einer `DataViolationException` ab. Sonst liesse sich eine eigene
Vorlage in eine fremde Gruppe verschieben.

### 5.2 Erstellen in einer fremden Gruppe

Bis Stufe 3 lehnt der Server das Erstellen in einer fremden Gruppe mit `RIGHTS_SECURITY_BREACH` ab. Der Menüpunkt zum
Erstellen ist dort deaktiviert. Stufe 2 und 3 sollen in derselben Version erscheinen, damit diese Einschränkung keinen
Benutzer erreicht.

### 5.3 Hochladen

`saveImportedTemplate` prüft das Recht an der Vorlagengruppe statt an der Vorlage. In einer fremden Gruppe zählen in
dieser Stufe alle Dateien als `notOwner`.

### 5.4 Prüfung vor dem Datenänderungswunsch

Die Syntaxprüfung wandert aus `saveOnlyAttributes` in die eigene Methode `validateTemplate(ImportTransactionTemplate)`.
`saveOnlyAttributes` ruft sie weiterhin auf. `UpdateCreate` erhält zusätzlich

```java
protected void validateBeforeProposal(T entity)
```

ohne Standardverhalten; `checkProposeChangeAndSave` ruft sie auf, bevor es einen Wunsch erzeugt.
`ImportTransactionTemplateResource` verbindet sie mit `validateTemplate`. Der Antragsteller sieht einen Syntaxfehler
damit im Dialog, und es entsteht kein Wunsch.

### 5.5 Offene Datenänderungswünsche

Offene Wünsche zu Vorlagen nennen als Empfänger den Ersteller der Vorlage. Die Migration stellt sie auf den Eigentümer
der Gruppe um. Der Abschnitt steht im Skript nach jenem aus §4.3:

```sql
UPDATE propose_change_entity pe
  JOIN propose_request pr ON pr.id_propose_request = pe.id_propose_request
  JOIN imp_trans_template t ON t.id_trans_imp_template = pe.id_entity
  JOIN imp_trans_platform p ON p.id_trans_imp_platform = t.id_trans_imp_platform
   SET pe.id_owner_entity = p.created_by
 WHERE pr.entity = 'ImportTransactionTemplate'
   AND pr.data_change_state = 0;
```

### 5.6 Benutzeroberfläche

- `AuditHelper.auditEditMode`, `configureFormFromAuditableRights` und `transferToFormAndChangeButtonForProposaleEdit`
  erhalten einen optionalen Parameter mit dem Objekt, an dem die Rechte hängen. Ohne ihn gilt wie bisher die bearbeitete
  Entität.
- `ImportTransactionEditTemplateComponent` übergibt die Vorlagengruppe aus `callParam.parentObject`.
- `ImportTransactionTemplateTableComponent` leitet `hasRightsForDeleteEntity`, `hasRightsForCreateEntity` und die
  Hervorhebung eigener Einträge (`ownerHighlight`) von `selectImportTransactionPlatform` ab.
- Der Handler für `IMPORT_TRANSACTION_TEMPLATE` in `propose.change.entity.handlers.setup.ts` wird eine eigene Klasse
  `ImportTransactionTemplatePrepareEdit`. Sie lädt die Vorlagengruppe der Vorlage und setzt sie als `parentObject`.
  Heute ist dieser Wert dort `null`.
- Der Dialog zeigt den Namen der Vorlagengruppe an, damit der Empfänger eines Wunsches weiss, welche Gruppe betroffen
  ist.

### 5.7 Abnahme

- Ein Benutzer mit Limits ändert eine Vorlage in seiner eigenen Gruppe: Die Vorlage ist geändert, es gibt keinen Wunsch.
- Derselbe Benutzer ändert eine Vorlage in einer fremden Gruppe, die er selbst erstellt hat: Die Vorlage ist
  unverändert, und der Eigentümer der Gruppe sieht den Wunsch.
- Der Eigentümer der Gruppe ist ein Benutzer mit Limits und nimmt den Wunsch an: Die Vorlage ist geändert.
- Löschen in einer fremden Gruppe wird abgelehnt.
- Ein `PUT` mit einer anderen Vorlagengruppe wird abgelehnt.
- Ein Wunsch mit Syntaxfehler wird abgelehnt, und `propose_change_entity` enthält keine neue Zeile.

## 6. Stufe 3 — Datenänderungswunsch für neue Vorlagen

### 6.1 Datenmodell

Die Erweiterung liegt in der Bibliothek und kennt keine Importvorlagen.

```sql
ALTER TABLE propose_change_entity MODIFY COLUMN id_entity INT(11) NULL;
ALTER TABLE propose_change_entity ADD COLUMN IF NOT EXISTS id_parent_entity INT(11) NULL AFTER id_entity;
```

| Art | `id_entity` | `id_parent_entity` |
|---|---|---|
| Ändern | ID des Datensatzes | `NULL` |
| Erstellen | `NULL` | ID des übergeordneten Datensatzes, an dem die Rechte hängen |

`id_parent_entity` hat keinen Fremdschlüssel, weil die Tabelle für beliebige Entitäten gilt. §6.5 regelt das Aufräumen.

`propose_change_entity` gehört zur Bibliothek. Deshalb erhält `backend/grafiosch-test-integration/migration-baseline/`
das Folgeskript `V0_10_8__propose_new_entity.sql` mit denselben Anweisungen. `V0_10_0__init.sql` erzeugt
`scripts/export-grafiosch-baseline.mjs` beim nächsten Release neu.

### 6.2 Wunsch erzeugen

Ein neuer Dienst `ProposeChangeService` in `grafiosch-server-base` übernimmt das Erzeugen beider Arten, damit Dialog und
Hochladen denselben Code verwenden:

- `proposeChange(entity, existingEntity, rightsEntity, updatePropertyLevels, noteRequest)` mit dem Inhalt des heutigen
  `UpdateCreate.createProposaleChange`, das ihn künftig aufruft. Rückgabe: ob ein Unterschied bestand und ein Wunsch
  entstand.
- `proposeNewEntity(entity, rightsEntity, parentProperty, updatePropertyLevels, noteRequest)`. Die Methode vergleicht
  die Entität mit einer leeren Instanz über `DataHelper.getDiffPropertiesOfEntity` und speichert zusätzlich den Wert von
  `parentProperty`, bei Vorlagen `idTransactionImportPlatform`. `id_owner_entity` ist der Ersteller von `rightsEntity`.

`UpdateCreate.createEntity` ruft nach den Limitprüfungen die neue Methode

```java
protected boolean isNewEntityProposalRequired(User user, T entity)
```

auf, Standardwert `false`. `ImportTransactionTemplateResource` liefert `true`, wenn der Benutzer keine Rechte an der
Vorlagengruppe aus der Anfrage hat. Existiert die Gruppe nicht, wird die Anfrage abgelehnt.

Vor dem Wunsch laufen folgende Prüfungen, jeweils für den Antragsteller:

1. Tageslimit und Obergrenze für `ImportTransactionTemplate`. Der Wunsch zählt als eine Operation im Tageslimit.
2. `validateBeforeProposal` (§5.4).
3. Schlüssel: Gibt es in der Gruppe bereits eine Vorlage mit gleicher Kategorie, Dokumentart, Sprache und gleichem
   **Gültig ab**, wird die Anfrage abgelehnt. Die Meldung fordert dazu auf, die bestehende Vorlage zu ändern. Grundlage
   ist die Abfrage, die `saveImportedTemplate` bereits verwendet.

Die Antwort enthält die Entität ohne ID.

### 6.3 Wunsch anzeigen

`getProposeChangeEntityWithEntity` behandelt eine leere `id_entity` als Neuerstellung: Es erzeugt eine leere Instanz,
trägt die gespeicherten Felder ein und liefert sie als `proposedEntity`. `entity` ist in diesem Fall `null`. Ein Wunsch
zum Erstellen wird beim Lesen nicht gelöscht.

`DashboardProposalRepository` zählt nur Wünsche, deren Datensatz existiert. Die Bedingung lautet künftig
`p.idEntity IS NULL OR EXISTS (...)`.

### 6.4 Wunsch annehmen oder ablehnen

Der Empfänger speichert den Dialog. Die Anfrage ist ein `POST` ohne ID mit gesetzter `idProposeRequest`.
`UpdateCreate.createEntity` erkennt daran die Annahme und prüft:

- Der Wunsch ist offen, hat keine `id_entity` und nennt dieselbe Entität.
- `id_parent_entity` stimmt mit der Vorlagengruppe der Anfrage überein.
- Der Benutzer hat Rechte an dieser Gruppe. Ein Benutzer ohne diese Rechte wird abgelehnt; es entsteht kein weiterer
  Wunsch.
- Der Schlüssel aus §6.2 ist weiterhin frei. Andernfalls bleibt der Wunsch offen, und die Meldung nennt die bestehende
  Vorlage.

Das Speichern der Vorlage und der Zustand `ACCEPTED` mit der Bemerkung gehören in dieselbe Transaktion. `created_by` der
neuen Vorlage ist der annehmende Benutzer; für die Rechte ist der Wert ohne Bedeutung.

Das Ablehnen über `updateProposeChangeEntity` benötigt keine Änderung.

### 6.5 Vorlagengruppe löschen

Eine Gruppe ohne Vorlagen darf gelöscht werden, auch wenn offene Wünsche zum Erstellen bestehen.
`ImportTransactionPlatformResource` löscht diese Wünsche in derselben Transaktion. Die Bibliothek stellt dafür in
`ProposeChangeEntityJpaRepository` eine Abfrage nach `entity`, `id_parent_entity` und offenem Zustand bereit.

### 6.6 Hochladen

`saveImportedTemplate` verwendet in einer fremden Gruppe `ProposeChangeService`. Als Begründung (`note_request`) dient
der Dateiname. `SuccessFailedImportTransactionTemplate` verliert `notOwner` und erhält drei Zähler:

| Zähler | Bedeutung |
|---|---|
| `proposedNew` | Wunsch zum Erstellen gespeichert |
| `proposedUpdated` | Wunsch zum Ändern gespeichert |
| `unchanged` | Datei entspricht der bestehenden Vorlage, kein Wunsch gespeichert |

Jeder Wunsch verbraucht eine Einheit des Tageslimits. `unchanged` verbraucht keine. `UPLOAD_TEMPLATES_SUCCESS` nennt die
neuen Zähler auf Deutsch und Englisch.

### 6.7 Benutzeroberfläche

- Der Menüpunkt zum Erstellen ist in jeder Gruppe aktiv. In einer fremden Gruppe öffnet der Dialog im Modus
  `CHANGE_REQUEST` mit dem Begründungsfeld und der Schaltfläche **Datenänderungsantrag speichern**.
- `AuditHelper.auditEditMode` liefert für eine neue Entität heute immer `DIRECT_EDIT`. Mit dem Rechteobjekt aus §5.6
  entscheidet dieses auch bei einer neuen Entität: ohne Rechte `CHANGE_REQUEST`, mit Rechten und vorhandenem Wunsch
  `PROPOSAL_REVIEW`, sonst `DIRECT_EDIT`.
- `AuditHelper.oldValueLabel` zeigt bei einer Neuerstellung keine alten Werte an.
- Nach dem Speichern eines Wunsches zum Erstellen erscheint eine eigene Meldung, dass die Vorlage erst nach der Annahme
  wirkt. Der neue Schlüssel gehört zur Bibliothek und wird auf Deutsch, Englisch und Französisch erfasst.
- Die Tabellen **Ihre Datenänderungswünsche** und **Datenänderungswunsch für Sie** zeigen an, ob ein Wunsch einen
  Datensatz erstellt oder ändert.

### 6.8 Abnahme

- Ein Benutzer mit Limits erstellt eine Vorlage in einer fremden Gruppe: `imp_trans_template` bleibt unverändert, der
  Eigentümer der Gruppe sieht den Wunsch, und ein Import verwendet die Vorlage nicht.
- Der Eigentümer nimmt an: Die Vorlage existiert mit allen Werten des Wunsches, der Wunsch ist angenommen.
- Der Eigentümer lehnt ab: Es entsteht keine Vorlage, der Antragsteller sieht die Bemerkung.
- Zwei Wünsche mit gleichem Schlüssel: Der zweite lässt sich nicht annehmen und bleibt offen.
- Ein unbeteiligter Benutzer mit Limits sendet die Annahme direkt an den Server: Sie wird abgelehnt.
- Hochladen von drei Dateien in eine fremde Gruppe (neu, geändert, identisch): Jeder der drei Zähler steht auf 1.
- Löschen einer Gruppe mit offenem Wunsch zum Erstellen: Gruppe und Wunsch sind gelöscht.

## 7. Tests

Die Regeln hängen an Datenbank und Anmeldung. Sie werden deshalb als Integrationstest gegen die Testdatenbank geprüft,
nicht mit nachgebildeten Repositories.

- `ImportTransactionTemplateResourceTest` deckt §5.7 und §6.8 ab. Die Klasse steht in `ResourceTestSuite_1` nach
  `ImportTransactionPlatformResourceTest`, verwendet eine eigene Gruppe je Benutzer und löscht ihre Daten wieder.
- `DashboardPersistenceTest` erhält einen Wunsch ohne `id_entity`.
- `ImportTransactionTemplateUploadTest` bleibt gültig.
- `audit.helper.spec.ts` prüft die Modi mit einem Rechteobjekt, auch für eine neue Entität.
- Stufe 1 wird auf einer Kopie der Datenbank in den Fällen aus §4.5 geprüft.

## 8. Benutzerhandbuch

- `basedata/imptranstemplate`: Rechte nach Vorlagengruppe, Datenänderungswunsch beim Erstellen und Hochladen, eigene
  Vorlagengruppe als Weg ohne Zustimmung.
- `shared/content/fragments/proposechange`: Ein Datenänderungswunsch kann auch einen neuen Datensatz betreffen. Das
  Fragment gilt für mehrere Produkte und wird auf Deutsch, Englisch und Französisch angepasst.

## 9. Entscheidungen

| Frage | Entscheidung | Grund |
|---|---|---|
| Woran hängen die Rechte? | An der Vorlagengruppe | Eine Vorlage wirkt auf alle Importe der Gruppe. |
| Behält der Ersteller einer Vorlage Rechte in einer fremden Gruppe? | Nein | Eine bewilligte Vorlage liesse sich sonst ohne Zustimmung ändern. |
| Wem gehören die mitgelieferten Gruppen? | Dem Eigentümer der übrigen mitgelieferten Daten, ausser die ID 7 ist Administrator oder Privilegierter Benutzer | Auf jeder Installation ist das der Hauptadministrator, und richtige Zuordnungen bleiben bestehen. |
| Wie wird eine beantragte Vorlage gespeichert? | Als Datenänderungswunsch ohne `id_entity` | Eine inaktive Vorlage müsste jede Importabfrage ausfiltern. |
| Wo liegt die Neuerstellung per Wunsch? | In der Bibliothek, für Entitäten nur auf ausdrückliche Wahl aktiv | Andere geteilte Daten können sie später nutzen, ihr Verhalten bleibt unverändert. |

## 10. Nicht enthalten

- Rechte an anderen geteilten Daten, etwa Handelsplattform-Plänen oder Anlageklassen.
- Werkzeuge für KI-Assistenten zum Prüfen und Speichern von Importvorlagen.
- Eine Warnung, wenn eine neue Vorlage denselben Beleg erkennt wie eine bestehende.
