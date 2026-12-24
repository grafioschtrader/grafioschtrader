import { FilterType } from './filter.type';
import { DataType } from '../dynamic-form/models/data.type';
import { ValueLabelHtmlSelectOptions } from './value.label.html.select.options';
import { BaseFieldDefinition, PropertyEditShare } from '../dynamic-form/models/base.field.definition';
import { ValidationErrorRule } from '../dynamic-form/models/base.field.fieldgroup.config';
import { ValueKeyHtmlSelectOptions } from '../dynamic-form/models/value.key.html.select.options';

/**
 * Comprehensive configuration interface for defining table columns and single data field displays.
 * Extends base field definitions with table-specific properties including visibility, formatting,
 * translation, filtering, and grouping capabilities.
 *
 * This interface serves as the primary configuration object for all column-based data display
 * components throughout the application, supporting both simple data display and complex
 * table operations with sorting, filtering, and editing capabilities.
 */
export interface ColumnConfig extends BaseFieldDefinition {
  /** Every display column has a field path or a synthetic column key. Form buttons may omit theirs. */
  field: string;

  /** Translation key for the column header text */
  headerKey: string | null;

  /** Actual translated header text populated by translation service */
  headerTranslated?: string;

  /** Translated tooltip text for the column header */
  headerTooltipTranslated?: string;

  /** Whether this column is currently visible in the display */
  visible: boolean;

  /** Whether users can toggle the visibility of this column */
  changeVisibility: boolean;

  /** Pixel width, or the CSS width reported by a table resize. */
  width?: number | string;

  /**
   * Custom function to transform field values before display.
   * Allows for complex formatting, calculations, or conditional display logic.
   *
   * @param dataobject - The source data object
   * @param field - The current column configuration
   * @param valueField - The raw field value
   * @returns The transformed value for display
   */
  fieldValueFN?: (dataobject: any, field: ColumnConfig, valueField: any) => any;

  /**
   * Custom function producing the cell's hover text. Without it the tooltip repeats the displayed value, which is
   * what a truncated column needs; set it where the row carries something the cell cannot show, for example a
   * technical id an administrator has to read off somewhere else.
   *
   * @param dataobject - The source data object
   * @param field - The current column configuration
   * @param valueField - The displayed value, as returned by the table's value getter
   * @returns The tooltip text
   */
  cellTooltipFN?: (dataobject: any, field: ColumnConfig, valueField: any) => string | null | undefined;

  /** Text to append after the header text */
  headerSuffix?: string;

  /** Text to prepend before the header text */
  headerPrefix?: string;

  /** NLS key for a column group header. Columns with the same headerGroupKey are displayed under a shared group header row. */
  headerGroupKey?: string;

  /** Translated group header text, populated by translation service */
  headerGroupTranslated?: string;

  /** Type of filtering to apply to this column */
  filterType?: FilterType;

  /** Predefined filter options for dropdown-style filtering */
  filterValues?: ValueLabelHtmlSelectOptions[];

  /**
   * Name of the property Optimus UI filters on when it differs from {@link BaseFieldDefinition.field}.
   * Set automatically by {@link TableTreetableTotalBase.createFilterField} for columns whose displayed value is
   * produced by {@link fieldValueFN}: Optimus UI matches against the raw data value, which for those columns is not what
   * the user sees (for example a connector id instead of its readable name). The shadow property carries the displayed
   * value and its name contains no dot, because Optimus UI resolves a dotted field name by walking the object graph.
   */
  filterField?: string;

  /**
   * Specifies how field values should be translated. Controls whether values are translated as-is,
   * converted to uppercase first, or processed as arrays before translation. For example, enums must be translated
   * into the corresponding language of the user.
   */
  translateValues?: TranslateValue;

  /**
   * Cached mapping of original field values to their translated equivalents.
   * Populated automatically by the translation service for performance optimization.
   *
   * Key: Original field value from data object (e.g., "ACTIVE", "PENDING")
   * Value: Translated display text (e.g., "Active", "Pending")
   *
   * Used for filter dropdown generation, consistent value display, and enabling
   * proper alphabetical sorting of translated content in Optimus UI tables.
   * Rebuilt when language changes or new unique values appear in dataset.
   *
   * **Field Creation**: For sorting support, translated values are also added to each
   * data object with a "$" suffix (e.g., field "status" gets "status$" with translated value).
   * The `fieldTranslated` property points to this suffixed field name for Optimus UI sorting.
   *
   * @example
   * // translatedValueMap: { "ACTIVE": "Active", "INACTIVE": "Inactive" }
   * // Data object gets: { status: "ACTIVE", status$: "Active" }
   */
  translatedValueMap: { [key: string]: string };

