import { Component, OnDestroy, OnInit, signal, computed, input, inject } from '@angular/core';
import { SecurityTransactionSummary } from '../../entities/view/security.transaction.summary';
import { SecurityTransactionPosition } from '../../entities/view/security.transaction.position';
import { Security } from '../../entities/security';
import { Transaction } from '../../entities/transaction';
import { TransactionCallParam } from './transaction.call.parm';
import { TransactionPosition } from '../../entities/view/transaction.position';
import { TransactionContextMenu } from './transaction.context.menu';
import { ColumnConfig } from '../../lib/datashowbase/column.config';
import { SecurityService } from '../../securitycurrency/service/security.service';
import { BusinessHelper } from '../../shared/helper/business.helper';
import { TransactionSecurityFieldDefinition } from './transaction.security.field.definition';
import { TransactionSecurityOptionalParam } from '../model/transaction.security.optional.param';
import { HelpIds } from '../../lib/help/help.ids';

import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TransactionSecurityEditComponent } from './transaction-security-edit.component';
import { StandingOrderSecurityEditComponent } from '../../standingorder/component/standing-order-security-edit.component';
import { TransactionConsumedLotsTableComponent } from './transaction-consumed-lots-table.component';
import { DisposalCostHelper } from '../../shared/helper/disposal.cost.helper';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { MenuItem } from '@openng/optimus-ui/api';
import { AppSettings } from '../../shared/app.settings';

/**
 * Component that displays transaction data for a single security instrument in a tabular format. This component serves as a
 * nested table view within the transaction management system, providing detailed transaction history with sorting, filtering,
 * and context menu capabilities. It integrates with the security transaction summary system to present comprehensive
 * transaction position data including currency conversions and gain/loss calculations.
 */
@Component({
  selector: 'transaction-security-table',
  templateUrl: '../view/transaction.security.table.html',
  imports: [
    ConfigurableTableComponent,
    TransactionSecurityEditComponent,
    StandingOrderSecurityEditComponent,
    TransactionConsumedLotsTableComponent
  ]
})
export class TransactionSecurityTableComponent extends TransactionContextMenu implements OnInit, OnDestroy {
  private securityService: SecurityService = inject(SecurityService);

  /** Array of security account identifiers to filter transactions */
  readonly idsSecurityaccount = input<number[]>();

  /** Unique identifier of the security currency for transaction filtering */
  readonly idSecuritycurrency = input<number>();

  /** Portfolio identifier for scoping transaction data */
  readonly idPortfolio = input<number>();

  /** Tenant identifier for multi-tenant data isolation */
  readonly idTenant = input<number>();

  /** Optional parameters for customizing transaction security display features */
  readonly transactionSecurityOptionalParam = input<TransactionSecurityOptionalParam[]>();

  /** Optional cutoff date (yyyy-MM-dd) to limit transactions */
  readonly untilDate = input<string>();

  /** Column configuration for main currency display formatting */
  currencyColumnConfigMC: ColumnConfig[] = [];

  /** Complete security transaction summary containing position and transaction data */
  readonly securityTransactionSummary = signal<SecurityTransactionSummary | null>(null);

  /** List of transaction positions to be displayed in the table */
  readonly transactionPositionList = computed(() => this.securityTransactionSummary()?.transactionPositionList ?? []);
  /** True when a sale of the list names the purchases it consumed; only then the table offers row expansion. */
  readonly hasConsumedLots = computed(() => this.transactionPositionList().some((row) => !!row.consumedLots?.length));
  /** A row expands when it is a FIFO or LIFO sale. */
  readonly canExpand = (position: SecurityTransactionPosition): boolean => !!position.consumedLots?.length;
  readonly cellStyle = (position: SecurityTransactionPosition, field: ColumnConfig) =>
    this.getCellStyle(position, field);

  /**
   * Creates an instance of TransactionSecurityTableComponent with required dependencies.
   *
   */
  constructor() {
    super();
  }

  /**
   * Initializes the component by setting up table configuration and loading transaction data.
   */
  ngOnInit(): void {
    this.multiSortMeta.push({ field: 'transaction.transactionTime', order: 1 });
    this.currencyColumnConfigMC = TransactionSecurityFieldDefinition.getFieldDefinition(
      this,
      this.idTenant(),
      false,
      this.transactionSecurityOptionalParam(),
      this.gps
    );
    this.readTableDefinition(this.getSettingsKey());
    this.initialize();
  }

