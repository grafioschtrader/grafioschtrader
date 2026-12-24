package grafioschtrader.repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.SecuritycurrencyDefectResearch;
import grafioschtrader.types.DefectResearchOutcome;

/** Results of the researches into the cause of instrument defects, at most one per security. */
public interface SecuritycurrencyDefectResearchJpaRepository
    extends JpaRepository<SecuritycurrencyDefectResearch, Integer> {

  Optional<SecuritycurrencyDefectResearch> findByIdSecuritycurrency(Integer idSecuritycurrency);

  /**
   * Outcome and time of the results without their text, for the list of all defects.
   *
   * @param ids the securities, must not be empty
   * @return one row per security that has a result
   */
  @Query("""
      SELECT r.idSecuritycurrency AS idSecuritycurrency, r.outcome AS outcome, r.finishedAt AS finishedAt
      FROM SecuritycurrencyDefectResearch r WHERE r.idSecuritycurrency IN ?1""")
  List<OutcomeRow> findOutcomes(Collection<Integer> ids);

  /** Deletes the result of a security; none is no error. */
  @Transactional
  @Modifying
  @Query("DELETE FROM SecuritycurrencyDefectResearch r WHERE r.idSecuritycurrency = ?1")
  void deleteResult(Integer idSecuritycurrency);

  /** Outcome of the result of one security. */
  interface OutcomeRow {
    Integer getIdSecuritycurrency();

    byte getOutcome();

    LocalDateTime getFinishedAt();

    default DefectResearchOutcome toOutcome() {
      return DefectResearchOutcome.getByValue(getOutcome());
    }
  }
}
