import { expect, Page, test } from '@playwright/test';

import { loginAsFixtureUser } from './helpers';
import {
  ApiSecurityActionTreeData,
  applySpinOff,
  authHeaders,
  findSpinOff,
  getSecurityActionTree,
  loadE2ESpinOffApplications,
  openSecurityActions,
  reverseActiveApplication,
  SpinOffApplyFixture,
  spinOffPreviewStatus
} from './security-action.helpers';

/**
 * Applies the spin-offs recorded by 307 for the tenant of testdata/spin_off_apply.json. General Electric: GE HealthCare
 * on 2023-01-04 (3 : 1) and GE Vernova on 2024-04-02 (4 : 1) on 300 GE bought on 2022-12-01; because the provider splits
 * of Yahoo on both dates are dropped, the entitlement stays 300 parent units and the tenant receives 100 and 75 units.
 * Vivendi: one spin-off on 2024-12-16 into Canal+ (GBP), Havas and Louis Hachette Group (EUR), each 1 : 1, on 350
 * Vivendi booked on the EUR account, with 25 EUR tax withheld on Havas. A previous run is undone first: the
 * applications are reversed, newest first, and the purchase and the deposit with the fixture note are deleted, which
 * the entitlement protection allows only after the reversals.
 */
const APPLICATIONS = loadE2ESpinOffApplications();

/** The parent as the security search returns it; the purchase sends it back unchanged. */
interface ApiSecurity {
  idSecuritycurrency: number;
  isin: string;
  currency: string;
}

/**
 * How long the preview may stay refused because the parent refresh, enqueued by 307, has not run yet. The refresh itself
 * takes seconds, but the single-threaded background worker executes it only after the jobs ahead of it, and in a full
 * roundtrip the price update of all instruments that 210 schedules becomes due at about this point and holds the queue
 * for several minutes.
 */
const PARENT_REFRESH_TIMEOUT = 480_000;

interface ApiNamedAccount {
  idSecuritycashAccount: number;
  name: string;
}

interface ApiPortfolio {
  name: string;
  securityaccountList?: ApiNamedAccount[];
  cashaccountList?: (ApiNamedAccount & Record<string, unknown>)[];
}

interface ApiTransaction {
  idTransaction: number;
  idSecurityaccount: number | null;
  transactionType: string;
  units: number | null;
  note: string | null;
  cashaccountAmount: number;
  taxCost: number | null;
  securityActionRole?: string | null;
  security?: { idSecuritycurrency: number; isin: string; currency: string } | null;
}

