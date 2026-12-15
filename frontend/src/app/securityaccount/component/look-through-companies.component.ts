import {
  Component,
  DestroyRef,
  OnDestroy,
  computed,
  effect,
  inject,
  input,
  signal,
  untracked,
  viewChild
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { metadata, SchemaPathTree } from '@angular/forms/signals';
import { TranslateModule } from '@ngx-translate/core';
import { Subscription, finalize } from 'rxjs';
import type { LookThrough, LookThroughAssetclassTotal } from '../../entities/view/look.through';
import { ColumnConfig } from '../../lib/datashowbase/column.config';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { FormConfig } from '../../lib/dynamic-form/models/form.config';
import type { FieldFormGroup } from '../../lib/dynamic-form/models/form.group.definition';
import { ValueKeyHtmlSelectOptions } from '../../lib/dynamic-form/models/value.key.html.select.options';
import { SignalDynamicFormComponent } from '../../lib/dynamic-form/signal/signal-dynamic-form.component';
import { FIELD_DISPLAY } from '../../lib/dynamic-form/signal/signal-form.model';
import { AppHelper } from '../../lib/helper/app.helper';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import type { PanelClickEvent } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { IGlobalMenuAttach } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../lib/mainmenubar/service/active.panel.service';
import { AppSettings } from '../../shared/app.settings';
import { AppHelpIds } from '../../shared/help/help.ids';
import { LookThroughGrouping } from '../model/look.through.display';
import { lookThroughByAssetclassChartData, lookThroughByCompanyChartData } from '../model/sector.allocation.chart';
import { assetclassLabelKey } from '../model/sector.allocation.display';
import { SectorAllocationChartService } from '../service/sector.allocation.chart.service';
import { SecurityaccountService } from '../service/securityaccount.service';
import { LookThroughCompanyTableComponent } from './look-through-company-table.component';
import { LookThroughFundTableComponent } from './look-through-fund-table.component';
import { SectorReportInfoComponent } from './sector-report-info.component';
import { SectorPanelLauncherService } from '../../sector/service/sector.panel.launcher.service';

/** The parameters of the look-through and the client-side grouping switch. */
interface LookThroughFormModel {
  untilDate: Date | null;
  includeCash: boolean;
  grouping: string | null;
}

/**
 * The companies behind the positions of the tenant or of one portfolio. The server returns both the grouping by
 * reporting asset class and the total per company across all classes in one response; switching the grouping updates
 * the table, the concentration figures and the shared chart in the lower display area without another request.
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
        [rules]="rules"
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
        @if (grouping() === byCompany) {
          @if (data.unreviewedIssuers.count > 0) {
            <div class="alert alert-info">
              <strong>{{ 'UNREVIEWED_ISSUERS' | translate }}:</strong>
              {{ data.unreviewedIssuers.count }} ({{ formatAmount(data.unreviewedIssuers.amount, data.currency) }})
            </div>
          }
          <div class="d-flex flex-wrap gap-4 mb-2">
            @for (figure of concentrationFields; track figure.field) {
              <span>
                <strong>{{ figure.headerTranslated }}:</strong>
                {{ getValueByPath(data.concentration, figure) }}
              </span>
            }
            @if (data.concentration.largestCompany; as largest) {
              <span>
                <strong>{{ 'LARGEST_COMPANY' | translate }}:</strong>
                {{ largest.name ?? largest.isin }} ({{ getValueByPath(largest, largestPercentageField) }},
                {{ largest.sourceCount }} {{ 'SOURCE_COUNT' | translate }})
              </span>
            }
            @if (data.concentration.largestSector; as sector) {
              <span>
                <strong>{{ 'LARGEST_SECTOR' | translate }}:</strong>
                {{ sector | translate }} ({{ getValueByPath(data.concentration, largestSectorField) }})
              </span>
            }
          </div>
        } @else {
          @for (cls of classConcentrations(); track cls.assetclassType) {
            <div class="d-flex flex-wrap gap-4 mb-2">
              <strong>{{ classLabel(cls) | translate }}:</strong>
              @for (figure of concentrationFields; track figure.field) {
                <span>
                  <strong>{{ figure.headerTranslated }}:</strong>
                  {{ getValueByPath(cls.concentration, figure) }}
                </span>
              }
              @if (cls.concentration.largestCompany; as largest) {
                <span>
                  <strong>{{ 'LARGEST_COMPANY' | translate }}:</strong>
                  {{ largest.name ?? largest.isin }} ({{ getValueByPath(largest, largestPercentageField) }},
                  {{ largest.sourceCount }} {{ 'SOURCE_COUNT' | translate }})
                </span>
              }
              @if (cls.concentration.largestSector; as sector) {
                <span>
                  <strong>{{ 'LARGEST_SECTOR' | translate }}:</strong>
                  {{ sector | translate }} ({{ getValueByPath(cls.concentration, largestSectorField) }})
                </span>
              }
            </div>
          }
        }
        <look-through-company-table [lookThrough]="data" [grouping]="grouping()" />
        @if (data.funds.length > 0) {
          <look-through-fund-table [funds]="data.funds" [currency]="data.currency" [productLinks]="data.productLinks" />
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
  private readonly chartService = inject(SectorAllocationChartService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly sectorPanelLauncher = inject(SectorPanelLauncherService);
  private readonly form = viewChild<SignalDynamicFormComponent<LookThroughFormModel>>('form');

  readonly byCompany = LookThroughGrouping.BY_COMPANY;
  readonly helpSectorPanel = AppHelpIds.HELP_SECTOR_PANEL;
  readonly helpSectorSources = AppHelpIds.HELP_SECTOR_MAPPING;

  readonly formConfig: FormConfig = AppHelper.getDefaultFormConfig(this.gps, 2, null, true);
  readonly config: FieldFormGroup[] = [
    DynamicFieldHelper.createFieldPcalendarHeqF(DataType.DateString, 'untilDate', true, { usedLayoutColumns: 4 }),
    DynamicFieldHelper.createFieldCheckboxHeqF('includeCash', { usedLayoutColumns: 4 }),
    DynamicFieldHelper.createFieldSelectString('grouping', 'LOOK_THROUGH_GROUPING', true, { usedLayoutColumns: 4 }),
    DynamicFieldHelper.createSubmitButton('APPLY')
  ];
  /** Companies are a share of the whole portfolio, so the cash is part of the denominator by default. */
  readonly startValues: LookThroughFormModel = {
    untilDate: new Date(),
    includeCash: true,
    grouping: LookThroughGrouping.BY_ASSETCLASS
  };

  private readonly groupingTexts = signal<Record<string, string>>({});
  private readonly groupingOptions = computed(() => {
    const texts = this.groupingTexts();
    return Object.values(LookThroughGrouping).map(
      (value) => new ValueKeyHtmlSelectOptions(value, texts[value] ?? value)
    );
  });
  readonly rules = (p: SchemaPathTree<LookThroughFormModel>): void => {
    metadata(p.grouping, FIELD_DISPLAY, () => ({ valueKeyHtmlOptions: this.groupingOptions() }));
  };

  /** Active grouping read directly from the form control; switching needs no backend request. */
  readonly grouping = computed<LookThroughGrouping>(() => {
    const value = this.form()?.value('grouping') as string | null | undefined;
    return value === LookThroughGrouping.BY_COMPANY
      ? LookThroughGrouping.BY_COMPANY
      : LookThroughGrouping.BY_ASSETCLASS;
  });

  /** Concentration figures above the rows, relative to a LookThroughConcentration object. */
  readonly concentrationFields: ColumnConfig[] = [
    ShowRecordConfigBase.createColumnConfig(DataType.NumericInteger, 'companyCount', 'COMPANY_COUNT', true, false),
    this.percentField('topTenPercentage', 'TOP_TEN_PERCENTAGE'),
    this.percentField('sectorCoverage', 'SECTOR_COVERAGE'),
    this.percentField('companyCoverage', 'COMPANY_COVERAGE')
  ];
  readonly largestPercentageField = this.percentField('percentage', 'SHARE_OF_TOTAL_PERCENTAGE');
  readonly largestSectorField = this.percentField('largestSectorPercentage', 'LARGEST_SECTOR');
  private readonly amountField = ShowRecordConfigBase.createColumnConfig(DataType.NumericShowZero, 'value', null);

  readonly lookThrough = signal<LookThrough | null>(null);

  /** Asset classes with companies or classified sectors, shown in the BY_ASSETCLASS concentration block. */
  readonly classConcentrations = computed<LookThroughAssetclassTotal[]>(() => {
    const data = this.lookThrough();
    if (!data) {
      return [];
    }
    return data.assetclassTotals.filter(
      (cls) => cls.concentration.companyCount > 0 || cls.concentration.largestSector != null
    );
  });

  private parameters: Pick<LookThroughFormModel, 'untilDate' | 'includeCash'> = {
    untilDate: this.startValues.untilDate,
    includeCash: this.startValues.includeCash
  };
  private readRequest?: Subscription;
  private menuRequest?: Subscription;

  constructor() {
    super();
    TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config, false);
    this.translateHeaders(
      this.concentrationFields.map((field) => field.headerKey),
      this.concentrationFields
    );
    this.translateService
      .get(Object.values(LookThroughGrouping))
      .pipe(takeUntilDestroyed())
      .subscribe((texts: Record<string, string>) => this.groupingTexts.set(texts));
    effect(() => {
      this.id();
      untracked(() => this.readData());
    });
    // A proxy or another decision saved in the sector panel of a listed security changes this view.
    this.sectorPanelLauncher.changed$.pipe(takeUntilDestroyed()).subscribe(() => this.readData());
    effect(() => {
      const data = this.lookThrough();
      const mode = this.grouping();
      if (data) {
        untracked(() =>
          this.chartService.publish({
            titleKey: 'COMPANIES',
            allocation:
              mode === LookThroughGrouping.BY_COMPANY
                ? lookThroughByCompanyChartData(data)
                : lookThroughByAssetclassChartData(data)
          })
        );
      }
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

  /** Opens the help page a link of the first-installation hint names. */
  openHelp(event: Event, helpId: string): void {
    event.preventDefault();
    this.gps.toExternalHelpWebpage(this.gps.getUserLang(), helpId);
  }

  classLabel(cls: LookThroughAssetclassTotal): string {
    return assetclassLabelKey(cls.assetclassType);
  }

  formatAmount(value: number, currency: string): string {
    const field = { ...this.amountField, fixedCurrency: currency };
    return `${AppHelper.getValueByPathWithField(this.gps, this.translateService, { value }, field, 'value')} ${currency}`;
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
      .getLookThrough(this.id(), parameters.untilDate, parameters.includeCash)
      .pipe(
        takeUntilDestroyed(this.destroyRef),
        finalize(() => this.form()?.enableSubmit())
      )
      .subscribe((lookThrough) => this.lookThrough.set(lookThrough));
  }

  private percentField(field: string, headerKey: string): ColumnConfig {
    return ShowRecordConfigBase.createColumnConfig(DataType.Numeric, field, headerKey, true, false, {
      headerSuffix: '%',
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION
    });
  }
}
