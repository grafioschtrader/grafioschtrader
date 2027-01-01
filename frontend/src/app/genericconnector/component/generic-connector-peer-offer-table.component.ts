import { Component, computed, input, output } from '@angular/core';

import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { ConnectorOfferRow } from '../model/generic-connector-gtnet.model';

/** One row of the table with its source. */
interface DisplayedOffer {
  rowKey: number;
  shortId: string;
  domainUrl: string | null;
  feeds: string;
  needsApiKey: boolean;
  state: string;
  peers: string;
}

/** Lists the connectors the GTNet peers offer; a row can be selected to see its details. */
@Component({
  selector: 'generic-connector-peer-offer-table',
  template: `
    <configurable-table
      [data]="displayedOffers()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="rowKey"
      selectionMode="single"
      [selection]="selectedRow()"
      (rowSelect)="offerSelected.emit(offers()[$event.data.rowKey])"
      (rowUnselect)="offerSelected.emit(null)"
      [scrollable]="false"
      [contextMenuEnabled]="false"
      [customSortFn]="customSorter"
      [valueGetterFn]="valueGetter"
      [baseLocale]="baseLocale" />
  `,
  imports: [ConfigurableTableComponent]
})
export class GenericConnectorPeerOfferTableComponent extends TableConfigBase {
  readonly offers = input.required<ConnectorOfferRow[]>();
  /** The offer whose row is highlighted. */
  readonly selectedOffer = input<ConnectorOfferRow | null>(null);
  readonly offerSelected = output<ConnectorOfferRow | null>();

  readonly displayedOffers = computed<DisplayedOffer[]>(() =>
    this.offers().map((offer, rowKey) => ({
      rowKey,
      shortId: offer.shortId,
      domainUrl: offer.connector?.domainUrl ?? null,
      feeds: (offer.connector?.endpoints ?? [])
        .map((endpoint) => this.instant(endpoint.feedSupport) + ' ' + this.instant(endpoint.instrumentType))
        .join(', '),
      needsApiKey: offer.connector?.needsApiKey ?? false,
      state: this.instant('CONNECTOR_OFFER_STATE_' + offer.state),
      peers: offer.peers.map((peer) => peer.domain).join(', ')
    }))
  );

  readonly selectedRow = computed<DisplayedOffer | null>(() => {
    const offer = this.selectedOffer();
    return offer ? (this.displayedOffers()[this.offers().indexOf(offer)] ?? null) : null;
  });

  constructor() {
    super();
    this.addColumnFeqH(DataType.String, 'shortId', true, false, { width: 100 });
    this.addColumnFeqH(DataType.String, 'domainUrl', true, false, { width: 180 });
    this.addColumn(DataType.String, 'feeds', 'CONNECTOR_OFFER_FEEDS', true, false, { width: 180 });
    this.addColumnFeqH(DataType.Boolean, 'needsApiKey', true, false, { width: 60, templateName: 'check' });
    this.addColumn(DataType.String, 'state', 'CONNECTOR_OFFER_STATE', true, false, { width: 100 });
    this.addColumn(DataType.String, 'peers', 'CONNECTOR_OFFER_PEERS', true, false, { width: 200 });
    this.prepareTableAndTranslate();
  }

  private instant(key: string): string {
    return this.translateService.instant(key);
  }
}
