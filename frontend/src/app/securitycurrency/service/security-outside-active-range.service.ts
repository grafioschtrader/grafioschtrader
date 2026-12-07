import { Service } from '@angular/core';
import { Observable } from 'rxjs';
import { catchError } from 'rxjs/operators';
import { BaseSettings } from '../../lib/base.settings';
import { AuthServiceWithLogout } from '../../lib/login/service/base.auth.service.with.logout';
import { AppSettings } from '../../shared/app.settings';
import type {
  ActiveToExtension,
  ActiveToExtensionRequest,
  ActiveToExtensionResult,
  OutsideActiveRangeDetail,
  OutsideActiveRangeNotice,
  OutsideActiveRangeNoticeRequest,
  OutsideActiveRangeNoticeResult,
  SecurityOutsideActiveRange
} from '../model/security-outside-active-range';

/**
 * Administrator access to the securities traded or held outside their active range and to the notice for the
 * clients concerned.
 */
@Service()
export class SecurityOutsideActiveRangeService extends AuthServiceWithLogout<SecurityOutsideActiveRange> {
  private static readonly BASE_URL = `${BaseSettings.API_ENDPOINT}${AppSettings.SECURITY_OUTSIDE_ACTIVE_RANGE_KEY}`;

  /** Every security traded or still held outside its active range, ordered by name. */
  getSecurities(): Observable<SecurityOutsideActiveRange[]> {
    return this.httpClient
      .get<SecurityOutsideActiveRange[]>(SecurityOutsideActiveRangeService.BASE_URL, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Transactions outside the active range and open positions after the end of one security. */
  getDetails(idSecuritycurrency: number): Observable<OutsideActiveRangeDetail[]> {
    return this.httpClient
      .get<OutsideActiveRangeDetail[]>(
        `${SecurityOutsideActiveRangeService.BASE_URL}/${idSecuritycurrency}`,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** The notice one client would receive, in the language of its first user with write access. */
  getNotice(idSecuritycurrency: number, idTenant: number): Observable<OutsideActiveRangeNotice> {
    return this.httpClient
      .get<OutsideActiveRangeNotice>(
        `${SecurityOutsideActiveRangeService.BASE_URL}/${idSecuritycurrency}/notice/${idTenant}`,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Sends the notice to every user with write access of the requested clients. */
  sendNotice(
    idSecuritycurrency: number,
    request: OutsideActiveRangeNoticeRequest
  ): Observable<OutsideActiveRangeNoticeResult> {
    return this.httpClient
      .post<OutsideActiveRangeNoticeResult>(
        `${SecurityOutsideActiveRangeService.BASE_URL}/${idSecuritycurrency}/notice`,
        request,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Proposal for moving the active until date of a security to its transactions after the end. */
  getActiveToExtension(idSecuritycurrency: number): Observable<ActiveToExtension> {
    return this.httpClient
      .get<ActiveToExtension>(
        `${SecurityOutsideActiveRangeService.BASE_URL}/${idSecuritycurrency}/activetoextension`,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Moves the active until date and adds the missing prices up to it. */
  extendActiveTo(idSecuritycurrency: number, request: ActiveToExtensionRequest): Observable<ActiveToExtensionResult> {
    return this.httpClient
      .post<ActiveToExtensionResult>(
        `${SecurityOutsideActiveRangeService.BASE_URL}/${idSecuritycurrency}/activetoextension`,
        request,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }
}
