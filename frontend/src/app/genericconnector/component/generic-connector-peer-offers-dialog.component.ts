import { Component, computed, DestroyRef, inject, input, output, signal, viewChild } from '@angular/core';
import { rxResource, takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { ConfirmationService } from '@openng/optimus-ui/api';
import { ButtonModule } from '@openng/optimus-ui/button';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { ProgressBarModule } from '@openng/optimus-ui/progressbar';
import { finalize, Subscription, tap } from 'rxjs';

import {
  ConnectorCheckResult,
  ConnectorExample,
  ConnectorOfferRow,
  ConnectorPeerOffers,
  ConnectorTakeOverTexts
} from '../model/generic-connector-gtnet.model';
import { GenericConnectorDefService } from '../service/generic.connector.def.service';
import { GenericConnectorCheckTableComponent } from './generic-connector-check-table.component';
import { GenericConnectorDefinitionComponent } from './generic-connector-definition.component';
import { GenericConnectorDifferenceTableComponent } from './generic-connector-difference-table.component';
import { GenericConnectorPeerOfferTableComponent } from './generic-connector-peer-offer-table.component';
import { GenericConnectorTakeOverFormComponent } from './generic-connector-take-over-form.component';
import { AppHelper } from '../../lib/helper/app.helper';

/** Reasons of a peer that failed for which there is a text of its own. */
const KNOWN_PROBLEMS = [
  'NO_GRANT',
  'NOT_ACCEPTING',
  'UNREACHABLE',
  'DAILY_LIMIT_EXCEEDED',
  'SESSION_EXPIRED',
  'INCOMPLETE'
];

/**
 * Shows an administrator the connectors the GTNet peers offer, compared with the own ones. The selected one can be
 * tried, taken over or used to update the own connector. The definition is sent back as it was shown, so that a peer
 * changing its offer meanwhile has no effect. With a short id it is about this connector only.
 */
@Component({
  selector: 'generic-connector-peer-offers-dialog',
  template: `
    <p-dialog
      [header]="'CONNECTORS_FROM_GTNET' | translate"
      [visible]="true"
      [style]="{ width: '1100px' }"
      (onHide)="closeDialog.emit(changed)"
      [modal]="true">
      @if (peerOffers.isLoading()) {
        <p-progressBar mode="indeterminate" [style]="{ height: '6px' }" />
      }
      @if (savedMessage(); as message) {
        <p class="alert" [class.alert-success]="!message.warning" [class.alert-warning]="message.warning">
          {{ message.key | translate: { shortId: message.shortId } }}
        </p>
      }
      @if (!peerOffers.isLoading() && peerOffers.hasValue()) {
        @let answer = peerOffers.value();
        @if (answer.offers.length) {
          <generic-connector-peer-offer-table
            [offers]="answer.offers"
            [selectedOffer]="selected()"
            (offerSelected)="select($event)" />
        } @else if (answer.peersAsked === 0) {
          <p>{{ 'CONNECTOR_NO_PEER' | translate }}</p>
        } @else if (!answer.problems.length) {
          <p>
            {{ (shortId() ? 'CONNECTOR_NO_OFFER_OF_ID' : 'CONNECTOR_NO_OFFER') | translate: { shortId: shortId() } }}
          </p>
        }
        @for (problem of answer.problems; track problem.domain) {
          <p class="mb-1">{{ problem.domain }}: {{ problemKey(problem.code) | translate }}</p>
        }
      }

      @if (selected(); as offer) {
        <h5 class="mt-3">{{ offer.shortId }}</h5>
        @if (offer.reason) {
          <p>{{ offer.reason }}</p>
        }
        @if (offer.state === 'IDENTICAL' && offer.activated === false) {
          <p>{{ 'CONNECTOR_IDENTICAL_INACTIVE' | translate }}</p>
        }
        @if (offer.differences.length) {
          <generic-connector-difference-table [differences]="offer.differences" />
        } @else if (offer.connector) {
          <generic-connector-definition [connector]="offer.connector" />
        }
        @if (offer.impact; as impact) {
          <p class="mt-2">{{ 'CONNECTOR_DIFF_NOTE' | translate }}</p>
          <p>
            {{
              'CONNECTOR_IMPACT_USAGE'
                | translate
                  : {
                      instruments: impact.instruments,
                      history: impact.exhaustedHistory,
                      intra: impact.exhaustedIntra
                    }
            }}
          </p>
          @if (impact.endpointsNotOffered.length) {
            <p>
              {{ 'CONNECTOR_IMPACT_NOT_OFFERED' | translate: { endpoints: impact.endpointsNotOffered.join(', ') } }}
            </p>
          }
          @if (impact.extensionsNotMatching != null) {
            <p>{{ 'CONNECTOR_IMPACT_PATTERN' | translate: { count: impact.extensionsNotMatching } }}</p>
          }
          @if (impact.patternTooSlow) {
            <p>{{ 'CONNECTOR_IMPACT_PATTERN_SLOW' | translate }}</p>
          }
          @if (impact.needsNewApiKey) {
            <p>
              {{ (impact.apiKeyStored ? 'CONNECTOR_IMPACT_KEY_STORED' : 'CONNECTOR_IMPACT_KEY_MISSING') | translate }}
            </p>
          }
        }

        @if (offer.state === 'NEW' || offer.state === 'DIFFERENT') {
          <p class="mt-2">
            @for (peer of offer.peers; track peer.domain) {
              {{
                (peer.pricesMayBeSent ? 'CONNECTOR_PEER_SHARES_PRICES' : 'CONNECTOR_PEER_SHARES_NO_PRICES')
                  | translate: { domain: peer.domain }
              }}
            }
            @if (offer.state === 'NEW') {
              {{ 'CONNECTOR_PRICES_NOT_RELEASED' | translate }}
            }
          </p>
          @if (offer.connector?.needsApiKey) {
            <p>{{ 'CONNECTOR_CHECK_NEEDS_KEY' | translate }}</p>
          } @else if (examplePeer(); as peer) {
            <p>
              {{
                'CONNECTOR_CHECK_EXAMPLE' | translate: { domain: peer.domain, instruments: exampleNames(peer.examples) }
              }}
            </p>
            <p-button
              [label]="'CONNECTOR_CHECK_OFFER' | translate"
              [loading]="checking()"
              [disabled]="saving()"
              (onClick)="check(offer, peer.examples)" />
          } @else {
            <p>{{ 'CONNECTOR_CHECK_NO_EXAMPLE' | translate }}</p>
          }
          @if (checkResult(); as result) {
            <div class="mt-2">
              <generic-connector-check-table [result]="result" />
            </div>
          }
          @if (offer.state === 'NEW') {
            <div class="mt-3">
              <generic-connector-take-over-form
                [offer]="offer"
                [saving]="saving()"
                (takeOver)="takeOver(offer, $event)" />
            </div>
          } @else {
            <div class="d-flex justify-content-end mt-3">
              <p-button
                [label]="'CONNECTOR_UPDATE_FROM_PEER' | translate"
                [disabled]="saving() || checking()"
                (onClick)="update(offer)" />
            </div>
          }
        }
      }
    </p-dialog>
  `,
  imports: [
    TranslateModule,
    DialogModule,
    ButtonModule,
    ProgressBarModule,
    GenericConnectorPeerOfferTableComponent,
    GenericConnectorDefinitionComponent,
    GenericConnectorDifferenceTableComponent,
    GenericConnectorCheckTableComponent,
    GenericConnectorTakeOverFormComponent
  ]
})
export class GenericConnectorPeerOffersDialogComponent {
  /** Short id of the only connector to ask for; without it the peers are asked for all. */
  readonly shortId = input<string>();
  /** Emits whether a connector was saved. */
  readonly closeDialog = output<boolean>();

  private readonly genericConnectorDefService = inject(GenericConnectorDefService);
  private readonly translateService = inject(TranslateService);
  private readonly confirmationService = inject(ConfirmationService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly takeOverForm = viewChild(GenericConnectorTakeOverFormComponent);

  readonly peerOffers = rxResource({
    params: () => ({ shortId: this.shortId() }),
    stream: ({ params }) =>
      this.genericConnectorDefService
        .getConnectorsOfPeers(params.shortId)
        .pipe(tap((answer) => this.selectOnlyOffer(answer)))
  });
  readonly selected = signal<ConnectorOfferRow | null>(null);
  readonly checkResult = signal<ConnectorCheckResult | null>(null);
  readonly checking = signal(false);
  readonly saving = signal(false);
  readonly savedMessage = signal<{ key: string; shortId: string; warning: boolean } | null>(null);
  /** The peer whose examples are used, the first one that names any. */
  readonly examplePeer = computed(() => this.selected()?.peers.find((peer) => peer.examples.length > 0) ?? null);

  changed = false;
  private checkSubscription?: Subscription;

  select(offer: ConnectorOfferRow | null): void {
    this.checkSubscription?.unsubscribe();
    this.checkResult.set(null);
    this.savedMessage.set(null);
    this.selected.set(offer);
  }

  /** The single offer of the wanted connector needs no click. After saving, the message about it stays instead. */
  private selectOnlyOffer(answer: ConnectorPeerOffers): void {
    if (this.shortId() && answer.offers.length === 1 && !this.changed) {
      this.select(answer.offers[0]);
    }
  }

  problemKey(code: string): string {
    return 'CONNECTOR_PEER_' + (KNOWN_PROBLEMS.includes(code) ? code : 'OTHER');
  }

  exampleNames(examples: ConnectorExample[]): string {
    return examples
      .map((example) =>
        example.isin ? `${example.isin} ${example.currency}` : `${example.fromCurrency}/${example.toCurrency}`
      )
      .join(', ');
  }

  check(offer: ConnectorOfferRow, examples: ConnectorExample[]): void {
    if (!offer.connector) return;
    this.checking.set(true);
    this.checkResult.set(null);
    this.checkSubscription = this.genericConnectorDefService
      .checkConnectorOfPeer(offer.connector, examples, offer.idGenericConnector)
      .pipe(
        takeUntilDestroyed(this.destroyRef),
        finalize(() => this.checking.set(false))
      )
      .subscribe((result) => this.checkResult.set(result));
  }

  takeOver(offer: ConnectorOfferRow, texts: ConnectorTakeOverTexts): void {
    const connector = offer.connector;
    if (!connector) return;
    this.confirmWhenNotUsable(() => {
      this.saving.set(true);
      this.genericConnectorDefService
        .takeOverConnectorOfPeer(connector, texts)
        .pipe(
          takeUntilDestroyed(this.destroyRef),
          finalize(() => this.saving.set(false))
        )
        .subscribe(() =>
          this.saved(offer, connector.needsApiKey ? 'CONNECTOR_TAKEN_OVER_KEY' : 'CONNECTOR_TAKEN_OVER', false)
        );
    });
  }

  update(offer: ConnectorOfferRow): void {
    const { connector, idGenericConnector } = offer;
    if (!connector || idGenericConnector == null) return;
    this.confirmWhenNotUsable(() => {
      this.saving.set(true);
      this.genericConnectorDefService
        .updateWithConnectorOfPeer(idGenericConnector, connector, offer.ownFingerprint)
        .pipe(
          takeUntilDestroyed(this.destroyRef),
          finalize(() => this.saving.set(false))
        )
        .subscribe((result) =>
          this.saved(offer, result.loaded ? 'CONNECTOR_UPDATED' : 'CONNECTOR_UPDATED_NOT_LOADED', !result.loaded)
        );
    });
  }

  /** The check is no condition for saving, but its negative result must not be overlooked. */
  private confirmWhenNotUsable(save: () => void): void {
    if (this.checkResult()?.verdict !== 'NOT_USABLE') {
      save();
      return;
    }
    AppHelper.confirmationDialog(
      this.translateService,
      this.confirmationService,
      'CONNECTOR_CHECK_NOT_USABLE_CONFIRM',
      save
    );
    this.takeOverForm()?.enableSubmit();
  }

  private saved(offer: ConnectorOfferRow, key: string, warning: boolean): void {
    this.changed = true;
    this.select(null);
    this.savedMessage.set({ key, shortId: offer.shortId, warning });
    this.peerOffers.reload();
  }
}
