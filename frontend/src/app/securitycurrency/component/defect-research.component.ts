import { Component, computed, inject, input, output, signal } from '@angular/core';
import { takeUntilDestroyed, toObservable } from '@angular/core/rxjs-interop';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { Button } from '@openng/optimus-ui/button';
import { catchError, EMPTY, switchMap } from 'rxjs';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppHelper } from '../../lib/helper/app.helper';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import { ResearchPagesComponent } from '../../securityaction/component/research-pages.component';
import { ResearchSourceComponent } from '../../securityaction/component/research-source.component';
import { hostOf } from '../../securityaction/model/security-action-hint';
import {
  DefectResearchChoice,
  DefectResearchDetail,
  DefectResearchEvent,
  DefectResearchRun,
  DefectResearchTakeOverValues
} from '../model/defect-research';
import { InstrumentDefectService } from '../service/instrument-defect.service';

/**
 * What a research with a language model has found on the cause of an instrument's defects: each proved event with its
 * sources and, where the server allows it, the button that opens the matching dialog. The user compares the quotations,
 * because GT can neither judge the publisher nor recognize a negation. The explanation of the model stands apart from the
 * proved events and offers nothing to take over. Everything from a source is shown as plain text.
 */
@Component({
  selector: 'defect-research',
  imports: [TranslatePipe, Button, ResearchSourceComponent, ResearchPagesComponent],
  template: `
    @if (view(); as result) {
      <h5>{{ 'DEFECT_RESEARCH_RESULT' | translate: result.run }}</h5>
      <p>{{ 'DEFECT_RESEARCH_TEXT_' + result.run.outcome | translate }}</p>
      @if (result.listing; as listing) {
        <h6>{{ 'DEFECT_RESEARCH_OTHER_LISTING_TEXT' | translate: listing }}</h6>
        @if (listing.split; as split) {
          <p>{{ 'DEFECT_RESEARCH_OTHER_LISTING_SPLIT' | translate: split }}</p>
        }
        @if (listing.url; as url) {
          <p>
            <a class="text-break" [href]="url" target="_blank" rel="noopener noreferrer">{{ url }}</a>
          </p>
        }
        <p class="gt-loss">{{ 'DEFECT_RESEARCH_OTHER_LISTING_HINT' | translate }}</p>
      }
      @for (item of result.events; track $index) {
        <h6>
          {{ 'DEFECT_RESEARCH_EVENT_' + item.event.event | translate }}: {{ item.date }} ({{
            'DEFECT_RESEARCH_DATE_' + item.event.dateKind | translate
          }})
        </h6>
        @if (item.event.line; as line) {
          <p>
            {{
              'DEFECT_RESEARCH_LINE'
                | translate: { line, stockexchange: result.stockexchange, currency: result.currency }
            }}
          </p>
        }
        @if (item.event.place; as place) {
          <p>{{ 'DEFECT_RESEARCH_PLACE' | translate: { place } }}</p>
        }
        @if (item.uncertain) {
          <p class="gt-loss">{{ 'DEFECT_RESEARCH_NOT_BY_ID' | translate }}</p>
        }
        @if (item.newIsin; as isin) {
          <p class="gt-loss">{{ 'DEFECT_RESEARCH_NEW_NUMBER' | translate: { isin } }}</p>
        }
        @for (source of item.sources; track source.url) {
          <research-source [source]="source" />
        }
        @if (item.takeOver.kind; as kind) {
          @if (item.takeOver.afterEvent) {
            <p>{{ 'DEFECT_RESEARCH_AFTER_EVENT' | translate: { date: item.end } }}</p>
          }
          <p>
            <p-button
              [label]="'DEFECT_RESEARCH_TAKE_' + kind | translate: { date: item.end }"
              size="small"
              (onClick)="takeOver.emit(item)" />
          </p>
        }
      }
      @if (result.run.explanation; as text) {
        <h6>{{ 'DEFECT_RESEARCH_EXPLANATION' | translate }}</h6>
        <p>{{ text }}</p>
        <p class="gt-loss">{{ 'DEFECT_RESEARCH_EXPLANATION_HINT' | translate }}</p>
      }
      @if (result.run.droppedEvents || result.run.droppedSteps) {
        <p>
          {{
            'DEFECT_RESEARCH_DROPPED' | translate: { events: result.run.droppedEvents, steps: result.run.droppedSteps }
          }}
        </p>
      }
      @if (result.run.openPoints; as text) {
        <p>{{ 'SECURITY_ACTION_RESEARCH_OPEN_POINTS' | translate: { text } }}</p>
      }
      <research-pages [pages]="result.run.urls" />
      @if (result.later; as later) {
        <p>{{ 'DEFECT_RESEARCH_LATER_UNCLEAR' | translate: later }}</p>
        @if (later.explanation; as text) {
          <h6>{{ 'DEFECT_RESEARCH_EXPLANATION' | translate }}</h6>
          <p>{{ text }}</p>
          <p class="gt-loss">{{ 'DEFECT_RESEARCH_EXPLANATION_HINT' | translate }}</p>
        }
        @if (later.openPoints; as text) {
          <p>{{ 'SECURITY_ACTION_RESEARCH_OPEN_POINTS' | translate: { text } }}</p>
        }
        <research-pages [pages]="later.urls" />
      }
      <p>
        <p-button
          [label]="'DEFECT_RESEARCH_DISCARD' | translate"
          [outlined]="true"
          [disabled]="pending()"
          size="small"
          (onClick)="discard.emit()" />
      </p>
    }
  `
})
export class DefectResearchComponent {
  private readonly gps = inject(GlobalparameterService);
  private readonly translateService = inject(TranslateService);
  private readonly instrumentDefectService = inject(InstrumentDefectService);

