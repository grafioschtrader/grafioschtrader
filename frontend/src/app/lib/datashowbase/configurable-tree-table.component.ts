import {
  AfterViewChecked,
  Component,
  contentChild,
  effect,
  ElementRef,
  inject,
  input,
  NgZone,
  OnDestroy,
  TemplateRef,
  output,
  model,
  computed,
  untracked
} from '@angular/core';
import { NgTemplateOutlet } from '@angular/common';
import { toClassString } from '../helper/css-class.helper';
import { FormsModule } from '@angular/forms';
import { TreeTableModule } from '@openng/optimus-ui/treetable';
import { TreeTablePaginatorState } from '@openng/optimus-ui/types/treetable';
import { ContextMenuModule } from '@openng/optimus-ui/contextmenu';
import { CheckboxModule } from '@openng/optimus-ui/checkbox';
import { TooltipModule } from '@openng/optimus-ui/tooltip';
import { InputNumberModule } from '@openng/optimus-ui/inputnumber';
import { InputNumberRefreshDirective } from '../dynamic-form/components/form-input/input-number-refresh.directive';
import { InputTextModule } from '@openng/optimus-ui/inputtext';
import { MenuItem, TreeNode } from '@openng/optimus-ui/api';
import { ColumnConfig, EditInputType } from './column.config';
import { createHeaderGroups, HeaderGroupItem } from './header.groups';
import { DataType } from '../dynamic-form/models/data.type';
import { BaseLocale } from '../dynamic-form/models/base.locale';
import { Helper } from '../helper/helper';
import { GainLossColor } from './gain-loss-color';

/**
 * Event data emitted when a tree table cell edit operation completes or is cancelled.
 */
export interface TreeTableCellEditEvent {
  /** The row data object that was edited */
  rowData: any;
  /** The column configuration of the edited field */
  field: ColumnConfig;
  /** The value before editing started */
  originalValue: any;
  /** The current value after editing (same as originalValue if cancelled) */
  newValue: any;
}

/**
 * Reusable tree table component providing standardized Optimus TreeTable functionality with column
 * configuration, sorting, selection, context menu support, and inline cell editing.
 *
 * This component is the tree-table counterpart to ConfigurableTableComponent. It eliminates
 * repetitive p-treeTable boilerplate by encapsulating common patterns while maintaining flexibility
 * through content projection and template customization.
 *
 * Key features:
 * - Column-based configuration using ColumnConfig
 * - Single row selection mode
 * - Sortable columns with optional disable
 * - Context menu integration
 * - Pagination support
 * - Inline cell editing via ColumnEditConfig (cec) on columns
 * - Custom cell templates via content projection (icon, check, greenRed, owner)
 * - Row class and style callbacks for conditional formatting
 *
 * Usage example (simple):
 * ```html
 * <configurable-tree-table
 *   [data]="treeNodes" [fields]="fields" [fieldsRevision]="fieldsRevision()" dataKey="uniqueKey"
 *   [valueGetterFn]="valueGetter">
 * </configurable-tree-table>
 * ```
 *
 * Usage example (with an expanded detail row):
 * ```html
 * <configurable-tree-table
 *   [data]="treeNodes" [fields]="fields" [fieldsRevision]="fieldsRevision()" dataKey="nodeKey"
 *   [expandable]="true"
 *   [canExpandFn]="canExpandNode"
 *   [expandedRowTemplate]="expandedContent">
 * </configurable-tree-table>
 *
 * <ng-template #expandedContent let-row>
 *   <my-detail-component [data]="row"></my-detail-component>
 * </ng-template>
 * ```
 *
 * Usage example (with cell editing):
 * ```html
 * <configurable-tree-table
 *   [data]="treeNodes" [fields]="fields" [fieldsRevision]="fieldsRevision()" dataKey="id"
 *   [valueGetterFn]="valueGetter"
 *   [canEditCellFn]="canEditCell"
 *   (cellEditComplete)="onCellEditComplete($event)">
 * </configurable-tree-table>
 * ```
 */
