import { expect, Locator, Page, test } from '@playwright/test';
import { openContextMenu } from './generic-connector.helpers';
import { loginAsFixtureUser } from './helpers';

/**
 * The rights on an import template follow from its template group. A user with limits proposes a template for the group
 * of another user with limits, who accepts it.
 */
const OWNER = 'limit1';
const REQUESTER = 'limit2';
const GROUP = 'E2E template rights';
const PURPOSE = 'Proposed template';
const NOTE_REQUEST = 'This document is not covered yet';
const NOTE_ACCEPT = 'Thank you, accepted';
const TEXT = [
  'TRANSACTION RECEIPT',
  '{transType|P|N} Reference: GT-00000000',
  'Date {date|P} Time {time|P}',
  'Sample Security Inc ISIN: {isin|P}',
  'Settlement currency {cac|SL|N}',
  'Charge CHF {ta|SL|N}',
  '[END]',
  'transType=FINANCE_COST|Financing',
  'dateFormat=dd.MM.yyyy',
  'timeFormat=HH:mm:ss',
  "overRuleSeparators=All<'|.>"
].join('\n');

const RX = {
  create: /^\s*(Create|Erstellen)\s+(Import template|Importvorlage)\s*(\.\.\.)?\s*$/i,
  edit: /^(Bearbeiten|Edit)\b/i,
  save: /^(Speichern|Save)$/i,
  saveChangeRequest: /^(Daten.nderungsantrag speichern|Save data change request)$/i,
  onlyProposed: /only takes effect once the request is accepted|wirkt erst, wenn der Wunsch angenommen ist/i,
  newRecord: /^\s*(New record|Neuer Datensatz)\s*$/,
  accepted: /^\s*(Akzeptiert|Accepted)\s*$/i,
  yourRequests: /^(Ihre Daten.nderungsw.nsche|Your data change requests)$/i
};

interface Template {
  idTransactionImportTemplate: number;
  templatePurpose: string;
}

test.use({ actionTimeout: 10_000, viewport: { width: 1400, height: 1800 } });

async function login(page: Page, nickname: string): Promise<void> {
  await page.goto('/login');
  await page.evaluate(() => sessionStorage.clear());
  await loginAsFixtureUser(page, nickname);
}

/** Sends a request as the logged in user and returns the parsed answer. */
async function api<T>(page: Page, method: string, path: string, data?: unknown): Promise<T> {
  const token = await page.evaluate(() => sessionStorage.getItem('jwt'));
  const response = await page.request.fetch(`/api/${path}`, { method, data, headers: { 'x-auth-token': token! } });
  const text = await response.text();
  expect(response.ok(), `${method} ${path}: ${response.status()} ${text}`).toBeTruthy();
  return (text ? JSON.parse(text) : undefined) as T;
}

function readTemplates(page: Page, idGroup: number): Promise<Template[]> {
  return api(page, 'GET', `importtransactiontemplate/importtransactionplatform/${idGroup}?excludeTemplate=false`);
}

/** Leaves the group of the owner without templates. The group is kept, because its creation has a small daily limit. */
async function resetGroup(page: Page): Promise<number> {
  const groups = await api<{ idTransactionImportPlatform: number; name: string }[]>(
    page,
    'GET',
    'importtransactionplatform'
  );
  const group =
    groups.find((candidate) => candidate.name === GROUP) ??
    (await api<{ idTransactionImportPlatform: number }>(page, 'POST', 'importtransactionplatform', { name: GROUP }));
  for (const template of await readTemplates(page, group.idTransactionImportPlatform)) {
    await api(page, 'DELETE', `importtransactiontemplate/${template.idTransactionImportTemplate}`);
  }
  return group.idTransactionImportPlatform;
}

async function deleteOwnProposals(page: Page): Promise<void> {
  const proposals = await api<{ idProposeRequest: number; noteRequest: string }[]>(page, 'GET', 'proposechangeentity');
  for (const proposal of proposals.filter((candidate) => candidate.noteRequest === NOTE_REQUEST)) {
    await api(page, 'DELETE', `proposechangeentity/${proposal.idProposeRequest}`);
  }
}

