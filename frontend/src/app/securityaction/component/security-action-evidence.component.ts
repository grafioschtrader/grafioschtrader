import { Component, computed, inject, input, output } from '@angular/core';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { Button } from '@openng/optimus-ui/button';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import { AppHelper } from '../../lib/helper/app.helper';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import {
  hostOf,
  isSplitEvent,
  SecurityActionEvidence,
  SecurityActionHintDetail,
  SecurityActionStep,
  statedRatios
} from '../model/security-action-hint';

/** The terms of the step in the form with their sources. */
export type EvidencedTerms = Pick<
  SecurityActionStep,
  'fromFactor' | 'toFactor' | 'allotments' | 'fractionPrice' | 'evidence'
> & { event?: string };

/**
 * What a research with a language model has found: its outcome, the pages read, and for the step of the form the public
 * sources with their quotations. The user compares them with the form, because GT can neither judge the publisher nor the
 * direction of a ratio. Everything from a source is shown as plain text.
 */
@Component({
  selector: 'security-action-evidence',
  imports: [TranslatePipe, Button],
  template: `
    @for (group of groups(); track $index) {
      <h5>{{ 'SECURITY_ACTION_EVIDENCE' | translate }}{{ group.isin ? ': ' + group.isin : '' }}</h5>
      @for (ratio of group.ratios; track $index) {
        <p>
          <strong
            >{{ ratio.isin ? ratio.isin + ': ' : '' }}{{ 'SECURITY_ACTION_EVIDENCE_RATIO' | translate: ratio }}</strong
          >
        </p>
      }
      @for (source of group.sources; track source.url) {
        <p>
          <strong>{{ source.host }}</strong>:
          <a class="text-break" [href]="source.url" target="_blank" rel="noopener noreferrer">{{ source.title }}</a>
          @if (source.page; as page) {
            · {{ 'SECURITY_ACTION_EVIDENCE_PAGE' | translate: { page } }}
          }
          · {{ 'SECURITY_ACTION_EVIDENCE_READ' | translate: { date: source.date } }}
        </p>
        <dl>
          @for (quotation of source.quotations; track quotation.label) {
            <dt>{{ quotation.label | translate }}</dt>
            <dd class="text-break">“{{ quotation.text }}”</dd>
          }
        </dl>
      }
      @if (group.fractionsInCash) {
        <p class="gt-loss">{{ 'SECURITY_ACTION_EVIDENCE_FRACTIONS' | translate }}</p>
      }
    }
    @if (research(); as run) {
      <h5>{{ 'SECURITY_ACTION_RESEARCH_RESULT' | translate: run }}</h5>
      <p>{{ 'SECURITY_ACTION_RESEARCH_' + run.outcome | translate }}</p>
      @if (run.droppedSteps) {
        <p>{{ 'SECURITY_ACTION_RESEARCH_DROPPED' | translate: { count: run.droppedSteps } }}</p>
      }
      @if (run.openPoints; as text) {
        <p>{{ 'SECURITY_ACTION_RESEARCH_OPEN_POINTS' | translate: { text } }}</p>
      }
      @if (run.pages.length) {
        <details>
          <summary>{{ 'SECURITY_ACTION_RESEARCH_READ' | translate }} ({{ run.pages.length }})</summary>
          <ul>
            @for (page of run.pages; track page) {
              <li>
                <a class="text-break" [href]="page" target="_blank" rel="noopener noreferrer">{{ page }}</a>
              </li>
            }
          </ul>
        </details>
      }
    }
    @if (research() || groups().length) {
      <p-button
        [label]="'SECURITY_ACTION_RESEARCH_DISCARD' | translate"
        [outlined]="true"
        size="small"
        (onClick)="discard.emit()" />
    }
  `
})
export class SecurityActionEvidenceComponent {
  private readonly gps = inject(GlobalparameterService);
  private readonly translateService = inject(TranslateService);

  readonly detail = input.required<SecurityActionHintDetail>();
  /** The proposal the form was filled with, null when it is completed by hand. */
  readonly draft = input<EvidencedTerms | null>(null);
  /** Emits when the user wants to remove the result of the research. */
  readonly discard = output<void>();

  private readonly timeField = ShowRecordConfigBase.createColumnConfig(DataType.DateTimeString, 'time', null);

  /** The sources of the step in the form, or of every step when the form has no proposal. */
  readonly groups = computed(() => {
    const draft = this.draft();
    const steps = draft
      ? [{ ...draft, isinOld: null }]
      : this.detail()
          .steps.filter((view) => !view.recorded)
          .map((view) => view.step);
    return steps
      .filter((step) => step.evidence?.length)
      .map((step) => ({
        isin: step.isinOld,
        ratios: statedRatios(step),
        sources: (step.evidence ?? []).map((evidence) => this.toSource(evidence)),
        // The entry of a split has no price of a fraction the user could leave empty
        fractionsInCash:
          !isSplitEvent(step.event ?? '') &&
          step.fractionPrice == null &&
          !!step.evidence?.some((evidence) => evidence.fractionsInCash)
      }));
  });

  readonly research = computed(() => {
    const research = this.detail().research;
    return research ? { ...research, date: this.format(research.finishedAt), pages: research.urls } : null;
  });

  private toSource(evidence: SecurityActionEvidence) {
    return {
      url: evidence.url,
      host: hostOf(evidence.url),
      title: evidence.title,
      page: evidence.page,
      date: this.format(evidence.retrievedAt),
      quotations: [
        { label: 'SECURITY_ACTION_EVIDENCE_IDENTIFIERS', text: evidence.identifiers },
        { label: 'SECURITY_ACTION_EVIDENCE_DATE', text: evidence.date },
        { label: 'SECURITY_ACTION_EVIDENCE_TERMS', text: evidence.terms }
      ].filter((quotation) => quotation.text)
    };
  }

  private format(time: string): string {
    return AppHelper.getValueByPathWithField(this.gps, this.translateService, { time }, this.timeField, 'time');
  }
}
