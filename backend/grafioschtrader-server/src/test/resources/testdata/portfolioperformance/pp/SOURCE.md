# Portfolio Performance fixtures

The client version files are unmodified files from [Portfolio Performance](https://github.com/portfolio-performance/portfolio/tree/b58ecc6f500a250f5c66ccbce44fcefa0993d534/name.abuchen.portfolio.tests/src/fileversions)
at commit `b58ecc6f500a250f5c66ccbce44fcefa0993d534`, directory `name.abuchen.portfolio.tests/src/fileversions/`.
The repository root LICENSE applies to these fixtures. The test password is `123456`.

The following binary fixtures were exported from the same source commit with the official PP 0.91.0
desktop libraries, using `ClientFactory.load` and `ClientFactory.exportAs` (file version 70).

- `kommer.binary.portfolio` and `kommer.binary+pwd.portfolio` come from
  `name.abuchen.portfolio.ui/src/name/abuchen/portfolio/ui/parts/kommer.xml`. The headless export used the
  welcome handler's English token resolver and taxonomy labels. Dashboard relabelling requires the graphical
  workbench and was omitted. The encrypted copy uses AES-256.
- `Issue4446FIFOTransferWithSameDayPurchase.xml`, `Issue672CapitalGainsIfSecurityIsTransferred.xml`
  and `IssueCurrencyGainsRoundingError.xml` in `name.abuchen.portfolio.tests/src/issues/` were each exported
  as a compressed binary with the same base name.

The sample contains nine buys with one cash and one securities leg each. The expected balances include the
dividends and neutral delivery offsets. The Amazon purchase represents one original share before the 20:1 split.
The test supplies an adjusted comparison close of USD 133.80. The sample itself has no quote for that purchase day.
