import type { TranslateService } from '@ngx-translate/core';
import type { SecurityActionResearchOffer, SecurityActionResearchRun } from './security-action-hint';

/**
 * Tells what a research with a language model costs and passes on, for the dialog that confirms its start.
 *
 * @param translateService - Translates the texts
 * @param offer - The offer of the server
 * @param name - Name of the instrument
 * @param costKey - Text with the purpose and the largest number of calls
 * @param checkKey - Text on how to treat the result
 * @returns The paragraphs, separated by empty lines
 */
export function describeResearchOffer(
  translateService: TranslateService,
  offer: SecurityActionResearchOffer,
  name: string,
  costKey: string,
  checkKey: string
): string {
  const text = (key: string, values?: object): string => translateService.instant(key, values);
  const list = (keys: string[]): string => keys.map((key) => text(key)).join(', ');
  return [
    text(costKey, { name, calls: offer.maxModelCalls, tenant: offer.payingTenant, searches: offer.maxSearches }),
    text('SECURITY_ACTION_RESEARCH_PROVIDERS', { providers: offer.providers.join(', ') }),
    text('SECURITY_ACTION_RESEARCH_DATA', { search: list(offer.searchFields), model: list(offer.modelFields) }),
    text(checkKey)
  ].join('<br><br>');
}

/**
 * Tells in a table cell how far the researches of an entry are.
 *
 * @param translateService - Translates the texts
 * @param outcomeKey - Text key of the outcome of the latest finished research, empty without one
 * @param run - State of the latest research while it waits or runs or after it failed
 * @returns The outcome followed by the state, empty when there was no research
 */
export function describeResearchProgress(
  translateService: TranslateService,
  outcomeKey: string | null | undefined,
  run: { state?: SecurityActionResearchRun['state']; messageKey?: string | null } | null | undefined
): string {
  const outcome = outcomeKey ? translateService.instant(outcomeKey) : '';
  if (!run?.state) {
    return outcome;
  }
  const state = translateService.instant('SECURITY_ACTION_RESEARCH_' + run.state);
  const reason = run.messageKey ? ': ' + translateService.instant(run.messageKey) : '';
  return (outcome ? outcome + ', ' : '') + state + reason;
}
