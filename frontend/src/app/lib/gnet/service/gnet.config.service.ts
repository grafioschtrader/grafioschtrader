import { Service } from '@angular/core';
import { AuthServiceWithLogout } from '../../login/service/base.auth.service.with.logout';
import { GNetConfig } from '../model/gnet';
import { ServiceEntityUpdate } from '../../edit/service.entity.update';
import { Observable } from 'rxjs/internal/Observable';
import { BaseSettings } from '../../base.settings';

/**
 * Service for managing GNetConfig entities (connection-level configuration).
 * Only update operations are supported - entities are created by the system during handshake.
 */
@Service()
export class GNetConfigService extends AuthServiceWithLogout<GNetConfig> implements ServiceEntityUpdate<GNetConfig> {
  update(entity: GNetConfig): Observable<GNetConfig> {
    return this.updateEntity(entity, entity.idGNet, BaseSettings.GT_NET_CONFIG_KEY);
  }
}
