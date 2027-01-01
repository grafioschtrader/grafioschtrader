import { Service } from '@angular/core';
import { Observable } from 'rxjs';
import { AppSettings } from '../../shared/app.settings';
import { DeleteService } from '../../lib/datashowbase/delete.service';
import { AuthServiceWithLogout } from '../../lib/login/service/base.auth.service.with.logout';
import { GenericConnectorDef } from '../../entities/generic.connector.def';
import { GenericConnectorTestRequest, GenericConnectorTestResult } from '../model/generic-connector-test.model';
import {
  ConnectorCheckResult,
  ConnectorExample,
  ConnectorOfferPreview,
  ConnectorPeerOffers,
  ConnectorPeerUpdateResult,
  ConnectorTakeOverTexts,
  ExchangedConnector
} from '../model/generic-connector-gtnet.model';
import { ServiceEntityUpdate } from '../../lib/edit/service.entity.update';
import { catchError } from 'rxjs/operators';
import { BaseSettings } from '../../lib/base.settings';

@Service()
export class GenericConnectorDefService
  extends AuthServiceWithLogout<GenericConnectorDef>
  implements ServiceEntityUpdate<GenericConnectorDef>, DeleteService
{
  public getAllGenericConnectors(): Observable<GenericConnectorDef[]> {
    return this.httpClient
      .get<GenericConnectorDef[]>(`${BaseSettings.API_ENDPOINT}${AppSettings.GENERIC_CONNECTOR_KEY}`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  public deleteEntity(id: number): Observable<any> {
    return this.httpClient
      .delete(`${BaseSettings.API_ENDPOINT}${AppSettings.GENERIC_CONNECTOR_KEY}/${id}`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  update(entity: GenericConnectorDef): Observable<GenericConnectorDef> {
    return this.updateEntity(entity, entity.idGenericConnector, AppSettings.GENERIC_CONNECTOR_KEY);
  }

  public activateConnector(id: number): Observable<GenericConnectorDef> {
    return this.httpClient
      .post<GenericConnectorDef>(
        `${BaseSettings.API_ENDPOINT}${AppSettings.GENERIC_CONNECTOR_KEY}/activate/${id}`,
        null,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  public deactivateConnector(id: number): Observable<GenericConnectorDef> {
    return this.httpClient
      .post<GenericConnectorDef>(
        `${BaseSettings.API_ENDPOINT}${AppSettings.GENERIC_CONNECTOR_KEY}/deactivate/${id}`,
        null,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  public reloadConnectors(): Observable<void> {
    return this.httpClient
      .post<void>(`${BaseSettings.API_ENDPOINT}${AppSettings.GENERIC_CONNECTOR_KEY}/reload`, null, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  public testEndpoint(request: GenericConnectorTestRequest): Observable<GenericConnectorTestResult> {
    return this.httpClient
      .post<GenericConnectorTestResult>(
        `${BaseSettings.API_ENDPOINT}${AppSettings.GENERIC_CONNECTOR_KEY}/test`,
        request,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Shows what the GTNet peers receive when the connector is offered. */
  public getGTNetOfferPreview(id: number): Observable<ConnectorOfferPreview> {
    return this.httpClient
      .get<ConnectorOfferPreview>(
        `${BaseSettings.API_ENDPOINT}${AppSettings.GENERIC_CONNECTOR_KEY}/${id}/gtnetoffer`,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Offers a connector over GTNet or withdraws the offer.
   *
   * @param fingerprint - Of the preview the administrator has seen; null to withdraw
   */
  public changeGTNetOffer(id: number, offered: boolean, fingerprint: string | null): Observable<GenericConnectorDef> {
    return this.httpClient
      .post<GenericConnectorDef>(
        `${BaseSettings.API_ENDPOINT}${AppSettings.GENERIC_CONNECTOR_KEY}/${id}/gtnetoffer`,
        { offered, fingerprint },
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Asks the GTNet peers for the connectors they offer.
   *
   * @param shortId - Of the only connector to ask for; without it the peers are asked for all
   */
  public getConnectorsOfPeers(shortId?: string): Observable<ConnectorPeerOffers> {
    return this.httpClient
      .get<ConnectorPeerOffers>(`${BaseSettings.API_ENDPOINT}${AppSettings.GENERIC_CONNECTOR_KEY}/gtnet`, {
        ...this.getHeaders(),
        params: shortId ? { shortId } : {}
      })
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Tries an offered connector with the examples of one peer. */
  public checkConnectorOfPeer(
    connector: ExchangedConnector,
    examples: ConnectorExample[],
    idGenericConnector: number | null
  ): Observable<ConnectorCheckResult> {
    return this.httpClient
      .post<ConnectorCheckResult>(
        `${BaseSettings.API_ENDPOINT}${AppSettings.GENERIC_CONNECTOR_KEY}/gtnet/check`,
        { connector, examples, idGenericConnector },
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Takes over an offered connector as an inactive one. */
  public takeOverConnectorOfPeer(
    connector: ExchangedConnector,
    texts: ConnectorTakeOverTexts
  ): Observable<GenericConnectorDef> {
    return this.httpClient
      .post<GenericConnectorDef>(
        `${BaseSettings.API_ENDPOINT}${AppSettings.GENERIC_CONNECTOR_KEY}/gtnet`,
        { connector, ...texts },
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Updates an own connector with an offered one. */
  public updateWithConnectorOfPeer(
    idGenericConnector: number,
    connector: ExchangedConnector,
    ownFingerprint: string | null
  ): Observable<ConnectorPeerUpdateResult> {
    return this.httpClient
      .put<ConnectorPeerUpdateResult>(
        `${BaseSettings.API_ENDPOINT}${AppSettings.GENERIC_CONNECTOR_KEY}/gtnet/${idGenericConnector}`,
        { connector, ownFingerprint },
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }
}
