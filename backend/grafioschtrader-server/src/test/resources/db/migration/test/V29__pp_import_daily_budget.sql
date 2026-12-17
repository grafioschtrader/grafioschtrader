-- Charge each analysis or dry run once, including failed attempts. Preserve administrator overrides.
INSERT IGNORE INTO entity_limit
  (limit_type, entity_name, relation_entity_name, count_scope, owner_scope, limit_value,
   created_by, last_modified_by, last_modified_time, version)
SELECT 1, 'PpImportRequest', NULL, NULL, NULL, 5, 0, 0, CURRENT_TIMESTAMP, 0;

-- The REST and browser scenarios share the alledit fixture across independent imports on the same day.
INSERT INTO entity_limit
  (limit_type, entity_name, id_role, limit_value, created_by, last_modified_by, last_modified_time, version)
SELECT 1, 'PpImportRequest', id_role, 20, 0, 0, CURRENT_TIMESTAMP, 0 FROM `role` WHERE rolename = 'ROLE_ALLEDIT';
