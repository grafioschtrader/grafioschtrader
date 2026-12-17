import { Component, computed, inject, input, OnInit, signal } from '@angular/core';
import { Validators } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { ConfirmationService } from '@openng/optimus-ui/api';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { DialogService } from '@openng/optimus-ui/dynamicdialog';
import { EMPTY, finalize, forkJoin, map, merge, Observable, of, switchMap } from 'rxjs';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { Helper } from '../../lib/helper/helper';
import { BaseSettings } from '../../lib/base.settings';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { SecurityActionService } from '../service/security-action.service';
import {
  SecurityAction,
  SecurityActionPrefill,
  SecurityActionType,
  SpinOffAllocationProposal,
  SpinOffHistoryBasisSetting,
  SpinOffPriceStep,
  SpinOffProviderSplits
} from '../model/security-action.model';
import {
  allotmentsOfRows,
  remainingShares,
  rowOfAllotment,
  rowOfGtnetAllotment,
  SpinOffAllotmentRow,
  validateAllotmentRows
} from '../model/spin-off-allotment.row';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { DYNAMIC_FORM_IMPORTS } from '../../lib/dynamic-form/dynamic-form.imports';
import { requireFormControl } from '../../lib/dynamic-form/models/form-control-access';
import { ValueKeyHtmlSelectOptions } from '../../lib/dynamic-form/models/value.key.html.select.options';
import { AppHelper } from '../../lib/helper/app.helper';
import { ColumnConfig } from '../../lib/datashowbase/column.config';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { AppSettings } from '../../shared/app.settings';
import { HelpIds } from '../../lib/help/help.ids';
import { MessageToastService } from '../../lib/message/message.toast.service';
import { SimpleFormEditBase } from '../../lib/edit/simple.form.edit.base';
import { Security } from '../../entities/security';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import { ProcessedAction } from '../../lib/types/processed.action';
import { SupplementCriteria } from '../../securitycurrency/model/supplement.criteria';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { SecuritycurrencySearchAndSetDialogComponent } from '../../securitycurrency/component/securitycurrency-search-and-set-dialog.component';
import { GlobalparameterGTService } from '../../gtservice/globalparameter.gt.service';
import { noteOfAdoptedSecurityAction } from '../../securitycurrency/model/defect-suggestion.text';
import { SpinOffAllotmentTableComponent } from './spin-off-allotment-table.component';

interface SecurityActionFormValue {
  isinOld?: string;
  isinNew?: string;
  fromFactor?: number;
  toFactor?: number;
  fractionPrice?: number;
  note?: string;
  historyBasis?: SpinOffHistoryBasisSetting;
  historyFactor?: number;
}

/**
 * Administrator dialog for recording an ISIN change, or recording and correcting a spin-off. The form holds the head of
 * the action; the targets of a spin-off are edited in a table below it.
 */
