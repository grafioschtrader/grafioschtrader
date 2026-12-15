import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Component, computed, DestroyRef, effect, inject, input, signal, untracked } from '@angular/core';
import { TreeTableConfigBase } from '../../lib/datashowbase/tree.table.config.base';
import {
  HolidayMissing,
  PerformancePeriod,
  PeriodStep,
  PeriodStepMissingHoliday,
  PeriodWindow,
  PeriodWindowWithField
} from '../model/performance.period';
import { TreeNode } from '@openng/optimus-ui/api';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { ColumnConfig, ColumnGroupConfig } from '../../lib/datashowbase/column.config';
import { WeekYear } from '../service/holding.service';
import { Helper } from '../../lib/helper/helper';
import moment from 'moment';
import { AppHelper } from '../../lib/helper/app.helper';
import { AppSettings } from '../../shared/app.settings';

import { TreeTableModule } from '@openng/optimus-ui/treetable';
import { TooltipModule } from '@openng/optimus-ui/tooltip';
import { GainLossColor } from '../../lib/datashowbase/gain-loss-color';

/**
 * Shows a tree table with periodic windows on the first column, which can be week or year.
 * The header shows gain for each day or each month.
 *
 * Every window row shows its gain per step, the gain of the window and, in its own column, the time-weighted return of
 * the window, so that windows can be compared without expanding them. The first child row holds the time-weighted
 * return of each step; its tooltip names the span of the step, which in the yearly split can reach into the previous
 * month when a valuation is missing. The amounts of the rows, the column totals and the grand total all include the
 * open result of margin positions.
 */
