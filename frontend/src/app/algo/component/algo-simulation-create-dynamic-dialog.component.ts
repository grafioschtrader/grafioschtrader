import { DestroyRef, inject, afterNextRender, Injector, signal, Component, OnInit } from '@angular/core';
import { Subscription } from 'rxjs';
import { DynamicFieldModelHelper } from '../../lib/helper/dynamic.field.model.helper';
import { FieldConfig } from '../../lib/dynamic-form/models/field.config';
import { FormsModule } from '@angular/forms';
import { TranslateModule } from '@ngx-translate/core';
import { SimpleDynamicFormBase } from '../../lib/edit/simple.dynamic.form.base';
import { TenantService } from '../../tenant/service/tenant.service';
import { requireAlgoNodeId } from '../model/algo.top.asset.security';
import { AlgoTop } from '../model/algo.top';
import { Cashaccount } from '../../entities/cashaccount';
import moment from 'moment';
import {
  SimulationTenantCreateDTO,
  SimulationInitializationMode,
  SimulationPreviewDto,
  SimulationTenantInfo
} from '../model/simulation.tenant';
import { AppHelper } from '../../lib/helper/app.helper';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppSettings } from '../../shared/app.settings';
import { BaseSettings } from '../../lib/base.settings';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { HelpIds } from '../../lib/help/help.ids';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { ProcessedAction } from '../../lib/types/processed.action';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import { CallParam } from '../../shared/maintree/types/dialog.visible';
import { DYNAMIC_FORM_IMPORTS } from '../../lib/dynamic-form/dynamic-form.imports';

/**
 * Dialog for creating a simulation tenant from an AlgoTop strategy.
 * Collects the immutable opening date and mode, with manual balances or liquidation assignments. The first submit
 * shows the server's preview of the accounts and balances, including settlement accounts added for custody fees and
 * warnings; the second submit of the unchanged request creates the environment. Opened with the definition of an
 * existing environment (`parentObject.definition` and `parentObject.simulation`) it changes that environment instead;
 * after a replay only its name.
 * Cash accounts are pre-loaded and passed via callParam.parentObject.cashAccounts.
 */
@Component({
  template: `
    @if (replayed) {
      <p class="alert alert-info alert-dialog-wrap">{{ 'SIMULATION_EDIT_REPLAYED_HINT' | translate }}</p>
    }
    @if (creationAvailableFrom(); as creationAvailableFromValue) {
      <p role="alert" class="alert alert-warning alert-dialog-wrap">
        {{ 'SIMULATION_PORTFOLIO_WAIT' | translate: { date: creationAvailableFromValue } }}
      </p>
    }
    @if (dataNotes().length) {
      <div class="alert alert-warning alert-dialog-wrap">
        @for (note of dataNotes(); track note) {
          <div>{{ note }}</div>
        }
      </div>
    }
    @if (manualCash()) {
      <p class="alert-dialog-wrap">{{ 'SIMULATION_MANUAL_CASH_HINT' | translate }}</p>
    }
    <dynamic-form
      [config]="config"
      [formConfig]="formConfig"
      [translateService]="translateService"
      #form="dynamicForm"
      (submitBt)="submit($event)" />
    @if (preview(); as previewValue) {
      <p>{{ 'SIMULATION_PREVIEW_HELP' | translate }}</p>
      @for (error of previewValue.errors; track error) {
        <p role="alert">{{ error }}</p>
      }
      @if (previewValue.warnings.length) {
        <div role="alert" class="alert alert-warning alert-dialog-wrap">
          @for (warning of previewValue.warnings; track warning) {
            <div>{{ warning }}</div>
          }
        </div>
      }
      <table class="table">
        <thead>
          <tr>
            <th>{{ 'CASHACCOUNT' | translate }}</th>
            <th>{{ 'CURRENCY' | translate }}</th>
            <th>{{ 'BALANCE' | translate }}</th>
          </tr>
        </thead>
        <tbody>
          @for (account of previewValue.accounts; track account.idCashaccount) {
            <tr>
              <td>
                {{ account.name }}
                @if (account.settlesCustodyOf; as owner) {
                  <div class="text-muted">
                    <small>{{ 'SIMULATION_SETTLES_CUSTODY_OF' | translate: { name: owner } }}</small>
                  </div>
                }
              </td>
              <td>{{ account.currency }}</td>
              <td>{{ getBalance(account) }}</td>
            </tr>
          }
        </tbody>
      </table>
      @for (position of previewValue.unresolvedPositions; track position.positionKey) {
        <label [attr.for]="'destination_' + position.positionKey">
          {{ position.securityName }} / {{ position.securityaccountName }} ({{ position.currency }})
        </label>
        <select [id]="'destination_' + position.positionKey" [(ngModel)]="assignments[position.positionKey]">
          <option [ngValue]="undefined">{{ 'SIMULATION_CHOOSE_DESTINATION' | translate }}</option>
          @for (account of cashAccounts; track account.idSecuritycashAccount) {
            <option [ngValue]="account.idSecuritycashAccount">{{ account.name }} ({{ account.currency }})</option>
          }
        </select>
      }
    }
  `,
  imports: [...DYNAMIC_FORM_IMPORTS, TranslateModule, FormsModule]
})
export class AlgoSimulationCreateDynamicDialogComponent extends SimpleDynamicFormBase implements OnInit {
  private tenantService: TenantService = inject(TenantService);

