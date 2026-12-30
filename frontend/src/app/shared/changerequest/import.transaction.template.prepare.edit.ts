import { CallParam } from '../maintree/types/dialog.visible';
import { ImportTransactionPlatform } from '../../entities/import.transaction.platform';
import { ImportTransactionTemplate } from '../../entities/import.transaction.template';
import { ImportTransactionPlatformService } from '../../imptranstemplate/service/import.transaction.platform.service';
import { Observable } from 'rxjs';
import { map } from 'rxjs/operators';
import { BasePrepareEdit } from '../../lib/proposechange/component/base.prepare.edit';
import { EntityMapping, PrepareCallParam } from '../../lib/proposechange/component/general.entity.prepare.edit';

/**
 * Preparation handler for ImportTransactionTemplate entities in the propose change workflow. The rights on a template
 * follow from its template group, therefore the group is loaded and passed to the dialog as parent object.
 */
export class ImportTransactionTemplatePrepareEdit
  extends BasePrepareEdit<ImportTransactionTemplate>
  implements PrepareCallParam<ImportTransactionTemplate>
{
  /**
   * Creates an import transaction template preparation handler.
   *
   * @param importTransactionPlatformService - Service for loading the template groups
   */
  constructor(private importTransactionPlatformService: ImportTransactionPlatformService) {
    super();
  }

  /**
   * Prepares an import transaction template for editing by loading its template group. If the group no longer exists,
   * the dialog stays closed.
   *
   * @param entity - The import transaction template to prepare for editing
   * @param entityMapping - Container for dialog state and parameters to be populated
   * @returns Observable that completes when the template group is loaded
   */
  prepareForEditEntity(entity: ImportTransactionTemplate, entityMapping: EntityMapping): Observable<void> {
    return this.importTransactionPlatformService.getAllImportTransactionPlatforms().pipe(
      map((platforms: ImportTransactionPlatform[]) => {
        const platform = platforms.find((p) => p.idTransactionImportPlatform === entity.idTransactionImportPlatform);
        entityMapping.callParam = new CallParam(platform ?? null, entity);
        entityMapping.visibleDialog = !!platform;
      })
    );
  }
}