@Component({
  selector: 'performance-period-treetable',
  template: `
    <div class="fcontainer">
      <p-treeTable
        [value]="periodWindowsNodes()"
        [columns]="fields"
        selectionMode="single"
        [(selection)]="selectedNodes">
        <ng-template #header let-fields>
          <tr>
            @for (field of fields; track field) {
              <th [class]="getCellClass(field)" [style.width.px]="field.width" [style.min-width.px]="field.width">
                {{ field.headerTranslated }}
              </th>
            }
          </tr>
        </ng-template>
        <ng-template #body let-rowNode let-rowData="rowData" let-columns="fields">
          <tr>
            @for (field of fields; track field; let i = $index) {
              <td
                [class]="[
                  getCellClass(field),
                  getHolidayMissing(rowData, field) === HolidayMissing[HolidayMissing.HM_HOLIDAY] ? 'cell-holiday' : '',
                  getHolidayMissing(rowData, field) === HolidayMissing[HolidayMissing.HM_HISTORY_DATA_MISSING]
                    ? 'cell-data-missing'
                    : ''
                ]"
                [style.width.px]="field.width"
                [style.min-width.px]="field.width">
                @if (i === 0) {
                  <p-treeTableToggler [rowNode]="rowNode" />
                }
                @switch (field.templateName) {
                  @case ('greenRed') {
                    <span
                      [pTooltip]="getCellTooltip(rowData, field) ?? undefined"
                      [class.gt-loss]="isValueByPathMinusWithEmptyColor(rowData, field)"
                      [class.gt-gain]="isCellGain(rowData, field)">
                      {{ getValueByPath(rowData, field) }}
                    </span>
                  }
                  @default {
                    <span [pTooltip]="getValueByPath(rowData, field)">{{ getValueByPath(rowData, field) }}</span>
                  }
                }
              </td>
            }
          </tr>
        </ng-template>
        <ng-template pTemplate="footer">
          <tr>
            @for (field of fields; track field) {
              @if (field.visible) {
                <td
                  class="row-total"
                  [class]="getCellClass(field)"
                  [style.width.px]="field.width"
                  [style.min-width.px]="field.width">
                  @switch (field.templateName) {
                    @case ('greenRed') {
                      <span
                        [pTooltip]="
                          getValueColumnTotal(
                            field,
                            0,
                            $safeNavigationMigration(performancePeriod()?.sumPeriodColSteps),
                            null
                          )
                        "
                        [class.gt-loss]="isFooterValueMinus(field)"
                        [class.gt-gain]="isFooterGain(field)">
                        {{
                          getValueColumnTotal(
                            field,
                            0,
                            $safeNavigationMigration(performancePeriod()?.sumPeriodColSteps),
                            null
                          )
                        }}
                      </span>
                    }
                    @default {
                      <span>{{
                        getValueColumnTotal(
                          field,
                          0,
                          $safeNavigationMigration(performancePeriod()?.sumPeriodColSteps),
                          null
                        )
                      }}</span>
                    }
                  }
                </td>
              }
            }
          </tr>
        </ng-template>
      </p-treeTable>
    </div>
  `,
  styles: [
    `
      .cell-holiday {
        background-color: var(--gt-cell-holiday-bg) !important;
      }

      .cell-data-missing {
        background-color: var(--gt-cell-missing-bg) !important;
      }

      /*
     * Optimus renders the tree table with "table-layout: fixed; width: 100%", which hands every column
     * without an explicit width the same share of the panel. The column totals of the footer are an order
     * of magnitude larger than the values of a single period, so they no longer fit and the global
     * "td {text-overflow: ellipsis}" rule silently clipped them. Auto layout lets the widest cell of a
     * column - usually its total - determine the column width, and the wrapper scrolls horizontally when
     * the whole table no longer fits instead of truncating single values.
     *
     * Auto layout has one consequence for the column widths: a "width" on a cell is only a preference.
     * The natural content of this table is far narrower than the panel, so the browser spreads the
     * surplus of "min-width: 100%" over all columns and overrides that preference. The template
     * therefore applies ColumnConfig.width as "min-width" as well, which auto layout does honour
     * exactly. A width below the min-content of the cell - about 113px for the toggler plus the nowrap
     * date range of a week - cannot be reached at all and is silently ignored.
     */
      :host ::ng-deep .p-treetable-wrapper {
        overflow-x: auto;
      }

      :host ::ng-deep .p-treetable-wrapper > table {
        table-layout: auto;
        width: auto;
        min-width: 100%;
      }

      /* .fcontainer is a flex container; without min-width the table cannot shrink and overflows the panel */
      .fcontainer > p-treetable {
        flex: 1 1 auto;
        min-width: 0;
      }

      /*
     * tabular-nums gives all digits the same advance width so the figures of a column line up.
     *
     * The cell padding of this table is deliberately not set here: Optimus applies it from the treetable
     * design tokens of MyPreset in app.component.ts, and a rule of this component would tie with the
     * theme rule on specificity and lose, because the theme sheet is injected after the component style.
     * Such a rule only appears to work after a hot reload, when the injection order happens to flip.
     */
      :host ::ng-deep .p-treetable-thead > tr > th,
      :host ::ng-deep .p-treetable-tbody > tr > td,
      :host ::ng-deep .p-treetable-tfoot > tr > td {
        font-variant-numeric: tabular-nums;
      }
    `
  ],
  imports: [TreeTableModule, TooltipModule]
})
export class TenantPerformanceTreetableComponent extends TreeTableConfigBase {
  readonly performancePeriod = input<PerformancePeriod | null>(null);
  private readonly destroyRef = inject(DestroyRef);

  readonly GAIN_MC = 'totalGainMC';
  readonly CASH_BALANCE_MC = 'cashBalanceMC';
  readonly TOTAL_SECURITIES_MC = 'securitiesMC';
  readonly MARGIN_CLOSE_GAIN_MC = 'marginCloseGainMC';
  readonly TWR_PERCENT = 'twrPercent';
  readonly BENCHMARK_TWR_PERCENT = 'benchmarkTwrPercent';
  readonly EXCESS_TWR_PERCENT = 'excessTwrPercent';
  /** Field path of the column with the time-weighted return of a window. */
  readonly WINDOW_TWR_FIELD = 'periodWindow.twrPercent';

  HolidayMissing: typeof HolidayMissing = HolidayMissing;

