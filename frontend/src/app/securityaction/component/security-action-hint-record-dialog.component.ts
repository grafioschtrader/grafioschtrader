import { Component, DestroyRef, inject, OnInit, output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { Helper } from '../../lib/helper/helper';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { MessageToastService } from '../../lib/message/message.toast.service';
import { HintRecordRequest, statedBy } from '../model/security-action-hint';
import { SecurityActionService } from '../service/security-action.service';

/** One ISIN change as it would be recorded, with what identifies it for the server. */
type RecordableRow = HintRecordRequest & {
  name: string;
  currency: string;
  isinOld: string;
  isinNew: string | null;
  actionDate: string | null;
  fromFactor: number | null;
  toFactor: number | null;
  fractionPrice: number | null;
  hintSources: string;
};

/**
 * Lets the administrator tick the ISIN changes to record without opening a form for each. The table shows every value
 * that is recorded and who states it. Nothing is ticked at first, because a recorded action applies to all tenants.
 */
@Component({
  selector: 'security-action-hint-record',
  imports: [ButtonModule, ConfigurableTableComponent, DialogModule, TranslatePipe],
  template: `
    <p-dialog
      [header]="'SECURITY_ACTION_HINTS_RECORD' | translate"
      [visible]="true"
      [style]="{ width: '80rem', maxWidth: '96vw' }"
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
          dataKey="idHint"
          selectionMode="multiple"
          [selection]="chosen()"
          (selectionChange)="choose($event)"
          [loading]="!loaded()"
          [valueGetterFn]="valueGetter"
          [baseLocale]="baseLocale"
          [customSortFn]="customSorter"
          [multiSortMeta]="multiSortMeta"
          [contextMenuEnabled]="false"
          scrollHeight="60vh" />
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

  constructor() {
    super();
    this.addColumnFeqH(DataType.String, 'name', true, false, { width: 220 });
    this.addColumnFeqH(DataType.String, 'currency', true, false, { width: 60 });
    this.addColumnFeqH(DataType.String, 'isinOld', true, false, { width: 110 });
    this.addColumnFeqH(DataType.String, 'isinNew', true, false, { width: 110 });
    this.addColumnFeqH(DataType.DateString, 'actionDate', true, false, { width: 90 });
    this.addColumnFeqH(DataType.NumericInteger, 'fromFactor', true, false, { width: 80 });
    this.addColumnFeqH(DataType.NumericInteger, 'toFactor', true, false, { width: 80 });
    this.addColumnFeqH(DataType.Numeric, 'fractionPrice', true, false, {
      width: 90,
      maxFractionDigits: this.gps.getMaxFractionDigits()
    });
    this.addColumnFeqH(DataType.String, 'hintSources', true, false, { width: 180 });
    this.multiSortMeta.push({ field: 'name', order: 1 });
    this.prepareTableAndTranslate();
  }

  ngOnInit(): void {
    this.load();
  }

  choose(selection: RecordableRow | RecordableRow[] | null): void {
    this.chosen.set(Helper.multipleSelection(selection));
  }

  /** Starts the recordings. Hints that have changed since they were read are left out by the server. */
  record(): void {
    this.saving.set(true);
    const requests = this.chosen().map(({ idHint, revision, stepKey }) => ({ idHint, revision, stepKey }));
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

  private load(): void {
    this.securityActionService
      .getRecordableHints()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (recordable) => {
          this.rows.set(
            recordable.map(({ hint, draft }) => ({
              idHint: hint.idSecurityActionHint,
              revision: hint.revision,
              stepKey: draft.stepKey,
              name: hint.name,
              currency: hint.currency,
              isinOld: hint.isinOld,
              isinNew: draft.isinNew,
              actionDate: draft.actionDate,
              fromFactor: draft.fromFactor,
              toFactor: draft.toFactor,
              fractionPrice: draft.fractionPrice,
              hintSources: statedBy(draft)
            }))
          );
          this.loaded.set(true);
        },
        error: () => this.closeDialog.emit(false)
      });
  }
}
