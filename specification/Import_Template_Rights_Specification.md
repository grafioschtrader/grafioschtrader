# Rechte an Importvorlagen nach Vorlagengruppe — Spezifikation

**Code baseline:** backend 0.41.2, highest Flyway script `V0_41_3__import_template_rights.sql` (test copy
`V34__import_template_rights.sql`).

## 1. Ziel

Eine Importvorlage (`imp_trans_template`) wirkt auf die Importe aller Benutzer, die ihre Vorlagengruppe
(`imp_trans_platform`) verwenden. Wer sie erstellen, ändern oder löschen darf, richtet sich deshalb nach dem
Eigentümer der **Vorlagengruppe**, nicht nach dem Ersteller der einzelnen Vorlage.

Nach der Umsetzung gilt:

- In einer eigenen Vorlagengruppe erstellt, ändert und löscht ein Benutzer Vorlagen direkt.
- In einer fremden Vorlagengruppe führen Erstellen und Ändern zu einem Datenänderungswunsch, Löschen ist nicht
  möglich.
- Das Hochladen von `.tmpl`-Dateien folgt denselben Regeln wie der Dialog.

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

In einem schreibgeschützten Mandanten sind weder direkte Änderungen noch Datenänderungswünsche möglich.

## 3. Heutiges Verhalten, auf dem die Änderung aufsetzt

- `ImportTransactionTemplateResource` erbt von `UpdateCreateDeleteAuditResource`. `UpdateCreate.updateEntity` prüft das
  Recht am `created_by` der Vorlage und erzeugt für andere Benutzer einen `ProposeChangeEntity`.
- `UpdateCreate.createEntity` speichert eine neue Vorlage für jeden Benutzer direkt, auch in einer fremden Gruppe.
  Erkennen mehrere PDF-Vorlagen denselben Beleg, wählt `ParseFormInputPDFasTXT` jene mit dem neuesten `valid_since` vor
  dem Transaktionsdatum. Eine neue Vorlage kann eine bestehende also verdrängen.
- `ImportTransactionTemplateJpaRepositoryImpl.saveImportedTemplate` speichert neue Dateien direkt. Dateien zu einer
  Vorlage eines anderen Benutzers lehnt es ab und zählt sie in `notOwner`.
- `UpdateCreate` speichert beim Annehmen den Datensatz und den Zustand des Wunsches in getrennten Transaktionen. Passt
  die `idProposeRequest` zu keinem Wunsch, antwortet der Server ohne Fehler und ohne Inhalt.
- Die Syntax einer Vorlage prüft `ImportTransactionTemplateJpaRepositoryImpl.saveOnlyAttributes`. Bei einem
  Datenänderungswunsch läuft diese Prüfung erst beim Annehmen.
- `propose_change_entity.id_entity` ist `NOT NULL`.
  `ProposeChangeEntityJpaRepositoryImpl.getProposeChangeEntityWithEntity` löscht einen Wunsch, dessen Datensatz es nicht
  findet.
- `HistoryquoteResourceBase` leitet die Rechte an einem Kurs bereits vom übergeordneten Instrument ab. Dieses Muster
  gilt auch für die Vorlagen.

## 4. Stufe 1 — Rechte aus der Vorlagengruppe

### 4.1 Ändern und löschen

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

`ImportTransactionPlatformResource` überschreibt `getRightsEntity` ebenfalls und liefert die gespeicherte Gruppe, damit
der Empfänger eines Wunsches zur Gruppe aus der Datenbank stammt.

Die Vorlagengruppe einer bestehenden Vorlage ist unveränderlich. Weicht `idTransactionImportPlatform` in einem `PUT` vom
gespeicherten Wert ab, lehnt der Server die Anfrage mit einer `DataViolationException` ab. Sonst liesse sich eine eigene
Vorlage in eine fremde Gruppe verschieben.

