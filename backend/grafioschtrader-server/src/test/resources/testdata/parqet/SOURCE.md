# Parqet test files

`parqet-basic.csv` is written for GT, not exported from Parqet. Its columns follow the activities export as Parqet
describes it (semicolon separated, header names matched with case ignored), in a different order and case. It holds
two cash holdings, three brokers including an empty one, a security bought in EUR with `originalcurrency` USD, a
security without `originalcurrency` (open currency), a tax credit, a delivery without value, a crypto holding, a row of
unknown type, a row in 2050, a row without currency, a price that does not match the amount and a quoted note across
two lines.

`parqet-import.csv` is written for the securities and closes of the test database `grafioschtrader_t`: OMV (EUR)
with an open currency, Intel (USD) bought in GBP with `fxrate` equal to GT's USD/GBP close of 2025-01-08, and Canal+
(GBP) delivered without value and valued at GT's close of 2025-01-09. Its last row, a purchase on 1 January, is not a
trading day and blocks the import; the resource test and Playwright spec 520 import the file without it.

`expected-import.json`, computed by hand: the EUR cash holding "Verrechnung" receives 1000, pays 388.60 for OMV, gets
a dividend of 15, a sale of 152.92 and a tax refund of 2, interest of 2, pays a fee of 2 and withdraws 100, which
leaves 681.32. The synthetic account "DKB GBP" is funded with 32.19 for the Intel purchase; the Canal+ delivery
deposits and spends the same amount, so it ends at 0.

A real, anonymised Parqet export does not exist yet. When one is available it goes beside this file as
`parqet-export.csv`, with the date of the export and what was changed recorded here.
