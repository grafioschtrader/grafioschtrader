import { Component, computed, effect, input, linkedSignal, untracked, inject } from '@angular/core';
import type { LookThroughSource } from '../../entities/view/look.through';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppSettings } from '../../shared/app.settings';
import { LookThroughSourceDisplayRow, lookThroughSourceRows } from '../model/look.through.display';
import { securityRowMenu } from '../model/security.row.menu';
import { SectorPanelLauncherService } from '../../sector/service/sector.panel.launcher.service';

/**
 * The positions behind one row of the look-through: a direct holding with its value, a fund or CFD with its value,
 * product leverage, the exposure, the weight of the company in the fund and the attributed amount. The context menu
 * of a selected row opens the product page or the sector classification of its security.
 */
@Component({
  selector: 'look-through-source-table',
  template: `
    <configurable-table
      [data]="rows()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="rowKey"
      [customSortFn]="customSorter"
      [multiSortMeta]="multiSortMeta"
      [valueGetterFn]="valueGetter"
      [(selection)]="selectedRow"
      [showContextMenu]="true"
      [contextMenuItems]="contextMenuItems()"
      [contextMenuAppendTo]="'body'"
      [scrollable]="false"
      [baseLocale]="baseLocale" />
  `,
  imports: [ConfigurableTableComponent]
})
export class LookThroughSourceTableComponent extends TableConfigBase {
  readonly sources = input.required<LookThroughSource[]>();
  /** Main currency of the report. */
  readonly currency = input.required<string>();
  /** Product hyperlinks of the held securities, keyed by the id of the security. */
  readonly productLinks = input.required<Record<number, string>>();

  readonly rows = computed(() => lookThroughSourceRows(this.sources()));

  /** The row the context menu refers to; kept across a refresh while a row with the same key remains. */
  readonly selectedRow = linkedSignal<LookThroughSourceDisplayRow[], LookThroughSourceDisplayRow | null>({
    source: this.rows,
    computation: (rows, previous) =>
      rows.find((row) => previous?.value != null && row.rowKey === previous.value.rowKey) ?? null
  });
  private readonly sectorPanelLauncher = inject(SectorPanelLauncherService);
  /** Opens the product page or the sector classification of the selected security. */
  readonly contextMenuItems = computed(() =>
    securityRowMenu(
      this.translateService,
      this.sectorPanelLauncher,
      this.productLinks(),
      this.selectedRow()?.idSecuritycurrency
    )
  );

  constructor() {
    super();
    this.addColumn(DataType.String, 'name', 'NAME', true, false, { width: 220 });
    this.addColumn(DataType.Numeric, 'accountValueSecurityMC', 'VALUE_SECURITY', true, false, {
      templateName: 'greenRed'
    });
    this.addColumnFeqH(DataType.NumericRaw, 'leverageFactor', true, true);
    this.addColumn(DataType.Numeric, 'exposure', 'EXPOSURE', true, false, { templateName: 'greenRed' });
    this.addColumn(DataType.Numeric, 'weightPercentage', 'WEIGHT', true, false, {
      headerSuffix: '%',
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION,
      templateName: 'greenRed'
    });
    this.addColumn(DataType.Numeric, 'amount', 'AMOUNT', true, false, { templateName: 'greenRed' });
    this.multiSortMeta.push({ field: 'amount', order: -1 });
    this.prepareTableAndTranslate();
    effect(() => {
      const currency = this.currency();
      this.rows();
      untracked(() => {
        ['accountValueSecurityMC', 'exposure', 'amount'].forEach((field) => {
          const column = this.requireColumnConfigByField(field);
          column.headerSuffix = currency;
          column.fixedCurrency = currency;
        });
        this.prepareTableAndTranslate();
      });
    });
  }
}
