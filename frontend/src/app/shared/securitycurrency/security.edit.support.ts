import { GlobalGTSessionNames } from '../global.gt.session.names';
import { requireFormControl } from '../../lib/dynamic-form/models/form-control-access';
import { signal } from '@angular/core';
import { FieldConfig } from '../../lib/dynamic-form/models/field.config';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { Assetclass } from '../../entities/assetclass';
import { Helper } from '../../lib/helper/helper';
import { Subscription } from 'rxjs';
import { AssetclassType } from '../../shared/types/assetclass.type';
import { SpecialInvestmentInstruments } from '../../shared/types/special.investment.instruments';
import { FormHelper } from '../../lib/dynamic-form/components/FormHelper';
import { GroupItem, ValueKeyHtmlSelectOptions } from '../../lib/dynamic-form/models/value.key.html.select.options';
import { Stockexchange } from '../../entities/stockexchange';
import { TranslateService } from '@ngx-translate/core';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import { Security } from '../../entities/security';
import { AuditHelper } from '../../lib/helper/audit.helper';
import type { ProposeChangeEntityWithEntity } from '../../lib/proposechange/model/propose.change.entity.whit.entity';
import { DynamicFormComponent } from '../../lib/dynamic-form/containers/dynamic-form/dynamic-form.component';
import { BusinessHelper } from '../../shared/helper/business.helper';
import { ValidatorFn } from '@angular/forms';
import { ErrorMessageRules } from '../../lib/dynamic-form/error/error.message.rules';
import { AppSettings } from '../../shared/app.settings';
import { AppHelper } from '../../lib/helper/app.helper';
import { UDFMetadataHelper } from '../../lib/udfmeta/components/udf.metadata.helper';
import { BusinessSelectOptionsHelper } from './business.select.options.helper';
import { BaseSettings } from '../../lib/base.settings';
import { requireInitialized } from '../../lib/helper/required-state';

/**
 * Some definition of fields are shared between the different edit components of instruments. Those aee
 * static methods. Other members or methods can be shared thru an instance of this class.
 */
export class SecurityEditSupport {
  static readonly FIELD_HELP_CONNECTOR = 'FIELD_HELP_CONNECTOR';

  private static readonly HISTORY_SETTINGS = 'HISTORY_SETTINGS';
  private static readonly INTRA_SETTINGS = 'INTRA_SETTINGS';

  /**
   * Upper limit of the retry counters. The server counts past the configured limits when it also asks GTNet, and a lower
   * value than the stored one would make the form invalid, so that the instrument could no longer be saved.
   */
  private static readonly MAX_RETRY_COUNTER = 999;

  private static denominationValidation?: ValidatorFn[] | null;
  private static denominationErrors?: ErrorMessageRules[] | null;

  public readonly ID_CONNECTOR_DIVIDEND = 'idConnectorDividend';

  private initializedConnectorDividendConfig?: FieldConfig[];
  private initializedConnectorSplitConfig?: FieldConfig[];

  get connectorDividendConfig(): FieldConfig[] {
    return requireInitialized(this.initializedConnectorDividendConfig, 'SecurityEditSupport.connectorDividendConfig');
  }

  set connectorDividendConfig(value: FieldConfig[]) {
    this.initializedConnectorDividendConfig = value;
  }

  get connectorSplitConfig(): FieldConfig[] {
    return requireInitialized(this.initializedConnectorSplitConfig, 'SecurityEditSupport.connectorSplitConfig');
  }

  set connectorSplitConfig(value: FieldConfig[]) {
    this.initializedConnectorSplitConfig = value;
  }

  private readonly marketValue = signal(true);

  get hasMarketValue(): boolean {
    return this.marketValue();
  }

  set hasMarketValue(value: boolean) {
    this.marketValue.set(value);
  }

  private assetClassSubscribe?: Subscription;
  private activeFromDateSubscribe?: Subscription;
  private securitySubscribe?: Subscription;

  constructor(
    private translateService: TranslateService,
    private gps: GlobalparameterService,
    private callbackValueChanged: CallbackValueChanged | null
  ) {}

