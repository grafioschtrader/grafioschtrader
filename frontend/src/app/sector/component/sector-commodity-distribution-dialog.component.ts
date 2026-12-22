import { Component, computed, inject, signal } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { DynamicDialogConfig, DynamicDialogRef } from '@openng/optimus-ui/dynamicdialog';

import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import { AppHelpIds } from '../../shared/help/help.ids';
import { ALL_COMMODITY_GROUPS, isEconomicCommodityGroup } from '../../shared/types/commodity.group';
import { commodityTypesForGroup } from '../../shared/types/commodity.type';
import type { SectorCommodityDistributionEntry, SectorPanelCommodityWeight } from '../model/sector.panel';

/** Data passed to the manual commodity distribution dialog. */
export interface SectorCommodityDistributionData {
  weights: SectorPanelCommodityWeight[];
  reason: string | null;
}

/** Result emitted when the manual commodity distribution dialog is saved. */
export interface SectorCommodityDistributionResult {
  entries: SectorCommodityDistributionEntry[];
  reason: string;
}

/** One editable row of a manual commodity distribution. */
interface CommodityRow {
  id: number;
  commodityGroup: string;
  commodityType: string;
  percent: number | null;
}

const PERCENT_TOLERANCE = 1e-6;

/**
 * Manual commodity distribution editor for a COMMODITIES security. Each row selects a commodity group and a valid
 * commodity type within that group (or OTHER for a group remainder; fixed to OTHER for NON_COMMODITY and UNCLASSIFIED).
 * Percentages must sum to 100 % within PERCENT_TOLERANCE and include at least one economic commodity group.
 */
@Component({
  template: `
    <div class="d-flex flex-column gap-2">
      <div class="table-responsive">
        <table class="table table-sm align-middle mb-1">
          <thead>
            <tr>
              <th>{{ 'COMMODITY_GROUP' | translate }}</th>
              <th>{{ 'COMMODITY_TYPE' | translate }}</th>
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
                    [value]="row.commodityGroup"
                    (change)="onGroupChange(row.id, $event)">
                    @for (group of groups; track group) {
                      <option [value]="group">{{ group | translate }}</option>
                    }
                  </select>
                </td>
                <td>
                  <select
                    class="form-select form-select-sm"
                    [value]="row.commodityType"
                    [disabled]="typesFor(row.commodityGroup).length <= 1"
                    (change)="onTypeChange(row.id, $event)">
                    @for (type of typesFor(row.commodityGroup); track type) {
                      <option [value]="type">{{ type | translate }}</option>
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
        <div class="text-danger small">{{ 'COMMODITY_DUPLICATE_GROUP_TYPE' | translate }}</div>
      }
      @if (!hasEconomicRow()) {
        <div class="text-danger small">{{ 'COMMODITY_ECONOMIC_REQUIRED' | translate }}</div>
      }
      <div>
        <label class="form-label mb-1" for="commodityManualReason">{{ 'MANUAL_REASON' | translate }} *</label>
        <textarea
          id="commodityManualReason"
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
        <p-button [label]="'SAVE' | translate" [disabled]="!canSubmit()" (click)="submit()" />
      </div>
    </div>
  `,
  imports: [TranslateModule, ButtonModule]
})
export class SectorCommodityDistributionDialogComponent {
  private readonly dynamicDialogConfig = inject(DynamicDialogConfig);
  private readonly dynamicDialogRef = inject(DynamicDialogRef);
  private readonly gps = inject(GlobalparameterService);

  private readonly data: SectorCommodityDistributionData = this.dynamicDialogConfig.data;
  readonly groups = ALL_COMMODITY_GROUPS;

  private nextRowId = 1;
  readonly rows = signal<CommodityRow[]>(this.createInitialRows());
  readonly reason = signal<string>(this.data.reason ?? '');

