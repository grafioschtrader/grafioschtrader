import { expect, Locator, Page, test } from '@playwright/test';

import { openContextMenu, openGenericConnectorView } from './generic-connector.helpers';
import { loginAsFixtureUser } from './helpers';

/**
 * The option of a generic connector that forbids sending its prices over GTNet. Withdrawing it switches sending off
 * for the instruments using the connector, and both the exchange table and the security dialog offer it no longer.
 *
 * Needs the 'fuw' connector of `200-create-generic-connector` and a security of the seed data that uses it for its
 * history. The spec sets its starting state itself and restores the permission and the flags at the end.
 */

const SHORT_ID = 'fuw';
const ID_CONNECTOR = 'gt.datafeed.' + SHORT_ID;
const OTHER_CONNECTOR = 'gt.datafeed.bxswiss';
const SECURITY_PATH = '/api/security/gtnetexchange';
const CONNECTOR_PATH = '/api/genericconnector';

interface ApiSecurity {
  idSecuritycurrency: number;
  name: string;
  idConnectorHistory: string | null;
  idConnectorIntra: string | null;
  gtNetHistoricalSend: boolean;
  gtNetLastpriceSend: boolean;
}

async function headers(page: Page): Promise<{ [key: string]: string }> {
  return { 'x-auth-token': (await page.evaluate(() => sessionStorage.getItem('jwt')))! };
}

async function readSecurity(page: Page): Promise<ApiSecurity> {
  const response = await page.request.get(`${SECURITY_PATH}?activeOnly=true`, { headers: await headers(page) });
  expect(response.ok(), await response.text()).toBeTruthy();
  const rows = (await response.json()).securitiescurrenciesList as ApiSecurity[];
  const row = rows.find((r) => r.idConnectorHistory === ID_CONNECTOR && r.idConnectorIntra === ID_CONNECTOR);
  expect(row, `an active security using ${ID_CONNECTOR}`).toBeTruthy();
  return row!;
}

async function send(page: Page, security: ApiSecurity, on: boolean) {
  return page.request.post(`${SECURITY_PATH}/batch`, {
    headers: await headers(page),
    data: [{ ...security, gtNetHistoricalSend: on, gtNetLastpriceSend: on }]
  });
}

async function readConnector(page: Page): Promise<any> {
  const response = await page.request.get(CONNECTOR_PATH, { headers: await headers(page) });
  expect(response.ok(), await response.text()).toBeTruthy();
  return ((await response.json()) as any[]).find((connector) => connector.shortId === SHORT_ID);
}

/** Restores the permission and clears the send flags, whatever state a previous run left. */
async function restore(page: Page): Promise<void> {
  const connector = await readConnector(page);
  if (!connector.gtNetSendAllowed) {
    const response = await page.request.put(CONNECTOR_PATH, {
      headers: await headers(page),
      data: { ...connector, gtNetSendAllowed: true }
    });
    expect(response.ok(), await response.text()).toBeTruthy();
  }
  expect((await send(page, await readSecurity(page), false)).ok()).toBeTruthy();
}

function sendBoxes(dialog: Locator): Locator[] {
  return ['gtNetHistoricalSend', 'gtNetLastpriceSend'].map((id) => dialog.locator(`input#${id}`));
}

async function chooseConnector(dialog: Locator, field: string, idConnector: string): Promise<void> {
  const select = dialog.locator(`select#${field}`);
  const value = await select
    .locator('option')
    .evaluateAll(
      (options, id) => options.map((o) => (o as HTMLOptionElement).value).find((v) => v.endsWith(id)),
      idConnector
    );
  await select.selectOption(value!);
}

