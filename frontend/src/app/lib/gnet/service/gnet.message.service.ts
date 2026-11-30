import { AuthServiceWithLogout } from '../../login/service/base.auth.service.with.logout';
import { ServiceEntityUpdate } from '../../edit/service.entity.update';
import { GNetMessage } from '../model/gnet.message';
import { Observable } from 'rxjs/internal/Observable';
import { catchError } from 'rxjs/operators';
import { Service } from '@angular/core';
import { ClassDescriptorInputAndShow } from '../../dynamicfield/field.descriptor.input.and.show';
import { BaseSettings } from '../../base.settings';

@Service()
export class GNetMessageService extends AuthServiceWithLogout<GNetMessage> implements ServiceEntityUpdate<GNetMessage> {
  getAllFormDefinitionsWithClass(): Observable<{ [type: string]: ClassDescriptorInputAndShow }> {
    return this.httpClient
      .get<{ [type: string]: ClassDescriptorInputAndShow }>(
        `${BaseSettings.API_ENDPOINT}${BaseSettings.GT_NET_MESSAGE_KEY}` + `/msgformdefinition`,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  update(gnetMessage: GNetMessage): Observable<GNetMessage> {
    return this.updateEntity(gnetMessage, gnetMessage.idGNetMessage, BaseSettings.GT_NET_MESSAGE_KEY);
  }

  markAsRead(idGNetMessage: number): Observable<void> {
    return this.httpClient
      .patch<void>(
        `${BaseSettings.API_ENDPOINT}${BaseSettings.GT_NET_MESSAGE_KEY}/${idGNetMessage}/markasread`,
        null,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  deleteEntity(gnetMessage: number): Observable<any> {
    return this.httpClient
      .delete(`${BaseSettings.API_ENDPOINT}${BaseSettings.GT_NET_MESSAGE_KEY}/${gnetMessage}`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Retrieves all admin-only messages. Requires ROLE_ADMIN.
   */
  getAdminMessages(): Observable<GNetMessage[]> {
    return this.httpClient
      .get<GNetMessage[]>(`${BaseSettings.API_ENDPOINT}${BaseSettings.GT_NET_MESSAGE_KEY}/admin`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Retrieves counts of admin-only messages grouped by idGNet. Requires ROLE_ADMIN.
   */
  getAdminMessageCounts(): Observable<{ [idGNet: number]: number }> {
    return this.httpClient
      .get<{ [idGNet: number]: number }>(
        `${BaseSettings.API_ENDPOINT}${BaseSettings.GT_NET_MESSAGE_KEY}/admin/count`,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }
}
