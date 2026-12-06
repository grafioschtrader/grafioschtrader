-- Latest scheduled instant per daily job that has been put into the task queue. Cron trigger, start-up task and the
-- catch-up of missed daily jobs claim an instant with a conditional UPDATE, so each instant is enqueued at most once,
-- independent of the rows in task_data_change. The rows are created on demand by the application.
CREATE TABLE IF NOT EXISTS task_daily_claim (
  id_task tinyint(4) NOT NULL COMMENT 'ITaskType value of the daily job',
  claimed_due datetime NOT NULL COMMENT 'Latest claimed scheduled instant, UTC',
  PRIMARY KEY (id_task)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