  readonly totalPercent = computed<number>(() =>
    this.rows().reduce((acc, row) => acc + (row.percent !== null && Number.isFinite(row.percent) ? row.percent : 0), 0)
  );
  readonly formattedTotal = computed<string>(() => Number(this.totalPercent().toFixed(4)).toString());
  readonly sumValid = computed<boolean>(() => Math.abs(this.totalPercent() - 100) <= PERCENT_TOLERANCE);
  readonly hasDuplicateKey = computed<boolean>(() => {
    const seen = new Set<string>();
    for (const row of this.rows()) {
      const key = `${row.commodityGroup}:${row.commodityType}`;
      if (seen.has(key)) {
        return true;
      }
      seen.add(key);
    }
    return false;
  });
  readonly hasEconomicRow = computed<boolean>(() =>
    this.rows().some(
      (r) =>
        isEconomicCommodityGroup(r.commodityGroup) &&
        r.percent !== null &&
        Number.isFinite(r.percent) &&
        r.percent !== 0
    )
  );
  readonly canSubmit = computed<boolean>(() => {
    const list = this.rows();
    const note = this.reason().trim();
    return (
      list.length > 0 &&
      list.every(
        (r) =>
          this.typesFor(r.commodityGroup).includes(r.commodityType) &&
          r.percent !== null &&
          Number.isFinite(r.percent) &&
          r.percent !== 0
      ) &&
      !this.hasDuplicateKey() &&
      this.hasEconomicRow() &&
      this.sumValid() &&
      note.length > 0 &&
      note.length <= 255
    );
  });

  helpLink(): void {
    this.gps.toExternalHelpWebpage(this.gps.getUserLang(), AppHelpIds.HELP_SECTOR_PANEL);
  }

  typesFor(group: string): readonly string[] {
    return commodityTypesForGroup(group);
  }

  addRow(): void {
    const used = new Set(this.rows().map((r) => `${r.commodityGroup}:${r.commodityType}`));
    let commodityGroup: string = this.groups[0];
    let commodityType: string = this.typesFor(commodityGroup)[0];
    outer: for (const g of this.groups) {
      for (const t of this.typesFor(g)) {
        if (!used.has(`${g}:${t}`)) {
          commodityGroup = g;
          commodityType = t;
          break outer;
        }
      }
    }
    this.rows.update((list) => [...list, { id: this.nextRowId++, commodityGroup, commodityType, percent: null }]);
  }

  removeRow(id: number): void {
    this.rows.update((list) => list.filter((row) => row.id !== id));
  }

  onGroupChange(id: number, event: Event): void {
    const target = event.target;
    if (target instanceof HTMLSelectElement) {
      const commodityGroup = target.value;
      const options = this.typesFor(commodityGroup);
      this.rows.update((list) =>
        list.map((row) =>
          row.id === id
            ? {
                ...row,
                commodityGroup,
                commodityType: options.includes(row.commodityType) ? row.commodityType : options[0]
              }
            : row
        )
      );
    }
  }

  onTypeChange(id: number, event: Event): void {
    const target = event.target;
    if (target instanceof HTMLSelectElement) {
      this.rows.update((list) => list.map((row) => (row.id === id ? { ...row, commodityType: target.value } : row)));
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

  submit(): void {
    if (!this.canSubmit()) {
      return;
    }
    const entries: SectorCommodityDistributionEntry[] = this.rows().map((row) => ({
      commodityGroup: row.commodityGroup,
      commodityType: row.commodityType,
      weight: (row.percent ?? 0) / 100
    }));
    const result: SectorCommodityDistributionResult = { entries, reason: this.reason().trim() };
    this.dynamicDialogRef.close(result);
  }

  private createInitialRows(): CommodityRow[] {
    if (this.data.weights.length > 0) {
      return this.data.weights.map((w) => ({
        id: this.nextRowId++,
        commodityGroup: w.commodityGroup,
        commodityType: w.commodityType,
        percent: +(w.weight * 100).toFixed(4)
      }));
    }
    return [{ id: this.nextRowId++, commodityGroup: 'PRECIOUS_METALS', commodityType: 'GOLD', percent: 100 }];
  }
}
