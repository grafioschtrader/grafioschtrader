import { Directive } from '@angular/core';
import { Subscription } from 'rxjs';
import { MenuItem } from '@openng/optimus-ui/api';
import { SvgIconRegistryService } from 'angular-svg-icon';
import { TableCrudSupportMenu } from '../../lib/datashowbase/table.crud.support.menu';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { BaseID } from '../../lib/entities/base.id';
import { ColumnConfig } from '../../lib/datashowbase/column.config';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { FilterType } from '../../lib/datashowbase/filter.type';
import { BaseSettings } from '../../lib/base.settings';
import { HistoryquoteCreateType } from '../../entities/historyquote';

/**
 * Shared base for the live {@code HistoryquoteTableComponent} and the archive
 * {@code HistoryquoteLegacyComponent}. Exposes the column definitions both tables show, plus
 * the default date-descending sort and the create_type icon plumbing. Subclasses still own
 * constructor and dispatch flow, but they call into these helpers instead of re-declaring the
 * same columns.
 *
 * Typical usage in a subclass constructor:
 * <pre>
 *   super(...);
 *   HistoryquoteTableBase.registerCreateTypeIcons(iconReg);
 *   this.addDateColumn();
 *   this.addCreateTypeColumn();              // optional, both views show it
 *   this.addColumn(... extra column ...);    // e.g. transferDate on the legacy view
 *   this.addOhlcvColumns();
 *   this.applyDefaultDateSort();
 *   this.prepareTableAndTranslate();
 * </pre>
 */
@Directive()
export abstract class HistoryquoteTableBase<T extends BaseID> extends TableCrudSupportMenu<T> {
  /**
   * Maps each HistoryquoteCreateType byte value to an SVG icon name. Both the live view and
   * the legacy view render this column the same way — same icons, same lookup.
   */
  protected static readonly createTypeIconMap: { [key: number]: string } = {
    [HistoryquoteCreateType.CONNECTOR_CREATED]: 'connector',
    [HistoryquoteCreateType.MANUAL_IMPORTED]: 'import',
    [HistoryquoteCreateType.FILLED_CLOSED_LINEAR_TRADING_DAY]: 'fill_linear',
    [HistoryquoteCreateType.CALCULATED]: 'calculation',
    [HistoryquoteCreateType.ADD_MODIFIED_USER]: 'edit',
    [HistoryquoteCreateType.FILL_GAP_BY_CONNECTOR]: 'gap_fill'
  };
  private static iconLoadDone = false;

  /** Translation of the latest table menu; a newer menu replaces one that is still being translated. */
  private tableMenuSubscription?: Subscription;

  /**
   * Registers the create_type SVG icons exactly once per browser session. Safe to call from
   * any number of subclasses' constructors — the static guard ensures the underlying
   * iconReg.loadSvg calls run only on the first invocation.
   */
  protected static registerCreateTypeIcons(iconReg: SvgIconRegistryService): void {
    if (HistoryquoteTableBase.iconLoadDone) {
      return;
    }
    for (const iconName of Object.values(HistoryquoteTableBase.createTypeIconMap)) {
      iconReg.loadSvg(BaseSettings.PATH_ASSET_ICONS + iconName + BaseSettings.SVG, iconName);
    }
    HistoryquoteTableBase.iconLoadDone = true;
  }

  /**
   * Selects the entity and publishes the menu of both views, which combines the CRUD items with view specific
   * actions. The menu is translated as a copy and published as a new reference once every label is resolved.
   *
   * @param entity - Selected row, or null
   * @param menuItems - Untranslated menu, or null for no menu
   * @param adjustTranslated - Optional change of the translated copy before it is published
   */
  protected publishTableMenu(
    entity: T | null,
    menuItems: MenuItem[] | null,
    adjustTranslated?: (menu: MenuItem[]) => void
  ): void {
    this.selectedEntity.set(entity ?? null);
    if (!this.tableMenuSubscription) {
      this.destroyRef.onDestroy(() => this.tableMenuSubscription?.unsubscribe());
    }
    this.tableMenuSubscription?.unsubscribe();
    this.tableMenuSubscription = TranslateHelper.translateMenuItems$(menuItems, this.translateService).subscribe(
      (translated) => {
        translated && adjustTranslated?.(translated);
        this.contextMenuItems.set(translated);
        this.activePanelService.activatePanel(this, { editMenu: translated });
      }
    );
  }

