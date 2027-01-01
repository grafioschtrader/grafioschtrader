import { APIResponse, expect, Locator, Page, Response, test } from '@playwright/test';
import { loginAsFixtureUser } from './helpers';
import { expectToast } from './manage-client.helpers';
import { watchlistTable } from './watchlist.helpers';

/**
 * End-of-day price views of a security that is seeded WITH its price history.
 *
 * The spec uses the watchlist 'Switzerland' created by 090-create-watchlist and adds 'Nestlé AG'
 * (CH0038863350) through the search dialog. It opens the historical prices
 * (HistoryquoteTableComponent), deletes an interior quote, and recreates it with the same values
 * through the create dialog
 * (HistoryquoteEditComponent).
 *
 * Why this instrument: nv.bat dumps the CH/US securities that have a future active_to_date and no
 * API-key connector into V2__testdata.sql *together with their historyquote rows*. Nestlé is one of
 * them (id_securitycurrency 1980, ~6700 quotes from 2000 onwards), so the data exists the moment
 * Flyway has run. Securities created through the UI from generated/securities.json are useless here:
 * saving one only enqueues a background price import that runs behind the startup price update and
 * may not have produced a single quote by the time the spec looks.
 *
 * Rights: Nestlé is shared data (id_tenant_private NULL, created by the system user), so 'alledit'
 * is not its owner — but ROLE_ALLEDIT short-circuits the ownership check in
 * UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete (backend) and
 * AuditHelper.hasRightsForEditingOrDeleteAuditable (frontend). Quotes are therefore edited and
 * deleted directly, without the propose-change flow, and ALL_EDIT is exempt from the daily
 * historyquote limit. That user runs a German UI (de-CH in users.json), therefore every text selector
 * matches DE + EN and dates are written in the de-CH short format (dd.mm.yy) both in the table cells
 * and in the date picker.
 *
 * Repeatability: the instrument is only added when missing, and delete-then-recreate is
 * idempotent — a rerun selects an interior date and repeats the cycle (the recreated
 * row carries createType ADD_MODIFIED_USER instead of CONNECTOR_CREATED, which does not change the
 * flow). Because the values are written back unchanged, the shared Nestlé series stays intact for
 * 180-correlation-matrix.spec.ts, which uses it as well. A finally block restores a missing row if
 * the UI flow fails after deletion.
 */

const LOGIN_NICKNAME = 'alledit';
const WATCHLIST_NAME = 'Switzerland';
const SECURITY_ISIN = 'CH0038863350';
/** Exact name in V2__testdata.sql; SECURITY_RX is used wherever the 'é' would have to be typed. */
const SECURITY_NAME = 'Nestlé AG';
const SECURITY_RX = /Nestl.+AG/;

/** One entry of HistoryquotesWithMissings.historyquoteList as delivered by the REST endpoint. */
interface Quote {
  idHistoryQuote: number;
  idSecuritycurrency: number;
  date: string; // yyyy-MM-dd
  close: number;
  volume: number | null;
  open: number | null;
  high: number | null;
  low: number | null;
  createType: number;
}

interface QuotesPayload {
  historyquoteList: Quote[];
}

/** Column order of HistoryquoteTableComponent: date, T, creation date, volume, O, H, L, close. */
const COL_DATE = 0;
const COL_CLOSE = 7;

const RX = {
  addExistingItem: /(Bestehendes\s+Instrument\s+hinzuf.gen|Add\s+existing\s+instrument)/i,
  addButton: /^(Hinzuf.gen|Add)$/,
  closeButton: /^(Beenden|Close)$/,
  eodTableItem: /(EOD as table|Tagesendkurse als Tabelle)/i,
  createItem: /^(Create History quote|Erstellen Historischer Kurs)\.\.\.$/,
  deleteItem: /^(Delete History quote|Löschen Historischer Kurs)$/,
  editDialogHeader: /(Historical quote for|Historischer Kurs f)/i,
  confirmYes: /^(yes|ja)$/i,
  deletedToast: /(History quote was deleted|Historischer Kurs wurde gel)/i,
  savedToast: /(History quotes was saved|Historische Kurse wurde gespeichert)/i,
  copyIsin: /(Copy ISIN|ISIN in die Zwischenablage)/i,
  entityCaption: /(History quote|Historischer Kurs)/i
};

