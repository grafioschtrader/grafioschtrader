# Period Performance PDF: Logo, Top Positions and Drawdown Chart

**Code baseline:** backend 0.40.7, highest Flyway script `V0_40_7__allocation_ranges.sql`, highest test migration
`V24__exposure_monitoring.sql`.

GitHub issue #262.

## 1. Purpose

The PDF report of the period performance (`PerformanceReportPdfService`) cannot carry the identity of the advisor or
institution handing it out, makes the client read the whole statement of assets to see where the money is
concentrated, and gives the drawdown only as figures in the metrics (`maxDrawdownPercent`, `drawdownPeakDate`,
`drawdownTroughDate`, `drawdownRecoveryDate` of `PerformancePeriodMetrics`), not as its course over the period.

Three extensions of existing sections, no new section:

| Extension | Lands on | Section |
|---|---|---|
| Logo | `CoverRenderer`, `PdfDocumentWriter.newPage` | cover and page header of every page |
| Top 5 positions | `AllocationRenderer` | `ALLOCATION` |
| Drawdown chart | `PerformanceChartsRenderer` | `PERFORMANCE_CHARTS` |

Plus the removal of the stage mechanism of the report sections (§5), which has no purpose left.

## 2. Common rules

- Renderers consume `ReportData` only and never query repositories, the security context or the request clock. New
  data is loaded once in `PerformanceReportPdfService.load` through the explicit `ReportContext` and added as a
  component of `ReportData`.
- The retained `ReturnSeries` of `data.period()` stays the only source of performance values.
- Missing data is `n/a` and a line in `ReportFacts`, never a calculated zero.
- Tenant and portfolio isolation, read-only generation, the rebuild block
  (`gt.report.holdings.rebuild.pending`) and the separate settings write (`PATCH /api/tenant/reportsettings`) stay
  as they are.
- New server texts use `gt.report.*` keys with `MessageFormat` placeholders, dialog texts upper-case keys; both go
  into `grafioschtrader-common/src/main/resources/message/messages.properties` and `messages_de.properties`.
- The short report (`PerformanceReportPreset.SHORT_REPORT`) keeps its two-page limit: it shows no drawdown chart.
  It has no cover and no allocation, so of the three extensions only the logo in the page header reaches it.

## 3. Logo

### 3.1 Storage

- New nullable column `tenant.report_logo MEDIUMBLOB` — a BLOB of 64 KB is too small for the limit of §3.2.
  Appended to `V0_40_7__allocation_ranges.sql` while 0.40.7 is unreleased, otherwise to the migration of the release
  that ships it, as `ALTER TABLE tenant ADD COLUMN IF NOT EXISTS report_logo MEDIUMBLOB NULL;`. The same statement
  goes into a new test migration after `V24__exposure_monitoring.sql` until `nv.bat` regenerates the V1 test schema.
- The column is **not** mapped on `Tenant`. `Tenant` is sent to the frontend and loaded for most requests; a mapped
  BLOB would travel with it, and a lazy basic attribute needs bytecode enhancement, which GT does not use. Reading
  and writing go through `JdbcTemplate` in a small `ReportLogoService` (`grafioschtrader-server`, package
  `grafioschtrader.report.pdf`):
  - `byte[] get(Integer idTenant)` — `SELECT report_logo FROM tenant WHERE id_tenant = ?`
  - `void save(Integer idTenant, byte[] image)` — `UPDATE tenant SET report_logo = ? WHERE id_tenant = ?`
  - `void delete(Integer idTenant)` — the same update with `NULL`

  `JdbcTemplate` rather than a native `@Modifying` query, because Hibernate evicts every second-level cache region
  on a native bulk update without declared query spaces.
- One value per tenant on an existing row: no new table, therefore no `ExportDefinition` entry and no
  `entity_limit` key. "Export my data" already writes the whole tenant row (`ExportDeleteHelper`,
  `TenantBase.TABNAME`), and `MySqlInsertStatementGenerator` renders BLOB columns as `0x…` hex literals; account
  deletion removes the row. A test asserts that the exported `INSERT` of a tenant with a logo contains the column.
- `CopyTenantService` copies no tenant settings and leaves the logo of the demo target untouched.

### 3.2 Endpoints and validation

In `TenantResource`, next to `/reportsettings`:

| Method | Path | Body / result |
|---|---|---|
| `GET` | `/api/tenant/reportlogo` | the image with its content type, `204 No Content` without logo |
| `PUT` | `/api/tenant/reportlogo` | multipart file `file`; `200` |
| `DELETE` | `/api/tenant/reportlogo` | `204` |

