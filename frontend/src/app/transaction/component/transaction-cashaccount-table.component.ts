import { Component, OnDestroy, OnInit, signal, input, linkedSignal, inject } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';

import { Transaction } from '../../entities/transaction';
import { Currencypair } from '../../entities/currencypair';
import { CurrencypairService } from '../../securitycurrency/service/currencypair.service';
import { CashaccountTransactionPosition } from '../../entities/view/cashaccount.transaction.position';
import { TransactionContextMenu } from './transaction.context.menu';
import { Security } from '../../entities/security';
import { Portfolio } from '../../entities/portfolio';
import { TransactionCallParam } from './transaction.call.parm';
import { combineLatest, EMPTY, Observable, of, switchMap } from 'rxjs';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { ChildPreservePage, PageFirstRowSelectedRow } from '../../shared/service/parent.child.register.service';
import { PortfolioService } from '../../portfolio/service/portfolio.service';
import { TranslateValue } from '../../lib/datashowbase/column.config';
import { AppSettings } from '../../shared/app.settings';
import { TransactionType } from '../../shared/types/transaction.type';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TransactionCashaccountEditSingleComponent } from './transaction-cashaccount-editsingle.component';
import { TransactionCashaccountEditDoubleComponent } from './transaction-cashaccount-editdouble.component';
import { TransactionSecurityEditComponent } from './transaction-security-edit.component';
import { TransactionCashaccountConnectDebitCreditDialogComponent } from './transaction-cashaccount-connect-debit-credit-dialog.component';
import { StandingOrderCashaccountEditComponent } from '../../standingorder/component/standing-order-cashaccount-edit.component';
import { StandingOrderSecurityEditComponent } from '../../standingorder/component/standing-order-security-edit.component';

/**
 * Angular component that displays transactions for a cash account in a table format with context menu functionality.
 * Supports filtering, pagination, and transaction management operations. Provides capabilities for editing, deleting,
 * and viewing transaction details. Integrates with currency pair data to display exchange rate information and
 * maintains page state for user navigation consistency.
 */
