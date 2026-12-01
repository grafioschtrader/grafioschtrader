-- Renames the library-owned GTNet persistence objects from gt_net* / GTNet* to g_net* / GNet* so that
-- applications built on grafiosch-base / grafiosch-server-base no longer inherit the gt application prefix.
-- Grafioschtrader-owned tables (gt_net_lastprice, gt_net_historyquote, gt_net_instrument*, gt_net_security_imp_*,
-- gt_net_supplier_detail_hist, gt_net_supplier_detail_last) keep their names; only their foreign-key columns
-- referencing library tables follow.

DELIMITER //

CREATE OR REPLACE PROCEDURE MigrateGNetLibrarySchema()
BEGIN
  DECLARE done INT DEFAULT FALSE;
  DECLARE v_table VARCHAR(64);
  DECLARE v_constraint VARCHAR(64);
  DECLARE fk_cursor CURSOR FOR
    SELECT DISTINCT TABLE_NAME, CONSTRAINT_NAME
    FROM INFORMATION_SCHEMA.KEY_COLUMN_USAGE
    WHERE TABLE_SCHEMA = DATABASE()
      AND REFERENCED_TABLE_NAME IS NOT NULL
      AND (
        TABLE_NAME IN (
          'gt_net', 'g_net',
          'gt_net_config', 'g_net_config',
          'gt_net_config_entity', 'g_net_config_entity',
          'gt_net_entity', 'g_net_entity',
          'gt_net_exchange_log', 'g_net_exchange_log',
          'gt_net_maintenance_window', 'g_net_maintenance_window',
          'gt_net_message', 'g_net_message',
          'gt_net_message_answer', 'g_net_message_answer',
          'gt_net_message_attempt', 'g_net_message_attempt',
          'gt_net_message_param', 'g_net_message_param',
          'gt_net_supplier_detail', 'g_net_supplier_detail'
        )
        OR REFERENCED_TABLE_NAME IN (
          'gt_net', 'g_net',
          'gt_net_config', 'g_net_config',
          'gt_net_config_entity', 'g_net_config_entity',
          'gt_net_entity', 'g_net_entity',
          'gt_net_exchange_log', 'g_net_exchange_log',
          'gt_net_maintenance_window', 'g_net_maintenance_window',
          'gt_net_message', 'g_net_message',
          'gt_net_message_answer', 'g_net_message_answer',
          'gt_net_message_attempt', 'g_net_message_attempt',
          'gt_net_message_param', 'g_net_message_param',
          'gt_net_supplier_detail', 'g_net_supplier_detail'
        )
      );
  DECLARE CONTINUE HANDLER FOR NOT FOUND SET done = TRUE;

  -- 1. Drop all foreign keys on or referencing the library tables (by column/table metadata so historical
  --    constraint names are caught as well).
  OPEN fk_cursor;
  fk_loop: LOOP
    FETCH fk_cursor INTO v_table, v_constraint;
    IF done THEN
      LEAVE fk_loop;
    END IF;
    SET @drop_fk_sql = CONCAT('ALTER TABLE `', v_table, '` DROP FOREIGN KEY `', v_constraint, '`');
    PREPARE stmt FROM @drop_fk_sql;
    EXECUTE stmt;
    DEALLOCATE PREPARE stmt;
  END LOOP;
  CLOSE fk_cursor;
END //

CREATE OR REPLACE PROCEDURE RenameGNetTableIfExists(IN p_old VARCHAR(64), IN p_new VARCHAR(64))
BEGIN
  IF EXISTS (
    SELECT 1 FROM INFORMATION_SCHEMA.TABLES
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = p_old
  ) AND NOT EXISTS (
    SELECT 1 FROM INFORMATION_SCHEMA.TABLES
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = p_new
  ) THEN
    SET @rename_tbl_sql = CONCAT('RENAME TABLE `', p_old, '` TO `', p_new, '`');
    PREPARE stmt FROM @rename_tbl_sql;
    EXECUTE stmt;
    DEALLOCATE PREPARE stmt;
  END IF;
END //

