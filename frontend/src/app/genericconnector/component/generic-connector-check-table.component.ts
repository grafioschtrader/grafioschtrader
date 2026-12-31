import { Component, computed, input } from '@angular/core';

import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { ConnectorCheckResult } from '../model/generic-connector-gtnet.model';

/** Shows for each endpoint of an offered connector what trying it has shown. */
@Component({
  selector: 'generic-connector-check-table',
  template: `
    <configurable-table
      [data]="rows()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="rowKey"
      [selectionMode]="null"
      [scrollable]="false"
      [contextMenuEnabled]="false"
      [customSortFn]="customSorter"
      [valueGetterFn]="valueGetter"
      [baseLocale]="baseLocale" />
  `,
  imports: [ConfigurableTableComponent]
})
export class GenericConnectorCheckTableComponent extends TableConfigBase {
  readonly result = input.required<ConnectorCheckResult>();

  readonly rows = computed(() =>
    this.result().endpoints.map((check, rowKey) => ({
      rowKey,
      endpoint: this.instant(check.feedSupport) + ' ' + this.instant(check.instrumentType),
      verdict: this.instant('CONNECTOR_VERDICT_' + check.verdict),
      usableRows: check.usableRows ?? null,
      firstDate: check.firstDate ?? null,
      lastDate: check.lastDate ?? null,
      findings: check.notCheckedReason
        ? this.instant('CONNECTOR_NOT_CHECKED_' + check.notCheckedReason)
        : check.findings.map((finding) => this.instant('CONNECTOR_FINDING_' + finding.code)).join('; ')
    }))
  );

  constructor() {
    super();
    this.addColumn(DataType.String, 'endpoint', 'CONNECTOR_CHECK_ENDPOINT', true, false, { width: 120 });
    this.addColumn(DataType.String, 'verdict', 'CONNECTOR_CHECK_VERDICT', true, false, { width: 120 });
    this.addColumn(DataType.NumericInteger, 'usableRows', 'CONNECTOR_CHECK_ROWS', true, false, { width: 70 });
    this.addColumn(DataType.DateString, 'firstDate', 'MIN_DATE', true, false, { width: 80 });
    this.addColumn(DataType.DateString, 'lastDate', 'MAX_DATE', true, false, { width: 80 });
    this.addColumn(DataType.String, 'findings', 'CONNECTOR_CHECK_FINDINGS', true, false, { width: 300 });
    this.prepareTableAndTranslate();
  }

  private instant(key: string): string {
    return this.translateService.instant(key);
  }
}