  /**
   * Offers the column visibility dialog in the Show menu of the top menu bar. It has no slider for fixed columns: the
   * table is embedded in a row of another table, which scrolls horizontally as a whole, so fixed columns would move
   * along with it.
   *
   * @returns The menu items of the column options
   */
  protected override getTransactionShowMenu(): MenuItem[] | null {
    return this.getMenuShowOptions();
  }

  /**
   * Returns the key of the saved column settings. The cash account and the taxable interest column are not always
   * part of the table; each column set gets a key of its own, because a changed set discards the saved settings.
   *
   * @returns Key in the user settings
   */
  private getSettingsKey(): string {
    const taxable = !!this.transactionSecurityOptionalParam()?.includes(
      TransactionSecurityOptionalParam.SHOW_TAXABLE_COLUMN
    );
    return (
      AppSettings.TRANSACTION_SECURITY_TABLE_SETTINGS_STORE +
      (this.idTenant() ? '' : '_noaccount') +
      (taxable ? '_taxable' : '')
    );
  }

  /**
   * Records the current paginator page (keyed by security) on every page change so it survives this component being
   * destroyed and recreated by a parent reload.
   *
   * @param event Optimus page event; {@code event.first} is the index of the first row on the new page
   */
  override onPage(event: any): void {
    super.onPage(event);
    this.parentChildRegisterService.saveRowPosition(this.idSecuritycurrency(), this.pageFirstRowSelectedRow());
  }

  /**
   * Retrieves the security object associated with a given transaction.
   *
   * @param transaction The transaction object to get security information from
   * @returns The security object associated with the transaction
   */
  getSecurity(transaction: Transaction): Security | undefined {
    return this.securityTransactionSummary()?.securityPositionSummary.security;
  }

  /**
   * Handles row selection events in the transaction table.
   *
   * @param event The row selection event containing the selected transaction data
   */
  onRowSelect(event: { data: TransactionPosition }): void {
    const transactionPosition: TransactionPosition = event.data;
    this.selectedTransaction.set(transactionPosition.transaction);
    this.setMenuItemsToActivePanel();
  }

  /**
   * Highlights the estimated tax and transaction cost of the hypothetical sale when the disposal cost estimate could
   * not price them completely, because a fee model, a tax model or a matching rule is missing. The gain of a FIFO or
   * LIFO sale is highlighted the same way when its purchases did not cover it.
   *
   * @param position The row
   * @param field The column
   * @returns The highlighting style, or null for an ordinary cell
   */
  getCellStyle(position: SecurityTransactionPosition, field: ColumnConfig): { [key: string]: string } | null {
    if (
      (field.field === 'transaction.taxCost' && position.disposalTaxCostIncomplete) ||
      (field.field === 'transaction.transactionCost' && position.disposalTransactionCostIncomplete) ||
      (field.field === 'transactionGainLoss' && position.costBasisIncomplete)
    ) {
      return DisposalCostHelper.INCOMPLETE_STYLE;
    }
    return null;
  }

  /** Cleanup method called when the component is destroyed. */
  ngOnDestroy(): void {
    super.destroy();
  }

  public override getHelpContextId(): string {
    return HelpIds.HELP_TRANSACTION_CASH_BASED;
  }

  /** Initializes the component data by loading security transaction summary and configuring display columns. */
  protected initialize(): void {
    this.dataSubscription?.unsubscribe();
    const id = this.idSecuritycurrency();
    if (id == null) return;
    this.dataSubscription = BusinessHelper.getSecurityTransactionSummary(
      this.securityService,
      id,
      this.idsSecurityaccount(),
      this.idPortfolio(),
      false,
      this.untilDate()
    )
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((result) => {
        this.securityTransactionSummary.set(result);
        this.createTranslatedValueStoreAndFilterField(result.transactionPositionList);
        this.goToFirsRowPosition(this.idSecuritycurrency());
        this.currencyColumnConfigMC.forEach((cc) => {
          cc.headerSuffix = result.securityPositionSummary.mainCurrency;
          cc.fixedCurrency = result.securityPositionSummary.mainCurrency;
          this.setFieldHeaderTranslation(cc);
        });
        TransactionSecurityFieldDefinition.applySecurityCurrency(
          this.fields,
          result.securityPositionSummary.security.currency
        );
      });
  }

  /**
   * Prepares transaction call parameters for transaction editing operations.
   *
   * @param transactionCallParam The transaction call parameter object to be configured
   */
  protected prepareTransactionCallParam(transactionCallParam: TransactionCallParam) {}
}
