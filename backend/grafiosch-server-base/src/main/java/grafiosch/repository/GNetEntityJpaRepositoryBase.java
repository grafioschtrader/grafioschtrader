package grafiosch.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.repository.NoRepositoryBean;

import grafiosch.entities.GNetEntity;

/**
 * Base repository interface for GNetEntity CRUD operations.
 *
 * Provides common query methods for managing GNetEntity configurations. These entities represent data type
 * configurations (e.g., LAST_PRICE, HISTORICAL_PRICES) for specific GTNet connections.
 *
 * <p>
 * Application modules should extend this interface to add application-specific queries.
 * </p>
 */
@NoRepositoryBean
public interface GNetEntityJpaRepositoryBase extends JpaRepository<GNetEntity, Integer> {

  /**
   * Finds all entity configurations for a specific GTNet domain.
   *
   * @param idGNet the GTNet identifier
   * @return list of GNetEntity entries for the specified GTNet
   */
  List<GNetEntity> findByIdGNet(Integer idGNet);

  /**
   * Finds a specific entity configuration by GTNet and entity kind.
   *
   * @param idGNet     the GTNet identifier
   * @param entityKind the entity kind byte value (e.g., 0=LAST_PRICE, 1=HISTORICAL_PRICES)
   * @return Optional containing the matching GNetEntity, or empty if not found
   */
  Optional<GNetEntity> findByIdGNetAndEntityKind(Integer idGNet, byte entityKind);
}
