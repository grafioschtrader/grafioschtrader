import { TransactionContextMenu } from './transaction.context.menu';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { ColumnConfig, TranslateValue } from '../../lib/datashowbase/column.config';
import { TransactionSecurityOptionalParam } from '../model/transaction.security.optional.param';
import { AppSettings } from '../../shared/app.settings';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';

/**
 * Utility class that provides standardized field definitions for transaction security tables and tree views.
 * Centralizes the configuration of column layouts, data types, and display options for transaction-related
 * data grids across different components. Handles both regular and margin instrument transactions with
 * conditional column visibility based on tenant context and optional parameters.
 */
export class TransactionSecurityFieldDefinition {
  /**
   * Row path to the currency of the security. It only resolves on rows whose transaction still carries its security;
   * the transaction list of a single security arrives without it, so {@link applySecurityCurrency} sets the fallback.
   */
  private static readonly SECURITY_CURRENCY_PATH = 'transaction.security.currency';

  /**
   * Creates and configures standard column definitions for transaction security displays.
   * Adds columns for transaction details including dates, amounts, costs, and gains/losses.
   * Supports conditional column display based on margin instrument type and optional parameters. Every column except
   * the date can be hidden by the user, provided the table offers the column visibility dialog; the margin tree table
   * does not and always shows all columns.
   *
   * @param tcm The transaction context menu object that will receive the column definitions
   * @param idTenant The tenant identifier, determines whether tenant-specific columns are shown
   * @param isMarginInstrument Whether this configuration is for margin-based instruments
   * @param tsop Array of optional parameters controlling additional column visibility
   * @returns Array of currency-related column configurations for main currency display
   */
  static getFieldDefinition(
    tcm: TransactionContextMenu,
    idTenant: number | undefined,
    isMarginInstrument: boolean,
    tsop: TransactionSecurityOptionalParam[] | undefined,
    gps: GlobalparameterService
  ): ColumnConfig[] {
    const currencyColumnConfigMC: ColumnConfig[] = [];
    tcm.addColumn(DataType.DateString, 'transaction.transactionTime', 'DATE', true, false, { width: 100 });
    if (idTenant) {
      tcm.addColumn(DataType.String, 'transaction.cashaccount.name', AppSettings.CASHACCOUNT.toUpperCase(), true, true);
    }
    tcm.addColumnFeqH(DataType.String, 'transaction.transactionType', true, true, {
      translateValues: TranslateValue.NORMAL
    });
    tcm.addColumn(DataType.Numeric, 'transaction.units', 'QUANTITY', true, true);
    if (isMarginInstrument) {
      tcm.addColumn(DataType.Numeric, 'transaction.assetInvestmentValue2', 'VALUE_PER_POINT', true, true);
    }
    tcm.addColumn(DataType.Numeric, 'transaction.quotation', 'QUOTATION_DIV', true, true, {
      unitPrice: true,
      maxFractionDigits: gps.getMaxFractionDigits()
    });
    tcm.addColumnFeqH(DataType.Numeric, 'transaction.taxCost', true, true, {
      width: 75,
      currencyPrecisionField: TransactionSecurityFieldDefinition.SECURITY_CURRENCY_PATH
    });
    tcm.addColumnFeqH(DataType.Numeric, 'transaction.transactionCost', true, true, {
      width: 75,
      currencyPrecisionField: TransactionSecurityFieldDefinition.SECURITY_CURRENCY_PATH
    });
    if (tsop && tsop.indexOf(TransactionSecurityOptionalParam.SHOW_TAXABLE_COLUMN) >= 0) {
      tcm.addColumnFeqH(DataType.Boolean, 'transaction.taxableInterest', true, true, { templateName: 'check' });
    }
    tcm.addColumnFeqH(DataType.Numeric, 'holdingsSplitAdjusted', true, true, { width: 75 });
    tcm.addColumnFeqH(DataType.Numeric, 'transaction.cashaccountAmount', true, true, {
      width: 80,
      currencyPrecisionField: 'transaction.cashaccount.currency'
    });
    if (!isMarginInstrument) {
      // The backend leaves it out for a margin instrument, whose list is grouped by position rather than by time.
      currencyColumnConfigMC.push(
        tcm.addColumn(DataType.Numeric, 'gainLossCumulativeMC', 'GAIN_LOSS_CUMULATIVE', true, true, {
          width: 80,
          gainLossColor: true
        })
      );
    }
    tcm.addColumn(DataType.Numeric, 'transactionGainLoss', 'GAIN', true, true, {
      currencyPrecisionField: TransactionSecurityFieldDefinition.SECURITY_CURRENCY_PATH,
      cellTooltipFN: tcm.gainCellTooltip
    });
    tcm.addColumn(DataType.Numeric, 'transactionGainLossPercentage', 'GAIN_PERCENTAGE', true, true);
    tcm.addColumn(DataType.Numeric, 'transactionExchangeRate', 'EXCHANGE_RATE', true, true, {
      maxFractionDigits: gps.getMaxFractionDigits()
    });
    currencyColumnConfigMC.push(
      tcm.addColumn(DataType.Numeric, 'transactionGainLossMC', 'GAIN', true, true, { gainLossColor: true })
    );
    currencyColumnConfigMC.push(
      tcm.addColumn(DataType.Numeric, 'transactionGainLossCurrencyMC', 'GAIN_LOSS_CURRENCY', true, true, {
        gainLossColor: true
      })
    );
    tcm.fields.filter((cc) => cc.dataType === DataType.Numeric).map((cc) => (cc.templateName = 'greenRed'));
    tcm.prepareTableAndTranslate();
    return currencyColumnConfigMC;
  }

  /**
   * Formats the amounts in security currency with the precision of that currency. The backend removes the security
   * from every transaction of the list to keep the payload small, so the row path of these columns does not resolve
   * and the currency of the position summary is set as the column's fixed currency instead.
   *
   * @param fields The column definitions created by {@link getFieldDefinition}
   * @param securityCurrency The currency of the security whose transactions are shown
   */
  static applySecurityCurrency(fields: ColumnConfig[], securityCurrency: string | null | undefined): void {
    fields
      .filter((cc) => cc.currencyPrecisionField === TransactionSecurityFieldDefinition.SECURITY_CURRENCY_PATH)
      .forEach((cc) => (cc.fixedCurrency = securityCurrency ?? undefined));
  }
}
