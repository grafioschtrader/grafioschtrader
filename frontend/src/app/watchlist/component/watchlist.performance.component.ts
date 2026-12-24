import { computed, signal, Component, OnDestroy, OnInit, inject } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TimeFrame, WatchlistTable, WatchListType } from './watchlist.table';
import { TranslateModule } from '@ngx-translate/core';
import moment from 'moment';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppSettings } from '../../shared/app.settings';
import { BaseSettings } from '../../lib/base.settings';
import { ColumnConfig } from '../../lib/datashowbase/column.config';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { SecuritycurrencyGroup } from '../../entities/view/securitycurrency.group';
import { HelpIds } from '../../lib/help/help.ids';
import { DialogService } from '@openng/optimus-ui/dynamicdialog';
import { MenuItem } from '@openng/optimus-ui/api';
import type { SecuritycurrencyPosition } from '../../entities/view/securitycurrency.position';
import { Security } from '../../entities/security';
import { Currencypair } from '../../entities/currencypair';
import { ViewSizeChangedService } from '../../lib/layout/service/view.size.changed.service';
import { FilterType } from '../../lib/datashowbase/filter.type';
import { BusinessHelper } from '../../shared/helper/business.helper';
import { DatePipe } from '@angular/common';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { AngularSvgIconModule } from 'angular-svg-icon';
import { TooltipModule } from '@openng/optimus-ui/tooltip';
import { TransactionSecurityTableComponent } from '../../transaction/component/transaction-security-table.component';
import { TransactionSecurityMarginTreetableComponent } from '../../transaction/component/transaction-security-margin-treetable.component';
import { SecuritycurrencyUdfComponent } from './securitycurrency-udf.component';
import { WatchlistPriceFeedExpandedComponent } from './watchlist-price-feed-expanded.component';
import { WatchlistDividendTableComponent } from './watchlist-dividend-table.component';
import { WatchlistSecuritysplitTableComponent } from './watchlist-securitysplit-table.component';
import { WatchlistDividendMetricsComponent } from './watchlist-dividend-metrics.component';
import { WatchlistAddInstrumentDialogComponent } from './watchlist-add-instrument-dialog.component';
import { CurrencypairEditComponent } from '../../shared/securitycurrency/currencypair-edit.component';
import { SecurityEditComponent } from '../../shared/securitycurrency/security-edit.component';
import { SecurityDerivedEditComponent } from '../../securitycurrency/component/security-derived-edit.component';
import { SecurityUDFEditComponent } from '../../securitycurrency/component/security-udf-edit.component';
import { AlgoStrategyEditComponent } from '../../algo/component/algo-strategy-edit.component';
import { WatchlistAddEditPriceProblemInstrumentComponent } from './watchlist-add-edit-price-problem-instrument.component';
import { TransactionSecurityEditComponent } from '../../transaction/component/transaction-security-edit.component';
import { UDFGeneralEditComponent } from '../../lib/udfmeta/components/udf-general-edit.component';
import { WATCHLIST_LOGO_CELL_STYLE } from '../../shared/securitycurrency/instrument-logo.model';

/**
 * Shows the performance watchlist. It has no special function implemented.
 */
@Component({
  templateUrl: '../view/watchlist.data.html',
  styles: [
    `
      .cell-move {
        cursor: move !important;
      }
      ${WATCHLIST_LOGO_CELL_STYLE}
      /* An inline block with its own small line height: lines of the position values that wrap stay close together
         instead of taking the line height of the heading. */
      .position-header {
        display: inline-block;
        vertical-align: middle;
        font-size: 0.75rem;
        font-weight: normal;
        line-height: 1.2;
      }
      .position-header-value {
        margin-left: 1em;
        white-space: nowrap;
      }
    `
  ],
  providers: [DialogService],
  imports: [
    TranslateModule,
    ConfigurableTableComponent,
    AngularSvgIconModule,
    TooltipModule,
    TransactionSecurityTableComponent,
    TransactionSecurityMarginTreetableComponent,
    SecuritycurrencyUdfComponent,
    WatchlistPriceFeedExpandedComponent,
    WatchlistDividendTableComponent,
    WatchlistSecuritysplitTableComponent,
    WatchlistDividendMetricsComponent,
    WatchlistAddInstrumentDialogComponent,
    CurrencypairEditComponent,
    SecurityEditComponent,
    SecurityDerivedEditComponent,
    SecurityUDFEditComponent,
    AlgoStrategyEditComponent,
    WatchlistAddEditPriceProblemInstrumentComponent,
    TransactionSecurityEditComponent,
    UDFGeneralEditComponent,
    DatePipe
  ]
})
export class WatchlistPerformanceComponent extends WatchlistTable implements OnInit, OnDestroy {
  choosenTimeFrame: TimeFrame;
  private viewSizeChangedService: ViewSizeChangedService = inject(ViewSizeChangedService);