CREATE OR REPLACE PROCEDURE RenameGNetColumnIfExists(
  IN p_table VARCHAR(64),
  IN p_old VARCHAR(64),
  IN p_new VARCHAR(64),
  IN p_definition VARCHAR(255)
)
BEGIN
  IF EXISTS (
    SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = p_table AND COLUMN_NAME = p_old
  ) THEN
    SET @rename_col_sql = CONCAT('ALTER TABLE `', p_table, '` CHANGE COLUMN `', p_old, '` `', p_new, '` ', p_definition);
    PREPARE stmt FROM @rename_col_sql;
    EXECUTE stmt;
    DEALLOCATE PREPARE stmt;
  END IF;
END //

CREATE OR REPLACE PROCEDURE RenameGNetIndexIfExists(
  IN p_table VARCHAR(64),
  IN p_old VARCHAR(64),
  IN p_new VARCHAR(64)
)
BEGIN
  IF EXISTS (
    SELECT 1 FROM INFORMATION_SCHEMA.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = p_table AND INDEX_NAME = p_old
  ) AND NOT EXISTS (
    SELECT 1 FROM INFORMATION_SCHEMA.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = p_table AND INDEX_NAME = p_new
  ) THEN
    SET @rename_idx_sql = CONCAT('ALTER TABLE `', p_table, '` RENAME INDEX `', p_old, '` TO `', p_new, '`');
    PREPARE stmt FROM @rename_idx_sql;
    EXECUTE stmt;
    DEALLOCATE PREPARE stmt;
  END IF;
END //

DELIMITER ;

-- 1. Drop foreign keys
CALL MigrateGNetLibrarySchema();

-- 2. Rename the 11 library tables
CALL RenameGNetTableIfExists('gt_net', 'g_net');
CALL RenameGNetTableIfExists('gt_net_config', 'g_net_config');
CALL RenameGNetTableIfExists('gt_net_config_entity', 'g_net_config_entity');
CALL RenameGNetTableIfExists('gt_net_entity', 'g_net_entity');
CALL RenameGNetTableIfExists('gt_net_exchange_log', 'g_net_exchange_log');
CALL RenameGNetTableIfExists('gt_net_maintenance_window', 'g_net_maintenance_window');
CALL RenameGNetTableIfExists('gt_net_message', 'g_net_message');
CALL RenameGNetTableIfExists('gt_net_message_answer', 'g_net_message_answer');
CALL RenameGNetTableIfExists('gt_net_message_attempt', 'g_net_message_attempt');
CALL RenameGNetTableIfExists('gt_net_message_param', 'g_net_message_param');
CALL RenameGNetTableIfExists('gt_net_supplier_detail', 'g_net_supplier_detail');

