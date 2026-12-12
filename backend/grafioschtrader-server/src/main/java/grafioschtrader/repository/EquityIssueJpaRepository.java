package grafioschtrader.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import grafioschtrader.entities.EquityIssue;

/** Shared identity and canonical sector of an equity, independent of a tradable security. */
public interface EquityIssueJpaRepository extends JpaRepository<EquityIssue, Integer> {

  Optional<EquityIssue> findByIsin(String isin);
}
