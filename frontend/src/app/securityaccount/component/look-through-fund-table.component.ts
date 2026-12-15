import { Component, computed, effect, input, linkedSignal, untracked, inject } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import type { LookThroughFund } from '../../entities/view/look.through';
import { TranslateValue } from '../../lib/datashowbase/column.config';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppSettings } from '../../shared/app.settings';
import { securityRowMenu } from '../model/security.row.menu';
import { SectorPanelLauncherService } from '../../sector/service/sector.panel.launcher.service';

/**
 * The held funds as headings over their part of the rows: the value split into the identified companies, the part not
 * broken down, non-equity and the leverage offset. These amounts are already contained in the summed rows above and
 * are therefore not summed again. The context menu of a selected fund opens its product page or its sector
 * classification.
 */
@Component({
  selector: 'look-through-fund-table',
  template: `
    <configurable-table
      [data]="funds()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="idSecuritycurrency"
      [customSortFn]="customSorter"
      [multiSortMeta]="multiSortMeta"
      [valueGetterFn]="valueGetter"
      [(selection)]="selectedRow"
      [showContextMenu]="true"
      [contextMenuItems]="contextMenuItems()"
      [contextMenuAppendTo]="'body'"
      [scrollable]="false"
      [baseLocale]="baseLocale">
      <h5 caption>{{ 'LOOK_THROUGH_FUNDS' | translate }}</h5>
    </configurable-table>
  `,
  imports: [ConfigurableTableComponent, TranslateModule]
})
export class LookThroughFundTableComponent extends TableConfigBase {
  readonly funds = input.required<LookThroughFund[]>();
  /** Main currency of the report. */
  readonly currency = input.required<string>();
  /** Product hyperlinks of the held securities, keyed by the id of the security. */
  readonly productLinks = input.required<Record<number, string>>();

  /** The row the context menu refers to; kept across a refresh while a row with the same key remains. */
  readonly selectedRow = linkedSignal<LookThroughFund[], LookThroughFund | null>({
    source: this.funds,
    computation: (rows, previous) =>
      rows.find((row) => previous?.value != null && row.idSecuritycurrency === previous.value.idSecuritycurrency) ??
      null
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

  private static readonly AMOUNT_FIELDS = [
    'accountValueSecurityMC',
    'exposure',
    'identified',
    'remainder',
    'nonEquity',
    'leverageResidual'
  ];

  constructor() {
    super();
    this.addColumn(DataType.String, 'name', 'NAME', true, false, { width: 220 });
    this.addColumn(DataType.Numeric, 'accountValueSecurityMC', 'VALUE_SECURITY', true, false, {
      templateName: 'greenRed'
    });
    this.addColumnFeqH(DataType.NumericRaw, 'leverageFactor', true, true);
    this.addColumnFeqH(DataType.Numeric, 'exposure', true, true, { templateName: 'greenRed' });
    this.addColumnFeqH(DataType.Numeric, 'identified', true, false, { templateName: 'greenRed' });
    this.addColumn(DataType.Numeric, 'remainder', 'FUND_REMAINDER', true, false, { templateName: 'greenRed' });
    this.addColumn(DataType.Numeric, 'nonEquity', 'OTHER_ASSETS', true, false, { templateName: 'greenRed' });
    this.addColumnFeqH(DataType.Numeric, 'leverageResidual', true, true, { templateName: 'greenRed' });
    this.addColumnFeqH(DataType.Numeric, 'identifiedWeight', true, true, {
      headerSuffix: '%',
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION,
      fieldValueFN: (fund: LookThroughFund) => (fund.identifiedWeight == null ? null : fund.identifiedWeight * 100)
    });
    this.addColumnFeqH(DataType.NumericInteger, 'holdingCount', true, true);
    this.addColumn(DataType.String, 'profile.compositionKind', 'COMPOSITION_KIND', true, true, {
      translateValues: TranslateValue.NORMAL
    });
    this.addColumn(DataType.DateString, 'profile.asOfDate', 'SECTOR_AS_OF_DATE', true, true);
    this.multiSortMeta.push({ field: 'accountValueSecurityMC', order: -1 });
    this.prepareTableAndTranslate();
    effect(() => {
      const currency = this.currency();
      const funds = this.funds();
      untracked(() => {
        LookThroughFundTableComponent.AMOUNT_FIELDS.forEach((field) => {
          const column = this.requireColumnConfigByField(field);
          column.headerSuffix = currency;
          column.fixedCurrency = currency;
        });
        this.prepareTableAndTranslate();
        this.createTranslatedValueStore(funds);
      });
    });
  }
}