@Component({
  selector: 'configurable-tree-table',
  imports: [
    FormsModule,
    TreeTableModule,
    ContextMenuModule,
    CheckboxModule,
    TooltipModule,
    InputNumberModule,
    InputNumberRefreshDirective,
    InputTextModule,
    NgTemplateOutlet
  ],
  // Rules for the columns fixed by frozenColumnCount, the counterpart of those in ConfigurableTableComponent. A fixed
  // cell sticks to the left of its scroll container; in scrolling mode the header and the body are separate tables, each
  // in its own container, so both stay aligned. A body cell takes the opaque background of its row and is stacked
  // above the cells scrolling underneath; a selected row may have a translucent background and gets the normal row
  // colour below it. The same holds for a sorted header cell, whose highlight is translucent in the dark scheme;
  // otherwise the headers scrolling underneath would show through. Collapsed borders belong to the table and do not move
  // with a fixed cell, which would leave a gap showing the cells underneath, so the borders are separated while columns
  // are fixed.
  styles: [
    `
      .gt-frozen-column {
        position: sticky;
        z-index: 1;
      }
      .gt-frozen-table ::ng-deep .p-treetable-scrollable-header-table,
      .gt-frozen-table ::ng-deep .p-treetable-scrollable-body > table {
        border-collapse: separate;
        border-spacing: 0;
      }
      th.gt-frozen-column {
        background: var(--p-treetable-header-cell-background);
      }
      th.gt-frozen-column.p-treetable-column-sorted {
        background:
          linear-gradient(
            var(--p-treetable-header-cell-selected-background),
            var(--p-treetable-header-cell-selected-background)
          ),
          var(--p-treetable-header-cell-background);
      }
      td.gt-frozen-column {
        background: inherit;
      }
      tr.p-treetable-row-selected > td.gt-frozen-column {
        background:
          linear-gradient(var(--p-treetable-row-selected-background), var(--p-treetable-row-selected-background)),
          var(--p-treetable-row-background);
        color: var(--p-treetable-row-selected-color);
      }
      /* The gridlines of the library are more specific. Without a fixed column every cell carries gt-frozen-last. */
      .gt-frozen-column.gt-frozen-last {
        border-inline-end: 2px solid var(--p-treetable-body-cell-border-color) !important;
      }
    `
  ],
  template: `
    @let footerTemplateValue = footerTemplate();
    @let checkboxDisabledFnValue = checkboxDisabledFn();
    @let expandedRowTemplateValue = expandedRowTemplate();
    @let customCellTemplateValue = customCellTemplate();
    @let iconTemplateValue = iconTemplate();

    <div
      #cmDiv
      (click)="onComponentClick($event)"
      (contextmenu)="onComponentClick($event)"
      [class]="toClassString(containerClass(), customClass())"
      [class.gt-frozen-table]="frozenColumnCount() > 0">
      <p-treeTable
        [value]="data()"
        [columns]="renderedFields()"
        [dataKey]="dataKey()"
        [selectionMode]="selectionMode() ?? undefined"
        [selection]="selection()"
        (selectionChange)="onTreeSelectionChange($event)"
        (onNodeSelect)="nodeSelect.emit($event)"
        (onNodeUnselect)="nodeUnselect.emit($event)"
        (onNodeExpand)="nodeExpand.emit($event)"
        (onNodeCollapse)="nodeCollapse.emit($event)"
        [sortField]="sortField()"
        [sortOrder]="sortOrder()"
        [paginator]="effectivePaginator()"
        [rows]="rows()"
        [rowsPerPageOptions]="rowsPerPageOptions()"
        (onPage)="pageChange.emit($event)"
        [scrollable]="scrollable()"
        [scrollHeight]="scrollHeight()"
        [class.p-treetable-striped]="stripedRows()"
        [showGridlines]="showGridlines()"
        (onEditInit)="onCellEditInit($event)"
        (onEditComplete)="onCellEditCompleteHandler($event)"
        (onEditCancel)="onCellEditCancelHandler($event)">
        <!-- Caption slot with content projection -->
        <ng-template pTemplate="caption">
          <ng-content select="[caption]" />
        </ng-template>

        <!-- Column widths: a grouped header row leaves the fixed layout without widths in its first row -->
        <ng-template pTemplate="colgroup">
          @if (headerGroups().hasGroups) {
            <colgroup>
              @if (expandable()) {
                <col [style.width.px]="expansionColumnWidth()" />
              }
              @for (field of renderedFields(); track field.field) {
                @if (field.visible) {
                  <col [style.width.px]="field.width" />
                }
              }
            </colgroup>
          }
        </ng-template>

        <!-- Header template: one row, or a group row above the member columns of the groups -->
        <ng-template pTemplate="header" let-columns>
          @let groups = headerGroups();
          @let headerRowSpan = groups.hasGroups ? 2 : 1;
          <tr>
            @if (expandable()) {
              <th
                [rowSpan]="headerRowSpan"
                [class.gt-frozen-column]="expansionFrozenSlot >= 0"
                [style.left]="frozenLeft(expansionFrozenSlot)"
                [style.width.px]="expansionColumnWidth()"></th>
            }
            @for (item of firstHeaderRow(); track $index) {
              @if (item.type === 'single' && item.field) {
                @let field = item.field;
                @let slot = frozenSlot(field);
                <th
                  [rowSpan]="headerRowSpan"
                  [class.gt-frozen-column]="slot >= 0"
                  [class.gt-frozen-last]="slot === lastFrozenSlot"
                  [style.left]="frozenLeft(slot)"
                  [ttSortableColumn]="enableSort() ? field.field : undefined"
                  [pTooltip]="field.headerTooltipTranslated"
                  [style.width.px]="field.width">
                  {{ field.headerTranslated }}
                  @if (enableSort()) {
                    <p-treeTableSortIcon [field]="field.field" />
                  }
                </th>
              } @else {
                <th [attr.colspan]="item.colspan" class="text-center">{{ item.label }}</th>
              }
            }
          </tr>
          @if (groups.hasGroups) {
            <tr>
              @for (field of groups.columns; track field.field) {
                <th
                  [ttSortableColumn]="enableSort() ? field.field : undefined"
                  [pTooltip]="field.headerTooltipTranslated"
                  [style.width.px]="field.width">
                  {{ field.headerTranslated }}
                  @if (enableSort()) {
                    <p-treeTableSortIcon [field]="field.field" />
                  }
                </th>
              }
            </tr>
          }
        </ng-template>

        <!-- Body template -->
        <ng-template pTemplate="body" let-rowNode let-rowData="rowData" let-columns="columns">
          <tr
            [ttSelectableRow]="rowNode"
            [class]="getRowClass(rowNode, rowData)"
            [style.background-color]="getRowStyle(rowData)"
            (contextmenu)="onRowContextMenu(rowNode)">
            @if (expandable()) {
              <td
                [class.gt-frozen-column]="expansionFrozenSlot >= 0"
                [style.left]="frozenLeft(expansionFrozenSlot)"
                [style.width.px]="expansionColumnWidth()">
                @if (canExpand(rowData)) {
                  <a href="#" (click)="toggleRow(rowData, $event)">
                    <i [class]="isRowExpanded(rowData) ? expandedIcon() : collapsedIcon()"></i>
                  </a>
                }
              </td>
            }
            @for (field of columns; track field.field; let i = $index) {
              @if (field.visible) {
                @let slot = frozenSlot(field);
                @if (isEditable(field, rowData)) {
                  <!-- Editable cell with cell editor -->
                  <td
                    [ttEditableColumn]="rowData"
                    [ttEditableColumnField]="field.field"
                    [class]="getCellClass(field, rowData)"
                    [class.gt-frozen-column]="slot >= 0"
                    [class.gt-frozen-last]="slot === lastFrozenSlot"
                    [style.left]="frozenLeft(slot)"
                    [style.width.px]="field.width">
                    @if (i === 0) {
                      <p-treeTableToggler [rowNode]="rowNode" />
                    }
                    <p-treeTableCellEditor>
                      <ng-template pTemplate="input">
                        @switch (getEditInputType(field)) {
                          @case (EditInputType.InputNumber) {
                            <p-inputNumber
                              [(ngModel)]="rowData[field.field]"
                              [locale]="$safeNavigationMigration(baseLocale()?.locale)"
                              [minFractionDigits]="field.minFractionDigits || 0"
                              [maxFractionDigits]="field.cec?.maxFractionDigits || field.maxFractionDigits || 2"
                              [min]="$safeNavigationMigration(field.cec?.min)"
                              [max]="$safeNavigationMigration(field.cec?.max)" />
                          }
                          @case (EditInputType.Number) {
                            <input
                              pInputText
                              type="number"
                              [(ngModel)]="rowData[field.field]"
                              [min]="$safeNavigationMigration(field.cec?.min)"
                              [max]="$safeNavigationMigration(field.cec?.max)" />
                          }
                          @default {
                            <input pInputText type="text" [(ngModel)]="rowData[field.field]" />
                          }
                        }
                      </ng-template>
                      <ng-template pTemplate="output">
                        <span [pTooltip]="getValue(rowData, field)" tooltipPosition="top">
                          {{ getValue(rowData, field) }}
                        </span>
                      </ng-template>
                    </p-treeTableCellEditor>
                  </td>
                } @else {
                  <!-- Non-editable cell (standard rendering) -->
                  <td
                    [class]="getCellClass(field, rowData)"
                    [class.gt-frozen-column]="slot >= 0"
                    [class.gt-frozen-last]="slot === lastFrozenSlot"
                    [style.left]="frozenLeft(slot)"
                    [style.width.px]="field.width">
                    @if (i === 0) {
                      <p-treeTableToggler [rowNode]="rowNode" />
                    }
                    <!-- Cell content rendering -->
                    @if (customCellTemplateValue) {
                      <ng-container
                        *ngTemplateOutlet="customCellTemplateValue; context: { $implicit: rowData, field: field }" />
                    } @else if (field.templateName === 'owner') {
                      <span
                        [pTooltip]="getValue(rowData, field)"
                        [style]="isOwnerHighlighted(rowData, field) ? 'font-weight:700' : null"
                        tooltipPosition="top">
                        {{ getValue(rowData, field) }}
                      </span>
                    } @else if (field.templateName === 'greenRed') {
                      <span
                        [pTooltip]="getValue(rowData, field)"
                        [class.gt-loss]="isNegativeValue(rowData, field)"
                        [class.gt-gain]="isGainValue(rowData, field)"
                        tooltipPosition="top">
                        {{ getValue(rowData, field) }}
                      </span>
                    } @else if (field.templateName === 'check') {
                      <span
                        ><i
                          class="gt-icon"
                          [class.pi]="getValue(rowData, field)"
                          [class.pi-check]="getValue(rowData, field)"
                          aria-hidden="true"></i
                      ></span>
                    } @else if (field.templateName === 'editableCheck') {
                      @if (checkboxVisibleFn()?.(rowData, field) ?? true) {
                        <p-checkbox
                          [ngModel]="getValue(rowData, field)"
                          [binary]="true"
                          [disabled]="checkboxDisabledFnValue ? checkboxDisabledFnValue(rowData, field) : false"
                          (onChange)="onCheckboxChange(rowData, field, $event)" />
                      }
                    } @else if (field.templateName === 'icon') {
                      @if (iconTemplateValue) {
                        <ng-container
                          *ngTemplateOutlet="
                            iconTemplateValue;
                            context: {
                              $implicit: rowData,
                              field: field,
                              value: getValue(rowData, field)
                            }
                          " />
                      } @else {
                        <span>{{ getValue(rowData, field) }}</span>
                      }
                    } @else {
                      <!-- Default: plain text with tooltip -->
                      <span [pTooltip]="getValue(rowData, field)" tooltipPosition="top">
                        {{ getValue(rowData, field) }}
                      </span>
                    }
                  </td>
                }
              }
            }
          </tr>

          <!-- Expanded detail row. p-treeTable has no rowexpansion slot, so it is rendered here. -->
          @if (expandable() && expandedRowTemplateValue && canExpand(rowData) && isRowExpanded(rowData)) {
            <tr>
              <td [attr.colspan]="getExpandedColspan()">
                <ng-container *ngTemplateOutlet="expandedRowTemplateValue; context: { $implicit: rowData }" />
              </td>
            </tr>
          }
        </ng-template>

        <!-- Footer template (content-projected) -->
        @if (footerTemplateValue) {
          <ng-template pTemplate="footer">
            <ng-container *ngTemplateOutlet="footerTemplateValue" />
          </ng-template>
        }
      </p-treeTable>

      <!-- Context menu -->
      @if (showContextMenu()) {
        <p-contextMenu [target]="cmDiv" [model]="contextMenuItems() ?? undefined" [appendTo]="contextMenuAppendTo()" />
      }
    </div>
  `
})
export class ConfigurableTreeTableComponent implements AfterViewChecked, OnDestroy {
  protected readonly toClassString = toClassString;
  // ============================================================================
  // Data and Column Configuration
  // ============================================================================

