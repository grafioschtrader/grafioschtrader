import { requireFormControl } from '../../lib/dynamic-form/models/form-control-access';
import {
  AfterViewInit,
  Component,
  computed,
  OnDestroy,
  OnInit,
  viewChild,
  input,
  linkedSignal,
  effect,
  untracked,
  inject
} from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import { Subscription } from 'rxjs';
import { DashboardConfig, DashboardResult } from '../../lib/dashboard/dashboard.types';
import { DashboardService } from '../../lib/dashboard/dashboard.service';
import { DYNAMIC_FORM_IMPORTS } from '../../lib/dynamic-form/dynamic-form.imports';
import { DynamicFormComponent } from '../../lib/dynamic-form/containers/dynamic-form/dynamic-form.component';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { Helper } from '../../lib/helper/helper';
import { SelectOptionsHelper } from '../../lib/helper/select.options.helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { FieldConfig } from '../../lib/dynamic-form/models/field.config';
import { FormConfig } from '../../lib/dynamic-form/models/form.config';
import { ColumnConfig } from '../../lib/datashowbase/column.config';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { PortfolioService } from '../../portfolio/service/portfolio.service';
import { AppSettings } from '../../shared/app.settings';
import { benchmarkNoticeTexts } from '../model/benchmark.notice.text';
import { LastSessionsPerformance } from '../model/last.sessions.performance';
import { LastSessionsPerformanceTableComponent } from './last-sessions-performance-table.component';

/**
 * Dashboard card reporting what the client, or one of its portfolios, gained or lost over the last completed sessions.
 *
 * <p>
 * How many sessions the card covers is a layout decision and lives in the settings dialog. Which portfolio it shows is
 * not: a reader comparing portfolios changes it repeatedly and none of those changes is worth saving, so it travels as
 * a setting of one read and an ordinary Refresh returns the card to the whole client.
 * </p>
 */
