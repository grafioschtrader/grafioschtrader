package grafioschtrader.repository;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import grafioschtrader.entities.SecuritySectorProfile;

/** Last published sector distribution of a security. */
public interface SecuritySectorProfileJpaRepository extends JpaRepository<SecuritySectorProfile, Integer> {

  /** Named query SecuritySectorProfile.findByIssueOrHolding. A change affects both direct and indirect positions. */
  @Query(nativeQuery = true)
  List<SecuritySectorProfile> findByIssueOrHolding(Integer idEquityIssue);

  List<SecuritySectorProfile> findByIdCompositionSecuritycurrencyIn(Collection<Integer> targets);
}
