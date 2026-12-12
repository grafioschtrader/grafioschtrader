package grafioschtrader.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import grafioschtrader.entities.EquityIssueObservation;
import grafioschtrader.entities.EquityIssueObservation.EquityIssueObservationKey;

/** Last classification attempt for an equity issue by source and dataset. */
public interface EquityIssueObservationJpaRepository
    extends JpaRepository<EquityIssueObservation, EquityIssueObservationKey> {

  List<EquityIssueObservation> findByIdEquityIssue(Integer idEquityIssue);

  List<EquityIssueObservation> findBySourceAndDatasetAndRawKey(byte source, String dataset, String rawKey);
}
