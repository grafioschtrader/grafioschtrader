package grafioschtrader.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import grafioschtrader.entities.SecuritySectorProfile;

/** Last published sector distribution of a security. */
public interface SecuritySectorProfileJpaRepository extends JpaRepository<SecuritySectorProfile, Integer> {
}