`saveOnlyAttributes` speichert bei Vorlagen und Gruppen das Objekt aus der Anfrage. Beim Ändern übernehmen beide
Repositories vorher `createdBy` und `creationTime` aus dem gespeicherten Datensatz. Die `version` der Anfrage bleibt
erhalten, damit Hibernate gleichzeitige Änderungen erkennt.

### 4.2 Erstellen in einer fremden Gruppe

Bis Stufe 2 lehnt der Server das Erstellen in einer fremden Gruppe mit `RIGHTS_SECURITY_BREACH` ab. Der Menüpunkt zum
Erstellen ist dort deaktiviert. Stufe 1 und 2 sollen in derselben Version erscheinen, damit diese Einschränkung keinen
Benutzer erreicht.

### 4.3 Hochladen

`saveImportedTemplate` prüft das Recht an der Vorlagengruppe statt an der Vorlage. In einer fremden Gruppe zählen in
dieser Stufe alle Dateien als `notOwner`.

### 4.4 Prüfung vor dem Datenänderungswunsch

Die Prüfung wandert aus `saveOnlyAttributes` in die eigene Methode `validateTemplate(ImportTransactionTemplate)`.
`saveOnlyAttributes` ruft sie weiterhin auf. Sie prüft:

- die Syntax wie bisher. Die CSV-Prüfung braucht dafür die Gruppen-ID und bei einer bestehenden Vorlage auch deren ID:
  Mit der Gruppen-ID lädt sie die vorhandenen CSV-Kennungen, mit der Vorlagen-ID schliesst sie die eigene Vorlage vom
  Vergleich aus.
- den Schlüssel. Gibt es in der Gruppe eine **andere** Vorlage mit gleicher Kategorie, Dokumentart, Sprache und gleichem
  **Gültig ab**, meldet sie eine `DataViolationException`, die diese Vorlage nennt. Grundlage ist die Abfrage, die
  `saveImportedTemplate` bereits verwendet. Verletzt ein gleichzeitiges Speichern erst in der Datenbank
  `UNIQUE_imp_template`, erhält der Benutzer dieselbe Meldung.

`UpdateCreate` erhält zusätzlich

```java
protected void validateBeforeProposal(T entity)
```

ohne Standardverhalten; `checkProposeChangeAndSave` ruft sie auf, bevor es einen Wunsch erzeugt.
`ImportTransactionTemplateResource` verbindet sie mit `validateTemplate`. Der Antragsteller sieht einen Fehler damit im
Dialog, und es entsteht kein Wunsch.

### 4.5 Offene Datenänderungswünsche folgen dem Eigentümer

`id_owner_entity` bestimmt, wer einen offenen Wunsch sieht und ablehnen darf. Der Wert muss deshalb jedem
Eigentümerwechsel folgen.

**Bestehende Wünsche zu Vorlagen** nennen den Ersteller der Vorlage. Die Migration stellt sie auf den Eigentümer der
Gruppe um. Die Anweisung wird an `V0_41_3__import_template_rights.sql` und an dessen Testkopie angehängt, solange die
Version 0.41.3 nicht veröffentlicht ist:

```sql
UPDATE propose_change_entity pe
  JOIN propose_request pr ON pr.id_propose_request = pe.id_propose_request
  JOIN imp_trans_template t ON t.id_trans_imp_template = pe.id_entity
  JOIN imp_trans_platform p ON p.id_trans_imp_platform = t.id_trans_imp_platform
   SET pe.id_owner_entity = p.created_by
 WHERE pr.entity = 'ImportTransactionTemplate'
   AND pr.data_change_state = 0;
```

**Spätere Übertragungen** laufen alle über `UserJpaRepositoryImpl.moveCreatedByUserToOtherUser`: die Übertragung in der
Benutzerverwaltung und die Aufgabe `MOVE_CREATED_BY_USER_TO_OTHER_USER`, die dem Hauptadministrator nach seiner
Registrierung die mitgelieferten Daten gibt. Die Methode überträgt immer alle geteilten Daten eines Benutzers. Sie setzt
deshalb in derselben Transaktion bei allen offenen Wünschen mit `id_owner_entity = fromIdUser` den Wert auf `toIdUser`.
Das gilt für jede Entität und für alle Arten von Wünschen. Entschiedene Wünsche behalten ihren Empfänger.

