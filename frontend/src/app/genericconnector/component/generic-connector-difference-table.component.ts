import { Component, input } from '@angular/core';

import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { ConnectorDifference } from '../model/generic-connector-gtnet.model';

/** Lists the settings in which an offered connector differs from the own one. */
@Component({
  selector: 'generic-connector-difference-table',
  template: `
    <configurable-table
      [data]="differences()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="path"
      [selectionMode]="null"
      [scrollable]="false"
      [contextMenuEnabled]="false"
      [customSortFn]="customSorter"
      [valueGetterFn]="valueGetter"
      [baseLocale]="baseLocale" />
  `,
  imports: [ConfigurableTableComponent]
})
export class GenericConnectorDifferenceTableComponent extends TableConfigBase {
  readonly differences = input.required<ConnectorDifference[]>();

  constructor() {
    super();
    this.addColumn(DataType.String, 'path', 'CONNECTOR_DIFF_PATH', true, false, { width: 200 });
    this.addColumn(DataType.String, 'ownValue', 'CONNECTOR_DIFF_OWN', true, false, { width: 280 });
    this.addColumn(DataType.String, 'offeredValue', 'CONNECTOR_DIFF_OFFERED', true, false, { width: 280 });
    this.prepareTableAndTranslate();
  }
}
