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