  private readonly pendingReads = new Map<string, Subscription>();
  private readonly cleanupReads = inject(DestroyRef).onDestroy(() =>
    this.pendingReads.forEach((request) => request.unsubscribe())
  );
  private replaceAlgoRequest(key: string): Subscription {
    this.pendingReads.get(key)?.unsubscribe();
    const request = new Subscription();
    this.pendingReads.set(key, request);
    return request;
  }

  /** Read by MainTreeDynamicDialogs; the translated initialization-mode labels need more than the default 400px. */
  static readonly DIALOG_WIDTH = 600;
  private readonly injector = inject(Injector);

  readonly callParam: CallParam = this.dynamicDialogConfig.data.callParam;
  private readonly algoTop: AlgoTop = this.callParam.thisObject as AlgoTop;
  /** The definition of the environment being changed, keyed by the main tenant's cash accounts; null when creating. */
  private readonly definition: SimulationTenantCreateDTO | null =
    (this.callParam.parentObject as any)?.definition ?? null;
  /** The environment being changed; null when creating. */
  private readonly existing: SimulationTenantInfo | null = (this.callParam.parentObject as any)?.simulation ?? null;
  /** A replay was run on the environment being changed, so only its name can still be changed. */
  protected readonly replayed = !!this.existing?.replayed;
  cashAccounts: Cashaccount[] = [];
  readonly preview = signal<SimulationPreviewDto | undefined>(undefined);
  assignments: { [key: string]: number } = {};
  /** What the price data of the instruments allows, shown above the form. It never prevents a save. */
  readonly dataNotes = signal<string[]>([]);
  /** Localized first creation day when the fixed opening date is not yet a completed day. */
  readonly creationAvailableFrom = signal<string | undefined>(undefined);
  /** True while manual cash is chosen; only then are the balance fields and their explanation shown. */
  readonly manualCash = signal(false);
  private previewSignature?: string;
  /** Currency-aware formatting of the previewed opening balances, as required for every displayed value. */
  private readonly balanceField = ShowRecordConfigBase.createColumnConfig(
    DataType.Numeric,
    'balance',
    'BALANCE',
    true,
    true,
    { currencyPrecisionField: 'currency' }
  );

  constructor() {
    super(HelpIds.HELP_ALGO_TREE);
  }

