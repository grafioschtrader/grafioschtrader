-- Logo of the PDF report, one per tenant; see V0_40_7__allocation_ranges.sql.
ALTER TABLE tenant ADD COLUMN IF NOT EXISTS report_logo MEDIUMBLOB NULL;
