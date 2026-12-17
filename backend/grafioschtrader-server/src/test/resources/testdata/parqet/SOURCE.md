# Parqet test files

`parqet-basic.csv` is written for GT, not exported from Parqet. Its columns follow the activities export as Parqet
describes it (semicolon separated, header names matched with case ignored), in a different order and case. It holds
two cash holdings, three brokers including an empty one, a security bought in EUR with `originalcurrency` USD, a
security without `originalcurrency` (open currency), a tax credit, a delivery without value, a crypto holding, a row of
unknown type, a row in 2050, a row without currency, a price that does not match the amount and a quoted note across
two lines.

A real, anonymised Parqet export does not exist yet. When one is available it goes beside this file as
`parqet-export.csv`, with the date of the export and what was changed recorded here.
