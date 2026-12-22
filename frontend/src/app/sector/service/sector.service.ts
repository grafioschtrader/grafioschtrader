import { Service } from '@angular/core';
import { Observable, Subject, tap } from 'rxjs';
import { catchError } from 'rxjs/operators';

import { BaseSettings } from '../../lib/base.settings';
import type { ValueKeyHtmlSelectOptions } from '../../lib/dynamic-form/models/value.key.html.select.options';
import { UploadServiceFunction } from '../../lib/generaldialog/model/file.upload.param';
import { AuthServiceWithLogout } from '../../lib/login/service/base.auth.service.with.logout';
import { AppSettings } from '../../shared/app.settings';
import type {
  MarketClassOverview,
  MarketClassRow,
  SectorCompanyIssue,
  SectorConflict,
  SectorMapping,
  SectorMappingOverview,
  SectorReplicationCandidate
} from '../model/sector.admin';
import type {
  SectorCommodityDistributionEntry,
  SectorDistributionEntry,
  SectorPanel,
  SectorProxyCandidate
} from '../model/sector.panel';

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

  /** Existing issuers available for assignment to this bond. */
  getBondIssuers(id: number): Observable<ValueKeyHtmlSelectOptions[]> {
    return this.httpClient
      .get<ValueKeyHtmlSelectOptions[]>(`${this.base}/${id}/bondissuers`, { headers: this.prepareHeaders() })
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Assign an existing issuer or a new name, or withdraw the choice by clearing both. */
  setBondIssuer(id: number, idBondIssuer: number | null, name: string | null): Observable<SectorPanel> {
    return this.putPanel(id, 'bondissuer', { idBondIssuer, name });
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

  saveDistribution(
    id: number,
    distribution: { weights?: Record<string, number>; entries?: SectorDistributionEntry[] },
    reason: string
  ): Observable<SectorPanel> {
    return this.putPanel(id, 'distribution', { ...distribution, reason });
  }

  saveCommodityDistribution(
    id: number,
    entries: SectorCommodityDistributionEntry[],
    reason: string
  ): Observable<SectorPanel> {
    return this.putPanel(id, 'commoditydistribution', { entries, reason });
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

  private readonly marketClassChanges = new Subject<void>();
  readonly marketClassChanged$ = this.marketClassChanges.asObservable();

  getMarketClasses(): Observable<MarketClassOverview> {
    return this.httpClient
      .get<MarketClassOverview>(this.base + '/admin/marketclass', { headers: this.prepareHeaders() })
      .pipe(catchError(this.handleError.bind(this)));
  }

  saveMarketClass(countryCode: string, marketClass: MarketClassRow['marketClass']): Observable<void> {
    return this.httpClient
      .put<void>(this.base + '/admin/marketclass/' + countryCode, { marketClass }, { headers: this.prepareHeaders() })
      .pipe(
        tap(() => this.marketClassChanges.next()),
        catchError(this.handleError.bind(this))
      );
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

  /**
   * Sets, splits or withdraws the company grouping of an equity issue.
   *
   * @param idEquityIssue - Issue to group
   * @param companyKey - Key shared with the other share classes; null to split or to withdraw
   * @param split - Keep the issue apart from every group
   * @param reason - Required for a key and for a split
   * @returns The conflicts as they stand afterwards
   */
  saveCompanyKey(
    idEquityIssue: number,
    companyKey: string | null,
    split: boolean,
    reason: string | null
  ): Observable<SectorConflict[]> {
    return this.httpClient
      .put<SectorConflict[]>(
        `${this.base}/admin/issue/${idEquityIssue}/companykey`,
        { companyKey, split, reason },
        { headers: this.prepareHeaders() }
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Apply the same company decision to a bond issuer. Only the company search needs to be refreshed. */
  saveBondCompanyKey(id: number, companyKey: string | null, split: boolean, reason: string | null): Observable<void> {
    return this.httpClient
      .put<void>(
        `${this.base}/admin/bondissuer/${id}/companykey`,
        { companyKey, split, reason },
        { headers: this.prepareHeaders() }
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Retries a merge blocked by conflicting manual decisions, after one of them was withdrawn.
   *
   * @param idEquityIssue - One of the issues of the blocked merge
   * @returns The conflicts as they stand afterwards
   */
  retryMerge(idEquityIssue: number): Observable<SectorConflict[]> {
    return this.httpClient
      .post<SectorConflict[]>(`${this.base}/admin/issue/${idEquityIssue}/retrymerge`, null, {
        headers: this.prepareHeaders()
      })
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Searches equities and bond issuers by ISIN, issuer key, company key or part of their name.
   *
   * @param query - At least two characters
   * @returns Up to 50 hits per directory plus the matching companies' shares and issuers
   */
  searchCompanyIssues(query: string): Observable<SectorCompanyIssue[]> {
    return this.httpClient
      .get<SectorCompanyIssue[]>(`${this.base}/admin/company`, {
        headers: this.prepareHeaders(),
        params: { query }
      })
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
