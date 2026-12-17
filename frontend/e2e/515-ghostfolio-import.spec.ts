import { expect, test, type Page } from '@playwright/test';
import { execFileSync } from 'node:child_process';
import path from 'node:path';
import { readFileSync } from 'node:fs';

import type { PpAnalysisResult, PpImportReport } from '../src/app/ppimport/model/pp-analysis-result';
import { loginAsFixtureUser } from './helpers';
import { jobReport } from './pp-import-job.helpers';

const names = ['GF 515 EUR', 'GF 515 USD', 'GF 515 CHF'];
const fixture = path.resolve(
  '../backend/grafioschtrader-server/src/test/resources/testdata/ghostfolio/ghostfolio-basic.json'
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

async function imported(page: Page) {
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

async function cleanup(page: Page) {
  const portfolios = await imported(page);
  const headersForDelete = await headers(page);
  const remove = async (type: string, id: number) => {
    const response = await page.request.delete('/api/' + type + '/' + id, { headers: headersForDelete });
    expect(response.ok(), type + ' ' + id).toBeTruthy();
  };
  for (const p of portfolios) {
    expect(p.cashaccountList).toHaveLength(1);
    expect(['GF Euro', 'GF Dollar', 'Unassigned', 'Nicht zugeordnet']).toContain(p.cashaccountList[0].name);
    const rows = await bookings(page, p.idPortfolio);
    for (const row of rows.sort((a, b) => b.idTransaction - a.idTransaction))
      await remove('transaction', row.idTransaction);
  }
  for (const p of portfolios) {
    for (const a of p.cashaccountList) await remove('cashaccount', a.idSecuritycashAccount);
    for (const a of p.securityaccountList) await remove('securityaccount', a.idSecuritycashAccount);
    await remove('portfolio', p.idPortfolio);
  }
}

test('Ghostfolio upload, account funding, rollback and import', async ({ page }) => {
  const info = await page.request.get('/api/gtinfo');
  expect((await info.json()).databaseName).toBe('grafioschtrader_t');
  await loginAsFixtureUser(page, 'alledit');
  await cleanup(page);
  try {
    const data = JSON.parse(readFileSync(fixture, 'utf8'));
    data.activities = data.activities.filter((a: { id: string }) => a.id !== 'holiday');
    await page.goto('/mainview/ppimport');
    await page.locator('input[type=file]').setInputFiles({
      name: path.basename(fixture),
      mimeType: 'application/json',
      buffer: Buffer.from(JSON.stringify(data))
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

    expect(analysis.format).toBe('Ghostfolio 3.105.0');
    expect(analysis.findings.filter((f) => f.error)).toEqual([]);
    const mapping = page.locator('pp-mapping');
    await expect(page.locator('pp-analysis-table').nth(1)).toContainText('Example Bank');
    for (const [i, name] of names.entries()) await mapping.locator('[data-field=name]').nth(i).fill(name);
    const plans = mapping.locator('select[data-field=tradingPlatformPlan]');
    await expect(plans).toHaveCount(2);
    for (const plan of await plans.all()) await plan.selectOption({ index: 1 });
    const menubar = page.locator('p-menubar');
    const openMenu = async () => {
      await menubar.getByRole('menuitem', { name: /^(Edit|Bearbeiten)$/i }).click();
    };
    const check = menubar.getByRole('menuitem', { name: /probelauf starten|run import check/i });
    const listing = mapping.locator('pp-mapping-table').last().locator('tbody tr').filter({ hasText: 'CAN.L' });
    const toggle = async (label: RegExp) => {
      await listing.click({ button: 'right' });
      const refreshed = post('analyze');
      await page.locator('[role="menu"]:visible').getByRole('menuitem', { name: label }).click();
      expect((await refreshed).ok()).toBeTruthy();
    };
    await toggle(/exclude security|wertpapier ausschliessen/i);
    const reduced = jobReport(page, true);
    await openMenu();
    await check.click();
    const partial: PpImportReport = await reduced;
    expect(partial.success, JSON.stringify(partial.findings)).toBe(true);
    expect(partial.rows.filter((r) => r.status === 'EXCLUDED').map((r) => r.uuid)).toEqual(['pence']);
    await toggle(/include security|wertpapier einbeziehen/i);
    await expect(mapping.locator('section[aria-live]')).toHaveCount(0);
    const dry = jobReport(page, true);
    await openMenu();
    await check.click();
    const checked: PpImportReport = await dry;
    expect(checked.success, JSON.stringify(checked.findings)).toBe(true);

    expect(checked.verification).toBeTruthy();
    expect(checked.accounts.find((a) => a.uuid === 'e')?.completion).toMatchObject({
      fundingSum: 81,
      depositSum: 36,
      withdrawalSum: 85
    });
    expect(await imported(page)).toHaveLength(0);
    await expect(mapping.locator('section[aria-live]')).toContainText(/Dry run successful|Probelauf erfolgreich/i);
    const save = jobReport(page, false);
    await openMenu();
    await menubar.getByRole('menuitem', { name: /in neue portfolios|import into new/i }).click();
    const saved: PpImportReport = await save;
    expect(saved.success, JSON.stringify(saved.findings)).toBe(true);
    const portfolios = await imported(page);
    expect(portfolios).toHaveLength(3);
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

    for (const p of portfolios) {
      const rows = await bookings(page, p.idPortfolio);
      expect(rows.reduce((sum, t) => sum + t.cashaccountAmount, 0)).toBeCloseTo([-4, 0, 5][names.indexOf(p.name)], 6);
    }
  } finally {
    await cleanup(page);
  }
});
