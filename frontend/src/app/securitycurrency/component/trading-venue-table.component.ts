import { Component, computed, DestroyRef, effect, inject, input, output, signal, untracked } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateModule } from '@ngx-translate/core';
import { MenuItem } from '@openng/optimus-ui/api';
import { BaseSettings } from '../../lib/base.settings';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { Helper } from '../../lib/helper/helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import type { TradingVenue, TradingVenueList } from '../model/instrument-defect';

/**
 * Venues at which data providers quote a defective security in its currency, shown in the expanded row of a defective
 * price connector. An exchange often stops quoting a security without a notice while others go on; the day of the last
 * price shows which ones. Its context menu takes over a venue that still has prices and exists as stock exchange in
 * GT; the hosting tab then opens the security with that exchange and a connector for it.
 */
@Component({
  selector: 'trading-venue-table',
  template: `
    @let list = venueList();
    <strong>{{ 'DEFECT_VENUES' | translate: { currency: currency() } }}</strong>
    @if (list && list.failedProviders.length > 0) {
      <p>{{ 'DEFECT_VENUES_FAILED' | translate: { providers: list.failedProviders.join(', ') } }}</p>
    }
    @if (list && list.venues.length === 0) {
      <p>{{ 'DEFECT_VENUES_NONE' | translate: { currency: currency() } }}</p>
    } @else {
      <configurable-table
        [data]="venues()"
        [fields]="fields"
        [fieldsRevision]="fieldsRevision()"
        dataKey="venueKey"
        selectionMode="single"
        [selection]="selectedVenue()"
        (selectionChange)="onSelectionChange($event)"
        [customSortFn]="customSorter"
        [multiSortMeta]="multiSortMeta"
        [valueGetterFn]="valueGetter"
        [baseLocale]="baseLocale"
        [loading]="!list || busy()"
        [scrollable]="false"
        [contextMenuEnabled]="true"
        [contextMenuItems]="contextMenuItems()"
        [contextMenuAppendTo]="'body'"
        [showContextMenu]="true" />
    }
  `,
  imports: [TranslateModule, ConfigurableTableComponent]
})
export class TradingVenueTableComponent extends TableConfigBase {
  /** The venues of the security; null while they are requested. */
  readonly venueList = input<TradingVenueList | null>(null);
  /** Currency of the security, the only one the list contains. */
  readonly currency = input.required<string>();
  /** True while the connectors are tried for a venue the user takes over. */
  readonly busy = input(false);
  /** Emits the venue the user takes over. */
  readonly takeOver = output<TradingVenue>();

  readonly venues = computed<TradingVenue[]>(() => this.venueList()?.venues ?? []);
  readonly selectedVenue = signal<TradingVenue | null>(null);
  readonly contextMenuItems = signal<MenuItem[]>([]);

  private readonly destroyRef = inject(DestroyRef);
  private menuTemplate: MenuItem[] = [];

  constructor() {
    super();
    this.addColumnFeqH(DataType.String, 'tradingVenue', true, false, { width: 200 });
    this.addColumn(DataType.String, 'stockexchangeName', 'STOCKEXCHANGE_IN_GT', true, false, { width: 200 });
    this.addColumnFeqH(DataType.Boolean, 'currentVenue', true, false, { width: 70, templateName: 'check' });
    this.addColumn(DataType.Boolean, 'active', 'ACTIVE_VENUE', true, false, { width: 90, templateName: 'check' });
    this.addColumnFeqH(DataType.DateString, 'lastPriceDate', true, false, { width: 100 });
    this.addColumn(DataType.Numeric, 'lastPrice', 'LAST', true, false, {
      unitPrice: true,
      width: 90,
      maxFractionDigits: this.gps.getMaxFractionDigits()
    });
    this.addColumn(DataType.NumericInteger, 'volume4Weeks', 'VOLUME_4_WEEKS', true, false, { width: 110 });
    this.prepareTableAndTranslate();

    TranslateHelper.translateMenuItems$(
      [{ label: 'APPLY' + BaseSettings.DIALOG_MENU_SUFFIX, command: () => this.takeOverSelected() }],
      this.translateService
    )
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((menuItems) => {
        this.menuTemplate = menuItems;
        this.publishMenu();
      });

    effect(() => {
      const venues = this.venues();
      this.busy();
      untracked(() => {
        const key = this.selectedVenue()?.venueKey;
        this.selectedVenue.set(venues.find((venue) => venue.venueKey === key) ?? null);
        this.publishMenu();
      });
    });
  }

  onSelectionChange(selection: TradingVenue | TradingVenue[] | null): void {
    this.selectedVenue.set(Helper.singleSelection(selection));
    this.publishMenu();
  }

  private takeOverSelected(): void {
    const venue = this.selectedVenue();
    if (venue) {
      this.takeOver.emit(venue);
    }
  }

  private publishMenu(): void {
    const venue = this.selectedVenue();
    const possible = venue != null && venue.active && venue.idStockexchange != null && !this.busy();
    this.contextMenuItems.set(this.menuTemplate.map((item) => ({ ...item, disabled: !possible })));
  }
}
