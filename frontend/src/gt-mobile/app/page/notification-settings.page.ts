import { Component, computed, DestroyRef, inject, OnInit, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import {
  IonBackButton,
  IonButton,
  IonButtons,
  IonContent,
  IonHeader,
  IonIcon,
  IonInput,
  IonItem,
  IonLabel,
  IonList,
  IonListHeader,
  IonNote,
  IonSpinner,
  IonTitle,
  IonToggle,
  IonToolbar
} from '@ionic/angular';
import { TranslatePipe } from '@ngx-translate/core';
import { addIcons } from 'ionicons';
import { trashOutline } from 'ionicons/icons';
import { firstValueFrom } from 'rxjs';
import { DataType } from '../../../app/lib/dynamic-form/models/data.type';
import { InfoLevelType } from '../../../app/lib/message/info.leve.type';
import { MessageToastService } from '../../../app/lib/message/message.toast.service';
import { MobileFormatService } from '../service/mobile.format.service';
import {
  endpointHash,
  isIos,
  isStandalone,
  NavigatorInfo,
  proposeDeviceName,
  WebPushConfig,
  WebPushDevice
} from '../push/mobile.push';
import { MobilePushService } from '../push/mobile.push.service';

/** The first matching state of the page, in the order the conditions are checked. */
type PageState =
  | 'LOADING'
  | 'UNAVAILABLE'
  | 'IOS_INSTALL'
  | 'UNSUPPORTED'
  | 'WAITING'
  | 'DENIED'
  | 'COMPLETE_REGISTRATION'
  | 'ACTIVE'
  | 'INACTIVE';

interface InputValueEvent {
  detail: { value?: string | null };
}

interface ToggleEvent {
  detail: { checked: boolean };
}

/**
 * Notification settings of this device: enabling and disabling push notifications for the signed-in user, the device
 * name and the full-content switch, a test notification, and the list of all devices of the user so that a lost phone
 * can be removed from another one.
 */
@Component({
  selector: 'mobile-notification-settings-page',
  imports: [
    IonHeader,
    IonToolbar,
    IonTitle,
    IonButtons,
    IonBackButton,
    IonButton,
    IonIcon,
    IonContent,
    IonList,
    IonListHeader,
    IonItem,
    IonLabel,
    IonInput,
    IonToggle,
    IonNote,
    IonSpinner,
    TranslatePipe
  ],
  template: `
    @let state = pageState();
    <ion-header>
      <ion-toolbar color="primary">
        <ion-buttons slot="start">
          <ion-back-button defaultHref="/tabs/dashboard" />
        </ion-buttons>
        <ion-title>{{ 'MOBILE_NOTIFICATIONS' | translate }}</ion-title>
      </ion-toolbar>
    </ion-header>
    <ion-content>
      <div class="ion-padding">
        @switch (state) {
          @case ('LOADING') {
            <div class="widget-loading"><ion-spinner /></div>
          }
          @case ('UNAVAILABLE') {
            <p class="widget-note">{{ 'WEB_PUSH_' + config()?.reason | translate }}</p>
          }
          @case ('IOS_INSTALL') {
            <p class="widget-note">{{ 'MOBILE_PUSH_IOS_INSTALL' | translate }}</p>
          }
          @case ('UNSUPPORTED') {
            <p class="widget-note">{{ 'MOBILE_PUSH_UNSUPPORTED' | translate }}</p>
          }
          @case ('WAITING') {
            <p class="widget-note">{{ 'MOBILE_PUSH_WAITING' | translate }}</p>
          }
          @case ('DENIED') {
            <p class="widget-note">{{ (ios ? 'MOBILE_PUSH_DENIED_IOS' : 'MOBILE_PUSH_DENIED_ANDROID') | translate }}</p>
          }
          @case ('COMPLETE_REGISTRATION') {
            <p class="widget-note">{{ 'MOBILE_PUSH_REGISTRATION_FAILED' | translate }}</p>
            <ion-button expand="block" [disabled]="busy()" (click)="completeRegistration()">
              {{ 'MOBILE_PUSH_COMPLETE' | translate }}
            </ion-button>
          }
          @case ('ACTIVE') {
            @if (thisDevice(); as device) {
              <p class="widget-note">{{ 'MOBILE_PUSH_ACTIVE' | translate }}</p>
              <ion-list lines="full">
                <ion-item>
                  <ion-input
                    labelPlacement="stacked"
                    [label]="'DEVICE_NAME' | translate"
                    [maxlength]="50"
                    [value]="device.deviceName"
                    (ionChange)="rename(device, valueOf($event))" />
                </ion-item>
                <ion-item>
                  <ion-toggle
                    [checked]="device.fullContent"
                    [disabled]="busy()"
                    (ionChange)="changeFullContent(device, checkedOf($event))">
                    {{ 'MOBILE_PUSH_FULL_CONTENT' | translate }}
                  </ion-toggle>
                </ion-item>
                <ion-item>
                  <ion-label class="ion-text-wrap">
                    <p>{{ 'MOBILE_PUSH_EXAMPLE_SHORT' | translate }}</p>
                    <p>{{ 'MOBILE_PUSH_EXAMPLE_FULL' | translate }}</p>
                  </ion-label>
                </ion-item>
              </ion-list>
              <ion-button expand="block" class="ion-margin-top" [disabled]="busy()" (click)="sendTest(device)">
                {{ 'MOBILE_PUSH_TEST' | translate }}
              </ion-button>
              <ion-button expand="block" fill="outline" [disabled]="busy()" (click)="disable()">
                {{ 'MOBILE_PUSH_DISABLE' | translate }}
              </ion-button>
            }
          }
          @case ('INACTIVE') {
            <ion-button expand="block" [disabled]="busy()" (click)="enable()">
              {{ 'MOBILE_PUSH_ENABLE' | translate }}
            </ion-button>
          }
          @default never;
        }
      </div>
      @if (config()?.available) {
        <ion-list lines="full">
          <ion-list-header>
            <ion-label>{{ 'MOBILE_PUSH_DEVICES' | translate }}</ion-label>
          </ion-list-header>
          @for (device of devices(); track device.id) {
            <ion-item>
              <ion-label class="ion-text-wrap">
                <h3>
                  {{ device.deviceName }}
                  @if (device.thisDevice) {
                    <ion-note>({{ 'MOBILE_PUSH_THIS_DEVICE' | translate }})</ion-note>
                  }
                </h3>
                <p>{{ device.platform }}</p>
                <p>
                  {{ 'MOBILE_PUSH_LAST_ACCEPTED' | translate }}:
                  {{ device.lastSuccessAt ? lastAccepted(device) : ('MOBILE_PUSH_NEVER' | translate) }}
                </p>
              </ion-label>
              <ion-button
                slot="end"
                fill="clear"
                color="danger"
                [disabled]="busy()"
                [attr.aria-label]="'DELETE' | translate"
                (click)="deleteDevice(device)">
                <ion-icon slot="icon-only" name="trash-outline" />
              </ion-button>
            </ion-item>
          } @empty {
            <ion-item>
              <ion-label class="ion-text-wrap">{{ 'MOBILE_PUSH_DEVICES_NONE' | translate }}</ion-label>
            </ion-item>
          }
        </ion-list>
      }
    </ion-content>
  `
})
export class NotificationSettingsPage implements OnInit {
  private readonly pushService = inject(MobilePushService);
  private readonly messageToastService = inject(MessageToastService);
  private readonly format = inject(MobileFormatService);
  private readonly destroyRef = inject(DestroyRef);

  private readonly nav: NavigatorInfo = navigator as Navigator & { standalone?: boolean };
  protected readonly ios = isIos(this.nav);
  private readonly installed = isStandalone(this.nav, matchMedia('(display-mode: standalone)').matches);
  private readonly supported =
    'PushManager' in window && 'Notification' in window && 'serviceWorker' in navigator && this.pushService.swEnabled;

  protected readonly config = signal<WebPushConfig | null>(null);
  protected readonly devices = signal<WebPushDevice[]>([]);
  protected readonly busy = signal(false);
  private readonly workerReady = signal(false);
  private readonly permission = signal<NotificationPermission>(
    'Notification' in window ? Notification.permission : 'default'
  );
  /** Hash of the endpoint of this browser's subscription, null without one. */
  private readonly localHash = signal<string | null>(null);
  /** A subscription the browser created but the server did not register; kept for "Complete registration". */
  private readonly unregistered = signal<PushSubscriptionJSON | null>(null);

  protected readonly thisDevice = computed(() => this.devices().find((d) => d.thisDevice) ?? null);

  protected readonly pageState = computed<PageState>(() => {
    const config = this.config();
    if (!config) {
      return 'LOADING';
    }
    if (!config.available) {
      return 'UNAVAILABLE';
    }
    if (this.ios && !this.installed) {
      return 'IOS_INSTALL';
    }
    if (!this.supported) {
      return 'UNSUPPORTED';
    }
    if (!this.workerReady() || !config.publicKey) {
      return 'WAITING';
    }
    if (this.permission() === 'denied') {
      return 'DENIED';
    }
    if (this.unregistered()) {
      return 'COMPLETE_REGISTRATION';
    }
    return this.thisDevice() ? 'ACTIVE' : 'INACTIVE';
  });

  constructor() {
    addIcons({ trashOutline });
  }

  ngOnInit(): void {
    if (this.supported) {
      navigator.serviceWorker.ready.then(() => this.workerReady.set(true));
    }
    this.pushService
      .getConfig()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((config) => {
        this.config.set(config);
        if (config.available) {
          this.loadDevicesAndCleanUp();
        }
      });
  }

  protected valueOf(event: InputValueEvent): string {
    return (event.detail.value ?? '').trim();
  }

  protected checkedOf(event: ToggleEvent): boolean {
    return event.detail.checked;
  }

  /**
   * Called directly by the click: `requestSubscription` must start inside the user gesture, so nothing is awaited
   * before it.
   */
  protected enable(): void {
    const publicKey = this.config()?.publicKey;
    if (!publicKey || this.busy()) {
      return;
    }
    this.busy.set(true);
    this.pushService
      .requestSubscription(publicKey)
      .then((subscription) => {
        this.permission.set(Notification.permission);
        this.register(subscription.toJSON());
      })
      .catch(() => {
        this.permission.set(Notification.permission);
        this.busy.set(false);
      });
  }

  protected completeRegistration(): void {
    const subscription = this.unregistered();
    if (subscription && !this.busy()) {
      this.busy.set(true);
      this.register(subscription);
    }
  }

  /** Removes the registration on the server first, then the local subscription, and reports both separately. */
  protected async disable(): Promise<void> {
    const hash = this.localHash();
    if (!hash || this.busy()) {
      return;
    }
    this.busy.set(true);
    try {
      await firstValueFrom(this.pushService.deleteThis(hash));
    } catch {
      this.messageToastService.showMessageI18n(InfoLevelType.WARNING, 'MOBILE_PUSH_DISABLE_SERVER_FAILED');
    }
    await this.pushService.unsubscribe();
    this.localHash.set(null);
    this.busy.set(false);
    this.loadDevices();
  }

  protected rename(device: WebPushDevice, deviceName: string): void {
    if (deviceName && deviceName !== device.deviceName) {
      this.save(device, deviceName, device.fullContent);
    }
  }

  protected changeFullContent(device: WebPushDevice, fullContent: boolean): void {
    if (fullContent !== device.fullContent) {
      this.save(device, device.deviceName, fullContent);
    }
  }

  protected sendTest(device: WebPushDevice): void {
    this.busy.set(true);
    this.pushService.test(device.id).subscribe({
      next: (outcome) => {
        this.messageToastService.showMessageI18n(
          outcome === 'ACCEPTED' ? InfoLevelType.SUCCESS : InfoLevelType.WARNING,
          outcome === 'ACCEPTED' ? 'MOBILE_PUSH_TEST_ACCEPTED' : 'MOBILE_PUSH_TEST_FAILED'
        );
        this.busy.set(false);
        this.loadDevices();
      },
      error: () => this.busy.set(false)
    });
  }

  protected deleteDevice(device: WebPushDevice): void {
    this.busy.set(true);
    this.pushService.delete(device.id).subscribe({
      next: () => {
        this.busy.set(false);
        if (device.thisDevice) {
          this.pushService.unsubscribe().then(() => this.localHash.set(null));
        }
        this.devices.update((devices) => devices.filter((d) => d.id !== device.id));
      },
      error: () => this.busy.set(false)
    });
  }

  protected lastAccepted(device: WebPushDevice): string {
    return this.format.format(device, 'lastSuccessAt', DataType.DateTimeString);
  }

  private register(subscription: PushSubscriptionJSON): void {
    this.pushService.activate(subscription, proposeDeviceName(this.nav)).subscribe({
      next: async () => {
        this.unregistered.set(null);
        this.pushService.inactiveOnThisDevice.set(false);
        this.localHash.set(subscription.endpoint ? await endpointHash(subscription.endpoint) : null);
        this.busy.set(false);
        this.loadDevices();
      },
      error: () => {
        this.unregistered.set(subscription);
        this.busy.set(false);
      }
    });
  }

  private save(device: WebPushDevice, deviceName: string, fullContent: boolean): void {
    this.busy.set(true);
    this.pushService.update(device.id, deviceName, fullContent).subscribe({
      next: (saved) => {
        this.devices.update((devices) => devices.map((d) => (d.id === saved.id ? saved : d)));
        this.busy.set(false);
      },
      error: () => {
        this.busy.set(false);
        this.loadDevices();
      }
    });
  }

  /**
   * Reads the local subscription and the device list. A local subscription the server does not know for this user —
   * left over from another account or from a rotated key — is removed here, where no user gesture is needed.
   */
  private async loadDevicesAndCleanUp(): Promise<void> {
    const subscription = await firstValueFrom(this.pushService.currentSubscription());
    const hash = subscription ? await endpointHash(subscription.endpoint) : null;
    this.localHash.set(hash);
    const devices = await firstValueFrom(this.pushService.getDevices(hash)).catch(() => null);
    if (devices) {
      this.devices.set(devices);
      if (hash && !devices.some((d) => d.thisDevice)) {
        await this.pushService.unsubscribe();
        this.localHash.set(null);
      }
    }
  }

  private loadDevices(): void {
    this.pushService
      .getDevices(this.localHash())
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((devices) => this.devices.set(devices));
  }
}
