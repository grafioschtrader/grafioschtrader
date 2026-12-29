-- Start with demo resets disabled on every installation, including upgrades with old source tenant ids.
-- A demo server can opt in again for either language by setting the respective source tenant id.
INSERT INTO globalparameters (property_name, property_int, changed_by_system, input_rule)
VALUES ('gt.source.demo.idtenant.de', 0, 0, 'min:0'),
       ('gt.source.demo.idtenant.en', 0, 0, 'min:0')
ON DUPLICATE KEY UPDATE property_int = 0, changed_by_system = 0, input_rule = 'min:0';

-- Without source tenants the reset (task type 41) failed every night. Remove these failed runs (state 2) from the task
-- history; failures of other tasks stay, as they may still need attention.
DELETE FROM task_data_change WHERE id_task = 41 AND progress_state = 2;

-- Limit the size of a CSV transaction import, which is held in memory. A value changed by the administrator is kept.
INSERT INTO globalparameters (property_name, property_int, changed_by_system, input_rule)
VALUES ('gt.import.csv.max.lines', 20000, 0, 'min:1000,max:200000')
ON DUPLICATE KEY UPDATE input_rule = VALUES(input_rule);

-- Daily allowance for checks of a connector draft, each of which calls addresses the user names. INSERT IGNORE
-- preserves an administrator's override.
INSERT IGNORE INTO entity_limit
  (limit_type, entity_name, relation_entity_name, count_scope, owner_scope, limit_value,
   created_by, last_modified_by, last_modified_time, version)
SELECT 2, 'ConnectorDraftCheck', NULL, NULL, NULL, 100, 0, 0, CURRENT_TIMESTAMP, 0;
