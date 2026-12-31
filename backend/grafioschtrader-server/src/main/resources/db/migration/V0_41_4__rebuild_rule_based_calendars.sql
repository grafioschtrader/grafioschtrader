-- Holidays of the stock exchanges in years that were added to the global trading calendar later.
-- SECTION-BEGIN rebuild_rule_based_calendars
-- V0_40_2 filled the years 2026 and 2027 of the global trading calendar where they were empty. An installation whose
-- exchange calendars had already been calculated up to 2030 never received the holidays of its exchanges for these
-- years, because the weekly job only continues after max_calendar_upd_date.
-- id_task 53 = CREATE_STOCK_EXCHANGE_CALENDAR_BY_RULE_SET; without an entity and without additional information it
-- rebuilds the calendars of all rule based exchanges and keeps the days entered by a user.
INSERT INTO task_data_change (id_task, execution_priority, entity, id_entity, earliest_start_time, creation_time,
  old_value_varchar, progress_state)
SELECT 53, 20, NULL, NULL, UTC_TIMESTAMP(), UTC_TIMESTAMP(), NULL, 0
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM task_data_change
  WHERE id_task = 53 AND id_entity IS NULL AND old_value_varchar IS NULL AND progress_state = 0);
-- SECTION-END rebuild_rule_based_calendars

-- The definition of a generic connector can be offered to other instances over GTNet. This is separate from
-- gt_net_send_allowed, which concerns the prices.
-- SECTION-BEGIN generic_connector_gtnet_definition
ALTER TABLE generic_connector_def ADD COLUMN IF NOT EXISTS gt_net_def_state TINYINT(3) NOT NULL DEFAULT 0
  COMMENT 'Definition over GTNet: 0 = own, 1 = offered to other instances, 2 = from a peer' AFTER gt_net_send_allowed;
-- SECTION-END generic_connector_gtnet_definition
