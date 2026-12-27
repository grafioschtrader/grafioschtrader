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

-- SECTION-BEGIN cashch_all_securities
-- cash.ch delivers prices of shares, bonds, ETFs, funds, indices and structured products, not only the net asset value
-- of Swiss funds. A definition or a help text an administrator has changed is kept.
UPDATE generic_connector_def
  SET regex_url_pattern = '^[1-9][0-9]{0,11}-[1-9][0-9]{0,6}-[1-9][0-9]{0,3}$',
    supported_categories = 'EQUITIES,FIXED_INCOME,ETF,MUTUAL_FUND,REAL_ESTATE_FUND,ISSUER_RISK_PRODUCT,NON_INVESTABLE_INDICES'
  WHERE short_id = 'cashch' AND domain_url = 'https://www.cash.ch'
    AND regex_url_pattern = '^[1-9][0-9]{0,8}-393-1$' AND supported_categories = 'MUTUAL_FUND';

INSERT INTO generic_connector_field_mapping (id_endpoint, target_field, source_expression, is_required)
SELECT e.id_endpoint, f.target_field, f.source_expression, 0
  FROM generic_connector_def d
  JOIN generic_connector_endpoint e ON e.id_generic_connector = d.id_generic_connector AND e.instrument_type = 'SECURITY'
  JOIN (SELECT 'FS_HISTORY' AS feed_support, 'open' AS target_field, 'open' AS source_expression
        UNION ALL SELECT 'FS_HISTORY', 'high', 'high'
        UNION ALL SELECT 'FS_HISTORY', 'low', 'low'
        UNION ALL SELECT 'FS_HISTORY', 'volume', 'volume'
        UNION ALL SELECT 'FS_INTRA', 'high', 'high'
        UNION ALL SELECT 'FS_INTRA', 'low', 'low'
        UNION ALL SELECT 'FS_INTRA', 'prevClose', 'dayBefore'
        UNION ALL SELECT 'FS_INTRA', 'changePercentage', 'iNetVperprVPr') f ON f.feed_support = e.feed_support
  WHERE d.short_id = 'cashch' AND d.domain_url = 'https://www.cash.ch'
    AND NOT EXISTS (SELECT 1 FROM generic_connector_field_mapping m
                    WHERE m.id_endpoint = e.id_endpoint AND m.target_field = f.target_field);

UPDATE multilinguestrings t JOIN generic_connector_def d ON d.description_nls = t.id_string
  SET t.text = 'Kurse von <a href="https://www.cash.ch/" target="_blank">cash.ch</a> für Aktien, Anleihen, ETFs, Fonds, Indizes und strukturierte Produkte.<br>
Geben Sie drei Zahlen mit Bindestrichen ein: <b>Valor-Markt-Währung</b>, z. B. <b>46852522-4-1</b> für die Aktie Medacta an der SIX in CHF.<br>
<b>Valor:</b> die Zahl in der Adresse der Titelseite, z. B. cash.ch/aktien/medacta-grp-rg-<b>46852522</b>.<br>
<b>Markt:</b> 4 = SIX (auch Indizes wie SMI), 880 = strukturierte Produkte in der Schweiz, 393 = Nettoinventarwert (NAV) Schweizer Fonds, 44 = Xetra, 67 = Nasdaq.<br>
<b>Währung:</b> 1 = CHF, 814 = EUR, 333 = USD.<br>
Für andere Märkte öffnen Sie den Titel auf <a href="https://www.fuw.ch/boerse" target="_blank">fuw.ch</a>. Die Adresse endet mit denselben drei Zahlen, z. B. valor-322646/44/814 für Allianz: <b>322646-44-814</b>.<br>
Den NAV eines Fonds (z. B. <b>2340656-393-1</b>) gibt es nur für Schweizer Fonds in CHF an einem Handelsplatz ohne MIC. Für ETFs und Immobilienfonds verwenden Sie den Markt 4.<br>
Diese Kurse werden nicht über GTNet gesendet, die Versandoptionen sind deshalb gesperrt.<br>
[historical]
<b>Die Kurshistorie reicht nur etwa 10 Jahre zurück.</b> Kurse vor einer Abspaltung können von denen der Börse abweichen, ebenso einzelne Tage. Für Titel an der SIX ist der Konnektor <b>Swiss Stock Exchange</b> die bessere Wahl, z. B. mit CH0468525222CHF4.
[intra]
Der Kurs ist um etwa 15 Minuten verzögert. Bei einem NAV wird der letzte veröffentlichte Wert angezeigt, der von einem früheren Tag stammen kann. Vortageskurs und Tagesänderung bleiben dann leer.'
  WHERE d.short_id = 'cashch' AND d.domain_url = 'https://www.cash.ch' AND t.language = 'de'
    AND t.text LIKE 'Nur für Schweizer Fonds mit täglichem Nettoinventarwert (NAV) am Fondsmarkt SWF in CHF.%';

