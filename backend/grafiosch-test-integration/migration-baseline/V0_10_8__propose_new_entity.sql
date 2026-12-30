-- Change requests that create a record, for the entity ProposeChangeEntity in grafiosch-base. The master database receives
-- them through the application migration that introduced them; until V0_10_0__init.sql is regenerated from it, this script
-- changes the table here and is harmless later.
ALTER TABLE propose_change_entity MODIFY COLUMN id_entity INT(11) NULL;
ALTER TABLE propose_change_entity ADD COLUMN IF NOT EXISTS id_parent_entity INT(11) NULL AFTER id_entity;
ALTER TABLE propose_change_entity DROP CONSTRAINT IF EXISTS CK_ProposeChangeEntity_Target;
ALTER TABLE propose_change_entity ADD CONSTRAINT CK_ProposeChangeEntity_Target
  CHECK ((id_entity IS NULL) <> (id_parent_entity IS NULL));
