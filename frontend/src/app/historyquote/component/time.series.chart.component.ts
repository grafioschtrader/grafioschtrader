import {
  hasNonPositiveClose,
  holdingSteps,
  interpolatedClose,
  totalReturnFactorAt
} from '../model/security.chart.series';
import { requireInitialized } from '../../lib/helper/required-state';
import type { PanelClickEvent } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import {
  AfterViewInit,
  ChangeDetectorRef,
  Component,
  effect,
  ElementRef,
  inject,
  Injector,
  input,
  OnDestroy,
  signal,
  untracked,
  viewChild
} from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { ConfirmationService, MenuItem, SelectItem } from '@openng/optimus-ui/api';
import { ContextMenu } from '@openng/optimus-ui/contextmenu';
import { DatePicker } from '@openng/optimus-ui/datepicker';
import { DialogService } from '@openng/optimus-ui/dynamicdialog';
import { Select } from '@openng/optimus-ui/select';
import moment, { Moment } from 'moment';
import { combineLatest, forkJoin, map, Observable, of, Subscription } from 'rxjs';
import { HistoryquoteChartResponse, TotalReturnFactor } from '../../entities/projection/historyquote.chart.response';
import { HistoryquoteDateClose } from '../../entities/projection/historyquote.date.close';
import { HistoryquoteOHLC } from '../../entities/projection/historyquote.ohlc';
import { Transaction } from '../../entities/transaction';
import { CurrencypairWithTransaction } from '../../entities/view/currencypair.with.transaction';
import { SecurityTransactionPosition } from '../../entities/view/security.transaction.position';
import { SecurityTransactionSummary } from '../../entities/view/security.transaction.summary';
import { BaseSettings } from '../../lib/base.settings';
import { GlobalSessionNames } from '../../lib/global.session.names';
import { HelpIds } from '../../lib/help/help.ids';
import { AppHelper, Comparison } from '../../lib/helper/app.helper';
import { DynamicDialogHelper } from '../../lib/dynamicdialog/component/dynamicDialogHelper';
import { DynamicFieldModelHelper } from '../../lib/helper/dynamic.field.model.helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { ViewSizeChangedService } from '../../lib/layout/service/view.size.changed.service';
import { reportResourceErrors } from '../../lib/login/service/resource.error.report';
import { IGlobalMenuAttach } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../lib/mainmenubar/service/active.panel.service';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { MessageToastService } from '../../lib/message/message.toast.service';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import { UserSettingsService } from '../../lib/services/user.settings.service';
import { ProcessedAction } from '../../lib/types/processed.action';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import {
  CrossRateRequest,
  CrossRateResponse,
  CurrencypairService
} from '../../securitycurrency/service/currencypair.service';
import { SecurityService } from '../../securitycurrency/service/security.service';
import { AppSettings } from '../../shared/app.settings';
import { PlotlyHelper } from '../../shared/chart/plotly.helper';
import { ThemeService } from '../../lib/theme/theme.service';
import { PlotlyInstance, PlotlyLoaderService } from '../../shared/chart/plotly.loader';
import { BusinessHelper } from '../../shared/helper/business.helper';
import { PlotlyLocales } from '../../shared/plotlylocale/plotly.locales';
import { ChartType } from '../../shared/types/chart.type';
import { TransactionType } from '../../shared/types/transaction.type';
import {
  buildPrintFigure,
  ChartPdfExport,
  ChartPdfScope,
  MARKER_TIME_FORMAT,
  numberTransactionMarkers,
  PlotlyTraceLike,
  PRINT_FIGURE_SIZE,
  svgFromDataUrl,
  TRANSACTION_MARKER_META
} from '../model/security-chart-pdf';
import { TimeSeriesParam } from '../model/time.series.param';
import { TimeSeriesQuotesService } from '../service/time.series.quotes.service';
import { HistoryquoteService } from '../service/historyquote.service';
import { UserChartShapeService } from '../service/user.chart.shape.service';
import { ChartCurrencyNormalizer } from './chart.currency.normalizer';
import { ChartShapeController } from './chart.shape.controller';
import { IndicatorEditComponent } from './indicator-edit.component';
import type { SecurityChartPdfDialogData } from './security-chart-pdf-dialog.component';
import {
  IndicatorDefinition,
  IndicatorDefinitions,
  TaEditParam,
  TaEditReturn,
  TaFormDefinition,
  TaIndicators,
  TaTraceIndicatorData
} from './indicator.definitions';

interface Traces {
  [key: string]: Data & { text: string[]; customdata: unknown[] };
}

interface Data {
  x: string[];
  y: (number | null)[];
  text?: string[];
  yaxis?: string;
  type?: string;
  name: string;
  line?: any;
  /** Marks a trace of transaction markers for the PDF export, see TRANSACTION_MARKER_META. */
  meta?: unknown;
  /** Per point `[idTransaction, transactionTime]` of a transaction marker, read by the PDF export. */
  customdata?: unknown[];
}

/**
 * Technical indicator (TA) can only be shown for one security or currency pair. When there are a 2nd trace is added the TA is
 * removed.
 */
@Component({
  template: `
    <div
      #container
      class="fullChart"
      [class]="{
        'active-border': isActivated(),
        'passiv-border': !isActivated()
      }"
      (click)="onComponentClick($event)"
      (contextmenu)="onRightClick($event)">
      <div class="input-row">
        <div class="input-group">
          <label for="fromDate">{{ 'FROM_DATE' | translate }}</label>
          <p-datepicker
            #cal
            appendTo="body"
            baseZIndex="100"
            [(ngModel)]="fromDate"
            id="fromDate"
            [dateFormat]="dateFormat"
            [disabledDays]="[0, 6]"
            (onBlur)="onBlurFromDate($event)"
            (onSelect)="onBlurFromDate($event)"
            [minDate]="startDate"
            [maxDate]="endDate" />
          <i class="pi pi-undo reset-oldest-date" (click)="onResetOldestDate($event)"></i>
        </div>
        <button type="button" (click)="fiveDays($event)">5{{ 'D' | translate }}</button>
        <button type="button" (click)="oneMonth($event)">1M</button>
        <button type="button" (click)="threeMonth($event)">3M</button>
        <button type="button" (click)="yearToDate($event)">YTD</button>
        <button type="button" (click)="oneYear($event)">1{{ 'Y' | translate }}</button>
        <button type="button" (click)="threeYears($event)">3{{ 'Y' | translate }}</button>
        <button type="button" (click)="fiveYears($event)">5{{ 'Y' | translate }}</button>
        <button type="button" (click)="tenYears($event)">10{{ 'Y' | translate }}</button>
        <button
          type="button"
          [disabled]="!hasTrades"
          (click)="oldestTrade($event)"
          title="{{ 'OLDEST_TRADE_TOOLTIP' | translate }}">
          {{ 'OLDEST_TRADE' | translate }}
        </button>

        @if (this.loadedData.length === 1) {
          <div class="input-group">
            <label>{{ 'HOLDING' | translate }}</label>
            <input type="checkbox" [(ngModel)]="showHolding" (change)="toggleCheckbox($event)" />
          </div>
        }

        <div class="input-group">
          <label>{{ 'PERCENTAGE' | translate }}</label>
          <input type="checkbox" [(ngModel)]="usePercentage" (change)="toggleCheckbox($event)" />
        </div>

        @if (selectedChartType === ChartType.LINE) {
          <div class="input-group">
            <label for="logarithmicScale">{{ 'LOGARITHMIC' | translate }}</label>
            <input
              id="logarithmicScale"
              type="checkbox"
              [(ngModel)]="useLogarithmicScale"
              [disabled]="usePercentage || nonPositivePrices"
              (change)="toggleCheckbox($event)" />
          </div>
          @if (nonPositivePrices) {
            <small role="status">{{ 'LOGARITHMIC_POSITIVE_PRICES_ONLY' | translate }}</small>
          }
        }

        <div class="input-group">
          <label>{{ 'CONNECT_GAPS' | translate }}</label>
          <input type="checkbox" [(ngModel)]="connectGaps" (change)="toggleCheckbox($event)" />
        </div>

        @if (hasSecurity()) {
          <div class="input-group">
            <label title="{{ 'INCLUDE_DIVIDENDS_CHART_TOOLTIP' | translate }}">{{
              'INCLUDE_DIVIDENDS' | translate
            }}</label>
            <input type="checkbox" [(ngModel)]="includeDividends" (change)="toggleIncludeDividends()" />
          </div>
        }

        @if (this.loadedData.length === 1 && volumeAvailable) {
          <div class="input-group">
            <label>{{ 'VOLUME' | translate }}</label>
            <input type="checkbox" [(ngModel)]="showVolume" (change)="toggleCheckbox($event)" />
          </div>
        }

        <div class="input-group">
          <label>{{ 'CURRENCY' | translate }}</label>
          <p-select
            [options]="currenciesOptions"
            [(ngModel)]="requestedCurrency"
            (onChange)="handleChangeCurrency($event)" />
        </div>

        @if (this.loadedData.length === 1 && ohlcAvailable) {
          <div class="input-group">
            <label>{{ 'CHART_TYPE' | translate }}</label>
            <p-select
              [options]="chartTypeOptions"
              [(ngModel)]="selectedChartType"
              (onChange)="handleChangeChartType($event)" />
          </div>
        }
      </div>
      <div #chart class="plot-container"></div>
      <p-contextMenu #contextMenu [model]="contextMenuItems" [target]="container" />
    </div>
    @if (visibleTaDialog()) {
      <indicator-edit
        [visibleDialog]="visibleTaDialog()"
        [taEditParam]="taEditParam"
        (closeDialog)="handleCloseTaDialog($event)" />
    }
  `,
  styles: [
    'button { border: 0; margin-left: 3px} .input-row { display: flex; flex-wrap: wrap; align-items: center; gap: 4px 8px; margin-bottom: 4px; }',
    '.input-group { display: flex; align-items: center; gap: 4px; white-space: nowrap; }',
    '.reset-oldest-date { font-size: 1.33333333em; line-height: 0.75em; padding: 0.2em 0.25em 0.15em; border: 0.08em solid var(--p-content-border-color); border-radius: 0.1em; }'
  ],
  imports: [FormsModule, DatePicker, Select, ContextMenu, TranslatePipe, IndicatorEditComponent],
  // The dialog of the PDF export lives and dies with the chart.
  providers: [DialogService]
})
export class TimeSeriesChartComponent implements AfterViewInit, OnDestroy, IGlobalMenuAttach {
  readonly allParam = input.required<string>();
  private readonly routeInjector = inject(Injector);
  private readonly dialogService = inject(DialogService);
  /** The series the chart was opened with; they carry the scope of the transactions for the PDF export. */
  private seriesParams: TimeSeriesParam[] = [];