function pad(value: number): string {
  return String(value).padStart(2, '0');
}

/** '2026-07-24' → '24.07.26' — the de-CH short date used by the table cells and the date picker. */
function toDeChDate(iso: string): string {
  const [year, month, day] = iso.split('-');
  return `${day}.${month}.${year.slice(2)}`;
}

function todayIso(): string {
  const now = new Date();
  return `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`;
}

/**
 * Keeps the newest stored date intact: BaseHistoryquoteThru.catchUpHistoryquote starts after that date.
 * Deleting the newest row lets a concurrent connector catch-up recreate it before the UI POST, causing
 * a duplicate-key error. An interior weekday remains outside that catch-up range and is legal to recreate.
 */
function interiorEligibleQuote(quotes: Quote[]): Quote {
  const today = todayIso();
  const newestDate = quotes.reduce((latest, quote) => (quote.date > latest ? quote.date : latest), '');
  const eligible = quotes
    .filter((quote) => quote.date < today && quote.date < newestDate)
    .filter((quote) => {
      const dayOfWeek = new Date(`${quote.date}T00:00:00`).getDay();
      return dayOfWeek !== 0 && dayOfWeek !== 6;
    })
    .sort((a, b) => b.date.localeCompare(a.date));
  expect(
    eligible.length,
    `no interior weekday quote of ${SECURITY_NAME} before ${today} — is V2__testdata.sql seeded?`
  ).toBeGreaterThan(0);
  return eligible[0];
}

/** Match unsuccessful writes too, so the failure contains the server's response rather than a timeout. */
async function expectSuccessfulResponse(response: Response | APIResponse): Promise<void> {
  expect(response.ok(), `${response.status()} ${response.url()}: ${await response.text()}`).toBe(true);
}

/** Preserve the shared price series even when a UI assertion fails between deletion and recreation. */
async function restoreMissingQuote(page: Page, quote: Quote): Promise<void> {
  const headers = { 'x-auth-token': (await page.evaluate(() => sessionStorage.getItem('jwt')))! };
  const response = await page.request.get(
    `/api/historyquote/securitycurrency/${quote.idSecuritycurrency}?isCurrencypair=false`,
    { headers }
  );
  await expectSuccessfulResponse(response);
  const current = (await response.json()) as QuotesPayload;
  if (!current.historyquoteList.some((row) => row.date === quote.date)) {
    const restored = await page.request.post('/api/historyquote', {
      headers,
      data: {
        idSecuritycurrency: quote.idSecuritycurrency,
        date: quote.date,
        close: quote.close,
        volume: quote.volume,
        open: quote.open,
        high: quote.high,
        low: quote.low
      }
    });
    await expectSuccessfulResponse(restored);
  }
}

/** Parses a displayed number; tolerates the de-CH group separator (a right single quote). */
function parseLocaleNumber(text: string): number {
  return parseFloat(text.replace(/[^\d.-]/g, ''));
}

/**
 * Awaits the table's own data request. The URL filter excludes the sibling endpoints
 * .../dateclose and .../forchart, which share the same path prefix.
 *
 * The status is deliberately NOT part of the matcher: a failing request would otherwise never match
 * and surface as an opaque 30 s waitForResponse timeout. Matching it and asserting afterwards puts
 * the server's own error message into the failure instead.
 */
function waitForQuotes(page: Page): Promise<QuotesPayload> {
  return page
    .waitForResponse(
      (response) =>
        /\/historyquote\/securitycurrency\/\d+(\?|$)/.test(response.url()) && response.request().method() === 'GET',
      { timeout: 30_000 }
    )
    .then(async (response) => {
      const body = await response.text();
      expect(response.ok(), `GET ${response.url()} → ${response.status()}: ${body}`).toBe(true);
      return JSON.parse(body) as QuotesPayload;
    });
}

/**
 * The table row whose date column holds the given de-CH date. The cell text is wrapped in a
 * multi-line span, and `hasText` does not normalize whitespace for a regular expression — hence the
 * explicit \s* around the anchors.
 */
function rowByDate(page: Page, deChDate: string): Locator {
  const cellText = new RegExp(`^\\s*${deChDate.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}\\s*$`);
  return page
    .locator('historyquote-table tbody tr')
    .filter({ has: page.locator('td:nth-child(1)', { hasText: cellText }) });
}