- `PUT` and `DELETE` are blocked for read-only tenant access by `TenantReadOnlyFilter`; the paths must not be added
  to its allow-list. Read-only clients still generate reports with the stored logo.
- Validation in `ReportLogoService.save`, each failure a `gt.report.logo.*` message:
  - at most 200 KB (`gt.report.logo.size`);
  - PNG (`89 50 4E 47 0D 0A 1A 0A`) or JPEG (`FF D8 FF`) by magic bytes, the declared content type is ignored
    (`gt.report.logo.format`);
  - `ImageIO.read` succeeds and the image is between 32 and 2000 pixels in each dimension (`gt.report.logo.dimensions`).
- The content type of `GET` follows from the magic bytes; no type column is stored.

### 3.3 Loading and drawing

- `PerformanceReportPdfService.load` reads the logo once (`ReportLogoService.get(context.idTenant())`) into a new
  `ReportData` component `byte[] logo`, null without logo.
- `PdfDocumentWriter` receives the bytes through its constructor and creates one `PDImageXObject`
  (`PDImageXObject.createFromByteArray`) per document, reused on every page. Bytes that PDFBox cannot decode (stored
  before a validation change, for example) leave the logo out and add the `ReportFacts` line
  `gt.report.logo.unreadable`; the report is still produced.
- The image is scaled proportionally into a box and anchored at its top left corner; it is never enlarged beyond
  its pixel size at 150 dpi.
- **Cover** (`CoverRenderer`): box x = 20 mm, top = 10 mm, 85 × 30 mm (x = 56.7 pt, top = 813.5 pt, 241 × 85 pt on
  A4). It ends 5 mm above the DIN 5008 recipient window (x = 20 mm, top = 45 mm, 85 × 45 mm, drawn by
  `writer.address(…, 56.7f, 704, 241, 10)`), which stays free, and to the left of the sender block at x = 337 pt.
- **Page header** (`PdfDocumentWriter.newPage`, non-cover pages): box x = `MARGIN`, top = page height − 26 pt,
  70 × 26 pt, so it ends above the hairline at page height − 58 pt. With a logo the title moves to
  x = `MARGIN` + 78 pt and its width shrinks by 78 pt; the scope keeps its position at `MARGIN + width() * 0.51f`.
  Without a logo the header is unchanged.
- `SecurityChartPdfComposer` also creates a `PdfDocumentWriter`; it passes no logo.

### 3.4 Dialog

`performance-report-dialog.component.ts` shows below the sender a logo line: a thumbnail from `GET`, or the text
`REPORT_LOGO_NONE`, and the actions *Upload* (`InputType.FileUpload`, `acceptFileUploadType` `image/png,image/jpeg`)
and *Delete*. Both act immediately through `tenant.service.ts`, independent of the remembered settings, and are
hidden for read-only tenant access.

## 4. Top 5 positions

- `AllocationRenderer`, after the asset class and currency blocks and before the currency matrix, from the shared
  closing `data.holdings()`.
- Candidates: every position for which `HoldingsData.cash(p)` is false, aggregated by
  `getSecurity().getIdSecuritycurrency()`, with `HoldingsData.value(p)` as value — margin positions therefore enter
  with their signed account value, exactly as in the allocation blocks.
- Order: value descending, ties by `getSecurity().getName()` with `String.CASE_INSENSITIVE_ORDER`. Up to five rows;
  fewer candidates give fewer rows; no candidate leaves the block out.
- A candidate with a missing price (`priceMissing`, value `NaN`) cannot be ranked. Ranking uses the priced
  candidates; below the table the paragraph `gt.report.top.unranked` names the unpriced ones, because any of them
  may belong to the five.
- Table columns: rank, name (wrapped, never truncated), value in main currency (`HoldingsData.money`), weight
  (`HoldingsData.weight`); a total row *Top 5 combined* with the sum of the values and its weight.
- Weights relative to `holdings().total()` including cash. A total of zero or below, or a `NaN` total from a missing
  price anywhere, yields `n/a` through the existing `HoldingsData.weight`, and the existing paragraph
  `gt.report.weights.unavailable` applies.
- Heading `gt.report.top.positions`; a table only, no chart.

## 5. Drawdown chart

### 5.1 Values