  /** Adds the reinvested dividends of the securities to the daily, YTD and time frame changes (total return). */
  readonly includeDividends = signal(false);
  /** Translated hint for a distributing security without dividend data. */
  private readonly dividendMissingHint = signal('');
  /** Shows the position values of the selected row in the caption of the table. */
  readonly showPositionHeader = signal(false);
  /** Currency of the tenant as delivered with the data, the suffix of the headers of the values in this currency. */
  private mainCurrency?: string;

  /**
   * Hover text of the open return. It names the cost basis method behind the position, or that the security accounts
   * use different ones; a row without a position repeats its value.
   *
   * @param position - Row of the watchlist
   * @param _field - Column configuration, not needed
   * @param value - Already formatted cell value
   * @returns Tooltip text
   */
  readonly costBasisCellTooltip = (
    position: SecuritycurrencyPosition<Security | Currencypair>,
    _field: ColumnConfig,
    value: any
  ): string => {
    const methods = position?.costBasisMethods ?? [];
    if (methods.length === 0) {
      return value;
    }
    const method = methods.length > 1 ? 'COST_BASIS_METHOD_MIXED' : methods[0];
    return `${value} (${this.translateService.instant('COST_BASIS_METHOD')}: ${this.translateService.instant(method)})`;
  };

  /**
   * Creates a new WatchlistPerformanceComponent with all required dependencies and initializes performance columns
   * and time frames.
   */
  constructor() {
    super(WatchListType.PERFORMANCE, AppSettings.WATCHLIST_PERFORMANCE_TABLE_SETTINGS_STORE, WatchlistTable.SINGLE);
    const date = new Date();
    this.timeFrames.push(new TimeFrame('THIS_WEEK', moment().weekday()));
    this.timeFrames.push(new TimeFrame('DAYS_30', 30));
    this.timeFrames.push(new TimeFrame('DAYS_90', 90));
    this.timeFrames.push(new TimeFrame('DAYS_180', 180));
    this.timeFrames.push(new TimeFrame('YEAR_1', moment(date).diff(moment(date).subtract(1, 'years'), 'days')));
    this.timeFrames.push(new TimeFrame('YEAR_2', moment(date).diff(moment(date).subtract(2, 'years'), 'days')));
    this.timeFrames.push(new TimeFrame('YEAR_3', moment(date).diff(moment(date).subtract(3, 'years'), 'days')));
    this.choosenTimeFrame = this.restoreTimeFrame();
    this.includeDividends.set(
      this.usersettingsService.readSingleValue(AppSettings.WATCHLIST_PERFORMANCE_INCLUDE_DIVIDENDS_STORE) === true
    );
    this.showPositionHeader.set(
      this.usersettingsService.readSingleValue(AppSettings.WATCHLIST_PERFORMANCE_POSITION_HEADER_STORE) === true
    );
    this.translateService
      .get('TOTAL_RETURN_DIVIDEND_MISSING')
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((hint: string) => this.dividendMissingHint.set(hint));
    this.addBaseColumns();
    this.addColumnFeqH(DataType.NumericRaw, 'securitycurrency.leverageFactor', true, true, {
      templateName: 'greenRed',
      fieldValueFN: BusinessHelper.getDisplayLeverageFactor.bind(this)
    });

    // Both columns are coloured by priceCellStyle of the base class: the timestamp reddens with the number of missed
    // trading sessions, the price turns yellow when it was calculated rather than traded.
    this.addColumn(DataType.DateTimeString, 'securitycurrency.sTimestamp', 'TIMEDATE', true, true, {
      width: 80,
      cellTooltipFN: this.priceCellTooltip.bind(this)
    });
    this.addColumn(DataType.Numeric, 'securitycurrency.sLast', 'LAST', true, true, {
      unitPrice: true,
      maxFractionDigits: this.gps.getMaxFractionDigits(),
      fractionDigitsField: 'securitycurrency.priceFractionDigits',
      cellTooltipFN: this.priceCellTooltip.bind(this)
    });
    this.addColumn(DataType.Numeric, 'securitycurrency.sChangePercentage', 'DAILY_CHANGE', true, true, {
      headerSuffix: '%',
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION,
      templateName: 'greenRed',
      gainLossColor: true,
      filterType: FilterType.likeDataType
    });
    this.addColumn(DataType.Numeric, 'ytdChangePercentage', 'YTD', true, true, {
      headerSuffix: '%',
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION,
      templateName: 'greenRed',
      gainLossColor: true,
      filterType: FilterType.likeDataType
    });
    this.addColumn(DataType.Numeric, 'timeFrameChangePercentage', 'TIME_FRAME', true, true, {
      headerSuffix: '%',
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION,
      templateName: 'greenRed',
      gainLossColor: true,
      filterType: FilterType.likeDataType
    });
    this.addColumn(DataType.Numeric, 'timeFrameAnnualChangePercentage', 'TIME_FRAME_ANNUAL', true, true, {
      headerSuffix: '%',
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION,
      templateName: 'greenRed',
      gainLossColor: true,
      filterType: FilterType.likeDataType
    });
    // Marks a distributing security whose changes lack dividend data although dividends are included
    this.addColumn(DataType.String, 'dividendDataMissing', 'TOTAL_RETURN', this.includeDividends(), false, {
      width: 30,
      fieldValueFN: this.getDividendDataMissingMark.bind(this),
      cellTooltipFN: this.getDividendDataMissingTooltip.bind(this)
    });
    this.addColumn(DataType.Numeric, 'units', 'HOLDING', true, true, {
      templateName: 'greenRed',
      filterType: FilterType.likeDataType
    });

    this.addColumnFeqH(DataType.Numeric, 'positionGainLossPercentage', true, true, {
      headerSuffix: '%',
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION,
      templateName: 'greenRed',
      gainLossColor: true,
      filterType: FilterType.likeDataType,
      cellTooltipFN: this.costBasisCellTooltip
    });
    this.addColumnFeqH(DataType.Numeric, 'valueSecurity', true, true, {
      filterType: FilterType.likeDataType
    });
    // The same two values in the currency of the tenant, whose code is appended to the header once the data arrived.
    // Explicit header keys: the derived ones would drop the suffix MC and collide with the two columns above, which
    // share their stored visibility.
    this.addColumn(DataType.Numeric, 'valueSecurityMC', 'VALUE_SECURITY_MC', false, true, {
      filterType: FilterType.likeDataType
    });
    this.addColumn(DataType.Numeric, 'positionGainLossPercentageMC', 'POSITION_GAIN_LOSS_PERCENTAGE_MC', false, true, {
      headerSuffix: '%',
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION,
      templateName: 'greenRed',
      gainLossColor: true,
      filterType: FilterType.likeDataType
    });
    this.addColumn(DataType.Numeric, 'securitycurrency.sPrevClose', 'DAY_BEFORE_CLOSE', true, true, {
      unitPrice: true,
      maxFractionDigits: this.gps.getMaxFractionDigits(),
      fractionDigitsField: 'securitycurrency.priceFractionDigits'
    });
    this.addColumn(DataType.Numeric, 'securitycurrency.sHigh', 'HIGH', true, true, {
      unitPrice: true,
      maxFractionDigits: this.gps.getMaxFractionDigits(),
      fractionDigitsField: 'securitycurrency.priceFractionDigits'
    });
    this.addColumn(DataType.Numeric, 'securitycurrency.sLow', 'LOW', true, true, {
      unitPrice: true,
      maxFractionDigits: this.gps.getMaxFractionDigits(),
      fractionDigitsField: 'securitycurrency.priceFractionDigits'
    });
    // Tells which day a price taken from the historical data belongs to. Hidden by default, it only matters for an
    // instrument whose intraday feed no longer delivers. Reddens with the sessions the historical data source missed,
    // coloured by priceCellStyle of the base class.
    this.addColumn(DataType.DateString, 'youngestHistoryDate', 'YOUNGEST_EOD', false, true, {
      cellTooltipFN: this.priceCellTooltip.bind(this)
    });

    this.prepareTableAndTranslate();
    this.createPositionHeaderFields();
    this.watchlistHasModifiedFromOutside();
  }