  private messageToastService = inject(MessageToastService);
  private usersettingsService = inject(UserSettingsService);
  private viewSizeChangedService = inject(ViewSizeChangedService);
  private securityService = inject(SecurityService);
  private currencypairService = inject(CurrencypairService);
  private gps = inject(GlobalparameterService);
  private historyquoteService = inject(HistoryquoteService);
  private translateService = inject(TranslateService);
  private activePanelService = inject(ActivePanelService);
  private readonly timeSeriesQuotesService = inject(TimeSeriesQuotesService);

  readonly container = viewChild<ElementRef>('container');
  readonly chartElement = viewChild.required<ElementRef>('chart');

  startDate = new Date(
    sessionStorage.getItem(GlobalSessionNames.OLDEST_TRADING_DAY) ?? BaseSettings.OLDEST_TRADING_DAY_FALLBACK
  );
  endDate = new Date();
  fromDate: Date | null = null;
  oldestTradeDate?: number;
  hasTrades = false;
  showHolding: boolean = true;
  usePercentage = false;
  useLogarithmicScale = false;
  nonPositivePrices = false;
  connectGaps = true;
  /**
   * Draws every security of the chart as total return series: the gross dividends are reinvested at the ex-date.
   * Currency pairs, indices and derived instruments keep their price series.
   */
  includeDividends = false;
  dateFormat: string;
  loadedData: LoadedData[] = [];
  oldestMatchDate: string | null = null;
  youngestMatchDate: string | null = null;
  subscriptionViewSizeChanged?: Subscription;
  private initializedTaEditParam?: TaEditParam;

  get taEditParam(): TaEditParam {
    return requireInitialized(this.initializedTaEditParam, 'TimeSeriesChartComponent.taEditParam');
  }

  set taEditParam(value: TaEditParam) {
    this.initializedTaEditParam = value;
  }
  /** Also opened from the menu bar, which is outside this view, therefore a signal. */
  readonly visibleTaDialog = signal(false);
  contextMenuItems: MenuItem[] = [];
  requestedCurrency = '';
  currenciesOptions: SelectItem[] = [{ value: '', label: '' }];
  protected readonly ChartType = ChartType;
  selectedChartType: ChartType = ChartType.LINE;
  chartTypeOptions: SelectItem[] = [];
  ohlcAvailable: boolean = false;
  volumeAvailable: boolean = false;
  showVolume: boolean = false;
  // protected paramMap: ParamMap;
  protected transactionPositionList: SecurityTransactionPosition[] = [];
  private taFormDefinitions?: { [key: string]: TaFormDefinition };
  private indicatorDefinitions: IndicatorDefinitions;

  private legendTooltipMap = new Map<string, string>();
  /** Translated hint for a distributing security without dividend data in its series. */
  private dividendMissingHint = '';

  /** Converts the quotes of every series into the currency the user selected. */
  private currencyNormalizer = new ChartCurrencyNormalizer();
  /** Owns the freehand drawings on the chart together with their history and their persistence. */
  private shapeController: ChartShapeController;
  private readonly plotlyLoader = inject(PlotlyLoaderService);
  /** Set once the first chart has loaded the library; indicator toggles and cleanup never trigger the import. */
  private plotly?: PlotlyInstance;
  private destroyed = false;
  private readonly themeService = inject(ThemeService);
  /** Configuration of the drawn plot; a redraw for a new color scheme passes it again to avoid a full redraw. */
  private plotConfig?: object;
  /** Raised by every plot, so a plot still waiting for the library is dropped when a newer one follows. */
  private plotVersion = 0;

  private readonly chartRequest = signal<
    { series: TimeSeriesParam[]; first: number; includeDividends: boolean } | undefined
  >(undefined);
  readonly chartResource = rxResource({
    params: () => this.chartRequest(),
    stream: ({ params }) => {
      const reads = params.series.slice(params.first).map((param) => {
        const summary = param.currencySecurity
          ? BusinessHelper.getSecurityTransactionSummary(
              this.securityService,
              param.idSecuritycurrency,
              param.idSecurityaccount ? [param.idSecurityaccount] : null,
              param.idPortfolio,
              true
            )
          : this.currencypairService.getTransactionForCurrencyPair(param.idSecuritycurrency, true);
        const reads: Observable<any>[] = [
          summary,
          this.historyquoteService.getHistoryquoteForChart(param.idSecuritycurrency, params.includeDividends)
        ];
        this.addCurrencyCrossRateObservable(params.series, param.currencySecurity, reads);
        return combineLatest(reads).pipe(map((data) => ({ param, data })));
      });
      return reads.length ? forkJoin(reads) : of([]);
    }
  });
  private readonly dividendRequest = signal<{ securities: LoadedData[]; includeDividends: boolean } | undefined>(
    undefined
  );
  readonly dividendResource = rxResource({
    params: () => this.dividendRequest(),
    stream: ({ params }) =>
      forkJoin(
        params.securities.map((security) =>
          this.historyquoteService.getHistoryquoteForChart(security.idSecuritycurrency, params.includeDividends)
        )
      ).pipe(map((responses) => ({ responses, securities: params.securities })))
  });
  constructor() {
    // The chart element holds the current ranges, hidden traces and drawn shapes, so they all survive the redraw;
    // the shape controller ignores the resulting relayout because it does not touch the shapes.
    PlotlyHelper.effectOnThemeChange(this.themeService.isDark, () => {
      if (this.plotly && !this.destroyed) {
        PlotlyHelper.restyleForTheme(this.plotly, this.chartElement().nativeElement, this.plotConfig);
      }
    });
    const gps = this.gps;
    const translateService = this.translateService;
    const confirmationService = inject(ConfirmationService);
    const userChartShapeService = inject(UserChartShapeService);

    this.dateFormat = gps.getCalendarTwoNumberDateFormat().toLocaleLowerCase();
    //  this.yearRange = `2000:${new Date().getFullYear()}`;
    this.indicatorDefinitions = new IndicatorDefinitions();
    this.shapeController = new ChartShapeController(userChartShapeService, confirmationService, translateService);
    this.initChartTypeOptions();

    reportResourceErrors(this.chartResource, this.historyquoteService);
    reportResourceErrors(this.dividendResource, this.historyquoteService);
    effect(() => {
      if (this.chartResource.isLoading() || !this.chartResource.hasValue()) return;
      const results = this.chartResource.value();
      untracked(() => {
        for (const { param, data } of results) {
          const instrument = param.currencySecurity
            ? new SecurityTransactionSummary(data[0].transactionPositionList, data[0].securityPositionSummary)
            : new CurrencypairWithTransaction(data[0]);
          const response: HistoryquoteChartResponse = data[1];
          const { historyquotes, ohlcData } = this.extractChartData(response);
          if (!historyquotes.length) {
            this.messageToastService.showMessageI18n(InfoLevelType.WARNING, 'HISTORIC_NO_DATA', {
              securityName: instrument.getName()
            });
            continue;
          }
          this.createTodayAsHistoryquote(
            instrument.getSecuritycurrency().sTimestamp,
            instrument.getSecuritycurrency().sLast,
            historyquotes
          );
          const loaded = new LoadedData(
            param.idSecuritycurrency,
            instrument,
            historyquotes,
            param.currencySecurity,
            ohlcData
          );
          loaded.setTotalReturn(response);
          this.loadedData.push(loaded);
          if (data.length === 3) {
            this.addCrossRateResponse(data[2]);
            this.currencyNormalizer.normalize(loaded, this.requestedCurrency);
          }
        }
        if (this.loadedData.length) this.prepareLoadedDataAndPlot(false);
      });
    });
    effect(() => {
      if (this.dividendResource.isLoading() || !this.dividendResource.hasValue()) return;
      const { responses, securities } = this.dividendResource.value();
      untracked(() => {
        responses.forEach((response, i) => {
          const { historyquotes, ohlcData } = this.extractChartData(response);
          const instrument = securities[i].nameSecuritycurrency.getSecuritycurrency();
          this.createTodayAsHistoryquote(instrument.sTimestamp, instrument.sLast, historyquotes);
          securities[i].replaceQuotes(historyquotes, ohlcData, response);
        });
        this.currencyNormalizer.normalizeAll(this.loadedData, this.requestedCurrency);
        this.indicatorDefinitions.idSecuritycurrency = null;
        this.prepareLoadedDataAndPlot(true);
      });
    });
  }

