-- Single notification of an alert; see V0_40_7__allocation_ranges.sql.
-- SECTION-BEGIN alert-notify-once
-- An alert of the six alert types may notify only once and then switch itself off. notified_once_at holds the UTC time
-- of the notification that switched it off; notify_once_trigger marks exactly that notification, so that its delivery
-- survives the alert being off while older pending notifications of the strategy are cancelled as before.
ALTER TABLE algo_strategy ADD COLUMN IF NOT EXISTS notify_once TINYINT(1) NOT NULL DEFAULT 0;
ALTER TABLE algo_strategy ADD COLUMN IF NOT EXISTS notified_once_at DATETIME NULL;
ALTER TABLE algo_message_alert ADD COLUMN IF NOT EXISTS notify_once_trigger TINYINT(1) NOT NULL DEFAULT 0;
-- SECTION-END alert-notify-once