  /** Array of TreeNode objects to display in the tree table. */
  readonly data = input<TreeNode[]>([]);

  /** Array of column configurations defining tree table structure. */
  readonly fields = input<ColumnConfig[]>([]);
  /** New reference carries in-place column changes into the Optimus OnPush tree table. */
  readonly renderedFields = computed(() => {
    this.fieldsRevision();
    return [...this.fields()];
  });

  /**
   * Header rows of columns carrying a {@link ColumnConfig.headerGroupKey}: adjacent columns of one group share a cell
   * in a first header row and show their own header in a second one.
   */
  readonly headerGroups = computed(() => createHeaderGroups(this.renderedFields()));

  /** Cells of the first header row; every visible column when no column belongs to a group. */
  readonly firstHeaderRow = computed((): HeaderGroupItem[] => {
    const groups = this.headerGroups();
    return groups.hasGroups
      ? groups.rows
      : this.renderedFields()
          .filter((field) => field.visible)
          .map((field) => ({ type: 'single' as const, field }));
  });

  /**
   * Revision of the column configuration, bound as [fieldsRevision]="fieldsRevision()" of the owning table base. A
   * new value re-renders the table after the columns were changed in place, also when it runs OnPush.
   */
  readonly fieldsRevision = input(0);

  /** Property name used as the unique identifier for each node. */
  readonly dataKey = input<string>();

