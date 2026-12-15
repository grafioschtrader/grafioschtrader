import { Component, computed, effect, inject, input, untracked } from '@angular/core';
import type { LookThrough } from '../../entities/view/look.through';
import { ColumnConfig, ColumnGroupConfig, TranslateValue } from '../../lib/datashowbase/column.config';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { FilterType } from '../../lib/datashowbase/filter.type';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppSettings } from '../../shared/app.settings';
import { InstrumentLogoService } from '../../shared/securitycurrency/instrument-logo.service';
import { LookThroughDisplayRow, LookThroughGrouping, lookThroughRows } from '../model/look.through.display';
import { LookThroughClassAmountTableComponent } from './look-through-class-amount-table.component';
import { LookThroughIssueTableComponent } from './look-through-issue-table.component';
import { LookThroughSourceTableComponent } from './look-through-source-table.component';

/**
 * Companies of the look-through either grouped by reporting asset class or totalled per company across all classes,
 * with the net short block after the ranked companies and the closing rows completing the denominator in the footer.
 * A row expands to its asset-class breakdown (or other classes), its contributing positions, and its grouped equity
 * issues and bond issuers. A fund portfolio easily holds thousands of companies, so the list is paged and can be
 * filtered by name, ISIN, asset class, row type, sector and country; the footer keeps the totals of the whole list.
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
      [hasFilter]="true"
      [paginator]="true"
      [rows]="rowsPerPage ?? 20"
      (pageChange)="onPage($event)"
      [baseLocale]="baseLocale">
      <ng-template #iconCell let-value="value">
        @if (value) {
          <img class="watchlist-logo-preview" [src]="value" width="36" height="16" alt="" />
        }
      </ng-template>
    </configurable-table>
    <ng-template #details let-row>
      @if (row.classAmounts.length > 0) {
        <look-through-class-amount-table
          [classAmounts]="row.classAmounts"
          [currency]="lookThrough().currency"
          [captionKey]="grouping() === byCompany ? 'BY_ASSETCLASS' : 'OTHER_ASSETCLASSES'" />
      }
      @if (row.sources.length > 0) {
        <look-through-source-table
          [sources]="row.sources"
          [currency]="lookThrough().currency"
          [productLinks]="lookThrough().productLinks" />
      }
      @if (row.issues.length > 0) {
        <look-through-issue-table [issues]="row.issues" [currency]="lookThrough().currency" />
      }
    </ng-template>
  `,
  imports: [
    ConfigurableTableComponent,
    LookThroughClassAmountTableComponent,
    LookThroughSourceTableComponent,
    LookThroughIssueTableComponent
  ]
})
export class LookThroughCompanyTableComponent extends TableConfigBase {
  readonly lookThrough = input.required<LookThrough>();
  readonly grouping = input.required<LookThroughGrouping>();

  readonly byCompany = LookThroughGrouping.BY_COMPANY;

  private readonly instrumentLogoService = inject(InstrumentLogoService);

  /** Display rows; a stored logo that arrives later raises the revision of the logo service and renews them. */
  readonly rows = computed<LookThroughDisplayRow[]>(() => {
    this.instrumentLogoService.revision();
    return lookThroughRows(this.lookThrough(), this.grouping(), (ref) => this.instrumentLogoService.getLogoUrl(ref));
  });

  readonly canExpand = (row: LookThroughDisplayRow): boolean =>
    row.sources.length > 0 || row.issues.length > 0 || row.classAmounts.length > 0;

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
    this.addColumn(DataType.String, 'assetclassLabel', 'ASSETCLASS', true, false, {
      width: 160,
      translateValues: TranslateValue.NORMAL,
      filterType: FilterType.withOptions
    });
    this.addColumnFeqH(DataType.NumericInteger, 'rank', true, false, { width: 40 });
    this.addColumn(DataType.String, 'logoUrl', 'LOGO', true, true, { width: 56, templateName: 'icon' });
    this.addColumnFeqH(DataType.String, 'name', true, false, {
      width: 220,
      columnGroupConfigs: [new ColumnGroupConfig(null, 'GRAND_TOTAL')],
      filterType: FilterType.likeDataType
    });
    this.addColumnFeqH(DataType.String, 'rowType', true, true, {
      translateValues: TranslateValue.NORMAL,
      filterType: FilterType.withOptions
    });
    this.addColumnFeqH(DataType.String, 'isin', true, true, { width: 100, filterType: FilterType.likeDataType });
    this.addColumn(DataType.String, 'sector', 'ECONOMIC_SECTOR', true, true, {
      translateValues: TranslateValue.NORMAL,
      filterType: FilterType.withOptions
    });
    this.addColumnFeqH(DataType.Boolean, 'mixedSectors', true, true, { templateName: 'check' });
    this.addColumnFeqH(DataType.String, 'countryCode', true, true, { width: 50, filterType: FilterType.withOptions });
    this.addColumnFeqH(DataType.NumericInteger, 'sourceCount', true, true);
    this.addColumnFeqH(DataType.Numeric, 'direct', true, true, { templateName: 'greenRed' });
    this.addColumnFeqH(DataType.Numeric, 'throughFunds', true, true, { templateName: 'greenRed' });
    this.addColumnFeqH(DataType.Numeric, 'amount', true, false, {
      templateName: 'greenRed',
      columnGroupConfigs: [new ColumnGroupConfig('amount')]
    });
    this.addColumn(DataType.Numeric, 'percentage', 'SHARE_OF_TOTAL_PERCENTAGE', true, false, {
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION,
      templateName: 'greenRed',
      columnGroupConfigs: [new ColumnGroupConfig('percentage')]
    });
    this.addColumn(DataType.Numeric, 'percentageOfAssetclass', 'SHARE_OF_ASSETCLASS_PERCENTAGE', true, false, {
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION,
      templateName: 'greenRed'
    });
    this.addColumnFeqH(DataType.Boolean, 'netShort', true, true, { templateName: 'check' });
    this.prepareTableAndTranslate();
    effect(() => {
      const currency = this.lookThrough().currency;
      const byClass = this.grouping() === LookThroughGrouping.BY_ASSETCLASS;
      const rows = this.rows();
      untracked(() => {
        this.requireColumnConfigByField('assetclassLabel').visible = byClass;
        this.requireColumnConfigByField('percentageOfAssetclass').visible = byClass;
        ['direct', 'throughFunds', 'amount'].forEach((field) => {
          const column = this.requireColumnConfigByField(field);
          column.headerSuffix = currency;
          column.fixedCurrency = currency;
        });
        this.prepareTableAndTranslate();
        this.createTranslatedValueStoreAndFilterField(rows);
        this.prepareFilter(rows);
      });
    });
  }
}
