import { describe, expect, it } from 'vitest';
import { chainAfterStep } from './pending-action-chain';
import { PendingActionChain, PendingActionStep } from './security-action.model';

const step = (idSecurityAction: number): PendingActionStep => ({ idSecurityAction }) as PendingActionStep;
const chain = (...ids: number[]): PendingActionChain => ({ steps: ids.map(step) });

describe('chain in which a tenant continues', () => {
  it('stays in the chain although another one became the first', () => {
    expect(chainAfterStep([chain(9), chain(2, 3)], [step(2), step(3)])).toBe(1);
  });

  it('continues with the first part of a chain the step divided', () => {
    expect(chainAfterStep([chain(9), chain(3), chain(2)], [step(2), step(3)])).toBe(1);
  });

  it('is over when no step of it is open any more', () => {
    expect(chainAfterStep([chain(9)], [])).toBeNull();
    expect(chainAfterStep([chain(9)], [step(2)])).toBeNull();
  });
});
