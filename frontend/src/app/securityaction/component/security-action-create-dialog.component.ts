import { Component, computed, inject, Injector, input, linkedSignal, OnInit, signal } from '@angular/core';
import { disabled, hidden, max, metadata, min, required } from '@angular/forms/signals';
import { toObservable } from '@angular/core/rxjs-interop';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { ConfirmationService } from '@openng/optimus-ui/api';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { DialogService } from '@openng/optimus-ui/dynamicdialog';
import { EMPTY, finalize, forkJoin, map, distinctUntilChanged, Observable, of, switchMap } from 'rxjs';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { Helper } from '../../lib/helper/helper';
import { BaseSettings } from '../../lib/base.settings';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { SecurityActionService } from '../service/security-action.service';
import {
  MergerTaxTreatmentDe,
  SecurityAction,
  SecurityActionPrefill,
  SecurityActionType,
  SpinOffAllocationProposal,
  SpinOffHistoryBasisSetting,
  SpinOffPriceStep,
  SpinOffProviderSplits,
  SuggestionPrefill
} from '../model/security-action.model';
import {
  changedFields,
  HintPrefill,
  PROPOSED_FIELDS,
  SecurityActionDraft,
  SecurityActionHintDetail
} from '../model/security-action-hint';
import {
  allotmentsOfRows,
  remainingShares,
  rowOfAllotment,
  rowOfGtnetAllotment,
  SpinOffAllotmentRow,
  validateAllotmentRows
} from '../model/spin-off-allotment.row';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { SignalDynamicFormComponent } from '../../lib/dynamic-form/signal/signal-dynamic-form.component';
import { FIELD_DISPLAY, SignalFormRules, SignalValueLink } from '../../lib/dynamic-form/signal/signal-form.model';
import { decimalOfRatio, MAX_FACTOR, ratioOfDecimal } from '../model/merger-ratio';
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
import { SecurityActionHintPanelComponent } from './security-action-hint-panel.component';
import { SecurityActionEvidenceComponent } from './security-action-evidence.component';

interface SecurityActionFormValue {
  actionType: SecurityActionType;
  securityOld: string;
  isinOld: string | null;
  isinNew: string | null;
  successorCurrency: string | null;
  actionDate: Date | null;
  cashAmount: number | null;
  decimalRatio: number | null;
  fromFactor: number | null;
  toFactor: number | null;
  fractionPrice: number | null;
  mergerTaxTreatmentDe: MergerTaxTreatmentDe | null;
  note: string | null;
  historyBasis: SpinOffHistoryBasisSetting;
  historyFactor: number | null;
}

