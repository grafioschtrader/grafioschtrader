-- Yahoo names Cboe BZX (MIC BATS) "BTS", not "BAT": the search answers ARKB or BTCL with exchange "BTS". With "BAT" the
-- security lookup placed no Yahoo listing on BATS, so it neither proposed the listing nor pointed to that exchange
-- when another one had been entered. Only YahooSymbolSearch reads this code; the Yahoo feed uses no suffix for US MICs.
UPDATE mic_provider_map SET code_provider = 'BTS' WHERE id_provider = 'yahoo' AND mic = 'BATS';
