import { Component, DestroyRef, OnDestroy, effect, inject, input, signal, untracked, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateModule } from '@ngx-translate/core';
import { Subscription, finalize } from 'rxjs';
import type { LookThrough } from '../../entities/view/look.through';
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
import { AppSettings } from '../../shared/app.settings';
import { AppHelpIds } from '../../shared/help/help.ids';
import { SecurityaccountService } from '../service/securityaccount.service';
import { LookThroughCompanyTableComponent } from './look-through-company-table.component';
import { LookThroughFundTableComponent } from './look-through-fund-table.component';
import { SectorReportInfoComponent } from './sector-report-info.component';

/** The parameters of the look-through. */
interface LookThroughFormModel {
  untilDate: Date | null;
  includeClosedPosition: boolean;
  includeCash: boolean;
}

/**
 * The companies behind the positions of the tenant or of one portfolio. The server combines the direct equities with
 * the identified holdings of the funds per company and closes the amounts on the denominator; this view sets the
 * parameters, shows the concentration figures and, while no fund has single holdings, a hint where they come from.
 */
@Component({
  selector: 'look-through-companies',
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
      @if (lookThrough(); as data) {
        @if (data.singleHoldingsMissing) {
          <div class="alert alert-info">
            {{ 'LOOK_THROUGH_HOLDINGS_HINT' | translate }}
            <a href="#" (click)="openHelp($event, helpSectorPanel)">{{ 'SECTOR_PANEL' | translate }}</a>
            ·
            <a href="#" (click)="openHelp($event, helpSectorSources)">{{
              'LOOK_THROUGH_HOLDINGS_SOURCES' | translate
            }}</a>
          </div>
        }
        <div class="d-flex flex-wrap gap-4 mb-2">
          @for (figure of concentrationFields; track figure.field) {
            <span>
              <strong>{{ figure.headerTranslated }}:</strong>
              {{ getValueByPath(data, figure) }}
            </span>
          }
          @if (data.concentration.largestCompany; as largest) {
            <span>
              <strong>{{ 'LARGEST_COMPANY' | translate }}:</strong>
              {{ largest.name ?? largest.isin }} ({{ getValueByPath(largest, largestPercentageField) }},
              {{ largest.sources.length }} {{ 'SOURCE_COUNT' | translate }})
            </span>
          }
          @if (data.concentration.largestSector; as sector) {
            <span>
              <strong>{{ 'LARGEST_SECTOR' | translate }}:</strong>
              {{ sector | translate }} ({{ getValueByPath(data, largestSectorField) }})
            </span>
          }
        </div>
        <look-through-company-table [lookThrough]="data" />
        @if (data.funds.length > 0) {
          <look-through-fund-table [funds]="data.funds" [currency]="data.currency" />
        }
        <sector-report-info [info]="data" />
      }
    </div>
  `,
  imports: [
    TranslateModule,
    SignalDynamicFormComponent,
    LookThroughCompanyTableComponent,
    LookThroughFundTableComponent,
    SectorReportInfoComponent
  ]
})
export class LookThroughCompaniesComponent extends ShowRecordConfigBase implements IGlobalMenuAttach, OnDestroy {
  /** Portfolio of the route; null for the tenant. */
  readonly id = input<number | null>(null);

  private readonly securityaccountService = inject(SecurityaccountService);
  private readonly activePanelService = inject(ActivePanelService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly form = viewChild<SignalDynamicFormComponent<LookThroughFormModel>>('form');

  readonly helpSectorPanel = AppHelpIds.HELP_SECTOR_PANEL;
  readonly helpSectorSources = AppHelpIds.HELP_SECTOR_MAPPING;

  readonly formConfig: FormConfig = AppHelper.getDefaultFormConfig(this.gps, 2, null, true);
  readonly config: FieldFormGroup[] = [
    DynamicFieldHelper.createFieldPcalendarHeqF(DataType.DateString, 'untilDate', true, { usedLayoutColumns: 4 }),
    DynamicFieldHelper.createFieldCheckbox('includeClosedPosition', 'SHOW_CLOSE_POSITION', { usedLayoutColumns: 4 }),
    DynamicFieldHelper.createFieldCheckboxHeqF('includeCash', { usedLayoutColumns: 4 }),
    DynamicFieldHelper.createSubmitButton('APPLY')
  ];
  /** Companies are a share of the whole portfolio, so the cash is part of the denominator by default. */
  readonly startValues: LookThroughFormModel = {
    untilDate: new Date(),
    includeClosedPosition: false,
    includeCash: true
  };

  /** Concentration figures above the rows, on the denominator of the rows. */
  readonly concentrationFields: ColumnConfig[] = [
    ShowRecordConfigBase.createColumnConfig(
      DataType.NumericInteger,
      'concentration.companyCount',
      'COMPANY_COUNT',
      true,
      false
    ),
    this.percentField('concentration.topTenPercentage', 'TOP_TEN_PERCENTAGE'),
    this.percentField('concentration.sectorCoverage', 'SECTOR_COVERAGE'),
    this.percentField('concentration.companyCoverage', 'COMPANY_COVERAGE')
  ];
  readonly largestPercentageField = this.percentField('percentage', 'SHARE_OF_TOTAL_PERCENTAGE');
  readonly largestSectorField = this.percentField('concentration.largestSectorPercentage', 'LARGEST_SECTOR');

  readonly lookThrough = signal<LookThrough | null>(null);

  private parameters: LookThroughFormModel = { ...this.startValues };
  private readRequest?: Subscription;

  constructor() {
    super();
    TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config, false);
    this.translateHeaders(
      this.concentrationFields.map((field) => field.headerKey),
      this.concentrationFields
    );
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
    this.activePanelService.activatePanel(this);
  }

  hideContextMenu(): void {}

  callMeDeactivate(): void {}

  getHelpContextId(): string {
    return AppHelpIds.HELP_PORTFOLIOS_LOOK_THROUGH;
  }

  ngOnDestroy(): void {
    this.activePanelService.destroyPanel(this);
  }

  /** Opens the help page a link of the first-installation hint names. */
  openHelp(event: Event, helpId: string): void {
    event.preventDefault();
    this.gps.toExternalHelpWebpage(this.gps.getUserLang(), helpId);
  }

  /** Reads the look-through with the parameters of the form. */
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
      includeCash: !!form.value('includeCash')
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
      .getLookThrough(this.id(), parameters.includeClosedPosition, parameters.untilDate, parameters.includeCash)
      .pipe(
        takeUntilDestroyed(this.destroyRef),
        finalize(() => this.form()?.enableSubmit())
      )
      .subscribe((lookThrough) => this.lookThrough.set(lookThrough));
  }

  private percentField(field: string, headerKey: string): ColumnConfig {
    return ShowRecordConfigBase.createColumnConfig(DataType.Numeric, field, headerKey, true, false, {
      headerSuffix: '%',
      maxFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION
    });
  }
}
