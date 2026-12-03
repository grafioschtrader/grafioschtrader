import { Component, effect, inject, input, linkedSignal, output, signal, untracked, viewChild } from '@angular/core';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { DialogService } from '@openng/optimus-ui/dynamicdialog';
import { EditableTableComponent } from '../../lib/datashowbase/editable-table.component';
import { EditableColumnConfig, EditInputType, TranslateValue } from '../../lib/datashowbase/column.config';
import { TableEditConfigBase } from '../../lib/datashowbase/table.edit.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { ValueKeyHtmlSelectOptions } from '../../lib/dynamic-form/models/value.key.html.select.options';
import { Security } from '../../entities/security';
import { SupplementCriteria } from '../../securitycurrency/model/supplement.criteria';
import { SecuritycurrencySearchAndSetDialogComponent } from '../../securitycurrency/component/securitycurrency-search-and-set-dialog.component';
import { MAX_SPIN_OFF_ALLOTMENTS, SpinOffAllotmentRow } from '../model/spin-off-allotment.row';

/**
 * Editable table of the targets of a spin-off: ISIN and trading currency or a selected instrument, the ratio, the
 * economic allocation with its source, the German treatment and an optional German allocation. While an application
 * of the spin-off is active, targets and ratios are locked and no target can be added or removed.
 */
@Component({
  selector: 'spin-off-allotment-table',
  template: `
    <div class="d-flex align-items-center gap-2 mt-2 mb-1">
      <h5 class="m-0">{{ 'SPIN_OFF_TARGETS' | translate }}</h5>
      <p-button
        [rounded]="true"
        [text]="true"
        [disabled]="structureLocked() || rows().length >= maxRows"
        [ariaLabel]="'SPIN_OFF_ADD_TARGET' | translate"
        (onClick)="entityTable.addNewRow()">
        <i class="pi pi-plus" pButtonIcon></i>
      </p-button>
      <p-button
        [rounded]="true"
        [text]="true"
        [disabled]="structureLocked() || rows().length >= maxRows"
        [ariaLabel]="'SPIN_OFF_SELECT_TARGET' | translate"
        (onClick)="selectInstrument()">
        <i class="pi pi-search" pButtonIcon></i>
      </p-button>
      <p-button
        [rounded]="true"
        [text]="true"
        severity="danger"
        [disabled]="structureLocked() || selected() == null"
        [ariaLabel]="'SPIN_OFF_REMOVE_TARGET' | translate"
        (onClick)="removeSelected()">
        <i class="pi pi-trash" pButtonIcon></i>
      </p-button>
    </div>
    <editable-table
      #entityTable
      [data]="rows()"
      (dataChange)="publish($event)"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="rowKey"
      [batchMode]="true"
      [startInEditMode]="true"
      [(selection)]="selected"
      [contextMenuEnabled]="false"
      [createNewEntityFn]="createNewRow"
      (fieldValueChange)="publish(entityTable.getData())"
      [valueGetterFn]="valueGetter"
      [customSortFn]="customSorter"
      [baseLocale]="baseLocale"
      [scrollable]="false"
      [containerClass]="''" />
  `,
  imports: [EditableTableComponent, ButtonModule, TranslateModule],
  providers: [DialogService]
})
export class SpinOffAllotmentTableComponent extends TableEditConfigBase {
  readonly maxRows = MAX_SPIN_OFF_ALLOTMENTS;
  readonly rowsInput = input<SpinOffAllotmentRow[]>([], { alias: 'rows' });
  readonly rows = linkedSignal(() => this.rowsInput());
  readonly currencies = input<ValueKeyHtmlSelectOptions[]>([]);
  readonly taxTreatments = input<ValueKeyHtmlSelectOptions[]>([]);
  /** True while an application of the spin-off is active: targets and ratios cannot change */
  readonly structureLocked = input(false);
  readonly rowsChange = output<SpinOffAllotmentRow[]>();
  readonly selected = signal<SpinOffAllotmentRow | null>(null);
  readonly entityTable = viewChild<EditableTableComponent<SpinOffAllotmentRow>>('entityTable');

  private readonly dialogService = inject(DialogService);
  private readonly translate = inject(TranslateService);
  private readonly supplementCriteria = new SupplementCriteria(true, false);
  private readonly currencyColumn: EditableColumnConfig;
  private readonly treatmentColumn: EditableColumnConfig;
  private nextKey = -1000;

