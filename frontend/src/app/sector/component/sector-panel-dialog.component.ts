import { Component, computed, DestroyRef, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateModule } from '@ngx-translate/core';
import { ConfirmationService } from '@openng/optimus-ui/api';
import { ButtonModule } from '@openng/optimus-ui/button';
import { DialogService, DynamicDialogConfig } from '@openng/optimus-ui/dynamicdialog';
import { Observable } from 'rxjs';

import { ColumnConfig, TranslateValue } from '../../lib/datashowbase/column.config';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { ValueKeyHtmlSelectOptions } from '../../lib/dynamic-form/models/value.key.html.select.options';
import { UploadFileDialogComponent } from '../../lib/generaldialog/component/upload-file-dialog.component';
import { AdditionalFieldConfig, FileUploadParam } from '../../lib/generaldialog/model/file.upload.param';
import { AppHelper } from '../../lib/helper/app.helper';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { ValueFormatHelper } from '../../lib/helper/value.format.helper';
import { ProcessedAction } from '../../lib/types/processed.action';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import { AppHelpIds } from '../../shared/help/help.ids';
import type { SectorPanel } from '../model/sector.panel';
import { fractionToPercent } from '../model/sector.percent';
import { SectorService } from '../service/sector.service';
import {
  SectorCommodityDistributionData,
  SectorCommodityDistributionDialogComponent,
  SectorCommodityDistributionResult
} from './sector-commodity-distribution-dialog.component';
import {
  SectorDecisionData,
  SectorDecisionDialogComponent,
  SectorDecisionModel
} from './sector-decision-dialog.component';
import {
  SectorDistributionData,
  SectorDistributionDialogComponent,
  SectorDistributionResult
} from './sector-distribution-dialog.component';
import { SectorPanelAttemptTableComponent } from './sector-panel-attempt-table.component';
import { SectorPanelCommodityWeightTableComponent } from './sector-panel-commodity-weight-table.component';
import { SectorPanelConstituentTableComponent } from './sector-panel-constituent-table.component';
import { SectorPanelWeightTableComponent } from './sector-panel-weight-table.component';

/** Data passed to the panel through the DynamicDialog configuration. */
export interface SectorPanelDialogData {
  idSecuritycurrency: number;
  /** Set by the panel when a change was saved, so the opener can read its view again after the panel closes. */
  changed: boolean;
}

/** One labelled figure of a section. */
interface PanelEntry {
  label: string;
  value: string;
}

/** A titled group of figures; a section without any figure is not shown. */
interface PanelSection {
  titleKey: string;
  entries: PanelEntry[];
}

/** A button of the panel, offered only when the backend grants the action. */
interface PanelAction {
  key: string;
  run: () => void;
}

/**
 * Sector panel of one security: the published profile, the decisions that govern which composition is loaded, the
 * canonical classification of a direct share, the sector distribution, the largest constituents and the last attempt
 * of every source. The actions the caller may perform are offered as buttons; each one answers with the panel as it
 * stands afterwards. The backend checks every action again, the buttons only reflect its permissions.
 */
