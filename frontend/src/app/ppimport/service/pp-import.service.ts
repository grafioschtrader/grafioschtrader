import { inject, Service, signal } from '@angular/core';
import { NavigationEnd, Router } from '@angular/router';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { catchError, Observable, tap, throwError } from 'rxjs';
import { BaseSettings } from '../../lib/base.settings';
import { AuthServiceWithLogout } from '../../lib/login/service/base.auth.service.with.logout';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import type { PpAnalysisResult, PpImportMapping, PpImportReport } from '../model/pp-analysis-result';

/**
 * Carries the upload from the dialog to the import page. Each inspection, dry run and commit resends the file
 * and password so the server never needs to retain either between requests. The root service keeps both in memory
 * until the import page is left, the tenant changes or the import succeeds. No browser storage is used.
 */
@Service()
export class PpImportService extends AuthServiceWithLogout<PpAnalysisResult> {
  private readonly parameters = inject(GlobalparameterService);
  private readonly upload = signal<{
    /** Original bytes, released immediately after commit. */
    file: File | null;
    /** Decryption input kept only for subsequent requests. */
    password: string;
    /** Prevent reuse across tenant changes. */
    tenant: number;
    /** Initial analysis retained for the final report. */
    result: PpAnalysisResult;
  } | null>(null);

  /** Discard credentials when the user navigates away from the import. */
  constructor() {
    super();
    inject(Router)
      .events.pipe(takeUntilDestroyed())
      .subscribe((event) => {
        if (
          event instanceof NavigationEnd &&
          (event.urlAfterRedirects.split(/[?#;]/)[0] !== '/' + BaseSettings.MAINVIEW_KEY + '/ppimport' ||
            this.upload()?.tenant !== this.parameters.getIdTenant())
        )
          this.upload.set(null);
      });
  }

  /**
   * @returns Initial analysis only while the user is in the same tenant.
   */
  analysis(): PpAnalysisResult | null {
    const upload = this.upload();
    return upload && upload.tenant === this.parameters.getIdTenant() ? upload.result : null;
  }

  /**
   * Refresh listing evidence and account choices after an edit.
   * @param mapping Current selections, including pending merges.
   * @returns Updated analysis with server-approved options.
   */
  inspect(mapping: PpImportMapping): Observable<PpAnalysisResult> {
    return this.send<PpAnalysisResult>('analyze', mapping);
  }

  /**
   * Submit choices for rollback or commit. A successful commit releases the file and password.
   * @param mapping Choices for the original snapshot.
   * @param verification Receipt from the successful dry run, or null to request a new check.
   * @returns Report of planned or committed operations.
   */
  execute(mapping: PpImportMapping, verification: string | null): Observable<PpImportReport> {
    const upload = this.upload();
    return this.send<PpImportReport>(verification ? 'import' : 'dryrun', mapping, verification).pipe(
      tap((report) => {
        if (report.success && !report.dryRun && upload && this.upload() === upload) {
          this.upload.set({ ...upload, file: null, password: '' });
        }
      })
    );
  }

  /** Send a fresh multipart request. Missing uploads follow the observable error path. */
  private send<T>(path: string, mapping: PpImportMapping, verification?: string | null): Observable<T> {
    const upload = this.upload();
    if (!upload?.file || upload.tenant !== this.parameters.getIdTenant())
      return throwError(() => new Error('Missing PP upload'));
    const body = new FormData();
    body.append('file', upload.file);
    if (upload.password) body.append('password', upload.password);
    if (verification) body.append('verification', verification);
    body.append('mapping', new Blob([JSON.stringify(mapping)], { type: 'application/json' }));
    if (path === 'analyze') {
      const selections = Object.fromEntries(
        mapping.securities.filter((s) => s.idSecuritycurrency != null).map((s) => [s.uuid, s.idSecuritycurrency])
      );
      body.append('selections', new Blob([JSON.stringify(selections)], { type: 'application/json' }));
    }
    return this.httpClient
      .post<T>(BaseSettings.API_ENDPOINT + 'ppimport/' + path, body, this.getMultipartHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Start a new analysis and replace an earlier upload only after a successful response.
   * @param file Original PP file including any encryption.
   * @param password Optional decryption password.
   * @returns Initial analysis used to populate the mapping view.
   */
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
