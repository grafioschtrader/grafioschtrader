import { inject, Service } from '@angular/core';
import { Observable } from 'rxjs';
import { catchError, map, switchMap } from 'rxjs/operators';
import { AuthServiceWithLogout } from '../../lib/login/service/base.auth.service.with.logout';
import { BaseSettings } from '../../lib/base.settings';
import { Security } from '../../entities/security';
import { ValueKeyHtmlSelectOptions } from '../../lib/dynamic-form/models/value.key.html.select.options';
import {
  IsinChangePreview,
  MergerApplyRequest,
  MergerPreview,
  PendingActionChain,
  SecurityAction,
  SecurityActionApplication,
  SecurityActionTreeData,
  SecurityTransfer,
  SpinOffAllocationProposal,
  SpinOffAllocationRequest,
  SpinOffApplyRequest,
  SpinOffPreview,
  SpinOffProviderSplits,
  SpinOffWithholdingRow
} from '../model/security-action.model';
import {
  HintPrefill,
  HintRecordRequest,
  HintRecordStart,
  HintResolution,
  HintReference,
  RecordableHint,
  SecurityActionHintDetail,
  SecurityActionHintList,
  SecurityActionHintReason,
  SecurityActionHintRow,
  SecurityActionHintState,
  SecurityActionResearchOffer
} from '../model/security-action-hint';
import { ServiceEntityUpdate } from '../../lib/edit/service.entity.update';
import { SecurityService } from '../../securitycurrency/service/security.service';

