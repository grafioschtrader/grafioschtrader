import { expect, Page, test } from '@playwright/test';

import { loginAsFixtureUser } from './helpers';

/**
 * The portfolio column of the holdings reports over all portfolios and the dialog that splits a position. NVIDIA lies in
 * two portfolios, one of which has two securities accounts, and was sold in a third; ABB lies in one.
 *
 * The holdings reports are mocked, so the spec depends on no other spec and creates no data. That the server assigns the
 * units to the right account is covered by PositionAccountUnitsCollectorTest.
 */
const ID_NVIDIA = 910001;
const ID_ABB = 910002;
const ACCOUNTS = [
  { idPortfolio: 72001, portfolioName: 'Alpha', idSecurityaccount: 72011, securityaccountName: 'Depot A1', units: 60 },
  { idPortfolio: 72001, portfolioName: 'Alpha', idSecurityaccount: 72012, securityaccountName: 'Depot A2', units: 40 },
  { idPortfolio: 72002, portfolioName: 'Beta', idSecurityaccount: 72021, securityaccountName: 'Depot B', units: 240 },
  { idPortfolio: 72003, portfolioName: 'Gamma', idSecurityaccount: 72031, securityaccountName: 'Depot C', units: 0 }
];

function position(id: number, name: string, units: number, unrealized: number, accountUnits?: typeof ACCOUNTS) {
  return {
    security: {
      idSecuritycurrency: id,
      name,
      currency: 'USD',
      stockexchange: { idStockexchange: 1, noMarketValue: false },
      assetClass: { categoryType: 'EQUITIES', specialInvestmentInstrument: 'DIRECT_INVESTMENT' }
    },
    mainCurrency: 'CHF',
    units,
    closePrice: 100,
    gainLossSecurity: units,
    gainLossSecurityMC: units,
    unrealizedGainLossSecurity: unrealized,
    unrealizedGainLossSecurityMC: unrealized,
    accountValueSecurity: units * 100,
    accountValueSecurityMC: units * 80,
    accountUnits
  };
}

function report(...positions: ReturnType<typeof position>[]) {
  return {
    currency: 'CHF',
    securityPositionGroupSummaryList: [
      { currency: 'USD', currencyExchangeRate: 0.8, securityPositionSummaryList: positions }
    ]
  };
}

async function mockHoldings(page: Page): Promise<void> {
  await page.route('**/api/securityaccount/tenantsecurityaccountsummary/**', (route) =>
    route.fulfill({
      json: report(
        position(ID_ABB, 'ABB Ltd', 10, 1, [{ ...ACCOUNTS[2], units: 10 }]),
        position(ID_NVIDIA, 'NVIDIA Corporation', 340, 500, ACCOUNTS)
      )
    })
  );
  await page.route('**/api/securityaccount/*/portfoliosecurityaccountsummary/**', (route) => {
    const units = ACCOUNTS.filter((a) => route.request().url().includes(`/${a.idPortfolio}/`))
      .map((a) => a.units)
      .reduce((sum, value) => sum + value, 0);
    return route.fulfill({ json: report(position(ID_NVIDIA, 'NVIDIA Corporation', units, 10)) });
  });
  await page.route('**/api/securityaccount/*/securityaccountsummary/**', (route) => {
    const account = ACCOUNTS.find((a) => route.request().url().includes(`/${a.idSecurityaccount}/`))!;
    return route.fulfill({ json: report(position(ID_NVIDIA, 'NVIDIA Corporation', account.units, 10)) });
  });
}

test.describe('split of a position by portfolio', () => {
  test.use({ viewport: { width: 1800, height: 1000 }, actionTimeout: 15_000 });

  for (const [tab, portfolioGroup, accountGroup] of [
    [/^(Securities accounts|Depots)$/, 'currency', 'currency'],
    [/^(Assetclass with cash|Anlageklassen mit Cash)$/i, 'assetclasstypewithcash', 'assetclasstype']
  ] as const) {
    test(`the tab ${portfolioGroup} names the portfolio and splits a position`, async ({ page }) => {
      await loginAsFixtureUser(page, 'alledit');
      await mockHoldings(page);
      // The tree item spans its expanded children, so its centre lies on a securities account once portfolios exist.
      await page
        .getByRole('treeitem', { name: /^Portfolios-/ })
        .first()
        .locator(':scope > .p-tree-node-content')
        .click();
      await page.getByRole('tab', { name: tab }).click();

      await expect(page.locator('tr').filter({ hasText: 'ABB Ltd' })).toContainText('Beta');
      const split = page
        .locator('tr')
        .filter({ hasText: 'NVIDIA Corporation' })
        .getByRole('button', { name: /^2 portfolios$/i });
      const portfolioRequest = page.waitForRequest((r) =>
        r.url().includes(`/72001/portfoliosecurityaccountsummary/${portfolioGroup}?`)
      );
      await split.click();
      expect((await portfolioRequest).url()).toContain('includeClosedPosition=true');

      const dialog = page.getByRole('dialog');
      const rows = dialog.locator('tbody tr');
      await expect(rows).toHaveCount(2);
      await expect(rows.nth(0)).toContainText('Alpha');
      await expect(rows.nth(0)).toContainText('100');
      await expect(rows.nth(1)).toContainText('Beta');
      await expect(dialog.locator('tfoot')).toContainText('340');
      // Gamma sold everything: no row, but its result is part of the total
      await expect(dialog.getByText(/Gamma/)).toHaveCount(1);
      await expect(dialog.locator('p').filter({ hasText: 'Gamma' })).toBeVisible();
      await expect(dialog.getByText(/do not add up|ergeben zusammengezählt nicht/)).toBeVisible();

      const accountRequest = page.waitForRequest((r) =>
        r.url().includes(`/72012/securityaccountsummary/${accountGroup}?`)
      );
      await dialog.getByLabel(/^(Split by securities account|Nach Depots aufteilen)$/).check();
      await accountRequest;
      await expect(rows).toHaveCount(3);
      await expect(rows.nth(1)).toContainText('Depot A2');
      await page.screenshot({ path: `test-results/position-split-${portfolioGroup}.png` });
      await page.keyboard.press('Escape');
      await expect(dialog).toHaveCount(0);

      await page.getByRole('menuitem', { name: /^(View|Ansicht)$/ }).click();
      await page.getByRole('menuitem', { name: /^(Show closed positions|Zeige geschlossene Positionen)$/ }).click();
      await page.getByRole('button', { name: /^3 portfolios$/i }).click();
      await expect(rows).toHaveCount(3);
      await expect(rows.nth(2)).toContainText('Gamma');
      await expect(dialog.locator('p').filter({ hasText: 'Gamma' })).toHaveCount(0);
      await page.screenshot({ path: `test-results/position-split-closed-${portfolioGroup}.png` });
    });
  }
});
