import { Component, computed, DestroyRef, inject, input, linkedSignal, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateModule } from '@ngx-translate/core';
import { DialogService } from '@openng/optimus-ui/dynamicdialog';
import { MenuItem } from '@openng/optimus-ui/api';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { EMPTY, finalize, take, switchMap } from 'rxjs';
import { GlobalparameterGTService } from '../../gtservice/globalparameter.gt.service';
import { Portfolio } from '../../entities/portfolio';
import { Watchlist } from '../../entities/watchlist';
import { Security } from '../../entities/security';
import { DataChangedService } from '../../lib/maintree/service/data.changed.service';
import { ProcessedAction } from '../../lib/types/processed.action';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import { FieldValueChangeEvent } from '../../lib/datashowbase/editable-table.component';
import {
  SecuritycurrencySearchAndSetDialogComponent,
  SecuritycurrencySearchData
} from '../../securitycurrency/component/securitycurrency-search-and-set-dialog.component';
import { SupplementCriteria } from '../../securitycurrency/model/supplement.criteria';
import { SecurityEditComponent } from '../../shared/securitycurrency/security-edit.component';
import { PpImportService } from '../service/pp-import.service';
import {
  createDraft,
  mapping,
  replaceRow,
  PpMappingDraft,
  ListingAction,
  ListingRow,
  GroupRow,
  DepotRow,
  ConnectionRow
} from '../model/pp-mapping-draft';
import type { PpAnalysisResult, PpImportReport, PpInstrumentMatch, PpOption } from '../model/pp-analysis-result';
import { PpMappingTableComponent } from './pp-mapping-table.component';
import { PpAnalysisTableComponent } from './pp-analysis-table.component';

/** Owns the editable snapshot, refreshes dependent choices and submits the server's receipt for a matching import. */
@Component({
  selector: 'pp-mapping',
  providers: [DialogService],
  imports: [TranslateModule, PpMappingTableComponent, PpAnalysisTableComponent, SecurityEditComponent],
  styles: [
    `
      section {
        overflow-x: auto;
        margin-block: 1rem;
      }
      h3 {
        margin-block: 0.5rem;
      }
    `
  ],
  template: ` @if (draft(); as d) {
      @if (!committed()) {
        <section>
          <h3>{{ 'PP_GROUPS' | translate }}</h3>
          <pp-mapping-table
            [section]="d.portfolios"
            [busy]="busy()"
            [commands]="commands()"
            (changed)="changePortfolios($event)" />
        </section>
        @if (d.depots.rows.length) {
          <section>
            <h3>{{ 'PP_DEPOTS' | translate }}</h3>
            <pp-mapping-table
              [section]="d.depots"
              [busy]="busy()"
              [commands]="commands()"
              (changed)="changeDepots($event)" />
          </section>
        }
        @if (d.connections.rows.length) {
          <section>
            <h3>{{ 'PP_CONNECTION' | translate }}</h3>
            <pp-mapping-table
              [section]="d.connections"
              [busy]="busy()"
              [commands]="commands()"
              (changed)="changeConnections($event)" />
          </section>
        }
        @if (d.securities.rows.length) {
          <section>
            <h3>{{ 'PP_LISTING' | translate }}</h3>
            <p>{{ 'PP_SEARCH_HELP' | translate }}</p>
            <pp-mapping-table
              [section]="d.securities"
              [busy]="busy()"
              [commands]="commands()"
              [listings]="true"
              (contextmenu)="$event.stopPropagation()"
              (action)="choose($event)"
              (changed)="changeSecurities($event)" />
          </section>
          <details>
            <summary>{{ 'FACTOR' | translate }}</summary>
            <pp-analysis-table [result]="d.analysis" section="ratios" />
          </details>
        }

        <p>{{ 'PP_PAIRS_WARNING' | translate }}</p>
        @if (!canRun()) {
          <p>{{ 'PP_INCOMPLETE' | translate }}</p>
        }
      }
      @if (report(); as r) {
        <section aria-live="polite">
          <h3>{{ (r.success ? (r.dryRun ? 'PP_VERIFIED' : 'PP_IMPORTED') : 'PP_ROLLBACK') | translate }}</h3>
          @if (r.priceCount) {
            <p>{{ priceCount.headerTranslated }} {{ getValueByPath(r, priceCount) }}</p>
          }
          @if (r.findings?.length) {
            <pp-analysis-table [result]="d.analysis" [report]="r" section="findings" />
          }
          @if (r.accounts?.length) {
            <pp-analysis-table [result]="d.analysis" [report]="r" section="accounts" />
          }
          @if (r.rows?.length) {
            <pp-analysis-table [result]="d.analysis" [report]="r" section="report" />
          }
        </section>
      }
    }
    @if (creating(); as s) {
      <security-edit
        [securityCurrencypairCallParam]="null"
        [securityPrefill]="s"
        [visibleEditSecurityDialog]="true"
        (closeDialog)="created(s, $event)" />
    }`
})
export class PpMappingComponent extends ShowRecordConfigBase {
  /** Initial snapshot that resets choices on each upload. */
  readonly source = input.required<PpAnalysisResult>();
  /** Parent commands available even when a nested table owns the menu. */
  readonly commands = input.required<MenuItem[]>();
  private readonly service = inject(PpImportService);
  private readonly dialogs = inject(DialogService);
  private readonly changes = inject(DataChangedService);
  private readonly destroy = inject(DestroyRef);
  private readonly currencies = signal<PpOption[] | null>(null);
  /** A writable editor is reset only by a new upload or the initial currency response. */
  readonly draft = linkedSignal(() => {
    const codes = this.currencies();
    return codes ? createDraft(this.source(), codes) : null;
  });
  /** Report and receipt for the unchanged selection only. */
  readonly report = linkedSignal<PpAnalysisResult, PpImportReport | null>({
    source: this.source,
    computation: () => null
  });
  /** A committed snapshot cannot be imported again from the same page. */
  readonly committed = computed(() => !!this.report()?.success && !this.report()?.dryRun);
  /** Serialize requests and suppress edits while evidence is being updated. */
  readonly busy = signal(false);
  /** Instrument whose creation dialog is open. */
  readonly creating = linkedSignal<PpAnalysisResult, PpInstrumentMatch | null>({
    source: this.source,
    computation: () => null
  });
  /** Number of new prices in the checked or committed transaction. */
  readonly priceCount = ShowRecordConfigBase.createColumnConfig(DataType.NumericInteger, 'priceCount', 'PRICE_COUNT');
  /** UI-only completeness hint. The server validates all submitted choices and reports errors. */
  readonly canRun = computed(() => {
    const d = this.draft();
    return (
      !!d &&
      (d.analysis.counts.length > 0 || d.securities.rows.some((r) => r.excluded)) &&
      d.depots.rows.every((r) => !!r.tradingPlatformPlan) &&
      d.securities.rows.every(
        (r) =>
          r.excluded ||
          (r.watchOnly && !r.candidate) ||
          (!!r.candidate && (!r.needsSplit || !!r.splitBasis) && (!r.needsBond || !!r.bondUnits))
      ) &&
      d.portfolios.rows.every((g) => !!g.name.trim() && !!g.currency)
    );
  });