@Component({
  template: `
    @let p = panel();
    @if (p) {
      <div class="d-flex align-items-center mb-2">
        <div>
          <strong>{{ p.name }}</strong>
          @if (p.isin) {
            ({{ p.isin }})
          }
        </div>
        <p-button class="ms-auto" [rounded]="true" (click)="helpLink()">
          <i class="pi pi-question" pButtonIcon></i>
        </p-button>
      </div>
      @for (warning of warnings(); track warning) {
        <div class="alert alert-warning py-1 mb-1">{{ warning | translate }}</div>
      }
      @if (actions().length > 0) {
        <div class="d-flex flex-wrap gap-2 my-2">
          @for (action of actions(); track action.key) {
            <p-button [label]="action.key | translate" size="small" [disabled]="busy()" (click)="action.run()" />
          }
        </div>
      }
      @for (section of sections(); track section.titleKey) {
        <h6 class="mt-3">{{ section.titleKey | translate }}</h6>
        <div class="gbox">
          @for (entry of section.entries; track entry.label) {
            <div>
              <div class="glabel">{{ entry.label }}</div>
              <div class="gvalue">{{ entry.value }}</div>
            </div>
          }
        </div>
      }
      @if (p.assetclassType === 'COMMODITIES') {
        @if (p.commodityWeights.length > 0) {
          <h6 class="mt-3">{{ 'COMMODITY_WEIGHTS' | translate }}</h6>
          <sector-panel-commodity-weight-table [weights]="p.commodityWeights" />
        }
      } @else if (p.weights.length > 0) {
        <h6 class="mt-3">{{ 'SECTOR_WEIGHTS' | translate }}</h6>
        <sector-panel-weight-table [weights]="p.weights" />
      }
      @if (p.topConstituents.length > 0) {
        <h6 class="mt-3">{{ 'SECTOR_TOP_CONSTITUENTS' | translate }}</h6>
        <sector-panel-constituent-table [constituents]="p.topConstituents" />
      }
      @if (p.attempts.length > 0) {
        <h6 class="mt-3">{{ 'SECTOR_ATTEMPTS' | translate }}</h6>
        <sector-panel-attempt-table [attempts]="p.attempts" />
      }
      <upload-file-dialog
        [visibleDialog]="visibleUpload()"
        [fileUploadParam]="uploadParam"
        (closeDialog)="uploadClosed($event)" />
    }
  `,
  imports: [
    TranslateModule,
    ButtonModule,
    UploadFileDialogComponent,
    SectorPanelWeightTableComponent,
    SectorPanelCommodityWeightTableComponent,
    SectorPanelConstituentTableComponent,
    SectorPanelAttemptTableComponent
  ]
})
export class SectorPanelDialogComponent extends ShowRecordConfigBase {
  private readonly sectorService = inject(SectorService);
  private readonly dialogService = inject(DialogService);
  private readonly confirmationService = inject(ConfirmationService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly data: SectorPanelDialogData = inject(DynamicDialogConfig).data;

  readonly panel = signal<SectorPanel | null>(null);
  readonly busy = signal(false);
  readonly visibleUpload = signal(false);

  readonly uploadParam = new FileUploadParam(
    AppHelpIds.HELP_SECTOR_PANEL,
    new AdditionalFieldConfig(
      [DynamicFieldHelper.createFieldTextareaInputStringHeqF('manualReason', 255, true)],
      (value: { [name: string]: unknown }, formData: FormData) =>
        formData.append('reason', String(value['manualReason'] ?? ''))
    ),
    '.csv,text/csv,text/plain',
    'SECTOR_UPLOAD_HOLDINGS',
    false,
    this.sectorService,
    this.data.idSecuritycurrency
  );

  private readonly profileFields: ColumnConfig[];
  private readonly configFields: ColumnConfig[];
  private readonly issueFields: ColumnConfig[];
  private readonly limitFields: ColumnConfig[];

  readonly warnings = computed<string[]>(() => {
    const p = this.panel();
    if (!p) {
      return [];
    }
    return [
      ...(p.profile ? [] : ['SECTOR_NO_PROFILE']),
      ...(p.shortWarning ? ['SECTOR_SHORT_WARNING'] : []),
      ...(p.replicationUnconfirmed ? ['REPLICATION_UNCONFIRMED'] : []),
      ...(p.config?.needsConfirmation ? ['SECTOR_NEEDS_CONFIRMATION'] : []),
      ...(p.profile?.recomputePending ? ['SECTOR_RECOMPUTE_PENDING'] : [])
    ];
  });

  readonly actions = computed<PanelAction[]>(() => {
    const p = this.panel();
    const permissions = p?.permissions;
    if (!p || !permissions) {
      return [];
    }
    const all: [boolean, PanelAction][] = [
      [permissions.refresh, { key: 'SECTOR_REFRESH_NOW', run: () => this.refreshNow() }],
      [permissions.issuerReference, { key: 'SECTOR_SET_ISSUER', run: () => this.editIssuer() }],
      [permissions.replication, { key: 'SECTOR_SET_REPLICATION', run: () => this.editReplication() }],
      [permissions.proxy, { key: 'SECTOR_SET_PROXY', run: () => this.editProxy() }],
      [permissions.issueSector, { key: 'SECTOR_SET_SECTOR', run: () => this.editEquitySector() }],
      [permissions.bondIssuer, { key: 'SECTOR_SET_BOND_ISSUER', run: () => this.editBondIssuer(p) }],
      [permissions.distribution && p.directBond, { key: 'SECTOR_SET_SECTOR', run: () => this.editBondSector() }],
      [
        permissions.distribution && !p.directBond,
        { key: 'SECTOR_SET_DISTRIBUTION', run: () => this.editDistribution() }
      ],
      [
        permissions.editCommodityDistribution,
        { key: 'COMMODITY_DISTRIBUTION_EDIT', run: () => this.editCommodityDistribution() }
      ],
      [permissions.holdingsFile, { key: 'SECTOR_UPLOAD_HOLDINGS', run: () => this.visibleUpload.set(true) }],
      [permissions.confirm, { key: 'SECTOR_CONFIRM_MANUAL', run: () => this.confirmManual() }],
      [permissions.removeManual, { key: 'SECTOR_REMOVE_MANUAL', run: () => this.removeManual() }]
    ];
    return all.filter(([granted]) => granted).map(([, action]) => action);
  });

  readonly sections = computed<PanelSection[]>(() => {
    this.fieldsRevision();
    const p = this.panel();
    if (!p) {
      return [];
    }
    const view = this.displayView(p);
    return [
      this.section('SECTOR_PROFILE', view, this.profileFields),
      this.section('SECTOR_CONFIG', view, this.configFields),
      this.section('SECTOR_ISSUE', view, this.issueFields),
      this.section('SECTOR_LIMITS', view, this.limitFields)
    ].filter((s) => s.entries.length > 0);
  });

  constructor() {
    super();
    this.profileFields = this.createProfileFields();
    this.configFields = this.createConfigFields();
    this.issueFields = [
      this.translated('issue.sector', 'ECONOMIC_SECTOR'),
      this.translated('issue.sectorSource', 'SECTOR_SOURCE'),
      this.translated('issue.originSource', 'ORIGIN_SOURCE'),
      this.addColumn(DataType.String, 'issue.peerDomain', 'PEER_DOMAIN', true, false),
      this.translated('issue.sectorCheck', 'SECTOR_CHECK'),
      this.addColumn(DataType.DateString, 'issue.sectorAsOf', 'SECTOR_AS_OF', true, false),
      this.addColumn(DataType.String, 'issue.manualReason', 'MANUAL_REASON', true, false)
    ];
    this.limitFields = [
      this.addColumn(DataType.NumericInteger, 'limits.fileMaxRows', 'SECTOR_FILE_MAX_ROWS', true, false),
      this.addColumn(DataType.NumericInteger, 'limits.fileMaxNewIssues', 'SECTOR_FILE_MAX_NEW_ISSUES', true, false),
      this.addColumn(DataType.NumericInteger, 'limits.tenantMaxRows', 'SECTOR_TENANT_MAX_ROWS', true, false),
      this.count('limits.holdingsRowsToday', 'SECTOR_HOLDINGS_ROWS_TODAY'),
      this.addColumn(DataType.NumericInteger, 'limits.holdingsRowsPerDay', 'SECTOR_HOLDINGS_ROWS_PER_DAY', true, false),
      this.count('limits.distributionsToday', 'SECTOR_DISTRIBUTIONS_TODAY'),
      this.addColumn(DataType.NumericInteger, 'limits.distributionsPerDay', 'SECTOR_DISTRIBUTIONS_PER_DAY', true, false)
    ];
    this.translateHeadersAndColumns();
    this.load();
  }

  /** Opens the user manual page on the sector classification of a security. */
  helpLink(): void {
    this.gps.toExternalHelpWebpage(this.gps.getUserLang(), AppHelpIds.HELP_SECTOR_PANEL);
  }

  uploadClosed(processedActionData: ProcessedActionData): void {
    this.visibleUpload.set(false);
    if (processedActionData.action === ProcessedAction.UPDATED) {
      this.data.changed = true;
      this.load();
    }
  }

  private createProfileFields(): ColumnConfig[] {
    return [
      this.translated('profile.source', 'SOURCE'),
      this.translated('profile.originSource', 'ORIGIN_SOURCE'),
      this.addColumn(DataType.String, 'profile.peerDomain', 'PEER_DOMAIN', true, false),
      this.translated('profile.compositionKind', 'COMPOSITION_KIND'),
      this.translated('profile.sectorAssignment', 'SECTOR_ASSIGNMENT'),
      this.translated('profile.quality', 'QUALITY'),
      this.addColumn(DataType.String, 'profile.compositionName', 'COMPOSITION_NAME', true, false),
      this.translated('profile.compositionSource', 'COMPOSITION_SOURCE'),
      this.addColumn(DataType.DateString, 'profile.asOfDate', 'AS_OF_DATE', true, false),
      this.addColumn(DataType.DateString, 'profile.publishedDate', 'PUBLISHED_DATE', true, false),
      this.addColumn(DataType.DateTimeString, 'profile.fetchedTime', 'FETCHED_TIME', true, false),
      this.addColumn(DataType.DateTimeString, 'profile.computedTime', 'COMPUTED_TIME', true, false),
      this.percent('profile.grossWeight', 'GROSS_WEIGHT'),
      this.percent('profile.equityWeight', 'EQUITY_WEIGHT'),
      this.percent('profile.identifiedWeight', 'IDENTIFIED_WEIGHT'),
      this.percent('profile.nonEquityWeight', 'NON_EQUITY_WEIGHT'),
      this.percent('profile.unresolvedGrossWeight', 'UNRESOLVED_GROSS_WEIGHT'),
      this.percent('profile.unidentifiedGrossWeight', 'UNIDENTIFIED_GROSS_WEIGHT'),
      this.addColumn(DataType.NumericInteger, 'constituentCount', 'CONSTITUENT_COUNT', true, false),
      this.addColumn(DataType.String, 'profile.manualReason', 'MANUAL_REASON', true, false),
      this.addColumn(DataType.String, 'profile.manualUser', 'MANUAL_USER', true, false)
    ];
  }

  private createConfigFields(): ColumnConfig[] {
    return [
      this.translated('config.replication', 'REPLICATION'),
      this.translated('config.replicationOrigin', 'REPLICATION_ORIGIN'),
      this.translated('config.aggregateSource', 'AGGREGATE_SOURCE'),
      this.addColumn(DataType.String, 'config.proxyName', 'PROXY_NAME', true, false),
      this.translated('config.proxyOrigin', 'PROXY_ORIGIN'),
      this.translated('config.issuerSource', 'ISSUER_SOURCE'),
      this.addColumn(DataType.String, 'config.issuerRef', 'ISSUER_REF', true, false),
      this.addColumn(DataType.String, 'bondIssuer.name', 'BOND_ISSUER', true, false),
      this.addColumn(DataType.String, 'bondIssuer.issuerKey', 'ISSUER_KEY', true, false),
      this.addColumn(DataType.DateTimeString, 'config.refreshRequestedTime', 'REFRESH_REQUESTED_TIME', true, false)
    ];
  }

  private translated(field: string, headerKey: string): ColumnConfig {
    return this.addColumn(DataType.String, field, headerKey, true, false, { translateValues: TranslateValue.NORMAL });
  }

  private percent(field: string, headerKey: string): ColumnConfig {
    return this.addColumn(DataType.Numeric, field, headerKey, true, false, { headerSuffix: '%', maxFractionDigits: 2 });
  }

  private count(field: string, headerKey: string): ColumnConfig {
    return this.addColumn(DataType.NumericShowZero, field, headerKey, true, false, { maxFractionDigits: 0 });
  }

  /** A copy whose shares are percentages, so the response keeps its fractions. */
  private displayView(p: SectorPanel): SectorPanel {
    const profile = p.profile;
    return {
      ...p,
      profile: profile && {
        ...profile,
        grossWeight: fractionToPercent(profile.grossWeight),
        equityWeight: fractionToPercent(profile.equityWeight),
        identifiedWeight: fractionToPercent(profile.identifiedWeight),
        nonEquityWeight: fractionToPercent(profile.nonEquityWeight),
        unresolvedGrossWeight: fractionToPercent(profile.unresolvedGrossWeight),
        unidentifiedGrossWeight: fractionToPercent(profile.unidentifiedGrossWeight)
      }
    };
  }

  private section(titleKey: string, view: SectorPanel, fields: ColumnConfig[]): PanelSection {
    const entries: PanelEntry[] = [];
    for (const field of fields) {
      const raw: unknown = ValueFormatHelper.getValueByPath(view, field.field);
      const value = field.translateValues
        ? raw == null || raw === ''
          ? null
          : this.translateService.instant(String(raw))
        : this.getValueByPath(view, field);
      if (value != null && value !== '') {
        entries.push({ label: field.headerTranslated ?? field.headerKey ?? field.field, value: String(value) });
      }
    }
    return { titleKey, entries };
  }

  private load(): void {
    this.apply(this.sectorService.getPanel(this.data.idSecuritycurrency), false);
  }

  /**
   * Runs a request answering with the panel; the buttons stay disabled until it returns.
   *
   * @param request - The read or the action
   * @param change - Whether a successful answer means a saved change the opener has to show
   */
  private apply(request: Observable<SectorPanel>, change = true): void {
    this.busy.set(true);
    request.pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (panel) => {
        this.data.changed ||= change;
        this.panel.set(panel);
        this.busy.set(false);
      },
      error: () => this.busy.set(false)
    });
  }

  private refreshNow(): void {
    this.apply(this.sectorService.refreshNow(this.data.idSecuritycurrency));
  }

  private confirmManual(): void {
    this.apply(this.sectorService.confirmManualProfile(this.data.idSecuritycurrency));
  }

  private removeManual(): void {
    const id = this.data.idSecuritycurrency;
    AppHelper.confirmationDialog(this.translateService, this.confirmationService, 'SECTOR_REMOVE_MANUAL_CONFIRM', () =>
      this.apply(this.sectorService.removeManualProfile(id))
    );
  }

  private editIssuer(): void {
    const config = this.panel()?.config;
    this.openDecision(
      'SECTOR_SET_ISSUER',
      { mode: 'issuer', values: { issuerSource: config?.issuerSource ?? null, issuerRef: config?.issuerRef ?? null } },
      (r) =>
        this.sectorService.setIssuerReference(this.data.idSecuritycurrency, r.issuerSource ?? null, r.issuerRef ?? null)
    );
  }

  private editReplication(): void {
    const config = this.panel()?.config;
    this.openDecision(
      'SECTOR_SET_REPLICATION',
      {
        mode: 'replication',
        values: { replication: config?.replication ?? 'UNKNOWN', aggregateSource: config?.aggregateSource ?? null }
      },
      (r) =>
        this.sectorService.setReplication(
          this.data.idSecuritycurrency,
          r.replication ?? 'UNKNOWN',
          r.replication === 'SYNTHETIC' ? (r.aggregateSource ?? null) : null
        )
    );
  }

  private editProxy(): void {
    const id = this.data.idSecuritycurrency;
    this.sectorService
      .getProxyCandidates(id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((candidates) =>
        this.openDecision(
          'SECTOR_SET_PROXY',
          {
            mode: 'proxy',
            values: { idProxySecuritycurrency: this.panel()?.config?.idProxySecuritycurrency ?? null },
            proxyOptions: candidates.map(
              (c) =>
                new ValueKeyHtmlSelectOptions(
                  c.idSecuritycurrency,
                  `${c.name}${c.isin ? ' / ' + c.isin : ''} (${c.currency})`
                )
            )
          },
          (r) => this.sectorService.setProxy(id, r.idProxySecuritycurrency ?? null)
        )
      );
  }

  private editEquitySector(): void {
    const issue = this.panel()?.issue;
    this.openDecision(
      'SECTOR_SET_SECTOR',
      { mode: 'sector', values: { economicSector: issue?.sector ?? null, manualReason: issue?.manualReason ?? null } },
      (r) =>
        this.sectorService.saveEquitySector(
          this.data.idSecuritycurrency,
          r.economicSector ?? null,
          r.manualReason ?? ''
        )
    );
  }

  private editBondIssuer(panel: SectorPanel): void {
    const id = panel.idSecuritycurrency;
    const issuer = panel.bondIssuer;
    this.busy.set(true);
    this.sectorService
      .getBondIssuers(id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (bondIssuerOptions) => {
          this.busy.set(false);
          this.openDecision(
            'SECTOR_SET_BOND_ISSUER',
            {
              mode: 'bondIssuer',
              bondIssuerOptions,
              privateBond: panel.privateSecurity,
              values: {
                idBondIssuer: issuer?.idBondIssuer ?? null,
                newBondIssuer: issuer?.idBondIssuer == null ? (issuer?.name ?? null) : null
              }
            },
            (r) => this.sectorService.setBondIssuer(id, r.idBondIssuer ?? null, r.newBondIssuer ?? null)
          );
        },
        error: () => this.busy.set(false)
      });
  }

  private editBondSector(): void {
    const p = this.panel();
    if (!p) {
      return;
    }
    const manual = p.profile?.source === 'MANUAL';
    const currentSector = manual ? (p.weights[0]?.sector ?? null) : null;
    this.openDecision(
      'SECTOR_SET_SECTOR',
      {
        mode: 'bondSector',
        allowSovereign: p.assetclassType === 'FIXED_INCOME',
        values: {
          economicSector: currentSector,
          manualReason: manual ? (p.profile?.manualReason ?? null) : null
        }
      },
      (r) =>
        this.sectorService.saveDistribution(
          this.data.idSecuritycurrency,
          { weights: r.economicSector ? { [r.economicSector]: 1.0 } : {} },
          r.manualReason ?? ''
        )
    );
  }

  private editDistribution(): void {
    const p = this.panel();
    if (!p) {
      return;
    }
    const manual = p.profile?.source === 'MANUAL';
    const data: SectorDistributionData = {
      weights: manual ? p.weights : [],
      reason: manual ? (p.profile?.manualReason ?? null) : null,
      assetclassType: p.assetclassType
    };
    const ref = this.dialogService.open(SectorDistributionDialogComponent, {
      header: this.translateService.instant('SECTOR_SET_DISTRIBUTION'),
      data,
      width: p.assetclassType === 'MULTI_ASSET' ? '700px' : '600px',
      modal: true,
      closable: true,
      closeOnEscape: true
    });
    ref?.onClose.pipe(takeUntilDestroyed(this.destroyRef)).subscribe((result?: SectorDistributionResult) => {
      if (result) {
        this.apply(
          this.sectorService.saveDistribution(
            this.data.idSecuritycurrency,
            result.entries ? { entries: result.entries } : { weights: result.weights },
            result.reason
          )
        );
      }
    });
  }

  private editCommodityDistribution(): void {
    const p = this.panel();
    if (!p) {
      return;
    }
    const manual = p.profile?.source === 'MANUAL';
    const data: SectorCommodityDistributionData = {
      weights: manual ? p.commodityWeights : [],
      reason: manual ? (p.profile?.manualReason ?? null) : null
    };
    const ref = this.dialogService.open(SectorCommodityDistributionDialogComponent, {
      header: this.translateService.instant('COMMODITY_DISTRIBUTION_EDIT'),
      data,
      width: '700px',
      modal: true,
      closable: true,
      closeOnEscape: true
    });
    ref?.onClose.pipe(takeUntilDestroyed(this.destroyRef)).subscribe((result?: SectorCommodityDistributionResult) => {
      if (result) {
        this.apply(
          this.sectorService.saveCommodityDistribution(this.data.idSecuritycurrency, result.entries, result.reason)
        );
      }
    });
  }

  private openDecision(
    titleKey: string,
    data: SectorDecisionData,
    request: (result: Partial<SectorDecisionModel>) => Observable<SectorPanel>
  ): void {
    const ref = this.dialogService.open(SectorDecisionDialogComponent, {
      header: this.translateService.instant(titleKey),
      data,
      width: '550px',
      modal: true,
      closable: true,
      closeOnEscape: true
    });
    ref?.onClose
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((result?: Partial<SectorDecisionModel>) => result && this.apply(request(result)));
  }
}
