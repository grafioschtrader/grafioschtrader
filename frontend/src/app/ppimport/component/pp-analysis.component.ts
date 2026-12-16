import { Component, computed, inject, OnInit } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { DIALOG_HANDLER } from '../../lib/maintree/handler/dialog-handler.interface';
import { PpImportService } from '../service/pp-import.service';
import { PpAnalysisTableComponent } from './pp-analysis-table.component';

/** Read-only analysis. A deep link has no in-memory file, so it opens the upload again. */
@Component({
  imports: [ButtonModule, TranslateModule, PpAnalysisTableComponent],
  styles: [
    `
      :host {
        display: block;
        height: 100%;
        overflow: auto;
        padding: 1rem;
      }
      section {
        overflow-x: auto;
        margin-bottom: 1.5rem;
      }
      header {
        display: flex;
        align-items: center;
        justify-content: space-between;
        gap: 1rem;
        flex-wrap: wrap;
      }
      h2,
      h3 {
        margin: 0.5rem 0;
      }
    `
  ],
  template: ` <header>
      <h2>{{ 'PP_ANALYSIS' | translate }}</h2>
      <p-button [label]="'PP_ANALYZE' | translate" (click)="upload()" />
    </header>
    <p>{{ 'PP_READ_ONLY' | translate }}</p>
    @if (result(); as data) {
      <p>
        <strong>{{ data.format }} · v{{ data.version }} · {{ data.baseCurrency }}</strong> &nbsp;
        {{ 'PP_COUNT' | translate }} {{ total() }} · {{ 'ERROR' | translate }} {{ errors() }} ·
        {{ 'WARNING' | translate }} {{ data.findings.length - errors() }}
      </p>
      @if (data.missingPairs?.length) {
        <p>{{ 'PP_PAIRS' | translate }} — {{ data.missingPairs.join(', ') }}</p>
      }
      @if (data.counts?.length) {
        <section><pp-analysis-table section="counts" [result]="data" /></section>
      }
      @if (data.portfolios?.length) {
        <section>
          <h3>{{ 'PORTFOLIOS' | translate }} ({{ data.portfolios.length }})</h3>
          <pp-analysis-table section="accounts" [result]="data" />
        </section>
      }
      @if (data.securities?.length) {
        <section>
          <h3>{{ 'SECURITIES' | translate }} ({{ data.securities.length }})</h3>
          <pp-analysis-table section="securities" [result]="data" />
        </section>
      }
      @if (data.findings?.length) {
        <section>
          <h3>{{ 'PP_FINDINGS' | translate }}</h3>
          <pp-analysis-table section="findings" [result]="data" />
        </section>
      }
    }`
})
export class PpAnalysisComponent implements OnInit {
  private readonly dialogs = inject(DIALOG_HANDLER);
  private readonly service = inject(PpImportService);
  readonly result = computed(() => this.service.analysis());
  readonly total = computed(() => this.result()?.counts?.reduce((n, c) => n + c.count, 0) ?? 0);
  readonly errors = computed(() => this.result()?.findings?.filter((f) => f.error).length ?? 0);

  ngOnInit(): void {
    if (!this.result()) this.upload();
  }

  upload(): void {
    this.dialogs
      .openEditDialog(
        () => import('./pp-import-upload-dialog.component').then((m) => m.PpImportUploadDialogComponent),
        null,
        null,
        'IMPORT_PORTFOLIO_PERFORMANCE'
      )
      .subscribe();
  }
}
