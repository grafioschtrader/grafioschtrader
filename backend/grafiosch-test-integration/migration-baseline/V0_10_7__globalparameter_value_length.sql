-- Length of a value in the entity Globalparameters in grafiosch-base. The master database receives it through the
-- application migration that introduced it; until V0_10_0__init.sql is regenerated from it, this script widens the
-- column here and is harmless later.
ALTER TABLE globalparameters MODIFY COLUMN property_string VARCHAR(255) DEFAULT NULL;
