import { Component, computed, DestroyRef, inject, input, linkedSignal, OnDestroy, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Router } from '@angular/router';
import { MenuItem, MenuItemCommandEvent } from '@openng/optimus-ui/api';
import { Subscription } from 'rxjs';
import {
  CorrelationResult,
  CorrelationRollingResult,
  CorrelationSet,
  SamplingPeriodType
} from '../../entities/correlation.set';
import { Security } from '../../entities/security';
import { Securitycurrency } from '../../entities/securitycurrency';
import { BaseSettings } from '../../lib/base.settings';
import { ColumnConfig } from '../../lib/datashowbase/column.config';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppHelper } from '../../lib/helper/app.helper';
import { DataChangedService } from '../../lib/maintree/service/data.changed.service';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { MessageToastService } from '../../lib/message/message.toast.service';
import { ProcessedAction } from '../../lib/types/processed.action';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import { AppSettings } from '../../shared/app.settings';
import { BusinessHelper } from '../../shared/helper/business.helper';
import type { TenantLimit } from '../../shared/types/tenant.limit';
import { CorrelationChartService } from '../service/correlation-chart.service';
import { CorrelationSetService } from '../service/correlation.set.service';

import { FormsModule } from '@angular/forms';
import { TranslateModule } from '@ngx-translate/core';
import { TableModule } from '@openng/optimus-ui/table';
import { TooltipModule } from '@openng/optimus-ui/tooltip';
import { InstrumentStatisticsResultComponent } from '../../shared/securitycurrency/instrument-statistics-result.component';
import { CorrelationAddInstrumentDialogComponent } from './correlation-add-instrument-dialog.component';
import { ThemeService } from '../../lib/theme/theme.service';
import { HeatmapColors } from '../../shared/helper/heatmap.colors';

/**
 * This component serves as the main table view for correlation sets, displaying securities and currency pairs
 * in a dynamic table format with correlation values. It provides extensive functionality for:
 *
 * **Core Features:**
 * - Dynamic table generation with correlation matrix visualization
 * - Interactive instrument management (add/remove securities and currency pairs)
 * - Correlation calculation display with color-coded background
 * - Rolling correlation chart integration with Plotly visualization
 * - Context menu operations for instrument and chart management
 *
 * **Table Functionality:**
 * - Expandable rows showing detailed instrument statistics
 * - Dynamic column creation based on correlation set contents
 * - Custom cell background coloring based on correlation values (-1 to +1 range)
 * - Support for both correlation matrix view and min/max date display
 *
 * **Chart Integration:**
 * - Creates interactive line charts for rolling correlation analysis
 * - Supports multiple correlation pairs on the same chart
 * - Chart navigation and data management through router outlets
 * - Real-time chart updates when correlation set changes
 *
 * **User Interactions:**
 * - Click-to-select instruments for correlation pair analysis
 * - Context menu with add/remove/chart operations
 * - Dialog-based instrument addition with tenant limit validation
 * - Responsive design with Optimus table components
 *
 * The component extends TableConfigBase to leverage common table functionality including sorting,
 * filtering, column management, and internationalization support.
 */