  readonly idSecuritycurrency = input.required<number>();
  /** Changes when the result has to be read again: after a finished research and after a save. */
  readonly revision = input.required<string>();
  /** A research waits or runs, so the result cannot be discarded. */
  readonly pending = input(false);
  /** Emits the event whose dialog the user wants to open. */
  readonly takeOver = output<DefectResearchChoice>();
  /** Emits when the user wants to remove the result. */
  readonly discard = output<void>();

  private readonly timeField = ShowRecordConfigBase.createColumnConfig(DataType.DateTimeString, 'value', null);
  private readonly dateField = ShowRecordConfigBase.createColumnConfig(DataType.DateString, 'value', null);
  /** The result as it was read last; it stays visible while a newer one is loaded. */
  private readonly detail = signal<DefectResearchDetail | null>(null);
  private readonly request = computed(() => ({ id: this.idSecuritycurrency(), revision: this.revision() }));

  readonly view = computed(() => {
    const detail = this.detail();
    const run = detail?.finding ?? detail?.unclear;
    if (!detail || !run) {
      return null;
    }
    return {
      stockexchange: detail.stockexchange,
      currency: detail.currency,
      run: { ...run, date: this.format(run.finishedAt, this.timeField) },
      // What the data provider said last
      listing: this.toListing(detail.unclear ?? run),
      events: run.events.map((event, i) => this.toItem(event, detail.takeOvers[i] ?? { afterEvent: false })),
      later:
        detail.finding && detail.unclear
          ? { ...detail.unclear, date: this.format(detail.unclear.finishedAt, this.timeField) }
          : null
    };
  });

  constructor() {
    toObservable(this.request)
      .pipe(
        switchMap(({ id }) => this.instrumentDefectService.getResearch(id).pipe(catchError(() => EMPTY))),
        takeUntilDestroyed()
      )
      .subscribe((detail) => this.detail.set(detail));
  }

  private toListing({ otherListing, reverseSplit }: DefectResearchRun) {
    return otherListing
      ? {
          provider: otherListing.provider,
          url: otherListing.url,
          listing: [otherListing.isin, otherListing.symbol, otherListing.name].filter(Boolean).join(', '),
          split: reverseSplit ? { ...reverseSplit, date: this.format(reverseSplit.date, this.dateField) } : null
        }
      : null;
  }

  private toItem(event: DefectResearchEvent, takeOver: DefectResearchTakeOverValues) {
    return {
      event,
      takeOver,
      date: this.format(event.date, this.dateField),
      end: takeOver.activeToDate ? this.format(takeOver.activeToDate, this.dateField) : '',
      uncertain: event.evidence.every(({ identifiedBy }) => identifiedBy === 'TICKER' || identifiedBy === 'NAME'),
      newIsin: event.evidence.find(({ newIsin }) => newIsin)?.newIsin,
      sources: event.evidence.map((evidence) => ({
        url: evidence.url,
        host: hostOf(evidence.url),
        title: evidence.title,
        date: this.format(evidence.retrievedAt, this.timeField),
        quotations: [
          { label: 'SECURITY_ACTION_EVIDENCE_IDENTIFIERS', ...evidence.identifiers },
          { label: 'SECURITY_ACTION_EVIDENCE_DATE', ...evidence.date },
          { label: 'DEFECT_RESEARCH_TERMS', ...evidence.terms }
        ]
      }))
    };
  }

  private format(value: string, field: typeof this.timeField): string {
    return AppHelper.getValueByPathWithField(this.gps, this.translateService, { value }, field, 'value');
  }
}