@Component({
  selector: 'transaction-cashaccount-table',
  templateUrl: '../view/transaction.cashaccount.table.html',
  imports: [
    ConfigurableTableComponent,
    TransactionCashaccountEditSingleComponent,
    TransactionCashaccountEditDoubleComponent,
    TransactionSecurityEditComponent,
    TransactionCashaccountConnectDebitCreditDialogComponent,
    StandingOrderCashaccountEditComponent,
    StandingOrderSecurityEditComponent
  ]
})
export class TransactionCashaccountTableComponent
  extends TransactionContextMenu
  implements ChildPreservePage, OnInit, OnDestroy
{
  private currencypairService: CurrencypairService = inject(CurrencypairService);
  private portfolioService: PortfolioService = inject(PortfolioService);

  /** The unique identifier of the security cash account for which transactions are displayed */
  readonly idSecuritycashAccount = input<number>();

  /** The portfolio containing the cash account */
  readonly portfolioInput = input<Portfolio>(undefined, { alias: 'portfolio' });
  readonly portfolio = linkedSignal(() => this.portfolioInput());

  /** Filter criteria for limiting the displayed transactions */
  readonly cashAccountTableInputFilter = input<CashAccountTableInputFilter>();

  /** Array of cash account transaction positions to be displayed in the table */
  readonly cashaccountTransactionPositions = signal<CashaccountTransactionPosition[]>([]);

  /** Currently selected cash account transaction position */
  cashaccountTransactionPositionSelected: CashaccountTransactionPosition | undefined;

  /**
   * Creates an instance of TransactionCashaccountTableComponent.
   */
  constructor() {
    super();
  }

  /** Initializes the component by setting up table columns, sorting, and registering with parent-child service */
  ngOnInit(): void {
    this.addColumn(DataType.DateString, 'transaction.transactionTime', 'DATE', true, false);
    this.addColumnFeqH(DataType.String, 'transaction.transactionType', true, false, {
      width: 100,
      translateValues: TranslateValue.NORMAL
    });
    this.addColumn(DataType.String, 'transaction.security.name', AppSettings.SECURITY.toUpperCase(), true, false, {
      width: 150
    });
    this.addColumn(DataType.Numeric, 'transaction.units', 'QUANTITY', true, false);
    this.addColumn(DataType.Numeric, 'transaction.quotation', 'QUOTATION_DIV', true, false, { unitPrice: true });
    this.addColumn(DataType.String, 'transaction.currencypair.fromCurrency', 'CURRENCY', true, false);
    this.addColumn(DataType.String, 'transaction.currencyExRate', 'EXCHANGE_RATE', true, false);
    this.addColumn(DataType.Numeric, 'transaction.taxCost', 'TAX_COST', true, false, {
      currencyPrecisionField: 'transaction.security.currency'
    });
    this.addColumnFeqH(DataType.Numeric, 'transaction.transactionCost', true, false, {
      currencyPrecisionField: 'transaction.security.currency'
    });
    this.addColumnFeqH(DataType.Numeric, 'transaction.cashaccountAmount', true, false, {
      templateName: 'greenRed',
      currencyPrecisionField: 'transaction.cashaccount.currency'
    });
    this.addColumnFeqH(DataType.Numeric, 'balance', true, false, {
      templateName: 'greenRed',
      currencyPrecisionField: 'transaction.cashaccount.currency'
    });
    this.prepareTableAndTranslate();
    // this.pageFirstRowSelectedRow.set(this.parentChildRegisterService.getRowPostion(this.idSecuritycashAccount));
    this.multiSortMeta.push({
      field: 'transaction.transactionTime',
      order: -1
    });
    this.initialize();
    this.parentChildRegisterService.registerChildComponent(this);
  }

  /**
   * Preserves the current page state and selected row position for navigation consistency.
   * @param data Transaction data that may affect the current selection
   */
  preservePage(data: any) {
    const selected = this.cashaccountTransactionPositionSelected;
    if (data && selected) {
      const transactions: Transaction[] = Array.isArray(data) ? data : [data];
      if (!transactions.find((transaction) => transaction.idTransaction === selected.idTransaction)) {
        this.cashaccountTransactionPositionSelected = this.cashaccountTransactionPositions().find(
          (ctps) => ctps.idTransaction === transactions[0].idTransaction
        );
        if (!this.cashaccountTransactionPositionSelected && transactions.length > 1) {
          this.cashaccountTransactionPositionSelected = this.cashaccountTransactionPositions().find(
            (ctps) => ctps.idTransaction === transactions[1].idTransaction
          );
        }
      }
    }
    this.parentChildRegisterService.saveRowPosition(
      this.idSecuritycashAccount(),
      new PageFirstRowSelectedRow(this.firstRowIndexOnPage, data ? this.cashaccountTransactionPositionSelected : null)
    );
  }

  /**
   * Retrieves the security associated with a transaction.
   * @param transaction The transaction for which to get the security
   * @returns The security associated with the transaction
   */
  getSecurity(transaction: Transaction): Security | undefined {
    return transaction.security;
  }

  /**
   * Handles row selection events in the table.
   * @param event The row selection event containing the selected data
   */
  onRowSelect(event: { data: CashaccountTransactionPosition }): void {
    this.cashaccountTransactionPositionSelected = event.data;
    this.selectedTransaction.set(this.cashaccountTransactionPositionSelected.transaction);
  }

  /** Cleans up component resources and unregisters from parent-child service */
  ngOnDestroy(): void {
    this.parentChildRegisterService.unregisterChildComponent(this);
    super.destroy();
  }

  /** Initializes component data by loading portfolio information if needed and fetching transaction data */
  protected initialize(): void {
    this.dataSubscription?.unsubscribe();
    const accountId = this.idSecuritycashAccount();
    if (accountId == null) return;
    const currentPortfolio = this.portfolio();
    const portfolio = currentPortfolio
      ? of(currentPortfolio)
      : this.portfolioService.getPortfolioByIdSecuritycashaccount(accountId);
    this.dataSubscription = portfolio
      .pipe(
        switchMap((portfolio) => {
          this.portfolio.set(portfolio);
          return this.loadData();
        }),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe(([positions, currencypairs]) => {
        this.goToFirsRowPosition(this.idSecuritycashAccount());
        this.cashaccountTransactionPositions.set(
          this.addCurrencypairToCashaccountTransactionPosition(positions, currencypairs)
        );
      });
  }

  /**
   * Prepares transaction call parameters with portfolio information.
   * @param transactionCallParam The transaction call parameter object to be configured
   */
  protected prepareTransactionCallParam(transactionCallParam: TransactionCallParam) {
    transactionCallParam.portfolio = this.portfolio();
  }

  /** Loads transaction and currency pair data simultaneously and processes the results */
  private loadData() {
    const accountId = this.idSecuritycashAccount();
    const portfolioId = this.portfolio()?.idPortfolio;
    if (accountId == null || portfolioId == null) return EMPTY;
    const transactionsObservable: Observable<CashaccountTransactionPosition[]> =
      this.transactionService.getTransactionsWithBalanceForCashaccount(
        accountId,
        this.cashAccountTableInputFilter() ?? new CashAccountTableInputFilter()
      );
    const currencypairObservable: Observable<Currencypair[]> =
      this.currencypairService.getTransactionCurrencypairsByPortfolioId(portfolioId);
    return combineLatest([transactionsObservable, currencypairObservable]);
  }

  /**
   * Associates currency pairs with transaction positions and prepares data for display.
   * @param cashaccountTransactionPositions Array of cash account transaction positions
   * @param currencypairs Array of available currency pairs
   * @returns Enhanced transaction positions with currency pair information
   */
  private addCurrencypairToCashaccountTransactionPosition(
    cashaccountTransactionPositions: CashaccountTransactionPosition[],
    currencypairs: Currencypair[]
  ): CashaccountTransactionPosition[] {
    const currencypairMap: Map<number, Currencypair> = new Map();
    currencypairs.forEach((currencypair) => {
      if (currencypair.idSecuritycurrency != null) currencypairMap.set(currencypair.idSecuritycurrency, currencypair);
    });
    for (const cashaccountTransactionPosition of cashaccountTransactionPositions) {
      cashaccountTransactionPosition.idTransaction = cashaccountTransactionPosition.transaction.idTransaction;
      if (cashaccountTransactionPosition.transaction.idCurrencypair != null) {
        cashaccountTransactionPosition.transaction.currencypair = currencypairMap.get(
          cashaccountTransactionPosition.transaction.idCurrencypair
        );
      }
    }
    this.createTranslatedValueStoreAndFilterField(cashaccountTransactionPositions);
    return cashaccountTransactionPositions;
  }
}

/**
 * Filter criteria class for limiting cash account table transactions by type and year.
 */
export class CashAccountTableInputFilter {
  /**
   * Creates an instance of CashAccountTableInputFilter.
   * @param transactionTypes Array of transaction types to include in the filter
   * @param year Specific year to filter transactions, 0 for all years
   */
  constructor(
    public transactionTypes: TransactionType[] = [],
    public year: number = 0
  ) {}
}
