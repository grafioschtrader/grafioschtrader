import { expect, Page, test } from '@playwright/test';
import {
  authHeaders,
  kindName,
  login,
  PEER_A_FRONTEND,
  PEER_A_OWN,
  PEER_B_FRONTEND,
  PEER_B_OWN,
  readGTNet,
  submitMessage
} from './peer.helpers';

const KIND = 'CONNECTOR_DEFINITION';
const REQUEST_CODE = 'GT_NET_DATA_REQUEST_SEL_RR_C';
const ACCEPT_RULE_PRIORITY = 52;
const SHORT_ID = 'peeroffer';
const PATH = '/api/genericconnector';
const CONNECTOR = {
  shortId: SHORT_ID,
  readableName: 'Name on peer B',
  descriptionNLS: { map: { de: 'Kurse', en: 'Prices' } },
  domainUrl: 'https://api.example.com/',
  needsApiKey: false,
  rateLimitType: 'NONE',
  intradayDelaySeconds: 900,
  supportsSecurity: true,
  supportsCurrency: false,
  needHistoryGapFiller: false,
  gbxDividerEnabled: false,
  gtNetSendAllowed: true,
  supportedCategories: 'EQUITIES',
  httpHeaders: [],
  endpoints: [
    {
      feedSupport: 'FS_HISTORY',
      instrumentType: 'SECURITY',
      urlTemplate: 'h/{ticker}',
      httpMethod: 'GET',
      responseFormat: 'JSON',
      numberFormat: 'PLAIN',
      dateFormatType: 'ISO_DATE',
      jsonDataStructure: 'ARRAY_OF_OBJECTS',
      tickerBuildStrategy: 'URL_EXTEND',
      tickerUppercase: true,
      endpointOptions: [],
      fieldMappings: [
        { targetField: 'date', sourceExpression: 'd', required: true },
        { targetField: 'close', sourceExpression: 'c', required: true }
      ]
    }
  ]
};

/**
 * Peer B offers a generic connector, and the administrator of peer A takes it over in the dialog. Trying it is left out,
 * because the provider does not exist; without an instrument on peer B there is no example either, which the dialog
 * says.
 */
test('a connector offered by one peer is taken over by the other', async ({ browser, page }) => {
  const peerBContext = await browser.newContext({ baseURL: PEER_B_FRONTEND });
  const peerB = await peerBContext.newPage();
  try {
    await login(page, PEER_A_FRONTEND);
    await login(peerB, PEER_B_FRONTEND);
    await removeConnector(page);
    await removeConnector(peerB);
    await offerConnector(peerB);
    await agree(page, peerB);

    await openOffers(page);
    const dialog = page.locator('.p-dialog:visible');
    await dialog.locator('generic-connector-peer-offer-table').getByText(SHORT_ID, { exact: true }).click();
    await expect(dialog).toContainText(/No peer names an example instrument|Keine Gegenstelle nennt ein Beispiel/);
    const form = dialog.locator('generic-connector-take-over-form');
    await expect(form.locator('#en')).toHaveValue('Prices from api.example.com');
    await form.locator('#readableName').fill('Name on peer A');
    await form.locator('button').click();
    await expect(dialog).toContainText(/is saved but inactive|ist gespeichert, aber inaktiv/);
    await expect(dialog.locator('generic-connector-peer-offer-table tbody tr', { hasText: SHORT_ID })).toContainText(
      /identical|identisch/
    );

    const stored = await readConnector(page);
    expect(stored).toMatchObject({
      readableName: 'Name on peer A',
      gtNetDefState: 'FROM_PEER',
      activated: false,
      gtNetSendAllowed: false
    });
  } finally {
    await removeConnector(page);
    await removeConnector(peerB);
    await removeAcceptRule(peerB);
    await peerBContext.close();
  }
});

async function post(page: Page, path: string, data: unknown): Promise<any> {
  const response = await page.request.post(path, { headers: await authHeaders(page), data });
  expect(response.ok(), await response.text()).toBeTruthy();
  return response.json();
}

async function offerConnector(page: Page): Promise<void> {
  const { idGenericConnector: id } = await post(page, PATH, CONNECTOR);
  await post(page, `${PATH}/activate/${id}`, null);
  await post(page, `/api/gtnet-peer-test/genericconnector/${id}/used/FS_HISTORY/SECURITY`, null);
  const preview = await page.request.get(`${PATH}/${id}/gtnetoffer`, { headers: await authHeaders(page) });
  const { fingerprint, reason } = await preview.json();
  expect(reason).toBeNull();
  await post(page, `${PATH}/${id}/gtnetoffer`, { offered: true, fingerprint });
}

/** Peer A asks for the exchange kind and peer B accepts by a rule, unless both already agreed. */
async function agree(page: Page, peerB: Page): Promise<void> {
  if (await exchangeActive(page)) return;
  await removeAcceptRule(peerB);
  await post(peerB, '/api/gtnetmessageanswer', {
    requestMsgCode: REQUEST_CODE,
    responseMsgCode: 'GT_NET_DATA_REQUEST_ACCEPT_S',
    priority: ACCEPT_RULE_PRIORITY,
    waitDaysApply: 0
  });
  await submitMessage(page, PEER_B_OWN!, REQUEST_CODE, { entityKinds: KIND });
  await expect.poll(() => exchangeActive(page), `${PEER_A_OWN} exchanges ${KIND}`).toBe(true);
}

async function exchangeActive(page: Page): Promise<boolean> {
  const state = await readGTNet(page);
  const remote = state.gnetList.find((entry: any) => entry.domainRemoteName === PEER_B_OWN);
  return (remote?.gnetEntities ?? []).some(
    (entity: any) => kindName(state, entity) === KIND && entity.gnetConfigEntity?.exchange === true
  );
}

async function openOffers(page: Page): Promise<void> {
  await page.goto(`${PEER_A_FRONTEND}/mainview/genericconnector`);
  const heading = page.locator('.data-container h4').first();
  await heading.click();
  await heading.click({ button: 'right' });
  await page
    .locator('[role="menu"]:visible')
    .getByText(/^(Generic connectors from GTNet|Generische Konnektoren aus GTNet)/)
    .click();
}

async function readConnector(page: Page): Promise<any> {
  const response = await page.request.get(PATH, { headers: await authHeaders(page) });
  expect(response.ok(), await response.text()).toBeTruthy();
  return ((await response.json()) as any[]).find((connector) => connector.shortId === SHORT_ID);
}

async function removeConnector(page: Page): Promise<void> {
  const connector = await readConnector(page);
  if (connector) {
    await page.request.delete(`${PATH}/${connector.idGenericConnector}`, { headers: await authHeaders(page) });
  }
}

async function removeAcceptRule(peerB: Page): Promise<void> {
  const headers = await authHeaders(peerB);
  const response = await peerB.request.get('/api/gtnetmessageanswer', { headers });
  if (!response.ok()) return;
  for (const rule of (await response.json()) as any[]) {
    if (rule.priority === ACCEPT_RULE_PRIORITY) {
      await peerB.request.delete(`/api/gtnetmessageanswer/${rule.idGNetMessageAnswer}`, { headers });
    }
  }
}