@Component({
  selector: 'last-sessions-performance-widget',
  imports: [TranslateModule, ...DYNAMIC_FORM_IMPORTS, LastSessionsPerformanceTableComponent],
  template: `
    <dynamic-form
      [config]="config"
      [formConfig]="formConfig"
      [translateService]="translateService"
      #form="dynamicForm" />
    @if (performance(); as performance) {
      @if (performance.reasonKey) {
        <small class="d-block">{{ performance.reasonKey | translate }}</small>
      } @else {
        <div class="mb-2">
          @for (totalField of totalFields; track totalField.field) {
            <span class="me-3">
              <strong>{{ totalField.headerTranslated }}:</strong> {{ getValueByPath(performance, totalField) }}
            </span>
          }
          @if (performance.benchmarkName) {
            <span class="me-3">
              <strong>{{ performance.benchmarkName }}:</strong>
              {{ getValueByPath(performance, benchmarkReturnField) }}
            </span>
          }
        </div>
        <last-sessions-performance-table
          [sessions]="rows()"
          [currency]="performance.currency"
          [benchmarkName]="performance.benchmarkName" />
        @for (notice of noticeTexts(); track $index) {
          <small class="d-block fst-italic">{{ notice }}</small>
        }
        <small class="d-block">{{ 'DASHBOARD_LAST_SESSIONS_NOTE' | translate }}</small>
      }
      @if (unvaluedSinceText(); as unvaluedSinceText) {
        <small class="d-block fw-bold">{{ unvaluedSinceText }}</small>
      }
    }
  `
})
export class LastSessionsPerformanceWidgetComponent
  extends ShowRecordConfigBase
  implements OnInit, AfterViewInit, OnDestroy
{
  private dashboardService: DashboardService = inject(DashboardService);
  private portfolioService: PortfolioService = inject(PortfolioService);

  readonly result = input<DashboardResult>();

  readonly form = viewChild<DynamicFormComponent>('form');

  readonly performance = linkedSignal(() => this.result()?.payload?.custom as LastSessionsPerformance);
  /** Newest session first: a card is read from the top and the last session is what the reader came for. */
  readonly rows = computed(() => [...(this.performance()?.sessions ?? [])].reverse());
  totalFields: ColumnConfig[] = [];
  /** Linked return of the benchmark over the listed sessions, labelled with the benchmark name in the template. */
  readonly benchmarkReturnField = ShowRecordConfigBase.createColumnConfig(
    DataType.NumericShowZero,
    'benchmarkReturnPercent',
    null,
    true,
    true,
    { fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION }
  );
  /** The notices of the benchmark comparison, translated with their dates formatted like the rest of the card. */
  readonly noticeTexts = computed(() =>
    benchmarkNoticeTexts(
      this.performance()?.notices,
      (key, parameters) => this.translateService.instant(key, parameters),
      (date) => this.getValueByPath({ date }, this.dateField)
    )
  );
  private readonly dateField = ShowRecordConfigBase.createColumnConfig(DataType.DateString, 'date', null);
  /**
   * Notice that the recent trading days cannot be valued, with the first of them formatted like the other dates of the
   * card; empty when the backend reports no such gap.
   */
  readonly unvaluedSinceText = computed(() => {
    const unvaluedSince = this.performance()?.unvaluedSince;
    return unvaluedSince
      ? this.translateService.instant('DASHBOARD_LAST_SESSIONS_UNVALUED_SINCE', {
          date: this.getValueByPath({ date: unvaluedSince }, this.dateField)
        })
      : null;
  });
  config: FieldConfig[];
  configObject: { [name: string]: FieldConfig };
  formConfig: FormConfig = { labelColumns: 3, nonModal: true };

  private idPortfolioSubscription?: Subscription;

  constructor() {
    super();
    this.config = [
      DynamicFieldHelper.createFieldSelectNumber('idPortfolio', 'DASHBOARD_LAST_SESSIONS_PORTFOLIO', false, {
        usedLayoutColumns: 8
      })
    ];
    this.configObject = TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config);
    this.initTotalFields();

    effect(() => {
      this.performance();
      this.form();
      untracked(() => {
        // A percentage carries no currency
        this.totalFields
          .filter((field) => field.headerSuffix !== '%')
          .forEach((field) => (field.fixedCurrency = this.performance()?.currency));
        this.showChosenPortfolio();
      });
    });
  }

  /**
   * The portfolios are read here rather than after the view exists, because they are data of the card and not of its
   * form; the choice is then complete however the figures themselves turn out.
   */
  ngOnInit(): void {
    // The whole client is the default, so the empty entry is a real choice rather than a missing value.
    this.portfolioService.getPortfoliosForTenantOrderByName().subscribe((portfolios) => {
      this.configObject.idPortfolio.valueKeyHtmlOptions = SelectOptionsHelper.createValueKeyHtmlSelectOptionsFromArray(
        'idPortfolio',
        'name',
        portfolios,
        true
      );
      this.showChosenPortfolio();
    });
  }

  ngAfterViewInit(): void {
    this.idPortfolioSubscription = requireFormControl(this.configObject.idPortfolio).valueChanges.subscribe(() =>
      this.reload()
    );
  }

  ngOnDestroy(): void {
    this.idPortfolioSubscription?.unsubscribe();
  }

  /**
   * Reloads this card alone for the chosen portfolio. A failure leaves the figures on screen untouched rather than
   * blanking a card because one portfolio could not be read; the dashboard reports the failure through its own refresh
   * path.
   */
  private reload(): void {
    const resultValue = this.result();
    if (!resultValue?.instanceId) {
      return;
    }
    // A select of the browser answers with text, while the card is read for a portfolio id or for none at all. That
    // conversion belongs to the field, so it is left to the form helper, which also turns the empty entry into null.
    const configOverride: DashboardConfig = {};
    Helper.copyFormSingleFormConfigToBusinessObject(
      this.formConfig,
      this.configObject.idPortfolio,
      configOverride,
      true
    );
    this.dashboardService.refresh(resultValue.instanceId, configOverride).subscribe((result) => {
      const performance = result?.payload?.custom as LastSessionsPerformance;
      if (performance) {
        this.showPerformance(performance);
      }
    });
  }

  /** Shows the figures; the totals take the currency of the figures they format. */
  private showPerformance(performance: LastSessionsPerformance): void {
    this.performance.set(performance);
  }

  /**
   * Lets the select agree with the figures on screen without asking for them again. It matters after a refresh of the
   * whole dashboard, which returns the card to the client and has to return the select with it.
   */
  private showChosenPortfolio(): void {
    this.configObject.idPortfolio.formControl?.setValue(this.performance()?.idPortfolio ?? '', { emitEvent: false });
  }

  /**
   * The totals over the listed sessions, shown above the table so the reader gets the answer before the detail. They
   * use the same data types as the table, because a figure formatted two ways in one card reads as two figures.
   */
  private initTotalFields(): void {
    this.totalFields = [
      ShowRecordConfigBase.createColumnConfig(DataType.Numeric, 'totalGainMC', 'TOTAL_GAIN'),
      ShowRecordConfigBase.createColumnConfig(
        DataType.Numeric,
        'totalBalanceChangeMC',
        'DASHBOARD_LAST_SESSIONS_BALANCE_CHANGE'
      ),
      ShowRecordConfigBase.createColumnConfig(DataType.Numeric, 'externalCashTransferMC', 'EXTERNAL_CASH_TRANSFER'),
      ShowRecordConfigBase.createColumnConfig(DataType.NumericShowZero, 'twrPercent', 'TWR_PERCENT', true, true, {
        headerSuffix: '%',
        fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION
      })
    ];
    this.translateService
      .get(this.totalFields.map((field) => field.headerKey).filter((key) => key != null))
      .subscribe((translations) => {
        this.totalFields.forEach(
          (field) =>
            (field.headerTranslated =
              field.headerKey == null
                ? undefined
                : translations[field.headerKey] + (field.headerSuffix ? ' ' + field.headerSuffix : ''))
        );
        this.notifyViewChanged();
      });
  }
}
