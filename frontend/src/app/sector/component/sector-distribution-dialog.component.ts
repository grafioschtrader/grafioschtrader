import { Component, computed, inject, OnInit, signal } from '@angular/core';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { DynamicDialogConfig, DynamicDialogRef } from '@openng/optimus-ui/dynamicdialog';

import { FieldConfig } from '../../lib/dynamic-form/models/field.config';
import { FormConfig } from '../../lib/dynamic-form/models/form.config';
import { SignalDynamicFormComponent } from '../../lib/dynamic-form/signal/signal-dynamic-form.component';
import { AppHelper } from '../../lib/helper/app.helper';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import { AppHelpIds } from '../../shared/help/help.ids';
import { DEBT_ONLY_SECTORS, EconomicSector, EconomicSectorName } from '../../shared/types/economic.sector';
import { SectorSleeve } from '../../shared/types/sector.sleeve';
import type { SectorDistributionEntry, SectorPanelWeight } from '../model/sector.panel';

/** Data passed to the dialog: the current distribution and reason, when they were entered manually. */
export interface SectorDistributionData {
  weights: SectorPanelWeight[];
  reason: string | null;
  assetclassType: string;
}

/** What the dialog closes with: signed fractions in HELD or keyed by sleeve and sector, plus the reason. */
export interface SectorDistributionResult {
  weights?: Record<string, number>;
  entries?: SectorDistributionEntry[];
  reason: string;
}

/** Percentages per sector key and the reason; a field per sector, named after the sector. */
type SectorDistributionModel = Record<string, number | string | null>;

/** One editable row of a multi-asset sleeve distribution. */
interface SleeveRow {
  id: number;
  sleeve: string;
  sector: string;
  percent: number | null;
}

const PERCENT_TOLERANCE = 1e-6;

/**
 * Manual sector distribution of a fund or of a private direct investment. Non-multi-asset instruments show one
 * percentage field per sector, all stored in HELD. Multi-asset instruments list editable rows of sleeve, sector and
 * percentage so the same sector can appear in several sleeves; the sum check covers all rows.
 */
@Component({
  template: `
    @if (!multiAsset) {
      <signal-dynamic-form
        [config]="config"
        [formConfig]="formConfig"
        [values]="startValues"
        #form="signalDynamicForm"
        (submitBt)="submitSingle($event)" />
    } @else {
      <div class="d-flex flex-column gap-2">
        <div class="table-responsive">
          <table class="table table-sm align-middle mb-1">
            <thead>
              <tr>
                <th>{{ 'SLEEVE' | translate }}</th>
                <th>{{ 'SECTOR' | translate }}</th>
                <th class="text-end">{{ 'WEIGHT' | translate }} (%)</th>
                <th></th>
              </tr>
            </thead>
            <tbody>
              @for (row of rows(); track row.id) {
                <tr>
                  <td>
                    <select
                      class="form-select form-select-sm"
                      [value]="row.sleeve"
                      (change)="onSleeveChange(row.id, $event)">
                      @for (sleeve of sleeves; track sleeve) {
                        <option [value]="sleeve">{{ sleeve | translate }}</option>
                      }
                    </select>
                  </td>
                  <td>
                    <select
                      class="form-select form-select-sm"
                      [value]="row.sector"
                      (change)="onSectorChange(row.id, $event)">
                      @if (!sectorsFor(row.sleeve).includes(row.sector)) {
                        <option value="" disabled></option>
                      }
                      @for (sector of sectorsFor(row.sleeve); track sector) {
                        <option [value]="sector">{{ sector | translate }}</option>
                      }
                    </select>
                  </td>
                  <td>
                    <input
                      type="number"
                      step="any"
                      class="form-control form-control-sm text-end"
                      [value]="row.percent ?? ''"
                      (input)="onPercentInput(row.id, $event)" />
                  </td>
                  <td class="text-end">
                    <p-button
                      size="small"
                      severity="secondary"
                      [text]="true"
                      [disabled]="rows().length <= 1"
                      (click)="removeRow(row.id)">
                      <i class="pi pi-trash" pButtonIcon></i>
                    </p-button>
                  </td>
                </tr>
              }
            </tbody>
          </table>
        </div>
        <div class="d-flex align-items-center justify-content-between">
          <p-button [label]="'SECTOR_ADD_ROW' | translate" size="small" severity="secondary" (click)="addRow()" />
          <div [class.text-danger]="!sumValid()">
            <strong>{{ 'SECTOR_WEIGHT_SUM' | translate }}:</strong> {{ formattedTotal() }} %
          </div>
        </div>
        @if (hasDuplicateKey()) {
          <div class="text-danger small">{{ 'SECTOR_DUPLICATE_SLEEVE_SECTOR' | translate }}</div>
        }
        <div>
          <label class="form-label mb-1" for="manualReason">{{ 'MANUAL_REASON' | translate }} *</label>
          <textarea
            id="manualReason"
            class="form-control form-control-sm"
            rows="2"
            maxlength="255"
            [value]="reason()"
            (input)="onReasonInput($event)"></textarea>
        </div>
        <div class="d-flex align-items-center justify-content-end gap-2 mt-2">
          <p-button [rounded]="true" (click)="helpLink()">
            <i class="pi pi-question" pButtonIcon></i>
          </p-button>
          <p-button [label]="'SAVE' | translate" [disabled]="!canSubmitMulti()" (click)="submitMulti()" />
        </div>
      </div>
    }
  `,
  imports: [SignalDynamicFormComponent, TranslateModule, ButtonModule]
})
export class SectorDistributionDialogComponent implements OnInit {
  private static readonly SECTORS = Object.keys(EconomicSector).filter((key): key is EconomicSectorName =>
    isNaN(Number(key))
  );
  private static readonly EQUITY_SECTORS = SectorDistributionDialogComponent.SECTORS.filter(
    (key) => !DEBT_ONLY_SECTORS.includes(key)
  );
  private static readonly SLEEVES = Object.keys(SectorSleeve).filter((key) => isNaN(Number(key)));

