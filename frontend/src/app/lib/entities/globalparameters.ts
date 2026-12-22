import { ValueKeyHtmlSelectOptions } from '../dynamic-form/models/value.key.html.select.options';

export class Globalparameters {
  propertyName: string | null = null;
  propertyInt: number | null = null;
  propertyString: string | null = null;
  propertyDate: string | null = null;
  propertyDateTime: string | null = null;
  propertyBlob: string | null = null;
  propertyBlobAsText: string | null = null;
  changedBySystem: boolean | null = null;
  inputRule: string | null = null;
  /** Admitted names when propertyString is a comma-separated selection, each with its translation key as value. */
  listOptions: ValueKeyHtmlSelectOptions[] | null = null;
}
