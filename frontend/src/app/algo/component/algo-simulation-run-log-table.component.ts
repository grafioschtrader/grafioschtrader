import type { PanelClickEvent } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { httpResource } from '@angular/common/http';
import { Component, computed, effect, inject, untracked } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import { TranslateValue } from '../../lib/datashowbase/column.config';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { FilterType } from '../../lib/datashowbase/filter.type';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { HelpIds } from '../../lib/help/help.ids';
import { reportResourceErrors } from '../../lib/login/service/resource.error.report';
import { IGlobalMenuAttach } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../lib/mainmenubar/service/active.panel.service';
import { AlgoSimulationRunLog, toRunLogRow } from '../model/algo-simulation-run-log';
import { AlgoSimulationRunLogService } from '../service/algo-simulation-run-log.service';

/**
 * The simulation run log of the instance, a tab of the administrator view: one row per replay request with its start
 * profile and its measured outcome. Read only; the replay writes the rows and the retention removes them. The figures
 * that compare runs come first, the rest of the profile is available through the column selection.
 */
@Component({
  selector: 'algo-simulation-run-log-table',
  imports: [ConfigurableTableComponent, TranslateModule],
  template: `
    <configurable-table
      [data]="rows()"
      [loading]="runLogResource.isLoading()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="idRunLog"
      [selectionMode]="null"
      [multiSortMeta]="multiSortMeta"
      [customSortFn]="customSorter"
      [valueGetterFn]="valueGetter"
      [baseLocale]="baseLocale"
      [hasFilter]="hasFilter"
      [paginator]="true"
      [rows]="rowsPerPage ?? 20"
      (pageChange)="onPage($event)"
      [containerClass]="{
        'data-container-full': true,
        'active-border': isActivated(),
        'passiv-border': !isActivated()
      }"
      (componentClick)="onComponentClick($event)">
      <h4 caption>{{ 'ALGO_SIMULATION_RUN_LOG' | translate }}</h4>
    </configurable-table>
  `
})
export class AlgoSimulationRunLogTableComponent extends TableConfigBase implements IGlobalMenuAttach {
  private readonly runLogService = inject(AlgoSimulationRunLogService);
  private readonly activePanelService = inject(ActivePanelService);

  readonly runLogResource = httpResource<AlgoSimulationRunLog[]>(() => this.runLogService.getRunLogRequest());
  readonly rows = computed(() => (this.runLogResource.hasValue() ? this.runLogResource.value().map(toRunLogRow) : []));

  constructor() {
    super();
    this.rowsPerPage = 20;
    this.defineColumns();
    this.multiSortMeta.push({ field: 'finishedAt', order: -1 });
    this.prepareTableAndTranslate();
    reportResourceErrors(this.runLogResource, this.runLogService);
    effect(() => {
      const rows = this.rows();
      untracked(() => {
        this.createTranslatedValueStoreAndFilterField(rows);
        this.prepareFilter(rows);
      });
    });
  }

  private defineColumns(): void {
    const int = DataType.NumericInteger;
    this.addColumnFeqH(DataType.DateTimeSecondString, 'finishedAt', true, false);
    this.addColumn(DataType.String, 'outcome', 'RUN_OUTCOME', true, false, {
      translateValues: TranslateValue.NORMAL,
      filterType: FilterType.withOptions
    });
    this.addColumnFeqH(DataType.DateString, 'openingDate', false, true);
    this.addColumnFeqH(DataType.DateString, 'endDate', false, true);
    this.addColumnFeqH(int, 'tradingDaysPlanned', true, true);
    this.addColumnFeqH(int, 'tradingDaysDone', true, true);
    this.addColumnFeqH(int, 'instruments', true, true);
    this.addColumnFeqH(DataType.String, 'strategyImpls', true, true, { filterType: FilterType.withOptions });
    this.addColumnFeqH(int, 'meanReversionScopes', true, true);
    this.addColumnFeqH(int, 'exposureSeriesDaily', true, true);
    this.addColumnFeqH(int, 'exposureSeriesWeekly', true, true);
    this.addColumnFeqH(int, 'exposureSeriesMonthly', true, true);
    [
      'currencies',
      'securityAccounts',
      'cashAccounts',
      'algoClasses',
      'rebalancingPerYear',
      'cashStandingOrders',
      'securityStandingOrders',
      'openingTransactions'
    ].forEach((field) => this.addColumnFeqH(int, field, false, true));
    ['applyTaxModels', 'generateBondCoupons', 'custodyModelled', 'feeModelActive', 'openingWithPositions'].forEach(
      (field) => this.addColumnFeqH(DataType.Boolean, field, false, true)
    );
    this.addColumnFeqH(int, 'durationMs', true, true);
    this.addColumnFeqH(DataType.Numeric, 'msPerTradingDay', true, true, { maxFractionDigits: 1 });
    [
      'msPrepare',
      'msInit',
      'msValuation',
      'msRebalancing',
      'msExposure',
      'msMeanReversion',
      'msIncome',
      'msFinish',
      'msOther'
    ].forEach((field) => this.addColumnFeqH(int, field, true, true));
    this.addColumnFeqH(DataType.String, 'failedStep', true, true);
    [
      'timelineDates',
      'securitiesEnd',
      'checkpoints',
      'exposureChecks',
      'eventsWritten',
      'transactionsBooked',
      'processors'
    ].forEach((field) => this.addColumnFeqH(int, field, false, true));
    this.addColumnFeqH(DataType.Boolean, 'overlapped', true, true);
    this.addColumnFeqH(DataType.String, 'gtVersion', true, true, { filterType: FilterType.withOptions });
  }

  isActivated(): boolean {
    return this.activePanelService.isActivated(this);
  }

  hideContextMenu(): void {}

  callMeDeactivate(): void {}

  onComponentClick(event: PanelClickEvent): void {
    this.activePanelService.activatePanel(this, { showMenu: this.getMenuShowOptions(), editMenu: null });
  }

  public getHelpContextId(): string {
    return HelpIds.HELP_ALGO_SIMULATION_RUN_LOG;
  }
}