@Service()
export class SecurityActionService
  extends AuthServiceWithLogout<SecurityAction>
  implements ServiceEntityUpdate<SecurityAction>
{
  private static readonly BASE_URL = BaseSettings.API_ENDPOINT + 'securityaction';

  private readonly securityService = inject(SecurityService);

  update(entity: SecurityAction): Observable<SecurityAction> {
    return entity.idSecurityAction == null
      ? this.createSecurityAction(entity)
      : this.httpClient
          .put<SecurityAction>(
            `${SecurityActionService.BASE_URL}/${entity.idSecurityAction}`,
            entity,
            this.getHeaders()
          )
          .pipe(catchError(this.handleError.bind(this)));
  }

  getTree(): Observable<SecurityActionTreeData> {
    return this.httpClient
      .get<SecurityActionTreeData>(`${SecurityActionService.BASE_URL}/tree`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  createSecurityAction(action: SecurityAction): Observable<SecurityAction> {
    return this.httpClient
      .post<SecurityAction>(`${SecurityActionService.BASE_URL}`, action, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Records an action from a hint. The server refuses it with a conflict when the hint has changed since it was read.
   *
   * @param action the action to record
   * @param reference the hint and the step taken over
   */
  recordFromHint(action: SecurityAction, reference: HintReference): Observable<SecurityAction> {
    const { hintStep, ...params } = reference;
    return this.httpClient
      .post<SecurityAction>(SecurityActionService.BASE_URL, action, {
        ...this.getHeaders(),
        params: hintStep == null ? params : { ...params, hintStep }
      })
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Reads the hints to missing security actions, the latest reported first (administrator).
   *
   * @param states the wanted states, empty for the hints that need a decision
   * @param idSecuritycurrency only the hint of this instrument
   */
  getHints(states: SecurityActionHintState[] = [], idSecuritycurrency?: number): Observable<SecurityActionHintList> {
    return this.httpClient
      .get<SecurityActionHintList>(`${SecurityActionService.BASE_URL}/hints`, {
        ...this.getHeaders(),
        params: { size: 500, states, ...(idSecuritycurrency == null ? {} : { idSecuritycurrency }) }
      })
      .pipe(catchError(this.handleError.bind(this)));
  }

  getHint(idHint: number): Observable<SecurityActionHintDetail> {
    return this.httpClient
      .get<SecurityActionHintDetail>(`${SecurityActionService.BASE_URL}/hints/${idHint}`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Reads how the contradiction of a hint is resolved and how far that has come. */
  getHintResolution(idHint: number): Observable<HintResolution> {
    return this.httpClient
      .get<HintResolution>(`${SecurityActionService.BASE_URL}/hints/${idHint}/resolution`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Reads a hint together with its instrument, for the create dialog. */
  getHintPrefill(idHint: number): Observable<HintPrefill> {
    return this.getHint(idHint).pipe(
      switchMap((detail) =>
        this.securityService
          .getSecurityByIdSecuritycurrency(detail.hint.idSecuritycurrency)
          .pipe(map((securityOld) => ({ securityOld, detail })))
      )
    );
  }

  /** Reads the hints whose next step can be recorded without a form, with the steps that follow. */
  getRecordableHints(): Observable<RecordableHint[]> {
    return this.httpClient
      .get<RecordableHint[]>(`${SecurityActionService.BASE_URL}/hints/recordable`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Records the steps of several hints in the background; the list of the hints tells their state. */
  recordHints(requests: HintRecordRequest[]): Observable<HintRecordStart> {
    return this.httpClient
      .post<HintRecordStart>(`${SecurityActionService.BASE_URL}/hints/record`, requests, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Asks the GTNet peers about a hint, which can take a minute. */
  askPeers(idHint: number): Observable<SecurityActionHintDetail> {
    return this.httpClient
      .post<SecurityActionHintDetail>(
        `${SecurityActionService.BASE_URL}/hints/${idHint}/peers`,
        null,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Dismisses a hint with a reason, or reopens it without one. */
  decideHint(
    hint: SecurityActionHintRow,
    reason: SecurityActionHintReason | null
  ): Observable<SecurityActionHintDetail> {
    return this.httpClient
      .post<SecurityActionHintDetail>(
        `${SecurityActionService.BASE_URL}/hints/${hint.idSecurityActionHint}/decision`,
        { revision: hint.revision, reason },
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Tells whether a research with a language model is possible, what it costs and what it passes on. */
  getResearchOffer(): Observable<SecurityActionResearchOffer> {
    return this.httpClient
      .get<SecurityActionResearchOffer>(`${SecurityActionService.BASE_URL}/hints/research`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Starts the research of a hint in the background; the list of the hints tells its state. */
  startResearch(hint: SecurityActionHintRow): Observable<void> {
    return this.httpClient
      .post<void>(
        `${SecurityActionService.BASE_URL}/hints/${hint.idSecurityActionHint}/research`,
        { revision: hint.revision },
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Removes the outcome of the latest research with the steps that rest on it alone. */
  discardResearch(hint: SecurityActionHintRow): Observable<SecurityActionHintDetail> {
    return this.httpClient
      .delete<SecurityActionHintDetail>(
        `${SecurityActionService.BASE_URL}/hints/${hint.idSecurityActionHint}/research`,
        { ...this.getHeaders(), params: { revision: hint.revision } }
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  getActionTypes(): Observable<ValueKeyHtmlSelectOptions[]> {
    return this.getOptions('actiontypes');
  }

  getSpinOffTaxTreatments(): Observable<ValueKeyHtmlSelectOptions[]> {
    return this.getOptions('spinoff/taxtreatments');
  }

  getSpinOffDecisions(): Observable<ValueKeyHtmlSelectOptions[]> {
    return this.getOptions('spinoff/decisions');
  }

  getMergerTaxTreatments(): Observable<ValueKeyHtmlSelectOptions[]> {
    return this.getOptions('merger/taxtreatments');
  }

  getMergerDecisions(): Observable<ValueKeyHtmlSelectOptions[]> {
    return this.getOptions('merger/decisions');
  }

  previewMerger(id: number): Observable<MergerPreview> {
    return this.httpClient
      .get<MergerPreview>(`${SecurityActionService.BASE_URL}/${id}/merger/preview`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  applyMerger(id: number, request: MergerApplyRequest): Observable<SecurityActionApplication> {
    return this.httpClient
      .post<SecurityActionApplication>(
        `${SecurityActionService.BASE_URL}/${id}/merger/apply`,
        request,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  getSpinOffHistoryBases(): Observable<ValueKeyHtmlSelectOptions[]> {
    return this.getOptions('spinoff/historybases');
  }

  /** Reads the provider splits and the history basis of a spin-off parent around an action date (administrator). */
  getSpinOffProviderSplits(idSecurityOld: number, actionDate: string): Observable<SpinOffProviderSplits> {
    return this.httpClient
      .get<SpinOffProviderSplits>(`${SecurityActionService.BASE_URL}/spinoff/providersplits`, {
        ...this.getHeaders(),
        params: { idSecurityOld, actionDate }
      })
      .pipe(catchError(this.handleError.bind(this)));
  }

  private getOptions(path: string): Observable<ValueKeyHtmlSelectOptions[]> {
    return this.httpClient
      .get<ValueKeyHtmlSelectOptions[]>(`${SecurityActionService.BASE_URL}/${path}`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  previewSpinOffChild(idSecurityOld: number, isin: string, currency: string, actionDate: string): Observable<Security> {
    return this.httpClient
      .get<Security>(`${SecurityActionService.BASE_URL}/spinoff/child`, {
        ...this.getHeaders(),
        params: { idSecurityOld, isin, currency, actionDate }
      })
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Proposes the allocation of every saved target from the closes of one common day (administrator). */
  proposeSpinOffAllocation(request: SpinOffAllocationRequest): Observable<SpinOffAllocationProposal> {
    return this.httpClient
      .post<SpinOffAllocationProposal>(
        `${SecurityActionService.BASE_URL}/spinoff/allocation`,
        request,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  deleteSecurityAction(id: number): Observable<any> {
    return this.httpClient
      .delete(`${SecurityActionService.BASE_URL}/${id}`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  previewSpinOff(id: number): Observable<SpinOffPreview> {
    return this.httpClient
      .get<SpinOffPreview>(`${SecurityActionService.BASE_URL}/${id}/spinoff/preview`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Applies a spin-off with the confirmed plan and the decision for each securities account. */
  applySpinOff(id: number, request: SpinOffApplyRequest): Observable<SecurityActionApplication> {
    return this.httpClient
      .post<SecurityActionApplication>(`${SecurityActionService.BASE_URL}/${id}/apply`, request, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  previewIsinChange(id: number): Observable<IsinChangePreview> {
    return this.httpClient
      .get<IsinChangePreview>(`${SecurityActionService.BASE_URL}/${id}/isinchange/preview`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Applies an ISIN change exactly as previewed; the server refuses another plan version. */
  applyIsinChange(id: number, request: { planVersion: string }): Observable<SecurityActionApplication> {
    return this.httpClient
      .post<SecurityActionApplication>(
        `${SecurityActionService.BASE_URL}/${id}/isinchange/apply`,
        request,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Reads the actions the tenant still has to apply, connected ones as a chain in the order of their dates. */
  getPendingChains(): Observable<PendingActionChain[]> {
    return this.httpClient
      .get<PendingActionChain[]>(`${SecurityActionService.BASE_URL}/pending`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** The child bookings of the tenant's applied spin-off with their withheld tax. */
  getSpinOffWithholding(id: number): Observable<SpinOffWithholdingRow[]> {
    return this.httpClient
      .get<SpinOffWithholdingRow[]>(`${SecurityActionService.BASE_URL}/${id}/spinoff/withholding`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Corrects the withheld tax of child bookings of the tenant's applied spin-off. */
  correctSpinOffWithholding(id: number, rows: { idTransaction: number; taxAmount: number }[]): Observable<unknown> {
    return this.httpClient
      .put(`${SecurityActionService.BASE_URL}/${id}/spinoff/withholding`, rows, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  reverseSecurityAction(id: number): Observable<any> {
    return this.httpClient
      .post(`${SecurityActionService.BASE_URL}/${id}/reverse`, null, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  createTransfer(transfer: SecurityTransfer): Observable<SecurityTransfer> {
    return this.httpClient
      .post<SecurityTransfer>(`${SecurityActionService.BASE_URL}/transfer`, transfer, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  reverseTransfer(id: number): Observable<any> {
    return this.httpClient
      .delete(`${SecurityActionService.BASE_URL}/transfer/${id}`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }
}