@Component({
  selector: 'correlation-table',
  template: `
    <p-table
      [columns]="fields"
      [value]="securitycurrencyList()"
      selectionMode="single"
      [(selection)]="selectedEntity"
      dataKey="idSecuritycurrency"
      (sortFunction)="customSort($event)"
      [customSort]="true"
      stripedRows
      showGridlines>
      <ng-template #header let-fields>
        <tr>
          <th style="width:24px"></th>
          @for (field of fields; track field.field) {
            <th
              [pSortableColumn]="field.field"
              [pTooltip]="field.headerTooltipTranslated"
              [style.max-width.px]="field.width"
              [style]="field.width ? { 'flex-basis': '0 0 ' + field.width + 'px' } : {}">
              {{ field.headerTranslated }}
              <p-sortIcon [field]="field.field" />
            </th>
          }
        </tr>
      </ng-template>
      <ng-template #body let-expanded="expanded" let-el let-columns="fields">
        <tr [pSelectableRow]="el">
          <td>
            <a href="#" [pRowToggler]="el">
              <i
                [class]="
                  expanded ? 'pi pi-fw gt-icon pi-chevron-circle-down' : 'pi pi-fw gt-icon pi-chevron-circle-right'
                "></i>
            </a>
          </td>
          @for (field of fields; track field.field) {
            <td
              [style.background-color]="getBackgroundColor(el, field)"
              [class]="field.dataType === DataType.NumericShowZero ? 'text-end' : ''"
              (click)="cellClick(field)"
              [style.max-width.px]="field.width"
              [style]="field.width ? { 'flex-basis': '0 0 ' + field.width + 'px' } : {}">
              @switch (field.templateName) {
                @case ('check') {
                  <span
                    ><i
                      class="gt-icon"
                      [class.pi]="getValueByPath(el, field)"
                      [class.pi-check]="getValueByPath(el, field)"
                      aria-hidden="true"></i
                  ></span>
                }
                @default {
                  {{ getValueByPath(el, field) }}
                }
              }
            </td>
          }
        </tr>
      </ng-template>
      <ng-template #expandedrow let-securitycrrency let-columns="fields">
        <tr>
          <td [attr.colspan]="numberOfVisibleColumns + 1" style="overflow:visible;">
            @if (correlationSet(); as set) {
              <instrument-statistics-result
                [idSecuritycurrency]="securitycrrency.idSecuritycurrency"
                [dateFrom]="set.dateFrom ?? undefined"
                [dateTo]="set.dateTo ?? undefined" />
            }
          </td>
        </tr>
      </ng-template>
    </p-table>
    @if (visibleAddInstrumentDialog()) {
      @if (correlationSet(); as set) {
        @if (tenantLimits(); as limits) {
          @let setId = set.idCorrelationSet;
          @if (setId != null) {
            <correlation-add-instrument
              [idCorrelationSet]="setId"
              [tenantLimits]="limits"
              [visibleAddInstrumentDialog]="visibleAddInstrumentDialog()"
              (closeDialog)="handleCloseAddInstrumentDialog($event)" />
          }
        }
      }
    }
  `,
  imports: [
    FormsModule,
    TranslateModule,
    TableModule,
    TooltipModule,
    CorrelationAddInstrumentDialogComponent,
    InstrumentStatisticsResultComponent
  ]
})
export class CorrelationTableComponent extends TableConfigBase implements OnDestroy {
  private router: Router = inject(Router);
  private correlationSetService: CorrelationSetService = inject(CorrelationSetService);
  private messageToastService: MessageToastService = inject(MessageToastService);
  private dataChangedService: DataChangedService = inject(DataChangedService);
  private chartDataService: CorrelationChartService = inject(CorrelationChartService);

  /** Interface for communication with parent component */
  readonly childToParent = input.required<ChildToParent>();

  /** Limit instruments per correlation set */
  readonly tenantLimits = signal<TenantLimit[] | null>(null);
  private readonly destroyRef = inject(DestroyRef);
  private readonly themeService = inject(ThemeService);
  private limitRequest?: Subscription;

  /** List of securities and currencies in the correlation set */
  readonly securitycurrencyList = computed(() => this.correlationSet()?.securitycurrencyList ?? []);

  /** Currently selected entity in the table */
  readonly selectedEntity = linkedSignal<Securitycurrency[], Securitycurrency | null>({
    source: this.securitycurrencyList,
    computation: (rows, previous) =>
      rows.find((row) => row.idSecuritycurrency === previous?.value?.idSecuritycurrency) ?? null
  });

  /** Controls visibility of the add instrument dialog */
  readonly visibleAddInstrumentDialog = signal(false);

  /** Current correlation set being displayed */
  readonly correlationSet = signal<CorrelationSet | null>(null);

  /** Header key for name column */
  private readonly nameHeader = 'name';

  /** Header key for ticker symbol column */
  private readonly tickerSymbol = 'tickerSymbol';

  /** Header key for minimum date column */
  private readonly minDate = 'minDate';

  /** Current correlation calculation results */
  private readonly correlationResult = signal<CorrelationResult | null>(null);

