import { Component, effect, inject, input, output, untracked } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import { MenuItem } from '@openng/optimus-ui/api';
import { ColumnConfig } from '../../lib/datashowbase/column.config';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { FilterType } from '../../lib/datashowbase/filter.type';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { Helper } from '../../lib/helper/helper';
import { ThemeService } from '../../lib/theme/theme.service';
import { HeatmapColors } from '../../shared/helper/heatmap.colors';
import type { SecurityOutsideActiveRange } from '../model/security-outside-active-range';

/**
 * Securities that main clients traded outside their active range or still hold after its end, with the dates the range
 * would have to include, the number of transactions, open positions and clients concerned, and the largest distance in
 * days of a transaction from the range. The context menu is
 * built by the parent, which also hosts the details of the selected security.
 */
@Component({
  selector: 'security-outside-active-range-table',
  template: `
    <configurable-table
      [data]="rows()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="idSecuritycurrency"
      selectionMode="single"
      [selection]="selectedRow"
      (selectionChange)="onSelectionChange($event)"
      [enableCustomSort]="true"
      [customSortFn]="customSorter"
      sortMode="multiple"
      [multiSortMeta]="multiSortMeta"
      [valueGetterFn]="valueGetter"
      [cellStyleFn]="cellStyle"
      [baseLocale]="baseLocale"
      [hasFilter]="true"
      [loading]="loading()"
      [contextMenuEnabled]="true"
      [contextMenuItems]="contextMenuItems()"
      [contextMenuAppendTo]="'body'"
      [showContextMenu]="activated()">
      <h4 caption>{{ 'SECURITY_OUTSIDE_ACTIVE_RANGE' | translate }}</h4>
    </configurable-table>
  `,
  imports: [TranslateModule, ConfigurableTableComponent]
})
export class SecurityOutsideActiveRangeTableComponent extends TableConfigBase {
  readonly rows = input.required<SecurityOutsideActiveRange[]>();
  readonly loading = input(false);
  readonly contextMenuItems = input<MenuItem[]>([]);
  /** Whether the hosting panel is active; only then the context menu opens. */
  readonly activated = input(false);
  readonly changedSecurity = output<SecurityOutsideActiveRange | null>();

  selectedRow: SecurityOutsideActiveRange | null = null;

  /**
   * Tints the active from and active until date the redder, the further a transaction lies before or after it, so the
   * administrator sees at once which end of the range is wrong and by how much.
   */
  readonly cellStyle = (row: SecurityOutsideActiveRange, field: ColumnConfig): { [key: string]: string } | null => {
    const days =
      field.field === 'security.activeFromDate'
        ? row.daysBeforeStart
        : field.field === 'security.activeToDate'
          ? row.daysAfterEnd
          : null;
    return days != null && days > 0
      ? {
          'background-color': HeatmapColors.deviationCellBackground(
            0,
            SecurityOutsideActiveRangeTableComponent.daysIntensity(days),
            this.themeService.isDark()
          )
        }
      : null;
  };

  private readonly themeService = inject(ThemeService);

  constructor() {
    super();
    this.addColumn(DataType.String, 'security.name', 'NAME', true, false, {
      width: 250,
      filterType: FilterType.likeDataType
    });
    this.addColumn(DataType.String, 'security.isin', 'ISIN', true, false, { filterType: FilterType.likeDataType });
    this.addColumn(DataType.String, 'security.currency', 'CURRENCY', true, false);
    this.addColumn(DataType.DateString, 'security.activeFromDate', 'ACTIVE_FROM_DATE', true, false);
    this.addColumn(DataType.DateString, 'security.activeToDate', 'ACTIVE_TO_DATE', true, false);
    this.addColumnFeqH(DataType.DateString, 'firstOutsideDate', true, false);
    this.addColumnFeqH(DataType.DateString, 'lastOutsideDate', true, false);
    this.addColumnFeqH(DataType.NumericInteger, 'countTransactionBefore', true, false);
    this.addColumnFeqH(DataType.NumericInteger, 'countTransactionAfter', true, false);
    this.addColumnFeqH(DataType.NumericInteger, 'countOpenPosition', true, false);
    this.addColumnFeqH(DataType.NumericInteger, 'countTenant', true, false);
    this.addColumnFeqH(DataType.NumericInteger, 'maxDaysOutside', true, false);
    // The largest distance first: a redemption one day after the end is routine, weeks point to a wrong range or date.
    this.multiSortMeta.push({ field: 'maxDaysOutside', order: -1 }, { field: 'security.name', order: 1 });
    this.prepareTableAndTranslate();

    effect(() => {
      const rows = this.rows();
      untracked(() => {
        // A security whose range now covers its trading drops out of the list, and with it the selection.
        const id = this.selectedRow?.idSecuritycurrency;
        this.selectedRow = rows.find((row) => row.idSecuritycurrency === id) ?? null;
        this.notifyViewChanged();
      });
    });
  }

  /**
   * Logarithmic scale, so the frequent one or two days of a late redemption stay pale while weeks stand out:
   * 1 day gives 0.17, 5 days 0.44, 14 days 0.66 and {@link FULL_RED_DAYS} days or more the full red.
   */
  private static daysIntensity(days: number): number {
    return Math.min(1, Math.log1p(days) / Math.log1p(SecurityOutsideActiveRangeTableComponent.FULL_RED_DAYS));
  }

  /** Distance in days from which a date cell is shown in full red. */
  private static readonly FULL_RED_DAYS = 60;

  onSelectionChange(selection: SecurityOutsideActiveRange | SecurityOutsideActiveRange[] | null): void {
    this.selectedRow = Helper.singleSelection(selection);
    this.changedSecurity.emit(this.selectedRow);
  }
}