Die Prozedur ändert `created_by` an Hibernate vorbei, und `ImportTransactionPlatform` liegt im Second-Level-Cache. Nach
dem Commit leert die Methode diesen Cache mit `EntityManagerFactory.getCache().evictAll()`. Sonst behielte der bisherige
Eigentümer seine Rechte, bis der Eintrag abläuft.

Löscht ein Benutzer sein Konto, setzt GT `created_by` seiner geteilten Daten auf 0. Über Wünsche zu diesen Gruppen
entscheiden dann nur noch Administratoren und Privilegierte Benutzer.

### 4.6 Entscheidung über einen Wunsch

Eine Anfrage mit `idProposeRequest` ist immer eine Entscheidung über diesen Wunsch. `UpdateCreate` behandelt sie so:

- Der Wunsch existiert, ist offen und passt zu Entität und ID der Anfrage. Der Vergleich mit `id_entity` muss einen
  leeren Wert vertragen.
- Hat der Benutzer kein Recht an der Entität, wird die Anfrage abgelehnt. Es entsteht kein weiterer Wunsch. Das betrifft
  zum Beispiel einen bisherigen Eigentümer, dessen Dialog beim Eigentümerwechsel noch offen war.

Beide Fehler melden eine `DataViolationException` mit einem neuen Schlüssel der Bibliothek auf Deutsch, Englisch und
Französisch. Eine `SecurityException` ist hier ungeeignet, weil `RestErrorHandler` sie als Sicherheitsverstoss zählt. Es
wird nichts gespeichert und keine Operation gezählt. `EntityLimitResource` und `UserAdminResource` überschreiben
`changeEntityWithPossibleProposals`, weil ihre Wünsche `ProposeUserTask` sind; ihr Verhalten bleibt unverändert.

`ImportTransactionTemplateResource` überschreibt `changeEntityWithPossibleProposals` und führt den Aufruf der
Basisklasse mit einem `TransactionTemplate` aus. Die Vorlage und der Zustand `ACCEPTED` werden so gemeinsam gespeichert.
Lehnt jemand den Wunsch gleichzeitig ab, schlägt die Versionsprüfung von `ProposeChangeEntity` fehl, und auch die
Vorlage bleibt unverändert. Der Unterlegene erhält die Meldung, dass der Wunsch nicht mehr offen ist.

Der Empfänger darf die vorgeschlagenen Werte vor dem Annehmen anpassen, wie bei allen Datenänderungswünschen. Er hat das
Recht, die Vorlage direkt zu ändern.

### 4.7 Benutzeroberfläche

- `AuditHelper.auditEditMode`, `configureFormFromAuditableRights` und `transferToFormAndChangeButtonForProposaleEdit`
  erhalten einen optionalen Parameter mit dem Objekt, an dem die Rechte hängen. Ohne ihn gilt wie bisher die bearbeitete
  Entität. Die Formularwerte stammen immer aus der bearbeiteten Entität.
- `ImportTransactionEditTemplateComponent` übergibt die Vorlagengruppe aus `callParam.parentObject`.
- `ImportTransactionTemplateTableComponent` leitet `hasRightsForDeleteEntity`, `hasRightsForCreateEntity` und die
  Hervorhebung eigener Einträge (`ownerHighlight`) von `selectImportTransactionPlatform` ab. Die Prüfung verwendet
  `AuditHelper.hasRightsForEditingOrDeleteAuditable`. `hasRightsForEditingOrDeleteEntity` ist ungeeignet, weil es bei
  Objekten ohne Klasseninstanz immer `true` liefert und die Gruppen als reines JSON eintreffen.
