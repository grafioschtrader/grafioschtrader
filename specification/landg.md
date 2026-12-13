# L&G Fund Holdings Connector

**Code baseline:** backend 0.40.7.1, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`.

Add `LandgCompositionConnector`, an issuer holdings connector for the UCITS ETFs of L&G (Legal & General Asset
Management), next to the connectors for iShares, Xtrackers, SPDR, Invesco, VanEck and Amundi in
`grafioschtrader-server/src/main/java/grafioschtrader/connector/sector/`. It reads the complete basket of a fund from
the CSV file L&G publishes on its fund centre and hands it to the sector classification as any other issuer list.
Read `specification/sector_classification_concept.md` §1, §3 and §5 first; this document only adds the source.

## 1. Decisions

| Topic | Decision |
|---|---|
| Source | The fund centre `https://fundcentres.landg.com`, audience *Switzerland Financial Adviser* (`audience=312`). |
| Investor profile | The requests state the profile of a Swiss adviser with the cookies of the site's own selection, as `AmundiCompositionConnector` states a professional investor in Switzerland. |
| Opt-in | The source is off by default; it runs only when the administrator lists `landg` in `gt.sector.sources`. |
| Identifier | The fund ISIN (share class ISIN), as for Amundi. |
| Replication | Physical only when the product data says so; otherwise `Replication.UNKNOWN`, which keeps the composition unconfirmed. |

## 2. How L&G publishes the holdings

Three requests per fund, all `GET` over HTTPS on the fixed host `fundcentres.landg.com`:

1. **Fund list** — `/srp/api/fund-centre/48?audience=312&language=1`, JSON, about 190 kB, 50 funds, no cookie needed.
   `metadata.fund_fields`, `metadata.share_class_fields` and `metadata.listing_fields` name the positions of the
   values in each `data` array by `code_name`; resolve the positions by name, never by a fixed index. A fund carries
   `fundPageURL` (a path such as `/en/ch/adviser-wealth/fund-centre/ETF/Clean-Energy/`) and `assetClass`
   (`Equity`, …); each entry of `share_classes` carries `id` (for example `5185`) and `shareclassISIN`.
2. **Product page** — the `fundPageURL` path on the fixed host, requested with the header
   `Cookie: srpperm=1; srpperm-multiaudience-UT-adviser-JR-CH=1`. Without these cookies the server returns only a
   shell with the placeholder *Loading funds*; with them it returns about 280 kB of HTML containing
   `<script type="application/json" id="static-data">`. In that JSON the holdings link of a share class is at
   `pageSections[*].canvas.part.downloads.part.data.<shareClassId>[*].url`, for example
   `https://fundcentres.lgim.com/srp/documents-id/c896e05d-b8f2-4b8b-87cb-b8b8e5e8c488/Fundholdings.csv`.
   Search the `downloads` entries for a URL matching `/srp/documents-id/([0-9a-f-]{36})/Fundholdings\.csv$`; do not
   rely on the index of `pageSections`, which follows the page layout.
3. **Holdings file** — the connector builds `https://fundcentres.landg.com/srp/documents-id/<uuid>/Fundholdings.csv`
   from the extracted UUID (the `lgim.com` host of the link redirects there). It needs no cookie and answers
   `text/csv`.

The holdings file of the L&G Clean Energy UCITS ETF (IE00BK5BCH80) reads:

```
sep=,
Basket NameL&G Clean Energy UCITS ETF
ETF Trading IDIE00BK5BCH80
Basket Trade Date2026-12-11
Security Description,ISIN,Trading Currency,Constituent Weight (Base)
AMERESCO INC USD 0.0001,US02361E1082,USD,0.017086924114
...
CADELER PLC USD 1.0,GB00BN49H029,NOK,0.016933699637

Cash Component is a balancing number.  Formula = "1 minus the sum of constituent weights"

"Basket Client DisclaimerThe weightings and holdings ..."
Record Count61
```

The label and value of the header lines are not separated (`Basket Trade Date2026-12-11`, `Record Count61`). The
weight is a fraction of the fund; the cash component is not a row. There is no sector, country, exchange or instrument
type column.

## 3. Connector

`LandgCompositionConnector extends IssuerCompositionConnector`, a `@Component` with the constructor of
`AmundiCompositionConnector` (`SectorSources`, `gt.sector.file.max.bytes`). Every request goes through
`IssuerDownload`, which gains a `get(String url, String cookie, long maxBytes)` overload that adds the `Cookie` header;
the existing `get` stays unchanged. Each request is followed by `IssuerCompositionConnector.PAUSE`.

- **Issuer proof** (`hosts()`, `identifierInPath`, `validReference`, `reference`): as `AmundiCompositionConnector`.
  Hosts: `fundcentres.landg.com`, `fundcentres.lgim.com`, `am.landg.com`, `www.lgim.com`. An issuer reference of source
  `LANDG` is an ISIN that does not start with `US`. A product link on one of the hosts proves the issuer and the
  ISIN of the security addresses the fund (`SectorMatchMethod.ISIN`), also for a link whose path names no ISIN. The
  product link of a security is never requested.
- **Fund list**: read once and kept for at most one hour, so a weekly run requests it once. A missing share class
  ISIN gives `SectorOutcome.NOT_FOUND`; a `fundPageURL` that is not a path starting with `/en/ch/adviser-wealth/` gives
  `STRUCTURE_CHANGED`. The product page is requested only on the fixed host with that path.
