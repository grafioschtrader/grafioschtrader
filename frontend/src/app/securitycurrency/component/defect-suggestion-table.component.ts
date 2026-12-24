import { Component, computed, DestroyRef, effect, inject, input, output, signal, untracked } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateModule } from '@ngx-translate/core';
import { MenuItem } from '@openng/optimus-ui/api';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { Helper } from '../../lib/helper/helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { BaseSettings } from '../../lib/base.settings';
import { TranslateValue } from '../../lib/datashowbase/column.config';
import { dateOfDefectSuggestion, describeDefectSuggestion } from '../model/defect-suggestion.text';
import { type DefectSuggestion, DefectSuggestionKind } from '../model/instrument-defect';

/** One suggestion as a table row; the domains are joined into one text, a local suggestion names this installation. */
interface SuggestionRow {
  rowKey: string;
  suggestionKind: DefectSuggestionKind;
  sourceDomain: string;
  description: string | null;
  date: string | null;
  connectorId: string | null;
  urlExtension: string | null;
  productLink: string | null;
  suggestion: DefectSuggestion;
}

/**
 * Corrections that this installation or other GTNet instances offer for one defect, shown in the expanded row of the defect in the
 * instrument defects tab, together with the security actions and earlier ends they recorded for the security as a
 * whole. Its context menu takes a selected suggestion over; the hosting tab opens the edit dialog of the security or,
 * for a security action, the create dialog of security actions. Only an administrator is offered to adopt a security
 * action, because only an administrator may record one.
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

  /** Formats the cash amount per old share of a merger in the description. */
  private readonly cashAmountField = ShowRecordConfigBase.createColumnConfig(
    DataType.Numeric,
    'value',
    null,
    true,
    false,
    {
      maxFractionDigits: this.gps.getMaxFractionDigits()
    }
  );
  readonly loading = computed(() => this.suggestions() == null);
  readonly rows = computed<SuggestionRow[]>(() =>
    (this.suggestions() ?? []).map((s, index) => ({
      rowKey: String(index),
      suggestionKind: s.kind,
      sourceDomain: s.local ? this.translateService.instant('DEFECT_SOURCE_LOCAL') : s.sourceDomains.join(', '),
      description: describeDefectSuggestion(
        s,
        (key) => this.translateService.instant(key),
        (value) => this.getValueByPath({ value }, this.cashAmountField)
      ),
      date: dateOfDefectSuggestion(s),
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
    this.addColumnFeqH(DataType.String, 'suggestionKind', true, false, {
      width: 140,
      translateValues: TranslateValue.NORMAL
    });
    this.addColumnFeqH(DataType.String, 'sourceDomain', true, false, { width: 220 });
    this.addColumnFeqH(DataType.String, 'description', true, false, { width: 320 });
    this.addColumnFeqH(DataType.DateString, 'date', true, false, { width: 100 });
    this.addColumn(DataType.String, 'connectorId', 'CONNECTOR', true, false, { width: 200 });
    this.addColumnFeqH(DataType.String, 'urlExtension', true, false, { width: 200 });
    this.addColumnFeqH(DataType.String, 'productLink', true, false, { width: 320 });
    this.prepareTableAndTranslate();

    TranslateHelper.translateMenuItems$(
      [
        { label: 'APPLY', id: 'apply', command: () => this.takeOverSelected() },
        {
          label: 'ADOPT_SECURITY_ACTION' + BaseSettings.DIALOG_MENU_SUFFIX,
          id: 'adopt',
          command: () => this.takeOverSelected()
        }
      ],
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
        this.createTranslatedValueStore(rows);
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

  /**
   * Adopting a security action is offered only to an administrator; the other kinds are taken over with the general
   * entry. Both need a selected suggestion.
   */
  private publishMenu(): void {
    const kind = this.selectedRow()?.suggestionKind ?? null;
    const action = kind === DefectSuggestionKind.SECURITY_ACTION;
    this.contextMenuItems.set(
      this.menuTemplate.map((item) =>
        item.id === 'adopt'
          ? { ...item, visible: action && this.gps.hasRole(BaseSettings.ROLE_ADMIN) }
          : { ...item, visible: !action, disabled: kind == null }
      )
    );
  }
}