- Der Handler für `IMPORT_TRANSACTION_TEMPLATE` in `propose.change.entity.handlers.setup.ts` wird eine eigene Klasse
  `ImportTransactionTemplatePrepareEdit`. Sie lädt die Vorlagengruppe der Vorlage und setzt sie als `parentObject`.
  Heute ist dieser Wert dort `null`. Existiert die Gruppe nicht mehr, öffnet sich kein Dialog, und die Liste der Wünsche
  wird neu geladen.
- Der Dialog zeigt den Namen der Vorlagengruppe an, damit der Empfänger eines Wunsches weiss, welche Gruppe betroffen
  ist.
- Das Ablagefeld für Dateien in `import.transaction.template.component.ts` ist ausgeblendet, wenn
  `gps.isReadOnlyUser()` zutrifft. Der Server lehnt das Hochladen dort bereits ab.

### 4.8 Abnahme

- Ein Benutzer mit Limits ändert eine Vorlage in seiner eigenen Gruppe: Die Vorlage ist geändert, es gibt keinen Wunsch.
- Derselbe Benutzer ändert eine Vorlage in einer fremden Gruppe, die er selbst erstellt hat: Die Vorlage ist
  unverändert, und der Eigentümer der Gruppe sieht den Wunsch.
- Der Eigentümer der Gruppe ist ein Benutzer mit Limits und nimmt den Wunsch an: Die Vorlage ist geändert.
- Löschen in einer fremden Gruppe wird abgelehnt.
- Ein `PUT` mit einer anderen Vorlagengruppe wird abgelehnt. Ein `PUT` mit anderem `createdBy` oder `creationTime`
  ändert diese Werte weder bei der Vorlage noch bei der Gruppe.
- Ein Wunsch mit Syntaxfehler oder belegtem Schlüssel wird abgelehnt, und `propose_change_entity` enthält keine neue
  Zeile.
- Ein Wunsch ist offen, danach geht die Gruppe durch die Übertragung in der Benutzerverwaltung von A an B: B sieht ihn
  in der Liste und im Dashboard, A nicht mehr. A kann ihn weder annehmen noch ablehnen, und es entsteht kein neuer
  Wunsch.
- Eine unbekannte ID, die ID eines Wunsches zu einer anderen Vorlage und eine zweite Entscheidung über denselben Wunsch
  werden abgelehnt, ohne etwas zu speichern.
- Annehmen und Ablehnen desselben Wunsches treffen gleichzeitig ein: Genau eine Entscheidung gilt. Bei einer Ablehnung
  ist die Vorlage unverändert.

## 5. Stufe 2 — Datenänderungswunsch für neue Vorlagen

### 5.1 Datenmodell

Die Erweiterung liegt in der Bibliothek und kennt keine Importvorlagen. Die Anweisungen stehen im selben Skript wie jene
aus §4.5.

```sql
ALTER TABLE propose_change_entity MODIFY COLUMN id_entity INT(11) NULL;
ALTER TABLE propose_change_entity ADD COLUMN IF NOT EXISTS id_parent_entity INT(11) NULL AFTER id_entity;
ALTER TABLE propose_change_entity DROP CONSTRAINT IF EXISTS CK_ProposeChangeEntity_Target;
ALTER TABLE propose_change_entity ADD CONSTRAINT CK_ProposeChangeEntity_Target
  CHECK ((id_entity IS NULL) <> (id_parent_entity IS NULL));
```

| Art | `id_entity` | `id_parent_entity` |
|---|---|---|
| Ändern | ID des Datensatzes | `NULL` |
| Erstellen | `NULL` | ID des übergeordneten Datensatzes, an dem die Rechte hängen |

`id_parent_entity` hat keinen Fremdschlüssel, weil die Tabelle für beliebige Entitäten gilt. §5.5 regelt das Aufräumen.

`propose_change_entity` gehört zur Bibliothek. Deshalb erhält `backend/grafiosch-test-integration/migration-baseline/`
das Folgeskript `V0_10_8__propose_new_entity.sql` mit denselben Anweisungen. `V0_10_0__init.sql` erzeugt
`scripts/export-grafiosch-baseline.mjs` beim nächsten Release neu.

### 5.2 Wunsch erzeugen

