package grafiosch.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import grafiosch.entities.GNetConfigEntity;
import grafiosch.rest.UpdateCreateJpaRepository;

/**
 * Repository for managing GNetConfigEntity configurations.
 *
 * GNetConfigEntity stores entity-specific exchange configuration for a GTNet connection. Each GNetEntity can have one
 * GNetConfigEntity containing exchange settings, logging preferences, and consumer usage priority. The primary key is
 * shared with GNetEntity (id_g_net_entity).
 *
 * Only useDetailLog and consumerUsage fields can be updated by the administrator. The entity is created automatically
 * when an exchange request is accepted (GT_NET_UPDATE_SERVERLIST_ACCEPT_S).
 */
public interface GNetConfigEntityJpaRepository extends JpaRepository<GNetConfigEntity, Integer>,
    GNetConfigEntityJpaRepositoryCustom, UpdateCreateJpaRepository<GNetConfigEntity> {

  /**
   * Finds the configuration entity for a specific GNetEntity. Since id_g_net_entity is the primary key, this is
   * equivalent to findById().
   *
   * @param idGNetEntity the GNetEntity identifier (also the primary key)
   * @return Optional containing the matching GNetConfigEntity, or empty if not found
   */
  Optional<GNetConfigEntity> findByIdGNetEntity(Integer idGNetEntity);
}
