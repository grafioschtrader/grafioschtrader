-- Merger as a security action, the same columns as V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql adds.
ALTER TABLE security_action ADD COLUMN IF NOT EXISTS cash_amount DOUBLE NULL AFTER fraction_price;
ALTER TABLE security_action ADD COLUMN IF NOT EXISTS merger_tax_treatment_de TINYINT(4) NULL AFTER cash_amount;