UPDATE multilinguestrings t JOIN generic_connector_def d ON d.description_nls = t.id_string
  SET t.text = 'Prices from <a href="https://www.cash.ch/" target="_blank">cash.ch</a> for shares, bonds, ETFs, funds, indices and structured products.<br>
Enter three numbers joined by hyphens: <b>security number-market-currency</b>, e.g. <b>46852522-4-1</b> for the Medacta share on SIX in CHF.<br>
<b>Security number (Valor):</b> the number in the address of the instrument page, e.g. cash.ch/aktien/medacta-grp-rg-<b>46852522</b>.<br>
<b>Market:</b> 4 = SIX (also indices such as the SMI), 880 = structured products in Switzerland, 393 = net asset value (NAV) of Swiss funds, 44 = Xetra, 67 = Nasdaq.<br>
<b>Currency:</b> 1 = CHF, 814 = EUR, 333 = USD.<br>
For other markets, open the instrument on <a href="https://www.fuw.ch/boerse" target="_blank">fuw.ch</a>. The address ends with the same three numbers, e.g. valor-322646/44/814 for Allianz: <b>322646-44-814</b>.<br>
The NAV of a fund (e.g. <b>2340656-393-1</b>) is available only for Swiss funds in CHF on a stock exchange without a MIC. For ETFs and real estate funds, use market 4.<br>
These prices are not sent via GTNet, so the send options are locked.<br>
[historical]
<b>Price history covers only about 10 years.</b> Prices before a spin-off may differ from those of the exchange, as may individual days. For instruments on SIX, the connector <b>Swiss Stock Exchange</b> is the better choice, e.g. with CH0468525222CHF4.
[intra]
The price is delayed by about 15 minutes. For a NAV, the latest published value is shown, which may be from an earlier day. Previous close and daily change are then left blank.'
  WHERE d.short_id = 'cashch' AND d.domain_url = 'https://www.cash.ch' AND t.language = 'en'
    AND t.text LIKE 'For Swiss funds with a daily net asset value (NAV) quoted in CHF on the SWF fund market only.%';
-- SECTION-END cashch_all_securities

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

-- SECTION-BEGIN seed_connectors
-- Working connectors for the instruments delivered with a new installation. Every statement asks for the delivered or
-- missing value, so a connector chosen by a user is kept.
-- The onvista history feed was removed; its replacements were compared with the former prices.
UPDATE securitycurrency sc JOIN security s ON s.id_securitycurrency = sc.id_securitycurrency
  JOIN stockexchange e ON e.id_stockexchange = s.id_stockexchange
  JOIN (SELECT 'DE0007236101' AS isin, 'EUR' AS currency, 'XETR' AS mic, 'gt.datafeed.xetra' AS connector,
          'DE0007236101' AS url_extend
        UNION ALL SELECT 'DE0007100000', 'EUR', 'XETR', 'gt.datafeed.xetra', 'DE0007100000'
        UNION ALL SELECT 'IT0003465736', 'EUR', 'XMIL', 'gt.datafeed.yahoo', 'FTSEMIB.MI'
        UNION ALL SELECT 'DK0016268840', 'DKK', 'XCSE', 'gt.datafeed.boursorama', '$OMXC20') n
    ON n.isin = s.isin AND n.currency = s.currency AND n.mic = e.mic
  SET sc.id_connector_history = n.connector, sc.url_history_extend = n.url_extend, sc.retry_history_load = 0
  WHERE sc.id_connector_history IS NULL AND s.id_tenant_private IS NULL;