  static getSecurityBaseFieldDefinition(securityDerived: SecurityDerived, gps: GlobalparameterService): FieldConfig[] {
    const fc: FieldConfig[] = [];

    fc.push(
      DynamicFieldHelper.createFieldInputString('name', 'NAME_SECURITY', 80, true, {
        minLength: 2,
        fieldsetName: 'BASE_DATA'
      })
    );
    fc.push(
      DynamicFieldHelper.createFieldDropdownNumber('assetClass', AppSettings.ASSETCLASS.toUpperCase(), true, {
        dataproperty: 'assetClass.idAssetClass',
        fieldsetName: 'BASE_DATA',
        filter: true
      })
    );

    fc.push(
      DynamicFieldHelper.createFieldCheckbox('isTenantPrivate', 'PRIVATE_SECURITY', { fieldsetName: 'BASE_DATA' })
    );

    fc.push(
      DynamicFieldHelper.createFieldDropdownNumberHeqF(AppSettings.STOCKEXCHANGE.toLowerCase(), true, {
        dataproperty: 'stockexchange.idStockexchange',
        fieldsetName: 'BASE_DATA',
        filter: true
      })
    );

    if (securityDerived === SecurityDerived.Security) {
      fc.push(
        DynamicFieldHelper.createFieldInputStringVSHeqF('isin', 12, false, ['ISIN'], { fieldsetName: 'BASE_DATA' })
      );
      fc.push(
        DynamicFieldHelper.createFieldInputStringHeqF(
          'tickerSymbol',
          gps.getFieldSize(AppSettings.FIELD_SIZE_MAX_Security_Ticker_Symbol),
          false,
          {
            fieldsetName: 'BASE_DATA',
            upperCase: true,
            // The input limits typing only; a validator also catches a value taken over from a lookup
            minLength: 1
          }
        )
      );
      fc.push(
        DynamicFieldHelper.createFieldDropdownStringHeqF('issuerCountry', false, {
          fieldsetName: 'BASE_DATA',
          filter: true
        })
      );
    }

    fc.push(
      DynamicFieldHelper.createFieldSelectStringHeqF('currency', true, { inputWidth: 10, fieldsetName: 'BASE_DATA' })
    );

    if (securityDerived === SecurityDerived.Security) {
      const fieldConfig = DynamicFieldHelper.createFieldMinMaxNumberHeqF(
        DataType.NumericInteger,
        'denomination',
        true,
        1,
        1_000_000,
        { fieldsetName: 'BASE_DATA' }
      );
      fc.push(fieldConfig);
      this.denominationValidation = fieldConfig.validation;
      this.denominationErrors = fieldConfig.errors;
    }

    fc.push(
      DynamicFieldHelper.createFieldPcalendarHeqF(DataType.DateNumeric, 'activeFromDate', true, {
        fieldsetName: 'BASE_DATA',
        defaultValue: new Date(2000, 0, 3)
      })
    );

    fc.push(
      DynamicFieldHelper.createFieldPcalendarHeqF(DataType.DateNumeric, 'activeToDate', true, {
        fieldsetName: 'BASE_DATA',
        defaultValue: new Date(2099, 11, 31)
      })
    );

    fc.push(
      DynamicFieldHelper.createFieldSelectStringHeqF('distributionFrequency', true, { fieldsetName: 'BASE_DATA' })
    );

    if (securityDerived === SecurityDerived.Security) {
      // Only an ETF, a mutual fund or a pension fund has a fund class, hideShowSomeFields decides when it shows
      fc.push(DynamicFieldHelper.createFieldSelectStringHeqF('fundTaxClass', false, { fieldsetName: 'BASE_DATA' }));
    }

    fc.push(
      DynamicFieldHelper.createFieldMinMaxNumberHeqF(DataType.Numeric, 'leverageFactor', false, -9.99, 9.99, {
        fieldsetName: 'BASE_DATA',
        defaultValue: 1
      }),
      DynamicFieldHelper.createFieldTextareaInputStringHeqF('note', BaseSettings.FID_MAX_LETTERS, false, {
        fieldsetName: 'BASE_DATA'
      })
    );
    if (securityDerived === SecurityDerived.Security) {
      fc.push(
        DynamicFieldHelper.createFieldInputWebUrlHeqF(
          'stockexchangeLink',
          gps.getFieldSize(AppSettings.FIELD_SIZE_MAX_G_WEB_URL),
          false,
          { fieldsetName: 'BASE_DATA' }
        )
      );
      fc.push(
        DynamicFieldHelper.createFieldInputWebUrlHeqF(
          'productLink',
          gps.getFieldSize(AppSettings.FIELD_SIZE_MAX_G_WEB_URL),
          false,
          { fieldsetName: 'BASE_DATA' }
        )
      );
    }
    return fc;
  }

