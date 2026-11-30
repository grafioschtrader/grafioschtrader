import { Service } from '@angular/core';
import { AuthServiceWithLogout } from '../../login/service/base.auth.service.with.logout';
import { GNetConfigEntity } from '../model/gnet';
import { ServiceEntityUpdate } from '../../edit/service.entity.update';
import { Observable } from 'rxjs/internal/Observable';
import { BaseSettings } from '../../base.settings';

/**
 * Service for managing GNetConfigEntity.
 * Only update operations are supported - entities are created by the system
 * when exchange requests are accepted.
 */
@Service()
export class GNetConfigEntityService
  extends AuthServiceWithLogout<GNetConfigEntity>
  implements ServiceEntityUpdate<GNetConfigEntity>
{
  /**
   * Updates a GNetConfigEntity. Only useDetailLog and consumerUsage can be modified.
   */
  update(entity: GNetConfigEntity): Observable<GNetConfigEntity> {
    return this.updateEntity(entity, entity.idGNetEntity, BaseSettings.GT_NET_CONFIG_ENTITY_KEY);
  }
}
