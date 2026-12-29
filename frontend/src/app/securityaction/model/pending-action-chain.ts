import { PendingActionChain, PendingActionStep } from './security-action.model';

/**
 * Finds the chain in which a tenant continues after a step. Applying a step can divide a chain, for example when the
 * parent and the target of a spin-off both changed their ISIN later, so the chain is found by any step still open.
 *
 * @param chains - The chains open now
 * @param remaining - The steps of the chain shown that were still open
 * @returns The index of the chain, null when all steps of the chain shown are applied
 */
export function chainAfterStep(chains: PendingActionChain[], remaining: PendingActionStep[]): number | null {
  const ids = new Set(remaining.map((step) => step.idSecurityAction));
  const index = chains.findIndex((chain) => chain.steps.some((step) => ids.has(step.idSecurityAction)));
  return index < 0 ? null : index;
}