  ngOnInit(): void {
    this.cashAccounts = (this.callParam.parentObject as any)?.cashAccounts || [];

    this.formConfig = AppHelper.getDefaultFormConfig(this.gps, 5, this.helpLink.bind(this));
    this.config = DynamicFieldModelHelper.createFieldsFromClassDescriptorInputAndShow(
      this.translateService,
      (this.callParam.parentObject as any).formDefinition,
      '',
      false
    ) as FieldConfig[];

    for (const ca of this.cashAccounts) {
      this.config.push(
        DynamicFieldHelper.createFieldInputNumber(
          `cashBalance_${ca.idSecuritycashAccount}`,
          `*${ca.name} (${ca.currency})`,
          false,
          AppSettings.FID_STANDARD_INTEGER_DIGITS,
          BaseSettings.FID_STANDARD_FRACTION_DIGITS,
          false
        )
      );
    }

    this.config.push(DynamicFieldHelper.createSubmitButton());
    this.configObject = TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config);
    const yesterday = new Date();
    yesterday.setDate(yesterday.getDate() - 1);
    this.configObject.simulationStartDate.calendarConfig = {
      ...this.configObject.simulationStartDate.calendarConfig,
      maxDate: yesterday
    };
    const fixedStartDate = this.algoTop.referenceDate
      ? moment(this.algoTop.referenceDate).add(1, 'day').startOf('day')
      : undefined;
    this.configObject.simulationStartDate.defaultValue = fixedStartDate?.toDate() ?? null;
    this.configObject.simulationStartDate.disabled = !!fixedStartDate || this.replayed;
    this.configObject.initializationMode.disabled = this.replayed;
    if (fixedStartDate && !fixedStartDate.isBefore(moment(), 'day')) {
      this.creationAvailableFrom.set(
        AppHelper.getDateByFormat(
          this.gps,
          fixedStartDate.clone().add(1, 'day').format(BaseSettings.FORMAT_DATE_SHORT_NATIVE)
        )
      );
      this.configObject.submit.disabled = true;
    }
    this.configObject.initializationMode.valueKeyHtmlOptions = Object.values(SimulationInitializationMode)
      .filter((mode) => !fixedStartDate || mode !== SimulationInitializationMode.MANUAL_CASH)
      .map((mode) => ({
        key: mode,
        disabled: false,
        value: this.translateService.instant(mode)
      }));
    afterNextRender(() => this.initializeForm(), { injector: this.injector });
  }

  private initializeForm(): void {
    const definition = this.definition;
    const mode = definition?.initializationMode ?? SimulationInitializationMode.COPY_PORTFOLIO;
    this.form().setValue('tenantName', definition?.tenantName ?? this.algoTop.name);
    this.form().setValue('initializationMode', mode);
    // A strategy with a portfolio reference date fixes the opening date; otherwise an edit starts from the stored one.
    let openingDate: Date | null = this.configObject.simulationStartDate.defaultValue;
    if (definition?.simulationStartDate && !this.algoTop.referenceDate) {
      openingDate = moment(definition.simulationStartDate).toDate();
      this.form().setValue('simulationStartDate', openingDate);
    }
    const form = this.form();
    form.form
      ?.get('initializationMode')
      ?.valueChanges.pipe(this.untilDialogClosed())
      .subscribe((mode) => {
        this.replaceAlgoRequest('preview');
        this.preview.set(undefined);
        this.assignments = {};
        this.previewSignature = undefined;
        this.toggleCashBalanceFields(mode === SimulationInitializationMode.MANUAL_CASH);
      });
    form.form
      ?.get('simulationStartDate')
      ?.valueChanges.pipe(this.untilDialogClosed())
      .subscribe((date) => {
        this.replaceAlgoRequest('preview');
        this.preview.set(undefined);
        this.assignments = {};
        this.previewSignature = undefined;
        this.loadDataNotes(date);
      });
    this.toggleCashBalanceFields(mode === SimulationInitializationMode.MANUAL_CASH);
    this.applyStoredBalances();
    this.loadDataNotes(openingDate);
  }

  /**
   * Fills the balance fields with the balances an environment being changed was opened with. Accounts the server could
   * not match to a cash account of the main tenant stay empty. After a replay the balances are fixed and only shown.
   */
  private applyStoredBalances(): void {
    const balances = this.definition?.cashBalances;
    if (!balances) return;
    for (const ca of this.cashAccounts) {
      const fieldName = `cashBalance_${ca.idSecuritycashAccount}`;
      const balance = ca.idSecuritycashAccount == null ? undefined : balances[ca.idSecuritycashAccount];
      if (balance != null) {
        this.form().setValue(fieldName, balance);
      }
      if (this.replayed && this.configObject[fieldName]) {
        this.configObject[fieldName].disabled = true;
      }
    }
  }

  /**
   * Reports what the price data allows, so the user learns it before choosing rather than from an empty replay. The
   * opening date is deliberately not bounded by any of this: opening with cash alone, before any instrument has
   * price data, is a legitimate starting point.
   *
   * @param date the opening date currently entered, if any
   */
  private loadDataNotes(date: any): void {
    const openingDate = date instanceof Date ? moment(date).format(BaseSettings.FORMAT_DATE_SHORT_NATIVE) : undefined;
    this.replaceAlgoRequest('bounds').add(
      this.tenantService
        .getSimulationDateBounds(requireAlgoNodeId(this.algoTop), openingDate)
        .pipe(this.untilDialogClosed())
        .subscribe({
          next: (bounds) => {
            const notes: string[] = [];
            if (bounds.universeFromDate) {
              notes.push(
                this.translateService.instant('SIMULATION_UNIVERSE_FROM', {
                  date: AppHelper.getDateByFormat(this.gps, bounds.universeFromDate)
                })
              );
            }
            if (bounds.instrumentsWithoutHistory.length) {
              notes.push(
                this.translateService.instant('SIMULATION_UNIVERSE_NO_HISTORY', {
                  names: bounds.instrumentsWithoutHistory.join(', ')
                })
              );
            }
            if (bounds.unpricedAtOpeningDate.length) {
              notes.push(
                this.translateService.instant('SIMULATION_OPENING_NOT_PRICED', {
                  names: bounds.unpricedAtOpeningDate.join(', ')
                })
              );
            }
            this.dataNotes.set(notes);
          },
          error: () => this.dataNotes.set([])
        })
    );
  }

  override submit(value: { [name: string]: any }): void {
    if (this.creationAvailableFrom()) {
      return;
    }
    if (this.replayed && this.definition) {
      // Only the name can change; the server refuses any other change of an environment that was replayed.
      this.save({ ...this.definition, tenantName: value.tenantName });
      return;
    }
    const draft: Omit<SimulationTenantCreateDTO, 'simulationStartDate' | 'initializationMode'> & {
      simulationStartDate: string | null;
      initializationMode: SimulationInitializationMode | null;
    } = {
      idAlgoTop: requireAlgoNodeId(this.algoTop),
      tenantName: '',
      simulationStartDate: null,
      initializationMode: null
    };
    // Reads individual controls, including the disabled portfolio-derived opening date.
    this.form().cleanMaskAndTransferValuesToBusinessObject(draft);
    draft.idAlgoTop = requireAlgoNodeId(this.algoTop);
    draft.tenantName = value.tenantName;
    draft.initializationMode = value.initializationMode;
    const simulationStartDate = draft.simulationStartDate;
    const initializationMode = draft.initializationMode;
    if (simulationStartDate == null || initializationMode == null) return;
    const dto: SimulationTenantCreateDTO = { ...draft, simulationStartDate, initializationMode };
    if (dto.initializationMode === SimulationInitializationMode.MANUAL_CASH) {
      // A blank field leaves the account out of the environment, while 0 takes it over without money.
      dto.cashBalances = {};
      for (const ca of this.cashAccounts) {
        if (ca.idSecuritycashAccount == null) continue;
        const balance = value[`cashBalance_${ca.idSecuritycashAccount}`];
        if (balance != null && balance !== '') {
          dto.cashBalances[ca.idSecuritycashAccount] = balance;
        }
      }
    }
    if (dto.initializationMode === SimulationInitializationMode.LIQUIDATE_TO_CASH) {
      dto.liquidationAssignments = this.assignments;
    }
    // Every mode shows the server's preview first: the accounts that will be created, settlement accounts added for
    // custody fees and warnings. A second submit of the unchanged request on an error-free preview creates it.
    const signature = JSON.stringify(dto);
    const shown = this.preview();
    if (this.previewSignature !== signature || !shown || shown.errors.length || shown.unresolvedPositions.length) {
      this.replaceAlgoRequest('preview').add(
        this.tenantService
          .previewSimulation(dto)
          .pipe(this.untilDialogClosed())
          .subscribe({
            next: (result) => {
              this.preview.set(result);
              this.previewSignature = signature;
              this.configObject.submit.disabled = false;
            },
            error: () => (this.configObject.submit.disabled = false)
          })
      );
      return;
    }
    this.save(dto);
  }

  /**
   * Creates the environment, or changes the one the dialog was opened on, and closes the dialog on success.
   *
   * @param dto the complete request
   */
  private save(dto: SimulationTenantCreateDTO): void {
    const existing = this.existing;
    const request = existing
      ? this.tenantService.updateSimulationTenant(existing.idTenant, dto)
      : this.tenantService.createSimulationTenant(dto);
    request.pipe(this.untilDialogClosed()).subscribe({
      next: (returnEntity) => {
        this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'MSG_RECORD_SAVED', {
          i18nRecord: this.dynamicDialogConfig.header
        });
        this.dynamicDialogRef.close(
          new ProcessedActionData(existing ? ProcessedAction.UPDATED : ProcessedAction.CREATED, returnEntity)
        );
      },
      error: () => (this.configObject.submit.disabled = false)
    });
  }

  /**
   * Formats a previewed opening balance with the precision of its own account currency.
   *
   * @param account one entry of the preview response
   * @returns the balance formatted for the user locale
   */
  getBalance(account: { balance: number; currency: string }): string {
    return AppHelper.getValueByPathWithField(
      this.gps,
      this.translateService,
      account,
      this.balanceField,
      this.balanceField.field
    );
  }

  private toggleCashBalanceFields(enabled: boolean): void {
    this.manualCash.set(enabled);
    for (const ca of this.cashAccounts) {
      const fieldName = `cashBalance_${ca.idSecuritycashAccount}`;
      if (this.configObject[fieldName]) {
        this.configObject[fieldName].disabled = !enabled;
        this.configObject[fieldName].invisible = !enabled;
      }
    }
  }
}
