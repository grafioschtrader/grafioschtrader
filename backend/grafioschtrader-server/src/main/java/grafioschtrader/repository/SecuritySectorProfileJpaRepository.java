package grafioschtrader.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import grafioschtrader.entities.SecuritySectorProfile;
import jakarta.persistence.LockModeType;

/** Last published sector distribution of a security. */
public interface SecuritySectorProfileJpaRepository extends JpaRepository<SecuritySectorProfile, Integer> {

  /** Serialises publication with security edits and manual decisions on the same instrument. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT p FROM SecuritySectorProfile p WHERE p.idSecuritycurrency = ?1")
  Optional<SecuritySectorProfile> findForUpdate(Integer idSecuritycurrency);

  /** Pending work survives an interruption between the issue transaction and the profile transactions. */
  @Query("SELECT p.idSecuritycurrency FROM SecuritySectorProfile p WHERE p.recomputePending = true "
      + "AND p.idCompositionSecuritycurrency IS NULL ORDER BY p.idSecuritycurrency")
  List<Integer> findPendingIds();

  /** Named query SecuritySectorProfile.findByIssueOrHolding. A change affects both direct and indirect positions. */
  @Query(nativeQuery = true)
  List<SecuritySectorProfile> findByIssueOrHolding(Integer idEquityIssue);

  List<SecuritySectorProfile> findByIdCompositionSecuritycurrencyIn(Collection<Integer> targets);
}