DELETE d FROM securitycurrency_defect d JOIN securitycurrency sc ON sc.id_securitycurrency = d.id_securitycurrency
  JOIN security s ON s.id_securitycurrency = sc.id_securitycurrency
  WHERE d.field = 'id_connector_history' AND d.old_value = 'gt.datafeed.onvista' AND sc.id_connector_history IS NOT NULL
    AND s.isin IN ('DE0007236101', 'DE0007100000', 'IT0003465736', 'DK0016268840');

-- UBS ETF FTSE 100 on SIX had no intraday connector.
UPDATE securitycurrency sc JOIN security s ON s.id_securitycurrency = sc.id_securitycurrency
  JOIN stockexchange e ON e.id_stockexchange = s.id_stockexchange
  SET sc.id_connector_intra = 'gt.datafeed.six', sc.url_intra_extend = 'LU0136242590CHF4', sc.retry_intra_load = 0
  WHERE s.isin = 'LU0136242590' AND s.currency = 'CHF' AND e.mic = 'XSWX' AND sc.id_connector_intra IS NULL;

-- Yahoo answers EXXX.F with an outdated last price, half of the current one; EXXX.DE is the listing on Xetra.
UPDATE securitycurrency sc JOIN security s ON s.id_securitycurrency = sc.id_securitycurrency
  SET sc.url_intra_extend = 'EXXX.DE', sc.retry_intra_load = 0
  WHERE s.isin = 'DE000A0D8Q23' AND sc.id_connector_intra = 'gt.datafeed.yahoo' AND sc.url_intra_extend = 'EXXX.F';

-- Yahoo no longer knows the symbol of the former Daimler AG.
UPDATE security SET url_split_extend = 'MBG.DE', retry_split_load = 0
  WHERE isin = 'DE0007100000' AND id_connector_split = 'gt.datafeed.yahoo' AND url_split_extend = 'DAI.DE';

-- The class V of this fund reinvests its income, so it needs no dividend connector.
UPDATE security s SET s.dist_frequency = 0
  WHERE s.isin = 'CH0023406561' AND s.dist_frequency = 1 AND s.id_connector_dividend IS NULL
    AND NOT EXISTS (SELECT 1 FROM dividend d WHERE d.id_securitycurrency = s.id_securitycurrency);

-- The UBC server often answers "Server is too busy". The pair keeps that connector where it loads prices.
UPDATE securitycurrency sc JOIN currencypair cp ON cp.id_securitycurrency = sc.id_securitycurrency
  SET sc.id_connector_history = 'gt.datafeed.yahoo', sc.url_history_extend = NULL, sc.retry_history_load = 0
  WHERE cp.from_currency = 'NZD' AND cp.to_currency = 'CHF' AND sc.id_connector_history = 'gt.datafeed.fxubc'
    AND (sc.retry_history_load > 0
      OR NOT EXISTS (SELECT 1 FROM historyquote h WHERE h.id_securitycurrency = sc.id_securitycurrency));

-- CryptoCompare refuses requests without an API key, CoinMarketCap needs none.
UPDATE globalparameters SET property_string = 'gt.datafeed.coinmarketcap'
  WHERE property_name IN ('gt.cryptocurrency.history.connector', 'gt.cryptocurrency.intra.connector')
    AND property_string = 'gt.datafeed.cryptocompare'
    AND NOT EXISTS (SELECT 1 FROM connector_apikey k WHERE k.id_provider = 'cryptocompare');

-- Two funds were delivered with an end of 2026-12-31 although they are still traded.
UPDATE security SET active_to_date = '2036-01-01'
  WHERE isin IN ('LU0136242590', 'LU0292096186') AND active_to_date = '2026-12-31';
-- SECTION-END seed_connectors

-- SECTION-BEGIN fred_api_key_reminder
-- Reminds the main administrator after signing in while the API key of FRED is missing; the message can switch it off.
INSERT IGNORE INTO globalparameters (property_name, property_int, changed_by_system, input_rule)
  VALUES ('gt.fred.apikey.reminder', 1, 0, 'enum:0,1');
-- SECTION-END fred_api_key_reminder