  readonly periodWindowsNodes = computed(() => this.createPeriodNodes(this.performancePeriod()));
  selectedNodes: TreeNode[] = [];
  readonly translatedTexts = signal<{ [s: string]: string }>({});
  lastPeriodSplit?: WeekYear | string;

  constructor() {
    super();
    this.initializeFields();
    effect(() => {
      this.performancePeriod();
      untracked(() => {
        this.createPeriodTreeTableDefinition();
        this.fields = [...this.fields];
        this.notifyViewChanged();
      });
    });
  }

  private initializeFields(): void {
    this.translateService
      .get([
        'CASH_BALANCE',
        AppSettings.SECURITY.toUpperCase(),
        'MARGIN_CLOSE_GAIN',
        'TWR_PERCENT',
        'BENCHMARK_TWR_PERCENT',
        'EXCESS_TWR_PERCENT'
      ])
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((texts) => this.translatedTexts.set(texts));
    this.addColumnFeqH(DataType.String, 'period', true, false, {
      width: 120,
      fieldValueFN: this.getFirstColumnLabel.bind(this),
      columnGroupConfigs: [new ColumnGroupConfig(null, 'GRAND_TOTAL')]
    });
    this.addColumn(DataType.Numeric, 'periodWindow.gainPeriodMC', 'TOTAL', true, false, {
      gainLossColor: true,
      fieldValueFN: this.getLastColumn.bind(this),
      templateName: 'greenRed',
      columnGroupConfigs: [new ColumnGroupConfig(null, null, this.getGrandTotal.bind(this))]
    });
    this.addColumn(DataType.NumericShowZero, this.WINDOW_TWR_FIELD, 'TWR_PERCENT', true, false, {
      headerSuffix: '%',
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION,
      fieldValueFN: this.getTwrColumn.bind(this),
      templateName: 'greenRed',
      gainLossColor: true,
      columnGroupConfigs: [new ColumnGroupConfig(null, null, this.getTotalTwr.bind(this))]
    });
    this.translateHeadersAndColumns();
  }

  getFirstColumnLabel(dataobject: PeriodWindowWithField, field: ColumnConfig, valueField: any): string | number | null {
    let colVal: string | number;

    switch (dataobject.showField) {
      case this.CASH_BALANCE_MC:
        colVal = this.translatedTexts()['CASH_BALANCE'];
        break;

      case this.TOTAL_SECURITIES_MC:
        colVal = this.translatedTexts()[AppSettings.SECURITY.toUpperCase()];
        break;
      case this.MARGIN_CLOSE_GAIN_MC:
        colVal = this.translatedTexts()['MARGIN_CLOSE_GAIN'];
        break;
      case this.TWR_PERCENT:
        colVal = this.translatedTexts()['TWR_PERCENT'] + ' %';
        break;
      case this.BENCHMARK_TWR_PERCENT:
        colVal = this.translatedTexts()['BENCHMARK_TWR_PERCENT'] + ' %';
        break;
      case this.EXCESS_TWR_PERCENT:
        colVal = this.translatedTexts()['EXCESS_TWR_PERCENT'];
        break;

      default:
        if (this.performancePeriod()?.periodSplit === WeekYear[WeekYear.WM_WEEK]) {
          // Date range for week
          colVal =
            moment(dataobject.periodWindow.startDate).format(this.gps.getDateFormatWithoutYear()) +
            ' - ' +
            moment(dataobject.periodWindow.endDate).format(this.gps.getDateFormatWithoutYear());
        } else {
          // Only year
          colVal = moment(dataobject.periodWindow.startDate).year();
        }
    }
    return colVal;
  }

  getLastColumn(dataobject: PeriodWindowWithField, field: ColumnConfig, valueField: any): string | number | null {
    return dataobject.showField === this.GAIN_MC ? valueField : null;
  }