/** Selects the watchlist in the left tree and waits for its table to render. */
async function openWatchlist(page: Page): Promise<void> {
  const watchlistNode = page.getByRole('treeitem', { name: WATCHLIST_NAME, exact: true }).first();
  await watchlistNode.waitFor({ state: 'visible', timeout: 15_000 });
  await watchlistNode.click();
  await watchlistTable(page).waitFor({ state: 'visible', timeout: 15_000 });
}

/** The watchlist row of the security under test. */
function securityCell(page: Page): Locator {
  return page.locator('td').filter({ hasText: SECURITY_RX }).first();
}

/**
 * Adds the security to the open watchlist through the "Add existing instrument" search dialog,
 * searching by ISIN. The dialog stays open after the add, so it is closed explicitly.
 */
async function addSecurityByIsin(page: Page): Promise<void> {
  const container = watchlistTable(page);
  await container.click();
  await page.waitForTimeout(300);
  await container.click({ button: 'right' });

  const menu = page.locator('[role="menu"]:visible');
  await menu.waitFor({ state: 'visible', timeout: 5_000 });
  await menu.getByText(RX.addExistingItem).first().click();

  const addDialog = page.locator('watchlist-add-instrument');
  await addDialog.locator('.p-dialog').waitFor({ state: 'visible', timeout: 10_000 });

  // NOTHING may be typed before the search master data has arrived: the subscribe in
  // SecuritycurrencySearchBase.initialize() assigns the dropdown options and then calls
  // setDefaultValuesAndEnableSubmit(), which is a form.reset() — anything entered earlier is
  // silently wiped, leaving the criteria empty and Search disabled by atLeastOneFieldValidator.
  // idStockexchange is filled one line before that reset, so its options prove it already happened.
  await expect(addDialog.locator('select#idStockexchange option')).not.toHaveCount(0, { timeout: 15_000 });

  const isin = addDialog.locator('#isin');
  await isin.click();
  await isin.fill(SECURITY_ISIN);
  await isin.dispatchEvent('input');
  await addDialog.locator('button[type="submit"]').click();

  // The ISIN is matched exactly, so exactly one instrument can come back.
  const resultRows = addDialog.locator('add-instrument-table tbody tr');
  await expect(resultRows).toHaveCount(1, { timeout: 15_000 });
  await expect(resultRows.first()).toContainText(SECURITY_RX);
  await resultRows.first().locator('p-tablecheckbox').click();

  // The Add button re-disables itself once the selection is cleared, which happens in the
  // subscribe of PUT /watchlist/{id}/addSecuritycurrency.
  const add = addDialog.getByRole('button', { name: RX.addButton });
  await expect(add).toBeEnabled({ timeout: 5_000 });
  await add.click();
  await expect(add).toBeDisabled({ timeout: 15_000 });

  await addDialog.getByRole('button', { name: RX.closeButton }).click();
  await addDialog.locator('.p-dialog').waitFor({ state: 'hidden', timeout: 10_000 });
}

/**
 * Logs in, opens the watchlist and navigates to the EOD table of the security. Returns the payload
 * of the request the table issues while loading.
 */
async function openEodTable(page: Page): Promise<QuotesPayload> {
  await loginAsFixtureUser(page, LOGIN_NICKNAME);
  await openWatchlist(page);

  // Left-click first: the table binds pContextMenuRow but no [contextMenu], so a right-click alone
  // does not select the row the context menu is built from.
  const cell = securityCell(page);
  await cell.waitFor({ state: 'visible', timeout: 20_000 });
  await cell.click();
  await page.waitForTimeout(500);
  await cell.click({ button: 'right' });

  const menu = page.locator('[role="menu"]:visible');
  await menu.waitFor({ state: 'visible', timeout: 5_000 });
  const quotes = waitForQuotes(page);
  await menu.getByText(RX.eodTableItem).first().click();

  await page.waitForURL(/historyquotes/, { timeout: 15_000 });
  await page.locator('historyquote-table').waitFor({ state: 'visible', timeout: 20_000 });
  return quotes;
}

/**
 * Activates the history quote panel and opens its context menu. Without a target the caption
 * heading is used — clicking the container centre would land on a child that consumes the event.
 */
