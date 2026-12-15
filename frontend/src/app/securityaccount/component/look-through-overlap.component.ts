import { Component, DestroyRef, OnDestroy, effect, inject, input, signal, untracked, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { Subscription, finalize } from 'rxjs';
import type { LookThroughOverlap } from '../../entities/view/look.through';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { FormConfig } from '../../lib/dynamic-form/models/form.config';
import type { FieldFormGroup } from '../../lib/dynamic-form/models/form.group.definition';
import { SignalDynamicFormComponent } from '../../lib/dynamic-form/signal/signal-dynamic-form.component';
import { AppHelper } from '../../lib/helper/app.helper';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import type { IGlobalMenuAttach, PanelClickEvent } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../lib/mainmenubar/service/active.panel.service';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import { AppHelpIds } from '../../shared/help/help.ids';
import { SecurityaccountService } from '../service/securityaccount.service';
import { LookThroughOverlapMatrixComponent } from './look-through-overlap-matrix.component';
import { LookThroughOverlapPairTableComponent } from './look-through-overlap-pair-table.component';
import { SectorPanelLauncherService } from '../../sector/service/sector.panel.launcher.service';

/** The parameters of the overlap. */
interface LookThroughOverlapFormModel {
  untilDate: Date | null;
}

/**
 * Overlap of the held funds with single holdings: how much of one fund's weight is in companies the other fund holds
 * too. The matrix shows the company overlap of every pair, the list below it the bound, the overlap of the single
 * share classes and the largest common companies. Funds without single holdings cannot be compared; they are named
 * once above the matrix rather than shown as pairs without overlap.
 */
@Component({
  selector: 'look-through-overlap',
  template: `
    <div
      class="data-container"
      (click)="onComponentClick($event)"
      [class.active-border]="isActivated()"
      [class.passiv-border]="!isActivated()">
      <signal-dynamic-form
        [config]="config"
        [formConfig]="formConfig"
        [values]="startValues"
        #form="signalDynamicForm"
        (submitBt)="submit()" />
      @if (overlap(); as data) {
        @if (data.withoutHoldings.length > 0) {
          <div class="alert alert-info">
            {{ 'LOOK_THROUGH_OVERLAP_WITHOUT_HOLDINGS' | translate: { count: data.withoutHoldings.length } }}
            {{ withoutHoldingsNames(data) }}
          </div>
        }
        @if (data.funds.length < 2) {
          <div class="alert alert-info">{{ 'LOOK_THROUGH_OVERLAP_NO_PAIR' | translate }}</div>
        } @else {
          <look-through-overlap-matrix [overlap]="data" />
          <look-through-overlap-pair-table [overlap]="data" />
        }
      }
    </div>
  `,
  imports: [
    TranslateModule,
    SignalDynamicFormComponent,
    LookThroughOverlapMatrixComponent,
    LookThroughOverlapPairTableComponent
  ]
})
export class LookThroughOverlapComponent implements IGlobalMenuAttach, OnDestroy {
  /** Portfolio of the route; null for the tenant. */
  readonly id = input<number | null>(null);

  private readonly gps = inject(GlobalparameterService);
  private readonly translateService = inject(TranslateService);
  private readonly securityaccountService = inject(SecurityaccountService);
  private readonly activePanelService = inject(ActivePanelService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly sectorPanelLauncher = inject(SectorPanelLauncherService);
  private readonly form = viewChild<SignalDynamicFormComponent<LookThroughOverlapFormModel>>('form');

  readonly formConfig: FormConfig = AppHelper.getDefaultFormConfig(this.gps, 2, null, true);
  readonly config: FieldFormGroup[] = [
    DynamicFieldHelper.createFieldPcalendarHeqF(DataType.DateString, 'untilDate', true, { usedLayoutColumns: 6 }),
    DynamicFieldHelper.createSubmitButton('APPLY')
  ];
  readonly startValues: LookThroughOverlapFormModel = { untilDate: new Date() };

  readonly overlap = signal<LookThroughOverlap | null>(null);

  private parameters: LookThroughOverlapFormModel = { ...this.startValues };
  private readRequest?: Subscription;

  constructor() {
    TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config, false);
    effect(() => {
      this.id();
      untracked(() => this.readData());
    });
    // A proxy or another decision saved in the sector panel of a listed security changes this view.
    this.sectorPanelLauncher.changed$.pipe(takeUntilDestroyed()).subscribe(() => this.readData());
    this.onComponentClick(null);
  }

  isActivated(): boolean {
    return this.activePanelService.isActivated(this);
  }

  onComponentClick(event: PanelClickEvent | null): void {
    if (!event?.consumedGT) {
      this.activePanelService.activatePanel(this);
    }
  }

  /** Names of the funds without single holdings, in the order of the server. */
  withoutHoldingsNames(overlap: LookThroughOverlap): string {
    return overlap.withoutHoldings.map((fund) => fund.name).join(', ');
  }

  hideContextMenu(): void {}

  callMeDeactivate(): void {}

  getHelpContextId(): string {
    return AppHelpIds.HELP_PORTFOLIOS_LOOK_THROUGH;
  }

  ngOnDestroy(): void {
    this.activePanelService.destroyPanel(this);
  }

  /** Reads the overlap with the parameters of the form. */
  submit(): void {
    const form = this.form();
    const untilDate = form?.value('untilDate') as Date | null | undefined;
    if (!form || !untilDate) {
      form?.enableSubmit();
      return;
    }
    this.parameters = { untilDate };
    this.readData();
  }

  /** A newer read replaces a pending one, so a slow answer for another portfolio cannot overwrite it. */
  private readData(): void {
    const parameters = this.parameters;
    if (!parameters.untilDate) {
      return;
    }
    this.readRequest?.unsubscribe();
    this.readRequest = this.securityaccountService
      .getLookThroughOverlap(this.id(), parameters.untilDate)
      .pipe(
        takeUntilDestroyed(this.destroyRef),
        finalize(() => this.form()?.enableSubmit())
      )
      .subscribe((overlap) => this.overlap.set(overlap));
  }
}