  private static setGTNetFields(
    fc: FieldConfig[],
    gps: GlobalparameterService,
    sendFieldName: string,
    recvFieldName: string,
    fieldsetName: string,
    hasExchangePeer: boolean
  ): void {
    if (gps.useGtnet()) {
      fc.push(
        DynamicFieldHelper.createFieldCheckboxHeqF(sendFieldName, {
          fieldsetName: fieldsetName,
          usedLayoutColumns: 6,
          defaultValue: hasExchangePeer
        })
      );
      fc.push(
        DynamicFieldHelper.createFieldCheckboxHeqF(recvFieldName, {
          fieldsetName: fieldsetName,
          usedLayoutColumns: 6,
          defaultValue: hasExchangePeer
        })
      );
    }
  }

  static getIntraHistoryFieldDefinition(securityDerived: SecurityDerived, gps: GlobalparameterService): FieldConfig[] {
    const fc: FieldConfig[] = [];
    if (securityDerived === SecurityDerived.Security || securityDerived === SecurityDerived.Currencypair) {
      this.setGTNetFields(
        fc,
        gps,
        'gtNetHistoricalSend',
        'gtNetHistoricalRecv',
        this.HISTORY_SETTINGS,
        sessionStorage.getItem(GlobalGTSessionNames.GT_NET_HAS_HISTORICAL_PEER) === 'true'
      );
      fc.push(
        DynamicFieldHelper.createFieldSelectString('idConnectorHistory', 'HISTORY_DATA_PROVIDER', false, {
          fieldsetName: this.HISTORY_SETTINGS,
          labelHelpText: SecurityEditSupport.FIELD_HELP_CONNECTOR
        })
      );
      fc.push(
        DynamicFieldHelper.createFieldInputStringHeqF('urlHistoryExtend', 254, false, {
          fieldsetName: this.HISTORY_SETTINGS
        })
      );
    }
    fc.push(
      DynamicFieldHelper.createFieldMinMaxNumberHeqF(
        DataType.Numeric,
        'retryHistoryLoad',
        true,
        0,
        SecurityEditSupport.MAX_RETRY_COUNTER,
        {
          defaultValue: 0,
          fieldsetName: this.HISTORY_SETTINGS
        }
      )
    );
    if (securityDerived === SecurityDerived.Security || securityDerived === SecurityDerived.Currencypair) {
      this.setGTNetFields(
        fc,
        gps,
        'gtNetLastpriceSend',
        'gtNetLastpriceRecv',
        this.INTRA_SETTINGS,
        sessionStorage.getItem(GlobalGTSessionNames.GT_NET_HAS_LASTPRICE_PEER) === 'true'
      );
      fc.push(
        DynamicFieldHelper.createFieldSelectString('idConnectorIntra', 'INTRA_DATA_PROVIDER', false, {
          fieldsetName: this.INTRA_SETTINGS,
          labelHelpText: SecurityEditSupport.FIELD_HELP_CONNECTOR
        })
      );
      fc.push(
        DynamicFieldHelper.createFieldInputStringHeqF('urlIntraExtend', 254, false, {
          fieldsetName: this.INTRA_SETTINGS
        })
      );
    }
    fc.push(
      DynamicFieldHelper.createFieldMinMaxNumberHeqF(
        DataType.Numeric,
        'retryIntraLoad',
        true,
        0,
        SecurityEditSupport.MAX_RETRY_COUNTER,
        {
          defaultValue: 0,
          fieldsetName: this.INTRA_SETTINGS
        }
      )
    );
    return fc;
  }

  public getDividendFieldDefinition(): FieldConfig[] {
    const fc: FieldConfig[] = [];
    fc.push(
      DynamicFieldHelper.createFieldSelectStringHeqF(this.ID_CONNECTOR_DIVIDEND, false, {
        fieldsetName: AppSettings.DIVIDEND_SETTINGS,
        labelHelpText: SecurityEditSupport.FIELD_HELP_CONNECTOR
      })
    );
    fc.push(
      DynamicFieldHelper.createFieldInputStringHeqF('urlDividendExtend', 254, false, {
        fieldsetName: AppSettings.DIVIDEND_SETTINGS
      })
    );
    fc.push(
      DynamicFieldHelper.createFieldSelectStringHeqF('dividendCurrency', false, {
        inputWidth: 10,
        fieldsetName: AppSettings.DIVIDEND_SETTINGS
      })
    );
    fc.push(
      DynamicFieldHelper.createFieldMinMaxNumberHeqF(
        DataType.Numeric,
        'retryDividendLoad',
        true,
        0,
        SecurityEditSupport.MAX_RETRY_COUNTER,
        {
          defaultValue: 0,
          fieldsetName: AppSettings.DIVIDEND_SETTINGS
        }
      )
    );
    return fc;
  }