- New method in `ReturnSeries` (`grafioschtrader-common`), so that chart and metric share one definition:

  ```java
  /** Distance of point index from the running high of the wealth index, wealth(index) / max(wealth(0..index)) - 1;
   *  null while the running high is not positive. */
  public Double underwater(int index)
  ```

  `drawdown()` measures the depth against the same running high (`wealth(peak)`), so the minimum of
  `underwater × 100` over the series equals `PerformancePeriodMetrics.maxDrawdownPercent`.
- The curve uses every point of the retained series with `isRegular(i)` as the dotted-segment flag, exactly like the
  cumulative TWR line; a null value is a gap, never 0.

### 5.2 Drawing

- `PerformanceChartsRenderer`, after the value chart and before the window bars, only in the full selections — the
  existing early return for `SHORT_REPORT` stays in front of it.
- Heading `gt.report.drawdown`; one series `PdfChartDrawer.lineChart` over `underwater(i) * 100`, formatted with
  `f::percent`. The scale must include zero at the top; `lineChart` gains a parameter for `scale(values, true)`.
- Peak, trough and recovery date of the maximum drawdown come from `data.period().getMetrics()`, never from the
  curve: `lineChart` gains an optional list of `Marker(LocalDate date, String label)`, drawn as thin vertical lines
  with a short label at the top of the plot area. A null date draws no marker.
- Below the chart the paragraph `gt.report.drawdown.caption` with depth, peak and trough date, and either the
  recovery date or `gt.report.drawdown.not.recovered`.
- Without a usable return the section keeps its `gt.report.no.twr` paragraph and draws no drawdown chart.

### 5.3 Glossary

`GlossaryRenderer` already explains the drawdown in `gt.report.glossary.risk`, but only when `RISK_COST_METRICS` is
selected. That paragraph is also printed when `PERFORMANCE_CHARTS` is selected without `SHORT_REPORT`.

## 6. Removal of the section stages

Every `PerformanceReportSection` has a stage of at most 3 and `isAvailable()` returns `stage <= 3`, so the
filtering is always true. Remove:

- the `stage` field, its constructor argument and `isAvailable()` in `PerformanceReportSection`;
- `PerformanceReportPreset.isAvailable()` and the doc sentence "unavailable presets are not offered";
- the `isAvailable` filters in `PerformanceReportPdfService.options()`;
- the `isAvailable` conditions in `PerformanceReportValidation` (lines 31–32 at the code baseline); the null checks
  of the sections stay.

## 7. Tests

Expected values are fixed by hand, independent of the renderer.

- `ReturnSeries`: `underwater` on a hand-computed series with a decline, a recovery, a second shallower decline and
  a non-regular interval; its minimum equals `drawdown().depth()`.
- `ReportLayoutTest` / `PerformanceReportBoundaryTest`: logo together with the recipient window (no overlap with the
  rectangle of §3.3), very wide and very tall logos, header title shortened beside the logo, long security names in
  the top positions, non-positive and `NaN` totals, a missing price among the candidates, fewer than five securities,
  the drawdown chart over data gaps and with an unrecovered drawdown.
- `PerformanceReportSampleWriterTest`: one sample with logo, top positions and drawdown chart for visual inspection
  in colour and greyscale, DE and EN.
- `ReportLogoService`: size, format and dimension rejections against recorded small files under
  `src/test/resources`.
- `PerformanceReportPdfIntegrationTest` (opt-in): upload, generate, delete against the existing populated fixture;
  `PUT` and `DELETE` rejected for read-only tenant access. It must not start a second application context while the
  e2e server owns the database.
- Keep green: read-only access, rejection of foreign portfolios, complete transaction lists, totals, repeated table
  headings, page numbers, contents links, `NlsBundleGuardTest` and the mapped-key collision guards.

## 8. User manual

Extend [PDF report](https://grafioschtrader.github.io/gt-user-manual/en/reportportfolio/periodperformance/pdfreport/)
with the logo (formats, size, placement, who may change it), the top positions (ranking, missing prices) and the
drawdown chart (markers, not in the short report).

## 9. Decisions

| Decision | Reason |
|---|---|
| Logo column on `tenant`, not inside `report_settings` | the JSON is deep-copied through Java serialization on every Hibernate dirty check and sent with the settings |
| Logo not mapped on `Tenant`, accessed through `JdbcTemplate` | keeps the BLOB out of every tenant load and JSON response without bytecode enhancement |
| Unpriced positions named instead of ranked | a missing price makes the rank unknown; guessing a value would be a calculated figure where data is missing |
| Drawdown markers from the metrics | chart and metrics table cannot disagree |
| No new section | all three extensions belong to an existing section and its selection |
