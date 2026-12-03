package grafioschtrader.repository;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.AlgoSimulationRunLog;

/**
 * The simulation run log: one anonymous row per replay request, written by the replay alone and read by an
 * administrator. The retention removes old rows whenever a new one is written.
 */
public interface AlgoSimulationRunLogJpaRepository extends JpaRepository<AlgoSimulationRunLog, Integer> {

  /**
   * The newest rows in a stable order: the time they were written, then their identifier for rows of the same second.
   *
   * @return at most 5000 rows, newest first
   */
  List<AlgoSimulationRunLog> findTop5000ByOrderByFinishedAtDescIdRunLogDesc();

  /**
   * Applies the retention of the log.
   *
   * @param threshold rows written before this time are deleted
   * @return the number of deleted rows
   */
  @Transactional
  @Modifying
  @Query(value = "DELETE FROM algo_simulation_run_log WHERE finished_at < ?1", nativeQuery = true)
  int deleteOlderThan(LocalDateTime threshold);
}
