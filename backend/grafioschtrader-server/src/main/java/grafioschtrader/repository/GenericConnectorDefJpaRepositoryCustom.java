package grafioschtrader.repository;

import java.util.Optional;

import grafiosch.repository.BaseRepositoryCustom;
import grafioschtrader.entities.GenericConnectorDef;

public interface GenericConnectorDefJpaRepositoryCustom extends BaseRepositoryCustom<GenericConnectorDef> {

  /**
   * Locks a definition and reads it with all its parts as they are after the lock, even if the persistence context
   * already contained an earlier state. Refreshing it would leave its field mappings as they were. Needs a transaction.
   *
   * @param idGenericConnector the definition
   * @return the managed definition, empty when there is none
   */
  Optional<GenericConnectorDef> findLocked(Integer idGenericConnector);
}