  ngOnInit(): void {
    this.init();
    this.hideShowColumnByFileHeader('TIME_FRAME_ANNUAL', this.choosenTimeFrame.days > 600);
    this.updateTimeFrameTooltips();
    this.getWatchlistWithoutUpdate();
  }

  public override getHelpContextId(): string {
    return HelpIds.HELP_WATCHLIST_PERFORMANCE;
  }

  /** Loads watchlist data and tenant limits independently so a slow limit request cannot block the table refresh. */
  protected override getWatchlistWithoutUpdate(): void {
    this.replaceWatchlistRequest('data').add(
      this.watchlistService
        .getWatchlistWithoutUpdate(this.idWatchlist)
        .pipe(takeUntilDestroyed(this.destroyRef))
        .subscribe((data: SecuritycurrencyGroup) => {
          this.createSecurityPositionList(data);
          this.loading.set(false);
          this.updateAllPrice();
        })
    );
    this.replaceWatchlistRequest('limits').add(
      this.watchlistService
        .getSecuritiesCurrenciesWatchlistLimits(this.idWatchlist)
        .pipe(takeUntilDestroyed(this.destroyRef))
        .subscribe((tenantLimits) => this.tenantLimits.set(tenantLimits))
    );
  }

  /** Updates all price data for the watchlist by delegating to REST service implementation. */
  protected override updateAllPrice(): void {
    this.updateAllPriceThruRest();
  }

