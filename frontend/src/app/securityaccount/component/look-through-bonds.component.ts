import { Component, DestroyRef, OnDestroy, effect, inject, input, signal, untracked, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateModule } from '@ngx-translate/core';
import { Subscription, finalize } from 'rxjs';
import type { BondStructure } from '../../entities/view/look.through';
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
import { SectorService } from '../../sector/service/sector.service';
import { AppSettings } from '../../shared/app.settings';
import { AppHelpIds } from '../../shared/help/help.ids';
import { SectorAllocationChartService } from '../service/sector.allocation.chart.service';
import { SecurityaccountService } from '../service/securityaccount.service';
import { LookThroughBondTableComponent } from './look-through-bond-table.component';
import { SectorReportInfoComponent } from './sector-report-info.component';

/** The parameters of the bond structure report. */
interface BondStructureFormModel {
  untilDate: Date | null;
}

/**
 * Direct and indirect debt positions grouped by reporting asset class, bond issuer type and market class. The table
 * and the chart in the lower display area share the same response, including the class totals and closing rows.
 */
@Component({
  selector: 'look-through-bonds',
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
        </div>
        <look-through-bond-table [allocation]="data" />
        <sector-report-info [info]="data" />
      }
    </div>
  `,
  imports: [TranslateModule, SignalDynamicFormComponent, LookThroughBondTableComponent, SectorReportInfoComponent]
})
export class LookThroughBondsComponent extends ShowRecordConfigBase implements IGlobalMenuAttach, OnDestroy {
  /** Portfolio of the route; null for the tenant. */
  readonly id = input<number | null>(null);

  private readonly securityaccountService = inject(SecurityaccountService);
  private readonly activePanelService = inject(ActivePanelService);
  private readonly chartService = inject(SectorAllocationChartService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly sectorPanelLauncher = inject(SectorPanelLauncherService);
  private readonly form = viewChild<SignalDynamicFormComponent<BondStructureFormModel>>('form');

  readonly formConfig: FormConfig = AppHelper.getDefaultFormConfig(this.gps, 2, null, true);
  readonly config: FieldFormGroup[] = [
    DynamicFieldHelper.createFieldPcalendarHeqF(DataType.DateString, 'untilDate', true, { usedLayoutColumns: 6 }),
    DynamicFieldHelper.createSubmitButton('APPLY')
  ];
  readonly startValues: BondStructureFormModel = {
    untilDate: new Date()
  };

  /** Coverage of identified bond-group exposure by known issuer type and known market class. */
  readonly coverageFields: ColumnConfig[] = [
    this.percentField('issuerTypeCoverage', 'ISSUER_TYPE_COVERAGE'),
    this.percentField('marketClassCoverage', 'MARKET_CLASS_COVERAGE')
  ];

  readonly allocation = signal<BondStructure | null>(null);

  private parameters: BondStructureFormModel = { ...this.startValues };
  private readRequest?: Subscription;
  private menuRequest?: Subscription;

  constructor() {
    super();
    TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config, false);
    this.translateHeaders(
      this.coverageFields.map((field) => field.headerKey),
      this.coverageFields
    );
    effect(() => {
      this.id();
      untracked(() => this.readData());
    });
    // A proxy or another decision saved in the sector panel of a listed security changes this view.
    this.sectorPanelLauncher.changed$.pipe(takeUntilDestroyed()).subscribe(() => this.readData());
    inject(SectorService)
      .marketClassChanged$.pipe(takeUntilDestroyed())
      .subscribe(() => this.readData());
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

  /** Reads the bond structure with the parameters of the form. */
  submit(): void {
    const form = this.form();
    const untilDate = form?.value('untilDate') as Date | null | undefined;
    if (!form || !untilDate) {
      form?.enableSubmit();
      return;
    }
    this.parameters = { untilDate };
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
      .getBondStructure(this.id(), parameters.untilDate)
      .pipe(
        takeUntilDestroyed(this.destroyRef),
        finalize(() => this.form()?.enableSubmit())
      )
      .subscribe((allocation) => {
        this.allocation.set(allocation);
        this.chartService.publish({ titleKey: 'BONDS', allocation });
      });
  }

  private percentField(field: string, headerKey: string): ColumnConfig {
    return ShowRecordConfigBase.createColumnConfig(DataType.Numeric, field, headerKey, true, false, {
      headerSuffix: '%',
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION
    });
  }
}
