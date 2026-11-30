# Analyse, Alternativideen und X-Ray-Erweiterung zu `sector_classification_concept.md`

**Geprüfte Code-Basis:** Backend `0.40.3`, Frontend Angular `22`, höchste berücksichtigte Architektur-Konventionen aus `AGENTS.md`, `CLAUDE.md`, `backend/CLAUDE.md` und `frontend/CLAUDE.md`.

Dieses Dokument analysiert die bestehende Spezifikation `specification/sector_classification_concept.md`, benennt technische Konflikte mit bestehenden Grafioschtrader-Konventionen, beleuchtet das Problem abweichender Sektor-Taxonomien zwischen kostenlosen/günstigen Datenquellen und entwirft darauf aufbauend eine Architektur für ein **Grafioschtrader X-Ray** nach dem Vorbild von [Parqet X-Ray](https://parqet.com/) – erweitert um Grafioschtrader-spezifische Stärken wie Hebel-/Short-Exposures (`leverageFactor`), Mehrwährungs-Bewertung und bestehende Stammdaten (`issuerCountry`, `productLink`, `InstrumentLogo`).

---

## 1. Gesamtwürdigung der bestehenden Spezifikation

### 1.1 Was `sector_classification_concept.md` sehr gut löst
- **Saubere Trennung von `Assetclass.subCategoryNLS`:** Die bestehende Unterkategorie bleibt für die geografische/strategische Anlageklassen-Gliederung erhalten, während Sektoren als unabhängige Dimension in Seitentabellen modelliert werden.
- **Ehrliche Residual-Behandlung (`non-equity`, `unclassified`):** Keine stille Hochskalierung unvollständiger Verteilungen auf 100 % (der Fehler in Ghostfolio bei Misch- und Anleihenfonds wird in §6.3 über `topHoldings.stockPosition` sauber vermieden).
- **Mapping in der Datenbank (`sector_provider_map`) statt im Code:** Unbekannte Provider-Strings gehen nicht stillschweigend in einem Sammeltopf `Other` unter, sondern werden als `UNMAPPED` sichtbar gemacht.
- **Atomare Publikation & Provenienz:** Fehlerhafte Refresh-Läufe überschreiben kein gültiges bestehendes Profil (`security_sector_profile` vs. `security_sector_source`).
- **Lizenzbewusstsein:** Keine Übernahme geschützter GICS-Codes/Hierarchietexte und kein Weiterverteilen von Emittenten-Daten über GTNet.

### 1.2 Die zentrale strategische Lücke im Hinblick auf X-Ray und Taxonomie-Konsistenz
Die bestehende Spezifikation betreibt bereits den höchsten Aufwand im Datenabruf – nämlich das Herunterladen vollständiger ETF-Holdings-Dateien von Emittenten wie iShares, Xtrackers und SPDR (z. B. 1 273 Einzelpositionen beim *iShares Core MSCI World*) –, **verwirft aber sämtliche Einzelpositionen, ISINs und Länder unmittelbar nach dem Aufsummieren der Sektorspalte**.

Das hat zwei gravierende Nachteile:
1. **Kein X-Ray möglich:** Ohne Persistierung der Fonds-Konstituenten lassen sich weder versteckte Klumpenrisiken (z. B. *Apple/NVIDIA/Microsoft* gleichzeitig als Einzelaktie + im MSCI World + im S&P 500 + im Tech-ETF) noch ETF-Überschneidungen (Overlap) aufdecken.
2. **Unlösbare Taxonomie-Brüche auf Summenebene:** Ein *Vanguard FTSE All-World* klassifiziert nach **ICB** (*Alphabet* und *Meta* = `Technology`), ein *iShares MSCI World* nach **GICS** (*Alphabet* und *Meta* = `Communication Services`) und *Yahoo Finance* klassifiziert Einzelaktien nach **Morningstar** (*Uber* = `Technology`, während GICS *Uber* als `Industrials` führt). Wer nur voraggregierte Sektorsummen verschiedener Quellen addiert, mischt zwangsläufig inkompatible Sektor-Definitionen. Löst man ETFs hingegen bis auf die Konstituenten (ISIN) auf, erhält jedes Unternehmen in Grafioschtrader **genau einen kanonischen Sektor** – egal ob direkt gehalten oder über fünf verschiedene ETFs.

---

## 2. Konkrete technische und fachliche Befunde zu `sector_classification_concept.md`

Bei der Prüfung gegen den aktuellen Quellcode (`0.40.3`) und die Repository-Richtlinien zeigen sich sieben Punkte, die vor einer Implementierung korrigiert werden sollten:

### 2.1 Verstoss gegen die GT-Numerik-Regel (`DECIMAL(5,2)` statt `DOUBLE`)
- **Befund (`§5.4`):** In `security_sector_weight` ist `weight DECIMAL(5,2) NOT NULL` spezifiziert.
- **Konflikt mit `backend/CLAUDE.md` (*Numeric Types — `double`, Never `BigDecimal`*):** Grafioschtrader verwendet im gesamten Datenbankschema **keine einzige `DECIMAL`-Spalte**. Alle Beträge, Quoten, Faktoren und Prozentwerte sind in SQL als `DOUBLE` und in Java als `double`/`Double` zu führen. Zudem führt `@Digits` auf Fließkommaspalten beim Hibernate-Start zu einem Fehler (*"scale has no meaning for SQL floating point types"*).
- **Korrektur:** `weight DOUBLE NOT NULL` in `security_sector_weight`; Rundung beim Schreiben über `DataHelper.round(weight, 2)` mit Ausgleich der Rundungsdifferenz auf dem grössten Posten; Validierung in dynamischen Formularen über `@DynamicFormField(..., integerLimit = 3, fractionLimit = 2)`.

### 2.2 `ExportMyData` / `DeleteMyData` und `ExportDefinitionCoverageTest` (`§5.3`, `§5.7`)
- **Problem A – `multilinguestring`-Kollision bei `OMITTED_TABLES`:** `sector.name_nls` referenziert `multilinguestring(id)`. `ExportDeleteHelper.exportDefinitions` exportiert `multilinguestring` und `multilinguestrings` vollständig (`TENANT_USER.NONE`, `EXPORT_USE`). Steht `sector` hingegen in `OMITTED_TABLES`, entstehen beim Re-Import in eine frische Datenbank ID-Konflikte oder verschobene Übersetzungen, sobald `multilinguestring`-IDs zwischen Quell- und Zielinstanz abweichen oder ein Admin die Taxonomie erweitert hat (aus genau diesem Grund wird `Assetclass` in `MyDataExportDeleteDefinition` mitexportiert).
  - *Lösung:* Entweder `sector` und `sector_provider_map` als globale Referenzdaten (`TENANT_USER.NONE`, `EXPORT_USE`) vor `security` mitexportieren – oder bei einer festen flachen/zweistufigen Taxonomie auf `multilinguestring` verzichten und die Übersetzungen wie bei Enums über `messages.properties` / `messages_de.properties` (`SECTOR_TECHNOLOGY` usw.) führen.
- **Problem B – Verlust manueller Admin-Arbeit beim Export:** Werden `security_sector_profile` und `security_sector_source` pauschal ausgelassen, gehen beim Instanz-Umzug via *Export my data* alle manuell gepflegten Profile (`source = MANUAL`, inkl. `manual_reason`) sowie alle mühsam hinterlegten `source_ref`-URLs verloren. Anders als `security_fundamental` sind `MANUAL`-Profile und `source_ref`-Einträge **keine** rein reproduzierbaren Systemdaten.
- **Problem C – `manual_id_user` bei Kontolöschung:** Falls `manual_id_user` in `security_sector_profile` einen Foreign Key auf `user(id_user)` erhält, schlägt `ExportDefinitionCoverageTest.restrictingKeysAreResolved()` fehl, sofern nicht `ON DELETE SET NULL` definiert ist.
- **Problem D – Mandanten-private Wertpapiere (`Security.idTenantPrivate != null`):** In `§1 #9` und `§9` dürfen ausschliesslich Administratoren (`ROLE_ADMIN`) manuelle Sektorprofile erfassen. GT unterstützt jedoch mandanten-private Wertpapiere (`idTenantPrivate != null`, z. B. nicht-kotierte Beteiligungen, Säule-3a-Fonds, Hausbank-Fonds). Ein normaler Nutzer kann für sein privates Papier kein Sektorprofil hinterlegen, und der Admin sieht private Wertpapiere fremder Mandanten im regulären Arbeitsfluss nicht.
  - *Lösung:* Für `security.getIdTenantPrivate() != null` sollte der besitzende Mandant ein manuelles Profil pflegen dürfen (abgesichert über `DailyLimitService` / `entity_limit` und beim Löschen des Tenants über `ON DELETE CASCADE` auf `security` automatisch bereinigt). Für globale Wertpapiere bietet sich die Integration in den bestehenden `ProposeChangeEntity`-Workflow an.

### 2.3 Kritische Falle bei synthetischen ETFs (Swap-ETFs) in Emittenten-Dateien (`§3.2`, `§6.2`)
- **Befund:** Synthetisch replizierende UCITS-ETFs (sehr verbreitet bei **Xtrackers**, **Invesco** und **Amundi**, z. B. *Xtrackers S&P 500 Swap* oder *Xtrackers MSCI Emerging Markets Swap*) halten physisch ein **Trägerportfolio (Substitute Basket)** und tauschen dessen Rendite per Total-Return-Swap gegen den Zielindex.
- **Risiko:** Im Trägerportfolio eines *MSCI Emerging Markets Swap ETF* oder *ShortDAX ETF* liegen häufig japanische, US-amerikanische oder europäische Standardaktien, die nichts mit dem abgebildeten Markt zu tun haben. Liest `XtrackersSectorConnector` blind `/constituent/{ISIN}/` (den Substitute Basket) statt der **Index-Konstituenten**, weist GT einem Schwellenländer- oder Short-ETF völlig falsche Sektoren, Länder und Einzelaktien zu!
- **Lösung:** Emittenten-Konnektoren müssen bei Swap-ETFs zwingend die **Index-Zusammensetzung (Reference Index Constituents)** lesen (genauso verfährt Parqet X-Ray). Wo eine Datei nur das Trägerportfolio bzw. einen Swap-Kontrakt ausweist (erkennbar an Swap-Zeilen oder stark abweichendem Basket-Header), darf das Trägerportfolio **nicht** als ökonomische Sektor-/X-Ray-Exposition publiziert werden.

### 2.4 Vermeidbare Handarbeit bei iShares (`Security.productLink` + Screener-API, `§3.2`, `§11 Q1`)
- **Bestehendes Feld `Security.productLink` (`Security.java:158`) nutzen:** Bei zahlreichen Instrumenten in GT ist `productLink` bereits mit der Produktseite des Emittenten gefüllt (z. B. `https://www.ishares.com/ch/privatkunden/de/produkte/251882/ishares-core-msci-world-ucits-etf/`). Die numerische BlackRock-`productId` (`251882`) ist über alle Sprach- und Länderportale hinweg identisch. Der `IsharesSectorConnector` kann die `productId` per Regex (`/products?/(\d+)/`) direkt aus `Security.productLink` extrahieren und damit den englischen CSV-Endpunkt aufrufen – ohne dass der Administrator `source_ref` doppelt pflegen muss (`source_ref` dient nur noch als optionaler Override).
- **Vollautomatische Auflösung von `Q1` (ISIN → iShares `productId`):** BlackRock publiziert für seine Länderportale strukturierte JSON-Screener-Dateien (`product-screener-v3.jsn`, u. a. für `ch`, `de`, `uk`, `us`), z. B.:
  - CH: `https://www.ishares.com/ch/landing/en/product-screener/product-screener-v3.jsn?dcrPath=/templatedata/config/product-screener-v3/data/ch/en/product-screener/product-screener&siteEntryPassthrough=true`
  - DE: `https://www.ishares.com/de/private-anleger/de/product-screener/product-screener-v3.jsn?dcrPath=/templatedata/config/product-screener-v3/data/de/de/product-screener/product-screener&siteEntryPassthrough=true`
  Ein einmaliger Download pro Task-Lauf liefert ein In-Memory-Verzeichnis `ISIN → (productId, slug, localExchangeTicker)` für sämtliche europäischen und Schweizer iShares-Fonds. Damit entfällt die manuelle URL-Pflege nahezu vollständig.

### 2.5 Abgeleitete Instrumente und CFDs (`§3.1`, `§11 Q5`)
- In `§11 Q5` heisst es, GT kenne heute keine Basiswert-Referenz auf CFDs. Tatsächlich besitzt `Security` bereits `idLinkSecuritycurrency` (`Security.java:224`, `isDerivedInstrument()`) sowie `securityDerivedLinks`. Ist bei einem CFD, Zertifikat oder abgeleiteten Instrument `idLinkSecuritycurrency` auf eine Aktie oder einen ETF gesetzt, kann `DerivedSectorConnector` dessen Sektor- bzw. X-Ray-Profil direkt übernehmen (multipliziert mit `leverageFactor` in der Exposure-Sicht).

### 2.6 View A (`dominantSector`): Hibernate-L2-Cache-Fehler & Verzerrung bei Welt-ETFs (`§7.1`)
- **Technisches Risiko (L2-Cache-Mutation):** `Security` wird im Hibernate Second-Level-Cache gehalten. Schreibt `SecurityGroupBySectorReport` einen in die Benutzersprache übersetzten String in ein transientes Feld `Security.dominantSector`, teilen sich nebenläufige Anfragen (z. B. ein deutscher und ein englischer Benutzer) unter Umständen dieselbe gecachte Instanz oder überschreiben sich gegenseitig. Besser ist die Übergabe des sprachneutralen `sectorCode` (Übersetzung im Frontend via NLS) oder eines separaten Feldes auf `SecurityPositionSummary` (`SecurityPositionSummary` wird pro Report-Aufruf neu instanziiert).
- **Fachliche Irreführung bei breit gestreuten ETFs:** In View A wird ein *MSCI World ETF* (ca. 26 % Technologie, 74 % übrige Branchen) wegen seines grössten Einzelsektors mit **100 % seines Depotwerts** unter `Technology` ausgewiesen. Ein Depot, das nur aus einem Welt-ETF besteht, erscheint in View A als „100 % Technologie-Depot“.
  - *Verbesserungsvorschlag:* Ein Fonds erhält in View A nur dann einen Einzelsektor als Gruppenschlüssel, wenn dieser Sektor z. B. **mindestens 50 % (oder 60 %)** Gewicht ausmacht (echter Themen-/Branchen-ETF wie *MSCI World Information Technology*). Liegt kein Sektor über diesem Schwellenwert, wird das Instrument in View A ehrlich der Gruppe **`Diversified / Broad Market` (`diversified`)** zugeordnet – mit klarem Verweis auf View B / X-Ray für die anteilige Durchleuchtung.

### 2.7 View B (`§7.2`): Fehlender Cash-Einbezug und Short-Darstellung im Diagramm
- **Cash-Option:** `SecurityaccountResource` bietet bei Assetklassen bewusst `assetclasstype` (ohne Cash) und `assetclasstypewithcash` (mit Cash als Pseudo-Wertpapier) an. Genauso sollte View B / X-Ray wahlweise die Kontoguthaben (`Cash`) einbeziehen können, damit Anleger sehen, ob z. B. Technologie 30 % des *Aktienanteils* oder 18 % des *Gesamtvermögens inkl. Liquidität* ausmacht.
- **Negative Exposures im Chart:** Bei Short-ETFs (`leverageFactor = -1` oder `-2`) wird `exposure_k` negativ (`§7.2`). Ein Kreisdiagramm (`Plotly` Pie Chart in `chart.general.purpose.component.ts`) kann negative Werte weder sinnvoll darstellen noch auf 100 % normieren. Für die Exposure-Ansicht (oder generell als Umschalter im X-Ray) eignet sich ein **horizontales Balkendiagramm (gruppiert: Marktwert vs. Netto-Exposure)** deutlich besser.

---

## 3. Das Problem „Möglichst dieselbe Sektor-Klassifizierung“

### 3.1 Warum gleiches Vokabular noch keine gleiche Klassifizierung bedeutet
Selbst wenn alle Anbieter auf 11 Sektoren abgebildet werden, nutzen die am Markt verfügbaren Quellen **drei unterschiedliche Klassifizierungs-Standards**:

| Merkmal | **GICS** (MSCI & S&P) | **Morningstar GECS** | **ICB** (FTSE Russell / STOXX) |
|---|---|---|---|
| **Typische Quellen** | iShares, SPDR, Amundi/UBS/Xtrackers (MSCI- & S&P-ETFs), FinanceDatabase | **Yahoo Finance**, **EODHD** (Standard-Sektor), **FMP** | **Vanguard** (FTSE-ETFs), STOXX-ETFs (iShares STOXX, Xtrackers STOXX) |
| **Struktur** | 11 Sektoren → 25 Industry Groups → 74 Industries → 163 Sub-Industries | 3 Super-Sektoren (*Cyclical, Defensive, Sensitive*) → 11 Sektoren → 145 Industries | 11 Industries → 20 Supersectors → 45 Sectors → 173 Subsectors |
| **Beispiel *Uber*** | `Industrials` (Transportdienstleister) | `Technology` (Software – Application) | `Consumer Discretionary` / `Industrials` |
| **Beispiel *Alphabet & Meta*** | `Communication Services` | `Communication Services` | **`Technology`** (!) |
| **Beispiel *Netflix & Disney*** | `Communication Services` | `Communication Services` | **`Consumer Discretionary`** (Media) |
| **Beispiel *Visa & Mastercard*** | `Financials` (seit GICS-Reform 03/2023; davor `IT`) | `Financial Services` | `Industrial Goods & Services` / `Financials` (je nach Index-Generation) |

**Konsequenz in der Praxis:**
Hält ein Anleger *Alphabet* direkt (via Yahoo → `Communication`), dazu einen *iShares Core S&P 500* (GICS → *Alphabet* in `Communication`) und einen *Vanguard FTSE All-World* (ICB → *Alphabet* in `Technology`), dann wird **dieselbe Firma im selben Portfolio zwei verschiedenen Sektoren zugeschlagen**, solange man nur Sektor-Summen oder Roh-Sektorspalten der jeweiligen Quelle addiert! Beim *Vanguard FTSE All-World* macht allein die ICB-Einstufung von Alphabet und Meta ca. 4–5 Prozentpunkte Verschiebung zwischen `Communication` und `Technology` aus.

### 3.2 Zwei Lösungswege für maximale Konsistenz in Grafioschtrader

#### Weg 1: Homogene Leit-Taxonomie durch Kanonisierung pro ISIN (Empfohlen, synergetisch mit X-Ray)
Statt dem Sektor-Label eines Fonds blind zu vertrauen, wird die Sektor-Zuordnung **am zugrundeliegenden Unternehmen (`ISIN`)** verankert:
1. Als **kanonische Leit-Taxonomie** in GT dienen die **11 GICS-nahen Wirtschaftssektoren** (wie in `§4` definiert, optional gruppierbar in die 3 Makro-Cluster *Zyklisch*, *Defensiv*, *Sensitiv*).
2. Jede Aktie – egal ob als `Security` in GT erfasst oder als Konstituent innerhalb eines ETFs (`xray_constituent_master`) – besitzt **genau eine kanonische `id_sector`** nach klarer Quellen-Priorität (z. B. `MANUAL` → GICS-Emittentenstammdaten wie iShares/SPDR/EODHD-`GicSector` → FinanceDatabase → Eulerpool → Yahoo/Morningstar → ICB).
3. Wenn GT einen ETF über seine Konstituenten-Liste einliest (z. B. *Vanguard FTSE All-World* mit ISINs pro Aktie), schlägt der Resolver für jede enthaltene ISIN zuerst in `xray_constituent_master` nach:
   - Da *Alphabet (`US02079K3059`)* dort bereits aus GICS-Quellen als `communication` hinterlegt ist, wird *Alphabet* **auch innerhalb des Vanguard-FTSE-ETFs automatisch als `communication` gezählt**!
   - Nur für Nebenwerte im ETF, deren ISIN noch keinen kanonischen Eintrag hat, wird der mitgelieferte Sektor des ETF-Files über `sector_provider_map` übernommen (und mit niedrigerer Priorität im Master hinterlegt, bis eine höherpriore Quelle ihn verfeinert).
4. **„Master-Universe Seeding“ (Gratis-Hebel):** Lädt GT periodisch die frei verfügbaren Holdings-Dateien von nur **3 bis 4 breit gestreuten Referenz-ETFs** herunter (z. B. *iShares Core MSCI World*, *iShares Core MSCI EM IMI*, *iShares MSCI World Small Cap*, *iShares STOXX Europe 600*), erhält die lokale GT-Instanz auf einen Schlag für **rund 7 500 bis 9 000 globale Aktien** konsistente, tagesaktuelle **GICS-nahe Sektor- und Länderzuordnungen** – komplett kostenlos! Davon profitieren sofort auch sämtliche direkt gehaltenen Einzelaktien und alle Nicht-GICS-ETFs (wie Vanguard).

#### Weg 2: Falls kein Konstituenten-Look-Through verfügbar ist (Aggregat-Fallback)
Für Fonds ohne maschinenlesbare Konstituenten-Liste (z. B. klassische aktive Hausbank-Fonds oder reine Yahoo-/EODHD-Sektorsummen) sind **Yahoo Finance**, **EODHD (`Sector_Weights`)** und **FMP** untereinander sehr konsistent, weil alle drei auf der **11er-Morningstar-Systematik** basieren. Zwischen Morningstar und GICS stimmen ~92–95 % der Marktkapitalisierung überein (Abweichungen betreffen primär Plattform-Werte wie *Uber* oder Einzelhändler an der Grenze zyklisch/defensiv wie *Walmart/Costco/Target*). Das verbleibende Delta ist für Fallback-Fonds gut vertretbar, sollte aber in der UI über die Provenienz (`Quelle: Yahoo / Morningstar-Schema`) transparent erkennbar bleiben.

---

## 4. Bewertung kostenloser und sehr günstiger Datenquellen für Grafioschtrader

### 4.1 Übersichtstabelle der Kandidaten

| Quelle | Kosten | GT-Integration heute | Einzelaktien (Sektor/Land) | UCITS-ETFs (IE/LU/CH/DE) | US-ETFs | ETF-Einzelwerte (X-Ray) | Sektor-Systematik | Bewertung für GT |
|---|---|---|---|---|---|---|---|---|
| **Emittenten-Feeds** (iShares, Xtrackers, Vanguard, UBS, Amundi, SPDR, Invesco, Swisscanto/ZKB) | **$0** | Neu (CSV/XLSX/JSON) | Indirekt (~9 000 Aktien via Index-ETFs!) | **Exzellent** (Autoritativ, täglich) | **Exzellent** | **Vollständig (100 %)** | GICS (iShares, SPDR, MSCI-ETFs) / ICB (Vanguard, STOXX) | **Pflicht-Kernquelle Nr. 1 für ETFs & X-Ray** |
| **Eulerpool API** | **$0** (Free Tier bis 100k Calls/Mt.) / Paid ab ~$99 | **Vorhanden!** (`EulerpoolFeedConnector` + API-Key) | Gut (direkt per **ISIN**!) | Zu prüfen per Probe (`/api/1/etf/...`) | Gut | Ja (`/etf/holdings`, `/etf/sectors`, `/etf/countries`) | GICS-/Standard-11 | **Sofort in Probe aufnehmen!** In `sector_classification_concept.md` übersehen |
| **Yahoo Finance** (`quoteSummary`) | **$0** (inoffiziell) | **Vorhanden!** (`YahooFundamentalConnector`, `CrumbManager`) | Sehr gut (global) | Gut (~72 % Abdeckung lt. Probe) | Sehr gut | **Nur Top 10** (`topHoldings.holdings`) + volle Sektorsummen | Morningstar (11 Sektoren) | **Idealer Gratis-Fallback** für Aktien & Fonds ohne Emittenten-Parser |
| **FinanceDatabase** (`JerBouma`, MIT) | **$0** (GitHub CSV) | Neu (lokaler CSV-Cache) | Sehr gut (118k Aktien, offline) | Keine Sektorgewichte | Keine Sektorgewichte | Nein | GICS-nah (11 Sektoren, kuratiert) | **Sehr guter schneller Basis-Matcher** für Einzelaktien |
| **SEC EDGAR (`Form N-PORT`)** | **$0** (offiziell, XML/JSON) | SEC-Client vorhanden (`FundamentalSource.SEC`) | Nein (keine GICS-Codes im Filing) | Nein | **100 % aller US-ETFs & Fonds** (inkl. ProShares!) | **Vollständig** (mit ISIN/CUSIP & exaktem Gewicht) | Via ISIN-Join gegen Master-Tabelle | **Sehr stark für US-ETFs** (z. B. die 15 ProShares-ETFs in GT!) |
| **EODHD** (*Fundamentals Plan*) | **~$19.99 / Mt.** (einmaliges Laden & Kündigen oder Dauerabo) | **Vorhanden!** (`EodHistoricalDataConnector`, `MicProviderMap`) | **Exzellent** (liefert `Sector` **und** `GicSector` / `GicGroup`!) | **Sehr gut** (`ETF_Data.Sector_Weights`, `World_Regions`, `Holdings`) | **Exzellent** | **Sehr gut** (`Top_10` + volle `Holdings`) | Morningstar + explizite GICS-Felder bei Aktien! | **Bester Low-Cost-Allrounder** für Selbsthoster mit Budget ~$20/Mt. |
| **Financial Modeling Prep (FMP)** | **$19–$29 / Mt.** (Starter); volle ETF-Holdings teils erst höhere Tiers | Neu | Sehr gut | Mittel (US-fokuslastiger als EODHD) | Sehr gut | Ja, aber Tarif-Einschränkungen bei Starter beachten | Morningstar-nah (11 Sektoren) | Optionaler Paid-Connector nach EODHD |
| **Finnhub / Twelve Data** | Free Tier stark limitiert / Paid teuer | **Vorhanden** | Nur US im Free Tier (`Finnhub`) | Kaum im Free Tier | Nur Paid | Nur Paid | Eigene / SIC / NAICS | Für Sektor/X-Ray kaum Mehrwert gegenüber Yahoo + FinDB + Eulerpool |
| **Elbstream API** (Parqet Spin-off) | Logo-API gratis (mit Link); X-Ray/Holdings nur B2B | Neu | Exzellent (ISIN-basiert) | Exzellent (DACH/UCITS-Fokus) | Exzellent | Vollständig (Parqet-Datenbasis) | Einheitlich (GICS-nah) | Für Open-Source/Privatnutzer preislich ungeeignet (reines B2B-Pricing) |
| **Lokales/Cloud-LLM via Spring AI** | **$0** (Ollama lokal) oder Cent-Beträge | **Vorhanden!** (`spring-ai` 2.0.3: Ollama, OpenAI, Anthropic, Gemini) | Für exotische Einzelaktien / Nebenwerte | Nein (Halluzinationsgefahr bei Gewichten) | Nein | Nein | Prompt-gebunden exakt auf GT-11-Sektoren | **Smarter Lückenschluss** für Admin-Vorschläge bei unaufgelösten Einzelaktien |

### 4.2 Wichtige Detailerkenntnisse zu den Quellen

1. **Eulerpool als ungenutzter Schatz im bestehenden GT-Code:**
   Grafioschtrader besitzt bereits `EulerpoolFeedConnector` inkl. `SubscriptionType.EULERPOOL_FREE` und Token-Bucket-Ratenbegrenzung (`5 req/s`). Eulerpool adressiert Instrumente primär über die **ISIN** (vermeidet Ticker-Verwechslungen!) und bietet im kostenlosen Kontingent neben `/api/1/equity/profile/{isin}` auch `/api/1/etf/sectors/{id}`, `/api/1/etf/holdings/{id}` und `/api/1/etf/countries/{id}`. Bevor weitere Scraper gebaut werden, sollte `scripts/probe_sector_coverage.py` um einen **Pass für Eulerpool** ergänzt werden, um die reale Trefferquote auf den 188 aktiven ETFs/Fonds (insbesondere IE/LU/CH) zu messen.

2. **Ausbau der Emittenten-Konnektoren passend zum Schweizer/Europäischen GT-Bestand:**
   Laut Bestandsaufnahme in `§3.1` entfallen auf **iShares (65)**, **Xtrackers (24)**, **UBS (21)**, **ProShares (15)**, **Vanguard (5)**, **SPDR (5)**, **Amundi/Lyxor (5)** und **Invesco (5)** fast 80 % aller ETFs:
   - **Vanguard UCITS & US:** Bietet saubere JSON-/XLSX-Exporte mit `ISIN`, `Weight`, `Sector` und `Country`. Da Vanguard in DACH/CH extrem beliebt ist (*FTSE All-World*), gehört Vanguard in die erste Ausbaustufe.
   - **UBS ETF & Swisscanto / ZKB:** Für Schweizer GT-Installationen (26 CH-ISINs, 21 UBS-ETFs) besonders wichtig. UBS lädt Fondsdaten über strukturierte interne JSON-Endpunkte anhand der ISIN.
   - **ProShares (15 aktive ETFs in GT, oft gehebelt/invers wie Short QQQ / UltraPro):** Das sind US-domizilierte ETFs (`US...`), deren Swap-/Index-Exposition in Yahoo oft unter `otherPosition = 1.0` verschwindet (`§3.3`). Über die täglichen ProShares-Holdings-CSVs oder **SEC N-PORT** lassen sie sich – kombiniert mit `Security.leverageFactor` – exakt auflösen!
   - **Gemeinsame Infrastruktur für Emittenten-XLSX/CSV:** Der Verzicht auf das schwere `Apache POI` (`§6.2`) ist richtig. Ein schlanker, wiederverwendbarer `MinimalXlsxReader` (`java.util.zip` + JDK StAX `XMLStreamReader` über `xl/sharedStrings.xml` und `xl/worksheets/sheet*.xml`, ca. 120 Zeilen Java ohne externe Dependency) deckt Xtrackers, SPDR, Vanguard und VanEck gleichzeitig ab.

3. **EODHD als „Einmal-Boost“ oder günstiger Komfort-Feed:**
   Viele Selbsthoster möchten keine Dutzend Emittenten-Endpunkte warten. EODHD (`EodHistoricalDataConnector` existiert bereits, inkl. `mic_provider_map`) liefert im Fundamentals-Paket (~$19.99/Mt.) sowohl **explizite GICS-Felder für Aktien** (`General.GicSector`, `GicGroup`, `GicIndustry`) als auch **ETF-Holdings, Sektoren und Weltregionen**. Da sich Sektor- und Konstituentenprofile nur langsam ändern (`gt.sector.refresh.equity.days = 180`), bleibt ein einmal geladenes Profil in GT dauerhaft nutzbar, selbst wenn ein Nutzer ein Monatsabo später wieder pausiert.

---

## 5. Konzept für ein „Grafioschtrader X-Ray“ (Parqet-Vorbild + GT-Mehrwert)

### 5.1 Was Parqet X-Ray ausmacht
In Parqet schaltet der Nutzer in der Portfolio-Gewichtung per Toggle auf **„X-Ray“** um. Statt ETFs als monolithische Blöcke („60 % MSCI World, 20 % S&P 500, 10 % Nasdaq 100, 10 % Einzelaktien“) zu zeigen, durchleuchtet Parqet alle Sammelgefässe (Look-Through) und beantwortet vier Fragen:
1. **Wahre Einzelaktien-Gewichtung & Klumpenrisiko:** Wie viel Euro/CHF und wie viel Prozent meines Gesamtvermögens stecken *tatsächlich* in *Apple*, *Microsoft*, *NVIDIA* oder *Nestlé* (Direktbestand + anteilige ETF-Bestände addiert)?
2. **Herkunfts-Aufschlüsselung (Drill-Down):** Klickt man auf *NVIDIA*, sieht man exakt: *„42 % aus Direktkauf, 31 % via iShares MSCI World, 27 % via Xtrackers S&P 500“*.
3. **Wahre Sektor-Allokation:** Kumulierte Branchengewichtung über alle Einzelaktien und Fonds hinweg.
4. **Wahre Länder- und Regionen-Allokation:** Wie stark ist mein scheinbar „globales“ Portfolio effektiv in den USA, Europa, der Schweiz oder Schwellenländern investiert?

### 5.2 Wie Grafioschtrader X-Ray Parqet sogar übertreffen kann
Grafioschtrader verfügt bereits über Domänenwissen im Backend, das einfachen Depot-Trackern fehlt:

1. **Marktwert vs. Ökonomisches Netto-Exposure (`leverageFactor`):**
   Sichert ein Anleger sein US-Tech-Portfolio mit einem *Short-Nasdaq-ETF* (`leverageFactor = -1` oder `-2`) ab oder hält er einen *2x Leveraged S&P 500*, zeigt GT X-Ray zwei Spalten nebeneinander:
   - **Kapitaleinsatz (`valueMC`):** Wie viel Kapital ist gebunden?
   - **Netto-Exposure (`exposureMC`):** Wie hoch ist das tatsächliche Marktrisiko in *NVIDIA* bzw. im Sektor *Technology* nach Verrechnung von Long-, Hebel- und Short-Positionen?
2. **ETF-Overlap-Matrix (Paarweise Überschneidung):**
   Ergänzend zur bestehenden Kurs-Korrelationsmatrix (`CorrelationSet`) berechnet GT aus den Konstituenten-Gewichten $w_{A,i}$ und $w_{B,i}$ zweier ETFs $A$ und $B$ den exakten **Weight Overlap**:
   $$\text{Overlap}(A, B) = \sum_{i} \min(w_{A,i},\, w_{B,i})$$
   Beispiel: *iShares Core MSCI World* vs. *Vanguard S&P 500* → **ca. 68 % identisches Gewicht**. Damit erkennt der Nutzer redundante ETFs auf einen Blick.
3. **Emittenten-/Unternehmens-Gruppierung bei Mehrfach-Aktienklassen (Dual-Class Aggregation):**
   Im MSCI World und S&P 500 taucht *Alphabet* zweimal auf: *Alphabet Class A (`US02079K3059`)* und *Alphabet Class C (`US02079K1079`)*. Ebenso *Roche Genussschein* + *Roche Inhaber*, *Berkshire Hathaway A + B*, oder *Nestlé Namen (`CH0038863350`)* + *Nestlé ADR (`US6410694060`)*.
   Gruppiert man nur stur nach ISIN, wird das Klumpenrisiko von Alphabet künstlich halbiert! Über den **LEI (Legal Entity Identifier)** oder einen normalisierten `issuer_key` (z. B. gemeinsame ersten 6 Stellen bei US-CUSIPs in der ISIN oder Emittenten-Mapping) fasst GT X-Ray beide Aktiengattungen desselben Unternehmens zusammen.
4. **Nutzung bestehender GT-Logos (`InstrumentLogo`) und Länder (`Security.issuerCountry`):**
   GT besitzt bereits die Tabelle `instrument_logo` (`Security.resolvedLogo`) und das Feld `Security.issuerCountry` (`Security.java:73`). Direkt gehaltene Aktien bringen ihr Land und Logo also schon mit!
5. **Klumpenrisiko-Indikatoren (Inspiriert von Ghostfolio + Parqet):**
   Kompakte Kennzahlen oberhalb des X-Ray-Reports:
   - *Top-10-Aktien-Konzentration* (z. B. „Die grössten 10 Unternehmen machen 28.4 % Ihres Aktienportfolios aus“)
   - *Grösster Einzeltitel* (z. B. „Microsoft: 5.9 % über 4 Instrumente“)
   - *Grösster Sektor / Grösstes Land* (z. B. „Technology: 31.2 % | USA: 64.8 %“)
   - *Durchleuchtungsquote (`lookThroughCoveragePercentage`)*: Wie viel Prozent des Portfoliowerts konnten bis auf Sektor- bzw. Einzelaktien-Ebene aufgelöst werden?

---

## 6. Vorschlag für ein zukunftssicheres, schlankes Datenmodell

Damit in Stufe 1 (Sektoren) keine Sackgasse entsteht, sollte das Datenbankschema aus `§5` der bestehenden Spezifikation wie folgt verfeinert und um eine optionale Konstituenten-Schicht für X-Ray ergänzt werden:

```mermaid
erDiagram
    SECURITY ||--o| SECURITY_SECTOR_PROFILE : "hat publiziertes Profil"
    SECURITY_SECTOR_PROFILE ||--|{ SECURITY_SECTOR_WEIGHT : "100% Summe (DOUBLE)"
    SECTOR ||--o{ SECURITY_SECTOR_WEIGHT : "klassifiziert"
    SECTOR ||--o{ SECTOR_PROVIDER_MAP : "gemappt aus"
    SECURITY ||--o{ SECURITY_SECTOR_SOURCE : "Versuche & source_ref"

    SECURITY ||--o{ SECURITY_FUND_HOLDING : "enthält Konstituenten (ETFs/Fonds)"
    XRAY_CONSTITUENT ||--o{ SECURITY_FUND_HOLDING : "ist Bestandteil"
    SECTOR ||--o{ XRAY_CONSTITUENT : "kanonischer Sektor"
    SECURITY ||--o| XRAY_CONSTITUENT : "gleiche ISIN (optional)"
```

### 6.1 Anpassungen an den 5 Tabellen aus `sector_classification_concept.md`
1. **`sector`:**
   - Zusatzspalte `macro_group TINYINT NULL` (`1 = CYCLICAL`, `2 = DEFENSIVE`, `3 = SENSITIVE`, `NULL` für Residualknoten `non-equity`, `unclassified` und `diversified`). Kostet ein einziges Byte, erfordert keinerlei zusätzliche Datenquelle und schenkt den Anlegern im Report sofort eine **Morningstar-artige 3er-Konjunktursensitivitäts-Sicht**!
   - Zusätzlicher Knoten `diversified` (nur für View A als Gruppierung breit gestreuter Fonds, oder direkt im Report-Code abgeleitet).
2. **`security_sector_weight`:**
   - `weight DOUBLE NOT NULL` statt `DECIMAL(5,2)` (Regelkonformität mit `backend/CLAUDE.md`).
3. **`security_sector_profile`:**
   - `manual_id_user INT NULL` mit `CONSTRAINT FK_SecSectorProfile_User FOREIGN KEY (manual_id_user) REFERENCES user (id_user) ON DELETE SET NULL`.
   - Unterstützung für mandanten-private Wertpapiere (`Security.idTenantPrivate != null`), sodass deren Besitzer manuelle Profile anlegen dürfen.

### 6.2 Zwei schlanke Zusatztabellen für das volle X-Ray (Stufe 2, oder direkt im Schema vorbereitet)

#### 1. `xray_constituent` — Kanonisches Unternehmensverzeichnis (global, admin-/systemgepflegt)
```sql
CREATE TABLE IF NOT EXISTS xray_constituent (
  id_constituent   INT          NOT NULL AUTO_INCREMENT PRIMARY KEY,
  isin             CHAR(12)     NULL,
  symbol_key       VARCHAR(40)  NULL,      -- Fallback 'TICKER:MIC' falls Emittent keine ISIN liefert (z.B. iShares CSV)
  company_key      VARCHAR(40)  NULL,      -- Gruppiert Dual-Class-Aktien (z.B. Alphabet A + C)
  name             VARCHAR(120) NOT NULL,
  id_sector        SMALLINT     NULL,      -- Kanonischer Sektor (FK auf sector)
  sector_source    TINYINT      NULL,      -- Priorität der Quelle, die id_sector gesetzt hat
  country_code     CHAR(2)      NULL,      -- ISO 3166-1 alpha-2 für Länder-X-Ray
  updated_time     DATETIME     NOT NULL,
  UNIQUE KEY UK_XrayConstituent_Isin (isin),
  UNIQUE KEY UK_XrayConstituent_SymbolKey (symbol_key),
  CONSTRAINT FK_XrayConstituent_Sector FOREIGN KEY (id_sector) REFERENCES sector (id_sector)
);
```

#### 2. `security_fund_holding` — Aufgelöste ETF-/Fonds-Bestandteile
```sql
CREATE TABLE IF NOT EXISTS security_fund_holding (
  id_securitycurrency INT      NOT NULL,
  id_constituent      INT      NOT NULL,
  weight              DOUBLE   NOT NULL,   -- Anteil am Gesamtfonds in Prozent (0..100)
  PRIMARY KEY (id_securitycurrency, id_constituent),
  INDEX IDX_SecFundHolding_Constituent (id_constituent),
  CONSTRAINT FK_SecFundHolding_Security FOREIGN KEY (id_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE CASCADE,
  CONSTRAINT FK_SecFundHolding_Constituent FOREIGN KEY (id_constituent)
    REFERENCES xray_constituent (id_constituent)
);
```

**Speicherbedarf-Rechnung (warum das extrem leichtgewichtig bleibt):**
- In GT sind laut `§3.1` aktuell **188 ETFs/Fonds** aktiv (davon 52 aktuell gehalten).
- Selbst 150 Aktien-ETFs mit durchschnittlich 500 Positionen ergeben lediglich **~75 000 Zeilen** in `security_fund_holding` (`INT + INT + DOUBLE` = 16 Bytes Nutzdaten pro Zeile → **unter 5 MB inkl. Indizes in MariaDB**!) und ca. **10 000 Zeilen** in `xray_constituent` (~2 MB).
- Eine X-Ray-Abfrage über ein Mandanten-Portfolio (z. B. 15 Direktaktien + 8 ETFs) joint `hold_securityaccount_security` / `SecurityPositionSummary` mit ~4 000 Zeilen aus `security_fund_holding` und läuft in MariaDB bzw. im Java-Service in **wenigen Millisekunden**!
- **Teil-Auflösung (Yahoo Top-10 Fallback):** Liefert für einen exotischen Fonds nur Yahoo die `topHoldings.holdings` (z. B. die Top 10 mit zusammen 42 % Gewicht), werden diese 10 Positionen in `security_fund_holding` gespeichert; die restlichen 58 % weist der X-Ray-Einzelaktien-Report transparent als *„Nicht einzelwert-aufgelöster Fondsanteil (58 %)“* aus, während die **Sektor-Ansicht** trotzdem die volle Sektorverteilung aus `security_sector_weight` nutzt!

### 6.3 Matching-Problem bei iShares-CSVs elegant lösen (`Ticker + Exchange` → `ISIN`)
Wie in `§3.2` beobachtet, enthält das iShares-CSV `Ticker, Name, Sector, ..., Location, Exchange, Market Currency`, aber **keine ISIN**, während Xtrackers, Vanguard und FinanceDatabase **ISINs** enthalten.
- Da GT ohnehin **FinanceDatabase** (`121 621` Aktien mit `symbol`, `exchange`/`mic`, `isin`) im lokalen Cache hält, kann der `IsharesSectorConnector` beim Einlesen eines iShares-CSVs über `(Exchange/Location, Ticker)` in FinanceDatabase (und in GT's eigener `security`-Tabelle) nachschlagen und **in ~85–90 % der Fälle sofort die echte ISIN auflösen**!
- Nur falls keine ISIN gefunden wird, nutzt `xray_constituent` den `symbol_key` (`EXCHANGE:TICKER`). Alternativ kann geprüft werden, ob der iShares-JSON-/XLS-Endpunkt einzelner Regionen SEDOL/ISIN direkt mitliefert.

---

## 7. Frontend-Integration für das GT X-Ray (Angular 22 / Optimus UI)

Gemäss `frontend/CLAUDE.md` (*Minimal Business Logic in Frontend*, *Signal APIs only*, *Backend Is the Authority*) findet die gesamte X-Ray-Aggregation, Währungsumrechnung, Dual-Class-Zusammenführung und Overlap-Berechnung im **Backend** statt (`XRayReportService`).

Im Frontend entsteht unter Mandant (`Tenant`) und `Portfolio` eine dedizierte Ansicht **„X-Ray / Durchleuchtung“** (ersetzt bzw. erweitert den isolierten View B aus `§7.2`) mit vier Reitern (Tabs):

1. **Tab „Sektoren“** (entspricht View B, erweitert):
   - Parameterleiste (`<signal-dynamic-form>` bzw. `nonModal` Filter): Stichtag (`untilDate`), Schalter *„Inkl. Bankkonten (Cash)“*, Umschalter *„11 Sektoren vs. 3 Konjunktur-Cluster (Zyklisch / Defensiv / Sensitiv)“*.
   - Tabelle (`TableConfigBase`) mit Spalten: *Sektor*, *Marktwert (Hauptwährung)*, *Anteil (%)*, *Netto-Exposure inkl. Hebel*, *Aufklapp-Pfeil (Row Expansion)*.
   - **Drill-Down beim Aufklappen eines Sektors (wie Parqet!):** Zeigt alle Positionen des Depots, die zu diesem Sektor beitragen – z. B. unter *Technology (42 500 CHF)*:
     - *Apple Inc. (Direkt)*: 12 000 CHF (100 % von 12 000 CHF)
     - *iShares Core MSCI World*: 18 500 CHF (26.4 % von 70 000 CHF)
     - *Vanguard FTSE All-World*: 12 000 CHF (24.0 % von 50 000 CHF)
   - Diagramm rechts/unten: Donut/Pie Chart bei rein positiven Werten, automatischer Wechsel auf horizontales Balkendiagramm sobald `exposure < 0` (Short-Positionen) vorkommt.

2. **Tab „Einzelwerte (Look-Through)“** (Herzstück von Parqet X-Ray):
   - Zeigt die aggregierten Top-Unternehmen über das gesamte Portfolio (Direktaktien + aufgelöste ETF-Bestandteile), inklusive Logo (`InstrumentLogo`), ISIN, kanonischem Sektor, Land, kumuliertem Marktwert, Netto-Exposure, Gesamtanteil in % und **Anzahl Quellen im Depot** (Badge z. B. `3x` bei Überschneidung!).
   - **Aufklapp-Zeile pro Unternehmen:** Zeigt exakt, wie viel CHF/% aus dem Direktbestand und wie viel aus welchem ETF/Fonds stammen.
   - Am Tabellenende transparent ausgewiesen: *Nicht auf Einzelwerte auflösbare Fondsanteile*, *Nicht-Aktien (`non-equity`)* und ggf. *Cash*.

3. **Tab „Länder & Regionen“** (Synergie aus denselben Daten):
   - Aggregiert `Security.issuerCountry` (für Direktaktien) und `xray_constituent.country_code` (für ETFs) zu Länder- und Wirtschaftsraum-Gewichten (*Nordamerika, Europa, Schweiz, Asien-Pazifik, Schwellenländer*).

4. **Tab „ETF-Overlap“**:
   - Kompakte Matrix aller im Portfolio gehaltenen ETFs mit paarweiser Überschneidung in % und Anzeige der Top-5 gemeinsamen Treiber beim Klick auf ein Zellenpaar.

Zusätzlich bleibt **View A (`GROUP_BY_SECTOR`)** in der bestehenden Wertpapierkonto-Gruppierung (`SecurityaccountTable`) erhalten – jedoch mit der in §2.6 beschriebenen Schutzregel (`Diversified / Broad Market` für breit gestreute ETFs ohne dominanten Sektor ≥ 50 %).

---

## 8. Empfohlener Stufenplan (Evolutionäre Umsetzung)

Um das Risiko klein zu halten und schnell sichtbaren Nutzen zu liefern, empfiehlt sich eine Aufteilung in drei klar abgegrenzte Ausbaustufen:

### Stufe 1: Solides Sektor-Fundament & erweiterte Quellen-Probe
1. **Erweiterung von `scripts/probe_sector_coverage.py`:**
   - Hinzufügen von **Eulerpool** (da API-Key & Connector bereits in GT existieren!), **iShares** (mit automatischem `product-screener-v3.jsn` + `Security.productLink`-Extraktion), **Xtrackers** (inkl. Prüfung Physisch vs. Swap-Index) und **Vanguard**.
   - Messung der Taxonomie-Abweichungen zwischen Quellen auf denselben Instrumenten.
2. **Schema & Backend (GT-regelkonform):**
   - Sektor-Tabellen mit `DOUBLE` statt `DECIMAL(5,2)`, `macro_group` auf `sector`, sauberer `ExportDefinition`-Einbindung für manuelle Profile/`source_ref` und Unterstützung für `idTenantPrivate`-Wertpapiere sowie `idLinkSecuritycurrency`.
3. **Berichte:**
   - **View A** in `SecurityaccountTable` (mit `Diversified`-Gruppe für Misch-/Welt-ETFs).
   - **View B** mit Drill-Down pro Sektor (welche Depotposition liefert wie viel in diesen Sektor?), optionalem Cash-Einbezug und Bar-Chart-Unterstützung bei Short-/Hebel-Positionen.

### Stufe 2: Echtes Portfolio-X-Ray auf Einzelaktien-Ebene (Parqet-Funktionalität)
1. **Persistierung der ETF-Konstituenten (`xray_constituent`, `security_fund_holding`)** aus den in Stufe 1 ohnehin geladenen Emittenten-Dateien + optional Yahoo Top-10 als Teil-Fallback + optional **SEC N-PORT** für US-ETFs (ProShares, US-Vanguard, SPDR).
2. **Kanonische Sektor-Harmonisierung über `xray_constituent`:** Beseitigt Taxonomie-Brüche zwischen GICS (iShares), ICB (Vanguard) und Morningstar (Yahoo) automatisch über die gemeinsame ISIN.
3. **Frontend X-Ray-Ansicht:** Tab *Einzelwerte (Klumpenrisiko & Herkunfts-Drilldown)* + Tab *ETF-Overlap-Matrix* + Dual-Class-Bündelung (*Alphabet A + C*).

### Stufe 3: Länder-X-Ray, optionale Low-Cost-APIs & KI-Assistent
1. **Tab „Länder & Regionen“** im X-Ray (nutzt `Security.issuerCountry` + `xray_constituent.country_code`).
2. **Optionale Paid-Konnektoren:** `EodhdSectorAndXrayConnector` (~$19.99/Mt., nutzt `GicSector` und `ETF_Data.Holdings`) und ggf. `FmpSectorConnector`.
3. **Optionaler KI-Vorschlagsmodus im Admin-Panel** (über bestehenden `spring-ai`-Stack inkl. kostenlosem lokalen `Ollama`) für die letzten unklassifizierten Nebenwerte/OTC-Instrumente, immer mit Admin-Bestätigung (`source = MANUAL`).

---

## 9. Offene Entscheidungsfragen für die Überarbeitung der Hauptspezifikation

1. **Zielumfang von Version 1:** Soll das Datenbankschema `xray_constituent` und `security_fund_holding` bereits im ersten Flyway-Skript mit anlegen (sodass die Emittenten-Konnektoren die Konstituenten sofort mitspeichern und nicht zweimal angefasst werden müssen), während die UI für Einzelwert-X-Ray & Overlap als Stufe 2 folgt? *(Empfehlung: Ja – die Parser lesen die Zeilen ohnehin bereits ein.)*
2. **Behandlung breit gestreuter ETFs in View A (`GROUP_BY_SECTOR`):** Ab welchem Gewicht gilt ein Sektor in einem Fonds als „dominant“ (z. B. `>= 50 %`), sodass ein Welt-ETF mit 26 % Tech in View A unter `Diversified / Broad Market` statt unter `Technology` landet? *(Empfehlung: Schwellenwert 50 %.)*
3. **Übersetzung von `sector`:** Sollen Administratoren eigene Sektoren im UI anlegen/umbenennen können (`multilinguestring` + Mitexport in `MyDataExportDeleteDefinition`), oder bleibt die 11er-Taxonomie (+ Makro-Gruppe + Residualknoten) systemweit fix und wird schlank über `messages.properties` / `messages_de.properties` übersetzt? *(Empfehlung: Fixe Taxonomie über `messages*.properties` in Stufe 1 spart komplexe `multilinguestring`-Exportabhängigkeiten und hält Installationen untereinander kompatibel.)*
4. **Private Wertpapiere (`idTenantPrivate != null`):** Sollen Mandanten für ihre eigenen privaten Instrumente Sektorprofile manuell erfassen dürfen? *(Empfehlung: Ja, da der Administrator private Mandanten-Papiere nicht pflegen kann.)*
5. **Eulerpool-Probe:** Ist in der Entwicklungsumgebung ein (kostenloser) Eulerpool-API-Key aktiv, mit dem wir die ETF-Endpunkte (`/api/1/etf/sectors`, `/api/1/etf/holdings`) direkt gegen die 188 GT-Fonds testen können?
