# Portfolio Performance import fixtures

The files directly in this directory are synthetic test inputs encoded against the PP version 69 wire projection.
The upstream files and their provenance are in [pp](pp/SOURCE.md).

The fictional portfolio in `reference/` was built through the PP 0.91.0 Java model and exported with its
binary writer in plain, compressed and AES-256 formats. The password is `pp-fixture`. The invalid copies move
one purchase to 1 January 2024 or one deposit to 2 January 2000. The EUR balance is
10,000 − 90 − 103 − 950 − 93 + 87 + 33 + 8 − 1.25 + 2.50 − 1 = 8,892.25. Two transferred shares and an inbound
delivery leave the cash accounts unchanged. The two 2:1 split examples each produce two booked units.
The GBX balance of 100 is GBP 1. The bond's nominal 1,000 corresponds to ten units quoted at 95.

## Synthetic files

- `cash-test.portfolio` contains a CHF 100 deposit, a CHF 5 fee, a CHF 2.50 fee refund, a CHF 1 tax
  and a CHF 1.25 interest charge. The expected closing balance is CHF 95.25.
- `cash-watch.portfolio` adds one watchlist to the cash example. Two entries refer to the same listed security
  and one has no match. The imported watchlist has one member. The included Saturday price must be skipped.
- `security-test.portfolio` uses two EUR accounts on 9 January 2024. The first receives 1,000, buys 10 shares
  of Erste Group Bank for 140 and receives a dividend of 2 with zero shares supplied by PP. Two shares move to
  the second depot at their original cost of 28. Offsetting cash entries leave both balances unchanged.
  The first account transfers 50 to the second, which sells one share for 15. The resulting balances are
  1,000 − 140 + 2 − 50 = 812 and 50 + 15 = 65. The holdings are 8 and 1 shares. See `expected.json`.
- `security-test-zip.portfolio` and `security-test-aes256.portfolio` contain the same securities example in
  ZIP and AES-256 containers. The test password is `pp-fixture`.
- `benchmark.portfolio` contains 5,000 EUR deposits of 10 one minute apart starting at 11:00 UTC on
  2 January 2024. Set `PP_BENCHMARK=1` for Playwright spec 510 to time the server-side dry run including rollback.
  The local test database took 359 seconds on 16 December 2026. Allow for the request timeout of the deployment proxy.