  private readonly dynamicDialogConfig = inject(DynamicDialogConfig);
  private readonly dynamicDialogRef = inject(DynamicDialogRef);
  private readonly translateService = inject(TranslateService);
  private readonly gps = inject(GlobalparameterService);

  private readonly data: SectorDistributionData = this.dynamicDialogConfig.data;
  readonly multiAsset = this.data.assetclassType === 'MULTI_ASSET';
  private readonly sectors = this.sectorsFor('HELD');
  readonly sleeves = SectorDistributionDialogComponent.SLEEVES;

  formConfig: FormConfig = AppHelper.getDefaultFormConfig(this.gps, 6, this.helpLink.bind(this));
  config: FieldConfig[] = [];
  readonly startValues: SectorDistributionModel = this.createStartValues();

  private nextRowId = 1;
  readonly rows = signal<SleeveRow[]>(this.createInitialRows());
  readonly reason = signal<string>(this.data.reason ?? '');

  readonly totalPercent = computed<number>(() =>
    this.rows().reduce((acc, row) => acc + (row.percent !== null && Number.isFinite(row.percent) ? row.percent : 0), 0)
  );
  readonly formattedTotal = computed<string>(() => Number(this.totalPercent().toFixed(4)).toString());
  readonly sumValid = computed<boolean>(() => Math.abs(this.totalPercent() - 100) <= PERCENT_TOLERANCE);
  readonly hasDuplicateKey = computed<boolean>(() => {
    const seen = new Set<string>();
    for (const row of this.rows()) {
      const key = `${row.sleeve}:${row.sector}`;
      if (seen.has(key)) {
        return true;
      }
      seen.add(key);
    }
    return false;
  });
  readonly canSubmitMulti = computed<boolean>(() => {
    const list = this.rows();
    const note = this.reason().trim();
    return (
      list.length > 0 &&
      list.every(
        (r) =>
          this.sectorsFor(r.sleeve).includes(r.sector) &&
          r.percent !== null &&
          Number.isFinite(r.percent) &&
          r.percent !== 0
      ) &&
      !this.hasDuplicateKey() &&
      this.sumValid() &&
      note.length > 0 &&
      note.length <= 255
    );
  });