  /** Subscription for instrument addition events */
  private subscriptionInstrumentAdded?: Subscription;

  /** Security currency selected in column header */
  private securityCurrencyColumn: Securitycurrency | null = null;

  /** Cancels obsolete chart requests when the selection changes. */
  private chartRequest?: Subscription;

  /** Canonical instrument pairs currently selected for the chart. */
  private chartPairs: { [key: string]: number[] } = {};

  /**
   * Creates an instance of CorrelationTableComponent.
   */
  constructor() {
    super();
    this.createDynamicTableDefinition(null, null);
    this.addInstrumentsToCorrelationSet();
  }

  /**
   * Handles cell click events to select column security currency.
   * @param field The column configuration that was clicked
   */
  cellClick(field: ColumnConfig): void {
    const columnHeader =
      field.headerKey === this.nameHeader || field.headerKey === this.tickerSymbol ? null : field.headerKey;

    this.securityCurrencyColumn =
      columnHeader !== null && field.userValue != null
        ? (this.correlationSet()?.securitycurrencyList?.[field.userValue] ?? null)
        : null;
  }

  /**
   * Called from the parent component when correlation set or results change.
   * @param correlationSet The selected correlation set
   * @param correlationResult The correlation calculation results
   */
  parentSelectionChanged(correlationSet: CorrelationSet | null, correlationResult: CorrelationResult | null): void {
    if (this.correlationSet()?.idCorrelationSet !== correlationSet?.idCorrelationSet) {
      this.limitRequest?.unsubscribe();
      this.tenantLimits.set(null);
      this.visibleAddInstrumentDialog.set(false);
      this.chartPairs = {};
      this.selectedEntity.set(null);
      this.securityCurrencyColumn = null;
    }
    this.createDynamicTableDefinition(correlationSet, correlationResult);
    this.readListLimitOnce(correlationSet);
    this.refreshChartWhenCorrelationSetChanges();
  }

  /**
   * Prepares the edit menu items for the correlation table.
   * @returns Array of menu items for editing operations
   */
  public prepareEditMenu(): MenuItem[] {
    const menuItems: MenuItem[] = [];
    const set = this.correlationSet();
    const limits = this.tenantLimits();
    menuItems.push({ separator: true });
    menuItems.push({
      label: 'ADD_EXISTING_SECURITY' + BaseSettings.DIALOG_MENU_SUFFIX,
      command: (e) => this.addExistingSecurity(e),
      disabled:
        !limits?.length ||
        !set ||
        set.idCorrelationSet == null ||
        !set.securitycurrencyList ||
        set.securitycurrencyList.length >= limits[0].limit
    });
    const id = this.selectedEntity()?.idSecuritycurrency;
    if (id != null) {
      menuItems.push({
        label: 'REMOVE_INSTRUMENT',
        command: (event) => this.removeInstrumentFromCorrelationSet(id)
      });
    }
    return menuItems;
  }

  /**
   * Prepares the show menu items for correlation visualization.
   * @returns Array of menu items for show operations
   */
  public prepareShowMenu(): MenuItem[] {
    const menuItems: MenuItem[] = [];
    const set = this.correlationSet();
    const selected = this.selectedEntity();
    const column = this.securityCurrencyColumn;
    if (
      set &&
      SamplingPeriodType[set.samplingPeriod as keyof typeof SamplingPeriodType] !== SamplingPeriodType.ANNUAL_RETURNS
    ) {
      if (selected?.idSecuritycurrency != null && column?.idSecuritycurrency != null && selected !== column) {
        menuItems.push({ separator: true });
        menuItems.push({
          label: 'CORRELATION_SET_GRAPH|' + this.getMenuName(selected, column),
          command: (event) => this.navigateToChartRoute()
        });
        if (
          this.isChartShow() &&
          Object.keys(this.chartPairs).length > 0 &&
          !this.isGraphForPairShowing(selected.idSecuritycurrency, column.idSecuritycurrency)
        ) {
          menuItems.push({
            label: 'CORRELATION_ADD_GRAPH|' + this.getMenuName(selected, column),
            command: (event) => this.changeToOpenChart()
          });
        }
      }
    }
    if (selected) menuItems.push(...BusinessHelper.getUrlLinkMenus(selected));
    return menuItems;
  }