  // ============================================================================
  // Selection Configuration
  // ============================================================================

  /** Row selection mode: 'single' allows one row selection, null disables selection. */
  readonly selectionMode = input<'single' | null>('single');

  /** Currently selected TreeNode. */
  readonly selection = model<TreeNode | null>(null);

  /** Emits when selection changes. Used for two-way binding with [(selection)]. */

  /**
   * Forwards the selection of the inner tree table, which types it for every selection mode, as the one node this
   * single-selection table can hold.
   *
   * @param selection - Selection reported by p-treeTable
   */
  onTreeSelectionChange(selection: TreeNode | TreeNode[] | null): void {
    this.selection.set(Helper.singleSelection(selection));
  }

  /** Emits when a tree node is selected (user action). */
  readonly nodeSelect = output<any>();

  /** Emits when a tree node is unselected (user action). */
  readonly nodeUnselect = output<any>();

  /** A node was opened. Emitted so a caller can remember which branches the reader wants to see. */
  readonly nodeExpand = output<any>();

  /** A node was closed; the counterpart of {@link nodeExpand}. */
  readonly nodeCollapse = output<any>();

  // ============================================================================
  // Sorting Configuration
  // ============================================================================

  /** Field name for default sort column. */
  readonly sortField = input<string>();

  /** Sort order: 1 = ascending, -1 = descending. */
  readonly sortOrder = input(1);

  /** Enable sort icons and sorting on columns. Set to false to disable all sorting. */
  readonly enableSort = input(true);

  // ============================================================================
  // Pagination Configuration
  // ============================================================================

  /** Enable pagination controls at the bottom of the tree table. */
  readonly paginator = input(false);

  /** Number of rows to display per page when pagination is enabled. */
  readonly rows = input(20);

  /** Page sizes the user can choose from. Without them the page size is fixed. */
  readonly rowsPerPageOptions = input<number[]>();

  /** The user turned the page or chose another page size. */
  readonly pageChange = output<TreeTablePaginatorState>();

  /** With selectable page sizes the paginator disappears while all top-level rows fit on the smallest page. */
  protected readonly effectivePaginator = computed(() => {
    const options = this.rowsPerPageOptions();
    return this.paginator() && (!options?.length || this.data().length > Math.min(...options));
  });

  // ============================================================================
  // Scrolling Configuration
  // ============================================================================

  /** Enable tree table scrolling mode. */
  readonly scrollable = input(false);