  /**
   * Creates the show menu with context items, time frame selection, and column visibility options.
   * @param securitycurrencyPosition The currently selected security or currency position
   * @returns Array of translated menu items for the show menu
   */
  protected override getShowMenu(
    securitycurrencyPosition: SecuritycurrencyPosition<Security | Currencypair> | null | undefined
  ): MenuItem[] {
    const menuItems = [
      ...this.getShowContextMenuItems(securitycurrencyPosition),
      { separator: true },
      this.getMenuTimeFrame(),
      this.getMenuIncludeDividends(),
      this.getMenuPositionHeader(),
      ...(this.getMenuShowOptions() ?? [])
    ];
    return menuItems;
  }

  /**
   * Takes over the data and, when it carries the currency of the tenant, appends that currency to the headers of the
   * values expressed in it.
   *
   * @param data Security currency group containing separate lists of security and currency positions
   */
  override createSecurityPositionList(data: SecuritycurrencyGroup): void {
    super.createSecurityPositionList(data);
    if (data.mainCurrency && data.mainCurrency !== this.mainCurrency) {
      this.mainCurrency = data.mainCurrency;
      this.setMainCurrencyHeaderSuffix('valueSecurityMC', this.mainCurrency);
      this.setMainCurrencyHeaderSuffix('positionGainLossPercentageMC', '% ' + this.mainCurrency);
      this.createPositionHeaderFields();
    }
  }

  /**
   * Replaces the header suffix of a column and translates its header again.
   *
   * @param field The field of the column
   * @param headerSuffix The new suffix of the header
   */
  private setMainCurrencyHeaderSuffix(field: string, headerSuffix: string): void {
    const columnConfig = this.getColumnConfigByField(field);
    if (!columnConfig) return;
    columnConfig.headerSuffix = headerSuffix;
    this.setFieldHeaderTranslation(columnConfig);
  }