  public getSplitDefinition(): FieldConfig[] {
    const fc: FieldConfig[] = [];
    fc.push(
      DynamicFieldHelper.createFieldSelectStringHeqF('idConnectorSplit', false, {
        fieldsetName: AppSettings.SPLIT_SETTINGS,
        labelHelpText: SecurityEditSupport.FIELD_HELP_CONNECTOR
      })
    );
    fc.push(
      DynamicFieldHelper.createFieldInputStringHeqF('urlSplitExtend', 254, false, {
        fieldsetName: AppSettings.SPLIT_SETTINGS
      })
    );
    fc.push(
      DynamicFieldHelper.createFieldMinMaxNumberHeqF(
        DataType.Numeric,
        'retrySplitLoad',
        true,
        0,
        SecurityEditSupport.MAX_RETRY_COUNTER,
        {
          defaultValue: 0,
          fieldsetName: AppSettings.SPLIT_SETTINGS
        }
      )
    );
    return fc;
  }

  assignLoadedValues(
    configObject: { [name: string]: FieldConfig },
    stockexchanges: Stockexchange[],
    vksoCurrency: ValueKeyHtmlSelectOptions[],
    assetclasses: Assetclass[]
  ): void {
    configObject.stockexchange.referencedDataObject = stockexchanges;
    this.setStockexchangeOptions(configObject, null);

    configObject.currency.valueKeyHtmlOptions = [new ValueKeyHtmlSelectOptions('', '')].concat(vksoCurrency);
    configObject.dividendCurrency &&
      (configObject.dividendCurrency.valueKeyHtmlOptions = [new ValueKeyHtmlSelectOptions('', '')].concat(
        vksoCurrency
      ));
    configObject.assetClass.referencedDataObject = assetclasses;
    this.removeFilterAssetclass(configObject);
  }

  /**
   * Builds the offered stock exchanges from the list kept on the field, every entry with the flag of its country. The
   * full list stays on referencedDataObject, only the offer is narrowed.
   *
   * An instrument for which prices were already recorded, or which was traded, may only move to a stock exchange of
   * its own kind, because that kind decides whether its prices live in the history quotes or in the periods entered by
   * the user. As long as nothing was recorded and nothing was traded every stock exchange is offered, so a wrongly
   * chosen one stays correctable.
   *
   * @param configObject the field configurations of the dialog
   * @param restrictToNoMarketValue null offers every stock exchange, true or false only those of that kind
   */
  setStockexchangeOptions(
    configObject: { [name: string]: FieldConfig },
    restrictToNoMarketValue: boolean | null | undefined
  ): void {
    const stockexchanges = <Stockexchange[]>configObject.stockexchange.referencedDataObject;
    const offered =
      restrictToNoMarketValue == null
        ? stockexchanges
        : stockexchanges.filter((stockexchange) => stockexchange.noMarketValue === restrictToNoMarketValue);
    configObject.stockexchange.groupItem = [new GroupItem('', '', '', null)].concat(
      offered
        .filter(
          (stockexchange): stockexchange is Stockexchange & { idStockexchange: number; name: string } =>
            stockexchange.idStockexchange != null && stockexchange.name != null
        )
        .map(
          (stockexchange) =>
            new GroupItem(
              stockexchange.idStockexchange,
              stockexchange.name,
              stockexchange.name,
              'fi fi-' + (stockexchange.countryCode ? stockexchange.countryCode.toLowerCase() : 'xx')
            )
        )
    );
  }

  /**
   * Checks whether the given stock exchange is among the ones currently offered by the dropdown. Used before a stock
   * exchange is set from the outside, such as by the GTNet lookup, because a value without a matching option would
   * leave the dropdown empty.
   *
   * @param configObject     the field configurations of the dialog
   * @param idStockexchange  the stock exchange to check
   * @return true when the stock exchange can be selected
   */
  isStockexchangeOffered(configObject: { [name: string]: FieldConfig }, idStockexchange: number): boolean {
    return configObject.stockexchange.groupItem?.some((groupItem) => groupItem.key === idStockexchange) ?? false;
  }

