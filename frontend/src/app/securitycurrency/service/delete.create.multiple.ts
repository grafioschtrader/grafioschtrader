import { Observable } from 'rxjs';

export interface DeleteCreateMultiple<T> {
  /**
   * Replaces all rows of a security.
   *
   * @param idSecuritycurrency - The security
   * @param securitysplits - The wanted rows
   * @param noteRequest - Note for the owner when the change is only proposed
   * @param storedRows - The rows as the editor has read them; a service may refuse the change when they are outdated
   */
  deleteAndCreateMultiple(
    idSecuritycurrency: number,
    securitysplits: T[],
    noteRequest: string,
    storedRows: T[]
  ): Observable<T[]>;
}