@Component({
  selector: 'security-action-create',
  template: `
    <p-dialog
      [header]="titleKey | translate"
      [visible]="visibleDialog()"
      [style]="{ width: spinOff() ? '1180px' : '600px', maxWidth: '96vw' }"
      (onShow)="onShow($event)"
      (onHide)="onHide($event)"
      [modal]="true">
      <dynamic-form
        [config]="config"
        [formConfig]="formConfig"
        [translateService]="translateService"
        (submitBt)="submit($event)" />
      @if (spinOff()) {
        @if (optionsLoaded()) {
          <spin-off-allotment-table
            [rows]="allotmentRows()"
            [currencies]="currencyOptions()"
            [taxTreatments]="taxTreatmentOptions()"
            [structureLocked]="structureLocked()"
            (rowsChange)="allotmentRows.set($event)" />
        }
        @let remaining = remainingDisplay();
        <p role="status">
          {{ 'SPIN_OFF_REMAINING_PARENT' | translate }}: <strong>{{ remaining.parent }}</strong> ·
          {{ 'SPIN_OFF_REMAINING_TAX' | translate }}: <strong>{{ remaining.tax }}</strong>
        </p>
        @if (distributionError(); as errorKey) {
          <p class="gt-loss" role="alert">{{ errorKey | translate }}</p>
        }
      }
      @if (busy()) {
        <p role="status">{{ 'SPIN_OFF_LOADING' | translate }}</p>
      }
      @if (allocationProposal(); as proposal) {
        @if (proposalDisplay(); as shown) {
          <p role="status">{{ 'SPIN_OFF_ALLOCATIONS_PROPOSED' | translate: shown }}</p>
        } @else {
          <p role="status">{{ 'SPIN_OFF_ALLOCATION_EMPTY' | translate }}</p>
        }
      }
      @if (providerSplitsDisplay(); as shown) {
        <dl>
          <dt>{{ 'SPIN_OFF_PROVIDER_SPLITS' | translate }}</dt>
          <dd>
            @for (split of shown.splits; track split.date) {
              <div>
                {{ split.date }}: {{ split.ratio }}
                @if (split.dropped) {
                  ({{ 'SPIN_OFF_SPLIT_DROPPED' | translate }})
                }
              </div>
            } @empty {
              {{ shown.splitsMessage | translate }}
            }
          </dd>
          @if (shown.providerSplitFactor) {
            <dt>{{ 'PROVIDER_SPLIT_FACTOR' | translate }}</dt>
            <dd>{{ shown.providerSplitFactor }}</dd>
            <dt>{{ 'SPIN_OFF_FACTOR' | translate }}</dt>
            <dd>{{ shown.spinOffFactor }}</dd>
          }
          @if (shown.impliedFactor) {
            <dt>{{ 'SPIN_OFF_FACTOR_IMPLIED' | translate }}</dt>
            <dd>{{ shown.impliedFactor }}</dd>
          }
          @if (shown.historyBasis) {
            <dt>{{ 'HISTORY_BASIS' | translate }}</dt>
            <dd>
              {{ shown.historyBasis }} {{ shown.historyFactor }}
              @if (shown.historyBasisOrigin) {
                · {{ shown.historyBasisOrigin }}
              }
            </dd>
            @if (shown.historySource) {
              <dt>{{ 'SPIN_OFF_HISTORY_SOURCE' | translate }}</dt>
              <dd>
                {{ shown.historySource }}
                @if (!shown.currentSource) {
                  ({{ 'SPIN_OFF_HISTORY_SOURCE_OTHER' | translate }})
                }
              </dd>
            }
          }
          <dt>{{ 'SPIN_OFF_STEP_STORED' | translate }}</dt>
          <dd>{{ shown.storedStep }}</dd>
          <dt>{{ 'SPIN_OFF_STEP_DELIVERED' | translate }}</dt>
          <dd>{{ shown.deliveredStep }}</dd>
        </dl>
      }
    </p-dialog>
  `,
  imports: [DialogModule, ...DYNAMIC_FORM_IMPORTS, TranslateModule, SpinOffAllotmentTableComponent],
  providers: [DialogService]
})
export class SecurityActionCreateDialogComponent extends SimpleFormEditBase implements OnInit {
  readonly initialType = input<SecurityActionType>('ISIN_CHANGE');
  readonly actionToEdit = input<SecurityAction | null>(null);
  /** A security action of another GTNet instance that the dialog opens with; ignored when an action is edited. */
  readonly prefill = input<SecurityActionPrefill | null>(null);
  readonly busy = signal(false);
  readonly allocationProposal = signal<SpinOffAllocationProposal | null>(null);
  readonly providerSplits = signal<SpinOffProviderSplits | null>(null);
  readonly allotmentRows = signal<SpinOffAllotmentRow[]>([]);
  readonly currencyOptions = signal<ValueKeyHtmlSelectOptions[]>([]);
  readonly taxTreatmentOptions = signal<ValueKeyHtmlSelectOptions[]>([]);
  readonly optionsLoaded = signal(false);

  readonly translateService = inject(TranslateService);
  private readonly actionType = signal<SecurityActionType>('ISIN_CHANGE');
  readonly spinOff = computed(() => this.actionType() === 'SPIN_OFF');
  /** Targets and ratios are locked while an application of the spin-off is active. */
  readonly structureLocked = computed(() => (this.actionToEdit()?.appliedCount ?? 0) > 0);
  /** The key of the first rule the targets violate, null for a valid distribution. */
  readonly distributionError = computed(() =>
    this.spinOff() && this.allotmentRows().length > 0 ? validateAllotmentRows(this.allotmentRows()) : null
  );

  private readonly percentField = ShowRecordConfigBase.createColumnConfig(
    DataType.Numeric,
    'percent',
    null,
    true,
    false,
    { fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION }
  );
  private readonly priceDateField = ShowRecordConfigBase.createColumnConfig(DataType.DateString, 'priceDate', null);
  private readonly parentCloseField = ShowRecordConfigBase.createColumnConfig(
    DataType.Numeric,
    'parentClose',
    null,
    true,
    false,
    { maxFractionDigits: this.gps.getMaxFractionDigits() }
  );

