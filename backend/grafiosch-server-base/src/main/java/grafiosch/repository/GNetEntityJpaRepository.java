package grafiosch.repository;

import java.util.List;

import org.springframework.data.jpa.repository.Query;

import grafiosch.entities.GNetEntity;

/**
 * Repository for managing GNetEntity configurations in Grafioschtrader.
 *
 * Extends the base repository with trading-specific query methods for GNetEntity access patterns like finding entities
 * that accept specific request types.
 *
 * @see GNetEntityJpaRepositoryBase for base query methods
 */
public interface GNetEntityJpaRepository extends GNetEntityJpaRepositoryBase {

  /**
   * Finds all entity configurations that accept requests for a specific entity kind.
   *
   * This method is specific to Grafioschtrader's trading functionality where entities can be configured to accept or
   * reject different types of data exchange requests. "Accepting" means acceptRequest > 0 (AC_OPEN or AC_PUSH_OPEN).
   *
   * @param entityKind the entity kind byte value (0=LAST_PRICE, 1=HISTORICAL_PRICES, etc.)
   * @return list of GNetEntity entries that accept requests for the specified kind
   */
  @Query("SELECT g FROM GNetEntity g WHERE g.entityKind = ?1 AND g.acceptRequest > 0")
  List<GNetEntity> findByEntityKindAndAccepting(byte entityKind);
}
