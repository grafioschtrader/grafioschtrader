import { TranslateService } from '@ngx-translate/core';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { BaseSettings } from '../lib/base.settings';
import { AppHelper } from '../lib/helper/app.helper';
import { DataType } from '../lib/dynamic-form/models/data.type';
import { ColumnConfig } from '../lib/datashowbase/column.config';
import { GlobalparameterService } from '../lib/services/globalparameter.service';
import { AppSettings } from './app.settings';
import { BusinessHelper } from './helper/business.helper';

describe('percentage output precision', () => {
  const originalPrecision = AppSettings.FID_PERCENTAGE_FRACTION;

  afterEach(() => {
    AppSettings.FID_PERCENTAGE_FRACTION = originalPrecision;
    vi.unstubAllGlobals();
  });

  it('loads the application percentage precision through the existing login map', () => {
    AppSettings.FID_PERCENTAGE_FRACTION = 7;
    vi.stubGlobal('sessionStorage', { getItem: () => JSON.stringify({ FID_PERCENTAGE_FRACTION: 2 }) });
    BaseSettings.resetInterFractionLimit(AppSettings, 'precision');
    expect(AppSettings.FID_PERCENTAGE_FRACTION).toBe(2);
  });

  it.each(['en-US', 'de-DE'])('formats rounded percentages using the GT pipeline in %s', (locale) => {
    const gps = {
      getNumberFormat: () => new Intl.NumberFormat(locale, { minimumFractionDigits: 2, maximumFractionDigits: 8 }),
      getNumberFormatForPrecision: (precision: number) =>
        new Intl.NumberFormat(locale, { minimumFractionDigits: precision, maximumFractionDigits: precision }),
      getDecimalSymbol: () => (locale === 'de-DE' ? ',' : '.')
    } as GlobalparameterService;
    const field = {
      field: 'value',
      dataType: DataType.Numeric,
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION
    } as ColumnConfig;
    const value = BusinessHelper.roundNumber(0.6751 * 100, AppSettings.FID_PERCENTAGE_FRACTION);
    expect(AppHelper.getValueByPathWithField(gps, {} as TranslateService, { value }, field, 'value')).toBe(
      locale === 'de-DE' ? '67,51' : '67.51'
    );
  });

  it.each(['en-US', 'de-DE'])('cuts an unrounded percentage of 10 or more to the precision in %s', (locale) => {
    const gps = {
      getNumberFormat: () => new Intl.NumberFormat(locale, { minimumFractionDigits: 2, maximumFractionDigits: 8 }),
      getNumberFormatForPrecision: (precision: number) =>
        new Intl.NumberFormat(locale, { minimumFractionDigits: precision, maximumFractionDigits: precision }),
      getDecimalSymbol: () => (locale === 'de-DE' ? ',' : '.')
    } as GlobalparameterService;
    const field = {
      field: 'value',
      dataType: DataType.Numeric,
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION
    } as ColumnConfig;
    expect(AppHelper.getValueByPathWithField(gps, {} as TranslateService, { value: 58.86029383 }, field, 'value')).toBe(
      locale === 'de-DE' ? '58,86' : '58.86'
    );
  });
});