async function openTableContextMenu(page: Page, target?: Locator): Promise<Locator> {
  const clickTarget = (target ?? page.locator('historyquote-table h4')).first();
  await clickTarget.waitFor({ state: 'visible', timeout: 10_000 });
  await clickTarget.click();
  await page.waitForTimeout(400);
  await clickTarget.click({ button: 'right' });

  const menu = page.locator('[role="menu"]:visible');
  await menu.waitFor({ state: 'visible', timeout: 5_000 });
  return menu;
}

/**
 * Types a value into a p-inputNumber. Real key events are required: Optimus UI updates its model from
 * the keydown/keypress handlers, so fill() would leave the reactive form untouched. The read-back
 * assertion turns a locale or masking problem into a clear failure instead of a save error.
 */
async function typeNumber(dialog: Locator, field: string, value: number | null): Promise<void> {
  if (value === null || value === undefined) {
    return;
  }
  const input = dialog.locator(`#${field} input`).first();
  await input.click();
  await input.press('Control+a');
  await input.press('Backspace');
  await input.pressSequentially(String(value), { delay: 20 });
  await input.press('Tab');

  const shown = await input.inputValue();
  expect(parseLocaleNumber(shown), `${field}: p-inputNumber shows "${shown}" instead of ${value}`).toBeCloseTo(
    value,
    8
  );
}

