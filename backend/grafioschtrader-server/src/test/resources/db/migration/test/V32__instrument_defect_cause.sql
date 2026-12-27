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

-- SECTION-BEGIN import_template_anonymize
-- The included templates of the trading platforms were made from real receipts. Replaces the name of the customer and
-- the account, order and reference numbers by sample values. They are fixed text that no field of a template reads.
-- The creation time limits this to the included templates, which all date from 2021-05-02 or earlier.
UPDATE imp_trans_template SET template_as_txt = REGEXP_REPLACE(template_as_txt,
    '(?<=[ER] [0-9]{4}[.][0-9]{2}[.][0-9]{2} )[A-Z]+ [A-Z]+', 'MUSTER HANS')
  WHERE creation_time < '2021-05-03';
UPDATE imp_trans_template SET template_as_txt = REGEXP_REPLACE(template_as_txt,
    '(?<=[ER] )[0-9]{4}[.][0-9]{2}[.][0-9]{2}', '8888.88.88')
  WHERE creation_time < '2021-05-03';
UPDATE imp_trans_template SET template_as_txt = REGEXP_REPLACE(template_as_txt,
    '(?<=Kontonummer |Account number )[0-9]{8}', '12345678')
  WHERE creation_time < '2021-05-03';
UPDATE imp_trans_template SET template_as_txt = REGEXP_REPLACE(template_as_txt,
    '(?<=Referenz: |reference: )[0-9]{8,9}', '123456789')
  WHERE creation_time < '2021-05-03';
UPDATE imp_trans_template SET template_as_txt = REGEXP_REPLACE(template_as_txt,
    '(?<=REF : BO/|REF : CN/)[0-9]{8}', '12345678')
  WHERE creation_time < '2021-05-03';
UPDATE imp_trans_template SET template_as_txt = REGEXP_REPLACE(template_as_txt,
    '(?<=Konto/Konten:|Konto/Konten: )[0-9]{5}/[0-9]{6}', '88888/123456')
  WHERE creation_time < '2021-05-03';
UPDATE imp_trans_template SET template_as_txt = REGEXP_REPLACE(template_as_txt,
    '(?<=Kunde:CT)[0-9]{6}', '123456')
  WHERE creation_time < '2021-05-03';
UPDATE imp_trans_template SET template_as_txt = REGEXP_REPLACE(template_as_txt,
    '(?<=Trade-ID |Order-ID )[0-9]{9,10}', '123456789')
  WHERE creation_time < '2021-05-03';
UPDATE imp_trans_template SET template_as_txt = REGEXP_REPLACE(template_as_txt,
    '(?<=Commission |Share Amount |Swiss Stamp Duty )[0-9]{10}', '1234567891')
  WHERE creation_time < '2021-05-03';
UPDATE imp_trans_template SET template_as_txt = REGEXP_REPLACE(template_as_txt,
    '(?<=Auftragsnummer AUF)[0-9]{7}', '8123456')
  WHERE creation_time < '2021-05-03';
UPDATE imp_trans_template SET template_as_txt = REGEXP_REPLACE(template_as_txt,
    '(?<=Wertschriftenkonto:)[0-9]{2}/[0-9]{6}', '88/123456')
  WHERE creation_time < '2021-05-03';
UPDATE imp_trans_template SET template_as_txt = REGEXP_REPLACE(template_as_txt,
    '(?<=CPN / )[0-9]{6}', '123456')
  WHERE creation_time < '2021-05-03';
-- SECTION-END import_template_anonymize

-- SECTION-BEGIN sector_sources_default
-- Without effect here, because the sector sources of the test database are empty: a test must never contact a provider.
-- For the same reason the first load of the included securities (sector_first_load) is not requested.
UPDATE globalparameters SET property_string = 'derived,findb,yahoo,ishares,xtrackers,spdr,invesco,vaneck,amundi,six'
  WHERE property_name = 'gt.sector.sources' AND property_string = 'derived,yahoo';
-- SECTION-END sector_sources_default

-- SECTION-BEGIN tenant_ai_output_tokens
-- Most output tokens of one answer over a language-model key of a tenant. The reasoning of a model counts against it.
ALTER TABLE tenant_ai_provider ADD COLUMN IF NOT EXISTS max_output_tokens INT NULL
  COMMENT 'Most output tokens of one answer, reasoning included; null uses the default of the application';