-- 3. Rename columns in library and Grafioschtrader tables
CALL RenameGNetColumnIfExists('g_net', 'id_gt_net', 'id_g_net', 'int(11) NOT NULL AUTO_INCREMENT');
CALL RenameGNetColumnIfExists('g_net_config', 'id_gt_net', 'id_g_net', 'int(11) NOT NULL');
CALL RenameGNetColumnIfExists('g_net_config_entity', 'id_gt_net_entity', 'id_g_net_entity', 'int(11) NOT NULL');
CALL RenameGNetColumnIfExists('g_net_entity', 'id_gt_net_entity', 'id_g_net_entity', 'int(11) NOT NULL AUTO_INCREMENT');
CALL RenameGNetColumnIfExists('g_net_entity', 'id_gt_net', 'id_g_net', 'int(11) NOT NULL');
CALL RenameGNetColumnIfExists('g_net_exchange_log', 'id_gt_net_exchange_log', 'id_g_net_exchange_log', 'int(11) NOT NULL AUTO_INCREMENT');
CALL RenameGNetColumnIfExists('g_net_exchange_log', 'id_gt_net', 'id_g_net', 'int(11) NOT NULL');
CALL RenameGNetColumnIfExists('g_net_maintenance_window', 'id_gt_net_maintenance_window', 'id_g_net_maintenance_window', 'int(11) NOT NULL AUTO_INCREMENT');
CALL RenameGNetColumnIfExists('g_net_maintenance_window', 'id_gt_net', 'id_g_net', 'int(11) NOT NULL COMMENT ''The remote whose services are unavailable''');
CALL RenameGNetColumnIfExists('g_net_maintenance_window', 'id_gt_net_message', 'id_g_net_message', 'int(11) NOT NULL COMMENT ''The received announcement this window was read from''');
CALL RenameGNetColumnIfExists('g_net_message', 'id_gt_net_message', 'id_g_net_message', 'int(11) NOT NULL AUTO_INCREMENT');
CALL RenameGNetColumnIfExists('g_net_message', 'id_gt_net', 'id_g_net', 'int(11) NOT NULL');
CALL RenameGNetColumnIfExists('g_net_message', 'id_source_gt_net_message', 'id_source_g_net_message', 'int(11) DEFAULT NULL');
CALL RenameGNetColumnIfExists('g_net_message_answer', 'id_gt_net_message_answer', 'id_g_net_message_answer', 'int(11) NOT NULL AUTO_INCREMENT');
CALL RenameGNetColumnIfExists('g_net_message_attempt', 'id_gt_net_message_attempt', 'id_g_net_message_attempt', 'int(11) NOT NULL AUTO_INCREMENT');
CALL RenameGNetColumnIfExists('g_net_message_attempt', 'id_gt_net', 'id_g_net', 'int(11) NOT NULL COMMENT ''Target GNet instance to receive the message''');
CALL RenameGNetColumnIfExists('g_net_message_attempt', 'id_gt_net_message', 'id_g_net_message', 'int(11) NOT NULL COMMENT ''The broadcast message to deliver''');
CALL RenameGNetColumnIfExists('g_net_message_param', 'id_gt_net_message', 'id_g_net_message', 'int(11) NOT NULL');
CALL RenameGNetColumnIfExists('g_net_supplier_detail', 'id_gt_net_supplier_detail', 'id_g_net_supplier_detail', 'int(11) NOT NULL AUTO_INCREMENT');
CALL RenameGNetColumnIfExists('g_net_supplier_detail', 'id_gt_net', 'id_g_net', 'int(11) NOT NULL');
CALL RenameGNetColumnIfExists('gt_net_security_imp_gap', 'id_gt_net', 'id_g_net', 'int(11) NOT NULL');
CALL RenameGNetColumnIfExists('gt_net_supplier_detail_hist', 'id_gt_net_supplier_detail', 'id_g_net_supplier_detail', 'int(11) NOT NULL');
CALL RenameGNetColumnIfExists('gt_net_supplier_detail_last', 'id_gt_net_supplier_detail', 'id_g_net_supplier_detail', 'int(11) NOT NULL');

-- 4. Rename indexes explicitly (including FK-supporting indexes so recreated FKs reuse them under the new names)
CALL RenameGNetIndexIfExists('g_net_entity', 'UQ_gt_net_entity_kind', 'UQ_g_net_entity_kind');
CALL RenameGNetIndexIfExists('g_net_entity', 'FK_GtNetEntity_GtNet', 'FK_GNetEntity_GNet');
CALL RenameGNetIndexIfExists('g_net_exchange_log', 'FK_GtNetExchangeLog_GtNet', 'FK_GNetExchangeLog_GNet');
CALL RenameGNetIndexIfExists('g_net_maintenance_window', 'uk_gt_net_maintenance_window', 'uk_g_net_maintenance_window');
CALL RenameGNetIndexIfExists('g_net_maintenance_window', 'idx_gt_net_maintenance_window_active', 'idx_g_net_maintenance_window_active');
CALL RenameGNetIndexIfExists('g_net_maintenance_window', 'idx_gt_net_maintenance_window_message', 'idx_g_net_maintenance_window_message');
CALL RenameGNetIndexIfExists('g_net_message', 'uk_gt_net_message_source', 'uk_g_net_message_source');
CALL RenameGNetIndexIfExists('g_net_message', 'FK_GtNetMessage_GtNet', 'FK_GNetMessage_GNet');
CALL RenameGNetIndexIfExists('g_net_message', 'FK_GtNetMessage_GtNetMessage', 'FK_GNetMessage_GNetMessage');
CALL RenameGNetIndexIfExists('g_net_message_answer', 'Unique_GtNetMessageAnswer', 'Unique_GNetMessageAnswer');
CALL RenameGNetIndexIfExists('g_net_message_attempt', 'uk_message_gtnet', 'uk_message_gnet');
CALL RenameGNetIndexIfExists('g_net_message_attempt', 'idx_attempt_gtnet', 'idx_attempt_gnet');
CALL RenameGNetIndexIfExists('g_net_supplier_detail', 'FK_GtNetSupplierDetail', 'FK_GNetSupplierDetail');
CALL RenameGNetIndexIfExists('g_net_supplier_detail', 'FK_GtNetSupplierDetail_SecurityCurrency', 'FK_GNetSupplierDetail_SecurityCurrency');
CALL RenameGNetIndexIfExists('gt_net_security_imp_gap', 'FK_GTNetSecurityImpGap_GTNet', 'FK_GTNetSecurityImpGap_GNet');

