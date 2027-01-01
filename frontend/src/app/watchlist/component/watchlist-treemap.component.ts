import { httpResource } from '@angular/common/http';
import {
  afterNextRender,
  Component,
  computed,
  effect,
  ElementRef,
  inject,
  Injector,
  input,
  numberAttribute,
  OnDestroy,
  signal,
  untracked,
  viewChild
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { MenuItem } from '@openng/optimus-ui/api';
import { ButtonModule } from '@openng/optimus-ui/button';
import { ContextMenu, ContextMenuModule } from '@openng/optimus-ui/contextmenu';
import { TimeSeriesQuotesService } from '../../historyquote/service/time.series.quotes.service';
import { HelpIds } from '../../lib/help/help.ids';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { ViewSizeChangedService } from '../../lib/layout/service/view.size.changed.service';
import { reportResourceErrors } from '../../lib/login/service/resource.error.report';
import type { IGlobalMenuAttach, PanelClickEvent } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../lib/mainmenubar/service/active.panel.service';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import { UserSettingsService } from '../../lib/services/user.settings.service';
import { PlotlyInstance, PlotlyLoaderService } from '../../shared/chart/plotly.loader';
import { PlotlyLocales } from '../../shared/plotlylocale/plotly.locales';
import { InstrumentLogoService } from '../../shared/securitycurrency/instrument-logo.service';
import {
  WATCHLIST_TREEMAP_PERIODS,
  WatchlistTreemap,
  WatchlistTreemapGrouping,
  WatchlistTreemapNode,
  WatchlistTreemapPeriod,
  watchlistTreemapNodes
} from '../model/watchlist-treemap';
import { WatchlistService } from '../service/watchlist.service';
import { WatchlistTreemapChart } from './watchlist.treemap.chart';
import { PlotlyHelper } from '../../shared/chart/plotly.helper';
import { ThemeService } from '../../lib/theme/theme.service';

/**
 * Market map of a watchlist: stocks are grouped by asset class subcategory or sector. The area of a tile is the
 * market capitalisation in the main currency of the tenant and its colour the price change over the chosen period.
 * Stocks that cannot be drawn are named below the chart with their reason. A right click on the tile of a stock opens
 * the menu of its price history, which is also offered in the show menu of the main menu bar.
 */
@Component({
  template: `
    <div
      class="data-container watchlist-treemap"
      (click)="onComponentClick($event)"
      [class]="{ 'active-border': isActivated(), 'passiv-border': !isActivated() }">
      <div class="d-flex align-items-center flex-wrap gap-2">
        @if (useSector && data()?.sectorGroups?.length) {
          <label for="watchlist-treemap-grouping" class="mb-0">{{ 'WATCHLIST_TREEMAP_GROUPING' | translate }}</label>
          <select
            #groupingSelect
            id="watchlist-treemap-grouping"
            class="form-select form-select-sm"
            [value]="grouping()"
            (change)="changeGrouping(groupingSelect.value)">
            <option value="ASSETCLASS">{{ 'ASSETCLASS' | translate }}</option>
            <option value="SECTOR">{{ 'SECTOR' | translate }}</option>
          </select>
        }
        <label for="watchlist-treemap-period" class="mb-0">{{ 'PERIOD' | translate }}</label>
        <select
          #periodSelect
          id="watchlist-treemap-period"
          class="form-select form-select-sm"
          (change)="changePeriod(periodSelect.value)">
          @for (option of periods; track option) {
            <option [value]="option" [selected]="option === period()">{{ option | translate }}</option>
          }
        </select>
        <p-button
          [label]="'WATCHLIST_TREEMAP_REFRESH' | translate"
          [loading]="treemap.isLoading()"
          (click)="treemap.reload()">
          <i class="pi pi-refresh" pButtonIcon></i>
        </p-button>
      </div>
      @if (noEquities()) {
        <h4>{{ 'WATCHLIST_TREEMAP_NO_EQUITIES' | translate }}</h4>
      }
      <div
        #chart
        class="watchlist-treemap-plot"
        [hidden]="noEquities()"
        (contextmenu)="onChartContextMenu($event)"></div>
      <p-contextMenu #contextMenu [model]="contextMenuItems()" appendTo="body" />
      @if (data(); as loaded) {
        @if (excludedByReason().length > 0) {
          <div>
            <strong>{{ 'TREEMAP_NOT_SHOWN' | translate }}</strong>
            @for (group of excludedByReason(); track group.reasonKey) {
              <div>{{ group.reasonKey | translate }}: {{ group.names }}</div>
            }
          </div>
        }
        @if (loaded.notApplicableCount > 0) {
          <div>{{ 'WATCHLIST_TREEMAP_NOT_APPLICABLE' | translate: { count: loaded.notApplicableCount } }}</div>
        }
      }
    </div>
  `,
  styles: [
    `
      :host {
        display: block;
        height: 100%;
      }
      .watchlist-treemap {
        display: flex;
        flex-direction: column;
        height: calc(100% - 8px);
      }
      .watchlist-treemap select {
        width: auto;
      }
      .watchlist-treemap-plot {
        flex: 1 1 auto;
        min-height: 320px;
        width: 100%;
      }
    `
  ],
  imports: [TranslateModule, ButtonModule, ContextMenuModule]
})
export class WatchlistTreemapComponent implements OnDestroy, IGlobalMenuAttach {
  readonly id = input.required({ transform: numberAttribute });

  private readonly watchlistService = inject(WatchlistService);
  private readonly activePanelService = inject(ActivePanelService);
  private readonly viewSizeChangedService = inject(ViewSizeChangedService);
  private readonly translateService = inject(TranslateService);
  private readonly gps = inject(GlobalparameterService);
  private readonly settings = inject(UserSettingsService);
  private readonly groupingKey = `${this.gps.getIdUser()}_watchlistTreemapGrouping`;
  readonly useSector = this.gps.useSector();
  readonly grouping = signal<WatchlistTreemapGrouping>(
    this.useSector && this.settings.readSingleValue(this.groupingKey) === 'SECTOR' ? 'SECTOR' : 'ASSETCLASS'
  );
  private readonly periodKey = `${this.gps.getIdUser()}_watchlistTreemapPeriod`;
  readonly periods = WATCHLIST_TREEMAP_PERIODS;
  readonly period = signal<WatchlistTreemapPeriod>(toPeriod(this.settings.readSingleValue(this.periodKey)));
  private readonly plotlyLoader = inject(PlotlyLoaderService);
  private readonly renderInjector = inject(Injector);
  private readonly timeSeriesQuotesService = inject(TimeSeriesQuotesService);
  private readonly instrumentLogoService = inject(InstrumentLogoService);

  private readonly chartElement = viewChild.required<ElementRef<HTMLElement>>('chart');
  private readonly contextMenu = viewChild.required<ContextMenu>('contextMenu');

  /** Translated price history menu of the stock that was right clicked last. */
  readonly contextMenuItems = signal<MenuItem[]>([]);

  /** The market map of the watchlist; a reload also loads current prices on the server. */
  readonly treemap = httpResource<WatchlistTreemap>(() =>
    this.watchlistService.getWatchlistTreemapRequest(this.id(), this.period())
  );

  private readonly logoPathsByNode = computed(() => {
    this.instrumentLogoService.revision();
    const paths = new Map<string, string>();
    for (const node of this.data()?.nodes ?? []) {
      const logo = this.instrumentLogoService.getLogoUrl(node.resolvedLogo);
      if (logo) {
        paths.set(node.id, logo);
      }
    }
    return paths;
  });

  /** The loaded market map, null before the first answer and after a failed request. */
  readonly data = computed(() => (this.treemap.hasValue() ? this.treemap.value() : null));

  /** True when the answer contains no stock that can be drawn. */
  readonly noEquities = computed(() => this.data()?.nodes.length === 0);

  /** The stocks that are not drawn, one entry per reason. */
  readonly excludedByReason = computed(() => {
    const namesByReason = new Map<string, string[]>();
    this.data()?.excluded.forEach((e) =>
      namesByReason.set(e.reasonKey, [...(namesByReason.get(e.reasonKey) ?? []), e.label])
    );
    return [...namesByReason].map(([reasonKey, names]) => ({ reasonKey, names: names.join(', ') }));
  });

  private readonly plotlyConfig = {
    ...PlotlyLocales.setPlotyLocales(this.gps),
    displaylogo: false,
    responsive: true
  };

  /** Set once the first chart has loaded the library; cleanup never triggers the import. */
  private plotly?: PlotlyInstance;
  private destroyed = false;
  private readonly themeService = inject(ThemeService);
  /** Raised by every draw, so a draw still waiting for the library is dropped when a newer one follows. */
  private drawVersion = 0;
  private refreshLogoPreview?: () => void;
  /** Stock tile under the mouse pointer, reported by the hover events of Plotly; null over a group or outside. */
  private hoveredNode: WatchlistTreemapNode | null = null;
  /** Raised by every right click, so a late translation of an earlier menu is not shown anymore. */
  private menuVersion = 0;

  constructor() {
    reportResourceErrors(this.treemap, this.watchlistService);
    // The white logo badges stay white in both schemes; only the chrome follows the scheme.
    PlotlyHelper.effectOnThemeChange(this.themeService.isDark, () => {
      if (this.plotly && !this.destroyed) {
        PlotlyHelper.restyleForTheme(this.plotly, this.chartElement().nativeElement, this.plotlyConfig);
      }
    });
    effect(() => {
      if (!this.treemap.isLoading() && this.treemap.hasValue()) {
        const loaded = this.treemap.value();
        const nodes = watchlistTreemapNodes(loaded, this.grouping());
        untracked(() => this.draw({ ...loaded, nodes }));
      }
    });
    effect(() => {
      this.logoPathsByNode();
      untracked(() => this.refreshLogoPreview?.());
    });
    this.viewSizeChangedService.viewSizeChanged$.pipe(takeUntilDestroyed()).subscribe(() => this.resizeChart());
  }

  /** Switch the hierarchy of the loaded quotes and remember the choice across watchlists of this user. */
  changeGrouping(value: string): void {
    const grouping = this.useSector && value === 'SECTOR' ? 'SECTOR' : 'ASSETCLASS';
    this.grouping.set(grouping);
    this.settings.saveSingleValue(this.groupingKey, grouping);
  }

  /** Load the changes of another period and remember the choice across watchlists of this user. */
  changePeriod(value: string): void {
    const period = toPeriod(value);
    this.period.set(period);
    this.settings.saveSingleValue(this.periodKey, period);
  }

  isActivated(): boolean {
    return this.activePanelService.isActivated(this);
  }

  onComponentClick(_event: PanelClickEvent): void {
    this.activePanelService.activatePanel(this);
  }

  hideContextMenu(): void {
    this.contextMenu().hide();
  }

  /**
   * Opens the price history menu when the right click hits the tile of a stock. Elsewhere the browser keeps its own
   * menu, because a group or the path bar has no price history.
   *
   * @param event - Native right click on the chart
   */
  onChartContextMenu(event: MouseEvent): void {
    const node = this.hoveredNode;
    // The chart takes an instrument without currency for a currency pair, so a stock is only offered with its currency.
    if (node?.idSecuritycurrency == null || !node.currency) {
      return;
    }
    event.preventDefault();
    event.stopPropagation();
    const version = ++this.menuVersion;
    const menuItems = this.timeSeriesQuotesService.getMenuItems(node.idSecuritycurrency, node.currency, false, {
      noTransactionReceipts: true,
      hadPosition: node.hadPosition
    });
    TranslateHelper.translateMenuItems$(menuItems, this.translateService).subscribe((translated) => {
      if (this.destroyed || version !== this.menuVersion) {
        return;
      }
      this.contextMenuItems.set(translated);
      this.activePanelService.activatePanel(this, { showMenu: translated, editMenu: null });
      // The menu must render the new model before it measures its position.
      afterNextRender(() => this.contextMenu().show(event), { injector: this.renderInjector });
    });
  }

  callMeDeactivate(): void {}

  getHelpContextId(): string {
    return HelpIds.HELP_WATCHLIST_TREEMAP;
  }

  ngOnDestroy(): void {
    this.destroyed = true;
    this.plotly?.purge(this.chartElement().nativeElement);
    this.activePanelService.destroyPanel(this);
  }

  private draw(loaded: WatchlistTreemap): void {
    const version = ++this.drawVersion;
    this.refreshLogoPreview = undefined;
    if (loaded.nodes.length === 0) {
      afterNextRender(() => this.plotly?.purge(this.chartElement().nativeElement), { injector: this.renderInjector });
      return;
    }
    const rootLabel = this.translateService.instant('WATCHLIST_TREEMAP');
    const figure = new WatchlistTreemapChart(this.translateService, this.gps).getChartDefinition(rootLabel, loaded);
    // Wait until the chart element is no longer hidden, otherwise Plotly measures a zero size.
    afterNextRender(
      () =>
        this.plotlyLoader.load().then(
          (plotly) => {
            if (!this.destroyed && version === this.drawVersion) {
              this.plotly = plotly;
              this.hoveredNode = null;
              PlotlyHelper.applyThemeToLayout(
                figure.layout,
                PlotlyHelper.getThemeSurface(this.chartElement().nativeElement)
              );
              plotly
                .newPlot(this.chartElement().nativeElement, figure.data, figure.layout, this.plotlyConfig)
                .then((element) => {
                  if (this.destroyed || version !== this.drawVersion) return;

                  const chart = element as unknown as PlotlyEventElement;
                  this.registerHover(chart, loaded.nodes);
                  this.registerLogoPreview(chart);
                });
            }
          },
          () => {}
        ),
      { injector: this.renderInjector }
    );
  }

  /**
   * Tracks the stock tile under the mouse pointer. Plotly reports no right clicks, so the native context menu event
   * relies on the last hover. A new plot removes these listeners, therefore every draw registers them again.
   */
  private registerHover(element: PlotlyEventElement, nodes: WatchlistTreemapNode[]): void {
    element.on('plotly_hover', (data) => {
      const node = nodes[data.points[0]?.pointNumber];
      this.hoveredNode = node?.nodeType === 'SECURITY' ? node : null;
    });
    element.on('plotly_unhover', () => (this.hoveredNode = null));
  }

  private registerLogoPreview(chart: PlotlyEventElement): void {
    const clearLogos = () => chart.querySelectorAll('.watchlist-treemap-logo').forEach((logo) => logo.remove());
    const drawLogos = () => {
      clearLogos();
      const paths = this.logoPathsByNode();
      chart.querySelectorAll<PlotlyTile>('.treemaplayer g.slice').forEach((tile) => {
        // Plotly binds its hierarchy datum to the tile. Its nested id is the id passed in the trace.
        const nodeId = tile.__data__?.data?.data?.id;
        const logo = nodeId ? paths.get(nodeId) : undefined;
        const surface = tile.querySelector<SVGPathElement>(':scope > path.surface');
        if (!logo || !surface) return;

        const rendered = surface.getBoundingClientRect();
        if (rendered.width < 96 || rendered.height < 72) return;

        const { x, y, width, height } = surface.getBBox();
        const badgeWidth = Math.min(76, width * 0.55);
        const badgeHeight = Math.min(34, height * 0.34);
        const svgNamespace = 'http://www.w3.org/2000/svg';
        const badge = chart.ownerDocument.createElementNS(svgNamespace, 'g');
        badge.setAttribute('class', 'watchlist-treemap-logo');
        badge.setAttribute('aria-hidden', 'true');
        badge.setAttribute('pointer-events', 'none');
        badge.setAttribute('transform', `translate(${x + width - badgeWidth - 6}, ${y + height - badgeHeight - 6})`);

        const background = chart.ownerDocument.createElementNS(svgNamespace, 'rect');
        background.setAttribute('width', String(badgeWidth));
        background.setAttribute('height', String(badgeHeight));
        background.setAttribute('rx', '4');
        background.setAttribute('fill', '#fff');

        const image = chart.ownerDocument.createElementNS(svgNamespace, 'image');
        image.setAttribute('href', logo);
        image.setAttribute('x', '5');
        image.setAttribute('y', '3');
        image.setAttribute('width', String(badgeWidth - 10));
        image.setAttribute('height', String(badgeHeight - 6));
        badge.append(background, image);
        tile.append(badge);
      });
    };

    this.refreshLogoPreview = drawLogos;
    drawLogos();
    chart.on('plotly_afterplot', drawLogos);
    chart.on('plotly_transitioning', clearLogos);
    chart.on('plotly_transitioned', drawLogos);
  }

  private resizeChart(): void {
    const element = this.chartElement().nativeElement as HTMLElement & { data?: unknown };
    if (!this.noEquities() && element.data) {
      this.plotly?.Plots.resize(element);
    }
  }
}

/** The period of a stored or selected value, one day when it names none. */
function toPeriod(value: unknown): WatchlistTreemapPeriod {
  return WATCHLIST_TREEMAP_PERIODS.find((period) => period === value) ?? 'DAY_1';
}

/** Chart element after Plotly has attached its event emitter. */
type PlotlyEventElement = HTMLElement & {
  on(event: 'plotly_hover', handler: (data: { points: { pointNumber: number }[] }) => void): void;
  on(
    event: 'plotly_unhover' | 'plotly_afterplot' | 'plotly_transitioning' | 'plotly_transitioned',
    handler: () => void
  ): void;
};

type PlotlyTile = SVGGElement & { __data__?: { data?: { data?: { id?: string } } } };