  /**
   * Initializes the chart type dropdown options with translated labels.
   */
  private initChartTypeOptions(): void {
    this.translateService.get(['LINE_CHART', 'CANDLESTICK_CHART', 'OHLC_CHART']).subscribe((translations) => {
      this.chartTypeOptions = [
        { value: ChartType.LINE, label: translations['LINE_CHART'] },
        {
          value: ChartType.CANDLESTICK,
          label: translations['CANDLESTICK_CHART']
        },
        { value: ChartType.OHLC, label: translations['OHLC_CHART'] }
      ];
    });
  }

  get oldestDate(): Date | null {
    return this.oldestMatchDate ? new Date(this.oldestMatchDate) : null;
  }

  get youngestDate(): Date | null {
    return this.youngestMatchDate ? new Date(this.youngestMatchDate) : null;
  }

  private readonly changeDetectorRef = inject(ChangeDetectorRef);

  readonly compareHistoricalFN = (h: { date: string | number | Date }, o: string | number | Date) =>
    h.date === o ? Comparison.EQ : (h.date as string | number) > (o as string | number) ? Comparison.GT : Comparison.LT;
  readonly compareXaxisFN = (x: string | number, b: string | number) =>
    x === b ? Comparison.EQ : x > b ? Comparison.GT : Comparison.LT;

  ///////////////////////////////////////////////////////
  // Chart methods
  ///////////////////////////////////////////////////////

  ngAfterViewInit(): void {
    this.activePanelService.registerPanel(this);
    // Ready the drawing support before the route parameters can trigger the first plot.
    this.shapeController.setChartElement(this.chartElement().nativeElement);
    this.shapeController.init();
    effect(
      () => {
        const params: TimeSeriesParam[] = JSON.parse(this.allParam());
        untracked(() => this.prepareChart(params));
      },
      { injector: this.routeInjector }
    );
    this.historyquoteService.getAllTaForms().subscribe((formDefinition) => (this.taFormDefinitions = formDefinition));
    this.translateService
      .get('TOTAL_RETURN_DIVIDEND_MISSING')
      .subscribe((hint: string) => (this.dividendMissingHint = hint));
  }

  ngOnDestroy(): void {
    this.destroyed = true;
    this.indicatorDefinitions.defMap.forEach((iDef) => iDef.pendingLoad?.unsubscribe());
    this.subscriptionViewSizeChanged?.unsubscribe();
    this.shapeController.destroy();
    this.activePanelService.destroyPanel(this);
  }

  prepareChart(timeSeriesParams: TimeSeriesParam[]): void {
    this.seriesParams = timeSeriesParams;
    this.dividendRequest.set(undefined);
    if (timeSeriesParams.length === 1 || timeSeriesParams.length - 1 !== this.loadedData.length) {
      this.loadedData = [];
      this.requestedCurrency = '';
    }
    if (timeSeriesParams.length === 2) {
      this.usePercentage = true;
      this.useLogarithmicScale = false;
      this.selectedChartType = ChartType.LINE;
    }
    this.chartRequest.set({
      series: timeSeriesParams,
      first: this.loadedData.length,
      includeDividends: this.includeDividends
    });
  }

  /**
   * Separates the line data and the OHLC data of a chart response and adjusts the chart type options to what the
   * instrument provides.
   *
   * @param chartResponse the response of the chart endpoint
   * @returns the closes for the line chart and, when available, the OHLC data
   */
  private extractChartData(chartResponse: HistoryquoteChartResponse): {
    historyquotes: HistoryquoteDateClose[];
    ohlcData: HistoryquoteOHLC[] | undefined;
  } {
    if (chartResponse.ohlcAvailable && chartResponse.ohlcList) {
      this.ohlcAvailable = true;
      this.volumeAvailable = chartResponse.volumeAvailable ?? false;
      // Convert OHLC to date/close for line chart compatibility
      return {
        historyquotes: chartResponse.ohlcList.map((ohlc) => ({ date: ohlc.date, close: ohlc.close })),
        ohlcData: chartResponse.ohlcList
      };
    }
    this.ohlcAvailable = false;
    this.volumeAvailable = false;
    this.showVolume = false;
    // Reset to line chart if OHLC not available
    if (this.selectedChartType !== ChartType.LINE) {
      this.selectedChartType = ChartType.LINE;
    }
    return { historyquotes: chartResponse.dateCloseList || [], ohlcData: undefined };
  }

  /**
   * Tells whether the chart holds at least one security, the precondition for including dividends.
   */
  hasSecurity(): boolean {
    return this.loadedData.some((ld) => !!ld.currencySecurity);
  }

  /**
   * Reloads the prices of every security of the chart with or without the reinvested dividends and replots. The
   * technical indicators are recalculated on the same basis.
   */
  toggleIncludeDividends(): void {
    const securities = this.loadedData.filter((ld) => !!ld.currencySecurity);
    if (securities.length) this.dividendRequest.set({ securities, includeDividends: this.includeDividends });
  }

  /**
   * The legend name of a series. A distributing security without dividend data in total return mode is marked.
   */
  private getTraceName(loadedData: LoadedData): string {
    return loadedData.nameSecuritycurrency.getName() + (this.isDividendDataMissing(loadedData) ? ' \u26A0' : '');
  }

  private isDividendDataMissing(loadedData: LoadedData): boolean {
    return this.includeDividends && loadedData.dividendDataMissing;
  }

  /**
   * The legend tooltip of a security names its currency and, in total return mode, warns about missing dividend data.
   */
  private setLegendTooltip(loadedData: LoadedData): void {
    if (loadedData.currencySecurity) {
      this.legendTooltipMap.set(
        this.getTraceName(loadedData),
        loadedData.nameSecuritycurrency.getName() +
          ' / ' +
          loadedData.currencySecurity +
          (this.isDividendDataMissing(loadedData) ? ' - ' + this.dividendMissingHint : '')
      );
    }
  }

  onBlurFromDate(event: unknown): void {
    const oldest = this.oldestDate;
    if (!oldest) return;
    if (!this.fromDate || this.fromDate.getTime() < oldest.getTime()) {
      this.fromDate = oldest;
    } else if (this.fromDate.getTime() > new Date().getTime()) {
      this.fromDate = new Date();
    }

    this.matchEveryHistoryquotesYoungestDate();
    this.prepareLoadedDataAndPlot(true);
  }

  onResetOldestDate(event: unknown): void {
    this.fromDate = null;
    this.onBlurFromDate(event);
  }

  fiveDays(event: unknown): void {
    this.goNextWorkDay(moment().add(-7, 'days'), event);
  }

  oneMonth(event: unknown): void {
    this.goNextWorkDay(moment().add(-1, 'month'), event);
  }

  threeMonth(event: unknown): void {
    this.goNextWorkDay(moment().add(-3, 'month'), event);
  }

  yearToDate(event: unknown): void {
    this.goNextWorkDay(moment().startOf('year').add(1, 'days'), event);
  }

  oneYear(event: unknown): void {
    this.goNextWorkDay(moment().add(-1, 'year'), event);
  }

  threeYears(event: unknown): void {
    this.goNextWorkDay(moment().add(-3, 'year'), event);
  }

  fiveYears(event: unknown): void {
    this.goNextWorkDay(moment().add(-5, 'year'), event);
  }

  tenYears(event: unknown): void {
    this.goNextWorkDay(moment().add(-10, 'year'), event);
  }

  oldestTrade(event: unknown): void {
    if (this.oldestTradeDate == null) return;
    this.fromDate = new Date(this.oldestTradeDate);
    this.onBlurFromDate(event);
  }

  private goNextWorkDay(momentDate: Moment, event: unknown): void {
    momentDate = momentDate.day() % 6 === 0 ? momentDate.add(1, 'day').day(1) : momentDate;
    this.fromDate = momentDate.toDate();
    this.onBlurFromDate(event);
  }

  toggleCheckbox(event: unknown): void {
    this.prepareLoadedDataAndPlot(true);
  }

  handleChangeCurrency(event: { value: string }) {
    this.requestedCurrency = event.value;
    this.currencyNormalizer.normalizeAll(this.loadedData, this.requestedCurrency);
    this.prepareLoadedDataAndPlot(true);
  }

  /**
   * Handles chart type change from the dropdown.
   * Replots the chart with the selected chart type.
   */
  handleChangeChartType(event: { value: ChartType }): void {
    this.selectedChartType = event.value;
    this.prepareLoadedDataAndPlot(true);
  }

  private prepareLoadedDataAndPlot(userUserInputDate: boolean) {
    if (this.loadedData.length === 0) return;
    const element = this.chartElement().nativeElement;
    // Drawings belong to a single instrument, a comparison of several disables them.
    this.shapeController.setSecuritycurrency(
      this.loadedData.length === 1 ? this.loadedData[0].idSecuritycurrency : null
    );
    !userUserInputDate && this.evaluateOldestYoungestMatchDate();
    let traces = this.createAllQuotesLines();
    // Check only the price lines, before adding transactions, holdings and volume on their respective axes.
    const absoluteLines = this.selectedChartType === ChartType.LINE && !this.usePercentage;
    this.nonPositivePrices = absoluteLines && hasNonPositiveClose(traces, this.youngestMatchDate);
    if (!absoluteLines || this.nonPositivePrices) {
      this.useLogarithmicScale = false;
    }
    traces = traces.concat(this.createAllMarkerTraces());
    if (this.showHolding && this.loadedData.length === 1 && this.loadedData[0].currencySecurity) {
      const holdingsData = this.getHoldingTraceForSecurity(
        <SecurityTransactionSummary>this.loadedData[0].nameSecuritycurrency
      );
      traces = traces.concat(holdingsData);
    }
    // Add volume trace if enabled and available
    if (this.showVolume && this.loadedData.length === 1 && this.volumeAvailable) {
      const volumeTrace = this.getVolumeTrace(this.loadedData[0]);
      if (volumeTrace) {
        traces.push(volumeTrace);
      }
    }
    if (!userUserInputDate && this.loadedData.length === 1) {
      // A newly opened instrument starts from its stored drawings, which begin a fresh undo history.
      this.shapeController.loadShapes(this.loadedData[0].idSecuritycurrency).subscribe((shapes) => {
        this.shapeController.initHistory(shapes);
        this.plotWithShapes(element, traces, shapes);
      });
    } else {
      // A replot caused by the user keeps the drawings at the current history position on screen.
      this.plotWithShapes(element, traces, this.shapeController.getCurrentShapes());
    }
    // Loading, the dividend toggle and the indicators change the date range, the options and the checkboxes of the
    // template outside a template event; they are kept in plain fields, so the view is marked here.
    this.changeDetectorRef.markForCheck();
  }

