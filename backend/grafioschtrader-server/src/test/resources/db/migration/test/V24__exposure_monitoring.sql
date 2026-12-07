-- Portfolio monitoring evaluates exposure signals: their regime is stored in algo_alert_state under the bound key
-- 'EXPOSURE', together with the sample it was decided on.
ALTER TABLE algo_alert_state ADD COLUMN IF NOT EXISTS sample_date DATE DEFAULT NULL;

UPDATE algo_strategy SET alert_enabled = 1 WHERE algo_strategy_impl = 72 AND alert_enabled = 0;