for (const fixture of APPLICATIONS) {
  test.describe.serial(`apply spin-offs of ${fixture.parentIsin} for ${fixture.nickname}`, () => {
    test.use({ viewport: { width: 1600, height: 1200 }, timezoneId: 'Europe/Zurich' });

    test(`the tenant applies the spin-offs on ${fixture.units} parent units`, async ({ page }) => {
      test.setTimeout(PARENT_REFRESH_TIMEOUT + 300_000);
      await loginAsFixtureUser(page, fixture.nickname);
      await openSecurityActions(page);

      // A tenant sees only the spin-offs it is entitled to, so before the purchase only those of an earlier run
      const findActions = (data: ApiSecurityActionTreeData) =>
        fixture.spinOffs.map((spinOff) =>
          findSpinOff(data, {
            actionDate: spinOff.actionDate,
            parentIsin: fixture.parentIsin,
            parentCurrency: fixture.parentCurrency
          })
        );
      let tree = await getSecurityActionTree(page);

      await test.step('cleanup of an earlier run', async () => {
        for (const action of [...findActions(tree)].reverse()) {
          if (action) {
            await reverseActiveApplication(page, action, tree.appliedByCurrentTenant[action.idSecurityAction]);
          }
        }
        // The purchase before the deposit, so the cash account never turns negative
        const ownBookings = (await tenantTransactions(page))
          .filter((t) => t.note === fixture.note)
          .sort((a, b) => Number(a.transactionType === 'DEPOSIT') - Number(b.transactionType === 'DEPOSIT'));
        for (const booking of ownBookings) {
          const deleted = await page.request.delete(`/api/transaction/${booking.idTransaction}`, {
            headers: await authHeaders(page),
            failOnStatusCode: false
          });
          expect(deleted.ok(), `deleting the set-up booking: ${await deleted.text()}`).toBeTruthy();
        }
      });

      const accountId = await createEntitlementPurchase(page, fixture, await findParent(page, fixture));
      tree = await getSecurityActionTree(page);
      const actions = findActions(tree).map((action, index) => {
        const actionDate = fixture.spinOffs[index].actionDate;
        expect(action, `spin-off ${fixture.parentIsin} on ${actionDate} recorded by 307`).toBeDefined();
        return action!;
      });

      await test.step('wait until the parent refresh has decided the history bases', async () => {
        for (const action of actions) {
          await expect
            .poll(() => spinOffPreviewStatus(page, action), {
              message: `preview of the spin-off on ${action.actionDate}; 400 while SPIN_OFF_PARENT_REFRESH is queued`,
              timeout: PARENT_REFRESH_TIMEOUT,
              intervals: [2_000]
            })
            .toBe(200);
        }
      });

      await page.reload();
      await openSecurityActions(page);
      for (const [index, action] of actions.entries()) {
        const application = await applySpinOff(page, action, fixture.securityAccount, fixture.spinOffs[index]);
        expect(application.bookedAccounts, 'booked accounts').toBe(1);
      }

      tree = await getSecurityActionTree(page);
      for (const action of actions) {
        const stored = tree.systemActions.find((a) => a.idSecurityAction === action.idSecurityAction);
        expect(stored?.appliedCount ?? 0, 'applied count').toBeGreaterThanOrEqual(1);
        expect(tree.appliedByCurrentTenant[action.idSecurityAction]?.reversed, 'active application').toBe(false);
      }
      const transactions = (await tenantTransactions(page)).filter((t) => t.idSecurityaccount === accountId);
      // A sale and a repurchase of the parent and one purchase per target in every application
      const legs = transactions.filter((t) => t.securityActionRole && actionOfLeg(t, fixture));
      const roles = legs.map((t) => t.securityActionRole);
      const targetCount = fixture.spinOffs.reduce((sum, spinOff) => sum + spinOff.targets.length, 0);
      expect(
        roles.filter((r) => r === 'SPIN_OFF_SALE'),
        'parent sales'
      ).toHaveLength(fixture.spinOffs.length);
      expect(
        roles.filter((r) => r === 'SPIN_OFF_REPURCHASE'),
        'parent repurchases'
      ).toHaveLength(fixture.spinOffs.length);
      expect(
        roles.filter((r) => r === 'SPIN_OFF_CHILD'),
        'target purchases'
      ).toHaveLength(targetCount);
      expect(units(transactions, fixture.parentIsin), 'parent units at the end').toBeCloseTo(fixture.units, 8);
      const targets = fixture.spinOffs.flatMap((spinOff) => spinOff.targets);
      for (const target of targets) {
        expect(units(transactions, target.isin), `units of ${target.isin}`).toBeCloseTo(target.units, 8);
      }
      // The legs are cash neutral except for the withheld tax, which the bank charged to the account
      const withheld = targets.reduce((sum, target) => sum + (target.taxAmount ?? 0), 0);
      expect(
        legs.reduce((sum, t) => sum + t.cashaccountAmount, 0),
        'cash account amount of all legs'
      ).toBeCloseTo(-withheld, 2);
      for (const target of targets.filter((t) => t.taxAmount != null)) {
        const leg = legs.find((t) => t.security?.isin === target.isin && t.securityActionRole === 'SPIN_OFF_CHILD');
        expect(leg?.taxCost ?? 0, `withheld tax of ${target.isin}`).toBeGreaterThan(0);
      }
    });
  });
}

/** Whether a leg belongs to one of the spin-offs of the fixture: its parent or one of their targets. */
function actionOfLeg(t: ApiTransaction, fixture: SpinOffApplyFixture): boolean {
  const isins = new Set([
    fixture.parentIsin,
    ...fixture.spinOffs.flatMap((spinOff) => spinOff.targets.map((target) => target.isin))
  ]);
  return t.security != null && isins.has(t.security.isin);
}