-- SECTION-END tenant_ai_output_tokens

-- SECTION-BEGIN history_retry_pauses
-- An instrument whose failed loads have reached gt.history.retry is requested again after each of these pauses, in days.
-- The value an administrator has set is kept when the script runs again.
INSERT INTO globalparameters (property_name, property_string, changed_by_system, input_rule)
  VALUES ('gt.history.retry.pauses', '6,12,20', 0, 'pattern:^(0|[1-9][0-9]{0,2}(,[1-9][0-9]{0,2}){0,9})$')
  ON DUPLICATE KEY UPDATE input_rule = VALUES(input_rule);
ALTER TABLE securitycurrency ADD COLUMN IF NOT EXISTS history_pause_step SMALLINT NOT NULL DEFAULT 0
  COMMENT 'Number of pauses of gt.history.retry.pauses already started' AFTER retry_history_load;
ALTER TABLE securitycurrency ADD COLUMN IF NOT EXISTS history_next_attempt DATE NULL
  COMMENT 'Day from which the history connector is requested again after a pause' AFTER history_pause_step;
-- SECTION-END history_retry_pauses

-- SECTION-BEGIN nasdaq_notices
-- 1 reads the current notices of Nasdaq about reverse splits every day and opens a hint for a security concerned. Off
-- until the operator has judged the terms of use of the website, which allow a non-commercial use only.
INSERT IGNORE INTO globalparameters (property_name, property_int, changed_by_system, input_rule)
  VALUES ('gt.security.action.nasdaq.notices', 0, 0, 'enum:0,1');
-- SECTION-END nasdaq_notices

-- SECTION-BEGIN generic_connector_gtnet_send
-- Whether prices of a generic connector may be sent over GTNet. Only cash.ch starts without that permission. The column
-- is filled only while it is empty, so the choice of an administrator is kept when the script runs again.
ALTER TABLE generic_connector_def ADD COLUMN IF NOT EXISTS gt_net_send_allowed TINYINT(1) NULL
  COMMENT '1 when prices of this connector may be sent to other instances over GTNet' AFTER gbx_divider_enabled;
UPDATE generic_connector_def SET gt_net_send_allowed = IF(short_id = 'cashch', 0, 1) WHERE gt_net_send_allowed IS NULL;
ALTER TABLE generic_connector_def MODIFY COLUMN gt_net_send_allowed TINYINT(1) NOT NULL DEFAULT 1
  COMMENT '1 when prices of this connector may be sent to other instances over GTNet';
-- SECTION-END generic_connector_gtnet_send

-- SECTION-BEGIN defect_connector_proposal
-- Connectors the last search found for a security or currency pair with a defective connector, one row per instrument.
-- isin and id_stockexchange are those the search was made for; a currency pair has neither.
CREATE TABLE IF NOT EXISTS securitycurrency_connector_proposal (
  id_connector_proposal INT NOT NULL AUTO_INCREMENT,
  id_securitycurrency INT NOT NULL,
  isin CHAR(12) NULL,
  id_stockexchange INT NULL,
  checked_at DATETIME NOT NULL,
  result_json MEDIUMTEXT NOT NULL,
  PRIMARY KEY (id_connector_proposal),
  UNIQUE KEY uk_connector_proposal_security (id_securitycurrency),
  CONSTRAINT fk_connector_proposal_security FOREIGN KEY (id_securitycurrency)
    REFERENCES securitycurrency (id_securitycurrency) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- A table created by an earlier state of this script held securities only.
ALTER TABLE securitycurrency_connector_proposal DROP FOREIGN KEY IF EXISTS fk_connector_proposal_security;
ALTER TABLE securitycurrency_connector_proposal
  MODIFY COLUMN isin CHAR(12) NULL,
  MODIFY COLUMN id_stockexchange INT NULL,
  ADD CONSTRAINT fk_connector_proposal_security FOREIGN KEY (id_securitycurrency)
    REFERENCES securitycurrency (id_securitycurrency) ON DELETE CASCADE;
-- SECTION-END defect_connector_proposal
