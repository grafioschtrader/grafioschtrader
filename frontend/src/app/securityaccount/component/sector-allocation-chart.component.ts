import {
  Component,
  ElementRef,
  Injector,
  OnDestroy,
  afterNextRender,
  computed,
  effect,
  inject,
  signal,
  untracked,
  viewChild
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { hidden, metadata, SchemaPathTree } from '@angular/forms/signals';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import type { Data, Layout } from 'plotly.js';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { FormConfig } from '../../lib/dynamic-form/models/form.config';
import type { FieldFormGroup } from '../../lib/dynamic-form/models/form.group.definition';
import { ValueKeyHtmlSelectOptions } from '../../lib/dynamic-form/models/value.key.html.select.options';
import { SignalDynamicFormComponent } from '../../lib/dynamic-form/signal/signal-dynamic-form.component';
import { FIELD_DISPLAY } from '../../lib/dynamic-form/signal/signal-form.model';
import { HelpIds } from '../../lib/help/help.ids';
import { AppHelper } from '../../lib/helper/app.helper';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { ViewSizeChangedService } from '../../lib/layout/service/view.size.changed.service';
import type { IGlobalMenuAttach, PanelClickEvent } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../lib/mainmenubar/service/active.panel.service';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import { UserSettingsService } from '../../lib/services/user.settings.service';
import { ThemeService } from '../../lib/theme/theme.service';
import { AppSettings } from '../../shared/app.settings';
import { AppHelpIds } from '../../shared/help/help.ids';
import { PlotlyHelper } from '../../shared/chart/plotly.helper';
import { PlotlyInstance, PlotlyLoaderService } from '../../shared/chart/plotly.loader';
import { PlotlyLocales } from '../../shared/plotlylocale/plotly.locales';
import { countryNamesFor } from '../model/look.through.display';
import {
  SectorAllocationFigure,
  SectorAllocationView,
  SectorChartFormat,
  SectorChartSide,
  sectorAllocationChartKind,
  sectorAllocationFigure,
  sectorAllocationHasNegativeSide,
  sectorAllocationSideHasLeaves
} from '../model/sector.allocation.chart';
import { SectorAllocationChartInput, SectorAllocationChartService } from '../service/sector.allocation.chart.service';

/** The select and the side switch above the chart. */
interface SectorAllocationChartFormModel {
  chartType: string | null;
  negativeSide: boolean | null;
}

/**
 * Chart of the current allocation in the lower display area, with one branch per asset class, drawn as a
 * treemap (default), sunburst or signed bars. The view is chosen in the select and stored per tenant; switching it
 * redraws the loaded allocation without another valuation. Treemap and sunburst draw one side at a time: the positive
 * leaves, or after ticking the checkbox the negative ones. The checkbox appears only when the allocation has a negative
 * leaf; it is not stored and returns to the positive side when a new allocation has none.
 * Both tabs publish each load through {@link SectorAllocationChartService}, so the chart follows the
 * table. Every amount and share comes from the backend; this component only maps, formats and draws.
 */
@Component({
  selector: 'sector-allocation-chart',
  template: `
    <div
      class="data-container sector-allocation-chart"
      (click)="onComponentClick($event)"
      [class.active-border]="isActivated()"
      [class.passiv-border]="!isActivated()">
      <signal-dynamic-form
        [config]="config"
        [formConfig]="formConfig"
        [rules]="rules"
        [values]="startValues"
        #form="signalDynamicForm" />
      @if (noDataTextKey(); as key) {
        <h4>{{ key | translate }}</h4>
      }
      <div #chart class="sector-allocation-chart-plot" [hidden]="!!noDataTextKey()"></div>
    </div>
  `,
  styles: [
    `
      .sector-allocation-chart {
        display: flex;
        flex-direction: column;
        height: calc(100% - 8px);
      }
      .sector-allocation-chart-plot {
        flex: 1 1 auto;
        min-height: 320px;
        width: 100%;
      }
    `
  ],
  imports: [TranslateModule, SignalDynamicFormComponent]
})
export class SectorAllocationChartComponent implements IGlobalMenuAttach, OnDestroy {
  private readonly chartService = inject(SectorAllocationChartService);
  private readonly activePanelService = inject(ActivePanelService);
  private readonly usersettingsService = inject(UserSettingsService);
  private readonly gps = inject(GlobalparameterService);
  private readonly countryName = countryNamesFor(this.gps.getUserLang());
  private readonly translateService = inject(TranslateService);
  private readonly plotlyLoader = inject(PlotlyLoaderService);
  private readonly themeService = inject(ThemeService);
  private readonly renderInjector = inject(Injector);

  private readonly form = viewChild<SignalDynamicFormComponent<SectorAllocationChartFormModel>>('form');
  private readonly chartElement = viewChild.required<ElementRef<HTMLElement>>('chart');

  readonly formConfig: FormConfig = AppHelper.getDefaultFormConfig(this.gps, 2, null, true);
  readonly config: FieldFormGroup[] = [
    DynamicFieldHelper.createFieldSelectStringHeqF('chartType', true, { usedLayoutColumns: 6 }),
    DynamicFieldHelper.createFieldCheckboxHeqF('negativeSide', { usedLayoutColumns: 6 })
  ];
  readonly startValues: Partial<SectorAllocationChartFormModel> = { chartType: this.storedView(), negativeSide: false };

  private readonly viewTexts = signal<Record<string, string>>({});
  /** The loaded allocation has a negative leaf, so treemap and sunburst can switch to the negative side. */
  private readonly negativeSideAvailable = computed(() => {
    const input = this.chartService.chartInput();
    return !!input && sectorAllocationHasNegativeSide(input.allocation);
  });
  private readonly viewOptions = computed(() => {
    const texts = this.viewTexts();
    return Object.values(SectorAllocationView).map((view) => new ValueKeyHtmlSelectOptions(view, texts[view] ?? view));
  });
  readonly rules = (p: SchemaPathTree<SectorAllocationChartFormModel>): void => {
    metadata(p.chartType, FIELD_DISPLAY, () => ({ valueKeyHtmlOptions: this.viewOptions() }));
    hidden(p.negativeSide, {
      when: ({ valueOf }) =>
        !this.negativeSideAvailable() || valueOf(p.chartType) === SectorAllocationView.SECTOR_CHART_BAR
    });
  };

  /** Translation key of the text shown instead of a chart, null while a chart is shown or nothing is loaded. */
  readonly noDataTextKey = signal<string | null>(null);

  private readonly amountField = ShowRecordConfigBase.createColumnConfig(DataType.NumericShowZero, 'value', null);
  private readonly percentageField = ShowRecordConfigBase.createColumnConfig(
    DataType.Numeric,
    'value',
    null,
    true,
    true,
    { fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION }
  );
  private readonly plotlyConfig = { ...PlotlyLocales.setPlotyLocales(this.gps), displaylogo: false, responsive: true };

  /** Set once the first chart has loaded the library; cleanup never triggers the import. */
  private plotly?: PlotlyInstance;
  private destroyed = false;
  /** Raised by every draw, so a draw still waiting for the library is dropped when a newer one follows. */
  private drawVersion = 0;

  constructor() {
    TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config, false);
    const views = Object.values(SectorAllocationView);
    this.translateService
      .get(views)
      .pipe(takeUntilDestroyed())
      .subscribe((texts: Record<string, string>) => this.viewTexts.set(texts));
    PlotlyHelper.effectOnThemeChange(this.themeService.isDark, () => this.restyleForTheme());
    effect(() => {
      const view = this.form()?.value('chartType') as string | null | undefined;
      const negativeSide = this.form()?.value('negativeSide') === true;
      const input = this.chartService.chartInput();
      const available = this.negativeSideAvailable();
      untracked(() => {
        if (negativeSide && !available) {
          // A newly published allocation without a negative leaf; the changed value triggers the next draw.
          this.form()?.setValue('negativeSide', false);
        } else {
          this.redraw(view ?? null, negativeSide ? SectorChartSide.NEGATIVE : SectorChartSide.POSITIVE, input);
        }
      });
    });
    inject(ViewSizeChangedService)
      .viewSizeChanged$.pipe(takeUntilDestroyed())
      .subscribe(() => this.resizeChart());
  }

  isActivated(): boolean {
    return this.activePanelService.isActivated(this);
  }

  onComponentClick(_event: PanelClickEvent): void {
    this.activePanelService.activatePanel(this);
  }

  hideContextMenu(): void {}

  callMeDeactivate(): void {}

  getHelpContextId(): string {
    const titleKey = this.chartService.chartInput()?.titleKey;
    return titleKey === 'COUNTRIES' || titleKey === 'COMPANIES' || titleKey === 'BONDS' || titleKey === 'COMMODITIES'
      ? AppHelpIds.HELP_PORTFOLIOS_LOOK_THROUGH
      : HelpIds.HELP_PORTFOLIOS_SECTOR_ALLOCATION;
  }

  ngOnDestroy(): void {
    this.destroyed = true;
    this.plotly?.purge(this.chartElement().nativeElement);
    this.activePanelService.destroyPanel(this);
  }

  private storedView(): SectorAllocationView {
    const stored = this.usersettingsService.readSingleValue(this.getStoreKey());
    return Object.values(SectorAllocationView).includes(stored) ? stored : SectorAllocationView.SECTOR_CHART_TREEMAP;
  }

  private getStoreKey(): string {
    return this.gps.getIdTenant() + '_' + AppSettings.SECTOR_ALLOCATION_CHART_TYPE;
  }

  /**
   * Draws the latest allocation in the chosen view and side, or shows why there is nothing to draw. The view is stored,
   * the side is not.
   */
  private redraw(view: string | null, side: SectorChartSide, input: SectorAllocationChartInput | null): void {
    const chosen = Object.values(SectorAllocationView).find((v) => v === view);
    if (chosen && chosen !== this.usersettingsService.readSingleValue(this.getStoreKey())) {
      this.usersettingsService.saveSingleValue(this.getStoreKey(), chosen);
    }
    const version = ++this.drawVersion;
    this.plotly?.purge(this.chartElement().nativeElement);
    if (!chosen || !input) {
      this.noDataTextKey.set(null);
      return;
    }
    const kind = sectorAllocationChartKind(input.allocation, chosen);
    if (!kind) {
      this.noDataTextKey.set('SECTOR_CHART_NO_DATA');
      return;
    }
    if (kind !== 'bar' && !sectorAllocationSideHasLeaves(input.allocation, side)) {
      this.noDataTextKey.set('SECTOR_CHART_SIDE_EMPTY');
      return;
    }
    this.noDataTextKey.set(null);
    // Wait until the chart element is no longer hidden, otherwise Plotly measures a zero size.
    afterNextRender(
      () =>
        this.plotlyLoader.load().then(
          (plotly) => {
            if (!this.destroyed && version === this.drawVersion) {
              this.plotly = plotly;
              this.plot(plotly, input, kind, chosen, side);
            }
          },
          () => {}
        ),
      { injector: this.renderInjector }
    );
  }

  private plot(
    plotly: PlotlyInstance,
    input: SectorAllocationChartInput,
    kind: 'treemap' | 'sunburst' | 'bar',
    view: SectorAllocationView,
    side: SectorChartSide
  ): void {
    const element = this.chartElement().nativeElement;
    const surface = PlotlyHelper.getThemeSurface(element);
    const figure: SectorAllocationFigure = sectorAllocationFigure(
      input.allocation,
      kind,
      this.translateService.instant(input.titleKey),
      this.chartFormat(input.allocation.currency),
      surface.surfaceBg,
      side
    );
    // A switch of view or side starts at the root again; a redraw of the same view and side keeps the zoom.
    figure.layout['uirevision'] = `${view}/${side}`;
    PlotlyHelper.applyThemeToLayout(figure.layout, surface);
    plotly.newPlot(
      element,
      figure.data as unknown as Data[],
      figure.layout as unknown as Partial<Layout>,
      this.plotlyConfig
    );
  }

  private chartFormat(currency: string): SectorChartFormat {
    const amountField = { ...this.amountField, fixedCurrency: currency };
    return {
      translate: (key) => this.translateService.instant(key),
      countryName: this.countryName,
      amount: (value) =>
        `${AppHelper.getValueByPathWithField(this.gps, this.translateService, { value }, amountField, 'value')} ` +
        currency,
      percentage: (value) =>
        AppHelper.getValueByPathWithField(this.gps, this.translateService, { value }, this.percentageField, 'value') ??
        '0'
    };
  }

  /** Redraws in the colors of the new scheme; the tile borders take the new background, zoom and level are kept. */
  private restyleForTheme(): void {
    const element = this.chartElement().nativeElement as HTMLElement & { data?: Record<string, any>[] };
    if (!this.plotly || this.destroyed || !element.data) {
      return;
    }
    const surfaceBg = PlotlyHelper.getThemeSurface(element).surfaceBg;
    element.data
      .filter((trace) => trace['type'] === 'treemap' || trace['type'] === 'sunburst')
      .forEach(
        (trace) => (trace['marker'] = { ...trace['marker'], line: { ...trace['marker']?.line, color: surfaceBg } })
      );
    PlotlyHelper.restyleForTheme(this.plotly, element, this.plotlyConfig);
  }

  /** Resizes without redrawing, so a zoomed treemap or sunburst keeps its level. */
  private resizeChart(): void {
    const element = this.chartElement().nativeElement as HTMLElement & { data?: unknown };
    if (this.plotly && !this.noDataTextKey() && element.data) {
      this.plotly.Plots.resize(element);
    }
  }
}