  /** Height of the scrollable viewport. */
  readonly scrollHeight = input<string>();

  /**
   * Number of leading visible data columns that stay in place while the tree table is scrolled horizontally; the
   * toggle column of an expandable table is fixed along with them. It needs {@link scrollable}, otherwise there is no
   * horizontal scrolling.
   *
   * The cells only get a CSS class and a left offset. The offsets are measured once from the header cells and again
   * when one of these cells changes its width, which a single ResizeObserver reports, as in ConfigurableTableComponent.
   */
  readonly frozenColumnCount = input(0);

  /** Frozen slot of each fixed data column; the toggle column of an expandable table takes slot 0 */
  private frozenSlotByField = new Map<string, number>();

  /** Frozen slot of the toggle column of an expandable table, -1 when it is not fixed */
  expansionFrozenSlot = -1;

  /** Slot of the rightmost fixed column, which draws the separating border, -1 when nothing is fixed */
  lastFrozenSlot = -1;

  /** Visible columns and settings the frozen slots were assigned for, an empty string when nothing is fixed */
  private frozenSignature = '';

  /** Set when the frozen slots changed and the header cells have to be observed anew once rendered */
  private frozenObserveRequired = false;

  private frozenResizeObserver: ResizeObserver | null = null;

  private readonly elementRef: ElementRef<HTMLElement> = inject(ElementRef);

  private readonly ngZone = inject(NgZone);

  /** Recomputes the frozen slots when the number of fixed columns or the set of visible columns changed. */
  constructor() {
    effect(() => {
      this.fields();
      this.fieldsRevision();
      this.frozenColumnCount();
      this.expandable();
      untracked(() => this.updateFrozenSlots());
    });
  }

  /**
   * Measures and observes the header cells of the fixed columns once they are rendered for the current frozen slots.
   * As long as the header row is not rendered yet, the next check tries again.
   */
  ngAfterViewChecked(): void {
    if (this.frozenObserveRequired) {
      this.frozenObserveRequired = !this.observeFrozenHeaderCells();
    }
  }

  ngOnDestroy(): void {
    this.frozenResizeObserver?.disconnect();
  }

  /**
   * Returns the frozen slot of a data column.
   *
   * @param field - Column configuration
   * @returns The slot, or -1 when the column moves with the scrolling
   */
  frozenSlot(field: ColumnConfig): number {
    return this.frozenSlotByField.get(field.field) ?? -1;
  }

  /**
   * Returns the left offset of a fixed column as reference to the CSS variable the measurement sets on the host.
   *
   * @param slot - Frozen slot of the column
   * @returns The CSS value for left, or null for a column that is not fixed
   */
  frozenLeft(slot: number): string | null {
    return slot >= 0 ? `var(--gt-frozen-left-${slot}, 0px)` : null;
  }

  private updateFrozenSlots(): void {
    const count = Math.max(0, Math.min(this.frozenColumnCount() ?? 0, this.fields().length));
    const signature = count === 0 ? '' : this.createFrozenSignature(count);
    if (signature !== this.frozenSignature) {
      this.frozenSignature = signature;
      this.assignFrozenSlots(count);
      this.frozenObserveRequired = true;
    }
  }

  /** Describes everything the frozen slots depend on, so that a change of it can be detected cheaply. */
  private createFrozenSignature(count: number): string {
    let signature = `${count}|${this.expandable()}`;
    for (const field of this.fields()) {
      if (field.visible) {
        signature += '|' + field.field;
      }
    }
    return signature;
  }

  /**
   * Gives the toggle column of an expandable table and the first visible data columns up to the given number their
   * frozen slots, numbered from the left.
   *
   * @param count - Number of data columns to fix
   */
  private assignFrozenSlots(count: number): void {
    this.frozenSlotByField.clear();
    const leadSlots = this.expandable() ? 1 : 0;
    let slot = leadSlots;
    for (const field of this.fields()) {
      if (slot - leadSlots >= count) {
        break;
      }
      if (field.visible) {
        this.frozenSlotByField.set(field.field, slot++);
      }
    }
    const fixed = slot > leadSlots;
    this.expansionFrozenSlot = fixed && this.expandable() ? 0 : -1;
    this.lastFrozenSlot = fixed ? slot - 1 : -1;
  }

  /**
   * Measures the fixed columns right away and observes their header cells, so that they are measured again whenever
   * one of them changes its width.
   *
   * @returns False when the header row holds fewer cells than there are fixed columns, it is not rendered yet
   */
  private observeFrozenHeaderCells(): boolean {
    this.frozenResizeObserver?.disconnect();
    if (this.lastFrozenSlot < 0) {
      return true;
    }
    const cells = this.getFrozenHeaderCells();
    if (cells.length <= this.lastFrozenSlot) {
      return false;
    }
    this.measureFrozenColumns();
    this.ngZone.runOutsideAngular(() => {
      const observer = (this.frozenResizeObserver ??= new ResizeObserver(() => this.measureFrozenColumns()));
      cells.forEach((cell) => observer.observe(cell));
    });
    return true;
  }

