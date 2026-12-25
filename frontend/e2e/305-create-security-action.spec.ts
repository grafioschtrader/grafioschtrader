import { expect, test } from '@playwright/test';

import { loginAsFixtureUser } from './helpers';
import {
  createIsinChange,
  expectIsinChangeMail,
  expectSecurityAction,
  findSecurityAction,
  getSecurityActionTree,
  loadE2EIsinChanges,
  openSecurityActions,
  showSecurityActionRow
} from './security-action.helpers';

const ISIN_CHANGES = loadE2EIsinChanges();

for (const fixture of ISIN_CHANGES) {
  test.describe.serial(`create ISIN change ${fixture.isinOld} -> ${fixture.isinNew}`, () => {
    test.use({ viewport: { width: 1600, height: 1200 }, timezoneId: 'Europe/Zurich' });

    test('admin creates and verifies the ISIN change and notification', async ({ page }) => {
      const credentials = await loginAsFixtureUser(page, fixture.createNickname);
      await openSecurityActions(page);

      let tree = await getSecurityActionTree(page);
      let action = findSecurityAction(tree, fixture);
      const created = !action;
      if (created) {
        await createIsinChange(page, fixture, credentials.locale ?? 'de-CH');
        tree = await getSecurityActionTree(page);
        action = findSecurityAction(tree, fixture);
      }

      expectSecurityAction(action, fixture, created ? 0 : action!.appliedCount);
      await expect(await showSecurityActionRow(page, action!)).toBeVisible({ timeout: 15_000 });
      await expectIsinChangeMail(page, fixture, 'S');
    });
  });
}
