export class ValueKeyHtmlSelectOptions {
  disabled?: boolean;

  constructor(
    public key: number | string | null,
    public value: string
  ) {}
}

export class GroupItem {
  disabled?: boolean;
  /** Options of a group heading; absent for a selectable option. */
  children?: GroupItem[];
  /** Optional styled text fragments; plain value/optionsText remain available for searching and accessibility. */
  textSegments?: SelectTextSegment[];

  /**
   *  Description of the constructor.
   *
   * @param key Key which is used intern
   * @param value This value is shown in the dropdown box
   * @param optionsText This value is shown in the list of options
   * @param img Options may have a leading image, given as the css class of a sprite such as the flag icons
   * @param iconClass Options may have a leading icon font class instead of an image, such as 'pi pi-globe gt-icon'. An icon
   *                  font draws through a pseudo element and therefore cannot be carried by img, which renders an
   *                  image element.
   */
  constructor(
    public key: number | string | null,
    public value: string | null,
    public optionsText: string,
    public img: string | null,
    public iconClass?: string | null
  ) {}
}

/** A text-only dropdown fragment, optionally styled and explained by a native tooltip. */
export interface SelectTextSegment {
  text: string;
  cssClass?: string;
  title?: string;
}
