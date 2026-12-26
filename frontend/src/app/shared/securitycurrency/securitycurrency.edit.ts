import { requireFieldName, requireFormControl } from '../../lib/dynamic-form/models/form-control-access';
import { afterNextRender, DestroyRef, Directive, inject, Injector, output, viewChild, input } from '@angular/core';
import { DynamicFormComponent } from '../../lib/dynamic-form/containers/dynamic-form/dynamic-form.component';
import { FieldConfig } from '../../lib/dynamic-form/models/field.config';
import { FeedIdentifier, FeedSupport, IFeedConnector } from './ifeed.connector';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import { ProcessedAction } from '../../lib/types/processed.action';
import { TranslateService } from '@ngx-translate/core';
import { MonoTypeOperatorFunction, Subscription } from 'rxjs';
import { untilSessionEnds } from '../../lib/edit/dialog.session';
import { Validators } from '@angular/forms';
import { FormBase } from '../../lib/edit/form.base';
import { AuditHelper } from '../../lib/helper/audit.helper';
import type { ProposeChangeEntityWithEntity } from '../../lib/proposechange/model/propose.change.entity.whit.entity';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import { Security } from '../../entities/security';
import { Securitycurrency } from '../../entities/securitycurrency';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { SelectOptionsHelper } from '../../lib/helper/select.options.helper';
import { FormHelper } from '../../lib/dynamic-form/components/FormHelper';
import { AppHelper } from '../../lib/helper/app.helper';
import { requireInitialized } from '../../lib/helper/required-state';

@Directive()
export abstract class SecuritycurrencyEdit extends FormBase {
  public translateService: TranslateService = inject(TranslateService);
  public gps: GlobalparameterService = inject(GlobalparameterService);

  protected readonly destroyRef = inject(DestroyRef);
  protected readonly injector = inject(Injector);
  private dialogSession = new Subscription();
  // Input from parent component
  readonly securityCurrencypairCallParam = input<Security | Securitycurrency | null>();
  readonly proposeChangeEntityWithEntity = input<ProposeChangeEntityWithEntity>();
  // Access child components
  readonly dynamicForm = viewChild.required(DynamicFormComponent);
  // Output for parent view
  readonly closeDialog = output<ProcessedActionData>();
  connectorSubscribe: { [fieldName: string]: Subscription | null } = {};
  private initializedFeedPriceConnectors?: IFeedConnector[];

  get feedPriceConnectors(): IFeedConnector[] {
    return requireInitialized(this.initializedFeedPriceConnectors, 'SecuritycurrencyEdit.feedPriceConnectors');
  }

  set feedPriceConnectors(value: IFeedConnector[]) {
    this.initializedFeedPriceConnectors = value;
  }
  protected readonly ID_CONNECTOR_HISTORY = 'idConnectorHistory';
  protected readonly ID_CONNECTOR_INTRA = 'idConnectorIntra';
  private initializedConnectorPriceFieldConfig?: FieldConfig[];

  protected get connectorPriceFieldConfig(): FieldConfig[] {
    return requireInitialized(
      this.initializedConnectorPriceFieldConfig,
      'SecuritycurrencyEdit.connectorPriceFieldConfig'
    );
  }

  protected set connectorPriceFieldConfig(value: FieldConfig[]) {
    this.initializedConnectorPriceFieldConfig = value;
  }
  /**
   * Generic help text of every connector selection, captured before the first selection replaces it with the help of the
   * chosen connector. Keyed by field name, it is restored when no connector is selected or the selected one ships no help.
   */
  private readonly connectorHelpFallback: { [fieldName: string]: string | undefined } = {};

  /** Values of the GTNet send options before a connector that does not allow sending locked them, by field name */
  private lockedGtNetSendValues: { [fieldName: string]: boolean | null } = {};

  // connectorFieldConfig: FieldConfig[];

  constructor() {
    super();
    this.destroyRef.onDestroy(() => this.dialogSession.unsubscribe());
  }

  public onShow(event: unknown): void {
    this.dialogSession.unsubscribe();
    this.dialogSession = new Subscription();
    const render = afterNextRender(() => this.loadHelperData(), { injector: this.injector });
    this.dialogSession.add(() => render.destroy());
  }

  public hideVisibleFeedConnectorsFields(
    connectorFieldConfig: FieldConfig[],
    hideConnector: boolean,
    feedIdentifier: FeedIdentifier | null
  ): void {
    const idFieldConfigurations = connectorFieldConfig.filter((field) => field.field?.startsWith('id'));
    const urlFieldConfigurations = connectorFieldConfig.filter((field) => field.field?.startsWith('url'));
    if (hideConnector) {
      idFieldConfigurations.forEach((cfc) => {
        const name = requireFieldName(cfc);
        this.connectorSubscribe[name]?.unsubscribe();
        this.connectorSubscribe[name] = null;
      });
    } else {
      this.valueChangedOnFeedConnectors(idFieldConfigurations, urlFieldConfigurations, feedIdentifier);
    }
    FormHelper.hideVisibleFieldConfigs(hideConnector, connectorFieldConfig);
  }

