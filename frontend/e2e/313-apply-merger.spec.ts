import { expect, Page, test } from '@playwright/test';
import { loginAsFixtureUser } from './helpers';
import { findMerger, mergers, readRows } from './merger.helpers';
import {
  authHeaders,
  getSecurityActionTree,
  openContextMenu,
  openSecurityActions,
  reverseActiveApplication,
  showSecurityActionRow
} from './security-action.helpers';

interface Account {
  idSecuritycashAccount: number;
  name: string;
}
interface Portfolio {
  name: string;
  securityaccountList: Account[];
  cashaccountList: Account[];
}
interface Booking {
  idTransaction: number;
  idSecurityaccount: number;
  idSecurityActionApp?: number;
  security?: { isin: string };
  cashaccount: Account;
  cashaccountAmount: number;
  units: number;
  transactionType: string;
  note: string;
}

test.use({ viewport: { width: 1800, height: 1200 }, timezoneId: 'Europe/Zurich' });

for (const fixture of mergers) {
  test(`apply and reverse the merger of ${fixture.parentIsin} in ${fixture.securityAccount}`, async ({ page }) => {
    test.setTimeout(540_000);
    await loginAsFixtureUser(page, fixture.nickname);
    const headers = await authHeaders(page);
    const tree = await getSecurityActionTree(page);
    const previous = findMerger(tree, fixture);
    if (previous)
      await reverseActiveApplication(page, previous, tree.appliedByCurrentTenant[previous.idSecurityAction]);
    for (const old of (await transactions(page)).filter((t) => t.note === fixture.note)) {
      const removed = await page.request.delete('/api/transaction/' + old.idTransaction, { headers });
      expect(removed.ok(), await removed.text()).toBeTruthy();
    }

    const portfolio = (await readRows<Portfolio>(page, '/api/portfolio/tenant')).find(
      (p) => p.name === fixture.portfolio
    );
    const depot = portfolio?.securityaccountList.find((a) => a.name === fixture.securityAccount);
    const cash = portfolio?.cashaccountList.find((a) => a.name === fixture.cashAccount);
    const security = (
      await readRows<{ currency: string }>(page, '/api/security/search?isin=' + fixture.parentIsin)
    ).find((s) => s.currency === fixture.parentCurrency);
    if (!depot || !cash || !security) throw new Error('Missing portfolio accounts or security from spec 308');
    const purchase = await page.request.post('/api/transaction', {
      headers,
      data: {
        idSecurityaccount: depot.idSecuritycashAccount,
        cashaccount: cash,
        security,
        transactionType: 'ACCUMULATE',
        units: fixture.units,
        quotation: fixture.quotation,
        cashaccountAmount: -fixture.units * fixture.quotation,
        transactionTime: fixture.purchaseDate + 'T00:00:00',
        note: fixture.note
      }
    });
    expect(purchase.ok(), await purchase.text()).toBeTruthy();
    const action = findMerger(await getSecurityActionTree(page), fixture);
    if (!action) throw new Error('No merger from spec 308 for the entitled tenant');
    const path = '/api/securityaction/' + action.idSecurityAction;
    // The history job for Salesforce can still be queued behind the price updates of the other fixtures.
    await expect
      .poll(async () => (await page.request.get(path + '/merger/preview', { headers })).status(), {
        timeout: 480000,
        intervals: [3000]
      })
      .toBe(200);
    await openSecurityActions(page);
    const row = await showSecurityActionRow(page, action);
    const menu = await openContextMenu(page, row);
    await menu.getByRole('menuitem', { name: /^(Apply merger|Fusion anwenden)/ }).click();
    const dialog = page.locator('merger-apply-dialog .p-dialog');
    const decision = dialog
      .locator('merger-preview-table tbody tr')
      .filter({ hasText: fixture.securityAccount })
      .locator('select');
    await expect(decision).toHaveValue('BOOK');
    await expect(decision.locator('option[value=LINK]')).toHaveCount(0);
    await decision.selectOption('SKIP');
    await decision.selectOption('BOOK');
    const applied = page.waitForResponse((r) => new URL(r.url()).pathname === path + '/merger/apply');
    await dialog.locator('button[type=submit]').click();
    const response = await applied;
    expect(response.ok(), await response.text()).toBeTruthy();
    const application = await response.json();
    expect(application).toMatchObject({ bookedAccounts: 1, skippedAccounts: 0 });
    await expect(dialog).toBeHidden();
    await expect(row).toContainText(/Applied|Angewendet/);
    const legs = (await transactions(page)).filter((t) => t.idSecurityActionApp === application.idSecurityActionApp);
    expect(legs).toHaveLength(3);
    for (const leg of legs) {
      expect(leg.idSecurityaccount).toBe(depot.idSecuritycashAccount);
      expect(leg.cashaccount.idSecuritycashAccount).toBe(cash.idSecuritycashAccount);
    }
    // 100 Slack shares yield 7.76 Salesforce shares, of which 0.76 are sold for USD 240 each.
    const successors = legs.filter((t) => t.security?.isin === fixture.isinNew);
    expect(successors.reduce((n, t) => n + (t.transactionType === 'ACCUMULATE' ? t.units : -t.units), 0)).toBeCloseTo(
      7,
      8
    );
    const fraction = successors.find((t) => t.transactionType === 'REDUCE');
    expect(fraction?.cashaccountAmount).toBeCloseTo(182.4, 2);
    expect(legs.filter((t) => t !== fraction).reduce((sum, t) => sum + t.cashaccountAmount, 0)).toBeCloseTo(2679, 2);

    const reverseMenu = await openContextMenu(page, row);
    await reverseMenu.getByRole('menuitem', { name: /^(Reverse merger|Fusion rückgängig machen)/ }).click();
    const reversed = page.waitForResponse((r) => new URL(r.url()).pathname === path + '/reverse');
    await page
      .locator('.p-confirmdialog')
      .getByRole('button', { name: /^(Yes|Ja)$/ })
      .click();
    const undo = await reversed;
    expect(undo.ok(), await undo.text()).toBeTruthy();
    await expect(row).toContainText(/Reversed|Rückgängig gemacht/);
    const remaining = await transactions(page);
    expect(remaining.filter((t) => legs.some((leg) => leg.idTransaction === t.idTransaction))).toHaveLength(0);
    expect(remaining.find((t) => t.note === fixture.note)?.units).toBe(fixture.units);
  });
}

function transactions(page: Page): Promise<Booking[]> {
  return readRows<Booking>(page, '/api/transaction');
}
