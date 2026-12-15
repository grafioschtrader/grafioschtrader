import { Component, computed, effect, input, untracked } from '@angular/core';
import type { SectorContribution } from '../../entities/view/sector.allocation';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TranslateValue } from '../../lib/datashowbase/column.config';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppSettings } from '../../shared/app.settings';
import { sectorContributionRows } from '../model/sector.allocation.display';

/**
 * The positions behind one row of the sector allocation: account value, leverage, exposure, weight in the row and
 * attributed amount, with the origin of the distribution — composition kind, sector assignment of the contributing sleeve, the
 * taxonomy of the provider and, for a proxy, the security whose composition stands in. Below a macro group each
 * contribution also names its original sector.
 */
@Component({
  selector: 'sector-contribution-table',
  template: `
    <configurable-table
      [data]="rows()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="rowKey"
      [customSortFn]="customSorter"
      [multiSortMeta]="multiSortMeta"
      [valueGetterFn]="valueGetter"
      [contextMenuEnabled]="false"
      [scrollable]="false"
      [baseLocale]="baseLocale" />
  `,
  imports: [ConfigurableTableComponent]
})
export class SectorContributionTableComponent extends TableConfigBase {
  readonly contributions = input.required<SectorContribution[]>();
  /** Main currency of the report. */
  readonly currency = input.required<string>();
  /** Shows the original sector of each contribution, for a row of a macro group. */
  readonly showSector = input(false);

  readonly rows = computed(() => sectorContributionRows(this.contributions()));

  constructor() {
    super();
    this.addColumn(DataType.String, 'name', 'NAME', true, false, { width: 220 });
    this.addColumnFeqH(DataType.String, 'sector', false, false, { translateValues: TranslateValue.NORMAL });
    this.addColumn(DataType.Numeric, 'accountValueSecurityMC', 'VALUE_SECURITY', true, false, {
      templateName: 'greenRed'
    });
    this.addColumnFeqH(DataType.NumericRaw, 'leverageFactor', true, true);
    this.addColumn(DataType.Numeric, 'exposure', 'EXPOSURE', true, false, { templateName: 'greenRed' });
    this.addColumn(DataType.Numeric, 'weightPercentage', 'WEIGHT', true, false, {
      headerSuffix: '%',
      maxFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION,
      templateName: 'greenRed'
    });
    this.addColumn(DataType.Numeric, 'amount', 'AMOUNT', true, false, { templateName: 'greenRed' });
    this.addColumnFeqH(DataType.String, 'compositionKind', true, true, { translateValues: TranslateValue.NORMAL });
    this.addColumnFeqH(DataType.String, 'sectorAssignment', true, true, { translateValues: TranslateValue.NORMAL });
    this.addColumn(DataType.String, 'taxonomy', 'SECTOR_TAXONOMY', false, true, {
      translateValues: TranslateValue.NORMAL
    });
    this.addColumn(DataType.String, 'source', 'SECTOR_SOURCE', false, true, { translateValues: TranslateValue.NORMAL });
    this.addColumn(DataType.String, 'proxyName', 'PROXY', true, true);
    this.addColumn(DataType.DateString, 'asOfDate', 'SECTOR_AS_OF_DATE', true, true);
    this.addColumnFeqH(DataType.Boolean, 'replicationUnconfirmed', true, true, { templateName: 'check' });
    this.multiSortMeta.push({ field: 'amount', order: -1 });
    this.prepareTableAndTranslate();
    effect(() => {
      const rows = this.rows();
      const currency = this.currency();
      const showSector = this.showSector();
      untracked(() => {
        this.requireColumnConfigByField('sector').visible = showSector;
        ['accountValueSecurityMC', 'exposure', 'amount'].forEach((field) => {
          const column = this.requireColumnConfigByField(field);
          column.headerSuffix = currency;
          column.fixedCurrency = currency;
        });
        this.prepareTableAndTranslate();
        this.createTranslatedValueStore(rows);
      });
    });
  }
}