DROP PROCEDURE IF EXISTS MigrateGNetLibrarySchema;
DROP PROCEDURE IF EXISTS RenameGNetTableIfExists;
DROP PROCEDURE IF EXISTS RenameGNetColumnIfExists;
DROP PROCEDURE IF EXISTS RenameGNetIndexIfExists;

-- 5. Re-create foreign keys with their exact referential actions
ALTER TABLE `g_net_config` DROP FOREIGN KEY IF EXISTS `FK_GNetConfig_GNet`;
ALTER TABLE `g_net_config` ADD CONSTRAINT `FK_GNetConfig_GNet`
  FOREIGN KEY (`id_g_net`) REFERENCES `g_net` (`id_g_net`) ON DELETE CASCADE;

ALTER TABLE `g_net_entity` DROP FOREIGN KEY IF EXISTS `FK_GNetEntity_GNet`;
ALTER TABLE `g_net_entity` ADD CONSTRAINT `FK_GNetEntity_GNet`
  FOREIGN KEY (`id_g_net`) REFERENCES `g_net` (`id_g_net`) ON DELETE CASCADE;

ALTER TABLE `g_net_config_entity` DROP FOREIGN KEY IF EXISTS `FK_GNetConfigEntity_GNetEntity`;
ALTER TABLE `g_net_config_entity` ADD CONSTRAINT `FK_GNetConfigEntity_GNetEntity`
  FOREIGN KEY (`id_g_net_entity`) REFERENCES `g_net_entity` (`id_g_net_entity`) ON DELETE CASCADE ON UPDATE CASCADE;

ALTER TABLE `g_net_exchange_log` DROP FOREIGN KEY IF EXISTS `FK_GNetExchangeLog_GNet`;
ALTER TABLE `g_net_exchange_log` ADD CONSTRAINT `FK_GNetExchangeLog_GNet`
  FOREIGN KEY (`id_g_net`) REFERENCES `g_net` (`id_g_net`) ON DELETE CASCADE;

ALTER TABLE `g_net_message` DROP FOREIGN KEY IF EXISTS `FK_GNetMessage_GNet`;
ALTER TABLE `g_net_message` ADD CONSTRAINT `FK_GNetMessage_GNet`
  FOREIGN KEY (`id_g_net`) REFERENCES `g_net` (`id_g_net`) ON DELETE CASCADE;

ALTER TABLE `g_net_message` DROP FOREIGN KEY IF EXISTS `FK_GNetMessage_GNetMessage`;
ALTER TABLE `g_net_message` ADD CONSTRAINT `FK_GNetMessage_GNetMessage`
  FOREIGN KEY (`reply_to`) REFERENCES `g_net_message` (`id_g_net_message`) ON DELETE SET NULL;

ALTER TABLE `g_net_maintenance_window` DROP FOREIGN KEY IF EXISTS `fk_maintenance_window_gnet`;
ALTER TABLE `g_net_maintenance_window` ADD CONSTRAINT `fk_maintenance_window_gnet`
  FOREIGN KEY (`id_g_net`) REFERENCES `g_net` (`id_g_net`) ON DELETE CASCADE;

ALTER TABLE `g_net_maintenance_window` DROP FOREIGN KEY IF EXISTS `fk_maintenance_window_message`;
ALTER TABLE `g_net_maintenance_window` ADD CONSTRAINT `fk_maintenance_window_message`
  FOREIGN KEY (`id_g_net_message`) REFERENCES `g_net_message` (`id_g_net_message`) ON DELETE CASCADE;

ALTER TABLE `g_net_message_attempt` DROP FOREIGN KEY IF EXISTS `fk_attempt_gnet`;
ALTER TABLE `g_net_message_attempt` ADD CONSTRAINT `fk_attempt_gnet`
  FOREIGN KEY (`id_g_net`) REFERENCES `g_net` (`id_g_net`) ON DELETE CASCADE;