  /**
   * Field name for accessing translated values, typically original field name with '$' suffix.
   * Used internally for Optimus UI table sorting of translated content.
   */
  fieldTranslated: string;

  /**
   * Template identifier for Angular ngSwitch directives.
   * Commonly used for conditional styling (e.g., 'check', 'icon', 'owner').
   */
  templateName?: string;

  /**
   * Marks a column whose content is a result or a change, such as a gain, a return or a daily change. Its positive values
   * are shown green and its negative values red. Other `'greenRed'` columns, for example balances and fees, show only
   * their negative values red. See {@link GainLossColor}.
   */
  gainLossColor?: boolean;

  /** Minimum number of decimal places to display for numeric values */
  minFractionDigits?: number;

  /** Maximum number of decimal places to display for numeric values */
  maxFractionDigits?: number;

  /**
   * Path within the row data object to the currency code (e.g. 'security.currency', 'cashaccount.currency').
   * When set on a numeric column, the value is formatted with the currency-specific precision (e.g. BTC=8, JPY=0)
   * resolved per row. Use only for settled cash amounts, never for unit prices, exchange rates or quantities.
   */
  currencyPrecisionField?: string;

  /**
   * Fixed currency code whose precision is applied to all values of this numeric column. Typically set
   * programmatically after data load for main-currency columns (mirrors the mutable headerSuffix pattern).
   * currencyPrecisionField takes precedence when both are set and the row path resolves.
   */
  fixedCurrency?: string;

  /**
   * Path within the row data object to an exact number of fraction digits the backend decided on (e.g.
   * 'securitycurrency.priceFractionDigits' for an index level). When it resolves to a number, the value is formatted
   * with exactly that many digits; otherwise the currency precision or the standard formatting applies.
   */
  fractionDigitsField?: string;

  /**
   * Exact number of fraction digits applied to all values of this numeric column, typically set after data load.
   * fractionDigitsField takes precedence when both are set and the row path resolves.
   */
  fixedFractionDigits?: number;

  /**
   * Marks a price per unit. From 10 on such a value is limited to four fraction digits and from 1000 on to two, which
   * hides the inaccuracy of a data provider. A smaller price keeps the digits of the standard formatting. Never set it
   * for quantities or exchange rates, whose digits all matter.
   */
  unitPrice?: boolean;

  /**
   * Some columns may have a row group, for example the total of values of this cholumn.
   * The format is the same but the field property is different.
   */
  columnGroupConfigs?: ColumnGroupConfig[];

  /**
   * Visual grouping identifier for organizing related fields.
   * Fields with the same fieldsetName are displayed together with visual separators.
   */
  fieldsetName?: string;

  /** If true this field will be exported when export functionality is available  */
  export?: boolean;

  /**
   * This value can, of course, also be set by the system and not just by the user.
   * This makes it an additional attribute to the clearly specified attributes.
   */
  userValue: any;

  /** Configuration for making this column editable in table editing scenarios */
  cec?: ColumnEditConfig;
}

/** An inline-edit column always has its edit configuration after creation. */
export type EditableColumnConfig = ColumnConfig & { cec: ColumnEditConfig };

export function isEditableColumn(column: ColumnConfig | undefined): column is EditableColumnConfig {
  return column?.cec != null;
}

/**
 * Optional parameters interface for customizing column configurations during creation.
 * Provides a subset of ColumnConfig properties that can be specified when adding
 * columns to table configurations. Used by column creation methods to avoid
 * requiring all properties upfront.
 */
export interface OptionalParams {
  /** Pixel width, or the CSS width reported by a table resize. */
  width?: number | string;

  /** Custom value transformation function */
  fieldValueFN?: (dataobject: any, field: ColumnConfig, valueField: any) => any;

  /** Custom function producing the cell's hover text; defaults to the displayed value */
  cellTooltipFN?: (dataobject: any, field: ColumnConfig, valueField: any) => string | null | undefined;

  /** Text to append after the header text */
  headerSuffix?: string;

  /** Text to prepend before the header text */
  headerPrefix?: string;

  /** NLS key for column group header */
  headerGroupKey?: string;

  /** How field values should be translated */
  translateValues?: TranslateValue;

  /** Template identifier for conditional display logic */
  templateName?: string;

  /** Result or change column: positive values green, negative values red; implies `templateName: 'greenRed'`. */
  gainLossColor?: boolean;

  /** Maximum decimal places for numeric display */
  maxFractionDigits?: number;

  /** Minimum decimal places for numeric display */
  minFractionDigits?: number;

  /** Path within the row data object to the currency code for currency-specific precision formatting */
  currencyPrecisionField?: string;

  /** Fixed currency code whose precision is applied to all values of this numeric column */
  fixedCurrency?: string;