  onHide(event: unknown): void {
    this.dialogSession.unsubscribe();
    this.closeDialog.emit(new ProcessedActionData(ProcessedAction.NO_CHANGE));
  }

  /** Ends requests and control subscriptions when this opening closes or the component is destroyed. */
  protected untilDialogClosed<T>(): MonoTypeOperatorFunction<T> {
    return untilSessionEnds<T>(this.dialogSession);
  }

  /** Registers cleanup for helpers which own subscriptions outside the component. */
  protected onDialogClosed(cleanup: () => void): void {
    this.dialogSession.add(cleanup);
  }

  protected abstract loadHelperData(): void;

  protected prepareFeedConnectors(feedConnectors: IFeedConnector[], isCurrency: boolean): void {
    this.feedPriceConnectors = feedConnectors;
    this.feedConnectorsCreateValueKeyHtmlSelectOptions(
      this.configObject[this.ID_CONNECTOR_HISTORY],
      FeedSupport.FS_HISTORY,
      isCurrency
    );
    this.feedConnectorsCreateValueKeyHtmlSelectOptions(
      this.configObject[this.ID_CONNECTOR_INTRA],
      FeedSupport.FS_INTRA,
      isCurrency
    );
  }

  /**
   * Enables the form, transfers an existing instrument or proposal and focuses the given control. The dialog owns this
   * initial focus, so its p-dialog sets [focusOnShow]="false": Optimus' delayed focus of the first focusable element
   * would otherwise blur the field again, mark it touched and show "required" before the user typed anything.
   */
  protected prepareExistingSecuritycurrency(focusControl: FieldConfig): void {
    this.dynamicForm().setDefaultValuesAndEnableSubmit();
    AuditHelper.transferToFormAndChangeButtonForProposaleEdit(
      this.gps,
      this.securityCurrencypairCallParam(),
      this.dynamicForm(),
      this.proposeChangeEntityWithEntity()
    );
    // The transfer may have locked an option before its stored value arrived; remember the stored values instead.
    this.lockedGtNetSendValues = {};
    this.lockGtNetSendByConnector();
    focusControl.elementRef?.nativeElement?.focus();
  }

  protected disableEnableFeedUrlExtended(
    urlExtended: FieldConfig,
    feedIdentifiers: string[],
    feedIdentifier: FeedIdentifier | null
  ): void {
    AppHelper.invisibleAndHide(
      urlExtended,
      feedIdentifier != null && feedIdentifiers.indexOf(FeedIdentifier[feedIdentifier]) >= 0
    );

    DynamicFieldHelper.resetValidator(
      urlExtended,
      urlExtended.invisible ? null : [Validators.required],
      urlExtended.invisible ? null : [DynamicFieldHelper.RULE_REQUIRED_TOUCHED]
    );
  }