ALTER TABLE `g_net_message_attempt` DROP FOREIGN KEY IF EXISTS `fk_attempt_message`;
ALTER TABLE `g_net_message_attempt` ADD CONSTRAINT `fk_attempt_message`
  FOREIGN KEY (`id_g_net_message`) REFERENCES `g_net_message` (`id_g_net_message`) ON DELETE CASCADE;

ALTER TABLE `g_net_message_param` DROP FOREIGN KEY IF EXISTS `FK_GNetMessageParam_GNetMessage`;
ALTER TABLE `g_net_message_param` ADD CONSTRAINT `FK_GNetMessageParam_GNetMessage`
  FOREIGN KEY (`id_g_net_message`) REFERENCES `g_net_message` (`id_g_net_message`) ON DELETE CASCADE;

ALTER TABLE `g_net_supplier_detail` DROP FOREIGN KEY IF EXISTS `FK_GNetSupplierDetail_GNet`;
ALTER TABLE `g_net_supplier_detail` ADD CONSTRAINT `FK_GNetSupplierDetail_GNet`
  FOREIGN KEY (`id_g_net`) REFERENCES `g_net` (`id_g_net`) ON DELETE CASCADE;

ALTER TABLE `g_net_supplier_detail` DROP FOREIGN KEY IF EXISTS `FK_GNetSupplierDetail_SecurityCurrency`;
ALTER TABLE `g_net_supplier_detail` ADD CONSTRAINT `FK_GNetSupplierDetail_SecurityCurrency`
  FOREIGN KEY (`id_entity`) REFERENCES `securitycurrency` (`id_securitycurrency`) ON DELETE CASCADE;

ALTER TABLE `gt_net_security_imp_gap` DROP FOREIGN KEY IF EXISTS `FK_GTNetSecurityImpGap_GNet`;
ALTER TABLE `gt_net_security_imp_gap` ADD CONSTRAINT `FK_GTNetSecurityImpGap_GNet`
  FOREIGN KEY (`id_g_net`) REFERENCES `g_net` (`id_g_net`) ON DELETE CASCADE;

ALTER TABLE `gt_net_supplier_detail_hist` DROP FOREIGN KEY IF EXISTS `fk_supplier_detail_hist`;
ALTER TABLE `gt_net_supplier_detail_hist` ADD CONSTRAINT `fk_supplier_detail_hist`
  FOREIGN KEY (`id_g_net_supplier_detail`) REFERENCES `g_net_supplier_detail` (`id_g_net_supplier_detail`) ON DELETE CASCADE;

ALTER TABLE `gt_net_supplier_detail_last` DROP FOREIGN KEY IF EXISTS `fk_supplier_detail_last`;
ALTER TABLE `gt_net_supplier_detail_last` ADD CONSTRAINT `fk_supplier_detail_last`
  FOREIGN KEY (`id_g_net_supplier_detail`) REFERENCES `g_net_supplier_detail` (`id_g_net_supplier_detail`) ON DELETE CASCADE;

-- 6. Map persisted simple class names of the 10 renamed library entities (UDF columns are varchar(20) and exclude
--    GTNetMaintenanceWindow -> GNetMaintenanceWindow)
UPDATE `entity_limit`
SET `entity_name` = CASE `entity_name`
  WHEN 'GTNet' THEN 'GNet'
  WHEN 'GTNetConfig' THEN 'GNetConfig'
  WHEN 'GTNetConfigEntity' THEN 'GNetConfigEntity'
  WHEN 'GTNetEntity' THEN 'GNetEntity'
  WHEN 'GTNetExchangeLog' THEN 'GNetExchangeLog'
  WHEN 'GTNetMaintenanceWindow' THEN 'GNetMaintenanceWindow'
  WHEN 'GTNetMessage' THEN 'GNetMessage'
  WHEN 'GTNetMessageAnswer' THEN 'GNetMessageAnswer'
  WHEN 'GTNetMessageAttempt' THEN 'GNetMessageAttempt'
  WHEN 'GTNetSupplierDetail' THEN 'GNetSupplierDetail'
  ELSE `entity_name`
END
WHERE `entity_name` IN (
  'GTNet', 'GTNetConfig', 'GTNetConfigEntity', 'GTNetEntity', 'GTNetExchangeLog',
  'GTNetMaintenanceWindow', 'GTNetMessage', 'GTNetMessageAnswer', 'GTNetMessageAttempt', 'GTNetSupplierDetail'
);

