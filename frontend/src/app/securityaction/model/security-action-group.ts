import { Security } from '../../entities/security';
import { SecurityAction } from './security-action.model';

/** The actions of one original security, that is the security before its first recorded ISIN change. */
export interface SecurityActionGroup {
  /** Identifies the original security, stable over a reload */
  key: string;
  /** Actions of the security and of its successors by ISIN change, the oldest first */
  actions: SecurityAction[];
  /** ISIN before the first ISIN change */
  isinOriginal: string | null;
  /** Latest ISIN change, whose successor is the present security; null when the ISIN never changed */
  latestIsinChange: SecurityAction | null;
}

/** Progress of an action for the own tenant, as the status column shows it. */
export type SecurityActionStatus = 'APPLICATION_OPEN' | 'REVERSED' | 'APPLIED' | 'NOT_AFFECTED';

/** The instrument an action starts from; the ISIN only stands in for an action without a stored instrument. */
function oldKey(action: SecurityAction): string {
  return String(action.securityOld?.idSecuritycurrency ?? action.isinOld);
}

function successorKey(action: SecurityAction): string | null {
  const successor = action.securityNew;
  return successor != null && 'idSecuritycurrency' in successor && successor.idSecuritycurrency != null
    ? String(successor.idSecuritycurrency)
    : null;
}

/**
 * The security a further action would start from: the stored successor of an ISIN change or merger, otherwise the
 * security the action itself started from.
 *
 * @param action - The recorded action
 * @returns The security, null when the action names no stored instrument
 */
export function securityAfter(action: SecurityAction): Security | null {
  return action.actionType !== 'SPIN_OFF' && successorKey(action) != null
    ? (action.securityNew as Security)
    : action.securityOld;
}

/**
 * Assigns every action to the original security it goes back to. Only an ISIN change continues a security: a spin-off
 * or merger belongs to the security it starts from, and its target begins a group of its own. Otherwise an action after
 * a merger could belong to two original securities.
 *
 * @param actions - The actions in any order
 * @returns One group per original security, in the order in which the actions name them
 */
export function groupByOriginalSecurity(actions: SecurityAction[]): SecurityActionGroup[] {
  const isinChangeTo = new Map<string, SecurityAction>();
  for (const action of actions) {
    const key = action.actionType === 'ISIN_CHANGE' ? successorKey(action) : null;
    if (key != null) {
      isinChangeTo.set(key, action);
    }
  }
  const byOriginal = new Map<string, SecurityAction[]>();
  for (const action of actions) {
    const visited = new Set<string>();
    let key = oldKey(action);
    for (let previous = isinChangeTo.get(key); previous && !visited.has(key); previous = isinChangeTo.get(key)) {
      visited.add(key);
      key = oldKey(previous);
    }
    byOriginal.set(key, [...(byOriginal.get(key) ?? []), action]);
  }
  return [...byOriginal].map(([key, members]) => {
    const sorted = members.sort((a, b) => a.actionDate.localeCompare(b.actionDate));
    return {
      key,
      actions: sorted,
      isinOriginal: sorted.find((action) => oldKey(action) === key)?.isinOld ?? sorted[0].isinOld,
      latestIsinChange: sorted.filter((action) => action.actionType === 'ISIN_CHANGE').at(-1) ?? null
    };
  });
}

/**
 * Status of a whole group. An action still to be applied comes first, so that a collapsed group does not hide it.
 *
 * @param statuses - The status of every action of the group
 * @returns The status to show on the group row
 */
export function statusOfGroup(statuses: SecurityActionStatus[]): SecurityActionStatus {
  const order: SecurityActionStatus[] = ['APPLICATION_OPEN', 'REVERSED', 'APPLIED'];
  return order.find((status) => statuses.includes(status)) ?? 'NOT_AFFECTED';
}