  /**
   * Sets the left offset of each fixed column as CSS variable on the host element. The offset is the sum of the widths
   * of the fixed columns to its left. Writing variables instead of bound values needs no change detection.
   */
  private measureFrozenColumns(): void {
    const host = this.elementRef.nativeElement;
    let left = 0;
    this.getFrozenHeaderCells().forEach((cell, slot) => {
      host.style.setProperty(`--gt-frozen-left-${slot}`, left + 'px');
      left += cell.getBoundingClientRect().width;
    });
  }

  /** Returns the cells of the header row that belong to fixed columns, in slot order. */
  private getFrozenHeaderCells(): HTMLElement[] {
    const headerRow = this.elementRef.nativeElement.querySelector('thead > tr');
    return headerRow ? (Array.from(headerRow.children).slice(0, this.lastFrozenSlot + 1) as HTMLElement[]) : [];
  }

  // ============================================================================
  // Visual Styling
  // ============================================================================

  /** Show alternating row background colors for better readability. */
  readonly stripedRows = input(true);

  /** Show grid lines between cells. */
  readonly showGridlines = input(true);

  /** CSS class applied to the outer container div. */
  readonly containerClass = input<
    | string
    | string[]
    | {
        [key: string]: boolean;
      }
  >({});

  /** Additional CSS classes applied to the container. */
  readonly customClass = input('');

  // ============================================================================
  // Context Menu Configuration
  // ============================================================================

  /** Array of menu items for the context menu. */
  readonly contextMenuItems = input<MenuItem[] | null>([]);

  /** Controls visibility of the context menu. */
  readonly showContextMenu = input(false);

  /** Determines where to append the context menu in the DOM. */
  readonly contextMenuAppendTo = input<string | null>(null);

  // ============================================================================
  // Template Customization
  // ============================================================================

  /** Custom template for rendering cells. Overrides default cell rendering. */
  readonly customCellTemplate = contentChild<TemplateRef<any>>('customCell');

  /** Custom template for rendering icon cells (templateName='icon'). */
  readonly iconTemplate = contentChild<TemplateRef<any>>('iconCell');

  /** Footer template projected into p-treeTable footer slot. */
  readonly footerTemplate = input<TemplateRef<any>>();

  // ============================================================================
  // Cell Behavior Callbacks
  // ============================================================================

  /** Callback to determine if owner cell should be highlighted (bold). */
  readonly ownerHighlightFn = input<(row: any, field: ColumnConfig) => boolean>();

  /**
   * Callback to control per-row visibility of editableCheck checkboxes.
   * When not provided, all rows render checkboxes (backward compatible).
   * When provided, only rows where the callback returns true show a checkbox.
   */
  readonly checkboxVisibleFn = input<(rowData: any, field: ColumnConfig) => boolean>();

  /** Keeps a checkbox visible while a row-specific capability or pending save prevents changes. */
  readonly checkboxDisabledFn = input<(rowData: any, field: ColumnConfig) => boolean>();

  /** Callback to determine if a numeric value is negative. Used with greenRed template. */
  readonly negativeValueFn = input<(row: any, field: ColumnConfig) => boolean>();

  /** Custom function to retrieve cell values. */
  readonly valueGetterFn = input<(row: any, field: ColumnConfig) => any>();

  /**
   * Callback returning additional CSS class(es) for a single cell, evaluated per row and column.
   * The returned class is appended to the alignment class derived from the column data type, so a
   * caller can mark individual values without losing the numeric right alignment.
   */
  readonly cellClassFn = input<(rowData: any, field: ColumnConfig) => string | null>();

  // ============================================================================
  // Row Behavior Callbacks
  // ============================================================================

  /** Callback returning CSS class(es) for a row based on rowNode and rowData. */
  readonly rowClassFn = input<(rowNode: any, rowData: any) => string | null>();

  /** Callback returning inline background-color for a row. */
  readonly rowStyleFn = input<(rowData: any) => string | null>();

  // ============================================================================
  // Row Expansion Configuration
  // ============================================================================

  /** Adds a leading toggle column that expands a detail row below the node. */
  readonly expandable = input(false);

  /** Template rendered inside the expanded detail row; receives the node data as $implicit. */
  readonly expandedRowTemplate = input<TemplateRef<any>>();

  /** Callback deciding which nodes may be expanded. Without it every node carries a toggle. */
  readonly canExpandFn = input<(rowData: any) => boolean>();

  /** Icon class of the toggle while the detail row is open. */
  readonly expandedIcon = input('pi gt-icon pi-chevron-down');

  /** Icon class of the toggle while the detail row is closed. */
  readonly collapsedIcon = input('pi gt-icon pi-chevron-right');

  /** Width in pixels of the leading toggle column. */
  readonly expansionColumnWidth = input(40);

  /** Emits the node data when its detail row is opened. */
  readonly rowExpand = output<any>();

  // ============================================================================
  // Locale Configuration
  // ============================================================================

  /** Locale configuration for date and number formatting in cell editors. */
  readonly baseLocale = input<BaseLocale>();

  // ============================================================================
  // Cell Editing Configuration
  // ============================================================================

  /**
   * Callback to determine if a specific cell is editable based on row data.
   * Only called for columns that have cec (ColumnEditConfig) defined.
   * If not provided, all cells with cec are editable.
   *
   * @param rowData - The row data object
   * @param field - The column configuration
   * @returns true if the cell should be editable
   */
  readonly canEditCellFn = input<(rowData: any, field: ColumnConfig) => boolean>();

