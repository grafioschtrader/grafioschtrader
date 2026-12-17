import { HttpErrorResponse } from '@angular/common/http';
import type { PpImportReport } from './pp-analysis-result';

/**
 * Background check or import as polled from the server.
 * JSON of the backend DTO PpImportJobStatus.
 */
export interface PpImportJobStatus {
  /** Opaque random identifier. */
  id: string;
  /** DONE and FAILED are terminal. */
  state: 'QUEUED' | 'RUNNING' | 'DONE' | 'FAILED';
  /** Whether the job is a check. */
  dryRun: boolean;
  /** Source bookings saved so far. */
  completed: number;
  /** Planned source bookings, zero until the writes begin. */
  total: number;
  /** Result, present only in state DONE. */
  report: PpImportReport | null;
  /** Localized reason of a failure without report. */
  message: string | null;
}

/** Raised instead of a toast when the server could not be reached, so the view can explain what that means. */
export class PpJobConnectionError extends Error {
  constructor() {
    super('PP import job unreachable');
  }
}

/**
 * Whether a failed request says nothing about the job: no answer at all, or a gateway that gave up waiting.
 * @param error Failure of an HTTP request.
 * @returns True when the job may still exist on the server.
 */
export function isConnectionFailure(error: unknown): boolean {
  return error instanceof HttpErrorResponse && [0, 502, 503, 504].includes(error.status);
}

/**
 * @param status Polled job, or null for a job the server no longer knows.
 * @returns True when polling must stop.
 */
export function isFinished(status: PpImportJobStatus | null): boolean {
  return !status || status.state === 'DONE' || status.state === 'FAILED';
}

/**
 * Wait before the next poll; longer after repeated connection failures, at most ten seconds.
 * @param failures Consecutive failed polls.
 * @returns Delay in milliseconds.
 */
export function pollDelay(failures: number): number {
  return Math.min(10000, 1000 * 2 ** Math.max(0, failures));
}
