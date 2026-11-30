import { HttpParams, HttpResourceRequest } from '@angular/common/http';
import { Service } from '@angular/core';
import { Observable } from 'rxjs';
import { catchError } from 'rxjs/operators';
import { BaseSettings } from '../../base.settings';
import { AuthServiceWithLogout } from '../../login/service/base.auth.service.with.logout';
import { GNetExchangeLogTree } from '../model/gnet-exchange-log';

/**
 * Service for GTNet exchange log operations.
 */
@Service()
export class GNetExchangeLogService extends AuthServiceWithLogout<GNetExchangeLogTree> {
  getAllExchangeLogTreesRequest(entityKind: string) {
    return {
      url: `${BaseSettings.API_ENDPOINT}gtnetexchangelog/trees`,
      headers: this.prepareHeaders(),
      params: new HttpParams().set('entityKind', entityKind)
    } satisfies HttpResourceRequest;
  }

  /**
   * Gets the exchange log tree for a specific GTNet and entity kind.
   *
   * @param idGNet the GTNet identifier
   * @param entityKind the entity kind (LAST_PRICE, HISTORICAL_PRICES, or SECURITY_METADATA)
   */
  getExchangeLogTree(idGNet: number, entityKind: string): Observable<GNetExchangeLogTree> {
    const params = new HttpParams().set('entityKind', entityKind);
    return this.httpClient
      .get<GNetExchangeLogTree>(`${BaseSettings.API_ENDPOINT}gtnetexchangelog/tree/${idGNet}`, {
        ...this.getHeaders(),
        params
      })
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Gets all exchange log trees for GTNet peers that have communication enabled for the specified entity kind.
   *
   * @param entityKind the entity kind (LAST_PRICE, HISTORICAL_PRICES, or SECURITY_METADATA)
   */
  getAllExchangeLogTrees(entityKind: string): Observable<GNetExchangeLogTree[]> {
    const { url, ...options } = this.getAllExchangeLogTreesRequest(entityKind);
    return this.httpClient.get<GNetExchangeLogTree[]>(url, options).pipe(catchError(this.handleError.bind(this)));
  }
}