  /** The shares that stay with the parent, economically and for the German tax, formatted as percentages. */
  readonly remainingDisplay = computed(() => {
    const remaining = remainingShares(this.allotmentRows());
    return { parent: this.percent(remaining.parent), tax: this.percent(remaining.tax) };
  });

  /** Day and parent close of the proposed allocations, null while there is no common closing-price day. */
  readonly proposalDisplay = computed(() => {
    const proposal = this.allocationProposal();
    if (proposal?.priceDate == null) {
      return null;
    }
    return {
      priceDate: this.format(proposal, this.priceDateField),
      parentClose: this.format(proposal, this.parentCloseField)
    };
  });

  private readonly factorField = ShowRecordConfigBase.createColumnConfig(
    DataType.Numeric,
    'factor',
    null,
    true,
    false,
    { maxFractionDigits: 6 }
  );
  private readonly stepField = ShowRecordConfigBase.createColumnConfig(DataType.Numeric, 'step', null, true, false, {
    fixedFractionDigits: 4
  });
  private readonly splitDateField = ShowRecordConfigBase.createColumnConfig(DataType.DateString, 'date', null);

  /** Provider splits, factors, history basis and price steps formatted for display, null until they are loaded. */
  readonly providerSplitsDisplay = computed(() => {
    const ps = this.providerSplits();
    if (ps == null) {
      return null;
    }
    const factor = (value: number | null): string | null =>
      value == null ? null : this.format({ factor: value }, this.factorField);
    const step = (value: SpinOffPriceStep | null): string => {
      if (value == null) {
        return this.translateService.instant('SPIN_OFF_STEP_NONE');
      }
      const number = (v: number | null): string => (v == null ? '–' : this.format({ step: v }, this.stepField));
      return this.translateService.instant('SPIN_OFF_STEP_VALUES', {
        x: number(value.x),
        mAdj: number(value.mAdj),
        mRaw: number(value.mRaw)
      });
    };
    const proposal = this.allocationProposal();
    const proposedSum =
      proposal?.priceDate == null
        ? null
        : proposal.targets.reduce((sum, target) => sum + (target.proposedAllocation ?? 0), 0);
    return {
      splits: ps.splits.map((s) => ({
        date: this.format({ date: s.splitDate }, this.splitDateField),
        ratio: s.fromFactor + ' : ' + s.toFactor,
        dropped: s.dropped
      })),
      splitsMessage: ps.splitsUnavailable ? 'SPIN_OFF_PROVIDER_SPLITS_UNAVAILABLE' : 'SPIN_OFF_PROVIDER_SPLITS_NONE',
      providerSplitFactor: factor(ps.providerSplitFactor),
      spinOffFactor: factor(ps.spinOffFactor),
      // f = 1 / (1 - sum q) of the closes, only a display aid beside the provider factor
      impliedFactor: proposedSum == null || proposedSum >= 1 ? null : factor(1 / (1 - proposedSum)),
      historyBasis: ps.historyBasis == null ? null : this.translateService.instant(ps.historyBasis),
      historyFactor: factor(ps.historyFactor),
      historyBasisOrigin: ps.historyBasisOrigin == null ? null : this.translateService.instant(ps.historyBasisOrigin),
      historySource: ps.historyConnector == null ? null : [ps.historyConnector, ps.historyUrlExtend].join(' · '),
      currentSource: ps.currentSource,
      storedStep: step(ps.storedStep),
      deliveredStep: step(ps.deliveredStep)
    };
  });
  private readonly messageToastService = inject(MessageToastService);
  private readonly securityActionService = inject(SecurityActionService);
  private readonly dialogService = inject(DialogService);
  private readonly confirmationService = inject(ConfirmationService);
  private readonly currencies = inject(GlobalparameterGTService);
  private readonly supplementCriteria = new SupplementCriteria(true, false);
  private selectedParent: Security | null = null;
  private lookupRevision = 0;
  private priceRevision = 0;

  constructor() {
    super(HelpIds.HELP_BASEDATA_SECURITY_ACTION_ISIN_RENAME);
  }

