import { Component, computed, inject, input, signal } from '@angular/core';
import { IonItem, IonLabel, IonList, IonListHeader, IonNote, IonSegment, IonSegmentButton } from '@ionic/angular';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { DashboardResult } from '../../../app/lib/dashboard/dashboard.types';
import {
  HoldingMovers,
  HoldingMoversBranch,
  HoldingMoversRanking,
  HoldingMoversRow,
  rowKey,
  showDirection
} from '../../../app/dashboard/model/holding.movers';
import { MobileFormatService } from '../service/mobile.format.service';

/**
 * Winners or losers of the held positions, one section per period. The two orderings of the desktop card are offered
 * as a segment, because a phone has room for one list at a time. Each row shows the move of the session and, beneath
 * it, the open gain or loss since entry, each coloured by its own sign.
 */
@Component({
  selector: 'mobile-holding-movers-widget',
  imports: [IonSegment, IonSegmentButton, IonList, IonListHeader, IonItem, IonLabel, IonNote, TranslatePipe],
  template: `
    @if (movers(); as movers) {
      <ion-segment [value]="ranking()" (ionChange)="onRanking($event.detail.value)">
        <ion-segment-button value="byPercentage">
          <ion-label>{{ 'DASHBOARD_MOVERS_BY_PERCENTAGE' | translate }}</ion-label>
        </ion-segment-button>
        <ion-segment-button value="byAmount">
          <ion-label>{{ 'DASHBOARD_MOVERS_BY_AMOUNT' | translate }}</ion-label>
        </ion-segment-button>
      </ion-segment>
      @for (branch of movers.branches; track branch.branch) {
        <ion-list lines="inset">
          <ion-list-header>
            <ion-label>{{ branchLabel(branch) }}</ion-label>
          </ion-list-header>
          @for (row of branch[ranking()]; track rowKey(row)) {
            <ion-item>
              <ion-label class="ion-text-wrap">
                <h3>{{ row.name }}{{ row.substitute ? ' *' : '' }}</h3>
                @if (positionText(row); as position) {
                  <p>{{ position }}</p>
                }
                @if (row.substitute) {
                  <p>{{ substituteText(row) }}</p>
                }
                <p>{{ 'DASHBOARD_MOVERS_OPEN_POSITION' | translate }}</p>
              </ion-label>
              <ion-note slot="end" class="figure">
                <span [class.gain]="row.changePercentage > 0" [class.loss]="row.changePercentage < 0">
                  {{ format.percentage(row.changePercentage) }}
                </span>
                <br />
                <span [class.gain]="row.amountMC > 0" [class.loss]="row.amountMC < 0">
                  {{ format.amount(row.amountMC, movers.currency) }}
                </span>
                <br />
                <span
                  [class.gain]="(row.openGainLossPercentage ?? 0) > 0"
                  [class.loss]="(row.openGainLossPercentage ?? 0) < 0">
                  {{ openFigure(format.percentage(row.openGainLossPercentage)) }}
                </span>
                <br />
                <span [class.gain]="(row.openGainLossMC ?? 0) > 0" [class.loss]="(row.openGainLossMC ?? 0) < 0">
                  {{ openFigure(format.amount(row.openGainLossMC, movers.currency)) }}
                </span>
              </ion-note>
            </ion-item>
          } @empty {
            <ion-item>
              <ion-label class="ion-text-wrap">
                {{ branch.reasonKey ?? 'DASHBOARD_NO_ITEMS' | translate: { count: branch.omittedCount } }}
              </ion-label>
            </ion-item>
          }
        </ion-list>
      }
      @for (note of notes(); track note.key) {
        <p class="widget-note">{{ note.key | translate: note.params }}</p>
      }
    }
  `
})
export class HoldingMoversWidgetComponent {
  readonly result = input.required<DashboardResult>();
  protected readonly format = inject(MobileFormatService);
  private readonly translateService = inject(TranslateService);

  protected readonly movers = computed(() => this.result().payload?.custom as HoldingMovers | undefined);
  protected readonly ranking = signal<HoldingMoversRanking>('byPercentage');

  /**
   * What the card could not rank. The counts are the largest over the branches rather than their sum: the same
   * instrument is normally missing in every period.
   */
  protected readonly notes = computed(() => {
    const branches = this.movers()?.branches ?? [];
    const omitted = Math.max(0, ...branches.map((branch) => branch.omittedCount));
    const notes: { key: string; params: { count: number } }[] = [];
    if (omitted > 0) {
      notes.push({ key: 'DASHBOARD_MOVERS_NOTE_OMITTED', params: { count: omitted } });
    }
    return notes;
  });

  protected onRanking(value: unknown): void {
    if (value === 'byPercentage' || value === 'byAmount') {
      this.ranking.set(value);
    }
  }

  /** The period and, except for the intraday branch, the session it measures. */
  protected branchLabel(branch: HoldingMoversBranch): string {
    const period = this.translateService.instant(`DASHBOARD_MOVERS_${branch.branch}`);
    return branch.branch === 'INTRADAY' || !branch.date ? period : `${period} ${this.format.date(branch.date)}`;
  }

  protected readonly rowKey = rowKey;

  /** Direction where it matters and the portfolio when the card separates portfolios, or null when neither applies. */
  protected positionText(row: HoldingMoversRow): string | null {
    const parts: string[] = [];
    if (showDirection(row)) {
      parts.push(this.translateService.instant('DASHBOARD_MOVERS_' + row.direction));
    }
    if (row.portfolioName) {
      parts.push(row.portfolioName);
    }
    return parts.length ? parts.join(' \u00b7 ') : null;
  }

  /** A dash for an open figure that could not be determined, so it is not read as zero. */
  protected openFigure(formatted: string): string {
    return formatted || '\u2013';
  }

  /** Explains the marker of a row valued over other dates than its branch names. */
  protected substituteText(row: HoldingMoversRow): string {
    return row.usedPreviousDate
      ? this.translateService.instant('DASHBOARD_MOVERS_SUBSTITUTE', { from: row.usedPreviousDate, to: row.usedDate })
      : this.translateService.instant('DASHBOARD_MOVERS_STALE', { at: row.usedDate });
  }
}
