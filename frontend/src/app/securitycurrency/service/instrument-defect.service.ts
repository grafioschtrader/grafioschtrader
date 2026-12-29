import { Service } from '@angular/core';
import { Observable } from 'rxjs';
import { catchError } from 'rxjs/operators';
import { BaseSettings } from '../../lib/base.settings';
import { AuthServiceWithLogout } from '../../lib/login/service/base.auth.service.with.logout';
import { AppSettings } from '../../shared/app.settings';
import type { SecurityActionResearchOffer } from '../../securityaction/model/security-action-hint';
import type {
  ConnectorCorrection,
  ConnectorCorrectionResult,
  ConnectorOption,
  ConnectorProposals
} from '../model/connector-proposal';
import type { DefectResearchDetail } from '../model/defect-research';
import type {
  DefectSuggestion,
  InstrumentDefectGroup,
  InstrumentDefectList,
  InstrumentDeletionCheck,
  TradingVenueList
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

  /** The venues at which data providers still quote a public security, with the day of the last price. */
  getTradingVenues(idSecuritycurrency: number): Observable<TradingVenueList> {
    return this.httpClient
      .get<TradingVenueList>(`${InstrumentDefectService.BASE_URL}/${idSecuritycurrency}/venues`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** The defective connectors of all currency pairs and public securities with the connectors that could replace them. */
  getConnectorProposals(): Observable<ConnectorProposals> {
    return this.httpClient
      .get<ConnectorProposals>(`${InstrumentDefectService.BASE_URL}/connectors`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Starts the search for corrections in the background; one that waits or runs already is no error. */
  startConnectorSearch(): Observable<void> {
    return this.httpClient
      .post<void>(`${InstrumentDefectService.BASE_URL}/connectors`, null, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Saves new connectors or the end of several instruments with one request. Securities and currency pairs are saved
   * by different requests, so only the instruments of the kind of the first one are sent. The server also stops after
   * some seconds; an instrument without a result has not been reached and is sent again by the caller.
   */
  correctConnectors(corrections: ConnectorCorrection[]): Observable<ConnectorCorrectionResult[]> {
    const connector = (option: ConnectorOption | null | undefined) =>
      option && { idConnector: option.idConnector, urlExtension: option.urlExtension };
    const dtype = corrections[0]?.dtype;
    const body = corrections
      .filter((correction) => correction.dtype === dtype)
      .map((correction) => ({
        idSecuritycurrency: correction.idSecuritycurrency,
        history: connector(correction.history),
        intraday: connector(correction.intraday),
        dividend: connector(correction.dividend),
        activeToDate: correction.activeToDate,
        listing: correction.listing && {
          mic: correction.listing.mic,
          history: connector(correction.listing.history),
          intraday: connector(correction.listing.intraday)
        },
        noPriceData: correction.noPriceData,
        distributionFrequency: correction.distributionFrequency
      }));
    return this.httpClient
      .put<ConnectorCorrectionResult[]>(
        `${BaseSettings.API_ENDPOINT}${dtype === 'C' ? AppSettings.CURRENCYPAIR_KEY : AppSettings.SECURITY_KEY}/connectors`,
        body,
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

  /** What a research of a cause with a language model costs and passes on. */
  getResearchOffer(): Observable<SecurityActionResearchOffer> {
    return this.httpClient
      .get<SecurityActionResearchOffer>(`${InstrumentDefectService.BASE_URL}/research`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Starts the research of the cause in the background; one that waits or runs already is no error. */
  startResearch(idSecuritycurrency: number): Observable<void> {
    return this.httpClient
      .post<void>(`${InstrumentDefectService.BASE_URL}/${idSecuritycurrency}/research`, null, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** The result of the researches of a security, null without one. */
  getResearch(idSecuritycurrency: number): Observable<DefectResearchDetail | null> {
    return this.httpClient
      .get<DefectResearchDetail | null>(
        `${InstrumentDefectService.BASE_URL}/${idSecuritycurrency}/research`,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Removes the result of the researches; the defects stay. */
  discardResearch(idSecuritycurrency: number): Observable<void> {
    return this.httpClient
      .delete<void>(`${InstrumentDefectService.BASE_URL}/${idSecuritycurrency}/research`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Removes a stored defect without repairing the field. */
  dismiss(idSecuritycurrency: number, field: string): Observable<void> {
    return this.httpClient
      .delete<void>(`${InstrumentDefectService.BASE_URL}/${idSecuritycurrency}/${field}`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }
}
