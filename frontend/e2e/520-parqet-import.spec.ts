import { expect, test, type Page } from '@playwright/test';
import { execFileSync } from 'node:child_process';
import path from 'node:path';
import { readFileSync } from 'node:fs';

import type { PpAnalysisResult, PpImportReport } from '../src/app/ppimport/model/pp-analysis-result';
import { loginAsFixtureUser } from './helpers';
import { jobReport } from './pp-import-job.helpers';

const name = 'PQ 520';
const fixture = path.resolve('../backend/grafioschtrader-server/src/test/resources/testdata/parqet/parqet-import.csv');
const expected = JSON.parse(
  readFileSync(
    path.resolve('../backend/grafioschtrader-server/src/test/resources/testdata/parqet/expected-import.json'),
    'utf8'
  )
) as { accounts: Record<string, { balance: number; funding: number }> };

interface Account {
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

async function imported(page: Page) {
  const response = await page.request.get('/api/portfolio/tenant', { headers: await headers(page) });
  expect(response.ok()).toBeTruthy();
  return ((await response.json()) as Portfolio[]).filter((p) => p.name === name);
}

async function bookings(page: Page, id: number) {
  const response = await page.request.get('/api/transaction/portfolio/' + id, { headers: await headers(page) });
  expect(response.ok()).toBeTruthy();
  return (await response.json()) as { idTransaction: number; cashaccountAmount: number }[];
}

/** Remove a portfolio of an earlier run in reverse order: bookings, accounts, portfolio. */
async function cleanup(page: Page) {
  const portfolios = await imported(page);
  const headersForDelete = await headers(page);
  const remove = async (type: string, id: number) => {
    const response = await page.request.delete('/api/' + type + '/' + id, { headers: headersForDelete });
    expect(response.ok(), type + ' ' + id).toBeTruthy();
  };
  for (const p of portfolios) {
    const rows = await bookings(page, p.idPortfolio);
    for (const row of rows.sort((a, b) => b.idTransaction - a.idTransaction))
      await remove('transaction', row.idTransaction);
    for (const a of p.cashaccountList) await remove('cashaccount', a.idSecuritycashAccount);
    for (const a of p.securityaccountList) await remove('securityaccount', a.idSecuritycashAccount);
    await remove('portfolio', p.idPortfolio);
  }
}

/**
 * The Canal+ delivery without value is valued with GT's close of 9 January 2025 or of the ten days before. Canal+ comes
 * from the JUnit suite and its prices only from a connector download, which can leave it without any. Add one close
 * through the API then, as a user would, so the result does not depend on the provider.
 * @returns id of the added close, or null when the database already had one
 */
async function ensureDeliveryClose(page: Page): Promise<number | null> {
  const auth = await headers(page);
  const search = await page.request.get('/api/security/search?isin=FR001400T0D6', { headers: auth });
  expect(search.ok(), await search.text()).toBeTruthy();
  const listing = ((await search.json()) as { idSecuritycurrency: number; currency: string }[]).find(
    (s) => s.currency === 'GBP'
  );
  if (!listing) throw new Error('Canal+ in GBP is missing; it is created by SecurityResourceTest');
  const quotes = await page.request.get(
    `/api/historyquote/securitycurrency/${listing.idSecuritycurrency}?isCurrencypair=false`,
    { headers: auth }
  );
  expect(quotes.ok()).toBeTruthy();
  const list = ((await quotes.json()) as { historyquoteList: { date: string }[] }).historyquoteList;
  if (list.some((q) => q.date >= '2024-12-30' && q.date <= '2025-01-09')) return null;
  const created = await page.request.post('/api/historyquote', {
    headers: auth,
    data: { idSecuritycurrency: listing.idSecuritycurrency, date: '2025-01-09', close: 2 }
  });
  expect(created.ok(), await created.text()).toBeTruthy();
  return ((await created.json()) as { idHistoryQuote: number }).idHistoryQuote;
}

test('Parqet upload, open currencies, settlement accounts, dry run and import', async ({ page }) => {
  const info = await page.request.get('/api/gtinfo');
  expect((await info.json()).databaseName).toBe('grafioschtrader_t');
  await loginAsFixtureUser(page, 'alledit');
  await cleanup(page);
  let addedClose: number | null = null;
  try {
    addedClose = await ensureDeliveryClose(page);
    // The last row, a purchase on 1 January, is no trading day and would block the import.
    const lines = readFileSync(fixture, 'utf8').trimEnd().split('\n');
    expect(lines.at(-1)).toMatch(/^2025-01-01;Buy/);
    await page.goto('/mainview/ppimport');
    await page.locator('input[type=file]').setInputFiles({
      name: path.basename(fixture),
      mimeType: 'text/csv',
      buffer: Buffer.from(lines.slice(0, -1).join('\n') + '\n')
    });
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

    expect(analysis.format).toBe('Parqet CSV');
    expect(analysis.findings.filter((f) => f.error)).toEqual([]);
    expect(analysis.portfolios).toHaveLength(1);
    expect(
      analysis.securities
        .filter((s) => s.currencyOpen)
        .map((s) => s.isin)
        .sort()
    ).toEqual(['AT0000743059', 'FR001400T0D6']);
    const mapping = page.locator('pp-mapping');
    await expect(page.locator('pp-analysis-table').nth(1)).toContainText('DKB GBP');
    await mapping.locator('[data-field=name]').first().fill(name);
    const plans = mapping.locator('select[data-field=tradingPlatformPlan]');
    await expect(plans).toHaveCount(2);
    for (const plan of await plans.all()) await plan.selectOption({ index: 1 });

    const menubar = page.locator('p-menubar');
    const openMenu = async () => {
      await menubar.getByRole('menuitem', { name: /^(Edit|Bearbeiten)$/i }).click();
    };
    const dry = jobReport(page, true);
    await openMenu();
    await menubar.getByRole('menuitem', { name: /probelauf starten|run import check/i }).click();
    const checked: PpImportReport = await dry;
    expect(checked.success, JSON.stringify(checked.findings)).toBe(true);
    expect(checked.verification).toBeTruthy();
    for (const account of checked.accounts) {
      const values = expected.accounts[account.name];
      expect(values, account.name).toBeTruthy();
      expect(account.balance).toBeCloseTo(values.balance, 6);
      expect(account.completion?.fundingSum ?? 0).toBeCloseTo(values.funding, 6);
    }
    expect(await imported(page)).toHaveLength(0);
    await expect(mapping.locator('section[aria-live]')).toContainText(/Dry run successful|Probelauf erfolgreich/i);

    const save = jobReport(page, false);
    await openMenu();
    await menubar.getByRole('menuitem', { name: /in neue portfolios|import into new/i }).click();
    const saved: PpImportReport = await save;
    expect(saved.success, JSON.stringify(saved.findings)).toBe(true);
    const portfolios = await imported(page);
    expect(portfolios).toHaveLength(1);
    expect(portfolios[0].cashaccountList).toHaveLength(2);
    expect(portfolios[0].securityaccountList).toHaveLength(2);
    if (process.env['PP_E2E_DB_PASSWORD']) {
      const checker = path.resolve('../scripts/check-hold-tables.mjs');
      const output = execFileSync(
        process.execPath,
        [
          '--input-type=module',
          '-e',
          "import {pathToFileURL} from 'node:url'; if(process.env.PP_E2E_TENANT)process.argv.push('--tenant='+process.env.PP_E2E_TENANT);process.argv.push('--user=grafioschtrader_t','--database=grafioschtrader_t','--password='+process.env.PP_E2E_DB_PASSWORD); await import(pathToFileURL(process.argv[1]).href);",
          checker
        ],
        { encoding: 'utf8' }
      );
      expect(output.match(/^\s*clean\s*$/gm), output).toHaveLength(3);
      await test.info().attach('hold tables', { body: output, contentType: 'text/plain' });
    }
    const rows = await bookings(page, portfolios[0].idPortfolio);
    const total = Object.values(expected.accounts).reduce((sum, a) => sum + a.balance, 0);
    expect(rows.reduce((sum, t) => sum + t.cashaccountAmount, 0)).toBeCloseTo(total, 6);
  } finally {
    await cleanup(page);
    if (addedClose != null) {
      const removed = await page.request.delete('/api/historyquote/' + addedClose, { headers: await headers(page) });
      expect(removed.ok(), 'historyquote ' + addedClose).toBeTruthy();
    }
  }
});
