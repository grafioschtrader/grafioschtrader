-- Optional allocation range of a strategy hierarchy node, parent-relative like percentage. NULL derives the limit from
-- the rebalancing configuration: class tolerance, security band, or 0 .. percentage for a node owned by an entry
-- strategy (AlgoAllocationRange).
ALTER TABLE algo_top_asset_security ADD COLUMN IF NOT EXISTS lower_percentage DOUBLE DEFAULT NULL;
ALTER TABLE algo_top_asset_security ADD COLUMN IF NOT EXISTS upper_percentage DOUBLE DEFAULT NULL;

-- The invested and reduced share of an exposure signal (algo_strategy_impl = 72) become the upper and lower limit of
-- every leaf the signal controls: the signal now moves a leaf to its upper limit when invested and to its lower limit
-- when reduced, and the derived range 0 .. percentage equals the former default 100 / 0. The effective shares are read
-- the way AlertConfigAdapter.read reads a configuration: the flat parameters when any of them has a value, otherwise the
-- JSON; a missing key is 100 / 0, and values outside 0 <= reduced < invested <= 100 count as 100 / 0. A second run finds
-- no keys any more and writes nothing.
DROP TABLE IF EXISTS migr_exposure_share;
CREATE TABLE migr_exposure_share AS
SELECT s.id_algo_rule_strategy, r.id_algo_assetclass_security AS id_node, s.activatable,
  CASE WHEN EXISTS (SELECT 1 FROM algo_rule_strategy_param p WHERE p.id_algo_rule_strategy = s.id_algo_rule_strategy
      AND TRIM(p.param_value) <> '' AND p.param_value <> 'null')
    THEN COALESCE((SELECT CAST(p.param_value AS DOUBLE) FROM algo_rule_strategy_param p
      WHERE p.id_algo_rule_strategy = s.id_algo_rule_strategy AND p.param_name = 'investedPercentage'
      AND TRIM(p.param_value) <> '' AND p.param_value <> 'null'), 100)
    ELSE COALESCE(CAST(NULLIF(JSON_VALUE(s.strategy_config, '$.investedPercentage'), 'null') AS DOUBLE), 100)
  END AS invested,
  CASE WHEN EXISTS (SELECT 1 FROM algo_rule_strategy_param p WHERE p.id_algo_rule_strategy = s.id_algo_rule_strategy
      AND TRIM(p.param_value) <> '' AND p.param_value <> 'null')
    THEN COALESCE((SELECT CAST(p.param_value AS DOUBLE) FROM algo_rule_strategy_param p
      WHERE p.id_algo_rule_strategy = s.id_algo_rule_strategy AND p.param_name = 'reducedPercentage'
      AND TRIM(p.param_value) <> '' AND p.param_value <> 'null'), 0)
    ELSE COALESCE(CAST(NULLIF(JSON_VALUE(s.strategy_config, '$.reducedPercentage'), 'null') AS DOUBLE), 0)
  END AS reduced
FROM algo_strategy s JOIN algo_rule_strategy r ON r.id_algo_rule_strategy = s.id_algo_rule_strategy
WHERE s.algo_strategy_impl = 72;
UPDATE migr_exposure_share SET invested = 100, reduced = 0
  WHERE NOT (reduced >= 0 AND reduced < invested AND invested <= 100);

-- Winning activatable signal per leaf: on the leaf itself, else on its class, else on its AlgoTop. A winner left at
-- 100 / 0 still shadows a signal further up.
DROP TABLE IF EXISTS migr_exposure_leaf;
CREATE TABLE migr_exposure_leaf AS
SELECT n.id_algo_assetclass_security AS id_leaf,
  COALESCE(
    (SELECT MIN(e.id_algo_rule_strategy) FROM migr_exposure_share e
      WHERE e.activatable = 1 AND e.id_node = n.id_algo_assetclass_security),
    (SELECT MIN(e.id_algo_rule_strategy) FROM migr_exposure_share e
      WHERE e.activatable = 1 AND e.id_node = a.id_algo_security_parent),
    (SELECT MIN(e.id_algo_rule_strategy) FROM migr_exposure_share e
      WHERE e.activatable = 1 AND e.id_node = c.id_algo_assetclass_parent)) AS id_strategy