  /**
   * Shows the time-weighted return of the window in the window row. The benchmark rows show the benchmark return and
   * the difference of the window in the same column; the other child rows leave it empty.
   *
   * @param dataobject Row of the tree table
   * @param field Column configuration of the return column
   * @param valueField Already formatted return of the window
   * @returns The formatted value of the row, otherwise null
   */
  getTwrColumn(dataobject: PeriodWindowWithField, field: ColumnConfig, valueField: any): string | number | null {
    if (dataobject.showField === this.GAIN_MC) {
      return valueField;
    }
    const value = this.windowBenchmarkValue(dataobject);
    return value == null
      ? null
      : AppHelper.numberFormat(this.gps, value, field.maxFractionDigits, field.minFractionDigits);
  }

  /** The benchmark return or the difference of the window for the two benchmark rows, undefined for every other row. */
  private windowBenchmarkValue(dataobject: PeriodWindowWithField): number | null | undefined {
    switch (dataobject.showField) {
      case this.BENCHMARK_TWR_PERCENT:
        return dataobject.periodWindow.benchmarkTwrPercent;
      case this.EXCESS_TWR_PERCENT:
        return dataobject.periodWindow.excessTwrPercent;
      default:
        return undefined;
    }
  }

  /** Whether a row shows a benchmark figure, whose empty cells are explained by the coverage of the comparison. */
  private isBenchmarkRow(dataobject: PeriodWindowWithField): boolean {
    return dataobject.showField === this.BENCHMARK_TWR_PERCENT || dataobject.showField === this.EXCESS_TWR_PERCENT;
  }

  /**
   * Delivers the footer value of the return column: the time-weighted return of the whole period, which is the chaining
   * of all window returns and therefore not a sum.
   *
   * @param columnConfig Column configuration of the return column, provides the numeric formatting
   * @returns The formatted return of the whole period or undefined when no data is loaded
   */
  getTotalTwr(columnConfig: ColumnConfig, arrIndex: number, data: any, rowIndex: number): string {
    return AppHelper.getValueByPathWithField(
      this.gps,
      this.translateService,
      this.performancePeriod(),
      columnConfig,
      'metrics.twrPercent'
    );
  }

  /**
   * Tooltip of a body cell. A step return names the span from its base to its last date, because in the yearly split a
   * step whose month lacks its last valuation reaches into the previous month. Every other cell repeats its value.
   *
   * @param dataobject Row of the tree table
   * @param field Column configuration of the cell
   * @returns The tooltip text
   */
  getCellTooltip(dataobject: PeriodWindowWithField, field: ColumnConfig): string | null {
    if (this.isBenchmarkRow(dataobject)) {
      return this.benchmarkCellTooltip(dataobject, field);
    }
    if (dataobject.showField === this.TWR_PERCENT && !isNaN(<any>field.field)) {
      const psmh = <PeriodStep>dataobject.periodWindow.periodStepList[+field.field];
      if (psmh.hasOwnProperty(this.TWR_PERCENT)) {
        return (
          AppHelper.getDateByFormat(this.gps, psmh.baseDate) +
          ' - ' +
          AppHelper.getDateByFormat(this.gps, psmh.lastDate)
        );
      }
    }
    return this.getValueByPath(dataobject, field);
  }

  /**
   * Tooltip of a benchmark cell: the span of the step for a value, the reason of the coverage for an empty cell.
   *
   * @param dataobject Row of the tree table
   * @param field Column configuration of the cell
   * @returns The tooltip text
   */
  private benchmarkCellTooltip(dataobject: PeriodWindowWithField, field: ColumnConfig): string | null {
    const isStep = !isNaN(<any>field.field);
    const target = isStep ? dataobject.periodWindow.periodStepList[+field.field] : dataobject.periodWindow;
    if (!target.hasOwnProperty(this.TWR_PERCENT) && isStep) {
      return null;
    }
    const value = (<PeriodStep>target)[dataobject.showField];
    const coverage = (<PeriodStep>target).benchmarkCoverage;
    if (value == null) {
      return coverage ? this.translateService.instant(coverage) : null;
    }
    if (isStep) {
      const step = <PeriodStep>target;
      return (
        AppHelper.getDateByFormat(this.gps, step.baseDate) + ' - ' + AppHelper.getDateByFormat(this.gps, step.lastDate)
      );
    }
    return this.getValueByPath(dataobject, field);
  }

