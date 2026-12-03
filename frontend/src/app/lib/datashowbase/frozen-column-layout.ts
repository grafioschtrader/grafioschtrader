import { NgZone } from '@angular/core';
import { ColumnConfig } from './column.config';

/**
 * Keeps the leading columns of a table written directly against the Optimus UI table in place while it is scrolled
 * horizontally. It is the counterpart of the frozen columns of ConfigurableTableComponent for a template that cannot use
 * that component, for example because it renders group total rows between the data rows.
 *
 * The template only gives the fixed cells the CSS class gt-sticky-column, the class gt-sticky-last for the rightmost of
 * them and a left offset from {@link left}. The offsets are CSS variables on the host element, measured from the cells
 * of the first header row and measured again whenever one of these cells changes its width. A single ResizeObserver
 * does that, so the cost does not grow with the number of rows.
 *
 * Fixed are the leading columns in front of the data columns, for example an expansion column, and the first visible
 * data columns up to the requested number. Nothing is fixed when the requested number is zero.
 */
export class FrozenColumnLayout {
  /** Slot of the first leading column, -1 when nothing is fixed. The leading columns take the slots before the data. */
  leadSlot = -1;

  /** Slot of the rightmost fixed column, which draws the separating border, -1 when nothing is fixed */
  lastSlot = -1;

  private slotByField = new Map<string, number>();

  /** Visible columns and number the slots were assigned for, an empty string when nothing is fixed */
  private signature = '';

  /** Set when the slots changed and the header cells have to be observed anew once rendered */
  private observeRequired = false;

  private resizeObserver: ResizeObserver | null = null;

  /**
   * Creates the layout of one table.
   *
   * @param host - Element that contains the table; the offsets are set on it as CSS variables
   * @param ngZone - Zone outside which the ResizeObserver runs, a measurement needs no change detection
   * @param leadColumns - Number of columns in front of the data columns, such as the expansion column
   */
  constructor(
    private readonly host: HTMLElement,
    private readonly ngZone: NgZone,
    private readonly leadColumns: number
  ) {}

  /**
   * Assigns the slots anew when the number of fixed columns or the set of visible columns changed. Cheap enough to be
   * called whenever the column configuration may have changed.
   *
   * @param fields - All columns of the table in their order, visible or not
   * @param count - Number of leading visible data columns to fix
   */
  update(fields: ColumnConfig[], count: number): void {
    const fixedCount = Math.max(0, Math.min(count ?? 0, fields.length));
    const signature = fixedCount === 0 ? '' : this.createSignature(fields, fixedCount);
    if (signature !== this.signature) {
      this.signature = signature;
      this.assignSlots(fields, fixedCount);
      this.observeRequired = true;
    }
  }

  /**
   * Returns the slot of a data column.
   *
   * @param field - Column configuration
   * @returns The slot, or -1 when the column moves with the scrolling
   */
  slot(field: ColumnConfig): number {
    return this.slotByField.get(field.field) ?? -1;
  }

  /**
   * Returns the left offset of a fixed column as reference to the CSS variable the measurement sets on the host.
   *
   * @param slot - Slot of the column
   * @returns The CSS value for left, or null for a column that is not fixed
   */
  left(slot: number): string | null {
    return slot >= 0 ? `var(--gt-sticky-left-${slot}, 0px)` : null;
  }

  /**
   * Returns how many of the visible columns spanned by one cell are fixed. Fixed are always the leading visible
   * columns, so these are the first ones of the span. A cell spanning fixed and moving columns is split by the template
   * into a fixed cell over this many columns and a moving cell over the rest.
   *
   * @param slot - Slot of the first column of the cell, -1 when it is not fixed
   * @param visibleSpan - Number of visible columns the cell spans
   * @returns The number of fixed columns at the start of the span, zero when the cell is not fixed
   */
  fixedWithin(slot: number, visibleSpan: number): number {
    return slot < 0 ? 0 : Math.min(visibleSpan, this.lastSlot - slot + 1);
  }

  /**
   * Measures and observes the header cells of the fixed columns once they are rendered for the current slots. To be
   * called from ngAfterViewChecked; as long as the header row is not rendered yet, the next check tries again.
   */
  afterViewChecked(): void {
    if (this.observeRequired) {
      this.observeRequired = !this.observeHeaderCells();
    }
  }

  /** Stops observing the header cells, to be called when the table is destroyed. */
  destroy(): void {
    this.resizeObserver?.disconnect();
  }

  private createSignature(fields: ColumnConfig[], count: number): string {
    let signature = String(count);
    for (const field of fields) {
      if (field.visible) {
        signature += '|' + field.field;
      }
    }
    return signature;
  }

  private assignSlots(fields: ColumnConfig[], count: number): void {
    this.slotByField.clear();
    let slot = this.leadColumns;
    for (const field of fields) {
      if (slot - this.leadColumns >= count) {
        break;
      }
      if (field.visible) {
        this.slotByField.set(field.field, slot++);
      }
    }
    const fixed = slot > this.leadColumns;
    this.leadSlot = fixed && this.leadColumns > 0 ? 0 : -1;
    this.lastSlot = fixed ? slot - 1 : -1;
  }

  /**
   * Measures the fixed columns right away and observes their header cells, so that they are measured again whenever
   * one of them changes its width, for example after new data or a resized window.
   *
   * @returns False when the header row holds fewer cells than there are fixed columns, it is not rendered yet
   */
  private observeHeaderCells(): boolean {
    this.resizeObserver?.disconnect();
    if (this.lastSlot < 0) {
      return true;
    }
    const cells = this.getHeaderCells();
    if (cells.length <= this.lastSlot) {
      return false;
    }
    this.measure();
    this.ngZone.runOutsideAngular(() => {
      const observer = (this.resizeObserver ??= new ResizeObserver(() => this.measure()));
      cells.forEach((cell) => observer.observe(cell));
    });
    return true;
  }

  /** Sets the left offset of each fixed column, the sum of the widths of the fixed columns to its left. */
  private measure(): void {
    let left = 0;
    this.getHeaderCells().forEach((cell, slot) => {
      this.host.style.setProperty(`--gt-sticky-left-${slot}`, left + 'px');
      left += cell.getBoundingClientRect().width;
    });
  }

  /**
   * Returns the cells of the first header row that belong to fixed columns. The first header row in the host is the
   * one of the table itself; tables shown in expanded rows come later in the document.
   */
  private getHeaderCells(): HTMLElement[] {
    const headerRow = this.host.querySelector('thead > tr');
    return headerRow ? (Array.from(headerRow.children).slice(0, this.lastSlot + 1) as HTMLElement[]) : [];
  }
}
