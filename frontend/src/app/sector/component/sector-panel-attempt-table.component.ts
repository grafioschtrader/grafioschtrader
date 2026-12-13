import { Component, computed, effect, input, untracked } from '@angular/core';

import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TranslateValue } from '../../lib/datashowbase/column.config';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import type { SectorPanelAttempt } from '../model/sector.panel';

/**
 * Last attempt of every source and dataset for one security: its outcome, the reason of a failure, the keys that
 * could not be mapped or resolved and when the next attempt is due.
 */
@Component({
  selector: 'sector-panel-attempt-table',
  template: `
    <configurable-table
      [data]="rows()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      [customSortFn]="customSorter"
      [multiSortMeta]="multiSortMeta"
      [valueGetterFn]="valueGetter"
      [contextMenuEnabled]="false"
      [scrollable]="false"
      [baseLocale]="baseLocale" />
  `,
  imports: [ConfigurableTableComponent]
})
export class SectorPanelAttemptTableComponent extends TableConfigBase {
  readonly attempts = input.required<SectorPanelAttempt[]>();

  /** Copies, so the translated values are not written into the response. */
  readonly rows = computed<SectorPanelAttempt[]>(() => this.attempts().map((a) => ({ ...a })));

  constructor() {
    super();
    this.addColumnFeqH(DataType.String, 'source', true, false, { translateValues: TranslateValue.NORMAL });
    this.addColumnFeqH(DataType.String, 'dataset', true, false);
    this.addColumnFeqH(DataType.DateTimeString, 'attemptTime', true, false);
    this.addColumnFeqH(DataType.String, 'outcome', true, false, { translateValues: TranslateValue.NORMAL });
    this.addColumnFeqH(DataType.NumericInteger, 'httpStatus', true, false);
    this.addColumnFeqH(DataType.String, 'reason', true, false, { width: 200 });
    this.addColumnFeqH(DataType.DateString, 'asOfDate', true, false);
    this.addColumnFeqH(DataType.NumericInteger, 'unmappedCount', true, false);
    this.addColumnFeqH(DataType.NumericInteger, 'unresolvedCount', true, false);
    this.addColumnFeqH(DataType.NumericInteger, 'retryCount', true, false);
    this.addColumnFeqH(DataType.DateTimeString, 'nextDue', true, false);
    this.multiSortMeta.push({ field: 'attemptTime', order: -1 });
    this.prepareTableAndTranslate();
    effect(() => {
      const rows = this.rows();
      untracked(() => this.createTranslatedValueStore(rows));
    });
  }
}