  /**
   * Creates the fields of the position values shown in the caption for the selected row, or removes them when the
   * position line is switched off. The values in the currency of the tenant carry its code once it is known.
   */
  private createPositionHeaderFields(): void {
    if (!this.showPositionHeader()) {
      this.positionHeaderFields.set(null);
      return;
    }
    // Until the first data arrived the currency is unknown and the headers stay without it
    const currency = this.mainCurrency;
    const fields = [
      ShowRecordConfigBase.createColumnConfig(DataType.Numeric, 'units', 'HOLDING'),
      ShowRecordConfigBase.createColumnConfig(DataType.Numeric, 'valueSecurity', 'VALUE_SECURITY'),
      ShowRecordConfigBase.createColumnConfig(DataType.Numeric, 'positionGainLoss', 'POSITION_GAIN_LOSS', true, true, {
        gainLossColor: true
      }),
      ShowRecordConfigBase.createColumnConfig(
        DataType.Numeric,
        'positionGainLossPercentage',
        'POSITION_GAIN_LOSS_PERCENTAGE',
        true,
        true,
        { headerSuffix: '%', fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION, gainLossColor: true }
      ),
      ShowRecordConfigBase.createColumnConfig(DataType.Numeric, 'valueSecurityMC', 'VALUE_SECURITY_MC', true, true, {
        headerSuffix: currency
      }),
      ShowRecordConfigBase.createColumnConfig(
        DataType.Numeric,
        'positionGainLossMC',
        'POSITION_GAIN_LOSS_MC',
        true,
        true,
        { headerSuffix: currency, gainLossColor: true }
      ),
      ShowRecordConfigBase.createColumnConfig(
        DataType.Numeric,
        'positionGainLossPercentageMC',
        'POSITION_GAIN_LOSS_PERCENTAGE_MC',
        true,
        true,
        { headerSuffix: currency ? '% ' + currency : '%', gainLossColor: true }
      )
    ];
    this.translateHeaders(
      fields.map((field) => field.headerKey),
      fields
    );
    this.positionHeaderFields.set(fields);
  }

  /** Updates price data through REST service call with period performance data for the selected time frame. */
  private updateAllPriceThruRest(): void {
    this.replaceWatchlistRequest('prices').add(
      this.watchlistService
        .getWatchlistWithPeriodPerformance(this.idWatchlist, this.choosenTimeFrame.days, this.includeDividends())
        .pipe(takeUntilDestroyed(this.destroyRef))
        .subscribe((data: SecuritycurrencyGroup) => {
          if (this.watchlist()?.idWatchlist === data.idWatchlist) {
            this.createSecurityPositionList(data);
          }
        })
    );
  }

  /** Creates the time frame selection menu with checkable items for different time periods. */
  private getMenuTimeFrame(): MenuItem {
    const childMenuItems: MenuItem[] = [];
    this.timeFrames.forEach((timeFrame) => {
      childMenuItems.push({
        label: timeFrame.name,
        icon:
          this.choosenTimeFrame === timeFrame ? AppSettings.ICONNAME_CIRCLE_CHECK : AppSettings.ICONNAME_CIRCLE_EMTPY,
        command: () => this.handleTimeFrame(timeFrame)
      });
    });
    return { label: 'TIME_FRAME', items: childMenuItems };
  }

  /**
   * Handles time frame selection by updating the chosen time frame, menu icons, column visibility, and refreshing data.
   * @param timeFrame The selected time frame object
   */
  private handleTimeFrame(timeFrame: TimeFrame) {
    this.choosenTimeFrame = timeFrame;
    this.usersettingsService.saveSingleValue(AppSettings.WATCHLIST_PERFORMANCE_TIMEFRAME_STORE, timeFrame.name);
    this.hideShowColumnByFileHeader('TIME_FRAME_ANNUAL', timeFrame.days > 600);
    this.updateTimeFrameTooltips();
    this.updateAllPrice();
    this.resetMenu(this.selectedSecuritycurrencyPosition());
  }

  /** Creates the checkable menu item that adds the reinvested dividends to the changes of the securities. */
  private getMenuIncludeDividends(): MenuItem {
    return {
      label: 'INCLUDE_DIVIDENDS',
      icon: this.includeDividends() ? BaseSettings.ICONNAME_SQUARE_CHECK : BaseSettings.ICONNAME_SQUARE_EMTPY,
      command: () => this.handleIncludeDividends()
    };
  }

