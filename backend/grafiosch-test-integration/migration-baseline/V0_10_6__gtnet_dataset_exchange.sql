-- Column of the entity GNetEntity in grafiosch-base. The master database receives it through the application migration
-- that introduced it; until V0_10_0__init.sql is regenerated from it, this script adds it here and is harmless later.
-- SECTION-BEGIN gtnet_dataset_exchange
-- Datasets an instance announces per exchange kind, comma-separated entries name:version. For the own entry the
-- application writes the column at startup, for a peer it holds what the peer published.
ALTER TABLE g_net_entity ADD COLUMN IF NOT EXISTS datasets VARCHAR(500) NULL AFTER max_limit;
-- SECTION-END gtnet_dataset_exchange
