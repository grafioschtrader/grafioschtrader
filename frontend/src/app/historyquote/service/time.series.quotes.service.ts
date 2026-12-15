import { requireInitialized } from '../../lib/helper/required-state';
import { inject, Service } from '@angular/core';
import { AppSettings } from '../../shared/app.settings';
import { MenuItem } from '@openng/optimus-ui/api';
import { Router } from '@angular/router';
import { TimeSeriesParam } from '../model/time.series.param';
import { BaseSettings } from '../../lib/base.settings';
import { TransactionReceiptService } from '../../transaction/service/transaction.receipt.service';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import { SectorPanelLauncherService } from '../../sector/service/sector.panel.launcher.service';

/**
 * Menu and function to show a history quotes as chart or table. It is shown in additional area.
 */
@Service()
export class TimeSeriesQuotesService {
  private router = inject(Router);
  private transactionReceiptService = inject(TransactionReceiptService);
  private gps = inject(GlobalparameterService);
  private sectorPanelLauncherService = inject(SectorPanelLauncherService);

  private initializedIdSecuritycurrency?: number;

  private get idSecuritycurrency(): number {
    return requireInitialized(this.initializedIdSecuritycurrency, 'TimeSeriesQuotesService.idSecuritycurrency');
  }

  private set idSecuritycurrency(value: number) {
    this.initializedIdSecuritycurrency = value;
  }
  private currencySecurity: string | null = null;
  private optionalParameters: OptionalParameters = { idPortfolio: null, idSecurityaccount: null, noMarketValue: false };
  private timeSeriesParams: TimeSeriesParam[] = [];

  getMenuItems(
    idSecuritycurrency: number,
    currencySecurity: string | null,
    addTopSeparator: boolean,
    optionalParameters?: OptionalParameters
  ): MenuItem[] {
    this.idSecuritycurrency = idSecuritycurrency;
    this.currencySecurity = currencySecurity;
    // Reset for every call, so that the options of one view never leak into the menu of the next one.
    this.optionalParameters = optionalParameters ?? {
      idPortfolio: null,
      idSecurityaccount: null,
      noMarketValue: false
    };
    const isTimeSeriesShown = this.isTimeSeriesShown();
    if (!isTimeSeriesShown) {
      this.timeSeriesParams = [];
    }

    const menuItems: MenuItem[] = [];
    addTopSeparator && menuItems.push({ separator: true });
    menuItems.push({
      label: 'LINE_CHART',
      command: (e) => this.showEodChartTable(AppSettings.TIME_SERIE_QUOTES, true)
    });
    menuItems.push({
      label: 'ADD_TO_LINE_CHART',
      command: (e) => this.showEodChartTable(AppSettings.TIME_SERIE_QUOTES, false),
      disabled: !isTimeSeriesShown
    });
    if (currencySecurity) {
      // Securities only, also those without market value, which are valued with their period prices.
      menuItems.push({
        label: 'SECURITY_POSITION_CHART',
        command: (e) => this.showEodChartTable(AppSettings.SECURITY_POSITION_CHART, true),
        disabled: this.optionalParameters.hadPosition === false
      });
    }
    if (!this.optionalParameters.noMarketValue) {
      menuItems.push({
        label: 'HISTORY_QUOTES_TABLE',
        command: (e) => this.showEodChartTable(AppSettings.HISTORYQUOTE_P_KEY, true)
      });
      menuItems.push({
        label: 'SEASONALITY',
        command: (e) => this.showEodChartTable(AppSettings.SEASONALITY, true)
      });
    }
    if (currencySecurity && !this.optionalParameters.noTransactionReceipts) {
      // Securities only: currency pairs pass null as currencySecurity and have no security transactions.
      menuItems.push({ separator: true });
      menuItems.push({
        label: 'TRANSACTION_RECEIPTS' + BaseSettings.DIALOG_MENU_SUFFIX,
        command: (e) =>
          this.transactionReceiptService.openDialog(
            this.idSecuritycurrency,
            this.optionalParameters.idPortfolio,
            this.optionalParameters.idSecurityaccount
          )
      });
    }
    if (currencySecurity && !this.optionalParameters.noSectorPanel) {
      menuItems.push(...this.getSectorPanelMenuItems(this.idSecuritycurrency));
    }
    return menuItems;
  }