test.describe.serial('historical prices of Nestlé — show, delete, recreate', () => {
  // The EOD table is rendered in the mainbottom outlet below the watchlist.
  test.use({ viewport: { width: 1600, height: 1200 } });

  test(`adds ${SECURITY_NAME} to the ${WATCHLIST_NAME} watchlist by ISIN`, async ({ page }) => {
    await loginAsFixtureUser(page, LOGIN_NICKNAME);
    await openWatchlist(page);

    // Let the watchlist table render before the skip-if-present check. The search endpoint excludes
    // instruments that are already in the watchlist, so adding twice is impossible anyway.
    await page.waitForTimeout(1500);
    if ((await securityCell(page).count()) === 0) {
      await addSecurityByIsin(page);
    }

    await expect(securityCell(page)).toBeVisible({ timeout: 15_000 });
  });

  test('shows the historical prices in the history quote table', async ({ page }) => {
    const payload = await openEodTable(page);
    const quotes = payload.historyquoteList;
    expect(
      quotes.length,
      `${SECURITY_NAME} has no EOD data — is V2__testdata.sql seeded in grafioschtrader_t?`
    ).toBeGreaterThan(0);

    const caption = page.locator('historyquote-table h4');
    await expect(caption).toContainText(RX.entityCaption);

    // The ISIN stands above the table and its button copies it.
    const table = page.locator('historyquote-table');
    await expect(table).toContainText(`ISIN: ${SECURITY_ISIN}`);
    await page.context().grantPermissions(['clipboard-read']);
    await table.getByRole('button', { name: RX.copyIsin }).click();
    await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe(SECURITY_ISIN);
    await expect(caption).toContainText(SECURITY_RX);
    await expect(page.locator('historyquote-quality')).toBeVisible();

    // Default sort is date descending, so the newest quote is on the first page.
    const newest = [...quotes].sort((a, b) => b.date.localeCompare(a.date))[0];
    const newestRow = rowByDate(page, toDeChDate(newest.date));
    await expect(newestRow).toHaveCount(1);
    expect(parseLocaleNumber(await newestRow.locator('td').nth(COL_CLOSE).innerText())).toBeCloseTo(newest.close, 5);
    await expect(page.locator('historyquote-table tbody tr').first().locator('td').nth(COL_DATE)).toHaveText(
      toDeChDate(newest.date)
    );
  });

  test('deletes an interior quote and recreates it with the same values', async ({ page }) => {
    const payload = await openEodTable(page);
    expect(
      payload.historyquoteList.length,
      `${SECURITY_NAME} has no EOD data — is V2__testdata.sql seeded in grafioschtrader_t?`
    ).toBeGreaterThan(0);

    const before = interiorEligibleQuote(payload.historyquoteList);
    const beforeDeCh = toDeChDate(before.date);

    try {
      // --- delete ---
      const targetRow = rowByDate(page, beforeDeCh);
      await expect(targetRow).toHaveCount(1);
      const menu = await openTableContextMenu(page, targetRow.locator('td').nth(COL_DATE));

      await menu.getByText(RX.deleteItem).first().click();

      const confirmDialog = page.locator('[role="alertdialog"]:visible').first();
      await confirmDialog.waitFor({ state: 'visible', timeout: 10_000 });
      const [afterDelete] = await Promise.all([
        waitForQuotes(page),
        page
          .waitForResponse(
            (response) =>
              new URL(response.url()).pathname === `/api/historyquote/${before.idHistoryQuote}` &&
              response.request().method() === 'DELETE',
            { timeout: 20_000 }
          )
          .then(expectSuccessfulResponse),
        confirmDialog.getByRole('button', { name: RX.confirmYes }).first().click()
      ]);
      await expectToast(page, RX.deletedToast);
      // Background catch-up may append newer dates; only the target row belongs to this assertion.
      expect(afterDelete.historyquoteList.some((quote) => quote.date === before.date)).toBe(false);
      await expect(rowByDate(page, beforeDeCh)).toHaveCount(0);

      // --- recreate with the identical values ---
      const createMenu = await openTableContextMenu(page);
      await createMenu.getByText(RX.createItem).first().click();

      const dialog = page.locator('.p-dialog').filter({ hasText: RX.editDialogHeader }).first();
      await dialog.waitFor({ state: 'visible', timeout: 10_000 });
      await expect(dialog).toContainText(SECURITY_RX);

      // The date picker ignores input events without a preceding keydown, so type it key by key.
      const dateInput = dialog.locator('#date input').first();
      await dateInput.click();
      await dateInput.pressSequentially(beforeDeCh, { delay: 20 });
      await dateInput.blur();
      await expect(dateInput).toHaveValue(beforeDeCh);

      await typeNumber(dialog, 'volume', before.volume);
      await typeNumber(dialog, 'open', before.open);
      await typeNumber(dialog, 'high', before.high);
      await typeNumber(dialog, 'low', before.low);
      await typeNumber(dialog, 'close', before.close);

      const [afterCreate] = await Promise.all([
        waitForQuotes(page),
        page
          .waitForResponse(
            (response) =>
              /\/historyquote$/.test(new URL(response.url()).pathname) && response.request().method() === 'POST',
            { timeout: 20_000 }
          )
          .then(expectSuccessfulResponse),
        dialog.locator('button[type="submit"]').click()
      ]);
      await expectToast(page, RX.savedToast);
      await dialog.waitFor({ state: 'hidden', timeout: 15_000 });

      const recreated = afterCreate.historyquoteList.find((quote) => quote.date === before.date);
      expect(recreated, `the quote of ${before.date} was not recreated`).toBeTruthy();
      expect(recreated.close).toBeCloseTo(before.close, 8);
      expect(recreated.volume).toBe(before.volume);
      for (const field of ['open', 'high', 'low'] as const) {
        if (before[field] === null) {
          expect(recreated[field]).toBeNull();
        } else {
          expect(recreated[field]).toBeCloseTo(before[field], 8);
        }
      }
      await expect(rowByDate(page, beforeDeCh)).toHaveCount(1);
    } finally {
      await restoreMissingQuote(page, before);
    }
  });

  test('keeps a decimal point typed before the view is refreshed', async ({ page }) => {
    await loginAsFixtureUser(page, LOGIN_NICKNAME);
    await openEodTable(page);
    const menu = await openTableContextMenu(page);
    await menu.getByText(RX.createItem).first().click();
    const dialog = page.locator('.p-dialog').filter({ hasText: RX.editDialogHeader }).first();
    await expect(dialog.locator('#date input').first()).toBeFocused();
    const input = dialog.locator('#close input').first();
    await input.click();
    // '6' and '.' arrive in one task, as they do when the browser is busy; nothing is saved.
    for (const keys of ['8', '6.', '6', '4']) {
      await input.evaluate((element, characters) => {
        for (const key of characters) {
          const charCode = key.charCodeAt(0);
          const init = { key, charCode, keyCode: charCode, bubbles: true, cancelable: true };
          element.dispatchEvent(new KeyboardEvent('keydown', init));
          element.dispatchEvent(new KeyboardEvent('keypress', init));
        }
        // Two frames let Angular refresh the view before the next keys
        return new Promise<void>((resolve) => requestAnimationFrame(() => requestAnimationFrame(() => resolve())));
      }, keys);
    }
    await expect(input).toHaveValue('86.64');
  });
});
