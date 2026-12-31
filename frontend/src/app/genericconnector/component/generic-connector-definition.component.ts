import { Component, computed, input } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';

import { ConnectorExample, ExchangedConnector } from '../model/generic-connector-gtnet.model';

/** Shows a connector definition and its example instruments as they are exchanged over GTNet, without any omission. */
@Component({
  selector: 'generic-connector-definition',
  template: `
    <h6>{{ 'CONNECTOR_DEFINITION_CONTENT' | translate }}</h6>
    <pre class="exchanged-content">{{ definitionText() }}</pre>
    @if (examples().length) {
      <h6>{{ 'CONNECTOR_EXAMPLES' | translate }}</h6>
      <pre class="exchanged-content">{{ examplesText() }}</pre>
    }
  `,
  styles: [
    `
      .exchanged-content {
        max-height: 300px;
        overflow-y: auto;
        white-space: pre-wrap;
        word-break: break-all;
        border: 1px solid var(--p-content-border-color);
        padding: 0.5rem;
      }
    `
  ],
  imports: [TranslateModule]
})
export class GenericConnectorDefinitionComponent {
  readonly connector = input.required<ExchangedConnector>();
  readonly examples = input<ConnectorExample[]>([]);

  readonly definitionText = computed(() => JSON.stringify(this.connector(), null, 2));
  readonly examplesText = computed(() => JSON.stringify(this.examples(), null, 2));
}
