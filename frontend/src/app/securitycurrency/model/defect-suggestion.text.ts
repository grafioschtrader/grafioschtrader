import { DefectSuggestionKind, type DefectSuggestion, type SecurityActionGtnet } from './instrument-defect';

/**
 * Texts for the GTNet suggestions of the instrument defects tab, kept free of Angular so that they can be tested.
 */

/** "a:b" for a ratio other than 1:1; empty when it is 1:1 or incomplete. */
function ratio(fromFactor: number | null, toFactor: number | null): string {
  return fromFactor == null || toFactor == null || fromFactor === toFactor ? '' : ` (${fromFactor}:${toFactor})`;
}

/**
 * Describes what a security action of another instance does: the new ISIN of an ISIN change, the delivered ISINs of
 * a spin-off, each with its ratio when it is not 1:1.
 *
 * @param action the action as the other instance recorded it
 * @param translate resolves an NLS key, here the type of the action
 * @returns e.g. "ISIN change: LU0259321452 → LU1111111111 (10:1)"
 */
export function describeSecurityAction(action: SecurityActionGtnet, translate: (key: string) => string): string {
  if (action.actionType === 'SPIN_OFF') {
    const delivered = action.allotments
      .map((a) => [a.isinNew, a.currencyNew].filter((v) => !!v).join(' ') + ratio(a.fromFactor, a.toFactor))
      .join(', ');
    return `${translate('SPIN_OFF')}: ${action.isinOld} → ${delivered}`;
  }
  return (
    `${translate('ISIN_CHANGE')}: ${action.isinOld} → ${action.isinNew ?? ''}` +
    ratio(action.fromFactor, action.toFactor)
  );
}

/**
 * The text of the description column of a suggestion: the security action it offers, otherwise null, because the
 * other kinds show their values in their own columns.
 */
export function describeDefectSuggestion(
  suggestion: DefectSuggestion,
  translate: (key: string) => string
): string | null {
  return suggestion.kind === DefectSuggestionKind.SECURITY_ACTION && suggestion.securityAction
    ? describeSecurityAction(suggestion.securityAction, translate)
    : null;
}

/** The date a suggestion names: the action date of a security action or the earlier active until date. */
export function dateOfDefectSuggestion(suggestion: DefectSuggestion): string | null {
  return suggestion.securityAction?.actionDate ?? suggestion.activeToDate ?? null;
}

/**
 * The note of an adopted security action: where it came from, followed by the note of the first instance.
 *
 * @param suggestion the adopted suggestion
 * @returns e.g. "GTNet: a.example, b.example" and on the next line the note of the other instance
 */
export function noteOfAdoptedSecurityAction(suggestion: DefectSuggestion): string {
  const source = `GTNet: ${suggestion.sourceDomains.join(', ')}`;
  const note = suggestion.securityAction?.note?.trim();
  return note ? `${source}\n${note}` : source;
}