UPDATE `entity_limit`
SET `relation_entity_name` = CASE `relation_entity_name`
  WHEN 'GTNet' THEN 'GNet'
  WHEN 'GTNetConfig' THEN 'GNetConfig'
  WHEN 'GTNetConfigEntity' THEN 'GNetConfigEntity'
  WHEN 'GTNetEntity' THEN 'GNetEntity'
  WHEN 'GTNetExchangeLog' THEN 'GNetExchangeLog'
  WHEN 'GTNetMaintenanceWindow' THEN 'GNetMaintenanceWindow'
  WHEN 'GTNetMessage' THEN 'GNetMessage'
  WHEN 'GTNetMessageAnswer' THEN 'GNetMessageAnswer'
  WHEN 'GTNetMessageAttempt' THEN 'GNetMessageAttempt'
  WHEN 'GTNetSupplierDetail' THEN 'GNetSupplierDetail'
  ELSE `relation_entity_name`
END
WHERE `relation_entity_name` IN (
  'GTNet', 'GTNetConfig', 'GTNetConfigEntity', 'GTNetEntity', 'GTNetExchangeLog',
  'GTNetMaintenanceWindow', 'GTNetMessage', 'GTNetMessageAnswer', 'GTNetMessageAttempt', 'GTNetSupplierDetail'
);

UPDATE `user_entity_change_count`
SET `entity_name` = CASE `entity_name`
  WHEN 'GTNet' THEN 'GNet'
  WHEN 'GTNetConfig' THEN 'GNetConfig'
  WHEN 'GTNetConfigEntity' THEN 'GNetConfigEntity'
  WHEN 'GTNetEntity' THEN 'GNetEntity'
  WHEN 'GTNetExchangeLog' THEN 'GNetExchangeLog'
  WHEN 'GTNetMaintenanceWindow' THEN 'GNetMaintenanceWindow'
  WHEN 'GTNetMessage' THEN 'GNetMessage'
  WHEN 'GTNetMessageAnswer' THEN 'GNetMessageAnswer'
  WHEN 'GTNetMessageAttempt' THEN 'GNetMessageAttempt'
  WHEN 'GTNetSupplierDetail' THEN 'GNetSupplierDetail'
  ELSE `entity_name`
END
WHERE `entity_name` IN (
  'GTNet', 'GTNetConfig', 'GTNetConfigEntity', 'GTNetEntity', 'GTNetExchangeLog',
  'GTNetMaintenanceWindow', 'GTNetMessage', 'GTNetMessageAnswer', 'GTNetMessageAttempt', 'GTNetSupplierDetail'
);

UPDATE `task_data_change`
SET `entity` = CASE `entity`
  WHEN 'GTNet' THEN 'GNet'
  WHEN 'GTNetConfig' THEN 'GNetConfig'
  WHEN 'GTNetConfigEntity' THEN 'GNetConfigEntity'
  WHEN 'GTNetEntity' THEN 'GNetEntity'
  WHEN 'GTNetExchangeLog' THEN 'GNetExchangeLog'
  WHEN 'GTNetMaintenanceWindow' THEN 'GNetMaintenanceWindow'
  WHEN 'GTNetMessage' THEN 'GNetMessage'
  WHEN 'GTNetMessageAnswer' THEN 'GNetMessageAnswer'
  WHEN 'GTNetMessageAttempt' THEN 'GNetMessageAttempt'
  WHEN 'GTNetSupplierDetail' THEN 'GNetSupplierDetail'
  ELSE `entity`
END
WHERE `entity` IN (
  'GTNet', 'GTNetConfig', 'GTNetConfigEntity', 'GTNetEntity', 'GTNetExchangeLog',
  'GTNetMaintenanceWindow', 'GTNetMessage', 'GTNetMessageAnswer', 'GTNetMessageAttempt', 'GTNetSupplierDetail'
);

UPDATE `propose_request`
SET `entity` = CASE `entity`
  WHEN 'GTNet' THEN 'GNet'
  WHEN 'GTNetConfig' THEN 'GNetConfig'
  WHEN 'GTNetConfigEntity' THEN 'GNetConfigEntity'
  WHEN 'GTNetEntity' THEN 'GNetEntity'
  WHEN 'GTNetExchangeLog' THEN 'GNetExchangeLog'
  WHEN 'GTNetMaintenanceWindow' THEN 'GNetMaintenanceWindow'
  WHEN 'GTNetMessage' THEN 'GNetMessage'
  WHEN 'GTNetMessageAnswer' THEN 'GNetMessageAnswer'
  WHEN 'GTNetMessageAttempt' THEN 'GNetMessageAttempt'
  WHEN 'GTNetSupplierDetail' THEN 'GNetSupplierDetail'
  ELSE `entity`
