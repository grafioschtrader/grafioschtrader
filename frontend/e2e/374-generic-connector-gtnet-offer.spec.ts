import { expect, Page, test } from '@playwright/test';

import { openContextMenu, openGenericConnectorView } from './generic-connector.helpers';
import { loginAsFixtureUser } from './helpers';

/**
 * An administrator offers the definition of a generic connector to the GTNet peers: the dialog shows what is sent, the
 * detail view names the state, a change by another user ends the offer, and it can be withdrawn.
 *
 * Needs the 'fuw' connector of `200-create-generic-connector`, one of whose endpoints has delivered data. The spec
 * sets its starting state itself and leaves the connector as it was.
 *
 * Whether an endpoint has delivered data depends on the price updates running in the background. The hint to unused
 * endpoints is therefore checked with a fixed list in the answer; the rest of the preview is the one of the backend.
 */

const SHORT_ID = 'fuw';
const CONNECTOR_PATH = '/api/genericconnector';
const UNUSED_ENDPOINT = 'FS_HISTORY/SECURITY';
const OFFER = /^(Offer definition over GTNet|Definition über GTNet anbieten)/;
const WITHDRAW = /^(Withdraw definition from GTNet|Angebot der Definition über GTNet zurückziehen)/;

async function headers(page: Page): Promise<{ [key: string]: string }> {
  return { 'x-auth-token': (await page.evaluate(() => sessionStorage.getItem('jwt')))! };
}

async function readConnector(page: Page): Promise<any> {
  const response = await page.request.get(CONNECTOR_PATH, { headers: await headers(page) });
  expect(response.ok(), await response.text()).toBeTruthy();
  return ((await response.json()) as any[]).find((connector) => connector.shortId === SHORT_ID);
}

async function withdraw(page: Page): Promise<void> {
  const { idGenericConnector } = await readConnector(page);
  const response = await page.request.post(`${CONNECTOR_PATH}/${idGenericConnector}/gtnetoffer`, {
    headers: await headers(page),
    data: { offered: false }
  });
  expect(response.ok(), await response.text()).toBeTruthy();
}

async function selectConnector(page: Page): Promise<void> {
  await openGenericConnectorView(page);
  const select = page.locator('select#idGenericConnector');
  const option = select.locator('option', { hasText: (await readConnector(page)).readableName }).first();
  await option.waitFor({ state: 'attached' });
  await select.selectOption((await option.getAttribute('value'))!);
  await page.locator('generic-connector-def-detail').waitFor({ state: 'visible' });
}

test.describe.serial('Offering a generic connector over GTNet', () => {
  test('an administrator sees what is sent, offers it and withdraws it', async ({ page }) => {
    await loginAsFixtureUser(page, 'admin');
    await withdraw(page);
    await page.route(`**${CONNECTOR_PATH}/*/gtnetoffer`, async (route) => {
      if (route.request().method() !== 'GET') return route.fallback();
      const response = await route.fetch();
      await route.fulfill({ response, json: { ...(await response.json()), endpointsNotUsed: [UNUSED_ENDPOINT] } });
    });
    await selectConnector(page);
    const detail = page.locator('generic-connector-def-detail');
    await expect(detail).toContainText(/\b(own|eigene)\b/);

    await (await openContextMenu(page)).getByText(OFFER).click();
    const dialog = page.locator('.p-dialog');
    const content = dialog.locator('generic-connector-definition pre').first();
    await expect(content).toContainText(`"shortId": "${SHORT_ID}"`);
    await expect(content).toContainText('"urlTemplate"');
    await expect(content).not.toContainText('readableName');
    await expect(dialog).toContainText(UNUSED_ENDPOINT);
    const confirmation = dialog.locator('input#valuesConfirmed');
    if (await confirmation.count()) {
      await expect(dialog.getByRole('button', { name: /^(Offer|Anbieten)$/ })).toBeDisabled();
      await confirmation.check();
    }
    await dialog.getByRole('button', { name: /^(Offer|Anbieten)$/ }).click();
    await expect(dialog).toBeHidden();
    await expect(detail).toContainText(/\b(offered|angeboten)\b/);
    expect((await readConnector(page)).gtNetDefState).toBe('OFFERED');

    await (await openContextMenu(page)).getByText(WITHDRAW).click();
    await expect(detail).toContainText(/\b(own|eigene)\b/);
    expect((await readConnector(page)).gtNetDefState).toBe('OWN');
  });

  test('a user who is not an administrator finds no such menu and ends the offer by a change', async ({
    browser,
    page
  }) => {
    await loginAsFixtureUser(page, 'admin');
    const { idGenericConnector } = await readConnector(page);
    const path = `${CONNECTOR_PATH}/${idGenericConnector}/gtnetoffer`;
    const preview = await (await page.request.get(path, { headers: await headers(page) })).json();
    const offered = await page.request.post(path, {
      headers: await headers(page),
      data: { offered: true, fingerprint: preview.fingerprint }
    });
    expect(offered.ok(), await offered.text()).toBeTruthy();

    const other = await (await browser.newContext()).newPage();
    try {
      await loginAsFixtureUser(other, 'alledit');
      await selectConnector(other);
      const menu = await openContextMenu(other);
      await expect(menu.getByText(OFFER)).toHaveCount(0);
      await expect(menu.getByText(WITHDRAW)).toHaveCount(0);
      const connector = await readConnector(other);
      const change = (intradayDelaySeconds: number) =>
        headers(other).then((h) =>
          other.request.put(CONNECTOR_PATH, { headers: h, data: { ...connector, intradayDelaySeconds } })
        );
      const changed = await change(connector.intradayDelaySeconds + 1);
      expect(changed.ok(), await changed.text()).toBeTruthy();
      expect((await changed.json()).gtNetDefState).toBe('OWN');
      expect((await change(connector.intradayDelaySeconds)).ok()).toBeTruthy();
    } finally {
      await other.context().close();
    }
  });
});
