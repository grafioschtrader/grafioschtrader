import { expect, Page, test } from '@playwright/test';
import { loginAsFixtureUser } from './helpers';
import { ensureMergerSecurities, findMerger, mergers } from './merger.helpers';
import {
  ApiSecurityAction,
  authHeaders,
  chooseSecurity,
  getSecurityActionTree,
  openContextMenu,
  openSecurityActions,
  showSecurityActionRow,
  securityActionHeading,
  typeDate,
  typeNumber
} from './security-action.helpers';

test.use({ viewport: { width: 1800, height: 1200 }, timezoneId: 'Europe/Zurich' });

for (const fixture of mergers) {
  test(`record merger of ${fixture.parentIsin} into ${fixture.isinNew}`, async ({ page }) => {
    test.setTimeout(180_000);
    const credentials = await loginAsFixtureUser(page, fixture.createNickname);
    await ensureMergerSecurities(page);
    await openSecurityActions(page);
    // Reversed applications retain a foreign key. Restore the terms in the editor on repeat runs.
    const prior = findMerger(await getSecurityActionTree(page), fixture);
    if (!prior || prior.appliedCount === 0) {
      const menu = await openContextMenu(
        page,
        prior ? await showSecurityActionRow(page, prior) : securityActionHeading(page)
      );
      await menu
        .getByRole('menuitem', {
          name: prior ? /^(Edit merger|Fusion bearbeiten)/ : /^(Create merger|Fusion erfassen)/
        })
        .click();
      const dialog = page.locator('security-action-create .p-dialog');
      await expect(dialog.locator('select#actionType')).toHaveValue('MERGER');
      if (!prior) {
        await chooseSecurity(page, dialog, 'securityOld', fixture.parentIsin, fixture.parentCurrency);
        await expect(dialog.locator('#fromFactor input')).toBeDisabled();
        await expect(dialog.locator('select#mergerTaxTreatmentDe')).toBeDisabled();
      } else {
        await expect(dialog.locator('select#actionType')).toBeDisabled();
        if (prior.isinNew)
          await expect(dialog.locator('select#successorCurrency')).toHaveValue(fixture.successorCurrency);
      }
      await dialog.locator('input#isinNew').fill(fixture.isinNew);
      await dialog.locator('select#successorCurrency').selectOption(fixture.successorCurrency);
      await typeDate(dialog, fixture.actionDate, credentials.locale ?? 'de-CH');
      await typeNumber(dialog, 'cashAmount', fixture.cashAmount);
      await typeNumber(dialog, 'decimalRatio', fixture.decimalRatio);
      await expect(dialog.locator('#fromFactor input')).toHaveValue(/^1\D?250$/);
      await expect(dialog.locator('#toFactor input')).toHaveValue('97');
      await typeNumber(dialog, 'fractionPrice', fixture.fractionPrice);
      await dialog.locator('select#mergerTaxTreatmentDe').selectOption(fixture.mergerTaxTreatmentDe);
      const path = prior ? '/api/securityaction/' + prior.idSecurityAction : '/api/securityaction';
      const saved = page.waitForResponse(
        (r) => new URL(r.url()).pathname === path && r.request().method() === (prior ? 'PUT' : 'POST')
      );
      await dialog.locator('button[type=submit]').click();
      const response = await saved;
      expect(response.ok(), await response.text()).toBeTruthy();
      await expect(dialog).toBeHidden();
    }
    const action = findMerger(await getSecurityActionTree(page), fixture);
    if (!action) throw new Error('Merger missing from security actions');
    expect(action).toMatchObject({
      isinNew: fixture.isinNew,
      actionDate: fixture.actionDate,
      cashAmount: fixture.cashAmount,
      fromFactor: fixture.fromFactor,
      toFactor: fixture.toFactor,
      fractionPrice: fixture.fractionPrice,
      mergerTaxTreatmentDe: fixture.mergerTaxTreatmentDe
    });
    const row = await showSecurityActionRow(page, action);
    await expect(row).toContainText(/26[.,]79/);
    await expect(row).toContainText(/Anteilstausch mit Barertrag|Share swap with cash income/);
    if (action.appliedCount === 0) {
      await checkCashOnlyCorrection(page, action);
    }
  });
}

/** Removing the successor must discard all share terms, including values retained by disabled controls. */
async function checkCashOnlyCorrection(page: Page, action: ApiSecurityAction): Promise<void> {
  const menu = await openContextMenu(page, await showSecurityActionRow(page, action));
  await menu.getByRole('menuitem', { name: /^(Edit merger|Fusion bearbeiten)/ }).click();
  const dialog = page.locator('security-action-create .p-dialog');
  await expect(dialog.locator('select#actionType')).toHaveValue('MERGER');
  await dialog.locator('#isinNew').clear();
  await expect(dialog.locator('#toFactor input')).toBeDisabled();
  await expect(dialog.locator('#fractionPrice input')).toBeDisabled();
  await expect(dialog.locator('#mergerTaxTreatmentDe')).toBeDisabled();
  const path = '/api/securityaction/' + action.idSecurityAction;
  const saved = page.waitForResponse((r) => new URL(r.url()).pathname === path && r.request().method() === 'PUT');
  await dialog.locator('button[type=submit]').click();
  const response = await saved;
  expect(response.ok(), await response.text()).toBeTruthy();
  try {
    expect(await response.json()).toMatchObject({
      securityNew: null,
      isinNew: null,
      fromFactor: null,
      toFactor: null,
      fractionPrice: null,
      mergerTaxTreatmentDe: null
    });
    await expect(dialog).toBeHidden();
  } finally {
    const restored = await page.request.put(path, { headers: await authHeaders(page), data: action });
    expect(restored.ok(), await restored.text()).toBeTruthy();
  }
}
