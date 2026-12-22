-- Merger as a security action, the same columns as V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql adds.
ALTER TABLE security_action ADD COLUMN IF NOT EXISTS cash_amount DOUBLE NULL AFTER fraction_price;
ALTER TABLE security_action ADD COLUMN IF NOT EXISTS merger_tax_treatment_de TINYINT(4) NULL AFTER cash_amount;

-- SECTION-BEGIN security_action_app_move
-- Transactions an ISIN change moved to its successor, one row per application and transaction, so that a chain of ISIN
-- changes is reversed step by step. The transactions of applications made before are recognized by their tag: neither
-- the system pair nor a pair the user entered, whose sale lies on the old security.
CREATE TABLE IF NOT EXISTS security_action_app_move (
  id_security_action_app INT NOT NULL,
  id_transaction INT NOT NULL,
  PRIMARY KEY (id_security_action_app, id_transaction),
  KEY fk_saam_transaction (id_transaction),
  CONSTRAINT fk_saam_application FOREIGN KEY (id_security_action_app)
    REFERENCES security_action_application (id_security_action_app) ON DELETE CASCADE,
  CONSTRAINT fk_saam_transaction FOREIGN KEY (id_transaction)
    REFERENCES transaction (id_transaction) ON DELETE CASCADE
);
INSERT IGNORE INTO security_action_app_move (id_security_action_app, id_transaction)
SELECT a.id_security_action_app, t.id_transaction FROM transaction t
JOIN security_action_application a ON a.id_security_action_app = t.id_security_action_app AND a.is_reversed = 0
JOIN security_action sa ON sa.id_security_action = a.id_security_action AND sa.action_type = 0
LEFT JOIN transaction c ON c.id_transaction = t.con_id_transaction
  AND c.id_security_action_app = t.id_security_action_app AND c.id_securitycurrency = sa.id_security_old
WHERE NOT (t.note <=> 'System-Created') AND t.simulation_opening = 0
  AND t.id_securitycurrency <> sa.id_security_old AND c.id_transaction IS NULL;
-- SECTION-END security_action_app_move

-- SECTION-BEGIN gtnet_dataset_exchange
-- Datasets an instance announces per exchange kind, comma-separated entries name:version. For the own entry the
-- application writes the column at startup, for a peer it holds what the peer published.
ALTER TABLE g_net_entity ADD COLUMN IF NOT EXISTS datasets VARCHAR(500) NULL AFTER max_limit;
-- SECTION-END gtnet_dataset_exchange

-- SECTION-BEGIN security_action_hint
-- Cases of missing security actions, one per instrument. Found by redirected dividend and split loads and by GTNet peers.
CREATE TABLE IF NOT EXISTS security_action_hint (
  id_security_action_hint INT NOT NULL AUTO_INCREMENT,
  id_securitycurrency INT NOT NULL,
  isin_old CHAR(12) NOT NULL,
  isin_target CHAR(12) NULL,
  sources TINYINT NOT NULL,
  first_seen DATETIME NOT NULL,
  last_seen DATETIME NOT NULL,
  request_started_at DATETIME(6) NULL,
  occurrences INT NOT NULL,
  state TINYINT NOT NULL,
  revision INT NOT NULL,
  result_json MEDIUMTEXT NULL,
  reason_code TINYINT NULL,
  decided_at DATETIME NULL,
  PRIMARY KEY (id_security_action_hint),
  UNIQUE KEY uk_security_action_hint_security (id_securitycurrency),
  KEY idx_security_action_hint_state (state, last_seen),
  CONSTRAINT fk_security_action_hint_security FOREIGN KEY (id_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- Daily web searches of one user for the research of missing security actions, paid with the key of the installation.
INSERT IGNORE INTO entity_limit
  (limit_type, entity_name, relation_entity_name, count_scope, owner_scope, limit_value,
   created_by, last_modified_by, last_modified_time, version)
SELECT 1, 'SecurityActionSearch', NULL, NULL, NULL, 60, 0, 0, CURRENT_TIMESTAMP, 0;
-- SECTION-END security_action_hint

-- SECTION-BEGIN source_parameters
-- The sources of the sector classification and of the fundamental data move from application.properties to the global
-- settings. The complete list of sector sources is longer than the 100 characters of the value so far. The sector
-- sources stay empty here, because saving a test security must never contact a provider.
ALTER TABLE globalparameters MODIFY COLUMN property_string VARCHAR(255) DEFAULT NULL;
INSERT IGNORE INTO globalparameters (property_name, property_string, changed_by_system) VALUES
  ('gt.sector.sources', '', 0),
  ('gt.sector.gtnet.share.sources', 'ishares,xtrackers,spdr,invesco,vaneck,amundi,landg,findb', 0),
  ('gt.fundamental.sources', 'sec,yahoo,finnhub,eulerpool', 0);
INSERT IGNORE INTO globalparameters (property_name, property_int, changed_by_system, input_rule) VALUES
  ('gt.sector.max.age.days', 120, 0, 'min:1,max:3650');
-- SECTION-END source_parameters
