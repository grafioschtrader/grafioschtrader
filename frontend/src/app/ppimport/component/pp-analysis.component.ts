import { Component, computed, inject, OnInit, DestroyRef, effect, viewChild, signal, untracked } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import { ContextMenuModule, ContextMenu } from '@openng/optimus-ui/contextmenu';
import { MenuItem } from '@openng/optimus-ui/api';
import { toSignal, takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { IGlobalMenuAttach, PanelClickEvent } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../lib/mainmenubar/service/active.panel.service';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { BaseSettings } from '../../lib/base.settings';
import { AppHelpIds } from '../../shared/help/help.ids';
import { DIALOG_HANDLER } from '../../lib/maintree/handler/dialog-handler.interface';
import { PpImportService } from '../service/pp-import.service';
import { PpAnalysisTableComponent } from './pp-analysis-table.component';
import { PpMappingComponent } from './pp-mapping.component';

/** Main panel for upload, analysis and mapping. It shares the current workflow commands with nested GT tables. */
@Component({
  host: {
    '(click)': 'onComponentClick($event)',
    '[class.active-border]': 'isActivated()',
    '[class.passiv-border]': '!isActivated()'
  },
  imports: [ContextMenuModule, TranslateModule, PpAnalysisTableComponent, PpMappingComponent],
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
  template: ` <div #panel>
      <header>
        <h2>{{ 'PP_ANALYSIS' | translate }}</h2>
      </header>
      <p>{{ 'PP_INITIAL' | translate }}</p>
      @if (result(); as data) {
        @if (summary(); as stats) {
          <p>
            @for (field of fields; track field.field) {
              <span class="me-3"
                ><strong>{{ field.headerTranslated }}</strong> {{ getValueByPath(stats, field) }}</span
              >
            }
          </p>
        }
        @if (data.zone) {
          <p>{{ 'ZONE' | translate }} {{ data.zone }}</p>
        }
        @if (data.missingPairs?.length) {
          <p>{{ 'PP_PAIRS' | translate }} — {{ data.missingPairs.join(', ') }}</p>
        }
        @if (data.counts?.length) {
          <section><pp-analysis-table section="counts" [result]="data" /></section>
        }
        @if (data.portfolios?.length) {
          <section>
            <h3>{{ 'PORTFOLIOS' | translate }}</h3>
            <pp-analysis-table section="accounts" [result]="data" />
          </section>
        }
        @if (data.securities?.length) {
          <section>
            <h3>{{ 'SECURITIES' | translate }}</h3>
            <pp-analysis-table section="securities" [result]="data" />
          </section>
        }
        @if (data.findings?.length) {
          <section>
            <h3>{{ 'PP_FINDINGS' | translate }}</h3>
            <pp-analysis-table section="findings" [result]="data" />
          </section>
        }
        <pp-mapping [source]="data" [commands]="menu()" />
      }
    </div>
    <p-contextMenu #popup [target]="panel" [model]="menu()" appendTo="body" />`
})
export class PpAnalysisComponent extends ShowRecordConfigBase implements OnInit, IGlobalMenuAttach {
  private readonly dialogs = inject(DIALOG_HANDLER);
  private readonly service = inject(PpImportService);
  private readonly panels = inject(ActivePanelService);
  private readonly destroy = inject(DestroyRef);
  private readonly editor = viewChild(PpMappingComponent);
  private readonly context = viewChild.required<ContextMenu>('popup');
  private readonly language = toSignal(this.translateService.onLangChange);
  /** Original analysis retained while the user reviews alternative mappings. */
  readonly result = computed(() => this.service.analysis());
  /** Localized commands shared between the main menu, the panel and its editors. */
  readonly menu = signal<MenuItem[]>([]);
  /** Counters derived from the unmodified analysis. GT formats every displayed value. */
  readonly summary = computed(() => {
    const data = this.result();
    if (!data) return null;
    const errors = data.findings.filter((f) => f.error).length;
    return {
      fileFormat: data.format,
      fileVersion: data.version,
      baseCurrency: data.baseCurrency,
      bookingCount: data.counts.reduce((n, c) => n + c.count, 0),
      error: errors,
      warning: data.findings.length - errors
    };
  });

  /** Refresh the translated menu only when a command changes availability or language. */
  constructor() {
    super();
    this.destroy.onDestroy(() => this.panels.destroyPanel(this));
    this.fields = [
      ShowRecordConfigBase.createColumnConfig(DataType.String, 'fileFormat', 'FILE_FORMAT'),
      ShowRecordConfigBase.createColumnConfig(DataType.NumericInteger, 'fileVersion', 'FILE_VERSION'),
      ShowRecordConfigBase.createColumnConfig(DataType.String, 'baseCurrency', 'BASE_CURRENCY'),
      ...['bookingCount', 'error', 'warning'].map((field) =>
        ShowRecordConfigBase.createColumnConfigFeqH(DataType.NumericShowZero, field, true, false, {
          minFractionDigits: 0,
          maxFractionDigits: 0
        })
      )
    ];
    effect((cleanup) => {
      this.language();
      const editor = this.editor();
      const busy = editor?.busy() ?? false;
      const commands: MenuItem[] = [
        { label: 'PP_ANALYZE' + BaseSettings.DIALOG_MENU_SUFFIX, disabled: busy, command: () => this.upload() }
      ];
      if (editor && !editor.committed()) {
        commands.push({ label: 'PP_DRY_RUN', disabled: busy || !editor.canRun(), command: () => editor.run(true) });
        if (editor.report()?.verification)
          commands.push({ label: 'PP_IMPORT_NOW', disabled: busy, command: () => editor.run(false) });
      }
      untracked(() => {
        this.translateHeadersAndColumns();
        const sub = TranslateHelper.translateMenuItems$(commands, this.translateService).subscribe((items) => {
          this.menu.set(items);
          if (this.isActivated() || !this.panels.activatedPanel) this.resetMenu();
        });
        cleanup(() => sub.unsubscribe());
      });
    });
  }
  /** A direct link without an upload starts the same dialog as the portfolio tree. */
  ngOnInit(): void {
    this.resetMenu();
    if (!this.result()) this.upload();
  }
  /** Start a fresh analysis without discarding the earlier result if the dialog is cancelled. */
  upload(): void {
    if (this.editor()?.busy()) return;
    this.dialogs
      .openEditDialog(
        () => import('./pp-import-upload-dialog.component').then((m) => m.PpImportUploadDialogComponent),
        null,
        null,
        'IMPORT_PORTFOLIO_PERFORMANCE'
      )
      .pipe(takeUntilDestroyed(this.destroy))
      .subscribe();
  }
  /** Register the current workflow commands and help context with the GT menubar. */
  private resetMenu(): void {
    this.panels.activatePanel(this, { showMenu: null, editMenu: this.menu() });
  }
  /**
   * Activate the parent only when the click did not already select a child panel.
   * @param event Native click propagated by the nested tables.
   */
  onComponentClick(event: PanelClickEvent): void {
    if (!event.consumedGT) this.resetMenu();
  }
  /** @returns Help for the complete PP workflow. */
  getHelpContextId(): string {
    return AppHelpIds.HELP_PP_IMPORT;
  }
  /** @returns Whether this view owns the GT main menu. */
  isActivated(): boolean {
    return this.panels.isActivated(this);
  }
  /** Close this panel's popup on a switch to another view. */
  hideContextMenu(): void {
    this.context().hide();
  }
  /** The active border follows the panel service signal. */
  callMeDeactivate(): void {}
}
