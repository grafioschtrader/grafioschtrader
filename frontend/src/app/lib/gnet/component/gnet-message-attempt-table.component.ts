import { Component, input, effect, untracked } from '@angular/core';

import { TranslateModule } from '@ngx-translate/core';
import { TranslateValue } from '../../datashowbase/column.config';
import { ConfigurableTableComponent } from '../../datashowbase/configurable-table.component';
import { TableConfigBase } from '../../datashowbase/table.config.base';
import { DataType } from '../../dynamic-form/models/data.type';
import { GNetMessageAttemptView } from '../model/gnet-message-attempt';

/** Read-only administrator table of the per-target outcomes of outgoing GTNet background messages. */
@Component({
  selector: 'gnet-message-attempt-table',
  imports: [TranslateModule, ConfigurableTableComponent],
  template: `
    <configurable-table
      [data]="messageAttempts()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      [dataKey]="'idGNetMessageAttempt'"
      [containerClass]="{ 'data-container-full': true, 'nested-table': true }"
      [valueGetterFn]="valueGetter"
      [customSortFn]="customSorter"
      [multiSortMeta]="multiSortMeta"
      [baseLocale]="baseLocale" />
  `
})
export class GNetMessageAttemptTableComponent extends TableConfigBase {
  readonly messageAttempts = input<GNetMessageAttemptView[]>([]);

  constructor() {
    super();
    this.addColumnFeqH(DataType.DateTimeNumeric, 'messageTimestamp', true, false);
    this.addColumnFeqH(DataType.String, 'messageCode', true, false, { translateValues: TranslateValue.NORMAL });
    this.addColumnFeqH(DataType.String, 'targetDomain', true, false);
    this.addColumnFeqH(DataType.String, 'attemptStatus', true, false, { translateValues: TranslateValue.NORMAL });
    this.addColumnFeqH(DataType.Numeric, 'tryCount', true, false);
    this.addColumnFeqH(DataType.DateTimeNumeric, 'lastAttemptTimestamp', true, false);
    this.addColumnFeqH(DataType.DateTimeNumeric, 'sendTimestamp', true, false);
    this.addColumnFeqH(DataType.String, 'lastError', true, false);
    this.multiSortMeta.push({ field: 'messageTimestamp', order: -1 });
    this.prepareTableAndTranslate();

    effect(() => {
      this.messageAttempts();
      untracked(() => {
        const rows = this.messageAttempts();
        if (rows) this.createTranslatedValueStore(rows);
      });
    });
  }
}
