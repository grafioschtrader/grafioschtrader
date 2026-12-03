-- Spin-offs with several target securities. Each target of a spin-off becomes one row of security_action_allotment
-- with its ratio, its economic cost allocation and its German tax treatment. security_action keeps the parent, the
-- ex-date, the note and the history basis; its successor, ISIN and ratio columns remain for the ISIN change only.
-- The cost allocation copied into every application is dropped, the calculations read the allotments directly.
CREATE TABLE IF NOT EXISTS security_action_allotment (
  id_security_action_allotment int(11) NOT NULL AUTO_INCREMENT,
  id_security_action int(11) NOT NULL,
  id_security_new int(11) NOT NULL,
  isin_new varchar(12) NOT NULL COMMENT 'ISIN of the target, denormalized for display',
  from_factor int(11) NOT NULL COMMENT 'Parent units on the ex-date',
  to_factor int(11) NOT NULL COMMENT 'Target units per from_factor parent units',
  cost_allocation double NOT NULL COMMENT 'Economic share of the parent cost, 0 < q < 1',
  cost_allocation_source varchar(255) DEFAULT NULL,
  tax_treatment_de tinyint(4) NOT NULL COMMENT 'SpinOffTaxTreatmentDe',
  cost_allocation_de double DEFAULT NULL COMMENT 'German share when it differs from cost_allocation',
  PRIMARY KEY (id_security_action_allotment),
  UNIQUE KEY uq_saal_action_security (id_security_action, id_security_new),
  KEY fk_saal_security (id_security_new),
  CONSTRAINT fk_saal_action FOREIGN KEY (id_security_action) REFERENCES security_action (id_security_action)
    ON DELETE CASCADE,
  CONSTRAINT fk_saal_security FOREIGN KEY (id_security_new) REFERENCES securitycurrency (id_securitycurrency)
) ENGINE=InnoDB DEFAULT CHARSET=utf8 COLLATE=utf8_general_ci;

-- Check, copy and rebuild run only while the old spin-off columns exist. A second run, for example after spin-offs
-- with several targets were recorded, skips them.
DELIMITER //

CREATE OR REPLACE PROCEDURE MigrateSpinOffAllotment()
BEGIN
  IF EXISTS (SELECT * FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'security_action' AND COLUMN_NAME = 'cost_allocation') THEN
    IF EXISTS (SELECT 1 FROM security_action WHERE action_type = 1 AND (id_security_new IS NULL OR isin_new IS NULL
        OR from_factor IS NULL OR to_factor IS NULL OR cost_allocation IS NULL)) THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Spin-off without target, ratio or cost allocation';
    END IF;
    IF EXISTS (SELECT 1 FROM `transaction` t JOIN security_action_application p
        ON p.id_security_action_app = t.id_security_action_app JOIN security_action a
        ON a.id_security_action = p.id_security_action
        WHERE t.security_action_role = 3 AND NOT (t.id_securitycurrency <=> a.id_security_new)) THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Spin-off child booking whose security is not the target';
    END IF;

    INSERT INTO security_action_allotment (id_security_action, id_security_new, isin_new, from_factor, to_factor,
      cost_allocation, cost_allocation_source, tax_treatment_de, cost_allocation_de)
    SELECT a.id_security_action, a.id_security_new, a.isin_new, a.from_factor, a.to_factor, a.cost_allocation,
      a.cost_allocation_source, COALESCE(a.tax_treatment_de, 0), a.cost_allocation_de
    FROM security_action a WHERE a.action_type = 1 AND NOT EXISTS (SELECT 1 FROM security_action_allotment x
      WHERE x.id_security_action = a.id_security_action);

    ALTER TABLE security_action MODIFY isin_new varchar(12) DEFAULT NULL;
    ALTER TABLE security_action MODIFY note varchar(4000) DEFAULT NULL;
    UPDATE security_action SET id_security_new = NULL, isin_new = NULL, from_factor = NULL, to_factor = NULL
      WHERE action_type = 1;
    UPDATE security_action_application p JOIN security_action a ON a.id_security_action = p.id_security_action
      SET p.id_transaction_sell = NULL, p.id_transaction_buy = NULL WHERE a.action_type = 1;
    ALTER TABLE security_action DROP COLUMN IF EXISTS cost_allocation, DROP COLUMN IF EXISTS cost_allocation_source,
      DROP COLUMN IF EXISTS tax_treatment_de, DROP COLUMN IF EXISTS cost_allocation_de;
    ALTER TABLE security_action_application DROP COLUMN IF EXISTS cost_allocation;
  END IF;
