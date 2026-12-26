import { describe, expect, it } from 'vitest';
import { DataType } from './data.type';
import { InputType } from './input.type';
import { FieldConfig } from './field.config';
import { ButtonNeeds, missingInputs, needBars } from './button-needs';

const PROVIDER: ButtonNeeds = { marker: 1, fields: ['isin', 'currency', 'stockexchange', 'assetClass'] };
const PEERS: ButtonNeeds = { marker: 2, fields: [['isin', 'tickerSymbol'], 'currency'] };

const form = (values: Record<string, unknown>) => ({ value: (name: string) => values[name] });
const button = (needs: ButtonNeeds): FieldConfig => ({
  dataType: DataType.None,
  inputType: InputType.Pbutton,
  field: `button${needs.marker}`,
  needs
});

describe('button needs', () => {
  it('names every missing input, alternatives together', () => {
    expect(missingInputs(PROVIDER, form({ isin: 'US74350X2071', currency: 'USD' }))).toEqual([
      ['stockexchange'],
      ['assetClass']
    ]);
    expect(missingInputs(PEERS, form({ isin: '  ', currency: '' }))).toEqual([['isin', 'tickerSymbol'], ['currency']]);
  });

  it('accepts one of the alternatives', () => {
    expect(missingInputs(PEERS, form({ tickerSymbol: 'BITI', currency: 'USD' }))).toEqual([]);
    expect(missingInputs(PEERS, form({ isin: 'US74350X2071', currency: 'USD' }))).toEqual([]);
  });

  it('marks an input once per button and pales a bar whose alternative is filled', () => {
    const buttons = [button(PROVIDER), button(PEERS)];
    const values = form({ tickerSymbol: 'BITI' });
    expect(needBars('isin', buttons, values)).toBe('5px 0 0 0 var(--gt-need-1), 10px 0 0 0 var(--gt-need-2-pale)');
    expect(needBars('stockexchange', buttons, values)).toBe('5px 0 0 0 var(--gt-need-1)');
    expect(needBars('name', buttons, values)).toBeNull();
  });
});