- **Product page**: extract the `static-data` JSON with a bounded search of the HTML (no HTML parser needed) and
  read it with Jackson 3 (`tools.jackson.databind`). No holdings link for the share class gives `NOT_FOUND`; a page
  without `static-data` gives `STRUCTURE_CHANGED`. If `static-data` carries a replication field for the share
  class or fund, map it to `Replication.PHYSICAL` / `SYNTHETIC`; otherwise use `Replication.UNKNOWN`.
- **Parser** `static CompositionAnswer parse(byte[] csv, int maxRows, boolean equityFund, Replication replication,
  SectorMatchMethod matchMethod)`, offline and testable like `SpdrCompositionConnector.parse`:
  - skip `sep=,`; read the trade date from the line starting with `Basket Trade Date` as the as-of date; require the
    header line `Security Description,ISIN,Trading Currency,Constituent Weight (Base)` (`STRUCTURE_CHANGED` otherwise);
  - read rows until the first empty line, with a CSV reader that honours quotes; refuse more than
    `gt.sector.holdings.file.max.rows` rows with `INSUFFICIENT`;
  - each row becomes `new RawPosition(EquityIdentifiers.validIsin(isin), null, null, description, null,
    equityFund ? EQUITY : OTHER, null, weight(value))`; `equityFund` is true when the fund's `assetClass` in the fund
    list is `Equity`;
  - compare `Record Count` with the number of rows; a difference gives `STRUCTURE_CHANGED`;
  - return `holdings(positions, WeightUnit.FRACTION, tradeDate, replication, matchMethod)`. The missing cash component
    stays the uncovered remainder; no cash row is added.
- A 401 or 403 keeps its status through `HttpRejection`, so the source stops for the run as for the other issuers.

Before deciding the mapping of commodity funds, fetch the holdings file of the L&G All Commodities UCITS ETF
(IE00BF0BCP69) once. If it lists a substitute basket of a swap-based fund, the replication must not be `PHYSICAL`, so
that the existing replication rule keeps the basket out of the published composition.

## 4. Registration of the new source

Add `LANDG((byte) 13)` to `grafioschtrader.types.SectorSource` and add it everywhere the issuer sources are listed:

| File | Change |
|---|---|
| `SectorSource.java` | `LANDG((byte) 13)` |
| `SectorPanelRequest.java` | `@Schema` text of `issuerSource` |
| `SectorPublicationPolicy.rank` | rank 3 with SPDR, Invesco, VanEck and Amundi |
| `EquityClassificationService` (switch near line 181) | `LANDG` with the other issuers |
| `EquityObservationService` (source list near line 46) | `SectorSource.LANDG` |
| `SectorConfigService.validReference` | `case LANDG -> EquityIdentifiers.validIsin(value) != null && !value.startsWith("US")` |
| `application.properties` | add `landg` to the comment listing the available values of `gt.sector.sources`; the default stays `derived,yahoo` |
| `messages.properties` / `messages_de.properties` (common) | `LANDG=L&G` in both, after `AMUNDI`; list `LANDG` in `nls-en-reuse.txt` |
| `frontend/src/app/sector/component/sector-decision-dialog.component.ts` | `'LANDG'` in `ISSUERS` |
| `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql` and test `V28__sector_classification.sql` | `INSERT IGNORE INTO provider_value_map (source, dataset, provider_key, target, taxonomy)` rows `(13, 'assetClass', 'Equity', 'EQUITY', NULL)` and `(13, 'assetClass', 'Other', 'NON_EQUITY', NULL)`, idempotent, with a comment naming SectorSource 13 as L&G |

Search for `AMUNDI` across `backend` and `frontend` before finishing; every remaining list of issuers takes `LANDG`
as well. Run `node scripts/nls-tool.mjs check` after adding the key.

## 5. Tests

In `IssuerCompositionParserTest` (offline, no network, no Mockito):

- the sample of §2 shortened to three rows with a matching `Record Count`: positions, `WeightUnit.FRACTION`, as-of
  date 2026-12-11, asset class key `Equity` for an equity fund;
- a `Record Count` differing from the rows gives `STRUCTURE_CHANGED`; a changed header gives `STRUCTURE_CHANGED`; a
  missing weight gives `INSUFFICIENT`;
- extraction of the UUID from a small `static-data` fixture shaped as in §2, and `NOT_FOUND` when the share class has
  no holdings link;
- product links: each host proves the issuer, an `https://fundcentres.landg.com/...` link without ISIN in the path
  addresses the fund by the security ISIN, a US ISIN is refused, a link on another host is not proof.

## 6. Done

- `cd backend && mvn clean install -DskipTests` ends with zero compiler `[WARNING]` lines; the frontend passes
  `npm run build` and `npm run format:check`. Format only the changed Java files with
  `mvn spotless:apply -DspotlessFiles=…`; keep lines within 120 characters.
- The tests are written; they run when the user asks for it.
- The administrator manual in gt-user-manual (`content/admindata/sectormapping/`, `sectorreplication/`) names L&G as
  a source of `gt.sector.sources` and states that it is off by default and declares a Swiss adviser profile (use the
  `update-user-manual` skill).
- In `specification/sector_classification_concept.md`, Q2 lists L&G among the delivered issuers and loses its
  description of the L&G files; this document is deleted in the same commit.
- One commit on `master`, `Sector: Add the L&G holdings connector`, ending with the attribution line; no push.
