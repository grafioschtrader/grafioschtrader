import { Component } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import { WebPushDeviceTableComponent } from './web-push-device-table.component';

/**
 * Content of the dynamic dialog "Push notification devices" in the settings menu: an explanation of where a device is
 * activated and the list of the user's devices.
 */
@Component({
  selector: 'web-push-devices-dialog',
  imports: [TranslateModule, WebPushDeviceTableComponent],
  template: `
    <p>{{ 'PUSH_DEVICES_INTRO' | translate }}</p>
    <web-push-device-table />
  `
})
export class WebPushDevicesDialogComponent {}
