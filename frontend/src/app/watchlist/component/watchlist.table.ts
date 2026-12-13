import { requireInitialized } from '../../lib/helper/required-state';
import type { PanelClickEvent } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import {
  afterNextRender,
  AfterViewInit,
  ChangeDetectorRef,
  computed,
  DestroyRef,
  Directive,
  effect,
  inject,
  input,
  linkedSignal,
  numberAttribute,
  OnDestroy,
  signal,
  untracked,
  viewChild
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router } from '@angular/router';
import { ConfirmationService, MenuItem, MenuItemCommandEvent, SortEvent, SortMeta } from '@openng/optimus-ui/api';
import { DialogService } from '@openng/optimus-ui/dynamicdialog';
import moment from 'moment';
import { forkJoin, Subscription } from 'rxjs';
import { AlarmSetupService } from '../../algo/service/alarm.setup.service';
import { Currencypair } from '../../entities/currencypair';
import { WatchlistSecurityExists } from '../../entities/dnd/watchlist.security.exists';
import { Security } from '../../entities/security';
import { Securitycurrency } from '../../entities/securitycurrency';
import { LastpriceOrigin } from '../../entities/types/lastprice.origin';
import { CurrencypairWatchlist } from '../../entities/view/currencypair.watchlist';
import { SecuritycurrencyGroup } from '../../entities/view/securitycurrency.group';
import type { SecuritycurrencyPosition } from '../../entities/view/securitycurrency.position';
import { Watchlist } from '../../entities/watchlist';
import { GlobalparameterGTService } from '../../gtservice/globalparameter.gt.service';
import { OptionalParameters, TimeSeriesQuotesService } from '../../historyquote/service/time.series.quotes.service';
import { BaseSettings } from '../../lib/base.settings';
import { ColumnConfig, TranslateValue } from '../../lib/datashowbase/column.config';
import { CellMark, ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { FilterType } from '../../lib/datashowbase/filter.type';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { DynamicDialogs } from '../../lib/dynamicdialog/component/dynamic.dialogs';
import { MailSendParam } from '../../lib/dynamicdialog/component/mail-send-dynamic-dialog.component';
import { HelpIds } from '../../lib/help/help.ids';
import { AppHelper } from '../../lib/helper/app.helper';
import { AuditHelper } from '../../lib/helper/audit.helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { IGlobalMenuAttach } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../lib/mainmenubar/service/active.panel.service';
import { DataChangedService } from '../../lib/maintree/service/data.changed.service';
import { TreeNavigationStateService } from '../../lib/maintree/service/tree.navigation.state.service';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { MessageToastService } from '../../lib/message/message.toast.service';
import { CellMarks } from '../../lib/theme/cell.marks';
import { ProcessedAction } from '../../lib/types/processed.action';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import { UDFMetadataHelper } from '../../lib/udfmeta/components/udf.metadata.helper';
import { UDFGeneralCallParam } from '../../lib/udfmeta/model/udf.metadata';
import { SecurityUDFHelper } from '../../securitycurrency/component/security.udf.helper';
import { ProductIconService } from '../../securitycurrency/service/product.icon.service';
import { AppSettings } from '../../shared/app.settings';
import { BusinessHelper } from '../../shared/helper/business.helper';
import { SpecialInvestmentInstruments } from '../../shared/types/special.investment.instruments';
import type { TenantLimit } from '../../shared/types/tenant.limit';
import { TransactionType } from '../../shared/types/transaction.type';
import { TransactionCallParam } from '../../transaction/component/transaction.call.parm';
import { InstrumentLogoService } from '../../shared/securitycurrency/instrument-logo.service';
import { WatchlistFilterSortStateService } from '../service/watchlist.filter.sort.state.service';
import { WatchlistSelectionStateService } from '../service/watchlist.selection.state.service';
import { WatchlistService } from '../service/watchlist.service';
import {
  WatchlistFilterSortSettingsData,
  WatchlistFilterSortSettingsDialogComponent
} from './watchlist-filter-sort-settings-dialog.component';
import { WatchlistHelper } from './watchlist.helper';

/**
 * Abstract base class for watchlist table components that provides comprehensive functionality for displaying
 * and managing securities and currency pairs in tabular format. Handles CRUD operations, context menus,
 * transaction dialogs, drag-and-drop, and various editing capabilities.
 */
@Directive()
export abstract class WatchlistTable extends TableConfigBase implements AfterViewInit, OnDestroy, IGlobalMenuAttach {
  readonly id = input.required({ transform: numberAttribute });

  protected tableFields(): ColumnConfig[] {
    return this.fields;
  }

  protected dialogService: DialogService = inject(DialogService);
  protected alarmSetupService: AlarmSetupService = inject(AlarmSetupService);
  protected timeSeriesQuotesService: TimeSeriesQuotesService = inject(TimeSeriesQuotesService);
  protected dataChangedService: DataChangedService = inject(DataChangedService);
  protected activePanelService: ActivePanelService = inject(ActivePanelService);
  protected watchlistService: WatchlistService = inject(WatchlistService);
  protected router: Router = inject(Router);
  protected activatedRoute: ActivatedRoute = inject(ActivatedRoute);
  protected confirmationService: ConfirmationService = inject(ConfirmationService);
  protected messageToastService: MessageToastService = inject(MessageToastService);
  protected productIconService: ProductIconService = inject(ProductIconService);
  protected instrumentLogoService: InstrumentLogoService = inject(InstrumentLogoService);
  protected changeDetectionStrategy: ChangeDetectorRef = inject(ChangeDetectorRef);
  private gpsGT: GlobalparameterGTService = inject(GlobalparameterGTService);

  /**
   * Key-value mapping of feed connector IDs to human-readable names.
   * Used for displaying user-friendly connector names in the UI instead of technical IDs.
   */
  readonly feedConnectorsKV = signal<{ [id: string]: string }>({});

  /** Single selection mode constant. */
  public static readonly SINGLE = 'single';
  /** Multiple selection mode constant. */
  public static readonly MULTIPLE = 'multiple';
  /** Enum reference for watchlist types used in templates. */
  WatchListType: typeof WatchListType = WatchListType;
  /** Enum reference for special investment instruments used in templates. */
  SpecialInvestmentInstruments: typeof SpecialInvestmentInstruments = SpecialInvestmentInstruments;
  /** Security and currency group data containing positions and metadata. */
  readonly securitycurrencyGroup = signal<SecuritycurrencyGroup | undefined>(undefined);
  /** List of security and currency positions displayed in the table. */
  readonly securityPositionList = computed(() => {
    const group = this.securitycurrencyGroup();
    return group ? [...group.securityPositionList, ...group.currencypairPositionList] : [];
  });
  /** Controls visibility of the security transaction dialog. */
  readonly visibleSecurityTransactionDialog = signal(false);
  /** Parameters for the transaction dialog. */
  private initializedTransactionCallParam?: TransactionCallParam;

  get transactionCallParam(): TransactionCallParam {
    return requireInitialized(this.initializedTransactionCallParam, 'WatchlistTable.transactionCallParam');
  }

  set transactionCallParam(value: TransactionCallParam) {
    this.initializedTransactionCallParam = value;
  }
  /** Controls visibility of the add instrument dialog. */
  readonly visibleAddInstrumentDialog = signal(false);
  /** Controls visibility of the security edit dialog. */
  readonly visibleEditSecurityDialog = signal(false);
  /** Controls visibility of the currency pair edit dialog. */
  readonly visibleEditCurrencypairDialog = signal(false);
  /** Controls visibility of the derived security edit dialog. */
  readonly visibleEditSecurityDerivedDialog = signal(false);

  /** Controls visibility of the UDF security edit dialog. */
  readonly visibleUDFSecurityDialog = signal(false);

  /** Controls visibility of the UDF general edit dialog. */
  readonly visibleUDFGeneralDialog = signal(false);

  /**
   * Controls the visibility of the dialog for adding instruments with price data problems.
   * When true, displays a dialog allowing users to add instruments that have feed issues.
   */
  public readonly visibleAddPriceProblemDialog = signal(false);

  /** Security parameter for derived security dialogs. */
  securityCallParam: Security | null = null;

  /** Security or currency parameter for edit dialogs. */
  securityCurrencypairCallParam: Security | Securitycurrency | null = null;

  /** Current tenant ID. */
  readonly idTenant = this.gps.requireIdTenant();

  /** Loading state indicator. */
  readonly loading = signal(false);

  /** Current watchlist ID. */
  private initializedIdWatchlist?: number;

  get idWatchlist(): number {
    return requireInitialized(this.initializedIdWatchlist, 'WatchlistTable.idWatchlist');
  }

  set idWatchlist(value: number) {
    this.initializedIdWatchlist = value;
  }

  /** Pagination enabled flag. */
  paginator = false;

  /** Intraday update timeout in seconds. */
  intraUpdateTimoutSeconds?: number;

  /** Current watchlist object. */
  readonly watchlist = signal<Watchlist | null | undefined>(undefined);

  /** Constant for security currency name field path. */
  readonly SECURITYCURRENCY_NAME = WatchlistHelper.SECURITYCURRENCY + '.name';

  /** NLS key for the distribution column value of an instrument which pays out interest or dividends. */
  private static readonly DISTRIBUTION_YES = 'DISTRIBUTION_YES';

  /** NLS key for the distribution column value of an instrument which never pays out. */
  private static readonly DISTRIBUTION_NO = 'DISTRIBUTION_NO';

  /** The two translated distribution column values, resolved once in {@link addBaseColumns}. */
  private readonly distributionTexts = signal<{ [key: string]: string }>({});

  /** Context menu items for the table. */
  readonly contextMenuItems = signal<MenuItem[]>([]);

  /** Available time frames for performance views. */
  timeFrames: TimeFrame[] = [];

  /** Currently selected time frame. */

  /** Tenant limits for securities and currencies. */
  readonly tenantLimits = signal<TenantLimit[] | undefined>(undefined);

  /**
   * Keeps the selected instruments of a watchlist beyond the lifetime of this component. The table is recreated on
   * every tab change, the selection of the same watchlist is nevertheless expected to stay.
   */
  private readonly selectionState = inject(WatchlistSelectionStateService);

  /**
   * Single or multiple selection state. It follows the rows by instrument id. Without a selection of its own, for
   * example in a tab opened just now, the rows are selected which the user had selected in this watchlist before.
   */
  readonly singleMultiSelection = linkedSignal<
    SecuritycurrencyPosition<Security | Currencypair>[],
    SecuritycurrencyPosition<Security | Currencypair> | SecuritycurrencyPosition<Security | Currencypair>[] | null
  >({
    source: this.securityPositionList,
    computation: (rows, previous) => {
      const find = (row: SecuritycurrencyPosition<Security | Currencypair> | null | undefined) => {
        const id = row?.securitycurrency.idSecuritycurrency;
        return id == null ? undefined : rows.find((p) => p.securitycurrency.idSecuritycurrency === id);
      };
      const previousSelection = previous?.value;
      if (Array.isArray(previousSelection) ? previousSelection.length > 0 : previousSelection != null) {
        return Array.isArray(previousSelection)
          ? previousSelection.map(find).filter((row) => row != null)
          : (find(previousSelection) ?? null);
      }
      const storedRows = this.storedSelectionRows(rows);
      return this.selectMultiMode === WatchlistTable.MULTIPLE ? storedRows : (storedRows[0] ?? null);
    }
  });

  /** Currently selected security currency position. */
  readonly selectedSecuritycurrencyPosition = signal<
    SecuritycurrencyPosition<Security | Currencypair> | null | undefined
  >(undefined);

  /** Reference to the context menu component. */
  protected readonly contextMenu = viewChild<any>('contextMenu');

  /** Reference to the table component, used to apply and to reset the stored filters. */
  protected readonly configurableTable = viewChild(ConfigurableTableComponent);

  /**
   * Values of the selected row shown in the caption of the table, null when the watchlist type has no such line or it
   * is switched off.
   */
  readonly positionHeaderFields = signal<ColumnConfig[] | null>(null);

  /** Parameters for UDF general dialogs. */
  private initializedUDFGeneralCallParam?: UDFGeneralCallParam;

  get uDFGeneralCallParam(): UDFGeneralCallParam {
    return requireInitialized(this.initializedUDFGeneralCallParam, 'WatchlistTable.uDFGeneralCallParam');
  }

  set uDFGeneralCallParam(value: UDFGeneralCallParam) {
    this.initializedUDFGeneralCallParam = value;
  }

  /** Map of UDF values by security currency ID. */
  protected udfValuesMap = new Map<number, any>();

  /** Subscription to watchlist modification events. */
  private subscriptionWatchlistAdded?: Subscription;

  /** Holds the filters and the sort order beyond the lifetime of this component, resolved in {@link init}. */
  private readonly filterSortState = inject(WatchlistFilterSortStateService);

  /** Subscription to changes made in the filter and sort settings dialog. */
  private subscriptionFilterSortChanged?: Subscription;

  /** True until the selection of the watchlist just opened was scrolled into view, see {@link showRestoredSelection}. */
  private scrollToSelectionPending = true;

  /** True as soon as the stored filters were handed to the table, guards against capturing an empty start state. */
  private storedFiltersApplied = false;

  protected readonly destroyRef = inject(DestroyRef);
  private readonly requests = new Map<string, Subscription>();
  private menuTranslation?: Subscription;

  readonly canExpand = (row: SecuritycurrencyPosition<Security | Currencypair>) => this.canExpandRow(row);
  readonly ownerHighlight = (row: SecuritycurrencyPosition<Security | Currencypair>, field: ColumnConfig) =>
    this.ownerHighlightFn(row, field);
  readonly cellStyle = (row: SecuritycurrencyPosition<Security | Currencypair>, field: ColumnConfig) =>
    this.priceCellStyle(row, field);
  readonly cellClass = (row: SecuritycurrencyPosition<Security | Currencypair>, field: ColumnConfig) =>
    this.priceCellClass(row, field);
  readonly markCell = (row: SecuritycurrencyPosition<Security | Currencypair>, field: ColumnConfig) =>
    this.cellMark(row, field);
  readonly negativeValue = (row: SecuritycurrencyPosition<Security | Currencypair>, field: ColumnConfig) =>
    this.isValueByPathMinus(row, field);

  /** Replaces an outstanding read of the same kind; navigation and refresh cannot publish older results. */
  protected replaceWatchlistRequest(key: string): Subscription {
    this.requests.get(key)?.unsubscribe();
    const request = new Subscription();
    this.requests.set(key, request);
    return request;
  }

  /** Cache for UDF availability by security currency ID. */
  private lazyMapHasUDF: { [idSecuritycurrency: number]: boolean } = {};

  /**
   * Creates an instance of WatchlistTable.
   *
   * @param {WatchListType} watchlistType - Type of watchlist (performance, price feed, etc.)
   * @param {string} storeKey - Local storage key for table settings
   * @param {string} selectMultiMode - Selection mode (single or multiple)
   */
  protected constructor(
    public watchlistType: WatchListType,
    protected storeKey: string,
    public selectMultiMode: 'single' | 'multiple'
  ) {
    super();
    if (selectMultiMode === WatchlistTable.MULTIPLE) {
      this.singleMultiSelection.set([]);
    }
    this.filterRowToggleable = true;
    this.frozenColumnsSelectable = true;
    // The table template reads the logo inside a callback, so when an authenticated DB-SVG finishes loading its
    // ObjectURL we raise the column revision so the OnPush host fills the cell.
    effect(
      () => {
        this.instrumentLogoService.revision();
        untracked(() => this.notifyViewChanged());
      },
      { injector: this.injector }
    );
    this.multiSortMeta.push({ field: 'securitycurrency.name', order: 1 });
    this.rememberSelection();
  }

  /**
   * Looks up the rows which were selected in this watchlist before this component existed, for example on another
   * tab of the same watchlist.
   *
   * @param rows - Rows currently shown
   * @returns The stored rows which are still part of the watchlist, empty while the watchlist is not known yet
   */
  private storedSelectionRows(
    rows: SecuritycurrencyPosition<Security | Currencypair>[]
  ): SecuritycurrencyPosition<Security | Currencypair>[] {
    if (!this.initializedIdWatchlist || rows.length === 0) {
      return [];
    }
    return this.selectionState
      .getSelectedIds(this.initializedIdWatchlist)
      .map((id) => rows.find((row) => row.securitycurrency.idSecuritycurrency === id))
      .filter((row) => row != null);
  }

  /**
   * Hands every change of the selection to the {@link WatchlistSelectionStateService}. Nothing is stored while the rows
   * are loading or not yet there: the selection is then deliberately cleared or still empty, which is not the
   * user's choice and would delete what a previous tab has stored.
   */
  private rememberSelection(): void {
    effect(() => {
      const selection = this.singleMultiSelection();
      const loading = this.loading();
      untracked(() => {
        if (loading || !this.initializedIdWatchlist || this.securityPositionList().length === 0) {
          return;
        }
        const selected = Array.isArray(selection) ? selection : selection ? [selection] : [];
        this.selectionState.setSelectedIds(
          this.initializedIdWatchlist,
          selected.map((row) => row.securitycurrency.idSecuritycurrency).filter((id) => id != null)
        );
      });
    });
  }

  /**
   * Shows or hides the filter row. A watchlist can be long, so the filter row is off by default and the user turns it
   * on through the show menu. Hiding it suspends the filters, all instruments become visible again, because otherwise
   * rows would stay hidden without any visible control to reset them. The filters themselves are kept and are back as
   * soon as the row is shown again; they are only removed through the settings dialog.
   */
  override toggleFilterRow(): void {
    super.toggleFilterRow();
    this.applyStoredFilters();
  }

  /**
   * Hands the stored filters to the table, or removes them from it while the filter row is hidden. Can be called as
   * often as needed; it does nothing until the table exists.
   */
  protected applyStoredFilters(): void {
    const configurableTable = this.configurableTable();
    const table = configurableTable?.table();
    if (!configurableTable || !table || !this.initializedIdWatchlist) {
      return;
    }
    if (this.showFilterRow) {
      const effective = this.filterSortState.getEffectiveFilters(this.idWatchlist, this.fields);
      Object.keys(table.filters)
        .filter((key) => !effective[key])
        .forEach((key) => {
          const meta = table.filters[key];
          if (Array.isArray(meta)) {
            // The filter menu of a column creates its constraint objects only once, therefore they are emptied and not
            // removed. Otherwise the menu of a column whose filter was removed in the dialog would stay unusable.
            meta.forEach((constraint) => (constraint.value = null));
          } else {
            delete table.filters[key];
          }
        });
      Object.keys(effective).forEach((key) => (table.filters[key] = effective[key]));
      table._filter();
      this.storedFiltersApplied = true;
    } else {
      this.storedFiltersApplied = false;
      configurableTable.clearFilters();
    }
  }

  /**
   * Hands the stored sort order to the table. Assigning a new array is required, Optimus only re-sorts when the bound
   * reference changes. Without a stored sort order the instruments are sorted by name, as before.
   */
  protected applyStoredSorts(): void {
    const sorts = this.filterSortState.getEffectiveSorts(this.idWatchlist, this.fields);
    this.multiSortMeta = sorts.length > 0 ? sorts : [{ field: this.SECURITYCURRENCY_NAME, order: 1 }];
    this.notifyViewChanged();
  }

  /**
   * Takes over the filters the user has entered. Nothing is taken over while the filter row is hidden, because the
   * table is deliberately unfiltered then and that state must not be mistaken for the user having cleared everything.
   *
   * @param event - Filter event of the table, its filters property holds the complete filter map
   */
  onFilterChanged(event: any): void {
    if (this.showFilterRow && this.storedFiltersApplied && this.initializedIdWatchlist) {
      this.filterSortState.captureFilters(this.idWatchlist, this.fields, event?.filters);
    }
  }

  /**
   * Sorts the table and remembers by what. The sort order the table falls back to when nothing is stored is not
   * remembered, otherwise every watchlist would end up with a stored sort by name which the user never asked for.
   *
   * @param event - Sort event of the table
   */
  override customSort(event: SortEvent): void {
    super.customSort(event);
    if (this.initializedIdWatchlist && !this.isFallbackSort(event.multiSortMeta)) {
      this.filterSortState.captureSorts(this.idWatchlist, this.fields, event.multiSortMeta);
    }
  }

  /**
   * Checks whether a sort order is only the fallback of a table without a stored sort order.
   *
   * @param sortMeta - Sort order to check
   * @returns True when it is the fallback sort by name and nothing is stored for this table
   */
  private isFallbackSort(sortMeta: SortMeta[] | undefined): boolean {
    return (
      sortMeta?.length === 1 &&
      sortMeta[0].field === this.SECURITYCURRENCY_NAME &&
      sortMeta[0].order === 1 &&
      this.filterSortState.getEffectiveSorts(this.idWatchlist, this.fields).length === 0
    );
  }

  /** Opens the dialog for the scope of filtering and sorting and for removing what is set. */
  protected openFilterSortSettingsDialog(): void {
    const data: WatchlistFilterSortSettingsData = { idWatchlist: this.idWatchlist };
    this.injector.get(DialogService).open(WatchlistFilterSortSettingsDialogComponent, {
      header: this.translateService.instant('FILTER_SORT_SETTINGS'),
      width: '620px',
      modal: true,
      draggable: true,
      closable: true,
      closeOnEscape: true,
      data
    });
  }

  /**
   * Creates security position list from security currency group data and handles currency pair transformations.
   *
   * @param {SecuritycurrencyGroup} data - Security currency group containing separate lists of security and currency positions
   */
  createSecurityPositionList(data: SecuritycurrencyGroup) {
    const securities = data.securityPositionList.map((sp) => ({
      ...sp,
      securitycurrency: Object.assign(new Security(), sp.securitycurrency, {
        formulaPrices: sp.securitycurrency.formulaPrices?.split('.').join(this.gps.getDecimalSymbol())
      })
    }));
    const pairs = data.currencypairPositionList.map((sp) => ({
      ...sp,
      securitycurrency: Object.assign(
        new CurrencypairWatchlist(sp.securitycurrency.fromCurrency, sp.securitycurrency.toCurrency),
        sp.securitycurrency
      )
    }));
    const positions = [...securities, ...pairs];
    this.createTranslatedValueStoreAndFilterField(positions);
    this.prepareFilter(positions);
    // Publish complete rows together, then restore filters once their controls have rendered.
    this.securitycurrencyGroup.set({ ...data, securityPositionList: securities, currencypairPositionList: pairs });
    this.resetMenu(this.getSSP(this.singleMultiSelection()));
    afterNextRender(
      () => {
        this.applyStoredFilters();
        this.showRestoredSelection();
      },
      { injector: this.injector }
    );
  }

  /**
   * Brings the selection which was restored from another tab into the visible area of the table, once per watchlist
   * shown. Later refreshes of the same rows leave the scroll position alone, the user may have scrolled away on
   * purpose. It waits for one more render because applying the filters can change which rows are shown.
   */
  private showRestoredSelection(): void {
    if (!this.scrollToSelectionPending) {
      return;
    }
    this.scrollToSelectionPending = false;
    const selection = this.singleMultiSelection();
    if (Array.isArray(selection) ? selection.length > 0 : selection != null) {
      afterNextRender(() => this.configurableTable()?.scrollSelectedRowIntoView(), { injector: this.injector });
    }
  }

  /**
   * Icon of a link column in the shared watchlist template: the trailing number of the field name selects one of the
   * four link icons, a field name without a number the first.
   *
   * @param field - Column configuration of the link column
   * @returns Name of the svg icon
   */
  getLinkIconName(field: ColumnConfig): string {
    return 'link' + (Number(field.field.match(/\d+$/)?.[0] ?? 0) % 4);
  }

  /**
   * Gets the appropriate icon for a security or currency pair instrument.
   *
   * @param {SecuritycurrencyPosition<Security | Currencypair>} securitycurrencyPosition - Position containing the instrument to get icon for
   * @param {ColumnConfig} field - Column configuration object containing display settings
   * @param {any} valueField - Current field value (not used in this implementation)
   * @returns {string} Icon name/path for the instrument type
   */
  getInstrumentIcon(
    securitycurrencyPosition: SecuritycurrencyPosition<Security | Currencypair>,
    field: ColumnConfig,
    valueField: any
  ): string | null | undefined {
    const currencypair: Currencypair | null =
      securitycurrencyPosition.securitycurrency instanceof CurrencypairWatchlist
        ? securitycurrencyPosition.securitycurrency
        : null;
    return this.productIconService.getIconForInstrument(
      currencypair ? null : <Security>securitycurrencyPosition.securitycurrency,
      currencypair?.isCryptocurrency
    );
  }

  /**
   * Gets the icon marking an instrument which pays out interest or dividends. Called from the cell template instead of
   * being the column value, because the column value is the sortable and filterable text of
   * {@link getDistributionText}.
   *
   * @param {SecuritycurrencyPosition<Security | Currencypair>} securitycurrencyPosition - Position containing the instrument to get icon for
   * @returns {string} Icon name for a distributing security, otherwise null which leaves the cell empty
   */
  /**
   * Highest age the colouring of the timestamp distinguishes, mirroring PriceFreshnessService of the backend. Beyond it
   * an instrument is simply stale and a stronger red would carry no further information.
   */
  private static readonly MAX_STALE_TRADING_SESSIONS = 10;

  /**
   * Highest gap between the trading start date and the oldest stored price the colouring distinguishes. A history that
   * starts more than a year late is simply incomplete at its beginning, a stronger red would carry no further
   * information.
   */
  private static readonly MAX_HISTORY_START_GAP_DAYS = 365;

  /**
   * Returns the small mark shown before the content of a cell. The watchlist types without such marks keep the default.
   *
   * @param position - Row of the table
   * @param field - Column configuration of the cell
   * @returns The mark of the cell, or null for none
   */
  cellMark(position: SecuritycurrencyPosition<Security | Currencypair>, field: ColumnConfig): CellMark | null {
    return null;
  }

  /**
   * Paints the cells whose value would otherwise have to be compared with a second value by eye.
   *
   * The timestamp turns increasingly red with the number of trading sessions of its own exchange that went by without
   * the price being renewed. The backend counts those sessions, so a weekend and a holiday of that exchange never
   * colour a cell - which is exactly why the age must not be recomputed here from calendar dates.
   *
   * The last price turns yellow when it was not traded at all but calculated by filling gaps in the historical prices,
   * which is what keeps a delisted or bankrupt instrument valued.
   *
   * The oldest stored price turns increasingly red the later it starts after the day the instrument began trading,
   * which is the history the data source never delivered. A history reaching further back than that day is no feed
   * problem but a hint at a wrong trading start date, so it gets the same flat yellow and no ramp.
   *
   * The youngest stored price turns increasingly red with the number of sessions whose closing price should already
   * have been loaded. The backend decides that from the last end of day load of the exchange, so the time between a
   * close and the next load never colours a cell.
   *
   * The template is shared by all watchlist types, so every column but these is left alone.
   *
   * @param position - Row of the table
   * @param field - Column configuration of the cell
   * @returns Style object for the cell, or null when the cell needs no colour
   */
  priceCellStyle(
    position: SecuritycurrencyPosition<Security | Currencypair>,
    field: ColumnConfig
  ): { [key: string]: string } | null {
    if (field.field === 'securitycurrency.sTimestamp') {
      return WatchlistTable.redRamp(position.staleTradingSessions ?? 0, WatchlistTable.MAX_STALE_TRADING_SESSIONS);
    }
    if (field.field === 'youngestHistoryDate') {
      return WatchlistTable.redRamp(position.missingEodSessions ?? 0, WatchlistTable.MAX_STALE_TRADING_SESSIONS);
    }
    if (field.field === 'securitycurrency.sLast' && position.lastpriceOrigin === LastpriceOrigin.HISTORY_INTERPOLATED) {
      return { 'background-color': 'rgba(234, 179, 8, 0.30)' };
    }
    if (field.field === 'oldestHistoryDate') {
      const days = WatchlistTable.historyStartGapDays(position);
      if (days === null || days === 0) {
        return null;
      }
      if (days < 0) {
        return { 'background-color': 'rgba(234, 179, 8, 0.30)' };
      }
      return WatchlistTable.redRamp(days, WatchlistTable.MAX_HISTORY_START_GAP_DAYS);
    }
    return null;
  }

  /**
   * CSS classes of a cell, for colours that must follow the scheme and yield to the selection colour of a selected row.
   * The base table needs none; a watchlist type with semantic cell colours overrides it.
   *
   * @param position - Row of the table
   * @param field - Column configuration of the cell
   * @returns Space separated class names, or null when the cell needs none
   */
  priceCellClass(position: SecuritycurrencyPosition<Security | Currencypair>, field: ColumnConfig): string | null {
    return null;
  }

  /**
   * Red background whose strength grows linearly from a light tint at 1 to the strongest tint at the maximum.
   *
   * @param value - Measured deviation, zero or less needs no colour
   * @param max - Deviation from which on the colour no longer grows
   * @returns Style object for the cell, or null when the value needs no colour
   */
  private static redRamp(value: number, max: number): { [key: string]: string } | null {
    if (value <= 0) {
      return null;
    }
    const capped = Math.min(value, max);
    return { 'background-color': CellMarks.redRampBackground((capped - 1) / (max - 1)) };
  }

  /**
   * Days by which the oldest stored price starts after the day the instrument began trading. A negative value means the
   * history reaches further back than that day.
   *
   * @param position - Row of the table
   * @returns The difference in days, or null for a currency pair, which has no trading start date, and for a row whose
   *          two dates are not both known
   */
  private static historyStartGapDays(position: SecuritycurrencyPosition<Security | Currencypair>): number | null {
    if (position.securitycurrency instanceof CurrencypairWatchlist || !position.oldestHistoryDate) {
      return null;
    }
    const activeFromDate = (<Security>position.securitycurrency).activeFromDate;
    return activeFromDate ? moment(position.oldestHistoryDate).diff(moment(activeFromDate), 'days') : null;
  }

  /**
   * Explains the colour of a cell in words, so the meaning is not left to the colour alone.
   *
   * @param position - Row of the table
   * @param field - Column configuration of the cell
   * @param value - Already formatted cell value, used when there is nothing to explain
   * @returns Tooltip text
   */
  priceCellTooltip(
    position: SecuritycurrencyPosition<Security | Currencypair>,
    field: ColumnConfig,
    value: any
  ): string {
    if (field.field === 'oldestHistoryDate') {
      const days = WatchlistTable.historyStartGapDays(position);
      if (days != null && days > 0) {
        return this.translateService.instant('OLDEST_EOD_GAP_TOOLTIP', { days });
      }
      if (days != null && days < 0) {
        return this.translateService.instant('OLDEST_EOD_BEFORE_ACTIVE_TOOLTIP', { days: Math.abs(days) });
      }
      return value;
    }
    if (
      field.field === 'youngestHistoryDate' &&
      position.missingEodSessions != null &&
      position.missingEodSessions > 0
    ) {
      return this.translateService.instant('YOUNGEST_EOD_STALE_TOOLTIP', { sessions: position.missingEodSessions });
    }
    if (
      field.field === 'securitycurrency.sTimestamp' &&
      position.staleTradingSessions != null &&
      position.staleTradingSessions > 0
    ) {
      return this.translateService.instant('PRICE_STALE_TOOLTIP', { sessions: position.staleTradingSessions });
    }
    if (field.field === 'securitycurrency.sLast') {
      if (position.lastpriceOrigin === LastpriceOrigin.HISTORY_INTERPOLATED) {
        return this.translateService.instant('PRICE_FROM_INTERPOLATED_HISTORY_TOOLTIP');
      }
      if (position.lastpriceOrigin === LastpriceOrigin.HISTORY_CLOSE) {
        return this.translateService.instant('PRICE_FROM_HISTORY_TOOLTIP');
      }
    }
    return value;
  }

  getDistributionIcon(securitycurrencyPosition: SecuritycurrencyPosition<Security | Currencypair>): string | null {
    return securitycurrencyPosition.securitycurrency instanceof CurrencypairWatchlist
      ? null
      : this.productIconService.getDistributionIcon(<Security>securitycurrencyPosition.securitycurrency);
  }

  /**
   * Produces the value of the distribution column, the translated answer to whether the instrument pays out interest
   * or dividends. It is deliberately not the distribution frequency: the column exists to tell a distributing
   * instrument from an accumulating one, so its sort order and its dropdown filter offer these two answers and nothing
   * else. The text is deliberately a short yes or no: it is what the dropdown filter of the column lists, and a long
   * option label would widen the column to fit it. What the column means is spelled out by the tooltip of the header
   * and of the icon. A currency pair yields null, it has no distribution at all and thus also contributes no filter
   * entry.
   *
   * The column is bound to the path 'securitycurrency.distribution', which does not exist on the instrument. Like the
   * instrument icon column it takes its value solely from this function, and an own path keeps it apart from the
   * distribution frequency column of the dividend and split feed view, which must keep sorting by frequency.
   *
   * @param {SecuritycurrencyPosition<Security | Currencypair>} securitycurrencyPosition - Position containing the instrument
   * @param {ColumnConfig} field - Column configuration object (not used in this implementation)
   * @param {any} valueField - Raw distribution frequency of the row (not used in this implementation)
   * @returns {string} Translated distribution or no distribution, null for a currency pair
   */
  getDistributionText(
    securitycurrencyPosition: SecuritycurrencyPosition<Security | Currencypair>,
    field: ColumnConfig,
    valueField: any
  ): string | null {
    return securitycurrencyPosition.securitycurrency instanceof CurrencypairWatchlist
      ? null
      : this.distributionTexts()[
          this.getDistributionIcon(securitycurrencyPosition)
            ? WatchlistTable.DISTRIBUTION_YES
            : WatchlistTable.DISTRIBUTION_NO
        ];
  }

  /**
   * Applies stored filters after the table and its filter controls have rendered.
   */
  ngAfterViewInit(): void {
    afterNextRender(() => this.applyStoredFilters(), { injector: this.injector });
  }

  /** Cleans up subscriptions and saves table configuration on component destruction. */
  ngOnDestroy(): void {
    this.writeTableDefinition(this.storeKey);
    this.activePanelService.destroyPanel(this);
    this.subscriptionWatchlistAdded?.unsubscribe();
    this.subscriptionFilterSortChanged?.unsubscribe();
    this.requests.forEach((request) => request.unsubscribe());
    this.menuTranslation?.unsubscribe();
  }

  /**
   * Opens the add existing security dialog.
   *
   * @param event - Click event that triggered the action (event details not used)
   */
  addExistingSecurity(event: MenuItemCommandEvent) {
    this.visibleAddInstrumentDialog.set(true);
  }

  /**
   * Removes a single instrument from the watchlist.
   *
   * @param {Security | Currencypair} securityCurrency - Security or currency pair entity to remove from watchlist
   */
  removeInstrument(securityCurrency: Security | Currencypair) {
    this.watchlistService
      .removeSecuritycurrenciesFromWatchlist(this.idWatchlist, securityCurrency)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((watchlist) => {
        this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'REMOVED_SECURITY_FROM_WATCHLIST', {
          count: 1
        });
        this.dataChangedService.dataHasChanged(new ProcessedActionData(ProcessedAction.DELETED, new Watchlist()));
      });
  }

  /**
   * Removes multiple selected securities and currency pairs from the watchlist with confirmation.
   *
   * @param {SecuritycurrencyPosition<Security | Currencypair>[]} selectedSecurityCurrencies - Array of selected positions to remove
   */
  removeSecuritiesAndCurrencypairs(
    selectedSecurityCurrencies: SecuritycurrencyPosition<Security | Currencypair>[]
  ): void {
    const ids = selectedSecurityCurrencies
      .map((sc) => sc.securitycurrency.idSecuritycurrency)
      .filter((id) => id != null);
    if (ids.length === 0) return;
    const idWatchlist = this.idWatchlist;
    AppHelper.confirmationDialog(
      this.translateService,
      this.confirmationService,
      'REMOVE_INSTRUMENT_FROM_WATCHLIST_CONFIRM',
      () => {
        this.watchlistService
          .removeMultipleFromWatchlist(idWatchlist, ids)
          .pipe(takeUntilDestroyed(this.destroyRef))
          .subscribe((count) => {
            this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'REMOVED_SECURITY_FROM_WATCHLIST', {
              count
            });
            this.dataChangedService.dataHasChanged(new ProcessedActionData(ProcessedAction.DELETED, new Watchlist()));
          });
      }
    );
  }

  /**
   * Removes and deletes a security or currency from both watchlist and system with confirmation.
   *
   * @param {Securitycurrency} securityCurrency - Security or currency entity to remove and permanently delete
   * @param {string} domainKey - Translation key for the entity type used in confirmation messages
   */
  removeAndDeleteSecuritycurrency(securityCurrency: Securitycurrency, domainKey: string) {
    AppHelper.confirmationDialog(
      this.translateService,
      this.confirmationService,
      'MSG_CONFIRM_DELETE_RECORD|' + domainKey,
      () => {
        this.watchlistService
          .removeSecuritycurrencyFromWatchlistAndDelete(this.idWatchlist, securityCurrency)
          .pipe(takeUntilDestroyed(this.destroyRef))
          .subscribe((response) => {
            this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'MSG_DELETE_RECORD', {
              i18nRecord: domainKey
            });
            // The event below already reloads the rows through watchlistHasModifiedFromOutside().
            this.dataChangedService.dataHasChanged(new ProcessedActionData(ProcessedAction.DELETED, new Watchlist()));
          });
      }
    );
  }

  /**
   * Determines whether to edit a regular security or derived security based on link presence.
   *
   * @param {Security} security - Security entity to check for derived security properties
   */
  modifySecurityOrSecurityDerived(security: Security): void {
    if (security.idLinkSecuritycurrency) {
      this.modifyOrCreateAndAddSecurityDerived(security);
    } else {
      this.modifyOrCreateAndAddSecurity(security);
    }
  }

  /**
   * Opens the security edit dialog for creating or modifying a security.
   *
   * @param {Security} security - Security entity to edit, or null to create a new security
   */
  modifyOrCreateAndAddSecurity(security: Security | null): void {
    this.securityCurrencypairCallParam = security;
    this.visibleEditSecurityDialog.set(true);
  }

  /**
   * Opens the derived security edit dialog for creating or modifying a derived security.
   *
   * @param {Security} security - Derived security entity to edit, or null to create a new derived security
   */
  modifyOrCreateAndAddSecurityDerived(security: Security | null): void {
    this.securityCallParam = security;
    this.visibleEditSecurityDerivedDialog.set(true);
  }

  /**
   * Opens the appropriate UDF edit dialog based on security currency type.
   *
   * @param {Securitycurrency} securityCurrency - Security or currency entity to edit user-defined field data for
   */
  modifyOrCreateUDFData(securityCurrency: Securitycurrency): void {
    const id = securityCurrency.idSecuritycurrency;
    if (id == null) return;
    const udfValues = this.udfValuesMap.get(id);
    if (securityCurrency instanceof CurrencypairWatchlist) {
      this.uDFGeneralCallParam = new UDFGeneralCallParam(
        AppSettings.CURRENCYPAIR,
        securityCurrency,
        udfValues,
        'UDF_CURRENCYPAIR'
      );
      this.visibleUDFGeneralDialog.set(true);
    } else {
      this.uDFGeneralCallParam = new UDFGeneralCallParam(
        AppSettings.SECURITY,
        securityCurrency,
        udfValues,
        'UDF_SECURITY'
      );
      this.visibleUDFSecurityDialog.set(true);
    }
  }

  /**
   * Opens the currency pair edit dialog for creating or modifying a currency pair.
   *
   * @param {Securitycurrency} securityCurrency - Currency pair entity to edit, or null to create a new currency pair
   */
  modifyOrCreateAndAddCurrencypair(securityCurrency: Securitycurrency | null): void {
    this.securityCurrencypairCallParam = securityCurrency;
    this.visibleEditCurrencypairDialog.set(true);
  }

  /**
   * Prepares and opens the transaction dialog for the specified transaction type and security.
   *
   * @param {TransactionType} transactionType - Type of transaction to create (ACCUMULATE, REDUCE, DIVIDEND, etc.)
   * @param {Security} security - Security entity for which to create the transaction
   */
  handleTransaction(transactionType: TransactionType, security: Security) {
    this.transactionCallParam = Object.assign(new TransactionCallParam(), {
      transactionType,
      idSecuritycurrency: security.idSecuritycurrency,
      security: transactionType !== TransactionType.ACCUMULATE ? security : null
    });
    this.transactionCallParam.idWatchList = this.idWatchlist;
    const activeToDate = security.activeToDate == null ? null : new Date(security.activeToDate);
    this.transactionCallParam.defaultTransactionTime =
      activeToDate && activeToDate.getTime() < new Date().getTime() ? activeToDate : new Date();
    this.visibleSecurityTransactionDialog.set(true);
  }

  /**
   * Handles transaction dialog close event and updates prices if changes were made.
   *
   * @param {ProcessedActionData} processedActionData - Result data containing action type and any created/modified data
   */
  handleCloseTransactionDialog(processedActionData: ProcessedActionData): void {
    this.visibleSecurityTransactionDialog.set(false);
    if (processedActionData.action !== ProcessedAction.NO_CHANGE) {
      this.updateAllPrice();
    }
  }

  /**
   * Handles the closing of the add price problem instrument dialog.
   * Hides the dialog and triggers a complete price data update to reflect any changes.
   *
   * @param processedActionData - Data about the action performed in the dialog
   */
  handleCloseAddPriceProblemInstrument(processedActionData: ProcessedActionData): void {}

  /**
   * Handles add instrument dialog close event.
   *
   * @param {ProcessedActionData} processedActionData - Result data from the add instrument dialog operation
   */
  handleCloseAddInstrumentDialog(processedActionData: ProcessedActionData): void {
    this.visibleAddInstrumentDialog.set(false);
  }

  /**
   * Handles security/currency edit dialog close event and manages post-edit actions.
   *
   * @param {ProcessedActionData} processedActionData - Result data containing action type and any modified entity data
   */
  handleCloseEditSecuritycurrencyDialog(processedActionData: ProcessedActionData): void {
    this.visibleEditSecurityDialog.set(false);
    this.visibleEditCurrencypairDialog.set(false);
    this.visibleEditSecurityDerivedDialog.set(false);
    this.visibleUDFSecurityDialog.set(false);
    this.visibleUDFGeneralDialog.set(false);
    if (processedActionData.action !== ProcessedAction.NO_CHANGE) {
      if (processedActionData.action === ProcessedAction.CREATED) {
        this.watchlistService
          .addSecurityToWatchlist(this.idWatchlist, processedActionData.data)
          .pipe(takeUntilDestroyed(this.destroyRef))
          .subscribe((watchlist) => {
            this.updateAllPrice();
          });
      } else {
        this.updateAllPrice();
      }
    }
  }

  /** Returns whether this component is currently the active panel. */
  isActivated(): boolean {
    return this.activePanelService.isActivated(this);
  }

  /** Called when component is deactivated (empty implementation for subclasses to override). */
  callMeDeactivate(): void {}

  /** Hides the context menu if it exists. */
  hideContextMenu(): void {
    const contextMenu = this.contextMenu();
    contextMenu && contextMenu.hide();
  }

  /** Returns the help context ID for this component. */
  public getHelpContextId(): string {
    return HelpIds.HELP_WATCHLIST;
  }

  /**
   * Handles component click events and manages context menu visibility and selection.
   *
   * @param event - Mouse click event with potential consumed flag
   */
  onRightClick(event: unknown): void {
    //  this.isActivated() ? this.contextMenu.show() : this.hideContextMenu();
  }

  /**
   * Handles component click events and manages context menu visibility and selection.
   *
   * @param event - Mouse click event with potential consumed flag
   */
  onComponentClick(event: PanelClickEvent): void {
    if (!event[this.consumedGT]) {
      const contextMenu = this.contextMenu();
      contextMenu && contextMenu.hide();
      this.resetMenu(this.getSSP(this.singleMultiSelection()));
    }
  }

  /**
   * Determines if a security position represents a margin product (CFD or FOREX).
   *
   * @param {SecuritycurrencyPosition<Security | Currencypair>} securitycurrencyPosition - Position to check for margin product type
   * @returns {boolean} True if the position represents a CFD or FOREX instrument
   */
  isMarginProduct(securitycurrencyPosition: SecuritycurrencyPosition<Security | Currencypair>): boolean {
    return BusinessHelper.isMarginProduct(<Security>securitycurrencyPosition.securitycurrency);
  }

  /**
   * Initiates drag operation with watchlist security data transfer. Both move and copy are allowed, so the browser
   * shows the copy cursor while the platform's copy modifier is held (Ctrl, on macOS Option).
   *
   * @param {DragEvent} event - Drag start event containing data transfer object
   * @param {SecuritycurrencyPosition<Security | Currencypair>} data - Position data being dragged for drop operations
   */
  dragStart(event: DragEvent, data: SecuritycurrencyPosition<Security | Currencypair>) {
    const idWatchlist = this.watchlist()?.idWatchlist;
    const idSecuritycurrency = data.securitycurrency.idSecuritycurrency;
    const transfer = event.dataTransfer;
    if (idWatchlist == null || idSecuritycurrency == null || !transfer) return;
    this.changeDetectionStrategy.detach();
    const dragPayload = JSON.stringify(new WatchlistSecurityExists(idWatchlist, idSecuritycurrency));
    transfer.effectAllowed = 'copyMove';
    transfer.setData('text/plain', dragPayload);
  }

  /**
   * Completes drag operation and reattaches change detection.
   *
   * @param {DragEvent} event - Drag end event
   * @param {any} item - Item that was being dragged (not used in current implementation)
   */
  public dragEnd(event: DragEvent, item: any) {
    this.changeDetectionStrategy.reattach();
  }

  /**
   * Determines if a row can be expanded based on watchlist type and row data.
   * Used by configurable-table component to control expansion toggle visibility.
   *
   * @param {SecuritycurrencyPosition<Security | Currencypair>} row - Security position to check for expansion eligibility
   * @returns {boolean} True if the row can be expanded
   */
  canExpandRow(row: SecuritycurrencyPosition<Security | Currencypair>): boolean {
    return (
      row.watchlistSecurityHasEver ||
      this.watchlistType === WatchListType.PRICE_FEED ||
      this.watchlistType === WatchListType.UDF
    );
  }

  /**
   * Determines if owner field should be highlighted (bold font weight).
   * Used as callback for configurable-table component's owner template rendering.
   *
   * @param {SecuritycurrencyPosition<Security | Currencypair>} row - Row data containing security/currency information
   * @param {ColumnConfig} field - Column configuration for the owner field
   * @returns {boolean} True if owner should be highlighted with bold font
   */
  ownerHighlightFn(row: SecuritycurrencyPosition<Security | Currencypair>, field: ColumnConfig): boolean {
    return this.isNotSingleModeAndOwner(row.securitycurrency, field);
  }

  /**
   * Adds the base columns common to all watchlist table types. Besides the identification of the instrument this also
   * includes its asset class classification, which is relevant in every watchlist type and not only in the performance
   * view. Because the columns exist in all of them, a filter or sort on one of them can also be shared over the
   * watchlist types.
   *
   * The same reasoning applies to the distribution column: whether an instrument pays out interest or dividends at all
   * is of interest in every watchlist type, not only in the dividend and split feed view. It answers that question
   * only, the frequency itself is not part of it, so its value is the translated yes or no of
   * {@link getDistributionText} on which sorting and the two entry dropdown filter operate, while the cell itself
   * shows nothing but the icon of {@link getDistributionIcon}. The exact frequency stays available in the dividend and
   * split feed view, which keeps its own distribution frequency column.
   */
  protected addBaseColumns(): void {
    this.addColumn(DataType.String, this.SECURITYCURRENCY_NAME, 'NAME', true, false, {
      width: 200,
      templateName: BaseSettings.OWNER_TEMPLATE,
      filterType: FilterType.likeDataType
    });
    this.addColumn(DataType.String, 'securitycurrency', AppSettings.INSTRUMENT_HEADER, true, false, {
      fieldValueFN: this.getInstrumentIcon.bind(this),
      templateName: 'icon',
      width: 20
    });
    this.translateService
      .get([WatchlistTable.DISTRIBUTION_YES, WatchlistTable.DISTRIBUTION_NO])
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((texts) => this.distributionTexts.set(texts));
    this.addColumn(
      DataType.String,
      WatchlistHelper.SECURITYCURRENCY + '.distribution',
      AppSettings.DISTRIBUTION_HEADER,
      true,
      true,
      {
        fieldValueFN: this.getDistributionText.bind(this),
        filterType: FilterType.withOptions,
        templateName: 'svgIcon',
        width: 40
      }
    );
    this.addColumnFeqH(DataType.String, WatchlistHelper.SECURITYCURRENCY + '.isin', true, true, {
      width: 90,
      filterType: FilterType.likeDataType
    });
    this.addColumnFeqH(DataType.String, WatchlistHelper.SECURITYCURRENCY + '.tickerSymbol', true, true, {
      filterType: FilterType.likeDataType,
      width: 60
    });
    // Follows the ticker in every watchlist type and can be hidden in the column dialog. Resolved server-side on
    // Security.resolvedLogo; currency pairs have no logo.
    this.addColumn(DataType.String, 'companyLogo', 'LOGO', true, true, {
      width: 56,
      templateName: 'svgIcon',
      fieldValueFN: (position: SecuritycurrencyPosition<Security | Currencypair>) => {
        const securitycurrency = position.securitycurrency;
        return 'resolvedLogo' in securitycurrency
          ? this.instrumentLogoService.getLogoUrl(securitycurrency.resolvedLogo)
          : null;
      }
    });
    this.addColumnFeqH(DataType.String, WatchlistHelper.SECURITYCURRENCY + '.currency', true, true, {
      filterType: FilterType.withOptions,
      width: 40
    });
    this.addColumn(
      DataType.String,
      WatchlistHelper.SECURITYCURRENCY + '.assetClass.categoryType',
      AppHelper.toUpperCaseWithUnderscore(AppSettings.ASSETCLASS),
      true,
      true,
      { translateValues: TranslateValue.NORMAL, width: 60, filterType: FilterType.withOptions }
    );
    this.addColumn(
      DataType.String,
      WatchlistHelper.SECURITYCURRENCY + '.assetClass.specialInvestmentInstrument',
      'FINANCIAL_INSTRUMENT',
      true,
      true,
      { translateValues: TranslateValue.NORMAL, width: 60, filterType: FilterType.withOptions }
    );
    this.addColumn(
      DataType.String,
      WatchlistHelper.SECURITYCURRENCY + '.assetClass.subCategoryNLS.map.' + this.gps.getUserLang(),
      'SUB_ASSETCLASS',
      true,
      true,
      { width: 80, filterType: FilterType.withOptions }
    );
  }

  /**
   * Loading the specific basic data of the watchlist; price data, for example, does not have to be loaded.
   */
  protected abstract getWatchlistWithoutUpdate(): void;

  /**
   * This method is used if the data needs to be reloaded. For example, if the watchlist has been changed by the user
   * or if additional price data is loaded.
   */
  protected abstract updateAllPrice(): void;

  /**
   * Sets up subscription to external watchlist modification events.
   *
   * An instrument removed or moved away only changes the rows, therefore the cheaper updateAllPrice() is used instead
   * of the full getWatchlistWithoutUpdate(). This matters for the drag-and-drop of instruments between watchlists,
   * where every saved request counts against the per-user REST rate limit. The consequence is that the instrument
   * count of the watchlist limit stays one stale until the view is opened again; the limit itself is enforced by the
   * backend anyway.
   */
  protected watchlistHasModifiedFromOutside(): void {
    this.subscriptionWatchlistAdded = this.dataChangedService.dateChanged$
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((processedActionData) => {
        if (processedActionData.data instanceof Watchlist && processedActionData.action === ProcessedAction.UPDATED) {
          this.getWatchlistWithoutUpdate();
          this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'ADDED_SECURITY_TO_WATCHLIST');
        } else if (
          processedActionData.data instanceof Watchlist &&
          processedActionData.action === ProcessedAction.DELETED
        ) {
          this.updateAllPrice();
        }
      });
  }

  /** Initializes the current route before subclasses load data, and tracks later watchlist changes. */
  protected init(): void {
    this.subscriptionFilterSortChanged = this.filterSortState.changed$
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => {
        this.applyStoredSorts();
        this.applyStoredFilters();
      });
    this.activePanelService.registerPanel(this);
    this.loading.set(true);
    this.showWatchlist(this.id());
    effect(
      () => {
        const id = this.id();
        untracked(() => {
          if (id !== this.idWatchlist) this.showWatchlist(id);
        });
      },
      { injector: this.injector }
    );
  }

  private showWatchlist(id: number): void {
    const previousId = this.initializedIdWatchlist;
    if (this.watchlist()) {
      // not first time
      this.writeTableDefinition(this.storeKey);
    } else {
      //  first time
      this.gpsGT
        .getIntraUpdateTimeout()
        .pipe(takeUntilDestroyed(this.destroyRef))
        .subscribe((updateTimeout: number) => (this.intraUpdateTimoutSeconds = updateTimeout));
      this.readTableDefinition(this.storeKey);
    }
    this.idWatchlist = id;
    this.applyStoredSorts();
    const treeNavState = this.injector.get(TreeNavigationStateService);
    const route = this.activatedRoute.snapshot.routeConfig?.path?.split('/')[0] ?? '';
    this.watchlist.set(treeNavState.getEntity<Watchlist>(route, this.idWatchlist));
    if (previousId && previousId !== this.idWatchlist) {
      this.requests.forEach((request) => request.unsubscribe());
      if (this.selectMultiMode === WatchlistTable.MULTIPLE) this.singleMultiSelection.set([]);
      else this.singleMultiSelection.set(null);
      this.selectedSecuritycurrencyPosition.set(null);
      this.scrollToSelectionPending = true;
      this.loading.set(true);
      this.getWatchlistWithoutUpdate();
    }
    this.resetMenu(this.selectedSecuritycurrencyPosition());
  }

  /**
   * Creates the show menu items for the selected security currency position.
   *
   * @param {SecuritycurrencyPosition<Security | Currencypair>} securitycurrencyPosition - Currently selected position or null
   * @returns {MenuItem[]} Array of show menu items with translations applied
   */
  protected getShowMenu(
    securitycurrencyPosition: SecuritycurrencyPosition<Security | Currencypair> | null | undefined
  ): MenuItem[] {
    const menuItems = [
      ...this.getShowContextMenuItems(securitycurrencyPosition),
      { separator: true },
      ...(this.getMenuShowOptions() ?? []),
      {
        label: 'FILTER_SORT_SETTINGS' + BaseSettings.DIALOG_MENU_SUFFIX,
        icon: 'pi pi-sliders-h gt-icon',
        command: () => this.openFilterSortSettingsDialog()
      }
    ];
    return menuItems;
  }

  /**
   * Creates context menu items for display operations like charts and external links.
   *
   * @param {SecuritycurrencyPosition<Security | Currencypair>} securitycurrencyPosition - Selected position for context operations
   * @returns {MenuItem[]} Array of show context menu items
   */
  protected getShowContextMenuItems(
    securitycurrencyPosition: SecuritycurrencyPosition<Security | Currencypair> | null | undefined
  ): MenuItem[] {
    let menuItems: MenuItem[] = [];

    if (securitycurrencyPosition && securitycurrencyPosition.securitycurrency.idSecuritycurrency != null) {
      const isCurrencypair = securitycurrencyPosition.securitycurrency instanceof CurrencypairWatchlist;
      const optionalParameters: OptionalParameters = {
        noMarketValue:
          !isCurrencypair && (<Security>securitycurrencyPosition.securitycurrency).stockexchange?.noMarketValue,
        hadPosition: securitycurrencyPosition.hadPosition,
        // The edit menu offers it after editing the instrument.
        noSectorPanel: true
      };
      menuItems = this.timeSeriesQuotesService.getMenuItems(
        securitycurrencyPosition.securitycurrency.idSecuritycurrency,
        isCurrencypair ? null : ((<Security>securitycurrencyPosition.securitycurrency).currency ?? null),
        true,
        optionalParameters
      );

      menuItems.push(...BusinessHelper.getUrlLinkMenus(securitycurrencyPosition.securitycurrency));
      menuItems.push({
        label: '_INTRADAY_URL',
        command: (e) =>
          this.getDownloadLinkHistoricalIntra(
            securitycurrencyPosition.intradayUrl,
            'intra',
            securitycurrencyPosition,
            true
          ),
        disabled: !securitycurrencyPosition.intradayUrl
      });
      menuItems.push({
        label: '_HISTORICAL_URL',
        command: (e) =>
          this.getDownloadLinkHistoricalIntra(
            securitycurrencyPosition.historicalUrl,
            'historical',
            securitycurrencyPosition,
            false
          ),
        disabled: !securitycurrencyPosition.historicalUrl
      });
      if (!isCurrencypair) {
        // An alert node references a security; the backend refuses currency pairs.
        menuItems.push(...this.alarmSetupService.getMenuItem(securitycurrencyPosition.securitycurrency));
      }
      menuItems.push({ separator: true });
      menuItems.push({
        label: '_MAIL_TO_CREATOR' + BaseSettings.DIALOG_MENU_SUFFIX,
        command: (e) => this.mailToCreator(securitycurrencyPosition.securitycurrency)
      });
      menuItems.push({
        label: '_MAIL_TO_ADMIN' + BaseSettings.DIALOG_MENU_SUFFIX,
        command: (e) => this.mailToAdmin(securitycurrencyPosition.securitycurrency)
      });
    }
    return menuItems;
  }

  /**
   * Gets download link for historical or intraday data.
   *
   * @param {string} url - Data provider URL or 'lazy' for dynamic URL generation
   * @param {string} targetPage - Target page name for opening external links
   * @param {SecuritycurrencyPosition<Security | Currencypair>} securitycurrencyPosition - Position containing the security/currency
   * @param {boolean} isIntra - True for intraday data, false for historical data
   */
  private getDownloadLinkHistoricalIntra(
    url: string | null,
    targetPage: string,
    securitycurrencyPosition: SecuritycurrencyPosition<Security | Currencypair>,
    isIntra: boolean
  ): void {
    if (!url) return;
    WatchlistHelper.getDownloadLinkHistoricalIntra(
      url,
      targetPage,
      securitycurrencyPosition.securitycurrency,
      isIntra,
      this.watchlistService
    );
  }

  /**
   * Creates context menu items for edit operations like add, remove, and transaction handling.
   *
   * @param {SecuritycurrencyPosition<Security | Currencypair>} securitycurrencyPosition - Selected position for edit operations
   * @returns {MenuItem[]} Array of edit menu items with command handlers
   */
  protected getEditMenuItems(
    securitycurrencyPosition: SecuritycurrencyPosition<Security | Currencypair> | null | undefined
  ): MenuItem[] {
    const menuItems: MenuItem[] = [];

    menuItems.push({
      label: 'ADD_EXISTING_SECURITY' + BaseSettings.DIALOG_MENU_SUFFIX,
      command: (e) => this.addExistingSecurity(e),
      disabled: this.reachedWatchlistLimits()
    });

    const selection = this.singleMultiSelection();
    if (Array.isArray(selection) && selection.length > 1) {
      menuItems.push({ separator: true });
      menuItems.push({
        label: 'REMOVE_SELECTED_INSTRUMENTS',
        command: (e) => this.removeSecuritiesAndCurrencypairs(selection)
      });
    }
    if (securitycurrencyPosition) {
      menuItems.push({
        label: 'REMOVE_INSTRUMENT',
        command: (e) => this.removeInstrument(securitycurrencyPosition.securitycurrency)
      });
      menuItems.push({
        label: '_UPDATE_INTRADAY',
        command: (e) => this.handleUpdateAllPrice(),
        disabled: !this.securitycurrencyGroup() || !this.intraUpdateTimoutSeconds
      });
    }
    menuItems.push({ separator: true });
    menuItems.push({
      label: 'CREATE_AND_ADD_SECURITY' + BaseSettings.DIALOG_MENU_SUFFIX,
      command: (e) => this.modifyOrCreateAndAddSecurity(null),
      disabled: this.reachedWatchlistLimits()
    });
    menuItems.push({
      label: 'CREATE_AND_ADD_SECURITY_DERIVED' + BaseSettings.DIALOG_MENU_SUFFIX,
      command: (e) => this.modifyOrCreateAndAddSecurityDerived(null),
      disabled: this.reachedWatchlistLimits()
    });
    menuItems.push({
      label: 'EDIT_SECURITY_UDF' + BaseSettings.DIALOG_MENU_SUFFIX,
      command: (e) => {
        if (securitycurrencyPosition) this.modifyOrCreateUDFData(securitycurrencyPosition.securitycurrency);
      },
      disabled: !securitycurrencyPosition || !this.enableMenuItemUDF(securitycurrencyPosition.securitycurrency)
    });
    if (securitycurrencyPosition && !(securitycurrencyPosition.securitycurrency instanceof CurrencypairWatchlist)) {
      menuItems.push({
        label: 'REMOVE_DELETE_INSTRUMENT',
        command: (e) =>
          this.removeAndDeleteSecuritycurrency(
            <Security>securitycurrencyPosition.securitycurrency,
            AppSettings.SECURITY.toUpperCase()
          ),
        disabled:
          securitycurrencyPosition.isUsedElsewhere ||
          (!AuditHelper.hasHigherPrivileges(this.gps) &&
            !!(<Security>securitycurrencyPosition.securitycurrency).idTenantPrivate &&
            (<Security>securitycurrencyPosition.securitycurrency).idTenantPrivate !== this.gps.getIdTenant())
      });

      menuItems.push({
        label: 'EDIT_RECORD|INSTRUMENT' + BaseSettings.DIALOG_MENU_SUFFIX,
        command: (e) => this.modifySecurityOrSecurityDerived(<Security>securitycurrencyPosition.securitycurrency)
      });
      const idSecuritycurrency = securitycurrencyPosition.securitycurrency.idSecuritycurrency;
      if (idSecuritycurrency != null) {
        menuItems.push(...this.timeSeriesQuotesService.getSectorPanelMenuItems(idSecuritycurrency));
      }

      if (
        (<Security>securitycurrencyPosition.securitycurrency).assetClass?.specialInvestmentInstrument !==
        SpecialInvestmentInstruments[SpecialInvestmentInstruments.NON_INVESTABLE_INDICES]
      ) {
        menuItems.push({ separator: true });

        menuItems.push({
          label: 'ACCUMULATE' + BaseSettings.DIALOG_MENU_SUFFIX,
          command: (e) =>
            this.handleTransaction(TransactionType.ACCUMULATE, <Security>securitycurrencyPosition.securitycurrency)
        });

        menuItems.push({
          label: 'REDUCE' + BaseSettings.DIALOG_MENU_SUFFIX,
          command: (e) =>
            securitycurrencyPosition
              ? this.handleTransaction(TransactionType.REDUCE, <Security>securitycurrencyPosition.securitycurrency)
              : null,
          disabled:
            (securitycurrencyPosition.units === null || securitycurrencyPosition.units === 0) &&
            !this.isMarginProduct(securitycurrencyPosition)
        });

        if (!this.isMarginProduct(securitycurrencyPosition)) {
          menuItems.push({
            label: AppSettings.DIVIDEND.toUpperCase() + BaseSettings.DIALOG_MENU_SUFFIX,
            command: (e) =>
              this.handleTransaction(TransactionType.DIVIDEND, <Security>securitycurrencyPosition.securitycurrency)
          });
        }
      }
    }

    menuItems.push({ separator: true });
    menuItems.push({
      label: 'CREATE_AND_ADD_CURRENCYPAIR' + BaseSettings.DIALOG_MENU_SUFFIX,
      command: (e) => this.modifyOrCreateAndAddCurrencypair(null),
      disabled: this.reachedWatchlistLimits()
    });
    if (securitycurrencyPosition) {
      if (securitycurrencyPosition.securitycurrency instanceof CurrencypairWatchlist) {
        menuItems.push({
          label: 'EDIT_RECORD|CURRENCYPAIR' + BaseSettings.DIALOG_MENU_SUFFIX,
          command: (e) => this.modifyOrCreateAndAddCurrencypair(securitycurrencyPosition.securitycurrency)
        });
        menuItems.push({
          label: 'REMOVE_DELETE_CURRENCYPAIR',
          command: (e) =>
            this.removeAndDeleteSecuritycurrency(
              <Security>securitycurrencyPosition.securitycurrency,
              AppSettings.CURRENCYPAIR.toUpperCase()
            ),
          disabled: securitycurrencyPosition.isUsedElsewhere
        });
      }
    }
    return menuItems;
  }

  /**
   * Determines if UDF menu item should be enabled based on available UDF fields for the security type.
   *
   * @param {Securitycurrency} securitycurreny - Security or currency entity to check for UDF field availability
   * @returns {boolean} True if UDF fields are defined and available for this entity type
   */
  private enableMenuItemUDF(securitycurreny: Securitycurrency): boolean {
    const key = securitycurreny instanceof CurrencypairWatchlist ? -1 : securitycurreny.idSecuritycurrency;
    if (key == null) return false;
    let hasUDF = this.lazyMapHasUDF[key];
    if (this.lazyMapHasUDF[key] === undefined) {
      const fd =
        securitycurreny instanceof CurrencypairWatchlist
          ? UDFMetadataHelper.getFieldDescriptorByEntity(AppSettings.CURRENCYPAIR)
          : SecurityUDFHelper.getFieldDescriptorInputAndShowExtendedSecurity(
              (<Security>securitycurreny).assetClass,
              true
            );
      hasUDF = this.lazyMapHasUDF[key] = fd.length > 0;
    }
    return hasUDF;
  }

  /**
   * Gets single security position from single or multi-selection.
   *
   * @param {SecuritycurrencyPosition<Security | Currencypair> | SecuritycurrencyPosition<Security | Currencypair>[]} singleMultiSelection - Current selection state (single item or array)
   * @returns {SecuritycurrencyPosition<Security | Currencypair>} Single position or null if multiple items selected
   */
  private getSSP(
    singleMultiSelection:
      | SecuritycurrencyPosition<Security | Currencypair>
      | SecuritycurrencyPosition<Security | Currencypair>[]
      | null
      | undefined
  ): SecuritycurrencyPosition<Security | Currencypair> | null {
    if (Array.isArray(singleMultiSelection)) {
      return singleMultiSelection.length === 1 ? singleMultiSelection[0] : null;
    } else {
      return singleMultiSelection ?? null;
    }
  }

  /**
   * Opens mail dialog to send message to security/currency creator.
   *
   * @param {Securitycurrency} securitycurrency - Security or currency entity whose creator will receive the message
   */
  private mailToCreator(securitycurrency: Securitycurrency): void {
    const creator = securitycurrency.createdBy;
    if (creator == null) return;
    const subject =
      securitycurrency instanceof CurrencypairWatchlist
        ? (<CurrencypairWatchlist>securitycurrency).name
        : (<Security>securitycurrency).name;
    DynamicDialogs.getOpenedMailSendComponent(
      this.translateService,
      this.dialogService,
      new MailSendParam(
        creator,
        null,
        subject,
        undefined,
        AppSettings.SECURITYCURRENCY,
        securitycurrency.idSecuritycurrency
      )
    )
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe();
  }

  /**
   * Opens mail dialog to send message to admin about a security/currency.
   *
   * @param {Securitycurrency} securitycurrency - Security or currency entity referenced in the message
   */
  private mailToAdmin(securitycurrency: Securitycurrency): void {
    const subject =
      securitycurrency instanceof CurrencypairWatchlist
        ? (<CurrencypairWatchlist>securitycurrency).name
        : (<Security>securitycurrency).name;
    DynamicDialogs.getOpenedMailSendComponent(
      this.translateService,
      this.dialogService,
      new MailSendParam(0, null, subject, BaseSettings.ROLE_ADMIN)
    )
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe();
  }

  /** Handles price update with timeout check to prevent excessive API calls. */
  private handleUpdateAllPrice() {
    const group = this.securitycurrencyGroup();
    const timeout = this.intraUpdateTimoutSeconds;
    if (!group || timeout == null) return;
    const lastTs = new Date(group.lastTimestamp).getTime();
    if (Date.now() < lastTs + timeout * 1000) {
      const minutes = this.millisToMinutesAndSeconds(lastTs + timeout * 1000 - Date.now());
      this.messageToastService.showMessageI18n(InfoLevelType.WARNING, 'UPDATE_TIMEOUT', { time: minutes });
    } else {
      this.updateAllPrice();
    }
  }

  /**
   * Converts milliseconds to MM:SS format for display.
   *
   * @param {number} millis - Milliseconds value to convert to readable time format
   * @returns {string} Formatted time string in MM:SS format
   */
  private millisToMinutesAndSeconds(millis: number): string {
    const minutes: number = Math.floor(millis / 60000);
    const seconds: number = +((millis % 60000) / 1000).toFixed(0);
    return minutes + ':' + (seconds < 10 ? '0' : '') + seconds;
  }

  /**
   * Checks if any tenant limits have been reached for the watchlist.
   *
   * @returns {boolean} True if any security or currency limits have been reached
   */
  private reachedWatchlistLimits(): boolean {
    const limits = this.tenantLimits();
    if (limits) {
      for (const tenantLimit of limits) {
        if (tenantLimit.actual >= tenantLimit.limit) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * Updates selected position and refreshes context menus.
   *
   * @param {SecuritycurrencyPosition<Security | Currencypair>} selectedSecuritycurrencyPosition - The security position to select
   */
  protected resetMenu(
    selectedSecuritycurrencyPosition: SecuritycurrencyPosition<Security | Currencypair> | null | undefined
  ) {
    this.selectedSecuritycurrencyPosition.set(selectedSecuritycurrencyPosition);
    this.menuTranslation?.unsubscribe();
    const editMenu = this.getEditMenuItems(selectedSecuritycurrencyPosition);
    this.menuTranslation = forkJoin({
      context: TranslateHelper.translateMenuItems$(
        [...editMenu, ...this.getShowContextMenuItems(selectedSecuritycurrencyPosition)],
        this.translateService
      ),
      show: TranslateHelper.translateMenuItems$(
        this.getShowMenu(selectedSecuritycurrencyPosition),
        this.translateService
      ),
      edit: TranslateHelper.translateMenuItems$(editMenu, this.translateService)
    })
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(({ context, show, edit }) => {
        this.contextMenuItems.set(context);
        this.activePanelService.activatePanel(this, { showMenu: show, editMenu: edit });
      });
  }
}

/**
 * Data class representing a time frame for performance analysis and filtering.
 * Used in performance watchlists to filter data by specific time periods and calculate
 * period-based performance metrics and changes.
 *
 * @param {string} name - Display name of the time frame (e.g., 'THIS_WEEK', 'DAYS_30', 'YEAR_1')
 * @param {number} days - Number of days from current date to calculate performance metrics
 */
export class TimeFrame {
  constructor(
    public name: string,
    public days: number
  ) {}
}
/**
 * Enumeration defining different types of watchlist views and their specific functionality.
 * Each type determines which columns are displayed and which expanded row content is shown.
 */
export enum WatchListType {
  /** Performance view showing price changes, holdings, and gains/losses with transaction history in expanded rows */
  PERFORMANCE,
  /** Price feed reliability view showing data provider information and feed status with detailed connection info in expanded rows */
  PRICE_FEED,
  /** User-defined fields view displaying custom fields and metadata with UDF details in expanded rows */
  UDF,
  /** Dividend and split feed view showing distribution data with dividend and split history tables in expanded rows */
  DIVIDEND_SPLIT_FEED,
  INDICATOR
}
