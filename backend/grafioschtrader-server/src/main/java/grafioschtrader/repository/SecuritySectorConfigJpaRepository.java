package grafioschtrader.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import grafioschtrader.entities.SecuritySectorConfig;

/** Replication, proxy and issuer decisions for a security. */
public interface SecuritySectorConfigJpaRepository extends JpaRepository<SecuritySectorConfig, Integer> {
}
