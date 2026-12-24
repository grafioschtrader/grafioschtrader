import { Component, input } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';

/** A public source with its quotations, the texts already formatted. */
export interface ResearchSource {
  url: string;
  host: string;
  title: string;
  /** Page of a PDF document all quotations come from. */
  page?: number;
  /** When GT read the source. */
  date: string;
  quotations: { label: string; text: string; page?: number }[];
}

/**
 * A public source that a research with a language model rests on: the host, by which the user recognizes the publisher,
 * the link and the quotations. Everything from a source is shown as plain text.
 */
@Component({
  selector: 'research-source',
  imports: [TranslatePipe],
  template: `
    <p>
      <strong>{{ source().host }}</strong>:
      <a class="text-break" [href]="source().url" target="_blank" rel="noopener noreferrer">{{ source().title }}</a>
      @if (source().page; as page) {
        · {{ 'SECURITY_ACTION_EVIDENCE_PAGE' | translate: { page } }}
      }
      · {{ 'SECURITY_ACTION_EVIDENCE_READ' | translate: { date: source().date } }}
    </p>
    <dl>
      @for (quotation of source().quotations; track quotation.label) {
        <dt>{{ quotation.label | translate }}</dt>
        <dd class="text-break">
          “{{ quotation.text }}”
          @if (quotation.page; as page) {
            ({{ 'SECURITY_ACTION_EVIDENCE_PAGE' | translate: { page } }})
          }
        </dd>
      }
    </dl>
  `
})
export class ResearchSourceComponent {
  readonly source = input.required<ResearchSource>();
}