  getDataValue(dataobject: PeriodWindowWithField, field: ColumnConfig, valueField: any): string | number | null {
    const psmh: PeriodStepMissingHoliday = dataobject.periodWindow.periodStepList[+field.field];
    if (psmh.hasOwnProperty(dataobject.showField)) {
      const value = (<PeriodStep>psmh)[dataobject.showField];
      if (value == null) return null;
      return AppHelper.numberFormat(this.gps, value, field.maxFractionDigits, field.minFractionDigits);
    }
    return null;
  }

  /**
   * Returns the alignment class of a cell. Numeric and date-time values are right aligned, which applies to the
   * header, the data cells and the footer alike so that a column header sits directly above its figures.
   *
   * @param field Column configuration of the rendered cell
   * @returns 'text-end' for right aligned data types, otherwise an empty string
   */
  getCellClass(field: ColumnConfig): string {
    return field.dataType === DataType.Numeric ||
      field.dataType === DataType.NumericShowZero ||
      field.dataType === DataType.NumericInteger ||
      field.dataType === DataType.DateTimeNumeric
      ? 'text-end'
      : '';
  }

  /**
   * Delivers the grand total of the gain column. The column totals of the footer come from sumPeriodColSteps, which
   * holds one entry per period step (5 for weeks, 12 for months) and therefore no total over all steps. That value is
   * the gain of the whole evaluated period including the open margin result, taken from the difference of the first and
   * the last day, the same figure the cells of a row add up to.
   *
   * @param columnConfig Column configuration of the total column, provides the numeric formatting
   * @param arrIndex Index of the column group configuration, not used here
   * @param data Total data object handed over by the footer, not used here
   * @param rowIndex Row index of the total row, not used here
   * @returns The formatted gain of the whole period or undefined when no data is loaded
   */
  getGrandTotal(columnConfig: ColumnConfig, arrIndex: number, data: any, rowIndex: number): string {
    return AppHelper.getValueByPathWithField(
      this.gps,
      this.translateService,
      this.performancePeriod(),
      columnConfig,
      'difference.totalGainMC'
    );
  }

  /**
   * Determines the sign of a footer value for its red or green colouring. The return column shows the time-weighted
   * return of the whole period, the gain column the gain of the whole period, all other columns a column total of
   * sumPeriodColSteps.
   *
   * @param field Column configuration of the footer cell
   * @returns True when the displayed total is negative
   */
  /** Green for a positive result in a gain/loss column, judged on the displayed value like every other table. */
  isCellGain(dataobject: PeriodWindowWithField, field: ColumnConfig): boolean {
    return GainLossColor.isGain(
      field,
      this.getValueByPath(dataobject, field),
      this.isValueByPathMinusWithEmptyColor(dataobject, field)
    );
  }

  /** Green for a positive footer total in a gain/loss column. */
  isFooterGain(field: ColumnConfig): boolean {
    const total = this.getValueColumnTotal(field, 0, this.performancePeriod()?.sumPeriodColSteps, null);
    return GainLossColor.isGain(field, total, this.isFooterValueMinus(field));
  }

  isFooterValueMinus(field: ColumnConfig): boolean {
    if (field.field === this.WINDOW_TWR_FIELD) {
      const value = this.performancePeriod()?.metrics?.twrPercent;
      return value != null && value < 0;
    }
    const period = this.performancePeriod();
    if (!period) return false;
    return isNaN(<any>field.field)
      ? period.difference.totalGainMC < 0
      : this.isValueByPathMinus(period.sumPeriodColSteps, field);
  }

  isValueByPathMinusWithEmptyColor(dataobject: PeriodWindowWithField, field: ColumnConfig): boolean {
    if (field.field === this.WINDOW_TWR_FIELD && this.isBenchmarkRow(dataobject)) {
      const value = this.windowBenchmarkValue(dataobject);
      return value != null && value < 0;
    }
    if (
      isNaN(<any>field.field) &&
      (field.dataType === DataType.Numeric || field.dataType === DataType.NumericShowZero)
    ) {
      return super.isValueByPathMinus(dataobject, field);
    } else {
      const psmh: PeriodStepMissingHoliday = dataobject.periodWindow.periodStepList[+field.field];
      if (psmh.hasOwnProperty(dataobject.showField)) {
        const value = (<PeriodStep>psmh)[dataobject.showField];
        return value != null && value < 0;
      }
    }
    return false;
  }

