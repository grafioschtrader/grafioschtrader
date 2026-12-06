-- Same table as production migration V0_40_6__task_daily_claim.sql. Removed when nv.bat regenerates V1 at release.
CREATE TABLE IF NOT EXISTS task_daily_claim (
  id_task tinyint(4) NOT NULL COMMENT 'ITaskType value of the daily job',
  claimed_due datetime NOT NULL COMMENT 'Latest claimed scheduled instant, UTC',
  PRIMARY KEY (id_task)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