Ein neuer Dienst `ProposeChangeService` in `grafiosch-server-base` übernimmt das Erzeugen beider Arten, damit Dialog und
Hochladen denselben Code verwenden. Er speichert den Wunsch und dessen Felder in einer Transaktion:

- `proposeChange(entity, existingEntity, rightsEntity, updatePropertyLevels, noteRequest)` mit dem Inhalt des heutigen
  `UpdateCreate.createProposaleChange`, das ihn künftig aufruft. `id_entity` ist die ID von `existingEntity`. Rückgabe:
  ob ein Unterschied bestand und ein Wunsch entstand.
- `proposeNewEntity(entity, rightsEntity, parentProperty, updatePropertyLevels, noteRequest)`. Die Methode vergleicht
  die Entität mit einer leeren Instanz über `DataHelper.getDiffPropertiesOfEntity` und speichert zusätzlich den Wert von
  `parentProperty`, bei Vorlagen `idTransactionImportPlatform`. `id_owner_entity` ist der Ersteller von `rightsEntity`.

`UpdateCreate` erhält die Methode

```java
protected Auditable getRightsEntityForCreate(T entity)
```

mit dem Standardwert `null`. Bei `null` läuft `createEntity` wie bisher, auch für `EntityLimit` mit einer
`idProposeRequest`. `ImportTransactionTemplateResource` liefert die Vorlagengruppe aus der Anfrage; existiert sie nicht,
wird die Anfrage abgelehnt. Liefert die Methode ein Objekt, unterscheidet `createEntity` drei Fälle:

| Anfrage | Ablauf |
|---|---|
| Mit `idProposeRequest` | Annahme eines Wunsches nach §5.4 |
| Ohne `idProposeRequest`, mit Rechten am Objekt | Direkt speichern |
| Ohne `idProposeRequest`, ohne Rechte am Objekt | Wunsch erzeugen |

Vor einem neuen Wunsch laufen zwei Prüfungen für den Antragsteller: das Tageslimit für `ImportTransactionTemplate` und
`validateBeforeProposal` (§4.4). Der Wunsch zählt als eine Operation im Tageslimit. Die Obergrenze für Vorlagen gilt für
den Antragsteller nicht, weil sie gespeicherte Vorlagen nach `created_by` zählt und die Vorlage erst bei der Annahme
entsteht.

`ImportTransactionTemplateResource` erzeugt den Wunsch in einer Transaktion, welche die Zeile der Gruppe vorher mit
`PESSIMISTIC_READ` sperrt. Fehlt die Gruppe dann, wird die Anfrage abgelehnt. Das verhindert einen Wunsch zu einer
Gruppe, die gleichzeitig gelöscht wird.

Die Antwort enthält die Entität ohne ID.

### 5.3 Wunsch anzeigen

`getProposeChangeEntityWithEntity` behandelt eine leere `id_entity` als Neuerstellung: Es erzeugt eine leere Instanz,
trägt die gespeicherten Felder ein und liefert sie als `proposedEntity`. `entity` ist in diesem Fall `null`. Ein Wunsch
zum Erstellen wird beim Lesen nicht gelöscht.

`DashboardProposalRepository` zählt nur Wünsche, deren Datensatz existiert. Die Bedingung lautet künftig
`AND (p.idEntity IS NULL OR EXISTS (...))`. Die Klammer ist nötig, damit Zustand, Entität und Benutzer für beide Arten
gelten.

### 5.4 Wunsch annehmen oder ablehnen

Der Empfänger speichert den Dialog. Die Anfrage trägt eine `idProposeRequest`, aber keine ID der Vorlage. Zusätzlich zu
§4.6 gilt:

- Der Wunsch hat keine `id_entity`, und `id_parent_entity` stimmt mit der Vorlagengruppe der Anfrage überein.
- Der Benutzer hat Rechte an dieser Gruppe.
- Tageslimit und Obergrenze für `ImportTransactionTemplate` gelten für den annehmenden Benutzer.
- `validateTemplate` läuft erneut. Ist der Schlüssel inzwischen belegt, nennt die Meldung die bestehende Vorlage.

