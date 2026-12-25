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
-- The files of the fund issuers and FinanceDatabase belong to the default from now on. Without them a fund only gets
-- the aggregated sectors of Yahoo. SIX names the commodity of the ETFs and ETCs listed there. L&G stays out, because
-- its pages are requested with the profile of a financial adviser, which only the administrator can confirm. A
-- selection that differs from the previous default is kept.
UPDATE globalparameters SET property_string = 'derived,findb,yahoo,ishares,xtrackers,spdr,invesco,vaneck,amundi,six'
  WHERE property_name = 'gt.sector.sources' AND property_string = 'derived,yahoo';
-- SECTION-END sector_sources_default

-- SECTION-BEGIN sector_first_load
-- A load covers the securities in a watchlist or a transaction. On a new installation there are none yet when the task
-- queued by V0_41_0 starts, so the included securities would stay without sectors until the weekly run. They are
-- requested here instead, which does not depend on how soon the first watchlist is filled. The categories 8, 11 and 12
-- and the instruments 5 (forex) and 10 (index) have no sectors. The empty identity stamp is replaced on the first load.
INSERT IGNORE INTO security_sector_config (id_securitycurrency, replication, replication_origin, identity_stamp,
  needs_confirmation, refresh_requested_time, updated_time)
SELECT s.id_securitycurrency, 0, 0, '', 0, UTC_TIMESTAMP(), UTC_TIMESTAMP()
FROM security s JOIN assetclass a ON a.id_asset_class = s.id_asset_class
WHERE s.active_from_date <= CURDATE() AND s.active_to_date >= CURDATE()
  AND a.category_type NOT IN (8, 11, 12) AND a.spec_invest_instrument NOT IN (5, 10)
  AND NOT EXISTS (SELECT 1 FROM watchlist_sec_cur)
  AND NOT EXISTS (SELECT 1 FROM transaction WHERE id_securitycurrency IS NOT NULL);
-- SECTION-END sector_first_load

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
