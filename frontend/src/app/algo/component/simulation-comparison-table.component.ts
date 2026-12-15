import type { PanelClickEvent } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { httpResource } from '@angular/common/http';
import { afterNextRender, Component, computed, effect, inject, untracked, viewChild } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import { ColumnConfig, OptionalParams, TranslateValue } from '../../lib/datashowbase/column.config';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { FilterType } from '../../lib/datashowbase/filter.type';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { reportResourceErrors } from '../../lib/login/service/resource.error.report';
import { IGlobalMenuAttach } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../lib/mainmenubar/service/active.panel.service';
import { AppSettings } from '../../shared/app.settings';
import { HelpIds } from '../../lib/help/help.ids';
import { TenantService } from '../../tenant/service/tenant.service';
import { SimulationComparisonRow } from '../model/simulation.comparison';
import { SimulationFailureMessage, splitSimulationFailureMessage, SimulationRunStatus } from '../model/simulation.run';

/** One card of the expanded row: a legend and the figures shown under it. */
interface DetailGroup {
  legend: string;
  fields: ColumnConfig[];
}

/**
 * Compares the latest historical replays of all simulation environments of the main tenant, a tab of the rule-based
 * trading root. Each row is one environment, because an environment keeps only its latest replay. The columns hold the
 * figures that rank one run against another and can be filtered; the expanded row shows what explains a result: the
 * assumptions it was calculated under, its income and costs and the course of the run. Read only; the replay itself is
 * started and inspected in the view of its environment.
 *
 * Only completed runs have figures, so the status filter starts on completed runs and can be cleared to see all.
 */
@Component({
  selector: 'simulation-comparison-table',
  imports: [ConfigurableTableComponent, TranslateModule],
  template: `
    <configurable-table
      [data]="rows()"
      [loading]="comparisonResource.isLoading()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="idTenant"
      [selectionMode]="null"
      [multiSortMeta]="multiSortMeta"
      [customSortFn]="customSorter"
      [valueGetterFn]="valueGetter"
      [baseLocale]="baseLocale"
      [hasFilter]="hasFilter"
      [expandable]="true"
      [expandedRowTemplate]="detail"
      [containerClass]="{
        'data-container-full': true,
        'active-border': isActivated(),
        'passiv-border': !isActivated()
      }"
      (componentClick)="onComponentClick($event)">
      <div caption>
        <h4>{{ 'SIMULATION_COMPARISON' | translate }}</h4>
        <p>{{ 'SIMULATION_COMPARISON_HINT' | translate }}</p>
      </div>
    </configurable-table>

    <ng-template #detail let-row>
      <div class="fcontainer">
        @for (group of detailGroups; track group.legend) {
          <fieldset class="out-border fbox">
            <legend class="out-border-legend">{{ group.legend | translate }}</legend>
            @for (field of group.fields; track field.field) {
              <div class="row">
                <div class="col-md-7 showlabel text-end">{{ field.headerTranslated }}:</div>
                <div class="col-md-5 nopadding wrap">
                  @if (field.dataType === DataType.Boolean) {
                    @let checked = getValueByPath(row, field);
                    <span><i class="gt-icon" [class.pi]="checked" [class.pi-check]="checked"></i></span>
                  } @else {
                    {{ getValueByPath(row, field) }}
                  }
                </div>
              </div>
            }
            @if (group.legend === ASSUMPTIONS) {
              <div class="row">
                <div class="col-md-7 showlabel text-end">{{ 'INITIALIZATION_MODE' | translate }}:</div>
                <div class="col-md-5 nopadding wrap">
                  {{ row.initializationMode ? (row.initializationMode | translate) : '' }}
                </div>
              </div>
            }
            @if (group.legend === RUN_STATE) {
              @if (failure(row); as failureValue) {
                <div class="row">
                  <div class="col-md-7 showlabel text-end">{{ 'FAILURE_MESSAGE' | translate }}:</div>
                  <div class="col-md-5 nopadding wrap" role="alert">
                    {{ failureValue.key | translate }}
                    @if (failureValue.detail) {
                      : {{ failureValue.detail }}
                    }
                  </div>
                </div>
              }
            }
          </fieldset>
        }
        @let conventionKeys = conventions(row);
        @if (conventionKeys.length > 0) {
          <fieldset class="out-border fbox">
            <legend class="out-border-legend">{{ 'CONVENTIONS' | translate }}</legend>
            <ul>
              @for (convention of conventionKeys; track convention) {
                <li>{{ convention | translate }}</li>
              }
            </ul>
          </fieldset>
        }
      </div>
    </ng-template>
  `
})
export class SimulationComparisonTableComponent extends TableConfigBase implements IGlobalMenuAttach {
  private readonly tenantService = inject(TenantService);
  private readonly activePanelService = inject(ActivePanelService);

  protected readonly ASSUMPTIONS = 'SIMULATION_COMPARISON_ASSUMPTIONS';
  protected readonly RUN_STATE = 'SIMULATION_RUN_STATE';

  private readonly configurableTable = viewChild(ConfigurableTableComponent);

  readonly comparisonResource = httpResource<SimulationComparisonRow[]>(() =>
    this.tenantService.getSimulationComparisonRequest()
  );
  readonly rows = computed(() => (this.comparisonResource.hasValue() ? this.comparisonResource.value() : []));

  /** The cards of the expanded row, in the order they are shown. */
  readonly detailGroups: DetailGroup[] = [];

  /** Set once the status filter was put on completed runs, so a filter the reader cleared stays cleared. */
  private statusFilterPreset = false;

