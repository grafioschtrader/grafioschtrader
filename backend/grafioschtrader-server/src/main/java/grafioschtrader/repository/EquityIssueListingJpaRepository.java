package grafioschtrader.repository;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import grafioschtrader.entities.EquityIssueListing;
import grafioschtrader.entities.EquityIssueListing.EquityIssueListingKey;

/** Exchange and symbol identifying one equity issue. */
public interface EquityIssueListingJpaRepository extends JpaRepository<EquityIssueListing, EquityIssueListingKey> {

  List<EquityIssueListing> findByIdEquityIssue(Integer idEquityIssue);

  List<EquityIssueListing> findByIdEquityIssueInAndBlockedFalse(Collection<Integer> issueIds);

  /**
   * @param issueIds issues shown in the conflict list
   * @return their listings blocked until an administrator has checked the identity
   */
  List<EquityIssueListing> findByIdEquityIssueInAndBlockedTrue(Collection<Integer> issueIds);
}
