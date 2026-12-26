import { GroupItem } from './value.key.html.select.options';
import { InputType } from './input.type';
import type { FocusableInput } from './focusable-input';
import type { ButtonNeeds } from './button-needs';
import { BaseFieldFieldgroupConfig } from './base.field.fieldgroup.config';
import { BaseFieldDefinition, PropertyEditShare } from './base.field.definition';
import { MenuItem, TreeNode } from '@openng/optimus-ui/api';

/**
 * Definition of input elements and buttons.
 */
export interface FieldConfig extends BaseFieldFieldgroupConfig, BaseFieldDefinition, PropertyEditShare {
  /**
   * Disable works directly on the angular form control. Normally on the view the
   * field gets darker.
   */
  disabled?: boolean;

  /** Label on field are not shown   */
  invisible?: boolean;

  /** Attention: Change state of readonly is not working [readonly]  */
  readonly?: boolean;

  /** Normally buttons are placed at the end of form  */
  buttonInForm?: boolean;

  /** Contains the key for the i18n Translation No translation and output if the string begins with a "_".   */
  labelKey?: string;

  /** Translation key of a heading shown above the field across the whole form width; null or absent shows none. */
  fieldHeader?: string | null;

  /** Follows after the label and before the input/output field */
  labelSuffix?: string;

  icon?: string;

  /** Output that follows after the input field */
  fieldSuffix?: string | null;

  /** Help text to be shown */
  labelHelpText?: string;

  /** This help text is shown. It is copied from labelHelpText when help button is clicked  */
  labelShowText?: string | null;

  /** To Uppercase */
  upperCase?: boolean;

  /** Optimus Dropdown may have children. For buttons can be used for loading state. */
  groupItemUseOrLoading?: boolean;

  /** Contains the items for an Optimus dropdown. */
  groupItem?: GroupItem[];

  /** Enables a search/filter input inside Optimus dropdown (p-select) overlay */
  filter?: boolean;

  /**
   * A short hint that describes the expected value of an input field.
   * The short hint is displayed in the input field before the user enters a value.
   */
  placeholder?: string;

  /** Input type is the indicator for the html element. */
  inputType: InputType;

  /**
   * Property name of the business object, it is used to transform from existing Object to the view. It is used for referenced
   * objects.
   */
  dataproperty?: string;

  /** Sometimes the full object is used not only the id of the object. When only the id is expected to not use this.  */
  referencedDataObject?: any;

  /** The rendered input of the field, registered by the input component of either dynamic form. */
  baseInputComponent?: FocusableInput;

  /** Defines the width of input field. */
  inputWidth?: number;

  /** Number of rows in a text area */
  textareaRows?: number;

  /** Used for limit the maximal numbers of input character */
  maxLength?: number | null;

  /**
   * Can be used to make a different row layout. Normally only a label and the input field occupies a single row.
   * This number must be 6 for two input fields with there labels.
   */
  usedLayoutColumns?: number;

  /** Default value */
  defaultValue?: any;

  /** Used for Optimus p-inputNumber */
  inputNumberSettings?: InputNumberSetting;

  calendarConfig?: CalendarConfig;

  /** Can only be used for input InputType.Input  */
  min?: number | null;
  max?: number | null;

  /** Value connected to this definition */
  userDefinedValue?: number | string;

  /** Function which is called when this function is defined */
  buttonFN?: (event?: any) => void;

  /** Only for a function button: inputs it needs. It stays disabled until all of them have a value. */
  needs?: ButtonNeeds;

  /**
   * Name of the fieldset, it is also used as translation key. In the view
   *  a box is drawn around a fieldset.
   */
  fieldsetName?: string;

  /** Only for the input suggestion */
  suggestions?: string[];
  suggestionsFN?: (event: { query: string }) => void;

  /** TreeNode array for Optimus TreeSelect component */
  treeNodes?: TreeNode[];

  /** Whether TreeSelect propagates selection to children/parents (default true) */
  propagateTreeSelection?: boolean;

  /** Accepted file upload type */
  acceptFileUploadType?: string;

  /** Sometimes it is required to get die file list directly after choosing the file/s
   *
   * @param fileList List of files
   */
  handleChangeFileInputFN?: (fileList: FileList) => void;

  /** Used for proposed data changes */
  labelTitle?: string;

  /** TODO: May be used for entering functions and variables as MenuItem in the Texterea.  */
  contextMenuItems?: MenuItem[];
}

export interface InputNumberSetting {
  maxFractionDigits?: number;
  currency?: string;
  prefix?: string;
  allowNegative?: boolean;
  allowEmpty?: boolean;
  /** When true, zero values from the backend are displayed as empty and empty input is sent as null */
  treatZeroAsNull?: boolean;
  /** When true, zero is not allowed as input value (validation error) */
  excludeZero?: boolean;
}

export interface CalendarConfig {
  minDate?: Date | null;
  maxDate?: Date;
  disabledDays?: number[];
  disabledDates?: Date[];
}