test.describe.serial('GTNet permission of a generic connector', () => {
  test('withdrawing it switches sending off for the instruments using it', async ({ page }) => {
    await loginAsFixtureUser(page, 'admin');
    await restore(page);
    const allowed = await send(page, await readSecurity(page), true);
    expect(allowed.ok(), await allowed.text()).toBeTruthy();

    await openGenericConnectorView(page);
    const { readableName } = await readConnector(page);
    const select = page.locator('select#idGenericConnector');
    const option = select.locator('option', { hasText: readableName }).first();
    await option.waitFor({ state: 'attached' });
    await select.selectOption((await option.getAttribute('value'))!);
    await page.locator('generic-connector-def-detail').waitFor({ state: 'visible' });
    const menu = await openContextMenu(page);
    await menu
      .getByText(/(Edit|bearbeiten)/i)
      .first()
      .click();
    const dialog = page.locator('.p-dialog');
    const permission = dialog.locator('input#gtNetSendAllowed');
    await expect(dialog.locator('button[type="submit"]')).toBeEnabled({ timeout: 15_000 });
    await expect(permission).toBeChecked();
    await permission.setChecked(false);
    const [saved] = await Promise.all([
      page.waitForResponse((r) => r.url().endsWith(CONNECTOR_PATH) && r.request().method() === 'PUT'),
      dialog.locator('button[type="submit"]').click()
    ]);
    expect(saved.ok(), await saved.text()).toBeTruthy();

    const security = await readSecurity(page);
    expect([security.gtNetHistoricalSend, security.gtNetLastpriceSend]).toEqual([false, false]);
    const refused = await send(page, security, true);
    expect(refused.ok()).toBeFalsy();
    expect(await refused.text()).toContain(readableName);
  });

  test('locks the send options in the exchange table and in the security dialog', async ({ page }) => {
    await loginAsFixtureUser(page, 'admin');
    const security = await readSecurity(page);
    await page.goto('/mainview/gtnetexchange');
    const container = page.locator('.data-container-full').first();
    await expect(container.locator('tbody tr').first()).toBeVisible({ timeout: 15_000 });
    await container.locator('input.w-full').first().pressSequentially(security.name);
    const row = container.locator('tbody tr', { hasText: security.name }).first();
    await expect(row).toBeVisible();
    // Column order: receive intraday, receive history, send intraday, send history
    const boxes = row.locator('td p-checkbox input');
    await expect(boxes.nth(1)).toBeEnabled();
    await expect(boxes.nth(2)).toBeDisabled();
    await expect(boxes.nth(3)).toBeDisabled();

    await row.locator('td', { hasText: security.name }).first().click();
    await row.locator('td', { hasText: security.name }).first().click({ button: 'right' });
    await page
      .locator('[role="menu"]:visible')
      .getByText(/(Edit|bearbeiten)/i)
      .first()
      .click();
    const dialog = page.locator('.p-dialog');
    await expect(dialog.locator('input#name')).toHaveValue(security.name, { timeout: 15_000 });
    const expectLocked = async (locked: boolean) => {
      for (const box of sendBoxes(dialog)) {
        await expect(box).not.toBeChecked();
        await (locked ? expect(box).toBeDisabled() : expect(box).toBeEnabled());
      }
    };
    await expectLocked(true);
    await chooseConnector(dialog, 'idConnectorHistory', OTHER_CONNECTOR);
    await expectLocked(true);
    await chooseConnector(dialog, 'idConnectorIntra', OTHER_CONNECTOR);
    await expectLocked(false);
    for (const box of sendBoxes(dialog)) await box.setChecked(true);
    await chooseConnector(dialog, 'idConnectorHistory', ID_CONNECTOR);
    await expectLocked(true);
    await chooseConnector(dialog, 'idConnectorHistory', OTHER_CONNECTOR);
    for (const box of sendBoxes(dialog)) await expect(box).toBeChecked();
  });

  test('restores the permission for the specs that follow', async ({ page }) => {
    await loginAsFixtureUser(page, 'admin');
    await restore(page);
    expect((await readConnector(page)).gtNetSendAllowed).toBe(true);
  });
});
