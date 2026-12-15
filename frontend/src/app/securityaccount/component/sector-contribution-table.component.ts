import { Component, computed, effect, input, linkedSignal, untracked, inject } from '@angular/core';
import type { SectorContribution } from '../../entities/view/sector.allocation';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TranslateValue } from '../../lib/datashowbase/column.config';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppSettings } from '../../shared/app.settings';
import { SectorContributionDisplayRow, sectorContributionRows } from '../model/sector.allocation.display';
import { securityRowMenu } from '../model/security.row.menu';
import { SectorPanelLauncherService } from '../../sector/service/sector.panel.launcher.service';

/**
 * The positions behind one row of the sector allocation: account value, leverage, exposure, weight in the row and
 * attributed amount, with the origin of the distribution — composition kind, sector assignment of the contributing sleeve, the
 * taxonomy of the provider and, for a proxy, the security whose composition stands in. Below a macro group each
 * contribution also names its original sector. The context menu of a selected row opens the product page or the
 * sector classification of its security.
 */
@Component({
  selector: 'sector-contribution-table',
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
export class SectorContributionTableComponent extends TableConfigBase {
  readonly contributions = input.required<SectorContribution[]>();
  /** Main currency of the report. */
  readonly currency = input.required<string>();
  /** Shows the original sector of each contribution, for a row of a macro group. */
  readonly showSector = input(false);
  /** Product hyperlinks of the held securities, keyed by the id of the security. */
  readonly productLinks = input.required<Record<number, string>>();

  readonly rows = computed(() => sectorContributionRows(this.contributions()));

  /** The row the context menu refers to; kept across a refresh while a row with the same key remains. */
  readonly selectedRow = linkedSignal<SectorContributionDisplayRow[], SectorContributionDisplayRow | null>({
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
    this.addColumnFeqH(DataType.String, 'sector', false, false, { translateValues: TranslateValue.NORMAL });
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
    this.addColumnFeqH(DataType.String, 'compositionKind', true, true, { translateValues: TranslateValue.NORMAL });
    this.addColumnFeqH(DataType.String, 'sectorAssignment', true, true, { translateValues: TranslateValue.NORMAL });
    this.addColumn(DataType.String, 'taxonomy', 'SECTOR_TAXONOMY', false, true, {
      translateValues: TranslateValue.NORMAL
    });
    this.addColumn(DataType.String, 'source', 'SECTOR_SOURCE', false, true, { translateValues: TranslateValue.NORMAL });
    this.addColumn(DataType.String, 'proxyName', 'PROXY', true, true);
    this.addColumn(DataType.DateString, 'asOfDate', 'SECTOR_AS_OF_DATE', true, true);
    this.addColumnFeqH(DataType.Boolean, 'replicationUnconfirmed', true, true, { templateName: 'check' });
    this.multiSortMeta.push({ field: 'amount', order: -1 });
    this.prepareTableAndTranslate();
    effect(() => {
      const rows = this.rows();
      const currency = this.currency();
      const showSector = this.showSector();
      untracked(() => {
        this.requireColumnConfigByField('sector').visible = showSector;
        ['accountValueSecurityMC', 'exposure', 'amount'].forEach((field) => {
          const column = this.requireColumnConfigByField(field);
          column.headerSuffix = currency;
          column.fixedCurrency = currency;
        });
        this.prepareTableAndTranslate();
        this.createTranslatedValueStore(rows);
      });
    });
  }
}