  /** Path within the row data object to an exact number of fraction digits decided by the backend */
  fractionDigitsField?: string;

  /** Exact number of fraction digits applied to all values of this numeric column */
  fixedFractionDigits?: number;

  /** Marks a price per unit, whose fraction digits are limited by its magnitude */
  unitPrice?: boolean;

  /** Group/total row configurations */
  columnGroupConfigs?: ColumnGroupConfig[];

  /** Type of filtering to enable */
  filterType?: FilterType;

  /** Predefined filter options */
  filterValues?: ValueLabelHtmlSelectOptions[];

  /** Visual grouping identifier */
  fieldsetName?: string;

  /** Pre-translated header text */
  headerTranslated?: string;

  /** Include in data exports */
  export?: boolean;

  /** User-defined value */
  userValue?: any;

  /** Configuration for making this column editable in table/tree-table editing scenarios */
  cec?: ColumnEditConfig;
}

/**
 * Enumeration defining input types for inline table cell editing.
 * Maps to appropriate Optimus UI components or native HTML input elements.
 * Used by EditableTableComponent to render the correct input control.
 */
export enum EditInputType {
  /** Native HTML text input for string values */
  Text = 'text',
  /** Native HTML number input for integer values */
  Number = 'number',
  /** Native HTML select (dropdown) for enumerated values */
  Select = 'select',
  /** Optimus UI InputNumber component for formatted numeric values */
  InputNumber = 'inputNumber',
  /** Optimus UI DatePicker component for date values */
  DatePicker = 'datePicker',
  /** Optimus UI Checkbox component for boolean values */
  Checkbox = 'checkbox',
  /** Native HTML textarea (pTextarea styled) for multi-line string values */
  Textarea = 'textarea',
  /** Read-only display - cell is not editable even in edit mode */
  ReadOnly = 'readonly'
}

/**
 * Configuration interface for editable table columns.
 * Combines property editing capabilities with validation rules to enable
 * in-place table editing functionality. Extends base editing and validation
 * interfaces to provide comprehensive editing support.
 *
 * @extends PropertyEditShare - provides valueKeyHtmlOptions for dropdown options
 * @extends ValidationErrorRule - provides validation and errors arrays
 */
export interface ColumnEditConfig extends PropertyEditShare, ValidationErrorRule {
  /**
   * Explicit input type for editing. If not set, will be inferred from the column's DataType.
   * Use this to override the default input type (e.g., use Select instead of Text for a String field).
   */
  inputType?: EditInputType;

  /**
   * Callback to determine if this specific cell is editable for a given row.
   * If not set, the cell is always editable when the row is in edit mode.
   * Useful for conditional editability (e.g., ID field editable only for new rows).
   *
   * @param row - The data object for the current row
   * @param field - The column configuration
   * @returns true if the cell should be editable
   */
  canEditFn?: (row: any, field: ColumnConfig) => boolean;

  /**
   * Declarative approach for dependent dropdowns: field name that this dropdown depends on.
   * When the parent field value changes, this dropdown's options will be updated.
   * Use with optionsMap for simple static mappings.
   */
  dependsOnField?: string;

  /**
   * Declarative mapping of parent field values to dropdown options.
   * Used together with dependsOnField for simple dependent dropdown scenarios.
   * Key is the parent field value, value is the array of options to display.
   *
   * @example
   * optionsMap: {
   *   'CATEGORY_A': [{ key: 'A1', value: 'Option A1' }, { key: 'A2', value: 'Option A2' }],
   *   'CATEGORY_B': [{ key: 'B1', value: 'Option B1' }]
   * }
   */
  optionsMap?: { [parentValue: string]: ValueKeyHtmlSelectOptions[] };

  /**
   * Callback approach for dependent dropdowns: dynamically provides options based on current row state.
   * Takes precedence over optionsMap when both are defined.
   * Use this for complex logic that cannot be expressed as a simple mapping.
   *
   * @param row - The data object for the current row
   * @param field - The column configuration
   * @returns Array of options to display in the dropdown
   */
  optionsProviderFn?: (row: any, field: ColumnConfig) => ValueKeyHtmlSelectOptions[];

  /**
   * Callback triggered when this field's value changes during editing.
   * Useful for cascading updates, validation, or updating other fields.
   *
   * @param row - The data object for the current row
   * @param field - The column configuration
   * @param newValue - The new value that was set
   */
  onChangeFn?: (row: any, field: ColumnConfig, newValue: any) => void;

  /** Placeholder text for text/number input fields */
  placeholder?: string;

  /** Maximum decimal places for InputNumber inputs (overrides column's maxFractionDigits in edit mode) */
  maxFractionDigits?: number;