  /**
   * Plots the given traces together with the drawn shapes and restores the technical indicators, which
   * are added as separate traces after the plot exists.
   *
   * @param element the plot container
   * @param traces all traces of the chart
   * @param shapes the drawings to place in the layout
   */
  private plotWithShapes(element: any, traces: any[], shapes: any[]): void {
    const layout = this.getLayout(this.getHoldingLayout(), shapes);
    const version = ++this.plotVersion;
    this.plotlyLoader.load().then(
      (plotly) => {
        if (this.destroyed || version !== this.plotVersion) {
          return;
        }
        this.plotly = plotly;
        this.shapeController.setPlotly(plotly);
        this.plot(element, traces, layout);
        this.forgetTaTraceIndices();
        this.redoTaAfterDateChange();
      },
      () => {}
    );
  }

  private getHoldingLayout() {
    return {
      yaxis2: {
        title: { text: 'HOLDING', font: { color: 'rgb(148, 103, 189)' } },
        tickfont: { color: 'rgb(148, 103, 189)' },
        overlaying: 'y',
        side: 'right'
      }
    };
  }

  private createAllMarkerTraces(): any[] {
    const traces: Traces = {};
    this.oldestTradeDate = new Date().getTime();
    this.hasTrades = false;
    for (const ld of this.loadedData) {
      if (ld.currencySecurity) {
        const sts = <SecurityTransactionSummary>ld.nameSecuritycurrency;
        if (sts.transactionPositionList.length > 0) {
          this.hasTrades = true;
          // transactionTime is an ISO-8601 string; convert to epoch millis (Math.min on a string yields NaN).
          // The list is sorted ascending by transactionTime, so element [0] is the oldest trade.
          this.oldestTradeDate = Math.min(
            this.oldestTradeDate,
            moment(sts.transactionPositionList[0].transaction.transactionTime).valueOf()
          );
        }
        this.getBuySellDivMarkForSecurity(traces, ld, sts);
      } else {
        const cwt = <CurrencypairWithTransaction>ld.nameSecuritycurrency;
        if (cwt.transactionList.length > 0) {
          this.hasTrades = true;
          this.oldestTradeDate = Math.min(
            this.oldestTradeDate,
            moment(cwt.transactionList[0].transactionTime).valueOf()
          );
        }
        this.getBuySellDivMarkForCurrency(traces, ld.historicalLine, cwt);
      }
    }
    this.oldestTradeDate = Math.max(this.oldestTradeDate, this.startDate.getTime());

    return Object.values(traces);
  }

  getHistoricalLineTrace(loadedData: LoadedData): any {
    let foundStartIndex = Math.abs(
      AppHelper.binarySearch(
        loadedData.historyquotesNorm,
        moment(this.fromDate).format(BaseSettings.FORMAT_DATE_SHORT_NATIVE),
        this.compareHistoricalFN
      )
    );
    // const foundEndIndex = AppHelper.binarySearch(loadedData.historyquotes, this.youngestDate, this.compareHistoricalFN);

    while (
      foundStartIndex < loadedData.historyquotesNorm.length &&
      loadedData.historyquotesNorm[foundStartIndex].close == null
    ) {
      foundStartIndex++;
    }

    const close = loadedData.historyquotesNorm[foundStartIndex]?.close;
    loadedData.factor = close != null && close !== 0 ? 100 / close : null;
    this.setLegendTooltip(loadedData);
    return {
      type: 'scatter',
      mode: 'lines',
      name: this.getTraceName(loadedData),
      // name: AppHelper.truncateString(loadedData.nameSecuritycurrency.getName(), 25, true),
      x: loadedData.historyquotesNorm
        .slice(foundStartIndex, loadedData.historyquotesNorm.length)
        .map((historyquote) => historyquote.date),
      y: loadedData.historyquotesNorm
        .slice(foundStartIndex, loadedData.historyquotesNorm.length)
        .map((historyquote) =>
          this.usePercentage
            ? historyquote.close != null && loadedData.factor != null
              ? historyquote.close * loadedData.factor - 100
              : null
            : (historyquote.close ?? null)
        ),
      line: { width: 1 },
      connectgaps: this.connectGaps
    };
  }

  /**
   * Creates a candlestick trace for Plotly chart.
   * Candlestick charts show OHLC data with colored bodies representing price direction.
   *
   * @param loadedData The loaded data containing OHLC data
   * @returns A Plotly candlestick trace object
   */
  getCandlestickTrace(loadedData: LoadedData): any {
    if (!loadedData.ohlcData) {
      return this.getHistoricalLineTrace(loadedData);
    }

    let foundStartIndex = Math.abs(
      AppHelper.binarySearch(
        loadedData.ohlcData,
        moment(this.fromDate).format(BaseSettings.FORMAT_DATE_SHORT_NATIVE),
        this.compareHistoricalFN
      )
    );

    while (loadedData.ohlcData[foundStartIndex]?.close === null) {
      foundStartIndex++;
    }

    const close = loadedData.ohlcData[foundStartIndex]?.close;
    loadedData.factor = close != null && close !== 0 ? 100 / close : null;
    this.setLegendTooltip(loadedData);

    const slicedData = loadedData.ohlcData.slice(foundStartIndex, loadedData.ohlcData.length);
    return {
      type: 'candlestick',
      name: this.getTraceName(loadedData),
      x: slicedData.map((ohlc) => ohlc.date),
      open: slicedData.map((ohlc) => ohlc.open),
      high: slicedData.map((ohlc) => ohlc.high),
      low: slicedData.map((ohlc) => ohlc.low),
      close: slicedData.map((ohlc) => ohlc.close),
      increasing: { line: { color: 'green' } },
      decreasing: { line: { color: 'red' } }
    };
  }

  /**
   * Creates an OHLC trace for Plotly chart.
   * OHLC charts show open-high-low-close data as bars with ticks.
   *
   * @param loadedData The loaded data containing OHLC data
   * @returns A Plotly OHLC trace object
   */
  getOhlcTrace(loadedData: LoadedData): any {
    if (!loadedData.ohlcData) {
      return this.getHistoricalLineTrace(loadedData);
    }

    let foundStartIndex = Math.abs(
      AppHelper.binarySearch(
        loadedData.ohlcData,
        moment(this.fromDate).format(BaseSettings.FORMAT_DATE_SHORT_NATIVE),
        this.compareHistoricalFN
      )
    );

    while (loadedData.ohlcData[foundStartIndex]?.close === null) {
      foundStartIndex++;
    }

    const close = loadedData.ohlcData[foundStartIndex]?.close;
    loadedData.factor = close != null && close !== 0 ? 100 / close : null;
    this.setLegendTooltip(loadedData);

    const slicedData = loadedData.ohlcData.slice(foundStartIndex, loadedData.ohlcData.length);
    return {
      type: 'ohlc',
      name: this.getTraceName(loadedData),
      x: slicedData.map((ohlc) => ohlc.date),
      open: slicedData.map((ohlc) => ohlc.open),
      high: slicedData.map((ohlc) => ohlc.high),
      low: slicedData.map((ohlc) => ohlc.low),
      close: slicedData.map((ohlc) => ohlc.close),
      increasing: { line: { color: 'green' } },
      decreasing: { line: { color: 'red' } }
    };
  }

  /**
   * Creates a volume bar chart trace for the subchart.
   * Volume is displayed as bars below the price chart with color-coding
   * based on price direction (green for up, red for down).
   *
   * @param loadedData The loaded data containing OHLC data with volume
   * @returns A Plotly bar trace object for volume, or null if no volume data
   */
  getVolumeTrace(loadedData: LoadedData): any {
    if (!loadedData.ohlcData) {
      return null;
    }

    let foundStartIndex = Math.abs(
      AppHelper.binarySearch(
        loadedData.ohlcData,
        moment(this.fromDate).format(BaseSettings.FORMAT_DATE_SHORT_NATIVE),
        this.compareHistoricalFN
      )
    );

    while (loadedData.ohlcData[foundStartIndex]?.close === null) {
      foundStartIndex++;
    }

    const slicedData = loadedData.ohlcData.slice(foundStartIndex);

    // Determine colors based on price direction (green for up, red for down)
    const colors = slicedData.map((ohlc, index) => {
      if (index === 0) {
        return 'rgba(128, 128, 128, 0.6)';
      }
      const prevClose = slicedData[index - 1].close ?? ohlc.open;
      if (ohlc.close == null || prevClose == null) return 'rgba(128, 128, 128, 0.6)';
      return ohlc.close >= prevClose
        ? 'rgba(0, 128, 0, 0.6)' // Green for up
        : 'rgba(255, 0, 0, 0.6)'; // Red for down
    });

    return {
      type: 'bar',
      name: 'Volume',
      x: slicedData.map((ohlc) => ohlc.date),
      y: slicedData.map((ohlc) => ohlc.volume ?? null),
      yaxis: 'y4',
      marker: { color: colors },
      showlegend: true
    };
  }