  /** Load the GT currency catalogue and translate the report statistic. */
  constructor() {
    super();
    this.fields = [this.priceCount];
    this.translateHeadersAndColumns();
    inject(GlobalparameterGTService)
      .getCurrencies()
      .pipe(takeUntilDestroyed())
      .subscribe((list) => this.currencies.set(list.map((c) => ({ key: String(c.key), value: c.value }))));
  }

  /**
   * Ask the server to reconcile dependent accounts after a merge. Renaming only changes visible option labels.
   * @param event Replacement group and edited column.
   */
  changePortfolios(event: FieldValueChangeEvent<GroupRow>): void {
    const d = this.draft();
    if (!d || this.busy()) return;
    const portfolios = replaceRow(d.portfolios, event.row);
    if (event.field.field === 'merge') {
      this.inspect({ ...d, portfolios });
      return;
    }
    const rows = portfolios.rows.map((g) => ({
      ...g,
      targets: g.targets.map((t) => (t.key === event.row.id ? { ...t, value: event.row.name } : t))
    }));
    this.publish({ ...d, portfolios: { ...portfolios, rows } });
  }

  /**
   * Apply a plan or settlement edit.
   * @param event Replacement depot row.
   */
  changeDepots(event: FieldValueChangeEvent<DepotRow>): void {
    const d = this.draft();
    if (d) this.publish({ ...d, depots: replaceRow(d.depots, event.row) });
  }

  /**
   * Apply an explicit cash assignment.
   * @param event Replacement connection row.
   */
  changeConnections(event: FieldValueChangeEvent<ConnectionRow>): void {
    const d = this.draft();
    if (d) this.publish({ ...d, connections: replaceRow(d.connections, event.row) });
  }

