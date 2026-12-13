import { Service } from '@angular/core';
import { Observable } from 'rxjs';
import { catchError } from 'rxjs/operators';

import { BaseSettings } from '../../lib/base.settings';
import { UploadServiceFunction } from '../../lib/generaldialog/model/file.upload.param';
import { AuthServiceWithLogout } from '../../lib/login/service/base.auth.service.with.logout';
import { AppSettings } from '../../shared/app.settings';
import type {
  SectorConflict,
  SectorMapping,
  SectorMappingOverview,
  SectorReplicationCandidate
} from '../model/sector.admin';
import type { SectorPanel, SectorProxyCandidate } from '../model/sector.panel';

/**
 * REST access to the sector panel of a security and to the administration views of the sector classification. Every
 * write of the panel answers with the panel as it stands afterwards.
 */
@Service()
export class SectorService extends AuthServiceWithLogout<SectorPanel> implements UploadServiceFunction {
  private readonly base = `${BaseSettings.API_ENDPOINT}${AppSettings.SECTOR_KEY}`;

  getPanel(idSecuritycurrency: number): Observable<SectorPanel> {
    return this.httpClient
      .get<SectorPanel>(`${this.base}/${idSecuritycurrency}`, { headers: this.prepareHeaders() })
      .pipe(catchError(this.handleError.bind(this)));
  }

  getProxyCandidates(idSecuritycurrency: number): Observable<SectorProxyCandidate[]> {
    return this.httpClient
      .get<SectorProxyCandidate[]>(`${this.base}/${idSecuritycurrency}/proxycandidates`, {
        headers: this.prepareHeaders()
      })
      .pipe(catchError(this.handleError.bind(this)));
  }

  setIssuerReference(id: number, issuerSource: string | null, issuerRef: string | null): Observable<SectorPanel> {
    return this.putPanel(id, 'issuerreference', { issuerSource, issuerRef });
  }

  setReplication(id: number, replication: string, aggregateSource: string | null): Observable<SectorPanel> {
    return this.putPanel(id, 'replication', { replication, aggregateSource });
  }

  setProxy(id: number, idProxySecuritycurrency: number | null): Observable<SectorPanel> {
    return this.putPanel(id, 'proxy', { idProxySecuritycurrency });
  }

  saveDistribution(id: number, weights: Record<string, number>, reason: string): Observable<SectorPanel> {
    return this.putPanel(id, 'distribution', { weights, reason });
  }

  saveEquitySector(id: number, sector: string | null, reason: string): Observable<SectorPanel> {
    return this.putPanel(id, 'equitysector', { sector, reason });
  }

  refreshNow(id: number): Observable<SectorPanel> {
    return this.postPanel(id, 'refresh');
  }

  confirmManualProfile(id: number): Observable<SectorPanel> {
    return this.postPanel(id, 'confirm');
  }

  removeManualProfile(id: number): Observable<SectorPanel> {
    return this.httpClient
      .delete<SectorPanel>(`${this.base}/${id}/manualprofile`, { headers: this.prepareHeaders() })
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Uploads a holdings file; the form data carries the file and the reason. */
  uploadFiles(idSecuritycurrency: number, formData: FormData): Observable<SectorPanel> {
    return this.httpClient
      .post<SectorPanel>(`${this.base}/${idSecuritycurrency}/holdingsfile`, formData, this.getMultipartHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  getMappingOverview(): Observable<SectorMappingOverview> {
    return this.httpClient
      .get<SectorMappingOverview>(`${this.base}/admin/mapping`, { headers: this.prepareHeaders() })
      .pipe(catchError(this.handleError.bind(this)));
  }

  saveMapping(mapping: SectorMapping): Observable<SectorMapping> {
    return this.httpClient
      .put<SectorMapping>(`${this.base}/admin/mapping`, mapping, { headers: this.prepareHeaders() })
      .pipe(catchError(this.handleError.bind(this)));
  }

  getConflicts(): Observable<SectorConflict[]> {
    return this.httpClient
      .get<SectorConflict[]>(`${this.base}/admin/conflict`, { headers: this.prepareHeaders() })
      .pipe(catchError(this.handleError.bind(this)));
  }

  saveIssueSector(idEquityIssue: number, sector: string | null, reason: string): Observable<SectorConflict[]> {
    return this.httpClient
      .put<SectorConflict[]>(
        `${this.base}/admin/issue/${idEquityIssue}/sector`,
        { sector, reason },
        { headers: this.prepareHeaders() }
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  getReplicationCandidates(): Observable<SectorReplicationCandidate[]> {
    return this.httpClient
      .get<SectorReplicationCandidate[]>(`${this.base}/admin/replication`, { headers: this.prepareHeaders() })
      .pipe(catchError(this.handleError.bind(this)));
  }

  private putPanel(id: number, action: string, body: object): Observable<SectorPanel> {
    return this.httpClient
      .put<SectorPanel>(`${this.base}/${id}/${action}`, body, { headers: this.prepareHeaders() })
      .pipe(catchError(this.handleError.bind(this)));
  }

  private postPanel(id: number, action: string): Observable<SectorPanel> {
    return this.httpClient
      .post<SectorPanel>(`${this.base}/${id}/${action}`, null, { headers: this.prepareHeaders() })
      .pipe(catchError(this.handleError.bind(this)));
  }
}
