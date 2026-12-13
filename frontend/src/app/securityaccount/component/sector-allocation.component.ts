import { Component, DestroyRef, OnDestroy, effect, inject, input, signal, untracked, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Router } from '@angular/router';
import { TranslateModule } from '@ngx-translate/core';
import { MenuItem } from '@openng/optimus-ui/api';
import { Subscription, finalize } from 'rxjs';
import type { SectorAllocation } from '../../entities/view/sector.allocation';
import { BaseSettings } from '../../lib/base.settings';
import { ColumnConfig } from '../../lib/datashowbase/column.config';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { FormConfig } from '../../lib/dynamic-form/models/form.config';
import type { FieldFormGroup } from '../../lib/dynamic-form/models/form.group.definition';
import { SignalDynamicFormComponent } from '../../lib/dynamic-form/signal/signal-dynamic-form.component';
import { AppHelper } from '../../lib/helper/app.helper';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { HelpIds } from '../../lib/help/help.ids';
import type { PanelClickEvent } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { IGlobalMenuAttach } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../lib/mainmenubar/service/active.panel.service';
import { AppSettings } from '../../shared/app.settings';
import { ChartData } from '../../shared/chart/plotly.helper';
import { ChartDataService } from '../../shared/chart/service/chart.data.service';
import { sectorAllocationChartKind, sectorRowLabelKey } from '../model/sector.allocation.display';
import { SecurityaccountService } from '../service/securityaccount.service';
import { SectorAllocationTableComponent } from './sector-allocation-table.component';
import { SectorReportInfoComponent } from './sector-report-info.component';

/** The parameters of the allocation. */
interface SectorAllocationFormModel {
  untilDate: Date | null;
  includeClosedPosition: boolean;
  includeCash: boolean;
  macroGroups: boolean;
}

/**
 * Sector allocation of the tenant or of one portfolio: every position is split across the economic sectors by its
 * published weights, so a fund contributes to several rows, unlike the grouping by dominant sector of the securities
 * account report. The server computes every amount; this view sets the parameters, shows the coverage above the rows
 * and the as-of figures of the classification below them, and draws the rows in the general purpose chart.
 */
@Component({
  selector: 'sector-allocation',
  template: `
    <div
      class="data-container"
      (click)="onComponentClick($event)"
      [class.active-border]="isActivated()"
      [class.passiv-border]="!isActivated()">
      <signal-dynamic-form
        [config]="config"
        [formConfig]="formConfig"
        [values]="startValues"
        #form="signalDynamicForm"
        (submitBt)="submit()" />
      @if (allocation(); as data) {
        <div class="d-flex flex-wrap gap-4 mb-2">
          @for (coverageField of coverageFields; track coverageField.field) {
            <span>
              <strong>{{ coverageField.headerTranslated }}:</strong>
              {{ getValueByPath(data, coverageField) }}
            </span>
          }
        </div>
        <sector-allocation-table [allocation]="data" />
        <sector-report-info [info]="data" />
      }
    </div>
  `,
  imports: [TranslateModule, SignalDynamicFormComponent, SectorAllocationTableComponent, SectorReportInfoComponent]
})
export class SectorAllocationComponent extends ShowRecordConfigBase implements IGlobalMenuAttach, OnDestroy {
  /** Portfolio of the route; absent for the tab of the client. */
  readonly id = input<number | null, unknown>(null, {
    transform: (value: unknown) => (value == null || value === '' ? null : Number(value))
  });

  private readonly securityaccountService = inject(SecurityaccountService);
  private readonly activePanelService = inject(ActivePanelService);
  private readonly chartDataService = inject(ChartDataService);
  private readonly router = inject(Router);
  private readonly destroyRef = inject(DestroyRef);
  private readonly form = viewChild<SignalDynamicFormComponent<SectorAllocationFormModel>>('form');

  readonly formConfig: FormConfig = AppHelper.getDefaultFormConfig(this.gps, 2, null, true);
  readonly config: FieldFormGroup[] = [
    DynamicFieldHelper.createFieldPcalendarHeqF(DataType.DateString, 'untilDate', true, { usedLayoutColumns: 3 }),
    DynamicFieldHelper.createFieldCheckbox('includeClosedPosition', 'SHOW_CLOSE_POSITION', { usedLayoutColumns: 3 }),
    DynamicFieldHelper.createFieldCheckboxHeqF('includeCash', { usedLayoutColumns: 3 }),
    DynamicFieldHelper.createFieldCheckboxHeqF('macroGroups', { usedLayoutColumns: 3 }),
    DynamicFieldHelper.createSubmitButton('APPLY')
  ];
  readonly startValues: SectorAllocationFormModel = {
    untilDate: new Date(),
    includeClosedPosition: false,
    includeCash: false,
    macroGroups: false
  };

  /** Coverage of the economic exposure, shown above the rows. */
  readonly coverageFields: ColumnConfig[] = [
    this.percentField('coverage.economic', 'SECTOR_COVERAGE_ECONOMIC'),
    this.percentField('coverage.canonical', 'SECTOR_COVERAGE_CANONICAL'),
    this.percentField('coverage.categoryEstimate', 'SECTOR_COVERAGE_CATEGORY_ESTIMATE'),
    this.percentField('coverage.nonEquity', 'OTHER_ASSETS'),
    this.percentField('coverage.unclassified', 'UNCLASSIFIED')
  ];

