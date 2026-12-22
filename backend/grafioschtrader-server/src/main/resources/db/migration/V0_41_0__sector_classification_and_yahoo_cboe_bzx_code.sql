-- Yahoo names Cboe BZX (MIC BATS) "BTS", not "BAT": the search answers ARKB or BTCL with exchange "BTS". With "BAT" the
-- security lookup placed no Yahoo listing on BATS, so it neither proposed the listing nor pointed to that exchange
-- when another one had been entered. Only YahooSymbolSearch reads this code; the Yahoo feed uses no suffix for US MICs.
UPDATE mic_provider_map SET code_provider = 'BTS' WHERE id_provider = 'yahoo' AND mic = 'BATS';

-- Economic sectors and fund composition
CREATE TABLE IF NOT EXISTS provider_value_map (
  source TINYINT NOT NULL,
  dataset VARCHAR(30) NOT NULL,
  provider_key VARCHAR(80) NOT NULL,
  target VARCHAR(30) NOT NULL,
  taxonomy TINYINT NULL,
  PRIMARY KEY (source, dataset, provider_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS equity_issue (
  id_equity_issue INT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  isin CHAR(12) NULL,
  name VARCHAR(120) NULL,
  company_key VARCHAR(20) NULL,
  company_key_origin TINYINT NULL,
  country_code CHAR(2) NULL,
  country_source TINYINT NULL,
  id_securitycurrency INT NULL,
  sector TINYINT NULL,
  sector_source TINYINT NULL,
  sector_check TINYINT NOT NULL DEFAULT 0,
  sector_as_of DATE NULL,
  classify_due DATE NULL,
  manual_reason VARCHAR(255) NULL,
  manual_id_user INT NULL,
  merge_blocked TINYINT NOT NULL DEFAULT 0,
  updated_time DATETIME NOT NULL,
  UNIQUE KEY UK_EquityIssue_Isin (isin),
  UNIQUE KEY UK_EquityIssue_Security (id_securitycurrency),
  KEY IDX_EquityIssue_Company (company_key),
  CONSTRAINT FK_EquityIssue_Security FOREIGN KEY (id_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE SET NULL,
  CONSTRAINT FK_EquityIssue_User FOREIGN KEY (manual_id_user) REFERENCES user (id_user) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS equity_issue_listing (
  mic CHAR(4) NOT NULL,
  symbol VARCHAR(30) NOT NULL,
  id_equity_issue INT NOT NULL,
  raw_symbol VARCHAR(30) NOT NULL,
  source TINYINT NOT NULL,
  blocked TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (mic, symbol),
  KEY IDX_EquityIssueListing_Issue (id_equity_issue),
  CONSTRAINT FK_EquityIssueListing_Issue FOREIGN KEY (id_equity_issue)
    REFERENCES equity_issue (id_equity_issue) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS equity_issue_observation (
  id_equity_issue INT NOT NULL,
  source TINYINT NOT NULL,
  dataset VARCHAR(30) NOT NULL,
  raw_key VARCHAR(80) NULL,
  sector TINYINT NULL,
  country_code CHAR(2) NULL,
  as_of_date DATE NULL,
  attempt_time DATETIME NOT NULL,
  outcome TINYINT NOT NULL,
  http_status SMALLINT NULL,
  PRIMARY KEY (id_equity_issue, source, dataset),
  CONSTRAINT FK_EquityIssueObs_Issue FOREIGN KEY (id_equity_issue)
    REFERENCES equity_issue (id_equity_issue) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS security_sector_config (
  id_securitycurrency INT NOT NULL PRIMARY KEY,
  replication TINYINT NOT NULL,
  replication_origin TINYINT NOT NULL,
  id_proxy_securitycurrency INT NULL,
  proxy_origin TINYINT NULL,
  issuer_source TINYINT NULL,
  issuer_ref VARCHAR(80) NULL,
  identity_stamp CHAR(64) NOT NULL,
  needs_confirmation TINYINT NOT NULL DEFAULT 0,
  refresh_requested_time DATETIME NULL,
  id_user INT NULL,
  updated_time DATETIME NOT NULL,
  CONSTRAINT FK_SecSectorConfig_Security FOREIGN KEY (id_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE CASCADE,
  CONSTRAINT FK_SecSectorConfig_Proxy FOREIGN KEY (id_proxy_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE SET NULL,
  CONSTRAINT FK_SecSectorConfig_User FOREIGN KEY (id_user) REFERENCES user (id_user) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS security_sector_profile (
  id_securitycurrency INT NOT NULL PRIMARY KEY,
  source TINYINT NOT NULL,
  composition_kind TINYINT NOT NULL,
  sector_assignment TINYINT NOT NULL,
  id_composition_securitycurrency INT NULL,
  id_equity_issue INT NULL,
  quality TINYINT NOT NULL,
  as_of_date DATE NULL,
  published_date DATE NULL,
  fetched_time DATETIME NOT NULL,
  computed_time DATETIME NOT NULL,
  content_hash CHAR(64) NOT NULL,
  raw_weight_sum DOUBLE NULL,
  gross_weight DOUBLE NULL,
  equity_weight DOUBLE NULL,
  identified_weight DOUBLE NULL,
  non_equity_weight DOUBLE NULL,
  unresolved_gross_weight DOUBLE NULL,
  source_version VARCHAR(40) NULL,
  recompute_pending TINYINT NOT NULL DEFAULT 0,
  manual_reason VARCHAR(255) NULL,
  manual_id_user INT NULL,
  CONSTRAINT FK_SecSectorProfile_Security FOREIGN KEY (id_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE CASCADE,
  CONSTRAINT FK_SecSectorProfile_Target FOREIGN KEY (id_composition_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE CASCADE,
  CONSTRAINT FK_SecSectorProfile_Issue FOREIGN KEY (id_equity_issue)
    REFERENCES equity_issue (id_equity_issue) ON DELETE CASCADE,
  CONSTRAINT FK_SecSectorProfile_User FOREIGN KEY (manual_id_user) REFERENCES user (id_user) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fund_holding (
  id_securitycurrency INT NOT NULL,
  id_equity_issue INT NOT NULL,
  weight DOUBLE NOT NULL,
  gross_weight DOUBLE NOT NULL,
  file_name VARCHAR(120) NULL,
  file_sector TINYINT NULL,
  PRIMARY KEY (id_securitycurrency, id_equity_issue),
  KEY IDX_FundHolding_Issue (id_equity_issue),
  CONSTRAINT FK_FundHolding_Profile FOREIGN KEY (id_securitycurrency)
    REFERENCES security_sector_profile (id_securitycurrency) ON DELETE CASCADE,
  CONSTRAINT FK_FundHolding_Issue FOREIGN KEY (id_equity_issue) REFERENCES equity_issue (id_equity_issue)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS security_sector_weight (
  id_securitycurrency INT NOT NULL,
  sector TINYINT NOT NULL,
  weight DOUBLE NOT NULL,
  PRIMARY KEY (id_securitycurrency, sector),
  CONSTRAINT FK_SecSectorWeight_Profile FOREIGN KEY (id_securitycurrency)
    REFERENCES security_sector_profile (id_securitycurrency) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS security_sector_attempt (
  id_securitycurrency INT NOT NULL,
  source TINYINT NOT NULL,
  dataset VARCHAR(30) NOT NULL,
  attempt_time DATETIME NOT NULL,
  identity_stamp CHAR(64) NOT NULL,
  outcome TINYINT NOT NULL,
  http_status SMALLINT NULL,
  reason VARCHAR(255) NULL,
  as_of_date DATE NULL,
  unmapped JSON NULL,
  unresolved JSON NULL,
  raw_weights JSON NULL,
  retry_count TINYINT NOT NULL DEFAULT 0,
  next_due DATE NULL,
  PRIMARY KEY (id_securitycurrency, source, dataset),
  CONSTRAINT FK_SecSectorAttempt_Security FOREIGN KEY (id_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Daily budgets for writes to private securities. One imported position counts as one row.
INSERT IGNORE INTO entity_limit
  (limit_type, entity_name, relation_entity_name, count_scope, owner_scope, limit_value,
   created_by, last_modified_by, last_modified_time, version)
VALUES
  (1, 'SectorHoldingsRow', NULL, NULL, NULL, 10000, 0, 0, CURRENT_TIMESTAMP, 0),
  (1, 'SecuritySectorProfile', NULL, NULL, NULL, 50, 0, 0, CURRENT_TIMESTAMP, 0);

-- Observed provider keys with a known target. Keep administrator changes when replaying this migration.
-- SectorSource: 2 FinanceDatabase, 3 Yahoo, 4 iShares, 5 Xtrackers, 7 Eulerpool.
-- SectorTaxonomy: 0 unknown, 1 GICS style, 2 Morningstar style, 3 ICB style.
INSERT IGNORE INTO provider_value_map (source, dataset, provider_key, target, taxonomy) VALUES
  (7, 'assetClass', 'ETP', 'FUND', NULL),
  (7, 'assetClass', 'Equity', 'EQUITY', NULL),
  (7, 'sector', 'Communication Services', 'COMMUNICATION', 1),
  (7, 'sector', 'Consumer Discretionary', 'CONSUMER_CYCLICAL', 1),
  (7, 'sector', 'Consumer Staples', 'CONSUMER_DEFENSIVE', 1),
  (7, 'sector', 'Energy', 'ENERGY', 1),
  (7, 'sector', 'Financial Services', 'FINANCIALS', 1),
  (7, 'sector', 'Financials', 'FINANCIALS', 1),
  (7, 'sector', 'Health Care', 'HEALTH_CARE', 1),
  (7, 'sector', 'Industrials', 'INDUSTRIALS', 1),
  (7, 'sector', 'Information Technology', 'TECHNOLOGY', 1),
  (7, 'sector', 'Materials', 'MATERIALS', 1),
  (7, 'sector', 'Real Estate', 'REAL_ESTATE', 1),
  (7, 'sector', 'Utilities', 'UTILITIES', 1),
  (7, 'sectors', 'Banks', 'FINANCIALS', 0),
  (7, 'sectors', 'Basic Materials', 'MATERIALS', 0),
  (7, 'sectors', 'Cash & Others', 'NON_EQUITY', 0),
  (7, 'sectors', 'Cash and/or Derivatives', 'NON_EQUITY', 0),
  (7, 'sectors', 'Coal & Consumable Fuels', 'ENERGY', 0),
  (7, 'sectors', 'Communication', 'COMMUNICATION', 0),
  (7, 'sectors', 'Communication Services', 'COMMUNICATION', 0),
  (7, 'sectors', 'Computer Services', 'TECHNOLOGY', 0),
  (7, 'sectors', 'Consumer Cyclical', 'CONSUMER_CYCLICAL', 0),
  (7, 'sectors', 'Consumer Defensive', 'CONSUMER_DEFENSIVE', 0),
  (7, 'sectors', 'Consumer Discretionary', 'CONSUMER_CYCLICAL', 0),
  (7, 'sectors', 'Consumer Staples', 'CONSUMER_DEFENSIVE', 0),
  (7, 'sectors', 'Diversified Reits', 'REAL_ESTATE', 0),
  (7, 'sectors', 'Energy', 'ENERGY', 0),
  (7, 'sectors', 'Financial Services', 'FINANCIALS', 0),
  (7, 'sectors', 'Financials', 'FINANCIALS', 0),
  (7, 'sectors', 'Government', 'NON_EQUITY', 0),
  (7, 'sectors', 'Health Care', 'HEALTH_CARE', 0),
  (7, 'sectors', 'Healthcare', 'HEALTH_CARE', 0),
  (7, 'sectors', 'Hotel and Lodging REITs', 'REAL_ESTATE', 0),
  (7, 'sectors', 'Hotels and Motels', 'CONSUMER_CYCLICAL', 0),
  (7, 'sectors', 'Industrials', 'INDUSTRIALS', 0),
  (7, 'sectors', 'Information Technology', 'TECHNOLOGY', 0),
  (7, 'sectors', 'Integrated Oil & Gas', 'ENERGY', 0),
  (7, 'sectors', 'Materials', 'MATERIALS', 0),
  (7, 'sectors', 'Office REITs', 'REAL_ESTATE', 0),
  (7, 'sectors', 'Oil & Gas Equipment & Services', 'ENERGY', 0),
  (7, 'sectors', 'Oil & Gas Exploration & Production', 'ENERGY', 0),
  (7, 'sectors', 'Oil & Gas Refining & Marketing & Transportation', 'ENERGY', 0),
  (7, 'sectors', 'Oil & Gas Storage & Transportation', 'ENERGY', 0),
  (7, 'sectors', 'Other Specialty REITs', 'REAL_ESTATE', 0),
  (7, 'sectors', 'Real Estate', 'REAL_ESTATE', 0),
  (7, 'sectors', 'Real Estate Holding and Development', 'REAL_ESTATE', 0),
  (7, 'sectors', 'Residential Reits', 'REAL_ESTATE', 0),
  (7, 'sectors', 'Retail Reits', 'REAL_ESTATE', 0),
  (7, 'sectors', 'Technology', 'TECHNOLOGY', 0),
  (7, 'sectors', 'Utilities', 'UTILITIES', 0),
  (2, 'sector', 'Communication Services', 'COMMUNICATION', 1),
  (2, 'sector', 'Consumer Discretionary', 'CONSUMER_CYCLICAL', 1),
  (2, 'sector', 'Consumer Staples', 'CONSUMER_DEFENSIVE', 1),
  (2, 'sector', 'Energy', 'ENERGY', 1),
  (2, 'sector', 'Financials', 'FINANCIALS', 1),
  (2, 'sector', 'Health Care', 'HEALTH_CARE', 1),
  (2, 'sector', 'Industrials', 'INDUSTRIALS', 1),
  (2, 'sector', 'Information Technology', 'TECHNOLOGY', 1),
  (2, 'sector', 'Materials', 'MATERIALS', 1),
  (2, 'sector', 'Real Estate', 'REAL_ESTATE', 1),
  (2, 'sector', 'Utilities', 'UTILITIES', 1),
  (4, 'assetClass', 'Cash', 'NON_EQUITY', NULL),
  (4, 'assetClass', 'Cash Collateral and Margins', 'NON_EQUITY', NULL),
  (4, 'assetClass', 'Equity', 'EQUITY', NULL),
  (4, 'assetClass', 'FX', 'NON_EQUITY', NULL),
  (4, 'assetClass', 'Forwards', 'NON_EQUITY', NULL),
  (4, 'assetClass', 'Futures', 'NON_EQUITY', NULL),
  (4, 'assetClass', 'Money Market', 'NON_EQUITY', NULL),
  (4, 'exchange', 'Abu Dhabi Securities Exchange', 'XADS', NULL),
  (4, 'exchange', 'Asx - All Markets', 'XASX', NULL),
  (4, 'exchange', 'Athens Exchange S.A. Cash Market', 'ASEX', NULL),
  (4, 'exchange', 'Bolsa De Madrid', 'XMAD', NULL),
  (4, 'exchange', 'Bolsa De Valores De Colombia', 'XBOG', NULL),
  (4, 'exchange', 'Bolsa Mexicana De Valores', 'XMEX', NULL),
  (4, 'exchange', 'Borsa Italiana', 'XMIL', NULL),
  (4, 'exchange', 'Bse Ltd', 'XBOM', NULL),
  (4, 'exchange', 'Budapest Stock Exchange', 'XBUD', NULL),
  (4, 'exchange', 'Bursa Malaysia', 'XKLS', NULL),
  (4, 'exchange', 'Cboe BZX', 'BATS', NULL),
  (4, 'exchange', 'Chicago Board Of Trade', 'XCBT', NULL),
  (4, 'exchange', 'Chicago Mercantile Exchange', 'XCME', NULL),
  (4, 'exchange', 'Deutsche Boerse Xetra', 'XETR', NULL),
  (4, 'exchange', 'Dubai Financial Market', 'XDFM', NULL),
  (4, 'exchange', 'Egyptian Exchange', 'XCAI', NULL),
  (4, 'exchange', 'Eurex Deutschland', 'XEUR', NULL),
  (4, 'exchange', 'Euronext Amsterdam', 'XAMS', NULL),
  (4, 'exchange', 'Gretai Securities Market', 'ROCO', NULL),
  (4, 'exchange', 'Hong Kong Exchanges And Clearing Ltd', 'XHKG', NULL),
  (4, 'exchange', 'Hong Kong Futures Exchange Ltd.', 'XHKF', NULL),
  (4, 'exchange', 'IFLL', 'IFLL', NULL),
  (4, 'exchange', 'Ice Futures U.S.', 'IFUS', NULL),
  (4, 'exchange', 'Index And Options Market', 'XIOM', NULL),
  (4, 'exchange', 'Indonesia Stock Exchange', 'XIDX', NULL),
  (4, 'exchange', 'Irish Stock Exchange - All Market', 'XDUB', NULL),
  (4, 'exchange', 'Istanbul Stock Exchange', 'XIST', NULL),
  (4, 'exchange', 'Johannesburg Stock Exchange', 'XJSE', NULL),
  (4, 'exchange', 'Korea Exchange (Futures Market)', 'XKFE', NULL),
  (4, 'exchange', 'Korea Exchange (Kosdaq)', 'XKOS', NULL),
  (4, 'exchange', 'Korea Exchange (Stock Market)', 'XKRX', NULL),
  (4, 'exchange', 'Kuwait Stock Exchange', 'XKUW', NULL),
  (4, 'exchange', 'London Stock Exchange', 'XLON', NULL),
  (4, 'exchange', 'NASDAQ', 'XNAS', NULL),
  (4, 'exchange', 'Nasdaq Omx Helsinki Ltd.', 'XHEL', NULL),
  (4, 'exchange', 'National Stock Exchange Of India', 'XNSE', NULL),
  (4, 'exchange', 'New York Stock Exchange Inc.', 'XNYS', NULL),
  (4, 'exchange', 'New Zealand Exchange Ltd', 'XNZE', NULL),
  (4, 'exchange', 'Nyse Euronext - Euronext Brussels', 'XBRU', NULL),
  (4, 'exchange', 'Nyse Euronext - Euronext Lisbon', 'XLIS', NULL),
  (4, 'exchange', 'Nyse Euronext - Euronext Paris', 'XPAR', NULL),
  (4, 'exchange', 'Nyse Mkt Llc', 'XASE', NULL),
  (4, 'exchange', 'Omx Nordic Exchange Copenhagen A/S', 'XCSE', NULL),
  (4, 'exchange', 'Oslo Bors Asa', 'XOSL', NULL),
  (4, 'exchange', 'Philippine Stock Exchange Inc.', 'XPHS', NULL),
  (4, 'exchange', 'Prague Stock Exchange', 'XPRA', NULL),
  (4, 'exchange', 'Qatar Exchange', 'DSMD', NULL),
  (4, 'exchange', 'SIX Swiss Exchange', 'XSWX', NULL),
  (4, 'exchange', 'Santiago Stock Exchange', 'XSGO', NULL),
  (4, 'exchange', 'Saudi Stock Exchange', 'XSAU', NULL),
  (4, 'exchange', 'Shanghai Stock Exchange', 'XSHG', NULL),
  (4, 'exchange', 'Shenzhen Stock Exchange', 'XSHE', NULL),
  (4, 'exchange', 'Singapore Exchange', 'XSES', NULL),
  (4, 'exchange', 'Singapore Exchange Derivatives Clearing Limited', 'XSIM', NULL),
  (4, 'exchange', 'Stock Exchange Of Thailand', 'XBKK', NULL),
  (4, 'exchange', 'Taiwan Stock Exchange', 'XTAI', NULL),
  (4, 'exchange', 'Tel Aviv Stock Exchange', 'XTAE', NULL),
  (4, 'exchange', 'Tokyo Stock Exchange', 'XJPX', NULL),
  (4, 'exchange', 'Toronto Stock Exchange', 'XTSE', NULL),
  (4, 'exchange', 'Warsaw Stock Exchange/Equities/Main Market', 'XWAR', NULL),
  (4, 'exchange', 'Wiener Boerse Ag', 'XWBO', NULL),
  (4, 'exchange', 'XBSP', 'XBSP', NULL),
  (4, 'exchange', 'Xetra', 'XETR', NULL),
  (4, 'sector', 'Cash and/or Derivatives', 'NON_EQUITY', 1),
  (4, 'sector', 'Communication', 'COMMUNICATION', 1),
  (4, 'sector', 'Consumer Discretionary', 'CONSUMER_CYCLICAL', 1),
  (4, 'sector', 'Consumer Staples', 'CONSUMER_DEFENSIVE', 1),
  (4, 'sector', 'Energy', 'ENERGY', 1),
  (4, 'sector', 'Financials', 'FINANCIALS', 1),
  (4, 'sector', 'Health Care', 'HEALTH_CARE', 1),
  (4, 'sector', 'Industrials', 'INDUSTRIALS', 1),
  (4, 'sector', 'Information Technology', 'TECHNOLOGY', 1),
  (4, 'sector', 'Materials', 'MATERIALS', 1),
  (4, 'sector', 'Real Estate', 'REAL_ESTATE', 1),
  (4, 'sector', 'Utilities', 'UTILITIES', 1),
  (5, 'assetClass', 'Cash', 'NON_EQUITY', NULL),
  (5, 'assetClass', 'Equities', 'EQUITY', NULL),
  (5, 'assetClass', 'Future', 'NON_EQUITY', NULL),
  (5, 'assetClass', 'Mutual Fund', 'FUND', NULL),
  (5, 'assetClass', 'Warrants', 'NON_EQUITY', NULL),
  (5, 'exchange', 'Australian Stock Exchange', 'XASX', NULL),
  (5, 'exchange', 'Copenhagen Stock Exchange', 'XCSE', NULL),
  (5, 'exchange', 'Euronext Amsterdam', 'XAMS', NULL),
  (5, 'exchange', 'Euronext Brussels', 'XBRU', NULL),
  (5, 'exchange', 'Euronext Lisbon', 'XLIS', NULL),
  (5, 'exchange', 'Euronext Paris', 'XPAR', NULL),
  (5, 'exchange', 'Helsinki Stock Exchange', 'XHEL', NULL),
  (5, 'exchange', 'Irish Stock Exchange', 'XDUB', NULL),
  (5, 'exchange', 'London Stock Exchange', 'XLON', NULL),
  (5, 'exchange', 'Mercado Continuo Espana', 'XMAD', NULL),
  (5, 'exchange', 'Milan Stock Exchange', 'XMIL', NULL),
  (5, 'exchange', 'NASDAQ National Market System', 'XNAS', NULL),
  (5, 'exchange', 'New York Stock Exchange', 'XNYS', NULL),
  (5, 'exchange', 'New Zealand Exchange', 'XNZE', NULL),
  (5, 'exchange', 'Oslo Stock Exchange', 'XOSL', NULL),
  (5, 'exchange', 'Stockholm Stock Exchange', 'XSTO', NULL),
  (5, 'exchange', 'Tokyo Stock Exchange', 'XJPX', NULL),
  (5, 'exchange', 'Toronto Stock Exchange', 'XTSE', NULL),
  (5, 'exchange', 'Vienna Stock Exchange', 'XWBO', NULL),
  (5, 'exchange', 'XETRA', 'XETR', NULL),
  (3, 'assetProfile', 'Basic Materials', 'MATERIALS', 2),
  (3, 'assetProfile', 'Communication Services', 'COMMUNICATION', 2),
  (3, 'assetProfile', 'Consumer Cyclical', 'CONSUMER_CYCLICAL', 2),
  (3, 'assetProfile', 'Consumer Defensive', 'CONSUMER_DEFENSIVE', 2),
  (3, 'assetProfile', 'Energy', 'ENERGY', 2),
  (3, 'assetProfile', 'Financial Services', 'FINANCIALS', 2),
  (3, 'assetProfile', 'Healthcare', 'HEALTH_CARE', 2),
  (3, 'assetProfile', 'Industrials', 'INDUSTRIALS', 2),
  (3, 'assetProfile', 'Real Estate', 'REAL_ESTATE', 2),
  (3, 'assetProfile', 'Technology', 'TECHNOLOGY', 2),
  (3, 'assetProfile', 'Utilities', 'UTILITIES', 2),
  (3, 'sectorKey', 'basic-materials', 'MATERIALS', 2),
  (3, 'sectorKey', 'communication-services', 'COMMUNICATION', 2),
  (3, 'sectorKey', 'consumer-cyclical', 'CONSUMER_CYCLICAL', 2),
  (3, 'sectorKey', 'consumer-defensive', 'CONSUMER_DEFENSIVE', 2),
  (3, 'sectorKey', 'energy', 'ENERGY', 2),
  (3, 'sectorKey', 'financial-services', 'FINANCIALS', 2),
  (3, 'sectorKey', 'healthcare', 'HEALTH_CARE', 2),
  (3, 'sectorKey', 'industrials', 'INDUSTRIALS', 2),
  (3, 'sectorKey', 'real-estate', 'REAL_ESTATE', 2),
  (3, 'sectorKey', 'technology', 'TECHNOLOGY', 2),
  (3, 'sectorKey', 'utilities', 'UTILITIES', 2),
  (3, 'sectorWeightings', 'basic_materials', 'MATERIALS', 2),
  (3, 'sectorWeightings', 'communication_services', 'COMMUNICATION', 2),
  (3, 'sectorWeightings', 'consumer_cyclical', 'CONSUMER_CYCLICAL', 2),
  (3, 'sectorWeightings', 'consumer_defensive', 'CONSUMER_DEFENSIVE', 2),
  (3, 'sectorWeightings', 'energy', 'ENERGY', 2),
  (3, 'sectorWeightings', 'financial_services', 'FINANCIALS', 2),
  (3, 'sectorWeightings', 'healthcare', 'HEALTH_CARE', 2),
  (3, 'sectorWeightings', 'industrials', 'INDUSTRIALS', 2),
  (3, 'sectorWeightings', 'realestate', 'REAL_ESTATE', 2),
  (3, 'sectorWeightings', 'technology', 'TECHNOLOGY', 2),
  (3, 'sectorWeightings', 'utilities', 'UTILITIES', 2);

-- Holdings files (source 8) accept GT names for asset classes and sectors, and MICs for exchanges.
INSERT IGNORE INTO provider_value_map (source, dataset, provider_key, target, taxonomy) VALUES
  (8, 'assetClass', 'EQUITY', 'EQUITY', NULL),
  (8, 'assetClass', 'NON_EQUITY', 'NON_EQUITY', NULL),
  (8, 'assetClass', 'FUND', 'FUND', NULL),
  (8, 'sector', 'ENERGY', 'ENERGY', 0),
  (8, 'sector', 'MATERIALS', 'MATERIALS', 0),
  (8, 'sector', 'INDUSTRIALS', 'INDUSTRIALS', 0),
  (8, 'sector', 'CONSUMER_CYCLICAL', 'CONSUMER_CYCLICAL', 0),
  (8, 'sector', 'CONSUMER_DEFENSIVE', 'CONSUMER_DEFENSIVE', 0),
  (8, 'sector', 'HEALTH_CARE', 'HEALTH_CARE', 0),
  (8, 'sector', 'FINANCIALS', 'FINANCIALS', 0),
  (8, 'sector', 'TECHNOLOGY', 'TECHNOLOGY', 0),
  (8, 'sector', 'COMMUNICATION', 'COMMUNICATION', 0),
  (8, 'sector', 'UTILITIES', 'UTILITIES', 0),
  (8, 'sector', 'REAL_ESTATE', 'REAL_ESTATE', 0),
  (8, 'sector', 'NON_EQUITY', 'NON_EQUITY', 0),
  (8, 'sector', 'UNCLASSIFIED', 'UNCLASSIFIED', 0);

INSERT IGNORE INTO provider_value_map (source, dataset, provider_key, target, taxonomy)
SELECT 8, 'exchange', mic, mic, NULL FROM stockexchange_mic;

-- Fixed part of missing coverage after netting. Only the identified holdings can change sector later.
ALTER TABLE security_sector_profile ADD COLUMN IF NOT EXISTS unidentified_gross_weight DOUBLE NULL;

-- An administrator can approve one provider's economic exposure for a synthetic fund.
ALTER TABLE security_sector_config ADD COLUMN IF NOT EXISTS aggregate_source TINYINT NULL;

-- Sector refresh intervals in calendar days. Preserve values already chosen by the administrator.
INSERT IGNORE INTO globalparameters (property_name, property_int, changed_by_system, input_rule) VALUES
  ('gt.sector.refresh.fund.holdings.days', 7, 0, 'min:1,max:3650'),
  ('gt.sector.refresh.fund.other.days', 30, 0, 'min:1,max:3650'),
  ('gt.sector.refresh.equity.days', 180, 0, 'min:1,max:3650');

-- Day of the last completed sector load of all securities. A load also takes everything obtained after it, so the
-- administrator resets it to repeat the loads since then. Starts with the day of the upgrade.
INSERT IGNORE INTO globalparameters (property_name, property_date, changed_by_system) VALUES
  ('gt.sector.load.date', CURDATE(), 1);

-- SPDR holdings files have no asset class column. The connector derives Cash from the ticker and Equity for an equity
-- fund; the Sector column uses GICS sector names. SectorSource 6 is SPDR.
INSERT IGNORE INTO provider_value_map (source, dataset, provider_key, target, taxonomy) VALUES
  (6, 'assetClass', 'Cash', 'NON_EQUITY', NULL),
  (6, 'assetClass', 'Equity', 'EQUITY', NULL),
  (6, 'sector', 'Communication Services', 'COMMUNICATION', 1),
  (6, 'sector', 'Consumer Discretionary', 'CONSUMER_CYCLICAL', 1),
  (6, 'sector', 'Consumer Staples', 'CONSUMER_DEFENSIVE', 1),
  (6, 'sector', 'Energy', 'ENERGY', 1),
  (6, 'sector', 'Financials', 'FINANCIALS', 1),
  (6, 'sector', 'Health Care', 'HEALTH_CARE', 1),
  (6, 'sector', 'Industrials', 'INDUSTRIALS', 1),
  (6, 'sector', 'Information Technology', 'TECHNOLOGY', 1),
  (6, 'sector', 'Materials', 'MATERIALS', 1),
  (6, 'sector', 'Real Estate', 'REAL_ESTATE', 1),
  (6, 'sector', 'Utilities', 'UTILITIES', 1);

-- Group share classes of US and Canadian issues by their CUSIP issuer number, characters 3 to 8 of the ISIN, unless an
-- administrator grouped or split the issue. CompanyKeyOrigin 1 is CUSIP_ISSUER.
UPDATE equity_issue SET company_key = SUBSTRING(isin, 3, 6), company_key_origin = 1
  WHERE company_key_origin IS NULL AND (isin LIKE 'US%' OR isin LIKE 'CA%');

-- Provider keys of the Invesco and VanEck holdings. SectorSource 10 is Invesco, 11 is VanEck. Invesco publishes
-- neither an asset class nor a sector, so its connector derives the asset class from the ISIN and the name of a row.
INSERT IGNORE INTO provider_value_map (source, dataset, provider_key, target, taxonomy) VALUES
  (10, 'assetClass', 'Cash', 'NON_EQUITY', NULL),
  (10, 'assetClass', 'Equity', 'EQUITY', NULL),
  (11, 'assetClass', 'Cash', 'NON_EQUITY', NULL),
  (11, 'assetClass', 'Cash Bal', 'NON_EQUITY', NULL),
  (11, 'assetClass', 'Stock', 'EQUITY', NULL),
  (11, 'sector', 'Communication Services', 'COMMUNICATION', 1),
  (11, 'sector', 'Consumer Discretionary', 'CONSUMER_CYCLICAL', 1),
  (11, 'sector', 'Consumer Staples', 'CONSUMER_DEFENSIVE', 1),
  (11, 'sector', 'Energy', 'ENERGY', 1),
  (11, 'sector', 'Financials', 'FINANCIALS', 1),
  (11, 'sector', 'Health Care', 'HEALTH_CARE', 1),
  (11, 'sector', 'Industrials', 'INDUSTRIALS', 1),
  (11, 'sector', 'Information Technology', 'TECHNOLOGY', 1),
  (11, 'sector', 'Materials', 'MATERIALS', 1),
  (11, 'sector', 'Real Estate', 'REAL_ESTATE', 1),
  (11, 'sector', 'Utilities', 'UTILITIES', 1);

-- Provider keys of the Amundi holdings. SectorSource 12 is Amundi; its instrument types and GICS sector names.
INSERT IGNORE INTO provider_value_map (source, dataset, provider_key, target, taxonomy) VALUES
  (12, 'assetClass', 'CASH', 'NON_EQUITY', NULL),
  (12, 'assetClass', 'DEPOSITORY_RECEIPT', 'EQUITY', NULL),
  (12, 'assetClass', 'EQUITY_ORDINARY', 'EQUITY', NULL),
  (12, 'assetClass', 'FUTURE', 'NON_EQUITY', NULL),
  (12, 'assetClass', 'PREFERENCE_SHARES', 'EQUITY', NULL),
  (12, 'assetClass', 'RIGHT', 'NON_EQUITY', NULL),
  (12, 'sector', 'Communication Services', 'COMMUNICATION', 1),
  (12, 'sector', 'Consumer Discretionary', 'CONSUMER_CYCLICAL', 1),
  (12, 'sector', 'Consumer Staples', 'CONSUMER_DEFENSIVE', 1),
  (12, 'sector', 'Energy', 'ENERGY', 1),
  (12, 'sector', 'Financials', 'FINANCIALS', 1),
  (12, 'sector', 'Health Care', 'HEALTH_CARE', 1),
  (12, 'sector', 'Industrials', 'INDUSTRIALS', 1),
  (12, 'sector', 'Information Technology', 'TECHNOLOGY', 1),
  (12, 'sector', 'Materials', 'MATERIALS', 1),
  (12, 'sector', 'Real Estate', 'REAL_ESTATE', 1),
  (12, 'sector', 'Utilities', 'UTILITIES', 1);

-- First sector load right after the upgrade, rather than waiting for the weekly cron gt.sector.load.cron on Sunday.
-- Task 58 = SECURITY_SECTOR_LOAD without entity, priority 40 = PRIO_VERY_LOW like the weekly run, state 0 = waiting.
-- It starts 10 minutes later, after the price update the startup queues. The configured gt.sector.sources still
-- decide which providers are asked. With gt.use.sector=false no worker serves task 58, so the row stays waiting.
-- Idempotent: skipped while such a task is still waiting or running.
INSERT INTO task_data_change (id_task, execution_priority, entity, id_entity, earliest_start_time, creation_time,
  exec_start_time, exec_end_time, old_value_varchar, old_value_number, progress_state, failed_message_code)
SELECT 58, 40, NULL, NULL, UTC_TIMESTAMP() + INTERVAL 10 MINUTE, UTC_TIMESTAMP(), NULL, NULL, NULL, NULL, 0, NULL
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM task_data_change WHERE id_task = 58 AND id_entity IS NULL AND progress_state IN (0, 4));

-- Kind of an issue's country: 1 = the issuer's country from a company profile, 2 = only the location of risk from a
-- fund's holdings file. The observation keeps the provider's spelling, so that a mapping in provider_value_map under
-- the dataset 'country' can resolve a name the built-in list does not know. Countries recorded before this column
-- came only from company profiles (FinanceDatabase, Eulerpool, Yahoo) and are therefore issuer countries.
ALTER TABLE equity_issue ADD COLUMN IF NOT EXISTS country_kind TINYINT NULL AFTER country_source;
ALTER TABLE equity_issue_observation ADD COLUMN IF NOT EXISTS country_kind TINYINT NULL AFTER country_code;
ALTER TABLE equity_issue_observation ADD COLUMN IF NOT EXISTS country_key VARCHAR(60) NULL AFTER country_kind;
UPDATE equity_issue SET country_kind = 1 WHERE country_code IS NOT NULL AND country_kind IS NULL;
UPDATE equity_issue_observation SET country_kind = 1 WHERE country_code IS NOT NULL AND country_kind IS NULL;

-- Sovereign sector, sleeve-keyed weights, gross weight and per-row assignment.
UPDATE provider_value_map SET target = 'SOVEREIGN'
  WHERE source = 7 AND dataset = 'sectors' AND provider_key = 'Government' AND target = 'NON_EQUITY';

INSERT IGNORE INTO provider_value_map (source, dataset, provider_key, target, taxonomy) VALUES
  (8, 'sector', 'SOVEREIGN', 'SOVEREIGN', 0);

DELIMITER //
CREATE OR REPLACE PROCEDURE MigrateSectorWeightSleeve()
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM INFORMATION_SCHEMA.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'security_sector_weight'
      AND INDEX_NAME = 'PRIMARY'
      AND COLUMN_NAME = 'sleeve'
  ) THEN
    ALTER TABLE security_sector_weight ADD COLUMN IF NOT EXISTS sleeve TINYINT NOT NULL DEFAULT 0 AFTER id_securitycurrency;
    ALTER TABLE security_sector_weight DROP FOREIGN KEY IF EXISTS FK_SecSectorWeight_Profile;
    ALTER TABLE security_sector_weight DROP PRIMARY KEY, ADD PRIMARY KEY (id_securitycurrency, sleeve, sector);
    ALTER TABLE security_sector_weight ADD CONSTRAINT FK_SecSectorWeight_Profile
      FOREIGN KEY (id_securitycurrency) REFERENCES security_sector_profile (id_securitycurrency) ON DELETE CASCADE;

    -- Refresh automatic bond and mixed-fund profiles (including proxies) once after the schema upgrade.
    UPDATE security_sector_config c
    JOIN security s ON s.id_securitycurrency = c.id_securitycurrency
    JOIN assetclass a ON a.id_asset_class = s.id_asset_class
    JOIN security_sector_profile p ON p.id_securitycurrency = c.id_securitycurrency
    LEFT JOIN security ps ON ps.id_securitycurrency = p.id_composition_securitycurrency
    LEFT JOIN assetclass pa ON pa.id_asset_class = ps.id_asset_class
    SET c.refresh_requested_time = COALESCE(c.refresh_requested_time, UTC_TIMESTAMP())
    WHERE c.needs_confirmation = 0
      AND p.source NOT IN (0, 8)
      AND (a.category_type IN (1, 5, 6) OR pa.category_type IN (1, 5, 6));
  END IF;
END //
DELIMITER ;
CALL MigrateSectorWeightSleeve();
DROP PROCEDURE IF EXISTS MigrateSectorWeightSleeve;

ALTER TABLE security_sector_weight ADD COLUMN IF NOT EXISTS gross_weight DOUBLE NOT NULL DEFAULT 0 AFTER weight;
ALTER TABLE security_sector_weight ADD COLUMN IF NOT EXISTS sector_assignment TINYINT NOT NULL DEFAULT 0 AFTER gross_weight;

-- Initialise gross weight and assignment for existing rows where source rows are unavailable.
UPDATE security_sector_weight w
JOIN security_sector_profile p ON p.id_securitycurrency = w.id_securitycurrency
SET w.gross_weight = ABS(w.weight),
    w.sector_assignment = p.sector_assignment
WHERE w.sector_assignment = 0;

-- Rebuild identifiable equity sleeves from stored holdings, preserving any ambiguous remainder in HELD.
DELIMITER //
CREATE OR REPLACE PROCEDURE MigrateSectorEquitySleeves()
BEGIN
  DROP TEMPORARY TABLE IF EXISTS tmp_migrate_holdings_profiles;
  CREATE TEMPORARY TABLE tmp_migrate_holdings_profiles (
    id_securitycurrency INT NOT NULL PRIMARY KEY
  ) ENGINE=Memory;

  INSERT INTO tmp_migrate_holdings_profiles (id_securitycurrency)
  SELECT p.id_securitycurrency
  FROM security_sector_profile p
  WHERE p.composition_kind = 1
    AND EXISTS (SELECT 1 FROM fund_holding h WHERE h.id_securitycurrency = p.id_securitycurrency)
    AND NOT EXISTS (
      SELECT 1 FROM security_sector_weight w
      WHERE w.id_securitycurrency = p.id_securitycurrency AND w.sleeve = 1
    );

  IF EXISTS (SELECT 1 FROM tmp_migrate_holdings_profiles) THEN
    INSERT INTO security_sector_weight (id_securitycurrency, sleeve, sector, weight, gross_weight, sector_assignment)
    SELECT h.id_securitycurrency, 1, COALESCE(i.sector, h.file_sector, 99),
           SUM(h.weight), SUM(h.gross_weight), p.sector_assignment
    FROM tmp_migrate_holdings_profiles t
    JOIN security_sector_profile p ON p.id_securitycurrency = t.id_securitycurrency
    JOIN fund_holding h ON h.id_securitycurrency = t.id_securitycurrency
    JOIN equity_issue i ON i.id_equity_issue = h.id_equity_issue
    GROUP BY h.id_securitycurrency, COALESCE(i.sector, h.file_sector, 99), p.sector_assignment
    HAVING SUM(h.weight) != 0 OR SUM(h.gross_weight) > 0;

    DELETE w FROM security_sector_weight w
    JOIN tmp_migrate_holdings_profiles t ON t.id_securitycurrency = w.id_securitycurrency
    WHERE w.sleeve = 0 AND w.sector BETWEEN 1 AND 11;

    -- Ensure a zero-net offsetting unidentified remainder also has a HELD/UNCLASSIFIED row to preserve its gross weight.
    INSERT IGNORE INTO security_sector_weight (id_securitycurrency, sleeve, sector, weight, gross_weight, sector_assignment)
    SELECT p.id_securitycurrency, 0, 99, 0, p.unidentified_gross_weight, p.sector_assignment
    FROM tmp_migrate_holdings_profiles t
    JOIN security_sector_profile p ON p.id_securitycurrency = t.id_securitycurrency
    WHERE COALESCE(p.unidentified_gross_weight, 0) > 0;

    UPDATE security_sector_weight w
    JOIN tmp_migrate_holdings_profiles t ON t.id_securitycurrency = w.id_securitycurrency
    JOIN security_sector_profile p ON p.id_securitycurrency = w.id_securitycurrency
    LEFT JOIN security_sector_weight eq ON eq.id_securitycurrency = w.id_securitycurrency
      AND eq.sleeve = 1 AND eq.sector = 99
    SET w.weight = CASE WHEN ABS(w.weight - COALESCE(eq.weight, 0)) < 1e-12 THEN 0 ELSE w.weight - COALESCE(eq.weight, 0) END,
        w.gross_weight = GREATEST(ABS(w.weight), COALESCE(p.unidentified_gross_weight, 0))
    WHERE w.sleeve = 0 AND w.sector = 99;

    DELETE w FROM security_sector_weight w
    JOIN tmp_migrate_holdings_profiles t ON t.id_securitycurrency = w.id_securitycurrency
    WHERE w.sleeve = 0 AND w.sector = 99 AND w.weight = 0 AND w.gross_weight = 0;

    UPDATE security_sector_profile p
    JOIN tmp_migrate_holdings_profiles t ON t.id_securitycurrency = p.id_securitycurrency
    SET p.unidentified_gross_weight = 0;
  END IF;

  DROP TEMPORARY TABLE IF EXISTS tmp_migrate_holdings_profiles;
END //
DELIMITER ;
CALL MigrateSectorEquitySleeves();
DROP PROCEDURE IF EXISTS MigrateSectorEquitySleeves;

-- iShares en_CH holdings for 291773 and 251726, 2026-12-10. A state guarantee or state ownership alone
-- does not identify a sovereign issuer. Leave ambiguous sectors available for mapping by the administrator.
-- The UCITS Treasury Bond funds (IE00BSKRJZ44, IE00B14X4S71) name the same sector in the singular, 'Treasury'.
INSERT IGNORE INTO provider_value_map (source, dataset, provider_key, target, taxonomy) VALUES
  (4, 'assetClass', 'Fixed Income', 'BOND', NULL),
  (4, 'bondSector', 'Treasuries', 'SOVEREIGN', 0),
  (4, 'bondSector', 'Treasury', 'SOVEREIGN', 0),
  (4, 'bondSector', 'Sovereign', 'SOVEREIGN', 0),
  (4, 'bondSector', 'Banking', 'FINANCIALS', 0),
  (4, 'bondSector', 'Brokerage/Asset Managers/Exchanges', 'FINANCIALS', 0),
  (4, 'bondSector', 'Finance Companies', 'FINANCIALS', 0),
  (4, 'bondSector', 'Financial Other', 'FINANCIALS', 0),
  (4, 'bondSector', 'Insurance', 'FINANCIALS', 0),
  (4, 'bondSector', 'Communications', 'COMMUNICATION', 0),
  (4, 'bondSector', 'Consumer Cyclical', 'CONSUMER_CYCLICAL', 0),
  (4, 'bondSector', 'Consumer Non-Cyclical', 'CONSUMER_DEFENSIVE', 0),
  (4, 'bondSector', 'Healthcare', 'HEALTH_CARE', 0),
  (4, 'bondSector', 'Technology', 'TECHNOLOGY', 0),
  (4, 'bondSector', 'Capital Goods', 'INDUSTRIALS', 0),
  (4, 'bondSector', 'Industrial Other', 'INDUSTRIALS', 0),
  (4, 'bondSector', 'Transportation', 'INDUSTRIALS', 0),
  (4, 'bondSector', 'Basic Industry', 'MATERIALS', 0),
  (4, 'bondSector', 'Energy', 'ENERGY', 0),
  (4, 'bondSector', 'Electric', 'UTILITIES', 0),
  (4, 'bondSector', 'Natural Gas', 'UTILITIES', 0),
  (4, 'bondSector', 'Utility Other', 'UTILITIES', 0),
  (4, 'bondSector', 'Reits', 'REAL_ESTATE', 0),
  (4, 'bondSector', 'Real Estate', 'REAL_ESTATE', 0),
  (8, 'assetClass', 'BOND', 'BOND', NULL),
  (8, 'assetClass', 'CONVERTIBLE_BOND', 'CONVERTIBLE_BOND', NULL);

-- Files use the GT sector names for both equities and debt. Keep their mappings independent after seeding.
INSERT IGNORE INTO provider_value_map (source, dataset, provider_key, target, taxonomy)
SELECT 8, 'bondSector', provider_key, target, taxonomy
FROM provider_value_map WHERE source = 8 AND dataset = 'sector' AND target <> 'NON_EQUITY';

-- SectorSource 13 is L&G. The fund's asset class applies to all positions of its basket.
INSERT IGNORE INTO provider_value_map (source, dataset, provider_key, target, taxonomy) VALUES
  (13, 'assetClass', 'Equity', 'EQUITY', NULL),
  (13, 'assetClass', 'Other', 'NON_EQUITY', NULL);

-- Xtrackers holdings files name the sector of an equity position, mostly in GICS terms; funds on an ICB index use
-- Technology and Telecommunications. The value 'unknown' stays unmapped.
INSERT IGNORE INTO provider_value_map (source, dataset, provider_key, target, taxonomy) VALUES
  (5, 'sector', 'Communication Services', 'COMMUNICATION', 1),
  (5, 'sector', 'Consumer Discretionary', 'CONSUMER_CYCLICAL', 1),
  (5, 'sector', 'Consumer Staples', 'CONSUMER_DEFENSIVE', 1),
  (5, 'sector', 'Energy', 'ENERGY', 1),
  (5, 'sector', 'Financials', 'FINANCIALS', 1),
  (5, 'sector', 'Health Care', 'HEALTH_CARE', 1),
  (5, 'sector', 'Industrials', 'INDUSTRIALS', 1),
  (5, 'sector', 'Information Technology', 'TECHNOLOGY', 1),
  (5, 'sector', 'Materials', 'MATERIALS', 1),
  (5, 'sector', 'Real Estate', 'REAL_ESTATE', 1),
  (5, 'sector', 'Utilities', 'UTILITIES', 1),
  (5, 'sector', 'Technology', 'TECHNOLOGY', 3),
  (5, 'sector', 'Telecommunications', 'COMMUNICATION', 3);

-- The European SPDR holdings files name the sector in GICS terms, a fund on a Russell index in ICB terms. The value
-- 'Unassigned' is dropped by the connector.
INSERT IGNORE INTO provider_value_map (source, dataset, provider_key, target, taxonomy) VALUES
  (6, 'sector', 'Basic Materials', 'MATERIALS', 3),
  (6, 'sector', 'Technology', 'TECHNOLOGY', 3),
  (6, 'sector', 'Telecommunications', 'COMMUNICATION', 3);

-- An issuer may be shared by a direct bond and multiple sleeves of several public funds.
CREATE TABLE IF NOT EXISTS bond_issuer (
  id_bond_issuer INT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  issuer_key VARCHAR(80) COLLATE utf8mb4_bin NOT NULL,
  name VARCHAR(100) NULL,
  company_key VARCHAR(20) NULL,
  company_key_origin TINYINT NULL,
  manual_reason VARCHAR(255) NULL,
  sector TINYINT NULL,
  country_code CHAR(2) NULL,
  country_kind TINYINT NULL,
  updated_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY UK_BondIssuer_Key (issuer_key),
  KEY IDX_BondIssuer_Company (company_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fund_bond_holding (
  id_securitycurrency INT NOT NULL,
  id_bond_issuer INT NOT NULL,
  sleeve TINYINT NOT NULL,
  weight DOUBLE NOT NULL,
  gross_weight DOUBLE NOT NULL,
  PRIMARY KEY (id_securitycurrency, id_bond_issuer, sleeve),
  CONSTRAINT FK_FundBondHolding_Security FOREIGN KEY (id_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE CASCADE,
  CONSTRAINT FK_FundBondHolding_Profile FOREIGN KEY (id_securitycurrency)
    REFERENCES security_sector_profile (id_securitycurrency) ON DELETE CASCADE,
  CONSTRAINT FK_FundBondHolding_Issuer FOREIGN KEY (id_bond_issuer)
    REFERENCES bond_issuer (id_bond_issuer) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- A free-text choice on a private bond stays on the security and never enters the shared issuer directory.
ALTER TABLE security_sector_config ADD COLUMN IF NOT EXISTS id_bond_issuer INT NULL;
ALTER TABLE security_sector_config ADD COLUMN IF NOT EXISTS private_bond_issuer_name VARCHAR(100) NULL;
ALTER TABLE security_sector_config DROP FOREIGN KEY IF EXISTS FK_SecSectorConfig_BondIssuer;
ALTER TABLE security_sector_config ADD CONSTRAINT FK_SecSectorConfig_BondIssuer
  FOREIGN KEY (id_bond_issuer) REFERENCES bond_issuer (id_bond_issuer) ON DELETE SET NULL;

-- Keep local overrides. Private securitisations need an explicit classification by the administrator.
INSERT IGNORE INTO provider_value_map (source, dataset, provider_key, target, taxonomy) VALUES
  (4, 'country', 'Turkey', 'TR', NULL),
  (4, 'country', 'Hong Kong', 'HK', NULL),
  (4, 'country', 'Korea (South)', 'KR', NULL),
  (4, 'country', 'Macau', 'MO', NULL),
  (4, 'country', 'Czech Republic', 'CZ', NULL),
  (4, 'country', 'Trinidad and Tobago', 'TT', NULL),
  (4, 'country', 'Virgin Islands (British)', 'VG', NULL),
  (4, 'country', 'Democratic Rep of Congo', 'CD', NULL),
  (4, 'country', 'Russian Federation', 'RU', NULL),
  (4, 'bondSector', 'Owned No Guarantee', 'GOVERNMENT_RELATED', 0),
  (4, 'bondSector', 'Government Guaranteed', 'GOVERNMENT_RELATED', 0),
  (4, 'bondSector', 'Government Sponsored', 'GOVERNMENT_RELATED', 0),
  (4, 'bondSector', 'Agency', 'GOVERNMENT_RELATED', 0),
  (4, 'bondSector', 'Agency Fixed Rate', 'GOVERNMENT_RELATED', 0),
  (4, 'bondSector', 'Local Government', 'GOVERNMENT_RELATED', 0),
  (4, 'bondSector', 'Local Government Guarantee', 'GOVERNMENT_RELATED', 0),
  (4, 'bondSector', 'Local Government No Guarantee', 'GOVERNMENT_RELATED', 0),
  (4, 'bondSector', 'Local Authority', 'GOVERNMENT_RELATED', 0),
  (4, 'bondSector', 'Supranational', 'GOVERNMENT_RELATED', 0),
  (4, 'bondSector', 'Public Sector Collateralized', 'GOVERNMENT_RELATED', 0),
  (4, 'bondSector', 'Corporates', 'CORPORATE_UNSPECIFIED', 0),
  (4, 'bondSector', 'Industrial', 'CORPORATE_UNSPECIFIED', 0),
  (4, 'bondSector', 'Financial Institutions', 'FINANCIALS', 0),
  (4, 'bondSector', 'Utility', 'UTILITIES', 0),
  (8, 'bondSector', 'GOVERNMENT_RELATED', 'GOVERNMENT_RELATED', 0),
  (8, 'bondSector', 'CORPORATE_UNSPECIFIED', 'CORPORATE_UNSPECIFIED', 0);

-- Earlier attempts did not record missing bond countries or currency weights. Request a fresh composition for each
-- affected fund.
ALTER TABLE fund_bond_holding ADD COLUMN IF NOT EXISTS local_weight DOUBLE NULL;
ALTER TABLE fund_bond_holding ADD COLUMN IF NOT EXISTS known_weight DOUBLE NULL;

UPDATE security_sector_config c SET c.refresh_requested_time = UTC_TIMESTAMP()
WHERE c.refresh_requested_time IS NULL
  AND EXISTS (SELECT 1 FROM fund_bond_holding h WHERE h.id_securitycurrency = c.id_securitycurrency);

-- Market classes by issuer country, shared by the installation.
CREATE TABLE IF NOT EXISTS country_market_class (
  country_code CHAR(2) NOT NULL,
  market_class TINYINT NOT NULL,
  last_modified_by INT NULL,
  last_modified_time DATETIME NOT NULL,
  PRIMARY KEY (country_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- MSCI Annual Market Classification Review, June 2026. Includes WAEMU and standalone markets in Frontier.
-- Keep administrator overrides on replay.
INSERT IGNORE INTO country_market_class (country_code, market_class, last_modified_by, last_modified_time) VALUES
  -- DEVELOPED
  ('AT', 1, NULL, UTC_TIMESTAMP()), ('AU', 1, NULL, UTC_TIMESTAMP()),
  ('BE', 1, NULL, UTC_TIMESTAMP()), ('CA', 1, NULL, UTC_TIMESTAMP()),
  ('CH', 1, NULL, UTC_TIMESTAMP()), ('DE', 1, NULL, UTC_TIMESTAMP()),
  ('DK', 1, NULL, UTC_TIMESTAMP()), ('ES', 1, NULL, UTC_TIMESTAMP()),
  ('FI', 1, NULL, UTC_TIMESTAMP()), ('FR', 1, NULL, UTC_TIMESTAMP()),
  ('GB', 1, NULL, UTC_TIMESTAMP()), ('HK', 1, NULL, UTC_TIMESTAMP()),
  ('IE', 1, NULL, UTC_TIMESTAMP()), ('IL', 1, NULL, UTC_TIMESTAMP()),
  ('IT', 1, NULL, UTC_TIMESTAMP()), ('JP', 1, NULL, UTC_TIMESTAMP()),
  ('NL', 1, NULL, UTC_TIMESTAMP()), ('NO', 1, NULL, UTC_TIMESTAMP()),
  ('NZ', 1, NULL, UTC_TIMESTAMP()), ('PT', 1, NULL, UTC_TIMESTAMP()),
  ('SE', 1, NULL, UTC_TIMESTAMP()), ('SG', 1, NULL, UTC_TIMESTAMP()),
  ('US', 1, NULL, UTC_TIMESTAMP()),
  -- EMERGING
  ('AE', 2, NULL, UTC_TIMESTAMP()), ('BR', 2, NULL, UTC_TIMESTAMP()),
  ('CL', 2, NULL, UTC_TIMESTAMP()), ('CN', 2, NULL, UTC_TIMESTAMP()),
  ('CO', 2, NULL, UTC_TIMESTAMP()), ('CZ', 2, NULL, UTC_TIMESTAMP()),
  ('EG', 2, NULL, UTC_TIMESTAMP()), ('GR', 2, NULL, UTC_TIMESTAMP()),
  ('HU', 2, NULL, UTC_TIMESTAMP()), ('ID', 2, NULL, UTC_TIMESTAMP()),
  ('IN', 2, NULL, UTC_TIMESTAMP()), ('KR', 2, NULL, UTC_TIMESTAMP()),
  ('KW', 2, NULL, UTC_TIMESTAMP()), ('MX', 2, NULL, UTC_TIMESTAMP()),
  ('MY', 2, NULL, UTC_TIMESTAMP()), ('PE', 2, NULL, UTC_TIMESTAMP()),
  ('PH', 2, NULL, UTC_TIMESTAMP()), ('PL', 2, NULL, UTC_TIMESTAMP()),
  ('QA', 2, NULL, UTC_TIMESTAMP()), ('SA', 2, NULL, UTC_TIMESTAMP()),
  ('TH', 2, NULL, UTC_TIMESTAMP()), ('TR', 2, NULL, UTC_TIMESTAMP()),
  ('TW', 2, NULL, UTC_TIMESTAMP()), ('ZA', 2, NULL, UTC_TIMESTAMP()),
  -- FRONTIER
  ('AR', 3, NULL, UTC_TIMESTAMP()), ('BA', 3, NULL, UTC_TIMESTAMP()),
  ('BD', 3, NULL, UTC_TIMESTAMP()), ('BF', 3, NULL, UTC_TIMESTAMP()),
  ('BG', 3, NULL, UTC_TIMESTAMP()), ('BH', 3, NULL, UTC_TIMESTAMP()),
  ('BJ', 3, NULL, UTC_TIMESTAMP()), ('BW', 3, NULL, UTC_TIMESTAMP()),
  ('CI', 3, NULL, UTC_TIMESTAMP()), ('EE', 3, NULL, UTC_TIMESTAMP()),
  ('GW', 3, NULL, UTC_TIMESTAMP()), ('HR', 3, NULL, UTC_TIMESTAMP()),
  ('IS', 3, NULL, UTC_TIMESTAMP()), ('JM', 3, NULL, UTC_TIMESTAMP()),
  ('JO', 3, NULL, UTC_TIMESTAMP()), ('KE', 3, NULL, UTC_TIMESTAMP()),
  ('KZ', 3, NULL, UTC_TIMESTAMP()), ('LB', 3, NULL, UTC_TIMESTAMP()),
  ('LK', 3, NULL, UTC_TIMESTAMP()), ('LT', 3, NULL, UTC_TIMESTAMP()),
  ('LV', 3, NULL, UTC_TIMESTAMP()), ('MA', 3, NULL, UTC_TIMESTAMP()),
  ('ML', 3, NULL, UTC_TIMESTAMP()), ('MT', 3, NULL, UTC_TIMESTAMP()),
  ('MU', 3, NULL, UTC_TIMESTAMP()), ('NE', 3, NULL, UTC_TIMESTAMP()),
  ('NG', 3, NULL, UTC_TIMESTAMP()), ('OM', 3, NULL, UTC_TIMESTAMP()),
  ('PA', 3, NULL, UTC_TIMESTAMP()), ('PK', 3, NULL, UTC_TIMESTAMP()),
  ('PS', 3, NULL, UTC_TIMESTAMP()), ('RO', 3, NULL, UTC_TIMESTAMP()),
  ('RS', 3, NULL, UTC_TIMESTAMP()), ('RU', 3, NULL, UTC_TIMESTAMP()),
  ('SI', 3, NULL, UTC_TIMESTAMP()), ('SN', 3, NULL, UTC_TIMESTAMP()),
  ('TG', 3, NULL, UTC_TIMESTAMP()), ('TN', 3, NULL, UTC_TIMESTAMP()),
  ('TT', 3, NULL, UTC_TIMESTAMP()), ('UA', 3, NULL, UTC_TIMESTAMP()),
  ('VN', 3, NULL, UTC_TIMESTAMP()), ('ZW', 3, NULL, UTC_TIMESTAMP());

-- Instrument defects: one row per instrument and field whose repair needs a user. A migration that removes a
-- connector records the affected instruments here before it clears the field, so nobody loses track of them.
CREATE TABLE IF NOT EXISTS securitycurrency_defect (
  id_securitycurrency_defect INT NOT NULL AUTO_INCREMENT,
  id_securitycurrency INT NOT NULL,
  field VARCHAR(30) NOT NULL,
  old_value VARCHAR(254) NULL,
  old_url_extend VARCHAR(254) NULL,
  detected_time DATETIME NOT NULL,
  PRIMARY KEY (id_securitycurrency_defect),
  UNIQUE KEY uk_securitycurrency_defect (id_securitycurrency, field),
  CONSTRAINT fk_securitycurrency_defect_sc FOREIGN KEY (id_securitycurrency)
    REFERENCES securitycurrency (id_securitycurrency) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Record every active instrument that loses the onvista history feed before the field is cleared below.
INSERT IGNORE INTO securitycurrency_defect
  (id_securitycurrency, field, old_value, old_url_extend, detected_time)
SELECT sc.id_securitycurrency, 'id_connector_history', sc.id_connector_history, sc.url_history_extend,
  UTC_TIMESTAMP()
FROM securitycurrency sc LEFT JOIN security s ON s.id_securitycurrency = sc.id_securitycurrency
WHERE sc.id_connector_history = 'gt.datafeed.onvista'
  AND (sc.dtype = 'C' OR s.active_to_date >= UTC_DATE());

-- Retire the onvista history feed for both securities and currency pairs. Keep existing quotes and other feeds.
UPDATE securitycurrency
SET id_connector_history = NULL, url_history_extend = NULL, retry_history_load = 0
WHERE id_connector_history = 'gt.datafeed.onvista';

-- Identity stamp of the last message about a product link the issuer no longer knows; a new link is reported again.
ALTER TABLE security_sector_attempt ADD COLUMN IF NOT EXISTS link_notice_stamp CHAR(64) NULL;

-- Rule of a generic connector endpoint that derives the URL extension of a security in the security lookup.
ALTER TABLE generic_connector_endpoint
  ADD COLUMN IF NOT EXISTS url_extension_template VARCHAR(64) NULL AFTER ticker_uppercase;

UPDATE generic_connector_endpoint e JOIN generic_connector_def d ON d.id_generic_connector = e.id_generic_connector
  SET e.url_extension_template = '{isin}'
  WHERE d.short_id IN ('bxswiss', 'otcx') AND e.instrument_type = 'SECURITY' AND e.ticker_build_strategy = 1
    AND e.url_extension_template IS NULL;
UPDATE generic_connector_endpoint e JOIN generic_connector_def d ON d.id_generic_connector = e.id_generic_connector
  SET e.url_extension_template = '{ticker}.GTX'
  WHERE d.short_id = 'gettex' AND e.instrument_type = 'SECURITY' AND e.ticker_build_strategy = 1
    AND e.url_extension_template IS NULL;

-- The ECB rates of fxubc_gen exist for fiat pairs only; without a category it was also probed for cryptocurrencies.
UPDATE generic_connector_def SET supported_categories = 'CURRENCY_PAIR'
  WHERE short_id = 'fxubc_gen' AND supported_categories IS NULL;

-- Price at which a fund merger recorded as ISIN change settles the fractional units of the successor in cash.
ALTER TABLE security_action ADD COLUMN IF NOT EXISTS fraction_price DOUBLE NULL AFTER to_factor;

-- Daily allowance for Portfolio Performance analyses and dry runs. Each request is charged once, including failed
-- attempts. INSERT IGNORE preserves an administrator's override.
INSERT IGNORE INTO entity_limit
  (limit_type, entity_name, relation_entity_name, count_scope, owner_scope, limit_value,
   created_by, last_modified_by, last_modified_time, version)
SELECT 1, 'PpImportRequest', NULL, NULL, NULL, 5, 0, 0, CURRENT_TIMESTAMP, 0;

-- DivvyDiary rejected anonymous dividend requests with HTTP 403; they now send the configured API key. Active
-- securities that exhausted their dividend retries this way are loaded again.
UPDATE security SET retry_dividend_load = 0
  WHERE id_connector_dividend = 'gt.datafeed.divvydiary' AND active_to_date >= CURRENT_DATE AND retry_dividend_load > 0;

-- Swiss fund NAVs. Keep the definition inactive until an administrator enables it.
ALTER TABLE securitycurrency ADD COLUMN IF NOT EXISTS s_quote_time DATETIME NULL AFTER s_timestamp;

DELIMITER //
CREATE OR REPLACE PROCEDURE SeedCashChFund()
BEGIN
  DECLARE connector_id INT;
  DECLARE nls_id INT;

  IF EXISTS (SELECT 1 FROM generic_connector_def WHERE short_id = 'cashch'
             AND NOT (domain_url <=> 'https://www.cash.ch')) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Connector cashch already exists for a different domain';
  END IF;

  SELECT MAX(id_generic_connector), MAX(description_nls) INTO connector_id, nls_id
    FROM generic_connector_def WHERE short_id = 'cashch';
  IF connector_id IS NULL THEN
    INSERT INTO generic_connector_def (short_id, readable_name, domain_url, needs_api_key, rate_limit_type,
      intraday_delay_seconds, regex_url_pattern, supports_security, supports_currency, need_history_gap_filler,
      gbx_divider_enabled, activated, supported_categories)
    VALUES ('cashch', 'cash.ch', 'https://www.cash.ch', 0, 0, 900, '^[1-9][0-9]{0,8}-393-1$', 1, 0, 0, 0, 0, 'MUTUAL_FUND');
    SET connector_id = LAST_INSERT_ID();
  END IF;
  IF nls_id IS NULL THEN
    INSERT INTO multilinguestring () VALUES ();
    SET nls_id = LAST_INSERT_ID();
    UPDATE generic_connector_def SET description_nls = nls_id WHERE id_generic_connector = connector_id;
  END IF;
  INSERT INTO multilinguestrings (id_string, language, text) VALUES
    (nls_id, 'de', 'Nur für Schweizer Fonds mit täglichem Nettoinventarwert (NAV) am Fondsmarkt SWF in CHF.<br>
<b>Die Kurshistorie reicht nur etwa 10 Jahre zurück.</b> Bei älteren Fonds können die ersten Jahre fehlen.<br>
[historical]
Prüfen Sie in der Wertpapiersuche das älteste Kursdatum. Übernehmen Sie den geprüften Schlüssel oder geben Sie ihn als Valor-Markt-Währung ein, z. B. <b>2340656-393-1</b>. Verwenden Sie keine Börsennotierung (SWX).
[intra]
Verwenden Sie denselben Schlüssel. Angezeigt wird der letzte veröffentlichte NAV. Er kann vom Vortag oder einem früheren Bewertungstag stammen. Vortageskurs und Tagesänderung bleiben leer.'),
    (nls_id, 'en', 'For Swiss funds with a daily net asset value (NAV) quoted in CHF on the SWF fund market only.<br>
<b>Price history covers only about 10 years.</b> The earliest years of older funds may be missing.<br>
[historical]
Check the oldest price date in the security lookup. Use the verified key or enter it as Swiss security number-market-currency, e.g. <b>2340656-393-1</b>. Do not use a stock exchange listing (SWX).
[intra]
Use the same key. The latest published NAV may be from the previous day or an earlier valuation date. Previous close and daily change are left blank.')
  ON DUPLICATE KEY UPDATE id_string = id_string;

  INSERT INTO generic_connector_endpoint (id_generic_connector, feed_support, instrument_type, url_template,
    http_method, response_format, number_format, date_format_type, date_format_pattern, json_data_structure,
    json_data_path, ticker_build_strategy, ticker_uppercase, url_extension_template, pagination_enabled, max_data_points)
  VALUES
    (connector_id, 'FS_HISTORY', 'SECURITY',
     '/_/api/graphql/prod?query=query%20GetChartTimeserieWithCredentials(%24id%3AString!%24frequency%3AString%24from%3AString%24to%3AString%24max%3AString)%7Bintegration%7Bid%20solid%7Bid%20chart(listingKey%3A%24id%20frequency%3A%24frequency%20from%3A%24from%20to%3A%24to%20max%3A%24max)%7Btimeserie%7Bid%20listingKey%20name%20isin%20companyName%20digits%20bcOpen%20bcClose%20scGrouped%20timeZone%20prices%7Bid%20close%20open%20volume%20high%20low%20date%7D%7D%7D%7D%7D%7D&variables=%7B%22id%22%3A%22{ticker}%22%2C%22frequency%22%3A%221d%22%2C%22from%22%3A%22{fromDate}%22%2C%22to%22%3A%22{toDate}%22%2C%22max%22%3A%2230000%22%7D',
     'GET', 1, 4, 3, 'yyyy-MM-dd[''T''HH:mm:ssX]', 1, 'data.integration.solid.chart.timeserie.prices',
     1, 0, '{valorCH}-393-1', 0, NULL),
    (connector_id, 'FS_INTRA', 'SECURITY',
     '/_/api/graphql/prod?query=query%20GetQuotesTableDataWithCredentials(%24listingKeys%3AString!)%7BquoteList(listingKeys%3A%24listingKeys)%7BquoteList%7Bcount%20edges%7Bnode%7B...on%20Instrument%7BinstrumentKey%20isin%20mName%20mCur%20market%20lval%20lvalDatetime%20currentPrice%20dayBefore%20dayBeforeDate%20iNetVperprV%20iNetVperprVPr%20high%20low%7D%7D%7D%7D%7D%7D&variables=%7B%22listingKeys%22%3A%22{ticker}%22%7D',
     'GET', 1, 4, 5, NULL, 3, 'data.quoteList.quoteList.edges.0.node', 1, 0, '{valorCH}-393-1', 0, NULL)
  ON DUPLICATE KEY UPDATE id_endpoint = id_endpoint;

  INSERT INTO generic_connector_field_mapping (id_endpoint, target_field, source_expression, is_required)
  SELECT e.id_endpoint, f.target_field, f.source_expression, 1
    FROM generic_connector_endpoint e
    JOIN (SELECT 'FS_HISTORY' AS feed_support, 'date' AS target_field, 'date' AS source_expression
          UNION ALL SELECT 'FS_HISTORY', 'close', 'close'
          UNION ALL SELECT 'FS_INTRA', 'last', 'lval'
          UNION ALL SELECT 'FS_INTRA', 'timestamp', 'lvalDatetime') f ON f.feed_support = e.feed_support
    WHERE e.id_generic_connector = connector_id AND e.instrument_type = 'SECURITY'
      AND NOT EXISTS (SELECT 1 FROM generic_connector_field_mapping m
                      WHERE m.id_endpoint = e.id_endpoint AND m.target_field = f.target_field);
END //
DELIMITER ;
CALL SeedCashChFund();
DROP PROCEDURE IF EXISTS SeedCashChFund;

-- SECTION-BEGIN merger_security_action
-- Merger as a security action: the cash paid per old unit and the German tax treatment of a merger with a successor.
ALTER TABLE security_action ADD COLUMN IF NOT EXISTS cash_amount DOUBLE NULL AFTER fraction_price;
ALTER TABLE security_action ADD COLUMN IF NOT EXISTS merger_tax_treatment_de TINYINT(4) NULL AFTER cash_amount;
-- SECTION-END merger_security_action

-- SECTION-BEGIN security_action_app_move
-- Transactions an ISIN change moved to its successor, one row per application and transaction, so that a chain of ISIN
-- changes is reversed step by step. The transactions of applications made before are recognized by their tag: neither
-- the system pair nor a pair the user entered, whose sale lies on the old security.
CREATE TABLE IF NOT EXISTS security_action_app_move (
  id_security_action_app INT NOT NULL,
  id_transaction INT NOT NULL,
  PRIMARY KEY (id_security_action_app, id_transaction),
  KEY fk_saam_transaction (id_transaction),
  CONSTRAINT fk_saam_application FOREIGN KEY (id_security_action_app)
    REFERENCES security_action_application (id_security_action_app) ON DELETE CASCADE,
  CONSTRAINT fk_saam_transaction FOREIGN KEY (id_transaction)
    REFERENCES transaction (id_transaction) ON DELETE CASCADE
);
INSERT IGNORE INTO security_action_app_move (id_security_action_app, id_transaction)
SELECT a.id_security_action_app, t.id_transaction FROM transaction t
JOIN security_action_application a ON a.id_security_action_app = t.id_security_action_app AND a.is_reversed = 0
JOIN security_action sa ON sa.id_security_action = a.id_security_action AND sa.action_type = 0
LEFT JOIN transaction c ON c.id_transaction = t.con_id_transaction
  AND c.id_security_action_app = t.id_security_action_app AND c.id_securitycurrency = sa.id_security_old
WHERE NOT (t.note <=> 'System-Created') AND t.simulation_opening = 0
  AND t.id_securitycurrency <> sa.id_security_old AND c.id_transaction IS NULL;
-- SECTION-END security_action_app_move

-- SECTION-BEGIN gtnet_dataset_exchange
-- Datasets an instance announces per exchange kind, comma-separated entries name:version. For the own entry the
-- application writes the column at startup, for a peer it holds what the peer published.
ALTER TABLE g_net_entity ADD COLUMN IF NOT EXISTS datasets VARCHAR(500) NULL AFTER max_limit;
-- SECTION-END gtnet_dataset_exchange

-- SECTION-BEGIN security_action_hint
-- Cases of missing security actions, one per instrument. Found by redirected dividend and split loads and by GTNet peers.
CREATE TABLE IF NOT EXISTS security_action_hint (
  id_security_action_hint INT NOT NULL AUTO_INCREMENT,
  id_securitycurrency INT NOT NULL,
  isin_old CHAR(12) NOT NULL,
  isin_target CHAR(12) NULL,
  sources TINYINT NOT NULL,
  first_seen DATETIME NOT NULL,
  last_seen DATETIME NOT NULL,
  request_started_at DATETIME(6) NULL,
  occurrences INT NOT NULL,
  state TINYINT NOT NULL,
  revision INT NOT NULL,
  result_json MEDIUMTEXT NULL,
  reason_code TINYINT NULL,
  decided_at DATETIME NULL,
  PRIMARY KEY (id_security_action_hint),
  UNIQUE KEY uk_security_action_hint_security (id_securitycurrency),
  KEY idx_security_action_hint_state (state, last_seen),
  CONSTRAINT fk_security_action_hint_security FOREIGN KEY (id_securitycurrency)
    REFERENCES security (id_securitycurrency) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- Splits of DivvyDiary: a redirect to a new ISIN exhausted the retries. Load them again so that it opens a case.
UPDATE security SET retry_split_load = 0
  WHERE id_connector_split = 'gt.datafeed.divvydiary' AND active_to_date >= CURRENT_DATE AND retry_split_load > 0;
-- Daily web searches of one user for the research of missing security actions, paid with the key of the installation.
INSERT IGNORE INTO entity_limit
  (limit_type, entity_name, relation_entity_name, count_scope, owner_scope, limit_value,
   created_by, last_modified_by, last_modified_time, version)
SELECT 1, 'SecurityActionSearch', NULL, NULL, NULL, 60, 0, 0, CURRENT_TIMESTAMP, 0;
-- SECTION-END security_action_hint

-- Two-level commodity breakdown weights (group and individual commodity or group remainder) per commodity security.
CREATE TABLE IF NOT EXISTS security_commodity_weight (
  id_securitycurrency INT NOT NULL,
  commodity_group TINYINT NOT NULL,
  commodity_type TINYINT NOT NULL,
  weight DOUBLE NOT NULL,
  gross_weight DOUBLE NOT NULL,
  PRIMARY KEY (id_securitycurrency, commodity_group, commodity_type),
  CONSTRAINT FK_SecCommodityWeight_Profile FOREIGN KEY (id_securitycurrency)
    REFERENCES security_sector_profile (id_securitycurrency) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Re-queue existing DERIVED commodity profiles without commodity weights for refresh with the commodity connectors.
UPDATE security_sector_config c
JOIN security s ON s.id_securitycurrency = c.id_securitycurrency
JOIN assetclass a ON a.id_asset_class = s.id_asset_class
JOIN security_sector_profile p ON p.id_securitycurrency = c.id_securitycurrency
SET c.refresh_requested_time = UTC_TIMESTAMP()
WHERE a.category_type = 3 AND p.source = 1 AND c.refresh_requested_time IS NULL
  AND NOT EXISTS (SELECT 1 FROM security_commodity_weight w WHERE w.id_securitycurrency = c.id_securitycurrency);

-- Commodity provider mappings (normalised lowercase keys). Keep administrator overrides on replay.
-- SectorSource: 10 Invesco, 13 L&G, 14 SIX, 15 justETF, 16 extraETF.
INSERT IGNORE INTO provider_value_map (source, dataset, provider_key, target, taxonomy) VALUES
  (13, 'commodityGroup', 'energy', 'ENERGY', NULL),
  (13, 'commodityGroup', 'agriculture', 'AGRICULTURE', NULL),
  (13, 'commodityGroup', 'industrial metals', 'INDUSTRIAL_METALS', NULL),
  (13, 'commodityGroup', 'precious metals', 'PRECIOUS_METALS', NULL),
  (13, 'commodityGroup', 'livestock', 'LIVESTOCK', NULL),
  (13, 'commodityGroup', 'unclassified', 'UNCLASSIFIED', NULL),
  (13, 'commodityType', 'gold', 'GOLD', NULL),
  (13, 'commodityType', 'silver', 'SILVER', NULL),
  (13, 'commodityType', 'platinum', 'PLATINUM', NULL),
  (13, 'commodityType', 'palladium', 'PALLADIUM', NULL),
  (13, 'commodityType', 'brent crude', 'BRENT_CRUDE', NULL),
  (13, 'commodityType', 'wti crude oil', 'WTI_CRUDE', NULL),
  (13, 'commodityType', 'crude oil', 'CRUDE_OIL', NULL),
  (13, 'commodityType', 'natural gas', 'NATURAL_GAS', NULL),
  (13, 'commodityType', 'natural gas ng', 'NATURAL_GAS', NULL),
  (13, 'commodityType', 'natural gas ttf', 'NATURAL_GAS', NULL),
  (13, 'commodityType', 'gas oil', 'GAS_OIL', NULL),
  (13, 'commodityType', 'heating oil', 'HEATING_OIL', NULL),
  (13, 'commodityType', 'rbob gasoline', 'GASOLINE', NULL),
  (13, 'commodityType', 'uls diesel', 'HEATING_OIL', NULL),
  (13, 'commodityType', 'copper (comex)', 'COPPER', NULL),
  (13, 'commodityType', 'copper', 'COPPER', NULL),
  (13, 'commodityType', 'aluminum', 'ALUMINUM', NULL),
  (13, 'commodityType', 'aluminium', 'ALUMINUM', NULL),
  (13, 'commodityType', 'zinc', 'ZINC', NULL),
  (13, 'commodityType', 'nickel', 'NICKEL', NULL),
  (13, 'commodityType', 'lead', 'LEAD', NULL),
  (13, 'commodityType', 'tin', 'TIN', NULL),
  (13, 'commodityType', 'corn', 'CORN', NULL),
  (13, 'commodityType', 'wheat', 'WHEAT', NULL),
  (13, 'commodityType', 'kansas wheat', 'WHEAT', NULL),
  (13, 'commodityType', 'soybeans', 'SOYBEANS', NULL),
  (13, 'commodityType', 'soybean oil', 'SOYBEANS', NULL),
  (13, 'commodityType', 'soybean meal', 'SOYBEANS', NULL),
  (13, 'commodityType', 'sugar', 'SUGAR', NULL),
  (13, 'commodityType', 'coffee', 'COFFEE', NULL),
  (13, 'commodityType', 'cocoa', 'COCOA', NULL),
  (13, 'commodityType', 'cotton', 'COTTON', NULL),
  (13, 'commodityType', 'live cattle', 'CATTLE', NULL),
  (13, 'commodityType', 'lean hogs', 'LEAN_HOGS', NULL),
  (10, 'commodityType', 'ice brent crude oil future', 'BRENT_CRUDE', NULL),
  (10, 'commodityType', 'nymex light sweet crude oil future', 'WTI_CRUDE', NULL),
  (10, 'commodityType', 'comex gold 100 troy ounces future', 'GOLD', NULL),
  (10, 'commodityType', 'comex silver future', 'SILVER', NULL),
  (10, 'commodityType', 'nymex platinum future', 'PLATINUM', NULL),
  (10, 'commodityType', 'nymex henry hub natural gas futures', 'NATURAL_GAS', NULL),
  (10, 'commodityType', 'ice gas oil future', 'GAS_OIL', NULL),
  (10, 'commodityType', 'nymex ny harbor ulsd futures', 'HEATING_OIL', NULL),
  (10, 'commodityType', 'nymex reformulated gasoline blendstock for oxygen blending rbob futures', 'GASOLINE', NULL),
  (10, 'commodityType', 'lme primary aluminum future', 'ALUMINUM', NULL),
  (10, 'commodityType', 'lme copper future', 'COPPER', NULL),
  (10, 'commodityType', 'comex copper future', 'COPPER', NULL),
  (10, 'commodityType', 'lme nickel future', 'NICKEL', NULL),
  (10, 'commodityType', 'lme zinc future', 'ZINC', NULL),
  (10, 'commodityType', 'lme lead future', 'LEAD', NULL),
  (10, 'commodityType', 'cbot corn future', 'CORN', NULL),
  (10, 'commodityType', 'cbot wheat future', 'WHEAT', NULL),
  (10, 'commodityType', 'kcbt hard red winter wheat future', 'WHEAT', NULL),
  (10, 'commodityType', 'cbot soybean future', 'SOYBEANS', NULL),
  (10, 'commodityType', 'cbot soybean meal future', 'SOYBEANS', NULL),
  (10, 'commodityType', 'cbot soybean oil future', 'SOYBEANS', NULL),
  (10, 'commodityType', 'nybot csc number 11 world sugar future', 'SUGAR', NULL),
  (10, 'commodityType', 'nybot csc c coffee future', 'COFFEE', NULL),
  (10, 'commodityType', 'nybot csc cocoa future', 'COCOA', NULL),
  (10, 'commodityType', 'nybot ctn number 2 cotton future', 'COTTON', NULL),
  (10, 'commodityType', 'cme live cattle future', 'CATTLE', NULL),
  (10, 'commodityType', 'cme feeder cattle future', 'CATTLE', NULL),
  (10, 'commodityType', 'cme lean hogs future', 'LEAN_HOGS', NULL),
  (14, 'commodityType', 'physical gold', 'GOLD', NULL),
  (14, 'commodityType', 'physical silver', 'SILVER', NULL),
  (14, 'commodityType', 'physical platinum', 'PLATINUM', NULL),
  (14, 'commodityType', 'physical palladium', 'PALLADIUM', NULL),
  (14, 'commodityType', 'cmci wti usd total return index', 'WTI_CRUDE', NULL),
  (14, 'commodityType', 'cmci wti crude oil hedged chf total return', 'WTI_CRUDE', NULL),
  (14, 'commodityType', 'lbma gold price pm', 'GOLD', NULL),
  (14, 'commodityType', 'lbma silver price', 'SILVER', NULL),
  (15, 'commodityType', 'precious metals, gold', 'GOLD', NULL),
  (15, 'commodityType', 'precious metals, silver', 'SILVER', NULL),
  (15, 'commodityType', 'precious metals, platinum', 'PLATINUM', NULL),
  (15, 'commodityType', 'precious metals, palladium', 'PALLADIUM', NULL),
  (15, 'commodityGroup', 'commodities, energy', 'ENERGY', NULL),
  (15, 'commodityGroup', 'commodities, agriculture', 'AGRICULTURE', NULL),
  (15, 'commodityGroup', 'commodities, industrial metals', 'INDUSTRIAL_METALS', NULL),
  (15, 'commodityGroup', 'commodities, precious metals', 'PRECIOUS_METALS', NULL),
  (15, 'commodityGroup', 'commodities, livestock', 'LIVESTOCK', NULL),
  (16, 'commodityType', 'gold', 'GOLD', NULL),
  (16, 'commodityType', 'silber', 'SILVER', NULL),
  (16, 'commodityType', 'platin', 'PLATINUM', NULL),
  (16, 'commodityType', 'palladium', 'PALLADIUM', NULL),
  (16, 'commodityType', 'öl', 'CRUDE_OIL', NULL),
  (16, 'commodityType', 'rohöl', 'CRUDE_OIL', NULL),
  (16, 'commodityType', 'erdgas', 'NATURAL_GAS', NULL),
  (16, 'commodityType', 'kupfer', 'COPPER', NULL),
  (16, 'commodityType', 'aluminium', 'ALUMINUM', NULL),
  (16, 'commodityType', 'nickel', 'NICKEL', NULL),
  (16, 'commodityType', 'zink', 'ZINC', NULL),
  (16, 'commodityType', 'mais', 'CORN', NULL),
  (16, 'commodityType', 'weizen', 'WHEAT', NULL),
  (16, 'commodityType', 'sojabohnen', 'SOYBEANS', NULL),
  (16, 'commodityType', 'zucker', 'SUGAR', NULL),
  (16, 'commodityType', 'kaffee', 'COFFEE', NULL),
  (16, 'commodityType', 'kakao', 'COCOA', NULL),
  (16, 'commodityType', 'baumwolle', 'COTTON', NULL),
  (16, 'commodityGroup', 'edelmetalle', 'PRECIOUS_METALS', NULL),
  (16, 'commodityGroup', 'energie', 'ENERGY', NULL),
  (16, 'commodityGroup', 'industriemetalle', 'INDUSTRIAL_METALS', NULL),
  (16, 'commodityGroup', 'agrarrohstoffe', 'AGRICULTURE', NULL),
  (16, 'commodityGroup', 'landwirtschaft', 'AGRICULTURE', NULL),
  (16, 'commodityGroup', 'viehwirtschaft', 'LIVESTOCK', NULL);

-- SECTION-BEGIN gtnet_sector_data
-- Sector data of GTNet peers. SectorSource 17 is GTNET, the source of everything obtained from a peer. A name may be
-- passed on only if its source may be shared, so its source is kept; a name recorded before has none.
ALTER TABLE equity_issue ADD COLUMN IF NOT EXISTS name_source TINYINT NULL AFTER name;
-- Time of the last answer in substance: a failed attempt keeps the sector of the answer before. SectorOutcome 1 is
-- VALID, 3 is NOT_FOUND.
ALTER TABLE equity_issue_observation ADD COLUMN IF NOT EXISTS answer_time DATETIME NULL AFTER attempt_time;
UPDATE equity_issue_observation SET answer_time = attempt_time WHERE answer_time IS NULL AND outcome IN (1, 3);
-- Source of the sector at the peer, and the peer. The import of the GTNet tables deletes and recreates g_net.
ALTER TABLE equity_issue_observation ADD COLUMN IF NOT EXISTS origin_source TINYINT NULL;
ALTER TABLE equity_issue_observation ADD COLUMN IF NOT EXISTS id_g_net INT NULL;
ALTER TABLE equity_issue_observation DROP FOREIGN KEY IF EXISTS FK_EquityIssueObs_GNet;
ALTER TABLE equity_issue_observation ADD CONSTRAINT FK_EquityIssueObs_GNet FOREIGN KEY (id_g_net)
  REFERENCES g_net (id_g_net) ON DELETE SET NULL;
-- The same for the composition of a fund.
ALTER TABLE security_sector_profile ADD COLUMN IF NOT EXISTS origin_source TINYINT NULL;
ALTER TABLE security_sector_profile ADD COLUMN IF NOT EXISTS id_g_net INT NULL;
ALTER TABLE security_sector_profile DROP FOREIGN KEY IF EXISTS FK_SecSectorProfile_GNet;
ALTER TABLE security_sector_profile ADD CONSTRAINT FK_SecSectorProfile_GNet FOREIGN KEY (id_g_net)
  REFERENCES g_net (id_g_net) ON DELETE SET NULL;
-- A peer sends the names of the business sectors of GT. The sector of a newer version stays unmapped.
INSERT IGNORE INTO provider_value_map (source, dataset, provider_key, target, taxonomy) VALUES
  (17, 'sector', 'ENERGY', 'ENERGY', NULL),
  (17, 'sector', 'MATERIALS', 'MATERIALS', NULL),
  (17, 'sector', 'INDUSTRIALS', 'INDUSTRIALS', NULL),
  (17, 'sector', 'CONSUMER_CYCLICAL', 'CONSUMER_CYCLICAL', NULL),
  (17, 'sector', 'CONSUMER_DEFENSIVE', 'CONSUMER_DEFENSIVE', NULL),
  (17, 'sector', 'HEALTH_CARE', 'HEALTH_CARE', NULL),
  (17, 'sector', 'FINANCIALS', 'FINANCIALS', NULL),
  (17, 'sector', 'TECHNOLOGY', 'TECHNOLOGY', NULL),
  (17, 'sector', 'COMMUNICATION', 'COMMUNICATION', NULL),
  (17, 'sector', 'UTILITIES', 'UTILITIES', NULL),
  (17, 'sector', 'REAL_ESTATE', 'REAL_ESTATE', NULL);
-- SECTION-END gtnet_sector_data

-- SECTION-BEGIN source_parameters
-- The sources of the sector classification and of the fundamental data move from application.properties to the global
-- settings. The complete list of sector sources is longer than the 100 characters of the value so far.
ALTER TABLE globalparameters MODIFY COLUMN property_string VARCHAR(255) DEFAULT NULL;
INSERT IGNORE INTO globalparameters (property_name, property_string, changed_by_system) VALUES
  ('gt.sector.sources', 'derived,yahoo', 0),
  ('gt.sector.gtnet.share.sources', 'ishares,xtrackers,spdr,invesco,vaneck,amundi,landg,findb', 0),
  ('gt.fundamental.sources', 'sec,yahoo,finnhub,eulerpool', 0);
INSERT IGNORE INTO globalparameters (property_name, property_int, changed_by_system, input_rule) VALUES
  ('gt.sector.max.age.days', 120, 0, 'min:1,max:3650');
-- SECTION-END source_parameters

-- SECTION-BEGIN release_note
-- Release note shown on the login screen: issues #338, #339, #340 and #341 of V0.41.0. The leading DELETE keeps the
-- insert idempotent against the unique key (version, language).
DELETE FROM release_note WHERE version = '0.41.0';
INSERT INTO release_note (version, language, note) VALUES ('0.41.0', 'EN',
  'Look-through of funds: sectors, companies, countries and overlap for the client and each portfolio, built from the files of the fund issuers, data providers, an uploaded holdings file or a manual distribution; a company held directly and through funds counts once, and leverage and short positions are taken into account. Instrument defects: a new tab lists instruments with a removed or missing connector, a broken product link or an exhausted retry limit, together with the corrections other GTNet instances use, including the ISIN changes and spin-offs they recorded. The onvista history connector was removed; the affected instruments appear there. The security and currency pair lookup also offers generic connectors: a rule per endpoint derives the URL extension, and a security that no data provider lists can still be found through a connector that delivers prices.');
INSERT INTO release_note (version, language, note) VALUES ('0.41.0', 'DE',
  'Durchblick in Fonds: Sektoren, Unternehmen, Länder und Überschneidung für den Klienten und jedes Portfolio, gebildet aus den Dateien der Fondsanbieter, aus Datenanbietern, einer hochgeladenen Bestandesdatei oder einer manuellen Verteilung; ein direkt und über Fonds gehaltenes Unternehmen zählt einmal, Hebel und Short-Positionen werden berücksichtigt. Instrumentdefekte: Ein neuer Reiter listet Instrumente mit entferntem oder fehlendem Konnektor, defektem Produkt-Hyperlink oder erreichtem Wiederholungslimit, zusammen mit den Korrekturen, die andere GTNet-Instanzen verwenden, einschliesslich der von ihnen erfassten ISIN-Änderungen und Abspaltungen. Der historische Konnektor von onvista wurde entfernt; die betroffenen Instrumente erscheinen dort. Die Suche für Wertpapiere und Währungspaare bietet auch generische Konnektoren an: Eine Regel je Endpunkt leitet die URL-Erweiterung ab, und ein Wertpapier, das kein Datenanbieter führt, lässt sich über einen Konnektor finden, der Kurse liefert.');
-- SECTION-END release_note
