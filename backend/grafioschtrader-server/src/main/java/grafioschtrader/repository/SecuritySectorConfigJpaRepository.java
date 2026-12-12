package grafioschtrader.repository;

import java.time.LocalDateTime;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.SecuritySectorConfig;

/** Replication, proxy and issuer decisions for a security. */
public interface SecuritySectorConfigJpaRepository extends JpaRepository<SecuritySectorConfig, Integer> {

  /**
   * Named query SecuritySectorConfig.requestMappingRefresh. A corrected asset class or exchange requires the original
   * file again, since unidentified positions have no stored holding.
   */
  @Transactional
  @Modifying
  @Query(nativeQuery = true)
  int requestMappingRefresh(byte source, String dataset, String key, LocalDateTime requestedTime);
}
