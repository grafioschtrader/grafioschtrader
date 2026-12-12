package grafioschtrader.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import grafioschtrader.entities.SecuritySectorAttempt;
import grafioschtrader.entities.SecuritySectorAttempt.SecuritySectorAttemptKey;

/** Last attempt to obtain a composition for a security from one dataset. */
public interface SecuritySectorAttemptJpaRepository
    extends JpaRepository<SecuritySectorAttempt, SecuritySectorAttemptKey> {

  List<SecuritySectorAttempt> findByIdSecuritycurrency(Integer idSecuritycurrency);
}