async function openGroup(page: Page, idGroup: number): Promise<void> {
  await page
    .locator('.p-tree-node-content', { hasText: /Base Data|Basisdaten/i })
    .first()
    .dblclick();
  await page
    .locator('.p-tree-node-content', { hasText: /Import template set|Import Vorlagengruppe/i })
    .first()
    .click();
  const select = page.locator('select#idTransactionImportPlatform');
  await expect(select.locator('option', { hasText: GROUP })).toHaveCount(1);
  await select.selectOption(String(idGroup));
}

function proposalRow(page: Page): Locator {
  return page.locator('configurable-table tbody tr').filter({ hasText: NOTE_REQUEST }).first();
}

test('a template for the group of another user exists only after its owner accepts it', async ({ page }) => {
  await login(page, OWNER);
  const idGroup = await resetGroup(page);

  await login(page, REQUESTER);
  await deleteOwnProposals(page);
  await openGroup(page, idGroup);
  await (await openContextMenu(page)).getByText(RX.create).first().click();
  const editor = page.locator('import-transaction-edit-template .p-dialog');
  await expect(editor).toContainText(GROUP);
  await expect(editor.locator('select#templateLanguage option[value="en"]')).toHaveCount(1);
  await editor.locator('input#templatePurpose').fill(PURPOSE);
  await editor.locator('select#templateCategory').selectOption('BUY_SELL_INSTRUMENT');
  await editor.locator('select#templateFormatType').selectOption('PDF');
  const date = editor.locator('#validSince input');
  await date.click();
  await expect(date).toBeFocused();
  // Day and month are equal, so the text means the same in every locale of the fixture users
  const separator = (await date.getAttribute('placeholder'))?.replace(/[a-z]/gi, '').charAt(0) || '.';
  await date.pressSequentially(['01', '01', '20'].join(separator), { delay: 20 });
  await date.blur();
  await editor.locator('select#templateLanguage').selectOption('en');
  await editor.locator('textarea#templateAsTxt').fill(TEXT);
  await editor.locator('textarea#noteRequest').fill(NOTE_REQUEST);
  await editor.getByRole('button', { name: RX.saveChangeRequest }).click();
  await expect(page.getByText(RX.onlyProposed)).toBeVisible();
  await expect(editor).toHaveCount(0);
  await expect(page.locator('import-transaction-template-table').getByText(PURPOSE)).toHaveCount(0);
  expect(await readTemplates(page, idGroup)).toHaveLength(0);

  await login(page, OWNER);
  await page.goto('/mainview/proposeChangeTabMenu/proposerequestforyou');
  const row = proposalRow(page);
  await expect(row).toBeVisible();
  await expect(row.locator('td').last()).toHaveText(RX.newRecord);
  await row.click();
  await row.click({ button: 'right' });
  await page.locator('[role="menu"]:visible').getByRole('menuitem', { name: RX.edit }).click();
  await expect(editor).toContainText(GROUP);
  await expect(editor.locator('input#templatePurpose')).toHaveValue(PURPOSE);
  await expect(editor.locator('select#templateLanguage')).toHaveValue('en');
  await expect(editor.locator('textarea#templateAsTxt')).toHaveValue(TEXT);
  await expect(editor.locator('textarea#noteRequest')).toHaveValue(NOTE_REQUEST);
  await editor.locator('textarea#noteAcceptReject').fill(NOTE_ACCEPT);
  await editor.getByRole('button', { name: RX.save }).click();
  await expect(editor).toHaveCount(0);
  await expect(proposalRow(page)).toHaveCount(0);
  expect((await readTemplates(page, idGroup)).map((template) => template.templatePurpose)).toEqual([PURPOSE]);

  await login(page, REQUESTER);
  await page.goto('/mainview/proposeChangeTabMenu');
  await page.getByRole('tab', { name: RX.yourRequests }).click();
  await expect(proposalRow(page)).toContainText(NOTE_ACCEPT);
  await expect(proposalRow(page).locator('td').nth(2)).toHaveText(RX.accepted);
  await expect(proposalRow(page).locator('td').last()).toHaveText(RX.newRecord);
});
