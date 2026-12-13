import { Component, computed, effect, inject, input, untracked } from '@angular/core';
import type { LookThrough } from '../../entities/view/look.through';
import { ColumnConfig, ColumnGroupConfig, TranslateValue } from '../../lib/datashowbase/column.config';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppSettings } from '../../shared/app.settings';
import { InstrumentLogoService } from '../../shared/securitycurrency/instrument-logo.service';
import { LookThroughDisplayRow, lookThroughRows } from '../model/look.through.display';
import { LookThroughIssueTableComponent } from './look-through-issue-table.component';
import { LookThroughSourceTableComponent } from './look-through-source-table.component';

/**
 * Companies of the look-through by their total, the net short block after the ranked companies, then the rows that
 * close the amounts on the denominator in the footer. A row expands to the positions it is held through and, for a
 * company of several share classes, to each share class with its own sector.
 */
@Component({
  selector: 'look-through-company-table',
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
      [expandable]="true"
      [canExpandFn]="canExpand"
      [expandedRowTemplate]="details"
      [footerValueFn]="footerValue"
      footerCellClass="row-total"
      [baseLocale]="baseLocale">
      <ng-template #iconCell let-value="value">
        @if (value) {
          <img class="watchlist-logo-preview" [src]="value" width="36" height="16" alt="" />
        }
      </ng-template>
    </configurable-table>
    <ng-template #details let-row>
      @if (row.sources.length > 0) {
        <look-through-source-table [sources]="row.sources" [currency]="lookThrough().currency" />
      }
      @if (row.issues.length > 0) {
        <look-through-issue-table [issues]="row.issues" [currency]="lookThrough().currency" />
      }
    </ng-template>
  `,
  imports: [ConfigurableTableComponent, LookThroughSourceTableComponent, LookThroughIssueTableComponent]
})
export class LookThroughCompanyTableComponent extends TableConfigBase {
  readonly lookThrough = input.required<LookThrough>();

  private readonly instrumentLogoService = inject(InstrumentLogoService);

  /** Display rows; a stored logo that arrives later raises the revision of the logo service and renews them. */
  readonly rows = computed<LookThroughDisplayRow[]>(() => {
    this.instrumentLogoService.revision();
    return lookThroughRows(this.lookThrough(), (ref) => this.instrumentLogoService.getLogoUrl(ref));
  });

  readonly canExpand = (row: LookThroughDisplayRow): boolean => row.sources.length > 0 || row.issues.length > 0;

  /** The denominator closes the amounts; the shares close on 100 % only for a positive denominator. */
  readonly footerValue = (field: ColumnConfig): string =>
    this.getValueColumnTotal(
      field,
      0,
      {
        amount: this.lookThrough().denominator,
        percentage: this.lookThrough().denominator > 0 ? 100 : null
      },
      null
    );

  constructor() {
    super();
    this.addColumnFeqH(DataType.NumericInteger, 'rank', true, false, { width: 40 });
    this.addColumn(DataType.String, 'logoUrl', 'LOGO', true, true, { width: 56, templateName: 'icon' });
    this.addColumnFeqH(DataType.String, 'name', true, false, {
      width: 220,
      columnGroupConfigs: [new ColumnGroupConfig(null, 'GRAND_TOTAL')]
    });
    this.addColumnFeqH(DataType.String, 'rowType', true, true, { translateValues: TranslateValue.NORMAL });
    this.addColumnFeqH(DataType.String, 'isin', true, true, { width: 100 });
    this.addColumn(DataType.String, 'sector', 'ECONOMIC_SECTOR', true, true, {
      translateValues: TranslateValue.NORMAL
    });
    this.addColumnFeqH(DataType.Boolean, 'mixedSectors', true, true, { templateName: 'check' });
    this.addColumnFeqH(DataType.String, 'countryCode', true, true, { width: 50 });
    this.addColumnFeqH(DataType.NumericInteger, 'sourceCount', true, true);
    this.addColumnFeqH(DataType.Numeric, 'direct', true, true, { templateName: 'greenRed' });
    this.addColumnFeqH(DataType.Numeric, 'throughFunds', true, true, { templateName: 'greenRed' });
    this.addColumnFeqH(DataType.Numeric, 'amount', true, false, {
      templateName: 'greenRed',
      columnGroupConfigs: [new ColumnGroupConfig('amount')]
    });
    this.addColumn(DataType.Numeric, 'percentage', 'SHARE_OF_TOTAL_PERCENTAGE', true, false, {
      maxFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION,
      templateName: 'greenRed',
      columnGroupConfigs: [new ColumnGroupConfig('percentage')]
    });
    this.addColumnFeqH(DataType.Boolean, 'netShort', true, true, { templateName: 'check' });
    this.prepareTableAndTranslate();
    effect(() => {
      const currency = this.lookThrough().currency;
      const rows = this.rows();
      untracked(() => {
        ['direct', 'throughFunds', 'amount'].forEach((field) => {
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