END
WHERE `entity` IN (
  'GTNet', 'GTNetConfig', 'GTNetConfigEntity', 'GTNetEntity', 'GTNetExchangeLog',
  'GTNetMaintenanceWindow', 'GTNetMessage', 'GTNetMessageAnswer', 'GTNetMessageAttempt', 'GTNetSupplierDetail'
);

UPDATE `udf_data`
SET `entity` = CASE `entity`
  WHEN 'GTNet' THEN 'GNet'
  WHEN 'GTNetConfig' THEN 'GNetConfig'
  WHEN 'GTNetConfigEntity' THEN 'GNetConfigEntity'
  WHEN 'GTNetEntity' THEN 'GNetEntity'
  WHEN 'GTNetExchangeLog' THEN 'GNetExchangeLog'
  WHEN 'GTNetMessage' THEN 'GNetMessage'
  WHEN 'GTNetMessageAnswer' THEN 'GNetMessageAnswer'
  WHEN 'GTNetMessageAttempt' THEN 'GNetMessageAttempt'
  WHEN 'GTNetSupplierDetail' THEN 'GNetSupplierDetail'
  ELSE `entity`
END
WHERE `entity` IN (
  'GTNet', 'GTNetConfig', 'GTNetConfigEntity', 'GTNetEntity', 'GTNetExchangeLog',
  'GTNetMessage', 'GTNetMessageAnswer', 'GTNetMessageAttempt', 'GTNetSupplierDetail'
);

UPDATE `udf_data_shared`
SET `entity` = CASE `entity`
  WHEN 'GTNet' THEN 'GNet'
  WHEN 'GTNetConfig' THEN 'GNetConfig'
  WHEN 'GTNetConfigEntity' THEN 'GNetConfigEntity'
  WHEN 'GTNetEntity' THEN 'GNetEntity'
  WHEN 'GTNetExchangeLog' THEN 'GNetExchangeLog'
  WHEN 'GTNetMessage' THEN 'GNetMessage'
  WHEN 'GTNetMessageAnswer' THEN 'GNetMessageAnswer'
  WHEN 'GTNetMessageAttempt' THEN 'GNetMessageAttempt'
  WHEN 'GTNetSupplierDetail' THEN 'GNetSupplierDetail'
  ELSE `entity`
END
WHERE `entity` IN (
  'GTNet', 'GTNetConfig', 'GTNetConfigEntity', 'GTNetEntity', 'GTNetExchangeLog',
  'GTNetMessage', 'GTNetMessageAnswer', 'GTNetMessageAttempt', 'GTNetSupplierDetail'
);

UPDATE `udf_metadata_general`
SET `entity` = CASE `entity`
  WHEN 'GTNet' THEN 'GNet'
  WHEN 'GTNetConfig' THEN 'GNetConfig'
  WHEN 'GTNetConfigEntity' THEN 'GNetConfigEntity'
  WHEN 'GTNetEntity' THEN 'GNetEntity'
  WHEN 'GTNetExchangeLog' THEN 'GNetExchangeLog'
  WHEN 'GTNetMessage' THEN 'GNetMessage'
  WHEN 'GTNetMessageAnswer' THEN 'GNetMessageAnswer'
  WHEN 'GTNetMessageAttempt' THEN 'GNetMessageAttempt'
  WHEN 'GTNetSupplierDetail' THEN 'GNetSupplierDetail'
  ELSE `entity`
END
WHERE `entity` IN (
  'GTNet', 'GTNetConfig', 'GTNetConfigEntity', 'GTNetEntity', 'GTNetExchangeLog',
  'GTNetMessage', 'GTNetMessageAnswer', 'GTNetMessageAttempt', 'GTNetSupplierDetail'
);

-- 7. Name the network GNet in the comments of the library tables
ALTER TABLE `g_net_maintenance_window` COMMENT = 'Announced maintenance windows of remote GNet instances';
ALTER TABLE `g_net_message_attempt` COMMENT = 'Tracks per-target delivery status for future-oriented GNet broadcast messages';
