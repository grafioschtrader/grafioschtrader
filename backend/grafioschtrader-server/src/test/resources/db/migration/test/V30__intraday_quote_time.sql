-- Also migrate existing test databases whose schema snapshot has already been loaded.
ALTER TABLE securitycurrency ADD COLUMN IF NOT EXISTS s_quote_time DATETIME NULL AFTER s_timestamp;
