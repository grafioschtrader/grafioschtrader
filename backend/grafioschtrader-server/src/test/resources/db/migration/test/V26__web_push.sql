-- Web Push notifications; see V0_40_7__allocation_ranges.sql. Only the MAX default is seeded, as in V4.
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
-- SECTION-END web-push