Scheitert eine Prüfung, bleibt der Wunsch offen. Das Speichern der Vorlage und der Zustand `ACCEPTED` mit der Bemerkung
gehören in dieselbe Transaktion. `created_by` der neuen Vorlage ist der annehmende Benutzer; für die Rechte ist der Wert
ohne Bedeutung.

Das Ablehnen über `updateProposeChangeEntity` benötigt keine Änderung.

### 5.5 Vorlagengruppe löschen

Eine Gruppe ohne Vorlagen darf gelöscht werden, auch wenn offene Wünsche zum Erstellen bestehen.
`ImportTransactionPlatformResource` überschreibt `deleteById` und führt in einer Transaktion zuerst das Löschen der
Gruppe samt `flush` und danach das Löschen dieser Wünsche aus. Verhindert ein Handelsplattform-Plan
(`FK_Tradingplatform_ImpTransPlatform`) das Löschen der Gruppe, bleiben alle Wünsche erhalten.

Die Bibliothek stellt dafür in `ProposeChangeEntityJpaRepository` eine Anweisung nach `entity`, `id_parent_entity` und
offenem Zustand bereit. Sie löscht in `propose_request`; die abhängigen Zeilen folgen über deren Fremdschlüssel.

### 5.6 Hochladen

`saveImportedTemplate` verwendet in einer fremden Gruppe `ProposeChangeService`. Als Begründung (`note_request`) dient
der Dateiname. Die Methode setzt die Gruppen-ID vor jeder Prüfung.

Existiert die Vorlage, arbeitet die Methode mit einer Kopie der gespeicherten Vorlage samt ID und Version und überträgt
mit `DataHelper.updateEntityWithUpdatable` nur die Dateifelder darauf. Die gespeicherte Vorlage bleibt als
Vergleichsstand unverändert.

`SuccessFailedImportTransactionTemplate` verliert `notOwner` und erhält drei Zähler:

| Zähler | Bedeutung |
|---|---|
| `proposedNew` | Wunsch zum Erstellen gespeichert |
| `proposedUpdated` | Wunsch zum Ändern gespeichert |
| `unchanged` | Datei bewirkt nichts Neues, nichts gespeichert |

`unchanged` gilt in eigenen und fremden Gruppen, und zwar in zwei Fällen:

- Zweck und Text der Datei entsprechen der gespeicherten Vorlage. Der Textvergleich lässt die Zeile `templatePurpose=`
  weg, vereinheitlicht die Zeilenenden und entfernt Leerraum am Anfang und Ende des ganzen Textes. Der Export versetzt
  diese Zeile und verwendet die Zeilenenden des Servers, der Dialog entfernt den äusseren Leerraum. Leerzeichen
  innerhalb des Textes zählen als Unterschied.
- Derselbe Benutzer hat bereits einen offenen Wunsch mit denselben Feldern zur selben Vorlage oder, bei einer neuen
  Vorlage, zur selben Gruppe.

Jede Datei zählt genau einmal, und der Zähler steigt erst nach dem Speichern:

- Dateinamen mit fehlenden Teilen, unbekannter Kategorie oder unbekannter Dokumentart zählen als `fileNameError`. Heute
  brechen sie das Hochladen ab.
- Fehler aus `validateTemplate` zählen als `contentError`. Die übrigen Dateien werden weiter verarbeitet.

Jede gespeicherte Vorlage und jeder Wunsch verbraucht eine Einheit des Tageslimits. `unchanged` wird vor dem Limit
geprüft und verbraucht keine. Reicht das Limit nicht für alle Dateien, endet das Hochladen wie bisher mit der
Limitmeldung, und die bereits verarbeiteten Dateien bleiben gespeichert. Die Oberfläche lädt die Vorlagen auch in diesem
Fall neu. Der Benutzer kann später dieselben Dateien nochmals hochladen; die erledigten zählen dann als `unchanged`.