  ngOnInit(): void {
    if (!this.multiAsset) {
      const fields: FieldConfig[] = this.sectors.map((sector) =>
        DynamicFieldHelper.createFieldInputNumber(sector, sector, false, 4, 4, true, { fieldSuffix: '%' })
      );
      this.config = [
        ...fields,
        DynamicFieldHelper.createFieldTextareaInputStringHeqF('manualReason', 255, true),
        DynamicFieldHelper.createSubmitButton()
      ];
      TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config, false);
    }
  }

  helpLink(): void {
    this.gps.toExternalHelpWebpage(this.gps.getUserLang(), AppHelpIds.HELP_SECTOR_PANEL);
  }

  /** The held sleeve inherits the asset class of the instrument. */
  sectorsFor(sleeve: string): readonly string[] {
    return sleeve === 'EQUITIES' || (sleeve === 'HELD' && this.data.assetclassType === 'EQUITIES')
      ? SectorDistributionDialogComponent.EQUITY_SECTORS
      : SectorDistributionDialogComponent.SECTORS;
  }

  addRow(): void {
    const used = new Set(this.rows().map((r) => `${r.sleeve}:${r.sector}`));
    let sleeve = 'EQUITIES';
    let sector = this.sectors[0];
    outer: for (const s of this.sleeves) {
      for (const sec of this.sectorsFor(s)) {
        if (!used.has(`${s}:${sec}`)) {
          sleeve = s;
          sector = sec;
          break outer;
        }
      }
    }
    this.rows.update((list) => [...list, { id: this.nextRowId++, sleeve, sector, percent: null }]);
  }

  removeRow(id: number): void {
    this.rows.update((list) => list.filter((row) => row.id !== id));
  }

  onSleeveChange(id: number, event: Event): void {
    const target = event.target;
    if (target instanceof HTMLSelectElement) {
      const sleeve = target.value;
      const options = this.sectorsFor(sleeve);
      this.rows.update((list) =>
        list.map((row) =>
          row.id === id ? { ...row, sleeve, sector: options.includes(row.sector) ? row.sector : '' } : row
        )
      );
    }
  }

  onSectorChange(id: number, event: Event): void {
    const target = event.target;
    if (target instanceof HTMLSelectElement) {
      this.rows.update((list) => list.map((row) => (row.id === id ? { ...row, sector: target.value } : row)));
    }
  }

  onPercentInput(id: number, event: Event): void {
    const target = event.target;
    if (target instanceof HTMLInputElement) {
      const trimmed = target.value.trim();
      const parsed = trimmed === '' ? null : Number(trimmed);
      const percent = parsed !== null && Number.isFinite(parsed) ? parsed : null;
      this.rows.update((list) => list.map((row) => (row.id === id ? { ...row, percent } : row)));
    }
  }

  onReasonInput(event: Event): void {
    const target = event.target;
    if (target instanceof HTMLTextAreaElement) {
      this.reason.set(target.value);
    }
  }

  submitSingle(value: { [name: string]: unknown }): void {
    const weights: Record<string, number> = {};
    this.sectors.forEach((sector) => {
      const percent = value[sector];
      if (typeof percent === 'number' && percent !== 0) {
        weights[sector] = percent / 100;
      }
    });
    const result: SectorDistributionResult = { weights, reason: String(value['manualReason'] ?? '') };
    this.dynamicDialogRef.close(result);
  }

  submitMulti(): void {
    if (!this.canSubmitMulti()) {
      return;
    }
    const entries: SectorDistributionEntry[] = this.rows().map((row) => ({
      sleeve: row.sleeve,
      sector: row.sector,
      weight: (row.percent ?? 0) / 100
    }));
    const result: SectorDistributionResult = { entries, reason: this.reason().trim() };
    this.dynamicDialogRef.close(result);
  }

  private createStartValues(): SectorDistributionModel {
    const values: SectorDistributionModel = { manualReason: this.data.reason };
    this.data.weights.forEach((w) => (values[w.sector] = +(w.weight * 100).toFixed(4)));
    return values;
  }

  private createInitialRows(): SleeveRow[] {
    if (this.data.weights.length > 0) {
      return this.data.weights.map((w) => ({
        id: this.nextRowId++,
        sleeve: w.sleeve,
        sector: w.sector,
        percent: +(w.weight * 100).toFixed(4)
      }));
    }
    return [{ id: this.nextRowId++, sleeve: 'EQUITIES', sector: this.sectors[0], percent: null }];
  }
}
