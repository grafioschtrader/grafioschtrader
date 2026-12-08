import { Service } from '@angular/core';
import { Observable, catchError } from 'rxjs';
import { BaseSettings } from '../../base.settings';
import { DeleteService } from '../../datashowbase/delete.service';
import { AuthServiceWithLogout } from '../../login/service/base.auth.service.with.logout';
import { WebPushDevice } from '../model/web-push-device';

/** The devices of the signed-in user that receive Web Push notifications (`/api/webpush/subscription`). */
@Service()
export class WebPushDeviceService extends AuthServiceWithLogout<WebPushDevice> implements DeleteService {
  public static readonly WEB_PUSH_SUBSCRIPTION = 'WebPushSubscription';
  private readonly endpoint = BaseSettings.API_ENDPOINT + 'webpush/subscription';

  getAll(): Observable<WebPushDevice[]> {
    return this.httpClient
      .get<WebPushDevice[]>(this.endpoint, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  update(id: number, deviceName: string, fullContent: boolean): Observable<WebPushDevice> {
    return this.httpClient
      .put<WebPushDevice>(`${this.endpoint}/${id}`, { deviceName, fullContent }, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  deleteEntity(id: number | string): Observable<void> {
    return this.httpClient
      .delete<void>(`${this.endpoint}/${id}`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }
}