FROM algo_top_asset_security n
JOIN algo_security a ON a.id_algo_assetclass_security = n.id_algo_assetclass_security
JOIN algo_assetclass c ON c.id_algo_assetclass_security = a.id_algo_security_parent
WHERE n.dtype = 'S' AND n.percentage IS NOT NULL;

-- A limit already set explicitly on a controlled leaf is kept and from now on governs its side.
UPDATE algo_top_asset_security n
JOIN migr_exposure_leaf l ON l.id_leaf = n.id_algo_assetclass_security
JOIN migr_exposure_share e ON e.id_algo_rule_strategy = l.id_strategy
SET n.lower_percentage = CASE WHEN e.reduced <> 0 AND n.lower_percentage IS NULL
      THEN n.percentage * e.reduced / 100 ELSE n.lower_percentage END,
    n.upper_percentage = CASE WHEN e.invested <> 100 AND n.upper_percentage IS NULL
      THEN n.percentage * e.invested / 100 ELSE n.upper_percentage END;

-- The shares leave every exposure configuration, drafts included: a draft activated later uses the ranges of its leaves.
DELETE p FROM algo_rule_strategy_param p
JOIN algo_strategy s ON s.id_algo_rule_strategy = p.id_algo_rule_strategy
WHERE s.algo_strategy_impl = 72 AND p.param_name IN ('investedPercentage', 'reducedPercentage');
UPDATE algo_strategy SET strategy_config = JSON_REMOVE(strategy_config, '$.investedPercentage', '$.reducedPercentage')
WHERE algo_strategy_impl = 72 AND strategy_config IS NOT NULL
  AND (JSON_EXISTS(strategy_config, '$.investedPercentage') OR JSON_EXISTS(strategy_config, '$.reducedPercentage'));

DROP TABLE IF EXISTS migr_exposure_leaf;
DROP TABLE IF EXISTS migr_exposure_share;

-- Portfolio monitoring evaluates exposure signals: their regime is stored in algo_alert_state under the bound key
-- 'EXPOSURE', together with the sample it was decided on.
ALTER TABLE algo_alert_state ADD COLUMN IF NOT EXISTS sample_date DATE DEFAULT NULL;

-- An exposure signal used to be saved with alert_enabled = 0 by force, which was never the user's choice; its
-- notifications now follow the switch of the monitoring overview like those of an alert.
UPDATE algo_strategy SET alert_enabled = 1 WHERE algo_strategy_impl = 72 AND alert_enabled = 0;

-- Logo of the PDF report, one per tenant. Not mapped on the Tenant entity, so it never travels with a tenant load or
-- response; ReportLogoService reads and writes it.
ALTER TABLE tenant ADD COLUMN IF NOT EXISTS report_logo MEDIUMBLOB NULL;

-- Give every active instrument a fresh start for loading prices: the retry counters of intraday and historical prices
-- are reset for securities still active today and for all currency pairs, in each case only where a connector is set.
UPDATE securitycurrency sc JOIN security s ON sc.id_securitycurrency = s.id_securitycurrency
  SET sc.retry_history_load = 0 WHERE sc.id_connector_history IS NOT NULL
  AND s.active_to_date >= CURDATE() AND sc.retry_history_load > 0;
UPDATE securitycurrency sc JOIN security s ON sc.id_securitycurrency = s.id_securitycurrency SET sc.retry_intra_load = 0
  WHERE sc.id_connector_intra IS NOT NULL AND s.active_to_date >= CURDATE() AND sc.retry_intra_load > 0;
UPDATE securitycurrency sc JOIN currencypair c ON sc.id_securitycurrency = c.id_securitycurrency
  SET sc.retry_history_load = 0 WHERE sc.id_connector_history IS NOT NULL AND sc.retry_history_load > 0;
UPDATE securitycurrency sc JOIN currencypair c ON sc.id_securitycurrency = c.id_securitycurrency
  SET sc.retry_intra_load = 0 WHERE sc.id_connector_intra IS NOT NULL AND sc.retry_intra_load > 0;

