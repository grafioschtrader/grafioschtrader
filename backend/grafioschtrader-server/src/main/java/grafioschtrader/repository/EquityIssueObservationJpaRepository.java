package grafioschtrader.repository;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import grafioschtrader.entities.EquityIssueObservation;
import grafioschtrader.entities.EquityIssueObservation.EquityIssueObservationKey;

/** Last classification attempt for an equity issue by source and dataset. */
public interface EquityIssueObservationJpaRepository
    extends JpaRepository<EquityIssueObservation, EquityIssueObservationKey> {

  List<EquityIssueObservation> findByIdEquityIssue(Integer idEquityIssue);

  List<EquityIssueObservation> findBySourceAndDatasetAndRawKey(byte source, String dataset, String rawKey);

  /**
   * @param issueIds issues shown in the conflict list
   * @return their observations of every source
   */
  List<EquityIssueObservation> findByIdEquityIssueIn(Collection<Integer> issueIds);

  /**
   * Observations that delivered a provider key without a mapping. Private files record no observation.
   *
   * @param valid value of SectorOutcome.VALID
   * @return observations whose key awaits a mapping by the administrator
   */
  @Query("SELECT o FROM EquityIssueObservation o WHERE o.rawKey IS NOT NULL AND o.sector IS NULL AND o.outcome = ?1")
  List<EquityIssueObservation> findUnmapped(byte valid);
}