  /** Minimum allowed value for number inputs */
  min?: number;

  /** Maximum allowed value for number inputs */
  max?: number;

  /** Minimum allowed date for DatePicker inputs */
  minDate?: Date;

  /** Maximum allowed date for DatePicker inputs */
  maxDate?: Date;

  /** Maximum character length for text inputs */
  maxLength?: number;

  /** Number of visible text rows for Textarea inputs (default 3) */
  rows?: number;
}

/**
 * Configuration class for grouped column displays in table sections such as subtotals and group footers.
 * Defines how to access and display values from backend model data in table group sections.
 *
 * The backend provides all numeric and data values within the model objects, but this configuration
 * specifies how to access the correct field values and optionally apply custom formatting or
 * extraction logic when simple field access is insufficient.
 *
 * This is primarily used in financial and reporting tables where group sections need to display
 * values like subtotals, counts, or other aggregated data that already exists in the backend model.

 */
export class ColumnGroupConfig {
  /** Translated text for display, absent until the translation service delivers it */
  textValueTranslated?: string;

  /** Number of columns this group configuration should span */
  colspan?: number;

  /**
   * Path within the group data object to the currency code (e.g. 'currency'). Group/grand-total rows have a
   * different shape than detail rows, so the currency path of the detail column does not apply to them.
   */
  currencyPrecisionField?: string;

  /**
   * Creates a new column group configuration for accessing backend model data.
   *
   * @param fieldValue - Field path to access the value directly from the backend model data;
   *                    null/undefined for a label-only group or custom fieldTextFN.
   * @param textValueKey - Translation key for the group label text (e.g., "TOTAL", "SUBTOTAL")
   * @param fieldTextFN - Custom function for extracting values when simple field access is insufficient.
   *                     Used when the required value needs special logic to extract from the model data.
   *                     Function receives the group data object containing all backend values.
   * @param optionalsGropuParams - Additional configuration options including column spanning
   */
  constructor(
    public fieldValue: string | null | undefined,
    public textValueKey?: string | null,
    public fieldTextFN?:
      ((columnConfig: ColumnConfig, arrIndex: number, groupChangeIndexMap: any, rowIndex: number) => any) | null,
    optionalsGropuParams?: OptionalGroupParams
  ) {
    if (optionalsGropuParams) {
      this.colspan = optionalsGropuParams.colspan;
      this.currencyPrecisionField = optionalsGropuParams.currencyPrecisionField;
    }
  }
}

/**
 * Optional parameters for configuring column group display properties.
 * Provides additional layout and spanning options for group configurations.
 */
export interface OptionalGroupParams {
  /**
   * Number of columns this group should span. Special value 99 indicates spanning all remaining available columns.
   * This value may be modified programmatically during layout calculations.
   */
  colspan?: number;

  /** Path within the group data object to the currency code for currency-specific precision formatting */
  currencyPrecisionField?: string;
}

/**
 * Enumeration defining different translation processing modes for column values.
 * Controls how field values are processed before being sent to the translation service,
 * enabling consistent handling of various data formats across the application.
 *
 * Values start at 1 to avoid conflicts with boolean falsy checks in conditional logic.
 */
export enum TranslateValue {
  /** Standard translation without modification. Values are passed directly to the translation service as-is.  */
  NORMAL = 1,
  /** Convert values to uppercase before translation. Useful for ensuring consistent translation key format.  */
  UPPER_CASE = 2,

  /**
   * Process array values by converting each element to uppercase, translating individually, then joining with comma separation.
   * Ideal for displaying lists of translated enum values.
   */
  UPPER_CASE_ARRAY_TO_COMMA_SEPERATED = 3
}

/**
 * Returns the property a table filters a column on, which is not always the field of the column itself.
 *
 * <p>
 * A text filter uses the shadow property of a column whose displayed value is translated or produced by a
 * fieldValueFN, because the user filters for what is shown and not for the raw value. A dropdown filter also uses the
 * shadow property of a fieldValueFN column, but not the translated one: its options carry the untranslated value.
 * Numeric and date filters always work on the raw value.
 * </p>
 *
 * <p>
 * Whoever reads or writes the filters of a table has to use this key, otherwise the filter is registered under a name
 * the table does not evaluate.
 * </p>
 *
 * @param columnConfig - Column whose filter key is needed
 * @returns The property name the table filters this column on
 */
export function getFilterKey(columnConfig: ColumnConfig): string {
  if (columnConfig.filterType === FilterType.withOptions) {
    return columnConfig.filterField || columnConfig.field;
  }
  return columnConfig.dataType === DataType.String
    ? columnConfig.filterField || columnConfig.fieldTranslated || columnConfig.field
    : columnConfig.field;
}