  private getBuySellDivMarkForCurrency(
    traces: Traces,
    historicalLine: any,
    currencypairWithTransaction: CurrencypairWithTransaction
  ): Traces {
    const cptv = new CurrencyPairTraceValues();
    this.addBuySellDivMarkForCurrency(traces, historicalLine, currencypairWithTransaction.transactionList, cptv, false);
    currencypairWithTransaction.cwtReverse &&
      this.addBuySellDivMarkForCurrency(
        traces,
        historicalLine,
        currencypairWithTransaction.cwtReverse.transactionList,
        cptv,
        true
      );

    if (this.loadedData.length === 1 && !this.usePercentage) {
      const maxAmountSqrt = Math.sqrt(cptv.maxAmount);
      const minAmountSqrt = Math.sqrt(cptv.minAmount);
      const step = maxAmountSqrt - minAmountSqrt ? 18 / (maxAmountSqrt - minAmountSqrt) : 0;

      Object.entries(traces).forEach(([key, value]) => {
        (<any>value).marker = {
          size: cptv.sizes[key].size.map((amount) => (Math.sqrt(amount) - minAmountSqrt) * step + 6)
        };
      });
    }
    return traces;
  }

  private addBuySellDivMarkForCurrency(
    traces: Traces,
    historicalLine: any,
    transactions: Transaction[],
    cptv: CurrencyPairTraceValues,
    reverse: boolean
  ): void {
    transactions
      .filter((transaction) => moment(transaction.transactionTime).isSameOrAfter(this.fromDate))
      .forEach((transaction) => {
        const transactionType: TransactionType =
          TransactionType[transaction.transactionType as keyof typeof TransactionType];
        const transactionTypeStr = this.getTransactionTypeStr(transaction, transactionType, reverse);
        if (transactionTypeStr == null || transaction.cashaccountAmount == null) return;
        const exchangeRate = transaction.currencyExRate;
        if (this.loadedData.length === 1 && !this.usePercentage && exchangeRate == null) return;
        const amount = Math.abs(transaction.cashaccountAmount);
        if (!traces[transactionTypeStr]) {
          traces[transactionTypeStr] = this.initializeBuySellTrace(transactionTypeStr, transactionType);
          cptv.sizes[transactionTypeStr] = { size: [] };
        }
        const transactionDateStr = moment(transaction.transactionTime).format(BaseSettings.FORMAT_DATE_SHORT_NATIVE);

        traces[transactionTypeStr].x.push(transactionDateStr);
        traces[transactionTypeStr].text.push((transaction.cashaccount?.name ?? '') + ':' + amount);

        if (this.loadedData.length > 1 || this.usePercentage) {
          const foundIndex = AppHelper.binarySearch(historicalLine.x, transactionDateStr, this.compareXaxisFN);
          traces[transactionTypeStr].y.push(historicalLine.y[Math.abs(foundIndex)]);
        } else if (exchangeRate != null) {
          traces[transactionTypeStr].y.push(reverse ? 1 / exchangeRate : exchangeRate);
          cptv.sizes[transactionTypeStr].size.push(amount);
          cptv.minAmount = Math.min(cptv.minAmount, amount);
          cptv.maxAmount = Math.max(cptv.maxAmount, amount);
        }
      });
  }

  private getTransactionTypeStr(
    transaction: Transaction,
    transactionType: TransactionType,
    reverse: boolean
  ): string | null {
    if (reverse) {
      switch (transactionType) {
        case TransactionType.DEPOSIT:
        case TransactionType.ACCUMULATE:
          return TransactionType[TransactionType.REDUCE];
        case TransactionType.WITHDRAWAL:
        case TransactionType.REDUCE:
          return TransactionType[TransactionType.ACCUMULATE];
        default:
          return transaction.transactionType;
      }
    } else {
      return transactionType === TransactionType.DEPOSIT
        ? TransactionType[TransactionType.ACCUMULATE]
        : transactionType === TransactionType.WITHDRAWAL
          ? TransactionType[TransactionType.REDUCE]
          : transaction.transactionType;
    }
  }

  private getHoldingTraceForSecurity(securityTransactionSummary: SecurityTransactionSummary): Data {
    const steps = holdingSteps(
      securityTransactionSummary.transactionPositionList,
      moment(this.fromDate).format(BaseSettings.FORMAT_DATE_SHORT_NATIVE),
      moment(this.endDate).format(BaseSettings.FORMAT_DATE_SHORT_NATIVE)
    );
    const trace: Data = {
      x: steps.x,
      y: steps.y,
      yaxis: 'y2',
      name: 'HOLDING',
      type: 'scatter',
      line: {
        dash: 'dashdot',
        width: 1,
        color: 'rgb(148, 103, 189)'
      }
    };
    this.translateTraceName(trace);
    return trace;
  }

  // Helper method to interpolate missing Y values
  // Supports both line traces (y array) and candlestick/OHLC traces (close array)
  private getInterpolatedYValue(historicalLine: any, foundIndex: number): number | null {
    const yValues: (number | null)[] | undefined = historicalLine.y || historicalLine.close;
    return yValues ? interpolatedClose(yValues, foundIndex) : null;
  }

  private getBuySellDivMarkForSecurity(
    traces: Traces,
    loadedData: LoadedData,
    securityTransactionSummary: SecurityTransactionSummary
  ): Traces {
    securityTransactionSummary.transactionPositionList
      .filter((stp) => moment(stp.transaction.transactionTime).isSameOrAfter(this.fromDate))
      .forEach((securityTransactionPosition) => {
        const transaction = securityTransactionPosition.transaction;
        const transactionTypeStr = transaction.transactionType;
        if (transactionTypeStr == null) return;
        const quotation = securityTransactionPosition.quotationSplitCorrection ?? transaction.quotation;
        const transactionType: TransactionType = TransactionType[transactionTypeStr as keyof typeof TransactionType];
        if (
          transactionType === TransactionType.ACCUMULATE ||
          transactionType === TransactionType.REDUCE ||
          transactionType === TransactionType.DIVIDEND
        ) {
          const usesTradePrice =
            transactionType !== TransactionType.DIVIDEND && this.loadedData.length === 1 && !this.usePercentage;
          if (usesTradePrice && quotation == null) return;
          if (!traces[transactionTypeStr]) {
            traces[transactionTypeStr] = this.initializeBuySellTrace(transactionTypeStr, transactionType);
          }
          const transactionDateStr = this.getDateTimeAsStringPutAsX(transaction, traces[transactionTypeStr].x);
          // The point and its transaction stay together: the PDF export numbers the markers by it.
          traces[transactionTypeStr].customdata.push([
            transaction.idTransaction ?? null,
            moment(transaction.transactionTime).format(MARKER_TIME_FORMAT)
          ]);
          if (transactionType === TransactionType.DIVIDEND || this.loadedData.length > 1 || this.usePercentage) {
            const foundIndex = AppHelper.binarySearch(
              loadedData.historicalLine.x,
              transactionDateStr,
              this.compareXaxisFN
            );
            traces[transactionTypeStr].y.push(this.getInterpolatedYValue(loadedData.historicalLine, foundIndex));
          } else if (quotation != null) {
            // Y represent the normalized sell or buy price
            let normalizeFactor = 1;
            if (!this.currencyNormalizer.isNormalizeNotNeeded(loadedData, this.requestedCurrency)) {
              const foundStartIndex = AppHelper.binarySearch(
                loadedData.historyquotes,
                moment(securityTransactionPosition.transaction.transactionTime).format(
                  BaseSettings.FORMAT_DATE_SHORT_NATIVE
                ),
                this.compareHistoricalFN
              );
              const normalizedClose = loadedData.historyquotesNorm[foundStartIndex]?.close;
              const originalClose = loadedData.historyquotes[foundStartIndex]?.close;
              if (normalizedClose == null || originalClose == null || originalClose === 0) {
                traces[transactionTypeStr].y.push(null);
                traces[transactionTypeStr].text.push(transaction.cashaccount?.name ?? '');
                return;
              }
              normalizeFactor = normalizedClose / originalClose;
            }
            // In total return mode the real trade price is scaled like the line, so the marker stays on it
            traces[transactionTypeStr].y.push(
              quotation * normalizeFactor * loadedData.totalReturnFactorAt(transactionDateStr)
            );
          }
          traces[transactionTypeStr].text.push(transaction.cashaccount?.name ?? '');
        }
      });
    return traces;
  }

  private getDateTimeAsStringPutAsX(transaction: Transaction, xaxis: string[]): string {
    const transactionDateStr = moment(transaction.transactionTime).format(BaseSettings.FORMAT_DATE_SHORT_NATIVE);
    xaxis.push(transactionDateStr);
    return transactionDateStr;
  }

  chartDataPointClicked(dataPointIndex: number) {}

  private initializeBuySellTrace(transactionTypeStr: string, transactionType: TransactionType) {
    const trace = {
      x: [] as string[],
      y: [] as (number | null)[],
      text: [] as string[],
      customdata: [] as unknown[],
      meta: TRANSACTION_MARKER_META,
      mode: 'markers',
      type: 'scatter',
      opacity: 0.75,
      name: transactionTypeStr,
      textfont: {
        family: 'Times New Roman'
      },
      marker: { size: transactionType === TransactionType.DIVIDEND ? 6 : 8 }
    };
    this.translateTraceName(trace);
    return trace;
  }

