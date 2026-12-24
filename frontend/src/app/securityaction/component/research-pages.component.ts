import { Component, input } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';

/** The pages a research with a language model has read, folded until the user opens them. */
@Component({
  selector: 'research-pages',
  imports: [TranslatePipe],
  template: `
    @if (pages().length) {
      <details>
        <summary>{{ 'SECURITY_ACTION_RESEARCH_READ' | translate }} ({{ pages().length }})</summary>
        <ul>
          @for (page of pages(); track page) {
            <li>
              <a class="text-break" [href]="page" target="_blank" rel="noopener noreferrer">{{ page }}</a>
            </li>
          }
        </ul>
      </details>
    }
  `
})
export class ResearchPagesComponent {
  readonly pages = input.required<string[]>();
}