  readonly allocation = signal<SectorAllocation | null>(null);

  private parameters: SectorAllocationFormModel = { ...this.startValues };
  private readRequest?: Subscription;
  private chartRequest?: Subscription;
  private menuRequest?: Subscription;

  constructor() {
    super();
    TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config, false);
    this.translateHeaders(
      this.coverageFields.map((field) => field.headerKey),
      this.coverageFields
    );
    // A reused portfolio route changes only its id, which must load the allocation of the other portfolio.
    effect(() => {
      this.id();
      untracked(() => this.readData());
    });
    this.onComponentClick(null);
  }

  isActivated(): boolean {
    return this.activePanelService.isActivated(this);
  }

  onComponentClick(event: PanelClickEvent | null): void {
    if (event?.consumedGT) {
      return;
    }
    this.menuRequest?.unsubscribe();
    const showMenu: MenuItem[] = [{ label: 'SHOW_CHART', command: () => this.showChart() }];
    this.menuRequest = TranslateHelper.translateMenuItems$(showMenu, this.translateService)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((translated) => this.activePanelService.activatePanel(this, { showMenu: translated }));
  }

  hideContextMenu(): void {}

  callMeDeactivate(): void {}

  getHelpContextId(): string {
    return HelpIds.HELP_PORTFOLIOS_SECTOR_ALLOCATION;
  }

  ngOnDestroy(): void {
    this.activePanelService.destroyPanel(this);
  }

  /** Reads the allocation with the parameters of the form. */
  submit(): void {
    const form = this.form();
    const untilDate = form?.value('untilDate') as Date | null | undefined;
    if (!form || !untilDate) {
      form?.enableSubmit();
      return;
    }
    this.parameters = {
      untilDate,
      includeClosedPosition: !!form.value('includeClosedPosition'),
      includeCash: !!form.value('includeCash'),
      macroGroups: !!form.value('macroGroups')
    };
    this.readData();
  }

  /** A newer read replaces a pending one, so a slow answer for another portfolio cannot overwrite it. */
  private readData(): void {
    const parameters = this.parameters;
    if (!parameters.untilDate) {
      return;
    }
    this.readRequest?.unsubscribe();
    this.readRequest = this.securityaccountService
      .getSectorAllocation(
        this.id(),
        parameters.includeClosedPosition,
        parameters.untilDate,
        parameters.includeCash,
        parameters.macroGroups
      )
      .pipe(
        takeUntilDestroyed(this.destroyRef),
        finalize(() => this.form()?.enableSubmit())
      )
      .subscribe((allocation) => {
        this.allocation.set(allocation);
        this.sendChart();
      });
  }

  private percentField(field: string, headerKey: string): ColumnConfig {
    return ShowRecordConfigBase.createColumnConfig(DataType.Numeric, field, headerKey, true, false, {
      headerSuffix: '%',
      maxFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION
    });
  }

  /** Opens the general purpose chart, which then requests the rows of this view. */
  private showChart(): void {
    this.chartRequest ??= this.chartDataService.requestFromChart$
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((id) => id === AppSettings.SECTOR_ALLOCATION_KEY && this.sendChart());
    this.router.navigate([
      BaseSettings.MAINVIEW_KEY + '/',
      { outlets: { mainbottom: [AppSettings.CHART_GENERAL_PURPOSE, AppSettings.SECTOR_ALLOCATION_KEY] } }
    ]);
  }

  /** Publishes the current rows to an open chart; a chart that is not shown receives them when it asks. */
  private sendChart(): void {
    const allocation = this.allocation();
    if (!allocation || !this.chartDataService.isChartOfIdShown(AppSettings.SECTOR_ALLOCATION_KEY)) {
      return;
    }
    this.translateService
      .get(['SECTOR_ALLOCATION', ...allocation.rows.map(sectorRowLabelKey)])
      .subscribe((texts: Record<string, string>) =>
        this.chartDataService.sentToChart(this.chartData(allocation, texts))
      );
  }

  private chartData(allocation: SectorAllocation, texts: Record<string, string>): Partial<ChartData> {
    const kind = sectorAllocationChartKind(allocation.rows, allocation.denominator);
    const labels = allocation.rows.map((row) => texts[sectorRowLabelKey(row)]);
    const amounts = allocation.rows.map((row) => row.amount);
    const data =
      kind === 'pie'
        ? [{ type: 'pie', labels, values: amounts, sort: false, hoverinfo: 'label+percent+value' }]
        : kind === 'bar'
          ? [{ type: 'bar', orientation: 'h', x: amounts, y: labels, hoverinfo: 'x+y' }]
          : [];
    return {
      data,
      layout: { title: { text: texts['SECTOR_ALLOCATION'] }, yaxis: { automargin: true, autorange: 'reversed' } },
      options: {}
    };
  }
}
