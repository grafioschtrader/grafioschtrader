import { describe, expect, it } from 'vitest';
import { SpinOffCandidate, SpinOffDecision, SpinOffPreviewAccount } from './security-action.model';
import { withDecisionsOf } from './spin-off-decision';

const purchase = { idTransaction: 7 } as SpinOffCandidate;

function account(id: number, decision: SpinOffDecision, linked: SpinOffCandidate[] = []): SpinOffPreviewAccount {
  return { idSecurityaccount: id, decision, linked } as unknown as SpinOffPreviewAccount;
}

describe('decisions carried over to a preview loaded again', () => {
  it('keeps the choice of the user and takes the proposal for a new account', () => {
    const fresh = [account(1, 'LINK', [purchase]), account(2, 'BOOK'), account(3, 'BOOK')];
    const kept = withDecisionsOf(fresh, [account(1, 'SKIP', [purchase]), account(2, 'SKIP')]);
    expect(kept.map((row) => row.decision)).toEqual(['SKIP', 'SKIP', 'BOOK']);
  });

  it('drops a link whose bookings are no longer recognized', () => {
    const fresh = [account(1, 'SKIP'), account(2, 'LINK', [purchase])];
    const kept = withDecisionsOf(fresh, [account(1, 'LINK', [purchase]), account(2, 'LINK', [purchase])]);
    expect(kept.map((row) => row.decision)).toEqual(['SKIP', 'LINK']);
  });
});