`UPLOAD_TEMPLATES_SUCCESS` nennt die neuen Zähler auf Deutsch und Englisch. Im Frontend ändern sich die Schnittstelle in
`import.transaction.template.service.ts` und die Übergabe der Werte in `import.transaction.template.component.ts`.

### 5.7 Benutzeroberfläche

- Der Menüpunkt zum Erstellen ist in jeder Gruppe aktiv. In einer fremden Gruppe öffnet der Dialog im Modus
  `CHANGE_REQUEST` mit dem Begründungsfeld und der Schaltfläche **Datenänderungsantrag speichern**.
- `AuditHelper.auditEditMode` und `transferToFormAndChangeButtonForProposaleEdit` wählen für eine neue Entität heute
  immer `DIRECT_EDIT`. Mit dem Rechteobjekt aus §4.7 entscheidet dieses auch bei einer neuen Entität: ohne Rechte
  `CHANGE_REQUEST`, mit Rechten und vorhandenem Wunsch `PROPOSAL_REVIEW`, sonst `DIRECT_EDIT`.
- `AuditHelper.oldValueLabel` zeigt bei einer Neuerstellung keine alten Werte an.
- `SimpleEntityEditBase.submit` meldet heute immer `MSG_RECORD_SAVED`. Enthält die Antwort auf eine neue Entität keine
  ID, erscheint stattdessen nur eine eigene Meldung, dass die Vorlage erst nach der Annahme wirkt, und der Dialog
  schliesst mit `ProcessedAction.NO_CHANGE`. Der neue Schlüssel gehört zur Bibliothek und wird auf Deutsch, Englisch und
  Französisch erfasst.
- Die Tabellen **Ihre Datenänderungswünsche** und **Datenänderungswunsch für Sie** zeigen in der letzten Spalte an, ob
  ein Wunsch einen Datensatz erstellt oder ändert.

### 5.8 Abnahme

- Ein Benutzer mit Limits erstellt eine Vorlage in einer fremden Gruppe: `imp_trans_template` bleibt unverändert, der
  Eigentümer der Gruppe sieht den Wunsch, und ein Import verwendet die Vorlage nicht.
- Der Eigentümer nimmt ohne Anpassung an: Die Vorlage existiert mit allen Werten des Wunsches, der Wunsch ist
  angenommen.
- Der Eigentümer lehnt ab: Es entsteht keine Vorlage, der Antragsteller sieht die Bemerkung.
- Zwei Wünsche mit gleichem Schlüssel: Der zweite lässt sich nicht annehmen und bleibt offen, auch wenn beide Annahmen
  gleichzeitig eintreffen.
- Der annehmende Benutzer ist an seiner Obergrenze: Der Wunsch bleibt offen. Nach dem Löschen einer Vorlage gelingt die
  Annahme.
- Ein unbeteiligter Benutzer mit Limits sendet die Annahme direkt an den Server: Sie wird abgelehnt. Dasselbe gilt für
  einen Änderungswunsch, der als Neuerstellung angenommen werden soll, und umgekehrt.
- Hochladen von drei Dateien in eine fremde Gruppe (neu, geändert, identisch): Jeder der drei Zähler steht auf 1. Der
  Wunsch zum Ändern nennt die bestehende Vorlage, deren Text unverändert ist. Nochmaliges Hochladen ergibt dreimal
  `unchanged`.
- Eine im Dialog angelegte Vorlage wird exportiert und wieder hochgeladen: `unchanged`, auch bei ausgeschöpftem
  Tageslimit.
- Hochladen einer gültigen, einer fehlerhaften und einer weiteren gültigen Datei: Die fehlerhafte zählt als
  `contentError`, die beiden anderen sind verarbeitet.
- Löschen einer Gruppe mit offenem Wunsch zum Erstellen: Gruppe und Wunsch sind gelöscht. Verhindert ein
  Handelsplattform-Plan das Löschen, bestehen beide weiter.

## 6. Tests