  override helpLink(): void {
    if (this.spinOff()) {
      this.gps.toExternalHelpWebpage(this.gps.getUserLang(), HelpIds.HELP_BASEDATA_SECURITY_ACTION_SPIN_OFF);
    } else {
      super.helpLink();
    }
  }

  get titleKey(): string {
    return this.actionToEdit() ? 'EDIT_SPIN_OFF' : this.spinOff() ? 'CREATE_SPIN_OFF' : 'CREATE_ISIN_CHANGE';
  }

  ngOnInit(): void {
    const editing = this.actionToEdit() !== null;
    this.actionType.set(
      this.actionToEdit()?.actionType ?? this.prefill()?.suggestion.securityAction?.actionType ?? this.initialType()
    );
    this.formConfig = AppHelper.getDefaultFormConfig(this.gps, 4, this.helpLink.bind(this));
    this.config = [
      DynamicFieldHelper.createFieldSelectStringHeqF('actionType', true, {
        defaultValue: this.actionType(),
        disabled: editing
      }),
      DynamicFieldHelper.createFieldInputButtonHeqF(DataType.String, 'isinOld', () => this.selectParent(), true),
      DynamicFieldHelper.createFieldInputStringVSHeqF('isinNew', 12, true, ['ISIN']),
      DynamicFieldHelper.createFieldInputButtonHeqF(DataType.String, 'securityOld', () => this.selectParent(), true, {
        disabled: editing
      }),
      DynamicFieldHelper.createFieldPcalendarHeqF(DataType.DateString, 'actionDate', true, { disabled: editing }),
      DynamicFieldHelper.createFieldInputNumberHeqF('fromFactor', false, 10, 0, false),
      DynamicFieldHelper.createFieldInputNumberHeqF('toFactor', false, 10, 0, false),
      DynamicFieldHelper.createFieldInputNumberHeqF('fractionPrice', false, 9, 6, false),
      DynamicFieldHelper.createFieldSelectStringHeqF('historyBasis', false, {
        labelHelpText: 'SPIN_OFF_HISTORY_HELP'
      }),
      DynamicFieldHelper.createFieldInputNumberHeqF('historyFactor', false, 3, 8, false),
      DynamicFieldHelper.createFieldTextareaInputStringHeqF('note', 4000, false),
      DynamicFieldHelper.createFunctionButtonFieldName('allocation', 'SPIN_OFF_PROPOSE_ALLOCATIONS', () =>
        this.proposeAllocations()
      ),
      DynamicFieldHelper.createFunctionButtonFieldName('providerSplits', 'SPIN_OFF_PROVIDER_SPLITS', () =>
        this.loadProviderSplits()
      ),
      DynamicFieldHelper.createSubmitButton()
    ];
    this.configObject = TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config);
  }

  protected override initialize(): void {
    const existing = this.actionToEdit();
    this.selectedParent = existing?.securityOld ?? null;
    this.allotmentRows.set((existing?.allotments ?? []).map((allotment, i) => rowOfAllotment(allotment, i + 1)));
    this.busy.set(false);
    this.form().setDefaultValuesAndEnableSubmit();
    if (existing) {
      this.form().transferBusinessObjectToForm({
        ...existing,
        securityOld: this.securityLabel(existing.securityOld),
        historyBasis: existing.historyBasisOrigin === 'ADMINISTRATOR' ? existing.historyBasis : 'AUTOMATIC',
        historyFactor: existing.historyBasisOrigin === 'ADMINISTRATOR' ? existing.historyFactor : null
      });
    } else {
      this.applyPrefill();
    }
    this.updateFields();
    this.control('historyBasis')
      .valueChanges.pipe(this.untilDialogClosed())
      .subscribe(() => this.updateHistoryFactor());
    this.control('actionType')
      .valueChanges.pipe(this.untilDialogClosed())
      .subscribe((type: SecurityActionType) => {
        this.actionType.set(type);
        this.invalidateLookup();
        this.updateFields();
      });
    merge(...['securityOld', 'actionDate'].map((field) => this.control(field).valueChanges))
      .pipe(this.untilDialogClosed())
      .subscribe(() => this.invalidateLookup());
    forkJoin({
      types: this.securityActionService.getActionTypes(),
      taxTreatments: this.securityActionService.getSpinOffTaxTreatments(),
      historyBases: this.securityActionService.getSpinOffHistoryBases(),
      currencies: this.currencies.getCurrencies()
    })
      .pipe(this.untilDialogClosed())
      .subscribe(({ types, taxTreatments, historyBases, currencies }) => {
        this.configObject.actionType.valueKeyHtmlOptions = this.translatedOptions(types);
        this.configObject.historyBasis.valueKeyHtmlOptions = this.translatedOptions(historyBases);
        this.taxTreatmentOptions.set(this.translatedOptions(taxTreatments));
        this.currencyOptions.set(currencies);
        this.optionsLoaded.set(true);
      });
    if (existing?.actionType === 'SPIN_OFF') {
      this.loadProviderSplits();
    }
  }

  /**
   * Fills the form with a security action another GTNet instance recorded: the local old or parent security, the
   * date, the ratio and the new ISIN of an ISIN change or the delivered securities of a spin-off, and a note naming
   * the source instances. The administrator checks and saves it like an own entry.
   */
  private applyPrefill(): void {
    const prefill = this.prefill();
    const action = prefill?.suggestion.securityAction;
    if (!prefill || !action) {
      return;
    }
    this.selectedParent = prefill.securityOld;
    this.form().transferBusinessObjectToForm({
      actionType: action.actionType,
      isinOld: prefill.securityOld.isin,
      securityOld: this.securityLabel(prefill.securityOld),
      isinNew: action.isinNew,
      actionDate: action.actionDate,
      fromFactor: action.fromFactor,
      toFactor: action.toFactor,
      note: noteOfAdoptedSecurityAction(prefill.suggestion)
    });
    if (action.actionType === 'SPIN_OFF') {
      this.allotmentRows.set(action.allotments.map((allotment, i) => rowOfGtnetAllotment(allotment, i + 1)));
    }
  }

  /** The history factor is entered only for an adjusted history basis set by the administrator. */
  private updateHistoryFactor(): void {
    const adjusted =
      this.actionToEdit()?.actionType === 'SPIN_OFF' && this.control('historyBasis').value === 'ADJUSTED';
    const field = this.configObject.historyFactor;
    if (!adjusted) {
      this.control('historyFactor').setValue(null, { emitEvent: false });
    }
    this.control('historyFactor')[adjusted ? 'enable' : 'disable']({ emitEvent: false });
    DynamicFieldHelper.resetValidator(field, adjusted ? [Validators.required, Validators.min(1.000001)] : []);
    this.viewChanged();
  }

  /** Reads the provider splits and the history basis of the parent around the ex-date from the server. */
  private loadProviderSplits(): void {
    if (this.busy()) return;
    const idSecurityOld = this.selectedParent?.idSecuritycurrency;
    const actionDate = this.actionDate();
    if (idSecurityOld == null || !actionDate) {
      this.showInfo('SPIN_OFF_PROVIDER_SPLITS_INPUT');
      return;
    }
    const revision = this.lookupRevision;
    this.busy.set(true);
    this.securityActionService
      .getSpinOffProviderSplits(idSecurityOld, actionDate)
      .pipe(
        this.untilDialogClosed(),
        finalize(() => this.busy.set(false))
      )
      .subscribe({
        next: (providerSplits) => {
          if (revision === this.lookupRevision) this.providerSplits.set(providerSplits);
        },
        error: () => {}
      });
  }

  private translatedOptions(options: ValueKeyHtmlSelectOptions[]): ValueKeyHtmlSelectOptions[] {
    return options.map(({ key, value }) => ({ key, value: this.translateService.instant(value) }));
  }

  private control(field: string) {
    return requireFormControl(this.configObject[field]);
  }

  private updateFields(): void {
    const spinOff = this.spinOff();
    const editing = this.actionToEdit() !== null;
    for (const name of ['isinOld', 'isinNew', 'fromFactor', 'toFactor', 'fractionPrice']) {
      this.configObject[name].invisible = spinOff;
      this.control(name)[spinOff ? 'disable' : 'enable']({ emitEvent: false });
    }
    this.configObject.securityOld.invisible = !spinOff;
    this.control('securityOld')[spinOff && !editing ? 'enable' : 'disable']({ emitEvent: false });
    this.configObject.allocation.invisible = !spinOff;
    this.configObject.providerSplits.invisible = !spinOff;
    const historyVisible = spinOff && editing;
    this.configObject.historyBasis.invisible = !historyVisible;
    this.configObject.historyFactor.invisible = !historyVisible;
    this.control('historyBasis')[historyVisible ? 'enable' : 'disable']({ emitEvent: false });
    this.updateHistoryFactor();
    this.viewChanged();
  }

  private invalidateLookup(): void {
    this.lookupRevision++;
    this.providerSplits.set(null);
    this.priceRevision++;
    this.allocationProposal.set(null);
  }

  private securityLabel(security: Security | null): string {
    return security ? [security.name, security.isin, security.currency].filter(Boolean).join(' · ') : '';
  }

  private selectParent(): void {
    const ref = this.dialogService.open(SecuritycurrencySearchAndSetDialogComponent, {
      header: this.translateService.instant('SET_SECURITY'),
      width: '720px',
      resizable: false,
      modal: true,
      closable: true,
      closeOnEscape: true,
      focusOnShow: false,
      data: { supplementCriteria: this.supplementCriteria }
    });
    ref?.onClose.pipe(this.untilDialogClosed()).subscribe((security: Security | null) => {
      if (!security) return;
      this.selectedParent = security;
      this.control('isinOld').setValue(security.isin);
      this.control('securityOld').setValue(this.securityLabel(security));
    });
  }

  private actionDate(): string | null {
    return Helper.formatDateStringAsString(this.configObject.actionDate, BaseSettings.FORMAT_DATE_SHORT_NATIVE);
  }

  private showInfo(key: string): void {
    this.messageToastService.showMessageI18n(InfoLevelType.INFO, key);
  }

  private format(data: object, field: ColumnConfig): string {
    return AppHelper.getValueByPathWithField(this.gps, this.translateService, data, field, field.field);
  }

  private percent(share: number): string {
    return this.format({ percent: share * 100 }, this.percentField) + ' %';
  }

  /**
   * Proposes the allocation of every target from the closes of one common day. Targets given only by ISIN and currency
   * are resolved first; a target that is not saved yet can get no proposal, because the server has no prices of it.
   */
  private proposeAllocations(): void {
    if (this.busy()) return;
    const idSecurityOld = this.selectedParent?.idSecuritycurrency;
    const actionDate = this.actionDate();
    const rows = this.allotmentRows();
    if (
      idSecurityOld == null ||
      !actionDate ||
      rows.length === 0 ||
      rows.some((r) => !(r.fromFactor && r.fromFactor > 0 && r.toFactor && r.toFactor > 0)) ||
      rows.some((r) => !r.securityNew?.idSecuritycurrency && (!r.isinNew || !r.currency))
    ) {
      this.showInfo('SPIN_OFF_ALLOCATION_INPUT');
      return;
    }
    const revision = this.priceRevision;
    this.busy.set(true);
    this.resolveTargets(idSecurityOld, actionDate, rows)
      .pipe(
        switchMap((resolved) => {
          if (resolved.some((r) => !r.securityNew?.idSecuritycurrency)) {
            this.showInfo('SPIN_OFF_ALLOCATION_SAVED_TARGETS');
            return EMPTY;
          }
          return this.securityActionService
            .proposeSpinOffAllocation({
              idSecurityOld,
              actionDate,
              targets: resolved.map((r) => ({
                idSecurityNew: r.securityNew?.idSecuritycurrency ?? 0,
                fromFactor: r.fromFactor ?? 0,
                toFactor: r.toFactor ?? 0
              }))
            })
            .pipe(map((proposal) => ({ resolved, proposal })));
        }),
        this.untilDialogClosed(),
        finalize(() => this.busy.set(false))
      )
      .subscribe({
        next: ({ resolved, proposal }) => {
          if (revision === this.priceRevision) this.applyProposal(resolved, proposal);
        },
        error: () => {}
      });
  }

  /** The rows with the saved instrument of every target that exists under its ISIN and currency. */
  private resolveTargets(
    idSecurityOld: number,
    actionDate: string,
    rows: SpinOffAllotmentRow[]
  ): Observable<SpinOffAllotmentRow[]> {
    const lookups = rows.map((row) =>
      row.securityNew?.idSecuritycurrency || !row.isinNew || !row.currency
        ? of(row)
        : this.securityActionService
            .previewSpinOffChild(idSecurityOld, row.isinNew.trim().toUpperCase(), row.currency, actionDate)
            .pipe(
              map((security) =>
                security.idSecuritycurrency ? { ...row, securityNew: security, name: security.name ?? null } : row
              )
            )
    );
    return forkJoin(lookups);
  }

  private applyProposal(rows: SpinOffAllotmentRow[], proposal: SpinOffAllocationProposal): void {
    this.allocationProposal.set(proposal);
    if (proposal.priceDate == null) {
      this.allotmentRows.set(rows);
      return;
    }
    this.allotmentRows.set(
      rows.map((row) => {
        const target = proposal.targets.find((t) => t.idSecurityNew === row.securityNew?.idSecuritycurrency);
        return target?.proposedAllocation == null
          ? row
          : {
              ...row,
              costAllocationPercent: target.proposedAllocation * 100,
              costAllocationSource:
                'Closes of ' +
                proposal.priceDate +
                ': ' +
                proposal.parentClose +
                ' / ' +
                target.childClose +
                ', FX ' +
                target.fxChildToParent
            };
      })
    );
  }

  submit(value: SecurityActionFormValue): void {
    const editing = this.actionToEdit();
    const spinOff = this.spinOff();
    const actionDate = this.actionDate();
    if (!actionDate || this.busy()) {
      this.configObject.submit.disabled = false;
      return;
    }
    const rows = this.allotmentRows();
    const error = spinOff ? validateAllotmentRows(rows) : null;
    if (error) {
      this.messageToastService.showMessageI18n(InfoLevelType.WARNING, error);
      this.configObject.submit.disabled = false;
      return;
    }
    const allotments = spinOff ? allotmentsOfRows(rows, editing?.allotments ?? []) : [];
    const action: SecurityAction = editing
      ? { ...editing, note: value.note || null, allotments, ...this.historyBasisRequest(editing, value) }
      : {
          idSecurityAction: null,
          actionType: this.actionType(),
          securityOld: this.selectedParent,
          securityNew: null,
          isinOld: spinOff ? (this.selectedParent?.isin ?? null) : (value.isinOld ?? null),
          isinNew: spinOff ? null : (value.isinNew ?? null),
          actionDate,
          fromFactor: spinOff ? null : (value.fromFactor ?? null),
          toFactor: spinOff ? null : (value.toFactor ?? null),
          fractionPrice: spinOff ? null : value.fractionPrice || null,
          note: value.note || null,
          allotments,
          affectedCount: 0,
          appliedCount: 0,
          createdBy: null,
          creationTime: null
        };
    if (editing) {
      this.confirmationService.confirm({
        header: this.translateService.instant('EDIT_SPIN_OFF'),
        message: this.translateService.instant('SPIN_OFF_CORRECTION_CONFIRM'),
        accept: () => this.save(action, ProcessedAction.UPDATED),
        reject: () => (this.configObject.submit.disabled = false)
      });
    } else {
      this.save(action, ProcessedAction.CREATED);
    }
  }

  /**
   * Translates the history basis setting into the fields the server evaluates: a setting is sent with origin
   * ADMINISTRATOR, automatic with the stored automatic origin, or without origin when the administrator's setting is
   * to be withdrawn.
   */
  private historyBasisRequest(
    editing: SecurityAction,
    value: SecurityActionFormValue
  ): Pick<SecurityAction, 'historyBasis' | 'historyFactor' | 'historyBasisOrigin'> {
    const setting = value.historyBasis ?? 'AUTOMATIC';
    if (setting === 'AUTOMATIC') {
      return {
        historyBasis: editing.historyBasis ?? null,
        historyFactor: editing.historyFactor ?? null,
        historyBasisOrigin: editing.historyBasisOrigin === 'ADMINISTRATOR' ? null : (editing.historyBasisOrigin ?? null)
      };
    }
    return {
      historyBasis: setting,
      historyFactor: setting === 'ADJUSTED' ? (value.historyFactor ?? null) : null,
      historyBasisOrigin: 'ADMINISTRATOR'
    };
  }

  private save(action: SecurityAction, processed: ProcessedAction): void {
    // Saving targets given by ISIN and currency looks them up at the data providers, which can take several seconds
    this.busy.set(true);
    this.securityActionService
      .update(action)
      .pipe(
        this.untilDialogClosed(),
        finalize(() => this.busy.set(false))
      )
      .subscribe({
        next: (saved: SecurityAction) => {
          this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'MSG_RECORD_SAVED', {
            i18nRecord: this.titleKey
          });
          if (saved?.pairPriceMissing) {
            this.messageToastService.showMessageI18n(InfoLevelType.WARNING, 'ISIN_CHANGE_PAIR_PRICE_MISSING');
          }
          this.closeDialog.emit(new ProcessedActionData(processed));
        },
        error: () => (this.configObject.submit.disabled = false)
      });
  }
}
