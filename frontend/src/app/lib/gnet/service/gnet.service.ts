import { Service } from '@angular/core';
import { HttpResponse } from '@angular/common/http';
import { AuthServiceWithLogout } from '../../login/service/base.auth.service.with.logout';
import { GNet, GNetMaintenanceWindow, GNetWithMessages, MsgRequest } from '../model/gnet';
import { GNetMessage } from '../model/gnet.message';
import { MultiTargetMsgRequest } from '../model/multi-target-msg-request';
import { ServiceEntityUpdate } from '../../edit/service.entity.update';
import { Observable } from 'rxjs/internal/Observable';
import { lastValueFrom } from 'rxjs';
import { catchError } from 'rxjs/operators';
import { BaseSettings } from '../../base.settings';
import { GNetMessageAttemptView } from '../model/gnet-message-attempt';

@Service()
export class GNetService extends AuthServiceWithLogout<GNet> implements ServiceEntityUpdate<GNet> {
  getAllGNetsWithMessages(): Observable<GNetWithMessages> {
    return this.httpClient
      .get<GNetWithMessages>(
        `${BaseSettings.API_ENDPOINT}${BaseSettings.GT_NET_KEY}` + `/gtnetwithmessage`,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  submitMsg(msgRequest: MsgRequest): Observable<GNetWithMessages> {
    return this.httpClient
      .post<GNetWithMessages>(
        `${BaseSettings.API_ENDPOINT}${BaseSettings.GT_NET_KEY}/submitmsg`,
        msgRequest,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Triggers an immediate online-status check for a single GTNet peer.
   * The backend pings the peer (if the outbound handshake is complete) and returns
   * the updated GTNet entry so the caller can refresh the row in place.
   *
   * @param idGNet the ID of the remote GTNet entry to probe
   * @returns the updated GTNet entry
   */
  checkPeerStatus(idGNet: number): Observable<GNet> {
    return this.httpClient
      .post<GNet>(
        `${BaseSettings.API_ENDPOINT}${BaseSettings.GT_NET_KEY}/${idGNet}/checkstatus`,
        null,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Sends an admin message to multiple selected targets via background delivery.
   * Creates one message and queues delivery to all selected targets.
   *
   * @param multiTargetMsgRequest the request containing list of target IDs and message
   * @returns the updated GNetWithMessages for UI refresh
   */
  submitMsgToMultiple(multiTargetMsgRequest: MultiTargetMsgRequest): Observable<GNetWithMessages> {
    return this.httpClient
      .post<GNetWithMessages>(
        `${BaseSettings.API_ENDPOINT}${BaseSettings.GT_NET_KEY}/submitmsgmulti`,
        multiTargetMsgRequest,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Fetches messages for a specific GTNet domain (lazy loading).
   * Used when expanding a row in the GTNet setup table.
   *
   * @param idGNet the GTNet domain ID
   * @returns list of messages ordered by timestamp descending
   */
  getMessagesByIdGNet(idGNet: number): Observable<GNetMessage[]> {
    return this.httpClient
      .get<GNetMessage[]>(
        `${BaseSettings.API_ENDPOINT}${BaseSettings.GT_NET_KEY}` + `/messages/${idGNet}`,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Loads the announced maintenance windows of one GTNet domain. Called when the maintenance panel of the expanded
   * row is opened; the counts that drive the panel header already come with {@link getAllGNetsWithMessages}.
   *
   * @param idGNet the GTNet domain ID
   * @returns the announced windows, most recent first
   */
  getMaintenanceWindowsByIdGNet(idGNet: number): Observable<GNetMaintenanceWindow[]> {
    return this.httpClient
      .get<GNetMaintenanceWindow[]>(
        `${BaseSettings.API_ENDPOINT}${BaseSettings.GT_NET_KEY}` + `/maintenancewindows/${idGNet}`,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Loads administrator-visible delivery outcomes for messages stored under one GTNet entry. */
  getMessageAttemptsByIdGNet(idGNet: number): Observable<GNetMessageAttemptView[]> {
    return this.httpClient
      .get<GNetMessageAttemptView[]>(
        `${BaseSettings.API_ENDPOINT}${BaseSettings.GT_NET_KEY}` + `/messageattempts/${idGNet}`,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  update(gnet: GNet): Observable<GNet> {
    return this.updateEntity(gnet, gnet.idGNet, BaseSettings.GT_NET_KEY);
  }

  /**
   * Discards the tokens this instance shares with one peer, so that the peer may complete a first handshake again.
   * Needed when the peer lost its own copy of the tokens - a rebuilt database, a restored backup, a migrated
   * instance - because its handshake is otherwise refused with HANDSHAKE_ALREADY_ESTABLISHED. The peer entry, its
   * messages and its settings are kept.
   *
   * @param idGNet the ID of the remote GTNet entry whose handshake is reset
   * @returns every GTNet entry with its messages, so the table can be refreshed
   */
  resetHandshake(idGNet: number): Observable<GNetWithMessages> {
    return this.httpClient
      .post<GNetWithMessages>(
        `${BaseSettings.API_ENDPOINT}${BaseSettings.GT_NET_KEY}/${idGNet}/resethandshake`,
        null,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  deleteEntity(idGNet: number): Observable<any> {
    return this.httpClient
      .delete(`${BaseSettings.API_ENDPOINT}${BaseSettings.GT_NET_KEY}/${idGNet}`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Deletes a batch of GTNet messages along with their cascade-deleted responses.
   *
   * @param idGNetMessageList the IDs of the messages to delete
   * @returns Observable that completes when deletion is successful
   */
  deleteMessageBatch(idGNetMessageList: number[]): Observable<void> {
    return this.httpClient
      .post<void>(
        `${BaseSettings.API_ENDPOINT}${BaseSettings.GT_NET_KEY}/deletemessagebatch`,
        idGNetMessageList,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Downloads the GTNet tables as an SQL file.
   *
   * @returns the response, whose body is the file and whose Content-Disposition header names it after the own domain
   */
  async exportGNetData(): Promise<HttpResponse<Blob>> {
    const response$ = this.httpClient.get<Blob>(`${BaseSettings.API_ENDPOINT}gtnetdataexport/export`, {
      headers: this.prepareHeaders('text/plain'),
      observe: 'response',
      responseType: 'blob' as 'json'
    });
    return await lastValueFrom(response$);
  }

  importGNetData(formData: FormData): Observable<any> {
    const options: any = this.getMultipartHeaders();
    options.responseType = 'text';
    return this.httpClient
      .post(`${BaseSettings.API_ENDPOINT}gtnetdataexport/import`, formData, options)
      .pipe(catchError(this.handleError.bind(this)));
  }
}
