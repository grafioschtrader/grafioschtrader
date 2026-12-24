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

-- SECTION-BEGIN import_template_buy_bond
-- The category "buy bond" shared the value 4 with "buy equity" and now has the value 5. The template included for the
-- purchase of a bond moves to it. IGNORE leaves the template alone when the group already has one of that category.
UPDATE IGNORE imp_trans_template SET template_category = 5
  WHERE template_category = 4 AND template_format_type = 0 AND template_language = 'de'
    AND valid_since = '2000-01-01' AND template_purpose = 'Kassakauf Yellowtrade Anleihe';
-- SECTION-END import_template_buy_bond