  /**
   * Refresh evidence for a new listing or record the user's split and bond choices.
   * @param event Replacement instrument and edited column.
   */
  changeSecurities(event: FieldValueChangeEvent<ListingRow>): void {
    const d = this.draft();
    if (!d || this.busy()) return;
    const row = event.row;
    if (event.field.field === 'candidate' && row.candidate) {
      this.selectListing(row.id, Number(row.candidate));
      return;
    }
    this.publish({ ...d, securities: replaceRow(d.securities, row) });
  }

  /** Invalidate the dry-run receipt on every edit. */
  private publish(next: PpMappingDraft): void {
    if (this.busy() || this.committed()) return;
    this.report.set(null);
    this.draft.set(next);
  }

  /**
   * Open the standard GT search or security creation dialog with source hints.
   * @param action Target instrument and requested dialog.
   */
  choose(action: ListingAction): void {
    if (this.busy() || this.committed()) return;
    const s = this.draft()?.analysis.securities.find((i) => i.uuid === action.id);
    if (!s) return;
    if (action.toggleExclude) {
      const draft = this.draft();
      const row = draft?.securities.rows.find((r) => r.id === action.id);
      if (draft && row?.excludable)
        this.inspect({ ...draft, securities: replaceRow(draft.securities, { ...row, excluded: !row.excluded }) });
      return;
    }
    if (action.create) {
      this.creating.set(s);
      return;
    }
    const data: SecuritycurrencySearchData = { supplementCriteria: new SupplementCriteria(true, true), initial: s };
    this.translateService
      .get('PP_SEARCH')
      .pipe(
        take(1),
        switchMap(
          (header) =>
            this.dialogs.open(SecuritycurrencySearchAndSetDialogComponent, {
              header,
              width: '720px',
              modal: true,
              focusOnShow: false,
              closable: true,
              closeOnEscape: true,
              data
            })?.onClose ?? EMPTY
        ),
        take(1),
        takeUntilDestroyed(this.destroy)
      )
      .subscribe((security: Security | undefined) => {
        if (security?.idSecuritycurrency) this.selectListing(s.uuid, security.idSecuritycurrency);
      });
  }

  /**
   * Reinspect only a newly saved listing, leaving a cancelled dialog without side effects.
   * @param s Original instrument.
   * @param event Result of the security editor.
   */
  created(s: PpInstrumentMatch, event: ProcessedActionData): void {
    this.creating.set(null);
    if (event?.action === ProcessedAction.CREATED && event.data?.idSecuritycurrency)
      this.selectListing(s.uuid, event.data.idSecuritycurrency);
  }

  /** Keep a selected listing provisional until the server confirms eligibility. */
  private selectListing(id: string, listing: number): void {
    const d = this.draft();
    const row = d?.securities.rows.find((r) => r.id === id);
    if (!d || !row) return;
    this.inspect({ ...d, securities: replaceRow(d.securities, { ...row, candidate: String(listing) }) }, id);
  }

  /** Keep the last accepted snapshot on failure, including after a rejected merge. */
  private inspect(next: PpMappingDraft, id?: string): void {
    if (this.busy() || this.committed()) return;
    const original = this.draft();
    this.report.set(null);
    this.busy.set(true);
    this.service
      .inspect(mapping(next))
      .pipe(
        takeUntilDestroyed(this.destroy),
        finalize(() => this.busy.set(false))
      )
      .subscribe({
        next: (data) => {
          if (original === this.draft()) this.draft.set(createDraft(data, this.currencies() ?? [], next, id));
        },
        error: () => {
          if (original === this.draft() && original) this.draft.set({ ...original });
        }
      });
  }

  /**
   * Check or commit an unchanged snapshot using the receipt from its successful check.
   * @param dry Whether to roll back all portfolio and booking changes.
   */
  run(dry: boolean): void {
    const d = this.draft();
    if (!d || this.busy() || this.committed() || !this.canRun()) return;
    const proof = dry ? null : this.report()?.verification;
    if (!dry && !proof) return;
    this.report.set(null);
    this.busy.set(true);
    this.service
      .execute(mapping(d), proof ?? null)
      .pipe(
        takeUntilDestroyed(this.destroy),
        finalize(() => this.busy.set(false))
      )
      .subscribe({
        next: (report) => {
          if (report.success && !dry) {
            this.changes.dataHasChanged(new ProcessedActionData(ProcessedAction.CREATED, new Portfolio()));
            if (report.watchlistIds.length)
              this.changes.dataHasChanged(new ProcessedActionData(ProcessedAction.CREATED, new Watchlist()));
          }
          if (d === this.draft()) this.report.set(report);
        },
        error: () => this.report.set(null)
      });
  }
}
