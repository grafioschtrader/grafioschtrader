import { ColumnConfig } from './column.config';

/** One cell of the first header row of a table with column groups. */
export interface HeaderGroupItem {
  /** 'single' = ungrouped column (spans both header rows), 'group' = group header (spans its columns) */
  type: 'single' | 'group';
  label?: string;
  colspan?: number;
  field?: ColumnConfig;
}

/** The two header rows of a table whose columns carry a {@link ColumnConfig.headerGroupKey}. */
export interface HeaderGroups {
  /** Whether any visible column belongs to a group; without one the table keeps its single header row. */
  hasGroups: boolean;
  /** Cells of the first row: ungrouped columns and one cell per run of adjacent columns of the same group. */
  rows: HeaderGroupItem[];
  /** Columns of the second row, the members of the groups in display order. */
  columns: ColumnConfig[];
}

/**
 * Splits the visible columns into the two header rows of a grouped header. Adjacent columns with the same group key
 * share one group cell; a group key that reappears after another column starts a new group cell. Shared by the flat
 * table and the tree table, so both group their headers the same way.
 *
 * @param fields - All column configurations, invisible ones included
 * @returns The header rows; empty rows when no visible column has a group key
 */
export function createHeaderGroups(fields: ColumnConfig[]): HeaderGroups {
  const visibleFields = fields.filter((field) => field.visible),
    hasGroups = visibleFields.some((field) => !!field.headerGroupKey);
  const rows: HeaderGroupItem[] = [],
    columns: ColumnConfig[] = [];
  if (!hasGroups) return { hasGroups, rows, columns };
  let i = 0;
  while (i < visibleFields.length) {
    const field = visibleFields[i];
    if (!field.headerGroupKey) {
      rows.push({ type: 'single', field });
      i++;
    } else {
      const groupKey = field.headerGroupKey;
      let colspan = 0;
      while (i < visibleFields.length && visibleFields[i].headerGroupKey === groupKey) {
        columns.push(visibleFields[i]);
        colspan++;
        i++;
      }
      rows.push({ type: 'group', label: field.headerGroupTranslated || groupKey, colspan });
    }
  }
  return { hasGroups, rows, columns };
}
