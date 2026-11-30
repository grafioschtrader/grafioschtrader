import { Component, input, effect, untracked } from '@angular/core';

import { TranslateModule } from '@ngx-translate/core';
import { TableConfigBase } from '../../datashowbase/table.config.base';
import { ConfigurableTableComponent } from '../../datashowbase/configurable-table.component';
import { DataType } from '../../dynamic-form/models/data.type';
import { GNetMaintenanceWindow } from '../model/gnet';

/**
 * Table of the maintenance windows a remote GTNet instance has announced, shown in the maintenance panel of the
 * expanded row of {@code GNetSetupTableComponent}.
 *
 * A remote may announce several windows, and past ones stay listed until their announcement is deleted, so the
 * default sort puts the most recent first.
 */
@Component({
  selector: 'gnet-maintenance-window-table',
  imports: [TranslateModule, ConfigurableTableComponent],
  template: `
    <configurable-table
      [data]="maintenanceWindows()"
      [fields]="fields"
      [dataKey]="'idGNetMaintenanceWindow'"
      [containerClass]="{ 'data-container-full': true, 'nested-table': true }"
      [fieldsRevision]="fieldsRevision()"
      [valueGetterFn]="valueGetter"
      [customSortFn]="customSorter"
      [multiSortMeta]="multiSortMeta"
      [baseLocale]="baseLocale" />
  `
})
export class GNetMaintenanceWindowTableComponent extends TableConfigBase {
  readonly maintenanceWindows = input<GNetMaintenanceWindow[]>([]);

  constructor() {
    super();
    this.addColumnFeqH(DataType.DateTimeString, 'fromDateTime', true, false);
    this.addColumnFeqH(DataType.DateTimeString, 'toDateTime', true, false);
    this.multiSortMeta.push({ field: 'fromDateTime', order: -1 });
    this.prepareTableAndTranslate();

    effect(() => {
      this.maintenanceWindows();
      untracked(() => {
        const rows = this.maintenanceWindows();
        if (rows) this.createTranslatedValueStore(rows);
      });
    });
  }
}
