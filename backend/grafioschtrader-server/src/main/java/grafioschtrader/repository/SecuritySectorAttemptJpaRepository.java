package grafioschtrader.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.SecuritySectorAttempt;
import grafioschtrader.entities.SecuritySectorAttempt.SecuritySectorAttemptKey;

/** Last attempt to obtain a composition for a security from one dataset. */
public interface SecuritySectorAttemptJpaRepository
    extends JpaRepository<SecuritySectorAttempt, SecuritySectorAttemptKey> {

  List<SecuritySectorAttempt> findByIdSecuritycurrency(Integer idSecuritycurrency);

  /** Discards diagnostics and retry dates that belong to the previous identity. */
  @Transactional
  @Modifying
  @Query("DELETE FROM SecuritySectorAttempt a WHERE a.idSecuritycurrency = ?1")
  int deleteByIdSecuritycurrency(Integer idSecuritycurrency);
}