  // ============================================================================
  // Click and Edit Events
  // ============================================================================

  /** Emits when an editable checkbox value changes. Payload: {rowData, field, value}. */
  readonly checkboxChange = output<{
    rowData: any;
    field: ColumnConfig;
    value: boolean;
  }>();

  /** Emits when the tree table container is clicked (left-click or right-click). */
  readonly componentClick = output<any>();

  /** Emits when a cell edit is completed (Enter/Tab/click outside). */
  readonly cellEditComplete = output<TreeTableCellEditEvent>();

  /** Emits when a cell edit is cancelled (Escape key). */
  readonly cellEditCancel = output<TreeTableCellEditEvent>();

  // ============================================================================
  // Internal State
  // ============================================================================

  /** EditInputType enum exposed for template usage */
  protected readonly EditInputType = EditInputType;

  /** Stores the original cell value when editing begins, for rollback on cancel */
  private editingOriginalValue: any;

  /** dataKey values of the nodes whose detail row is currently open. */
  private readonly expandedRowKeys = new Set<any>();

  // ============================================================================
  // Component Methods
  // ============================================================================

  /**
   * Reports whether a node may be expanded. Without a callback every node can.
   *
   * @param rowData - the node data
   * @returns true when the toggle is rendered for this node
   */
  canExpand(rowData: any): boolean {
    const canExpandFn = this.canExpandFn();
    return canExpandFn ? canExpandFn(rowData) : true;
  }

  /**
   * Reports whether the detail row of a node is currently open.
   *
   * @param rowData - the node data
   * @returns true when the detail row is rendered
   */
  isRowExpanded(rowData: any): boolean {
    const dataKey = this.dataKey();
    return dataKey != null && this.expandedRowKeys.has(rowData?.[dataKey]);
  }

  /**
   * Opens or closes the detail row of a node.
   *
   * @param rowData - the node data
   * @param event - the click event of the toggle, whose default navigation is suppressed
   */
  toggleRow(rowData: any, event: Event): void {
    event.preventDefault();
    const dataKey = this.dataKey();
    if (dataKey == null) return;
    const key = rowData?.[dataKey];
    if (key == null) return;
    if (this.expandedRowKeys.has(key)) {
      this.expandedRowKeys.delete(key);
    } else {
      this.expandedRowKeys.add(key);
      this.rowExpand.emit(rowData);
    }
  }

  /**
   * Number of columns the detail row has to span: every visible column plus the toggle column.
   *
   * @returns the colspan of the detail cell
   */
  getExpandedColspan(): number {
    return this.fields().filter((field) => field.visible).length + (this.expandable() ? 1 : 0);
  }

  /**
   * Handles container click and contextmenu events.
   *
   * @param event - DOM click/contextmenu event
   */
  onComponentClick(event: any): void {
    this.componentClick.emit(event);
  }

  /**
   * Handles right-click on a tree table row to update selection before context menu shows.
   * Optimus TreeTable passes serialized nodes ({node, parent, level, visible}) as the
   * template $implicit variable. We must extract the actual TreeNode (.node) to keep
   * selection consistent with Optimus's own left-click handling.
   *
   * A right-click must select exactly like a left-click, otherwise a host that keeps its own copy of
   * the selected node (to build a level dependent context menu) still holds the previously
   * left-clicked node and opens the wrong menu. The nodeSelect event is therefore emitted
   * unconditionally: Optimus toggles an already selected row off on the next click, so the host has
   * to be told about the right-clicked row even when it is the current selection.
   *
   * @param rowNode - The serialized tree node from Optimus's body template
   */
  onRowContextMenu(rowNode: any): void {
    const node = rowNode.node ?? rowNode;
    if (this.selection() !== node) {
      this.selection.set(node);
    }
    this.nodeSelect.emit({ originalEvent: null, node });
  }

  /**
   * Handles editable checkbox change events.
   *
   * @param rowData - Row data object containing the toggled field
   * @param field - Column configuration for the checkbox field
   * @param event - Optimus checkbox change event
   */
  onCheckboxChange(rowData: any, field: ColumnConfig, event: any): void {
    this.checkboxChange.emit({ rowData, field, value: event.checked });
  }

  // ============================================================================
  // Cell Editing Methods
  // ============================================================================

  /**
   * Checks if a cell is editable based on column config and optional canEditCellFn.
   *
   * @param field - Column configuration
   * @param rowData - Row data object
   * @returns true if the cell should render with cell editor
   */
  isEditable(field: ColumnConfig, rowData: any): boolean {
    if (!field.cec) {
      return false;
    }
    if (field.cec.inputType === EditInputType.ReadOnly) {
      return false;
    }
    const canEditCellFn = this.canEditCellFn();
    if (canEditCellFn) {
      return canEditCellFn(rowData, field);
    }
    if (field.cec.canEditFn) {
      return field.cec.canEditFn(rowData, field);
    }
    return true;
  }

  /**
   * Determines the appropriate input type for a cell editor based on column configuration.
   * Uses explicit inputType from cec if set, otherwise infers from DataType.
   *
   * @param field - Column configuration
   * @returns The EditInputType to render
   */
  getEditInputType(field: ColumnConfig): EditInputType {
    if (field.cec?.inputType) {
      return field.cec.inputType;
    }
    switch (field.dataType) {
      case DataType.Numeric:
      case DataType.NumericShowZero:
        return EditInputType.InputNumber;
      case DataType.NumericInteger:
        return EditInputType.Number;
      default:
        return EditInputType.Text;
    }
  }

