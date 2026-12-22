import { Component, DestroyRef, OnDestroy, effect, inject, input, signal, untracked, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateModule } from '@ngx-translate/core';
import { Subscription, finalize } from 'rxjs';
import type { CommodityStructure } from '../../entities/view/look.through';
import { ColumnConfig } from '../../lib/datashowbase/column.config';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { FormConfig } from '../../lib/dynamic-form/models/form.config';
import type { FieldFormGroup } from '../../lib/dynamic-form/models/form.group.definition';
import { SignalDynamicFormComponent } from '../../lib/dynamic-form/signal/signal-dynamic-form.component';
import { AppHelper } from '../../lib/helper/app.helper';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import type { PanelClickEvent } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { IGlobalMenuAttach } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../lib/mainmenubar/service/active.panel.service';
import { SectorPanelLauncherService } from '../../sector/service/sector.panel.launcher.service';
import { AppSettings } from '../../shared/app.settings';
import { AppHelpIds } from '../../shared/help/help.ids';
import { commodityStructureChartData } from '../model/sector.allocation.chart';
import { SectorAllocationChartService } from '../service/sector.allocation.chart.service';
import { SecurityaccountService } from '../service/securityaccount.service';
import { LookThroughCommodityTableComponent } from './look-through-commodity-table.component';
import { SectorReportInfoComponent } from './sector-report-info.component';

/** Parameters of the commodity structure report. */
interface CommodityStructureFormModel {
  untilDate: Date | null;
  groupOnly: boolean | null;
}

/**
 * Two-level commodity exposure breakdown of held COMMODITIES positions, sharing the loaded response between table and
 * chart in the lower display area.
 */
@Component({
  selector: 'look-through-commodities',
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
          @for (figure of coverageFields; track figure.field) {
            <span>
              <strong>{{ figure.headerTranslated }}:</strong>
              {{ getValueByPath(data, figure) }}
            </span>
          }
          @if (data.nonCommodityShare != null && data.nonCommodityShare > 0) {
            <span>
              <strong>{{ nonCommodityField.headerTranslated }}:</strong>
              {{ getValueByPath(data, nonCommodityField) }}
            </span>
          }
        </div>
        <look-through-commodity-table [allocation]="data" />
        <sector-report-info [info]="data" />
      }
    </div>
  `,
  imports: [TranslateModule, SignalDynamicFormComponent, LookThroughCommodityTableComponent, SectorReportInfoComponent]
})
export class LookThroughCommoditiesComponent extends ShowRecordConfigBase implements IGlobalMenuAttach, OnDestroy {
  /** Portfolio of the route; null for the tenant. */
  readonly id = input<number | null>(null);

  private readonly securityaccountService = inject(SecurityaccountService);
  private readonly activePanelService = inject(ActivePanelService);
  private readonly chartService = inject(SectorAllocationChartService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly sectorPanelLauncher = inject(SectorPanelLauncherService);
  private readonly form = viewChild<SignalDynamicFormComponent<CommodityStructureFormModel>>('form');

  readonly formConfig: FormConfig = AppHelper.getDefaultFormConfig(this.gps, 2, null, true);
  readonly config: FieldFormGroup[] = [
    DynamicFieldHelper.createFieldPcalendarHeqF(DataType.DateString, 'untilDate', true, { usedLayoutColumns: 5 }),
    DynamicFieldHelper.createFieldCheckboxHeqF('groupOnly', { usedLayoutColumns: 4 }),
    DynamicFieldHelper.createSubmitButton('APPLY')
  ];
  readonly startValues: CommodityStructureFormModel = {
    untilDate: new Date(),
    groupOnly: false
  };

  readonly coverageFields: ColumnConfig[] = [
    this.percentField('groupCoverage', 'COMMODITY_GROUP_COVERAGE'),
    this.percentField('typeCoverage', 'COMMODITY_TYPE_COVERAGE')
  ];
  readonly nonCommodityField: ColumnConfig = this.percentField('nonCommodityShare', 'NON_COMMODITY');

  readonly allocation = signal<CommodityStructure | null>(null);

  private parameters: CommodityStructureFormModel = { ...this.startValues };
  private readRequest?: Subscription;
  private menuRequest?: Subscription;

  constructor() {
    super();
    TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config, false);
    const allCoverageFields = [...this.coverageFields, this.nonCommodityField];
    this.translateHeaders(
      allCoverageFields.map((field) => field.headerKey),
      allCoverageFields
    );
    effect(() => {
      this.id();
      untracked(() => this.readData());
    });
    this.sectorPanelLauncher.changed$.pipe(takeUntilDestroyed()).subscribe(() => this.readData());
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
    this.menuRequest = this.chartService.showMenu$
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((showMenu) => this.activePanelService.activatePanel(this, { showMenu }));
  }

  hideContextMenu(): void {}

  callMeDeactivate(): void {}

  getHelpContextId(): string {
    return AppHelpIds.HELP_PORTFOLIOS_LOOK_THROUGH;
  }

  ngOnDestroy(): void {
    this.activePanelService.destroyPanel(this);
  }

  submit(): void {
    const form = this.form();
    const untilDate = form?.value('untilDate') as Date | null | undefined;
    if (!form || !untilDate) {
      form?.enableSubmit();
      return;
    }
    this.parameters = { untilDate, groupOnly: form.value('groupOnly') === true };
    this.readData();
  }

  private readData(): void {
    const parameters = this.parameters;
    if (!parameters.untilDate) {
      return;
    }
    this.readRequest?.unsubscribe();
    this.readRequest = this.securityaccountService
      .getCommodityStructure(this.id(), parameters.untilDate, parameters.groupOnly === true)
      .pipe(
        takeUntilDestroyed(this.destroyRef),
        finalize(() => this.form()?.enableSubmit())
      )
      .subscribe((allocation) => {
        this.allocation.set(allocation);
        this.chartService.publish({ titleKey: 'COMMODITIES', allocation: commodityStructureChartData(allocation) });
      });
  }

  private percentField(field: string, headerKey: string): ColumnConfig {
    return ShowRecordConfigBase.createColumnConfig(DataType.Numeric, field, headerKey, true, false, {
      headerSuffix: '%',
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION
    });
  }
}