  /**
   * Wires every connector selection to its url extension field. The help text of the chosen connector is put on the
   * selection itself and not on the url extension, because the latter is hidden for every connector which does not
   * require a url extension - its help would be unreachable.
   *
   * In a case of editing a currency pair some input fields are disabled.
   *
   * @param connectorIdConfigs Fields of connector Id
   * @param urlExtends Field of url extends
   * @param feedIdentifier Identifier which marks a connector as not requiring a url extension
   */
  private valueChangedOnFeedConnectors(
    connectorIdConfigs: FieldConfig[],
    urlExtends: FieldConfig[],
    feedIdentifier: FeedIdentifier | null
  ): void {
    for (let i = 0; i < connectorIdConfigs.length; i++) {
      const connectorConfig = connectorIdConfigs[i];
      const name = requireFieldName(connectorConfig);
      this.connectorSubscribe[name]?.unsubscribe();
      // Only the very first pass sees the generic text, later passes would capture a connector help text.
      this.connectorHelpFallback[name] ??= connectorConfig.labelHelpText;
      this.connectorSubscribe[name] = requireFormControl(connectorConfig)
        .valueChanges.pipe(this.untilDialogClosed())
        .subscribe((connector) => {
          const foundConnector = this.feedPriceConnectors.find((fc) => fc.id === connector);
          if (foundConnector) {
            connectorConfig.labelHelpText =
              (this.ID_CONNECTOR_HISTORY === connectorConfig.field
                ? foundConnector.description?.historicalDescription
                : foundConnector.description?.intraDescription) || this.connectorHelpFallback[name];
            if (
              this.ID_CONNECTOR_INTRA === connectorConfig.field &&
              foundConnector.securitycurrencyFeedSupport[FeedSupport[FeedSupport.FS_INTRA]]
            ) {
              this.disableEnableFeedUrlExtended(
                urlExtends[i],
                foundConnector.securitycurrencyFeedSupport[FeedSupport[FeedSupport.FS_INTRA]],
                feedIdentifier
              );
            } else if (
              this.ID_CONNECTOR_HISTORY === connectorConfig.field &&
              foundConnector.securitycurrencyFeedSupport[FeedSupport[FeedSupport.FS_HISTORY]]
            ) {
              this.disableEnableFeedUrlExtended(
                urlExtends[i],
                foundConnector.securitycurrencyFeedSupport[FeedSupport[FeedSupport.FS_HISTORY]],
                feedIdentifier
              );
            } else if (foundConnector.securitycurrencyFeedSupport[FeedSupport[FeedSupport.FS_DIVIDEND]]) {
              this.disableEnableFeedUrlExtended(
                urlExtends[i],
                foundConnector.securitycurrencyFeedSupport[FeedSupport[FeedSupport.FS_DIVIDEND]],
                FeedIdentifier.DIVIDEND
              );
            } else if (foundConnector.securitycurrencyFeedSupport[FeedSupport[FeedSupport.FS_SPLIT]]) {
              this.disableEnableFeedUrlExtended(
                urlExtends[i],
                foundConnector.securitycurrencyFeedSupport[FeedSupport[FeedSupport.FS_SPLIT]],
                FeedIdentifier.SPLIT
              );
            }
          } else {
            // No connector is chosen
            connectorConfig.labelHelpText = this.connectorHelpFallback[name];
            AppHelper.disableAndHideInput(urlExtends[i]);
          }
          if (connectorConfig.labelShowText) {
            connectorConfig.labelShowText = connectorConfig.labelHelpText;
          }
          this.lockGtNetSendByConnector();
        });
    }
  }

  /**
   * Switches both GTNet send options off and locks them while the history or the last price comes from a connector whose
   * prices must not be sent. The options become editable again with their previous values once no such connector is
   * chosen. Without GTNet the form has no send options.
   */
  private lockGtNetSendByConnector(): void {
    const chosen = [this.ID_CONNECTOR_HISTORY, this.ID_CONNECTOR_INTRA].map(
      (name) => this.configObject[name]?.formControl?.value
    );
    const locked = this.feedPriceConnectors.some((fc) => !fc.gtNetSendAllowed && chosen.includes(fc.id));
    for (const name of ['gtNetHistoricalSend', 'gtNetLastpriceSend']) {
      const control = this.configObject[name]?.formControl;
      if (!control) continue;
      if (locked) {
        if (!(name in this.lockedGtNetSendValues)) this.lockedGtNetSendValues[name] = control.value;
        control.setValue(false);
        control.disable({ emitEvent: false });
      } else if (name in this.lockedGtNetSendValues) {
        control.setValue(this.lockedGtNetSendValues[name]);
        delete this.lockedGtNetSendValues[name];
        control.enable({ emitEvent: false });
      }
    }
  }

  private feedConnectorsCreateValueKeyHtmlSelectOptions(
    fieldConfig: FieldConfig,
    filterType: FeedSupport,
    isCurrency: boolean
  ): void {
    const historyProvider: IFeedConnector[] = this.feedPriceConnectors.filter(
      (feedConnector) =>
        !!feedConnector.securitycurrencyFeedSupport[FeedSupport[filterType]] &&
        this.checkCurrencySecurityProvider(feedConnector, filterType, isCurrency)
    );
    fieldConfig.valueKeyHtmlOptions = SelectOptionsHelper.createValueKeyHtmlSelectOptionsFromArray(
      'id',
      'readableName',
      historyProvider,
      !isCurrency
    );
  }

  private checkCurrencySecurityProvider(
    feedConnector: IFeedConnector,
    filterType: FeedSupport,
    isCurrency: boolean
  ): boolean {
    if (isCurrency) {
      return (
        feedConnector.securitycurrencyFeedSupport[FeedSupport[filterType]].indexOf(
          FeedIdentifier[FeedIdentifier.CURRENCY]
        ) >= 0 ||
        feedConnector.securitycurrencyFeedSupport[FeedSupport[filterType]].indexOf(
          FeedIdentifier[FeedIdentifier.CURRENCY_URL]
        ) >= 0
      );
    } else {
      return (
        feedConnector.securitycurrencyFeedSupport[FeedSupport[filterType]].indexOf(
          FeedIdentifier[FeedIdentifier.SECURITY]
        ) >= 0 ||
        feedConnector.securitycurrencyFeedSupport[FeedSupport[filterType]].indexOf(
          FeedIdentifier[FeedIdentifier.SECURITY_URL]
        ) >= 0
      );
    }
  }
}