/** The parent of the fixture, found by ISIN and currency through the security search. */
async function findParent(page: Page, fixture: SpinOffApplyFixture): Promise<ApiSecurity> {
  const response = await page.request.get(`/api/security/search?isin=${fixture.parentIsin}`, {
    headers: await authHeaders(page)
  });
  expect(response.ok(), `searching the parent ${fixture.parentIsin}: ${await response.text()}`).toBeTruthy();
  const parent = ((await response.json()) as ApiSecurity[]).find((s) => s.currency === fixture.parentCurrency);
  expect(parent, `parent ${fixture.parentIsin} in ${fixture.parentCurrency}`).toBeDefined();
  return parent!;
}

/** All transactions of the logged-in tenant. */
async function tenantTransactions(page: Page): Promise<ApiTransaction[]> {
  const response = await page.request.get('/api/transaction', { headers: await authHeaders(page) });
  expect(response.ok(), `loading transactions: ${await response.text()}`).toBeTruthy();
  return (await response.json()) as ApiTransaction[];
}

/** Net units of a security over the given transactions. */
function units(transactions: ApiTransaction[], isin: string): number {
  return transactions
    .filter((t) => t.security?.isin === isin)
    .reduce(
      (sum, t) =>
        sum + (t.transactionType === 'ACCUMULATE' ? 1 : t.transactionType === 'REDUCE' ? -1 : 0) * (t.units ?? 0),
      0
    );
}

/**
 * Books the entitlement purchase through REST at the stored close of the parent on the purchase date (set-up, not
 * under test) and returns the id of the securities account.
 */
async function createEntitlementPurchase(
  page: Page,
  fixture: SpinOffApplyFixture,
  parent: ApiSecurity
): Promise<number> {
  return test.step(`buy ${fixture.units} ${fixture.parentIsin} on ${fixture.purchaseDate}`, async () => {
    const headers = await authHeaders(page);
    const portfolios = await page.request.get('/api/portfolio/tenant', { headers });
    expect(portfolios.ok(), `loading portfolios: ${await portfolios.text()}`).toBeTruthy();
    const portfolio = ((await portfolios.json()) as ApiPortfolio[]).find((p) => p.name === fixture.portfolio);
    const securityAccount = portfolio?.securityaccountList?.find((a) => a.name === fixture.securityAccount);
    const cashAccount = portfolio?.cashaccountList?.find((a) => a.name === fixture.cashAccount);
    expect(securityAccount, `securities account ${fixture.securityAccount}`).toBeDefined();
    expect(cashAccount, `cash account ${fixture.cashAccount}`).toBeDefined();
    if (fixture.deposit) {
      const deposit = await page.request.post('/api/transaction', {
        headers: { ...headers, 'Content-Type': 'application/json' },
        data: {
          cashaccount: cashAccount,
          transactionType: 'DEPOSIT',
          cashaccountAmount: fixture.deposit,
          transactionTime: `${fixture.purchaseDate}T00:00:00`,
          note: fixture.note
        },
        failOnStatusCode: false
      });
      expect(deposit.ok(), `creating the set-up deposit: ${await deposit.text()}`).toBeTruthy();
    }

    const basicDate = fixture.purchaseDate.replaceAll('-', '');
    const close = await page.request.get(`/api/historyquote/${parent.idSecuritycurrency}/${basicDate}/true`, {
      headers
    });
    expect(close.ok(), `close of the parent on ${fixture.purchaseDate}: ${await close.text()}`).toBeTruthy();
    const quotation = ((await close.json()) as { close: number }).close;
    const created = await page.request.post('/api/transaction', {
      headers: { ...headers, 'Content-Type': 'application/json' },
      data: {
        idSecurityaccount: securityAccount!.idSecuritycashAccount,
        cashaccount: cashAccount,
        security: parent,
        transactionType: 'ACCUMULATE',
        units: fixture.units,
        quotation,
        cashaccountAmount: -Math.round(fixture.units * quotation * 100) / 100,
        transactionTime: `${fixture.purchaseDate}T00:00:00`,
        note: fixture.note
      },
      failOnStatusCode: false
    });
    expect(created.ok(), `creating the entitlement purchase: ${await created.text()}`).toBeTruthy();
    return securityAccount!.idSecuritycashAccount;
  });
}
