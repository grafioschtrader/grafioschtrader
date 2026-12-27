import { inject, Injectable } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';
import { DialogService } from '@openng/optimus-ui/dynamicdialog';
import { DynamicDialogHelper } from '../../lib/dynamicdialog/component/dynamicDialogHelper';
import { AfterLoginHandler } from '../../lib/login/service/after-login.handler';
import { ConfigurationWithLoginGT } from './configuration-with-login-gt';
import { GlobalGTSessionNames } from '../global.gt.session.names';
import { BaseSettings } from '../../lib/base.settings';
import moment from 'moment';
import { GlobalSessionNames } from '../../lib/global.session.names';
import { AppSettings } from '../app.settings';

/**
 * Grafioschtrader-specific implementation of post-login handler.
 * Initializes GT-specific session storage values after successful authentication.
 */
@Injectable()
export class GtAfterLoginHandler extends AfterLoginHandler {
  private readonly translateService = inject(TranslateService);
  private readonly dialogService = inject(DialogService);

  handleAfterLogin(configurationWithLogin: ConfigurationWithLoginGT): void {
    // Set default report date to today
    sessionStorage.setItem(
      GlobalGTSessionNames.REPORT_UNTIL_DATE,
      moment().format(BaseSettings.FORMAT_DATE_SHORT_NATIVE)
    );

    // Store supported cryptocurrencies
    sessionStorage.setItem(GlobalGTSessionNames.CRYPTOS, JSON.stringify(configurationWithLogin.cryptocurrencies));

    sessionStorage.setItem(
      GlobalSessionNames.CURRENCY_PRECISION,
      JSON.stringify(configurationWithLogin.currencyPrecision)
    );

    // Store tenant-level closed-until date for transaction period locking
    sessionStorage.setItem(GlobalGTSessionNames.TENANT_CLOSED_UNTIL, configurationWithLogin.tenantClosedUntil || '');

    // Store the instance's Grafioschtrader import platform and this tenant's opt-in to its templates
    sessionStorage.setItem(
      GlobalGTSessionNames.GT_IMPORT_PLATFORM_ID,
      configurationWithLogin.gtImportPlatformId != null ? String(configurationWithLogin.gtImportPlatformId) : ''
    );
    sessionStorage.setItem(
      GlobalGTSessionNames.TENANT_USE_GT_IMPORT_TEMPLATES,
      String(!!configurationWithLogin.useGtImportTemplates)
    );

    // Store earliest trading day supported by the backend
    sessionStorage.setItem(GlobalSessionNames.OLDEST_TRADING_DAY, configurationWithLogin.oldestTradingDay);

    // Store connector / asset class enforcement mode
    sessionStorage.setItem(
      GlobalGTSessionNames.FORCE_CONNECTOR_MATCH,
      String(configurationWithLogin.forceConnectorMatch ?? 0)
    );

    // Store whether the disposal costs of the hypothetical sale are estimated
    sessionStorage.setItem(
      GlobalGTSessionNames.DISPOSAL_COST_ESTIMATE,
      String(!!configurationWithLogin.disposalCostEstimate)
    );
    sessionStorage.setItem(
      GlobalGTSessionNames.TENANT_DISPOSAL_COST_ESTIMATE,
      String(!!configurationWithLogin.tenantDisposalCostEstimate)
    );

    sessionStorage.setItem(
      GlobalGTSessionNames.GT_NET_HAS_HISTORICAL_PEER,
      JSON.stringify(configurationWithLogin.gtNetHasHistoricalExchangePeer)
    );
    sessionStorage.setItem(
      GlobalGTSessionNames.GT_NET_HAS_LASTPRICE_PEER,
      JSON.stringify(configurationWithLogin.gtNetHasLastpriceExchangePeer)
    );

    BaseSettings.resetInterFractionLimit(AppSettings, GlobalSessionNames.STANDARD_CURRENCY_PRECISIONS_AND_LIMITS);

    if (configurationWithLogin.fredApiKeyReminder) {
      this.showFredApiKeyReminder(configurationWithLogin.unselectedSectorSources);
    }
  }

  private showFredApiKeyReminder(unselectedSectorSources: string[] = []): void {
    void import('./fred-api-key-reminder-dialog.component').then((m) =>
      new DynamicDialogHelper(
        this.translateService,
        this.dialogService,
        m.FredApiKeyReminderDialogComponent,
        'FRED_API_KEY_REMINDER'
      )
        .openDynamicDialog(560, unselectedSectorSources)
        .subscribe()
    );
  }
}