  translateTraceName(trace: Data) {
    this.translateService.get(trace.name).subscribe((transText) => (trace.name = transText));
  }

  isActivated(): boolean {
    return this.activePanelService.isActivated(this);
  }

  /**
   * Activates the chart with a menu rebuilt from the indicator state. The context menu gets the same items as the menu
   * bar: a click on an indicator in the open context menu bubbles up to here, and items bound to only one of the two
   * menus would show a stale check mark.
   */
  onComponentClick(event: PanelClickEvent): void {
    this.resetMenu();
  }

  onRightClick(event: unknown): void {
    this.resetMenu();
  }

  handleCloseTaDialog(processedActionData: ProcessedActionData): void {
    this.visibleTaDialog.set(false);
    if (processedActionData.action !== ProcessedAction.NO_CHANGE) {
      const taEditReturn: TaEditReturn = processedActionData.data;
      const taFormDefinition = this.taFormDefinitions?.[taEditReturn.taIndicators];
      if (!taFormDefinition) return;
      const iDef = this.indicatorDefinitions.defMap.get(
        TaIndicators[taEditReturn.taIndicators as keyof typeof TaIndicators]
      );
      if (!iDef) return;
      this.deleteShownTaTraceWhenInputDataHasChanged(
        taEditReturn.taIndicators,
        iDef,
        taEditReturn.taDynamicDataModel,
        taFormDefinition
      );
      this.usersettingsService.saveObject(
        AppSettings.TA_INDICATORS_STORE + taEditReturn.taIndicators,
        taEditReturn.taDynamicDataModel
      );
      this.loadAndShowIndicatorDataWithMenu(taEditReturn.taIndicators, iDef);
    }
  }

  callMeDeactivate(): void {}

  public getHelpContextId(): string {
    return HelpIds.HELP_WATCHLIST_HISTORYQUOTES_CHART;
  }

  hideContextMenu(): void {}

  /**
   * The PDF is made for the chart of a single security. A comparison of several instruments has no one table of
   * transactions to follow it, and a currency pair is not a security.
   */
  private canExportPdf(): boolean {
    return (
      this.loadedData.length === 1 && this.loadedData[0].currencySecurity != null && this.seriesParams.length === 1
    );
  }

  /** Whether the single shown security has a transaction in the scope of the chart; call after canExportPdf(). */
  private hasTransactions(): boolean {
    return (<SecurityTransactionSummary>this.loadedData[0].nameSecuritycurrency).transactionPositionList.length > 0;
  }

  /**
   * Opens the dialog of the chart PDF. The dialog gets the scope the chart was opened for, so the table of the PDF lists
   * the transactions of exactly the securities account, the portfolio or the tenant the markers come from.
   */
  private openChartPdfDialog(): void {
    if (!this.canExportPdf()) return;
    const series = this.seriesParams[0];
    // Like the chart's own request: a securities account wins over the portfolio.
    const scope: ChartPdfScope = {
      idSecuritycurrency: series.idSecuritycurrency,
      idPortfolio: series.idSecurityaccount ? null : (series.idPortfolio ?? null),
      idsSecurityaccount: series.idSecurityaccount ? [series.idSecurityaccount] : null
    };
    this.securityService.getChartPdfOptions().subscribe((options) => {
      const data: SecurityChartPdfDialogData = {
        options,
        scope,
        exportChart: (includeTransactions) => this.exportChartForPdf(includeTransactions)
      };
      import('./security-chart-pdf-dialog.component').then((m) =>
        new DynamicDialogHelper(
          this.translateService,
          this.dialogService,
          m.SecurityChartPdfDialogComponent,
          'CHART_PDF'
        )
          .openDynamicDialog(420, data)
          .subscribe()
      );
    });
  }

  /**
   * Pictures the chart as the user adjusted it. The picture is made from a copy of the displayed data and layout, so
   * the zoom, the holdings line, the indicators and the drawn lines come along while the chart on screen stays as it
   * is. The copy is drawn for paper: white ground, fixed size, no range slider, and the markers carry their numbers.
   * Plotly renders it in a hidden element; the chart needs not be visible for that.
   *
   * @param includeTransactions whether the markers get numbers for a table of transactions
   * @returns the SVG text and the markers that were numbered
   */
  private async exportChartForPdf(includeTransactions: boolean): Promise<ChartPdfExport> {
    const plotly = requireInitialized(this.plotly, 'Time-series renderer');
    const chart = this.chartElement().nativeElement;
    const data: PlotlyTraceLike[] = chart.data;
    const layout: Record<string, any> = chart.layout;
    const numbering = includeTransactions ? numberTransactionMarkers(data, layout['xaxis']?.range) : null;
    const figure = { ...buildPrintFigure(data, layout, numbering), config: PlotlyLocales.setPlotyLocales(this.gps) };
    // toImage accepts a figure of data, layout and config in place of a chart element; its typings name the element only.
    const dataUrl = await plotly.toImage(figure as unknown as HTMLElement, {
      format: 'svg',
      width: PRINT_FIGURE_SIZE.width,
      height: PRINT_FIGURE_SIZE.height
    });
    return { svg: svgFromDataUrl(dataUrl), transactionNumbers: numbering?.numbers ?? [] };
  }

  private addCurrencyCrossRateObservable(
    timeSeriesParams: TimeSeriesParam[],
    currencySecurity: string | null,
    observable: Observable<any>[]
  ): void {
    if (timeSeriesParams[timeSeriesParams.length - 1].currencySecurity != null && currencySecurity != null) {
      const currencypairList: string[] = this.currencyNormalizer.getExistingCurrencypairKeys();
      const uniqueSecuritycurrency = new Set(
        this.loadedData.map((ld) => ld.currencySecurity).filter((currency) => currency != null)
      );
      uniqueSecuritycurrency.add(currencySecurity);
      observable.push(
        this.currencypairService.getCurrencypairForCrossRate(
          new CrossRateRequest([...uniqueSecuritycurrency], currencypairList)
        )
      );
    }
  }

  private addCrossRateResponse(crossRateResponse: CrossRateResponse): void {
    crossRateResponse.currenciesAndClosePrice.forEach((crr) =>
      this.createTodayAsHistoryquote(crr.currencypair.sTimestamp, crr.currencypair.sLast, crr.closeAndDateList)
    );
    this.currencyNormalizer.setCrossRates(crossRateResponse);
    const co = new Set(this.loadedData.map((ld) => ld.currencySecurity).filter((currency) => currency != null));
    this.currenciesOptions = [{ value: '', label: '' }];
    co.add(crossRateResponse.mainCurrency);
    co.forEach((currency) => this.currenciesOptions.push({ value: currency, label: currency }));
  }

  private resetMenu(): void {
    this.contextMenuItems = this.getShowMenu();
    this.activePanelService.activatePanel(this, {
      showMenu: this.contextMenuItems,
      editMenu: null
    });
  }

  private getShowMenu() {
    const menuItems: MenuItem[] = [];
    this.indicatorDefinitions.defMap.forEach((iDef: IndicatorDefinition, taIndicators: TaIndicators) => {
      iDef.menuItem = {
        label: TaIndicators[taIndicators],
        icon: iDef.shown ? BaseSettings.ICONNAME_SQUARE_CHECK : BaseSettings.ICONNAME_SQUARE_EMTPY,
        command: () => this.onOffIndicator(TaIndicators[taIndicators], iDef),
        disabled: !this.possibleShowingTaIndicator(),
        items: [
          {
            label: `EDIT_RECORD|${TaIndicators[taIndicators]}`,
            command: () => this.editIndicatorParam(iDef, TaIndicators[taIndicators])
          }
        ]
      };
      menuItems.push(iDef.menuItem);
    });
    // The PDF is a different kind of action than the indicators above it
    menuItems.push({ separator: true });
    menuItems.push({
      label: 'CHART_PDF' + BaseSettings.DIALOG_MENU_SUFFIX,
      icon: 'pi pi-file-pdf gt-icon',
      disabled: !this.canExportPdf(),
      command: () => this.openChartPdfDialog()
    });
    // The position of the same security in the same scope; the PDF condition is exactly "one security shown". The
    // markers come from the same scope, so without any transaction there is no position to show.
    menuItems.push({
      label: 'SECURITY_POSITION_CHART',
      disabled: !this.canExportPdf() || !this.hasTransactions(),
      command: () =>
        this.timeSeriesQuotesService.showChartOfSecurity(AppSettings.SECURITY_POSITION_CHART, this.seriesParams[0])
    });
    TranslateHelper.translateMenuItems(menuItems, this.translateService, false);
    return menuItems;
  }

  private possibleShowingTaIndicator(): boolean {
    return (
      this.loadedData.length === 1 &&
      (this.loadedData[0].currencySecurity === this.requestedCurrency || this.requestedCurrency === '')
    );
  }

  /**
   * Switches an indicator on or off. The decision follows the indicator's own state, not the icon of the clicked menu
   * item, which may belong to a menu built before the last change.
   */
  private onOffIndicator(taIndicators: string, iDef: IndicatorDefinition): void {
    if (!iDef.shown) {
      this.loadAndShowIndicatorDataWithMenu(taIndicators, iDef);
    } else {
      const wasOscillator = iDef.isOscillator;
      this.deleteTaIndicator(iDef);
      // Replot the chart when turning off an oscillator to remove the subplot layout
      if (wasOscillator) {
        this.prepareLoadedDataAndPlot(true);
      }
    }
  }

