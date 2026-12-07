import { HttpHeaders } from '@angular/common/http';
import { inject, Service, signal } from '@angular/core';
import { SwPush } from '@angular/service-worker';
import { EMPTY, from, Observable, of } from 'rxjs';
import { catchError, filter, map, switchMap, take, tap, timeout } from 'rxjs/operators';
import { BaseSettings } from '../../../app/lib/base.settings';
import { BaseAuthService } from '../../../app/lib/login/service/base.auth.service';
import { ConfirmState, endpointHash, WebPushConfig, WebPushDevice, WebPushOutcome } from './mobile.push';

/** Header by which a browser names its own subscription, see `WebPushResource`. */
const ENDPOINT_HASH_HEADER = 'X-Push-Endpoint-Hash';

/** How long the confirmation after a sign-in waits for the service worker to report its subscription. */
const SUBSCRIPTION_WAIT_MS = 10_000;

/**
 * REST calls of the push notifications (`/api/webpush`) and the confirmation of the local subscription after a
 * sign-in. The server alone decides availability, ownership and limits; this service only transports.
 */
@Service()
export class MobilePushService extends BaseAuthService<WebPushDevice> {
  private readonly swPush = inject(SwPush);
  private static readonly PATH = `${BaseSettings.API_ENDPOINT}webpush/`;

  /** Set when the confirmation found that this browser no longer receives notifications for the signed-in user. */
  readonly inactiveOnThisDevice = signal(false);

  /** Whether the Angular service worker is enabled at all; false in the development server. */
  get swEnabled(): boolean {
    return this.swPush.isEnabled;
  }

  getConfig(): Observable<WebPushConfig> {
    return this.httpClient
      .get<WebPushConfig>(`${MobilePushService.PATH}config`, { headers: this.prepareHeaders() })
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** All devices of the user; with the hash of this browser's endpoint the server marks `thisDevice`. */
  getDevices(hash: string | null): Observable<WebPushDevice[]> {
    return this.httpClient
      .get<WebPushDevice[]>(`${MobilePushService.PATH}subscription`, { headers: this.hashHeaders(hash) })
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Explicit activation of this browser with the subscription the service worker just created. */
  activate(subscription: PushSubscriptionJSON, deviceName: string): Observable<WebPushDevice> {
    const body = {
      endpoint: subscription.endpoint,
      keys: { p256dh: subscription.keys?.['p256dh'], auth: subscription.keys?.['auth'] },
      deviceName
    };
    return this.httpClient
      .post<WebPushDevice>(`${MobilePushService.PATH}subscription`, body, { headers: this.prepareHeaders() })
      .pipe(catchError(this.handleError.bind(this)));
  }

  update(id: number, deviceName: string, fullContent: boolean): Observable<WebPushDevice> {
    return this.httpClient
      .put<WebPushDevice>(
        `${MobilePushService.PATH}subscription/${id}`,
        { deviceName, fullContent },
        { headers: this.prepareHeaders() }
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  delete(id: number): Observable<void> {
    return this.httpClient
      .delete<void>(`${MobilePushService.PATH}subscription/${id}`, { headers: this.prepareHeaders() })
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Removes the row of this browser on the server; without a toast, the page reports the result itself. */
  deleteThis(hash: string): Observable<void> {
    return this.httpClient.delete<void>(`${MobilePushService.PATH}subscription/this`, {
      headers: this.hashHeaders(hash)
    });
  }

  test(id: number): Observable<WebPushOutcome> {
    return this.httpClient
      .post<{ outcome: WebPushOutcome }>(`${MobilePushService.PATH}subscription/${id}/test`, null, {
        headers: this.prepareHeaders()
      })
      .pipe(
        map((response) => response.outcome),
        catchError(this.handleError.bind(this))
      );
  }

  /** The current subscription of the service worker, or null; never waits longer than the confirmation does. */
  currentSubscription(): Observable<PushSubscription | null> {
    return this.swPush.isEnabled
      ? this.swPush.subscription.pipe(
          take(1),
          timeout(SUBSCRIPTION_WAIT_MS),
          catchError(() => of(null))
        )
      : of(null);
  }

  /**
   * Must be called synchronously from the click handler: iOS grants the permission prompt only inside a user gesture.
   */
  requestSubscription(serverPublicKey: string): Promise<PushSubscription> {
    return this.swPush.requestSubscription({ serverPublicKey });
  }

  unsubscribe(): Promise<void> {
    return this.swPush.isEnabled ? this.swPush.unsubscribe().catch(() => undefined) : Promise.resolve();
  }

  /**
   * Confirms after a sign-in that the local subscription belongs to the signed-in user. It never creates or takes over
   * a registration: when the server does not know the subscription for this user, the local one is removed and the
   * dashboard shows a banner. Every failure is ignored, the sign-in must not depend on it.
   */
  confirmAfterSignIn(): void {
    this.inactiveOnThisDevice.set(false);
    if (!this.swPush.isEnabled) {
      return;
    }
    this.currentSubscription()
      .pipe(
        filter((subscription): subscription is PushSubscription => subscription != null),
        switchMap((subscription) => from(endpointHash(subscription.endpoint))),
        switchMap((hash) =>
          this.httpClient.post<{ state: ConfirmState }>(
            `${MobilePushService.PATH}subscription/confirm`,
            { endpointHash: hash },
            { headers: this.prepareHeaders() }
          )
        ),
        filter((response) => response.state !== 'OWN'),
        tap(() => this.inactiveOnThisDevice.set(true)),
        switchMap(() => from(this.unsubscribe())),
        catchError(() => EMPTY)
      )
      .subscribe();
  }

  private hashHeaders(hash: string | null): HttpHeaders {
    const headers = this.prepareHeaders();
    return hash ? headers.set(ENDPOINT_HASH_HEADER, hash) : headers;
  }
}
