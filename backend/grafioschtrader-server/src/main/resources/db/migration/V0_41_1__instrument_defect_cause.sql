-- SECTION-BEGIN defect_stale_price
-- Calendar days without a price delivered by the history connector after which an instrument is reported as defective.
-- INSERT IGNORE keeps the value an administrator has set when the script runs again.
INSERT IGNORE INTO globalparameters (property_name, property_int, changed_by_system, input_rule)
  VALUES ('gt.defect.stale.days', 30, 0, 'min:0,max:365');
-- SECTION-END defect_stale_price

-- SECTION-BEGIN defect_research
-- Result of the researches into the cause of a security's defects, one row per security. isin and id_stockexchange are
-- those the research was made for.
CREATE TABLE IF NOT EXISTS securitycurrency_defect_research (
  id_defect_research INT NOT NULL AUTO_INCREMENT,
  id_securitycurrency INT NOT NULL,
  isin CHAR(12) NOT NULL,
  id_stockexchange INT NOT NULL,
  outcome TINYINT NOT NULL,
  finished_at DATETIME NOT NULL,
  result_json MEDIUMTEXT NOT NULL,
  PRIMARY KEY (id_defect_research),
  UNIQUE KEY uk_defect_research_security (id_securitycurrency),
  CONSTRAINT fk_defect_research_security FOREIGN KEY (id_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- SECTION-END defect_research

-- SECTION-BEGIN release_note
-- Release note shown on the login screen. The leading DELETE keeps the insert idempotent against the unique key
-- (version, language).
DELETE FROM release_note WHERE version = '0.41.1';
INSERT INTO release_note (version, language, note) VALUES ('0.41.1', 'EN',
  'Instrument defects: the tab now also lists instruments whose connector answers without an error but has delivered no price for 30 days, so it shows more instruments than before; the number of days is a global setting. For a security that a recorded ISIN change or merger has replaced and that nobody holds any more, an administrator is offered the matching end date. An administrator can also have a language model research on the web why a security has no prices any more: GT shows the event, such as a delisting or a liquidation, with quotations from the sources and opens the matching dialog filled in.');
INSERT INTO release_note (version, language, note) VALUES ('0.41.1', 'DE',
  'Instrumentdefekte: Der Reiter listet neu auch Instrumente, deren Konnektor ohne Fehler antwortet, aber seit 30 Tagen keinen Kurs geliefert hat; er zeigt deshalb mehr Instrumente als zuvor. Die Anzahl Tage ist eine globale Einstellung. Für ein Wertpapier, das durch eine erfasste ISIN-Änderung oder Fusion abgelöst wurde und das niemand mehr hält, wird einem Administrator das passende Enddatum vorgeschlagen. Ein Administrator kann ausserdem ein Sprachmodell im Web abklären lassen, warum ein Wertpapier keine Kurse mehr hat: GT zeigt das Ereignis, etwa eine Dekotierung oder Liquidation, mit Zitaten aus den Quellen und öffnet den passenden, ausgefüllten Dialog.');
-- SECTION-END release_note