  /**
   * Stores the original value when cell editing begins.
   *
   * @param event - Optimus TreeTable edit init event with {field, data}
   */
  onCellEditInit(event: any): void {
    this.editingOriginalValue = event.data[event.field];
  }

  /**
   * Handles cell edit completion (Enter/Tab/click outside).
   * Emits cellEditComplete with original and new values.
   *
   * @param event - Optimus TreeTable edit complete event with {field, data}
   */
  onCellEditCompleteHandler(event: any): void {
    const fieldConfig = this.fields().find((f) => f.field === event.field);
    if (fieldConfig) {
      this.cellEditComplete.emit({
        rowData: event.data,
        field: fieldConfig,
        originalValue: this.editingOriginalValue,
        newValue: event.data[event.field]
      });
    }
  }

  /**
   * Handles cell edit cancellation (Escape key).
   * Restores the original value and emits cellEditCancel.
   *
   * @param event - Optimus TreeTable edit cancel event with {field, data}
   */
  onCellEditCancelHandler(event: any): void {
    const fieldConfig = this.fields().find((f) => f.field === event.field);
    if (fieldConfig) {
      event.data[event.field] = this.editingOriginalValue;
      this.cellEditCancel.emit({
        rowData: event.data,
        field: fieldConfig,
        originalValue: this.editingOriginalValue,
        newValue: this.editingOriginalValue
      });
    }
  }

  // ============================================================================
  // Value Display Methods
  // ============================================================================

  /**
   * Retrieves cell value from row data using field configuration.
   *
   * @param row - Row data object
   * @param field - Column configuration
   * @returns Formatted cell value
   */
  getValue(row: any, field: ColumnConfig): any {
    const valueGetterFn = this.valueGetterFn();
    if (valueGetterFn) {
      return valueGetterFn(row, field);
    }
    if (field.fieldValueFN) {
      return field.fieldValueFN(row, field, null);
    }
    return Helper.getValueByPath(row, field.field);
  }

  /**
   * Determines CSS class for table cell based on data type and the optional cellClassFn callback.
   * Right-aligns numeric columns for better readability.
   *
   * @param field - Column configuration
   * @param rowData - Row data object, only passed for body cells
   * @returns CSS class string
   */
  getCellClass(field: ColumnConfig, rowData?: any): string {
    const alignClass =
      field.dataType === DataType.Numeric ||
      field.dataType === DataType.NumericShowZero ||
      field.dataType === DataType.NumericInteger ||
      field.dataType === DataType.NumericRaw ||
      field.dataType === DataType.DateTimeNumeric
        ? 'text-end'
        : '';
    const cellClassFn = this.cellClassFn();
    const cellClass = rowData !== undefined && cellClassFn ? cellClassFn(rowData, field) : null;
    return cellClass ? (alignClass ? alignClass + ' ' + cellClass : cellClass) : alignClass;
  }

  /**
   * Determines if a value is negative (for red/green coloring).
   *
   * @param row - Row data object
   * @param field - Column configuration
   * @returns True if value should be colored red
   */
  isNegativeValue(row: any, field: ColumnConfig): boolean {
    const negativeValueFn = this.negativeValueFn();
    if (negativeValueFn) {
      return negativeValueFn(row, field);
    }
    const value = this.getValue(row, field);
    return value != null && String(value).startsWith('-');
  }

  /**
   * Determines if a value is shown in the gain color: only in a column marked with `gainLossColor`, for a value that is
   * neither negative nor displayed as zero.
   *
   * @param row - Row data object
   * @param field - Column configuration
   * @returns True if value should be colored green
   */
  isGainValue(row: any, field: ColumnConfig): boolean {
    return (
      field.gainLossColor === true &&
      GainLossColor.isGain(field, this.getValue(row, field), this.isNegativeValue(row, field))
    );
  }

  /**
   * Determines if owner cell should be highlighted (bold).
   *
   * @param row - Row data object
   * @param field - Column configuration
   * @returns True if cell should be highlighted
   */
  isOwnerHighlighted(row: any, field: ColumnConfig): boolean {
    const ownerHighlightFn = this.ownerHighlightFn();
    return ownerHighlightFn ? ownerHighlightFn(row, field) : false;
  }

  /**
   * Returns CSS class(es) for a row using the rowClassFn callback.
   *
   * @param rowNode - Optimus TreeNode wrapper
   * @param rowData - Row data object
   * @returns CSS class string or null
   */
  getRowClass(rowNode: any, rowData: any): string | null {
    const rowClassFn = this.rowClassFn();
    return rowClassFn ? rowClassFn(rowNode, rowData) : null;
  }

  /**
   * Returns inline background-color style for a row using the rowStyleFn callback.
   *
   * @param rowData - Row data object
   * @returns CSS color string or null
   */
  getRowStyle(rowData: any): string | null {
    const rowStyleFn = this.rowStyleFn();
    return rowStyleFn ? rowStyleFn(rowData) : null;
  }
}
