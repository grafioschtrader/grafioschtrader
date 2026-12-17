import { expect, test, type Page } from '@playwright/test';
import path from 'node:path';
import { readFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { createDraft, mapping as encodeMapping } from '../src/app/ppimport/model/pp-mapping-draft';
import type { PpAnalysisResult, PpImportReport } from '../src/app/ppimport/model/pp-analysis-result';
import type { PpImportJobStatus } from '../src/app/ppimport/model/pp-import-job';
import { loginAsFixtureUser } from './helpers';
import { jobReport } from './pp-import-job.helpers';

const name = 'PP 510 CHF';
const transferNames = ['PP 510 EUR source', 'PP 510 EUR target'];
const fixture = path.resolve(
  '../backend/grafioschtrader-server/src/test/resources/testdata/portfolioperformance/cash-watch.portfolio'
);
interface Account {
  name: string;
  idSecuritycashAccount: number;
}
interface Portfolio {
  name: string;
  idPortfolio: number;
  cashaccountList: Account[];
  securityaccountList: Account[];
}

async function headers(page: Page) {
  const token = await page.evaluate(() => sessionStorage.getItem('jwt'));
  expect(token).toBeTruthy();
  return { 'x-auth-token': token! };
}

async function imported(page: Page, names = [name]) {
  const response = await page.request.get('/api/portfolio/tenant', { headers: await headers(page) });
  expect(response.ok()).toBeTruthy();
  return ((await response.json()) as Portfolio[]).filter((p) => names.includes(p.name));
}

async function bookings(page: Page, id: number) {
  const response = await page.request.get('/api/transaction/portfolio/' + id, { headers: await headers(page) });
  expect(response.ok()).toBeTruthy();
  return (await response.json()) as {
    idTransaction: number;
    cashaccountAmount: number;
    connectedIdTransaction?: number;
    units?: number;
    transactionType: string;
  }[];
}

async function watches(page: Page) {
  const response = await page.request.get('/api/watchlist/tenant', { headers: await headers(page) });
  expect(response.ok()).toBeTruthy();
  return ((await response.json()) as { name: string; idWatchlist: number }[]).filter((w) => w.name === 'PP 510 Watch');
}

async function cleanup(page: Page, transfers = false) {
  const options = { headers: await headers(page) };
  const remove = async (type: string, id: number) => {
    const response = await page.request.delete('/api/' + type + '/' + id, options);
    expect(response.ok(), type + ' ' + id).toBeTruthy();
  };
  const portfolios = await imported(page, transfers ? transferNames : [name]);
  for (const p of portfolios) {
    expect(
      p.cashaccountList.every((a) => (transfers ? ['Cash 1', 'Cash 4'].includes(a.name) : a.name === 'PP Test Cash'))
    ).toBeTruthy();
    expect(
      p.securityaccountList.every((a) =>
        transfers ? ['Depot 2', 'Depot 5'].includes(a.name) : a.name === 'PP Test Depot'
      )
    ).toBeTruthy();
  }
  const rows = (await Promise.all(portfolios.map((p) => bookings(page, p.idPortfolio)))).flat();
  const removed = new Set<number>();
  for (const t of rows.sort((a, b) => b.idTransaction - a.idTransaction)) {
    if (removed.has(t.idTransaction)) continue;
    await remove('transaction', t.idTransaction);
    if (t.connectedIdTransaction) removed.add(t.connectedIdTransaction);
  }
  for (const p of portfolios) {
    for (const a of p.cashaccountList) await remove('cashaccount', a.idSecuritycashAccount);
    for (const a of p.securityaccountList) await remove('securityaccount', a.idSecuritycashAccount);
    await remove('portfolio', p.idPortfolio);
  }
  if (!transfers) for (const w of await watches(page)) await remove('watchlist', w.idWatchlist);
}

test('PP upload, mapping, rollback, watchlist deduplication and cash signs', async ({ page }) => {
  await loginAsFixtureUser(page, 'alledit');
  await cleanup(page);
  try {
    await page.goto('/mainview/ppimport');
    const file = page.locator('input[type=file]');
    await file.setInputFiles(fixture);
    const post = (part: string) =>
      page.waitForResponse((r) => r.url().endsWith('/ppimport/' + part) && r.request().method() === 'POST');
    const analyze = post('analyze');
    await page
      .locator('p-dialog:visible, .p-dialog:visible')
      .last()
      .getByRole('button', { name: /analyse file|datei analysieren/i })
      .click();
    const response = await analyze;
    expect(response.ok()).toBeTruthy();
    const analysis: PpAnalysisResult = await response.json();
    const depot = analysis.portfolios.flatMap((p) => p.accounts).find((a) => a.depot);
    expect(depot).toMatchObject({ balance: null, currency: null });
    await expect(page.locator('pp-analysis-table').first()).toContainText(/Bookings|Buchungen/);
    await expect(page.locator('pp-analysis-table').nth(1)).toContainText(/Securities account|Depot/);
    const mapping = page.locator('pp-mapping');
    const listing = mapping.locator('pp-mapping-table').last().locator('tbody tr').first();
    await listing.click({ button: 'right' });
    const popup = page.locator('[role="menu"]:visible');
    await expect(
      popup.getByRole('menuitem', { name: /^(Search for security|Wertpapier suchen)\.\.\.$/i })
    ).toBeVisible();
    await expect(popup.getByRole('menuitem', { name: /^(Create security|Wertpapier anlegen)\.\.\.$/i })).toBeVisible();
    await page.keyboard.press('Escape');
    await expect(mapping.locator('select[data-field=tradingPlatformPlan]')).toBeVisible();
    await mapping.locator('[data-field=name]').first().fill(name);
    await mapping.locator('select[data-field=tradingPlatformPlan]').selectOption({ index: 1 });
    const menubar = page.locator('p-menubar');
    const openMenu = async () => {
      await menubar.getByRole('menuitem', { name: /^(Edit|Bearbeiten)$/i }).click();
    };
    const check = menubar.getByRole('menuitem', { name: /probelauf starten|run import check/i });
    const dry = jobReport(page, true);
    await openMenu();
    await check.click();
    const checked: PpImportReport = await dry;
    expect(checked.success, JSON.stringify(checked.findings)).toBe(true);
    expect(checked.watchlistIds).toHaveLength(0);
    expect(await watches(page)).toHaveLength(0);
    expect(await imported(page)).toHaveLength(0);
    expect(checked.verification).toBeTruthy();
    expect(checked.rows[0]).toMatchObject({ status: 'OK', message: null });
    await expect(mapping.locator('section[aria-live]')).toContainText(/Dry run successful|Probelauf erfolgreich/i);
    await openMenu();
    const commit = menubar.getByRole('menuitem', { name: /in neue portfolios|import into new/i });
    await expect(commit).toBeVisible();
    await page.keyboard.press('Escape');
    await mapping
      .locator('[data-field=name]')
      .first()
      .fill(name + ' X');
    await openMenu();
    await expect(commit).toHaveCount(0);
    await page.keyboard.press('Escape');
    await mapping.locator('[data-field=name]').first().fill(name);
    await openMenu();
    await check.click();
    await expect(mapping.locator('section[aria-live]')).toBeVisible();
    await openMenu();
    const save = jobReport(page, false);
    await commit.click();
    const saved: PpImportReport = await save;
    expect(saved.success, JSON.stringify(saved.findings)).toBe(true);
    expect(saved.watchlistIds).toHaveLength(1);
    expect(saved.verification).toBeNull();
    await expect(mapping.locator('section[aria-live]')).toContainText(/Import completed|Import abgeschlossen/i);
    expect(saved.priceCount).toBe(0);
    expect((await watches(page)).map((w) => w.idWatchlist)).toEqual(saved.watchlistIds);
    const limits = await page.request.get('/api/watchlist/' + saved.watchlistIds[0] + '/limitsecuritiescurrencies', {
      headers: await headers(page)
    });
    expect((await limits.json())[0].actual).toBe(1);
    const portfolios = await imported(page);
    expect(portfolios).toHaveLength(1);
    const rows = await bookings(page, portfolios[0].idPortfolio);
    expect(rows.map((t) => t.cashaccountAmount).sort((a, b) => a - b)).toEqual([-5, -1.25, -1, 2.5, 100]);
  } finally {
    await cleanup(page);
  }
});

test('PP merge options follow the server layout and retain plan choices', async ({ page }) => {
  await loginAsFixtureUser(page, 'alledit');
  await page.goto('/mainview/ppimport');
  await page.locator('input[type=file]').setInputFiles(path.join(path.dirname(fixture), 'security-test.portfolio'));
  await page
    .locator('p-dialog:visible, .p-dialog:visible')
    .last()
    .getByRole('button', { name: /analyse file|datei analysieren/i })
    .click();
  const editor = page.locator('pp-mapping');
  const plan = editor.locator('select[data-field=tradingPlatformPlan]').first();
  const [value] = await plan.selectOption({ index: 1 });
  const merge = editor.locator('select[data-field=merge]');
  await expect(merge).toHaveCount(2);
  const change = async (index: number) => {
    const response = page.waitForResponse(
      (r) => r.url().endsWith('/ppimport/analyze') && r.request().method() === 'POST'
    );
    await merge.first().selectOption({ index });
    expect((await response).ok()).toBeTruthy();
  };
  await change(1);
  await expect(merge).toHaveCount(1);
  await expect(editor.locator('select[data-field=cashaccount]')).toHaveCount(2);
  await change(0);
  await expect(merge).toHaveCount(2);
  await expect(editor.locator('select[data-field=cashaccount]')).toHaveCount(0);
  await expect(plan).toHaveValue(value);
});

/**
 * Check a large file as a background job with every single request limited to 60 seconds, the read timeout of a
 * typical reverse proxy. The job itself may run much longer.
 */
async function jobDryRun(
  page: Page,
  auth: Record<string, string>,
  multipart: Record<string, { name: string; mimeType: string; buffer: Buffer }>
): Promise<PpImportReport> {
  const limit = { headers: auth, timeout: 60000 };
  const submitted = await page.request.post('/api/ppimport/jobs', {
    ...limit,
    multipart: { ...multipart, dryRun: 'true', requestId: crypto.randomUUID() }
  });
  expect(submitted.status()).toBe(202);
  let status: PpImportJobStatus = await submitted.json();
  while (status.state === 'QUEUED' || status.state === 'RUNNING') {
    await page.waitForTimeout(2000);
    const polled = await page.request.get('/api/ppimport/jobs/' + status.id, limit);
    expect(polled.ok()).toBeTruthy();
    status = await polled.json();
  }
  expect(status.state, status.message ?? '').toBe('DONE');
  return status.report as PpImportReport;
}

async function dryRun(page: Page, source: string, count: number, commitTransfers = false, viaJob = false) {
  await loginAsFixtureUser(page, 'alledit');
  if (commitTransfers) await cleanup(page, true);
  const file = { name: path.basename(source), mimeType: 'application/octet-stream', buffer: readFileSync(source) };
  const auth = await headers(page);
  const analyze = await page.request.post('/api/ppimport/analyze', { headers: auth, multipart: { file } });
  expect(analyze.ok()).toBeTruthy();
  const analysis: PpAnalysisResult = await analyze.json();
  const draft = createDraft(analysis, []);
  expect(
    draft.securities.rows.every((r) => !!r.candidate),
    JSON.stringify(analysis.securities)
  ).toBeTruthy();
  const choices = encodeMapping({
    ...draft,
    portfolios: {
      ...draft.portfolios,
      rows: draft.portfolios.rows.map((g) => ({
        ...g,
        name: commitTransfers ? transferNames[g.name === 'Depot 2' ? 0 : 1] : g.name
      }))
    },
    securities: {
      ...draft.securities,
      rows: draft.securities.rows.map((r) => ({ ...r, splitBasis: r.needsSplit ? 'ORIGINAL' : r.splitBasis }))
    },
    depots: {
      ...draft.depots,
      rows: draft.depots.rows.map((r) => ({ ...r, tradingPlatformPlan: analysis.options.plans[0].key }))
    }
  });
  const mapping = {
    name: 'mapping.json',
    mimeType: 'application/json',
    buffer: Buffer.from(JSON.stringify(choices))
  };
  const started = Date.now();
  let report: PpImportReport;
  if (viaJob) report = await jobDryRun(page, auth, { file, mapping });
  else {
    const result = await page.request.post('/api/ppimport/dryrun', {
      headers: auth,
      multipart: { file, mapping },
      timeout: 600000
    });
    expect(result.ok()).toBeTruthy();
    report = await result.json();
  }
  expect(
    report.success,
    JSON.stringify([report.findings, report.rows?.filter((r) => r.status !== 'OK').slice(0, 3), analysis.shortfalls])
  ).toBeTruthy();
  expect(report.rows).toHaveLength(count);
  expect(report.portfolioIds).toHaveLength(0);
  if (commitTransfers) {
    expect(await imported(page, transferNames)).toHaveLength(0);
    try {
      const verification = report.verification;
      if (!verification) throw new Error('Dry run returned no receipt');
      const rejected = await page.request.post('/api/ppimport/import', { headers: auth, multipart: { file, mapping } });
      expect(rejected.ok()).toBeFalsy();
      expect(await imported(page, transferNames)).toHaveLength(0);
      const saved = await page.request.post('/api/ppimport/import', {
        headers: auth,
        multipart: { file, mapping, verification }
      });
      expect(saved.ok()).toBeTruthy();
      const result: PpImportReport = await saved.json();
      expect(result.success, JSON.stringify(result)).toBeTruthy();
      const portfolios = await imported(page, transferNames);
      expect(portfolios).toHaveLength(2);
      // Optional local verification while the imported transactions and their hold rows still exist.
      if (process.env['PP_E2E_DB_PASSWORD']) {
        const checker = path.resolve('../scripts/check-hold-tables.mjs');
        const output = execFileSync(
          process.execPath,
          [
            '--input-type=module',
            '-e',
            "import {pathToFileURL} from 'node:url'; process.argv.push('--user=grafioschtrader_t','--database=grafioschtrader_t','--password='+process.env.PP_E2E_DB_PASSWORD); await import(pathToFileURL(process.argv[1]).href);",
            checker
          ],
          { encoding: 'utf8' }
        );
        await test.info().attach('hold tables', { body: output, contentType: 'text/plain' });
      }
      const expected = JSON.parse(readFileSync(path.join(path.dirname(fixture), 'expected.json'), 'utf8'));
      for (const portfolio of portfolios) {
        const rows = await bookings(page, portfolio.idPortfolio);
        const balance = rows.reduce((sum, t) => sum + t.cashaccountAmount, 0);
        const units = rows.reduce(
          (sum, t) =>
            sum + (t.transactionType === 'ACCUMULATE' ? 1 : t.transactionType === 'REDUCE' ? -1 : 0) * (t.units ?? 0),
          0
        );
        expect({ balance, units }).toEqual(expected[portfolio.cashaccountList[0].name]);
      }
    } finally {
      await cleanup(page, true);
    }
  }
  return Date.now() - started;
}

test('PP purchase, dividend, securities and cash transfers and sale', async ({ page, browser }) => {
  // The numbered suite normally supplies this date. A standalone e2e schema can have an empty calendar.
  const admin = await browser.newPage({ baseURL: test.info().project.use.baseURL });
  const date = '2024-01-09';
  try {
    await loginAsFixtureUser(admin, 'admin');
    const auth = await headers(admin);
    const calendar = await admin.request.get('/api/tradingdaysplus/2024', { headers: auth });
    expect(calendar.ok()).toBeTruthy();
    const missing = !(await calendar.json()).dates.includes(date);
    const change = async (add: boolean) => {
      const result = await admin.request.put('/api/tradingdaysplus', {
        headers: auth,
        data: { year: 2024, addRemoveDays: [{ date, add }] }
      });
      expect(result.ok()).toBeTruthy();
    };
    if (missing) await change(true);
    try {
      await dryRun(page, path.join(path.dirname(fixture), 'security-test.portfolio'), 6, true);
    } finally {
      if (missing) await change(false);
    }
  } finally {
    await admin.close();
  }
});

if (process.env['PP_BENCHMARK']) {
  // Local grafioschtrader_t, 2026-12-16: 359,028 ms including rollback as one request. Timing is diagnostic, not a
  // threshold; the job endpoints keep every request below the 60-second read timeout of a proxy.
  test('PP 5000 rows', async ({ page }) => {
    test.setTimeout(900000);
    console.log(
      'Duration ms',
      await dryRun(page, path.join(path.dirname(fixture), 'benchmark.portfolio'), 5000, false, true)
    );
  });
}