  /**
   * Creates the entry that opens the sector classification of a security. Views with their own edit entries for the
   * security place it beside them and leave it out of the display entries with OptionalParameters.noSectorPanel.
   *
   * @param idSecuritycurrency - The security whose sector classification is opened
   * @returns The entry, or an empty list when sector classification is disabled for this installation
   */
  getSectorPanelMenuItems(idSecuritycurrency: number): MenuItem[] {
    return this.gps.useSector()
      ? [
          {
            label: 'SECTOR_PANEL' + BaseSettings.DIALOG_MENU_SUFFIX,
            command: () => this.sectorPanelLauncherService.openPanel(idSecuritycurrency)
          }
        ]
      : [];
  }

  protected isTimeSeriesShown(): boolean {
    const routeUrlComponents = /.*mainbottom:(\w*)/.exec(this.router.url);
    return routeUrlComponents?.[1] === AppSettings.TIME_SERIE_QUOTES;
  }

  /**
   * Opens the price chart or the security position chart of one security in the lower display area with the scope
   * the calling chart was opened with, so the two charts lead to each other without returning to the list.
   *
   * @param routeKey - AppSettings.TIME_SERIE_QUOTES or AppSettings.SECURITY_POSITION_CHART
   * @param param - The security and its scope
   */
  showChartOfSecurity(routeKey: string, param: TimeSeriesParam): void {
    this.timeSeriesParams = [param];
    this.navigateToRoute(routeKey);
  }

  /**
   * Opens the end-of-day prices of one instrument in the lower display area, without the scope of a portfolio or a
   * security account. Used by views that build their own context menu instead of taking the one of getMenuItems.
   *
   * @param routeKey - AppSettings.TIME_SERIE_QUOTES for the line chart or AppSettings.HISTORYQUOTE_P_KEY for the table
   * @param idSecuritycurrency - The security or currency pair
   * @param currencySecurity - Currency of a security; null for a currency pair
   */
  showEodOfInstrument(routeKey: string, idSecuritycurrency: number, currencySecurity: string | null): void {
    this.idSecuritycurrency = idSecuritycurrency;
    this.currencySecurity = currencySecurity;
    this.optionalParameters = { idPortfolio: null, idSecurityaccount: null, noMarketValue: false };
    this.showEodChartTable(routeKey, true);
  }

  private showEodChartTable(routeKey: string, initializeTimeSeriesParam: boolean): void {
    if (initializeTimeSeriesParam) {
      this.timeSeriesParams = [];
    }
    this.timeSeriesParams.push(
      new TimeSeriesParam(
        this.idSecuritycurrency,
        this.currencySecurity,
        this.optionalParameters.idPortfolio,
        this.optionalParameters.idSecurityaccount
      )
    );
    this.navigateToRoute(routeKey);
  }

  private navigateToRoute(routeKey: string): void {
    this.router.navigate([
      BaseSettings.MAINVIEW_KEY + '/',
      {
        outlets: {
          mainbottom: [
            routeKey,
            {
              allParam: JSON.stringify(this.timeSeriesParams)
            }
          ]
        }
      }
    ]);
  }
}

export interface OptionalParameters {
  idPortfolio?: number | null;
  idSecurityaccount?: number | null;
  noMarketValue?: boolean | null;
  /** Leaves out the transaction receipts of a security, for views that offer only the price history. */
  noTransactionReceipts?: boolean | null;
  /** Leaves out the sector classification, for views that offer it beside their own edit entries. */
  noSectorPanel?: boolean | null;
  /**
   * Whether the tenant ever held the security. False disables the security position chart, which would only show that
   * there is no holding. Null or absent when the calling view does not know it; the entry then stays enabled.
   */
  hadPosition?: boolean | null;
}