-- SECTION-BEGIN web-push
-- Web Push notifications to the devices of the users: the VAPID key pair of the instance, one subscription per browser
-- installation, the push flag of the forward settings and the push step of the durable alarm delivery.
CREATE TABLE IF NOT EXISTS web_push_vapid_key (
  id_web_push_vapid_key INT NOT NULL,
  public_key VARCHAR(100) NOT NULL,
  private_key VARCHAR(512) NOT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (id_web_push_vapid_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;

CREATE TABLE IF NOT EXISTS web_push_subscription (
  id_web_push_subscription INT NOT NULL AUTO_INCREMENT,
  id_user INT NOT NULL,
  endpoint VARCHAR(1024) NOT NULL,
  endpoint_hash CHAR(64) NOT NULL,
  p256dh VARCHAR(100) NOT NULL,
  auth VARCHAR(30) NOT NULL,
  device_name VARCHAR(50) NOT NULL,
  full_content TINYINT(1) NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL,
  last_seen_at DATETIME NOT NULL,
  last_success_at DATETIME NULL,
  last_failure_at DATETIME NULL,
  last_failure_status SMALLINT NULL,
  failure_count SMALLINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id_web_push_subscription),
  UNIQUE KEY UK_WebPushSubscription_EndpointHash (endpoint_hash),
  KEY FK_WebPushSubscription_User (id_user),
  CONSTRAINT FK_WebPushSubscription_User FOREIGN KEY (id_user) REFERENCES user (id_user) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;

-- Null means the default of the message type, so existing rows keep it
ALTER TABLE mail_setting_forward ADD COLUMN IF NOT EXISTS push_notification TINYINT(1) NULL;

ALTER TABLE algo_message_alert ADD COLUMN IF NOT EXISTS delivery_push TINYINT(1) NULL;
ALTER TABLE algo_message_alert ADD COLUMN IF NOT EXISTS delivery_push_title VARCHAR(120) NULL;
ALTER TABLE algo_message_alert ADD COLUMN IF NOT EXISTS delivery_push_body VARCHAR(400) NULL;
ALTER TABLE algo_message_alert ADD COLUMN IF NOT EXISTS delivery_push_short VARCHAR(120) NULL;
ALTER TABLE algo_message_alert ADD COLUMN IF NOT EXISTS push_progress JSON NULL;
ALTER TABLE algo_message_alert ADD COLUMN IF NOT EXISTS push_outcome VARCHAR(16) NULL;
ALTER TABLE algo_message_alert ADD COLUMN IF NOT EXISTS push_completed_at DATETIME NULL;
-- The time of the alarm bounds the lifetime of its push; a delivery update must not move it
ALTER TABLE algo_message_alert MODIFY COLUMN alert_time DATETIME NOT NULL DEFAULT current_timestamp();

INSERT IGNORE INTO globalparameters (property_name, property_int, changed_by_system, input_rule)
  VALUES ('g.webpush.use', 1, 0, 'enum:0,1');

-- At most 10 devices per user
INSERT IGNORE INTO entity_limit
 (limit_type, entity_name, relation_entity_name, count_scope, owner_scope, limit_value,
 created_by, last_modified_by, last_modified_time, version)
SELECT 0, x.entity_name, x.relation_entity_name, x.count_scope, x.owner_scope, x.default_value,
 0, 0, CURRENT_TIMESTAMP, 0
FROM (SELECT 'WebPushSubscription' AS entity_name, CAST(NULL AS CHAR(40)) AS relation_entity_name,
 CAST(NULL AS SIGNED) AS count_scope, 2 AS owner_scope,
 CAST(NULL AS CHAR) AS property_name, 10 AS default_value) x;
-- 20 activations, renamings, content switches or deletions per user and day
INSERT IGNORE INTO entity_limit
 (limit_type, entity_name, relation_entity_name, count_scope, owner_scope, limit_value,
 created_by, last_modified_by, last_modified_time, version)
SELECT 1, 'WebPushSubscription', NULL, NULL, NULL, 20, 0, 0, CURRENT_TIMESTAMP, 0;
-- SECTION-END web-push

-- SECTION-BEGIN alert-notify-once
-- An alert of the six alert types may notify only once and then switch itself off. notified_once_at holds the UTC time
-- of the notification that switched it off; notify_once_trigger marks exactly that notification, so that its delivery
-- survives the alert being off while older pending notifications of the strategy are cancelled as before.
ALTER TABLE algo_strategy ADD COLUMN IF NOT EXISTS notify_once TINYINT(1) NOT NULL DEFAULT 0;
ALTER TABLE algo_strategy ADD COLUMN IF NOT EXISTS notified_once_at DATETIME NULL;
ALTER TABLE algo_message_alert ADD COLUMN IF NOT EXISTS notify_once_trigger TINYINT(1) NOT NULL DEFAULT 0;
-- SECTION-END alert-notify-once