  removeFilterAssetclass(configObject: { [name: string]: FieldConfig }): void {
    configObject.assetClass.groupItem = BusinessSelectOptionsHelper.assetclassCreateGroupItems(
      this.gps,
      this.translateService,
      configObject.assetClass.referencedDataObject
    );
  }

  filterAssetclasses(configObject: { [name: string]: FieldConfig }, assetclassType: AssetclassType): void {
    configObject.assetClass.groupItem = BusinessSelectOptionsHelper.assetclassCreateGroupItems(
      this.gps,
      this.translateService,
      (<Assetclass[]>configObject.assetClass.referencedDataObject).filter(
        (assetclass) => assetclass.categoryType === AssetclassType[assetclassType]
      )
    );
  }

  registerValueOnChanged(securityDerived: SecurityDerived, configObject: { [name: string]: FieldConfig }): void {
    this.destroy();
    this.valueChangedOnAssetClass(securityDerived, configObject);
    this.valueChangedOnaActiveFromDate(configObject);
    !requireFormControl(configObject.isTenantPrivate).disabled &&
      this.valueChangedOnPrivateSecurity(securityDerived, configObject);
  }

  valueChangedOnAssetClass(securityDerived: SecurityDerived, configObject: { [name: string]: FieldConfig }): void {
    this.assetClassSubscribe = requireFormControl(configObject.assetClass).valueChanges.subscribe(
      (idAssetclass: number) => {
        const assetClass = this.disableEnableFieldsOnAssetclass(securityDerived, configObject, idAssetclass);
        this.callbackValueChanged?.valueChangedOnAssetClassExtend(assetClass);
      }
    );
  }

  disableEnableFieldsOnAssetclass(
    securityDerived: SecurityDerived,
    configObject: { [name: string]: FieldConfig },
    idAssetclass: number
  ): Assetclass | undefined {
    let assetClass: Assetclass | undefined;
    if (idAssetclass) {
      assetClass = Helper.getReferencedDataObject(configObject.assetClass, null);
      this.enableDisableDenomination(configObject, assetClass, this.hasMarketValue);
      if (assetClass) this.hideShowSomeFields(securityDerived, configObject, assetClass);
    }
    return assetClass;
  }

  public enableDisableDenominationStockexchangeAssetclass(configObject: { [name: string]: FieldConfig }): void {
    const assetClass = Helper.getReferencedDataObject(configObject.assetClass, null);
    this.enableDisableDenomination(configObject, assetClass, this.hasMarketValue);
  }

  valueChangedOnaActiveFromDate(configObject: { [name: string]: FieldConfig }): void {
    this.activeFromDateSubscribe = requireFormControl(configObject.activeFromDate).valueChanges.subscribe(
      (activeFromDate: Date) => {
        if (activeFromDate) {
          const calendar = configObject.activeToDate.calendarConfig;
          if (!calendar) throw new Error('The activeToDate field requires its calendar configuration.');
          calendar.minDate = new Date(activeFromDate.getTime() + 86400000);
          if (
            requireFormControl(configObject.activeToDate).value &&
            requireFormControl(configObject.activeToDate).value.getTime() < calendar.minDate.getTime()
          ) {
            requireFormControl(configObject.activeToDate).setValue(null);
          }
        }
      }
    );
  }

  /**
   * Private security has no ISIN, ticker symbol and can not be short
   */
  valueChangedOnPrivateSecurity(securityDerived: SecurityDerived, configObject: { [name: string]: FieldConfig }): void {
    this.securitySubscribe = requireFormControl(configObject.isTenantPrivate).valueChanges.subscribe((isPrivate) =>
      this.setPrivatePaper(securityDerived, isPrivate, configObject)
    );
  }

  setPrivatePaper(
    securityDerived: SecurityDerived,
    isPrivate: boolean | null | undefined,
    configObject: {
      [name: string]: FieldConfig;
    }
  ): void {
    if (isPrivate != null) {
      FormHelper.hideVisibleFieldConfigs(
        this.isHideIsinAndTicker(configObject),
        this.getIsinTickerLeverageFields(securityDerived, configObject)
      );
    }
  }