  constructor() {
    super();
    this.addColumnFeqH(DataType.String, 'name', true, false, { width: 160 });
    const structural = (row: SpinOffAllotmentRow) => !this.structureLocked() && row.securityNew == null;
    const isin = this.addEditColumn(DataType.String, 'isinNew', 'ISIN', true, { width: 130 });
    isin.cec.canEditFn = structural;
    isin.cec.maxLength = 12;
    const currency = this.addEditColumn(DataType.String, 'currency', 'CURRENCY', true, { width: 90 });
    currency.cec.inputType = EditInputType.Select;
    currency.cec.canEditFn = structural;
    this.currencyColumn = currency;
    for (const field of ['fromFactor', 'toFactor']) {
      const ratio = this.addEditColumnFeqH(DataType.NumericInteger, field, true, { width: 80 });
      ratio.cec.min = 1;
      ratio.cec.canEditFn = () => !this.structureLocked();
    }
    const allocation = this.addEditColumn(DataType.Numeric, 'costAllocationPercent', 'COST_ALLOCATION', true, {
      width: 110,
      headerSuffix: '%'
    });
    allocation.cec.inputType = EditInputType.InputNumber;
    allocation.cec.maxFractionDigits = 8;
    allocation.cec.min = 0;
    allocation.cec.max = 100;
    const source = this.addEditColumnFeqH(DataType.String, 'costAllocationSource', false, { width: 180 });
    source.cec.maxLength = 255;
    const treatment = this.addEditColumnFeqH(DataType.String, 'taxTreatmentDe', true, {
      width: 170,
      translateValues: TranslateValue.NORMAL
    });
    treatment.cec.inputType = EditInputType.Select;
    this.treatmentColumn = treatment;
    const allocationDe = this.addEditColumn(DataType.Numeric, 'costAllocationDePercent', 'COST_ALLOCATION_DE', false, {
      width: 110,
      headerSuffix: '%'
    });
    allocationDe.cec.inputType = EditInputType.InputNumber;
    allocationDe.cec.maxFractionDigits = 8;
    allocationDe.cec.min = 0;
    allocationDe.cec.max = 100;
    this.prepareTableAndTranslate();
    effect(() => {
      const currencies = this.currencies();
      const treatments = this.taxTreatments();
      untracked(() => {
        this.currencyColumn.cec.valueKeyHtmlOptions = currencies;
        this.treatmentColumn.cec.valueKeyHtmlOptions = treatments;
        this.notifyViewChanged();
      });
    });
    effect(() => {
      const rows = this.rows();
      untracked(() => this.createTranslatedValueStoreAndFilterField(rows));
    });
  }

  readonly createNewRow = (): SpinOffAllotmentRow => ({
    rowKey: null,
    idSecurityActionAllotment: null,
    securityNew: null,
    name: null,
    isinNew: null,
    currency: null,
    fromFactor: null,
    toFactor: null,
    costAllocationPercent: null,
    costAllocationSource: null,
    taxTreatmentDe: null,
    costAllocationDePercent: null
  });

  /** Publishes the edited rows as a new array, so that the dialog recomputes the remaining shares. */
  publish(rows: SpinOffAllotmentRow[]): void {
    this.rows.set(rows);
    this.rowsChange.emit([...rows]);
  }

  /** Adds a row for an instrument selected in the search dialog; its ISIN and currency come from the instrument. */
  selectInstrument(): void {
    const ref = this.dialogService.open(SecuritycurrencySearchAndSetDialogComponent, {
      header: this.translate.instant('SET_SECURITY'),
      width: '720px',
      resizable: false,
      modal: true,
      closable: true,
      closeOnEscape: true,
      focusOnShow: false,
      data: { supplementCriteria: this.supplementCriteria }
    });
    ref?.onClose.subscribe((security: Security | null) => {
      if (!security) return;
      this.publish([
        ...(this.entityTable()?.getData() ?? this.rows()),
        {
          ...this.createNewRow(),
          rowKey: this.nextKey--,
          securityNew: security,
          name: security.name ?? null,
          isinNew: security.isin ?? null,
          currency: security.currency ?? null
        }
      ]);
    });
  }

  removeSelected(): void {
    const selected = this.selected();
    if (selected == null) return;
    this.selected.set(null);
    this.publish((this.entityTable()?.getData() ?? this.rows()).filter((row) => row.rowKey !== selected.rowKey));
  }
}