  getHolidayMissing(dataobject: PeriodWindowWithField, field: ColumnConfig): HolidayMissing | string {
    if (isNaN(<any>field.field)) {
      return HolidayMissing.HM_OTHER_CELL;
    }
    return dataobject.periodWindow.periodStepList[+field.field].holidayMissing;
  }

  private createPeriodTreeTableDefinition(): void {
    const period = this.performancePeriod();
    if (period) {
      if (period.periodSplit !== this.lastPeriodSplit) {
        this.fields.length > 3 && this.spliceColumns(1, this.fields.length - 3);
        const calendarLang = Helper.CALENDAR_LANG[this.gps.getUserLang()];
        if (period.periodSplit === WeekYear[WeekYear.WM_WEEK]) {
          // for week-day
          for (let i = 1; i < calendarLang.dayNamesShort.length - 1; i++) {
            const fieldName = '' + (i - 1);
            this.insertColumn(i, DataType.Numeric, fieldName, calendarLang.dayNamesShort[i], true, false, {
              fieldValueFN: this.getDataValue.bind(this),
              templateName: 'greenRed',
              gainLossColor: true,
              headerTranslated: calendarLang.dayNamesShort[i]
            });
            this.fields[i].columnGroupConfigs = [new ColumnGroupConfig(fieldName)];
          }
        } else {
          // for year-month
          for (let i = 0; i < calendarLang.monthNamesShort.length; i++) {
            const fieldName = '' + i;
            this.insertColumn(i + 1, DataType.Numeric, fieldName, calendarLang.monthNamesShort[i], true, false, {
              fieldValueFN: this.getDataValue.bind(this),
              templateName: 'greenRed',
              gainLossColor: true,
              headerTranslated: calendarLang.monthNamesShort[i]
            });
            this.fields[i + 1].columnGroupConfigs = [new ColumnGroupConfig(fieldName)];
          }
        }
        this.lastPeriodSplit = period.periodSplit;
      }
    }
  }

  /** The child rows with the benchmark return and the difference of each step, shown only with a benchmark. */
  private benchmarkNodes(periodWindow: PeriodWindow): TreeNode[] {
    return [this.BENCHMARK_TWR_PERCENT, this.EXCESS_TWR_PERCENT].map((showField) => ({
      data: new PeriodWindowWithField(<'benchmarkTwrPercent' | 'excessTwrPercent'>showField, periodWindow),
      children: [],
      expanded: false,
      leaf: true
    }));
  }

  private createPeriodNodes(period: PerformancePeriod | null): TreeNode[] {
    const tn: TreeNode[] = [];
    if (period) {
      period.periodWindows.forEach((periodWindow) => {
        // The same data row is shown two times but different values
        const pwTreeNode: TreeNode = {
          data: new PeriodWindowWithField(this.GAIN_MC, periodWindow),
          children: [],
          expanded: false,
          leaf: false
        };
        pwTreeNode.children = [
          {
            data: new PeriodWindowWithField(this.TWR_PERCENT, periodWindow),
            children: [],
            expanded: false,
            leaf: true
          },
          ...(period.benchmark ? this.benchmarkNodes(periodWindow) : []),
          {
            data: new PeriodWindowWithField(this.CASH_BALANCE_MC, periodWindow),
            children: [],
            expanded: false,
            leaf: true
          },
          {
            data: new PeriodWindowWithField(this.TOTAL_SECURITIES_MC, periodWindow),
            children: [],
            expanded: false,
            leaf: true
          },
          {
            data: new PeriodWindowWithField(this.MARGIN_CLOSE_GAIN_MC, periodWindow),
            children: [],
            expanded: false,
            leaf: true
          }
        ];
        tn.push(pwTreeNode);
      });
    }
    return tn;
  }
}