  /**
   * Checks if a graph is already showing for the given security pair.
   * @param id1 First security ID
   * @param id2 Second security ID
   * @returns True if graph is already showing for this pair
   */
  private isGraphForPairShowing(id1: number, id2: number): boolean {
    return !!Object.keys(this.chartPairs).find((key) => {
      const ids: number[] = key.split(',').map(Number);
      return ids.indexOf(id1) >= 0 && ids.indexOf(id2) >= 0;
    });
  }

  /**
   * Creates a display name for the correlation menu between two securities.
   * @param securityCurrencyRow The row security currency
   * @param securityCurrencyColumn The column security currency
   * @returns Formatted menu name
   */
  private getMenuName(securityCurrencyRow: Securitycurrency, securityCurrencyColumn: Securitycurrency): string {
    return this.getTickerOrName(securityCurrencyRow) + '<->' + this.getTickerOrName(securityCurrencyColumn);
  }

  /**
   * Gets ticker symbol or name for display purposes.
   * @param securityCurrency The security currency to get display name for
   * @returns Ticker symbol or truncated name
   */
  private getTickerOrName(securityCurrency: Securitycurrency): string | null {
    if (securityCurrency.hasOwnProperty(this.tickerSymbol)) {
      const ticker = (<Security>securityCurrency)[this.tickerSymbol];
      return ticker ? ticker : (securityCurrency.name?.slice(0, 20) ?? null);
    }
    return securityCurrency.name;
  }

  /**
   * Opens the add existing security dialog.
   * @param event The triggering event
   */
  addExistingSecurity(event: MenuItemCommandEvent) {
    if (this.correlationSet()?.idCorrelationSet == null) return;
    this.updateLimitCount();
    this.visibleAddInstrumentDialog.set(true);
  }

  /**
   * Handles the close event of the add instrument dialog.
   * @param processedActionData The action data from the dialog
   */
  handleCloseAddInstrumentDialog(processedActionData: ProcessedActionData) {
    this.visibleAddInstrumentDialog.set(false);
    this.childToParent().refreshData(null);
  }

