import { Service } from '@angular/core';
import { Observable } from 'rxjs';
import { catchError } from 'rxjs/operators';
import { BaseSettings } from '../../lib/base.settings';
import { AuthServiceWithLogout } from '../../lib/login/service/base.auth.service.with.logout';
import { AppSettings } from '../../shared/app.settings';
import type {
  DefectSuggestion,
  InstrumentDefectGroup,
  InstrumentDefectList,
  InstrumentDeletionCheck
} from '../model/instrument-defect';

/**
 * Reads the defects of the instruments the user can see and dismisses a stored defect. Defects arise where a
 * connector was removed, is no longer available or has exhausted its retries, and where a dividend connector or a
 * product link is missing.
 */
@Service()
export class InstrumentDefectService extends AuthServiceWithLogout<InstrumentDefectGroup> {
  private static readonly BASE_URL = `${BaseSettings.API_ENDPOINT}${AppSettings.SECURITYCURRENCY_DEFECT_KEY}`;

  /** Every visible instrument with at least one defect. */
  getVisibleDefects(): Observable<InstrumentDefectList> {
    return this.httpClient
      .get<InstrumentDefectList>(InstrumentDefectService.BASE_URL, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** The defects of one instrument; the list is empty once the instrument has been repaired. */
  getDefectGroup(idSecuritycurrency: number): Observable<InstrumentDefectGroup> {
    return this.httpClient
      .get<InstrumentDefectGroup>(`${InstrumentDefectService.BASE_URL}/${idSecuritycurrency}`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Asks the other GTNet instances for corrections of all defects of one public security. Empty when GTNet cannot be
   * asked for this instrument or knows nothing better.
   */
  getSuggestions(idSecuritycurrency: number): Observable<DefectSuggestion[]> {
    return this.httpClient
      .get<DefectSuggestion[]>(
        `${InstrumentDefectService.BASE_URL}/${idSecuritycurrency}/suggestions`,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Whether the security can be deleted and from how many watchlists the deletion would remove it. */
  getDeletionCheck(idSecuritycurrency: number): Observable<InstrumentDeletionCheck> {
    return this.httpClient
      .get<InstrumentDeletionCheck>(
        `${InstrumentDefectService.BASE_URL}/${idSecuritycurrency}/deletion`,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Removes the security from every watchlist and deletes it with its prices, dividends and splits. */
  deleteInstrument(idSecuritycurrency: number): Observable<void> {
    return this.httpClient
      .delete<void>(`${InstrumentDefectService.BASE_URL}/${idSecuritycurrency}`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Removes a stored defect without repairing the field. */
  dismiss(idSecuritycurrency: number, field: string): Observable<void> {
    return this.httpClient
      .delete<void>(`${InstrumentDefectService.BASE_URL}/${idSecuritycurrency}/${field}`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }
}
