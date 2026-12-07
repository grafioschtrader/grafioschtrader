-- The MAX defaults of grafioschtrader_t, and the list EntityLimitSeedGuardTest reads to prove that every
-- registered MAX key reaches this database. nv.bat dumps limit_type = 0 into V2, so on a freshly generated
-- dump these inserts find the same unique keys already present; the migration stays because it is the only
-- readable statement of what the bootstrap owes, and because a dump taken before a new key was registered
-- would otherwise leave that key unlimited. Keep it idempotent.
--
-- Only default rows belong here. Role and user limits are owned by the integration/E2E tests, which create
-- them from testdata/limit_entity.csv - that is why grafioschtrader_t carries no daily budgets and the tests
-- are not throttled by one.

INSERT IGNORE INTO `entity_limit`
  (`limit_type`, `entity_name`, `relation_entity_name`, `count_scope`, `owner_scope`, `limit_value`,
   `created_by`, `last_modified_by`, `last_modified_time`, `version`)
SELECT 0, x.entity_name, x.relation_entity_name, x.count_scope, x.owner_scope,
       COALESCE((SELECT gp.property_int FROM `globalparameters` gp WHERE gp.property_name = x.property_name),
                x.default_value),
       0, 0, CURRENT_TIMESTAMP, 0
  FROM (
                  SELECT 'Transaction'      AS entity_name, CAST(NULL AS CHAR(40)) AS relation_entity_name,
                         CAST(NULL AS SIGNED) AS count_scope, 0 AS owner_scope,
                         'gt.max.transaction' AS property_name, 5000 AS default_value
        UNION ALL SELECT 'Cashaccount',     NULL, NULL, 0, 'gt.max.cash.account',     30
        UNION ALL SELECT 'Portfolio',       NULL, NULL, 0, 'gt.max.portfolio',        20
        UNION ALL SELECT 'Securityaccount', NULL, NULL, 0, 'gt.max.security.account', 20
        UNION ALL SELECT 'WatchlistIndicatorColumn', NULL, NULL, 0, NULL, 20
        UNION ALL SELECT 'TenantAIProvider', NULL, NULL, 0, NULL, 4
        UNION ALL SELECT 'Watchlist',       NULL, NULL, 0, 'gt.max.watchlist',        30
        UNION ALL SELECT 'CorrelationSet',  NULL, NULL, 0, 'gt.max.correlation.set',  10
        UNION ALL SELECT 'StandingOrder',   NULL, NULL, 0, 'gt.max.standing.order',   50
        UNION ALL SELECT 'SimulationTenant', NULL, NULL, 0, 'gt.max.simulation.environments', 5
        UNION ALL SELECT 'Watchlist',      'Securitycurrency', 1, 0, 'gt.max.watchlist.length',        200
        UNION ALL SELECT 'Watchlist',      'Securitycurrency', 0, 0, 'gt.max.securities.currencies',  2000
        UNION ALL SELECT 'CorrelationSet', 'Securitycurrency', 1, 0, 'gt.max.correlation.instruments',  20
        UNION ALL SELECT 'Security', 'Securitysplit',      1, 1, 'gt.max.instrument.splits',               20
        UNION ALL SELECT 'Security', 'HistoryquotePeriod', 1, 1, 'gt.max.instrument.historyquote.periods', 20
        UNION ALL SELECT 'Security',            NULL, NULL, 2, NULL,  2000
        UNION ALL SELECT 'Currencypair',        NULL, NULL, 2, NULL,   500
        UNION ALL SELECT 'Assetclass',          NULL, NULL, 2, NULL,   200
        UNION ALL SELECT 'Stockexchange',       NULL, NULL, 2, NULL,   100
        UNION ALL SELECT 'GTNetSecurityImport', NULL, NULL, 2, NULL, 20000
        UNION ALL SELECT 'ImportTransactionHead', NULL,                   NULL, 0, NULL,   20
        UNION ALL SELECT 'ImportTransactionPos',  NULL,                   NULL, 0, NULL, 8000
        UNION ALL SELECT 'ImportTransactionHead', 'ImportTransactionPos',    1, 0, NULL, 2000
        UNION ALL SELECT 'TaxYearCorrection',     NULL,                   NULL, 0, NULL, 1000
        UNION ALL SELECT 'GTNetSecurityImpHead',  NULL,                   NULL, 0, NULL,  200
        UNION ALL SELECT 'GTNetSecurityImpHead',  'GTNetSecurityImpPos',     0, 0, NULL, 1000
        UNION ALL SELECT 'GTNetSecurityImpHead',  'GTNetSecurityImpPos',     1, 0, NULL,  200
        UNION ALL SELECT 'ShareInvite',           NULL,                   NULL, 0, NULL,   20
        UNION ALL SELECT 'AlgoTop',               NULL,                   NULL, 0, NULL,     20
        UNION ALL SELECT 'AlgoAssetclass',        NULL,                   NULL, 0, NULL,    200
        UNION ALL SELECT 'AlgoSecurity',          NULL,                   NULL, 0, NULL,   2000
        UNION ALL SELECT 'AlgoStrategy',          NULL,                   NULL, 0, NULL,   4000
        UNION ALL SELECT 'AlgoExecutionState',    NULL,                   NULL, 0, NULL,  10000
        UNION ALL SELECT 'AlgoEventLog',          NULL,                   NULL, 0, NULL, 200000
        UNION ALL SELECT 'BankruptSecurity',      NULL,                   NULL, 2, NULL,    200
        UNION ALL SELECT 'GenericConnectorDef',       NULL,               NULL, 2, NULL,     20
        UNION ALL SELECT 'ImportTransactionPlatform', NULL,               NULL, 2, NULL,     50
        UNION ALL SELECT 'ImportTransactionTemplate', NULL,               NULL, 2, NULL,    300
        UNION ALL SELECT 'TradingCalendarRuleSet',    NULL,               NULL, 2, NULL,    200
        UNION ALL SELECT 'TradingPlatformPlan',       NULL,               NULL, 2, NULL,    100
        UNION ALL SELECT 'RiskFreeRateMapping',       NULL,               NULL, 2, NULL,     50
        UNION ALL SELECT 'UDFMetadataSecurity',       NULL,               NULL, 2, NULL,     50
        UNION ALL SELECT 'UDFMetadataSubscription', NULL, NULL, 2, NULL, 50
        UNION ALL SELECT 'UDFMetadataGeneral',        NULL,               NULL, 2, NULL,     50
        UNION ALL SELECT 'MailSettingForward',        NULL,               NULL, 2, NULL,     50
        UNION ALL SELECT 'UserAccessToken',           NULL,               NULL, 2, NULL,      5
        UNION ALL SELECT 'OAuthAuthorization',        NULL,               NULL, 2, NULL,     10
        UNION ALL SELECT 'UserPasskey',               NULL,               NULL, 2, NULL,     10
        UNION ALL SELECT 'WebPushSubscription',       NULL,               NULL, 2, NULL,     10
        UNION ALL SELECT 'MailSendRecv',              NULL,               NULL, 2, NULL,   2000
        UNION ALL SELECT 'ProposeUserTask',           NULL,               NULL, 2, NULL,    100
        UNION ALL SELECT 'ManagedClient',             NULL,               NULL, 0, NULL,     20
        UNION ALL SELECT 'InstrumentLogo',            NULL,               NULL, 2, NULL,    100
  ) x;
