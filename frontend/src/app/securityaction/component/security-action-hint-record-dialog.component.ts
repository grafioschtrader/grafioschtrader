import { afterNextRender, Component, DestroyRef, inject, OnInit, output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { SelectModule } from '@openng/optimus-ui/select';
import { forkJoin } from 'rxjs';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { ValueKeyHtmlSelectOptions } from '../../lib/dynamic-form/models/value.key.html.select.options';
import { AppHelper } from '../../lib/helper/app.helper';
import { Helper } from '../../lib/helper/helper';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { MessageToastService } from '../../lib/message/message.toast.service';
import {
  chooseTax,
  completeChains,
  HintChainStep,
  HintTaxChoice,
  RecordableHint,
  RecordableStep,
  SecurityActionDraft,
  statedBy,
  taxesOf
} from '../model/security-action-hint';
import { TranslateValue } from '../../lib/datashowbase/column.config';
import { SpinOffTaxTreatmentDe } from '../model/security-action.model';
import { SecurityActionService } from '../service/security-action.service';

/** A security that takes the place of the old one or is delivered in addition to it. */
interface StepTarget {
  isin: string;
  ratio: string;
  /** The cost share of a spin-off target. */
  share: string;
  /** The tax treatment the sources agree on, null for another action than a spin-off. */
  stated: HintTaxChoice | null;
}

/** One step as it would be recorded, with what identifies it for the server. */
type RecordableRow = HintChainStep & {
  rowId: string;
  revision: number;
  stepKey: string;
  name: string;
  actionType: string;
  actionDate: string | null;
  isinOld: string;
  targets: StepTarget[];
  cashAmount: number | null;
  fractionPrice: number | null;
  holders: number;
  concerned: number | null;
  note: string;
  hintSources: string;
};

/**
 * Lets the administrator tick the security actions to record without opening a form for each. The table shows every value
 * that is recorded, who states it and how many tenants it concerns. Actions that follow one another have a row each and
 * are recorded in order. A spin-off can be ticked once every target has a tax treatment. Nothing is ticked at first,
 * because a recorded action applies to all tenants.
 */
@Component({
  selector: 'security-action-hint-record',
  imports: [ButtonModule, ConfigurableTableComponent, DialogModule, FormsModule, SelectModule, TranslatePipe],
  template: `
    <p-dialog
      [header]="'SECURITY_ACTION_HINTS_RECORD' | translate"
      [visible]="true"
      [style]="{ width: '110rem', maxWidth: '96vw' }"
      [modal]="true"
      (onHide)="closeDialog.emit(false)">
      <p>{{ 'SECURITY_ACTION_HINTS_RECORD_CHECK' | translate }}</p>
      @if (loaded() && !rows().length) {
        <p role="status">{{ 'SECURITY_ACTION_HINTS_RECORD_NONE' | translate }}</p>
      } @else {
        <configurable-table
          [data]="rows()"
          [fields]="fields"
          [fieldsRevision]="fieldsRevision()"
          dataKey="rowId"
          selectionMode="multiple"
          [selection]="chosen()"
          (selectionChange)="choose($event)"
          [rowSelectableFn]="isSelectable"
          [loading]="!loaded()"
          [valueGetterFn]="valueGetter"
          [baseLocale]="baseLocale"
          [customSortFn]="customSorter"
          [multiSortMeta]="multiSortMeta"
          [contextMenuEnabled]="false"
          scrollHeight="60vh">
          <ng-template #iconCell let-row>
            @for (target of row.targets; track target.isin) {
              <div class="step-target" (click)="target.stated && $event.stopPropagation()">
                <span>{{ target.isin }}</span>
                <span>{{ target.ratio }}</span>
                <span>{{ target.share }}</span>
                @if (target.stated; as stated) {
                  <p-select
                    [options]="taxTreatments()"
                    optionLabel="value"
                    optionValue="key"
                    [ngModel]="taxOf(row, stated).taxTreatmentDe"
                    (onChange)="setTax(row, stated, $event.value)"
                    [placeholder]="'TAX_TREATMENT_DE' | translate"
                    [ariaLabel]="('TAX_TREATMENT_DE' | translate) + ' ' + target.isin"
                    appendTo="body"
                    size="small" />
                }
              </div>
            }
          </ng-template>
        </configurable-table>
      }
      <ng-template #footer>
        <button pButton type="button" severity="secondary" (click)="closeDialog.emit(false)">
          <i class="pi pi-times" pButtonIcon></i>
          <span pButtonLabel>{{ 'CANCEL' | translate }}</span>
        </button>
        <button pButton type="button" [disabled]="!chosen().length || saving()" (click)="record()">
          <i class="pi pi-check" pButtonIcon></i>
          <span pButtonLabel>{{ 'SECURITY_ACTION_HINTS_RECORD_START' | translate: { count: chosen().length } }}</span>
        </button>
      </ng-template>
    </p-dialog>
  `,
  styles: `
    .step-target {
      display: grid;
      grid-template-columns: 8.5rem 4rem 4rem minmax(0, 1fr);
      align-items: center;
      gap: 0.25rem;
    }
    .step-target p-select {
      width: 100%;
      min-width: 0;
    }
  `
})
export class SecurityActionHintRecordDialogComponent extends TableConfigBase implements OnInit {
  private readonly securityActionService = inject(SecurityActionService);
  private readonly messageToastService = inject(MessageToastService);
  private readonly destroyRef = inject(DestroyRef);

  /** Emits true when recordings were started. */
  readonly closeDialog = output<boolean>();

  readonly rows = signal<RecordableRow[]>([]);
  readonly chosen = signal<RecordableRow[]>([]);
  readonly loaded = signal(false);
  readonly saving = signal(false);
  readonly taxTreatments = signal<ValueKeyHtmlSelectOptions[]>([]);
  /** The choices of the administrator that differ from the stated ones, by row and target. */
  private readonly taxes = signal<ReadonlyMap<string, HintTaxChoice>>(new Map());

  /** A row can be ticked when every target of it and of the steps before it has a tax treatment. */
  readonly isSelectable = (row: RecordableRow): boolean =>
    this.rows()
      .filter((other) => other.idHint === row.idHint && other.position <= row.position)
      .every((other) => this.taxesOfRow(other).every((tax) => tax.taxTreatmentDe != null));

  constructor() {
    super();
    this.addColumnFeqH(DataType.String, 'name', true, false, { width: 180 });
    this.addColumnFeqH(DataType.String, 'actionType', true, false, {
      width: 110,
      translateValues: TranslateValue.NORMAL
    });
    this.addColumnFeqH(DataType.DateString, 'actionDate', true, false, { width: 90 });
    this.addColumnFeqH(DataType.String, 'isinOld', true, false, { width: 140 });
    this.addColumn(DataType.None, 'targets', 'SECURITY_ACTION_RECORD_TARGETS', true, false, {
      width: 460,
      templateName: 'icon'
    });
    for (const amount of ['cashAmount', 'fractionPrice']) {
      this.addColumnFeqH(DataType.Numeric, amount, true, false, {
        width: 90,
        maxFractionDigits: this.gps.getMaxFractionDigits()
      });
    }
    this.addColumn(DataType.NumericInteger, 'holders', 'SECURITY_ACTION_RECORD_HOLDERS', true, false, { width: 90 });
    this.addColumn(DataType.NumericInteger, 'concerned', 'SECURITY_ACTION_RECORD_CONCERNED', true, false, {
      width: 90
    });
    this.addColumn(DataType.String, 'note', 'SECURITY_ACTION_RECORD_NOTE', true, false, { width: 220 });
    this.addColumnFeqH(DataType.String, 'hintSources', true, false, { width: 150 });
    this.multiSortMeta.push({ field: 'name', order: 1 }, { field: 'actionDate', order: 1 });
    this.prepareTableAndTranslate();
  }

  ngOnInit(): void {
    this.load();
  }

  /**
   * Takes over the ticks and completes their chains after the table has rendered them. The table regards a selection that
   * comes back in the same pass as its own and would not update the check marks of the added or removed rows.
   */
  choose(selection: RecordableRow | RecordableRow[] | null): void {
    const before = this.chosen();
    const after = Helper.multipleSelection(selection);
    this.chosen.set(after);
    const selectable = this.rows().filter(this.isSelectable);
    afterNextRender(() => this.chosen.set(completeChains(selectable, before, after)), { injector: this.injector });
  }

  /** The current tax treatment of a target. */
  taxOf(row: RecordableRow, stated: HintTaxChoice): HintTaxChoice {
    return this.taxes().get(this.taxKey(row, stated)) ?? stated;
  }

  setTax(row: RecordableRow, stated: HintTaxChoice, treatment: SpinOffTaxTreatmentDe): void {
    this.taxes.update((taxes) => new Map(taxes).set(this.taxKey(row, stated), chooseTax(stated, treatment)));
  }

  /** Starts the recordings. Hints that have changed since they were read are left out by the server. */
  record(): void {
    this.saving.set(true);
    const requests = this.chosen()
      .filter((row) => row.position === 0)
      .map(({ idHint, revision, stepKey }) => {
        const steps = this.chosen().filter((row) => row.idHint === idHint);
        return {
          idHint,
          revision,
          stepKey,
          steps: steps.length,
          taxes: steps.flatMap((step) => this.taxesOfRow(step))
        };
      });
    this.securityActionService
      .recordHints(requests)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: ({ started, changed }) => {
          if (started) {
            this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'SECURITY_ACTION_HINTS_RECORD_STARTED', {
              count: started
            });
          }
          if (changed) {
            this.messageToastService.showMessageI18n(InfoLevelType.WARNING, 'SECURITY_ACTION_HINTS_RECORD_CHANGED', {
              count: changed
            });
          }
          this.closeDialog.emit(true);
        },
        error: () => this.saving.set(false)
      });
  }

  private taxKey(row: RecordableRow, { isinNew, currencyNew }: HintTaxChoice): string {
    return `${row.rowId} ${isinNew} ${currencyNew}`;
  }

  private taxesOfRow(row: RecordableRow): HintTaxChoice[] {
    return row.targets.flatMap((target) => (target.stated ? [this.taxOf(row, target.stated)] : []));
  }

  private load(): void {
    forkJoin([this.securityActionService.getRecordableHints(), this.securityActionService.getSpinOffTaxTreatments()])
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: ([recordable, taxTreatments]) => {
          this.taxTreatments.set(
            taxTreatments.map(({ key, value }) => ({ key, value: this.translateService.instant(value) }))
          );
          const rows = recordable.flatMap((hint) =>
            hint.steps.map((step, position) => this.toRow(hint, step, position))
          );
          this.createTranslatedValueStore(rows);
          this.rows.set(rows);
          this.loaded.set(true);
        },
        error: () => this.closeDialog.emit(false)
      });
  }

  private toRow({ hint }: RecordableHint, step: RecordableStep, position: number): RecordableRow {
    const { draft } = step;
    return {
      rowId: `${hint.idSecurityActionHint}#${position}`,
      idHint: hint.idSecurityActionHint,
      position,
      revision: hint.revision,
      stepKey: draft.stepKey,
      name: hint.name,
      actionType: draft.actionType,
      actionDate: draft.actionDate,
      isinOld: `${step.isinOld} ${step.currencyOld}`,
      targets: this.targetsOf(draft),
      cashAmount: draft.cashAmount,
      fractionPrice: draft.fractionPrice,
      holders: step.holders,
      concerned: step.concerned,
      note: this.noteOf(step),
      hintSources: statedBy(draft)
    };
  }

  private targetsOf(draft: SecurityActionDraft): StepTarget[] {
    const ratio = (from: number | null, to: number | null): string => (from && to ? `${from} : ${to}` : '');
    const own = draft.isinNew
      ? [
          {
            isin: `${draft.isinNew} ${draft.currencyNew ?? ''}`,
            ratio: ratio(draft.fromFactor, draft.toFactor),
            share: '',
            stated: null
          }
        ]
      : [];
    const stated = taxesOf(draft);
    return [
      ...own,
      ...draft.allotments.map((target, i) => ({
        isin: `${target.isinNew} ${target.currencyNew}`,
        ratio: ratio(target.fromFactor, target.toFactor),
        share:
          target.costAllocation == null
            ? ''
            : `${AppHelper.numberFormat(this.gps, target.costAllocation * 100, 4, 0)} %`,
        stated: stated[i]
      }))
    ];
  }

  private noteOf(step: RecordableStep): string {
    const notes: string[] = [];
    if (step.provisional) {
      notes.push(this.translateService.instant('SECURITY_ACTION_RECORD_PROVISIONAL'));
    }
    if (step.deliveredAfter) {
      notes.push(
        this.translateService.instant('SECURITY_ACTION_RECORD_DELIVERED_AFTER', {
          date: AppHelper.getDateByFormat(this.gps, step.deliveredAfter)
        })
      );
    }
    return notes.join(' ');
  }
}
