import { describe, expect, it } from 'vitest';
import { DefectResearchChoice, DefectResearchTakeOver, toBankruptPreset } from './defect-research';

describe('toBankruptPreset', () => {
  const choice = (url: string): DefectResearchChoice => ({
    event: {
      event: 'INSOLVENT',
      date: '2026-09-07',
      dateKind: 'EFFECTIVE',
      evidence: [
        {
          url,
          title: 'Notice',
          retrievedAt: '2026-12-24 08:00:00',
          identifiedBy: 'ISIN',
          identifiers: { text: 'DE0005558696' },
          date: { text: '7 September 2026' },
          terms: { text: 'insolvency' }
        }
      ]
    },
    takeOver: { kind: DefectResearchTakeOver.NO_PRICE_DATA, afterEvent: false, noDataSince: '2026-10-03' }
  });

  it('leaves the first day without trading empty when the event does not end the trading', () => {
    expect(toBankruptPreset(7, choice('https://example.com/n'), 'Insolvenz')).toEqual({
      idSecuritycurrency: 7,
      noDataSince: '2026-10-03',
      noTradingSince: null,
      note: 'Insolvenz: https://example.com/n'
    });
  });

  it('cuts a note that the field could not hold', () => {
    expect(toBankruptPreset(7, choice('https://example.com/' + 'a'.repeat(200)), 'Insolvenz').note).toHaveLength(120);
  });
});
