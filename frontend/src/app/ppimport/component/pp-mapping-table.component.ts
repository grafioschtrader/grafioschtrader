import {
  Component,
  computed,
  DestroyRef,
  effect,
  inject,
  input,
  linkedSignal,
  OnInit,
  output,
  signal,
  untracked
} from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { BaseSettings } from '../../lib/base.settings';
import { AppSettings } from '../../shared/app.settings';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { MenuItem } from '@openng/optimus-ui/api';
import { TableEditConfigBase } from '../../lib/datashowbase/table.edit.config.base';
import { EditableTableComponent, FieldValueChangeEvent } from '../../lib/datashowbase/editable-table.component';
import { EditInputType } from '../../lib/datashowbase/column.config';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { IGlobalMenuAttach, PanelClickEvent } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../lib/mainmenubar/service/active.panel.service';
import { AppHelpIds } from '../../shared/help/help.ids';
import type { EditRow, EditSection, ListingAction } from '../model/pp-mapping-draft';

/** Edits one homogeneous mapping section and publishes its actions in the active GT panel. */
@Component({
  selector: 'pp-mapping-table',
  imports: [EditableTableComponent],
  template: `<editable-table
    [data]="tableRows()"
    [immutableBatch]="true"
    [selection]="selected()"
    [containerClass]="{ 'data-container': true, 'active-border': isActivated(), 'passiv-border': !isActivated() }"
    [fields]="fields"
    [fieldsRevision]="fieldsRevision()"
    dataKey="id"
    [batchMode]="true"
    [showEditColumn]="false"
    [scrollable]="false"
    [baseLocale]="baseLocale"
    [valueGetterFn]="valueGetter"
    [customSortFn]="customSorter"
    [contextMenuAppendTo]="'body'"
    [contextMenuEnabled]="listings()"
    [showContextMenu]="listings()"
    [contextMenuItems]="menu()"
    (componentClick)="onComponentClick($event)"
    (rowContext)="select($event)"
    (selectionChange)="select($event)"
    (fieldValueChange)="changed.emit($event)" />`
})
export class PpMappingTableComponent<T extends EditRow>
  extends TableEditConfigBase
  implements IGlobalMenuAttach, OnInit
{
  /** Typed rows and editor metadata for this section. */
  readonly section = input.required<EditSection<T>>();
  /** Enables the listing-specific search and creation actions. */
  readonly listings = input(false);
  /** Prevent edits and dialog commands while the server is processing the snapshot. */
  readonly busy = input.required<boolean>();
  /** Translated import actions kept available while this panel is active. */
  readonly commands = input.required<MenuItem[]>();
  /** Complete replacement row for the owning draft. */
  readonly changed = output<FieldValueChangeEvent<T>>();
  /** Requested instrument lookup or creation, keyed by PP UUID. */
  readonly action = output<ListingAction>();
  /** Local sortable array keeps the owner's ordering stable. */
  readonly tableRows = computed(() => [...this.section().rows]);
  /** Resolve the selected key against fresh data, clearing a vanished row. */
  readonly selected = linkedSignal<T[], T | null>({
    source: this.tableRows,
    computation: (rows, prior) => rows.find((r) => r.id === prior?.value?.id) ?? null
  });
  /** Only a selected listing offers row-specific actions. */
  readonly menu = computed(() => (this.selected() && this.listings() && !this.busy() ? this.listingCommands() : []));
  private readonly listingCommands = signal<MenuItem[]>([]);
  private readonly panels = inject(ActivePanelService);
  private readonly language = toSignal(this.translateService.onLangChange);

  /** Keep the active menu synchronized when the request state or available commands change. */
  constructor() {
    super();
    inject(DestroyRef).onDestroy(() => this.panels.destroyPanel(this));
    effect((cleanup) => {
      this.language();
      if (!this.listings()) return;
      const selected = this.selected();
      const items: MenuItem[] = (selected?.excluded ? [] : ['PP_SEARCH', 'PP_CREATE']).map((key, index) => ({
        label: key + BaseSettings.DIALOG_MENU_SUFFIX,
        command: () => {
          const row = this.selected();
          if (row && !this.busy()) this.action.emit({ id: row.id, create: index === 1 });
        }
      }));
      if (selected?.excludable)
        items.push({
          label: selected.excluded ? 'PP_INCLUDE' : 'PP_EXCLUDE',
          command: () => this.action.emit({ id: selected.id, create: false, toggleExclude: true })
        });
      const sub = TranslateHelper.translateMenuItems$(items, this.translateService).subscribe((menu) =>
        this.listingCommands.set(menu)
      );
      cleanup(() => sub.unsubscribe());
    });
    effect(() => {
      this.commands();
      this.listingCommands();
      this.tableRows();
      this.busy();
      untracked(() => {
        if (this.isActivated()) this.resetMenu();
      });
    });
  }

  /** Configure typed displays, backend option providers and the portfolio name size from the login metadata. */
  ngOnInit(): void {
    for (const c of this.section().columns) {
      if (!c.options && c.kind !== 'name') {
        const type =
          c.kind === 'integer' ? DataType.NumericShowZero : c.kind === 'boolean' ? DataType.Boolean : DataType.String;
        this.addColumnFeqH(
          type,
          c.field,
          true,
          false,
          c.kind === 'boolean'
            ? { templateName: 'check' }
            : c.kind === 'integer'
              ? { minFractionDigits: 0, maxFractionDigits: 0 }
              : {}
        );
        continue;
      }
      const col = this.addEditColumnFeqH(DataType.String, c.field, c.kind === 'name');
      if (c.options) {
        const options = (row: T) =>
          this.section()
            .columns.find((column) => column.field === c.field)
            ?.options?.(row) ?? [];
        col.cec.canEditFn = (row: T) => !this.busy() && options(row).length > 0;
        col.fieldValueFN = (row: T) => options(row).find((option) => option.key === row[c.field])?.value ?? '';
        col.cec.inputType = EditInputType.Select;
        col.cec.optionsProviderFn = (row: T) => [{ key: '', value: '' }, ...options(row)];
      } else {
        col.cec.canEditFn = () => !this.busy();
        col.cec.maxLength = this.gps.getFieldSize(AppSettings.FIELD_SIZE_MAX_Portfolio_Name);
      }
    }
    this.prepareTableAndTranslate();
  }

  /**
   * Activate the row targeted by the mouse or keyboard.
   * @param row Selected row, or null on deselection.
   */
  select(row: T | null): void {
    this.selected.set(row);
    this.resetMenu();
  }
  /** Publish both the section actions and the parent import commands. */
  private resetMenu(): void {
    this.panels.activatePanel(this, { showMenu: null, editMenu: [...this.commands(), ...this.menu()] });
  }
  /**
   * Preserve this panel's activation while the event bubbles through the parent.
   * @param event Native click with the GT consumption marker.
   */
  onComponentClick(event: PanelClickEvent): void {
    if (!event.consumedGT) {
      event.consumedGT = true;
      this.resetMenu();
    }
  }
  /** @returns The help page for the complete import workflow. */
  getHelpContextId(): string {
    return AppHelpIds.HELP_PP_IMPORT;
  }
  /** @returns Whether this table owns the main menu. */
  isActivated(): boolean {
    return this.panels.isActivated(this);
  }
  /** Optimus dismisses the table popup on outside clicks. */
  hideContextMenu(): void {}
  /** Panel highlighting follows the active panel signal. */
  callMeDeactivate(): void {}
}
