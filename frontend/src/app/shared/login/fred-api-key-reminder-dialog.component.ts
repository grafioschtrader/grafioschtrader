import { Component, inject, OnDestroy, signal } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { TranslateModule } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { DynamicDialogConfig, DynamicDialogRef } from '@openng/optimus-ui/dynamicdialog';

import { BaseSettings } from '../../lib/base.settings';
import { Globalparameters } from '../../lib/entities/globalparameters';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';

/** Global parameter that decides whether the server asks for this reminder. */
const FRED_API_KEY_REMINDER = 'gt.fred.apikey.reminder';

/**
 * Reminds the main administrator after signing in that the API key of FRED is missing. The ticked checkbox switches the
 * reminder off for good, whichever way the dialog is closed.
 */
@Component({
  template: `
    <p>{{ 'FRED_API_KEY_REMINDER_TEXT' | translate }}</p>
    <p>
      <a href="https://fred.stlouisfed.org/docs/api/api_key.html" target="_blank" rel="noopener noreferrer">{{
        'FRED_API_KEY_REQUEST' | translate
      }}</a>
    </p>
    @if (unselectedSectorSources.length) {
      <hr />
      <p>
        <strong>{{ 'UNSELECTED_SECTOR_SOURCES' | translate }}</strong><br />
        @for (source of unselectedSectorSources; track source) {
          {{ source | translate }}{{ $last ? '' : ', ' }}
        }
      </p>
      <p>
        {{ 'SECTOR_SOURCES_REVIEW' | translate }}
        <a [routerLink]="settingsRoute" (click)="close()">{{ 'GLOBAL_SETTINGS' | translate }}</a>
        (<code>gt.sector.sources</code>)
      </p>
    }
    <div class="mb-3">
      <input
        type="checkbox"
        class="form-check-input"
        id="doNotShowAgain"
        [checked]="doNotShowAgain()"
        (change)="toggleDoNotShowAgain()" />
      <label for="doNotShowAgain" class="ms-2">{{ 'DO_NOT_SHOW_AGAIN' | translate }}</label>
    </div>
    <div class="d-flex justify-content-end gap-2">
      <p-button [label]="'CLOSE_DIALOG' | translate" severity="secondary" (click)="close()" />
      <p-button [label]="'FRED_API_KEY_SETUP' | translate" (click)="setUpApiKey()" />
    </div>
  `,
  imports: [ButtonModule, RouterLink, TranslateModule]
})
export class FredApiKeyReminderDialogComponent implements OnDestroy {
  protected readonly unselectedSectorSources = inject(DynamicDialogConfig<string[]>).data ?? [];
  protected readonly settingsRoute = ['/', BaseSettings.MAINVIEW_KEY, BaseSettings.GLOBAL_SETTINGS_KEY];
  protected readonly doNotShowAgain = signal(false);
  private readonly dynamicDialogRef = inject(DynamicDialogRef);
  private readonly router = inject(Router);
  private readonly globalparameterService = inject(GlobalparameterService);

  protected toggleDoNotShowAgain(): void {
    this.doNotShowAgain.update((value) => !value);
  }

  protected close(): void {
    this.dynamicDialogRef.close();
  }

  protected setUpApiKey(): void {
    this.dynamicDialogRef.close();
    void this.router.navigate([
      '/',
      BaseSettings.MAINVIEW_KEY,
      BaseSettings.ADMIN_ONLY_KEY,
      BaseSettings.CONNECTOR_API_KEY_KEY
    ]);
  }

  ngOnDestroy(): void {
    if (this.doNotShowAgain()) {
      const parameter = new Globalparameters();
      parameter.propertyName = FRED_API_KEY_REMINDER;
      parameter.propertyInt = 0;
      parameter.changedBySystem = false;
      this.globalparameterService.update(parameter).subscribe();
    }
  }
}