  private editIndicatorParam(iDef: IndicatorDefinition, taIndicators: string): void {
    const taFormDefinition = this.taFormDefinitions?.[taIndicators];
    if (!taFormDefinition) return;
    const dataModel = this.usersettingsService.retrieveObject(AppSettings.TA_INDICATORS_STORE + taIndicators);
    this.taEditParam = new TaEditParam(
      taIndicators,
      dataModel ? dataModel : taFormDefinition.defaultDataModel,
      DynamicFieldModelHelper.createConfigFieldsFromDescriptor(
        this.translateService,
        taFormDefinition.taFormList,
        '',
        true,
        'APPLY'
      )
    );
    this.visibleTaDialog.set(true);
  }

  private loadAndShowIndicatorDataWithMenu(taIndicators: string, iDef: IndicatorDefinition): void {
    if (!this.taFormDefinitions?.[taIndicators]) return;
    requireInitialized(iDef.menuItem, 'Indicator menu').icon = BaseSettings.ICONNAME_SQUARE_CHECK;
    iDef.shown = true;
    this.loadAndShowIndicatorData(taIndicators, iDef);
  }

  private loadAndShowIndicatorData(taIndicators: string, iDef: IndicatorDefinition): void {
    const definition = this.taFormDefinitions?.[taIndicators];
    if (!definition) return;
    const dataModel: string =
      this.usersettingsService.retrieveObject(AppSettings.TA_INDICATORS_STORE + taIndicators) ||
      definition.defaultDataModel;
    this.indicatorDefinitions.idSecuritycurrency = this.loadedData[0].idSecuritycurrency;
    iDef.pendingLoad?.unsubscribe();
    iDef.pendingLoad = this.historyquoteService
      .getTaWithShortMediumLongInputPeriod(
        taIndicators,
        this.indicatorDefinitions.idSecuritycurrency,
        dataModel,
        this.includeDividends
      )
      .subscribe((taTraceIndicatorDataList: TaTraceIndicatorData[]) => {
        iDef.pendingLoad = undefined;
        if (this.destroyed || !iDef.shown) return;
        // The new values replace the traces on screen, e.g. after the parameters were applied unchanged.
        this.removeTaTraces(iDef);
        iDef.taTraceIndicatorDataList = taTraceIndicatorDataList;
        if (iDef.isOscillator) {
          // Replot the entire chart to include subplot layout for oscillator indicators
          this.prepareLoadedDataAndPlot(true);
        } else {
          this.createTaTrace(iDef);
        }
      });
  }

  private deleteShownTaTraceWhenInputDataHasChanged(
    taIndicator: string,
    iDef: IndicatorDefinition,
    newDataModel: any,
    taFormDefinition: TaFormDefinition
  ): void {
    if (iDef.shown) {
      const existingDataModel = this.usersettingsService.retrieveObject(AppSettings.TA_INDICATORS_STORE + taIndicator);
      if (!DynamicFieldModelHelper.isDataModelEqual(existingDataModel, newDataModel, taFormDefinition.taFormList)) {
        this.deleteTaIndicator(iDef);
      }
    }
  }

  private deleteTaIndicator(iDef: IndicatorDefinition) {
    iDef.pendingLoad?.unsubscribe();
    iDef.pendingLoad = undefined;
    if (iDef.shown) {
      requireInitialized(iDef.menuItem, 'Indicator menu').icon = BaseSettings.ICONNAME_SQUARE_EMTPY;
      iDef.shown = false;
      this.removeTaTraces(iDef);
    }
  }

  /**
   * Removes the traces of an indicator from the chart and moves the indices of the traces behind them.
   */
  private removeTaTraces(iDef: IndicatorDefinition): void {
    const traceIndices = iDef.taTraceIndicatorDataList
      .map((taT) => taT.traceIndex)
      .filter((index): index is number => index != null)
      .sort((a, b) => b - a);
    iDef.taTraceIndicatorDataList.forEach((taT) => (taT.traceIndex = undefined));
    if (traceIndices.length === 0) return;
    this.plotly?.deleteTraces(this.chartElement().nativeElement, traceIndices);
    this.adjustTATraceIndices(traceIndices);
  }

  /**
   * Shifts the remaining indicator trace indices after traces were deleted.
   *
   * @param traceIndices the deleted indices in descending order, so each comparison uses the positions still valid
   */
  private adjustTATraceIndices(traceIndices: number[]): void {
    for (const index of traceIndices) {
      this.indicatorDefinitions.defMap.forEach((iDefI: IndicatorDefinition) => {
        iDefI.taTraceIndicatorDataList.forEach((ttid) => {
          if (ttid.traceIndex != null && ttid.traceIndex > index) ttid.traceIndex--;
        });
      });
    }
  }

  /**
   * A new plot holds no indicator traces; the indices of the previous plot would point to other traces.
   */
  private forgetTaTraceIndices(): void {
    this.indicatorDefinitions.defMap.forEach((iDef: IndicatorDefinition) =>
      iDef.taTraceIndicatorDataList.forEach((taT) => (taT.traceIndex = undefined))
    );
  }

  private createTaTrace(iDef: IndicatorDefinition): void {
    this.removeTaTraces(iDef);
    iDef.taTraceIndicatorDataList.forEach((taTraceIndicatorData: TaTraceIndicatorData) => {
      const foundStartIndex = AppHelper.binarySearch(
        taTraceIndicatorData.taIndicatorData,
        moment(this.fromDate).format(BaseSettings.FORMAT_DATE_SHORT_NATIVE),
        this.compareHistoricalFN
      );

      const trace: any = {
        type: 'scatter',
        mode: 'lines',
        name: `${taTraceIndicatorData.traceName} (${taTraceIndicatorData.period})`,
        x: taTraceIndicatorData.taIndicatorData
          .slice(foundStartIndex, taTraceIndicatorData.taIndicatorData.length)
          .map((taIndicatorData) => taIndicatorData.date),
        line: { width: 1 }
      };

      if (iDef.isOscillator) {
        // Oscillator indicators (RSI) display on separate y-axis with 0-100 scale
        // Use yaxis3 since yaxis2 is reserved for holdings
        trace.yaxis = 'y3';
        trace.y = taTraceIndicatorData.taIndicatorData
          .slice(foundStartIndex, taTraceIndicatorData.taIndicatorData.length)
          .map((taIndicatorData) => taIndicatorData.value);
      } else {
        // Overlay indicators (SMA/EMA) follow the price chart
        trace.y = taTraceIndicatorData.taIndicatorData
          .slice(foundStartIndex, taTraceIndicatorData.taIndicatorData.length)
          .map((taIndicatorData) =>
            this.usePercentage
              ? this.loadedData[0].factor != null
                ? taIndicatorData.value * this.loadedData[0].factor - 100
                : null
              : taIndicatorData.value
          );
      }

      const chartElement = this.chartElement();
      this.plotly?.addTraces(chartElement.nativeElement, trace);
      taTraceIndicatorData.traceIndex = chartElement.nativeElement.data.length - 1;
    });
  }

  private redoTaAfterDateChange(): void {
    this.indicatorDefinitions.defMap.forEach((iDef: IndicatorDefinition, taIndicators: TaIndicators) => {
      if (iDef.shown) {
        if (this.possibleShowingTaIndicator()) {
          if (this.indicatorDefinitions.idSecuritycurrency === this.loadedData[0].idSecuritycurrency) {
            this.createTaTrace(iDef);
          } else {
            this.loadAndShowIndicatorData(TaIndicators[taIndicators], iDef);
          }
        }
      }
    });
  }

  private evaluateOldestYoungestMatchDate(): void {
    const nonEmpty = this.loadedData.filter((ld) => ld.historyquotesNorm.length > 0);
    const starts = nonEmpty.map((ld) => ld.historyquotesNorm[0].date);
    const ends = nonEmpty.map((ld) => ld.historyquotesNorm[ld.historyquotesNorm.length - 1].date);
    this.oldestMatchDate = starts.length ? starts.reduce((a, b) => (a > b ? a : b)) : null;
    this.youngestMatchDate = ends.length ? ends.reduce((a, b) => (a < b ? a : b)) : null;
    this.matchEveryHistoryquotesYoungestDate();
    const oldest = this.oldestDate;
    const youngest = this.youngestDate;
    if (!this.fromDate || this.loadedData.length === 1 || (oldest && oldest.getTime() > this.fromDate.getTime())) {
      this.fromDate = oldest;
    }
    this.startDate = oldest
      ? new Date(oldest)
      : new Date(
          sessionStorage.getItem(GlobalSessionNames.OLDEST_TRADING_DAY) ?? BaseSettings.OLDEST_TRADING_DAY_FALLBACK
        );
    this.endDate = youngest ? new Date(youngest) : new Date();
  }

  private matchEveryHistoryquotesYoungestDate(): void {
    if (!this.fromDate) return;
    const youngest = this.youngestMatchDate;
    let i = 0;
    while (i < this.loadedData.length) {
      if (this.loadedData[i].historyquotesNorm.length === 0) {
        i++;
        continue;
      }
      const fromStr = moment(this.fromDate).format(BaseSettings.FORMAT_DATE_SHORT_NATIVE);
      // Never advance past the youngest common quote date — no later date can ever match exactly,
      // which would spin this loop forever (e.g. fromDate set to today for an untraded security).
      if (youngest && fromStr >= youngest) {
        this.fromDate = new Date(youngest);
        return;
      }
      const foundStartIndex = AppHelper.binarySearch(
        this.loadedData[i].historyquotesNorm,
        fromStr,
        this.compareHistoricalFN
      );
      if (foundStartIndex < 0) {
        this.fromDate = moment(this.fromDate).add(1, 'days').toDate();
        i = 0;
        continue;
      }
      i++;
    }
  }

