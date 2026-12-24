-- SECTION-BEGIN defect_stale_price
-- Calendar days without a price delivered by the history connector after which an instrument is reported as defective.
-- INSERT IGNORE keeps the value an administrator has set when the script runs again.
INSERT IGNORE INTO globalparameters (property_name, property_int, changed_by_system, input_rule)
  VALUES ('gt.defect.stale.days', 30, 0, 'min:0,max:365');
-- SECTION-END defect_stale_price

-- SECTION-BEGIN release_note
-- Release note shown on the login screen. The leading DELETE keeps the insert idempotent against the unique key
-- (version, language).
DELETE FROM release_note WHERE version = '0.41.1';
INSERT INTO release_note (version, language, note) VALUES ('0.41.1', 'EN',
  'Instrument defects: the tab now also lists instruments whose connector answers without an error but has delivered no price for 30 days, so it shows more instruments than before; the number of days is a global setting. For a security that a recorded ISIN change or merger has replaced and that nobody holds any more, an administrator is offered the matching end date.');
INSERT INTO release_note (version, language, note) VALUES ('0.41.1', 'DE',
  'Instrumentdefekte: Der Reiter listet neu auch Instrumente, deren Konnektor ohne Fehler antwortet, aber seit 30 Tagen keinen Kurs geliefert hat; er zeigt deshalb mehr Instrumente als zuvor. Die Anzahl Tage ist eine globale Einstellung. Für ein Wertpapier, das durch eine erfasste ISIN-Änderung oder Fusion abgelöst wurde und das niemand mehr hält, wird einem Administrator das passende Enddatum vorgeschlagen.');
-- SECTION-END release_note
