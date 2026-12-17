import { expect, Page } from '@playwright/test';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { ApiSecurityActionTreeData, authHeaders } from './security-action.helpers';

interface MergerFixture {
  createNickname: string;
  parentIsin: string;
  parentCurrency: string;
  actionDate: string;
  isinNew: string;
  successorCurrency: string;
  cashAmount: number;
  decimalRatio: number;
  fromFactor: number;
  toFactor: number;
  fractionPrice: number;
  mergerTaxTreatmentDe: string;
  nickname: string;
  portfolio: string;
  securityAccount: string;
  cashAccount: string;
  purchaseDate: string;
  units: number;
  quotation: number;
  note: string;
}

interface SecuritySeed {
  isin: string;
  currency: string;
  stockexchangeName: string;
  categoryType: string;
  specialInvestmentInstrument: string;
  subCategoryDE: string;
}

interface Assetclass {
  categoryType: string;
  specialInvestmentInstrument: string;
  subCategoryNLS: { map: { de: string } };
}

function fixtureRows<T>(name: string): T[] {
  const file = resolve(__dirname, '../../backend/grafioschtrader-server/src/test/resources/testdata', name);
  const rows = (JSON.parse(readFileSync(file, 'utf8')) as (T & { e2e: string })[]).filter((row) => row.e2e === 'e');
  if (!rows.length) throw new Error('No Playwright fixtures in ' + file);
  return rows;
}

export const mergers = fixtureRows<MergerFixture>('merger.json');

export function findMerger(tree: ApiSecurityActionTreeData, fixture: MergerFixture) {
  return tree.systemActions.find(
    (a) =>
      a.actionType === 'MERGER' &&
      a.securityOld?.isin === fixture.parentIsin &&
      a.securityOld.currency === fixture.parentCurrency
  );
}

export async function readRows<T>(page: Page, url: string): Promise<T[]> {
  const response = await page.request.get(url, { headers: await authHeaders(page) });
  expect(response.ok(), url).toBeTruthy();
  return response.json();
}

/** Reuse securities already in the database. Only the administration spec creates missing instruments. */
export async function ensureMergerSecurities(page: Page): Promise<void> {
  const exchanges = await readRows<{ name: string }>(page, '/api/stockexchange?includeNameOfCalendarIndex=false');
  const classes = await readRows<Assetclass>(page, '/api/assetclass');
  for (const {
    stockexchangeName,
    categoryType,
    specialInvestmentInstrument,
    subCategoryDE,
    e2e,
    ...security
  } of fixtureRows<SecuritySeed & { e2e: string }>('merger-securities.json')) {
    const found = await readRows<{ currency: string }>(page, '/api/security/search?isin=' + security.isin);
    if (found.some((row) => row.currency === security.currency)) continue;
    const stockexchange = exchanges.find((x) => x.name.trim() === stockexchangeName);
    const assetClass = classes.find(
      (c) =>
        c.categoryType === categoryType &&
        c.specialInvestmentInstrument === specialInvestmentInstrument &&
        c.subCategoryNLS.map.de?.trim() === subCategoryDE
    );
    expect(stockexchange, stockexchangeName).toBeDefined();
    expect(assetClass, subCategoryDE).toBeDefined();
    const saved = await page.request.post('/api/security', {
      headers: await authHeaders(page),
      data: { ...security, stockexchange, assetClass }
    });
    expect(saved.ok(), `creating ${security.isin}: ${await saved.text()}`).toBeTruthy();
  }
}