  private createAllQuotesLines(): any[] {
    const traces: any[] = [];
    for (const ld of this.loadedData) {
      // Select trace type based on chart type setting
      // Candlestick/OHLC only available for single instrument with OHLC data
      if (this.loadedData.length === 1 && this.ohlcAvailable && ld.ohlcData) {
        switch (this.selectedChartType) {
          case ChartType.CANDLESTICK:
            ld.historicalLine = this.getCandlestickTrace(ld);
            break;
          case ChartType.OHLC:
            ld.historicalLine = this.getOhlcTrace(ld);
            break;
          default:
            ld.historicalLine = this.getHistoricalLineTrace(ld);
        }
      } else {
        ld.historicalLine = this.getHistoricalLineTrace(ld);
      }

      traces.push(ld.historicalLine);
    }
    return traces;
  }

  private plot(element: any, traces: any, layout: any): void {
    const plotly = requireInitialized(this.plotly, 'Time-series renderer');
    const config = PlotlyLocales.setPlotyLocales(this.gps);
    config.modeBarButtonsToRemove = ['lasso2d', 'select2d'];
    config.modeBarButtonsToAdd = [
      'drawline',
      'drawopenpath',
      'drawclosedpath',
      'drawcircle',
      'drawrect',
      'eraseshape',
      ...this.shapeController.getModeBarButtons()
    ];
    config.displaylogo = false;
    this.plotConfig = config;
    plotly.purge(this.chartElement().nativeElement);
    PlotlyHelper.applyThemeToLayout(layout, PlotlyHelper.getThemeSurface(element));
    plotly.newPlot(element, traces, layout, config).then(this.attachTooltip.bind(this));
    element.on('plotly_afterplot', this.attachTooltip.bind(this));
    element.on('plotly_relayout', (eventData: Record<string, unknown>) => this.shapeController.onRelayout(eventData));

    PlotlyHelper.registerPlotlyClick(element, this.chartDataPointClicked.bind(this));
    if (!this.subscriptionViewSizeChanged) {
      this.subscriptionViewSizeChanged = this.viewSizeChangedService.viewSizeChanged$.subscribe((changedViewSizeType) =>
        plotly.Plots.resize(element)
      );
    }
  }

  private createTodayAsHistoryquote(
    sTimestamp: string | null | undefined,
    sLast: number | null | undefined,
    historyquotes: HistoryquoteDateClose[]
  ) {
    if (sLast != null && sTimestamp != null) {
      const dateLastStr = moment(sTimestamp).format(BaseSettings.FORMAT_DATE_SHORT_NATIVE);
      if (historyquotes.length === 0 || dateLastStr > historyquotes[historyquotes.length - 1].date) {
        const historyquoteToday: HistoryquoteDateClose = {
          date: dateLastStr,
          close: sLast
        };
        historyquotes.push(historyquoteToday);
      }
    }
  }

  private attachTooltip(): void {
    PlotlyHelper.attachTooltip(this.legendTooltipMap, this.chartElement());
  }

  private getLayout(
    holdingLayout: {
      yaxis2: {
        title: { text: string; font: { color: string } };
        tickfont: { color: string };
        overlaying: string;
        side: string;
      };
    },
    shapes: any[] = []
  ): any {
    const dateNative = moment(this.fromDate).format(BaseSettings.FORMAT_DATE_SHORT_NATIVE);
    // Oscillators can only be displayed when showing a single security
    const hasOscillator = this.loadedData.length === 1 && this.indicatorDefinitions.hasShownOscillator();
    const hasVolume = this.showVolume && this.loadedData.length === 1 && this.volumeAvailable;

    // Determine chart title based on selected chart type
    let chartTitle = 'LINE_CHART';
    if (this.loadedData.length === 1 && this.ohlcAvailable) {
      switch (this.selectedChartType) {
        case ChartType.CANDLESTICK:
          chartTitle = 'CANDLESTICK_CHART';
          break;
        case ChartType.OHLC:
          chartTitle = 'OHLC_CHART';
          break;
      }
    }

    const layout: any = {
      title: { text: chartTitle },
      showlegend: true,
      legend: PlotlyHelper.getLegendUnderChart(11),
      xaxis: {
        autorange: false,
        range: [dateNative, this.youngestMatchDate],
        rangeslider: {
          autorange: false,
          range: [dateNative, this.youngestMatchDate]
        },
        type: 'date'
      },
      yaxis: {
        autorange: true,
        ticksuffix: this.usePercentage ? '%' : '',
        fixedrange: false,
        type: this.useLogarithmicScale ? 'log' : 'linear'
      },
      newshape: {
        line: { color: 'cyan', width: 2 },
        fillcolor: 'rgba(0, 255, 255, 0.1)'
      },
      shapes: shapes
    };

    // Configure subplot layout based on active subcharts
    if (hasOscillator && hasVolume) {
      // Price: 50%, Volume: 17%, RSI: 25%, gaps: 8%
      layout.grid = {
        rows: 3,
        columns: 1,
        pattern: 'independent',
        roworder: 'top to bottom'
      };
      layout.yaxis.domain = [0.5, 1];
      layout.yaxis4 = {
        domain: [0.3, 0.47],
        autorange: true,
        fixedrange: true,
        showgrid: true,
        gridcolor: 'rgba(128, 128, 128, 0.3)'
      };
      layout.yaxis3 = {
        domain: [0, 0.25],
        range: [0, 100],
        fixedrange: true,
        dtick: 10,
        showgrid: true,
        gridcolor: 'rgba(128, 128, 128, 0.3)'
      };
      layout.xaxis.rangeslider.thickness = 0.03;
    } else if (hasVolume) {
      // Price: 70%, Volume: 25%, gap: 5%
      layout.grid = {
        rows: 2,
        columns: 1,
        pattern: 'independent',
        roworder: 'top to bottom'
      };
      layout.yaxis.domain = [0.3, 1];
      layout.yaxis4 = {
        domain: [0, 0.25],
        autorange: true,
        fixedrange: true,
        showgrid: true,
        gridcolor: 'rgba(128, 128, 128, 0.3)'
      };
      layout.xaxis.rangeslider.thickness = 0.04;
    } else if (hasOscillator) {
      // Use grid layout with 2 rows
      layout.grid = {
        rows: 2,
        columns: 1,
        pattern: 'independent',
        roworder: 'top to bottom'
      };
      // Price chart takes 65% height (top)
      layout.yaxis.domain = [0.35, 1];
      // RSI/oscillator takes 30% height (bottom), with 5% gap
      layout.yaxis3 = {
        domain: [0, 0.3],
        range: [0, 100],
        fixedrange: true,
        dtick: 10,
        showgrid: true,
        gridcolor: 'rgba(128, 128, 128, 0.3)'
      };
      // Adjust rangeslider to not overlap with RSI panel
      layout.xaxis.rangeslider.thickness = 0.05;
    } else {
      // Reset to full height when no subcharts are shown
      layout.yaxis.domain = [0, 1];
    }

    if (holdingLayout) {
      Object.assign(layout, holdingLayout);
    }
    PlotlyHelper.translateLayout(this.translateService, layout);
    return layout;
  }
}

class LoadedData {
  public factor: number | null = null;
  public historicalLine: any;
  public historyquotesNorm: HistoryquoteDateClose[];
  /** Steps of the total return adjustment, empty when the prices are not adjusted */
  public totalReturnFactors: TotalReturnFactor[] = [];
  /** The security should distribute, but its series holds no dividend */
  public dividendDataMissing = false;

  constructor(
    public idSecuritycurrency: number,
    public nameSecuritycurrency: CurrencypairWithTransaction | SecurityTransactionSummary,
    public historyquotes: HistoryquoteDateClose[],
    public currencySecurity: string | null,
    public ohlcData?: HistoryquoteOHLC[]
  ) {
    this.historyquotesNorm = historyquotes;
  }

  /**
   * Takes over the total return information of a chart response.
   *
   * @param chartResponse the response the quotes came from
   */
  setTotalReturn(chartResponse: HistoryquoteChartResponse): void {
    this.totalReturnFactors = chartResponse.totalReturn ? (chartResponse.totalReturnFactors ?? []) : [];
    this.dividendDataMissing = !!chartResponse.dividendDataMissing;
  }

  /**
   * Replaces the quotes after they were loaded again with or without dividends.
   *
   * @param historyquotes the closes
   * @param ohlcData the OHLC data, undefined when not available
   * @param chartResponse the response the quotes came from
   */
  replaceQuotes(
    historyquotes: HistoryquoteDateClose[],
    ohlcData: HistoryquoteOHLC[] | undefined,
    chartResponse: HistoryquoteChartResponse
  ): void {
    this.historyquotes = historyquotes;
    this.historyquotesNorm = historyquotes;
    this.ohlcData = ohlcData;
    this.setTotalReturn(chartResponse);
  }

  /**
   * The total return factor of a date, i.e. that of the first ex-date after it. Used to place a real trade price on
   * the adjusted line.
   *
   * @param dateStr date in the native short format (yyyy-MM-dd)
   * @returns the factor, 1 when no ex-date follows or the prices are not adjusted
   */
  totalReturnFactorAt(dateStr: string): number {
    return totalReturnFactorAt(this.totalReturnFactors, dateStr);
  }
}

class CurrencyPairTraceValues {
  public sizes: { [key: string]: { size: number[] } } = {};
  public minAmount = Number.MAX_VALUE;
  public maxAmount = 0;
}
