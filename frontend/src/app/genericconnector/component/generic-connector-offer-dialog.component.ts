import { Component, DestroyRef, inject, input, output, signal } from '@angular/core';
import { rxResource, takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { TranslateModule } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { CheckboxModule } from '@openng/optimus-ui/checkbox';
import { DialogModule } from '@openng/optimus-ui/dialog';

import { InfoLevelType } from '../../lib/message/info.leve.type';
import { MessageToastService } from '../../lib/message/message.toast.service';
import { ConnectorOfferPreview } from '../model/generic-connector-gtnet.model';
import { GenericConnectorDefService } from '../service/generic.connector.def.service';
import { GenericConnectorDefinitionComponent } from './generic-connector-definition.component';

/**
 * Shows an administrator everything the GTNet peers receive of a connector, and offers it. Values that could be a
 * secret have to be confirmed first. When the connector cannot be offered, the dialog only gives the reason.
 */
@Component({
  selector: 'generic-connector-offer-dialog',
  template: `
    <p-dialog
      [header]="'OFFER_OVER_GTNET' | translate"
      [visible]="true"
      [style]="{ width: '900px' }"
      (onHide)="closeDialog.emit(false)"
      [modal]="true">
      @if (preview.hasValue()) {
        @let shown = preview.value();
        @if (shown.connector; as connector) {
          <p>{{ 'CONNECTOR_OFFER_INTRO' | translate }}</p>
          <p>
            {{
              (shown.pricesMayBeSent ? 'CONNECTOR_OFFER_PRICES_SENT' : 'CONNECTOR_OFFER_PRICES_NOT_SENT') | translate
            }}
          </p>
          @if (shown.endpointsNotUsed.length) {
            <p>{{ 'CONNECTOR_OFFER_UNUSED' | translate: { endpoints: shown.endpointsNotUsed.join(', ') } }}</p>
          }
          @if (shown.conspicuousPlaces.length) {
            <div class="alert alert-warning conspicuous-places">
              <p>{{ 'CONNECTOR_OFFER_CONSPICUOUS' | translate }}</p>
              <ul>
                @for (place of shown.conspicuousPlaces; track $index) {
                  <li>
                    {{ place.path }}: <strong>{{ place.value }}</strong>
                  </li>
                }
              </ul>
              <p-checkbox
                [ngModel]="valuesConfirmed()"
                (ngModelChange)="valuesConfirmed.set($event)"
                [binary]="true"
                inputId="valuesConfirmed" />
              <label for="valuesConfirmed" class="ms-2">{{ 'CONNECTOR_OFFER_CONFIRM_VALUES' | translate }}</label>
            </div>
          }
          <generic-connector-definition [connector]="connector" [examples]="shown.examples" />
          <div class="d-flex justify-content-end mt-3">
            <p-button
              [label]="'CONNECTOR_OFFER_ACTION' | translate"
              [disabled]="saving() || (shown.conspicuousPlaces.length > 0 && !valuesConfirmed())"
              (onClick)="offer(shown)" />
          </div>
        } @else {
          <p>{{ 'CONNECTOR_OFFER_IMPOSSIBLE' | translate }}</p>
          <p>{{ shown.reason }}</p>
        }
      }
    </p-dialog>
  `,
  imports: [
    TranslateModule,
    DialogModule,
    ButtonModule,
    CheckboxModule,
    FormsModule,
    GenericConnectorDefinitionComponent
  ]
})
export class GenericConnectorOfferDialogComponent {
  readonly idGenericConnector = input.required<number>();
  /** Emits true when the connector was offered. */
  readonly closeDialog = output<boolean>();

  private readonly genericConnectorDefService = inject(GenericConnectorDefService);
  private readonly messageToastService = inject(MessageToastService);
  private readonly destroyRef = inject(DestroyRef);

  readonly valuesConfirmed = signal(false);
  readonly saving = signal(false);
  readonly preview = rxResource({
    params: () => this.idGenericConnector(),
    stream: ({ params }) => this.genericConnectorDefService.getGTNetOfferPreview(params)
  });

  offer(preview: ConnectorOfferPreview): void {
    this.saving.set(true);
    this.genericConnectorDefService
      .changeGTNetOffer(this.idGenericConnector(), true, preview.fingerprint)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: () => {
          this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'CONNECTOR_OFFER_SAVED');
          this.closeDialog.emit(true);
        },
        // The reason is already shown; it is usually a change since the preview, so the preview is read again
        error: () => {
          this.saving.set(false);
          this.valuesConfirmed.set(false);
          this.preview.reload();
        }
      });
  }
}
