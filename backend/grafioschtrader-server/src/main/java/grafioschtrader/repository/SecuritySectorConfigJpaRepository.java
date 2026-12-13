package grafioschtrader.repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.SecuritySectorConfig;
import jakarta.persistence.LockModeType;

/** Replication, proxy and issuer decisions for a security. */
public interface SecuritySectorConfigJpaRepository extends JpaRepository<SecuritySectorConfig, Integer> {

  /** Serialises publication with security edits and manual decisions on the same instrument. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT p FROM SecuritySectorConfig p WHERE p.idSecuritycurrency = ?1")
  Optional<SecuritySectorConfig> findForUpdate(Integer idSecuritycurrency);

  /** Direct dependants, including those waiting for a first publication of the target. */
  List<SecuritySectorConfig> findByIdProxySecuritycurrencyIn(Collection<Integer> targets);

  /**
   * Named query SecuritySectorConfig.requestMappingRefresh. A corrected asset class or exchange requires the original
   * file again, since unidentified positions have no stored holding.
   */
  @Transactional
  @Modifying
  @Query(nativeQuery = true)
  int requestMappingRefresh(byte source, String dataset, String key, LocalDateTime requestedTime);
}