/** Records system actions and corrects mergers and spin-offs. Spin-off targets are edited below the form. */
@Component({
  selector: 'security-action-create',
  template: `
    <p-dialog
      [header]="titleKey | translate"
      [visible]="visibleDialog()"
      [style]="{ width: spinOff() ? '1180px' : merger() ? '720px' : '600px', maxWidth: '96vw' }"
      (onShow)="onShow($event)"
      (onHide)="onHide($event)"
      [modal]="true">
      <signal-dynamic-form
        #form="signalDynamicForm"
        [config]="config"
        [formConfig]="formConfig"
        [source]="source()"
        [rules]="rules"
        [valueLinks]="valueLinks"
        (submitBt)="submit($event)" />
      @if (hintDetail(); as detail) {
        <security-action-hint-panel
          [detail]="detail"
          [variantCount]="drafts().length"
          [variant]="variant()"
          [changed]="changedValues()"
          (variantChange)="selectVariant($event)" />
        <security-action-evidence
          [detail]="detail"
          [draft]="drafts()[variant()] ?? null"
          (discard)="discardResearch(detail)" />
      }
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
        <p role="status">{{ (merger() ? 'MERGER_LOADING' : 'SPIN_OFF_LOADING') | translate }}</p>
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
  imports: [
    DialogModule,
    SignalDynamicFormComponent,
    TranslateModule,
    SpinOffAllotmentTableComponent,
    SecurityActionHintPanelComponent,
    SecurityActionEvidenceComponent
  ],
  providers: [DialogService]
})
export class SecurityActionCreateDialogComponent
  extends SimpleFormEditBase<SignalDynamicFormComponent<SecurityActionFormValue>>
  implements OnInit
{
  readonly initialType = input<SecurityActionType>('ISIN_CHANGE');
  readonly actionToEdit = input<SecurityAction | null>(null);
  /** Old or parent security a new action opens with; the user can choose another one. */
  readonly initialSecurity = input<Security | null>(null);
  /**
   * A security action of another GTNet instance or a hint to a missing action that the dialog opens with; ignored when
   * an action is edited.
   */
  readonly prefill = input<SecurityActionPrefill | null>(null);
  /** The proposals the dialog was opened with. They stay when the hint is reloaded, like the entries of the user. */
  readonly drafts = computed(() => this.hintPrefill()?.detail.drafts ?? []);
  readonly variant = signal(0);
  /** The hint as last read from the server; its revision goes with the recording. */
  readonly hintDetail = linkedSignal(() => this.hintPrefill()?.detail ?? null);
  /** Values that differ from the proposal, as label keys. */
  readonly changedValues = computed(() => {
    const draft = this.drafts()[this.variant()];
    if (!draft || !this.optionsLoaded()) return [];
    const form = this.form();
    const entered = Object.fromEntries(Object.keys(PROPOSED_FIELDS).map((field) => [field, form.value(field)]));
    const changed = changedFields(
      { ...draft, successorCurrency: this.merger() ? draft.currencyNew : null },
      {
        ...entered,
        actionDate: this.actionDate(),
        successorCurrency: this.merger() ? entered['successorCurrency'] : null
      }
    );
    const proposedRows = JSON.stringify(allotmentsOfRows(this.rowsOfDraft(draft), []));
    return this.spinOff() && JSON.stringify(allotmentsOfRows(this.allotmentRows(), [])) !== proposedRows
      ? [...changed, 'SPIN_OFF_TARGETS']
      : changed;
  });
  readonly busy = signal(false);
  readonly allocationProposal = signal<SpinOffAllocationProposal | null>(null);
  readonly providerSplits = signal<SpinOffProviderSplits | null>(null);
  readonly allotmentRows = signal<SpinOffAllotmentRow[]>([]);
  readonly currencyOptions = signal<ValueKeyHtmlSelectOptions[]>([]);
  readonly taxTreatmentOptions = signal<ValueKeyHtmlSelectOptions[]>([]);
  readonly optionsLoaded = signal(false);

  readonly translateService = inject(TranslateService);
  private readonly actionType = signal<SecurityActionType>('ISIN_CHANGE');
  readonly merger = computed(() => this.actionType() === 'MERGER');
  readonly spinOff = computed(() => this.actionType() === 'SPIN_OFF');
  /** The booking terms of a merger or spin-off stay locked during an active application. */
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
  private readonly selectedParent = signal<Security | null>(null);
  private readonly injector = inject(Injector);
  private readonly types = signal<ValueKeyHtmlSelectOptions[]>([]);
  private readonly historyBases = signal<ValueKeyHtmlSelectOptions[]>([]);
  private readonly mergerTreatments = signal<ValueKeyHtmlSelectOptions[]>([]);

  /** Start values including those supplied by a peer are ready before the dialog opens. */
  readonly source = computed(() => {
    const existing = this.actionToEdit();
    if (existing) {
      return {
        ...existing,
        securityOld: this.securityLabel(existing.securityOld),
        successorCurrency: existing.securityNew?.currency ?? null,
        decimalRatio: decimalOfRatio(existing.fromFactor, existing.toFactor),
        historyBasis: existing.historyBasisOrigin === 'ADMINISTRATOR' ? existing.historyBasis : 'AUTOMATIC',
        historyFactor: existing.historyBasisOrigin === 'ADMINISTRATOR' ? existing.historyFactor : null
      };
    }
    const hint = this.hintPrefill();
    if (hint) return this.valuesOfHint(hint, this.drafts()[this.variant()]);
    const prefill = this.suggestionPrefill();
    const merger = prefill?.suggestion.merger;
    if (prefill && merger) {
      return {
        actionType: 'MERGER' as const,
        securityOld: this.securityLabel(prefill.securityOld),
        isinNew: merger.isinNew,
        successorCurrency: merger.currencyNew,
        actionDate: merger.actionDate,
        cashAmount: merger.cashAmount,
        fromFactor: merger.fromFactor,
        toFactor: merger.toFactor,
        decimalRatio: decimalOfRatio(merger.fromFactor, merger.toFactor),
        fractionPrice: merger.fractionPrice,
        // The treatment does not travel: a successor starts undetermined, a takeover in cash only has none
        mergerTaxTreatmentDe: merger.isinNew ? ('UNDETERMINED' as const) : null,
        note: noteOfAdoptedSecurityAction(prefill.suggestion)
      };
    }
    const action = prefill?.suggestion.securityAction;
    if (!prefill || !action) {
      const security = this.initialSecurity();
      return security
        ? { actionType: this.initialType(), isinOld: security.isin, securityOld: this.securityLabel(security) }
        : { actionType: this.initialType() };
    }
    return {
      actionType: action.actionType,
      isinOld: prefill.securityOld.isin,
      securityOld: this.securityLabel(prefill.securityOld),
      isinNew: action.isinNew,
      actionDate: action.actionDate,
      fromFactor: action.fromFactor,
      toFactor: action.toFactor,
      fractionPrice: action.fractionPrice ?? null,
      note: noteOfAdoptedSecurityAction(prefill.suggestion)
    };
  });

  readonly rules: SignalFormRules<SecurityActionFormValue> = (p) => {
    metadata(p.actionType, FIELD_DISPLAY, () => ({ valueKeyHtmlOptions: this.types() }));
    metadata(p.historyBasis, FIELD_DISPLAY, () => ({ valueKeyHtmlOptions: this.historyBases() }));
    metadata(p.mergerTaxTreatmentDe, FIELD_DISPLAY, () => ({ valueKeyHtmlOptions: this.mergerTreatments() }));
    metadata(p.successorCurrency, FIELD_DISPLAY, () => ({ valueKeyHtmlOptions: this.currencyOptions() }));
    metadata(p.cashAmount, FIELD_DISPLAY, () => ({ labelSuffix: this.selectedParent()?.currency ?? '' }));
    metadata(p.securityOld, FIELD_DISPLAY, ({ valueOf }) => ({
      labelKey: valueOf(p.actionType) === 'MERGER' ? 'MERGER_OLD_SECURITY' : 'SECURITY_OLD'
    }));
    hidden(p.isinOld, ({ valueOf }) => valueOf(p.actionType) !== 'ISIN_CHANGE');
    hidden(p.securityOld, ({ valueOf }) => valueOf(p.actionType) === 'ISIN_CHANGE');
    hidden(p.isinNew, ({ valueOf }) => valueOf(p.actionType) === 'SPIN_OFF');
    required(p.isinNew, { when: ({ valueOf }) => valueOf(p.actionType) === 'ISIN_CHANGE' });
    disabled(p.isinNew, { when: () => this.structureLocked() });
    hidden(p.historyBasis, () => this.actionToEdit()?.actionType !== 'SPIN_OFF');
    hidden(p.historyFactor, () => this.actionToEdit()?.actionType !== 'SPIN_OFF');
    disabled(p.historyFactor, { when: ({ valueOf }) => valueOf(p.historyBasis) !== 'ADJUSTED' });
    required(p.historyFactor);
    min(p.historyFactor, 1.000001);
    hidden(p.cashAmount, ({ valueOf }) => valueOf(p.actionType) !== 'MERGER');
    disabled(p.cashAmount, { when: () => this.structureLocked() });
    required(p.cashAmount, { when: ({ valueOf }) => !valueOf(p.isinNew) });
    min(p.cashAmount, 0.000001);
    for (const field of [p.fromFactor, p.toFactor]) {
      required(field, { when: ({ valueOf }) => valueOf(p.actionType) === 'MERGER' });
      min(field, 1);
      max(field, MAX_FACTOR);
    }
    for (const field of [p.fromFactor, p.toFactor, p.fractionPrice]) {
      hidden(field, ({ valueOf }) => valueOf(p.actionType) === 'SPIN_OFF');
      disabled(field, {
        when: ({ valueOf }) => this.structureLocked() || (valueOf(p.actionType) === 'MERGER' && !valueOf(p.isinNew))
      });
    }
    hidden(p.successorCurrency, ({ valueOf }) => valueOf(p.actionType) !== 'MERGER');
    hidden(p.decimalRatio, ({ valueOf }) => valueOf(p.actionType) !== 'MERGER');
    hidden(p.mergerTaxTreatmentDe, ({ valueOf }) => valueOf(p.actionType) !== 'MERGER');
    disabled(p.successorCurrency, { when: ({ valueOf }) => !valueOf(p.isinNew) || this.structureLocked() });
    disabled(p.decimalRatio, { when: ({ valueOf }) => !valueOf(p.isinNew) || this.structureLocked() });
    disabled(p.mergerTaxTreatmentDe, { when: ({ valueOf }) => !valueOf(p.isinNew) });
    min(p.decimalRatio, 0.000001);
    min(p.fractionPrice, 0.000001);
  };

  /** Only an explicit decimal edit replaces the exact ratio. A rounded display must never change saved factors. */
  readonly valueLinks: SignalValueLink<SecurityActionFormValue>[] = [
    ...(['fromFactor', 'toFactor'] as const).map((target): SignalValueLink<SecurityActionFormValue> => ({
      sources: ['decimalRatio'],
      target,
      skipInitial: true,
      derive: ({ decimalRatio }, current) =>
        decimalRatio == null ? current : (ratioOfDecimal(decimalRatio)?.[target] ?? null)
    })),
    {
      sources: ['fromFactor', 'toFactor'],
      target: 'decimalRatio',
      skipInitial: true,
      // Clear a stale helper after a manual correction without converting exact ratios like 3:1 back and forth.
      derive: ({ fromFactor, toFactor }, current) =>
        decimalOfRatio(fromFactor ?? null, toFactor ?? null) === current ? current : null
    }
  ];
  private lookupRevision = 0;
  private priceRevision = 0;

  constructor() {
    super(HelpIds.HELP_BASEDATA_SECURITY_ACTION_ISIN_RENAME);
  }

  override helpLink(): void {
    if (this.merger()) {
      this.gps.toExternalHelpWebpage(this.gps.getUserLang(), HelpIds.HELP_BASEDATA_SECURITY_ACTION_MERGER);
    } else if (this.spinOff()) {
      this.gps.toExternalHelpWebpage(this.gps.getUserLang(), HelpIds.HELP_BASEDATA_SECURITY_ACTION_SPIN_OFF);
    } else {
      super.helpLink();
    }
  }

  get titleKey(): string {
    if (this.merger()) return this.actionToEdit() ? 'EDIT_MERGER' : 'CREATE_MERGER';
    return this.actionToEdit() ? 'EDIT_SPIN_OFF' : this.spinOff() ? 'CREATE_SPIN_OFF' : 'CREATE_ISIN_CHANGE';
  }

  ngOnInit(): void {
    const existing = this.actionToEdit();
    const editing = existing !== null;
    this.actionType.set(this.source().actionType);
    const prefill = this.prefill();
    this.selectedParent.set(existing?.securityOld ?? prefill?.securityOld ?? this.initialSecurity());
    this.allotmentRows.set(
      existing
        ? (existing.allotments ?? []).map((a, i) => rowOfAllotment(a, i + 1))
        : this.drafts().length > 0
          ? this.rowsOfDraft(this.drafts()[0])
          : (this.suggestionPrefill()?.suggestion.securityAction?.allotments ?? []).map((a, i) =>
              rowOfGtnetAllotment(a, i + 1)
            )
    );
    this.formConfig = AppHelper.getDefaultFormConfig(this.gps, 4, this.helpLink.bind(this));
    this.config = [
      DynamicFieldHelper.createFieldSelectStringHeqF('actionType', true, {
        defaultValue: this.actionType(),
        disabled: editing
      }),
      DynamicFieldHelper.createFieldInputButtonHeqF(DataType.String, 'isinOld', () => this.selectParent(), true),
      DynamicFieldHelper.createFieldInputButtonHeqF(DataType.String, 'securityOld', () => this.selectParent(), true, {
        disabled: editing
      }),
      DynamicFieldHelper.createFieldInputStringVSHeqF('isinNew', 12, false, ['ISIN']),
      DynamicFieldHelper.createFieldSelectStringHeqF('successorCurrency', true),
      DynamicFieldHelper.createFieldPcalendarHeqF(DataType.DateString, 'actionDate', true, {
        disabled: editing && (this.spinOff() || this.structureLocked())
      }),
      DynamicFieldHelper.createFieldInputNumberHeqF('cashAmount', false, 9, 6, false),
      DynamicFieldHelper.createFieldInputNumberHeqF('decimalRatio', false, 10, 6, false),
      DynamicFieldHelper.createFieldInputNumberHeqF('fromFactor', false, 10, 0, false),
      DynamicFieldHelper.createFieldInputNumberHeqF('toFactor', false, 10, 0, false),
      DynamicFieldHelper.createFieldInputNumberHeqF('fractionPrice', false, 9, 6, false),
      DynamicFieldHelper.createFieldSelectStringHeqF('mergerTaxTreatmentDe', false, { defaultValue: 'UNDETERMINED' }),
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
    this.configObject = TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config, false);
    this.configObject.allocation.invisible = !this.spinOff();
    this.configObject.providerSplits.invisible = !this.spinOff();
  }

  protected override initialize(): void {
    const form = this.form();
    toObservable(
      computed(() => [form.value('actionType'), form.value('securityOld'), this.actionDate()]),
      { injector: this.injector }
    )
      .pipe(
        distinctUntilChanged((a, b) => a.every((v, i) => v === b[i])),
        this.untilDialogClosed()
      )
      .subscribe(([type]) => {
        this.actionType.set(type as SecurityActionType);
        form.setButtonState('allocation', { invisible: !this.spinOff() });
        form.setButtonState('providerSplits', { invisible: !this.spinOff() });
        this.invalidateLookup();
        if (this.actionToEdit()?.actionType === 'SPIN_OFF') this.loadProviderSplits();
      });
    forkJoin({
      mergerTreatments: this.securityActionService.getMergerTaxTreatments(),
      types: this.securityActionService.getActionTypes(),
      taxTreatments: this.securityActionService.getSpinOffTaxTreatments(),
      historyBases: this.securityActionService.getSpinOffHistoryBases(),
      currencies: this.currencies.getCurrencies()
    })
      .pipe(this.untilDialogClosed())
      .subscribe(({ types, taxTreatments, historyBases, currencies, mergerTreatments }) => {
        this.types.set(this.translatedOptions(types));
        this.historyBases.set(this.translatedOptions(historyBases));
        this.mergerTreatments.set(this.translatedOptions(mergerTreatments));
        this.taxTreatmentOptions.set(this.translatedOptions(taxTreatments));
        this.currencyOptions.set(currencies);
        this.optionsLoaded.set(true);
      });
  }

  /** Reads the provider splits and the history basis of the parent around the ex-date from the server. */
  private loadProviderSplits(): void {
    if (this.busy()) return;
    const idSecurityOld = this.selectedParent()?.idSecuritycurrency;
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

  private hintPrefill(): HintPrefill | null {
    const prefill = this.prefill();
    return prefill && 'detail' in prefill ? prefill : null;
  }

  private suggestionPrefill(): SuggestionPrefill | null {
    const prefill = this.prefill();
    return prefill && 'suggestion' in prefill ? prefill : null;
  }

  /**
   * Start values of a hint. Without a draft only the old security is known and perhaps the reverse split that has
   * probably replaced its ISIN; the target is shown, not entered.
   */
  private valuesOfHint(hint: HintPrefill, draft: SecurityActionDraft | undefined) {
    const split = draft ? null : hint.detail.reverseSplit;
    const fromFactor = draft?.fromFactor ?? split?.oldUnits ?? null;
    const toFactor = draft?.toFactor ?? split?.newUnits ?? null;
    return {
      actionType: draft?.actionType ?? this.initialType(),
      isinOld: hint.securityOld.isin,
      securityOld: this.securityLabel(hint.securityOld),
      isinNew: draft?.isinNew ?? null,
      successorCurrency: draft?.currencyNew ?? null,
      actionDate: draft?.actionDate ?? split?.date ?? null,
      cashAmount: draft?.cashAmount ?? null,
      decimalRatio: decimalOfRatio(fromFactor, toFactor),
      fromFactor,
      toFactor,
      fractionPrice: draft?.fractionPrice ?? null,
      mergerTaxTreatmentDe: draft?.actionType === 'MERGER' && draft.isinNew ? ('UNDETERMINED' as const) : null
    };
  }

  private rowsOfDraft(draft: SecurityActionDraft): SpinOffAllotmentRow[] {
    return draft.allotments.map((allotment, index) =>
      rowOfGtnetAllotment(
        { ...allotment, costAllocationSource: null, taxTreatmentDe: 'UNDETERMINED', costAllocationDe: null },
        index + 1
      )
    );
  }

  /** Fills the form with the terms of another source; this replaces the entries, because the user asked for it. */
  selectVariant(index: number): void {
    this.variant.set(index);
    this.allotmentRows.set(this.rowsOfDraft(this.drafts()[index]));
  }

  private translatedOptions(options: ValueKeyHtmlSelectOptions[]): ValueKeyHtmlSelectOptions[] {
    return options.map(({ key, value }) => ({ key, value: this.translateService.instant(value) }));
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
      this.selectedParent.set(security);
      this.form().setValue('isinOld', security.isin);
      this.form().setValue('securityOld', this.securityLabel(security));
    });
  }

  private actionDate(): string | null {
    return Helper.formatDateValueAsString(this.form().value('actionDate'), BaseSettings.FORMAT_DATE_SHORT_NATIVE);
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
    const idSecurityOld = this.selectedParent()?.idSecuritycurrency;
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

  submit(value: Partial<SecurityActionFormValue>): void {
    const editing = this.actionToEdit();
    const spinOff = this.spinOff();
    const actionDate = this.actionDate();
    if (!actionDate || this.busy()) {
      this.form().enableSubmit();
      return;
    }
    const rows = this.allotmentRows();
    const error = spinOff ? validateAllotmentRows(rows) : null;
    if (error) {
      this.messageToastService.showMessageI18n(InfoLevelType.WARNING, error);
      this.form().enableSubmit();
      return;
    }
    const action = this.actionFromForm(value, actionDate);
    if (editing && spinOff) {
      this.confirmationService.confirm({
        header: this.translateService.instant('EDIT_SPIN_OFF'),
        message: this.translateService.instant('SPIN_OFF_CORRECTION_CONFIRM'),
        accept: () => this.save(action, ProcessedAction.UPDATED),
        reject: () => this.form().enableSubmit()
      });
    } else {
      this.save(action, editing ? ProcessedAction.UPDATED : ProcessedAction.CREATED);
    }
  }

  /** Preserve the saved successor ID of an applied merger. A currency-only target requests a fresh lookup. */
  private actionFromForm(value: Partial<SecurityActionFormValue>, actionDate: string): SecurityAction {
    const existing = this.actionToEdit();
    const note = value.note || null;
    const allotments = this.spinOff() ? allotmentsOfRows(this.allotmentRows(), existing?.allotments ?? []) : [];
    if (existing?.actionType === 'SPIN_OFF') {
      return { ...existing, note, allotments, ...this.historyBasisRequest(existing, value) };
    }
    if (existing && this.structureLocked()) {
      return {
        ...existing,
        note,
        mergerTaxTreatmentDe: existing.securityNew ? (value.mergerTaxTreatmentDe ?? null) : null
      };
    }
    const isinNew = this.spinOff() ? null : value.isinNew?.trim().toUpperCase() || null;
    const mergerWithShares = this.merger() && !!isinNew;
    const securityOld = this.selectedParent();
    return {
      idSecurityAction: existing?.idSecurityAction ?? null,
      actionType: this.actionType(),
      securityOld,
      isinOld: securityOld?.isin ?? null,
      securityNew: mergerWithShares ? { currency: value.successorCurrency ?? null } : null,
      isinNew,
      actionDate,
      fromFactor: isinNew ? (value.fromFactor ?? null) : null,
      toFactor: isinNew ? (value.toFactor ?? null) : null,
      fractionPrice: isinNew ? (value.fractionPrice ?? null) : null,
      cashAmount: this.merger() ? (value.cashAmount ?? null) : null,
      mergerTaxTreatmentDe: mergerWithShares ? (value.mergerTaxTreatmentDe ?? null) : null,
      note,
      allotments,
      affectedCount: existing?.affectedCount ?? 0,
      appliedCount: existing?.appliedCount ?? 0,
      createdBy: existing?.createdBy ?? null,
      creationTime: existing?.creationTime ?? null
    };
  }

  /**
   * Translates the history basis setting into the fields the server evaluates: a setting is sent with origin
   * ADMINISTRATOR, automatic with the stored automatic origin, or without origin when the administrator's setting is
   * to be withdrawn.
   */
  private historyBasisRequest(
    editing: SecurityAction,
    value: Partial<SecurityActionFormValue>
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
    this.saveRequest(action)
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
            this.messageToastService.showMessageI18n(
              InfoLevelType.WARNING,
              saved.actionType === 'MERGER' ? 'MERGER_SUCCESSOR_PRICE_MISSING' : 'ISIN_CHANGE_PAIR_PRICE_MISSING'
            );
          }
          this.closeDialog.emit(new ProcessedActionData(processed, saved));
        },
        error: () => {
          this.form().enableSubmit();
          this.reloadHint();
        }
      });
  }

  private saveRequest(action: SecurityAction): Observable<SecurityAction> {
    const detail = this.hintDetail();
    return detail
      ? this.securityActionService.recordFromHint(action, {
          hintId: detail.hint.idSecurityActionHint,
          hintRevision: detail.hint.revision,
          hintStep: this.drafts()[this.variant()]?.stepKey ?? null
        })
      : this.securityActionService.update(action);
  }

  /** Discards the paid result after a confirmation. The form is closed, because its proposal may no longer exist. */
  discardResearch(detail: SecurityActionHintDetail): void {
    this.confirmationService.confirm({
      header: this.translateService.instant('SECURITY_ACTION_RESEARCH_DISCARD'),
      message: this.translateService.instant('SECURITY_ACTION_RESEARCH_DISCARD_CONFIRM'),
      accept: () =>
        this.securityActionService
          .discardResearch(detail.hint)
          .pipe(this.untilDialogClosed())
          .subscribe({
            next: () => this.closeDialog.emit(new ProcessedActionData(ProcessedAction.NO_CHANGE)),
            error: () => this.reloadHint()
          })
    });
  }

  /** After a refused recording the hint may be another one. The entries of the user stay. */
  private reloadHint(): void {
    const known = this.hintDetail();
    if (!known) return;
    this.securityActionService
      .getHint(known.hint.idSecurityActionHint)
      .pipe(this.untilDialogClosed())
      .subscribe({
        next: (detail) => {
          if (detail.hint.revision !== known.hint.revision) {
            this.hintDetail.set(detail);
            this.showInfo('SECURITY_ACTION_HINT_RELOADED');
          }
        },
        error: () => {}
      });
  }
}