END //

DELIMITER ;

CALL MigrateSpinOffAllotment();
DROP PROCEDURE IF EXISTS MigrateSpinOffAllotment;

-- Simulation run log: one anonymous row per replay request with its start profile and its measured outcome, as the
-- data basis for a run budget. No tenant, user, strategy or instrument reference, so the rows outlive the environments
-- and accounts they came from. Rows older than gt.simulation.run.log.retention.months are deleted on every write.
CREATE TABLE IF NOT EXISTS algo_simulation_run_log (
  id_run_log               int(11)      NOT NULL AUTO_INCREMENT,
  finished_at              datetime     NOT NULL,
  outcome                  varchar(14)  NOT NULL,
  opening_date             date         NOT NULL,
  end_date                 date         NOT NULL,
  trading_days_planned     int(11)      NOT NULL,
  strategy_impls           varchar(100) DEFAULT NULL,
  instruments              smallint(6)  DEFAULT NULL,
  currencies               smallint(6)  DEFAULT NULL,
  security_accounts        smallint(6)  DEFAULT NULL,
  cash_accounts            smallint(6)  DEFAULT NULL,
  algo_classes             smallint(6)  DEFAULT NULL,
  rebalancing_per_year     smallint(6)  DEFAULT NULL,
  cash_standing_orders     smallint(6)  DEFAULT NULL,
  security_standing_orders smallint(6)  DEFAULT NULL,
  apply_tax_models         tinyint(1)   DEFAULT NULL,
  generate_bond_coupons    tinyint(1)   DEFAULT NULL,
  custody_modelled         tinyint(1)   DEFAULT NULL,
  fee_model_active         tinyint(1)   DEFAULT NULL,
  opening_with_positions   tinyint(1)   DEFAULT NULL,
  opening_transactions     int(11)      DEFAULT NULL,
  mean_reversion_scopes    smallint(6)  DEFAULT NULL,
  exposure_series_daily    smallint(6)  DEFAULT NULL,
  exposure_series_weekly   smallint(6)  DEFAULT NULL,
  exposure_series_monthly  smallint(6)  DEFAULT NULL,
  ms_prepare               int(11)      NOT NULL,
  duration_ms              bigint(20)   DEFAULT NULL,
  ms_init                  int(11)      DEFAULT NULL,
  ms_valuation             int(11)      DEFAULT NULL,
  ms_rebalancing           int(11)      DEFAULT NULL,
  ms_exposure              int(11)      DEFAULT NULL,
  ms_mean_reversion        int(11)      DEFAULT NULL,
  ms_income                int(11)      DEFAULT NULL,
  ms_finish                int(11)      DEFAULT NULL,
  failed_step              varchar(16)  DEFAULT NULL,
  trading_days_done        int(11)      DEFAULT NULL,
  timeline_dates           int(11)      DEFAULT NULL,
  securities_end           smallint(6)  DEFAULT NULL,
  checkpoints              int(11)      DEFAULT NULL,
  exposure_checks          int(11)      DEFAULT NULL,
  events_written           int(11)      DEFAULT NULL,
  transactions_booked      int(11)      DEFAULT NULL,
  processors               smallint(6)  NOT NULL,
  overlapped               tinyint(1)   DEFAULT NULL,
  gt_version               varchar(20)  DEFAULT NULL,
  PRIMARY KEY (id_run_log),
  KEY idx_algo_simulation_run_log_finished (finished_at, id_run_log)
);

DELETE FROM globalparameters WHERE property_name = 'gt.simulation.run.log.retention.months';
INSERT INTO globalparameters (property_name, property_int, changed_by_system, input_rule)
  VALUES ('gt.simulation.run.log.retention.months', 36, 0, 'min:1,max:120');