Die Regeln hängen an Datenbank und Anmeldung. Sie werden deshalb als Integrationstest gegen die Testdatenbank geprüft,
nicht mit nachgebildeten Repositories.

- `ImportTransactionTemplateResourceTest` deckt §4.8 und §5.8 ab. Die Klasse steht in `ResourceTestSuite_1` nach
  `ImportTransactionPlatformResourceTest`, verwendet eine eigene Gruppe je Benutzer und löscht ihre Daten wieder. Das
  Tageslimit aus `limit_entity.csv` (10 Vorlagen für Benutzer mit Limits) begrenzt die Zahl der Schritte je Benutzer.
- `DashboardPersistenceTest` in `grafiosch-test-integration` erhält einen Wunsch ohne `id_entity`.
- `ImportTransactionTemplateUploadTest` bleibt gültig. Der Test erzeugt die Klasse ohne Spring; die Vorlagengruppe wird
  deshalb erst in `saveImportedTemplate` geladen.
- `DegiroAccountImportResourceTest` akzeptiert beim Hochladen auch `unchanged`.
- `audit.helper.spec.ts` prüft die Modi mit einem Rechteobjekt, auch für eine neue Entität.
- Ein neuer Playwright-Test `382-import-template-proposal.spec.ts` verwendet zwei gewöhnliche Benutzer: A beantragt eine
  Vorlage in der Gruppe von B und sieht die eigene Meldung, aber keine neue Zeile. B öffnet den Wunsch, sieht Gruppe,
  Werte und Begründung und nimmt an. A sieht den Wunsch als angenommen.

## 7. Benutzerhandbuch

- `basedata/imptranstemplate`: Rechte nach Vorlagengruppe, Datenänderungswunsch beim Erstellen und Hochladen, eigene
  Vorlagengruppe als Weg ohne Zustimmung, Bedeutung der Zähler nach dem Hochladen.
- `shared/content/fragments/proposechange`: Ein Datenänderungswunsch kann auch einen neuen Datensatz betreffen. Das
  Fragment gilt für mehrere Produkte und wird auf Deutsch, Englisch und Französisch angepasst.

## 8. Entscheidungen

| Frage | Entscheidung | Grund |
|---|---|---|
| Woran hängen die Rechte? | An der Vorlagengruppe | Eine Vorlage wirkt auf alle Importe der Gruppe. |
| Behält der Ersteller einer Vorlage Rechte in einer fremden Gruppe? | Nein | Eine bewilligte Vorlage liesse sich sonst ohne Zustimmung ändern. |
| Wie wird eine beantragte Vorlage gespeichert? | Als Datenänderungswunsch ohne `id_entity` | Eine inaktive Vorlage müsste jede Importabfrage ausfiltern. |
| Wo liegt die Neuerstellung per Wunsch? | In der Bibliothek, für Entitäten nur auf ausdrückliche Wahl aktiv | Andere geteilte Daten können sie später nutzen, ihr Verhalten bleibt unverändert. |
| Darf der Empfänger einen Wunsch vor der Annahme anpassen? | Ja | Er darf die Vorlage ohnehin direkt ändern, und es gilt für alle Datenänderungswünsche. |
| Wessen Obergrenze zählt bei einer beantragten Vorlage? | Jene des annehmenden Benutzers | Er wird Ersteller der Vorlage. |

## 9. Nicht enthalten

- Rechte an anderen geteilten Daten, etwa Handelsplattform-Plänen oder Anlageklassen.
- Eigentümer anderer geteilter Daten, die spätere Flyway-Skripte mit der ID 1 anlegen.
- Der Zustand vor der Registrierung des Hauptadministrators: Registriert sich ein anderer Benutzer zuerst, gehören ihm
  bis zur Aufgabe `MOVE_CREATED_BY_USER_TO_OTHER_USER` alle mitgelieferten Daten mit der ID 1.
- Werkzeuge für KI-Assistenten zum Prüfen und Speichern von Importvorlagen.
- Eine Warnung, wenn eine neue Vorlage denselben Beleg erkennt wie eine bestehende.