  prepareForSave(
    proposeChangeEntityWithEntity: ProposeChangeEntityWithEntity | null | undefined,
    existingSecurity: Security | null | undefined,
    dynamicForm: DynamicFormComponent,
    value: { [name: string]: any }
  ): Security {
    const security: Security = new Security();
    if (existingSecurity) {
      Object.assign(security, existingSecurity);
    }
    UDFMetadataHelper.removeUDFPropertiesFromObject(security);
    AuditHelper.copyProposeChangeEntityToEntityAfterEdit(dynamicForm, security, proposeChangeEntityWithEntity);
    dynamicForm.cleanMaskAndTransferValuesToBusinessObject(security);

    security.idTenantPrivate = value.isTenantPrivate ? this.gps.getIdTenant() : null;
    // The empty option stands for not classified
    security.fundTaxClass = security.fundTaxClass || null;
    return security;
  }

  destroy(): void {
    this.assetClassSubscribe?.unsubscribe();
    this.activeFromDateSubscribe?.unsubscribe();
    this.securitySubscribe?.unsubscribe();
  }

  private getIsinTickerLeverageFields(
    securityDerived: SecurityDerived,
    configObject: { [name: string]: FieldConfig }
  ): FieldConfig[] {
    const fieldConfigs: FieldConfig[] = [];
    if (securityDerived === SecurityDerived.Security) {
      !this.getIsCFDByConfigObject(configObject) && fieldConfigs.push(configObject.tickerSymbol);
      fieldConfigs.push(configObject.isin);
    }
    return fieldConfigs;
  }

  /**
   * Only fixed income and similar can have denomination property.
   */
  private enableDisableDenomination(
    configObject: { [name: string]: FieldConfig },
    assetClass: Assetclass | undefined,
    hasMarkedPrice: boolean
  ): void {
    if (configObject.denomination) {
      const hsd = BusinessHelper.hasSecurityDenomination(assetClass, hasMarkedPrice);
      AppHelper.invisibleAndHide(configObject.denomination, !hsd);
      DynamicFieldHelper.resetValidator(
        configObject.denomination,
        hsd ? SecurityEditSupport.denominationValidation : null,
        hsd ? SecurityEditSupport.denominationErrors : null
      );
    }
  }

  private hideShowSomeFields(
    securityDerived: SecurityDerived,
    configObject: { [name: string]: FieldConfig },
    assetClass: Assetclass
  ): void {
    FormHelper.hideVisibleFieldConfigs(
      this.isHideIsinAndTicker(configObject),
      this.getIsinTickerLeverageFields(securityDerived, configObject)
    );
    FormHelper.hideVisibleFieldConfigs(
      assetClass.specialInvestmentInstrument !== SpecialInvestmentInstruments[SpecialInvestmentInstruments.ETF] &&
        assetClass.specialInvestmentInstrument !==
          SpecialInvestmentInstruments[SpecialInvestmentInstruments.ISSUER_RISK_PRODUCT],
      [configObject.leverageFactor]
    );
    if (configObject.fundTaxClass) {
      const instrument = assetClass.specialInvestmentInstrument;
      FormHelper.hideVisibleFieldConfigs(
        instrument !== SpecialInvestmentInstruments[SpecialInvestmentInstruments.ETF] &&
          instrument !== SpecialInvestmentInstruments[SpecialInvestmentInstruments.MUTUAL_FUND] &&
          instrument !== SpecialInvestmentInstruments[SpecialInvestmentInstruments.PENSION_FUNDS],
        [configObject.fundTaxClass]
      );
    }
  }

  private isHideIsinAndTicker(configObject: { [name: string]: FieldConfig }): boolean {
    return this.getIsCFDByConfigObject(configObject) || requireFormControl(configObject.isTenantPrivate).value;
  }

  private getIsCFDByConfigObject(configObject: { [name: string]: FieldConfig }): boolean {
    const assetClass: Assetclass = Helper.getReferencedDataObject(configObject.assetClass, null);
    return (
      assetClass &&
      assetClass.specialInvestmentInstrument === SpecialInvestmentInstruments[SpecialInvestmentInstruments.CFD]
    );
  }
}

export enum SecurityDerived {
  Security,
  Currencypair,
  Derived
}

export interface CallbackValueChanged {
  valueChangedOnAssetClassExtend(assetClass: Assetclass | undefined): void;
}
