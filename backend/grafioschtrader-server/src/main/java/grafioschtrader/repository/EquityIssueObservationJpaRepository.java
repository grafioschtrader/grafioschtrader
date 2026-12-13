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
   * @param source     source whose country spelling was mapped
   * @param countryKey country as the source spells it
   * @return observations of every dataset that recorded this spelling
   */
  List<EquityIssueObservation> findBySourceAndCountryKey(byte source, String countryKey);

  /**
   * Observations that named a country neither the built-in list nor a provider mapping resolves.
   *
   * @return observations whose country name awaits a mapping by the administrator
   */
  @Query("SELECT o FROM EquityIssueObservation o WHERE o.countryKey IS NOT NULL AND o.countryCode IS NULL")
  List<EquityIssueObservation> findUnmappedCountries();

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
