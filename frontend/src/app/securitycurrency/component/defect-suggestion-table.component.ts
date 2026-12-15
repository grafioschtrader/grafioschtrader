import { Component, computed, DestroyRef, effect, inject, input, output, signal, untracked } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateModule } from '@ngx-translate/core';
import { MenuItem } from '@openng/optimus-ui/api';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { Helper } from '../../lib/helper/helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import type { DefectSuggestion } from '../model/instrument-defect';

/** One suggestion as a table row; the domains are joined into one text. */
interface SuggestionRow {
  rowKey: string;
  sourceDomain: string;
  connectorId: string | null;
  urlExtension: string | null;
  productLink: string | null;
  suggestion: DefectSuggestion;
}

/**
 * Corrections that other GTNet instances offer for one defect, shown in the expanded row of the defect in the
 * instrument defects tab. Its context menu takes a selected suggestion over into the edit dialog of the security,
 * which the hosting tab opens.
 */
@Component({
  selector: 'defect-suggestion-table',
  template: `
    @let rowList = rows();
    @if (!loading() && rowList.length === 0) {
      <span>{{ 'NO_GTNET_CORRECTION_FOUND' | translate }}</span>
    } @else {
      <configurable-table
        [data]="rowList"
        [fields]="fields"
        [fieldsRevision]="fieldsRevision()"
        dataKey="rowKey"
        selectionMode="single"
        [selection]="selectedRow()"
        (selectionChange)="onSelectionChange($event)"
        [customSortFn]="customSorter"
        [multiSortMeta]="multiSortMeta"
        [valueGetterFn]="valueGetter"
        [baseLocale]="baseLocale"
        [loading]="loading()"
        [scrollable]="false"
        [contextMenuEnabled]="true"
        [contextMenuItems]="contextMenuItems()"
        [contextMenuAppendTo]="'body'"
        [showContextMenu]="true" />
    }
  `,
  imports: [TranslateModule, ConfigurableTableComponent]
})
export class DefectSuggestionTableComponent extends TableConfigBase {
  /** Suggestions of the defect; null while they are loaded. */
  readonly suggestions = input<DefectSuggestion[] | null>(null);
  /** Emits the suggestion the user takes over. */
  readonly takeOver = output<DefectSuggestion>();

  readonly loading = computed(() => this.suggestions() == null);
  readonly rows = computed<SuggestionRow[]>(() =>
    (this.suggestions() ?? []).map((s, index) => ({
      rowKey: String(index),
      sourceDomain: s.sourceDomains.join(', '),
      connectorId: s.connectorId,
      urlExtension: s.urlExtension,
      productLink: s.productLink,
      suggestion: s
    }))
  );
  readonly selectedRow = signal<SuggestionRow | null>(null);
  readonly contextMenuItems = signal<MenuItem[]>([]);

  private readonly destroyRef = inject(DestroyRef);
  private menuTemplate: MenuItem[] = [];

  constructor() {
    super();
    this.addColumnFeqH(DataType.String, 'sourceDomain', true, false, { width: 220 });
    this.addColumn(DataType.String, 'connectorId', 'CONNECTOR', true, false, { width: 200 });
    this.addColumnFeqH(DataType.String, 'urlExtension', true, false, { width: 200 });
    this.addColumnFeqH(DataType.String, 'productLink', true, false, { width: 320 });
    this.prepareTableAndTranslate();

    TranslateHelper.translateMenuItems$(
      [{ label: 'APPLY', command: () => this.takeOverSelected() }],
      this.translateService
    )
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((menuItems) => {
        this.menuTemplate = menuItems;
        this.publishMenu();
      });

    effect(() => {
      const rows = this.rows();
      untracked(() => {
        const key = this.selectedRow()?.rowKey;
        this.selectedRow.set(rows.find((row) => row.rowKey === key) ?? null);
        this.publishMenu();
      });
    });
  }

  onSelectionChange(selection: SuggestionRow | SuggestionRow[] | null): void {
    this.selectedRow.set(Helper.singleSelection(selection));
    this.publishMenu();
  }

  private takeOverSelected(): void {
    const row = this.selectedRow();
    if (row) {
      this.takeOver.emit(row.suggestion);
    }
  }

  /** The entry is available only with a selected suggestion. */
  private publishMenu(): void {
    const selected = this.selectedRow() != null;
    this.contextMenuItems.set(this.menuTemplate.map((item) => ({ ...item, disabled: !selected })));
  }
}