  /** Adds the date column with the standard like-filter and export configuration. */
  protected addDateColumn(): void {
    this.addColumnFeqH(DataType.DateString, 'date', true, false, { filterType: FilterType.likeDataType, export: true });
  }

  /**
   * Adds the icon-rendered create_type column. The row's createType byte is mapped through
   * {@link createTypeIconMap} to an SVG icon name. Width matches the live view's column.
   */
  protected addCreateTypeColumn(): void {
    this.addColumn(DataType.NumericInteger, 'createType', 'T', true, true, {
      fieldValueFN: this.getCreateTypeIcon.bind(this),
      templateName: 'icon',
      width: 20
    });
  }

  /**
   * fieldValueFN callback for the create_type column. The live Historyquote entity carries
   * createType as the enum NAME (Jackson default), while the IShadowRow projection delivers
   * it as a numeric Byte — both shapes are normalized to a numeric key for the map lookup.
   * Returns undefined for null createType (e.g., legacy rows archived before the schema
   * gained the column).
   */
  protected getCreateTypeIcon(row: { createType?: number | string }, _column: ColumnConfig): string | undefined {
    if (row.createType == null) {
      return undefined;
    }
    const numericKey =
      typeof row.createType === 'string'
        ? HistoryquoteCreateType[row.createType as keyof typeof HistoryquoteCreateType]
        : row.createType;
    return HistoryquoteTableBase.createTypeIconMap[numericKey];
  }

  /**
   * Adds the volume + open + high + low + close columns with the locale-aware fraction-digit
   * settings used across the application's historyquote views.
   */
  protected addOhlcvColumns(): void {
    this.addColumnFeqH(DataType.Numeric, 'volume', true, false, { export: true });
    this.addColumnFeqH(DataType.Numeric, 'open', true, false, {
      unitPrice: true,
      minFractionDigits: 5,
      maxFractionDigits: this.gps.getMaxFractionDigits(),
      export: true
    });
    this.addColumnFeqH(DataType.Numeric, 'high', true, false, {
      unitPrice: true,
      maxFractionDigits: this.gps.getMaxFractionDigits(),
      export: true
    });
    this.addColumnFeqH(DataType.Numeric, 'low', true, false, {
      unitPrice: true,
      maxFractionDigits: this.gps.getMaxFractionDigits(),
      export: true
    });
    this.addColumnFeqH(DataType.Numeric, 'close', true, false, {
      unitPrice: true,
      minFractionDigits: 5,
      maxFractionDigits: this.gps.getMaxFractionDigits(),
      filterType: FilterType.likeDataType,
      export: true
    });
  }

  /**
   * Formats the open, high, low and close columns with the exact number of fraction digits the backend rounded the
   * prices to, which it does for index levels. Undefined restores the standard formatting for every other instrument.
   *
   * @param priceFractionDigits - Fraction digits delivered with the instrument, or undefined
   */
  protected applyPriceFractionDigits(priceFractionDigits: number | null | undefined): void {
    this.fields
      .filter((field) => ['open', 'high', 'low', 'close'].includes(field.field))
      .forEach((field) => (field.fixedFractionDigits = priceFractionDigits ?? undefined));
  }

  /** Newest row first — matches what the live view shipped with before this refactor. */
  protected applyDefaultDateSort(): void {
    this.multiSortMeta.push({ field: 'date', order: -1 });
  }
}
