-- The shipped import template groups belong to an administrator, usually the main administrator.
--
-- Task MOVE_CREATED_BY_USER_TO_OTHER_USER moves the shipped shared data from user 1 to the main administrator shortly
-- after the registration. It misses the groups 1 to 5, which were shipped with created_by = 7, and the group
-- 'Grafioschtrader' when V0_36_3 added it after the task had already run.
--
-- New owner: the owner of the shipped group 6 (DEGIRO) if that is an administrator, otherwise the administrator with the
-- lowest id. Without any administrator it is user 1, so that the task moves the groups on later.
SET @id_shipped_owner = COALESCE(
  (SELECT MIN(p.created_by)
     FROM imp_trans_platform p
     JOIN user_role ur ON ur.id_user = p.created_by
     JOIN role r ON r.id_role = ur.id_role
    WHERE p.id_trans_imp_platform = 6
      AND p.creation_time < '2021-03-01 00:00:00'
      AND r.rolename = 'ROLE_ADMIN'),
  (SELECT MIN(ur.id_user) FROM user_role ur JOIN role r ON r.id_role = ur.id_role
    WHERE r.rolename = 'ROLE_ADMIN'),
  1);

-- The creation time leaves out groups that a user created later.
UPDATE imp_trans_platform p
   SET p.created_by = @id_shipped_owner
 WHERE p.id_trans_imp_platform BETWEEN 1 AND 5
   AND p.created_by = 7
   AND p.creation_time < '2021-02-01 00:00:00';

-- V0_36_3 reused a group of the same name if a user already had one. Only a group created together with its shipped
-- templates is the shipped one.
UPDATE imp_trans_platform p
   SET p.created_by = @id_shipped_owner
 WHERE p.name = 'Grafioschtrader'
   AND p.created_by = 1
   AND EXISTS (SELECT 1
                 FROM imp_trans_template t
                WHERE t.id_trans_imp_platform = p.id_trans_imp_platform
                  AND t.created_by = 1
                  AND t.valid_since = '2000-01-01'
                  AND ABS(TIMESTAMPDIFF(SECOND, p.creation_time, t.creation_time)) <= 60);

-- Open change requests for a group go to its owner.
UPDATE propose_change_entity pe
  JOIN propose_request pr ON pr.id_propose_request = pe.id_propose_request
  JOIN imp_trans_platform p ON p.id_trans_imp_platform = pe.id_entity
   SET pe.id_owner_entity = p.created_by
 WHERE pr.entity = 'ImportTransactionPlatform'
   AND pr.data_change_state = 0;

-- The rights on a template follow from its group, so open change requests for a template go to the owner of the group.
UPDATE propose_change_entity pe
  JOIN propose_request pr ON pr.id_propose_request = pe.id_propose_request
  JOIN imp_trans_template t ON t.id_trans_imp_template = pe.id_entity
  JOIN imp_trans_platform p ON p.id_trans_imp_platform = t.id_trans_imp_platform
   SET pe.id_owner_entity = p.created_by
 WHERE pr.entity = 'ImportTransactionTemplate'
   AND pr.data_change_state = 0;

-- A change request can also create a record. It then names the parent record that carries the rights instead of the
-- record to be changed.
ALTER TABLE propose_change_entity MODIFY COLUMN id_entity INT(11) NULL;
ALTER TABLE propose_change_entity ADD COLUMN IF NOT EXISTS id_parent_entity INT(11) NULL AFTER id_entity;
ALTER TABLE propose_change_entity DROP CONSTRAINT IF EXISTS CK_ProposeChangeEntity_Target;
ALTER TABLE propose_change_entity ADD CONSTRAINT CK_ProposeChangeEntity_Target
  CHECK ((id_entity IS NULL) <> (id_parent_entity IS NULL));