  constructor() {
    super();
    this.defineColumns();
    this.defineDetailGroups();
    this.multiSortMeta.push({ field: 'annualizedReturn', order: -1 });
    this.prepareTableAndTranslate();
    reportResourceErrors(this.comparisonResource, this.tenantService);
    effect(() => {
      const rows = this.rows();
      untracked(() => {
        this.createTranslatedValueStoreAndFilterField(rows);
        this.prepareFilter(rows);
        this.presetStatusFilter(rows);
      });
    });
  }

  /** The columns that rank one run against another; every one of them can be filtered. */
  private defineColumns(): void {
    const filter = FilterType.likeDataType;
    const percent: OptionalParams = {
      headerSuffix: '%',
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION,
      filterType: filter
    };
    this.addColumn(DataType.String, 'tenantName', 'SIMULATION_ENVIRONMENT', true, false, { filterType: filter });
    this.addColumn(DataType.String, 'algoTopName', 'ALGO_TOP', true, true, { filterType: FilterType.withOptions });
    this.addColumnFeqH(DataType.String, 'status', true, true, {
      translateValues: TranslateValue.NORMAL,
      filterType: FilterType.withOptions
    });
    this.addColumnFeqH(DataType.DateString, 'openingDate', true, true, { filterType: filter });
    this.addColumnFeqH(DataType.DateString, 'endDate', true, true, { filterType: filter });
    this.addColumnFeqH(DataType.Numeric, 'years', true, true, { maxFractionDigits: 2, filterType: filter });
    this.addColumnFeqH(DataType.String, 'currency', true, true, { filterType: FilterType.withOptions });
    this.addColumnFeqH(DataType.Numeric, 'endEquity', true, true, {
      currencyPrecisionField: 'currency',
      filterType: filter
    });
    this.addColumnFeqH(DataType.Numeric, 'totalReturn', true, true, { ...percent, gainLossColor: true });
    this.addColumnFeqH(DataType.Numeric, 'annualizedReturn', true, true, { ...percent, gainLossColor: true });
    this.addColumnFeqH(DataType.Numeric, 'maxDrawdown', true, true, percent);
    this.addColumnFeqH(DataType.NumericInteger, 'maxDrawdownDurationDays', true, true, { filterType: filter });
    this.addColumnFeqH(DataType.Numeric, 'sharpeRatio', true, true, { maxFractionDigits: 2, filterType: filter });
    this.addColumnFeqH(DataType.Numeric, 'calmarRatio', true, true, { maxFractionDigits: 2, filterType: filter });
    this.addColumnFeqH(DataType.NumericInteger, 'totalTrades', true, true, { filterType: filter });
    this.addColumnFeqH(DataType.Numeric, 'winRate', true, true, percent);
  }

  /** The figures of the expanded row, which explain a result rather than rank it. */
  private defineDetailGroups(): void {
    const amount: OptionalParams = { currencyPrecisionField: 'currency' };
    this.addDetailGroup(this.ASSUMPTIONS, [
      [DataType.Boolean, 'applyTaxModels'],
      [DataType.Boolean, 'generateBondCoupons'],
      [DataType.NumericInteger, 'dividendPaymentDelayDays']
    ]);
    this.addDetailGroup('SIMULATION_RUN_PERFORMANCE', [
      [DataType.Numeric, 'startEquity', amount],
      [DataType.Numeric, 'investedCapital', amount],
      [DataType.Numeric, 'gain', amount],
      [DataType.NumericInteger, 'winningTrades'],
      [DataType.NumericInteger, 'losingTrades']
    ]);
    this.addDetailGroup('SIMULATION_COMPARISON_INCOME', [
      [DataType.Numeric, 'paidDividends', amount],
      [DataType.Numeric, 'dividendReceivables', amount],
      [DataType.Numeric, 'fxMarkupPaid', amount],
      [DataType.NumericInteger, 'fxUncoveredConversions']
    ]);
    this.addDetailGroup(this.RUN_STATE, [
      [DataType.DateTimeSecondString, 'startedAt'],
      [DataType.DateTimeSecondString, 'finishedAt'],
      [DataType.NumericInteger, 'runSeconds'],
      [DataType.NumericInteger, 'tradingDaysTotal'],
      [DataType.NumericInteger, 'tradingDaysDone']
    ]);
  }

  private addDetailGroup(legend: string, definitions: [DataType, string, OptionalParams?][]): void {
    const fields = definitions.map(([dataType, field, optionalParams]) =>
      ShowRecordConfigBase.createColumnConfigFeqH(dataType, field, true, false, optionalParams)
    );
    this.translateHeaders(
      fields.map((field) => field.headerKey),
      fields
    );
    this.detailGroups.push({ legend, fields });
  }

  /**
   * Puts the status filter on completed runs when the first rows arrive, since only those carry figures. Applied after
   * the rows are rendered, because the table filters the rows it holds.
   */
  private presetStatusFilter(rows: SimulationComparisonRow[]): void {
    if (this.statusFilterPreset || rows.length === 0) {
      return;
    }
    this.statusFilterPreset = true;
    afterNextRender(() => this.configurableTable()?.table()?.filter([SimulationRunStatus.COMPLETED], 'status', 'in'), {
      injector: this.injector
    });
  }

  /** The convention keys a run was calculated under, each a translatable text. */
  conventions(row: SimulationComparisonRow): string[] {
    return row.conventions?.split(' ').filter(Boolean) ?? [];
  }

  failure(row: SimulationComparisonRow): SimulationFailureMessage | undefined {
    return splitSimulationFailureMessage(row.failureMessage);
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
    return HelpIds.HELP_ALGO_HISTORICAL_RUN;
  }
}
