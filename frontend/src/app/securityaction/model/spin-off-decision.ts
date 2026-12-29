import { SpinOffPreviewAccount } from './security-action.model';

/**
 * Carries the decisions of the user over to a preview loaded again. Connecting own bookings is kept only where the new
 * preview still recognizes them, because the server refuses it otherwise.
 *
 * @param accounts - The accounts of the new preview with the proposals of the server
 * @param previous - The accounts with the decisions of the user
 */
export function withDecisionsOf(
  accounts: SpinOffPreviewAccount[],
  previous: SpinOffPreviewAccount[]
): SpinOffPreviewAccount[] {
  const decisions = new Map(previous.map((row) => [row.idSecurityaccount, row.decision]));
  return accounts.map((row) => {
    const kept = decisions.get(row.idSecurityaccount);
    return kept == null || (kept === 'LINK' && !row.linked.length) ? row : { ...row, decision: kept };
  });
}
