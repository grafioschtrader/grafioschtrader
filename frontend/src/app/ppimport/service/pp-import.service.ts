import { inject, Service, signal } from '@angular/core';
import { NavigationEnd, Router } from '@angular/router';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { catchError, Observable, tap } from 'rxjs';
import { BaseSettings } from '../../lib/base.settings';
import { AuthServiceWithLogout } from '../../lib/login/service/base.auth.service.with.logout';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import type { PpAnalysisResult } from '../model/pp-analysis-result';

/** Holds an upload only in memory. Leaving the authenticated shell also releases the password. */
@Service()
export class PpImportService extends AuthServiceWithLogout<PpAnalysisResult> {
  private readonly parameters = inject(GlobalparameterService);
  private readonly upload = signal<{ file: File; password: string; tenant: number; result: PpAnalysisResult } | null>(
    null
  );

  constructor() {
    super();
    inject(Router)
      .events.pipe(takeUntilDestroyed())
      .subscribe((event) => {
        if (
          event instanceof NavigationEnd &&
          (!event.urlAfterRedirects.startsWith('/' + BaseSettings.MAINVIEW_KEY + '/') ||
            this.upload()?.tenant !== this.parameters.getIdTenant())
        )
          this.upload.set(null);
      });
  }

  analysis(): PpAnalysisResult | null {
    const upload = this.upload();
    return upload && upload.tenant === this.parameters.getIdTenant() ? upload.result : null;
  }

  /** The browser supplies the boundary. Neither the password nor the file enters the URL or browser storage. */
  analyze(file: File, password: string): Observable<PpAnalysisResult> {
    const tenant = this.parameters.requireIdTenant();
    const body = new FormData();
    body.append('file', file);
    if (password) body.append('password', password);
    return this.httpClient
      .post<PpAnalysisResult>(BaseSettings.API_ENDPOINT + 'ppimport/analyze', body, this.getMultipartHeaders())
      .pipe(
        tap((result) => this.upload.set({ file, password, tenant, result })),
        catchError(this.handleError.bind(this))
      );
  }
}