  /**
   * Removes an instrument from the correlation set.
   * @param idSecuritycurrency The ID of the security currency to remove
   */
  removeInstrumentFromCorrelationSet(idSecuritycurrency: number) {
    const id = this.correlationSet()?.idCorrelationSet;
    if (id == null) return;
    this.correlationSetService
      .removeInstrumentFromCorrelationSet(id, idSecuritycurrency)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((correlationSet) => {
        this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'REMOVED_INSTRUMENT_FROM_CORRELATIONSET');
        this.selectedEntity.set(null);
        this.childToParent().refreshData(correlationSet);
      });
  }

  /**
   * Gets the correlation value for a specific security and field.
   * @param dataobject The security currency object
   * @param field The column configuration
   * @param valueField The value field (unused)
   * @returns The correlation value or null
   */
  getCorrelation(dataobject: Securitycurrency, field: ColumnConfig, valueField: any): number | null {
    const result = this.correlationResult();
    if (result) {
      const ci = result.correlationInstruments.find((cIn) => cIn.idSecuritycurrency === dataobject.idSecuritycurrency);
      return ci ? ci.correlations[field.userValue] : null;
    } else {
      return null;
    }
  }

  /**
   * Gets the min/max date for a specific security.
   * @param dataobject The security currency object
   * @param field The column configuration
   * @param valueField The value field (unused)
   * @returns The formatted date or null
   */
  getMinMaxDate(dataobject: Securitycurrency, field: ColumnConfig, valueField: any): string | number | null {
    const result = this.correlationResult();
    if (result) {
      const mmdh = result.mmdhList.find((mmdHist) => mmdHist.idSecuritycurrency === dataobject.idSecuritycurrency);
      return mmdh && field.field
        ? AppHelper.getValueByPathWithField(this.gps, this.translateService, mmdh, field, field.field)
        : null;
    } else {
      return null;
    }
  }

  /**
   * Gets the background color based on correlation value.
   * @param dataobject The security currency object
   * @param field The column configuration
   * @returns HSL color string or null
   */
  getBackgroundColor(dataobject: Securitycurrency, field: ColumnConfig): string | null {
    if (field.userValue != null) {
      const value = this.getCorrelation(dataobject, field, null);
      if (value == null) return null;
      return HeatmapColors.correlationCellBackground(value, this.themeService.isDark());
    }
    return null;
  }

  /** Component cleanup */
  ngOnDestroy(): void {
    this.subscriptionInstrumentAdded?.unsubscribe();
    this.chartRequest?.unsubscribe();
    this.chartDataService.publish(null);
  }

  /**
   * Reads tenant limits once when correlation set is available.
   * @param correlationSet The correlation set to get limits for
   */
  private readListLimitOnce(correlationSet: CorrelationSet | null): void {
    const id = correlationSet?.idCorrelationSet;
    if (!this.tenantLimits() && id != null) {
      this.limitRequest = this.correlationSetService
        .getCorrelationSetInstrumentLimit(id)
        .pipe(takeUntilDestroyed(this.destroyRef))
        .subscribe((limit) => {
          this.tenantLimits.set([{ ...limit, actual: this.securitycurrencyList().length }]);
          this.childToParent().refreshMenus();
        });
    }
  }

  private updateLimitCount(): void {
    this.tenantLimits.update(
      (limits) => limits?.map((limit) => ({ ...limit, actual: this.securitycurrencyList().length })) ?? null
    );
    this.childToParent()?.refreshMenus();
  }

  /**
   * Creates dynamic table definition based on correlation set and results.
   * @param correlationSet The correlation set to display
   * @param correlationResult The correlation calculation results
   */
  private createDynamicTableDefinition(
    correlationSet: CorrelationSet | null,
    correlationResult: CorrelationResult | null
  ): void {
    this.removeAllColumns();
    this.correlationSet.set(
      correlationSet
        ? Object.assign(new CorrelationSet(), correlationSet, {
            securitycurrencyList: correlationSet.securitycurrencyList?.map((row, index) =>
              Object.hasOwn(row, this.tickerSymbol) && !(row as Security).tickerSymbol
                ? Object.assign(new Security(), row, { tickerSymbol: '(' + index + ')' })
                : row
            )
          })
        : null
    );
    this.correlationResult.set(correlationResult);
    this.addColumnFeqH(DataType.String, this.nameHeader, true, false, {
      width: 250,
      templateName: BaseSettings.OWNER_TEMPLATE
    });
    this.addColumnFeqH(DataType.String, 'currency', true, false);
    if (correlationSet) {
      if (correlationResult) {
        if (correlationResult.mmdhList.length === 0) {
          const displaySet = this.correlationSet();
          if (displaySet) this.addTickerAndCorrelationColumnDefinition(displaySet);
        } else {
          this.addMinMaxColumnDefinition();
        }
      }
    }
    this.translateHeadersAndColumns();
  }

  /**
   * Adds ticker and correlation columns to the table.
   * @param correlationSet The correlation set containing securities
   */
  private addTickerAndCorrelationColumnDefinition(correlationSet: CorrelationSet): void {
    this.addColumnFeqH(DataType.String, this.tickerSymbol, true, false);
    let i = 0;
    correlationSet.securitycurrencyList?.forEach((sc) => {
      let label = sc.hasOwnProperty(this.tickerSymbol) ? (<Security>sc)[this.tickerSymbol] : sc.name;
      if (!label) {
        label = '(' + i + ')';
      }
      this.addColumnFeqH(DataType.NumericShowZero, label, true, false, {
        fieldValueFN: this.getCorrelation.bind(this),
        userValue: i++
      });
    });
  }

  /** Adds min/max date columns to the table */
  private addMinMaxColumnDefinition(): void {
    this.addColumnFeqH(DataType.DateString, this.minDate, true, false, {
      fieldValueFN: this.getMinMaxDate.bind(this)
    });
    this.addColumnFeqH(DataType.DateString, 'maxDate', true, false, {
      fieldValueFN: this.getMinMaxDate.bind(this)
    });
  }

  /** Sets up subscription for instrument addition events */
  private addInstrumentsToCorrelationSet(): void {
    this.subscriptionInstrumentAdded = this.dataChangedService.dateChanged$
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((processedActionData) => {
        const id = this.correlationSet()?.idCorrelationSet;
        if (
          id != null &&
          processedActionData.data?.idCorrelationSet === id &&
          processedActionData.action === ProcessedAction.UPDATED
        ) {
          this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'ADDED_SECURITY_TO_WATCHLIST');
          this.childToParent().refreshData(processedActionData.data);
          this.updateLimitCount();
        }
      });
  }

  /** Reloads surviving pairs when dates, adjustments or instruments change. */
  public refreshChartWhenCorrelationSetChanges(): void {
    const set = this.correlationSet();
    const ids = new Set(set?.securitycurrencyList?.map((sc) => sc.idSecuritycurrency) ?? []);
    Object.keys(this.chartPairs).forEach((key) => {
      if (this.chartPairs[key].some((id) => !ids.has(id))) {
        delete this.chartPairs[key];
      }
    });
    if (
      !set ||
      SamplingPeriodType[set.samplingPeriod as keyof typeof SamplingPeriodType] === SamplingPeriodType.ANNUAL_RETURNS
    ) {
      this.chartPairs = {};
    }
    this.loadChartPairs();
  }

  /** Adds a pair to the already open chart. */
  private changeToOpenChart(): void {
    if (this.isChartShow()) {
      this.addSelectedChartPair();
      this.loadChartPairs();
    }
  }

  /** Replaces the plotted selection and opens the chart in the lower outlet. */
  private navigateToChartRoute(): void {
    this.chartPairs = {};
    this.addSelectedChartPair();
    this.loadChartPairs();
    this.router.navigate([
      BaseSettings.MAINVIEW_KEY + '/',
      { outlets: { mainbottom: [AppSettings.CHART_GENERAL_PURPOSE, AppSettings.CORRELATION_CHART] } }
    ]);
  }

  private isChartShow(): boolean {
    return this.chartDataService.shown;
  }

  private addSelectedChartPair(): void {
    const columnId = this.securityCurrencyColumn?.idSecuritycurrency;
    const rowId = this.selectedEntity()?.idSecuritycurrency;
    if (columnId == null || rowId == null) return;
    const pair = [columnId, rowId].sort((a, b) => a - b);
    this.chartPairs[pair.join(',')] = pair;
  }

  /** Reloads all selected pairs together so every series has the same common trading dates. */
  private loadChartPairs(): void {
    this.chartRequest?.unsubscribe();
    this.chartDataService.publish(null);
    const pairs = Object.values(this.chartPairs);
    if (!pairs.length) {
      return;
    }
    const set = this.correlationSet();
    const id = set?.idCorrelationSet;
    if (!set || id == null) return;
    const title = 'CORRELATION_ROLLING|' + this.childToParent().getPeriodAndRollingWithParamPrefix().join('|');
    this.chartRequest = this.correlationSetService
      .getRollingCorrelations(id, pairs)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (results: CorrelationRollingResult[]) =>
          this.chartDataService.publish({
            results,
            title,
            includeDividends: set.includeDividends,
            adjustCurrency: set.adjustCurrency
          }),
        error: () => this.chartDataService.publish(null)
      });
  }
}

/**
 * Interface for communication between child correlation table component and parent component.
 */
export interface ChildToParent {
  /**
   * Refreshes data in the parent component.
   * @param correlationSet The updated correlation set or null
   */
  refreshData(correlationSet: CorrelationSet | null): void;

  /** Rebuilds the menus after asynchronously loaded instrument limits change. */
  refreshMenus(): void;

  /**
   * Gets period and rolling parameters with prefix for display.
   * @returns Array of formatted parameter strings
   */
  getPeriodAndRollingWithParamPrefix(): string[];
}
