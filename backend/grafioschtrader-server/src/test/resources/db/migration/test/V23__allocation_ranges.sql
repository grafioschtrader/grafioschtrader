-- Optional allocation range of a strategy hierarchy node, parent-relative like percentage. NULL derives the limit from
-- the rebalancing configuration: class tolerance, security band, or 0 .. percentage for a node owned by an entry
-- strategy (AlgoAllocationRange).
ALTER TABLE algo_top_asset_security ADD COLUMN IF NOT EXISTS lower_percentage DOUBLE DEFAULT NULL;
ALTER TABLE algo_top_asset_security ADD COLUMN IF NOT EXISTS upper_percentage DOUBLE DEFAULT NULL;
