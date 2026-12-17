import { expect, type Page } from '@playwright/test';
import type { PpImportReport } from '../src/app/ppimport/model/pp-analysis-result';
import type { PpImportJobStatus } from '../src/app/ppimport/model/pp-import-job';

/**
 * Wait for the background check or import the page starts next and return its report. The page submits the job and
 * polls it; the poll answering a finished job carries the report. Call it before the click that starts the job.
 * @param page Page running the import view.
 * @param dryRun Whether the awaited job is a check.
 * @returns Report of the finished job.
 */
export async function jobReport(page: Page, dryRun: boolean): Promise<PpImportReport> {
  const response = await page.waitForResponse(
    async (r) => {
      if (!/\/ppimport\/jobs(\/|$)/.test(new URL(r.url()).pathname) || !r.ok()) return false;
      const status = (await r.json()) as PpImportJobStatus;
      return status.dryRun === dryRun && (status.state === 'DONE' || status.state === 'FAILED');
    },
    { timeout: 180_000 }
  );
  const status = (await response.json()) as PpImportJobStatus;
  expect(status.state, status.message ?? '').toBe('DONE');
  expect(status.completed).toBe(status.total);
  return status.report as PpImportReport;
}