  /**
   * Switches the total return mode, remembers it like the time frame and reloads the changes.
   */
  private handleIncludeDividends(): void {
    this.includeDividends.set(!this.includeDividends());
    this.usersettingsService.saveSingleValue(
      AppSettings.WATCHLIST_PERFORMANCE_INCLUDE_DIVIDENDS_STORE,
      this.includeDividends()
    );
    this.hideShowColumnByFileHeader('TOTAL_RETURN', this.includeDividends());
    this.updateAllPrice();
    this.resetMenu(this.selectedSecuritycurrencyPosition());
  }

  /** Creates the checkable menu item that shows the position values of the selected row in the caption. */
  private getMenuPositionHeader(): MenuItem {
    return {
      label: 'POSITION_IN_HEADER',
      icon: this.showPositionHeader() ? BaseSettings.ICONNAME_SQUARE_CHECK : BaseSettings.ICONNAME_SQUARE_EMTPY,
      command: () => this.handlePositionHeader()
    };
  }

  /**
   * Switches the position line in the caption on or off and remembers the choice.
   */
  private handlePositionHeader(): void {
    this.showPositionHeader.set(!this.showPositionHeader());
    this.usersettingsService.saveSingleValue(
      AppSettings.WATCHLIST_PERFORMANCE_POSITION_HEADER_STORE,
      this.showPositionHeader()
    );
    this.createPositionHeaderFields();
    this.resetMenu(this.selectedSecuritycurrencyPosition());
  }

  /** A warning sign for a security whose total return lacks dividend data. */
  getDividendDataMissingMark(
    securitycurrencyPosition: SecuritycurrencyPosition<Security | Currencypair>,
    field: ColumnConfig,
    valueField: any
  ): string | null {
    return this.includeDividends() && securitycurrencyPosition.dividendDataMissing ? '\u26A0' : null;
  }

  /** Explains the warning sign of {@link getDividendDataMissingMark}. */
  getDividendDataMissingTooltip(
    securitycurrencyPosition: SecuritycurrencyPosition<Security | Currencypair>,
    field: ColumnConfig,
    valueField: any
  ): string | null {
    return this.includeDividends() && securitycurrencyPosition.dividendDataMissing ? this.dividendMissingHint() : null;
  }

  /**
   * Restores the previously selected time frame from localStorage.
   * Falls back to first time frame if no saved selection or saved name doesn't match.
   */
  private restoreTimeFrame(): TimeFrame {
    const savedName: string = this.usersettingsService.readSingleValue(
      AppSettings.WATCHLIST_PERFORMANCE_TIMEFRAME_STORE
    );
    if (savedName) {
      const found = this.timeFrames.find((tf) => tf.name === savedName);
      if (found) {
        return found;
      }
    }
    return this.timeFrames[0];
  }

  /**
   * Updates the tooltips for TIME_FRAME and TIME_FRAME_ANNUAL columns with the translated time frame name.
   */
  private updateTimeFrameTooltips(): void {
    this.translateService
      .get([this.choosenTimeFrame.name, 'TIME_FRAME_TOOLTIP', 'TIME_FRAME_ANNUAL_TOOLTIP'])
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((translations) => {
        const translatedTimeFrame = translations[this.choosenTimeFrame.name];
        const timeFrameColumn = this.getColumnConfigByHeader('TIME_FRAME');
        if (timeFrameColumn) {
          timeFrameColumn.headerTooltipTranslated = translations['TIME_FRAME_TOOLTIP'].replace(
            '{{timeFrame}}',
            translatedTimeFrame
          );
        }
        const timeFrameAnnualColumn = this.getColumnConfigByHeader('TIME_FRAME_ANNUAL');
        if (timeFrameAnnualColumn) {
          timeFrameAnnualColumn.headerTooltipTranslated = translations['TIME_FRAME_ANNUAL_TOOLTIP'].replace(
            '{{timeFrame}}',
            translatedTimeFrame
          );
        }
        this.notifyViewChanged();
      });
  }
}
